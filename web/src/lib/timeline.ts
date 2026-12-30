import type { DetectionEvent, DetectionEventType, RecordingSession, RecordingTimingQuality, RecordingTrigger } from '../types'
import { dayKeyFor } from '../gallery/groupByDay'

// Pure math for the NVR RecordingTimeline — the pollLadder pattern: no
// fetches, signals or DOM here, only day keys, percent mapping and lane
// layout, so vitest can drive every edge (midnight clamp, overlap, day
// bucketing) without a browser. The Solid wiring lives in
// RecordingTimeline.tsx.

export const MS_PER_DAY = 86_400_000

/** Local calendar day keys the picker steps through, as `YYYY-MM-DD`. */
export function todayKey(now: number = Date.now(), zoneId?: string | null): string {
  if (zoneId) {
    try {
      return new Intl.DateTimeFormat('sv-SE', {
        timeZone: zoneId, year: 'numeric', month: '2-digit', day: '2-digit',
      }).format(now)
    } catch { /* Unknown camera zone on this browser. */ }
  }
  return dayKeyFor(now)
}

/** Parse a `YYYY-MM-DD` key into local calendar parts, or null when malformed. */
export function parseDayKey(key: string): { year: number; month: number; day: number } | null {
  const match = /^(\d{4})-(\d{2})-(\d{2})$/.exec(key)
  if (!match) return null
  const year = Number(match[1])
  const month = Number(match[2])
  const day = Number(match[3])
  if (month < 1 || month > 12 || day < 1 || day > 31) return null
  return { year, month, day }
}

/** Local midnight of a day key in ms, or null when the key is malformed. */
export function dayStartMs(key: string): number | null {
  const parts = parseDayKey(key)
  if (!parts) return null
  return new Date(parts.year, parts.month - 1, parts.day).getTime()
}

/** The day key `deltaDays` away from `key`; a malformed key returns itself. */
export function shiftDayKey(key: string, deltaDays: number): string {
  const parts = parseDayKey(key)
  if (!parts) return key
  const shifted = new Date(parts.year, parts.month - 1, parts.day + deltaDays)
  return dayKeyFor(shifted.getTime())
}

/** The picker's forward step, clamped so it can never move past today. */
export function shiftDayClamped(key: string, deltaDays: number, today: string): string {
  const next = shiftDayKey(key, deltaDays)
  return isAfterDay(next, today) ? today : next
}

/** True when day `a` is strictly later than day `b` (both local calendar keys). */
export function isAfterDay(a: string, b: string): boolean {
  const startA = dayStartMs(a)
  const startB = dayStartMs(b)
  if (startA === null || startB === null) return false
  return startA > startB
}

/** A timestamp's position across the day, clamped to 0..100 percent. */
export function percentOfDay(timestampMs: number, dayStart: number): number {
  return percentOfWindow(timestampMs, dayStart, dayStart + MS_PER_DAY)
}

/**
 * A timestamp's position across an arbitrary window [startMs, endMs),
 * clamped to 0..100 percent. The camera-day window replaces the fixed
 * 24h span on new servers: DST days run 23h or 25h, and percent math on
 * a flat 86_400_000 would drift every later marker by an hour.
 */
export function percentOfWindow(timestampMs: number, startMs: number, endMs: number): number {
  const span = endMs - startMs
  if (!(span > 0) || !Number.isFinite(timestampMs)) return 0
  const pct = ((timestampMs - startMs) / span) * 100
  if (!Number.isFinite(pct)) return 0
  return Math.min(100, Math.max(0, pct))
}

/** The browser-local window of a day key — DST-correct (23/24/25h), unlike MS_PER_DAY arithmetic. */
export function localDayWindow(key: string): { startMs: number; endMs: number } | null {
  const parts = parseDayKey(key)
  if (!parts) return null
  const startMs = new Date(parts.year, parts.month - 1, parts.day).getTime()
  const endMs = new Date(parts.year, parts.month - 1, parts.day + 1).getTime()
  if (!(endMs > startMs)) return null
  return { startMs, endMs }
}

/** One session clamped to the 24h window starting at `dayStart`. */
export interface ClampedSpan {
  startMs: number
  endMs: number
}

/**
 * Clip a session's [startMs, endMs) to the day window; null when the session
 * does not overlap the day at all or carries an inverted/empty range.
 */
export function clampToDay(session: { startMs: number; endMs: number }, dayStart: number): ClampedSpan | null {
  return clampToWindow(session, dayStart, dayStart + MS_PER_DAY)
}

