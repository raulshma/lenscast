import { readFileSync } from 'node:fs'
import { describe, expect, it } from 'vitest'
import {
  type AllSettings,
  type AuditEntry,
  type AuditLogResponse,
  type AuthConfig,
  type AutomationActionDto,
  type AutomationCatalogActionDto,
  type AutomationCatalogConditionDto,
  type AutomationCatalogParamDto,
  type AutomationCatalogTriggerDto,
  type AutomationConditionDto,
  type AutomationLimitsDto,
  type AutomationRuleDto,
  type AutomationStateDto,
  type AutomationTestArmRequestDto,
  type AutomationTestResponseDto,
  type CameraResetResponse,
  type CameraSettings,
  type ClientConnectionDetail,
  type ControlRange,
  type FlashMode,
  type DailyCount,
  type DetectionEvent,
  type DetectionEventClip,
  type DetectionEventsResponse,
  type DetectionStats,
  type DetectionTestResponse,
  type DeviceStatus,
  type GalleryItem,
  type GalleryResponse,
  type IntervalCaptureConfig,
  type IntervalCaptureStatus,
  type LabeledCount,
  type LensInfo,
  type LensesResponse,
  type MaskingZone,
  type MotionBox,
  type MotionCaptureResponse,
  type MotionCounters,
  type MotionDetection,
  type MotionLive,
  type MotionZone,
  type RecordingConfig,
  type RecordingFailure,
  type RecordingQuality,
  type RecordingSession,
  type RecordingSessionsResponse,
  type RecordingStartResponse,
  type RecordingStatus,
  type RecordingTimelineMarker,
  type RtspClient,
  type SettingsExport,
  type StreamingSettings,
  type StreamClients,
  type SuppressedEpisode,
  type SuppressedEpisodesResponse,
  type SuppressedSnapshotResponse,
  type SystemInfo,
  type SystemRestartResponse,
  type WebUiColumnDto,
  type WebUiLayoutDto,
  type WebUiLayoutPresetDto,
  type WebUiSectionPlacementDto,
  type ZonePoint,
  type ZonePolygon,
  FRAME_RATE_OPTIONS,
} from './types'
import {
  VOCABULARY,
  WIRE,
  WIRE_BOUNDS,
  type AutomationCatalogActionDto as GenCatalogActionDto,
  type AutomationCatalogConditionDto as GenCatalogConditionDto,
  type AutomationCatalogTriggerDto as GenCatalogTriggerDto,
  type PushSubscriptionDto,
  type PushSubscriptionsResponseDto,
  type SessionDto,
  type SuccessResponse,
  type SessionListResponse,
  type UnifiedPushTargetDto,
  type UnifiedPushTargetsResponseDto,
  type UnifiedPushRemoveResponseDto,
  type VapidPublicKeyDto,
} from './api/generated/wire'
import { API_DEFAULTS, WEB_OVERRIDES } from './api/defaults'
import {
  capturePhoto,
  deleteMedia,
  deleteMediaBatch,
  getAuthSessions,
  getAuthStatus,
  getSessionStatus,
  getVapidPublicKey,
  listPushSubscriptions,
  listUnifiedPushTargets,
  login,
  removeUnifiedPushTarget,
  startWebStream,
  subscribePush,
  type AuthSessionInfo,
  type PushSubscriptionInfo,
  type UnifiedPushTargetInfo,
} from './api/client'
import { INSPECTOR_LAYOUT_LIMITS } from './lib/inspectorLayout'
import {
  RECORDING_START_REASON_ACTIVE,
  RECORDING_START_REASON_DENIED,
  RECORDING_START_REASON_FINALIZING,
  recordingStartRefusalDisplay,
} from './lib/recordingStartRefusal'
import {
  RECORDING_FAILURE_DETAIL_FOREGROUND_REFUSED,
  RECORDING_FAILURE_REASON_RECORDING_ERROR,
  RECORDING_FAILURE_REASON_START_DROPPED,
  RECORDING_FAILURE_REASON_START_FAILED,
  recordingFailureDisplay,
} from './lib/recordingFailure'
import {
  RESTART_REASON_EXACT_ALARM_NOT_GRANTED,
  RESTART_REASON_SOFT_RESTART_FAILED,
  RESET_REASON_BUDGET_SPENT,
  RESET_REASON_CAMERA_REMOVED,
  RESET_REASON_REBIND_DENIED,
  RESET_REASON_REBOOT_REQUIRED,
} from './lib/reliabilityHints'

// The restart modes and reset verdicts as the dashboard's reliability
// hints spell them (SystemWebHandler.RESTART_MODE_* / the verifier's
// CameraErrorPolicy verdict vocabulary).
const RESTART_MODE_SOFT = 'soft'
const RESTART_MODE_PROCESS = 'process'
const VERDICT_REBIND = 'REBIND'
const VERDICT_CAMERAX_HANDLES = 'CAMERAX_HANDLES'
const VERDICT_REBOOT_REQUIRED = 'REBOOT_REQUIRED'
const VERDICT_WAIT_CAMERA_ADDED = 'WAIT_CAMERA_ADDED'

