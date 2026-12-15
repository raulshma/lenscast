import { For, Show } from 'solid-js'
import type { AllSettings, DeviceStatus, MotionZone } from '../../../../types'
import { API_DEFAULTS } from '../../../../api/defaults'
import { isDayArmed } from '../../../../armDays'
import { automationDayLabelKey, dayListLabel, isEveryDayMask } from '../../../../lib/automation'
import { t } from '../../../../lib/i18n'
import { zoneBBoxOf } from '../../../../lib/maskingZonePolicy'
import { hashRouter } from '../../../../lib/router'
import { startMotionEdit } from '../../../../lib/maskEditStore'
import { motionZoneEditKind } from '../../../../lib/zoneEditKind'
import {
  MINUTES_PER_DAY,
  createSecurityForm,
  minutesToLabel,
  webhookHeadersWarning,
} from '../../../../hooks/useSecurityForm'
import { webStreamActive } from '../live/masking/webStreamActive'
import { Panel, ToggleField, SliderField, FieldRow, TextInput, Button, Empty } from '../../ui'
import { SettingItem, useInspectorReadOnly } from '../../ui/SettingItem'
import {
  MlDetectionField,
  MotionDetectionField,
  MotionSensitivityField,
  SirenField,
  SoundDetectionField,
  TestAlertField,
  TorchField,
  type ControlFieldProps,
} from '../system/cards/fields'
import MotionDiagnostics from './MotionDiagnostics'

interface Props {
  settings: () => AllSettings | null
  status: () => DeviceStatus | null
  updateStreamingAndSave: (patch: Partial<AllSettings['streaming']>) => void
  updateStreamingDebounced: (patch: Partial<AllSettings['streaming']>) => void
}

/**
 * Security arming — the config layer under the news, ported from the
 * classic SecurityCard onto the kit with every binding unchanged: motion
 * (zones + sensitivity + schedule + recording trigger), sound, ML object
 * detection, continuous recording, alerts and tamper, webhook alerting,
 * and the deterrence actions (siren + torch). The long form reads as one
 * surface divided into unlabelled hairline sections; Send Test Alert sits
 * in the form's action row as a quiet secondary verb beside its result.
 *
 * Behavior lives in hooks/useSecurityForm (createSecurityForm, the
 * useCameraControls factory pattern); this file is the next thin skin —
 * kit markup only, plus the next-only Live-editor entry below (arming the
 * motion-zone editor and routing to Live is this shell's navigation, the
 * GalleryPager `onOpenItem` shape).
 */
