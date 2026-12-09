import { createSignal, createEffect, For, Show } from 'solid-js'
import type { AllSettings, DeviceStatus, MotionZone } from '../../../../types'
import { API_DEFAULTS } from '../../../../api/defaults'
import { isDayArmed, toggleArmDayMask } from '../../../../armDays'
import { downloadDetectionModel, sendTestAlert, setSiren, setTorch } from '../../../../api/client'
import { automationDayLabelKey, dayListLabel, isEveryDayMask } from '../../../../lib/automation'
import { t } from '../../../../lib/i18n'
import { zoneBBoxOf } from '../../../../lib/maskingZonePolicy'
import { hashRouter } from '../../../../lib/router'
import { startMotionEdit } from '../../../../lib/maskEditStore'
import { motionZoneEditKind } from '../../../../lib/zoneEditKind'
import { webStreamActive } from '../live/masking/webStreamActive'
import { Panel, ToggleField, SliderField, FieldRow, TextInput, Button, Empty } from '../../ui'
import { SettingItem, useInspectorSection } from '../../ui/SettingItem'
import type { MlGate } from '../../../../lib/motionSuggestion'
import MotionDiagnostics from './MotionDiagnostics'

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
 * Security arming — the config layer under the news, ported from the
 * classic SecurityCard onto the kit with every binding unchanged: motion
 * (zones + sensitivity + schedule + recording trigger), sound, ML object
 * detection, continuous recording, alerts and tamper, webhook alerting,
 * and the deterrence actions (siren + torch). The long form reads as one
 * surface divided into unlabelled hairline sections; Send Test Alert sits
 * in the form's action row as a quiet secondary verb beside its result.
 */