import settingsFixture from '../contract/settings.json'
import settingsExportFixture from '../contract/settings-export.json'
import statusFixture from '../contract/status.json'
import galleryFixture from '../contract/gallery.json'
import recordingStatusFixture from '../contract/recording-status.json'
import recordingSessionsFixture from '../contract/recording-sessions.json'
import lensesFixture from '../contract/lenses.json'
import streamClientsFixture from '../contract/stream-clients.json'
import motionCaptureFixture from '../contract/motion-capture.json'
import motionLiveFixture from '../contract/motion-live.json'
import intervalCaptureStatusFixture from '../contract/interval-capture-status.json'
import detectionEventsFixture from '../contract/detection-events.json'
import detectionTestFixture from '../contract/detection-test.json'
import commandResponseFixture from '../contract/command-response.json'
import systemRestartResponseFixture from '../contract/system-restart-response.json'
import cameraResetResponseFixture from '../contract/camera-reset-response.json'
import recordingStartResponseFixture from '../contract/recording-start-response.json'
import streamActionResponseFixture from '../contract/stream-action-response.json'
import captureResponseFixture from '../contract/capture-response.json'
import batchDeleteResponseFixture from '../contract/batch-delete-response.json'
import auditLogFixture from '../contract/audit-log.json'
import authConfigFixture from '../contract/auth-config.json'
import authStatusFixture from '../contract/auth-status.json'
import authSessionFixture from '../contract/auth-session.json'
import authLoginFixture from '../contract/auth-login.json'
import authSessionsFixture from '../contract/auth-sessions.json'
import vapidPublicFixture from '../contract/vapid-public.json'
import pushSubscriptionsFixture from '../contract/push-subscriptions.json'
import unifiedPushTargetsFixture from '../contract/unifiedpush-targets.json'
import unifiedPushRemoveFixture from '../contract/unifiedpush-remove.json'
import systemFixture from '../contract/system.json'
import detectionStatsFixture from '../contract/detection-stats.json'
import suppressedEpisodesFixture from '../contract/suppressed-episodes.json'
import suppressedSnapshotFixture from '../contract/suppressed-snapshot.json'
import automationFixture from '../contract/automation.json'
import automationTestFixture from '../contract/automation-test.json'
import uiLayoutFixture from '../contract/ui-layout.json'
import openapiDocument from '../contract/openapi.json'

/**
 * The wire contract, fenced from the web side. The one declaration is the
 * device-derived document (contract/openapi.json, generated types in
 * src/api/generated/wire.ts); this file checks the dashboard against it and
 * against the shared fixtures the app's DtoContractFixtureTest pins to the
 * Kotlin DTOs:
 *
 *  - compile-time key-set asserts below pin fixture keys to the generated
 *    types (through types.ts' same-name aliases), so a gained/lost key on
 *    either side fails `npm run typecheck`;
 *  - at runtime every schema's `x-fixture` pin must name exactly the
 *    fixture keys that schema documents (undocumented keys and missing
 *    required/non-nullable keys fail), every vocabulary-backed fixture
 *    value must sit in its generated enum, every WEB_OVERRIDES divergence
 *    must sit inside its generated span (cameraIsoMax excepted — see
 *    defaults.ts), API_DEFAULTS must match the settings fixture's defaults,
 *    and every `/api/` literal in client.ts must be a documented path (or
 *    one of the outside-router routes the document itself names).
 *
 * What is deliberately NOT restated here: property sets, defaults and
 * bounds as literals (the document's to declare once), and the client
 * functions' inline auth/push answer shapes, which have no schema because
 * the auth filter and push routes answer outside the router — those stay
 * pinned through `ReturnType` below.
 */

// ── compile-time key-set asserts ──

type RequiredKeys<T> = { [K in keyof T]-?: {} extends Pick<T, K> ? never : K }[keyof T]
type AssertTrue<T extends true> = T
/** Exact key-set equality, both directions (the fixture is the maximal variant). */
type KeysExactlyEqual<T, F> = [keyof T] extends [keyof F]
  ? ([keyof F] extends [keyof T] ? true : false)
  : false
/** Subset form for fixtures that legitimately omit wire-optional fields. */
type FixtureKeysCovered<T, F> = [keyof F] extends [keyof T]
  ? ([RequiredKeys<T>] extends [keyof F] ? true : false)
  : false

