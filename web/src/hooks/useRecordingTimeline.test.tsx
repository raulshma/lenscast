// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render } from '@solidjs/testing-library'
import type { DetectionEvent, RecordingSession, RecordingSessionsResponse } from '../types'
import {
  createRecordingTimeline,
  EVENT_MARKERS_LIMIT,
  markerTitle,
  segmentTitle,
  type RecordingTimeline,
  type RecordingTimelineDeps,
} from './useRecordingTimeline'
import { dayStartMs, localDayWindow, shiftDayKey, todayKey } from '../lib/timeline'
import { closeMedia, viewerTarget } from '../lib/viewerStore'

/**
 * The shared recording-timeline behavior (the useGalleryPager factory
 * pattern) against injected API seams: the day-guard drops a stale day's
 * sessions/markers when a flip supersedes the fetch, a failed sessions
 * fetch degrades to the no-session-data note, the marker fetch falls back
 * to the unscoped page on a day-scoped failure, and day stepping clamps
 * at today. The next panel's now-line clock is the additive option.
 */

function deferred<T>() {
  let resolve!: (value: T) => void
  let reject!: (reason?: unknown) => void
  const promise = new Promise<T>((res, rej) => {
    resolve = res
    reject = rej
  })
  return { promise, resolve, reject }
}

function sessionOn(day: string, id: string, startHour: number, mediaId: string | null = null): RecordingSession {
  const start = dayStartMs(day)! + startHour * 3_600_000
  return { id, startMs: start, endMs: start + 3_600_000, trigger: 'motion', mediaId }
}

function eventOn(day: string, id: string, hour: number): DetectionEvent {
  return {
    id,
    type: 'motion',
    source: 'camera',
    timestampMs: dayStartMs(day)! + hour * 3_600_000,
    dispatchedActions: [],
    zones: [],
  }
}

function mountTimeline(deps: RecordingTimelineDeps) {
  let timeline!: RecordingTimeline
  const view = render(() => {
    timeline = createRecordingTimeline(deps)
    return <div data-testid="timeline" />
  })
  return { timeline: () => timeline, view }
}

afterEach(() => {
  cleanup()
  closeMedia()
  vi.restoreAllMocks()
})

