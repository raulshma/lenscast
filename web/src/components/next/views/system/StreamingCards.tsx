import { Show, createSignal } from 'solid-js'
import type { AllSettings, DeviceStatus, RtspInputFormat, RtspVideoCodec } from '../../../../types'
import { API_DEFAULTS } from '../../../../api/defaults'
import { t } from '../../../../lib/i18n'
import { bindModeOf, isCustomIpLiteral, seedForCustomBind, unbracketBindValue } from '../../../../lib/bindAddress'
import { streamToggle } from '../../../../lib/streamToggle'
import { copyText } from '../../../../lib/share'
import { Button, Panel, ToggleField, SliderField, FieldRow, Select, Led, TextInput } from '../../ui'
import { SettingItem, useGuardedStreamingSave, useInspectorReadOnly } from '../../ui/SettingItem'
import {
  AdaptiveBitrateField,
  KeepAwakeField,
  RtspEnabledField,
  StreamAudioField,
  StreamResolutionField,
  StreamBitrateField,
  AdaptiveEncodedField,
  RecordingBitrateField,
  SmoothingField,
  WebEnabledField,
  WebQualityField,
  type StreamingFieldProps,
} from './cards/fields'

// The shared video, streaming, audio, HTTPS, RTSP and keep-awake cards use
// the next UI's component kit. Same exports, same props, same bindings —
// the classic App tab (AppSettingsPanel) and the next UI's System view
// compose the same settings from one source. Only the markup moved from
// SettingsCard/ToggleRow/field-* to Panel/ToggleField/SliderField/FieldRow.

export interface StreamingCardProps {
  readOnly?: () => boolean
  status?: () => DeviceStatus | null
  streamActionLoading?: () => boolean
  handleStartRtspStream?: () => void
  handleStopRtspStream?: () => void
  settings: () => AllSettings | null
  updateStreamingAndSave: (patch: Partial<AllSettings['streaming']>) => void
  updateStreamingDebounced: (patch: Partial<AllSettings['streaming']>) => void
  setRecordingConfigAudio: (v: boolean) => void
}

function useToggles(props: StreamingCardProps) {
  const { readOnly, save, saveDebounced } = useGuardedStreamingSave(props, props.readOnly)
  const s = () => props.settings()
  const streaming = () => s()?.streaming
  const setRecordingAudio = (enabled: boolean) => {
    if (!readOnly()) props.setRecordingConfigAudio(enabled)
  }
  return {
    s,
    readOnly,
    save,
    saveDebounced,
    setRecordingAudio,
    adaptiveBitrate: streamToggle(streaming, 'adaptiveBitrateEnabled', save),
    mdns: streamToggle(streaming, 'mdnsEnabled', save),
    onvif: streamToggle(streaming, 'onvifEnabled', save),
    mediaEncryption: streamToggle(streaming, 'mediaEncryptionEnabled', save),
    httpsToggle: streamToggle(streaming, 'httpsEnabled', save),
    rtspTls: streamToggle(streaming, 'rtspTlsEnabled', save),
    rtspSubStream: streamToggle(streaming, 'rtspSubStreamEnabled', save),
    rtspBasicAuthCompat: streamToggle(streaming, 'rtspBasicAuthCompat', save),
    keepAwake: streamToggle(streaming, 'keepAwakeEnabled', save),
  }
}

export function VideoCard(props: StreamingCardProps) {
  const readOnly = useInspectorReadOnly(props.readOnly)
  return (
    <Panel title={t('video.title')}>
      <SettingItem id="streaming.resolution">
        <StreamResolutionField {...props} readOnly={readOnly} variant="builtin" />
      </SettingItem>
      <SettingItem id="streaming.videoBitrate">
        <StreamBitrateField {...props} readOnly={readOnly} variant="builtin" />
      </SettingItem>
      <SettingItem id="streaming.adaptiveEncoded">
        <AdaptiveEncodedField {...props} readOnly={readOnly} variant="builtin" />
      </SettingItem>
      <SettingItem id="streaming.recordingBitrate">
        <RecordingBitrateField {...props} readOnly={readOnly} variant="builtin" />
      </SettingItem>
      <SettingItem id="streaming.skinSmoothing">
        <SmoothingField {...props} readOnly={readOnly} variant="builtin" />
      </SettingItem>
    </Panel>
  )
}

