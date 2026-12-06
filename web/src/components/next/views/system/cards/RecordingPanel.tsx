import { Show, createSignal } from 'solid-js'
import type { RecordingConfig, RecordingQuality } from '../../../../../types'
import { pendingVerbState, type PendingAction } from '../../../../../lib/recordingSettle'
import { RECORDING_QUALITY_LABELS } from '../../../../../types'
import { formatTime, t } from '../../../../../lib/i18n'
import { Panel, ToggleField, SliderField, FieldRow, Field, Select, TextInput, Button, Badge, Led, type SelectOption } from '../../../ui'
import { SettingItem, useInspectorSection } from '../../../ui/SettingItem'

/** Wire value → i18n key for the recording-quality options. */
const QUALITY_KEYS: Record<RecordingQuality, string> = {
  HIGH: 'option.quality.high',
  MEDIUM: 'option.quality.medium',
  LOW: 'option.quality.low',
}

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
  const inspector = useInspectorSection()
  const readOnly = () => inspector?.readOnly() === true
  const setConfig = (value: RecordingConfig) => {
    if (!readOnly()) props.setRecordingConfig(value)
  }
  const cfg = () => props.recordingConfig()
  const [scheduleTimeStr, setScheduleTimeStr] = createSignal('')
  const verb = () => pendingVerbState(
    props.recordingPending?.() ?? null,
    props.isRecording() || props.isScheduled(),
    {
      start: scheduleTimeStr() ? 'recording.schedule' : 'recording.start',
      starting: 'recording.starting',
      stop: props.isRecording() ? 'recording.stop' : 'recording.stopScheduled',
      stopping: 'recording.stopping',
    },
  )
  const isPending = () => verb().isPending
  const verbLabel = () => t(verb().labelKey)

  const qualityOptions = (): SelectOption[] =>
    Object.keys(RECORDING_QUALITY_LABELS).map((k) => ({ value: k, label: t(QUALITY_KEYS[k as RecordingQuality]) }))

  const handleStartAction = () => {
    if (readOnly()) return
    const timeStr = scheduleTimeStr()
    if (timeStr) {
      const now = new Date()
      const [hours, minutes] = timeStr.split(':').map(Number)
      const scheduledTime = new Date()
      scheduledTime.setHours(hours, minutes, 0, 0)
      if (scheduledTime.getTime() <= now.getTime()) {
        scheduledTime.setDate(scheduledTime.getDate() + 1)
      }
      setConfig({ ...cfg(), startTimeMs: scheduledTime.getTime() })
    } else {
      setConfig({ ...cfg(), startTimeMs: null })
    }
    props.handleStartRecording()
  }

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
      <ToggleField
        label={t('recording.audio')}
        checked={cfg().includeAudio}
        disabled={props.isRecording() || isPending() || readOnly()}
        onChange={() => setConfig({ ...cfg(), includeAudio: !cfg().includeAudio })}
      />
      </SettingItem>

      <SettingItem id="recording.quality">
      <FieldRow label={t('recording.quality')}>
        <Select
          value={cfg().quality}
          options={qualityOptions()}
          disabled={props.isRecording() || isPending() || readOnly()}
          onChange={(v) => setConfig({ ...cfg(), quality: v as RecordingQuality })}
          ariaLabel={t('recording.quality')}
        />
      </FieldRow>
      </SettingItem>

      <SettingItem id="recording.duration">
      <>
      {/* Duration */}
      <SliderField
        label={t('recording.duration')}
        display={cfg().durationSeconds === 0 ? '∞' : `${cfg().durationSeconds}s`}
        min={0}
        max={3600}
        value={cfg().durationSeconds}
        disabled={props.isRecording() || isPending() || readOnly()}
        onChange={(v) => setConfig({ ...cfg(), durationSeconds: v })}
      />

      {/* Repeat Interval */}
      <SliderField
        label={t('recording.repeat')}
        display={cfg().repeatIntervalSeconds === 0 ? t('recording.none') : `${cfg().repeatIntervalSeconds}s`}
        min={0}
        max={3600}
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
          two competing verbs has no one primary (the labels say it). */}
      <Button
        variant={verb().isStop ? 'danger' : 'secondary'}
        size="sm"
        disabled={readOnly() || isPending()}
        onClick={() => {
          if (readOnly() || isPending()) return
          if (props.isRecording() || props.isScheduled()) {
            props.handleStopRecording()
          } else {
            handleStartAction()
          }
        }}
        ariaLabel={verbLabel()}
      >
        {verbLabel()}
      </Button>
      </SettingItem>
    </Panel>
  )
}
