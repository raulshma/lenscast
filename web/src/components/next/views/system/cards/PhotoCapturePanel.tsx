import { For } from 'solid-js'
import { Dynamic } from 'solid-js/web'
import type { AllSettings, DeviceStatus } from '../../../../../types'
import { t } from '../../../../../lib/i18n'
import { Panel } from '../../../ui'
import { SettingItem, useInspectorSection } from '../../../ui/SettingItem'
import { createDeterrence } from '../../../../../hooks/createDeterrence'
import type { ControlFieldProps } from './fields'
import { CONTROL_FIELDS } from '../../live/controlItemCatalog'
import { inspectorSection } from '../../live/inspectorRegistry'

interface Props {
  settings: () => AllSettings | null
  status: () => DeviceStatus | null
  updateStreamingAndSave: (patch: Partial<AllSettings['streaming']>) => void
  updateStreamingDebounced: (patch: Partial<AllSettings['streaming']>) => void
}

/** Photo capture settings, as the shared fields in the photo-capture section's order. */
export default function PhotoCapturePanel(props: Props) {
  const inspector = useInspectorSection()
  const readOnly = () => inspector?.readOnly() === true
  const save = (patch: Partial<AllSettings['streaming']>) => {
    if (!readOnly()) props.updateStreamingAndSave(patch)
  }
  const saveDebounced = (patch: Partial<AllSettings['streaming']>) => {
    if (!readOnly()) props.updateStreamingDebounced(patch)
  }
  // One required deterrence bundle per host (registry props); this section's ids never resolve to a deterrence field.
  const fieldProps: ControlFieldProps = {
    settings: props.settings,
    status: props.status,
    deterrence: createDeterrence({ status: props.status, readOnly }),
    updateStreamingAndSave: save,
    updateStreamingDebounced: saveDebounced,
    readOnly,
    variant: 'builtin',
  }
  const itemIds = inspectorSection('photo-capture')!.itemIds

  return (
    <Panel title={t('photoCapture.title')}>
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
