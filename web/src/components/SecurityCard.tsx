import { createSignal, createEffect, For, Show } from 'solid-js'
import type { AllSettings, DeviceStatus, MotionZone } from '../types'
import { API_DEFAULTS } from '../api/defaults'
import { isDayArmed, toggleArmDayMask } from '../armDays'
import SettingsCard from './SettingsCard'
import ToggleRow from './ToggleRow'
import { downloadDetectionModel, sendTestAlert, setSiren, setTorch } from '../api/client'
import { automationDayLabelKey } from '../lib/automation'
import { t } from '../lib/i18n'
import { nextZoneColor, rectPolygonOf, zoneBBoxOf } from '../lib/maskingZonePolicy'
import { newId } from '../lib/ids'

interface Props {
  settings: () => AllSettings | null
  status: () => DeviceStatus | null
  updateStreamingAndSave: (patch: Partial<AllSettings['streaming']>) => void
  updateStreamingDebounced: (patch: Partial<AllSettings['streaming']>) => void
}

const MINUTES_PER_DAY = 1440

function minutesToLabel(minutes: number): string {
  const clamped = Math.min(Math.max(minutes, 0), MINUTES_PER_DAY)
  const h = Math.floor(clamped / 60) % 24
  const m = clamped % 60
  return `${String(h).padStart(2, '0')}:${String(m).padStart(2, '0')}`
}

/**
 * The webhook headers field is free text, but only a JSON object of
 * string→string reaches the wire as headers — anything else degrades to no
 * custom headers server-side. Returns the warning shown while the text does
 * not parse, so the silent drop never comes as a surprise.
 */
function webhookHeadersWarning(value: string | undefined): string {
  const text = value?.trim() ?? ''
  if (!text) return ''
  try {
    const parsed: unknown = JSON.parse(text)
    if (parsed === null || typeof parsed !== 'object' || Array.isArray(parsed)) {
      return t('security.headersNotObject')
    }
    const invalid = Object.values(parsed as Record<string, unknown>).some((v) => typeof v !== 'string')
    return invalid ? t('security.headersNotStrings') : ''
  } catch {
    return t('security.headersInvalid')
  }
}

/**
 * Security camera surface: motion detection (zones + sensitivity + schedule +
 * recording trigger), sound detection, webhook alerting, and the deterrence
 * actions (siren + torch). The zone editor mirrors the privacy-masking card's
 * normalized-rect model; zones are inclusive — motion inside them counts.
 */