export default function SecurityPanel(props: Props) {
  const inspectorReadOnly = useInspectorReadOnly()
  const form = createSecurityForm({
    settings: props.settings,
    status: props.status,
    save: props.updateStreamingAndSave,
    saveDebounced: props.updateStreamingDebounced,
    readOnly: inspectorReadOnly,
  })
  const readOnly = form.readOnly
  // The shared fields (motion/sound/ml toggles, sensitivity, test alert,
  // siren/torch) take this panel's existing bundle; the form keeps owning
  // every other control's state and the classic skin's bindings. The
  // deterrence fields render over the form's own bundle (`form.deterrence`)
  // — presentational only, so this panel runs exactly one mirror effect,
  // not a second live siren/torch/test-alert set beside the form's.
  const fieldProps: ControlFieldProps = {
    settings: props.settings,
    status: props.status,
    updateStreamingAndSave: form.save,
    updateStreamingDebounced: form.saveDebounced,
    readOnly,
    deterrence: form.deterrence,
    variant: 'builtin',
  }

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

  return (
    // The class scopes the Detection view's two-column section flow
    // (layout.css) to this panel in that view; the Live inspector's copy
    // keeps the single column.
    <Panel title={t('security.title')} class="nx-security-panel">
      {/* Motion */}
      <div class="nx-security-section">
        <SettingItem id="security.motion">
          <MotionDetectionField {...fieldProps} />
        </SettingItem>

        <Show when={form.motionOn()}>
          <SettingItem id="security.motionSensitivity">
            <MotionSensitivityField {...fieldProps} />
          </SettingItem>
          <SliderField
            label={t('security.cooldown')}
            hint={t('security.motionCooldownHint')}
            display={`${form.motionCooldownSeconds()}s`}
            min={API_DEFAULTS.detectionCooldownMinSeconds}
            max={API_DEFAULTS.detectionCooldownMaxSeconds}
            step={1}
            disabled={readOnly()}
            value={form.motionCooldownSeconds()}
            onChange={(v) => form.saveDebounced({ motionCooldownSeconds: v })}
          />

          <ToggleField
            label={t('security.recordOnMotion')}
            checked={form.motionRecordingOn()}
            disabled={readOnly()}
            onChange={() => form.save({ motionRecordingEnabled: !form.motionRecordingOn() })}
          />
          <Show when={form.motionRecordingOn()}>
            <SliderField
              label={t('security.preRoll')}
              hint={t('security.preRollHint')}
              display={`${form.motionPreRollSeconds()}s`}
              min={API_DEFAULTS.motionPreRollMinSeconds}
              max={API_DEFAULTS.motionPreRollMaxSeconds}
              step={1}
              disabled={readOnly()}
              value={form.motionPreRollSeconds()}
              onChange={(v) => form.saveDebounced({ motionPreRollSeconds: v })}
            />
            <SliderField
              label={t('security.postRoll')}
              hint={t('security.postRollHint')}
              display={`${form.motionPostRollSeconds()}s`}
              min={API_DEFAULTS.motionPostRollMinSeconds}
              max={API_DEFAULTS.motionPostRollMaxSeconds}
              step={5}
              disabled={readOnly()}
              value={form.motionPostRollSeconds()}
              onChange={(v) => form.saveDebounced({ motionPostRollSeconds: v })}
            />
          </Show>

          {/* Arm schedule */}
          <ToggleField
            label={t('security.armSchedule')}
            checked={form.armScheduleOn()}
            disabled={readOnly()}
            onChange={() => form.save({ motionArmScheduleEnabled: !form.armScheduleOn() })}
          />
          <Show when={form.armScheduleOn()}>
            <SliderField
              label={t('security.from')}
              display={minutesToLabel(form.armStartMinute())}
              min={0}
              max={MINUTES_PER_DAY - 1}
              step={15}
              disabled={readOnly()}
              value={form.armStartMinute()}
              onChange={(v) => form.saveDebounced({ motionArmStartMinute: v })}
            />
            <SliderField
              label={t('security.until')}
              display={minutesToLabel(form.armEndMinute())}
              min={0}
              max={MINUTES_PER_DAY - 1}
              step={15}
              disabled={readOnly()}
              value={form.armEndMinute()}
              onChange={(v) => form.saveDebounced({ motionArmEndMinute: v })}
            />
            {/* The chips are the wired controls; the sentence below carries
                the reading — the schedule stays prose, not a chip wall. */}
            <div class="nx-arm-days" role="group" aria-label={t('security.armDaysAria')}>
              <For each={[0, 1, 2, 3, 4, 5, 6]}>
                {(day) => (
                  <button
                    type="button"
                    class="nx-daychip"
                    classList={{ 'nx-daychip-active': isDayArmed(form.armDaysMask(), day) }}
                    disabled={readOnly()}
                    onClick={() => form.toggleArmDay(day)}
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
                {isEveryDayMask(form.armDaysMask())
                  ? t('automation.daysEveryDay')
                  : dayListLabel(form.armDaysMask(), t)}
              </span>
              <span class="nx-arm-summary-time nx-mono">
                {form.armStartMinute() === form.armEndMinute()
                  ? t('security.allDay')
                  : `${minutesToLabel(form.armStartMinute())}–${minutesToLabel(form.armEndMinute())}`}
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
            <Button size="sm" variant="ghost" onClick={form.addZone} disabled={readOnly()} ariaLabel={t('security.addZone')}>
              {t('security.addZone')}
            </Button>
          </FieldRow>
          <Show when={form.zones().length === 0}>
            <Empty title={t('security.noZones')} />
          </Show>
          <For each={form.zones()}>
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
                      onChange={() => form.patchZone(zone.id, { enabled: !zone.enabled })}
                    />
                    <span class="nx-switch-track" aria-hidden="true" />
                    <span class="nx-switch-thumb" aria-hidden="true" />
                  </label>
                  <Button size="sm" variant="danger-soft" onClick={() => form.removeZone(zone.id)} disabled={readOnly()} ariaLabel={t('security.remove')}>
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
          <SoundDetectionField {...fieldProps} />
        </SettingItem>
        <Show when={form.soundOn()}>
          <SliderField
            label={t('security.threshold')}
            display={`${form.soundThresholdPercent()}%`}
            min={API_DEFAULTS.soundThresholdMinPercent}
            max={API_DEFAULTS.soundThresholdMaxPercent}
            step={1}
            disabled={readOnly()}
            value={form.soundThresholdPercent()}
            onChange={(v) => form.saveDebounced({ soundThresholdPercent: v })}
          />
          <ToggleField
            label={t('security.adaptiveFloor')}
            hint={form.soundAdaptiveNoiseFloor() ? t('security.adaptiveFloorDesc') : undefined}
            checked={form.soundAdaptiveNoiseFloor()}
            disabled={readOnly()}
            onChange={() =>
              form.save({
                soundAdaptiveNoiseFloor: !form.soundAdaptiveNoiseFloor(),
              })
            }
          />
          <SliderField
            label={t('security.cooldown')}
            display={`${form.soundCooldownSeconds()}s`}
            min={API_DEFAULTS.detectionCooldownMinSeconds}
            max={API_DEFAULTS.detectionCooldownMaxSeconds}
            step={1}
            disabled={readOnly()}
            value={form.soundCooldownSeconds()}
            onChange={(v) => form.saveDebounced({ soundCooldownSeconds: v })}
          />
          <ToggleField
            label={t('security.recordOnSound')}
            hint={form.soundRecordingOn() ? t('security.recordOnSoundDesc') : undefined}
            checked={form.soundRecordingOn()}
            disabled={readOnly()}
            onChange={() => form.save({ soundRecordingEnabled: !form.soundRecordingOn() })}
          />
        </Show>
      </div>

      {/* Object detection (ML) — a filter on motion. The switch is the
          shared field (it writes by lib/mlMotionPolicy); what stands under
          it keys on the gate running (`mlActive`), not on its switch. Motion
          off under it leaves it on but inactive: the banner says so, with
          the way back. The model download stays open either way (issue #42). */}
      <div class="nx-security-section">
        <SettingItem id="security.ml">
          <MlDetectionField {...fieldProps} />
          <Show when={form.mlInactive()}>
            <div class="nx-banner nx-banner-warning nx-banner-with-action" role="status">
              <span>{t('security.mlInactive')}</span>
              <Button size="sm" variant="secondary" disabled={readOnly()} onClick={form.turnMotionOn}>
                {t('security.turnMotionOn')}
              </Button>
            </div>
          </Show>
        </SettingItem>
        <SliderField
          label={t('security.minConfidence')}
          display={`${form.mlMinScorePercent()}%`}
          min={API_DEFAULTS.mlMinScoreMinPercent}
          max={API_DEFAULTS.mlMinScoreMaxPercent}
          step={5}
          disabled={!form.mlActive() || readOnly()}
          value={form.mlMinScorePercent()}
          onChange={(v) => form.saveDebounced({ mlMinScorePercent: v })}
        />
        <span class="nx-label">{t('security.alertClasses')}</span>
        <ToggleField
          label={t('security.people')}
          checked={form.mlPersonOn()}
          disabled={!form.mlActive() || readOnly()}
          onChange={() => form.save({ mlIncludePerson: !form.mlPersonOn() })}
        />
        <ToggleField
          label={t('security.animals')}
          checked={form.mlPetsOn()}
          disabled={!form.mlActive() || readOnly()}
          onChange={() => form.save({ mlIncludePets: !form.mlPetsOn() })}
        />
        <ToggleField
          label={t('security.vehicles')}
          checked={form.mlVehiclesOn()}
          disabled={!form.mlActive() || readOnly()}
          onChange={() => form.save({ mlIncludeVehicles: !form.mlVehiclesOn() })}
        />
        <FieldRow label={t('security.model')}>
          <span class="nx-mono nx-info-value">{form.mlModelView().status}</span>
        </FieldRow>
        <Show when={form.mlModelView().showError}>
          <div class="nx-banner nx-banner-danger" role="alert">{form.mlModelError()}</div>
        </Show>
        <Show when={form.mlModelView().button}>
          {(button) => (
            <Button
              size="sm"
              variant="ghost"
              disabled={readOnly() || button().disabled}
              onClick={form.downloadModel}
              ariaLabel={button().label}
            >
              {button().label}
            </Button>
          )}
        </Show>
      </div>

      {/* Motion diagnostics: what object detection has done with the motion
          it saw. Only while the gate is running — there is nothing to read
          into, or tune, with it off, or on but inactive. The record of
          what it kept back lives in Logs > Suppressed. */}
      <Show when={form.mlActive()}>
        <div class="nx-security-section">
          <SettingItem id="security.diag">
            <MotionDiagnostics />
          </SettingItem>
        </div>
      </Show>

      {/* Continuous recording */}
      <div class="nx-security-section">
        <ToggleField
          label={t('security.continuous')}
          hint={t('security.continuousDesc')}
          checked={form.continuousOn()}
          disabled={readOnly()}
          onChange={() => form.save({ continuousRecording: !form.continuousOn() })}
        />
        <SliderField
          label={t('security.segmentLength')}
          display={`${form.continuousSegmentMinutes()} min`}
          min={API_DEFAULTS.continuousSegmentMinMinutes}
          max={API_DEFAULTS.continuousSegmentMaxMinutes}
          step={5}
          disabled={!form.continuousOn() || readOnly()}
          value={form.continuousSegmentMinutes()}
          onChange={(v) => form.saveDebounced({ continuousSegmentMinutes: v })}
        />
      </div>

      {/* On-device alerts and tamper */}
      <div class="nx-security-section">
        <SettingItem id="security.alerts">
          <ToggleField
            label={t('security.localAlerts')}
            checked={form.localAlertsOn()}
            disabled={readOnly()}
            onChange={() => form.save({ detectionNotificationsEnabled: !form.localAlertsOn() })}
          />
        </SettingItem>
        <Show when={form.localAlertsOn()}>
          <ToggleField
            label={t('security.quietHours')}
            checked={form.quietHoursOn()}
            disabled={readOnly()}
            onChange={() => form.save({ alertQuietHoursEnabled: !form.quietHoursOn() })}
          />
          <Show when={form.quietHoursOn()}>
            <SliderField
              label={t('security.quietFrom')}
              display={minutesToLabel(form.alertQuietHoursStartMinute())}
              min={0}
              max={MINUTES_PER_DAY - 1}
              step={15}
              disabled={readOnly()}
              value={form.alertQuietHoursStartMinute()}
              onChange={(v) => form.saveDebounced({ alertQuietHoursStartMinute: v })}
            />
            <SliderField
              label={t('security.quietUntil')}
              display={minutesToLabel(form.alertQuietHoursEndMinute())}
              min={0}
              max={MINUTES_PER_DAY - 1}
              step={15}
              disabled={readOnly()}
              value={form.alertQuietHoursEndMinute()}
              onChange={(v) => form.saveDebounced({ alertQuietHoursEndMinute: v })}
            />
          </Show>
        </Show>
        <ToggleField
          label={t('security.tamper')}
          checked={form.tamperOn()}
          disabled={readOnly()}
          onChange={() => form.save({ tamperDetectionEnabled: !form.tamperOn() })}
        />
      </div>

      {/* Webhook alerts */}
      <div class="nx-security-section">
        <SettingItem id="security.webhook">
          <ToggleField
            label={t('security.webhook')}
            checked={form.webhookOn()}
            disabled={readOnly()}
            onChange={() => form.save({ webhookEnabled: !form.webhookOn() })}
          />
        </SettingItem>
        <Show when={form.webhookOn()}>
          <TextInput
            mono
            type="url"
            placeholder={t('security.webhookUrlPlaceholder')}
            value={form.webhookUrl()}
            disabled={readOnly()}
            onInput={(v) => form.saveDebounced({ webhookUrl: v })}
            ariaLabel={t('security.webhook')}
          />
          <TextInput
            mono
            type="text"
            placeholder={t('security.webhookHeadersPlaceholder')}
            value={form.webhookHeaders()}
            disabled={readOnly()}
            onInput={(v) => form.saveDebounced({ webhookHeaders: v })}
            ariaLabel={t('security.webhookHeadersPlaceholder')}
          />
          <Show when={webhookHeadersWarning(form.webhookHeaders())}>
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
          <TestAlertField {...fieldProps} />
        </SettingItem>
      </div>

      {/* Deterrence automation + the manual verbs */}
      <div class="nx-security-section">
        <SettingItem id="security.deterrence">
          <ToggleField
            label={t('security.autoSiren')}
            checked={form.autoSirenOn()}
            disabled={readOnly()}
            onChange={() => form.save({ autoSiren: !form.autoSirenOn() })}
          />
          <Show when={form.autoSirenOn()}>
            <SliderField
              label={t('security.sirenDuration')}
              display={`${form.sirenDurationSeconds()}s`}
              min={API_DEFAULTS.sirenDurationMinSeconds}
              max={API_DEFAULTS.sirenDurationMaxSeconds}
              step={1}
              disabled={readOnly()}
              value={form.sirenDurationSeconds()}
              onChange={(v) => form.saveDebounced({ sirenDurationSeconds: v })}
            />
          </Show>
          <ToggleField
            label={t('security.autoTorch')}
            checked={form.autoTorchOn()}
            disabled={readOnly()}
            onChange={() => form.save({ autoTorch: !form.autoTorchOn() })}
          />
          <SliderField
            label={t('security.retriggerCooldown')}
            display={`${form.autoDeterrenceCooldownSeconds()}s`}
            min={API_DEFAULTS.deterrenceCooldownMinSeconds}
            max={API_DEFAULTS.deterrenceCooldownMaxSeconds}
            step={5}
            disabled={readOnly()}
            value={form.autoDeterrenceCooldownSeconds()}
            onChange={(v) => form.saveDebounced({ autoDeterrenceCooldownSeconds: v })}
          />
        </SettingItem>

        {/* Manual deterrence: a latched siren or torch is the operator's
            hot state — the amber presence, like its Led. Red stays for
            faults; a wailing siren is not one. */}
        <span class="nx-label">{t('security.deterrence')}</span>
        <div class="nx-deterrence">
          <SettingItem id="security.siren">
            <SirenField {...fieldProps} />
          </SettingItem>
          <SettingItem id="security.torch">
            <TorchField {...fieldProps} />
          </SettingItem>
        </div>
      </div>
    </Panel>
  )
}
