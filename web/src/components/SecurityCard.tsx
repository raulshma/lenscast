import { For, Show } from 'solid-js'
import type { AllSettings, DeviceStatus } from '../types'
import { API_DEFAULTS } from '../api/defaults'
import { isDayArmed } from '../armDays'
import SettingsCard from './SettingsCard'
import ToggleRow from './ToggleRow'
import { automationDayLabelKey } from '../lib/automation'
import { t } from '../lib/i18n'
import { zoneBBoxOf } from '../lib/maskingZonePolicy'
import {
  MINUTES_PER_DAY,
  createSecurityForm,
  minutesToLabel,
  webhookHeadersWarning,
} from '../hooks/useSecurityForm'

interface Props {
  settings: () => AllSettings | null
  status: () => DeviceStatus | null
  updateStreamingAndSave: (patch: Partial<AllSettings['streaming']>) => void
  updateStreamingDebounced: (patch: Partial<AllSettings['streaming']>) => void
}

/**
 * Security camera surface: motion detection (zones + sensitivity + schedule +
 * recording trigger), sound detection, webhook alerting, and the deterrence
 * actions (siren + torch). The zone editor mirrors the privacy-masking card's
 * normalized-rect model; zones are inclusive — motion inside them counts.
 *
 * Behavior lives in hooks/useSecurityForm (createSecurityForm, the
 * useCameraControls factory pattern); this file is the classic thin skin —
 * security-card markup only.
 */
