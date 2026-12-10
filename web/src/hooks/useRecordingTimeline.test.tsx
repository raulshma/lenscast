// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from 'vitest'
import { cleanup, render } from '@solidjs/testing-library'
import type { DetectionEvent, RecordingSession } from '../types'
import {
  createRecordingTimeline,
  EVENT_MARKERS_LIMIT,
  segmentTitle,
  type RecordingTimeline,
  type RecordingTimelineDeps,
} from './useRecordingTimeline'
import { dayStartMs, shiftDayKey, todayKey } from '../lib/timeline'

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
