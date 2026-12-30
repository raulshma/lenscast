import { createEffect, createMemo, createSignal, onCleanup, onMount, type Accessor, type Setter, type JSX } from 'solid-js'
import * as api from '../api/client'
import type { DetectionEvent, DetectionEventType, RecordingSession, RecordingTrigger } from '../types'
import { openMedia, seekViewerTo, viewerTarget } from '../lib/viewerStore'
import { formatTime, t } from '../lib/i18n'
import { eventTypeLabel } from '../lib/eventPresentation'
import {
  audioCoverage,
  availableMarkerLabels,
  availableMarkerTypes,
  dayStartMs,
  eventMarkers,
  filterMarkers,
  groupMarkers,
  hourTicksForWindow,
  laneCount,
  layoutMarkers,
  layoutTimeline,
  localDayWindow,
  MS_PER_DAY,
  parseSessionsResponse,
  percentOfWindow,
  shiftDayClamped,
  todayKey,
  type EventMarker,
  type MarkerGroup,
  type TimelineMarkerRow,
  type TimelineSegment,
} from '../lib/timeline'

/**
 * The NVR day timeline's behavior, one factory consumed by two thin skins:
 * the classic `components/RecordingTimeline.tsx` and the next kit panel
 * `components/next/views/system/cards/RecordingTimelinePanel.tsx` (the
 * useGalleryPager precedent: the factory owns day stepping, the
 * day-guarded session/marker fetches and the derived track layout; the
 * skins keep only markup). All positioning math stays in the pure
 * lib/timeline module; this factory is the Solid wiring around it that
 * both skins carried verbatim.
 *
 * Marker resolution (issue #50): a server that answers the sessions
 * endpoint with `markers` resolves every event against its segments
 * itself (status `ready` + mediaId + offsetMs = the only playable kind),
 * and those rows are the marker source — the detection-events fetch is
 * not even made. An older server answers sessions without `markers`, and
 * the factory falls back to the former ladder: fetch the day-scoped
 * events page, degrading to the unscoped page whose client-side day
 * filter still narrows; those markers stay passive because the events
 * feed carries no verified media offset to jump with. The track window
 * likewise prefers the returned camera day bounds (DST-correct 23/25h
 * days, read in the camera zone) and falls back to the browser-local
 * day window. A day flip mid-fetch drops the stale day's answer (the
 * day-guard the gallery pager's generation guard mirrors).
 *
 * Pending coverage: while any marker reports `pending` (its segment is
 * still being published) the viewed day polls itself fresh — silently,
 * so the track doesn't flash its loading note — until the server
 * resolves it; the skins also expose a manual refresh.
 *
 * Where the twins had diverged, the classic (fixed) behavior wins on the
 * shared spellings: `segmentTitle` / `markerTitle` use the classic " · "
 * separator (the next panel's " — " was presentation drift between the
 * copies). The next panel's now-line is additive on top: it passes
 * `withNowLine`, which starts the 30s clock tick behind `nowMs` /
 * `nowPct` / `isToday`; the classic skin never opts in and behaves
 * exactly as before.
 */

/** The day-scoped marker fetch budget — a full day of events, not one page. */
export const EVENT_MARKERS_LIMIT = 200
/** How often the now-line re-reads the clock (it only moves by minutes) — next skin only. */
export const NOW_TICK_MS = 30_000
/** How often a day with pending markers re-fetches itself (silent poll). */
export const PENDING_REFRESH_MS = 30_000
/** @deprecated tick labels come from `hourTicksForWindow` now (camera zone/DST aware); kept for older callers. */
export const HOUR_TICKS = [0, 3, 6, 9, 12, 15, 18, 21, 24]

export const TRIGGER_LEGEND: { trigger: RecordingTrigger; label: () => string }[] = [
  { trigger: 'manual', label: () => t('timeline.legend.manual') },
  { trigger: 'motion', label: () => t('timeline.legend.motion') },
  { trigger: 'sound', label: () => t('timeline.legend.sound') },
  { trigger: 'continuous', label: () => t('timeline.legend.continuous') },
  { trigger: 'scheduled', label: () => t('timeline.legend.scheduled') },
  { trigger: 'interval', label: () => t('timeline.legend.interval') },
]

