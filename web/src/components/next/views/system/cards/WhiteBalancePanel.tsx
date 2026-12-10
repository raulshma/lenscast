import { For } from 'solid-js'
import { Dynamic } from 'solid-js/web'
import type { AllSettings, CameraSettings } from '../../../../../types'
import { t } from '../../../../../lib/i18n'
import { Panel } from '../../../ui'
import { SettingItem, useInspectorReadOnly } from '../../../ui/SettingItem'
import { createDeterrence } from '../../../../../hooks/createDeterrence'
import type { ControlFieldProps } from './fields'
import { CONTROL_FIELDS } from '../../live/controlItemCatalog'
import { inspectorSection } from '../../live/inspectorRegistry'

interface Props {
  settings: () => AllSettings | null
  updateCamera: (patch: Partial<CameraSettings>) => void
}

/** White-balance preset + temperature, as the shared fields in section order. */
export default function WhiteBalancePanel(props: Props) {
  const readOnly = useInspectorReadOnly()
  // No panel-side writer guard: every write goes through a registry field,
  // whose `useFields.updateCamera` already blocks on read-only (and on an
  // unhydrated camera) — the fields layer is the one guard here.
  // The registry's props carry the required deterrence bundle (one per host);
  // this section's ids never resolve to a deterrence field, so it is inert here.
  const deterrence = createDeterrence({ status: () => null, readOnly })
  const fieldProps: ControlFieldProps = {
    deterrence,
    settings: props.settings,
    updateCamera: props.updateCamera,
    readOnly,
    variant: 'builtin',
  }
  const itemIds = inspectorSection('white-balance')!.itemIds

  return (
    <Panel title={t('wb.title')}>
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
