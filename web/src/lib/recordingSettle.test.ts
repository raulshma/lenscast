import { describe, expect, it } from 'vitest'
import {
  intervalVerbState,
  pendingVerbState,
  recordingVerbState,
  scheduledStartMs,
  settleIntervalStatus,
  settleRecordingStatus,
} from './recordingSettle'
import type { RecordingFailure, RecordingStatus } from '../types'

const IDLE: RecordingStatus = { isRecording: false, elapsedSeconds: 0, isScheduled: false, scheduledStartTimeMs: null }
const LIVE: RecordingStatus = { isRecording: true, elapsedSeconds: 3, isScheduled: false, scheduledStartTimeMs: null }
const SCHEDULED: RecordingStatus = { isRecording: false, elapsedSeconds: 0, isScheduled: true, scheduledStartTimeMs: 1_700_000_000_000 }
const FAILURE_A: RecordingFailure = { reason: 'start_failed', detail: 'foreground_start_refused', atMs: 1_000 }
const FAILURE_B: RecordingFailure = { reason: 'recording_error', detail: 'encoding_failed', atMs: 2_000 }

describe('settleRecordingStatus', () => {
  it('seeds an existing failure on the first read without raising it', () => {
    const result = settleRecordingStatus({ ...IDLE, lastFailure: FAILURE_A }, null, null)
    expect(result).toEqual({
      nextPending: null,
      applyFlags: true,
      seenFailureAtMs: FAILURE_A.atMs,
      failure: null,
    })

    // Re-reading the same atMs does not raise the failure again.
    expect(settleRecordingStatus({ ...IDLE, lastFailure: FAILURE_A }, null, result.seenFailureAtMs)).toEqual({
      nextPending: null,
      applyFlags: true,
      seenFailureAtMs: FAILURE_A.atMs,
      failure: null,
    })
  })

  it('seeds 0 when the first read carries no failure and surfaces the first new failure later', () => {
    const seed = settleRecordingStatus(IDLE, null, null)
    expect(seed.seenFailureAtMs).toBe(0)
    expect(seed.failure).toBeNull()

    const failed = settleRecordingStatus({ ...IDLE, lastFailure: FAILURE_A }, 'start', seed.seenFailureAtMs)
    expect(failed).toEqual({
      nextPending: null,
      applyFlags: true,
      seenFailureAtMs: FAILURE_A.atMs,
      failure: FAILURE_A,
    })
  })

  it('holds non-confirming reads while pending and clears on confirmation', () => {
    expect(settleRecordingStatus(IDLE, 'start', 0)).toEqual({
      nextPending: 'start',
      applyFlags: false,
      seenFailureAtMs: 0,
      failure: null,
    })
    expect(settleRecordingStatus(LIVE, 'start', 0)).toEqual({
      nextPending: null,
      applyFlags: true,
      seenFailureAtMs: 0,
      failure: null,
    })
    expect(settleRecordingStatus(SCHEDULED, 'start', 0)).toEqual({
      nextPending: null,
      applyFlags: true,
      seenFailureAtMs: 0,
      failure: null,
    })

    expect(settleRecordingStatus(LIVE, 'stop', 0)).toEqual({
      nextPending: 'stop',
      applyFlags: false,
      seenFailureAtMs: 0,
      failure: null,
    })
    expect(settleRecordingStatus(SCHEDULED, 'stop', 0)).toEqual({
      nextPending: 'stop',
      applyFlags: false,
      seenFailureAtMs: 0,
      failure: null,
    })
    expect(settleRecordingStatus(IDLE, 'stop', 0)).toEqual({
      nextPending: null,
      applyFlags: true,
      seenFailureAtMs: 0,
      failure: null,
    })
  })

  it('clears pending and raises a new failure even when the device stays live (e.g. start_dropped)', () => {
    const dropped: RecordingFailure = { reason: 'start_dropped', atMs: 3_000 }
    expect(settleRecordingStatus({ ...LIVE, lastFailure: dropped }, 'start', FAILURE_B.atMs)).toEqual({
      nextPending: null,
      applyFlags: true,
      seenFailureAtMs: dropped.atMs,
      failure: dropped,
    })
  })

  it('raises a mid-recording failure when idle/unpending too', () => {
    expect(settleRecordingStatus({ ...IDLE, lastFailure: FAILURE_B }, null, FAILURE_A.atMs)).toEqual({
      nextPending: null,
      applyFlags: true,
      seenFailureAtMs: FAILURE_B.atMs,
      failure: FAILURE_B,
    })
  })
})