export function timeLabelMs(ms: number, zoneId?: string | null): string {
  return formatTime(ms, { hour: '2-digit', minute: '2-digit', ...(zoneId ? { timeZone: zoneId } : {}) })
}

export function segmentTitle(seg: TimelineSegment, zoneId?: string | null): string {
  const span = `${timeLabelMs(seg.startMs, zoneId)}–${timeLabelMs(seg.endMs, zoneId)}`
  const audio =
    seg.hasAudio === true
      ? t('timeline.segment.withAudio')
      : seg.hasAudio === false
        ? t('timeline.segment.noAudio')
        : ''
  const timing =
    seg.timingQuality && seg.timingQuality !== 'verified'
      ? seg.timingQuality === 'approx' || seg.timingQuality === 'approximate'
        ? t('timeline.segment.timingApproximate')
        : seg.timingQuality === 'unavailable'
          ? t('timeline.segment.timingUnavailable')
          : ` · ${seg.timingQuality}`
      : ''
  const clip = seg.mediaId != null ? t('timeline.segment.openClip') : t('timeline.segment.noClip')
  return `${seg.trigger} · ${span}${audio}${timing}${clip}`
}

/** Localized name for a server marker status; unknown spellings pass through verbatim. */
export function markerStatusLabel(status: string | undefined): string {
  switch (status) {
    case 'ready': return t('timeline.marker.ready')
    case 'unresolved': return t('timeline.marker.unresolved')
    case 'pending': return t('timeline.marker.pending')
    case 'gap': return t('timeline.marker.gap')
    case 'missing': return t('timeline.marker.missing')
    case 'ambiguous': return t('timeline.marker.ambiguous')
    case 'unavailable': return t('timeline.marker.unavailable')
    default: return status ?? ''
  }
}

export function markerTitle(marker: EventMarker, zoneId?: string | null): string {
  const when = formatTime(marker.timestampMs, {
    hour: '2-digit', minute: '2-digit', second: '2-digit',
    ...(zoneId ? { timeZone: zoneId } : {}),
  })
  const labels = marker.labels.length > 0 ? ` · ${marker.labels.join(', ')}` : ''
  const state = marker.playable
    ? t('timeline.marker.openClip')
    : marker.status
      ? ` · ${markerStatusLabel(marker.status)}`
      : ''
  return `${eventTypeLabel(marker.type)} · ${when}${labels}${state}`
}

export function segmentStyle(seg: TimelineSegment): JSX.CSSProperties {
  return {
    left: `${seg.startPct}%`,
    width: `${Math.max(seg.widthPct, 0.15)}%`,
    '--timeline-lane': `${seg.lane}`,
  }
}

export function openSegment(seg: TimelineSegment) {
  if (seg.mediaId != null) openMedia(seg.mediaId, { type: 'VIDEO' })
}

/**
 * Jump to a playable marker (issue #50 plan §5): `ready` markers open
 * their media at the server-resolved offset, carrying the
 * segment's verified playback start so the viewer can paint the camera
 * clock. A marker in the file already open re-seeks in place instead of
 * reopening. Anything not playable is a no-op — jumping is never guessed.
 */
export function openTimelineMarker(
  marker: EventMarker,
  segments: readonly TimelineSegment[],
  zoneId?: string | null,
) {
  if (!marker.playable || marker.mediaId == null || marker.offsetMs == null) return
  const originMs = segments.find((seg) => seg.mediaId === marker.mediaId)?.playbackStartMs
  if (viewerTarget()?.id === marker.mediaId) {
    seekViewerTo(marker.offsetMs, { originMs, zoneId })
  } else {
    openMedia(marker.mediaId, { type: 'VIDEO', seekOffsetMs: marker.offsetMs, playbackStartMs: originMs, zoneId })
  }
}

export interface RecordingTimelineDeps {
  /** Start the 30s now-line clock (the next panel); absent on the classic skin. */
  withNowLine?: boolean
  /** Fetch seams — production defaults are the api client; tests inject fakes. */
  getRecordingSessions?: typeof api.getRecordingSessions
  getDetectionEvents?: typeof api.getDetectionEvents
  nowTickMs?: number
  /** Pending-marker poll cadence; <= 0 disables the silent auto-refresh. */
  refreshTickMs?: number
}

