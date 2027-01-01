import { createMemo, For, Show, type Accessor, type Component, type JSX } from 'solid-js'
import type {
  AllSettings,
  CameraSettings,
  ControlRange,
  DeviceStatus,
  FocusMode,
  HdrMode,
  NightVisionMode,
  OutputRotation,
  PhotoAspectRatio,
  PhotoResolution,
  RecordingConfig,
  RecordingQuality,
  Resolution,
  RtspResolution,
  StreamingSettings,
  WhiteBalance,
} from '../../../../../types'
import {
  FRAME_RATE_OPTIONS,
  OUTPUT_ROTATION_OPTIONS,
  RESOLUTION_LABELS,
} from '../../../../../types'
import { API_DEFAULTS } from '../../../../../api/defaults'
import { type Deterrence } from '../../../../../hooks/createDeterrence'
import { t, type MessageKey } from '../../../../../lib/i18n'
import { cachedByKey } from '../../../../../lib/cachedByKey'
import { FOCUS_MODE_I18N_KEYS, HDR_KEYS, NIGHT_VISION_KEYS, WB_MODE_I18N_KEYS } from '../../../../../lib/cameraLabels'
import { PHOTO_ASPECT_KEYS, PHOTO_RESOLUTION_KEYS, QUALITY_KEYS } from '../../../../../lib/labelKeys'
import {
  clampExposureIndex,
  clampExposureTimeNs,
  clampIso,
  clampRatio,
  effectiveEvRange,
  EXPOSURE_TIME_MAX_MS,
  EXPOSURE_TIME_MIN_MS,
  exposureTimeMs,
  isoRange as isoRangeForStatus,
  zoomMax as zoomMaxForStatus,
  zoomReadout,
} from '../../../../../lib/cameraControlsPolicy'
import { maskEditActive } from '../../../../../lib/maskEditStore'
import { fullSensorCropHint, rawCaptureHint } from '../../../../../lib/photoCapture'
import { mlMotionState, mlSwitchPatch } from '../../../../../lib/mlMotionPolicy'
import { intervalVerbState, recordingVerbState, type PendingAction } from '../../../../../lib/recordingSettle'
import { channelStates, type ChannelState } from '../../../lib/telemetry'
import {
  Button,
  Field,
  FieldRow,
  Led,
  Segmented,
  Select,
  SliderField,
  ToggleField,
  type LedTone,
  type SelectOption,
} from '../../../ui'
import { webStreamActive } from '../../live/masking/webStreamActive'

/**
 * The shared control fields: one component per custom-pinnable control id,
 * consumed both by its builtin panel (`cards/*Panel.tsx`, `StreamingCards.tsx`,
 * `SecurityPanel`) and by a custom section through `CONTROL_FIELDS`. A field
 * owns only its control's rendering and write; panel-only extras (hints that
 * need siblings, diagnostics, schedules, zone lists) stay in the panel.
 *
 * Props are the REAL shapes the panels already receive, grouped by section:
 * camera panels hand `{settings, status, updateCamera, readOnly}`, streaming
 * panels `{settings, updateStreamingAndSave, updateStreamingDebounced,
 * readOnly}` (the overlay/privacy panels instead hand their streaming-section
 * accessor + `onUpdate`, carried here as `streaming`/`onUpdate`), and the
 * capture/security actions hand their existing accessors and handlers. Every
 * member is optional so a host supplies exactly what its panel already had —
 * the one exception is `ActionFieldProps.deterrence`, which is required: a
 * field whose writer is absent simply never writes, a field whose settings
 * are absent renders disabled (the hydration stand-down the custom surface
 * always had, now the builtin panels' verdict too), but the deterrence
 * fields never fabricate a bundle of their own.
 *
 * `variant` is presentation only: `'builtin'` keeps the panel's row layout
 * and extra hint lines, `'custom'` keeps the compact stacked layout. Numeric
 * verdicts (ranges and clamps) never vary by variant — see the divergence
 * notes at the exposure/ISO/zoom fields.
 */
export type ControlFieldVariant = 'builtin' | 'custom'

export interface CameraFieldProps {
  settings?: Accessor<AllSettings | null>
  status?: Accessor<DeviceStatus | null>
  updateCamera?: (patch: Partial<CameraSettings>) => void
  readOnly?: Accessor<boolean>
  variant?: ControlFieldVariant
}

export interface StreamingFieldProps {
  settings?: Accessor<AllSettings | null>
  /** Overlay/privacy panels' real shape: the streaming section accessor itself. */
  streaming?: Accessor<StreamingSettings | null | undefined>
  status?: Accessor<DeviceStatus | null>
  updateStreamingAndSave?: (patch: Partial<AllSettings['streaming']>) => void
  updateStreamingDebounced?: (patch: Partial<AllSettings['streaming']>) => void
  /** Overlay/privacy panels' debounced writer under its panel name. */
  onUpdate?: (patch: Partial<StreamingSettings>) => void
  readOnly?: Accessor<boolean>
  variant?: ControlFieldVariant
}

export interface ActionFieldProps {
  status?: Accessor<DeviceStatus | null>
  readOnly?: Accessor<boolean>
  variant?: ControlFieldVariant
  /**
   * The host's one deterrence/test-alert bundle (`hooks/createDeterrence`),
   * REQUIRED — aligned with that factory's one-mirror contract: a host runs
   * exactly one status-mirror effect (`SecurityPanel` passes the form's
   * `form.deterrence`, `CustomSectionPanel` creates one bundle once per
   * host), and the siren/torch/test-alert fields are purely presentational
   * over the supplied bundle. A field never fabricates its own bundle as a
   * fallback — the standalone-mount fallback that used to live here broke
   * the contract (one mirror per field, beside the host's). Action fields
   * that never render deterrence take `NonDeterrenceActionFieldProps`.
   */
  deterrence: Deterrence
  // Recording / interval, in RecordingPanel's and IntervalCapturePanel's shapes.
  recordingConfig?: Accessor<RecordingConfig>
  setRecordingConfig?: (value: RecordingConfig) => void
  isRecording?: Accessor<boolean>
  isScheduled?: Accessor<boolean>
  recordingPending?: Accessor<PendingAction | null>
  /** Host-owned start label: the recording panel's schedule draft speaks 'recording.schedule'. */
  recordingStartLabelKey?: Accessor<MessageKey>
  /** Host-owned start choreography (panel: materialize the schedule draft; custom: clear it). */
  onStartRecording?: () => void
  onStopRecording?: () => void
  intervalRunning?: Accessor<boolean>
  intervalCompleted?: Accessor<number>
  intervalPending?: Accessor<PendingAction | null>
  onStartIntervalCapture?: () => void
  onStopIntervalCapture?: () => void
  // Snapshot + masking editor entry points.
  captureMsg?: Accessor<string>
  onCapture?: () => void
  /** Host-owned arm sequence (custom/quick: arm only; privacy panel: arm + route to Live). */
  onEditMasking?: () => void
  streamActive?: Accessor<boolean>
  // NightVisionPanel's real shape (value + onChange) beside the camera bundle.
  nightVisionValue?: Accessor<NightVisionMode>
  onNightVisionChange?: (mode: NightVisionMode) => void
}