describe('settleIntervalStatus', () => {
  it('holds non-confirming reads and clears when confirmed', () => {
    expect(settleIntervalStatus({ isRunning: false, completedCaptures: 0 }, 'start')).toEqual({
      nextPending: 'start',
      applyFlags: false,
    })
    expect(settleIntervalStatus({ isRunning: true, completedCaptures: 0 }, 'start')).toEqual({
      nextPending: null,
      applyFlags: true,
    })

    expect(settleIntervalStatus({ isRunning: true, completedCaptures: 2 }, 'stop')).toEqual({
      nextPending: 'stop',
      applyFlags: false,
    })
    expect(settleIntervalStatus({ isRunning: false, completedCaptures: 2 }, 'stop')).toEqual({
      nextPending: null,
      applyFlags: true,
    })

    expect(settleIntervalStatus({ isRunning: true, completedCaptures: 5 }, null)).toEqual({
      nextPending: null,
      applyFlags: true,
    })
  })
})

describe('scheduledStartMs', () => {
  // Local-time construction (the Kotlin RecordingConfigScheduleTest uses
  // Calendar the same way), so the cases hold in any runner timezone.
  const at = (hour: number, minute: number, second = 0, ms = 0) =>
    new Date(2026, 8, 9, hour, minute, second, ms).getTime()
  const parts = (ms: number) => {
    const d = new Date(ms)
    return [d.getFullYear(), d.getMonth(), d.getDate(), d.getHours(), d.getMinutes(), d.getSeconds(), d.getMilliseconds()]
  }

  it('a time later today schedules today, seconds zeroed, now milliseconds retained', () => {
    // Kotlin parity: scheduledStartFor sets HOUR/MINUTE/SECOND and retains
    // now's MILLISECOND, so 10:30 carries now's 123ms — never zeroed.
    const now = at(8, 0, 45, 123)
    expect(parts(scheduledStartMs('10:30', now))).toEqual([2026, 8, 9, 10, 30, 0, 123])
  })

  it('a time already past today rolls over to tomorrow', () => {
    const now = at(12, 0)
    expect(parts(scheduledStartMs('09:15', now))).toEqual([2026, 8, 10, 9, 15, 0, 0])
  })

  it('now milliseconds are retained on a rolled-over tomorrow too', () => {
    expect(parts(scheduledStartMs('09:15', at(12, 0, 0, 7)))).toEqual([2026, 8, 10, 9, 15, 0, 7])
  })

  it('exactly now stays today — the Kotlin scheduledStartFor boundary (web twins used <=)', () => {
    const now = at(10, 30)
    expect(scheduledStartMs('10:30', now)).toBe(now)
  })

  it('picking the current minute at now+1ms stays today — candidate equals now at retained-ms granularity', () => {
    // Kotlin parity: the candidate retains now's 1ms, so it equals now and
    // the strict `<` boundary keeps today (zeroing ms rolled tomorrow).
    const now = at(10, 30, 0, 1)
    expect(scheduledStartMs('10:30', now)).toBe(now)
    expect(parts(scheduledStartMs('10:30', now))).toEqual([2026, 8, 9, 10, 30, 0, 1])
  })

  it('midnight edge — late evening rolls an early slot to tomorrow', () => {
    const now = at(23, 50)
    const scheduled = scheduledStartMs('00:15', now)
    expect(scheduled).toBeGreaterThan(now)
    expect(parts(scheduled)).toEqual([2026, 8, 10, 0, 15, 0, 0])
  })

  it('invalid strings yield NaN, as the twins inline split+setHours did', () => {
    const now = at(8, 0)
    expect(scheduledStartMs('', now)).toBeNaN()
    expect(scheduledStartMs('abc', now)).toBeNaN()
    // Missing minute part: setHours(10, undefined) is an Invalid Date too.
    expect(scheduledStartMs('10', now)).toBeNaN()
    expect(scheduledStartMs('10:xx', now)).toBeNaN()
  })

  it('out-of-range fields normalize via Date, like the Kotlin lenient Calendar', () => {
    // 25:70 on Sep 9 rolls to Sep 10 02:10 local — still in the future of
    // Sep 9 08:00, so no extra day roll applies.
    expect(parts(scheduledStartMs('25:70', at(8, 0)))).toEqual([2026, 8, 10, 2, 10, 0, 0])
  })

  it('extra colon segments are ignored (destructured HH:mm only)', () => {
    expect(parts(scheduledStartMs('10:30:45', at(8, 0)))).toEqual([2026, 8, 9, 10, 30, 0, 0])
  })
})