describe('createRecordingTimeline fetches', () => {
  it('fetches sessions + day-scoped markers for today and derives the track', async () => {
    const today = todayKey()
    const getRecordingSessions = vi.fn(async () => ({
      sessions: [sessionOn(today, 's1', 6, 'media-1'), sessionOn(today, 's2', 6)],
    }))
    const getDetectionEvents = vi.fn(async () => ({
      events: [eventOn(today, 'e1', 6), eventOn(shiftDayKey(today, -1), 'e-old', 6)], total: 2,
    }))
    const { timeline } = mountTimeline({ getRecordingSessions, getDetectionEvents })

    await vi.waitFor(() => expect(timeline().sessions()).toHaveLength(2))
    expect(getRecordingSessions).toHaveBeenCalledWith(today)
    expect(getDetectionEvents).toHaveBeenCalledWith(EVENT_MARKERS_LIMIT, undefined, today)
    // Overlapping sessions stack into two lanes; the marker filter keeps today only.
    expect(timeline().lanes()).toBe(2)
    expect(timeline().segments().map((s) => s.id)).toEqual(['s1', 's2'])
    expect(timeline().markers().map((m) => m.id)).toEqual(['e1'])
    expect(timeline().loading()).toBe(false)
    expect(timeline().noSessionData()).toBe(false)
    expect(timeline().isToday()).toBe(true)
  })

  it('a day flip during the fetch drops the stale day\'s sessions', async () => {
    const today = todayKey()
    const yesterday = shiftDayKey(today, -1)
    const stale = deferred<{ sessions: RecordingSession[] }>()
    const fresh = deferred<{ sessions: RecordingSession[] }>()
    const getRecordingSessions = vi.fn((day: string) => (day === today ? stale.promise : fresh.promise))
    const getDetectionEvents = vi.fn(async () => ({ events: [], total: 0 }))
    const { timeline } = mountTimeline({ getRecordingSessions, getDetectionEvents })

    await vi.waitFor(() => expect(getRecordingSessions).toHaveBeenCalledTimes(1))
    timeline().changeDay(-1)
    await vi.waitFor(() => expect(getRecordingSessions).toHaveBeenCalledTimes(2))
    expect(getRecordingSessions.mock.calls[1]).toEqual([yesterday])

    fresh.resolve({ sessions: [sessionOn(yesterday, 'fresh', 9)] })
    await vi.waitFor(() => expect(timeline().sessions()?.map((s) => s.id)).toEqual(['fresh']))
    expect(timeline().loading()).toBe(false)
    expect(timeline().isToday()).toBe(false)

    // The abandoned today request resolves LAST — its payload must not paint.
    stale.resolve({ sessions: [sessionOn(today, 'stale', 9)] })
    await new Promise((r) => setTimeout(r, 0))
    await new Promise((r) => setTimeout(r, 0))
    expect(timeline().sessions()?.map((s) => s.id)).toEqual(['fresh'])
    expect(timeline().loading()).toBe(false)
  })

  it('a failed sessions fetch degrades to the no-session-data note', async () => {
    const getRecordingSessions = vi.fn(async () => { throw new Error('404') })
    const getDetectionEvents = vi.fn(async () => ({ events: [], total: 0 }))
    const { timeline } = mountTimeline({ getRecordingSessions, getDetectionEvents })

    await vi.waitFor(() => expect(timeline().noSessionData()).toBe(true))
    expect(timeline().sessions()).toEqual([])
    expect(timeline().loading()).toBe(false)
    expect(timeline().segments()).toEqual([])
  })

  it('the marker fetch falls back to the unscoped page when the day-scoped call fails', async () => {
    const today = todayKey()
    const getRecordingSessions = vi.fn(async () => ({ sessions: [] }))
    const getDetectionEvents = vi.fn(async (limit?: number, _type?: unknown, day?: string) => {
      if (day) throw new Error('day unsupported')
      expect(limit).toBe(EVENT_MARKERS_LIMIT)
      return { events: [eventOn(today, 'e1', 12), eventOn(shiftDayKey(today, -1), 'e-old', 12)], total: 2 }
    })
    const { timeline } = mountTimeline({ getRecordingSessions, getDetectionEvents })

    await vi.waitFor(() => expect(timeline().markers().map((m) => m.id)).toEqual(['e1']))
    expect(getDetectionEvents.mock.calls[0]).toEqual([EVENT_MARKERS_LIMIT, undefined, today])
    expect(getDetectionEvents.mock.calls[1]).toEqual([EVENT_MARKERS_LIMIT])
  })
})