export interface RecordingTimeline {
  day: Accessor<string>
  setDay: Setter<string>
  sessions: Accessor<RecordingSession[] | null>
  setSessions: Setter<RecordingSession[] | null>
  noSessionData: Accessor<boolean>
  loading: Accessor<boolean>
  events: Accessor<DetectionEvent[]>
  setEvents: Setter<DetectionEvent[]>
  loadSessions: (forDay: string, opts?: { silent?: boolean }) => Promise<void>
  loadEvents: (forDay: string) => Promise<void>
  /** Re-fetch the viewed day (sessions + fallback markers when applicable). */
  refresh: () => Promise<void>
  changeDay: (deltaDays: number) => void
  trackStart: Accessor<number>
  trackEnd: Accessor<number>
  /** Camera timezone for the track window, or null on the browser-local fallback. */
  zoneId: Accessor<string | null>
  segments: Accessor<TimelineSegment[]>
  /** Filtered, positioned markers — the visible strip + list. */
  markers: Accessor<EventMarker[]>
  /** All markers before the kind/label filters (coverage is never filtered away). */
  allMarkers: Accessor<EventMarker[]>
  /** Visible markers clustered for the accessible list. */
  markerGroups: Accessor<MarkerGroup[]>
  availableLabels: Accessor<string[]>
  availableTypes: Accessor<DetectionEventType[]>
  markerTypeFilter: Accessor<DetectionEventType[]>
  markerLabelFilter: Accessor<string[]>
  filtersActive: Accessor<boolean>
  toggleMarkerType: (type: DetectionEventType) => void
  toggleMarkerLabel: (label: string) => void
  clearMarkerFilters: () => void
  /** True when the server resolved markers itself (vs the events-feed fallback). */
  usingServerMarkers: Accessor<boolean>
  /** Audio coverage over the day's sessions (verified track presence). */
  audio: Accessor<{ withAudio: number; withoutAudio: number; unknown: number }>
  /** True while the server's retained marker history may be incomplete (evicted older markers). */
  markersTruncated: Accessor<boolean>
  /**
   * True while the viewed day may still settle: a marker awaits its
   * segment publishing (`pending` spelling), or today carries an
   * `unresolved` marker that a finishing segment could still resolve.
   * Drives the silent auto-refresh.
   */
  hasPending: Accessor<boolean>
  /** Hour tick labels for the current window (camera zone aware). */
  hourTicks: Accessor<{ ms: number; label: string; pct: number }[]>
  /** Open/re-seek a playable marker in the shared viewer. */
  openMarker: (marker: EventMarker) => void
  lanes: Accessor<number>
  /** The wall clock behind the now-line: ticks only when `withNowLine` was passed. */
  nowMs: Accessor<number>
  /** The now-line's percent of the track window, clamped — meaningful only for today. */
  nowPct: Accessor<number>
  /** True when the viewed window contains the clock's now. */
  isToday: Accessor<boolean>
}

