import { createEffect, createMemo, createSignal, onCleanup, onMount, type Accessor, type Setter, type JSX } from 'solid-js'
import * as api from '../api/client'
import type { DetectionEvent, RecordingSession, RecordingTrigger } from '../types'
import { openMedia } from '../lib/viewerStore'
import { formatTime, t } from '../lib/i18n'
import {
  dayStartMs,
  eventMarkers,
  laneCount,
  layoutTimeline,
  MS_PER_DAY,
  parseSessions,
  shiftDayClamped,
  todayKey,
  type EventMarker,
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
 * The fetches keep both former skins' degrade ladders exactly: a failed
 * sessions fetch degrades to the "no session data" note (newer endpoint
 * than some server builds), and the marker fetch sends ?day=, falling
 * back to the unscoped page whose client-side day filter still narrows.
 * A day flip mid-fetch drops the stale day's answer (the day-guard the
 * gallery pager's generation guard mirrors).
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
export const HOUR_TICKS = [0, 3, 6, 9, 12, 15, 18, 21, 24]

export const TRIGGER_LEGEND: { trigger: RecordingTrigger; label: () => string }[] = [
  { trigger: 'manual', label: () => t('timeline.legend.manual') },
  { trigger: 'motion', label: () => t('timeline.legend.motion') },
  { trigger: 'sound', label: () => t('timeline.legend.sound') },
  { trigger: 'continuous', label: () => t('timeline.legend.continuous') },
  { trigger: 'scheduled', label: () => t('timeline.legend.scheduled') },
  { trigger: 'interval', label: () => t('timeline.legend.interval') },
]

export function timeLabelMs(ms: number): string {
  return formatTime(ms, { hour: '2-digit', minute: '2-digit' })
}

export function segmentTitle(seg: TimelineSegment): string {
  const span = `${timeLabelMs(seg.startMs)}–${timeLabelMs(seg.endMs)}`
  const clip = seg.mediaId != null ? t('timeline.segment.openClip') : t('timeline.segment.noClip')
  return `${seg.trigger} · ${span}${clip}`
}

export function markerTitle(marker: EventMarker): string {
  return `${marker.type} · ${timeLabelMs(marker.timestampMs)}`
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

export interface RecordingTimelineDeps {
  /** Start the 30s now-line clock (the next panel); absent on the classic skin. */
  withNowLine?: boolean
  /** Fetch seams — production defaults are the api client; tests inject fakes. */
  getRecordingSessions?: typeof api.getRecordingSessions
  getDetectionEvents?: typeof api.getDetectionEvents
  nowTickMs?: number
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
  loadSessions: (forDay: string) => Promise<void>
  loadEvents: (forDay: string) => Promise<void>
  changeDay: (deltaDays: number) => void
  trackStart: Accessor<number>
  segments: Accessor<TimelineSegment[]>
  markers: Accessor<EventMarker[]>
  lanes: Accessor<number>
  /** The wall clock behind the now-line: ticks only when `withNowLine` was passed. */
  nowMs: Accessor<number>
  /** The now-line's percent of the 24h track, clamped — meaningful only for today. */
  nowPct: Accessor<number>
  /** True when the viewed day is the clock's today (reactive to the now tick). */
  isToday: Accessor<boolean>
}

export function createRecordingTimeline(deps: RecordingTimelineDeps = {}): RecordingTimeline {
  const getRecordingSessionsApi = deps.getRecordingSessions ?? api.getRecordingSessions
  const getDetectionEventsApi = deps.getDetectionEvents ?? api.getDetectionEvents
  const nowTickMs = deps.nowTickMs ?? NOW_TICK_MS

  const [day, setDay] = createSignal(todayKey())
  const [sessions, setSessions] = createSignal<RecordingSession[] | null>(null)
  const [noSessionData, setNoSessionData] = createSignal(false)
  const [loading, setLoading] = createSignal(true)
  const [events, setEvents] = createSignal<DetectionEvent[]>([])

  async function loadSessions(forDay: string) {
    setLoading(true)
    try {
      const res = await getRecordingSessionsApi(forDay)
      // A day flip during the fetch must not paint the stale day's sessions.
      if (day() !== forDay) return
      setSessions(parseSessions(res))
      setNoSessionData(false)
    } catch {
      if (day() !== forDay) return
      setSessions([])
      setNoSessionData(true)
    } finally {
      if (day() === forDay) setLoading(false)
    }
  }

  // Markers for the selected day: send ?day= so day-scoped servers return
  // the right window; anything else (older builds erroring on the param,
  // ignored params) degrades to the default page where the pure
  // client-side day filter still picks the visible markers.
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

  onMount(() => {
    void loadSessions(day())
  })

  // The day signal drives both fetches, so ‹ › steps refresh everything.
  createEffect(() => {
    const current = day()
    void loadEvents(current)
  })

  function changeDay(deltaDays: number) {
    const next = shiftDayClamped(day(), deltaDays, todayKey())
    if (next === day()) return
    setDay(next)
    void loadSessions(next)
  }

  const trackStart = createMemo(() => dayStartMs(day()) ?? 0)
  const segments = createMemo(() => (sessions() ? layoutTimeline(sessions()!, trackStart()) : []))
  const markers = createMemo(() => eventMarkers(events(), day()))
  const lanes = createMemo(() => laneCount(segments()))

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
  // The now-line's position as a percent of the 24h track, clamped to it.
  // Only meaningful for today — past days have no "now".
  const nowPct = () => {
    const pct = ((nowMs() - trackStart()) / MS_PER_DAY) * 100
    return Math.min(100, Math.max(0, pct))
  }
  const isToday = createMemo(() => day() === todayKey(nowMs()))

  return {
    day, setDay,
    sessions, setSessions,
    noSessionData,
    loading,
    events, setEvents,
    loadSessions,
    loadEvents,
    changeDay,
    trackStart,
    segments,
    markers,
    lanes,
    nowMs,
    nowPct,
    isToday,
  }
}