/** Clip a session to an explicit [windowStartMs, windowEndMs) window (the camera day). */
export function clampToWindow(
  session: { startMs: number; endMs: number },
  windowStartMs: number,
  windowEndMs: number,
): ClampedSpan | null {
  if (!(session.endMs > session.startMs)) return null
  if (!(windowEndMs > windowStartMs)) return null
  const start = Math.max(session.startMs, windowStartMs)
  const end = Math.min(session.endMs, windowEndMs)
  if (end <= start) return null
  return { startMs: start, endMs: end }
}

/** A session positioned on the 24h track; `lane` stacks overlapping bars. */
export interface TimelineSegment {
  id: string
  trigger: RecordingTrigger
  mediaId: string | null
  /** Clamped span actually shown on this day (for tooltips/labels). */
  startMs: number
  endMs: number
  /** Left edge, percent of the 24h track (0..100). */
  startPct: number
  /** Bar width, percent of the 24h track (>0). */
  widthPct: number
  /** Zero-based stacking row; overlapping sessions get distinct lanes. */
  lane: number
  /** Verified media-position zero (wall-clock ms) when the server proved one. */
  playbackStartMs?: number
  /** Whether the linked media carries an audio track; undefined when unknown. */
  hasAudio?: boolean
  /** Server timing-quality spelling (`verified` is the only precise one). */
  timingQuality?: string
}

/**
 * Map sessions onto the 24h track: clamp to the day window, drop the parts
 * outside it, and lay overlapping sessions into greedily assigned lanes
 * (earliest-fit by start time, like a schedule view). Segments sort by
 * start, then width, so rendering order is stable.
 */
export function layoutTimeline(sessions: RecordingSession[], dayStart: number, dayEnd?: number): TimelineSegment[] {
  const windowEnd = dayEnd ?? dayStart + MS_PER_DAY
  const spans = sessions
    .map((session) => ({ session, span: clampToWindow(session, dayStart, windowEnd) }))
    .filter((entry): entry is { session: RecordingSession; span: ClampedSpan } => entry.span !== null)

  spans.sort((a, b) => {
    if (a.span.startMs !== b.span.startMs) return a.span.startMs - b.span.startMs
    return (b.span.endMs - b.span.startMs) - (a.span.endMs - a.span.startMs)
  })

  // Greedy earliest-fit lanes: one occupied-until stamp per lane.
  const laneEnds: number[] = []
  const segments: TimelineSegment[] = spans.map(({ session, span }) => {
    let lane = laneEnds.findIndex((end) => span.startMs >= end)
    if (lane === -1) {
      lane = laneEnds.length
      laneEnds.push(span.endMs)
    } else {
      laneEnds[lane] = span.endMs
    }
    return {
      id: session.id,
      trigger: session.trigger,
      mediaId: session.mediaId,
      startMs: span.startMs,
      endMs: span.endMs,
      startPct: percentOfWindow(span.startMs, dayStart, windowEnd),
      widthPct: ((span.endMs - span.startMs) / (windowEnd - dayStart)) * 100,
      lane,
      ...(typeof session.playbackStartMs === 'number' && Number.isFinite(session.playbackStartMs)
        ? { playbackStartMs: session.playbackStartMs }
        : {}),
      ...(typeof session.hasAudio === 'boolean' ? { hasAudio: session.hasAudio } : {}),
      ...(session.timingQuality ? { timingQuality: session.timingQuality } : {}),
    }
  })
  return segments
}

/** Rows the track needs so no two overlapping bars share a lane. */
export function laneCount(segments: TimelineSegment[]): number {
  return segments.reduce((max, s) => Math.max(max, s.lane + 1), 1)
}

/** A detection event positioned on the track for the marker overlay. */
export interface EventMarker {
  id: string
  type: DetectionEventType
  timestampMs: number
  /** Marker position, percent of the track window (0..100). */
  pct: number
  /** ML/YAMNet labels the event carried (empty on label-less events). */
  labels: string[]
  /** Event span in ms when the server knows one. */
  durationMs?: number
  /** Server resolution spelling; `ready` is the only playable one. Absent on the legacy events-feed path. */
  status?: string
  /** Gallery media carrying the event (ready markers only). */
  mediaId: string | null
  /** Offset into that media in ms (ready markers only). */
  offsetMs?: number
  /** True only for a server-resolved `ready` marker with both media and offset — the one clickable kind. */
  playable: boolean
}

/**
 * Bucket events to the local calendar day (client-side filter — the events
 * endpoint has no day param) and map each to its percent position. This is
 * the old-server fallback path: the events feed carries no verified media
 * offset, so every marker stays passive (`playable: false`) rather than
 * guessing a jump the way the pre-fix index could open the wrong file.
 */
