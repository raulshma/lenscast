import { describe, expect, it } from 'vitest'
import { pendingVerbState, settleIntervalStatus, settleRecordingStatus } from './recordingSettle'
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

describe('pendingVerbState', () => {
  const KEYS = {
    start: 'recording.start',
    starting: 'recording.starting',
    stop: 'recording.stop',
    stopping: 'recording.stopping',
  }

  it('derives disabled polarity and label key for idle, active, and pending actions', () => {
    expect(pendingVerbState(null, false, KEYS)).toEqual({ isPending: false, isStop: false, labelKey: KEYS.start })
    expect(pendingVerbState(null, true, KEYS)).toEqual({ isPending: false, isStop: true, labelKey: KEYS.stop })
    expect(pendingVerbState('start', false, KEYS)).toEqual({ isPending: true, isStop: false, labelKey: KEYS.starting })
    expect(pendingVerbState('stop', true, KEYS)).toEqual({ isPending: true, isStop: true, labelKey: KEYS.stopping })
  })
})