type _AllSettings = AssertTrue<KeysExactlyEqual<AllSettings, typeof settingsFixture>>
type _CameraSettings = AssertTrue<KeysExactlyEqual<CameraSettings, typeof settingsFixture.camera>>
type _StreamingSettings = AssertTrue<KeysExactlyEqual<StreamingSettings, typeof settingsFixture.streaming>>
type _SettingsExport = AssertTrue<KeysExactlyEqual<SettingsExport, typeof settingsExportFixture>>
type _WebUiLayout = AssertTrue<KeysExactlyEqual<WebUiLayoutDto, typeof uiLayoutFixture>>
type _DeviceStatus = AssertTrue<KeysExactlyEqual<DeviceStatus, typeof statusFixture>>
type _Gallery = AssertTrue<KeysExactlyEqual<GalleryResponse, typeof galleryFixture>>
type _RecordingStatus = AssertTrue<KeysExactlyEqual<RecordingStatus, typeof recordingStatusFixture>>
type _RecordingSessions = AssertTrue<KeysExactlyEqual<RecordingSessionsResponse, typeof recordingSessionsFixture>>
type _Lenses = AssertTrue<KeysExactlyEqual<LensesResponse, typeof lensesFixture>>
type _StreamClients = AssertTrue<KeysExactlyEqual<StreamClients, typeof streamClientsFixture>>
type _IntervalCaptureStatus = AssertTrue<KeysExactlyEqual<IntervalCaptureStatus, typeof intervalCaptureStatusFixture>>
type _DetectionEvents = AssertTrue<KeysExactlyEqual<DetectionEventsResponse, typeof detectionEventsFixture>>
type _DetectionTest = AssertTrue<KeysExactlyEqual<DetectionTestResponse, typeof detectionTestFixture>>
type _CameraReset = AssertTrue<KeysExactlyEqual<CameraResetResponse, typeof cameraResetResponseFixture>>
type _SystemInfo = AssertTrue<KeysExactlyEqual<SystemInfo, typeof systemFixture>>
type _DetectionStats = AssertTrue<KeysExactlyEqual<DetectionStats, typeof detectionStatsFixture>>
type _SuppressedEpisodes = AssertTrue<KeysExactlyEqual<SuppressedEpisodesResponse, typeof suppressedEpisodesFixture>>
type _SuppressedSnapshot = AssertTrue<KeysExactlyEqual<SuppressedSnapshotResponse, typeof suppressedSnapshotFixture>>
type _AuditLog = AssertTrue<KeysExactlyEqual<AuditLogResponse, typeof auditLogFixture>>
type _AuthConfig = AssertTrue<KeysExactlyEqual<AuthConfig, typeof authConfigFixture>>
type _GalleryItem = AssertTrue<KeysExactlyEqual<GalleryItem, (typeof galleryFixture.items)[number]>>
type _RecordingSession = AssertTrue<KeysExactlyEqual<RecordingSession, (typeof recordingSessionsFixture.sessions)[number]>>
type _RecordingTimelineMarker = AssertTrue<KeysExactlyEqual<RecordingTimelineMarker, (typeof recordingSessionsFixture.markers)[number]>>
type _LensInfo = AssertTrue<KeysExactlyEqual<LensInfo, (typeof lensesFixture.lenses)[number]>>
type _DetectionEvent = AssertTrue<KeysExactlyEqual<DetectionEvent, (typeof detectionEventsFixture.events)[number]>>
type _AuditEntry = AssertTrue<KeysExactlyEqual<AuditEntry, (typeof auditLogFixture.entries)[number]>>
type _MotionCounters = AssertTrue<KeysExactlyEqual<MotionCounters, typeof detectionStatsFixture.motion>>
type _DailyCount = AssertTrue<KeysExactlyEqual<DailyCount, (typeof detectionStatsFixture.perDay)[number]>>
type _LabeledCount = AssertTrue<KeysExactlyEqual<LabeledCount, (typeof detectionStatsFixture.topZones)[number]>>
type _SuppressedEpisode = AssertTrue<KeysExactlyEqual<SuppressedEpisode, (typeof suppressedEpisodesFixture.entries)[number]>>
type _RtspClient = AssertTrue<KeysExactlyEqual<RtspClient, (typeof streamClientsFixture.rtspClients)[number]>>
type _RecordingFailure = AssertTrue<KeysExactlyEqual<RecordingFailure, typeof recordingStatusFixture.lastFailure>>
type _ControlRangeZoom = AssertTrue<KeysExactlyEqual<ControlRange, typeof statusFixture.zoomRange>>
type _ControlRangeIso = AssertTrue<KeysExactlyEqual<ControlRange, typeof statusFixture.isoRange>>
type _ControlRangeExposure = AssertTrue<KeysExactlyEqual<ControlRange, typeof statusFixture.exposureCompensationRange>>
type _StatusBattery = AssertTrue<KeysExactlyEqual<DeviceStatus['battery'], typeof statusFixture.battery>>
type _StatusAdaptive = AssertTrue<KeysExactlyEqual<NonNullable<DeviceStatus['adaptiveBitrate']>, typeof statusFixture.adaptiveBitrate>>
type _StatusConnQuality = AssertTrue<KeysExactlyEqual<NonNullable<DeviceStatus['connectionQuality']>, typeof statusFixture.connectionQuality>>
type _ClientDetail = AssertTrue<KeysExactlyEqual<ClientConnectionDetail, (typeof statusFixture.connectionQuality.clientDetails)[keyof typeof statusFixture.connectionQuality.clientDetails]>>
type _StatusWatchdog = AssertTrue<KeysExactlyEqual<NonNullable<DeviceStatus['watchdog']>, typeof statusFixture.watchdog>>
type _StatusEncoded = AssertTrue<KeysExactlyEqual<NonNullable<DeviceStatus['encodedStream']>, typeof statusFixture.encodedStream>>
type _StatusWhep = AssertTrue<KeysExactlyEqual<NonNullable<DeviceStatus['whepStream']>, typeof statusFixture.whepStream>>
type _SystemBattery = AssertTrue<KeysExactlyEqual<SystemInfo['battery'], typeof systemFixture.battery>>
type _SystemStorage = AssertTrue<KeysExactlyEqual<SystemInfo['storage'], typeof systemFixture.storage>>
type _SystemCrash = AssertTrue<KeysExactlyEqual<NonNullable<SystemInfo['crashRelaunch']>, typeof systemFixture.crashRelaunch>>
type _SystemHeartbeat = AssertTrue<KeysExactlyEqual<NonNullable<SystemInfo['heartbeat']>, typeof systemFixture.heartbeat>>
type _AutomationLimits = AssertTrue<KeysExactlyEqual<AutomationLimitsDto, typeof automationFixture.limits>>
type _CatalogAction = AssertTrue<KeysExactlyEqual<AutomationCatalogActionDto, GenCatalogActionDto>>
type _CatalogActionFixture = AssertTrue<KeysExactlyEqual<AutomationCatalogActionDto, (typeof automationFixture.catalog)[number]>>
type _CatalogTriggerFixture = AssertTrue<KeysExactlyEqual<AutomationCatalogTriggerDto, GenCatalogTriggerDto>>
type _CatalogTriggerFixtureKeys = AssertTrue<KeysExactlyEqual<AutomationCatalogTriggerDto, (typeof automationFixture.triggers)[number]>>
type _CatalogConditionFixtureKeys = AssertTrue<KeysExactlyEqual<AutomationCatalogConditionDto, GenCatalogConditionDto>>
type _CatalogConditionFixture = AssertTrue<KeysExactlyEqual<AutomationCatalogConditionDto, (typeof automationFixture.conditions)[number]>>
type _WebUiColumn = AssertTrue<KeysExactlyEqual<WebUiColumnDto, typeof uiLayoutFixture.column>>
type _WebUiSection = AssertTrue<KeysExactlyEqual<WebUiSectionPlacementDto, (typeof uiLayoutFixture.sections)[number]>>
type _WebUiPreset = AssertTrue<KeysExactlyEqual<WebUiLayoutPresetDto, (typeof uiLayoutFixture.presets)[number]>>
type _WebUiPresetColumn = AssertTrue<KeysExactlyEqual<WebUiColumnDto, (typeof uiLayoutFixture.presets)[number]['column']>>
type _WebUiPresetSection = AssertTrue<KeysExactlyEqual<WebUiSectionPlacementDto, (typeof uiLayoutFixture.presets)[number]['sections'][number]>>
type _ExportSettings = AssertTrue<KeysExactlyEqual<NonNullable<SettingsExport['settings']>, typeof settingsExportFixture.settings>>
type _ExportCamera = AssertTrue<KeysExactlyEqual<NonNullable<SettingsExport['settings']>['camera'], typeof settingsExportFixture.settings.camera>>
type _ExportStreaming = AssertTrue<KeysExactlyEqual<NonNullable<SettingsExport['settings']>['streaming'], typeof settingsExportFixture.settings.streaming>>
type _SessionList = AssertTrue<KeysExactlyEqual<SessionListResponse, typeof authSessionsFixture>>
type _Vapid = AssertTrue<KeysExactlyEqual<VapidPublicKeyDto, typeof vapidPublicFixture>>
type _PushSubscriptions = AssertTrue<KeysExactlyEqual<PushSubscriptionsResponseDto, typeof pushSubscriptionsFixture>>
type _PushSubscriptionEntry = AssertTrue<KeysExactlyEqual<PushSubscriptionDto, (typeof pushSubscriptionsFixture.subscriptions)[number]>>
type _UnifiedTargets = AssertTrue<KeysExactlyEqual<UnifiedPushTargetsResponseDto, typeof unifiedPushTargetsFixture>>
type _UnifiedTargetEntry = AssertTrue<KeysExactlyEqual<UnifiedPushTargetDto, (typeof unifiedPushTargetsFixture.targets)[number]>>
type _UnifiedRemove = AssertTrue<KeysExactlyEqual<UnifiedPushRemoveResponseDto, typeof unifiedPushRemoveFixture>>
// Subset forms: the fixture legitimately omits wire-optional fields.
type _StatusStreaming = AssertTrue<FixtureKeysCovered<DeviceStatus['streaming'], typeof statusFixture.streaming>>
type _AutomationRule = AssertTrue<FixtureKeysCovered<AutomationRuleDto, (typeof automationFixture.rules)[number]>>
type _CatalogParam = AssertTrue<FixtureKeysCovered<AutomationCatalogParamDto, (typeof automationFixture.catalog)[number]['params'][number]>>
type _MotionCapture = AssertTrue<FixtureKeysCovered<MotionCaptureResponse, typeof motionCaptureFixture>>
type _SystemRestart = AssertTrue<FixtureKeysCovered<SystemRestartResponse, typeof systemRestartResponseFixture>>
type _RecordingStart = AssertTrue<FixtureKeysCovered<RecordingStartResponse, typeof recordingStartResponseFixture>>
type _AutomationTest = AssertTrue<FixtureKeysCovered<AutomationTestResponseDto, typeof automationTestFixture>>
// Outside-router answers (no schema): pinned through the client return types.
type AuthStatusResponse = Awaited<ReturnType<typeof getAuthStatus>>
type SessionStatusResponse = Awaited<ReturnType<typeof getSessionStatus>>
type LoginResponse = Awaited<ReturnType<typeof login>>
type AuthSessionsResponse = Awaited<ReturnType<typeof getAuthSessions>>
type _AuthStatus = AssertTrue<KeysExactlyEqual<AuthStatusResponse, typeof authStatusFixture>>
type _SessionStatus = AssertTrue<KeysExactlyEqual<SessionStatusResponse, typeof authSessionFixture>>
type _Login = AssertTrue<FixtureKeysCovered<LoginResponse, typeof authLoginFixture>>
type _AuthSessions = AssertTrue<FixtureKeysCovered<AuthSessionsResponse, Omit<typeof authSessionsFixture, 'count'>>>
type _AuthSessionEntry = AssertTrue<FixtureKeysCovered<SessionDto, (typeof authSessionsFixture.sessions)[number]>>
type _AuthSessionInfoEntry = AssertTrue<FixtureKeysCovered<AuthSessionInfo, (typeof authSessionsFixture.sessions)[number]>>
type _PushInfoEntry = AssertTrue<KeysExactlyEqual<PushSubscriptionInfo, (typeof pushSubscriptionsFixture.subscriptions)[number]>>
type _UnifiedInfoEntry = AssertTrue<KeysExactlyEqual<UnifiedPushTargetInfo, (typeof unifiedPushTargetsFixture.targets)[number]>>
type _DeleteMedia = AssertTrue<FixtureKeysCovered<Awaited<ReturnType<typeof deleteMedia>>, typeof commandResponseFixture>>
type _DeleteMediaBatch = AssertTrue<FixtureKeysCovered<Awaited<ReturnType<typeof deleteMediaBatch>>, typeof batchDeleteResponseFixture>>
type _StreamAction = AssertTrue<FixtureKeysCovered<Awaited<ReturnType<typeof startWebStream>>, typeof streamActionResponseFixture>>
type _Capture = AssertTrue<FixtureKeysCovered<Awaited<ReturnType<typeof capturePhoto>>, typeof captureResponseFixture>>
type _Subscribe = AssertTrue<FixtureKeysCovered<SuccessResponse, typeof commandResponseFixture>>
type _VapidClient = AssertTrue<KeysExactlyEqual<Awaited<ReturnType<typeof getVapidPublicKey>>, typeof vapidPublicFixture>>
type _UnifiedClient = AssertTrue<KeysExactlyEqual<Awaited<ReturnType<typeof listUnifiedPushTargets>>, typeof unifiedPushTargetsFixture>>
type _UnifiedRemoveClient = AssertTrue<KeysExactlyEqual<Awaited<ReturnType<typeof removeUnifiedPushTarget>>, typeof unifiedPushRemoveFixture>>
type _PushListClient = AssertTrue<KeysExactlyEqual<Awaited<ReturnType<typeof listPushSubscriptions>>, typeof pushSubscriptionsFixture>>
// Request-body subset pins (no served fixture exists for request shapes):
// the web RecordingConfig is the deliberate subset the recording-start
// route consumes — the server-only trigger/preRollSeconds/usePreRollMuxer
// are optional in the generated type (WEB_OPTIONAL) and never sent.
type ExpectedRecordingConfig = {
  durationSeconds: number
  repeatIntervalSeconds: number
  quality: RecordingQuality
  includeAudio: boolean
  startTimeMs?: number | null
}
type _RecordingConfigBody = AssertTrue<FixtureKeysCovered<RecordingConfig, ExpectedRecordingConfig>>
type _IntervalBody = AssertTrue<KeysExactlyEqual<IntervalCaptureConfig, {
  intervalSeconds: number
  totalCaptures: number
  flashMode: FlashMode
}>>
type _TestArmBody = AssertTrue<FixtureKeysCovered<AutomationTestArmRequestDto, { ruleId: string }>>


