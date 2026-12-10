import type { MaskingType, OverlayPosition, RecordingQuality } from '../types'

// The non-camera wire→i18n label-key maps every streaming/recording surface
// shares (classic cards and next panels alike): overlay position, masking
// type and recording quality. One source so a renamed wire value or catalog
// key lands everywhere at once — the camera-capture maps live in
// ./cameraLabels beside this file.

/** Wire value → i18n key for the overlay-position options. */
export const POS_KEYS: Record<OverlayPosition, string> = {
  TOP_LEFT: 'option.pos.topLeft',
  TOP_RIGHT: 'option.pos.topRight',
  BOTTOM_LEFT: 'option.pos.bottomLeft',
  BOTTOM_RIGHT: 'option.pos.bottomRight',
}

/** Wire value → i18n key for the masking-type options. */
export const MASK_KEYS: Record<MaskingType, string> = {
  BLACKOUT: 'option.mask.blackout',
  PIXELATE: 'option.mask.pixelate',
  BLUR: 'option.mask.blur',
}

/** Wire value → i18n key for the recording-quality options. */
export const QUALITY_KEYS: Record<RecordingQuality, string> = {
  HIGH: 'option.quality.high',
  MEDIUM: 'option.quality.medium',
  LOW: 'option.quality.low',
}