/**
 * The action fields that never render deterrence (recording / interval /
 * snapshot / night-vision / masking-edit): the action bundle minus the one
 * required member, so their hosts supply no deterrence at all.
 */
export type NonDeterrenceActionFieldProps = Omit<ActionFieldProps, 'deterrence'>

/** The registry's one props type: the union of the section bundles above. */
export type ControlFieldProps = CameraFieldProps & StreamingFieldProps & ActionFieldProps

const STREAM_RESOLUTIONS: readonly SelectOption[] = [
  { value: '480p', label: '480p (4:3)' },
  { value: '720p', label: '720p' },
  { value: '720p43', label: '720p (4:3)' },
  { value: '1080p', label: '1080p' },
  { value: '1080p43', label: '1080p (4:3)' },
  { value: '1440p', label: '1440p (QHD)' },
  { value: '2160p', label: '2160p (4K UHD)' },
]

/**
 * The readers/writers every field shares, over just the members it reads —
 * a subset of each section bundle, so a camera/streaming/action field (and
 * the deterrence-free action fields) passes its narrower props without
 * supplying the registry's required deterrence bundle.
 */
function useFields(
  props: Pick<CameraFieldProps, 'settings' | 'readOnly' | 'updateCamera'> &
    Pick<StreamingFieldProps, 'streaming' | 'updateStreamingAndSave' | 'updateStreamingDebounced' | 'onUpdate'>,
) {
  const readOnly = () => props.readOnly?.() === true
  const settings = () => props.settings?.() ?? null
  const streaming = (): StreamingSettings | null =>
    props.streaming?.() ?? settings()?.streaming ?? null
  const camera = () => settings()?.camera ?? null
  const cameraDisabled = () => readOnly() || camera() == null
  const streamingDisabled = () => readOnly() || streaming() == null
  const updateCamera = (patch: Partial<CameraSettings>) => {
    if (cameraDisabled()) return
    props.updateCamera?.(patch)
  }
  const saveStreaming = (patch: Partial<AllSettings['streaming']>, debounced = false) => {
    if (streamingDisabled()) return
    if (debounced) (props.updateStreamingDebounced ?? props.onUpdate)?.(patch)
    else props.updateStreamingAndSave?.(patch)
  }
  const webEnabled = () => streaming()?.webStreamingEnabled ?? API_DEFAULTS.webStreamingEnabled
  return { readOnly, settings, streaming, camera, cameraDisabled, streamingDisabled, updateCamera, saveStreaming, webEnabled }
}

/** Stacked in a custom section, a row in a builtin panel — layout only, never the verdict. */
function LabeledField(props: {
  variant?: ControlFieldVariant
  label: string
  hint?: string
  children?: JSX.Element
}) {
  return props.variant === 'custom'
    ? <Field label={props.label} hint={props.hint}>{props.children}</Field>
    : <FieldRow label={props.label} hint={props.hint}>{props.children}</FieldRow>
}

function SelectField(props: {
  variant?: ControlFieldVariant
  label: string
  hint?: string
  value: string
  options: readonly SelectOption[] | (() => readonly SelectOption[])
  disabled?: boolean
  small?: boolean
  ariaLabel?: string
  onChange: (value: string) => void
}) {
  return (
    <LabeledField variant={props.variant} label={props.label} hint={props.hint}>
      <Select
        small={props.small}
        disabled={props.disabled}
        value={props.value}
        options={props.options}
        ariaLabel={props.ariaLabel ?? props.label}
        onChange={props.onChange}
      />
    </LabeledField>
  )
}

// ── Camera fields ──────────────────────────────────────────────────────────
// Divergence resolved (device truth wins): the builtin ExposurePanel hardcoded
// EV ±12, an ISO fallback input and any exposureTime > 0, while the
// custom surface clamped to the device ranges it publishes on /api/status.
// The fields below are the custom verdict everywhere: `isoRange()` from
// status (fallback `ISO_FALLBACK_RANGE`), ISO clamped on display and write,
// exposure time clamped to the ms bounds both panels always declared
// (`EXPOSURE_TIME_MIN_MS`/`_MAX_MS`, from `API_DEFAULTS`). EV is the one
// half-applied divergence: the slider span is the INTERSECTION of the
// device's `exposureCompensationRange` with ±12 (see the field below) —
// until the server bound widens, every offered value must persist.
// Zoom likewise: the panel's hardcoded max 10 is now only the pre-status
// fallback (`API_DEFAULTS.cameraZoomMaxRatio`); the device `zoomRange.max` wins.

export function ExposureCompensationField(props: CameraFieldProps) {
  const f = useFields(props)
  // The offered span is the intersection verdict in
  // `lib/cameraControlsPolicy.ts` (`effectiveEvRange`) — see there for why
  // a wider device range must not be offered verbatim yet.
  const evSpan = (): ControlRange => effectiveEvRange(props.status?.())
  const evValue = () => clampExposureIndex(
    f.camera()?.exposureCompensation ?? API_DEFAULTS.cameraExposureCompensation,
    evSpan(),
  )
  return (
    <SliderField
      label={t('exposure.compensation')}
      min={evSpan().min}
      max={evSpan().max}
      step={1}
      value={evValue()}
      display={`${evValue()} EV`}
      disabled={f.cameraDisabled()}
      onChange={(value) => f.updateCamera({ exposureCompensation: clampExposureIndex(value, evSpan()) })}
    />
  )
}

export function ExposureIsoField(props: CameraFieldProps) {
  const f = useFields(props)
  const isoRange = () => isoRangeForStatus(props.status?.())
  const manualIso = () => {
    const value = f.camera()?.iso
    return value == null ? API_DEFAULTS.cameraIso : clampIso(value, isoRange())
  }
  return (
    <LabeledField variant={props.variant} label={t('exposure.iso')}>
      <div style={{ display: 'flex', gap: 'var(--space-xs)', 'align-items': 'center', 'flex-wrap': 'wrap' }}>
        <Select
          small
          disabled={f.cameraDisabled()}
          value={f.camera()?.iso == null ? 'auto' : 'manual'}
          options={[
            { value: 'auto', label: t('common.auto') },
            { value: 'manual', label: t('common.manual') },
          ]}
          ariaLabel={t('exposure.iso')}
          onChange={(value) => f.updateCamera(value === 'auto'
            ? { iso: null }
            : { iso: clampIso(f.camera()?.iso ?? API_DEFAULTS.cameraIso, isoRange()) })}
        />
        <Show when={f.camera()?.iso != null}>
          <input
            id={props.variant === 'custom' ? undefined : 'iso-value-input'}
            type="number"
            class="nx-input nx-input-sm nx-mono nx-input-num"
            value={manualIso()}
            min={isoRange().min}
            max={isoRange().max}
            step={1}
            disabled={f.cameraDisabled()}
            aria-label={t('exposure.iso')}
            onChange={(event) => {
              if (event.currentTarget.value.trim() === '') {
                f.updateCamera({ iso: null })
                return
              }
              const value = Number.parseFloat(event.currentTarget.value)
              if (Number.isFinite(value)) f.updateCamera({ iso: clampIso(value, isoRange()) })
            }}
          />
        </Show>
      </div>
    </LabeledField>
  )
}

