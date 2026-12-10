import SettingsCard from './SettingsCard'
import type { AllSettings, CameraSettings } from '../types'
import { API_DEFAULTS } from '../api/defaults'
import { DEFAULT_EV_RANGE } from '../lib/cameraControlsPolicy'
import { t } from '../lib/i18n'

interface Props {
  settings: () => AllSettings | null
  updateCamera: (patch: Partial<CameraSettings>) => void
}

export default function ExposureCard(props: Props) {
  const s = () => props.settings()

  return (
    <SettingsCard
      icon={
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.5">
          <circle cx="12" cy="12" r="10" />
          <path d="M12 2v20M2 12h20" />
          <path d="M12 7v10M7 12h10" opacity="0.4" />
        </svg>
      }
      title={t('exposure.title')}
    >
      {/* Exposure Compensation */}
      <div class="field-group">
        <div class="field-row">
          <span class="field-label">{t('exposure.compensation')}</span>
          <span class="field-value">{s()?.camera?.exposureCompensation ?? API_DEFAULTS.cameraExposureCompensation}</span>
        </div>
        <input
          id="exposure-comp-slider"
          type="range"
          class="custom-range"
          min={DEFAULT_EV_RANGE.min}
          max={DEFAULT_EV_RANGE.max}
          value={s()?.camera?.exposureCompensation ?? API_DEFAULTS.cameraExposureCompensation}
          onInput={(e) => props.updateCamera({ exposureCompensation: parseFloat(e.currentTarget.value) })}
        />
      </div>

      {/* ISO */}
      <div class="field-group">
        <div class="field-row">
          <span class="field-label">{t('exposure.iso')}</span>
        </div>
        <div class="field-inline">
          <select
            id="iso-mode-select"
            class="field-select"
            value={s()?.camera?.iso == null ? 'auto' : 'manual'}
            onChange={(e) => {
              if (e.currentTarget.value === 'auto') {
                props.updateCamera({ iso: null })
              } else {
                props.updateCamera({ iso: s()?.camera?.iso ?? API_DEFAULTS.cameraIso })
              }
            }}
          >
            <option value="auto">{t('common.auto')}</option>
            <option value="manual">{t('common.manual')}</option>
          </select>
          {s()?.camera?.iso != null && (
            <input
              id="iso-value-input"
              type="number"
              class="field-input field-input-sm"
              value={s()?.camera?.iso ?? ''}
              min={API_DEFAULTS.cameraIsoMin}
              max={API_DEFAULTS.cameraIsoMax}
              onChange={(e) => props.updateCamera({ iso: parseInt(e.currentTarget.value) || null })}
            />
          )}
        </div>
      </div>

      {/* Exposure Time */}
      <div class="field-group">
        <div class="field-row">
          <span class="field-label">{t('exposure.time')}</span>
        </div>
        <div class="field-inline">
          <select
            id="exposure-time-mode"
            class="field-select"
            value={s()?.camera?.exposureTime == null ? 'auto' : 'manual'}
            onChange={(e) => {
              if (e.currentTarget.value === 'auto') {
                props.updateCamera({ exposureTime: null })
              } else {
                props.updateCamera({ exposureTime: s()?.camera?.exposureTime ?? API_DEFAULTS.cameraExposureTime })
              }
            }}
          >
            <option value="auto">{t('common.auto')}</option>
            <option value="manual">{t('common.manual')}</option>
          </select>
          {s()?.camera?.exposureTime != null && (
            <input
              id="exposure-time-input"
              type="number"
              class="field-input field-input-sm"
              value={s()?.camera?.exposureTime ?? ''}
              min={API_DEFAULTS.cameraExposureTimeMinMs * 1_000_000}
              max={API_DEFAULTS.cameraExposureTimeMaxMs * 1_000_000}
              step={1000000}
              placeholder="ns"
              onChange={(e) => props.updateCamera({ exposureTime: parseInt(e.currentTarget.value) || null })}
            />
          )}
        </div>
        {s()?.camera?.exposureTime != null && (
          <span class="field-hint">
            {(s()!.camera.exposureTime! / 1_000_000).toFixed(1)}ms ({(s()!.camera.exposureTime! / 1_000_000_000).toFixed(3)}s)
          </span>
        )}
      </div>
    </SettingsCard>
  )
}