export function WebStreamCard(props: StreamingCardProps & { includeLegacyVideo?: boolean }) {
  const { s, readOnly, save, saveDebounced, mdns, onvif } = useToggles(props)
  const webStreamingEnabled = () => s()?.streaming?.webStreamingEnabled ?? API_DEFAULTS.webStreamingEnabled
  const fieldProps: StreamingFieldProps = {
    settings: props.settings,
    updateStreamingAndSave: props.updateStreamingAndSave,
    updateStreamingDebounced: props.updateStreamingDebounced,
    readOnly,
    variant: 'builtin',
  }

  return (
    <Panel title={t('webstream.title')} badge={<Led tone={webStreamingEnabled() ? 'ok' : 'off'} />}>
      <SettingItem id="streaming.webEnabled">
        <WebEnabledField {...fieldProps} />
      </SettingItem>

      {/* Preserve existing inspector layouts until a separate Video section is present. */}
      <Show when={props.includeLegacyVideo}>
        <SettingItem id="streaming.resolution">
          <StreamResolutionField {...fieldProps} />
        </SettingItem>
        <AdaptiveEncodedField {...fieldProps} />
      </Show>

      <SettingItem id="streaming.webQuality">
        <WebQualityField {...fieldProps} />
      </SettingItem>

      <SettingItem id="streaming.adaptiveBitrate">
        <AdaptiveBitrateField {...fieldProps} />
      </SettingItem>
      <ToggleField
        label={t('webstream.showPreview')}
        checked={s()?.streaming?.showPreview ?? API_DEFAULTS.showPreview}
        disabled={!webStreamingEnabled() || readOnly()}
        onChange={() => save({ showPreview: !(s()?.streaming?.showPreview ?? API_DEFAULTS.showPreview) })}
      />

      <ToggleField
        label={t('webstream.mdns')}
        hint={t('webstream.mdnsDesc')}
        checked={mdns.checked()}
        disabled={readOnly()}
        onChange={mdns.onToggle}
      />

      <ToggleField
        label={t('webstream.onvif')}
        hint={t('webstream.onvifDesc')}
        checked={onvif.checked()}
        disabled={readOnly()}
        onChange={onvif.onToggle}
      />
    </Panel>
  )
}

