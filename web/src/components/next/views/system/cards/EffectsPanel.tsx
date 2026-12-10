import type { AllSettings, CameraSettings } from '../../../../../types'
import { SCENE_MODE_OPTIONS } from '../../../../../types'
import { API_DEFAULTS } from '../../../../../api/defaults'
import { t } from '../../../../../lib/i18n'
import { Panel, FieldRow, Select } from '../../../ui'
import { SettingItem, useInspectorSection } from '../../../ui/SettingItem'
import { HdrField, StabilizationField } from './fields'

/** Wire value → i18n key for the scene-mode options ('' = Auto). */
const SCENE_KEYS: Record<string, string> = {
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
  const inspector = useInspectorSection()
  const readOnly = () => inspector?.readOnly() === true
  const update = (patch: Partial<CameraSettings>) => {
    if (!readOnly()) props.updateCamera(patch)
  }
  const s = () => props.settings()
  const fieldProps = {
    settings: props.settings,
    updateCamera: update,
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
          options={SCENE_MODE_OPTIONS.map((opt) => ({ value: opt.value, label: t(SCENE_KEYS[opt.value] ?? '') || opt.label }))}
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
