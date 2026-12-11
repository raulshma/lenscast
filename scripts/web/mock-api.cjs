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

  if (req.method === 'POST' || req.method === 'PUT' || req.method === 'DELETE') {
    return json({ success: true })
  }
  json({ error: 'not mocked: ' + path }, 404)
})

const port = Number(process.env.MOCK_PORT || 8099)
server.listen(port, () => console.log(`mock api on :${port} — run vite with DEV_API_ORIGIN=http://localhost:${port}`))