export function ExposureTimeField(props: CameraFieldProps) {
  const f = useFields(props)
  const manualTimeMs = () => exposureTimeMs(f.camera()?.exposureTime)
  return (
    <>
      <LabeledField variant={props.variant} label={t('exposure.time')}>
        <div style={{ display: 'flex', gap: 'var(--space-xs)', 'align-items': 'center', 'flex-wrap': 'wrap' }}>
          <Select
            small
            disabled={f.cameraDisabled()}
            value={f.camera()?.exposureTime == null ? 'auto' : 'manual'}
            options={[
              { value: 'auto', label: t('common.auto') },
              { value: 'manual', label: t('common.manual') },
            ]}
            ariaLabel={t('exposure.time')}
            onChange={(value) => f.updateCamera(value === 'auto'
              ? { exposureTime: null }
              : { exposureTime: f.camera()?.exposureTime ?? API_DEFAULTS.cameraExposureTime })}
          />
          <Show when={f.camera()?.exposureTime != null}>
            <input
              id={props.variant === 'custom' ? undefined : 'exposure-time-input'}
              type="number"
              class="nx-input nx-input-sm nx-mono nx-input-num"
              value={manualTimeMs()}
              min={EXPOSURE_TIME_MIN_MS}
              max={EXPOSURE_TIME_MAX_MS}
              step={0.1}
              placeholder="ms"
              disabled={f.cameraDisabled()}
              aria-label={t('exposure.timeMs')}
              onChange={(event) => {
                if (event.currentTarget.value.trim() === '') {
                  event.currentTarget.value = String(manualTimeMs())
                  return
                }
                const milliseconds = Number.parseFloat(event.currentTarget.value)
                if (Number.isFinite(milliseconds)) {
                  f.updateCamera({ exposureTime: clampExposureTimeNs(milliseconds) })
                } else {
                  event.currentTarget.value = String(manualTimeMs())
                }
              }}
            />
          </Show>
        </div>
      </LabeledField>
      {/* The builtin panel's conversion hint — a sibling reading, kept builtin-only. */}
      <Show when={props.variant !== 'custom' && f.camera()?.exposureTime != null}>
        <div class="nx-field-hint">
          {t('exposure.timeHint', {
            ms: (f.camera()!.exposureTime! / 1_000_000).toFixed(1),
            s: (f.camera()!.exposureTime! / 1_000_000_000).toFixed(3),
          })}
        </div>
      </Show>
    </>
  )
}

export function FocusModeField(props: CameraFieldProps) {
  const f = useFields(props)
  return (
    <SelectField
      variant={props.variant}
      label={t('focus.mode')}
      disabled={f.cameraDisabled()}
      value={f.camera()?.focusMode ?? API_DEFAULTS.cameraFocusMode}
      options={() => Object.keys(FOCUS_MODE_I18N_KEYS).map((key) => ({
        value: key,
        label: t(FOCUS_MODE_I18N_KEYS[key as FocusMode]),
      }))}
      ariaLabel={t('focus.mode')}
      onChange={(value) => f.updateCamera({ focusMode: value as FocusMode })}
    />
  )
}

export function FocusDistanceField(props: CameraFieldProps) {
  const f = useFields(props)
  const slider = (disabled: () => boolean) => (
    <SliderField
      label={t('focus.distance')}
      display={(f.camera()?.focusDistance ?? API_DEFAULTS.cameraFocusDistance).toFixed(1)}
      min={API_DEFAULTS.cameraFocusDistanceMin}
      max={API_DEFAULTS.cameraFocusDistanceMax}
      step={0.1}
      value={f.camera()?.focusDistance ?? API_DEFAULTS.cameraFocusDistance}
      disabled={disabled()}
      onChange={(value) => {
        if (f.camera()?.focusMode === 'MANUAL') f.updateCamera({ focusDistance: value })
      }}
    />
  )
  // Builtin panels hide the slider outside MANUAL; a custom section keeps it
  // visible-but-disabled so the pinned row never vanishes under the user.
  return props.variant === 'custom'
    ? slider(() => f.cameraDisabled() || f.camera()?.focusMode !== 'MANUAL')
    : (
      <Show when={f.camera()?.focusMode === 'MANUAL'}>
        {slider(() => f.cameraDisabled())}
      </Show>
    )
}

export function WhiteBalancePresetField(props: CameraFieldProps) {
  const f = useFields(props)
  return (
    <SelectField
      variant={props.variant}
      label={t('common.mode')}
      disabled={f.cameraDisabled()}
      value={f.camera()?.whiteBalance ?? API_DEFAULTS.cameraWhiteBalance}
      options={() => Object.keys(WB_MODE_I18N_KEYS).map((key) => ({
        value: key,
        label: t(WB_MODE_I18N_KEYS[key as WhiteBalance]),
      }))}
      ariaLabel={t('common.mode')}
      onChange={(value) => f.updateCamera({ whiteBalance: value as WhiteBalance })}
    />
  )
}

export function WhiteBalanceTemperatureField(props: CameraFieldProps) {
  const f = useFields(props)
  const slider = (disabled: () => boolean) => (
    <SliderField
      label={t('wb.temp')}
      display={`${f.camera()?.colorTemperature ?? API_DEFAULTS.cameraColorTemperature}K`}
      min={API_DEFAULTS.cameraColorTemperatureMin}
      max={API_DEFAULTS.cameraColorTemperatureMax}
      step={100}
      value={f.camera()?.colorTemperature ?? API_DEFAULTS.cameraColorTemperature}
      disabled={disabled()}
      onChange={(value) => {
        if (f.camera()?.whiteBalance === 'MANUAL') f.updateCamera({ colorTemperature: value })
      }}
    />
  )
  return props.variant === 'custom'
    ? slider(() => f.cameraDisabled() || f.camera()?.whiteBalance !== 'MANUAL')
    : (
      <Show when={f.camera()?.whiteBalance === 'MANUAL'}>
        {slider(() => f.cameraDisabled())}
      </Show>
    )
}

