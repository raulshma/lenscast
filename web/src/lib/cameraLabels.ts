import { t } from './i18n'
import type { MessageKey } from '../i18n/en'
import type { FlashMode, FocusMode, HdrMode, LensInfo, NightVisionMode, WhiteBalance } from '../types'

// The camera labels every camera-control surface shares: lens chip names
// (classic LensSelector, next LensPanel, the camera strip) and the camera
// capture option maps — focus/WB (settings cards, the strip's quick-selects),
// scene/HDR/night-vision/flash (the effects, night-vision and interval-
// capture cards in both skins). One source so a renamed wire value or
// catalog key lands everywhere at once. Non-camera wire→i18n maps (overlay
// position, masking type, recording quality) live in ./labelKeys instead.

export function fmtFocalLength(fl: number): string {
  if (fl <= 0) return ''
  return Number.isInteger(fl) ? `${fl}mm` : `${fl.toFixed(2).replace(/0+$/, '').replace(/\.$/, '')}mm`
}

/**
 * "2x" for whole magnifications, one trimmed decimal otherwise ("2.3x").
 * Language-independent like the focal suffix, so no catalog entry is needed.
 */
export function fmtZoomRatio(ratio: number): string {
  if (!Number.isFinite(ratio) || ratio <= 0) return ''
  const rounded = Math.round(ratio * 10) / 10
  const text = Number.isInteger(rounded) ? `${rounded}` : `${rounded.toFixed(1)}`
  return `${text}x`
}

/**
 * The chip label, localized from the lens's display role — the backend hands
 * down a kind plus zoom ratio and an English base label, and the dashboard
 * builds its own string so the chips follow the dashboard language like the
 * rest of the UI.
 */
export function lensLabel(lens: LensInfo): string {
  const frontVariant = (variant: string) => t('lens.frontVariant', { variant })
  const zoomText = (lens.zoomRatio != null ? fmtZoomRatio(lens.zoomRatio) : '') || fmtFocalLength(lens.focalLength)
  switch (lens.kind) {
    case 'FRONT':
      return t('lens.front')
    case 'BACK':
      return t('lens.back')
    case 'ULTRAWIDE':
      return lens.isFront ? t('lens.frontUltrawide') : t('lens.ultrawide')
    case 'WIDE':
      return t('lens.wide')
    case 'ZOOM':
      return lens.isFront ? frontVariant(zoomText) : zoomText
    case 'FOCAL_MM':
      return lens.isFront ? frontVariant(fmtFocalLength(lens.focalLength)) : fmtFocalLength(lens.focalLength)
    case 'CAMERA_ID':
      return t('lens.cameraId', { id: lens.id })
    default:
      // Older backend without kinds — the English base label.
      return lens.label
  }
}

/** Wire value → i18n key for the focus-mode options (labels live in the catalog). */
export const FOCUS_MODE_I18N_KEYS: Record<FocusMode, MessageKey> = {
  AUTO: 'common.auto',
  MANUAL: 'common.manual',
  MACRO: 'option.macro',
  CONTINUOUS_PICTURE: 'option.focus.contPhoto',
  CONTINUOUS_VIDEO: 'option.focus.contVideo',
}

/** Wire value → i18n key for the white-balance options (labels live in the catalog). */
export const WB_MODE_I18N_KEYS: Record<WhiteBalance, MessageKey> = {
  AUTO: 'common.auto',
  DAYLIGHT: 'option.wb.daylight',
  CLOUDY: 'option.wb.cloudy',
  INDOOR: 'option.wb.indoor',
  FLUORESCENT: 'option.wb.fluorescent',
  MANUAL: 'common.manual',
}

/** Wire value → i18n key for the scene-mode options ('' = Auto). */
export const SCENE_KEYS: Record<string, MessageKey> = {
  '': 'common.auto',
  ACTION: 'option.scene.action',
  BARCODE: 'option.scene.barcode',
  BEACH: 'option.scene.beach',
  CANDLELIGHT: 'option.scene.candlelight',
  FACE_PRIORITY: 'option.scene.facePriority',
  FACE_PRIORITY_LOW_LIGHT: 'option.scene.facePriorityLowLight',
  FIREWORKS: 'option.scene.fireworks',
  HIGH_SPEED_VIDEO: 'option.scene.highSpeedVideo',
  LANDSCAPE: 'option.scene.landscape',
  NIGHT: 'option.scene.night',
  NIGHT_PORTRAIT: 'option.scene.nightPortrait',
  PARTY: 'option.scene.party',
  PORTRAIT: 'option.scene.portrait',
  SNOW: 'option.scene.snow',
  SPORTS: 'option.scene.sports',
  STEADYPHOTO: 'option.scene.steadyPhoto',
  SUNSET: 'option.scene.sunset',
  THEATRE: 'option.scene.theatre',
}

/** Wire value → i18n key for the HDR options. */
export const HDR_KEYS: Record<HdrMode, MessageKey> = {
  OFF: 'common.off',
  ON: 'common.on',
  AUTO: 'common.auto',
}

/** Wire value → i18n key for the night-vision options. */
export const NIGHT_VISION_KEYS: Record<NightVisionMode, MessageKey> = {
  OFF: 'common.off',
  AUTO: 'common.auto',
  ON: 'option.irOn',
}

/** Wire value → i18n key for the flash options. */
export const FLASH_KEYS: Record<FlashMode, MessageKey> = {
  OFF: 'common.off',
  ON: 'common.on',
  AUTO: 'common.auto',
}

/**
 * The strip's white-balance presets: MANUAL needs the Kelvin slider, so it
 * stays a settings-only choice and the strip never offers it.
 */
export const STRIP_WB_PRESETS: readonly WhiteBalance[] = ['AUTO', 'DAYLIGHT', 'CLOUDY', 'INDOOR', 'FLUORESCENT']