describe('createRecordingTimeline day stepping and now-line', () => {
  it('changeDay clamps at today and refetches on a step back', async () => {
    const today = todayKey()
    const yesterday = shiftDayKey(today, -1)
    const getRecordingSessions = vi.fn(async (_day: string) => ({ sessions: [] }))
    const getDetectionEvents = vi.fn(async () => ({ events: [], total: 0 }))
    const { timeline } = mountTimeline({ getRecordingSessions, getDetectionEvents })
    await vi.waitFor(() => expect(timeline().loading()).toBe(false))
    const callsAtToday = getRecordingSessions.mock.calls.length

    timeline().changeDay(1)
    expect(timeline().day()).toBe(today)
    expect(getRecordingSessions.mock.calls.length).toBe(callsAtToday)

    timeline().changeDay(-1)
    expect(timeline().day()).toBe(yesterday)
    await vi.waitFor(() =>
      expect(getRecordingSessions.mock.calls.some(([d]) => d === yesterday)).toBe(true),
    )
  })

  it('withNowLine exposes a clamped now percent for today only', async () => {
    const getRecordingSessions = vi.fn(async () => ({ sessions: [] }))
    const getDetectionEvents = vi.fn(async () => ({ events: [], total: 0 }))
    const { timeline } = mountTimeline({ getRecordingSessions, getDetectionEvents, withNowLine: true })
    await vi.waitFor(() => expect(timeline().loading()).toBe(false))

    expect(timeline().isToday()).toBe(true)
    const pct = timeline().nowPct()
    expect(pct).toBeGreaterThanOrEqual(0)
    expect(pct).toBeLessThanOrEqual(100)
    // nowPct tracks the real clock within the day.
    const expected = ((Date.now() - timeline().trackStart()) / 86_400_000) * 100
    expect(pct).toBeCloseTo(Math.min(100, Math.max(0, expected)), 0)
  })

  it('segmentTitle uses the classic separator (the one shared spelling)', async () => {
    const today = todayKey()
    const getRecordingSessions = vi.fn(async () => ({ sessions: [sessionOn(today, 's1', 6)] }))
    const getDetectionEvents = vi.fn(async () => ({ events: [], total: 0 }))
    const { timeline } = mountTimeline({ getRecordingSessions, getDetectionEvents })
    await vi.waitFor(() => expect(timeline().segments()).toHaveLength(1))
    expect(segmentTitle(timeline().segments()[0])).toMatch(/^motion · .+–.+/)
  })
})