// ── fixtures against the document ──

type SchemaShape = {
  properties?: Record<string, { nullable?: boolean }>
  required?: string[]
  'x-fixture'?: string
}
const schemas = openapiDocument.components.schemas as Record<string, SchemaShape>

function fixtureAt(pin: string): unknown {
  const [file, pointer] = pin.split('#/')
  let node: unknown = JSON.parse(
    readFileSync(new URL(`../contract/${file}`, import.meta.url), 'utf8'),
  )
  for (const step of (pointer ?? '').split('/').filter(Boolean)) {
    node = Array.isArray(node)
      ? (node as unknown[])[Number(step)]
      : (node as Record<string, unknown>)[step]
  }
  return node
}

describe('fixtures against the document', () => {
  it('every x-fixture pin names exactly its schema\u2019s documented keys', () => {
    let pins = 0
    for (const [name, schema] of Object.entries(schemas)) {
      const pin = schema['x-fixture']
      if (!pin) continue
      pins++
      const fixture = fixtureAt(pin) as Record<string, unknown>
      const properties = schema.properties ?? {}
      const fixtureKeys = Object.keys(fixture)
      const undocumented = fixtureKeys.filter((k) => !(k in properties))
      expect(undocumented, `${name} (${pin}): undocumented keys`).toEqual([])
      const required = new Set(schema.required ?? [])
      const missing = Object.entries(properties)
        .filter(([k, p]) => required.has(k) || p.nullable !== true)
        .map(([k]) => k)
        .filter((k) => !(k in fixture))
      expect(missing, `${name} (${pin}): required/non-nullable keys absent from the fixture`).toEqual([])
    }
    expect(pins).toBeGreaterThan(0)
  })
})

