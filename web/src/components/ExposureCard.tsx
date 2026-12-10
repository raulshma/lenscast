import SettingsCard from './SettingsCard'
import type { AllSettings, CameraSettings, DeviceStatus } from '../types'
import { API_DEFAULTS } from '../api/defaults'
import {
  clampExposureIndex,
  clampExposureTimeNs,
  clampIso,
  effectiveEvRange,
  EXPOSURE_TIME_MAX_MS,
  EXPOSURE_TIME_MIN_MS,
  exposureTimeMs,
  isoRange,
} from '../lib/cameraControlsPolicy'
import { t } from '../lib/i18n'

interface Props {
  settings: () => AllSettings | null
  /** Device ranges (EV/ISO); absent on hosts that have no status to hand over — fallbacks apply. */
  status?: () => DeviceStatus | null
  updateCamera: (patch: Partial<CameraSettings>) => void
}

export default function ExposureCard(props: Props) {
  const s = () => props.settings()
  // Numeric verdicts are the shared lib ones (fields.tsx consumes the same):
  // EV spans the device range intersected with ±12, ISO clamps to the device
  // isoRange, exposure time clamps to 0.1–500 ms before the ns conversion.
  const evSpan = () => effectiveEvRange(props.status?.() ?? null)
  const evValue = () =>
    clampExposureIndex(s()?.camera?.exposureCompensation ?? API_DEFAULTS.cameraExposureCompensation, evSpan())
  const rangeIso = () => isoRange(props.status?.() ?? null)
  const manualIso = () => {
    const value = s()?.camera?.iso
    return value == null ? API_DEFAULTS.cameraIso : clampIso(value, rangeIso())
  }
  const manualTimeMs = () => exposureTimeMs(s()?.camera?.exposureTime)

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
          <span class="field-value">{evValue()}</span>
        </div>
        <input
          id="exposure-comp-slider"
          type="range"
          class="custom-range"
          min={evSpan().min}
          max={evSpan().max}
          step={1}
          value={evValue()}
          onInput={(e) =>
            props.updateCamera({
              exposureCompensation: clampExposureIndex(parseFloat(e.currentTarget.value), evSpan()),
            })
          }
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
                props.updateCamera({ iso: clampIso(s()?.camera?.iso ?? API_DEFAULTS.cameraIso, rangeIso()) })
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
              value={manualIso()}
              min={rangeIso().min}
              max={rangeIso().max}
              step={1}
              onChange={(e) => {
                if (e.currentTarget.value.trim() === '') {
                  props.updateCamera({ iso: null })
                  return
                }
                const value = Number.parseFloat(e.currentTarget.value)
                if (Number.isFinite(value)) props.updateCamera({ iso: clampIso(value, rangeIso()) })
              }}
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
              value={manualTimeMs()}
              min={EXPOSURE_TIME_MIN_MS}
              max={EXPOSURE_TIME_MAX_MS}
              step={0.1}
              placeholder="ms"
              onChange={(e) => {
                if (e.currentTarget.value.trim() === '') {
                  e.currentTarget.value = String(manualTimeMs())
                  return
                }
                const milliseconds = Number.parseFloat(e.currentTarget.value)
                if (Number.isFinite(milliseconds)) {
                  props.updateCamera({ exposureTime: clampExposureTimeNs(milliseconds) })
                } else {
                  e.currentTarget.value = String(manualTimeMs())
                }
              }}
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