export function eventMarkers(events: DetectionEvent[], dayKey: string): EventMarker[] {
  const start = dayStartMs(dayKey)
  if (start === null) return []
  return events
    .filter((event) => dayKeyFor(event.timestampMs) === dayKey)
    .map((event) => ({
      id: event.id,
      type: event.type,
      timestampMs: event.timestampMs,
      pct: percentOfDay(event.timestampMs, start),
      labels: (event.labels ?? []).filter((label) => typeof label === 'string' && label !== ''),
      ...(typeof event.durationMs === 'number' && Number.isFinite(event.durationMs) && event.durationMs >= 0
        ? { durationMs: event.durationMs }
        : {}),
      mediaId: null,
      playable: false,
    }))
}

/** Position server-resolved marker rows on the track window and derive playability. */
export function layoutMarkers(
  markers: readonly EventMarker[],
  windowStartMs: number,
  windowEndMs: number,
): EventMarker[] {
  return markers.map((marker) => ({
    ...marker,
    pct: percentOfWindow(marker.timestampMs, windowStartMs, windowEndMs),
    playable:
      marker.status === 'ready' &&
      marker.mediaId !== null &&
      typeof marker.offsetMs === 'number' &&
      Number.isFinite(marker.offsetMs) &&
      marker.offsetMs >= 0,
  }))
}

/** The kind+label filter the marker strip answers to; an empty list passes everything. */
export interface MarkerFilter {
  types: readonly DetectionEventType[]
  labels: readonly string[]
}

/**
 * Keep the markers matching the filter. Filtering narrows only the marker
 * annotations — session coverage (the bars) is never filtered away, so a
 * sound-only day still shows where footage exists (see issue #50 plan §5).
 */
export function filterMarkers(markers: readonly EventMarker[], filter: MarkerFilter): EventMarker[] {
  const types = filter.types.length > 0 ? new Set<string>(filter.types) : null
  const labels = filter.labels.length > 0 ? new Set(filter.labels) : null
  return markers.filter((marker) => {
    if (types && !types.has(marker.type)) return false
    if (labels && !marker.labels.some((label) => labels.has(label))) return false
    return true
  })
}

/** Every label present on the markers, sorted — the filter chip row's vocabulary. */
export function availableMarkerLabels(markers: readonly EventMarker[]): string[] {
  const labels = new Set<string>()
  for (const marker of markers) for (const label of marker.labels) labels.add(label)
  return [...labels].sort((a, b) => a.localeCompare(b))
}

const MARKER_TYPE_ORDER: readonly DetectionEventType[] = ['motion', 'sound', 'tamper']

/** The event kinds present on the markers, in canonical order — the filter chip row's vocabulary. */
export function availableMarkerTypes(markers: readonly EventMarker[]): DetectionEventType[] {
  const present = new Set(markers.map((marker) => marker.type))
  return MARKER_TYPE_ORDER.filter((type) => present.has(type))
}

/** One close-together cluster of markers for the keyboard-accessible list. */
export interface MarkerGroup {
  startMs: number
  endMs: number
  markers: EventMarker[]
}

/**
 * Cluster markers whose timestamps fall within `groupWindowMs` of the
 * group's first marker, oldest first. The track strip stays one tick per
 * marker; the list groups the neighbours a busy day piles onto one pixel
 * (issue #50 plan §5) while keeping each exact time on its own row.
 */
export function groupMarkers(markers: readonly EventMarker[], groupWindowMs = 60_000): MarkerGroup[] {
  const sorted = [...markers].sort((a, b) => a.timestampMs - b.timestampMs || a.id.localeCompare(b.id))
  const groups: MarkerGroup[] = []
  for (const marker of sorted) {
    const last = groups[groups.length - 1]
    if (last && marker.timestampMs - last.startMs < groupWindowMs) {
      last.markers.push(marker)
      last.endMs = marker.timestampMs
    } else {
      groups.push({ startMs: marker.timestampMs, endMs: marker.timestampMs, markers: [marker] })
    }
  }
  return groups
}

/** Hour tick labels for a track window: one every three elapsed hours, labelled by wall hour in `zoneId`. */
export function hourTicksForWindow(
  windowStartMs: number,
  windowEndMs: number,
  zoneId?: string | null,
  stepMs = 3 * 3_600_000,
): { ms: number; label: string; pct: number }[] {
  if (!(windowEndMs > windowStartMs)) return []
  const ticks: { ms: number; label: string; pct: number }[] = []
  for (let ms = windowStartMs; ms < windowEndMs; ms += stepMs) {
    ticks.push({ ms, label: wallHourLabel(ms, zoneId), pct: percentOfWindow(ms, windowStartMs, windowEndMs) })
  }
  ticks.push({ ms: windowEndMs, label: wallHourLabel(windowEndMs, zoneId), pct: 100 })
  return ticks
}

