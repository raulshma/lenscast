import type { RecordingFailure } from '../types'
import type { MessageKey } from '../i18n/en'

// Late recording failures (after POST /api/recording/start already answered
// success, or from an async schedule/repeat) ride GET /api/recording/status as
// `lastFailure`. Pure key-level logic here — the caller translates the key
// through t() so the message localizes like every other string.

/** The service received the start (or an async launch failed) before recording went live. */
export const RECORDING_FAILURE_REASON_START_FAILED = 'start_failed'

/** CameraX finalized the recording with an error or wrote no output. */
export const RECORDING_FAILURE_REASON_RECORDING_ERROR = 'recording_error'

/** The service was busy and dropped the incoming start intent. */
export const RECORDING_FAILURE_REASON_START_DROPPED = 'start_dropped'

/** Android refused foreground service promotion (typically a background start). */
export const RECORDING_FAILURE_DETAIL_FOREGROUND_REFUSED = 'foreground_start_refused'

/**
 * The late failure's display decision: a localized message key for every
 * known failure shape (`foreground_start_refused` reuses the existing
 * `recording.startDenied.blocked` sentence).
 */
export function recordingFailureDisplay(failure: RecordingFailure): { messageKey: MessageKey } {
  switch (failure.reason) {
    case RECORDING_FAILURE_REASON_START_FAILED:
      return failure.detail === RECORDING_FAILURE_DETAIL_FOREGROUND_REFUSED
        ? { messageKey: 'recording.startDenied.blocked' }
        : { messageKey: 'recording.failed.start' }
    case RECORDING_FAILURE_REASON_RECORDING_ERROR:
      return { messageKey: 'recording.failed.recording' }
    case RECORDING_FAILURE_REASON_START_DROPPED:
      return { messageKey: 'recording.failed.dropped' }
    default:
      return { messageKey: 'recording.failed.generic' }
  }
}