// ── vocabulary pins: fixture values inside the generated enums ──

describe('vocabulary pins', () => {
  it('every vocabulary-backed fixture value sits in its generated enum', () => {
    const s = settingsFixture.streaming
    const c = settingsFixture.camera
    const pins: Array<[unknown, readonly string[], string]> = [
      [s.rtspInputFormat, VOCABULARY.RtspInputFormat, 'rtspInputFormat'],
      [s.rtspResolution, VOCABULARY.RtspResolution, 'rtspResolution'],
      [s.rtspVideoCodec, VOCABULARY.RtspVideoCodec, 'rtspVideoCodec'],
      [s.overlayPosition, VOCABULARY.OverlayPosition, 'overlayPosition'],
      [s.backupTarget, VOCABULARY.BackupTarget, 'backupTarget'],
      [s.photoResolution, VOCABULARY.PhotoResolution, 'photoResolution'],
      [s.photoAspectRatio, VOCABULARY.PhotoAspectRatio, 'photoAspectRatio'],
      [s.mlModelState, VOCABULARY.MlModelState, 'mlModelState'],
      [c.focusMode, VOCABULARY.FocusMode, 'focusMode'],
      [c.whiteBalance, VOCABULARY.WhiteBalance, 'whiteBalance'],
      [c.resolution, VOCABULARY.Resolution, 'resolution'],
      [c.hdrMode, VOCABULARY.HdrMode, 'hdrMode'],
      [c.nightVisionMode, VOCABULARY.NightVisionMode, 'nightVisionMode'],
      [String(c.outputRotation), VOCABULARY.OutputRotation.map(String), 'outputRotation'],
      [statusFixture.thermal, VOCABULARY.ThermalState, 'thermal'],
      [systemFixture.batteryOptimizationState, VOCABULARY.BatteryOptimizationState, 'batteryOptimizationState'],
      [systemFixture.crashRelaunch.state, VOCABULARY.CrashRelaunchState, 'crashRelaunch.state'],
      [auditLogFixture.entries[0].outcome, VOCABULARY.AuditOutcome, 'audit outcome'],
      [galleryFixture.items[0].type, VOCABULARY.CaptureType, 'gallery type'],
      [recordingSessionsFixture.sessions[0].trigger, VOCABULARY.RecordingTrigger, 'session trigger'],
      [motionCaptureFixture.state, VOCABULARY.MotionCaptureState, 'motion capture state'],
      [detectionEventsFixture.events[0].type, VOCABULARY.DetectionEventType, 'detection event type'],
      [authSessionFixture.role, VOCABULARY.SessionRole, 'session role'],
    ]
    for (const stream of [statusFixture.streaming]) {
      for (const key of ['rtmpStatus', 'whipStatus', 'srtStatus'] as const) {
        const value = stream[key]
        if (value != null) pins.push([value, VOCABULARY.PushStatus, `streaming.${key}`])
      }
    }
    const gate = (detectionEventsFixture.events[0] as unknown as DetectionEvent).gateOutcome
    if (gate != null) pins.push([gate, VOCABULARY.GateOutcome, 'gateOutcome'])
    for (const rule of automationFixture.rules) {
      pins.push([rule.triggerType, automationFixture.triggers.map((t) => t.id), 'rule trigger catalog id'])
      pins.push([rule.conditionMode, VOCABULARY.AutomationConditionMode, 'conditionMode'])
      pins.push([rule.missedRunPolicy, VOCABULARY.AutomationMissedRunPolicy, 'missedRunPolicy'])
      for (const a of rule.actions) pins.push([a.type, automationFixture.catalog.map((e) => e.id), 'rule action catalog id'])
      for (const cond of rule.conditions) pins.push([cond.type, automationFixture.conditions.map((e) => e.id), 'rule condition catalog id'])
    }
    for (const entry of [...automationFixture.catalog, ...automationFixture.triggers, ...automationFixture.conditions]) {
      pins.push([entry.icon, VOCABULARY.AutomationIconVocabulary, `catalog icon ${entry.id}`])
      for (const param of entry.params) pins.push([param.kind, VOCABULARY.AutomationParamKind, `param kind ${param.name}`])
    }
    for (const entry of automationFixture.catalog) {
      pins.push([entry.catchUp, VOCABULARY.AutomationCatchUp, `catchUp ${entry.id}`])
    }
    for (const [value, vocabulary, label] of pins) {
      expect(vocabulary, `${label}: ${String(value)}`).toContain(value as never)
    }
  })

  it('the reset verdict vocabulary is exactly the generated enum', () => {
    expect([...VOCABULARY.CameraResetVerdict]).toEqual([
      'REBIND', 'CAMERAX_HANDLES', 'REBOOT_REQUIRED', 'WAIT_CAMERA_ADDED',
    ])
    const wireVerdicts: Record<NonNullable<CameraResetResponse['verdict']>, string> = {
      REBIND: VERDICT_REBIND,
      CAMERAX_HANDLES: VERDICT_CAMERAX_HANDLES,
      REBOOT_REQUIRED: VERDICT_REBOOT_REQUIRED,
      WAIT_CAMERA_ADDED: VERDICT_WAIT_CAMERA_ADDED,
    }
    expect(Object.values(wireVerdicts)).toEqual([...VOCABULARY.CameraResetVerdict])
  })
})