export function createRecordingTimeline(deps: RecordingTimelineDeps = {}): RecordingTimeline {
  const getRecordingSessionsApi = deps.getRecordingSessions ?? api.getRecordingSessions
  const getDetectionEventsApi = deps.getDetectionEvents ?? api.getDetectionEvents
  const nowTickMs = deps.nowTickMs ?? NOW_TICK_MS
  const refreshTickMs = deps.refreshTickMs ?? PENDING_REFRESH_MS

  const [day, setDay] = createSignal(todayKey())
  const [sessions, setSessions] = createSignal<RecordingSession[] | null>(null)
  const [noSessionData, setNoSessionData] = createSignal(false)
  const [loading, setLoading] = createSignal(true)
  const [events, setEvents] = createSignal<DetectionEvent[]>([])
  const [serverDayStartMs, setServerDayStartMs] = createSignal<number | null>(null)
  const [serverDayEndMs, setServerDayEndMs] = createSignal<number | null>(null)
  const [zoneId, setZoneId] = createSignal<string | null>(null)
  const [serverMarkers, setServerMarkers] = createSignal<TimelineMarkerRow[] | null>(null)
  const [markersTruncated, setMarkersTruncated] = createSignal(false)
  const [markerTypeFilter, setMarkerTypeFilter] = createSignal<DetectionEventType[]>([])
  const [markerLabelFilter, setMarkerLabelFilter] = createSignal<string[]>([])

  // Markers for the selected day on the legacy path: send ?day= so
  // day-scoped servers return the right window; anything else (older
  // builds erroring on the param, ignored params) degrades to the
  // default page where the pure client-side day filter still picks the
  // visible markers.
  async function loadEvents(forDay: string) {
    try {
      const res = await getDetectionEventsApi(EVENT_MARKERS_LIMIT, undefined, forDay)
      if (day() !== forDay) return
      setEvents(res.events ?? [])
    } catch {
      try {
        const res = await getDetectionEventsApi(EVENT_MARKERS_LIMIT)
        if (day() !== forDay) return
        setEvents(res.events ?? [])
      } catch {
        if (day() === forDay) setEvents([])
      }
    }
  }

  async function loadSessions(forDay: string, opts: { silent?: boolean; initial?: boolean } = {}): Promise<void> {
    if (!opts.silent) setLoading(true)
    try {
      const res = await getRecordingSessionsApi(forDay)
      // A day flip during the fetch must not paint the stale day's sessions.
      if (day() !== forDay) return
      const parsed = parseSessionsResponse(res)
      if (opts.initial && parsed.zoneId) {
        const cameraToday = todayKey(Date.now(), parsed.zoneId)
        if (cameraToday !== forDay) {
          setDay(cameraToday)
          return loadSessions(cameraToday)
        }
      }
      setSessions(parsed.sessions)
      setServerDayStartMs(parsed.dayStartMs)
      setServerDayEndMs(parsed.dayEndMs)
      setZoneId(parsed.zoneId)
      setServerMarkers(parsed.markers)
      setMarkersTruncated(parsed.markersTruncated)
      setNoSessionData(false)
      // Old-server fallback: no `markers` field means the server predates
      // marker resolution — fetch the events feed as before. A present
      // (even empty) markers array is authoritative and skips the fetch.
      if (parsed.markers === null) {
        await loadEvents(forDay)
      } else {
        setEvents([])
      }
    } catch {
      if (day() !== forDay) return
      setSessions([])
      setServerDayStartMs(null)
      setServerDayEndMs(null)
      setZoneId(null)
      setServerMarkers(null)
      setMarkersTruncated(false)
      setNoSessionData(true)
    } finally {
      if (day() === forDay && !opts.silent) setLoading(false)
    }
  }

  function refresh(): Promise<void> {
    return loadSessions(day())
  }

  onMount(() => {
    void loadSessions(day(), { initial: true })
  })

  function changeDay(deltaDays: number) {
    const next = shiftDayClamped(day(), deltaDays, todayKey(Date.now(), zoneId()))
    if (next === day()) return
    setDay(next)
    void loadSessions(next)
  }

  // The track window: the camera's own day bounds when the server sent a
  // sane pair (DST-correct, read in its zone), else the browser-local
  // calendar day (also DST-correct via localDayWindow, not MS_PER_DAY).
  const trackWindow = createMemo(() => {
    const start = serverDayStartMs()
    const end = serverDayEndMs()
    if (start !== null && end !== null && end > start) return { startMs: start, endMs: end }
    const local = localDayWindow(day())
    if (local) return local
    const fallbackStart = dayStartMs(day()) ?? 0
    return { startMs: fallbackStart, endMs: fallbackStart + MS_PER_DAY }
  })
  const trackStart = createMemo(() => trackWindow().startMs)
  const trackEnd = createMemo(() => trackWindow().endMs)
  const segments = createMemo(() =>
    sessions() ? layoutTimeline(sessions()!, trackStart(), trackEnd()) : [],
  )

  const allMarkers = createMemo<EventMarker[]>(() => {
    const rows = serverMarkers()
    const { startMs, endMs } = trackWindow()
    if (rows !== null) {
      return layoutMarkers(
        rows.map((row) => ({ ...row, pct: 0, playable: false })),
        startMs,
        endMs,
      )
    }
    return layoutMarkers(eventMarkers(events(), day()), startMs, endMs)
  })
  const markers = createMemo(() =>
    filterMarkers(allMarkers(), { types: markerTypeFilter(), labels: markerLabelFilter() }),
  )
  const markerGroups = createMemo(() => groupMarkers(markers()))
  const availableLabels = createMemo(() => availableMarkerLabels(allMarkers()))
  const availableTypes = createMemo(() => availableMarkerTypes(allMarkers()))
  const filtersActive = createMemo(
    () => markerTypeFilter().length > 0 || markerLabelFilter().length > 0,
  )
  const usingServerMarkers = createMemo(() => serverMarkers() !== null)
  const audio = createMemo(() => audioCoverage(sessions() ?? []))
  const hasPending = createMemo(() => {
    const markers = allMarkers()
    if (markers.some((marker) => marker.status === 'pending')) return true
    const now = Date.now()
    const inWindow = now >= trackStart() && now < trackEnd()
    return inWindow && markers.some((marker) => marker.status === 'unresolved')
  })
  const hourTicks = createMemo(() => hourTicksForWindow(trackStart(), trackEnd(), zoneId()))
  const lanes = createMemo(() => laneCount(segments()))

  // Prune filter selections the current day no longer carries, so a stale
  // label from yesterday can't silently blank today's markers.
  createEffect(() => {
    const types = availableTypes()
    setMarkerTypeFilter((prev) => {
      const kept = prev.filter((type) => types.includes(type))
      return kept.length === prev.length ? prev : kept
    })
    const labels = availableLabels()
    setMarkerLabelFilter((prev) => {
      const kept = prev.filter((label) => labels.includes(label))
      return kept.length === prev.length ? prev : kept
    })
  })

  function toggleMarkerType(type: DetectionEventType) {
    setMarkerTypeFilter((prev) =>
      prev.includes(type) ? prev.filter((t) => t !== type) : [...prev, type],
    )
  }

  function toggleMarkerLabel(label: string) {
    setMarkerLabelFilter((prev) =>
      prev.includes(label) ? prev.filter((l) => l !== label) : [...prev, label],
    )
  }

  function clearMarkerFilters() {
    setMarkerTypeFilter([])
    setMarkerLabelFilter([])
  }

  function openMarker(marker: EventMarker) {
    openTimelineMarker(marker, segments(), zoneId())
  }

  // The wall clock, timer-backed (the next panel's now-line only): a bare
  // Date.now() in the markup would paint once and never move — a signal
  // makes the now-line (and the today check, which can flip at midnight)
  // re-evaluate as time passes.
  const [nowMs, setNowMs] = createSignal(Date.now())
  if (deps.withNowLine) {
    onMount(() => {
      const nowTick = setInterval(() => setNowMs(Date.now()), nowTickMs)
      onCleanup(() => clearInterval(nowTick))
    })
  }
  // The now-line's position as a percent of the track window, clamped to
  // it. Only meaningful when the window contains now.
  const nowPct = () => percentOfWindow(nowMs(), trackStart(), trackEnd())
  const isToday = createMemo(() => {
    const now = nowMs()
    if (serverDayStartMs() !== null && serverDayEndMs() !== null) {
      return now >= trackStart() && now < trackEnd()
    }
    return day() === todayKey(now)
  })

  // Silent self-refresh while the viewed day has pending markers whose
  // segments are still publishing (issue #50 plan §2 \"then refresh the
  // selected day\"). Effect-owned: the interval lives only while the
  // condition holds, and cleanup cancels it on day flips/unmount.
  createEffect(() => {
    if (refreshTickMs <= 0) return
    if (!hasPending() || !isToday()) return
    const forDay = day()
    const timer = setInterval(() => { void loadSessions(forDay, { silent: true }) }, refreshTickMs)
    onCleanup(() => clearInterval(timer))
  })

  return {
    day, setDay,
    sessions, setSessions,
    noSessionData,
    loading,
    events, setEvents,
    loadSessions,
    loadEvents,
    refresh,
    changeDay,
    trackStart,
    trackEnd,
    zoneId,
    segments,
    markers,
    allMarkers,
    markerGroups,
    availableLabels,
    availableTypes,
    markerTypeFilter,
    markerLabelFilter,
    filtersActive,
    toggleMarkerType,
    toggleMarkerLabel,
    clearMarkerFilters,
    usingServerMarkers,
    audio,
    markersTruncated,
    hasPending,
    hourTicks,
    openMarker,
    lanes,
    nowMs,
    nowPct,
    isToday,
  }
}