export function ZoomRatioField(props: CameraFieldProps) {
  const f = useFields(props)
  const zoomMax = () => zoomMaxForStatus(props.status?.())
  const zoomValue = () => clampRatio(f.camera()?.zoomRatio ?? API_DEFAULTS.cameraZoomRatio, zoomMax())
  return (
    <SliderField
      label={t('zoomframe.zoom')}
      min={1}
      max={zoomMax()}
      step={0.1}
      value={zoomValue()}
      display={zoomReadout(zoomValue())}
      disabled={f.cameraDisabled()}
      onChange={(value) => f.updateCamera({ zoomRatio: clampRatio(value, zoomMax()) })}
    />
  )
}

function frameRateHint(status?: DeviceStatus | null, requested?: number): string | undefined {
  const limit = status?.sessionMaxFps
  const fps = status?.encodedStream?.fps
  const parts = []
  if (limit != null && requested != null && requested > limit) {
    parts.push(t('zoomframe.sessionLimit', { fps: limit }))
  }
  if (fps != null) parts.push(t('zoomframe.encoded', { fps: fps.toFixed(1) }))
  return parts.join(' · ') || undefined
}

export function FrameRateField(props: CameraFieldProps) {
  const f = useFields(props)
  return (
    <SelectField
      variant={props.variant}
      label={t('zoomframe.frameRate')}
      hint={frameRateHint(props.status?.(), f.camera()?.frameRate)}
      disabled={f.cameraDisabled()}
      value={String(f.camera()?.frameRate ?? API_DEFAULTS.cameraFrameRate)}
      options={FRAME_RATE_OPTIONS.map((rate) => ({ value: String(rate), label: `${rate} fps` }))}
      ariaLabel={t('zoomframe.frameRate')}
      onChange={(value) => f.updateCamera({ frameRate: Number.parseInt(value, 10) })}
    />
  )
}

export function CameraResolutionField(props: CameraFieldProps) {
  const inputHint = () => {
    const size = props.status?.()?.analysisSize
    return size ? t('zoomframe.input', { size }) : undefined
  }
  const f = useFields(props)
  return (
    <SelectField
      variant={props.variant}
      label={t('common.resolution')}
      disabled={f.cameraDisabled()}
      hint={inputHint()}
      value={f.camera()?.resolution ?? API_DEFAULTS.cameraResolution}
      options={Object.keys(RESOLUTION_LABELS).map((key) => ({ value: key, label: RESOLUTION_LABELS[key as Resolution] }))}
      ariaLabel={t('common.resolution')}
      onChange={(value) => f.updateCamera({ resolution: value as Resolution })}
    />
  )
}

export function RotationField(props: CameraFieldProps) {
  const f = useFields(props)
  return (
    <SelectField
      variant={props.variant}
      label={t('zoomframe.rotation')}
      disabled={f.cameraDisabled()}
      value={String(f.camera()?.outputRotation ?? API_DEFAULTS.cameraOutputRotation)}
      options={OUTPUT_ROTATION_OPTIONS.map((rotation) => ({ value: String(rotation), label: `${rotation}°` }))}
      ariaLabel={t('zoomframe.rotation')}
      onChange={(value) => f.updateCamera({ outputRotation: Number.parseInt(value, 10) as OutputRotation })}
    />
  )
}

export function OrientationLockedField(props: CameraFieldProps) {
  const f = useFields(props)
  return (
    <ToggleField
      label={t('zoomframe.orientationLocked')}
      checked={f.camera()?.orientationLocked ?? API_DEFAULTS.cameraOrientationLocked}
      disabled={f.cameraDisabled()}
      onChange={(value) => f.updateCamera({ orientationLocked: value })}
    />
  )
}

export function StabilizationField(props: CameraFieldProps) {
  const f = useFields(props)
  return (
    <ToggleField
      label={t('effects.stabilization')}
      checked={f.camera()?.stabilization ?? API_DEFAULTS.cameraStabilization}
      disabled={f.cameraDisabled()}
      onChange={(value) => f.updateCamera({ stabilization: value })}
    />
  )
}

export function HdrField(props: CameraFieldProps) {
  const f = useFields(props)
  return (
    <SelectField
      variant={props.variant}
      label={t('effects.hdr')}
      disabled={f.cameraDisabled()}
      value={f.camera()?.hdrMode ?? API_DEFAULTS.cameraHdrMode}
      options={() => Object.keys(HDR_KEYS).map((key) => ({
        value: key,
        label: t(HDR_KEYS[key as HdrMode]),
      }))}
      ariaLabel={t('effects.hdr')}
      onChange={(value) => f.updateCamera({ hdrMode: value as HdrMode })}
    />
  )
}

export function NightVisionField(props: NonDeterrenceActionFieldProps & CameraFieldProps) {
  const f = useFields(props)
  const mode = (): NightVisionMode =>
    props.nightVisionValue?.() ?? f.camera()?.nightVisionMode ?? API_DEFAULTS.cameraNightVisionMode
  const write = (value: NightVisionMode) => {
    if (f.readOnly()) return
    if (props.onNightVisionChange) props.onNightVisionChange(value)
    else f.updateCamera({ nightVisionMode: value })
  }
  const disabled = () => f.readOnly() || (props.nightVisionValue == null && f.camera() == null)
  const hint = () => mode() === 'ON'
    ? t('nightvision.descOn')
    : mode() === 'AUTO'
      ? t('nightvision.descAuto')
      : t('nightvision.descOff')
  return props.variant === 'custom'
    ? (
      <SelectField
        variant="custom"
        label={t('nightvision.title')}
        disabled={disabled()}
        value={mode()}
        options={() => (Object.keys(NIGHT_VISION_KEYS) as NightVisionMode[]).map((value) => ({
          value,
          label: t(NIGHT_VISION_KEYS[value]),
        }))}
        ariaLabel={t('nightvision.title')}
        onChange={(value) => write(value as NightVisionMode)}
      />
    )
    : (
      <>
        <Segmented
          ariaLabel={t('nightvision.title')}
          value={mode()}
          options={(Object.keys(NIGHT_VISION_KEYS) as NightVisionMode[]).map((value) => ({ value, label: t(NIGHT_VISION_KEYS[value]) }))}
          onChange={(value) => write(value as NightVisionMode)}
          disabled={disabled()}
        />
        <div class="nx-field-hint">{hint()}</div>
      </>
    )
}

// ── Photo + streaming fields ───────────────────────────────────────────────

export function PhotoResolutionField(props: StreamingFieldProps) {
  const f = useFields(props)
  return (
    <SelectField
      variant={props.variant}
      label={t('photoCapture.resolution')}
      disabled={f.streamingDisabled()}
      value={f.streaming()?.photoResolution ?? API_DEFAULTS.photoResolution}
      options={() => Object.keys(PHOTO_RESOLUTION_KEYS).map((key) => ({
        value: key,
        label: t(PHOTO_RESOLUTION_KEYS[key as PhotoResolution]),
      }))}
      ariaLabel={t('photoCapture.resolution')}
      onChange={(value) => f.saveStreaming({ photoResolution: value as PhotoResolution })}
    />
  )
}