export function AudioCard(props: StreamingCardProps) {
  const { s, readOnly, save, saveDebounced, setRecordingAudio, mediaEncryption } = useToggles(props)
  return (
    <Panel title={t('audio.title')}>
      <SettingItem id="streaming.audioEnabled">
        <StreamAudioField
          settings={props.settings}
          updateStreamingAndSave={props.updateStreamingAndSave}
          updateStreamingDebounced={props.updateStreamingDebounced}
          readOnly={readOnly}
          variant="builtin"
        />
      </SettingItem>

      <ToggleField
        label={t('audio.echo')}
        checked={s()?.streaming?.streamAudioEchoCancellation ?? API_DEFAULTS.streamAudioEchoCancellation}
        disabled={readOnly()}
        onChange={() => save({ streamAudioEchoCancellation: !(s()?.streaming?.streamAudioEchoCancellation ?? API_DEFAULTS.streamAudioEchoCancellation) })}
      />

      <SliderField
        label={t('audio.bitrate')}
        display={`${s()?.streaming?.streamAudioBitrateKbps ?? API_DEFAULTS.streamAudioBitrateKbps} kbps`}
        min={API_DEFAULTS.audioBitrateMinKbps}
        max={API_DEFAULTS.audioBitrateMaxKbps}
        step={16}
        disabled={readOnly()}
        value={s()?.streaming?.streamAudioBitrateKbps ?? API_DEFAULTS.streamAudioBitrateKbps}
        onChange={(v) => saveDebounced({ streamAudioBitrateKbps: v })}
      />

      <FieldRow label={t('audio.channels')}>
        <Select
          value={`${s()?.streaming?.streamAudioChannels ?? API_DEFAULTS.streamAudioChannels}`}
          options={[
            { value: '1', label: t('audio.mono') },
            { value: '2', label: t('audio.stereo') },
          ]}
          disabled={readOnly()}
          onChange={(v) => save({ streamAudioChannels: parseInt(v) })}
          ariaLabel={t('audio.channels')}
        />
      </FieldRow>

      <ToggleField
        label={t('audio.includeRecordings')}
        checked={s()?.streaming?.recordingAudioEnabled ?? API_DEFAULTS.recordingAudioEnabled}
        disabled={readOnly()}
        onChange={() => {
          const newVal = !(s()?.streaming?.recordingAudioEnabled ?? API_DEFAULTS.recordingAudioEnabled)
          save({ recordingAudioEnabled: newVal })
          setRecordingAudio(newVal)
        }}
      />

      <ToggleField
        label={t('webstream.encryptCaptures')}
        hint={t('webstream.encryptCapturesDesc')}
        checked={mediaEncryption.checked()}
        disabled={readOnly()}
        onChange={mediaEncryption.onToggle}
      />
    </Panel>
  )
}

/**
 * The bind-address selector shared by the HTTPS and RTSP cards (issue
 * #44): preset chips over the one persisted string — `all`, `loopback`,
 * or a custom IP literal the draft commits on blur (only when it parses;
 * an invalid draft saves nothing and says so). Narrow binds carry the
 * reachability warning in plain sight: the dashboard changing its own
 * bind may disconnect itself, recoverable from the phone's settings.
 */
function BindField(props: {
  label: string
  value: () => string
  onSave: (value: string) => void
  disabled: () => boolean
}) {
  const [draft, setDraft] = createSignal<string | null>(null)
  const mode = () => bindModeOf(props.value())
  const currentLiteral = () =>
    (isCustomIpLiteral(props.value()) ? unbracketBindValue(props.value()) : seedForCustomBind(props.value()))
  const commit = () => {
    const raw = draft()
    if (raw !== null && isCustomIpLiteral(raw)) props.onSave(unbracketBindValue(raw))
    setDraft(null)
  }
  const draftInvalid = () => {
    const raw = draft()
    return raw !== null && raw.trim() !== '' && !isCustomIpLiteral(raw)
  }
  const rowHint = () =>
    (draftInvalid() ? t('bind.invalid') : mode() === 'custom' ? t('bind.hint') : undefined)
  return (
    <>
      <FieldRow label={props.label} hint={rowHint()}>
        <Select
          value={mode()}
          options={[
            { value: 'all', label: t('bind.all') },
            { value: 'loopback', label: t('bind.loopback') },
            { value: 'custom', label: t('bind.custom') },
          ]}
          disabled={props.disabled()}
          onChange={(v) => {
            setDraft(null)
            props.onSave(v === 'custom' ? seedForCustomBind(props.value()) : v)
          }}
          ariaLabel={props.label}
        />
      </FieldRow>
      <Show when={mode() === 'custom'}>
        <FieldRow label={t('bind.customAddress')}>
          <TextInput
            mono
            value={draft() ?? currentLiteral()}
            placeholder="127.0.0.1"
            disabled={props.disabled()}
            onInput={(v) => setDraft(v)}
            onBlur={commit}
            ariaLabel={t('bind.customAddress')}
          />
        </FieldRow>
      </Show>
      <Show when={mode() !== 'all'}>
        <span class="nx-field-hint">{t('bind.warning')}</span>
      </Show>
    </>
  )
}