/** Two-digit wall-clock hour (`00`–`23`) in `zoneId` when valid, else the browser's zone. */
export function wallHourLabel(timestampMs: number, zoneId?: string | null): string {
  const options: Intl.DateTimeFormatOptions = { hour: '2-digit', hourCycle: 'h23' }
  if (zoneId) options.timeZone = zoneId
  try {
    return new Intl.DateTimeFormat('en-GB', options).format(timestampMs)
  } catch {
    return new Intl.DateTimeFormat('en-GB', { hour: '2-digit', hourCycle: 'h23' }).format(timestampMs)
  }
}

/**
 * The camera clock for playback position `mediaPositionMs` in a file whose
 * media zero is `originMs` (the session's verified playback start): the
 * same mapping the marker offsets were resolved with, so the overlay and
 * the jump can never disagree. Null when either input is unusable.
 */
export function captureTimeMs(originMs: number | undefined | null, mediaPositionMs: number): number | null {
  if (typeof originMs !== 'number' || !Number.isFinite(originMs)) return null
  if (!Number.isFinite(mediaPositionMs)) return null
  return originMs + Math.max(0, mediaPositionMs)
}

/** A capture-time readout in the camera zone (browser zone when `zoneId` is absent/invalid). */
export function formatClockInZone(
  timestampMs: number,
  zoneId: string | null | undefined,
  localeTagValue?: string,
): string {
  const options: Intl.DateTimeFormatOptions = {
    month: 'short', day: 'numeric',
    hour: '2-digit', minute: '2-digit', second: '2-digit', hourCycle: 'h23',
  }
  if (zoneId) options.timeZone = zoneId
  const locale = localeTagValue || undefined
  try {
    return new Intl.DateTimeFormat(locale, options).format(timestampMs)
  } catch {
    return new Intl.DateTimeFormat(locale, { ...options, timeZone: undefined }).format(timestampMs)
  }
}

const KNOWN_TRIGGERS: readonly RecordingTrigger[] = ['manual', 'motion', 'sound', 'continuous', 'scheduled', 'interval']

function isTrigger(value: unknown): value is RecordingTrigger {
  return typeof value === 'string' && (KNOWN_TRIGGERS as readonly string[]).includes(value)
}

/**
 * Validate a raw /api/recordings/sessions payload into well-formed sessions:
 * keeps rows with a string id, a properly increasing ms range and a known
 * trigger (mediaId tolerated as string or null, absent → null), drops
 * everything else, sorts by start. The endpoint is newer than some servers,
 * so a malformed body must degrade to an empty day instead of breaking the
 * card. (layoutTimeline still re-guards the range — defense in depth for
 * direct callers.)
 */
export function parseSessions(raw: unknown): RecordingSession[] {
  return parseSessionsResponse(raw).sessions
}

/** How much of the day's footage verifiably carries an audio track (issue #50 plan §5). */
export function audioCoverage(sessions: readonly { hasAudio?: boolean | null }[]): {
  withAudio: number
  withoutAudio: number
  unknown: number
} {
  let withAudio = 0
  let withoutAudio = 0
  let unknown = 0
  for (const session of sessions) {
    if (session.hasAudio === true) withAudio++
    else if (session.hasAudio === false) withoutAudio++
    else unknown++
  }
  return { withAudio, withoutAudio, unknown }
}

/** One normalised server-resolved marker row (pre-layout: no percent yet). */
export interface TimelineMarkerRow {
  id: string
  type: DetectionEventType
  timestampMs: number
  labels: string[]
  durationMs?: number
  status: string
  mediaId: string | null
  offsetMs?: number
}

const KNOWN_MARKER_TYPES: readonly DetectionEventType[] = ['motion', 'sound', 'tamper']

function isMarkerType(value: unknown): value is DetectionEventType {
  return typeof value === 'string' && (KNOWN_MARKER_TYPES as readonly string[]).includes(value)
}

function finiteNonNegative(value: unknown): number | undefined {
  return typeof value === 'number' && Number.isFinite(value) && value >= 0 ? value : undefined
}

/**
 * Validate the sessions response's marker rows: a row needs a string id, a
 * known kind, a finite timestamp and a string status; labels keep only
 * strings, duration/offset keep only finite non-negative numbers, and a
 * non-string mediaId reads as unlinked. Malformed rows are dropped, never
 * guessed playable — playability is re-derived in layoutMarkers from
 * `status === 'ready'` plus media and offset (issue #50 plan §3).
 */