export function PhotoAspectRatioField(props: StreamingFieldProps) {
  const f = useFields(props)
  return (
    <SelectField
      variant={props.variant}
      label={t('photoCapture.aspectRatio')}
      hint={fullSensorCropHint(f.streaming() ?? undefined)}
      disabled={f.streamingDisabled()}
      value={f.streaming()?.photoAspectRatio ?? API_DEFAULTS.photoAspectRatio}
      options={() => Object.keys(PHOTO_ASPECT_KEYS).map((key) => ({
        value: key,
        label: t(PHOTO_ASPECT_KEYS[key as PhotoAspectRatio]),
      }))}
      ariaLabel={t('photoCapture.aspectRatio')}
      onChange={(value) => f.saveStreaming({ photoAspectRatio: value as PhotoAspectRatio })}
    />
  )
}

export function PhotoJpegQualityField(props: StreamingFieldProps) {
  const f = useFields(props)
  return (
    <SliderField
      label={t('photoCapture.jpegQuality')}
      display={`${f.streaming()?.photoJpegQuality ?? API_DEFAULTS.photoJpegQuality}%`}
      min={API_DEFAULTS.photoJpegQualityMin}
      max={API_DEFAULTS.photoJpegQualityMax}
      step={1}
      value={f.streaming()?.photoJpegQuality ?? API_DEFAULTS.photoJpegQuality}
      disabled={f.streamingDisabled()}
      onChange={(value) => f.saveStreaming({ photoJpegQuality: value }, true)}
    />
  )
}

export function PhotoMaximizeQualityField(props: StreamingFieldProps) {
  const f = useFields(props)
  return (
    <ToggleField
      label={t('photoCapture.maximizeQuality')}
      checked={f.streaming()?.photoMaximizeQuality ?? API_DEFAULTS.photoMaximizeQuality}
      disabled={f.streamingDisabled()}
      onChange={(value) => f.saveStreaming({ photoMaximizeQuality: value })}
    />
  )
}

export function RawCaptureField(props: StreamingFieldProps) {
  const f = useFields(props)
  return (
    <ToggleField
      label={t('photoCapture.rawEnabled')}
      hint={rawCaptureHint(f.streaming() ?? undefined, props.status?.() ?? null)}
      checked={f.streaming()?.rawCaptureEnabled ?? API_DEFAULTS.rawCaptureEnabled}
      disabled={f.streamingDisabled()}
      onChange={(value) => f.saveStreaming({ rawCaptureEnabled: value })}
    />
  )
}

export function channelStatusText(channel: ChannelState): string {
  if (channel.status === 'blocked') return 'LOCKED'
  if (channel.active) return 'ON AIR'
  if (channel.status === 'connecting') return 'SYNC'
  if (channel.status === 'error') return 'FAULT'
  return channel.enabled ? 'RDY' : 'OFF'
}

export function channelStatusClass(channel: ChannelState): string {
  if (channel.status === 'blocked') return 'nx-channel-status-warn'
  if (channel.active) return 'nx-channel-status-air'
  if (channel.status === 'connecting') return 'nx-channel-status-warn'
  if (channel.status === 'error') return 'nx-channel-status-fault'
  return ''
}

export function channelLedTone(channel: ChannelState): LedTone {
  if (channel.status === 'blocked') return 'warn'
  if (channel.active) return 'rec'
  if (channel.status === 'connecting') return 'warn'
  if (channel.status === 'error') return 'danger'
  return 'off'
}

/**
 * One channel row (LED, code, state word, error banner). The start/stop verb
 * is a ChannelMatrix panel extra, injected through `action`; the custom
 * field never passes one, so a custom section stays status-only.
 */
export function ChannelRow(props: {
  channel: Accessor<ChannelState>
  action?: (channel: Accessor<ChannelState>) => JSX.Element
}) {
  const channel = props.channel
  return (
    <div class="nx-channel">
      <div class="nx-channel-head">
        <Led tone={channelLedTone(channel())} />
        <span class="nx-channel-code">{channel().code}</span>
        <span class={`nx-channel-status ${channelStatusClass(channel())}`}>{channelStatusText(channel())}</span>
        <Show when={props.action}>{(action) => action()(channel)}</Show>
      </div>
      <Show when={channel().error}>
        <div class="nx-banner nx-banner-danger nx-channel-error" role="alert">{channel().error}</div>
      </Show>
    </div>
  )
}

export function ChannelsStatusField(props: StreamingFieldProps) {
  const channels = createMemo(() => channelStates(props.status?.() ?? null))
  const channelCodes = createMemo(() => channels().map((c) => c.code))
  return (
    <For each={channelCodes()}>
      {(code) => {
        const channel = cachedByKey(channels, (entry) => entry.code, code) as Accessor<ChannelState>
        return <ChannelRow channel={channel} />
      }}
    </For>
  )
}

export function WebEnabledField(props: StreamingFieldProps) {
  const f = useFields(props)
  return (
    <ToggleField
      label={t('webstream.enable')}
      hint={props.variant === 'custom' ? undefined : t('webstream.independent')}
      checked={f.streaming()?.webStreamingEnabled ?? API_DEFAULTS.webStreamingEnabled}
      disabled={f.streamingDisabled()}
      onChange={(value) => f.saveStreaming({ webStreamingEnabled: value })}
    />
  )
}

export function WebQualityField(props: StreamingFieldProps) {
  const f = useFields(props)
  return (
    <SliderField
      label={t('webstream.jpegQuality')}
      display={`${f.streaming()?.jpegQuality ?? API_DEFAULTS.jpegQuality}%`}
      min={API_DEFAULTS.jpegQualityMin}
      max={API_DEFAULTS.jpegQualityMax}
      step={5}
      value={f.streaming()?.jpegQuality ?? API_DEFAULTS.jpegQuality}
      disabled={f.streamingDisabled() || !f.webEnabled()}
      onChange={(value) => {
        if (f.webEnabled()) {
          f.saveStreaming(
            { jpegQuality: Math.min(Math.max(value, API_DEFAULTS.jpegQualityMin), API_DEFAULTS.jpegQualityMax) },
            true,
          )
        }
      }}
    />
  )
}

export function StreamResolutionField(props: StreamingFieldProps) {
  const f = useFields(props)
  return (
    <SelectField
      variant={props.variant}
      label={t('webstream.resolution')}
      hint={['1440p', '2160p'].includes(f.streaming()?.rtspResolution ?? '')
        ? t('webstream.resolutionHint') + ' ' + t('webstream.highResolutionHint')
        : t('webstream.resolutionHint')}
      disabled={f.streamingDisabled()}
      value={f.streaming()?.rtspResolution ?? API_DEFAULTS.rtspResolution}
      options={STREAM_RESOLUTIONS}
      ariaLabel={t('webstream.resolution')}
      onChange={(value) => f.saveStreaming({ rtspResolution: value as RtspResolution })}
    />
  )
}

