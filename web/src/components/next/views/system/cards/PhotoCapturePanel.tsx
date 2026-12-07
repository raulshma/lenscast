import type { AllSettings, DeviceStatus, PhotoAspectRatio, PhotoResolution } from '../../../../../types'
import { API_DEFAULTS } from '../../../../../api/defaults'
import { t } from '../../../../../lib/i18n'
import { Panel, FieldRow, Select, SliderField, ToggleField } from '../../../ui'
import { SettingItem, useInspectorSection } from '../../../ui/SettingItem'

interface Props {
  settings: () => AllSettings | null
  status: () => DeviceStatus | null
  updateStreamingAndSave: (patch: Partial<AllSettings['streaming']>) => void
  updateStreamingDebounced: (patch: Partial<AllSettings['streaming']>) => void
}

export default function PhotoCapturePanel(props: Props) {
  const inspector = useInspectorSection()
  const readOnly = () => inspector?.readOnly() === true
  const save = (patch: Partial<AllSettings['streaming']>) => {
    if (!readOnly()) props.updateStreamingAndSave(patch)
  }
  const saveDebounced = (patch: Partial<AllSettings['streaming']>) => {
    if (!readOnly()) props.updateStreamingDebounced(patch)
  }

  const st = () => props.settings()?.streaming
  const jpegQuality = () => st()?.photoJpegQuality ?? API_DEFAULTS.photoJpegQuality
  const resolution = () => st()?.photoResolution ?? API_DEFAULTS.photoResolution
  const aspectRatio = () => st()?.photoAspectRatio ?? API_DEFAULTS.photoAspectRatio
  const maximizeQuality = () => st()?.photoMaximizeQuality ?? API_DEFAULTS.photoMaximizeQuality
  const rawEnabled = () => st()?.rawCaptureEnabled ?? API_DEFAULTS.rawCaptureEnabled
  const rawUnsupported = () =>
    rawEnabled() && props.status() != null && props.status()?.rawCaptureSupported === false

  return (
    <Panel title={t('photoCapture.title')}>
      <SettingItem id="photoCapture.resolution">
        <FieldRow label={t('photoCapture.resolution')}>
          <Select
            disabled={readOnly()}
            value={resolution()}
            options={[
              { value: 'MAX', label: t('photoCapture.resolutionMax') },
              { value: 'MATCH_STREAM', label: t('photoCapture.resolutionMatchStream') },
            ]}
            onChange={(v) => save({ photoResolution: v as PhotoResolution })}
            ariaLabel={t('photoCapture.resolution')}
          />
        </FieldRow>
      </SettingItem>

      <SettingItem id="photoCapture.aspectRatio">
        <FieldRow label={t('photoCapture.aspectRatio')}>
          <Select
            disabled={readOnly()}
            value={aspectRatio()}
            options={[
              { value: 'R16_9', label: t('photoCapture.aspect16_9') },
              { value: 'R4_3', label: t('photoCapture.aspect4_3') },
            ]}
            onChange={(v) => save({ photoAspectRatio: v as PhotoAspectRatio })}
            ariaLabel={t('photoCapture.aspectRatio')}
          />
        </FieldRow>
      </SettingItem>

      <SettingItem id="photoCapture.jpegQuality">
        <SliderField
          disabled={readOnly()}
          label={t('photoCapture.jpegQuality')}
          display={`${jpegQuality()}%`}
          min={API_DEFAULTS.photoJpegQualityMin}
          max={API_DEFAULTS.photoJpegQualityMax}
          step={1}
          value={jpegQuality()}
          onChange={(v) => saveDebounced({ photoJpegQuality: v })}
        />
      </SettingItem>

      <SettingItem id="photoCapture.maximizeQuality">
        <ToggleField
          disabled={readOnly()}
          label={t('photoCapture.maximizeQuality')}
          checked={maximizeQuality()}
          onChange={(v) => save({ photoMaximizeQuality: v })}
        />
      </SettingItem>

      <SettingItem id="photoCapture.rawEnabled">
        <ToggleField
          disabled={readOnly()}
          label={t('photoCapture.rawEnabled')}
          checked={rawEnabled()}
          hint={rawUnsupported() ? t('photoCapture.rawUnsupported') : undefined}
          onChange={(v) => save({ rawCaptureEnabled: v })}
        />
      </SettingItem>
    </Panel>
  )
}