// ── free-string reason vocabularies the dashboard localizes ──

describe('refusal-reason vocabularies', () => {
  it('restart/reset reasons keep their wire spellings', () => {
    expect(RESTART_REASON_EXACT_ALARM_NOT_GRANTED).toBe('exact_alarm_not_granted')
    expect(RESTART_REASON_SOFT_RESTART_FAILED).toBe('soft_restart_failed')
    expect(RESTART_MODE_SOFT).toBe('soft')
    expect(RESTART_MODE_PROCESS).toBe('process')
    expect({
      a: RESET_REASON_REBIND_DENIED, b: RESET_REASON_BUDGET_SPENT,
      c: RESET_REASON_REBOOT_REQUIRED, d: RESET_REASON_CAMERA_REMOVED,
    }).toEqual({
      a: 'rebind_denied', b: 'rebind_budget_spent',
      c: 'reboot_required', d: 'camera_removed',
    })
  })

  it('recording-start reasons resolve to localized refusal keys', () => {
    for (const reason of [
      RECORDING_START_REASON_ACTIVE,
      RECORDING_START_REASON_FINALIZING,
      RECORDING_START_REASON_DENIED,
    ]) {
      expect(reason).toMatch(/^(recording_active|recording_finalizing|start_denied)$/)
      const display = recordingStartRefusalDisplay({ success: false, reason, hint: 'device text' })
      expect(display, `reason '${reason}' has no key of its own`).toHaveProperty('messageKey')
    }
  })

  it('recording-failure reasons and details resolve to localized keys', () => {
    expect(RECORDING_FAILURE_REASON_START_FAILED).toBe('start_failed')
    expect(RECORDING_FAILURE_REASON_RECORDING_ERROR).toBe('recording_error')
    expect(RECORDING_FAILURE_REASON_START_DROPPED).toBe('start_dropped')
    expect(RECORDING_FAILURE_DETAIL_FOREGROUND_REFUSED).toBe('foreground_start_refused')
    expect(recordingFailureDisplay({ reason: RECORDING_FAILURE_REASON_START_FAILED, atMs: 1 })).toEqual({
      messageKey: 'recording.failed.start',
    })
    expect(recordingFailureDisplay({
      reason: RECORDING_FAILURE_REASON_START_FAILED,
      detail: RECORDING_FAILURE_DETAIL_FOREGROUND_REFUSED,
      atMs: 1,
    })).toEqual({ messageKey: 'recording.startDenied.blocked' })
    expect(recordingFailureDisplay({ reason: RECORDING_FAILURE_REASON_RECORDING_ERROR, atMs: 1 })).toEqual({
      messageKey: 'recording.failed.recording',
    })
    expect(recordingFailureDisplay({ reason: RECORDING_FAILURE_REASON_START_DROPPED, atMs: 1 })).toEqual({
      messageKey: 'recording.failed.dropped',
    })
  })
})

// ── API_DEFAULTS lockstep ──

// The streaming fields whose fixture values are the defaults (the maximal
// fixture carries non-default values elsewhere — zones, URLs — which the
// document-vs-fixture loop above already covers by key set).
const STREAMING_DEFAULT_KEYS = [
  'videoBitrateKbps', 'recordingBitrateKbps',
  'webStreamingEnabled', 'jpegQuality', 'adaptiveBitrateEnabled', 'adaptiveEncodedBitrateEnabled',
  'showPreview', 'streamAudioEnabled', 'streamAudioBitrateKbps', 'streamAudioChannels',
  'streamAudioEchoCancellation', 'recordingAudioEnabled', 'rtspEnabled', 'rtspTlsEnabled',
  'rtspBasicAuthCompat', 'rtspSubStreamEnabled', 'rtspPort', 'rtspInputFormat', 'rtspResolution',
  'rtspVideoCodec', 'rtmpEnabled', 'rtmpUrl', 'whipEnabled', 'whipUrl', 'whipToken',
  'whipStunServer', 'srtEnabled', 'overlayEnabled', 'overlayPosition', 'overlayTextColor',
  'overlayBackgroundColor', 'overlayFontSize', 'overlayPadding', 'overlayLineHeight',
  'showTimestamp', 'showBranding', 'showStatus', 'showCustomText', 'watchdogEnabled',
  'mjpegStaleReapEnabled', 'watchdogMaxRetries', 'watchdogCheckIntervalSeconds', 'fsiCameraResumeEnabled',
  'mdnsEnabled', 'motionDetectionEnabled', 'motionSensitivityPercent', 'motionRecordingEnabled',
  'motionPreRollSeconds', 'motionPostRollSeconds', 'motionArmScheduleEnabled', 'motionArmStartMinute',
  'motionArmEndMinute', 'motionArmDaysMask', 'soundDetectionEnabled', 'soundThresholdPercent',
  'soundAdaptiveNoiseFloor', 'soundRecordingEnabled', 'motionCooldownSeconds', 'soundCooldownSeconds',
  'soundClassificationEnabled', 'soundClassificationConfidencePercent', 'maskingEnabled',
  'soundTriggerEnabled', 'webhookEnabled', 'webhookUrl', 'webhookHeaders', 'autoSiren', 'autoTorch',
  'sirenDurationSeconds', 'autoDeterrenceCooldownSeconds', 'backupEnabled', 'backupWifiOnly',
  'backupTarget', 'backupWebdavUrl', 'backupWebdavUsername', 'backupWebdavPassword', 'telegramChatId',
  'telegramBotToken', 'apiTokenEnabled', 'apiTokenConfigured', 'apiToken', 'httpsEnabled',
  'audioDeviceId', 'detectionNotificationsEnabled', 'alertQuietHoursEnabled', 'alertQuietHoursStartMinute',
  'alertQuietHoursEndMinute', 'keepAwakeEnabled', 'tamperDetectionEnabled', 'mqttEnabled',
  'mqttTelemetryEnabled', 'mqttBrokerHost', 'mqttBrokerPort', 'mqttUsername', 'mqttPassword', 'mqttTls',
  'mqttDiscoveryPrefix', 'pushEnabled', 'unifiedPushEnabled', 'mlDetectionEnabled', 'mlMinScorePercent',
  'mlIncludePerson', 'mlIncludePets', 'mlIncludeVehicles', 'mlModelState', 'mlModelProgress',
  'mlModelError', 'continuousRecording', 'continuousSegmentMinutes', 'onvifEnabled', 'ecoIdleFpsEnabled',
  'captureRetentionDays', 'eventRetentionDays', 'statsRetentionDays', 'storageQuotaMb',
  'mediaEncryptionEnabled', 'photoResolution', 'photoAspectRatio', 'photoJpegQuality',
  'photoMaximizeQuality', 'rawCaptureEnabled',
] as const