export function HttpsCard(props: StreamingCardProps) {
  const { s, readOnly, save, httpsToggle } = useToggles(props)

  return (
    <Panel title={t('https.title')} badge={<Led tone={httpsToggle.checked() ? 'ok' : 'off'} />}>
      <SettingItem id="streaming.httpsEnabled">
        <ToggleField
          label={t('https.serve')}
          hint={t('https.desc')}
          checked={httpsToggle.checked()}
          disabled={readOnly()}
          onChange={httpsToggle.onToggle}
        />
      </SettingItem>
      <SettingItem id="streaming.bindAddress">
        <BindField
          label={t('https.bind')}
          value={() => s()?.streaming?.bindAddress ?? API_DEFAULTS.bindAddress}
          onSave={(v) => save({ bindAddress: v })}
          disabled={readOnly}
        />
      </SettingItem>
    </Panel>
  )
}

export function RtspCard(props: StreamingCardProps) {
  const { s, readOnly, save, saveDebounced, rtspTls, rtspSubStream, rtspBasicAuthCompat } = useToggles(props)
  const live = () => props.status?.()?.streaming
  const active = () => live()?.rtspStreamingActive === true
  const rtspVideoCodec = () => s()?.streaming?.rtspVideoCodec ?? API_DEFAULTS.rtspVideoCodec
  // The port is typed, not just dragged: a slider cannot express 8554
  // precisely on a phone. The draft keeps an in-progress edit alive while
  // each keystroke is out of range (typing "85" on the way to "8554").
  const [portDraft, setPortDraft] = createSignal<string | null>(null)
  const commitPort = () => {
    if (readOnly()) return
    const raw = portDraft()
    if (raw === null) return
    const value = Number.parseInt(raw, 10)
    if (Number.isFinite(value) && value >= API_DEFAULTS.rtspPortMin && value <= API_DEFAULTS.rtspPortMax) {
      save({ rtspPort: value })
    }
    setPortDraft(null)
  }

  return (
    <Panel title={t('rtsp.title')} badge={<Led tone={active() ? 'ok' : 'off'} />}>
      <SettingItem id="streaming.rtspEnabled">
        <RtspEnabledField
          settings={props.settings}
          updateStreamingAndSave={props.updateStreamingAndSave}
          updateStreamingDebounced={props.updateStreamingDebounced}
          readOnly={readOnly}
          variant="builtin"
        />
      </SettingItem>

      <Show when={s()?.streaming?.rtspEnabled}>
        <Show when={live()}>
          <FieldRow label={active() ? t('rtsp.listening') : t('rtsp.stopped')}>
            <Button
              variant={active() ? 'secondary' : 'primary'}
              loading={props.streamActionLoading?.()}
              disabled={readOnly() || !live()?.rtspEnabled || !(active() ? props.handleStopRtspStream : props.handleStartRtspStream)}
              onClick={() => {
                if (readOnly()) return
                if (active()) props.handleStopRtspStream?.()
                else props.handleStartRtspStream?.()
              }}
            >
              {active() ? t('preview.rtspStreamStopTitle') : t('preview.rtspStreamStartTitle')}
            </Button>
          </FieldRow>
          <Show when={!active() && live()?.rtspError}>
            <div class="nx-banner nx-banner-danger" role="alert">{live()?.rtspError}</div>
          </Show>
          <Show when={active() && live()?.rtspUrl} keyed>{url => {
            const [copyResult, setCopyResult] = createSignal<string>()
            return <>
              <code style={{ 'overflow-wrap': 'anywhere' }}>{url}</code>
              <Button size="sm" onClick={async () => {
                setCopyResult(await copyText(url) ? t('share.copied') : t('auth.copyFailed'))
              }}>{t('share.copyUrl')}</Button>
              <Show when={copyResult()}><span role="status">{copyResult()}</span></Show>
            </>
          }}</Show>
        </Show>
        {/* TLS is the RTSP listener's own setting (issue #18): toggling the
            web HTTPS card no longer flips the RTSP scheme. A change restarts
            a live RTSP output — the same restart-time property as the port. */}
        <ToggleField
          label={t('rtsp.tls')}
          hint={t('rtsp.tlsDesc')}
          checked={rtspTls.checked()}
          disabled={readOnly()}
          onChange={rtspTls.onToggle}
        />

        <ToggleField
          label={t('rtsp.subStream')}
          hint={t('rtsp.subStreamDesc')}
          checked={rtspSubStream.checked()}
          disabled={readOnly()}
          onChange={rtspSubStream.onToggle}
        />

        <ToggleField
          label={t('rtsp.basicAuthCompat')}
          hint={t('rtsp.basicAuthCompatDesc')}
          checked={rtspBasicAuthCompat.checked()}
          disabled={readOnly()}
          onChange={rtspBasicAuthCompat.onToggle}
        />

        <FieldRow label={t('rtsp.port')}>
          <TextInput
            class="nx-input-num"
            type="number"
            small
            mono
            min={API_DEFAULTS.rtspPortMin}
            max={API_DEFAULTS.rtspPortMax}
            step={1}
            value={portDraft() ?? String(s()?.streaming?.rtspPort ?? API_DEFAULTS.rtspPort)}
            disabled={readOnly()}
            onInput={(raw) => {
              if (readOnly()) return
              setPortDraft(raw)
              const value = Number.parseInt(raw, 10)
              if (Number.isFinite(value) && value >= API_DEFAULTS.rtspPortMin && value <= API_DEFAULTS.rtspPortMax) {
                saveDebounced({ rtspPort: value })
              }
            }}
            onBlur={commitPort}
            ariaLabel={t('rtsp.port')}
          />
        </FieldRow>

        <SettingItem id="streaming.rtspBindAddress">
          <BindField
            label={t('rtsp.bind')}
            value={() => s()?.streaming?.rtspBindAddress ?? API_DEFAULTS.rtspBindAddress}
            onSave={(v) => save({ rtspBindAddress: v })}
            disabled={readOnly}
          />
        </SettingItem>

        <FieldRow label={t('rtsp.inputFormat')}>
          <Select
            value={s()?.streaming?.rtspInputFormat ?? API_DEFAULTS.rtspInputFormat}
            options={[
              { value: 'AUTO', label: t('common.auto') },
              { value: 'NV21', label: 'NV21' },
              { value: 'NV12', label: 'NV12' },
              { value: 'I420', label: 'I420' },
            ]}
            disabled={readOnly()}
            onChange={(v) => save({ rtspInputFormat: v as RtspInputFormat })}
            ariaLabel={t('rtsp.inputFormat')}
          />
        </FieldRow>

        <FieldRow label={t('rtsp.codec')}>
          <Select
            value={rtspVideoCodec()}
            options={[
              { value: 'h264', label: t('rtsp.codecH264') },
              { value: 'h265', label: 'H.265' },
            ]}
            disabled={readOnly()}
            onChange={(v) => save({ rtspVideoCodec: v as RtspVideoCodec })}
            ariaLabel={t('rtsp.codec')}
          />
        </FieldRow>
      </Show>
    </Panel>
  )
}

export function KeepAwakeCard(props: StreamingCardProps) {
  const { readOnly, save, saveDebounced, keepAwake } = useToggles(props)

  return (
    <Panel title={t('keepawake.title')} badge={<Led tone={keepAwake.checked() ? 'ok' : 'off'} />}>
      <SettingItem id="streaming.keepAwake">
        <KeepAwakeField
          settings={props.settings}
          updateStreamingAndSave={props.updateStreamingAndSave}
          updateStreamingDebounced={props.updateStreamingDebounced}
          readOnly={readOnly}
          variant="builtin"
        />
      </SettingItem>
    </Panel>
  )
}