function bitrateField(
  key: 'videoBitrateKbps' | 'recordingBitrateKbps',
  label: MessageKey,
  hint: MessageKey,
  max: number,
) {
  return (props: StreamingFieldProps) => {
    const f = useFields(props)
    const auto = API_DEFAULTS[key]
    const value = () => f.streaming()?.[key] ?? auto
    return (
      <SliderField
        label={t(label)} hint={t(hint)}
        min={auto} max={max} step={500}
        value={value()} display={value() === auto ? t('common.auto') : String(value())}
        disabled={f.streamingDisabled() || f.streaming()?.[key] == null}
        onChange={(rate) => f.saveStreaming({ [key]: rate }, true)}
      />
    )
  }
}

export const StreamBitrateField = bitrateField(
  'videoBitrateKbps', 'video.streamRate', 'video.streamHint', API_DEFAULTS.videoBitrateMaxKbps,
)
export const RecordingBitrateField = bitrateField(
  'recordingBitrateKbps', 'video.recordingRate', 'video.recordingHint', API_DEFAULTS.recordingBitrateMaxKbps,
)

export function AdaptiveEncodedField(props: StreamingFieldProps) {
  const f = useFields(props)
  return (
    <ToggleField
      label={t('webstream.adaptiveEncoded')}
      hint={t('webstream.adaptiveEncodedDesc')}
      checked={f.streaming()?.adaptiveEncodedBitrateEnabled ?? API_DEFAULTS.adaptiveEncodedBitrateEnabled}
      disabled={f.streamingDisabled()}
      onChange={(adaptiveEncodedBitrateEnabled) => f.saveStreaming({ adaptiveEncodedBitrateEnabled })}
    />
  )
}

export function SmoothingField(props: StreamingFieldProps) {
  const f = useFields(props)
  return (
    <SliderField
      label={t('video.smoothing')}
      min={API_DEFAULTS.smoothingMinPercent} max={API_DEFAULTS.smoothingMaxPercent}
      value={f.streaming()?.skinSmoothingPercent ?? API_DEFAULTS.skinSmoothingPercent}
      disabled={f.streamingDisabled() || f.streaming()?.skinSmoothingPercent == null}
      onChange={(skinSmoothingPercent) => f.saveStreaming({ skinSmoothingPercent }, true)}
    />
  )
}

export function AdaptiveBitrateField(props: StreamingFieldProps) {
  const f = useFields(props)
  return (
    <ToggleField
      label={t('webstream.adaptive')}
      hint={t('webstream.adaptiveDesc')}
      checked={f.streaming()?.adaptiveBitrateEnabled ?? API_DEFAULTS.adaptiveBitrateEnabled}
      disabled={f.streamingDisabled() || !f.webEnabled()}
      onChange={(value) => {
        if (f.webEnabled()) f.saveStreaming({ adaptiveBitrateEnabled: value })
      }}
    />
  )
}

export function StreamAudioField(props: StreamingFieldProps) {
  const f = useFields(props)
  return (
    <ToggleField
      label={t('audio.includeLive')}
      hint={t('audio.includeLiveDesc')}
      checked={f.streaming()?.streamAudioEnabled ?? API_DEFAULTS.streamAudioEnabled}
      disabled={f.streamingDisabled()}
      onChange={(value) => f.saveStreaming({ streamAudioEnabled: value })}
    />
  )
}

export function RtspEnabledField(props: StreamingFieldProps) {
  const f = useFields(props)
  return (
    <ToggleField
      label={t('rtsp.enable')}
      checked={f.streaming()?.rtspEnabled ?? API_DEFAULTS.rtspEnabled}
      disabled={f.streamingDisabled()}
      onChange={(value) => f.saveStreaming({ rtspEnabled: value })}
    />
  )
}

export function WhipEnabledField(props: StreamingFieldProps) {
  const f = useFields(props)
  return (
    <ToggleField
      label={t('whip.enable')}
      checked={f.streaming()?.whipEnabled ?? API_DEFAULTS.whipEnabled}
      disabled={f.streamingDisabled()}
      onChange={(value) => f.saveStreaming({ whipEnabled: value })}
    />
  )
}

export function RtmpEnabledField(props: StreamingFieldProps) {
  const f = useFields(props)
  return (
    <ToggleField
      label={t('rtmp.enable')}
      checked={f.streaming()?.rtmpEnabled ?? API_DEFAULTS.rtmpEnabled}
      disabled={f.streamingDisabled()}
      onChange={(value) => f.saveStreaming({ rtmpEnabled: value })}
    />
  )
}

export function KeepAwakeField(props: StreamingFieldProps) {
  const f = useFields(props)
  return (
    <ToggleField
      label={t('keepawake.enable')}
      hint={t('keepawake.desc')}
      checked={f.streaming()?.keepAwakeEnabled ?? API_DEFAULTS.keepAwakeEnabled}
      disabled={f.streamingDisabled()}
      onChange={(value) => f.saveStreaming({ keepAwakeEnabled: value })}
    />
  )
}

// ── Detection toggles (SecurityPanel / custom) ─────────────────────────────

export function MotionDetectionField(props: StreamingFieldProps) {
  const f = useFields(props)
  return (
    <ToggleField
      label={t('security.motion')}
      checked={f.streaming()?.motionDetectionEnabled ?? API_DEFAULTS.motionDetectionEnabled}
      disabled={f.streamingDisabled()}
      onChange={(value) => f.saveStreaming({ motionDetectionEnabled: value })}
    />
  )
}

export function MotionSensitivityField(props: StreamingFieldProps) {
  const f = useFields(props)
  const motionEnabled = () => f.streaming()?.motionDetectionEnabled ?? API_DEFAULTS.motionDetectionEnabled
  return (
    <SliderField
      label={t('security.sensitivity')}
      display={`${f.streaming()?.motionSensitivityPercent ?? API_DEFAULTS.motionSensitivityPercent}%`}
      min={API_DEFAULTS.motionSensitivityMinPercent}
      max={API_DEFAULTS.motionSensitivityMaxPercent}
      step={1}
      value={f.streaming()?.motionSensitivityPercent ?? API_DEFAULTS.motionSensitivityPercent}
      disabled={f.streamingDisabled() || !motionEnabled()}
      onChange={(value) => {
        if (motionEnabled()) f.saveStreaming({ motionSensitivityPercent: Math.min(Math.max(value, API_DEFAULTS.motionSensitivityMinPercent), API_DEFAULTS.motionSensitivityMaxPercent) }, true)
      }}
    />
  )
}

