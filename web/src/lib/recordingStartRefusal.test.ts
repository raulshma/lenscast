import { describe, expect, it } from 'vitest'
import {
  RECORDING_START_REASON_ACTIVE,
  RECORDING_START_REASON_DENIED,
  RECORDING_START_REASON_FINALIZING,
  recordingStartRefusalDisplay,
} from './recordingStartRefusal'

// Issue #31: the typed recording-start refusal maps each device reason to a
// localized key — with the device hint as the fallback for reasons the
// dashboard does not know yet.
describe('recordingStartRefusalDisplay', () => {
  it('maps every known reason to its localized key', () => {
    expect(recordingStartRefusalDisplay({ success: false, reason: RECORDING_START_REASON_ACTIVE, hint: 'device text' })).toEqual({
      messageKey: 'recording.startDenied.active',
    })
    expect(recordingStartRefusalDisplay({ success: false, reason: RECORDING_START_REASON_FINALIZING })).toEqual({
      messageKey: 'recording.startDenied.finalizing',
    })
    expect(recordingStartRefusalDisplay({ success: false, reason: RECORDING_START_REASON_DENIED })).toEqual({
      messageKey: 'recording.startDenied.blocked',
    })
  })

  it('falls back to the device hint for an unknown reason', () => {
    expect(recordingStartRefusalDisplay({ success: false, reason: 'something_new', hint: 'device text' })).toEqual({
      deviceHint: 'device text',
    })
  })

  it('falls back to the generic key when no reason and no hint ride the refusal', () => {
    // A server without the typed vocabulary, or a refusal that lost both: the
    // dashboard still says the start was not taken.
    expect(recordingStartRefusalDisplay({ success: false })).toEqual({
      messageKey: 'recording.startDenied.generic',
    })
  })
})