describe('pendingVerbState', () => {
  const KEYS = {
    start: 'recording.start',
    starting: 'recording.starting',
    stop: 'recording.stop',
    stopping: 'recording.stopping',
  } as const

  it('derives disabled polarity and label key for idle, active, and pending actions', () => {
    expect(pendingVerbState(null, false, KEYS)).toEqual({ isPending: false, isStop: false, labelKey: KEYS.start })
    expect(pendingVerbState(null, true, KEYS)).toEqual({ isPending: false, isStop: true, labelKey: KEYS.stop })
    expect(pendingVerbState('start', false, KEYS)).toEqual({ isPending: true, isStop: false, labelKey: KEYS.starting })
    expect(pendingVerbState('stop', true, KEYS)).toEqual({ isPending: true, isStop: true, labelKey: KEYS.stopping })
  })
})

describe('recordingVerbState', () => {
  it('defaults the idle start label and honors a caller-picked schedule label', () => {
    expect(recordingVerbState(null, false, false)).toEqual({
      isPending: false,
      isStop: false,
      labelKey: 'recording.start',
    })
    expect(recordingVerbState(null, false, false, 'recording.schedule')).toEqual({
      isPending: false,
      isStop: false,
      labelKey: 'recording.schedule',
    })
    // An explicitly undefined start label falls back to recording.start,
    // as the fields' optional `recordingStartLabelKey` accessor requires.
    expect(recordingVerbState(null, false, false, undefined).labelKey).toBe('recording.start')
  })

  it('stops a live recording with recording.stop, an armed schedule with recording.stopScheduled', () => {
    expect(recordingVerbState(null, true, false)).toEqual({
      isPending: false,
      isStop: true,
      labelKey: 'recording.stop',
    })
    // Recording wins the stop label when both flags are set.
    expect(recordingVerbState(null, true, true).labelKey).toBe('recording.stop')
    expect(recordingVerbState(null, false, true)).toEqual({
      isPending: false,
      isStop: true,
      labelKey: 'recording.stopScheduled',
    })
  })

  it('pending actions override the start/stop labels, whatever the flags say', () => {
    expect(recordingVerbState('start', false, false, 'recording.schedule')).toEqual({
      isPending: true,
      isStop: false,
      labelKey: 'recording.starting',
    })
    expect(recordingVerbState('start', true, false)).toEqual({
      isPending: true,
      isStop: false,
      labelKey: 'recording.starting',
    })
    expect(recordingVerbState('stop', true, false)).toEqual({
      isPending: true,
      isStop: true,
      labelKey: 'recording.stopping',
    })
    expect(recordingVerbState('stop', false, true, 'recording.schedule')).toEqual({
      isPending: true,
      isStop: true,
      labelKey: 'recording.stopping',
    })
  })
})

describe('intervalVerbState', () => {
  it('derives the interval keys from pending and running state', () => {
    expect(intervalVerbState(null, false)).toEqual({
      isPending: false,
      isStop: false,
      labelKey: 'interval.start',
    })
    expect(intervalVerbState(null, true)).toEqual({
      isPending: false,
      isStop: true,
      labelKey: 'interval.stop',
    })
    expect(intervalVerbState('start', false)).toEqual({
      isPending: true,
      isStop: false,
      labelKey: 'interval.starting',
    })
    expect(intervalVerbState('stop', true)).toEqual({
      isPending: true,
      isStop: true,
      labelKey: 'interval.stopping',
    })
  })
})
