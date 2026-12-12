import { createSignal, type Accessor } from 'solid-js'
import * as api from '../api/client'
import { createDeterrence, type Deterrence } from './createDeterrence'
import { API_DEFAULTS } from '../api/defaults'
import { isDayArmed, toggleArmDayMask } from '../armDays'
import { mlMotionState, mlSwitchPatch } from '../lib/mlMotionPolicy'
import type { MlGate } from '../lib/motionSuggestion'
import { runGuarded } from '../lib/runGuarded'
import { t } from '../lib/i18n'
import { motionZoneEditKind } from '../lib/zoneEditKind'
import type { AllSettings, DeviceStatus, MotionZone } from '../types'

/**
 * The security form's behavior, one factory consumed by two thin skins: the
 * classic `components/SecurityCard.tsx` and the next kit panel
 * `components/next/views/detection/SecurityPanel.tsx` (the useCameraControls /
 * useMultiCam precedent: one factory, skins keep only markup).
 *
 * Where the twins had diverged, the CLASSIC behavior wins, with the next
 * panel's readOnly gate kept additive on top (classic passes no readOnly and
 * behaves exactly as before):
 * - readOnly: next-only. Every write (settings saves, zone mutators, the
 *   deterrence/test-alert/model-download actions) is gated here; the next
 *   skin's `disabled` props stay its markup.
 * - zone creation: classic hand-built the zone (`rectPolygonOf` +
 *   `nextZoneColor` + `newId`), next called `motionZoneEditKind.createZone`.
 *   Verified equivalent field for field — same canned rect, label
 *   (`security.zone` one past the list), `enabled: true`, rectangle mirror,
 *   one rect-corner polygon, and `nextZoneColor(list)` — EXCEPT the polygon
 *   sub-id: classic derived `` `${zoneId}#0` `` (rectPolygonOf's own mint),
 *   createZone mints a fresh id. The sub-id is opaque (server-side
 *   `normalizedPolygons` only makes ids unique within a zone; the editor
 *   addresses rings by whatever id they carry; no consumer parses the
 *   suffix), so both skins now go through `createZone` — next's approach,
 *   per the dedup brief. `useSecurityForm.test.tsx` pins the unified shape.
 * - deterrence/test-alert: delegated to `createDeterrence` (one bundle,
 *   one mirror effect); this form re-exposes it flattened plus as
 *   `form.deterrence`, so the next skin's fields never run a second set.
 * - next-only extras that live here because they derive from form state:
 *   `mlGate` (the MotionDiagnostics block's read). The next skin's editor
 *   entry (`openEditor`/stream-availability/tooltips) and its arm-schedule
 *   prose stay in the skin: they are Live-stage navigation and presentation,
 *   the GalleryPager `onOpenItem` shape.
 * - object detection and motion (issue #42, `lib/mlMotionPolicy`): the two
 *   switches and what stands under them read one rule here, so the skins
 *   cannot drift — the gate's switch on with motion off brings motion on in
 *   the same write, and motion off under it leaves it on but inactive.
 */

export const MINUTES_PER_DAY = 1440

