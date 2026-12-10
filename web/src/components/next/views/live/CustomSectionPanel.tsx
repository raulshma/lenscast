import { createMemo, For, Show } from 'solid-js'
import { Dynamic } from 'solid-js/web'
import type { NextState } from '../../NextState'
import type { AllSettings, CameraSettings, RecordingConfig } from '../../../../types'
import { t } from '../../../../lib/i18n'
import { createDeterrence } from '../../../../hooks/createDeterrence'
import { startMaskEdit } from '../../../../lib/maskEditStore'
import { Panel } from '../../ui'
import { SettingItem } from '../../ui/SettingItem'
import type { ControlFieldProps } from '../system/cards/fields'
import { CONTROL_FIELDS, controlItem } from './controlItemCatalog'

export interface CustomSectionPanelProps {
  state: NextState
  itemIds: readonly string[]
  readOnly?: boolean
}

/**
 * The beta inspector's ordered, user-pinned controls. Every row resolves
 * through the catalog (`controlItemCatalog`) to the one field component its
 * builtin panel also renders (`cards/fields.tsx`, via `CONTROL_FIELDS`) —
 * this surface owns no control logic, settings copy, timers, or save
 * pipeline, only the state bundle it hands the fields. Adding a setting is
 * one field + one `CONTROL_FIELDS` entry; the registry-completeness test
 * pins the ids together.
 */
export default function CustomSectionPanel(props: CustomSectionPanelProps) {
  const state = props.state
  const itemIds = createMemo(() => props.itemIds.filter((id) => controlItem(id)?.custom === true))

  const locked = () => props.readOnly === true || state.isViewer()
  const settings = () => state.settings()

  // One deterrence bundle per host (one status-mirror effect), handed to
  // whichever of the siren/torch/test-alert fields are pinned; the fields
  // themselves are presentational over it.
  const deterrence = createDeterrence({ status: state.status, readOnly: locked })

  const fieldProps: ControlFieldProps = {
    settings: state.settings,
    status: state.status,
    readOnly: locked,
    deterrence,
    variant: 'custom',
    updateCamera: (patch: Partial<CameraSettings>) => {
      if (locked() || settings()?.camera == null) return
      state.updateCamera(patch)
    },
    updateStreamingAndSave: (patch: Partial<AllSettings['streaming']>) => {
      if (locked() || settings()?.streaming == null) return
      state.updateStreamingAndSave(patch)
    },
    updateStreamingDebounced: (patch: Partial<AllSettings['streaming']>) => {
      if (locked() || settings()?.streaming == null) return
      state.updateStreamingDebounced(patch)
    },
    recordingConfig: state.recordingConfig,
    setRecordingConfig: (value: RecordingConfig) => {
      if (!locked()) state.setRecordingConfig(value)
    },
    isRecording: state.isRecording,
    isScheduled: state.isScheduled,
    recordingPending: state.recordingPending,
    onStartRecording: () => {
      // A custom start has no schedule field; do not inherit a stale schedule
      // selected in another recording surface.
      state.setRecordingConfig({ ...state.recordingConfig(), startTimeMs: null })
      state.handleStartRecording()
    },
    onStopRecording: () => state.handleStopRecording(),
    intervalRunning: state.intervalRunning,
    intervalCompleted: state.intervalCompleted,
    intervalPending: state.intervalPending,
    onStartIntervalCapture: () => state.handleStartIntervalCapture(),
    onStopIntervalCapture: () => state.handleStopIntervalCapture(),
    captureMsg: state.captureMsg,
    onCapture: () => state.handleCapture(),
    onEditMasking: () => startMaskEdit(),
  }

  return (
    <Panel>
      <Show when={locked()}>
        <div class="nx-banner nx-banner-neutral" role="status">{t('cam.adminHint')}</div>
      </Show>
      <For each={itemIds()}>
        {(id) => (
          <SettingItem id={id}>
            <div data-control-item={id}>
              <Dynamic component={CONTROL_FIELDS[id]} {...fieldProps} />
            </div>
          </SettingItem>
        )}
      </For>
    </Panel>
  )
}