export function SoundDetectionField(props: StreamingFieldProps) {
  const f = useFields(props)
  return (
    <ToggleField
      label={t('security.sound')}
      checked={f.streaming()?.soundDetectionEnabled ?? API_DEFAULTS.soundDetectionEnabled}
      disabled={f.streamingDisabled()}
      onChange={(value) => f.saveStreaming({ soundDetectionEnabled: value })}
    />
  )
}

export function MlDetectionField(props: StreamingFieldProps) {
  const f = useFields(props)
  const motionOn = () => f.streaming()?.motionDetectionEnabled ?? API_DEFAULTS.motionDetectionEnabled
  const gate = () =>
    mlMotionState(f.streaming()?.mlDetectionEnabled ?? API_DEFAULTS.mlDetectionEnabled, motionOn())
  // The switch writes by the shared rule (`lib/mlMotionPolicy`): on with
  // motion off brings motion on in the same write. On but inactive is said
  // once — by the builtin SecurityPanel's banner, with the way out, so the
  // field's own hint steps aside there; a custom-pinned field stands alone,
  // so its hint says it (issue #42). Off, the builtin hint still explains
  // the switch, as it always did.
  const hint = () => {
    if (props.variant === 'custom') return gate().inactive ? t('security.mlInactive') : undefined
    return gate().inactive ? undefined : t('security.mlDesc')
  }
  return (
    <ToggleField
      label={t('security.ml')}
      hint={hint()}
      checked={gate().mlOn}
      disabled={f.streamingDisabled()}
      onChange={(value) => f.saveStreaming(mlSwitchPatch(value, motionOn()))}
    />
  )
}

export function OverlayEnabledField(props: StreamingFieldProps) {
  const f = useFields(props)
  return (
    <ToggleField
      label={t('overlay.enable')}
      checked={f.streaming()?.overlayEnabled ?? API_DEFAULTS.overlayEnabled}
      disabled={f.streamingDisabled()}
      onChange={(value) => f.saveStreaming({ overlayEnabled: value }, true)}
    />
  )
}

export function MaskingEnabledField(props: StreamingFieldProps) {
  const f = useFields(props)
  return (
    <ToggleField
      label={t('privacy.enable')}
      checked={f.streaming()?.maskingEnabled ?? API_DEFAULTS.maskingEnabled}
      disabled={f.streamingDisabled()}
      onChange={(value) => f.saveStreaming({ maskingEnabled: value }, true)}
    />
  )
}

export function MaskingEditField(props: StreamingFieldProps & NonDeterrenceActionFieldProps) {
  const f = useFields(props)
  const readOnly = f.readOnly
  const streamOn = () =>
    props.streamActive?.() ?? webStreamActive({ status: props.status ?? (() => null) })
  const zones = () => f.streaming()?.maskingZones ?? []
  const disabled = () =>
    readOnly() || !streamOn() ||
    (props.variant === 'custom' && (f.streaming() == null || maskEditActive()))
  const showHint = () => !streamOn() && (props.variant !== 'custom' || f.streaming() != null)
  return (
    <LabeledField
      variant={props.variant}
      label={t('privacy.zones', { count: zones().length })}
      hint={showHint() ? t('privacy.streamOffHint') : undefined}
    >
      <Button
        size="sm"
        variant="primary"
        disabled={disabled()}
        tooltip={streamOn() ? t('privacy.editZoneTitle') : t('privacy.streamOffHint')}
        ariaLabel={t('privacy.editZoneTitle')}
        onClick={() => {
          if (!disabled()) props.onEditMasking?.()
        }}
      >
        {t('privacy.editZones')}
      </Button>
    </LabeledField>
  )
}

// ── Action fields (recording / interval / snapshot / deterrence) ───────────

export function RecordingStartStopField(props: NonDeterrenceActionFieldProps) {
  const f = useFields(props)
  const verb = () => recordingVerbState(
    props.recordingPending?.() ?? null,
    props.isRecording?.() ?? false,
    props.isScheduled?.() ?? false,
    props.recordingStartLabelKey?.(),
  )
  const label = () => t(verb().labelKey)
  const button = (
    <Button
      size="sm"
      variant={verb().isStop ? 'danger' : 'secondary'}
      disabled={f.readOnly() || verb().isPending}
      ariaLabel={label()}
      onClick={() => {
        if (f.readOnly() || verb().isPending) return
        if (props.isRecording?.() || props.isScheduled?.()) props.onStopRecording?.()
        else props.onStartRecording?.()
      }}
    >
      {label()}
    </Button>
  )
  return props.variant === 'custom'
    ? <Field label={t('recording.title')}>{button}</Field>
    : button
}

const FALLBACK_RECORDING_CONFIG: RecordingConfig = {
  durationSeconds: 0,
  repeatIntervalSeconds: 0,
  quality: 'HIGH',
  includeAudio: false,
}

function useRecordingConfig(props: NonDeterrenceActionFieldProps) {
  const f = useFields(props)
  const cfg = () => props.recordingConfig?.() ?? FALLBACK_RECORDING_CONFIG
  const verb = () => recordingVerbState(
    props.recordingPending?.() ?? null,
    props.isRecording?.() ?? false,
    props.isScheduled?.() ?? false,
    props.recordingStartLabelKey?.(),
  )
  const frozen = () => f.readOnly() || (props.isRecording?.() ?? false) || verb().isPending
  const setConfig = (value: RecordingConfig) => {
    if (!f.readOnly()) props.setRecordingConfig?.(value)
  }
  return { cfg, frozen, setConfig }
}

export function RecordingAudioField(props: NonDeterrenceActionFieldProps) {
  const { cfg, frozen, setConfig } = useRecordingConfig(props)
  return (
    <ToggleField
      label={t('recording.audio')}
      checked={cfg().includeAudio}
      disabled={frozen()}
      onChange={(value) => setConfig({ ...cfg(), includeAudio: value })}
    />
  )
}

export function RecordingQualityField(props: NonDeterrenceActionFieldProps) {
  const { cfg, frozen, setConfig } = useRecordingConfig(props)
  return (
    <SelectField
      variant={props.variant}
      label={t('recording.quality')}
      disabled={frozen()}
      value={cfg().quality}
      options={() => Object.keys(QUALITY_KEYS).map((key) => ({
        value: key,
        label: t(QUALITY_KEYS[key as RecordingQuality]),
      }))}
      ariaLabel={t('recording.quality')}
      onChange={(value) => setConfig({ ...cfg(), quality: value as RecordingQuality })}
    />
  )
}

