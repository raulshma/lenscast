import { Show, createSignal } from 'solid-js'
import SettingsCard from './SettingsCard'
import StatusChip from './StatusChip'
import type { RecordingConfig, RecordingQuality } from '../types'
import { pendingVerbState, scheduledStartMs, type PendingAction } from '../lib/recordingSettle'
import { RECORDING_QUALITY_LABELS } from '../types'
import { API_DEFAULTS } from '../api/defaults'
import { formatTime, t } from '../lib/i18n'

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

export default function RecordingCard(props: Props) {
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

  const handleStartAction = () => {
    const timeStr = scheduleTimeStr()
    if (timeStr) {
      // Shared HH:mm materialization (lib/recordingSettle's
      // scheduledStartMs, mirroring Kotlin's scheduledStartFor).
      props.setRecordingConfig({ ...cfg(), startTimeMs: scheduledStartMs(timeStr, Date.now()) })
    } else {
      props.setRecordingConfig({ ...cfg(), startTimeMs: null })
    }
    props.handleStartRecording()
  }

  return (
    <SettingsCard
      icon={
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.5">
          <circle cx="12" cy="12" r="10" />
          <circle cx="12" cy="12" r="4" fill="currentColor" opacity="0.3" />
        </svg>
      }
      title={t('recording.title')}
      badge={
        <Show
          when={props.isRecording()}
          fallback={
            <Show when={props.isScheduled()}>
              <StatusChip tone="warning" label={t('recording.badge.scheduled')} />
            </Show>
          }
        >
          <StatusChip tone="danger" label={t('recording.badge.rec')} pulse />
        </Show>
      }
    >
      <Show when={props.isRecording()}>
        <div class="status-banner status-banner-danger">
          <span class="recording-dot" />
          {t('recording.active', { time: props.recordingTimer.formatElapsed() })}
        </div>
      </Show>

      <Show when={props.isScheduled()}>
        <div class="status-banner status-banner-warning">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" style={{ "flex-shrink": 0, width: '16px', height: '16px' }}>
            <circle cx="12" cy="12" r="10" />
            <path d="M12 6v6l4 2" />
          </svg>
          {t('recording.scheduledFor', {
            time: props.scheduledStartTimeMs()
              ? formatTime(props.scheduledStartTimeMs()!, { hour: '2-digit', minute: '2-digit' })
              : '...',
          })}
        </div>
      </Show>

      {/* Include Audio */}
      <div class="field-group">
        <div class="field-row field-row-toggle">
          <span class="field-label">{t('recording.audio')}</span>
          <label class="toggle-switch" for="recording-audio-toggle">
            <input
              id="recording-audio-toggle"
              type="checkbox"
              checked={cfg().includeAudio}
              onChange={() => props.setRecordingConfig({ ...cfg(), includeAudio: !cfg().includeAudio })}
              disabled={props.isRecording() || isPending()}
            />
            <span class="toggle-slider" />
          </label>
        </div>
      </div>

      {/* Quality */}
      <div class="field-group">
        <div class="field-row">
          <span class="field-label">{t('recording.quality')}</span>
        </div>
        <select
          id="recording-quality-select"
          class="field-select field-select-full"
          value={cfg().quality}
          onChange={(e) => props.setRecordingConfig({ ...cfg(), quality: e.currentTarget.value as RecordingQuality })}
          disabled={props.isRecording() || isPending()}
        >
          {Object.keys(RECORDING_QUALITY_LABELS).map((k) => (
            <option value={k}>{t(QUALITY_KEYS[k as RecordingQuality])}</option>
          ))}
        </select>
      </div>

      {/* Duration */}
      <div class="field-group">
        <div class="field-row">
          <span class="field-label">{t('recording.duration')}</span>
          <span class="field-value">
            {cfg().durationSeconds === 0 ? '∞' : `${cfg().durationSeconds}s`}
          </span>
        </div>
        <input
          id="recording-duration-slider"
          type="range"
          class="custom-range"
          min={API_DEFAULTS.recordingDurationMinSeconds}
          max={API_DEFAULTS.recordingDurationMaxSeconds}
          value={cfg().durationSeconds}
          onInput={(e) => props.setRecordingConfig({ ...cfg(), durationSeconds: parseInt(e.currentTarget.value) })}
          disabled={props.isRecording() || isPending()}
        />
      </div>

      {/* Repeat Interval */}
      <div class="field-group">
        <div class="field-row">
          <span class="field-label">{t('recording.repeat')}</span>
          <span class="field-value">
            {cfg().repeatIntervalSeconds === 0 ? t('recording.none') : `${cfg().repeatIntervalSeconds}s`}
          </span>
        </div>
        <input
          id="recording-repeat-slider"
          type="range"
          class="custom-range"
          min={API_DEFAULTS.recordingRepeatIntervalMinSeconds}
          max={API_DEFAULTS.recordingRepeatIntervalMaxSeconds}
          value={cfg().repeatIntervalSeconds}
          onInput={(e) => props.setRecordingConfig({ ...cfg(), repeatIntervalSeconds: parseInt(e.currentTarget.value) })}
          disabled={props.isRecording() || props.isScheduled() || isPending()}
        />
      </div>

      {/* Schedule Time */}
      <div class="field-group">
        <div class="field-row">
          <span class="field-label">{t('recording.scheduleTime')}</span>
        </div>
        <input
          id="recording-schedule-time"
          type="time"
          class="field-input field-select-full"
          style={{ width: '100%' }}
          value={scheduleTimeStr()}
          onInput={(e) => setScheduleTimeStr(e.currentTarget.value)}
          disabled={props.isRecording() || props.isScheduled() || isPending()}
        />
      </div>

      {/* Start/Stop */}
      <div class="card-action">
        {verb().isStop ? (
          <button
            id="stop-recording-btn"
            class="card-btn card-btn-danger"
            disabled={isPending()}
            onClick={() => { if (!isPending()) props.handleStopRecording() }}
          >
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
              <rect x="6" y="6" width="12" height="12" rx="2" />
            </svg>
            {t(verb().labelKey)}
          </button>
        ) : (
          <button
            id="start-recording-btn"
            class="card-btn card-btn-primary"
            disabled={isPending()}
            onClick={() => { if (!isPending()) handleStartAction() }}
          >
            <span class="rec-dot-icon" />
            {t(verb().labelKey)}
          </button>
        )}
      </div>
    </SettingsCard>
  )
}
