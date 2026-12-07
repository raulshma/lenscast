import { describe, expect, it } from 'vitest'
import type { DeviceStatus, StreamingSettings } from '../types'
import { t } from './i18n'
import { fullSensorCropHint, rawCaptureHint, rawCaptureUnsupported } from './photoCapture'

type Streaming = Partial<StreamingSettings>

const UNSUPPORTED = t('photoCapture.rawUnsupported')
const ENCRYPTED = t('photoCapture.rawEncrypted')
const CROP = t('photoCapture.fullSensorCrop')

/** A status answer; no argument is the older firmware's answer with the field omitted. */
function status(rawCaptureSupported?: boolean): DeviceStatus {
  return { rawCaptureSupported } as DeviceStatus
}

describe('rawCaptureUnsupported', () => {
  it('is true only for a known false', () => {
    expect(rawCaptureUnsupported(status(false))).toBe(true)
    expect(rawCaptureUnsupported(status(true))).toBe(false)
    // No status yet, or an older firmware that omits the field: no answer.
    expect(rawCaptureUnsupported(null)).toBe(false)
    expect(rawCaptureUnsupported(undefined)).toBe(false)
    expect(rawCaptureUnsupported(status())).toBe(false)
  })
})

describe('rawCaptureHint', () => {
  it('says nothing while RAW+JPEG is off, whatever the device answered', () => {
    expect(rawCaptureHint({ rawCaptureEnabled: false }, status(false))).toBeUndefined()
    expect(rawCaptureHint({ rawCaptureEnabled: false, mediaEncryptionEnabled: true }, status(true))).toBeUndefined()
  })

  it('carries the unsupported notice on a known false', () => {
    expect(rawCaptureHint({ rawCaptureEnabled: true }, status(false))).toBe(UNSUPPORTED)
    // Even with encryption on: the refusal outranks it, there is no DNG to drop.
    expect(rawCaptureHint({ rawCaptureEnabled: true, mediaEncryptionEnabled: true }, status(false))).toBe(UNSUPPORTED)
  })

  it('carries the encrypted-destination warning once RAW and encryption are both on', () => {
    expect(rawCaptureHint({ rawCaptureEnabled: true, mediaEncryptionEnabled: true }, status(true))).toBe(ENCRYPTED)
  })

  it('keeps the encrypted-destination warning while the device has not answered', () => {
    // A JPEG-only outcome either way: the camera folds RAW off, or the
    // encrypted destination drops the DNG.
    expect(rawCaptureHint({ rawCaptureEnabled: true, mediaEncryptionEnabled: true }, null)).toBe(ENCRYPTED)
    expect(rawCaptureHint({ rawCaptureEnabled: true, mediaEncryptionEnabled: true }, status())).toBe(ENCRYPTED)
  })

  it('says nothing for a supported camera without encryption', () => {
    const plain: Streaming = { rawCaptureEnabled: true, mediaEncryptionEnabled: false }
    expect(rawCaptureHint(plain, status(true))).toBeUndefined()
  })

  it('reads the pre-fetch defaults as RAW off', () => {
    expect(rawCaptureHint(undefined, null)).toBeUndefined()
  })
})

describe('fullSensorCropHint', () => {
  it('shows for Full sensor at 16:9 only', () => {
    expect(fullSensorCropHint({ photoResolution: 'MAX', photoAspectRatio: 'R16_9' })).toBe(CROP)
    expect(fullSensorCropHint({ photoResolution: 'MAX', photoAspectRatio: 'R4_3' })).toBeUndefined()
    expect(fullSensorCropHint({ photoResolution: 'MATCH_STREAM', photoAspectRatio: 'R16_9' })).toBeUndefined()
  })

  it('reads the pre-fetch defaults as Full sensor at 16:9', () => {
    expect(fullSensorCropHint(undefined)).toBe(CROP)
  })
})