export function parseMarkers(raw: unknown): TimelineMarkerRow[] {
  if (!Array.isArray(raw)) return []
  const markers: TimelineMarkerRow[] = []
  for (const row of raw) {
    if (row === null || typeof row !== 'object') continue
    const r = row as Record<string, unknown>
    if (typeof r.id !== 'string' || r.id === '') continue
    if (!isMarkerType(r.type)) continue
    if (typeof r.timestampMs !== 'number' || !Number.isFinite(r.timestampMs)) continue
    const status = typeof r.status === 'string' && r.status !== '' ? r.status : 'unavailable'
    const labels = Array.isArray(r.labels)
      ? r.labels.filter((label): label is string => typeof label === 'string' && label !== '')
      : []
    const durationMs = finiteNonNegative(r.durationMs)
    const offsetMs = finiteNonNegative(r.offsetMs)
    markers.push({
      id: r.id,
      type: r.type,
      timestampMs: r.timestampMs,
      labels,
      ...(durationMs !== undefined ? { durationMs } : {}),
      status,
      mediaId: typeof r.mediaId === 'string' && r.mediaId !== '' ? r.mediaId : null,
      ...(offsetMs !== undefined ? { offsetMs } : {}),
    })
  }
  markers.sort((a, b) => a.timestampMs - b.timestampMs || a.id.localeCompare(b.id))
  return markers
}

/**
 * The whole sessions response, normalised once: sessions (always, possibly
 * empty), the camera day bounds + zone when the server sent a sane pair
 * (both finite, end after start — otherwise null and the caller falls back
 * to the browser-local day), and the resolved markers. `markers` is null
 * exactly when the field is absent/not an array — the old-server signal
 * that sends the caller to the detection-events fallback; a present empty
 * array is authoritative ("no markers today").
 */
export function parseSessionsResponse(raw: unknown): {
  sessions: RecordingSession[]
  dayStartMs: number | null
  dayEndMs: number | null
  zoneId: string | null
  markers: TimelineMarkerRow[] | null
  /** True when the server's retained marker history is at its bound (older markers may be gone). */
  markersTruncated: boolean
} {
  const empty = {
    sessions: [] as RecordingSession[],
    dayStartMs: null,
    dayEndMs: null,
    zoneId: null,
    markers: null,
    markersTruncated: false,
  }
  if (raw === null || typeof raw !== 'object') return empty
  const r = raw as Record<string, unknown>
  const sessions: RecordingSession[] = []
  if (Array.isArray(r.sessions)) {
    for (const row of r.sessions) {
      if (row === null || typeof row !== 'object') continue
      const s = row as Record<string, unknown>
      if (typeof s.id !== 'string') continue
      if (typeof s.startMs !== 'number' || typeof s.endMs !== 'number') continue
      if (!(s.endMs > s.startMs)) continue
      if (!isTrigger(s.trigger)) continue
      const mediaId = typeof s.mediaId === 'string' ? s.mediaId : null
      const playbackStartMs =
        typeof s.playbackStartMs === 'number' && Number.isFinite(s.playbackStartMs) ? s.playbackStartMs : undefined
      sessions.push({
        id: s.id, startMs: s.startMs, endMs: s.endMs, trigger: s.trigger, mediaId,
        ...(playbackStartMs !== undefined ? { playbackStartMs } : {}),
        ...(typeof s.hasAudio === 'boolean' ? { hasAudio: s.hasAudio } : {}),
        ...(typeof s.timingQuality === 'string' && s.timingQuality !== ''
          ? { timingQuality: s.timingQuality as RecordingTimingQuality }
          : {}),
      })
    }
    sessions.sort((a, b) => a.startMs - b.startMs)
  }
  const boundsValid =
    typeof r.dayStartMs === 'number' && Number.isFinite(r.dayStartMs) &&
    typeof r.dayEndMs === 'number' && Number.isFinite(r.dayEndMs) &&
    r.dayEndMs > r.dayStartMs
  return {
    sessions,
    dayStartMs: boundsValid ? (r.dayStartMs as number) : null,
    dayEndMs: boundsValid ? (r.dayEndMs as number) : null,
    zoneId: typeof r.zoneId === 'string' && r.zoneId !== '' ? r.zoneId : null,
    markers: Array.isArray(r.markers) ? parseMarkers(r.markers) : null,
    markersTruncated: r.markersTruncated === true,
  }
}
