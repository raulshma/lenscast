import type { AllSettings, CameraSettings } from '../../../../../types'
import { SCENE_MODE_OPTIONS } from '../../../../../types'
import { API_DEFAULTS } from '../../../../../api/defaults'
import { t } from '../../../../../lib/i18n'
import { Panel, FieldRow, Select } from '../../../ui'
import { SettingItem, useGuardedWriter } from '../../../ui/SettingItem'
import { HdrField, StabilizationField } from './fields'
import { SCENE_KEYS } from '../../../../../lib/cameraLabels'

interface Props {
  settings: () => AllSettings | null
  updateCamera: (patch: Partial<CameraSettings>) => void
}

/**
 * Scene mode (panel-only, not custom-pinnable — see FIELD_EXCLUSIONS),
 * stabilization and HDR as the shared fields. Explicit composition, not the
 * registry order: this panel's scene-first order is its own.
 */
export default function EffectsPanel(props: Props) {
  // One guard layer per write path: the scene select below writes directly,
  // so it takes the guarded writer; the stabilization/HDR fields write
  // through `useFields.updateCamera`, which guards itself, so they take
  // the raw writer.
  const { readOnly, guarded: update } = useGuardedWriter(() => props.updateCamera)
  const s = () => props.settings()
  const fieldProps = {
    settings: props.settings,
    updateCamera: props.updateCamera,
    readOnly,
    variant: 'builtin' as const,
  }

  return (
    <Panel title={t('effects.title')}>
      {/* Scene Mode */}
      <SettingItem id="effects.sceneMode">
      <FieldRow label={t('effects.scene')}>
        <Select
          disabled={readOnly()}
          value={s()?.camera?.sceneMode ?? API_DEFAULTS.cameraSceneMode}
          options={SCENE_MODE_OPTIONS.map((opt) => ({ value: opt.value, label: SCENE_KEYS[opt.value] ? t(SCENE_KEYS[opt.value]) : opt.label }))}
          onChange={(v) => update({ sceneMode: v === '' ? null : v })}
          ariaLabel={t('effects.scene')}
        />
      </FieldRow>
      </SettingItem>

      <SettingItem id="effects.stabilization">
        <StabilizationField {...fieldProps} />
      </SettingItem>

      <SettingItem id="effects.hdr">
        <HdrField {...fieldProps} />
      </SettingItem>
    </Panel>
  )
}