describe('server-resolved markers (issue #50)', () => {
  const H = 3_600_000

  /** A new-server sessions body for `day`: camera bounds = that day's local window, in UTC. */
  function serverBody(day: string, overrides: Record<string, unknown> = {}): RecordingSessionsResponse {
    const win = localDayWindow(day)!
    const start = win.startMs
    return {
      sessions: [{
        id: 'sess-1', startMs: start, endMs: start + 5 * H, trigger: 'continuous',
        mediaId: 'clip-1', playbackStartMs: start, hasAudio: true, timingQuality: 'verified',
      }],
      dayStartMs: start,
      dayEndMs: win.endMs,
      zoneId: 'UTC',
      markers: [
        { id: 'e-ready', type: 'motion', timestampMs: start + 2 * H, labels: ['person'], status: 'ready', mediaId: 'clip-1', offsetMs: 2 * H },
        { id: 'e-sound', type: 'sound', timestampMs: start + 3 * H, labels: ['dog'], status: 'ready', mediaId: 'clip-1', offsetMs: 3 * H },
        { id: 'e-gap', type: 'motion', timestampMs: start + 4 * H, labels: ['person'], status: 'unresolved' },
      ],
      ...overrides,
    }
  }

  it('server markers are authoritative: no events fetch, window and zone come from the camera', async () => {
    const today = todayKey()
    const getRecordingSessions = vi.fn(async () => serverBody(today))
    const getDetectionEvents = vi.fn(async () => ({ events: [eventOn(today, 'legacy', 1)], total: 1 }))
    const { timeline } = mountTimeline({ getRecordingSessions, getDetectionEvents })
    const win = localDayWindow(today)!

    await vi.waitFor(() => expect(timeline().usingServerMarkers()).toBe(true))
    await new Promise((r) => setTimeout(r, 0))
    expect(getDetectionEvents).not.toHaveBeenCalled()
    expect(timeline().trackStart()).toBe(win.startMs)
    expect(timeline().trackEnd()).toBe(win.endMs)
    expect(timeline().zoneId()).toBe('UTC')
    expect(timeline().markers().map((m) => m.id)).toEqual(['e-ready', 'e-sound', 'e-gap'])
    expect(timeline().markers()[0].playable).toBe(true)
    expect(timeline().markers()[2].playable).toBe(false)
    expect(timeline().allMarkers()).toHaveLength(3)
    expect(timeline().audio()).toEqual({ withAudio: 1, withoutAudio: 0, unknown: 0 })
    expect(timeline().availableLabels()).toEqual(['dog', 'person'])
    expect(timeline().availableTypes()).toEqual(['motion', 'sound'])
    expect(timeline().markerGroups()).toHaveLength(3)
    expect(timeline().hourTicks()[0].label).toBe(new Intl.DateTimeFormat('en-GB', { hour: '2-digit', hourCycle: 'h23', timeZone: 'UTC' }).format(win.startMs))
  })

  it('a 25-hour camera window positions markers by elapsed span', async () => {
    const today = todayKey()
    const win = localDayWindow(today)!
    const getRecordingSessions = vi.fn(async (): Promise<RecordingSessionsResponse> => ({
      sessions: [{ id: 's', startMs: win.startMs, endMs: win.startMs + H, trigger: 'continuous', mediaId: 'c' }],
      dayStartMs: win.startMs, dayEndMs: win.startMs + 25 * H, zoneId: 'UTC',
      markers: [{ id: 'late', type: 'motion', timestampMs: win.startMs + 24 * H, labels: [], status: 'unresolved' }],
    }))
    const getDetectionEvents = vi.fn(async () => ({ events: [], total: 0 }))
    const { timeline } = mountTimeline({ getRecordingSessions, getDetectionEvents })
    await vi.waitFor(() => expect(timeline().markers()).toHaveLength(1))
    expect(timeline().trackEnd()).toBe(win.startMs + 25 * H)
    expect(timeline().markers()[0].pct).toBeCloseTo(96)
  })

  it('kind and label filters narrow markers only — segments (coverage) stay', async () => {
    const today = todayKey()
    const getRecordingSessions = vi.fn(async () => serverBody(today))
    const getDetectionEvents = vi.fn(async () => ({ events: [], total: 0 }))
    const { timeline } = mountTimeline({ getRecordingSessions, getDetectionEvents })
    await vi.waitFor(() => expect(timeline().markers()).toHaveLength(3))
    const segmentCount = timeline().segments().length

    timeline().toggleMarkerType('sound')
    expect(timeline().markers().map((m) => m.id)).toEqual(['e-sound'])
    expect(timeline().filtersActive()).toBe(true)
    timeline().toggleMarkerType('sound')
    expect(timeline().markers()).toHaveLength(3)

    timeline().toggleMarkerLabel('person')
    expect(timeline().markers().map((m) => m.id)).toEqual(['e-ready', 'e-gap'])
    expect(timeline().segments()).toHaveLength(segmentCount)

    timeline().clearMarkerFilters()
    expect(timeline().filtersActive()).toBe(false)
    expect(timeline().markers()).toHaveLength(3)
  })

  it('opens the later clip at zero for a filtered event on a shared segment boundary', async () => {
    const day = todayKey()
    const origin = localDayWindow(day)!.startMs
    const cut = origin + H
    const sessions = ['first', 'next'].map((mediaId, index) => ({
      id: mediaId, mediaId, startMs: origin + index * H, endMs: origin + (index + 1) * H,
      playbackStartMs: origin + index * H, trigger: 'continuous', timingQuality: 'verified',
    }))
    const markers = [-1, 0, 1].map(delta => ({
      id: String(delta), timestampMs: cut + delta, type: 'motion', labels: ['person'], status: 'ready',
      mediaId: delta < 0 ? 'first' : 'next', offsetMs: delta < 0 ? H - 1 : delta,
    }))
    const { timeline } = mountTimeline({
      getRecordingSessions: async () => serverBody(day, { sessions, markers }),
      getDetectionEvents: async () => ({ events: [], total: 0 }),
    })
    await vi.waitFor(() => expect(timeline().markers()).toHaveLength(3))
    timeline().toggleMarkerLabel('person')
    const [before, at, after] = timeline().markers()
    timeline().openMarker(before)
    expect(viewerTarget()).toMatchObject({ id: 'first', seek: { offsetMs: H - 1, originMs: origin } })
    timeline().openMarker(at)
    expect(viewerTarget()).toMatchObject({ id: 'next', seek: { offsetMs: 0, originMs: cut } })
    timeline().openMarker(after)
    expect(viewerTarget()).toMatchObject({ id: 'next', seek: { offsetMs: 1, originMs: cut } })
  })

  it('openMarker opens ready media at the offset and re-seeks in place; gap markers never open', async () => {
    const today = todayKey()
    const getRecordingSessions = vi.fn(async () => serverBody(today))
    const getDetectionEvents = vi.fn(async () => ({ events: [], total: 0 }))
    const { timeline } = mountTimeline({ getRecordingSessions, getDetectionEvents })
    await vi.waitFor(() => expect(timeline().markers()).toHaveLength(3))
    const [ready, sound, gap] = timeline().markers()
    const win = localDayWindow(today)!

    timeline().openMarker(gap)
    expect(viewerTarget()).toBeNull()

    timeline().openMarker(ready)
    expect(viewerTarget()).toMatchObject({
      id: 'clip-1',
      seek: { offsetMs: 2 * H, originMs: win.startMs, zoneId: 'UTC' },
    })
    const firstRequest = viewerTarget()!.seek!.requestId

    timeline().openMarker(sound)
    expect(viewerTarget()?.id).toBe('clip-1')
    expect(viewerTarget()?.seek?.offsetMs).toBe(3 * H)
    expect(viewerTarget()!.seek!.requestId).toBeGreaterThan(firstRequest)

    expect(markerTitle(ready, 'UTC')).toContain('click to jump')
    expect(markerTitle(gap, 'UTC')).toContain('no verified footage')
    expect(segmentTitle(timeline().segments()[0], 'UTC')).toContain('with audio')
  })

  it('pending markers flip hasPending, refresh re-fetches, and the day polls itself', async () => {
    const today = todayKey()
    const body = () => serverBody(today, {
      markers: [{ id: 'e-pend', type: 'motion', timestampMs: localDayWindow(today)!.startMs + H, labels: [], status: 'pending' }],
    })
    const getRecordingSessions = vi.fn(async () => body())
    const getDetectionEvents = vi.fn(async () => ({ events: [], total: 0 }))
    const { timeline } = mountTimeline({ getRecordingSessions, getDetectionEvents, refreshTickMs: 15 })
    await vi.waitFor(() => expect(timeline().hasPending()).toBe(true))

    // Silent auto-refresh keeps re-fetching the viewed day while pending.
    await vi.waitFor(() => expect(getRecordingSessions.mock.calls.length).toBeGreaterThanOrEqual(3))

    const before = getRecordingSessions.mock.calls.length
    await timeline().refresh()
    expect(getRecordingSessions.mock.calls.length).toBeGreaterThan(before)
  })

  it('markersTruncated surfaces from the response (retained history at its bound)', async () => {
    const today = todayKey()
    const getRecordingSessions = vi.fn(async () => serverBody(today, { markersTruncated: true }))
    const getDetectionEvents = vi.fn(async () => ({ events: [], total: 0 }))
    const { timeline } = mountTimeline({ getRecordingSessions, getDetectionEvents })
    await vi.waitFor(() => expect(timeline().markersTruncated()).toBe(true))
  })

  it('an absent markers field (old server) falls back to the events feed, passive markers', async () => {
    const today = todayKey()
    const { markers: _ignored, ...oldBody } = serverBody(today)
    void _ignored
    const getRecordingSessions = vi.fn(async () => oldBody)
    const getDetectionEvents = vi.fn(async () => ({ events: [eventOn(today, 'legacy', 6)], total: 1 }))
    const { timeline } = mountTimeline({ getRecordingSessions, getDetectionEvents })
    await vi.waitFor(() => expect(timeline().markers().map((m) => m.id)).toEqual(['legacy']))
    expect(timeline().usingServerMarkers()).toBe(false)
    expect(timeline().markers()[0].playable).toBe(false)
    // Bounds still came from the camera even though markers are legacy.
    expect(timeline().trackStart()).toBe(localDayWindow(today)!.startMs)
  })
})