export function minutesToLabel(minutes: number): string {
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
export function webhookHeadersWarning(value: string | undefined): string {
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

export interface SecurityFormDeps {
  settings: () => AllSettings | null
  status: () => DeviceStatus | null
  save: (patch: Partial<AllSettings['streaming']>) => void
  saveDebounced: (patch: Partial<AllSettings['streaming']>) => void
  /** Absent on the classic skin (never read-only); the next panel passes its inspector gate. */
  readOnly?: Accessor<boolean>
  /** Action seams — production defaults are the api client; tests inject fakes. */
  setSiren?: typeof api.setSiren
  setTorch?: typeof api.setTorch
  sendTestAlert?: typeof api.sendTestAlert
  downloadDetectionModel?: typeof api.downloadDetectionModel
}

export interface MlModelView {
  status: string
  button: { label: string; disabled: boolean } | null
  showError: boolean
}

export interface SecurityForm {
  /** The inspector gate as an accessor (false on the classic skin). */
  readOnly: Accessor<boolean>
  /** readOnly-gated settings writes (the skins' toggle/slider verbs). */
  save: (patch: Partial<AllSettings['streaming']>) => void
  saveDebounced: (patch: Partial<AllSettings['streaming']>) => void
  // Deterrence mirrors + manual verbs (the one bundle, also nested below
  // so the next skin hands it to its fields instead of mirroring twice).
  deterrence: Deterrence
  sirenOn: Accessor<boolean>
  sirenBusy: Accessor<boolean>
  torchOn: Accessor<boolean>
  torchBusy: Accessor<boolean>
  toggleSiren: () => void
  toggleTorch: () => void
  // Field accessors: one reader per setting (server value or the API default).
  zones: Accessor<MotionZone[]>
  motionOn: Accessor<boolean>
  motionSensitivityPercent: Accessor<number>
  motionCooldownSeconds: Accessor<number>
  motionRecordingOn: Accessor<boolean>
  motionPreRollSeconds: Accessor<number>
  motionPostRollSeconds: Accessor<number>
  armScheduleOn: Accessor<boolean>
  armStartMinute: Accessor<number>
  armEndMinute: Accessor<number>
  armDaysMask: Accessor<number>
  armedDayCount: Accessor<number>
  soundOn: Accessor<boolean>
  soundThresholdPercent: Accessor<number>
  soundAdaptiveNoiseFloor: Accessor<boolean>
  soundCooldownSeconds: Accessor<number>
  soundRecordingOn: Accessor<boolean>
  mlOn: Accessor<boolean>
  /** Object detection as it can run: on, with motion for it to rule on (lib/mlMotionPolicy). */
  mlActive: Accessor<boolean>
  /** On with motion off: the preference stands, and nothing is being verified. */
  mlInactive: Accessor<boolean>
  mlMinScorePercent: Accessor<number>
  mlPersonOn: Accessor<boolean>
  mlPetsOn: Accessor<boolean>
  mlVehiclesOn: Accessor<boolean>
  /** The gate as the form leaves it — what the diagnostics read each recorded suppression against. */
  mlGate: () => MlGate
  mlModelState: Accessor<AllSettings['streaming']['mlModelState']>
  mlModelProgress: Accessor<number>
  mlModelError: Accessor<string | undefined>
  continuousOn: Accessor<boolean>
  continuousSegmentMinutes: Accessor<number>
  localAlertsOn: Accessor<boolean>
  quietHoursOn: Accessor<boolean>
  alertQuietHoursStartMinute: Accessor<number>
  alertQuietHoursEndMinute: Accessor<number>
  tamperOn: Accessor<boolean>
  webhookOn: Accessor<boolean>
  webhookUrl: Accessor<string>
  webhookHeaders: Accessor<string>
  autoSirenOn: Accessor<boolean>
  sirenDurationSeconds: Accessor<number>
  autoTorchOn: Accessor<boolean>
  autoDeterrenceCooldownSeconds: Accessor<number>
  // Zone mutators (all through the guarded save).
  addZone: () => void
  patchZone: (id: string, patch: Partial<MotionZone>) => void
  removeZone: (id: string) => void
  toggleArmDay: (isoDayIndex: number) => void
  // The two switches the policy couples (lib/mlMotionPolicy).
  /** Motion's switch: writes motion alone — object detection's preference stands through a pause. */
  setMotionDetection: (wanted: boolean) => void
  /** Object detection's switch: on with motion off brings motion on in the same write. */
  setMlDetection: (wanted: boolean) => void
  /** The way out of "on but inactive": motion back on, the preference untouched. */
  turnMotionOn: () => void
  // Detection-model download + test alert.
  modelBusy: Accessor<boolean>
  downloadModel: () => void
  mlModelView: () => MlModelView
  testAlertBusy: Accessor<boolean>
  testAlertResult: Accessor<string>
  sendTestAlertNow: () => void
}

export function createSecurityForm(deps: SecurityFormDeps): SecurityForm {
  const downloadModelApi = deps.downloadDetectionModel ?? api.downloadDetectionModel

  const isReadOnly = () => deps.readOnly?.() ?? false
  const save = (patch: Partial<AllSettings['streaming']>) => {
    if (!isReadOnly()) deps.save(patch)
  }
  const saveDebounced = (patch: Partial<AllSettings['streaming']>) => {
    if (!isReadOnly()) deps.saveDebounced(patch)
  }

  // The deterrence/test-alert bundle lives in createDeterrence (one mirror
  // effect, one busy guard); the flattened fields below keep this form's
  // public shape for the classic skin, and `deterrence` is the same bundle
  // the next skin hands its fields.
  const deterrence = createDeterrence({
    status: deps.status,
    readOnly: deps.readOnly,
    setSiren: deps.setSiren,
    setTorch: deps.setTorch,
    sendTestAlert: deps.sendTestAlert,
  })
  const { sirenOn, sirenBusy, torchOn, torchBusy, toggleSiren, toggleTorch, testAlertBusy, testAlertResult, sendTestAlertNow } = deterrence

  const stream = () => deps.settings()?.streaming

  const zones = () => stream()?.motionZones ?? []
  // One reader per toggled setting: the row's `checked`, its flip, and any
  // dependent <Show> all read the same server-or-default value.
  const motionOn = () => stream()?.motionDetectionEnabled ?? API_DEFAULTS.motionDetectionEnabled
  const motionSensitivityPercent = () =>
    stream()?.motionSensitivityPercent ?? API_DEFAULTS.motionSensitivityPercent
  const motionCooldownSeconds = () =>
    stream()?.motionCooldownSeconds ?? API_DEFAULTS.motionCooldownSeconds
  const motionRecordingOn = () => stream()?.motionRecordingEnabled ?? API_DEFAULTS.motionRecordingEnabled
  const motionPreRollSeconds = () =>
    stream()?.motionPreRollSeconds ?? API_DEFAULTS.motionPreRollSeconds
  const motionPostRollSeconds = () =>
    stream()?.motionPostRollSeconds ?? API_DEFAULTS.motionPostRollSeconds
  const armScheduleOn = () => stream()?.motionArmScheduleEnabled ?? API_DEFAULTS.motionArmScheduleEnabled
  // Day-of-week arm mask helpers: bit 0 = Monday … bit 6 = Sunday.
  const armDaysMask = () => stream()?.motionArmDaysMask ?? API_DEFAULTS.motionArmDaysMask
  const armStartMinute = () => stream()?.motionArmStartMinute ?? API_DEFAULTS.motionArmStartMinute
  const armEndMinute = () => stream()?.motionArmEndMinute ?? API_DEFAULTS.motionArmEndMinute
  const armedDayCount = () => [0, 1, 2, 3, 4, 5, 6].filter((day) => isDayArmed(armDaysMask(), day)).length

  function toggleArmDay(isoDayIndex: number) {
    if (isReadOnly()) return
    const next = toggleArmDayMask(armDaysMask(), isoDayIndex)
    if (next !== armDaysMask()) save({ motionArmDaysMask: next })
  }
  const soundOn = () => stream()?.soundDetectionEnabled ?? API_DEFAULTS.soundDetectionEnabled
  const soundThresholdPercent = () =>
    stream()?.soundThresholdPercent ?? API_DEFAULTS.soundThresholdPercent
  const soundAdaptiveNoiseFloor = () =>
    stream()?.soundAdaptiveNoiseFloor ?? API_DEFAULTS.soundAdaptiveNoiseFloor
  const soundCooldownSeconds = () =>
    stream()?.soundCooldownSeconds ?? API_DEFAULTS.soundCooldownSeconds
  const soundRecordingOn = () => stream()?.soundRecordingEnabled ?? API_DEFAULTS.soundRecordingEnabled
  const localAlertsOn = () => stream()?.detectionNotificationsEnabled ?? API_DEFAULTS.detectionNotificationsEnabled
  const quietHoursOn = () => stream()?.alertQuietHoursEnabled ?? API_DEFAULTS.alertQuietHoursEnabled
  const alertQuietHoursStartMinute = () =>
    stream()?.alertQuietHoursStartMinute ?? API_DEFAULTS.alertQuietHoursStartMinute
  const alertQuietHoursEndMinute = () =>
    stream()?.alertQuietHoursEndMinute ?? API_DEFAULTS.alertQuietHoursEndMinute
  const tamperOn = () => stream()?.tamperDetectionEnabled ?? API_DEFAULTS.tamperDetectionEnabled
  const webhookOn = () => stream()?.webhookEnabled ?? API_DEFAULTS.webhookEnabled
  const webhookUrl = () => stream()?.webhookUrl ?? ''
  const webhookHeaders = () => stream()?.webhookHeaders ?? API_DEFAULTS.webhookHeaders
  const autoSirenOn = () => stream()?.autoSiren ?? API_DEFAULTS.autoSiren
  const sirenDurationSeconds = () =>
    stream()?.sirenDurationSeconds ?? API_DEFAULTS.sirenDurationSeconds
  const autoTorchOn = () => stream()?.autoTorch ?? API_DEFAULTS.autoTorch
  const autoDeterrenceCooldownSeconds = () =>
    stream()?.autoDeterrenceCooldownSeconds ?? API_DEFAULTS.autoDeterrenceCooldownSeconds
  const mlOn = () => stream()?.mlDetectionEnabled ?? API_DEFAULTS.mlDetectionEnabled
  // Object detection's standing with motion (lib/mlMotionPolicy): the gate
  // rules on the detector's episodes, so its switch reads the stored
  // preference, and everything under it reads whether the gate can run.
  const mlMotion = () => mlMotionState(mlOn(), motionOn())
  const mlActive = () => mlMotion().active
  const mlInactive = () => mlMotion().inactive
  const mlMinScorePercent = () => stream()?.mlMinScorePercent ?? API_DEFAULTS.mlMinScorePercent
  const mlPersonOn = () => stream()?.mlIncludePerson ?? API_DEFAULTS.mlIncludePerson
  const mlPetsOn = () => stream()?.mlIncludePets ?? API_DEFAULTS.mlIncludePets
  const mlVehiclesOn = () => stream()?.mlIncludeVehicles ?? API_DEFAULTS.mlIncludeVehicles
  // The gate as the form leaves it — what the diagnostics read each recorded
  // suppression against.
  const mlGate = (): MlGate => ({
    minScorePercent: mlMinScorePercent(),
    classes: { person: mlPersonOn(), pets: mlPetsOn(), vehicles: mlVehiclesOn() },
  })
  const continuousOn = () => stream()?.continuousRecording ?? API_DEFAULTS.continuousRecording
  const continuousSegmentMinutes = () =>
    stream()?.continuousSegmentMinutes ?? API_DEFAULTS.continuousSegmentMinutes
  // The detection model ships outside the APK; these read the server's
  // response-only model facts and the download button drives the POST route.
  const mlModelState = () => stream()?.mlModelState ?? API_DEFAULTS.mlModelState
  const mlModelProgress = () => stream()?.mlModelProgress ?? API_DEFAULTS.mlModelProgress
  const mlModelError = () => stream()?.mlModelError ?? API_DEFAULTS.mlModelError
  const [modelBusy, setModelBusy] = createSignal(false)

  function downloadModel() {
    runGuarded({ busy: modelBusy, setBusy: setModelBusy, readOnly: isReadOnly }, () => downloadModelApi())
  }

  /**
   * One derived view of the model state: the status text, the download
   * button's label/availability, and whether the failure reason row shows all
   * discriminate the state once, here, so they can never disagree.
   */
  function mlModelView(): MlModelView {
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

  function addZone() {
    if (isReadOnly()) return
    const current = zones()
    // A zone added from the list starts life as one drawn on the picture
    // does — the kind's own — on a canned rect stepped past the zones that
    // are already there. (Both twins spelled this rect inline; classic
    // hand-built the zone around it, next called createZone. See the file
    // header for the one sub-id difference that unification settles.)
    const next = motionZoneEditKind.createZone(
      { x: 0.1 + 0.05 * (current.length % 4), y: 0.1 + 0.05 * (current.length % 3), width: 0.25, height: 0.25 },
      current,
    )
    save({ motionZones: [...current, next] })
  }

  function patchZone(id: string, patch: Partial<MotionZone>) {
    if (isReadOnly()) return
    save({
      motionZones: zones().map((z) => (z.id === id ? { ...z, ...patch } : z)),
    })
  }

  function removeZone(id: string) {
    if (isReadOnly()) return
    save({ motionZones: zones().filter((z) => z.id !== id) })
  }

  function setMotionDetection(wanted: boolean) {
    save({ motionDetectionEnabled: wanted })
  }

  function setMlDetection(wanted: boolean) {
    save(mlSwitchPatch(wanted, motionOn()))
  }

  function turnMotionOn() {
    save({ motionDetectionEnabled: true })
  }

  return {
    readOnly: isReadOnly,
    save,
    saveDebounced,
    deterrence,
    sirenOn,
    sirenBusy,
    torchOn,
    torchBusy,
    toggleSiren,
    toggleTorch,
    zones,
    motionOn,
    motionSensitivityPercent,
    motionCooldownSeconds,
    motionRecordingOn,
    motionPreRollSeconds,
    motionPostRollSeconds,
    armScheduleOn,
    armStartMinute,
    armEndMinute,
    armDaysMask,
    armedDayCount,
    toggleArmDay,
    soundOn,
    soundThresholdPercent,
    soundAdaptiveNoiseFloor,
    soundCooldownSeconds,
    soundRecordingOn,
    mlOn,
    mlActive,
    mlInactive,
    mlMinScorePercent,
    mlPersonOn,
    mlPetsOn,
    mlVehiclesOn,
    mlGate,
    mlModelState,
    mlModelProgress,
    mlModelError,
    continuousOn,
    continuousSegmentMinutes,
    localAlertsOn,
    quietHoursOn,
    alertQuietHoursStartMinute,
    alertQuietHoursEndMinute,
    tamperOn,
    webhookOn,
    webhookUrl,
    webhookHeaders,
    autoSirenOn,
    sirenDurationSeconds,
    autoTorchOn,
    autoDeterrenceCooldownSeconds,
    addZone,
    patchZone,
    removeZone,
    setMotionDetection,
    setMlDetection,
    turnMotionOn,
    modelBusy,
    downloadModel,
    mlModelView,
    testAlertBusy,
    testAlertResult,
    sendTestAlertNow,
  }
}