export default function SecurityCard(props: Props) {
  const s = () => props.settings()
  const stream = () => s()?.streaming
  const [sirenOn, setSirenOn] = createSignal(false)
  const [sirenBusy, setSirenBusy] = createSignal(false)
  const [torchOn, setTorchOn] = createSignal(false)
  const [torchBusy, setTorchBusy] = createSignal(false)

  // Deterrence truth lives on the device: auto-deterrence (or another tab,
  // or the phone itself) can flip siren/torch without this card's involvement,
  // so every status snapshot re-syncs both mirrors unconditionally. A
  // snapshot that raced an optimistic flip can momentarily revert it; the
  // next snapshot (or the action's own .then) settles the mirror on the
  // device's answer.
  createEffect(() => {
    const device = props.status()
    if (device) {
      setSirenOn(device.sirenActive)
      setTorchOn(device.torchOn)
    }
  })

  // The one busy-guard choreography every action button here shares: a
  // re-entrancy guard, the call, and a finally that always releases.
  function runGuarded(busy: () => boolean, setBusy: (v: boolean) => void, action: () => Promise<unknown>) {
    if (busy()) return
    setBusy(true)
    action()
      .catch(() => {})
      .finally(() => setBusy(false))
  }

  const zones = () => stream()?.motionZones ?? []
  // One reader per toggled setting: the row's `checked`, its flip, and any
  // dependent <Show> all read the same server-or-default value.
  const motionOn = () => stream()?.motionDetectionEnabled ?? API_DEFAULTS.motionDetectionEnabled
  const motionRecordingOn = () => stream()?.motionRecordingEnabled ?? API_DEFAULTS.motionRecordingEnabled
  const armScheduleOn = () => stream()?.motionArmScheduleEnabled ?? API_DEFAULTS.motionArmScheduleEnabled
  const soundOn = () => stream()?.soundDetectionEnabled ?? API_DEFAULTS.soundDetectionEnabled
  const localAlertsOn = () => stream()?.detectionNotificationsEnabled ?? API_DEFAULTS.detectionNotificationsEnabled
  const quietHoursOn = () => stream()?.alertQuietHoursEnabled ?? API_DEFAULTS.alertQuietHoursEnabled
  // Day-of-week arm mask helpers: bit 0 = Monday … bit 6 = Sunday.
  const armDaysMask = () => stream()?.motionArmDaysMask ?? API_DEFAULTS.motionArmDaysMask
  const armedDayCount = () => [0, 1, 2, 3, 4, 5, 6].filter((day) => isDayArmed(armDaysMask(), day)).length

  function toggleArmDay(isoDayIndex: number) {
    const next = toggleArmDayMask(armDaysMask(), isoDayIndex)
    if (next !== armDaysMask()) props.updateStreamingAndSave({ motionArmDaysMask: next })
  }
  const tamperOn = () => stream()?.tamperDetectionEnabled ?? API_DEFAULTS.tamperDetectionEnabled
  const webhookOn = () => stream()?.webhookEnabled ?? API_DEFAULTS.webhookEnabled
  const autoSirenOn = () => stream()?.autoSiren ?? API_DEFAULTS.autoSiren
  const autoTorchOn = () => stream()?.autoTorch ?? API_DEFAULTS.autoTorch
  const mlOn = () => stream()?.mlDetectionEnabled ?? API_DEFAULTS.mlDetectionEnabled
  const mlPersonOn = () => stream()?.mlIncludePerson ?? API_DEFAULTS.mlIncludePerson
  const mlPetsOn = () => stream()?.mlIncludePets ?? API_DEFAULTS.mlIncludePets
  const mlVehiclesOn = () => stream()?.mlIncludeVehicles ?? API_DEFAULTS.mlIncludeVehicles
  const soundRecordingOn = () => stream()?.soundRecordingEnabled ?? API_DEFAULTS.soundRecordingEnabled
  const continuousOn = () => stream()?.continuousRecording ?? API_DEFAULTS.continuousRecording
  // The detection model ships outside the APK; these read the server's
  // response-only model facts and the download button drives the POST route.
  const mlModelState = () => stream()?.mlModelState ?? API_DEFAULTS.mlModelState
  const mlModelProgress = () => stream()?.mlModelProgress ?? API_DEFAULTS.mlModelProgress
  const mlModelError = () => stream()?.mlModelError ?? API_DEFAULTS.mlModelError
  const [modelBusy, setModelBusy] = createSignal(false)
  const [testAlertBusy, setTestAlertBusy] = createSignal(false)
  const [testAlertResult, setTestAlertResult] = createSignal('')

  function sendTestAlertNow() {
    if (testAlertBusy()) return
    setTestAlertBusy(true)
    setTestAlertResult('')
    sendTestAlert()
      .then((result) => {
        setTestAlertResult(
          result.success
            ? result.dispatchedActions.length > 0
              ? t('security.testAlertVia', { channels: result.dispatchedActions.join(', ') })
              : t('security.testAlertNoChannel')
            : t('security.testAlertUnavailable'),
        )
      })
      .catch(() => setTestAlertResult(t('security.testAlertFailed')))
      .finally(() => setTestAlertBusy(false))
  }

  function downloadModel() {
    runGuarded(modelBusy, setModelBusy, () => downloadDetectionModel())
  }

  /**
   * One derived view of the model state: the status text, the download
   * button's label/availability, and whether the failure reason row shows all
   * discriminate the state once, here, so they can never disagree.
   */
  function mlModelView(): {
    status: string
    button: { label: string; disabled: boolean } | null
    showError: boolean
  } {
    if (mlModelState() === 'ready') return { status: t('security.modelReady'), button: null, showError: false }
    if (mlModelState() === 'downloading' || modelBusy()) {
      const p = mlModelProgress()
      return {
        status: p >= 0 ? t('security.modelDownloadingPct', { pct: Math.round(p * 100) }) : t('security.modelDownloading'),
        button: { label: t('security.modelDownloading'), disabled: true },
        showError: mlModelState() === 'failed',
      }
    }
    return mlModelState() === 'failed'
      ? { status: t('security.modelFailed'), button: { label: t('security.modelRetry'), disabled: false }, showError: true }
      : { status: t('security.modelNotDownloaded', { size: API_DEFAULTS.mlModelSizeLabel }), button: { label: t('security.modelDownload'), disabled: false }, showError: false }
  }

  function toggleSiren() {
    const next = !sirenOn()
    runGuarded(sirenBusy, setSirenBusy, () => setSiren(next).then(() => setSirenOn(next)))
  }

  function toggleTorch() {
    const next = !torchOn()
    runGuarded(torchBusy, setTorchBusy, () => setTorch(next).then(() => setTorchOn(next)))
  }

  function addZone() {
    const current = zones()
    const rect = {
      x: 0.1 + 0.05 * (current.length % 4),
      y: 0.1 + 0.05 * (current.length % 3),
      width: 0.25,
      height: 0.25,
    }
    const id = newId()
    const next: MotionZone = {
      id,
      label: t('security.zone', { n: current.length + 1 }),
      enabled: true,
      ...rect,
      polygons: [{ ...rectPolygonOf({ id, ...rect }), id: `${id}#0` }],
      color: nextZoneColor(current),
    }
    props.updateStreamingAndSave({ motionZones: [...current, next] })
  }

  function patchZone(id: string, patch: Partial<MotionZone>) {
    props.updateStreamingAndSave({
      motionZones: zones().map((z) => (z.id === id ? { ...z, ...patch } : z)),
    })
  }

  function removeZone(id: string) {
    props.updateStreamingAndSave({ motionZones: zones().filter((z) => z.id !== id) })
  }

  return (
    <SettingsCard
      icon={
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.5">
          <path d="M12 22s8-4 8-10V5l-8-3-8 3v7c0 6 8 10 8 10z" />
        </svg>
      }
      title={t('security.title')}
    >
      {/* Motion */}
      <div class="field-group">
        <ToggleRow
          id="motion-toggle"
          label={t('security.motion')}
          checked={motionOn()}
          onToggle={() => props.updateStreamingAndSave({ motionDetectionEnabled: !motionOn() })}
        />
      </div>

      <Show when={motionOn()}>
        <div class="field-group">
          <div class="field-row">
            <span class="field-label">{t('security.sensitivity')}</span>
            <span class="field-value">{stream()?.motionSensitivityPercent ?? API_DEFAULTS.motionSensitivityPercent}%</span>
          </div>
          <input
            id="motion-sensitivity-slider"
            type="range"
            class="custom-range"
            min={1}
            max={100}
            step={1}
            value={stream()?.motionSensitivityPercent ?? API_DEFAULTS.motionSensitivityPercent}
            onInput={(e) => props.updateStreamingDebounced({ motionSensitivityPercent: parseInt(e.currentTarget.value) })}
          />
          <div class="field-row">
            <span class="field-label">{t('security.cooldown')}</span>
            <span class="field-value">{stream()?.motionCooldownSeconds ?? API_DEFAULTS.motionCooldownSeconds}s</span>
          </div>
          <input
            id="motion-cooldown-slider"
            type="range"
            class="custom-range"
            min={API_DEFAULTS.detectionCooldownMinSeconds}
            max={API_DEFAULTS.detectionCooldownMaxSeconds}
            step={1}
            value={stream()?.motionCooldownSeconds ?? API_DEFAULTS.motionCooldownSeconds}
            onInput={(e) => props.updateStreamingDebounced({ motionCooldownSeconds: parseInt(e.currentTarget.value) })}
          />
        </div>

        <div class="field-group">
          <ToggleRow
            id="motion-rec-toggle"
            label={t('security.recordOnMotion')}
            checked={motionRecordingOn()}
            onToggle={() => props.updateStreamingAndSave({ motionRecordingEnabled: !motionRecordingOn() })}
          />
          <Show when={motionRecordingOn()}>
            <div class="field-row">
              <span class="field-label">{t('security.preRoll')}</span>
              <span class="field-value">{stream()?.motionPreRollSeconds ?? API_DEFAULTS.motionPreRollSeconds}s</span>
            </div>
            <input
              id="motion-preroll-slider"
              type="range"
              class="custom-range"
              min={0}
              max={15}
              step={1}
              value={stream()?.motionPreRollSeconds ?? API_DEFAULTS.motionPreRollSeconds}
              onInput={(e) => props.updateStreamingDebounced({ motionPreRollSeconds: parseInt(e.currentTarget.value) })}
            />
            <p class="field-hint">{t('security.preRollHint')}</p>
          </Show>
          <div class="field-row">
            <span class="field-label">{t('security.postRoll')}</span>
            <span class="field-value">{stream()?.motionPostRollSeconds ?? API_DEFAULTS.motionPostRollSeconds}s</span>
          </div>
          <input
            id="motion-postroll-slider"
            type="range"
            class="custom-range"
            min={0}
            max={120}
            step={5}
            value={stream()?.motionPostRollSeconds ?? API_DEFAULTS.motionPostRollSeconds}
            onInput={(e) => props.updateStreamingDebounced({ motionPostRollSeconds: parseInt(e.currentTarget.value) })}
          />
        </div>

        {/* Arm schedule */}
        <div class="field-group">
          <ToggleRow
            id="motion-schedule-toggle"
            label={t('security.armSchedule')}
            checked={armScheduleOn()}
            onToggle={() => props.updateStreamingAndSave({ motionArmScheduleEnabled: !armScheduleOn() })}
          />
          <Show when={armScheduleOn()}>
            <div class="field-row">
              <span class="field-label">{t('security.from')}</span>
              <span class="field-value">{minutesToLabel(stream()?.motionArmStartMinute ?? API_DEFAULTS.motionArmStartMinute)}</span>
            </div>
            <input
              id="motion-arm-start"
              type="range"
              class="custom-range"
              min={0}
              max={MINUTES_PER_DAY - 1}
              step={15}
              value={stream()?.motionArmStartMinute ?? API_DEFAULTS.motionArmStartMinute}
              onInput={(e) => props.updateStreamingDebounced({ motionArmStartMinute: parseInt(e.currentTarget.value) })}
            />
            <div class="field-row">
              <span class="field-label">{t('security.until')}</span>
              <span class="field-value">{minutesToLabel(stream()?.motionArmEndMinute ?? API_DEFAULTS.motionArmEndMinute)}</span>
            </div>
            <input
              id="motion-arm-end"
              type="range"
              class="custom-range"
              min={0}
              max={MINUTES_PER_DAY - 1}
              step={15}
              value={stream()?.motionArmEndMinute ?? API_DEFAULTS.motionArmEndMinute}
              onInput={(e) => props.updateStreamingDebounced({ motionArmEndMinute: parseInt(e.currentTarget.value) })}
            />
            <div class="field-row">
              <span class="field-label">{t('security.days')}</span>
              <span class="field-value">{armedDayCount()}/7</span>
            </div>
            <div class="arm-days-row" role="group" aria-label={t('security.armDaysAria')}>
              <For each={[0, 1, 2, 3, 4, 5, 6]}>
                {(day) => (
                  <button
                    type="button"
                    class="arm-day-chip"
                    classList={{ active: isDayArmed(armDaysMask(), day) }}
                    onClick={() => toggleArmDay(day)}
                  >
                    {t(automationDayLabelKey(day))}
                  </button>
                )}
              </For>
            </div>
          </Show>
        </div>

        {/* Detection zones */}
        <div class="field-group">
          <div class="field-row">
            <span class="field-label">{t('security.zones')}</span>
            <button type="button" class="action-btn action-btn-ghost" onClick={addZone}>
              <span>{t('security.addZone')}</span>
            </button>
          </div>
          <Show when={zones().length === 0}>
            <div class="status-banner status-banner-info stream-mode-hint" role="note">
              <span class="status-banner-dot" aria-hidden="true" />
              <span>{t('security.noZones')}</span>
            </div>
          </Show>
          <For each={zones()}>
            {(zone) => (
              <div class="client-row">
                <span class="client-id" title={zone.label}>
                  {zone.enabled ? '' : '· '}({zoneBBoxOf(zone).x.toFixed(2)}, {zoneBBoxOf(zone).y.toFixed(2)}) {zoneBBoxOf(zone).width.toFixed(2)}×{zoneBBoxOf(zone).height.toFixed(2)}
                </span>
                <div class="motion-zone-actions">
                  <label class="toggle-switch" title={t('security.enableZone')}>
                    <input
                      type="checkbox"
                      checked={zone.enabled}
                      onChange={() => patchZone(zone.id, { enabled: !zone.enabled })}
                    />
                    <span class="toggle-slider" />
                  </label>
                  <button type="button" class="client-kick-btn" onClick={() => removeZone(zone.id)}>
                    {t('security.remove')}
                  </button>
                </div>
              </div>
            )}
          </For>
        </div>
      </Show>

      {/* Sound */}
      <div class="field-group">
        <ToggleRow
          id="sound-toggle"
          label={t('security.sound')}
          checked={soundOn()}
          onToggle={() => props.updateStreamingAndSave({ soundDetectionEnabled: !soundOn() })}
        />
        <Show when={soundOn()}>
          <div class="field-row">
            <span class="field-label">{t('security.threshold')}</span>
            <span class="field-value">{stream()?.soundThresholdPercent ?? API_DEFAULTS.soundThresholdPercent}%</span>
          </div>
          <input
            id="sound-threshold-slider"
            type="range"
            class="custom-range"
            min={1}
            max={100}
            step={1}
            value={stream()?.soundThresholdPercent ?? API_DEFAULTS.soundThresholdPercent}
            onInput={(e) => props.updateStreamingDebounced({ soundThresholdPercent: parseInt(e.currentTarget.value) })}
          />
          <ToggleRow
            id="sound-adaptive-floor-toggle"
            label={t('security.adaptiveFloor')}
            checked={stream()?.soundAdaptiveNoiseFloor ?? API_DEFAULTS.soundAdaptiveNoiseFloor}
            onToggle={() =>
              props.updateStreamingAndSave({
                soundAdaptiveNoiseFloor: !(stream()?.soundAdaptiveNoiseFloor ?? API_DEFAULTS.soundAdaptiveNoiseFloor),
              })
            }
          />
          <Show when={stream()?.soundAdaptiveNoiseFloor}>
            <div class="stream-mode-hint" style="margin-top: -4px">
              {t('security.adaptiveFloorDesc')}
            </div>
          </Show>
          <div class="field-row">
            <span class="field-label">{t('security.cooldown')}</span>
            <span class="field-value">{stream()?.soundCooldownSeconds ?? API_DEFAULTS.soundCooldownSeconds}s</span>
          </div>
          <input
            id="sound-cooldown-slider"
            type="range"
            class="custom-range"
            min={API_DEFAULTS.detectionCooldownMinSeconds}
            max={API_DEFAULTS.detectionCooldownMaxSeconds}
            step={1}
            value={stream()?.soundCooldownSeconds ?? API_DEFAULTS.soundCooldownSeconds}
            onInput={(e) => props.updateStreamingDebounced({ soundCooldownSeconds: parseInt(e.currentTarget.value) })}
          />
          <ToggleRow
            id="sound-rec-toggle"
            label={t('security.recordOnSound')}
            checked={soundRecordingOn()}
            onToggle={() => props.updateStreamingAndSave({ soundRecordingEnabled: !soundRecordingOn() })}
          />
          <Show when={soundRecordingOn()}>
            <div class="status-banner status-banner-info stream-mode-hint" role="note">
              <span class="status-banner-dot" aria-hidden="true" />
              <span>{t('security.recordOnSoundDesc')}</span>
            </div>
          </Show>
        </Show>
      </div>

      {/* Object detection (ML) */}
      <div class="field-group">
        <ToggleRow
          id="ml-detection-toggle"
          label={t('security.ml')}
          checked={mlOn()}
          onToggle={() => props.updateStreamingAndSave({ mlDetectionEnabled: !mlOn() })}
        />
        <div class="status-banner status-banner-info stream-mode-hint" role="note" aria-live="polite">
          <span class="status-banner-dot" aria-hidden="true" />
          <span>{t('security.mlDesc')}</span>
        </div>
        <div class="field-row">
          <span class="field-label">{t('security.minConfidence')}</span>
          <span class="field-value">{stream()?.mlMinScorePercent ?? API_DEFAULTS.mlMinScorePercent}%</span>
        </div>
        <input
          id="ml-min-score-slider"
          type="range"
          class="custom-range"
          min={API_DEFAULTS.mlMinScoreMinPercent}
          max={API_DEFAULTS.mlMinScoreMaxPercent}
          step={5}
          disabled={!mlOn()}
          value={stream()?.mlMinScorePercent ?? API_DEFAULTS.mlMinScorePercent}
          onInput={(e) => props.updateStreamingDebounced({ mlMinScorePercent: parseInt(e.currentTarget.value) })}
        />
        <div class="field-row">
          <span class="field-label">{t('security.alertClasses')}</span>
        </div>
        <div class="field-group">
          <ToggleRow
            id="ml-person-toggle"
            label={t('security.people')}
            checked={mlPersonOn()}
            disabled={!mlOn()}
            onToggle={() => props.updateStreamingAndSave({ mlIncludePerson: !mlPersonOn() })}
          />
          <ToggleRow
            id="ml-pets-toggle"
            label={t('security.animals')}
            checked={mlPetsOn()}
            disabled={!mlOn()}
            onToggle={() => props.updateStreamingAndSave({ mlIncludePets: !mlPetsOn() })}
          />
          <ToggleRow
            id="ml-vehicles-toggle"
            label={t('security.vehicles')}
            checked={mlVehiclesOn()}
            disabled={!mlOn()}
            onToggle={() => props.updateStreamingAndSave({ mlIncludeVehicles: !mlVehiclesOn() })}
          />
        </div>
        <div class="field-row">
          <span class="field-label">{t('security.model')}</span>
          <span class="field-value">{mlModelView().status}</span>
        </div>
        <Show when={mlModelView().showError}>
          <div class="field-row">
            <span class="field-value">{mlModelError()}</span>
          </div>
        </Show>
        <Show when={mlModelView().button}>
          {(button) => (
            <button
              type="button"
              class="action-btn action-btn-ghost"
              id="ml-model-download"
              disabled={button().disabled}
              onClick={downloadModel}
            >
              {button().label}
            </button>
          )}
        </Show>
      </div>

      {/* Continuous recording */}
      <div class="field-group">
        <ToggleRow
          id="continuous-rec-toggle"
          label={t('security.continuous')}
          checked={continuousOn()}
          onToggle={() => props.updateStreamingAndSave({ continuousRecording: !continuousOn() })}
        />
        <div class="status-banner status-banner-info stream-mode-hint" role="note" aria-live="polite">
          <span class="status-banner-dot" aria-hidden="true" />
          <span>{t('security.continuousDesc')}</span>
        </div>
        <div class="field-row">
          <span class="field-label">{t('security.segmentLength')}</span>
          <span class="field-value">{stream()?.continuousSegmentMinutes ?? API_DEFAULTS.continuousSegmentMinutes} min</span>
        </div>
        <input
          id="continuous-segment-slider"
          type="range"
          class="custom-range"
          min={API_DEFAULTS.continuousSegmentMinMinutes}
          max={API_DEFAULTS.continuousSegmentMaxMinutes}
          step={5}
          disabled={!continuousOn()}
          value={stream()?.continuousSegmentMinutes ?? API_DEFAULTS.continuousSegmentMinutes}
          onInput={(e) => props.updateStreamingDebounced({ continuousSegmentMinutes: parseInt(e.currentTarget.value) })}
        />
      </div>

      {/* On-device alerts and tamper */}
      <div class="field-group">
        <ToggleRow
          id="local-alerts-toggle"
          label={t('security.localAlerts')}
          checked={localAlertsOn()}
          onToggle={() => props.updateStreamingAndSave({ detectionNotificationsEnabled: !localAlertsOn() })}
        />
        <Show when={localAlertsOn()}>
          <ToggleRow
            id="quiet-hours-toggle"
            label={t('security.quietHours')}
            checked={quietHoursOn()}
            onToggle={() => props.updateStreamingAndSave({ alertQuietHoursEnabled: !quietHoursOn() })}
          />
          <Show when={quietHoursOn()}>
            <div class="field-row">
              <span class="field-label">{t('security.quietFrom')}</span>
              <span class="field-value">{minutesToLabel(stream()?.alertQuietHoursStartMinute ?? API_DEFAULTS.alertQuietHoursStartMinute)}</span>
            </div>
            <input
              id="quiet-hours-start"
              type="range"
              class="custom-range"
              min={0}
              max={MINUTES_PER_DAY - 1}
              step={15}
              value={stream()?.alertQuietHoursStartMinute ?? API_DEFAULTS.alertQuietHoursStartMinute}
              onInput={(e) => props.updateStreamingDebounced({ alertQuietHoursStartMinute: parseInt(e.currentTarget.value) })}
            />
            <div class="field-row">
              <span class="field-label">{t('security.quietUntil')}</span>
              <span class="field-value">{minutesToLabel(stream()?.alertQuietHoursEndMinute ?? API_DEFAULTS.alertQuietHoursEndMinute)}</span>
            </div>
            <input
              id="quiet-hours-end"
              type="range"
              class="custom-range"
              min={0}
              max={MINUTES_PER_DAY - 1}
              step={15}
              value={stream()?.alertQuietHoursEndMinute ?? API_DEFAULTS.alertQuietHoursEndMinute}
              onInput={(e) => props.updateStreamingDebounced({ alertQuietHoursEndMinute: parseInt(e.currentTarget.value) })}
            />
            <div class="stream-mode-hint" style="margin-top: -4px">
              {t('security.quietDesc')}
            </div>
          </Show>
        </Show>
        <ToggleRow
          id="tamper-toggle"
          label={t('security.tamper')}
          checked={tamperOn()}
          onToggle={() => props.updateStreamingAndSave({ tamperDetectionEnabled: !tamperOn() })}
        />
      </div>

      {/* Webhook alerts */}
      <div class="field-group">
        <ToggleRow
          id="webhook-toggle"
          label={t('security.webhook')}
          checked={webhookOn()}
          onToggle={() => props.updateStreamingAndSave({ webhookEnabled: !webhookOn() })}
        />
        <Show when={webhookOn()}>
          <input
            id="webhook-url"
            type="url"
            class="field-input field-input-full"
            placeholder={t('security.webhookUrlPlaceholder')}
            value={stream()?.webhookUrl ?? ''}
            onInput={(e) => props.updateStreamingDebounced({ webhookUrl: e.currentTarget.value })}
          />
          <input
            id="webhook-headers"
            type="text"
            class="field-input field-input-full"
            placeholder={t('security.webhookHeadersPlaceholder')}
            value={stream()?.webhookHeaders ?? API_DEFAULTS.webhookHeaders}
            onInput={(e) => props.updateStreamingDebounced({ webhookHeaders: e.currentTarget.value })}
          />
          <Show when={webhookHeadersWarning(stream()?.webhookHeaders)}>
            {(warning) => (
              <span class="clients-cap-row" role="alert">
                {warning()}
              </span>
            )}
          </Show>
        </Show>
        {/* The test alert fires every configured sink (webhook, MQTT, Web
            Push, local notification), not just the webhook — so it stays
            visible with the webhook off: a local-alerts-only user needs it
            to verify their chain too. The zero-sink verdict reads honestly
            in the result line below. */}
        <button
          type="button"
          class="action-btn action-btn-ghost"
          id="send-test-alert"
          disabled={testAlertBusy()}
          onClick={sendTestAlertNow}
        >
          {testAlertBusy() ? t('security.sending') : t('security.sendTestAlert')}
        </button>
        <Show when={testAlertResult()}>
          <span class="clients-cap-row" role="status" aria-live="polite">
            {testAlertResult()}
          </span>
        </Show>
      </div>

      {/* Deterrence automation */}
      <div class="field-group">
        <ToggleRow
          id="auto-siren-toggle"
          label={t('security.autoSiren')}
          checked={autoSirenOn()}
          onToggle={() => props.updateStreamingAndSave({ autoSiren: !autoSirenOn() })}
        />
        <Show when={autoSirenOn()}>
          <div class="field-row">
            <span class="field-label">{t('security.sirenDuration')}</span>
            <span class="field-value">{stream()?.sirenDurationSeconds ?? API_DEFAULTS.sirenDurationSeconds}s</span>
          </div>
          <input
            id="siren-duration-slider"
            type="range"
            class="custom-range"
            min={API_DEFAULTS.sirenDurationMinSeconds}
            max={API_DEFAULTS.sirenDurationMaxSeconds}
            step={1}
            value={stream()?.sirenDurationSeconds ?? API_DEFAULTS.sirenDurationSeconds}
            onInput={(e) => props.updateStreamingDebounced({ sirenDurationSeconds: parseInt(e.currentTarget.value) })}
          />
        </Show>
        <ToggleRow
          id="auto-torch-toggle"
          label={t('security.autoTorch')}
          checked={autoTorchOn()}
          onToggle={() => props.updateStreamingAndSave({ autoTorch: !autoTorchOn() })}
        />
        <div class="field-row">
          <span class="field-label">{t('security.retriggerCooldown')}</span>
          <span class="field-value">{stream()?.autoDeterrenceCooldownSeconds ?? API_DEFAULTS.autoDeterrenceCooldownSeconds}s</span>
        </div>
        <input
          id="deterrence-cooldown-slider"
          type="range"
          class="custom-range"
          min={API_DEFAULTS.deterrenceCooldownMinSeconds}
          max={API_DEFAULTS.deterrenceCooldownMaxSeconds}
          step={5}
          value={stream()?.autoDeterrenceCooldownSeconds ?? API_DEFAULTS.autoDeterrenceCooldownSeconds}
          onInput={(e) => props.updateStreamingDebounced({ autoDeterrenceCooldownSeconds: parseInt(e.currentTarget.value) })}
        />
        <div class="status-banner status-banner-info stream-mode-hint" role="note">
          <span class="status-banner-dot" aria-hidden="true" />
          <span>{t('security.autoDesc')}</span>
        </div>
      </div>

      {/* Deterrence */}
      <div class="field-group">
        <div class="field-row">
          <span class="field-label">{t('security.deterrence')}</span>
        </div>
        <div class="deterrence-row">
          <button
            type="button"
            class={`action-btn ${sirenOn() ? 'action-btn-warning' : 'action-btn-success'}`}
            disabled={sirenBusy()}
            onClick={toggleSiren}
          >
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
              <path d="M11 5L6 9H2v6h4l5 4V5z" />
              <path d="M19.07 4.93a10 10 0 010 14.14" />
            </svg>
            <span>{sirenOn() ? t('security.sirenOff') : t('security.sirenOn')}</span>
          </button>
          <button
            type="button"
            class={`action-btn ${torchOn() ? 'action-btn-warning' : 'action-btn-ghost'}`}
            disabled={torchBusy()}
            onClick={toggleTorch}
          >
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
              <path d="M9 18h6M10 22h4M12 2a7 7 0 00-4 12.7c.6.5 1 1.4 1 2.3h6c0-.9.4-1.8 1-2.3A7 7 0 0012 2z" />
            </svg>
            <span>{torchOn() ? t('security.lightOff') : t('security.lightOn')}</span>
          </button>
        </div>
      </div>
    </SettingsCard>
  )
}
