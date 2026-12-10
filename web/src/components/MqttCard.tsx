import { Show, createSignal } from 'solid-js'
import type { AllSettings } from '../types'
import { API_DEFAULTS } from '../api/defaults'
import SettingsCard from './SettingsCard'
import ToggleRow from './ToggleRow'
import { t } from '../lib/i18n'
import { clampIntText } from '../lib/storageForecast'
import { streamToggle } from '../lib/streamToggle'

interface Props {
  settings: () => AllSettings | null
  updateStreamingAndSave: (patch: Partial<AllSettings['streaming']>) => void
  updateStreamingDebounced: (patch: Partial<AllSettings['streaming']>) => void
}

/**
 * MQTT alert forwarding: motion/sound/tamper events publish to the user's
 * broker with Home Assistant discovery entities. mqttPassword is write-only —
 * an empty value keeps the stored secret — so like BackupCard's secrets it is
 * bound to a local draft, not the server value: responses always carry a
 * blank password, and binding to them would wipe the input mid-typing on the
 * next settings refresh.
 */
export default function MqttCard(props: Props) {
  const s = () => props.settings()
  const stream = () => s()?.streaming
  const mqttOn = () => stream()?.mqttEnabled ?? API_DEFAULTS.mqttEnabled
  const mqttTlsOn = () => stream()?.mqttTls ?? API_DEFAULTS.mqttTls
  // The plain telemetry toggle reads/saves through the one home for that
  // shape (lib/streamToggle) — the field named once.
  const mqttTelemetry = streamToggle(
    stream,
    'mqttTelemetryEnabled',
    (patch) => props.updateStreamingAndSave(patch),
  )
  const [passwordDraft, setPasswordDraft] = createSignal('')

  return (
    <SettingsCard
      icon={
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.5">
          <circle cx="12" cy="12" r="2" />
          <path d="M16.24 7.76a6 6 0 010 8.49" />
          <path d="M7.76 16.24a6 6 0 010-8.49" />
          <path d="M19.07 4.93a10 10 0 010 14.14" />
          <path d="M4.93 19.07a10 10 0 010-14.14" />
        </svg>
      }
      title={t('mqtt.title')}
    >
      <div class="field-group">
        <ToggleRow
          id="mqtt-toggle"
          label={t('mqtt.enable')}
          checked={mqttOn()}
          onToggle={() => props.updateStreamingAndSave({ mqttEnabled: !mqttOn() })}
          hint={t('mqtt.desc')}
        />
      </div>

      <Show when={mqttOn()}>
        <div class="field-group">
          <ToggleRow
            id="mqtt-telemetry-toggle"
            label={t('mqtt.telemetry')}
            checked={mqttTelemetry.checked()}
            onToggle={mqttTelemetry.onToggle}
            hint={t('mqtt.telemetryDesc')}
          />
        </div>
        <div class="field-group">
          <div class="field-row">
            <span class="field-label">{t('mqtt.host')}</span>
          </div>
          <input
            id="mqtt-broker-host"
            type="text"
            class="field-input field-input-full"
            autocomplete="off"
            placeholder={t('mqtt.hostPlaceholder')}
            value={stream()?.mqttBrokerHost ?? API_DEFAULTS.mqttBrokerHost}
            onInput={(e) => props.updateStreamingDebounced({ mqttBrokerHost: e.currentTarget.value })}
          />
        </div>

        <div class="field-group">
          <div class="field-row">
            <span class="field-label">{t('mqtt.port')}</span>
          </div>
          <input
            id="mqtt-broker-port"
            type="number"
            class="field-input field-input-full"
            min={API_DEFAULTS.mqttBrokerPortMin}
            max={API_DEFAULTS.mqttBrokerPortMax}
            value={stream()?.mqttBrokerPort ?? API_DEFAULTS.mqttBrokerPort}
            onInput={(e) => {
              // Parity with the next MqttPanel: min/max stop the spinners but
              // not free-typed text, so clamp explicitly via the one ladder
              // in lib/storageForecast (the classic card previously saved
              // the unclamped integer to the optimistic mirror).
              const v = clampIntText(e.currentTarget.value, API_DEFAULTS.mqttBrokerPortMin, API_DEFAULTS.mqttBrokerPortMax)
              if (v !== null) props.updateStreamingDebounced({ mqttBrokerPort: v })
            }}
          />
        </div>

        <div class="field-group">
          <ToggleRow
            id="mqtt-tls-toggle"
            label={t('mqtt.tls')}
            checked={mqttTlsOn()}
            onToggle={() => props.updateStreamingAndSave({ mqttTls: !mqttTlsOn() })}
          />
        </div>

        <div class="field-group">
          <div class="field-row">
            <span class="field-label">{t('common.username')}</span>
          </div>
          <input
            id="mqtt-username"
            type="text"
            class="field-input field-input-full"
            autocomplete="off"
            value={stream()?.mqttUsername ?? API_DEFAULTS.mqttUsername}
            onInput={(e) => props.updateStreamingDebounced({ mqttUsername: e.currentTarget.value })}
          />
        </div>

        <div class="field-group">
          <div class="field-row">
            <span class="field-label">{t('common.password')}</span>
          </div>
          <input
            id="mqtt-password"
            type="password"
            class="field-input field-input-full"
            autocomplete="new-password"
            placeholder={t('common.unchanged')}
            value={passwordDraft()}
            onInput={(e) => {
              setPasswordDraft(e.currentTarget.value)
              props.updateStreamingDebounced({ mqttPassword: e.currentTarget.value })
            }}
          />
        </div>

        <div class="field-group">
          <div class="field-row">
            <span class="field-label">{t('mqtt.prefix')}</span>
          </div>
          <input
            id="mqtt-discovery-prefix"
            type="text"
            class="field-input field-input-full"
            autocomplete="off"
            placeholder={t('mqtt.prefixPlaceholder')}
            value={stream()?.mqttDiscoveryPrefix ?? API_DEFAULTS.mqttDiscoveryPrefix}
            onInput={(e) => props.updateStreamingDebounced({ mqttDiscoveryPrefix: e.currentTarget.value })}
          />
        </div>
      </Show>
    </SettingsCard>
  )
}
