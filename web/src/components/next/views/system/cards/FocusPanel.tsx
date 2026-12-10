import { For } from 'solid-js'
import { Dynamic } from 'solid-js/web'
import type { AllSettings, CameraSettings } from '../../../../../types'
import { t } from '../../../../../lib/i18n'
import { Panel } from '../../../ui'
import { SettingItem, useInspectorSection } from '../../../ui/SettingItem'
import { createDeterrence } from '../../../../../hooks/createDeterrence'
import type { ControlFieldProps } from './fields'
import { CONTROL_FIELDS } from '../../live/controlItemCatalog'
import { inspectorSection } from '../../live/inspectorRegistry'

interface Props {
  settings: () => AllSettings | null
  updateCamera: (patch: Partial<CameraSettings>) => void
}

/** Focus mode + distance, as the shared fields in the focus section's order. */
export default function FocusPanel(props: Props) {
  const inspector = useInspectorSection()
  const readOnly = () => inspector?.readOnly() === true
  const update = (patch: Partial<CameraSettings>) => {
    if (!readOnly()) props.updateCamera(patch)
  }
  // The registry's props carry the required deterrence bundle (one per host);
  // this section's ids never resolve to a deterrence field, so it is inert here.
  const deterrence = createDeterrence({ status: () => null, readOnly })
  const fieldProps: ControlFieldProps = {
    deterrence,
    settings: props.settings,
    updateCamera: update,
    readOnly,
    variant: 'builtin',
  }
  const itemIds = inspectorSection('focus')!.itemIds

  return (
    <Panel title={t('focus.title')}>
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
