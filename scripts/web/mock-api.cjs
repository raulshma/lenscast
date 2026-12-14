// Minimal mock of the LensCast device HTTP API, enough for the beta
// (next) web UI to boot into the Live view with the Streaming & Links
// inspector preset, and for the Detection view's Security form to stand
// up its motion diagnostics. No dependencies — plain node:http. Unknown
// routes 404 loudly (`{"error":"not mocked: …"}`) so a boot gap is visible,
// not silent.
//
//   node mock-api.cjs                 # :8099
//   MOCK_PORT=8091 node mock-api.cjs  # any port
//
// Point the vite dev server at it with DEV_API_ORIGIN (see web/vite.config.ts)
// — deliberately NOT :8080, the device's real server port, so a stale local
// process can never be mistaken for this mock (a deleted-source mock once
// squatted on :8080 for days).
const http = require('node:http')
const path = require('node:path')

const SECTION_IDS = ['channels', 'web-stream', 'audio', 'rtsp', 'whip', 'rtmp', 'clients', 'share']

// The motion diagnostics the Security form polls, served straight from the
// contract fixtures that the DTO, web and Kotlin tests pin: the mock shows
// the wire's own shapes, with no hand copy to rot.
const contract = (name) => require(path.join(__dirname, '..', '..', 'web', 'contract', `${name}.json`))
const detectionStats = contract('detection-stats')
const motionLive = contract('motion-live')
const authSession = contract('auth-session')
// The record is the one read with state: DELETE empties it, as on the device.
// Only the first entry carries a picture, so both kinds of row are on show.
const snapshotFixture = contract('suppressed-snapshot').snapshotJpegBase64
let suppressed = contract('suppressed-episodes')

