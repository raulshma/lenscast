import { Show } from 'solid-js'
import type { RecordingConfig } from '../../../../../types'
import { recordingVerbState, type PendingAction } from '../../../../../lib/recordingSettle'
import { createRecordingScheduleStart } from '../../../../../hooks/createRecordingScheduleStart'
import { API_DEFAULTS } from '../../../../../api/defaults'
import { formatTime, t } from '../../../../../lib/i18n'
import { Panel, SliderField, Field, TextInput, Badge, Led } from '../../../ui'
import { SettingItem, useGuardedWriter } from '../../../ui/SettingItem'
import { RecordingAudioField, RecordingQualityField, RecordingStartStopField } from './fields'

interface Props {
  recordingConfig: () => RecordingConfig
  setRecordingConfig: (v: RecordingConfig) => void
  isRecording: () => boolean
  isScheduled: () => boolean
  scheduledStartTimeMs: () => number | null
  recordingPending?: () => PendingAction | null
  recordingTimer: { formatElapsed: () => string }
  handleStartRecording: () => void
  handleStopRecording: () => void
}

/**
 * Manual recording, ported from the classic RecordingCard onto the kit with
 * every binding unchanged: the include-audio toggle, quality select,
 * duration/repeat sliders (0 = ∞ / none), the schedule-time draft, and the
 * start/stop choreography that materializes the picked time (rolling to
 * tomorrow when it already passed today) into startTimeMs at start.
 */
export default function RecordingPanel(props: Props) {
  // One guard layer per write path: the sliders below write directly, so
  // they take the guarded writer; the audio/quality fields guard their own
  // `setRecordingConfig` in fields.tsx (`useRecordingConfig`, over the
  // `readOnly` prop), so they take the raw writer. The start choreography
  // takes the raw writer too: the hook's own `readOnly` gate (passed below)
  // is the single layer for that path — its `handleStartAction` returns
  // before any write, and it writes only through `deps.setConfig` there.
  const { readOnly, guarded: setConfig } = useGuardedWriter(() => props.setRecordingConfig)
  const cfg = () => props.recordingConfig()
  const { scheduleTimeStr, setScheduleTimeStr, recordingStartLabelKey, handleStartAction } =
    createRecordingScheduleStart({
      cfg,
      // Raw writer: the hook's `readOnly` gate below is the one guard
      // layer for the start path (the guarded `setConfig` above would
      // double-guard it); the sliders keep the guarded writer.
      setConfig: props.setRecordingConfig,
      onStartRecording: () => props.handleStartRecording(),
      readOnly,
    })
  const verb = () => recordingVerbState(
    props.recordingPending?.() ?? null,
    props.isRecording(),
    props.isScheduled(),
    recordingStartLabelKey(),
  )
  const isPending = () => verb().isPending

  return (
    <Panel
      title={t('recording.title')}
      badge={
        <Show
          when={props.isRecording()}
          fallback={
            <Show when={props.isScheduled()}>
              <Badge tone="warning"><Led tone="warn" />{t('recording.badge.scheduled')}</Badge>
            </Show>
          }
        >
          {/* REC is the tally: tone="danger" markup, re-pointed amber by
              .nx-badge-rec (views/cards.css) — on air is never red. */}
          <Badge tone="danger" class="nx-badge-rec"><Led tone="rec" />{t('recording.badge.rec')}</Badge>
        </Show>
      }
    >
      <SettingItem id="recording.status">
      <>
      <Show when={props.isRecording()}>
        <div class="nx-banner nx-banner-rec" role="status" aria-live="polite">
          <Led tone="rec" />
          {t('recording.active', { time: props.recordingTimer.formatElapsed() })}
        </div>
      </Show>

      <Show when={props.isScheduled()}>
        <div class="nx-banner nx-banner-warning" role="status" aria-live="polite">
          {t('recording.scheduledFor', {
            time: props.scheduledStartTimeMs()
              ? formatTime(props.scheduledStartTimeMs()!, { hour: '2-digit', minute: '2-digit' })
              : '...',
          })}
        </div>
      </Show>
      </>
      </SettingItem>

      <SettingItem id="recording.audio">
        <RecordingAudioField
          recordingConfig={props.recordingConfig}
          setRecordingConfig={props.setRecordingConfig}
          isRecording={props.isRecording}
          recordingPending={props.recordingPending}
          readOnly={readOnly}
          variant="builtin"
        />
      </SettingItem>

      <SettingItem id="recording.quality">
        <RecordingQualityField
          recordingConfig={props.recordingConfig}
          setRecordingConfig={props.setRecordingConfig}
          isRecording={props.isRecording}
          recordingPending={props.recordingPending}
          readOnly={readOnly}
          variant="builtin"
        />
      </SettingItem>

      <SettingItem id="recording.duration">
      <>
      {/* Duration */}
      <SliderField
        label={t('recording.duration')}
        display={cfg().durationSeconds === 0 ? '∞' : `${cfg().durationSeconds}s`}
        min={API_DEFAULTS.recordingDurationMinSeconds}
        max={API_DEFAULTS.recordingDurationMaxSeconds}
        value={cfg().durationSeconds}
        disabled={props.isRecording() || isPending() || readOnly()}
        onChange={(v) => setConfig({ ...cfg(), durationSeconds: v })}
      />

      {/* Repeat Interval */}
      <SliderField
        label={t('recording.repeat')}
        display={cfg().repeatIntervalSeconds === 0 ? t('recording.none') : `${cfg().repeatIntervalSeconds}s`}
        min={API_DEFAULTS.recordingRepeatIntervalMinSeconds}
        max={API_DEFAULTS.recordingRepeatIntervalMaxSeconds}
        value={cfg().repeatIntervalSeconds}
        disabled={props.isRecording() || props.isScheduled() || isPending() || readOnly()}
        onChange={(v) => setConfig({ ...cfg(), repeatIntervalSeconds: v })}
      />

      {/* Schedule Time */}
      <Field label={t('recording.scheduleTime')}>
        <TextInput
          type="time"
          value={scheduleTimeStr()}
          disabled={props.isRecording() || props.isScheduled() || isPending() || readOnly()}
          onInput={setScheduleTimeStr}
          ariaLabel={t('recording.scheduleTime')}
        />
      </Field>
      </>
      </SettingItem>

      <SettingItem id="recording.start-stop">
      {/* Start/Stop — the start verb rides a quiet outline key: the
          Scheduled rack pairs it with interval capture, and a rack with
          two competing verbs has no one primary (the labels say it). The
          schedule draft above stays this panel's: the field's start label
          and start choreography are handed in from here. */}
      <RecordingStartStopField
        recordingPending={props.recordingPending}
        isRecording={props.isRecording}
        isScheduled={props.isScheduled}
        recordingStartLabelKey={recordingStartLabelKey}
        onStartRecording={handleStartAction}
        onStopRecording={props.handleStopRecording}
        readOnly={readOnly}
        variant="builtin"
      />
      </SettingItem>
    </Panel>
  )
}