const CAMERA_DEFAULT_KEYS: Record<string, keyof typeof API_DEFAULTS> = {
  exposureCompensation: 'cameraExposureCompensation',
  iso: 'cameraIso',
  exposureTime: 'cameraExposureTime',
  focusMode: 'cameraFocusMode',
  focusDistance: 'cameraFocusDistance',
  whiteBalance: 'cameraWhiteBalance',
  colorTemperature: 'cameraColorTemperature',
  zoomRatio: 'cameraZoomRatio',
  resolution: 'cameraResolution',
  stabilization: 'cameraStabilization',
  hdrMode: 'cameraHdrMode',
  sceneMode: 'cameraSceneMode',
  nightVisionMode: 'cameraNightVisionMode',
  outputRotation: 'cameraOutputRotation',
  orientationLocked: 'cameraOrientationLocked',
}

describe('API_DEFAULTS lockstep with the fixtures', () => {
  it('streaming fallbacks match the settings fixture defaults', () => {
    const streaming = settingsFixture.streaming as Record<string, unknown>
    expect(streaming.port).toBe(API_DEFAULTS.webPort)
    for (const key of STREAMING_DEFAULT_KEYS) {
      expect(streaming[key], key).toEqual((API_DEFAULTS as Record<string, unknown>)[key])
    }
  })

  it('camera fallbacks match the settings fixture defaults', () => {
    const camera = settingsFixture.camera as Record<string, unknown>
    for (const [fixtureKey, apiKey] of Object.entries(CAMERA_DEFAULT_KEYS)) {
      expect(camera[fixtureKey], fixtureKey).toEqual((API_DEFAULTS as Record<string, unknown>)[apiKey])
    }
    // Known divergence, kept intentionally: the DTO default is
    // StreamDefaults.STREAM_FPS (24) while the web select falls back to 30.
    expect(WIRE['CameraSettingsDto.frameRate']).toBe(24)
    expect(FRAME_RATE_OPTIONS).toContain(settingsFixture.camera.frameRate)
    expect(API_DEFAULTS.cameraFrameRate).toBe(WEB_OVERRIDES.cameraFrameRate)
  })

  it('every generated bound contains its generated default', () => {
    for (const [key, bounds] of Object.entries(WIRE_BOUNDS)) {
      const value = (WIRE as Record<string, unknown>)[key]
      if (typeof value !== 'number') continue
      if ('min' in bounds) expect(value, key).toBeGreaterThanOrEqual(bounds.min as number)
      if ('max' in bounds) expect(value, key).toBeLessThanOrEqual(bounds.max as number)
    }
  })

  it('every WEB_OVERRIDES subset sits inside its generated span', () => {
    const span = (key: string) => (WIRE_BOUNDS as Record<string, Record<string, number>>)[key]
    const inside = (override: number, bounds: Record<string, number>, label: string) => {
      if ('min' in bounds) expect(override, label).toBeGreaterThanOrEqual(bounds.min)
      if ('max' in bounds) expect(override, label).toBeLessThanOrEqual(bounds.max)
    }
    inside(WEB_OVERRIDES.cameraFocusDistanceMax, span('CameraSettingsDto.focusDistance'), 'focusDistanceMax')
    inside(WEB_OVERRIDES.cameraColorTemperatureMin, span('CameraSettingsDto.colorTemperature'), 'colorTemperatureMin')
    inside(WEB_OVERRIDES.cameraColorTemperatureMax, span('CameraSettingsDto.colorTemperature'), 'colorTemperatureMax')
    inside(WEB_OVERRIDES.overlayFontSizeMax, span('StreamingSettingsDto.overlayFontSize'), 'overlayFontSizeMax')
    inside(WEB_OVERRIDES.overlayPaddingMax, span('StreamingSettingsDto.overlayPadding'), 'overlayPaddingMax')
    inside(WEB_OVERRIDES.overlayLineHeightMax, span('StreamingSettingsDto.overlayLineHeight'), 'overlayLineHeightMax')
    // The two documented non-subset overrides, pinned as themselves:
    // cameraIsoMax is the declared pre-publish ceiling ABOVE the span.
    expect(WEB_OVERRIDES.cameraIsoMax).toBe(32_000)
    expect(WEB_OVERRIDES.cameraIsoMax).toBeGreaterThan(span('CameraSettingsDto.iso').max)
    expect(API_DEFAULTS.cameraIsoMax).toBe(WEB_OVERRIDES.cameraIsoMax)
    expect(API_DEFAULTS.cameraIsoMin).toBe(span('CameraSettingsDto.iso').min)
  })

  it('automation fallbacks match the automation fixture limits', () => {
    const limits = automationFixture.limits
    const expected: Record<string, unknown> = {
      automationMaxRules: limits.maxRules,
      automationMaxActionsPerRule: limits.maxActionsPerRule,
      automationMaxConditionsPerRule: limits.maxConditionsPerRule,
      automationCooldownMinSeconds: limits.cooldownMinSeconds,
      automationCooldownMaxSeconds: limits.cooldownMaxSeconds,
      automationCooldownDefaultSeconds: limits.cooldownDefaultSeconds,
      automationCooldownPresets: limits.cooldownPresetSeconds,
      automationMissedWindowMinMinutes: limits.missedWindowMinMinutes,
      automationMissedWindowMaxMinutes: limits.missedWindowMaxMinutes,
      automationMissedWindowDefaultMinutes: limits.missedWindowDefaultMinutes,
      automationMissedWindowPresets: limits.missedWindowPresetMinutes,
    }
    for (const [key, value] of Object.entries(expected)) {
      expect((API_DEFAULTS as Record<string, unknown>)[key], key).toEqual(value)
    }
    expect(API_DEFAULTS.automationMissedRunPolicies).toEqual([...VOCABULARY.AutomationMissedRunPolicy])
  })

  it('web UI layout fallbacks match the fixture defaults and sanitizer bounds', () => {
    expect(API_DEFAULTS.webUiLayoutSchemaVersion).toBe(uiLayoutFixture.schemaVersion)
    expect(API_DEFAULTS.webUiLayoutColumnWidthDefaultPx).toBe(uiLayoutFixture.column.widthPx)
    expect(INSPECTOR_LAYOUT_LIMITS).toEqual({
      schemaVersion: API_DEFAULTS.webUiLayoutSchemaVersion,
      columnWidthMinPx: API_DEFAULTS.webUiLayoutColumnWidthMinPx,
      columnWidthDefaultPx: API_DEFAULTS.webUiLayoutColumnWidthDefaultPx,
      columnWidthMaxPx: API_DEFAULTS.webUiLayoutColumnWidthMaxPx,
      maxSections: API_DEFAULTS.webUiLayoutMaxSections,
      maxCustomPresets: API_DEFAULTS.webUiLayoutMaxCustomPresets,
      maxCustomItemsPerSection: API_DEFAULTS.webUiLayoutMaxCustomItemsPerSection,
      maxTitleLength: API_DEFAULTS.webUiLayoutMaxTitleLength,
      maxPresetNameLength: API_DEFAULTS.webUiLayoutMaxPresetNameLength,
    })
  })
})

