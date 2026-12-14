import type { RecordingStartResponse } from '../types'
import type { MessageKey } from '../i18n/en'

// The recording-start refusal (issue #31): POST /api/recording/start used to
// answer success for every start, including the ones the device dropped on
// arrival — a start while any recording was live — so the dashboard showed a
// recording that never existed. The device now refuses such a start with a
// typed reason; this module is the reason's display decision. Pure key-level
// logic here — the caller translates the key through t() so the message
// localizes like every other string.

/** A recording is live, or another start is already on its way. */
export const RECORDING_START_REASON_ACTIVE = 'recording_active'

/** The previous recording's stop is on its way, or its drain is reported. */
export const RECORDING_START_REASON_FINALIZING = 'recording_finalizing'

/** The system refused to launch the recording service. */
export const RECORDING_START_REASON_DENIED = 'start_denied'

/**
 * The refusal's display decision: a localized message key for the reasons
 * the dashboard knows, otherwise the device's own hint text (an unknown
 * future reason should still surface verbatim rather than as a generic
 * shrug). `success:true` never reaches this — callers check it first.
 */
export function recordingStartRefusalDisplay(
  result: RecordingStartResponse,
): { messageKey: MessageKey } | { deviceHint: string } {
  switch (result.reason) {
    case RECORDING_START_REASON_ACTIVE:
      return { messageKey: 'recording.startDenied.active' }
    case RECORDING_START_REASON_FINALIZING:
      return { messageKey: 'recording.startDenied.finalizing' }
    case RECORDING_START_REASON_DENIED:
      return { messageKey: 'recording.startDenied.blocked' }
  }
  return result.hint
    ? { deviceHint: result.hint }
    : { messageKey: 'recording.startDenied.generic' }
}
