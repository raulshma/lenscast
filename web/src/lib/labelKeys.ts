import type { MaskingType, OverlayPosition, PhotoAspectRatio, PhotoResolution, RecordingQuality } from '../types'
import type { MessageKey } from '../i18n/en'
import type { H264BadgeProfileId } from '../video/h264Tuning'

// The non-camera wire→i18n label-key maps every streaming/recording surface
// shares (classic cards and next panels alike): overlay position, masking
// type, recording quality and the still-photo resolution/aspect options
// (streaming-settings fields, not camera-capture controls). One source so
// a renamed wire value or catalog key lands everywhere at once — the
// camera-capture maps live in ./cameraLabels beside this file.

/** Wire value → i18n key for the overlay-position options. */
export const POS_KEYS: Record<OverlayPosition, MessageKey> = {
  TOP_LEFT: 'option.pos.topLeft',
  TOP_RIGHT: 'option.pos.topRight',
  BOTTOM_LEFT: 'option.pos.bottomLeft',
  BOTTOM_RIGHT: 'option.pos.bottomRight',
}

/** Wire value → i18n key for the masking-type options. */
export const MASK_KEYS: Record<MaskingType, MessageKey> = {
  BLACKOUT: 'option.mask.blackout',
  PIXELATE: 'option.mask.pixelate',
  BLUR: 'option.mask.blur',
}

/** Wire value → i18n key for the recording-quality options. */
export const QUALITY_KEYS: Record<RecordingQuality, MessageKey> = {
  HIGH: 'option.quality.high',
  MEDIUM: 'option.quality.medium',
  LOW: 'option.quality.low',
}

/** H.264 tuning profile → i18n key: the one map the header badge and the
 *  benchmark result both read (candidate ids are a subset of badge ids). */
export const H264_PROFILE_KEYS: Record<H264BadgeProfileId, MessageKey> = {
  low: 'preview.h264LowLatency',
  balanced: 'preview.h264Balanced',
  steady: 'preview.h264Steady',
  custom: 'preview.h264Custom',
}

/** Wire value → i18n key for the still-photo resolution options. */
export const PHOTO_RESOLUTION_KEYS: Record<PhotoResolution, MessageKey> = {
  MAX: 'photoCapture.resolutionMax',
  MATCH_STREAM: 'photoCapture.resolutionMatchStream',
}

/** Wire value → i18n key for the still-photo aspect-ratio options. */
export const PHOTO_ASPECT_KEYS: Record<PhotoAspectRatio, MessageKey> = {
  R16_9: 'photoCapture.aspect16_9',
  R4_3: 'photoCapture.aspect4_3',
}
