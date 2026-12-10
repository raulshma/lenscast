import { For } from 'solid-js'
import { Dynamic } from 'solid-js/web'
import type { AllSettings, CameraSettings, DeviceStatus } from '../../../../../types'
import { t } from '../../../../../lib/i18n'
import { Panel } from '../../../ui'
import { SettingItem, useInspectorReadOnly } from '../../../ui/SettingItem'
import { createDeterrence } from '../../../../../hooks/createDeterrence'
import type { ControlFieldProps } from './fields'
import { CONTROL_FIELDS } from '../../live/controlItemCatalog'
import { inspectorSection } from '../../live/inspectorRegistry'

interface Props {
  settings: () => AllSettings | null
  /** Device ranges (EV/ISO); absent on hosts that have no status to hand over. */
  status?: () => DeviceStatus | null
  updateCamera: (patch: Partial<CameraSettings>) => void
}

/**
 * Exposure compensation / ISO / exposure time. The rows are the shared
 * fields (`cards/fields.tsx`) in the exposure section's registry order —
 * the same components a custom section renders, with the device's live
 * ranges winning over the old hardcoded panel bounds (see the divergence
 * note in fields.tsx).
 */
export default function ExposurePanel(props: Props) {
  const readOnly = useInspectorReadOnly()
  // No panel-side writer guard: every write goes through a registry field,
  // whose `useFields.updateCamera` already blocks on read-only (and on an
  // unhydrated camera) — the fields layer is the one guard here.
  // One required deterrence bundle per host (registry props); this section's ids never resolve to a deterrence field.
  const fieldProps: ControlFieldProps = {
    settings: props.settings,
    status: props.status ?? (() => null),
    deterrence: createDeterrence({ status: props.status ?? (() => null), readOnly }),
    updateCamera: props.updateCamera,
    readOnly,
    variant: 'builtin',
  }
  const itemIds = inspectorSection('exposure')!.itemIds

  return (
    <Panel title={t('exposure.title')}>
      <For each={itemIds}>
        {(id) => (
          <SettingItem id={id}>
            <Dynamic component={CONTROL_FIELDS[id]} {...fieldProps} />
          </SettingItem>
        )}
      </For>
    </Panel>
  )
}
