import { API_DEFAULTS } from '../api/defaults'
import type { DeviceStatus, StreamingSettings } from '../types'
import { t } from './i18n'

/** The streaming knobs the photo-capture notes read. */
type PhotoCaptureSettings = Pick<
  StreamingSettings,
  'photoResolution' | 'photoAspectRatio' | 'rawCaptureEnabled' | 'mediaEncryptionEnabled'
>

/**
 * Whether the device has said "no RAW+JPEG". A known false is the only
 * unsupported claim: no status yet, or a status that omits the field (older
 * firmware), is no answer — never "unsupported".
 */
export function rawCaptureUnsupported(status: DeviceStatus | null | undefined): boolean {
  return status?.rawCaptureSupported === false
}

/**
 * The one note under the RAW+JPEG switch, or undefined when there is nothing
 * to say. The camera's refusal wins; otherwise, with capture encryption on,
 * the warning that the encrypted destination keeps only the JPEG and drops
 * the DNG it just captured.
 */
export function rawCaptureHint(
  streaming: Partial<PhotoCaptureSettings> | undefined,
  status: DeviceStatus | null | undefined,
): string | undefined {
  if (!(streaming?.rawCaptureEnabled ?? API_DEFAULTS.rawCaptureEnabled)) return undefined
  if (rawCaptureUnsupported(status)) return t('photoCapture.rawUnsupported')
  if (streaming?.mediaEncryptionEnabled ?? API_DEFAULTS.mediaEncryptionEnabled) {
    return t('photoCapture.rawEncrypted')
  }
  return undefined
}

/**
 * The note under the aspect control, or undefined: "Full sensor" at 16:9 is
 * the sensor's widest crop, not the whole sensor — only 4:3 keeps every row.
 */
export function fullSensorCropHint(
  streaming: Partial<PhotoCaptureSettings> | undefined,
): string | undefined {
  const fullSensor = (streaming?.photoResolution ?? API_DEFAULTS.photoResolution) === 'MAX'
  const wide = (streaming?.photoAspectRatio ?? API_DEFAULTS.photoAspectRatio) === 'R16_9'
  return fullSensor && wide ? t('photoCapture.fullSensorCrop') : undefined
}