export default function SecurityPanel(props: Props) {
  const inspector = useInspectorSection()
  const readOnly = () => inspector?.readOnly() === true
  const save = (patch: Partial<AllSettings['streaming']>) => {
    if (!readOnly()) props.updateStreamingAndSave(patch)
  }
  const saveDebounced = (patch: Partial<AllSettings['streaming']>) => {
    if (!readOnly()) props.updateStreamingDebounced(patch)
  }
  const s = () => props.settings()
  const stream = () => s()?.streaming
  const [sirenOn, setSirenOn] = createSignal(false)
  const [sirenBusy, setSirenBusy] = createSignal(false)
  const [torchOn, setTorchOn] = createSignal(false)
  const [torchBusy, setTorchBusy] = createSignal(false)

  // Deterrence truth lives on the device: auto-deterrence (or another tab,
  // or the phone itself) can flip siren/torch without this card's involvement,
  // so every status snapshot re-syncs both mirrors unconditionally.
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
    if (readOnly() || busy()) return
    setBusy(true)
    action()
      .catch(() => {})
      .finally(() => setBusy(false))
  }

  const zones = () => stream()?.motionZones ?? []
  // One reader per toggled setting: the row's `checked`, its flip, and any
  // dependent <Show> all read the same server-or-default value.
  const motionOn = () => stream()?.motionDetectionEnabled ?? API_DEFAULTS.motionDetectionEnabled
  // "Edit zones" and every zone row's key draw on the Live stage's picture,
  // so they need the web stream — the Live view would only refuse the
  // request otherwise. The reason stands on the row as text (a disabled
  // button is not one a keyboard or screen reader user can reach) and rides
  // each disabled control as its tooltip, through the kit's own prop (Button
  // forwards no other attribute).
  const editZonesAvailable = () => webStreamActive({ status: props.status })
  const editZonesHint = () => {
    if (editZonesAvailable()) return ''
    return t(motionZoneEditKind.messages.streamOffHint)
  }
  /** A zone row's key says what it does while it works, and why it does not while the stream is off. */
  const zoneKeyTooltip = () => (editZonesAvailable() ? t('security.editZoneTitle') : t('security.streamOffHint'))
  const motionRecordingOn = () => stream()?.motionRecordingEnabled ?? API_DEFAULTS.motionRecordingEnabled
  const armScheduleOn = () => stream()?.motionArmScheduleEnabled ?? API_DEFAULTS.motionArmScheduleEnabled
  const soundOn = () => stream()?.soundDetectionEnabled ?? API_DEFAULTS.soundDetectionEnabled
  const localAlertsOn = () => stream()?.detectionNotificationsEnabled ?? API_DEFAULTS.detectionNotificationsEnabled
  const quietHoursOn = () => stream()?.alertQuietHoursEnabled ?? API_DEFAULTS.alertQuietHoursEnabled
  // Day-of-week arm mask helpers: bit 0 = Monday … bit 6 = Sunday.
  const armDaysMask = () => stream()?.motionArmDaysMask ?? API_DEFAULTS.motionArmDaysMask
  const armStartMinute = () => stream()?.motionArmStartMinute ?? API_DEFAULTS.motionArmStartMinute
  const armEndMinute = () => stream()?.motionArmEndMinute ?? API_DEFAULTS.motionArmEndMinute
  const armedDayCount = () => [0, 1, 2, 3, 4, 5, 6].filter((day) => isDayArmed(armDaysMask(), day)).length

  function toggleArmDay(isoDayIndex: number) {
    if (readOnly()) return
    const next = toggleArmDayMask(armDaysMask(), isoDayIndex)
    if (next !== armDaysMask()) save({ motionArmDaysMask: next })
  }
  const tamperOn = () => stream()?.tamperDetectionEnabled ?? API_DEFAULTS.tamperDetectionEnabled
  const webhookOn = () => stream()?.webhookEnabled ?? API_DEFAULTS.webhookEnabled
  const autoSirenOn = () => stream()?.autoSiren ?? API_DEFAULTS.autoSiren
  const autoTorchOn = () => stream()?.autoTorch ?? API_DEFAULTS.autoTorch
  const mlOn = () => stream()?.mlDetectionEnabled ?? API_DEFAULTS.mlDetectionEnabled
  const mlPersonOn = () => stream()?.mlIncludePerson ?? API_DEFAULTS.mlIncludePerson
  const mlPetsOn = () => stream()?.mlIncludePets ?? API_DEFAULTS.mlIncludePets
  const mlVehiclesOn = () => stream()?.mlIncludeVehicles ?? API_DEFAULTS.mlIncludeVehicles
  // The gate as the form leaves it — what the diagnostics read each recorded
  // suppression against.
  const mlGate = (): MlGate => ({
    minScorePercent: stream()?.mlMinScorePercent ?? API_DEFAULTS.mlMinScorePercent,
    classes: { person: mlPersonOn(), pets: mlPetsOn(), vehicles: mlVehiclesOn() },
  })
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
    if (readOnly() || testAlertBusy()) return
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
    if (readOnly()) return
    const current = zones()
    // A zone added from the list starts life as one drawn on the picture
    // does — the kind's own — on a canned rect stepped past the zones that
    // are already there.
    const next = motionZoneEditKind.createZone(
      { x: 0.1 + 0.05 * (current.length % 4), y: 0.1 + 0.05 * (current.length % 3), width: 0.25, height: 0.25 },
      current,
    )
    save({ motionZones: [...current, next] })
  }

  /** The zone's own label, or its number in the list — the name the event log quotes back. */
  function zoneName(zone: MotionZone, index: number): string {
    return zone.label || t('security.zone', { n: index + 1 })
  }

  /**
   * Open the Live stage's zone editor — on `zoneId`, when a row's key names
   * its zone — the Privacy panel's call sequence: arm, then route to Live,
   * which owns the editor and answers the arm. Neither happens without a web
   * stream: the picture zones are drawn on.
   */
  function openEditor(zoneId?: string) {
    if (readOnly() || !editZonesAvailable()) return
    startMotionEdit(zoneId)
    hashRouter().navigate({ name: 'live' })
  }

  function patchZone(id: string, patch: Partial<MotionZone>) {
    if (readOnly()) return
    save({
      motionZones: zones().map((z) => (z.id === id ? { ...z, ...patch } : z)),
    })
  }

  function removeZone(id: string) {
    if (readOnly()) return
    save({ motionZones: zones().filter((z) => z.id !== id) })
  }

  return (
    <Panel title={t('security.title')}>
      {/* Motion */}
      <div class="nx-security-section">
        <SettingItem id="security.motion">
          <ToggleField
            label={t('security.motion')}
            checked={motionOn()}
            disabled={readOnly()}
            onChange={() => save({ motionDetectionEnabled: !motionOn() })}
          />
        </SettingItem>

        <Show when={motionOn()}>
          <SettingItem id="security.motionSensitivity">
            <SliderField
              label={t('security.sensitivity')}
              display={`${stream()?.motionSensitivityPercent ?? API_DEFAULTS.motionSensitivityPercent}%`}
              min={1}
              max={100}
              step={1}
              disabled={readOnly()}
              value={stream()?.motionSensitivityPercent ?? API_DEFAULTS.motionSensitivityPercent}
              onChange={(v) => saveDebounced({ motionSensitivityPercent: v })}
            />
          </SettingItem>
          <SliderField
            label={t('security.cooldown')}
            hint={t('security.motionCooldownHint')}
            display={`${stream()?.motionCooldownSeconds ?? API_DEFAULTS.motionCooldownSeconds}s`}
            min={API_DEFAULTS.detectionCooldownMinSeconds}
            max={API_DEFAULTS.detectionCooldownMaxSeconds}
            step={1}
            disabled={readOnly()}
            value={stream()?.motionCooldownSeconds ?? API_DEFAULTS.motionCooldownSeconds}
            onChange={(v) => saveDebounced({ motionCooldownSeconds: v })}
          />

          <ToggleField
            label={t('security.recordOnMotion')}
            checked={motionRecordingOn()}
            disabled={readOnly()}
            onChange={() => save({ motionRecordingEnabled: !motionRecordingOn() })}
          />
          <Show when={motionRecordingOn()}>
            <SliderField
              label={t('security.preRoll')}
              hint={t('security.preRollHint')}
              display={`${stream()?.motionPreRollSeconds ?? API_DEFAULTS.motionPreRollSeconds}s`}
              min={0}
              max={15}
              step={1}
              disabled={readOnly()}
              value={stream()?.motionPreRollSeconds ?? API_DEFAULTS.motionPreRollSeconds}
              onChange={(v) => saveDebounced({ motionPreRollSeconds: v })}
            />
            <SliderField
              label={t('security.postRoll')}
              hint={t('security.postRollHint')}
              display={`${stream()?.motionPostRollSeconds ?? API_DEFAULTS.motionPostRollSeconds}s`}
              min={0}
              max={120}
              step={5}
              disabled={readOnly()}
              value={stream()?.motionPostRollSeconds ?? API_DEFAULTS.motionPostRollSeconds}
              onChange={(v) => saveDebounced({ motionPostRollSeconds: v })}
            />
          </Show>

          {/* Arm schedule */}
          <ToggleField
            label={t('security.armSchedule')}
            checked={armScheduleOn()}
            disabled={readOnly()}
            onChange={() => save({ motionArmScheduleEnabled: !armScheduleOn() })}
          />
          <Show when={armScheduleOn()}>
            <SliderField
              label={t('security.from')}
              display={minutesToLabel(stream()?.motionArmStartMinute ?? API_DEFAULTS.motionArmStartMinute)}
              min={0}
              max={MINUTES_PER_DAY - 1}
              step={15}
              disabled={readOnly()}
              value={stream()?.motionArmStartMinute ?? API_DEFAULTS.motionArmStartMinute}
              onChange={(v) => saveDebounced({ motionArmStartMinute: v })}
            />
            <SliderField
              label={t('security.until')}
              display={minutesToLabel(stream()?.motionArmEndMinute ?? API_DEFAULTS.motionArmEndMinute)}
              min={0}
              max={MINUTES_PER_DAY - 1}
              step={15}
              disabled={readOnly()}
              value={stream()?.motionArmEndMinute ?? API_DEFAULTS.motionArmEndMinute}
              onChange={(v) => saveDebounced({ motionArmEndMinute: v })}
            />
            {/* The chips are the wired controls; the sentence below carries
                the reading — the schedule stays prose, not a chip wall. */}
            <div class="nx-arm-days" role="group" aria-label={t('security.armDaysAria')}>
              <For each={[0, 1, 2, 3, 4, 5, 6]}>
                {(day) => (
                  <button
                    type="button"
                    class="nx-daychip"
                    classList={{ 'nx-daychip-active': isDayArmed(armDaysMask(), day) }}
                    disabled={readOnly()}
                    onClick={() => toggleArmDay(day)}
                  >
                    {t(automationDayLabelKey(day))}
                  </button>
                )}
              </For>
            </div>
            {/* The schedule restated as a plain sentence — days, then the
                window. Equal bounds arm the whole day (isArmed's
                never-restricts verdict), so the interval reads as the
                all-day label instead of a nonsensical "14:00–14:00". */}
            <div class="nx-arm-summary">
              <span>
                {isEveryDayMask(armDaysMask())
                  ? t('automation.daysEveryDay')
                  : dayListLabel(armDaysMask(), t)}
              </span>
              <span class="nx-arm-summary-time nx-mono">
                {armStartMinute() === armEndMinute()
                  ? t('security.allDay')
                  : `${minutesToLabel(armStartMinute())}–${minutesToLabel(armEndMinute())}`}
              </span>
            </div>
          </Show>

          {/* Detection zones. "Edit zones" — and each row's key, on that
              zone — arms the Live stage's zone editor for motion areas and
              routes there: the same editor the privacy masks use, where a
              zone is drawn, moved and resized on the picture. The rows stay
              the quick list: add, on/off, remove. */}
          <FieldRow label={t('security.zones')} hint={editZonesAvailable() ? undefined : editZonesHint()}>
            <SettingItem id="security.edit">
            <Button
              size="sm"
              variant="ghost"
              onClick={() => openEditor()}
              disabled={readOnly() || !editZonesAvailable()}
              ariaLabel={t('security.editZones')}
              tooltip={editZonesHint() || undefined}
            >
              {t('security.editZones')}
            </Button>
            </SettingItem>
            <Button size="sm" variant="ghost" onClick={addZone} disabled={readOnly()} ariaLabel={t('security.addZone')}>
              {t('security.addZone')}
            </Button>
          </FieldRow>
          <Show when={zones().length === 0}>
            <Empty title={t('security.noZones')} />
          </Show>
          <For each={zones()}>
            {(zone, index) => (
              <div class="nx-zone-row">
                {/* The key says which zone it opens before what it does: the
                    name is on screen inside it, the way the Privacy panel's
                    row key does. The rect beside it stays a reading. */}
                <SettingItem id="security.edit">
                <Button
                  class="nx-zone-open"
                  size="sm"
                  variant="ghost"
                  disabled={readOnly() || !editZonesAvailable()}
                  tooltip={zoneKeyTooltip()}
                  ariaLabel={`${zoneName(zone, index())} · ${t('security.editZoneTitle')}`}
                  onClick={() => openEditor(zone.id)}
                >
                  <span class="nx-field-label nx-zone-open-name">{zoneName(zone, index())}</span>
                </Button>
                </SettingItem>
                <span class="nx-mono nx-zone-rect" title={zone.label}>
                  ({zoneBBoxOf(zone).x.toFixed(2)}, {zoneBBoxOf(zone).y.toFixed(2)}) {zoneBBoxOf(zone).width.toFixed(2)}×{zoneBBoxOf(zone).height.toFixed(2)}
                </span>
                <div class="nx-zone-actions">
                  <label class="nx-switch" data-tooltip={t('security.enableZone')}>
                    <input
                      type="checkbox"
                      checked={zone.enabled}
                      disabled={readOnly()}
                      aria-label={t('security.enableZone')}
                      onChange={() => patchZone(zone.id, { enabled: !zone.enabled })}
                    />
                    <span class="nx-switch-track" aria-hidden="true" />
                    <span class="nx-switch-thumb" aria-hidden="true" />
                  </label>
                  <Button size="sm" variant="danger-soft" onClick={() => removeZone(zone.id)} disabled={readOnly()} ariaLabel={t('security.remove')}>
                    {t('security.remove')}
                  </Button>
                </div>
              </div>
            )}
          </For>
        </Show>
      </div>

      {/* Sound */}
      <div class="nx-security-section">
        <SettingItem id="security.sound">
          <ToggleField
            label={t('security.sound')}
            checked={soundOn()}
            disabled={readOnly()}
            onChange={() => save({ soundDetectionEnabled: !soundOn() })}
          />
        </SettingItem>
        <Show when={soundOn()}>
          <SliderField
            label={t('security.threshold')}
            display={`${stream()?.soundThresholdPercent ?? API_DEFAULTS.soundThresholdPercent}%`}
            min={1}
            max={100}
            step={1}
            disabled={readOnly()}
            value={stream()?.soundThresholdPercent ?? API_DEFAULTS.soundThresholdPercent}
            onChange={(v) => saveDebounced({ soundThresholdPercent: v })}
          />
          <ToggleField
            label={t('security.adaptiveFloor')}
            hint={stream()?.soundAdaptiveNoiseFloor ? t('security.adaptiveFloorDesc') : undefined}
            checked={stream()?.soundAdaptiveNoiseFloor ?? API_DEFAULTS.soundAdaptiveNoiseFloor}
            disabled={readOnly()}
            onChange={() =>
              save({
                soundAdaptiveNoiseFloor: !(stream()?.soundAdaptiveNoiseFloor ?? API_DEFAULTS.soundAdaptiveNoiseFloor),
              })
            }
          />
          <SliderField
            label={t('security.cooldown')}
            display={`${stream()?.soundCooldownSeconds ?? API_DEFAULTS.soundCooldownSeconds}s`}
            min={API_DEFAULTS.detectionCooldownMinSeconds}
            max={API_DEFAULTS.detectionCooldownMaxSeconds}
            step={1}
            disabled={readOnly()}
            value={stream()?.soundCooldownSeconds ?? API_DEFAULTS.soundCooldownSeconds}
            onChange={(v) => saveDebounced({ soundCooldownSeconds: v })}
          />
          <ToggleField
            label={t('security.recordOnSound')}
            hint={soundRecordingOn() ? t('security.recordOnSoundDesc') : undefined}
            checked={soundRecordingOn()}
            disabled={readOnly()}
            onChange={() => save({ soundRecordingEnabled: !soundRecordingOn() })}
          />
        </Show>
      </div>

      {/* Object detection (ML) */}
      <div class="nx-security-section">
        <SettingItem id="security.ml">
          <ToggleField
            label={t('security.ml')}
            hint={t('security.mlDesc')}
            checked={mlOn()}
            disabled={readOnly()}
            onChange={() => save({ mlDetectionEnabled: !mlOn() })}
          />
        </SettingItem>
        <SliderField
          label={t('security.minConfidence')}
          display={`${stream()?.mlMinScorePercent ?? API_DEFAULTS.mlMinScorePercent}%`}
          min={API_DEFAULTS.mlMinScoreMinPercent}
          max={API_DEFAULTS.mlMinScoreMaxPercent}
          step={5}
          disabled={!mlOn() || readOnly()}
          value={stream()?.mlMinScorePercent ?? API_DEFAULTS.mlMinScorePercent}
          onChange={(v) => saveDebounced({ mlMinScorePercent: v })}
        />
        <span class="nx-label">{t('security.alertClasses')}</span>
        <ToggleField
          label={t('security.people')}
          checked={mlPersonOn()}
          disabled={!mlOn() || readOnly()}
          onChange={() => save({ mlIncludePerson: !mlPersonOn() })}
        />
        <ToggleField
          label={t('security.animals')}
          checked={mlPetsOn()}
          disabled={!mlOn() || readOnly()}
          onChange={() => save({ mlIncludePets: !mlPetsOn() })}
        />
        <ToggleField
          label={t('security.vehicles')}
          checked={mlVehiclesOn()}
          disabled={!mlOn() || readOnly()}
          onChange={() => save({ mlIncludeVehicles: !mlVehiclesOn() })}
        />
        <FieldRow label={t('security.model')}>
          <span class="nx-mono nx-info-value">{mlModelView().status}</span>
        </FieldRow>
        <Show when={mlModelView().showError}>
          <div class="nx-banner nx-banner-danger" role="alert">{mlModelError()}</div>
        </Show>
        <Show when={mlModelView().button}>
          {(button) => (
            <Button
              size="sm"
              variant="ghost"
              disabled={readOnly() || button().disabled}
              onClick={downloadModel}
              ariaLabel={button().label}
            >
              {button().label}
            </Button>
          )}
        </Show>
      </div>

      {/* Motion diagnostics: what object detection has done, and the record
          of what it kept back. Only while the gate is on — there is nothing
          to read into, or tune, with it off. */}
      <Show when={mlOn()}>
        <div class="nx-security-section">
          <SettingItem id="security.diag">
            <MotionDiagnostics gate={mlGate} />
          </SettingItem>
        </div>
      </Show>

      {/* Continuous recording */}
      <div class="nx-security-section">
        <ToggleField
          label={t('security.continuous')}
          hint={t('security.continuousDesc')}
          checked={continuousOn()}
          disabled={readOnly()}
          onChange={() => save({ continuousRecording: !continuousOn() })}
        />
        <SliderField
          label={t('security.segmentLength')}
          display={`${stream()?.continuousSegmentMinutes ?? API_DEFAULTS.continuousSegmentMinutes} min`}
          min={API_DEFAULTS.continuousSegmentMinMinutes}
          max={API_DEFAULTS.continuousSegmentMaxMinutes}
          step={5}
          disabled={!continuousOn() || readOnly()}
          value={stream()?.continuousSegmentMinutes ?? API_DEFAULTS.continuousSegmentMinutes}
          onChange={(v) => saveDebounced({ continuousSegmentMinutes: v })}
        />
      </div>

      {/* On-device alerts and tamper */}
      <div class="nx-security-section">
        <SettingItem id="security.alerts">
          <ToggleField
            label={t('security.localAlerts')}
            checked={localAlertsOn()}
            disabled={readOnly()}
            onChange={() => save({ detectionNotificationsEnabled: !localAlertsOn() })}
          />
        </SettingItem>
        <Show when={localAlertsOn()}>
          <ToggleField
            label={t('security.quietHours')}
            checked={quietHoursOn()}
            disabled={readOnly()}
            onChange={() => save({ alertQuietHoursEnabled: !quietHoursOn() })}
          />
          <Show when={quietHoursOn()}>
            <SliderField
              label={t('security.quietFrom')}
              display={minutesToLabel(stream()?.alertQuietHoursStartMinute ?? API_DEFAULTS.alertQuietHoursStartMinute)}
              min={0}
              max={MINUTES_PER_DAY - 1}
              step={15}
              disabled={readOnly()}
              value={stream()?.alertQuietHoursStartMinute ?? API_DEFAULTS.alertQuietHoursStartMinute}
              onChange={(v) => saveDebounced({ alertQuietHoursStartMinute: v })}
            />
            <SliderField
              label={t('security.quietUntil')}
              display={minutesToLabel(stream()?.alertQuietHoursEndMinute ?? API_DEFAULTS.alertQuietHoursEndMinute)}
              min={0}
              max={MINUTES_PER_DAY - 1}
              step={15}
              disabled={readOnly()}
              value={stream()?.alertQuietHoursEndMinute ?? API_DEFAULTS.alertQuietHoursEndMinute}
              onChange={(v) => saveDebounced({ alertQuietHoursEndMinute: v })}
            />
          </Show>
        </Show>
        <ToggleField
          label={t('security.tamper')}
          checked={tamperOn()}
          disabled={readOnly()}
          onChange={() => save({ tamperDetectionEnabled: !tamperOn() })}
        />
      </div>

      {/* Webhook alerts */}
      <div class="nx-security-section">
        <SettingItem id="security.webhook">
          <ToggleField
            label={t('security.webhook')}
            checked={webhookOn()}
            disabled={readOnly()}
            onChange={() => save({ webhookEnabled: !webhookOn() })}
          />
        </SettingItem>
        <Show when={webhookOn()}>
          <TextInput
            mono
            type="url"
            placeholder={t('security.webhookUrlPlaceholder')}
            value={stream()?.webhookUrl ?? ''}
            disabled={readOnly()}
            onInput={(v) => saveDebounced({ webhookUrl: v })}
            ariaLabel={t('security.webhook')}
          />
          <TextInput
            mono
            type="text"
            placeholder={t('security.webhookHeadersPlaceholder')}
            value={stream()?.webhookHeaders ?? API_DEFAULTS.webhookHeaders}
            disabled={readOnly()}
            onInput={(v) => saveDebounced({ webhookHeaders: v })}
            ariaLabel={t('security.webhookHeadersPlaceholder')}
          />
          <Show when={webhookHeadersWarning(stream()?.webhookHeaders)}>
            {(warning) => (
              <div class="nx-banner nx-banner-warning" role="alert">{warning()}</div>
            )}
          </Show>
        </Show>
        {/* The test alert fires every configured sink (webhook, MQTT, Web
            Push, local notification), not just the webhook — so it stays
            visible with the webhook off: a local-alerts-only user needs it
            to verify their chain too. The zero-sink verdict reads honestly
            in the result line beside it. The verb sits in the form's action
            row — a quiet secondary, never a stranded centred button. */}
        <SettingItem id="security.testAlert">
          <div class="nx-security-actions">
            <Button
              size="sm"
              variant="secondary"
              disabled={readOnly() || testAlertBusy()}
              onClick={sendTestAlertNow}
              ariaLabel={t('security.sendTestAlert')}
            >
              {testAlertBusy() ? t('security.sending') : t('security.sendTestAlert')}
            </Button>
            <Show when={testAlertResult()}>
              <div class="nx-banner nx-banner-neutral" role="status" aria-live="polite">{testAlertResult()}</div>
            </Show>
          </div>
        </SettingItem>
      </div>

      {/* Deterrence automation + the manual verbs */}
      <div class="nx-security-section">
        <SettingItem id="security.deterrence">
          <ToggleField
            label={t('security.autoSiren')}
            checked={autoSirenOn()}
            disabled={readOnly()}
            onChange={() => save({ autoSiren: !autoSirenOn() })}
          />
          <Show when={autoSirenOn()}>
            <SliderField
              label={t('security.sirenDuration')}
              display={`${stream()?.sirenDurationSeconds ?? API_DEFAULTS.sirenDurationSeconds}s`}
              min={API_DEFAULTS.sirenDurationMinSeconds}
              max={API_DEFAULTS.sirenDurationMaxSeconds}
              step={1}
              disabled={readOnly()}
              value={stream()?.sirenDurationSeconds ?? API_DEFAULTS.sirenDurationSeconds}
              onChange={(v) => saveDebounced({ sirenDurationSeconds: v })}
            />
          </Show>
          <ToggleField
            label={t('security.autoTorch')}
            checked={autoTorchOn()}
            disabled={readOnly()}
            onChange={() => save({ autoTorch: !autoTorchOn() })}
          />
          <SliderField
            label={t('security.retriggerCooldown')}
            display={`${stream()?.autoDeterrenceCooldownSeconds ?? API_DEFAULTS.autoDeterrenceCooldownSeconds}s`}
            min={API_DEFAULTS.deterrenceCooldownMinSeconds}
            max={API_DEFAULTS.deterrenceCooldownMaxSeconds}
            step={5}
            disabled={readOnly()}
            value={stream()?.autoDeterrenceCooldownSeconds ?? API_DEFAULTS.autoDeterrenceCooldownSeconds}
            onChange={(v) => saveDebounced({ autoDeterrenceCooldownSeconds: v })}
          />
        </SettingItem>

        {/* Manual deterrence: a latched siren or torch is the operator's
            hot state — the amber presence, like its Led. Red stays for
            faults; a wailing siren is not one. */}
        <span class="nx-label">{t('security.deterrence')}</span>
        <div class="nx-deterrence">
          <SettingItem id="security.siren">
            <Button
              variant={sirenOn() ? 'warning' : 'secondary'}
              size="sm"
              disabled={readOnly() || sirenBusy()}
              onClick={toggleSiren}
              ariaLabel={sirenOn() ? t('security.sirenOff') : t('security.sirenOn')}
            >
              {sirenOn() ? t('security.sirenOff') : t('security.sirenOn')}
            </Button>
          </SettingItem>
          <SettingItem id="security.torch">
            <Button
              variant={torchOn() ? 'warning' : 'secondary'}
              size="sm"
              disabled={readOnly() || torchBusy()}
              onClick={toggleTorch}
              ariaLabel={torchOn() ? t('security.lightOff') : t('security.lightOn')}
            >
              {torchOn() ? t('security.lightOff') : t('security.lightOn')}
            </Button>
          </SettingItem>
        </div>
      </div>
    </Panel>
  )
}