// The detection journal + audit trail are stateful lists seeded from the
// contract fixtures: ack/delete/clear mutate them (and broadcast on the
// SSE channel), filter/cursor params slice them like the device does.
let eventLog = contract('detection-events').events.map((e) => ({ ...e }))
let auditEntries = contract('audit-log').entries.map((e) => ({ ...e }))
const sseClients = new Set()
const broadcast = (frame) => {
  for (const res of sseClients) {
    try { res.write(frame) } catch { /* a dead client cleans up on close */ }
  }
}
const csvCell = (value) => {
  const text = String(value ?? '')
  const guarded = /^[=+\-@\t]/.test(text) ? `'${text}` : text
  return /[",\n\r]/.test(guarded) ? `"${guarded.replace(/"/g, '""')}"` : guarded
}
const csvRow = (cells) => cells.map(csvCell).join(',')
function applyEventFilter(events, params) {
  let out = events
  const type = params.get('type')
  if (type) out = out.filter((e) => e.type === type)
  const zones = params.get('zone')?.split(',').filter(Boolean)
  if (zones?.length) out = out.filter((e) => (e.zones ?? []).some((z) => zones.includes(z)))
  const labels = params.get('label')?.split(',').filter(Boolean)
  if (labels?.length) out = out.filter((e) => (e.labels ?? []).some((l) => labels.includes(l)))
  const gate = params.get('gateOutcome')
  if (gate) out = out.filter((e) => e.gateOutcome === gate)
  const ack = params.get('acknowledged')
  if (ack === 'true') out = out.filter((e) => e.acknowledgedAtMs != null)
  if (ack === 'false') out = out.filter((e) => e.acknowledgedAtMs == null)
  if (params.get('hasClip') === 'true') out = out.filter((e) => (e.clips?.length ?? 0) > 0 || e.clipMediaId != null)
  if (params.get('hasPhoto') === 'true') out = out.filter((e) => e.photoId != null)
  const q = params.get('q')?.trim().toLowerCase()
  if (q) {
    out = out.filter((e) => [e.id, e.type, ...(e.zones ?? []), ...(e.labels ?? []), ...(e.dispatchedActions ?? []), e.photoFileName ?? '', e.gateReason ?? '']
      .some((text) => String(text).toLowerCase().includes(q)))
  }
  const from = Number(params.get('from'))
  if (Number.isFinite(from) && params.get('from')) out = out.filter((e) => e.timestampMs >= from)
  const to = Number(params.get('to'))
  if (Number.isFinite(to) && params.get('to')) out = out.filter((e) => e.timestampMs < to)
  const day = params.get('day')
  if (day && /^\d{4}-\d{2}-\d{2}$/.test(day)) {
    const start = new Date(`${day}T00:00:00`).getTime()
    out = out.filter((e) => e.timestampMs >= start && e.timestampMs < start + 86400000)
  }
  return params.get('order') === 'oldest' ? [...out].reverse() : out
}
function applyAuditFilter(entries, params) {
  let out = entries
  const outcome = params.get('outcome')
  if (outcome) out = out.filter((e) => e.outcome === outcome)
  const actor = params.get('actorKind')
  if (actor) out = out.filter((e) => e.actorKind === actor)
  const role = params.get('role')
  if (role) out = out.filter((e) => e.role === role)
  const q = params.get('q')?.trim().toLowerCase()
  if (q) out = out.filter((e) => [e.action, e.detail, e.remoteIp, e.actorKind ?? '', e.sessionPrefix ?? ''].some((t) => String(t).toLowerCase().includes(q)))
  const from = Number(params.get('from'))
  if (Number.isFinite(from) && params.get('from')) out = out.filter((e) => e.timestampMs >= from)
  const to = Number(params.get('to'))
  if (Number.isFinite(to) && params.get('to')) out = out.filter((e) => e.timestampMs < to)
  return params.get('order') === 'oldest' ? [...out].reverse() : out
}
function cursorPage(items, params, defaultLimit) {
  const beforeId = params.get('beforeId')
  let start = 0
  if (beforeId) {
    const idx = items.findIndex((e) => e.id === beforeId)
    if (idx < 0) return null
    start = idx + 1
  }
  const rawLimit = Number(params.get('limit'))
  const limit = Number.isFinite(rawLimit) && rawLimit > 0 ? Math.min(rawLimit, items.length || rawLimit) : defaultLimit
  const page = items.slice(start, limit == null ? undefined : start + limit)
  return {
    page,
    nextBeforeId: page.length && start + page.length < items.length ? page[page.length - 1].id : null,
  }
}

const layoutMemo = { widthPx: 340 }

const layout = () => ({
  schemaVersion: 1,
  updatedAtMs: 0,
  activePresetId: 'streaming-links',
  column: { widthPx: layoutMemo.widthPx, widthPreset: 'custom', collapsed: false },
  sections: SECTION_IDS.map((sectionId) => ({
    id: sectionId,
    kind: 'builtin',
    sectionId,
    visible: true,
    collapsed: false,
    hiddenItems: [],
    customTitle: null,
    items: [],
  })),
  presets: [],
})

const status = {
  streaming: {
    isActive: false,
    url: '',
    webStreamingEnabled: true,
    webStreamingActive: true,
    clientCount: 1,
    audioEnabled: false,
    audioUrl: '',
    rtspEnabled: true,
    rtspStreamingActive: false,
    rtspUrl: '',
    rtmpEnabled: false,
    rtmpActive: false,
    whipEnabled: false,
    whipActive: false,
    hlsActive: false,
  },
  illuminanceLux: 180,
  lightSensorAvailable: true,
}

// Object detection on: with it off, the Security form stands up no
// motion diagnostics — there is nothing to read into.
const settings = { camera: {}, streaming: { showIlluminance: false, mlDetectionEnabled: true } }

const server = http.createServer((req, res) => {
  const url = new URL(req.url, 'http://localhost')
  const path = url.pathname
  const json = (body, code = 200) => {
    res.writeHead(code, { 'Content-Type': 'application/json', 'Cache-Control': 'no-store' })
    res.end(JSON.stringify(body))
  }

  if (path === '/api/events') {
    res.writeHead(200, {
      'Content-Type': 'text/event-stream',
      'Cache-Control': 'no-store',
      Connection: 'keep-alive',
    })
    res.write(': connected\n\n')
    const timer = setInterval(() => res.write(': keepalive\n\n'), 15000)
    req.on('close', () => clearInterval(timer))
    return
  }

  // The auth-off variant is deliberate here (the mock boots open; the
  // auth-status fixture carries the required:true shape).
  if (req.method === 'GET' && path === '/api/auth/status') return json({ required: false })
  if (req.method === 'GET' && path === '/api/auth/session') return json(authSession)
  if (req.method === 'GET' && path === '/api/settings') return json(settings)
  if (req.method === 'GET' && path === '/api/status') return json(status)
  if (req.method === 'GET' && path === '/api/ui/layout') return json(layout())
  if (req.method === 'PUT' && path === '/api/ui/layout') {
    let raw = ''
    req.on('data', (chunk) => { raw += chunk })
    req.on('end', () => {
      try {
        const body = JSON.parse(raw || '{}')
        if (body && typeof body.column === 'object' && body.column != null) {
          layoutMemo.widthPx = body.column.widthPx
        }
      } catch { }
      json(layout())
    })
    return
  }
  if (req.method === 'GET' && path === '/api/camera/lenses') return json({ lenses: [] })

  // ── Motion diagnostics (the Detection view's Security form) ──
  if (req.method === 'GET' && path === '/api/detection/stats') return json(detectionStats)
  if (req.method === 'GET' && path === '/api/detection/motion/live') return json(motionLive)
  if (path === '/api/detection/suppressed') {
    if (req.method === 'GET') return json(suppressed)
    if (req.method === 'DELETE') {
      suppressed = { ...suppressed, entries: [] }
      return json({ success: true })
    }
  }
  const snapshot = path.match(/^\/api\/detection\/suppressed\/([^/]+)\/snapshot$/)
  if (req.method === 'GET' && snapshot) {
    // As on the device: an entry with no picture, or one no longer on
    // record, answers with none rather than an error.
    const index = suppressed.entries.findIndex((entry) => entry.id === decodeURIComponent(snapshot[1]))
    return json({ snapshotJpegBase64: index === 0 ? snapshotFixture : null })
  }

  // ── Detection journal (stateful) ──
  const readJsonBody = (cb) => {
    let raw = ''
    req.on('data', (chunk) => { raw += chunk })
    req.on('end', () => {
      let body = {}
      try { body = JSON.parse(raw || '{}') } catch { }
      cb(body)
    })
  }
  const mutation = (extra = {}) => json({ success: true, deletedIds: [], updatedCount: 0, ...extra })

  if (req.method === 'GET' && path === '/api/detection/events/stream') {
    res.writeHead(200, {
      'Content-Type': 'text/event-stream',
      'Cache-Control': 'no-store',
      Connection: 'keep-alive',
    })
    // Backlog oldest-first, exactly like the device.
    for (const event of [...eventLog].reverse().slice(-50)) res.write(`data: ${JSON.stringify(event)}\n\n`)
    sseClients.add(res)
    const timer = setInterval(() => { try { res.write(': ping\n\n') } catch { } }, 15000)
    req.on('close', () => { clearInterval(timer); sseClients.delete(res) })
    return
  }
  if (req.method === 'GET' && path === '/api/detection/events') {
    const filtered = applyEventFilter(eventLog, url.searchParams)
    const paged = cursorPage(filtered, url.searchParams, 50)
    if (!paged) return json({ success: false, error: `Unknown cursor '${url.searchParams.get('beforeId')}'` })
    return json({
      events: paged.page,
      total: filtered.length,
      unread: eventLog.filter((e) => e.acknowledgedAtMs == null).length,
      nextBeforeId: paged.nextBeforeId,
    })
  }
  if (req.method === 'GET' && path === '/api/detection/events/export') {
    const format = (url.searchParams.get('format') || 'csv').toLowerCase()
    if (format !== 'csv' && format !== 'json') {
      return json({ success: false, error: `Unknown export format '${format}' (expected csv or json)` })
    }
    const filtered = applyEventFilter(eventLog, url.searchParams)
    const stamp = new Date().toISOString().replace(/[-:T]/g, '').slice(0, 14)
    res.setHeader('Content-Disposition', `attachment; filename="lenscast-events-${stamp}.${format}"`)
    if (format === 'json') {
      return json(filtered.map(({ snapshotJpegBase64, ...rest }) => rest))
    }
    const header = 'id,type,source,timestamp,timestampMs,zones,labels,dispatchedActions,clipFileName,value,gateOutcome,gateReason,labelScores,changedCells,threshold,peakChangedCells,durationMs,photoId,photoFileName,clipMediaIds,acknowledgedAtMs'
    const rows = filtered.map((e) => csvRow([
      e.id, e.type, e.source, new Date(e.timestampMs).toISOString().replace(/\.\d{3}Z$/, 'Z'), e.timestampMs,
      (e.zones ?? []).join('; '), (e.labels ?? []).join('; '), (e.dispatchedActions ?? []).join('; '),
      (e.clips ?? []).map((c) => c.clipFileName).join('; '),
      e.value ?? '', e.gateOutcome ?? '', e.gateReason ?? '',
      e.labelScores ? Object.entries(e.labelScores).map(([k, v]) => `${k}=${v}`).join('; ') : '',
      e.changedCells ?? '', e.threshold ?? '', e.peakChangedCells ?? '', e.durationMs ?? '',
      e.photoId ?? '', e.photoFileName ?? '', (e.clips ?? []).map((c) => c.clipMediaId).join('; '),
      e.acknowledgedAtMs ? new Date(e.acknowledgedAtMs).toISOString().replace(/\.\d{3}Z$/, 'Z') : '',
    ]))
    res.writeHead(200, { 'Content-Type': 'text/csv', 'Cache-Control': 'no-store' })
    return res.end([header, ...rows].join('\r\n'))
  }
  if (req.method === 'POST' && path === '/api/detection/events/batch-delete') {
    return readJsonBody((body) => {
      const ids = Array.isArray(body.ids) ? body.ids : []
      const before = eventLog.length
      eventLog = eventLog.filter((e) => !ids.includes(e.id))
      const deletedIds = ids.filter((id) => !eventLog.some((e) => e.id === id))
      if (eventLog.length < before) broadcast(`event: deleted\ndata: ${JSON.stringify({ ids: deletedIds })}\n\n`)
      mutation({ deletedIds })
    })
  }
  if (req.method === 'POST' && path === '/api/detection/events/ack') {
    return readJsonBody((body) => {
      let targets
      if (body.filter) {
        const params = new URLSearchParams()
        const f = body.filter
        if (f.type) params.set('type', f.type)
        if (f.zones?.length) params.set('zone', f.zones.join(','))
        if (f.labels?.length) params.set('label', f.labels.join(','))
        if (f.gateOutcome) params.set('gateOutcome', f.gateOutcome)
        if (f.acknowledged != null) params.set('acknowledged', String(f.acknowledged))
        if (f.q) params.set('q', f.q)
        targets = applyEventFilter(eventLog, params)
      } else {
        const ids = Array.isArray(body.ids) ? body.ids : []
        targets = eventLog.filter((e) => ids.includes(e.id))
      }
      let updated = 0
      for (const e of targets) {
        const was = e.acknowledgedAtMs != null
        if (was === Boolean(body.acknowledged)) continue
        if (body.acknowledged) e.acknowledgedAtMs = Date.now()
        else delete e.acknowledgedAtMs
        updated++
        broadcast(`data: ${JSON.stringify(e)}\n\n`)
      }
      mutation({ updatedCount: updated })
    })
  }
  const eventIdMatch = path.match(/^\/api\/detection\/events\/([^/]+)(\/ack)?$/)
  if (eventIdMatch && !['export', 'stream', 'ack', 'batch-delete'].includes(eventIdMatch[1])) {
    const id = decodeURIComponent(eventIdMatch[1])
    const found = eventLog.find((e) => e.id === id)
    if (req.method === 'GET' && !eventIdMatch[2]) {
      return found ? json(found) : json({ success: false, error: `Unknown detection event '${id}'` })
    }
    if (req.method === 'DELETE' && !eventIdMatch[2]) {
      if (found) {
        eventLog = eventLog.filter((e) => e.id !== id)
        broadcast(`event: deleted\ndata: ${JSON.stringify({ ids: [id] })}\n\n`)
      }
      return mutation({ deletedIds: found ? [id] : [] })
    }
    if (req.method === 'POST' && eventIdMatch[2] === '/ack') {
      if (!found) return json({ success: false, error: `Unknown detection event '${id}'` })
      return readJsonBody((body) => {
        if (body.acknowledged === false) delete found.acknowledgedAtMs
        else found.acknowledgedAtMs = Date.now()
        broadcast(`data: ${JSON.stringify(found)}\n\n`)
        mutation({ updatedCount: 1 })
      })
    }
  }
  if (req.method === 'DELETE' && path === '/api/detection/events') {
    const had = eventLog.length > 0
    eventLog = []
    if (had) broadcast('event: cleared\ndata: {}\n\n')
    return json({ success: true })
  }

  // ── Audit trail (stateful) ──
  if (req.method === 'GET' && path === '/api/audit/export') {
    const format = (url.searchParams.get('format') || 'csv').toLowerCase()
    if (format !== 'csv' && format !== 'json') {
      return json({ success: false, error: `Unknown export format '${format}' (expected csv or json)` })
    }
    const filtered = applyAuditFilter(auditEntries, url.searchParams)
    const stamp = new Date().toISOString().replace(/[-:T]/g, '').slice(0, 14)
    res.setHeader('Content-Disposition', `attachment; filename="lenscast-audit-${stamp}.${format}"`)
    if (format === 'json') return json(filtered)
    const header = 'timestamp,action,detail,outcome,ip,actorKind,role,sessionPrefix,id'
    const rows = filtered.map((e) => csvRow([
      new Date(e.timestampMs).toISOString().replace(/\.\d{3}Z$/, 'Z'), e.action, e.detail ?? '', e.outcome,
      e.remoteIp ?? '', e.actorKind ?? '', e.role ?? '', e.sessionPrefix ?? '', e.id ?? '',
    ]))
    res.writeHead(200, { 'Content-Type': 'text/csv', 'Cache-Control': 'no-store' })
    return res.end([header, ...rows].join('\r\n'))
  }
  if (req.method === 'GET' && path === '/api/audit') {
    const filtered = applyAuditFilter(auditEntries, url.searchParams)
    const paged = cursorPage(filtered, url.searchParams, null)
    if (!paged) return json({ success: false, error: `Unknown cursor '${url.searchParams.get('beforeId')}'` })
    return json({ entries: paged.page, total: filtered.length, nextBeforeId: paged.nextBeforeId })
  }
  if (req.method === 'DELETE' && path === '/api/audit') {
    auditEntries = [{
      timestampMs: Date.now(), action: 'DELETE /api/audit', detail: '', outcome: 'ok',
      remoteIp: '', id: 'mock-clear-entry', actorKind: 'session', role: 'admin', sessionPrefix: '',
    }]
    return json({ success: true })
  }

  if (req.method === 'POST' || req.method === 'PUT' || req.method === 'DELETE') {
    return json({ success: true })
  }
  json({ error: 'not mocked: ' + path }, 404)
})

const port = Number(process.env.MOCK_PORT || 8099)
server.listen(port, () => console.log(`mock api on :${port} — run vite with DEV_API_ORIGIN=http://localhost:${port}`))