// ── client paths against the document ──

// Routes answered outside the router, named in the document's own info
// description: the auth filter's session routes and the binary audio
// uplink. Everything else client.ts calls must be a documented path.
const OUTSIDE_ROUTER_PATHS = new Set([
  '/api/audio/uplink',
  '/api/auth/login',
  '/api/auth/logout',
  '/api/auth/session',
  '/api/auth/status',
])

describe('client paths', () => {
  it('every /api/ literal in client.ts is a documented path or a named outside-router route', () => {
    const source = readFileSync(new URL('./api/client.ts', import.meta.url), 'utf8')
    const literals = new Set<string>()
    for (const match of source.matchAll(/['"`](\/api\/[^'"`]*)['"`]/g)) {
      const normalized = match[1]
        .split('?')[0]
        .replace(/\$\{[^}]*\}/g, '{param}')
      literals.add(normalized)
    }
    expect(literals.size).toBeGreaterThan(0)
    const normalizePath = (p: string) => p.replace(/\{[^}]*\}/g, '{param}')
    for (const literal of literals) {
      const documented = [...documentPaths()].some((path) => {
        const p = normalizePath(path)
        return literal === p || (path.endsWith('/') && literal.startsWith(p))
      })
      expect(documented || OUTSIDE_ROUTER_PATHS.has(literal), literal).toBe(true)
    }
  })
})

function documentPaths(): string[] {
  return Object.keys(openapiDocument.paths)
}

// ── fixture variants the maximal fixtures do not carry ──

describe('fixture variants', () => {
  it('a stale motion live sample carries only the verdict and the detections', () => {
    const stale = { stale: true, detections: [] } satisfies MotionLive
    expect(Object.keys(stale).sort()).toEqual(['detections', 'stale'])
  })

  it('detection stats without the motion block still assign to DetectionStats', () => {
    const { motion: _motion, ...rest } = detectionStatsFixture
    const stats = rest satisfies DetectionStats
    expect('motion' in stats).toBe(false)
  })

  it('a detection event without motion diagnostics still assigns to DetectionEvent', () => {
    const event = detectionEventsFixture.events[0] as DetectionEvent
    const bare: DetectionEvent = {
      id: event.id,
      type: event.type,
      source: event.source,
      timestampMs: event.timestampMs,
      dispatchedActions: event.dispatchedActions,
      zones: event.zones,
    }
    expect(bare.changedCells).toBeUndefined()
  })

  it('the auth roster models both expiresAtMs shapes', () => {
    const roster = authSessionsFixture as unknown as AuthSessionsResponse & { count: number }
    expect(roster.count).toBe(roster.sessions.length)
    expect(roster.sessions[0].expiresAtMs).toBeGreaterThan(0)
    expect(roster.sessions[1]).not.toHaveProperty('expiresAtMs')
  })

  it('automation rules model fired and never-fired lastFiredAt', () => {
    const rules = automationFixture.rules as AutomationRuleDto[]
    expect(rules[0].lastFiredAt).toBeGreaterThanOrEqual(0)
    expect(rules[1].lastFiredAt ?? null).toBeNull()
  })
})
