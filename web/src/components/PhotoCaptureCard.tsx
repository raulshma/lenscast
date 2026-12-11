import { Show } from 'solid-js'
import SettingsCard from './SettingsCard'
import type { AllSettings, DeviceStatus, PhotoAspectRatio, PhotoResolution } from '../types'
import { API_DEFAULTS } from '../api/defaults'
import { PHOTO_ASPECT_KEYS, PHOTO_RESOLUTION_KEYS } from '../lib/labelKeys'
import { fullSensorCropHint, rawCaptureHint } from '../lib/photoCapture'
import { t } from '../lib/i18n'

interface Props {
  settings: () => AllSettings | null
  status: () => DeviceStatus | null
  updateStreamingAndSave: (patch: Partial<AllSettings['streaming']>) => void
  updateStreamingDebounced: (patch: Partial<AllSettings['streaming']>) => void
}

export default function PhotoCaptureCard(props: Props) {
  const st = () => props.settings()?.streaming
  const jpegQuality = () => st()?.photoJpegQuality ?? API_DEFAULTS.photoJpegQuality
  const resolution = () => st()?.photoResolution ?? API_DEFAULTS.photoResolution
  const aspectRatio = () => st()?.photoAspectRatio ?? API_DEFAULTS.photoAspectRatio
  const maximizeQuality = () => st()?.photoMaximizeQuality ?? API_DEFAULTS.photoMaximizeQuality
  const rawEnabled = () => st()?.rawCaptureEnabled ?? API_DEFAULTS.rawCaptureEnabled
  const rawHint = () => rawCaptureHint(st(), props.status())
  const aspectHint = () => fullSensorCropHint(st())

  return (
    <SettingsCard
      icon={
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.5">
          <path d="M23 19a2 2 0 01-2 2H3a2 2 0 01-2-2V8a2 2 0 012-2h4l2-3h6l2 3h4a2 2 0 012 2z" />
          <circle cx="12" cy="13" r="4" />
        </svg>
      }
      title={t('photoCapture.title')}
    >
      {/* Photo Resolution */}
      <div class="field-group">
        <div class="field-row">
          <span class="field-label">{t('photoCapture.resolution')}</span>
        </div>
        <select
          id="photo-resolution-select"
          class="field-select field-select-full"
          value={resolution()}
          onChange={(e) => props.updateStreamingAndSave({ photoResolution: e.currentTarget.value as PhotoResolution })}
        >
          {Object.keys(PHOTO_RESOLUTION_KEYS).map((k) => (
            <option value={k}>{t(PHOTO_RESOLUTION_KEYS[k as PhotoResolution])}</option>
          ))}
        </select>
      </div>

      {/* Aspect Ratio */}
      <div class="field-group">
        <div class="field-row">
          <span class="field-label">{t('photoCapture.aspectRatio')}</span>
        </div>
        <select
          id="photo-aspect-select"
          class="field-select field-select-full"
          value={aspectRatio()}
          onChange={(e) => props.updateStreamingAndSave({ photoAspectRatio: e.currentTarget.value as PhotoAspectRatio })}
        >
          {Object.keys(PHOTO_ASPECT_KEYS).map((k) => (
            <option value={k}>{t(PHOTO_ASPECT_KEYS[k as PhotoAspectRatio])}</option>
          ))}
        </select>
        <Show when={aspectHint()}>
          <div class="field-hint">{aspectHint()}</div>
        </Show>
      </div>

      {/* JPEG Quality */}
      <div class="field-group">
        <div class="field-row">
          <span class="field-label">{t('photoCapture.jpegQuality')}</span>
          <span class="field-value">{jpegQuality()}%</span>
        </div>
        <input
          id="photo-jpeg-quality-slider"
          type="range"
          class="custom-range"
          min={API_DEFAULTS.photoJpegQualityMin}
          max={API_DEFAULTS.photoJpegQualityMax}
          step={1}
          value={jpegQuality()}
          onInput={(e) => props.updateStreamingDebounced({ photoJpegQuality: parseInt(e.currentTarget.value) })}
        />
      </div>

      {/* Maximize Quality */}
      <div class="field-group">
        <div class="field-row field-row-toggle">
          <span class="field-label">{t('photoCapture.maximizeQuality')}</span>
          <label class="toggle-switch" for="photo-maximize-quality-toggle">
            <input
              id="photo-maximize-quality-toggle"
              type="checkbox"
              checked={maximizeQuality()}
              onChange={() => props.updateStreamingAndSave({ photoMaximizeQuality: !maximizeQuality() })}
            />
            <span class="toggle-slider" />
          </label>
        </div>
      </div>

      {/* RAW+JPEG */}
      <div class="field-group">
        <div class="field-row field-row-toggle">
          <span class="field-label">{t('photoCapture.rawEnabled')}</span>
          <label class="toggle-switch" for="photo-raw-toggle">
            <input
              id="photo-raw-toggle"
              type="checkbox"
              checked={rawEnabled()}
              onChange={() => props.updateStreamingAndSave({ rawCaptureEnabled: !rawEnabled() })}
            />
            <span class="toggle-slider" />
          </label>
        </div>
        <Show when={rawHint()}>
          <div class="field-hint">{rawHint()}</div>
        </Show>
      </div>
    </SettingsCard>
  )
}
