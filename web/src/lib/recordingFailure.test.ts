import { describe, expect, it } from 'vitest'
import {
  RECORDING_FAILURE_DETAIL_FOREGROUND_REFUSED,
  RECORDING_FAILURE_REASON_RECORDING_ERROR,
  RECORDING_FAILURE_REASON_START_DROPPED,
  RECORDING_FAILURE_REASON_START_FAILED,
  recordingFailureDisplay,
} from './recordingFailure'

describe('recordingFailureDisplay', () => {
  it('reuses the blocked start-denied sentence for foreground_start_refused', () => {
    expect(
      recordingFailureDisplay({
        reason: RECORDING_FAILURE_REASON_START_FAILED,
        detail: RECORDING_FAILURE_DETAIL_FOREGROUND_REFUSED,
        atMs: 1000,
      }),
    ).toEqual({ messageKey: 'recording.startDenied.blocked' })
  })

  it('maps each failure reason to its localized key', () => {
    expect(
      recordingFailureDisplay({
        reason: RECORDING_FAILURE_REASON_START_FAILED,
        detail: 'camera_bind_refused',
        atMs: 1001,
      }),
    ).toEqual({ messageKey: 'recording.failed.start' })

    expect(
      recordingFailureDisplay({
        reason: RECORDING_FAILURE_REASON_RECORDING_ERROR,
        detail: 'insufficient_storage',
        atMs: 1002,
      }),
    ).toEqual({ messageKey: 'recording.failed.recording' })

    expect(
      recordingFailureDisplay({
        reason: RECORDING_FAILURE_REASON_START_DROPPED,
        atMs: 1003,
      }),
    ).toEqual({ messageKey: 'recording.failed.dropped' })
  })

  it('falls back to the generic failure key for an unknown reason', () => {
    expect(
      recordingFailureDisplay({
        reason: 'something_new',
        atMs: 1004,
      }),
    ).toEqual({ messageKey: 'recording.failed.generic' })
  })
})
