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
  /** Device zoom ceiling; absent on hosts that have no status to hand over. */
  status?: () => DeviceStatus | null
  updateCamera: (patch: Partial<CameraSettings>) => void
}

/**
 * Zoom / frame rate / resolution / rotation / orientation lock, as the
 * shared fields in the zoom-frame section's order. The zoom ceiling is the
 * device's published `zoomRange.max` (the old hardcoded 10 is only the
 * pre-status fallback now).
 */
export default function ZoomFramePanel(props: Props) {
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
  const itemIds = inspectorSection('zoom-frame')!.itemIds

  return (
    <Panel title={t('zoomframe.title')}>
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