export default function SecurityCard(props: Props) {
  const form = createSecurityForm({
    settings: props.settings,
    status: props.status,
    save: props.updateStreamingAndSave,
    saveDebounced: props.updateStreamingDebounced,
  })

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
          checked={form.motionOn()}
          onToggle={() => form.setMotionDetection(!form.motionOn())}
        />
      </div>

      <Show when={form.motionOn()}>
        <div class="field-group">
          <div class="field-row">
            <span class="field-label">{t('security.sensitivity')}</span>
            <span class="field-value">{form.motionSensitivityPercent()}%</span>
          </div>
          <input
            id="motion-sensitivity-slider"
            type="range"
            class="custom-range"
            min={API_DEFAULTS.motionSensitivityMinPercent}
            max={API_DEFAULTS.motionSensitivityMaxPercent}
            step={1}
            value={form.motionSensitivityPercent()}
            onInput={(e) => form.saveDebounced({ motionSensitivityPercent: parseInt(e.currentTarget.value) })}
          />
          <div class="field-row">
            <span class="field-label">{t('security.cooldown')}</span>
            <span class="field-value">{form.motionCooldownSeconds()}s</span>
          </div>
          <input
            id="motion-cooldown-slider"
            type="range"
            class="custom-range"
            min={API_DEFAULTS.detectionCooldownMinSeconds}
            max={API_DEFAULTS.detectionCooldownMaxSeconds}
            step={1}
            value={form.motionCooldownSeconds()}
            onInput={(e) => form.saveDebounced({ motionCooldownSeconds: parseInt(e.currentTarget.value) })}
          />
        </div>

        <div class="field-group">
          <ToggleRow
            id="motion-rec-toggle"
            label={t('security.recordOnMotion')}
            checked={form.motionRecordingOn()}
            onToggle={() => form.save({ motionRecordingEnabled: !form.motionRecordingOn() })}
          />
          <Show when={form.motionRecordingOn()}>
            <div class="field-row">
              <span class="field-label">{t('security.preRoll')}</span>
              <span class="field-value">{form.motionPreRollSeconds()}s</span>
            </div>
            <input
              id="motion-preroll-slider"
              type="range"
              class="custom-range"
              min={API_DEFAULTS.motionPreRollMinSeconds}
              max={API_DEFAULTS.motionPreRollMaxSeconds}
              step={1}
              value={form.motionPreRollSeconds()}
              onInput={(e) => form.saveDebounced({ motionPreRollSeconds: parseInt(e.currentTarget.value) })}
            />
            <p class="field-hint">{t('security.preRollHint')}</p>
          </Show>
          <div class="field-row">
            <span class="field-label">{t('security.postRoll')}</span>
            <span class="field-value">{form.motionPostRollSeconds()}s</span>
          </div>
          <input
            id="motion-postroll-slider"
            type="range"
            class="custom-range"
            min={API_DEFAULTS.motionPostRollMinSeconds}
            max={API_DEFAULTS.motionPostRollMaxSeconds}
            step={5}
            value={form.motionPostRollSeconds()}
            onInput={(e) => form.saveDebounced({ motionPostRollSeconds: parseInt(e.currentTarget.value) })}
          />
        </div>

        {/* Arm schedule */}
        <div class="field-group">
          <ToggleRow
            id="motion-schedule-toggle"
            label={t('security.armSchedule')}
            checked={form.armScheduleOn()}
            onToggle={() => form.save({ motionArmScheduleEnabled: !form.armScheduleOn() })}
          />
          <Show when={form.armScheduleOn()}>
            <div class="field-row">
              <span class="field-label">{t('security.from')}</span>
              <span class="field-value">{minutesToLabel(form.armStartMinute())}</span>
            </div>
            <input
              id="motion-arm-start"
              type="range"
              class="custom-range"
              min={0}
              max={MINUTES_PER_DAY - 1}
              step={15}
              value={form.armStartMinute()}
              onInput={(e) => form.saveDebounced({ motionArmStartMinute: parseInt(e.currentTarget.value) })}
            />
            <div class="field-row">
              <span class="field-label">{t('security.until')}</span>
              <span class="field-value">{minutesToLabel(form.armEndMinute())}</span>
            </div>
            <input
              id="motion-arm-end"
              type="range"
              class="custom-range"
              min={0}
              max={MINUTES_PER_DAY - 1}
              step={15}
              value={form.armEndMinute()}
              onInput={(e) => form.saveDebounced({ motionArmEndMinute: parseInt(e.currentTarget.value) })}
            />
            <div class="field-row">
              <span class="field-label">{t('security.days')}</span>
              <span class="field-value">{form.armedDayCount()}/7</span>
            </div>
            <div class="arm-days-row" role="group" aria-label={t('security.armDaysAria')}>
              <For each={[0, 1, 2, 3, 4, 5, 6]}>
                {(day) => (
                  <button
                    type="button"
                    class="arm-day-chip"
                    classList={{ active: isDayArmed(form.armDaysMask(), day) }}
                    onClick={() => form.toggleArmDay(day)}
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
            <button type="button" class="action-btn action-btn-ghost" onClick={form.addZone}>
              <span>{t('security.addZone')}</span>
            </button>
          </div>
          <Show when={form.zones().length === 0}>
            <div class="status-banner status-banner-info stream-mode-hint" role="note">
              <span class="status-banner-dot" aria-hidden="true" />
              <span>{t('security.noZones')}</span>
            </div>
          </Show>
          <For each={form.zones()}>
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
                      onChange={() => form.patchZone(zone.id, { enabled: !zone.enabled })}
                    />
                    <span class="toggle-slider" />
                  </label>
                  <button type="button" class="client-kick-btn" onClick={() => form.removeZone(zone.id)}>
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
          checked={form.soundOn()}
          onToggle={() => form.save({ soundDetectionEnabled: !form.soundOn() })}
        />
        <Show when={form.soundOn()}>
          <div class="field-row">
            <span class="field-label">{t('security.threshold')}</span>
            <span class="field-value">{form.soundThresholdPercent()}%</span>
          </div>
          <input
            id="sound-threshold-slider"
            type="range"
            class="custom-range"
            min={API_DEFAULTS.soundThresholdMinPercent}
            max={API_DEFAULTS.soundThresholdMaxPercent}
            step={1}
            value={form.soundThresholdPercent()}
            onInput={(e) => form.saveDebounced({ soundThresholdPercent: parseInt(e.currentTarget.value) })}
          />
          <ToggleRow
            id="sound-adaptive-floor-toggle"
            label={t('security.adaptiveFloor')}
            checked={form.soundAdaptiveNoiseFloor()}
            onToggle={() =>
              form.save({
                soundAdaptiveNoiseFloor: !form.soundAdaptiveNoiseFloor(),
              })
            }
          />
          <Show when={form.soundAdaptiveNoiseFloor()}>
            <div class="stream-mode-hint" style="margin-top: -4px">
              {t('security.adaptiveFloorDesc')}
            </div>
          </Show>
          <div class="field-row">
            <span class="field-label">{t('security.cooldown')}</span>
            <span class="field-value">{form.soundCooldownSeconds()}s</span>
          </div>
          <input
            id="sound-cooldown-slider"
            type="range"
            class="custom-range"
            min={API_DEFAULTS.detectionCooldownMinSeconds}
            max={API_DEFAULTS.detectionCooldownMaxSeconds}
            step={1}
            value={form.soundCooldownSeconds()}
            onInput={(e) => form.saveDebounced({ soundCooldownSeconds: parseInt(e.currentTarget.value) })}
          />
          <ToggleRow
            id="sound-rec-toggle"
            label={t('security.recordOnSound')}
            checked={form.soundRecordingOn()}
            onToggle={() => form.save({ soundRecordingEnabled: !form.soundRecordingOn() })}
          />
          <Show when={form.soundRecordingOn()}>
            <div class="status-banner status-banner-info stream-mode-hint" role="note">
              <span class="status-banner-dot" aria-hidden="true" />
              <span>{t('security.recordOnSoundDesc')}</span>
            </div>
          </Show>
        </Show>
      </div>

      {/* Object detection (ML) — a filter on motion. The switch writes by the
          shared rule (lib/mlMotionPolicy), and what stands under it keys on
          the gate running (`mlActive`), not on its switch: motion off under
          it leaves it on but inactive, and the banner says so with the way
          back. The model download stays open either way (issue #42). */}
      <div class="field-group">
        <ToggleRow
          id="ml-detection-toggle"
          label={t('security.ml')}
          checked={form.mlOn()}
          onToggle={() => form.setMlDetection(!form.mlOn())}
        />
        <Show
          when={!form.mlInactive()}
          fallback={
            <div class="status-banner status-banner-warning stream-mode-hint stream-mode-hint-with-action" role="note" aria-live="polite">
              <span class="status-banner-dot" aria-hidden="true" />
              <span>{t('security.mlInactive')}</span>
              <button
                type="button"
                class="action-btn action-btn-ghost"
                id="ml-turn-motion-on"
                onClick={form.turnMotionOn}
              >
                {t('security.turnMotionOn')}
              </button>
            </div>
          }
        >
          <div class="status-banner status-banner-info stream-mode-hint" role="note" aria-live="polite">
            <span class="status-banner-dot" aria-hidden="true" />
            <span>{t('security.mlDesc')}</span>
          </div>
        </Show>
        <div class="field-row">
          <span class="field-label">{t('security.minConfidence')}</span>
          <span class="field-value">{form.mlMinScorePercent()}%</span>
        </div>
        <input
          id="ml-min-score-slider"
          type="range"
          class="custom-range"
          min={API_DEFAULTS.mlMinScoreMinPercent}
          max={API_DEFAULTS.mlMinScoreMaxPercent}
          step={5}
          disabled={!form.mlActive()}
          value={form.mlMinScorePercent()}
          onInput={(e) => form.saveDebounced({ mlMinScorePercent: parseInt(e.currentTarget.value) })}
        />
        <div class="field-row">
          <span class="field-label">{t('security.alertClasses')}</span>
        </div>
        <div class="field-group">
          <ToggleRow
            id="ml-person-toggle"
            label={t('security.people')}
            checked={form.mlPersonOn()}
            disabled={!form.mlActive()}
            onToggle={() => form.save({ mlIncludePerson: !form.mlPersonOn() })}
          />
          <ToggleRow
            id="ml-pets-toggle"
            label={t('security.animals')}
            checked={form.mlPetsOn()}
            disabled={!form.mlActive()}
            onToggle={() => form.save({ mlIncludePets: !form.mlPetsOn() })}
          />
          <ToggleRow
            id="ml-vehicles-toggle"
            label={t('security.vehicles')}
            checked={form.mlVehiclesOn()}
            disabled={!form.mlActive()}
            onToggle={() => form.save({ mlIncludeVehicles: !form.mlVehiclesOn() })}
          />
        </div>
        <div class="field-row">
          <span class="field-label">{t('security.model')}</span>
          <span class="field-value">{form.mlModelView().status}</span>
        </div>
        <Show when={form.mlModelView().showError}>
          <div class="field-row">
            <span class="field-value">{form.mlModelError()}</span>
          </div>
        </Show>
        <Show when={form.mlModelView().button}>
          {(button) => (
            <button
              type="button"
              class="action-btn action-btn-ghost"
              id="ml-model-download"
              disabled={button().disabled}
              onClick={form.downloadModel}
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
          checked={form.continuousOn()}
          onToggle={() => form.save({ continuousRecording: !form.continuousOn() })}
        />
        <div class="status-banner status-banner-info stream-mode-hint" role="note" aria-live="polite">
          <span class="status-banner-dot" aria-hidden="true" />
          <span>{t('security.continuousDesc')}</span>
        </div>
        <div class="field-row">
          <span class="field-label">{t('security.segmentLength')}</span>
          <span class="field-value">{form.continuousSegmentMinutes()} min</span>
        </div>
        <input
          id="continuous-segment-slider"
          type="range"
          class="custom-range"
          min={API_DEFAULTS.continuousSegmentMinMinutes}
          max={API_DEFAULTS.continuousSegmentMaxMinutes}
          step={5}
          disabled={!form.continuousOn()}
          value={form.continuousSegmentMinutes()}
          onInput={(e) => form.saveDebounced({ continuousSegmentMinutes: parseInt(e.currentTarget.value) })}
        />
      </div>

      {/* On-device alerts and tamper */}
      <div class="field-group">
        <ToggleRow
          id="local-alerts-toggle"
          label={t('security.localAlerts')}
          checked={form.localAlertsOn()}
          onToggle={() => form.save({ detectionNotificationsEnabled: !form.localAlertsOn() })}
        />
        <Show when={form.localAlertsOn()}>
          <ToggleRow
            id="quiet-hours-toggle"
            label={t('security.quietHours')}
            checked={form.quietHoursOn()}
            onToggle={() => form.save({ alertQuietHoursEnabled: !form.quietHoursOn() })}
          />
          <Show when={form.quietHoursOn()}>
            <div class="field-row">
              <span class="field-label">{t('security.quietFrom')}</span>
              <span class="field-value">{minutesToLabel(form.alertQuietHoursStartMinute())}</span>
            </div>
            <input
              id="quiet-hours-start"
              type="range"
              class="custom-range"
              min={0}
              max={MINUTES_PER_DAY - 1}
              step={15}
              value={form.alertQuietHoursStartMinute()}
              onInput={(e) => form.saveDebounced({ alertQuietHoursStartMinute: parseInt(e.currentTarget.value) })}
            />
            <div class="field-row">
              <span class="field-label">{t('security.quietUntil')}</span>
              <span class="field-value">{minutesToLabel(form.alertQuietHoursEndMinute())}</span>
            </div>
            <input
              id="quiet-hours-end"
              type="range"
              class="custom-range"
              min={0}
              max={MINUTES_PER_DAY - 1}
              step={15}
              value={form.alertQuietHoursEndMinute()}
              onInput={(e) => form.saveDebounced({ alertQuietHoursEndMinute: parseInt(e.currentTarget.value) })}
            />
            <div class="stream-mode-hint" style="margin-top: -4px">
              {t('security.quietDesc')}
            </div>
          </Show>
        </Show>
        <ToggleRow
          id="tamper-toggle"
          label={t('security.tamper')}
          checked={form.tamperOn()}
          onToggle={() => form.save({ tamperDetectionEnabled: !form.tamperOn() })}
        />
      </div>

      {/* Webhook alerts */}
      <div class="field-group">
        <ToggleRow
          id="webhook-toggle"
          label={t('security.webhook')}
          checked={form.webhookOn()}
          onToggle={() => form.save({ webhookEnabled: !form.webhookOn() })}
        />
        <Show when={form.webhookOn()}>
          <input
            id="webhook-url"
            type="url"
            class="field-input field-input-full"
            placeholder={t('security.webhookUrlPlaceholder')}
            value={form.webhookUrl()}
            onInput={(e) => form.saveDebounced({ webhookUrl: e.currentTarget.value })}
          />
          <input
            id="webhook-headers"
            type="text"
            class="field-input field-input-full"
            placeholder={t('security.webhookHeadersPlaceholder')}
            value={form.webhookHeaders()}
            onInput={(e) => form.saveDebounced({ webhookHeaders: e.currentTarget.value })}
          />
          <Show when={webhookHeadersWarning(form.webhookHeaders())}>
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
          disabled={form.testAlertBusy()}
          onClick={form.sendTestAlertNow}
        >
          {form.testAlertBusy() ? t('security.sending') : t('security.sendTestAlert')}
        </button>
        <Show when={form.testAlertResult()}>
          <span class="clients-cap-row" role="status" aria-live="polite">
            {form.testAlertResult()}
          </span>
        </Show>
      </div>

      {/* Deterrence automation */}
      <div class="field-group">
        <ToggleRow
          id="auto-siren-toggle"
          label={t('security.autoSiren')}
          checked={form.autoSirenOn()}
          onToggle={() => form.save({ autoSiren: !form.autoSirenOn() })}
        />
        <Show when={form.autoSirenOn()}>
          <div class="field-row">
            <span class="field-label">{t('security.sirenDuration')}</span>
            <span class="field-value">{form.sirenDurationSeconds()}s</span>
          </div>
          <input
            id="siren-duration-slider"
            type="range"
            class="custom-range"
            min={API_DEFAULTS.sirenDurationMinSeconds}
            max={API_DEFAULTS.sirenDurationMaxSeconds}
            step={1}
            value={form.sirenDurationSeconds()}
            onInput={(e) => form.saveDebounced({ sirenDurationSeconds: parseInt(e.currentTarget.value) })}
          />
        </Show>
        <ToggleRow
          id="auto-torch-toggle"
          label={t('security.autoTorch')}
          checked={form.autoTorchOn()}
          onToggle={() => form.save({ autoTorch: !form.autoTorchOn() })}
        />
        <div class="field-row">
          <span class="field-label">{t('security.retriggerCooldown')}</span>
          <span class="field-value">{form.autoDeterrenceCooldownSeconds()}s</span>
        </div>
        <input
          id="deterrence-cooldown-slider"
          type="range"
          class="custom-range"
          min={API_DEFAULTS.deterrenceCooldownMinSeconds}
          max={API_DEFAULTS.deterrenceCooldownMaxSeconds}
          step={5}
          value={form.autoDeterrenceCooldownSeconds()}
          onInput={(e) => form.saveDebounced({ autoDeterrenceCooldownSeconds: parseInt(e.currentTarget.value) })}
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
            class={`action-btn ${form.sirenOn() ? 'action-btn-warning' : 'action-btn-success'}`}
            disabled={form.sirenBusy()}
            onClick={form.toggleSiren}
          >
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
              <path d="M11 5L6 9H2v6h4l5 4V5z" />
              <path d="M19.07 4.93a10 10 0 010 14.14" />
            </svg>
            <span>{form.sirenOn() ? t('security.sirenOff') : t('security.sirenOn')}</span>
          </button>
          <button
            type="button"
            class={`action-btn ${form.torchOn() ? 'action-btn-warning' : 'action-btn-ghost'}`}
            disabled={form.torchBusy()}
            onClick={form.toggleTorch}
          >
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
              <path d="M9 18h6M10 22h4M12 2a7 7 0 00-4 12.7c.6.5 1 1.4 1 2.3h6c0-.9.4-1.8 1-2.3A7 7 0 0012 2z" />
            </svg>
            <span>{form.torchOn() ? t('security.lightOff') : t('security.lightOn')}</span>
          </button>
        </div>
      </div>
    </SettingsCard>
  )
}