export function IntervalStartStopField(props: NonDeterrenceActionFieldProps) {
  const f = useFields(props)
  const verb = () => intervalVerbState(props.intervalPending?.() ?? null, props.intervalRunning?.() ?? false)
  const label = () => t(verb().labelKey)
  const button = (
    <Button
      size="sm"
      variant={verb().isStop ? 'danger' : 'secondary'}
      disabled={f.readOnly() || verb().isPending}
      ariaLabel={label()}
      onClick={() => {
        if (f.readOnly() || verb().isPending) return
        if (props.intervalRunning?.()) props.onStopIntervalCapture?.()
        else props.onStartIntervalCapture?.()
      }}
    >
      {label()}
    </Button>
  )
  return props.variant === 'custom'
    ? (
      <Field
        label={t('interval.title')}
        hint={props.intervalRunning?.() ? t('interval.running', { count: props.intervalCompleted?.() ?? 0 }) : undefined}
      >
        {button}
      </Field>
    )
    : button
}

export function CaptureSnapshotField(props: NonDeterrenceActionFieldProps) {
  const f = useFields(props)
  return (
    <div class="nx-security-actions">
      <Button
        size="sm"
        variant="secondary"
        disabled={f.readOnly()}
        tooltip={t('preview.captureTitle')}
        ariaLabel={t('preview.captureTitle')}
        onClick={() => {
          if (!f.readOnly()) props.onCapture?.()
        }}
      >
        {t('preview.capture')}
      </Button>
      <Show when={props.captureMsg?.()}>
        <div class="nx-banner nx-banner-neutral" role="status" aria-live="polite">{props.captureMsg?.()}</div>
      </Show>
    </div>
  )
}

/**
 * The deterrence fields below are purely presentational over the host's
 * required bundle (`ActionFieldProps.deterrence` — see its KDoc and
 * `hooks/createDeterrence.ts`'s one-mirror contract): they read their
 * mirrors and call its verbs, and run no mirror effect and no busy guard
 * of their own. There is no per-field fallback bundle.
 */
export function SirenField(props: ActionFieldProps) {
  const f = useFields(props)
  const deterrence = props.deterrence
  return (
    <div class="nx-deterrence">
      <Button
        variant={deterrence.sirenOn() ? 'warning' : 'secondary'}
        size="sm"
        disabled={f.readOnly() || deterrence.sirenBusy()}
        ariaLabel={deterrence.sirenOn() ? t('security.sirenOff') : t('security.sirenOn')}
        ariaPressed={deterrence.sirenOn()}
        onClick={deterrence.toggleSiren}
      >
        {deterrence.sirenOn() ? t('security.sirenOff') : t('security.sirenOn')}
      </Button>
    </div>
  )
}

export function TorchField(props: ActionFieldProps) {
  const f = useFields(props)
  const deterrence = props.deterrence
  return (
    <div class="nx-deterrence">
      <Button
        variant={deterrence.torchOn() ? 'warning' : 'secondary'}
        size="sm"
        disabled={f.readOnly() || deterrence.torchBusy()}
        ariaLabel={deterrence.torchOn() ? t('security.lightOff') : t('security.lightOn')}
        ariaPressed={deterrence.torchOn()}
        onClick={deterrence.toggleTorch}
      >
        {deterrence.torchOn() ? t('security.lightOff') : t('security.lightOn')}
      </Button>
    </div>
  )
}

export function TestAlertField(props: ActionFieldProps) {
  const f = useFields(props)
  const deterrence = props.deterrence
  return (
    <div class="nx-security-actions">
      <Button
        size="sm"
        variant="secondary"
        disabled={f.readOnly() || deterrence.testAlertBusy()}
        ariaLabel={t('security.sendTestAlert')}
        onClick={deterrence.sendTestAlertNow}
      >
        {deterrence.testAlertBusy() ? t('security.sending') : t('security.sendTestAlert')}
      </Button>
      <Show when={deterrence.testAlertResult()}>
        <div class="nx-banner nx-banner-neutral" role="status" aria-live="polite">{deterrence.testAlertResult()}</div>
      </Show>
    </div>
  )
}

/**
 * The one binding from a custom-pinnable control id to its field component.
 * `controlItemCatalog` derives each item's `custom` flag and `field` from
 * this record, so the id list lives exactly once (here, beside the fields);
 * the catalog test pins this record against the custom ids and the
 * inspector registry.
 */
export const CONTROL_FIELDS: Record<string, Component<ControlFieldProps>> = {
  'exposure.compensation': ExposureCompensationField,
  'exposure.iso': ExposureIsoField,
  'exposure.time': ExposureTimeField,
  'focus.mode': FocusModeField,
  'focus.distance': FocusDistanceField,
  'whiteBalance.preset': WhiteBalancePresetField,
  'whiteBalance.temperature': WhiteBalanceTemperatureField,
  'zoomFrame.zoom': ZoomRatioField,
  'zoomFrame.frameRate': FrameRateField,
  'zoomFrame.resolution': CameraResolutionField,
  'zoomFrame.rotation': RotationField,
  'zoomFrame.orientationLocked': OrientationLockedField,
  'effects.stabilization': StabilizationField,
  'effects.hdr': HdrField,
  'nightVision.mode': NightVisionField,
  'photoCapture.resolution': PhotoResolutionField,
  'photoCapture.aspectRatio': PhotoAspectRatioField,
  'photoCapture.jpegQuality': PhotoJpegQualityField,
  'photoCapture.maximizeQuality': PhotoMaximizeQualityField,
  'photoCapture.rawEnabled': RawCaptureField,
  'channels.status': ChannelsStatusField,
  'streaming.webEnabled': WebEnabledField,
  'streaming.webQuality': WebQualityField,
  'streaming.resolution': StreamResolutionField,
  'streaming.videoBitrate': StreamBitrateField,
  'streaming.adaptiveEncoded': AdaptiveEncodedField,
  'streaming.recordingBitrate': RecordingBitrateField,
  'streaming.skinSmoothing': SmoothingField,
  'streaming.adaptiveBitrate': AdaptiveBitrateField,
  'streaming.audioEnabled': StreamAudioField,
  'streaming.rtspEnabled': RtspEnabledField,
  'streaming.whipEnabled': WhipEnabledField,
  'streaming.rtmpEnabled': RtmpEnabledField,
  'streaming.keepAwake': KeepAwakeField,
  'recording.start-stop': RecordingStartStopField,
  'recording.audio': RecordingAudioField,
  'recording.quality': RecordingQualityField,
  'interval.start-stop': IntervalStartStopField,
  'security.siren': SirenField,
  'security.torch': TorchField,
  'security.testAlert': TestAlertField,
  'capture.snapshot': CaptureSnapshotField,
  'security.motion': MotionDetectionField,
  'security.motionSensitivity': MotionSensitivityField,
  'security.sound': SoundDetectionField,
  'security.ml': MlDetectionField,
  'overlay.enabled': OverlayEnabledField,
  'masking.enabled': MaskingEnabledField,
  'masking.edit': MaskingEditField,
}
