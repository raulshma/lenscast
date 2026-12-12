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
  type AutomationIconVocabulary,
  type CameraSettings,
  type CameraResetResponse,
  type ClientConnectionDetail,
  type ControlRange,
  type DailyCount,
  type DetectionEvent,
  type DetectionEventClip,
  type DetectionStats,
  type DetectionTestResponse,
  type DeviceStatus,
  type FlashMode,
  type DetectionEventsResponse,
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
  type RecordingStartResponse,
  type RecordingSessionsResponse,
  type RecordingStatus,
  type RtspClient,
  type SessionRole,
  type SettingsExport,
  type SuppressedEpisodesResponse,
  type SuppressedSnapshotResponse,
  type StreamClients,
  type StreamingSettings,
  type SuppressedEpisode,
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
import { API_DEFAULTS } from './api/defaults'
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
import {
  capturePhoto,
  deleteMedia,
  deleteMediaBatch,
  deletePushSubscription,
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
import { AUTOMATION_ACTION_TYPES } from './lib/automation'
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

// The checked-in JSON files in web/contract/ are the shared DTO contract:
// app's DtoContractFixtureTest serializes the Kotlin DTOs (through the
// production AppJson adapters) and asserts they match these exact files, so
// any Kotlin-side shape change lands here and turns this suite red. Most key
// sets below are DERIVED from the fixtures (Object.keys); small fixed wire
// vocabularies list their fields explicitly where the names themselves are
// the contract. Every key assertion is exact (both directions) — a hand list
// could only rot by matching a drifted fixture, and the fixtures are pinned to
// the real DTOs by DtoContractFixtureTest. See CONTEXT.md "Web API Handlers".
//
// The `fixture as Type` casts below are NOT self-checking: `as` permits the
// assertion whenever either side is assignable to the other, and the runtime
// expectKeys calls read the fixture object, so a types.ts/client.ts shape
// drift is invisible to both tsc and this suite (mutation-verified on
// LensesResponse: adding a bogus required key, and removing the fixture's
// `selectedIndex`, each passed typecheck + all tests; the hand-listed key
// sets do not help either — they never mention the TS type, as a bogus-key
// mutation on the hand-listed StreamClients also passed every runtime test,
// caught only incidentally by unrelated typed mock literals). The
// compile-time key-set assertions after the alias block below tie
// `keyof Type` to `keyof typeof fixture` so that drift fails typecheck:
// exact equality where the fixture is the maximal wire variant, and the
// subset form (every fixture key declared, every required key present in
// the fixture) where the fixture legitimately omits wire-optional fields
// (MotionCaptureResponse, BatchDeleteResponse, LoginResponse,
// AutomationStateDto's testArmedRuleId, AutomationTestResponseDto's
// `error`, SystemRestartResponse's `mode`/`step`, StreamActionResponse's
// and CaptureResponse's `error`, the status streaming block's
// rtmp/whip/srt `error`s, an automation rule's `lastFiredAt`, a catalog
// param's mutually exclusive
// min/max vs values) or serves a key the client type deliberately does
// not declare (AuthSessionsResponse's `count`, excluded via Omit).
// Top-level keys, the two settings sections, and the nested shapes whose
// fixture section/element is maximal carry compile-time assertions: the
// gallery item, recording session, lens, detection event and audit entry
// `[number]` elements, the status inline blocks (battery,
// adaptiveBitrate, connectionQuality + its client detail, watchdog,
// encodedStream, whepStream), the system blocks (battery, storage,
// crashRelaunch, heartbeat), the automation catalog entries, limits and
// rule action/condition elements, the ui-layout column/section/preset,
// the detection-stats motion/perDay/topZones/topLabels rows, the
// motion-live detection + box, the suppressed entry, the stream-clients
// rtspClients element, recording `lastFailure`, the settings-export
// inner settings (camera/streaming included), the detection-event
// `clips[]` element, the settings zone elements (masking/motion zone +
// polygon/point — the fixture carries one maximal zone per list), and
// the status ControlRange blocks (zoom/iso/exposureCompensation ranges).
// The inline client.ts roster entries (auth sessions, push subscriptions,
// unifiedpush targets) carry compile-time element assertions below too, so
// no roster shape is runtime-only any more. Request bodies have no served
// fixture: their wire keys are pinned at runtime by fetch-mock body captures
// (api/clientRequestBodies.test.ts) and, for the three typed config bodies,
// by the dual-literal compile-time pins below.

/**
 * Exact key-set equality, both directions: the object's keys and the
 * expected list must match exactly. Keys in `optionalKeys` may be present or
 * absent (wire-optional fields Moshi omits when null) but are the only
 * allowed extras.
 */
function expectKeys(obj: Record<string, unknown>, keys: string[], optionalKeys: string[] = []): void {
  const present = Object.keys(obj)
    .filter((key) => !optionalKeys.includes(key))
    .sort()
  expect(present).toEqual([...keys].sort())
}

/** The key list a fixture (section) pins, sorted for stable diffs. */
function keysOf(obj: unknown): string[] {
  return Object.keys(obj as Record<string, unknown>).sort()
}

/** The keys every MotionCaptureResponse answer carries (types.ts MotionCaptureResponse). */
const MOTION_CAPTURE_KEYS = ['rawPlanes', 'state', 'success']

/** The file's fields, carried only by an answer that has them (Moshi omits the null). */
const MOTION_CAPTURE_OPTIONAL_KEYS = [
  'bytes', 'cols', 'droppedSamples', 'error', 'fileName', 'rotation', 'rows', 'samples', 'seconds',
]

/**
 * The catalog ids GET /api/automation publishes today — DERIVED from the
 * checked-in fixture, exactly like lib/automation's AUTOMATION_ACTION_TYPES:
 * the app's DtoContractFixtureTest pins the fixture to the real
 * AutomationActionCatalog, so this list is device truth with no hand mirror
 * to rot (exactness is asserted below, both directions).
 */
const AUTOMATION_CATALOG_IDS: readonly string[] = automationFixture.catalog.map((entry) => entry.id)

/** The trigger catalog ids GET /api/automation publishes (AutomationTriggerCatalog). */
const AUTOMATION_TRIGGER_IDS = [
  'time_of_day',
  'motion_detected',
  'sound_detected',
  'tamper_detected',
  'illuminance',
  'charging_changed',
  'battery_level',
  'streaming_changed',
  'viewers_changed',
  'app_started',
]

/** The condition catalog ids GET /api/automation publishes (AutomationConditionCatalog). */
const AUTOMATION_CONDITION_IDS = [
  'time_window',
  'charging',
  'battery_level',
  'power_save',
  'wifi_connected',
  'streaming',
  'viewers',
  'illuminance',
  'torch',
  'recording',
  'thermal',
  'motion_detection',
]

/**
 * The closed icon-kind vocabulary (types.ts AutomationIconVocabulary — the
 * app's AutomationIconVocabulary). Every catalog entry's `icon` must be one
 * of these: both renderers (app drawables, web glyphs) translate kinds, so
 * an entry outside the set would badge as the generic fallback on a device.
 */
const AUTOMATION_ICON_VOCABULARY: readonly AutomationIconVocabulary[] = [
  'schedule', 'time_window', 'sensor', 'sound', 'radar',
  'power', 'battery_alert', 'battery', 'battery_saver', 'shield',
  'cast', 'eye', 'rocket', 'broadcast', 'stream', 'people', 'wifi',
  'exposure', 'tonality', 'zoom', 'speed', 'lens', 'camera',
  'torch', 'lightbulb', 'light_sensor', 'siren', 'nightlight', 'videocam', 'record', 'thermostat',
]

/** The documented picker group ids per catalog (WebApiDtos/catalog docs). */
const AUTOMATION_GROUP_IDS = {
  catalog: ['camera', 'light_sound', 'stream_capture', 'detection'],
  triggers: ['schedule', 'device_events', 'power', 'stream_app'],
  conditions: ['time', 'power', 'connectivity', 'device_state'],
}

/**
 * The automation rule's always-present wire keys. `lastFiredAt` is the one
 * wire-optional field (Moshi omits the null, and the fixture deliberately
 * models both shapes), so the rule assertion allows exactly that extra.
 */
const AUTOMATION_RULE_KEYS = [
  'id',
  'name',
  'enabled',
  'triggerType',
  'minuteOfDay',
  'daysMask',
  'triggerParams',
  'conditions',
  'conditionMode',
  'cooldownSeconds',
  'missedRunPolicy',
  'missedWindowMinutes',
  'actions',
]

const AUTOMATION_RULE_OPTIONAL_KEYS = ['lastFiredAt']

/**
 * The settings document's key sets, DERIVED from the fixture the Kotlin
 * fixture test pins (Object.keys, per the header note) — the streaming half
 * alone used to rot behind an `arrayContaining` assertion (14 keys missing
 * while the suite stayed green), so the hand lists are gone.
 */
const CAMERA_KEYS = keysOf(settingsFixture.camera)
const STREAMING_KEYS = keysOf(settingsFixture.streaming)

/** The exact /api/ui/layout wire keys, including every nullable/collection field. */
const WEB_UI_LAYOUT_KEYS = [
  'schemaVersion',
  'updatedAtMs',
  'activePresetId',
  'column',
  'sections',
  'presets',
]
const WEB_UI_COLUMN_KEYS = ['widthPx', 'widthPreset', 'collapsed']
const WEB_UI_SECTION_KEYS = [
  'id',
  'kind',
  'sectionId',
  'visible',
  'collapsed',
  'hiddenItems',
  'customTitle',
  'items',
]
const WEB_UI_PRESET_KEYS = ['id', 'name', 'column', 'sections']

/**
 * The inline auth wire shapes: the response types live as return
 * annotations in api/client.ts (getAuthStatus/login/getSessionStatus/
 * getAuthSessions), so the fixture cases below pin them through
 * `ReturnType` — a client.ts shape change that the auth-*.json fixtures
 * (byte-exact server captures, pinned by HttpAuthFilterTest) do not move
 * with fails typecheck here. The roster answer's `count` is served but
 * undeclared in client.ts's `{sessions}` return type; the entry key set
 * is exact either way.
 */
type AuthStatusResponse = Awaited<ReturnType<typeof getAuthStatus>>
type LoginResponse = Awaited<ReturnType<typeof login>>
type SessionStatusResponse = Awaited<ReturnType<typeof getSessionStatus>>
type AuthSessionsResponse = Awaited<ReturnType<typeof getAuthSessions>>

const AUTH_STATUS_KEYS = ['required']
const AUTH_SESSION_KEYS = ['authenticated', 'role']
const AUTH_LOGIN_KEYS = ['success', 'role']
const AUTH_SESSIONS_KEYS = ['count', 'sessions']
const AUTH_SESSION_ENTRY_KEYS = ['remoteIp', 'role', 'tokenPrefix']
/** `expiresAtMs` rides only a session that runs out (the device omits it for one that never does). */
const AUTH_SESSION_ENTRY_OPTIONAL_KEYS = ['expiresAtMs']

/**
 * The inline push wire shapes: the response types live as return annotations
 * in api/client.ts (getVapidPublicKey/listPushSubscriptions/subscribePush/
 * deletePushSubscription/listUnifiedPushTargets/removeUnifiedPushTarget), so
 * the fixture cases below pin them through `ReturnType` exactly like the
 * auth batch above — a client.ts shape change that the push fixtures (pinned
 * to the Kotlin DTOs by DtoContractFixtureTest) do not move with fails
 * typecheck here. The browser subscribe/unsubscribe answers are the bare
 * `{success}` shape on the wire (the server's SuccessResponse error is null
 * there and Moshi omits it), and the subscribe request is the flat
 * endpoint/p256dh/auth body the dashboard sends. The UnifiedPush register
 * answer is receiver-facing only (no dashboard client function), so it has
 * no web-side pin.
 */
type VapidPublicKeyResponse = Awaited<ReturnType<typeof getVapidPublicKey>>
type PushSubscriptionsListResponse = Awaited<ReturnType<typeof listPushSubscriptions>>
type PushSubscribeResponse = Awaited<ReturnType<typeof subscribePush>>
type PushDeleteResponse = Awaited<ReturnType<typeof deletePushSubscription>>
type UnifiedPushTargetsListResponse = Awaited<ReturnType<typeof listUnifiedPushTargets>>
type UnifiedPushRemoveResponse = Awaited<ReturnType<typeof removeUnifiedPushTarget>>
type PushSubscribeRequestBody = Parameters<typeof subscribePush>[0]

const VAPID_PUBLIC_KEY_KEYS = ['publicKey']
const PUSH_SUBSCRIPTIONS_KEYS = ['count', 'subscriptions']
const PUSH_SUBSCRIPTION_KEYS = ['createdAtMs', 'endpoint']
const PUSH_SUCCESS_KEYS = ['success']
const PUSH_SUBSCRIBE_REQUEST_KEYS = ['auth', 'endpoint', 'p256dh']
const UNIFIEDPUSH_TARGETS_KEYS = ['count', 'maxTargets', 'targets', 'vapidPublicKey']
const UNIFIEDPUSH_TARGET_KEYS = ['createdAtMs', 'endpoint', 'instance']
const UNIFIEDPUSH_TARGET_OPTIONAL_KEYS = ['distributor', 'label']
const UNIFIEDPUSH_REMOVE_KEYS = ['removed', 'success']

/**
 * The command-envelope wire shapes: the generic `{success, error?}` answer
 * the write routes ride lives as return annotations in api/client.ts
 * (deleteMedia et al.), and the batch-delete answer as deleteMediaBatch's
 * `{success, error?, deleted?}` — pinned through `ReturnType` exactly like
 * the auth/push batches above, against the command-response.json /
 * batch-delete-response.json fixtures (pinned to the server's
 * SuccessResponse/BatchDeleteResponse DTOs by DtoContractFixtureTest).
 * `deleted` is optional in the client type because a bare success answer
 * may omit it; the fixture carries it (the server always sends it).
 */
type CommandResponse = Awaited<ReturnType<typeof deleteMedia>>
type BatchDeleteResponse = Awaited<ReturnType<typeof deleteMediaBatch>>

const COMMAND_RESPONSE_KEYS = ['error', 'success']
const BATCH_DELETE_RESPONSE_KEYS = ['deleted', 'success']

/**
 * The remaining command envelopes: SystemRestartResponse /
 * CameraResetResponse / RecordingStartResponse mirror as named types in
 * types.ts; StreamActionResponse / CaptureResponse live only as inline
 * return annotations in api/client.ts (startWebStream / capturePhoto),
 * pinned through `ReturnType` like the batches above. Each fixture is a
 * maximal WIRE-POSSIBLE variant (Moshi omits the nulls on the bare
 * answers), pinned to the Kotlin DTOs by DtoContractFixtureTest:
 * CameraResetResponse's and RecordingStartResponse's failure variants
 * carry every key the device ever sends, so they stay exact; the other
 * three have no variant carrying every field (a success never carries
 * `error`; the device's deep-restart refusal carries neither `mode` nor
 * the dashboard-synthesized `step`), so their compile-time form is the
 * subset form below and the omitted branches are pinned by the bare-
 * variant runtime assertions in the envelope test.
 */
type StreamActionResponse = Awaited<ReturnType<typeof startWebStream>>
type CaptureResponse = Awaited<ReturnType<typeof capturePhoto>>

const SYSTEM_RESTART_RESPONSE_KEYS = ['hint', 'reason', 'success']
const CAMERA_RESET_RESPONSE_KEYS = ['hint', 'reason', 'success', 'verdict']
const RECORDING_START_RESPONSE_KEYS = ['hint', 'reason', 'success']
const STREAM_ACTION_RESPONSE_KEYS = ['isActive', 'success', 'url']
const CAPTURE_RESPONSE_KEYS = ['fileName', 'success']

/**
 * Compile-time key-set assertions for the `fixture as Type` casts (see the
 * header note): `AssertTrue<false>` fails typecheck, so a type that gains a
 * key the fixture lacks — or loses one the fixture carries — turns
 * `npm run typecheck` red instead of passing silently behind the cast.
 * `RequiredKeys` is the set of T's non-optional keys.
 */
type RequiredKeys<T> = { [K in keyof T]-?: {} extends Pick<T, K> ? never : K }[keyof T]
type AssertTrue<T extends true> = T
/** Exact key-set equality, both directions (the fixture is the maximal variant). */
type KeysExactlyEqual<T, F> = [keyof T] extends [keyof F]
  ? ([keyof F] extends [keyof T] ? true : false)
  : false
/**
 * Subset form for fixtures that legitimately omit wire-optional fields:
 * every fixture key must be declared on T, and every required key of T must
 * be present in the fixture. Catches a gained required key and a lost
 * fixture-carried key; optional-key drift stays the runtime assertions' job.
 */
type FixtureKeysCovered<T, F> = [keyof F] extends [keyof T]
  ? ([RequiredKeys<T>] extends [keyof F] ? true : false)
  : false

type AllSettingsFixtureKeys = AssertTrue<KeysExactlyEqual<AllSettings, typeof settingsFixture>>
type CameraSettingsFixtureKeys = AssertTrue<KeysExactlyEqual<CameraSettings, typeof settingsFixture.camera>>
type StreamingSettingsFixtureKeys = AssertTrue<KeysExactlyEqual<StreamingSettings, typeof settingsFixture.streaming>>
type SettingsExportFixtureKeys = AssertTrue<KeysExactlyEqual<SettingsExport, typeof settingsExportFixture>>
type WebUiLayoutFixtureKeys = AssertTrue<KeysExactlyEqual<WebUiLayoutDto, typeof uiLayoutFixture>>
type DeviceStatusFixtureKeys = AssertTrue<KeysExactlyEqual<DeviceStatus, typeof statusFixture>>
type GalleryFixtureKeys = AssertTrue<KeysExactlyEqual<GalleryResponse, typeof galleryFixture>>
type RecordingStatusFixtureKeys = AssertTrue<KeysExactlyEqual<RecordingStatus, typeof recordingStatusFixture>>
type RecordingSessionsFixtureKeys = AssertTrue<KeysExactlyEqual<RecordingSessionsResponse, typeof recordingSessionsFixture>>
type LensesFixtureKeys = AssertTrue<KeysExactlyEqual<LensesResponse, typeof lensesFixture>>
type StreamClientsFixtureKeys = AssertTrue<KeysExactlyEqual<StreamClients, typeof streamClientsFixture>>
type MotionLiveFixtureKeys = AssertTrue<KeysExactlyEqual<MotionLive, typeof motionLiveFixture>>
type IntervalCaptureStatusFixtureKeys = AssertTrue<KeysExactlyEqual<IntervalCaptureStatus, typeof intervalCaptureStatusFixture>>
type DetectionEventsFixtureKeys = AssertTrue<KeysExactlyEqual<DetectionEventsResponse, typeof detectionEventsFixture>>
type DetectionTestFixtureKeys = AssertTrue<KeysExactlyEqual<DetectionTestResponse, typeof detectionTestFixture>>
type CommandResponseFixtureKeys = AssertTrue<KeysExactlyEqual<CommandResponse, typeof commandResponseFixture>>
// CameraReset/RecordingStart stay exact: their failure fixtures are
// wire-possible maximal variants (every key carried). The restart/
// stream-action/capture fixtures are subset forms further below.
type CameraResetResponseFixtureKeys = AssertTrue<KeysExactlyEqual<CameraResetResponse, typeof cameraResetResponseFixture>>
type RecordingStartResponseFixtureKeys = AssertTrue<KeysExactlyEqual<RecordingStartResponse, typeof recordingStartResponseFixture>>
type AuditLogFixtureKeys = AssertTrue<KeysExactlyEqual<AuditLogResponse, typeof auditLogFixture>>
type AuthConfigFixtureKeys = AssertTrue<KeysExactlyEqual<AuthConfig, typeof authConfigFixture>>
type AuthStatusFixtureKeys = AssertTrue<KeysExactlyEqual<AuthStatusResponse, typeof authStatusFixture>>
type SessionStatusFixtureKeys = AssertTrue<KeysExactlyEqual<SessionStatusResponse, typeof authSessionFixture>>
type VapidPublicKeyFixtureKeys = AssertTrue<KeysExactlyEqual<VapidPublicKeyResponse, typeof vapidPublicFixture>>
type PushSubscriptionsFixtureKeys = AssertTrue<KeysExactlyEqual<PushSubscriptionsListResponse, typeof pushSubscriptionsFixture>>
type UnifiedPushTargetsFixtureKeys = AssertTrue<KeysExactlyEqual<UnifiedPushTargetsListResponse, typeof unifiedPushTargetsFixture>>
type UnifiedPushRemoveFixtureKeys = AssertTrue<KeysExactlyEqual<UnifiedPushRemoveResponse, typeof unifiedPushRemoveFixture>>
type SystemInfoFixtureKeys = AssertTrue<KeysExactlyEqual<SystemInfo, typeof systemFixture>>
type DetectionStatsFixtureKeys = AssertTrue<KeysExactlyEqual<DetectionStats, typeof detectionStatsFixture>>
type SuppressedEpisodesFixtureKeys = AssertTrue<KeysExactlyEqual<SuppressedEpisodesResponse, typeof suppressedEpisodesFixture>>
type SuppressedSnapshotFixtureKeys = AssertTrue<KeysExactlyEqual<SuppressedSnapshotResponse, typeof suppressedSnapshotFixture>>
// Subset form: the fixture models one wire variant and omits wire-optional
// fields the type declares (motion-capture file fields, batch `error`,
// login `required`, automation `testArmedRuleId`, the deep-restart
// refusal's `mode`/`step`, stream-action/capture `error`). The automation-test
// fixture is the armed-success variant (`success` + `armedRuleId` only):
// `error` is wire-optional (Moshi omits the null on success), the failure
// variant swaps `armedRuleId` for `error`, and a restore answers bare
// `{success:true}` — so no wire variant carries every served field and
// the exact form would be false.
type MotionCaptureFixtureKeys = AssertTrue<FixtureKeysCovered<MotionCaptureResponse, typeof motionCaptureFixture>>
type BatchDeleteFixtureKeys = AssertTrue<FixtureKeysCovered<BatchDeleteResponse, typeof batchDeleteResponseFixture>>
type LoginFixtureKeys = AssertTrue<FixtureKeysCovered<LoginResponse, typeof authLoginFixture>>
type AutomationFixtureKeys = AssertTrue<FixtureKeysCovered<AutomationStateDto, typeof automationFixture>>
type AutomationTestFixtureKeys = AssertTrue<FixtureKeysCovered<AutomationTestResponseDto, typeof automationTestFixture>>
type SystemRestartResponseFixtureKeys = AssertTrue<FixtureKeysCovered<SystemRestartResponse, typeof systemRestartResponseFixture>>
type StreamActionResponseFixtureKeys = AssertTrue<FixtureKeysCovered<StreamActionResponse, typeof streamActionResponseFixture>>
type CaptureResponseFixtureKeys = AssertTrue<FixtureKeysCovered<CaptureResponse, typeof captureResponseFixture>>
// Nested element types whose fixture element is the maximal wire variant:
// every gallery item, recording session, audit entry and the (single,
// fully-diagnostiked) detection event carry every key, and the lens
// `[number]` element type unifies the fixture's lenses (the ZOOM lens's
// wire-optional `zoomRatio` rides alongside the common keys).
type GalleryItemFixtureKeys = AssertTrue<KeysExactlyEqual<GalleryItem, typeof galleryFixture.items[number]>>
type RecordingSessionFixtureKeys = AssertTrue<KeysExactlyEqual<RecordingSession, typeof recordingSessionsFixture.sessions[number]>>
type LensInfoFixtureKeys = AssertTrue<KeysExactlyEqual<LensInfo, typeof lensesFixture.lenses[number]>>
type DetectionEventFixtureKeys = AssertTrue<KeysExactlyEqual<DetectionEvent, typeof detectionEventsFixture.events[number]>>
type AuditEntryFixtureKeys = AssertTrue<KeysExactlyEqual<AuditEntry, typeof auditLogFixture.entries[number]>>
// Nested status sections (DeviceStatus inline blocks, via indexed access):
// battery/adaptiveBitrate/connectionQuality/watchdog/encodedStream/
// whepStream fixtures are maximal — every declared key present (whepStream
// carries its optional codec/width/height; the client-detail element
// likewise) — so exact. The streaming block is subset below.
type DeviceStatusBatteryFixtureKeys = AssertTrue<KeysExactlyEqual<DeviceStatus['battery'], typeof statusFixture.battery>>
type DeviceStatusAdaptiveBitrateFixtureKeys = AssertTrue<KeysExactlyEqual<NonNullable<DeviceStatus['adaptiveBitrate']>, typeof statusFixture.adaptiveBitrate>>
type DeviceStatusConnectionQualityFixtureKeys = AssertTrue<KeysExactlyEqual<NonNullable<DeviceStatus['connectionQuality']>, typeof statusFixture.connectionQuality>>
type ClientConnectionDetailFixtureKeys = AssertTrue<KeysExactlyEqual<ClientConnectionDetail, typeof statusFixture.connectionQuality.clientDetails[keyof typeof statusFixture.connectionQuality.clientDetails]>>
type DeviceStatusWatchdogFixtureKeys = AssertTrue<KeysExactlyEqual<NonNullable<DeviceStatus['watchdog']>, typeof statusFixture.watchdog>>
type DeviceStatusEncodedStreamFixtureKeys = AssertTrue<KeysExactlyEqual<NonNullable<DeviceStatus['encodedStream']>, typeof statusFixture.encodedStream>>
type DeviceStatusWhepStreamFixtureKeys = AssertTrue<KeysExactlyEqual<NonNullable<DeviceStatus['whepStream']>, typeof statusFixture.whepStream>>
// Nested system sections (SystemInfo inline blocks): the fixture is
// maximal for each — battery carries every wire-optional telemetry field,
// crashRelaunch and heartbeat (incl. its optional tier) are whole — exact.
type SystemBatteryFixtureKeys = AssertTrue<KeysExactlyEqual<SystemInfo['battery'], typeof systemFixture.battery>>
type SystemStorageFixtureKeys = AssertTrue<KeysExactlyEqual<SystemInfo['storage'], typeof systemFixture.storage>>
type SystemCrashRelaunchFixtureKeys = AssertTrue<KeysExactlyEqual<NonNullable<SystemInfo['crashRelaunch']>, typeof systemFixture.crashRelaunch>>
type SystemHeartbeatFixtureKeys = AssertTrue<KeysExactlyEqual<NonNullable<SystemInfo['heartbeat']>, typeof systemFixture.heartbeat>>
// Automation nested shapes: catalog entries (action/trigger/condition),
// the limits block and the rule action/condition elements are maximal —
// exact. The rule and the catalog param are subset below.
type AutomationCatalogActionFixtureKeys = AssertTrue<KeysExactlyEqual<AutomationCatalogActionDto, typeof automationFixture.catalog[number]>>
type AutomationCatalogTriggerFixtureKeys = AssertTrue<KeysExactlyEqual<AutomationCatalogTriggerDto, typeof automationFixture.triggers[number]>>
type AutomationCatalogConditionFixtureKeys = AssertTrue<KeysExactlyEqual<AutomationCatalogConditionDto, typeof automationFixture.conditions[number]>>
type AutomationLimitsFixtureKeys = AssertTrue<KeysExactlyEqual<AutomationLimitsDto, typeof automationFixture.limits>>
type AutomationActionFixtureKeys = AssertTrue<KeysExactlyEqual<AutomationActionDto, typeof automationFixture.rules[number]['actions'][number]>>
type AutomationConditionFixtureKeys = AssertTrue<KeysExactlyEqual<AutomationConditionDto, typeof automationFixture.rules[number]['conditions'][number]>>
// UI-layout nested shapes: column, section placements and presets are
// maximal (presets carry their own column/sections, asserted too) — exact.
type WebUiColumnFixtureKeys = AssertTrue<KeysExactlyEqual<WebUiColumnDto, typeof uiLayoutFixture.column>>
type WebUiSectionFixtureKeys = AssertTrue<KeysExactlyEqual<WebUiSectionPlacementDto, typeof uiLayoutFixture.sections[number]>>
type WebUiPresetFixtureKeys = AssertTrue<KeysExactlyEqual<WebUiLayoutPresetDto, typeof uiLayoutFixture.presets[number]>>
type WebUiPresetColumnFixtureKeys = AssertTrue<KeysExactlyEqual<WebUiColumnDto, typeof uiLayoutFixture.presets[number]['column']>>
type WebUiPresetSectionFixtureKeys = AssertTrue<KeysExactlyEqual<WebUiSectionPlacementDto, typeof uiLayoutFixture.presets[number]['sections'][number]>>
// Detection-stats nested shapes: the motion block and every perDay /
// topZones / topLabels row are maximal — exact.
type DetectionStatsMotionFixtureKeys = AssertTrue<KeysExactlyEqual<MotionCounters, typeof detectionStatsFixture.motion>>
type DetectionStatsPerDayFixtureKeys = AssertTrue<KeysExactlyEqual<DailyCount, typeof detectionStatsFixture.perDay[number]>>
type DetectionStatsTopZonesFixtureKeys = AssertTrue<KeysExactlyEqual<LabeledCount, typeof detectionStatsFixture.topZones[number]>>
type DetectionStatsTopLabelsFixtureKeys = AssertTrue<KeysExactlyEqual<LabeledCount, typeof detectionStatsFixture.topLabels[number]>>
// Motion-live nested shapes: the (single, boxed) detection and its box
// are maximal — exact.
type MotionDetectionFixtureKeys = AssertTrue<KeysExactlyEqual<MotionDetection, typeof motionLiveFixture.detections[number]>>
type MotionBoxFixtureKeys = AssertTrue<KeysExactlyEqual<MotionBox, typeof motionLiveFixture.detections[number]['box']>>
// Suppressed entry: the `[number]` element type unifies the entries (the
// first entry carries the wire-optional changedCells/threshold alongside
// the common keys, the lens precedent above) — exact.
type SuppressedEpisodeFixtureKeys = AssertTrue<KeysExactlyEqual<SuppressedEpisode, typeof suppressedEpisodesFixture.entries[number]>>
// Stream-clients rtspClients element, recording lastFailure (detail
// present), the settings-export inner settings document (camera/streaming
// included), and the detection-event clips[] element are maximal — exact.
type RtspClientFixtureKeys = AssertTrue<KeysExactlyEqual<RtspClient, typeof streamClientsFixture.rtspClients[number]>>
type RecordingFailureFixtureKeys = AssertTrue<KeysExactlyEqual<RecordingFailure, typeof recordingStatusFixture.lastFailure>>
type SettingsExportSettingsFixtureKeys = AssertTrue<KeysExactlyEqual<NonNullable<SettingsExport['settings']>, typeof settingsExportFixture.settings>>
type SettingsExportCameraFixtureKeys = AssertTrue<KeysExactlyEqual<NonNullable<SettingsExport['settings']>['camera'], typeof settingsExportFixture.settings.camera>>
type SettingsExportStreamingFixtureKeys = AssertTrue<KeysExactlyEqual<NonNullable<SettingsExport['settings']>['streaming'], typeof settingsExportFixture.settings.streaming>>
type DetectionEventClipFixtureKeys = AssertTrue<KeysExactlyEqual<DetectionEventClip, typeof detectionEventsFixture.events[number]['clips'][number]>>
// Settings zone elements: the fixture carries one maximal zone per list
// (every field populated, one polygon ring with points), so the zone,
// polygon and point types are exact against the fixture elements — the
// masking zone's polygon/point stand for both lists' shared shapes.
type MaskingZoneFixtureKeys = AssertTrue<KeysExactlyEqual<MaskingZone, typeof settingsFixture.streaming.maskingZones[number]>>
type MotionZoneFixtureKeys = AssertTrue<KeysExactlyEqual<MotionZone, typeof settingsFixture.streaming.motionZones[number]>>
type ZonePolygonFixtureKeys = AssertTrue<KeysExactlyEqual<ZonePolygon, typeof settingsFixture.streaming.maskingZones[number]['polygons'][number]>>
type ZonePointFixtureKeys = AssertTrue<KeysExactlyEqual<ZonePoint, typeof settingsFixture.streaming.maskingZones[number]['polygons'][number]['points'][number]>>
// Status ControlRange blocks: every range the fixture carries is the whole
// {min, max} shape — exact against ControlRange for all three ranges.
type ZoomRangeFixtureKeys = AssertTrue<KeysExactlyEqual<ControlRange, typeof statusFixture.zoomRange>>
type IsoRangeFixtureKeys = AssertTrue<KeysExactlyEqual<ControlRange, typeof statusFixture.isoRange>>
type ExposureCompensationRangeFixtureKeys = AssertTrue<KeysExactlyEqual<ControlRange, typeof statusFixture.exposureCompensationRange>>
// Nested subset forms, where no fixture element is maximal: the status
// streaming block omits the wire-optional rtmp/whip/srt `error`s on the
// connected fixture; the automation `[number]` rule element legitimately
// omits `lastFiredAt` (the never-fired rule — the fixture models both
// shapes, pinned at runtime below); and no catalog param carries every
// key (min/max ride only the numerics, `values` only STRING params —
// the per-kind optionality stays the runtime assertions' job; triggers/
// conditions params share this one AutomationCatalogParamDto).
type DeviceStatusStreamingFixtureKeys = AssertTrue<FixtureKeysCovered<DeviceStatus['streaming'], typeof statusFixture.streaming>>
type AutomationRuleFixtureKeys = AssertTrue<FixtureKeysCovered<AutomationRuleDto, typeof automationFixture.rules[number]>>
type AutomationCatalogParamFixtureKeys = AssertTrue<FixtureKeysCovered<AutomationCatalogParamDto, typeof automationFixture.catalog[number]['params'][number]>>
// Subset form with the one documented exception: the roster answer serves
// `count` beside the client type's declared `{sessions}` (see the auth
// batch note above), so `count` is excluded from the fixture side.
type AuthSessionsFixtureKeys = AssertTrue<
  FixtureKeysCovered<AuthSessionsResponse, Omit<typeof authSessionsFixture, 'count'>>
>
// Roster entry elements (the inline client.ts types): every fixture entry is
// maximal for its keys — both push subscriptions carry exactly
// endpoint/createdAtMs, and the unifiedpush `[number]` element unifies the
// labelled + bare target variants (label/distributor ride the first target
// only — the LensInfo precedent above), so both are exact. The auth sessions
// are the subset form: the fixture models both wire shapes of `expiresAtMs`
// (issue #41 — a session whose account does not expire carries none, Moshi
// omits the null), the same shape the automation rule's `lastFiredAt` takes.
type AuthSessionInfoFixtureKeys = AssertTrue<FixtureKeysCovered<AuthSessionInfo, typeof authSessionsFixture.sessions[number]>>
type PushSubscriptionInfoFixtureKeys = AssertTrue<KeysExactlyEqual<PushSubscriptionInfo, typeof pushSubscriptionsFixture.subscriptions[number]>>
type UnifiedPushTargetInfoFixtureKeys = AssertTrue<KeysExactlyEqual<UnifiedPushTargetInfo, typeof unifiedPushTargetsFixture.targets[number]>>
// The typed REQUEST bodies (no served fixture exists for a request shape):
// dual-literal pins of the WEB types' declared keys — a drift guard for the
// web type itself, mirroring the server DTO fields the dashboard sends.
// The domain RecordingConfig (capture/model/CaptureHistory.kt) carries 8
// fields; the web type is the deliberate 5-field subset the
// recording-start route consumes (the server-only trigger/preRollSeconds/
// usePreRollMuxer are provenance/buffer internals the dashboard never
// sends — the same subset the companion's RecordingStartRequest mirrors).
// IntervalCaptureConfig matches its server DTO key-for-key, and
// AutomationTestArmRequestDto's ruleId is nullable server-side (absent =
// arm nothing usable) while the dashboard always sends it.
type ExpectedRecordingConfig = {
  durationSeconds: number
  repeatIntervalSeconds: number
  quality: RecordingQuality
  includeAudio: boolean
  startTimeMs?: number | null
}
type ExpectedIntervalCaptureConfig = {
  intervalSeconds: number
  totalCaptures: number
  flashMode: FlashMode
}
type ExpectedAutomationTestArmRequestDto = {
  ruleId: string
}
type RecordingConfigBodyKeys = AssertTrue<KeysExactlyEqual<RecordingConfig, ExpectedRecordingConfig>>
type IntervalCaptureConfigBodyKeys = AssertTrue<KeysExactlyEqual<IntervalCaptureConfig, ExpectedIntervalCaptureConfig>>
type AutomationTestArmRequestBodyKeys = AssertTrue<KeysExactlyEqual<AutomationTestArmRequestDto, ExpectedAutomationTestArmRequestDto>>

/** The exact /api/stream/clients wire keys (types.ts StreamClients/RtspClient). */
const STREAM_CLIENTS_KEYS = [
  'httpClients',
  'httpClientAddresses',
  'httpCount',
  'rtspCount',
  'maxHttp',
  'rtspClients',
  'whepCount',
  'h264Count',
  'hlsCount',
  'rtmpCount',
  'whipCount',
  'srtCount',
]
const RTSP_CLIENT_KEYS = [
  'id',
  'remoteAddress',
  'connectedAtMs',
  'transport',
  'media',
  'playing',
  'framesSent',
]
const DEFAULT_WEB_UI_SECTION_IDS = ['channels', 'storage', 'clients', 'masking-quick', 'system-info']

describe('DTO contract fixtures', () => {
  it('settings fixture assigns to AllSettings', () => {
    const settings: AllSettings = settingsFixture as AllSettings
    expectKeys(settings as unknown as Record<string, unknown>, ['camera', 'streaming'])
    expectKeys(settings.camera as unknown as Record<string, unknown>, CAMERA_KEYS)
    expectKeys(settings.streaming as unknown as Record<string, unknown>, STREAMING_KEYS)
    expect(Array.isArray(settings.streaming.maskingZones)).toBe(true)
    // The zone elements are fixture-pinned shapes, not just arrays: every
    // zone/polygon/point carries exactly the fixture element's keys.
    for (const zone of settings.streaming.maskingZones) {
      const maskingZone: MaskingZone = zone
      expectKeys(maskingZone as unknown as Record<string, unknown>, keysOf(settingsFixture.streaming.maskingZones[0]))
      for (const polygon of maskingZone.polygons ?? []) {
        const zonePolygon: ZonePolygon = polygon
        expectKeys(zonePolygon as unknown as Record<string, unknown>, keysOf(settingsFixture.streaming.maskingZones[0].polygons[0]))
        for (const point of zonePolygon.points) {
          const zonePoint: ZonePoint = point
          expectKeys(zonePoint as unknown as Record<string, unknown>, keysOf(settingsFixture.streaming.maskingZones[0].polygons[0].points[0]))
        }
      }
    }
    expect(settings.streaming.showIlluminance).toBe(false)
    expect(API_DEFAULTS.showIlluminance).toBe(false)
  })

  it('UI layout fixture assigns to WebUiLayoutDto', () => {
    const layout: WebUiLayoutDto = uiLayoutFixture as WebUiLayoutDto
    expectKeys(layout as unknown as Record<string, unknown>, WEB_UI_LAYOUT_KEYS)
    expectKeys(layout.column as unknown as Record<string, unknown>, WEB_UI_COLUMN_KEYS)
    expect(layout.sections).toHaveLength(5)
    for (const section of layout.sections) {
      expectKeys(section as unknown as Record<string, unknown>, WEB_UI_SECTION_KEYS)
    }
    expect(layout.presets).toHaveLength(1)
    for (const preset of layout.presets) {
      expectKeys(preset as unknown as Record<string, unknown>, WEB_UI_PRESET_KEYS)
      expectKeys(preset.column as unknown as Record<string, unknown>, WEB_UI_COLUMN_KEYS)
      for (const section of preset.sections) {
        expectKeys(section as unknown as Record<string, unknown>, WEB_UI_SECTION_KEYS)
      }
    }
    expect(layout.schemaVersion).toBe(1)
    expect(layout.updatedAtMs).toBeGreaterThan(0)
    expect(layout.activePresetId).toBe('default')
    expect(layout.column).toEqual({ widthPx: 320, widthPreset: 'default', collapsed: false })
    expect(layout.sections.map((section) => section.sectionId)).toEqual(DEFAULT_WEB_UI_SECTION_IDS)
    expect(['compact', 'default', 'wide', 'custom']).toContain(layout.column.widthPreset)
    for (const section of [...layout.sections, ...layout.presets.flatMap((preset) => preset.sections)]) {
      expect(['builtin', 'custom']).toContain(section.kind)
      expect(Array.isArray(section.hiddenItems)).toBe(true)
      expect(Array.isArray(section.items)).toBe(true)
      expect(section.customTitle === null || typeof section.customTitle === 'string').toBe(true)
    }
    const [preset] = layout.presets
    expect(preset.id).toBe('preset_night_watch')
    expect(preset.name).toBe('Night Watch')
    expect(preset.column).toEqual({ widthPx: 380, widthPreset: 'custom', collapsed: false })
    expect(preset.sections.find((section) => section.sectionId === 'channels')?.hiddenItems).toEqual(['channels.status'])
    const custom = preset.sections.find((section) => section.kind === 'custom')
    expect(custom).toMatchObject({
      id: 'custom_night_controls',
      sectionId: 'custom-custom_night_controls',
      visible: true,
      collapsed: false,
      customTitle: 'Night Controls',
      items: ['exposure.iso', 'exposure.time', 'streaming.audioEnabled'],
    })
  })

  it('status fixture assigns to DeviceStatus', () => {
    const status: DeviceStatus = statusFixture as DeviceStatus
    // Exact key-set equality against the fixture itself — the hand list used
    // to omit five keys (sirenActive, the three status blocks, the encoded
    // bitrate) behind the subset assertion.
    expectKeys(status as unknown as Record<string, unknown>, keysOf(statusFixture))
    expectKeys(status.streaming as unknown as Record<string, unknown>, keysOf(statusFixture.streaming))
    expectKeys(status.battery as unknown as Record<string, unknown>, keysOf(statusFixture.battery))
    expectKeys(status.adaptiveBitrate as unknown as Record<string, unknown>, keysOf(statusFixture.adaptiveBitrate))
    expectKeys(
      status.connectionQuality as unknown as Record<string, unknown>,
      keysOf(statusFixture.connectionQuality),
    )
    const [clientDetail] = Object.values(status.connectionQuality!.clientDetails)
    expectKeys(
      clientDetail as unknown as Record<string, unknown>,
      keysOf(Object.values(statusFixture.connectionQuality.clientDetails)[0]),
    )
    expectKeys(status.watchdog as unknown as Record<string, unknown>, keysOf(statusFixture.watchdog))
    expectKeys(status.encodedStream as unknown as Record<string, unknown>, keysOf(statusFixture.encodedStream))
    expectKeys(status.whepStream as unknown as Record<string, unknown>, keysOf(statusFixture.whepStream))
    // The three control ranges carry exactly the fixture's {min, max} keys.
    for (const range of [status.zoomRange, status.isoRange, status.exposureCompensationRange]) {
      const controlRange: ControlRange = range!
      expectKeys(controlRange as unknown as Record<string, unknown>, keysOf(statusFixture.zoomRange))
    }
    expect(status.streaming.srtRttMs).toBe(42)
    expect(status.streaming.srtStatus).toBe('connected')
    expect(status.illuminanceLux).toBe(320)
    expect(status.lightSensorAvailable).toBe(true)
    expect(status.rawCaptureSupported).toBe(true)
    // The pre-answer defaults hold the unknown verdict, not an absence claim.
    expect(API_DEFAULTS.illuminanceLux).toBeNull()
    expect(API_DEFAULTS.lightSensorAvailable).toBeNull()
    expect(API_DEFAULTS.rawCaptureSupported).toBeNull()
  })

  it('gallery fixture assigns to GalleryResponse', () => {
    const gallery: GalleryResponse = galleryFixture as GalleryResponse
    expectKeys(gallery as unknown as Record<string, unknown>, keysOf(galleryFixture))
    expect(gallery.items.length).toBeGreaterThan(0)
    const itemKeys = keysOf(galleryFixture.items[0])
    for (const item of gallery.items) {
      expectKeys(item as unknown as Record<string, unknown>, itemKeys)
    }
  })

  it('recording status fixture assigns to RecordingStatus', () => {
    const recording: RecordingStatus = recordingStatusFixture as RecordingStatus
    expectKeys(recording as unknown as Record<string, unknown>, keysOf(recordingStatusFixture))
    if (recording.lastFailure) {
      expectKeys(
        recording.lastFailure as unknown as Record<string, unknown>,
        keysOf(recordingStatusFixture.lastFailure),
      )
    }
  })

  it('recording sessions fixture assigns to RecordingSessionsResponse', () => {
    const sessions: RecordingSessionsResponse = recordingSessionsFixture as RecordingSessionsResponse
    expectKeys(sessions as unknown as Record<string, unknown>, keysOf(recordingSessionsFixture))
    expect(sessions.sessions.length).toBeGreaterThan(0)
    const sessionKeys = keysOf(recordingSessionsFixture.sessions[0])
    for (const session of sessions.sessions) {
      expectKeys(session as unknown as Record<string, unknown>, sessionKeys)
      expect(session.endMs).toBeGreaterThan(session.startMs)
    }
  })

  it('lenses fixture assigns to LensesResponse', () => {
    const lenses: LensesResponse = lensesFixture as LensesResponse
    expectKeys(lenses as unknown as Record<string, unknown>, keysOf(lensesFixture))
    expect(lenses.lenses.length).toBeGreaterThan(0)
    const kinds = ['FRONT', 'BACK', 'ULTRAWIDE', 'WIDE', 'ZOOM', 'FOCAL_MM', 'CAMERA_ID']
    for (const lens of lenses.lenses) {
      // zoomRatio is the one wire-optional lens field (only ZOOM lenses
      // carry a magnification; Moshi omits the null on the others).
      expectKeys(lens as unknown as Record<string, unknown>, keysOf(lensesFixture.lenses[0]), ['zoomRatio'])
      expect(kinds).toContain(lens.kind)
      if (lens.kind === 'ZOOM') {
        expect(lens.zoomRatio).toBeGreaterThan(0)
      }
    }
  })

  it('stream clients fixture assigns to StreamClients', () => {
    const clients: StreamClients = streamClientsFixture as StreamClients
    expectKeys(clients as unknown as Record<string, unknown>, STREAM_CLIENTS_KEYS)
    expect(clients.rtspClients!.length).toBeGreaterThan(0)
    for (const client of clients.rtspClients ?? []) {
      const rtspClient: RtspClient = client
      expectKeys(rtspClient as unknown as Record<string, unknown>, RTSP_CLIENT_KEYS)
      expect(Array.isArray(rtspClient.media)).toBe(true)
    }
    // Where each listed viewer connected from (issue #41): keyed by the ids
    // the roster lists, each a documentation address — no port, since the
    // device's HTTP server reports none (the RTSP roster's is `host:port`).
    const addresses = clients.httpClientAddresses ?? {}
    for (const [id, address] of Object.entries(addresses)) {
      expect(clients.httpClients).toContain(id)
      expect(address).toMatch(/^\d{1,3}(\.\d{1,3}){3}$/)
    }
  })

  it('interval capture status fixture assigns to IntervalCaptureStatus', () => {
    const interval: IntervalCaptureStatus = intervalCaptureStatusFixture as IntervalCaptureStatus
    expectKeys(interval as unknown as Record<string, unknown>, keysOf(intervalCaptureStatusFixture))
  })

  it('detection events fixture assigns to DetectionEventsResponse', () => {
    const events: DetectionEventsResponse = detectionEventsFixture as DetectionEventsResponse
    expectKeys(events as unknown as Record<string, unknown>, keysOf(detectionEventsFixture))
    expect(events.events.length).toBeGreaterThan(0)
    const eventKeys = keysOf(detectionEventsFixture.events[0])
    for (const event of events.events) {
      expectKeys(event as unknown as Record<string, unknown>, eventKeys)
      expect(Array.isArray(event.dispatchedActions)).toBe(true)
      expect(Array.isArray(event.zones)).toBe(true)
    }
  })

  it('a detection event without motion diagnostics assigns to DetectionEvent', () => {
    // The diagnostics are additive: an older device's event, with none of the
    // motion keys, is still a valid event.
    const bare = {
      id: '3f2b8c4e-1a5d-4e6f-9a7b-2c8d0e1f2a3b',
      type: 'motion',
      source: 'lenscast',
      timestampMs: 1788825600000,
      dispatchedActions: [],
      zones: [],
    }
    const event = bare as DetectionEventsResponse['events'][number]
    expectKeys(event as unknown as Record<string, unknown>, keysOf(bare))
    expect(event.gateOutcome).toBeUndefined()
  })

  it('the motion event diagnostics carry the wire vocabulary', () => {
    const event = detectionEventsFixture.events[0]
    expect(['passed', 'no_verdict', 'off']).toContain(event.gateOutcome)
    expect(['first_frame', 'second_frame', 'recheck']).toContain(event.gateReason)
    expect(event.peakChangedCells).toBeGreaterThanOrEqual(event.changedCells ?? 0)
    for (const score of Object.values(event.labelScores ?? {})) {
      expect(score).toBeGreaterThanOrEqual(0)
      expect(score).toBeLessThanOrEqual(1)
    }
  })

  it('settings export fixture assigns to SettingsExport', () => {
    const exportFile: SettingsExport = settingsExportFixture as SettingsExport
    expectKeys(exportFile as unknown as Record<string, unknown>, keysOf(settingsExportFixture))
    expect(exportFile.schemaVersion).toBe(1)
    expect(exportFile.app).toBe('lenscast')
    // The envelope's settings document is the same AllSettings shape the
    // settings fixture pins.
    const settings: AllSettings = exportFile.settings as AllSettings
    expectKeys(settings as unknown as Record<string, unknown>, keysOf(settingsExportFixture.settings))
    expect(settings.streaming.showIlluminance).toBe(false)
  })

  it('detection test fixture assigns to DetectionTestResponse', () => {
    const test: DetectionTestResponse = detectionTestFixture as DetectionTestResponse
    expectKeys(test as unknown as Record<string, unknown>, keysOf(detectionTestFixture))
    expect(Array.isArray(test.dispatchedActions)).toBe(true)
  })

  it('command response fixture assigns to the deleteMedia return type', () => {
    const command: CommandResponse = commandResponseFixture as CommandResponse
    expectKeys(command as unknown as Record<string, unknown>, COMMAND_RESPONSE_KEYS)
    expect(command.success).toBe(false)
    expect(typeof command.error).toBe('string')
    // The bare success variant is the same one-key shape (error omitted).
    const bare: CommandResponse = { success: true }
    expectKeys(bare as unknown as Record<string, unknown>, ['success'])
  })

  it('batch delete response fixture assigns to the deleteMediaBatch return type', () => {
    const batch: BatchDeleteResponse = batchDeleteResponseFixture as BatchDeleteResponse
    // `error` stays the one allowed extra: the client type carries it for
    // failure answers, the server's success fixture omits it.
    expectKeys(batch as unknown as Record<string, unknown>, BATCH_DELETE_RESPONSE_KEYS, ['error'])
    expect(Array.isArray(batch.deleted)).toBe(true)
  })

  it('command envelope fixtures assign to their client shapes', () => {
    const restart: SystemRestartResponse = systemRestartResponseFixture as SystemRestartResponse
    expectKeys(restart as unknown as Record<string, unknown>, SYSTEM_RESTART_RESPONSE_KEYS)
    expect(restart.success).toBe(false)
    expect(restart.reason).toBe('exact_alarm_not_granted')
    expect(typeof restart.hint).toBe('string')
    // The bare deep-restart success is the one-key shape (nulls omitted);
    // the soft acknowledgment adds `mode` — neither carries `step`, which
    // only the dashboard's locally synthesized failure names.
    const bareRestart: SystemRestartResponse = { success: true }
    expectKeys(bareRestart as unknown as Record<string, unknown>, ['success'])
    const softRestart: SystemRestartResponse = { success: true, mode: 'soft' }
    expectKeys(softRestart as unknown as Record<string, unknown>, ['mode', 'success'])

    const reset: CameraResetResponse = cameraResetResponseFixture as CameraResetResponse
    expectKeys(reset as unknown as Record<string, unknown>, CAMERA_RESET_RESPONSE_KEYS)
    expect(reset.verdict).toBe('REBOOT_REQUIRED')

    const recordingStart: RecordingStartResponse = recordingStartResponseFixture as RecordingStartResponse
    expectKeys(recordingStart as unknown as Record<string, unknown>, RECORDING_START_RESPONSE_KEYS)
    expect(recordingStart.success).toBe(false)

    const streamAction: StreamActionResponse = streamActionResponseFixture as StreamActionResponse
    expectKeys(streamAction as unknown as Record<string, unknown>, STREAM_ACTION_RESPONSE_KEYS)
    expect(streamAction.isActive).toBe(true)
    expect(typeof streamAction.url).toBe('string')
    // The failure variant swaps `url` for `error` (success never carries it).
    const failedStreamAction: StreamActionResponse = { success: false, isActive: false, error: 'stream disabled' }
    expectKeys(failedStreamAction as unknown as Record<string, unknown>, ['error', 'isActive', 'success'])

    const capture: CaptureResponse = captureResponseFixture as CaptureResponse
    expectKeys(capture as unknown as Record<string, unknown>, CAPTURE_RESPONSE_KEYS)
    expect(typeof capture.fileName).toBe('string')
    const failedCapture: CaptureResponse = { success: false, error: 'capture failed' }
    expectKeys(failedCapture as unknown as Record<string, unknown>, ['error', 'success'])
  })

  it('motion capture fixture assigns to MotionCaptureResponse', () => {
    const capture: MotionCaptureResponse = motionCaptureFixture as MotionCaptureResponse
    expectKeys(capture as unknown as Record<string, unknown>, keysOf(motionCaptureFixture))
    expect(capture.state).toBe('stopped')
    // A start, and a capture that landed nothing: the file's fields are
    // wire-optional (Moshi omits the null) — only the three always-carried
    // keys remain, whichever answer it is.
    const started: MotionCaptureResponse = { success: true, state: 'started', seconds: 5, rawPlanes: false }
    expectKeys(started as unknown as Record<string, unknown>, MOTION_CAPTURE_KEYS, MOTION_CAPTURE_OPTIONAL_KEYS)
    const failed: MotionCaptureResponse = { success: false, state: 'stopped', rawPlanes: true, error: 'no frames arrived' }
    expectKeys(failed as unknown as Record<string, unknown>, MOTION_CAPTURE_KEYS, MOTION_CAPTURE_OPTIONAL_KEYS)
    expect(['started', 'stopped']).toContain(capture.state)
  })

  it('auth config fixture assigns to AuthConfig', () => {
    const config: AuthConfig = authConfigFixture as AuthConfig
    expectKeys(config as unknown as Record<string, unknown>, keysOf(authConfigFixture))
    // Write-only secrets: the wire never carries a password.
    expect(config.password).toBe('')
    expect(config.viewerPassword).toBe('')
    const role: SessionRole = 'admin'
    expect(['admin', 'viewer']).toContain(role)
  })

  it('auth status fixture assigns to the getAuthStatus return type', () => {
    const status: AuthStatusResponse = authStatusFixture as AuthStatusResponse
    expectKeys(status as unknown as Record<string, unknown>, AUTH_STATUS_KEYS)
    expect(status.required).toBe(true)
    // The auth-off variant is the same one-key shape.
    const off: AuthStatusResponse = { required: false }
    expectKeys(off as unknown as Record<string, unknown>, AUTH_STATUS_KEYS)
  })

  it('auth session fixture assigns to the getSessionStatus return type', () => {
    const session: SessionStatusResponse = authSessionFixture as SessionStatusResponse
    expectKeys(session as unknown as Record<string, unknown>, AUTH_SESSION_KEYS)
    expect(session.authenticated).toBe(true)
    expect(['admin', 'viewer']).toContain(session.role)
    // The unauthenticated variant omits the role (pre-role tolerance).
    const anonymous: SessionStatusResponse = { authenticated: false }
    expectKeys(anonymous as unknown as Record<string, unknown>, ['authenticated'])
  })

  it('auth login fixture assigns to the login return type', () => {
    const result: LoginResponse = authLoginFixture as LoginResponse
    expectKeys(result as unknown as Record<string, unknown>, AUTH_LOGIN_KEYS)
    expect(result.success).toBe(true)
    expect(['admin', 'viewer']).toContain(result.role)
  })

  it('auth sessions fixture assigns to the getAuthSessions return type', () => {
    const roster: AuthSessionsResponse = authSessionsFixture as AuthSessionsResponse
    // The served document carries `count` beside the declared `sessions`.
    expectKeys(roster as unknown as Record<string, unknown>, AUTH_SESSIONS_KEYS)
    expect(authSessionsFixture.count).toBe(authSessionsFixture.sessions.length)
    expect(roster.sessions.length).toBeGreaterThan(0)
    for (const entry of roster.sessions) {
      const session: AuthSessionInfo = entry
      expectKeys(session as unknown as Record<string, unknown>, AUTH_SESSION_ENTRY_KEYS, AUTH_SESSION_ENTRY_OPTIONAL_KEYS)
      expect(['admin', 'viewer']).toContain(session.role)
      expect(typeof session.tokenPrefix).toBe('string')
      // Where the session signed in from (issue #41) — a documentation address.
      expect(session.remoteIp).toMatch(/^\d{1,3}(\.\d{1,3}){3}$/)
    }
    // One entry per role: the fixture demonstrates both wire spellings — and
    // both shapes of the expiry (issue #41). The admin session runs out; the
    // viewer's does not, its account being the fixture config's
    // `viewerSessionsExpire: false`, so the device sends no expiry at all.
    expect(roster.sessions.map((session) => session.role)).toEqual(['admin', 'viewer'])
    expect(roster.sessions[0].expiresAtMs).toBeGreaterThan(0)
    expect(roster.sessions[1]).not.toHaveProperty('expiresAtMs')
  })

  it('audit log fixture assigns to AuditLogResponse', () => {
    const audit: AuditLogResponse = auditLogFixture as AuditLogResponse
    expectKeys(audit as unknown as Record<string, unknown>, keysOf(auditLogFixture))
    expect(audit.entries.length).toBeGreaterThan(0)
    const entryKeys = keysOf(auditLogFixture.entries[0])
    for (const entry of audit.entries) {
      expectKeys(entry as unknown as Record<string, unknown>, entryKeys)
      // The requesting address (issue #41) — a documentation address, on every entry.
      expect(entry.remoteIp).toMatch(/^\d{1,3}(\.\d{1,3}){3}$/)
    }
  })

  it('automation fixture assigns to AutomationStateDto', () => {
    const automation: AutomationStateDto = automationFixture as AutomationStateDto
    expectKeys(automation as unknown as Record<string, unknown>, keysOf(automationFixture))
    expect(automation.rules.length).toBeGreaterThan(0)
    for (const rule of automation.rules) {
      // The rule's key set: the always-present core, plus lastFiredAt as the
      // one allowed extra — it is wire-optional (Moshi omits the null) and
      // the fixture deliberately models both shapes: a decoded stamp on one
      // rule, a never-fired rule without the key.
      expectKeys(
        rule as unknown as Record<string, unknown>,
        AUTOMATION_RULE_KEYS,
        AUTOMATION_RULE_OPTIONAL_KEYS,
      )
      expect(rule.lastFiredAt == null || rule.lastFiredAt >= 0).toBe(true)
      expect(AUTOMATION_TRIGGER_IDS).toContain(rule.triggerType)
      expect(['all', 'any']).toContain(rule.conditionMode)
      expect(rule.cooldownSeconds).toBeGreaterThanOrEqual(0)
      expect(rule.cooldownSeconds).toBeLessThanOrEqual(86400)
      // The missed-run policy folds to catch_up on save; the window clamp
      // mirrors StreamDefaults' AUTOMATION_MISSED_WINDOW_* span.
      expect(['catch_up', 'skip', 'window']).toContain(rule.missedRunPolicy)
      expect(rule.missedWindowMinutes).toBeGreaterThanOrEqual(1)
      expect(rule.missedWindowMinutes).toBeLessThanOrEqual(1_440)
      expect(rule.minuteOfDay).toBeGreaterThanOrEqual(0)
      expect(rule.minuteOfDay).toBeLessThanOrEqual(1439)
      expect(rule.daysMask).toBeGreaterThanOrEqual(1)
      expect(rule.daysMask).toBeLessThanOrEqual(127)
      for (const action of rule.actions) {
        expectKeys(action as unknown as Record<string, unknown>, ['type', 'params'])
        expect(AUTOMATION_CATALOG_IDS).toContain(action.type)
      }
      for (const condition of rule.conditions) {
        expectKeys(condition as unknown as Record<string, unknown>, ['type', 'params'])
        expect(AUTOMATION_CONDITION_IDS).toContain(condition.type)
      }
    }
    // The fixture pins both last-fired wire shapes: one rule with a decoded
    // stamp, one that has never fired (key omitted = null).
    expect(automation.rules[0].lastFiredAt).toBeGreaterThanOrEqual(0)
    expect(automation.rules[1]?.lastFiredAt ?? null).toBeNull()
    expect(automation.catalog.length).toBeGreaterThan(0)
    // The id list is derived, not hand-listed: the fixture's catalog ids in
    // catalog (display) order, exactly — and lib/automation's derived
    // AUTOMATION_ACTION_TYPES must equal them both ways. The pin travels:
    // catalog (Kotlin) → fixture (DtoContractFixtureTest) → the web tables,
    // so an id added or removed on the device fails here until the derived
    // lists move with it.
    expect(automation.catalog.map((entry) => entry.id)).toEqual(AUTOMATION_CATALOG_IDS)
    expect(AUTOMATION_ACTION_TYPES).toEqual(AUTOMATION_CATALOG_IDS)
    // Every param spec must carry the fields the per-param editors key off
    // (min/max ride alongside the INT/FLOAT bounds; nullable bounds are
    // omitted on the wire, while the non-nullable autoAtZero boolean always
    // serializes).
    for (const entry of automation.catalog) {
      expectKeys(entry as unknown as Record<string, unknown>, ['id', 'params', 'catchUp', 'interruptsStream', 'group', 'icon'])
      expect(['STATEFUL', 'ONESHOT']).toContain(entry.catchUp)
      // The picker decorations are device truth: every entry grouped and
      // badged, the group inside the documented set, the icon inside the
      // closed vocabulary both renderers translate (no entry without).
      expect(entry.group).not.toBe('')
      expect(AUTOMATION_GROUP_IDS.catalog).toContain(entry.group)
      expect(AUTOMATION_ICON_VOCABULARY).toContain(entry.icon)
      for (const param of entry.params) {
        // The wire-optional param fields: only the INT/FLOAT numerics carry
        // min/max bounds and only STRING params carry their closed value
        // set; the rest omit the keys entirely.
        expectKeys(
          param as unknown as Record<string, unknown>,
          ['name', 'kind', 'optional', 'defaultValue', 'autoAtZero'],
          ['min', 'max', 'values'],
        )
        expect(['BOOL', 'INT', 'FLOAT', 'STRING']).toContain(param.kind)
        // Only the numerics carry bounds; a STRING param carries its closed
        // value set instead (the canonical ids both editors render).
        if (param.kind === 'INT' || param.kind === 'FLOAT') {
          expect(param.min).not.toBeNull()
          expect(param.max).not.toBeNull()
        }
        if (param.kind === 'STRING') {
          expect(param.values?.length ?? 0).toBeGreaterThan(0)
        } else {
          expect(param.values).toBeUndefined()
        }
      }
    }
    // The same completeness contract for the trigger and condition catalogs.
    expect(automation.triggers.map((entry) => entry.id)).toEqual(AUTOMATION_TRIGGER_IDS)
    expect(automation.conditions.map((entry) => entry.id)).toEqual(AUTOMATION_CONDITION_IDS)
    for (const [entries, documentedGroups] of [
      [automation.triggers, AUTOMATION_GROUP_IDS.triggers],
      [automation.conditions, AUTOMATION_GROUP_IDS.conditions],
    ] as const) {
      for (const entry of entries) {
        expectKeys(entry as unknown as Record<string, unknown>, ['id', 'params', 'group', 'icon'])
        expect(entry.group).not.toBe('')
        expect(documentedGroups).toContain(entry.group)
        expect(AUTOMATION_ICON_VOCABULARY).toContain(entry.icon)
        for (const param of entry.params) {
          // Trigger/condition params are BOOL/INT/FLOAT only: min/max ride
          // the numerics (wire-optional), values never appears.
          expectKeys(
            param as unknown as Record<string, unknown>,
            ['name', 'kind', 'optional', 'defaultValue', 'autoAtZero'],
            ['min', 'max', 'values'],
          )
          expect(['BOOL', 'INT', 'FLOAT']).toContain(param.kind)
        }
      }
    }
    // The published limits: the ONE Kotlin source (StreamDefaults) projected
    // onto the wire — the fence the web fallbacks pin to below.
    const limits = automation.limits
    expect(limits.maxRules).toBe(16)
    expect(limits.maxActionsPerRule).toBe(8)
    expect(limits.maxConditionsPerRule).toBe(8)
    expect(limits.cooldownMinSeconds).toBe(0)
    expect(limits.cooldownMaxSeconds).toBe(86_400)
    expect(limits.cooldownDefaultSeconds).toBe(60)
    expect(limits.cooldownPresetSeconds).toEqual([30, 60, 300, 900, 1_800, 3_600])
    expect(limits.missedWindowMinMinutes).toBe(1)
    expect(limits.missedWindowMaxMinutes).toBe(1_440)
    expect(limits.missedWindowDefaultMinutes).toBe(30)
    expect(limits.missedWindowPresetMinutes).toEqual([5, 15, 30, 60, 180])
    // The auto sentinel is catalog-driven (isAutoSentinelParam): exactly the
    // camera_exposure auto params carry autoAtZero — "0" on
    // recording.duration_seconds is the no-limit sentinel, NOT auto.
    const cameraExposure = automation.catalog.find((entry) => entry.id === 'camera_exposure')
    expect(cameraExposure).toBeDefined()
    expect(cameraExposure!.params.map((param) => param.name)).toEqual(['iso', 'exposure_time_ms'])
    for (const param of cameraExposure!.params) {
      expect(param.autoAtZero).toBe(true)
    }
    expect(automation.catalog.find((entry) => entry.id === 'recording')?.params.find((param) => param.name === 'duration_seconds')?.autoAtZero).toBe(false)

    const luxTrigger = automation.triggers.find((entry) => entry.id === 'illuminance')
    expect(luxTrigger).toMatchObject({ group: 'device_events', icon: 'light_sensor' })
    expect(luxTrigger!.params).toEqual([
      { name: 'lux', kind: 'INT', min: 0, max: 100_000, optional: false, defaultValue: '100', autoAtZero: false },
      { name: 'when_below', kind: 'BOOL', optional: false, defaultValue: 'true', autoAtZero: false },
    ])
    const illuminance = automation.conditions.find((entry) => entry.id === 'illuminance')
    expect(illuminance).toMatchObject({ group: 'device_state', icon: 'light_sensor' })
    expect(illuminance!.params).toEqual([
      { name: 'min_lux', kind: 'INT', min: 0, max: 100_000, optional: true, defaultValue: '', autoAtZero: false },
      { name: 'max_lux', kind: 'INT', min: 0, max: 100_000, optional: true, defaultValue: '', autoAtZero: false },
    ])
  })

  it('automation test fixture assigns to AutomationTestResponseDto', () => {
    const test: AutomationTestResponseDto = automationTestFixture as AutomationTestResponseDto
    // Exact for this armed-success variant: `success` + `armedRuleId`. Both
    // remaining fields are wire-optional (Moshi omits the nulls): a failure
    // swaps `armedRuleId` for `error`, and a restore answers bare
    // `{success:true}` — hence the subset compile-time form above.
    expectKeys(test as unknown as Record<string, unknown>, keysOf(automationTestFixture))
    expect(test.success).toBe(true)
    expect(typeof test.armedRuleId).toBe('string')
    const failed: AutomationTestResponseDto = { success: false, error: 'ruleId required' }
    expectKeys(failed as unknown as Record<string, unknown>, ['error', 'success'])
    const restored: AutomationTestResponseDto = { success: true }
    expectKeys(restored as unknown as Record<string, unknown>, ['success'])
  })
})

// ── the restart/reset wire vocabulary (fix G) ──
// These travel as bare strings on POST /api/system/restart and
// POST /api/system/reset-camera. The device-side literals are hoisted into
// SystemWebHandler consts (the exact-alarm refusal reason, RESTART_MODE_*,
// VERDICT_*, RESET_REASON_*) and pinned on the wire through
// SystemWebHandlerRestartTest's exact-JSON assertions; the one exception is
// `soft_restart_failed`, which no server answer carries — the dashboard
// synthesizes it in client.ts when the post-acknowledgment poll window
// closes (clientRestart.test pins that shape). The web resolves the
// device-sent reasons through reliabilityHints' exported constants. These
// pins close the loop on the web side: a spelling drift on either side now
// fails a test instead of silently degrading a localized refusal into a
// generic device hint.
const RESTART_MODE_SOFT = 'soft'
const RESTART_MODE_PROCESS = 'process'

const VERDICT_REBIND = 'REBIND'
const VERDICT_CAMERAX_HANDLES = 'CAMERAX_HANDLES'
const VERDICT_REBOOT_REQUIRED = 'REBOOT_REQUIRED'
const VERDICT_WAIT_CAMERA_ADDED = 'WAIT_CAMERA_ADDED'

describe('restart/reset wire vocabulary pins', () => {
  it('the restart refusal reasons match the Kotlin SystemWebHandler consts', () => {
    expect(RESTART_REASON_EXACT_ALARM_NOT_GRANTED).toBe('exact_alarm_not_granted')
    expect(RESTART_REASON_SOFT_RESTART_FAILED).toBe('soft_restart_failed')
  })

  it('the reset-camera refusal reasons match the Kotlin SystemWebHandler consts', () => {
    expect(RESET_REASON_REBIND_DENIED).toBe('rebind_denied')
    expect(RESET_REASON_BUDGET_SPENT).toBe('rebind_budget_spent')
    expect(RESET_REASON_REBOOT_REQUIRED).toBe('reboot_required')
    expect(RESET_REASON_CAMERA_REMOVED).toBe('camera_removed')
  })

  it('the reset verdict union is exactly the CameraErrorPolicy wire vocabulary', () => {
    // Exhaustive type pin: a Record keyed by types.ts' `verdict` union itself
    // must carry every member (a member added on the Kotlin/types side fails
    // the missing key; one removed fails the excess key) — and the values pin
    // the wire spellings the SystemWebHandler consts carry.
    const wireVerdicts: Record<NonNullable<CameraResetResponse['verdict']>, string> = {
      REBIND: VERDICT_REBIND,
      CAMERAX_HANDLES: VERDICT_CAMERAX_HANDLES,
      REBOOT_REQUIRED: VERDICT_REBOOT_REQUIRED,
      WAIT_CAMERA_ADDED: VERDICT_WAIT_CAMERA_ADDED,
    }
    expect(Object.values(wireVerdicts)).toEqual(['REBIND', 'CAMERAX_HANDLES', 'REBOOT_REQUIRED', 'WAIT_CAMERA_ADDED'])
  })

  it('the restart modes keep their wire spellings (types.ts SystemRestartResponse.mode)', () => {
    // The soft mode's success shape and the deep restart's legacy shape both
    // key on this string (SystemWebHandler.RESTART_MODE_SOFT / _PROCESS).
    expect(RESTART_MODE_SOFT).toBe('soft')
    expect(RESTART_MODE_PROCESS).toBe('process')
  })
})

// ── the recording-start wire vocabulary (issue #31) ──
// These travel as bare strings on POST /api/recording/start. The device-side
// literals are RecordingWebHandler's REASON_RECORDING_* consts, pinned on the
// wire through RecordingWebHandlerTest's exact-JSON assertions; the web
// resolves the sent reasons through recordingStartRefusal's exported
// constants. The success shape stays the byte-identical `{"success":true}`.
describe('recording-start wire vocabulary pins', () => {
  it('the start refusal reasons match the Kotlin RecordingWebHandler consts', () => {
    expect(RECORDING_START_REASON_ACTIVE).toBe('recording_active')
    expect(RECORDING_START_REASON_FINALIZING).toBe('recording_finalizing')
    expect(RECORDING_START_REASON_DENIED).toBe('start_denied')
  })

  it('every pinned reason resolves to a localized refusal key, never the fallbacks', () => {
    // A reason the display helper does not know would reach the user as the
    // device's English hint or the generic shrug instead of a translation.
    for (const reason of [
      RECORDING_START_REASON_ACTIVE,
      RECORDING_START_REASON_FINALIZING,
      RECORDING_START_REASON_DENIED,
    ]) {
      const display = recordingStartRefusalDisplay({ success: false, reason, hint: 'device text' })
      expect(display, `reason '${reason}' has no key of its own`).toHaveProperty('messageKey')
    }
  })
})

describe('recording-failure wire vocabulary pins', () => {
  it('the failure reasons and detail tokens match the Kotlin RecordingFailurePolicy consts', () => {
    expect(RECORDING_FAILURE_REASON_START_FAILED).toBe('start_failed')
    expect(RECORDING_FAILURE_REASON_RECORDING_ERROR).toBe('recording_error')
    expect(RECORDING_FAILURE_REASON_START_DROPPED).toBe('start_dropped')
    expect(RECORDING_FAILURE_DETAIL_FOREGROUND_REFUSED).toBe('foreground_start_refused')
  })

  it('every pinned reason resolves to a localized key, never the generic fallback', () => {
    expect(recordingFailureDisplay({ reason: RECORDING_FAILURE_REASON_START_FAILED, atMs: 1 })).toEqual({
      messageKey: 'recording.failed.start',
    })
    expect(
      recordingFailureDisplay({
        reason: RECORDING_FAILURE_REASON_START_FAILED,
        detail: RECORDING_FAILURE_DETAIL_FOREGROUND_REFUSED,
        atMs: 1,
      }),
    ).toEqual({
      messageKey: 'recording.startDenied.blocked',
    })
    expect(recordingFailureDisplay({ reason: RECORDING_FAILURE_REASON_RECORDING_ERROR, atMs: 1 })).toEqual({
      messageKey: 'recording.failed.recording',
    })
    expect(recordingFailureDisplay({ reason: RECORDING_FAILURE_REASON_START_DROPPED, atMs: 1 })).toEqual({
      messageKey: 'recording.failed.dropped',
    })
  })
})

describe('API_DEFAULTS lockstep with the fixtures', () => {
  const settings: AllSettings = settingsFixture as AllSettings
  const { camera, streaming } = settings

  it('streaming fallbacks match the settings fixture defaults', () => {
    expect(streaming.port).toBe(API_DEFAULTS.webPort)
    expect(streaming.webStreamingEnabled).toBe(API_DEFAULTS.webStreamingEnabled)
    expect(streaming.jpegQuality).toBe(API_DEFAULTS.jpegQuality)
    expect(streaming.adaptiveBitrateEnabled).toBe(API_DEFAULTS.adaptiveBitrateEnabled)
    expect(streaming.adaptiveEncodedBitrateEnabled).toBe(API_DEFAULTS.adaptiveEncodedBitrateEnabled)
    expect(streaming.showPreview).toBe(API_DEFAULTS.showPreview)
    expect(streaming.streamAudioEnabled).toBe(API_DEFAULTS.streamAudioEnabled)
    expect(streaming.streamAudioBitrateKbps).toBe(API_DEFAULTS.streamAudioBitrateKbps)
    expect(streaming.streamAudioChannels).toBe(API_DEFAULTS.streamAudioChannels)
    expect(streaming.streamAudioEchoCancellation).toBe(API_DEFAULTS.streamAudioEchoCancellation)
    expect(streaming.recordingAudioEnabled).toBe(API_DEFAULTS.recordingAudioEnabled)
    expect(streaming.rtspEnabled).toBe(API_DEFAULTS.rtspEnabled)
    expect(streaming.rtspTlsEnabled).toBe(API_DEFAULTS.rtspTlsEnabled)
    expect(streaming.rtspBasicAuthCompat).toBe(API_DEFAULTS.rtspBasicAuthCompat)
    expect(streaming.rtspSubStreamEnabled).toBe(API_DEFAULTS.rtspSubStreamEnabled)
    expect(streaming.rtspPort).toBe(API_DEFAULTS.rtspPort)
    expect(streaming.rtspInputFormat).toBe(API_DEFAULTS.rtspInputFormat)
    // RTMP push: the push URL round-trips raw (judged at start time, not saved).
    expect(streaming.rtmpEnabled).toBe(API_DEFAULTS.rtmpEnabled)
    expect(streaming.rtmpUrl).toBe(API_DEFAULTS.rtmpUrl)
    // WHIP push: the endpoint round-trips, the token is write-only (always
    // blank in responses), and the STUN default matches StreamDefaults.
    expect(streaming.whipEnabled).toBe(API_DEFAULTS.whipEnabled)
    expect(streaming.whipUrl).toBe(API_DEFAULTS.whipUrl)
    expect(streaming.whipToken).toBe(API_DEFAULTS.whipToken)
    expect(streaming.whipStunServer).toBe(API_DEFAULTS.whipStunServer)
    // SRT push: the third push lane's enable flag (its URL is write-only).
    expect(streaming.srtEnabled).toBe(API_DEFAULTS.srtEnabled)
  })

  it('overlay fallbacks match the settings fixture defaults', () => {
    expect(streaming.overlayEnabled).toBe(API_DEFAULTS.overlayEnabled)
    expect(streaming.overlayPosition).toBe(API_DEFAULTS.overlayPosition)
    expect(streaming.overlayTextColor).toBe(API_DEFAULTS.overlayTextColor)
    expect(streaming.overlayBackgroundColor).toBe(API_DEFAULTS.overlayBackgroundColor)
    expect(streaming.overlayFontSize).toBe(API_DEFAULTS.overlayFontSize)
    expect(streaming.overlayPadding).toBe(API_DEFAULTS.overlayPadding)
    expect(streaming.overlayLineHeight).toBe(API_DEFAULTS.overlayLineHeight)
    expect(streaming.showTimestamp).toBe(API_DEFAULTS.showTimestamp)
    expect(streaming.showBranding).toBe(API_DEFAULTS.showBranding)
    expect(streaming.showStatus).toBe(API_DEFAULTS.showStatus)
    expect(streaming.showCustomText).toBe(API_DEFAULTS.showCustomText)
  })

  it('watchdog fallbacks match the settings fixture defaults', () => {
    expect(streaming.watchdogEnabled).toBe(API_DEFAULTS.watchdogEnabled)
    expect(streaming.mjpegStaleReapEnabled).toBe(API_DEFAULTS.mjpegStaleReapEnabled)
    expect(streaming.watchdogMaxRetries).toBe(API_DEFAULTS.watchdogMaxRetries)
    expect(streaming.watchdogCheckIntervalSeconds).toBe(API_DEFAULTS.watchdogCheckIntervalSeconds)
  })

  it('detection, webhook and backup fallbacks match the settings fixture defaults', () => {
    expect(streaming.mdnsEnabled).toBe(API_DEFAULTS.mdnsEnabled)
    expect(streaming.motionDetectionEnabled).toBe(API_DEFAULTS.motionDetectionEnabled)
    expect(streaming.motionSensitivityPercent).toBe(API_DEFAULTS.motionSensitivityPercent)
    expect(Array.isArray(streaming.motionZones)).toBe(true)
    // Motion zone elements carry the exact fixture key sets (zone, polygon,
    // point), polygon/point shapes shared with the masking list above.
    for (const zone of streaming.motionZones) {
      const motionZone: MotionZone = zone
      expectKeys(motionZone as unknown as Record<string, unknown>, keysOf(settingsFixture.streaming.motionZones[0]))
      for (const polygon of motionZone.polygons ?? []) {
        const zonePolygon: ZonePolygon = polygon
        expectKeys(zonePolygon as unknown as Record<string, unknown>, keysOf(settingsFixture.streaming.motionZones[0].polygons[0]))
        for (const point of zonePolygon.points) {
          const zonePoint: ZonePoint = point
          expectKeys(zonePoint as unknown as Record<string, unknown>, keysOf(settingsFixture.streaming.motionZones[0].polygons[0].points[0]))
        }
      }
    }
    expect(streaming.motionRecordingEnabled).toBe(API_DEFAULTS.motionRecordingEnabled)
    expect(streaming.motionPreRollSeconds).toBe(API_DEFAULTS.motionPreRollSeconds)
    expect(streaming.motionPostRollSeconds).toBe(API_DEFAULTS.motionPostRollSeconds)
    expect(streaming.motionArmScheduleEnabled).toBe(API_DEFAULTS.motionArmScheduleEnabled)
    expect(streaming.motionArmStartMinute).toBe(API_DEFAULTS.motionArmStartMinute)
    expect(streaming.motionArmEndMinute).toBe(API_DEFAULTS.motionArmEndMinute)
    expect(streaming.motionArmDaysMask).toBe(API_DEFAULTS.motionArmDaysMask)
    expect(streaming.soundDetectionEnabled).toBe(API_DEFAULTS.soundDetectionEnabled)
    expect(streaming.soundThresholdPercent).toBe(API_DEFAULTS.soundThresholdPercent)
    expect(streaming.soundAdaptiveNoiseFloor).toBe(API_DEFAULTS.soundAdaptiveNoiseFloor)
    expect(streaming.soundRecordingEnabled).toBe(API_DEFAULTS.soundRecordingEnabled)
    expect(streaming.motionCooldownSeconds).toBe(API_DEFAULTS.motionCooldownSeconds)
    expect(streaming.soundCooldownSeconds).toBe(API_DEFAULTS.soundCooldownSeconds)
    expect(streaming.soundClassificationEnabled).toBe(API_DEFAULTS.soundClassificationEnabled)
    expect(streaming.soundClassificationConfidencePercent).toBe(API_DEFAULTS.soundClassificationConfidencePercent)
    expect(streaming.soundClassificationAllowedClasses).toEqual(API_DEFAULTS.soundClassificationAllowedClasses)
    expect(streaming.maskingEnabled).toBe(API_DEFAULTS.maskingEnabled)
    expect(streaming.soundTriggerEnabled).toBe(API_DEFAULTS.soundTriggerEnabled)
    expect(streaming.webhookEnabled).toBe(API_DEFAULTS.webhookEnabled)
    expect(streaming.webhookUrl).toBe(API_DEFAULTS.webhookUrl)
    expect(streaming.webhookHeaders).toBe(API_DEFAULTS.webhookHeaders)
    expect(streaming.autoSiren).toBe(API_DEFAULTS.autoSiren)
    expect(streaming.autoTorch).toBe(API_DEFAULTS.autoTorch)
    expect(streaming.sirenDurationSeconds).toBe(API_DEFAULTS.sirenDurationSeconds)
    expect(streaming.autoDeterrenceCooldownSeconds).toBe(API_DEFAULTS.autoDeterrenceCooldownSeconds)
    expect(streaming.backupEnabled).toBe(API_DEFAULTS.backupEnabled)
    expect(streaming.backupWifiOnly).toBe(API_DEFAULTS.backupWifiOnly)
    expect(streaming.backupTarget).toBe(API_DEFAULTS.backupTarget)
    expect(streaming.backupWebdavUrl).toBe(API_DEFAULTS.backupWebdavUrl)
    expect(streaming.backupWebdavUsername).toBe(API_DEFAULTS.backupWebdavUsername)
    expect(streaming.backupWebdavPassword).toBe(API_DEFAULTS.backupWebdavPassword)
    expect(streaming.telegramChatId).toBe(API_DEFAULTS.telegramChatId)
    expect(streaming.telegramBotToken).toBe(API_DEFAULTS.telegramBotToken)
    expect(streaming.apiTokenEnabled).toBe(API_DEFAULTS.apiTokenEnabled)
    expect(streaming.apiTokenConfigured).toBe(API_DEFAULTS.apiTokenConfigured)
    expect(streaming.apiToken).toBe(API_DEFAULTS.apiToken)
    expect(streaming.httpsEnabled).toBe(API_DEFAULTS.httpsEnabled)
    expect(streaming.audioDeviceId).toBe(API_DEFAULTS.audioDeviceId)
    expect(streaming.detectionNotificationsEnabled).toBe(API_DEFAULTS.detectionNotificationsEnabled)
    expect(streaming.alertQuietHoursEnabled).toBe(API_DEFAULTS.alertQuietHoursEnabled)
    expect(streaming.alertQuietHoursStartMinute).toBe(API_DEFAULTS.alertQuietHoursStartMinute)
    expect(streaming.alertQuietHoursEndMinute).toBe(API_DEFAULTS.alertQuietHoursEndMinute)
    expect(streaming.keepAwakeEnabled).toBe(API_DEFAULTS.keepAwakeEnabled)
    expect(streaming.tamperDetectionEnabled).toBe(API_DEFAULTS.tamperDetectionEnabled)
    expect(streaming.mqttEnabled).toBe(API_DEFAULTS.mqttEnabled)
    expect(streaming.mqttBrokerHost).toBe(API_DEFAULTS.mqttBrokerHost)
    expect(streaming.mqttBrokerPort).toBe(API_DEFAULTS.mqttBrokerPort)
    expect(streaming.mqttUsername).toBe(API_DEFAULTS.mqttUsername)
    expect(streaming.mqttPassword).toBe(API_DEFAULTS.mqttPassword)
    expect(streaming.mqttTls).toBe(API_DEFAULTS.mqttTls)
    expect(streaming.mqttDiscoveryPrefix).toBe(API_DEFAULTS.mqttDiscoveryPrefix)
    expect(streaming.mqttTelemetryEnabled).toBe(API_DEFAULTS.mqttTelemetryEnabled)
    expect(streaming.pushEnabled).toBe(API_DEFAULTS.pushEnabled)
    expect(streaming.unifiedPushEnabled).toBe(API_DEFAULTS.unifiedPushEnabled)
  })

  it('watchdog and fsi-resume fallbacks match the settings fixture defaults', () => {
    expect(streaming.watchdogEnabled).toBe(API_DEFAULTS.watchdogEnabled)
    expect(streaming.fsiCameraResumeEnabled).toBe(API_DEFAULTS.fsiCameraResumeEnabled)
  })

  it('detection suite, retention and rtspResolution fallbacks match the settings fixture defaults', () => {
    expect(streaming.rtspResolution).toBe(API_DEFAULTS.rtspResolution)
    expect(streaming.rtspVideoCodec).toBe(API_DEFAULTS.rtspVideoCodec)
    expect(streaming.mlDetectionEnabled).toBe(API_DEFAULTS.mlDetectionEnabled)
    expect(streaming.mlMinScorePercent).toBe(API_DEFAULTS.mlMinScorePercent)
    expect(streaming.mlIncludePerson).toBe(API_DEFAULTS.mlIncludePerson)
    expect(streaming.mlIncludePets).toBe(API_DEFAULTS.mlIncludePets)
    expect(streaming.mlIncludeVehicles).toBe(API_DEFAULTS.mlIncludeVehicles)
    expect(streaming.mlModelState).toBe(API_DEFAULTS.mlModelState)
    expect(streaming.mlModelProgress).toBe(API_DEFAULTS.mlModelProgress)
    expect(streaming.mlModelError).toBe(API_DEFAULTS.mlModelError)
    // The model size label matches DetectionModelSpec.displaySizeMb
    // (capture/ml/DownloadedModelStore.kt).
    expect(API_DEFAULTS.mlModelSizeLabel).toBe('4.4 MB')
    expect(streaming.continuousRecording).toBe(API_DEFAULTS.continuousRecording)
    expect(streaming.continuousSegmentMinutes).toBe(API_DEFAULTS.continuousSegmentMinutes)
    expect(streaming.onvifEnabled).toBe(API_DEFAULTS.onvifEnabled)
    expect(streaming.ecoIdleFpsEnabled).toBe(API_DEFAULTS.ecoIdleFpsEnabled)
    expect(streaming.captureRetentionDays).toBe(API_DEFAULTS.captureRetentionDays)
    expect(streaming.eventRetentionDays).toBe(API_DEFAULTS.eventRetentionDays)
    expect(streaming.statsRetentionDays).toBe(API_DEFAULTS.statsRetentionDays)
    expect(streaming.storageQuotaMb).toBe(API_DEFAULTS.storageQuotaMb)
    expect(streaming.mediaEncryptionEnabled).toBe(API_DEFAULTS.mediaEncryptionEnabled)
    expect(streaming.photoResolution).toBe(API_DEFAULTS.photoResolution)
    expect(streaming.photoAspectRatio).toBe(API_DEFAULTS.photoAspectRatio)
    expect(streaming.photoJpegQuality).toBe(API_DEFAULTS.photoJpegQuality)
    // Photo JPEG bounds match PhotoCapturePlan PHOTO_JPEG_QUALITY_MIN/MAX.
    expect(API_DEFAULTS.photoJpegQualityMin).toBe(60)
    expect(API_DEFAULTS.photoJpegQualityMax).toBe(100)
    expect(streaming.photoJpegQuality).toBeGreaterThanOrEqual(API_DEFAULTS.photoJpegQualityMin)
    expect(streaming.photoJpegQuality).toBeLessThanOrEqual(API_DEFAULTS.photoJpegQualityMax)
    expect(streaming.photoMaximizeQuality).toBe(API_DEFAULTS.photoMaximizeQuality)
    expect(streaming.rawCaptureEnabled).toBe(API_DEFAULTS.rawCaptureEnabled)
  })

  it('system fixture assigns to SystemInfo', () => {
    const system: SystemInfo = systemFixture as SystemInfo
    // Exact key-set equality against the fixture itself; the crash-relaunch
    // and heartbeat telemetry blocks are among its keys.
    expectKeys(system as unknown as Record<string, unknown>, keysOf(systemFixture))
    expectKeys(system.battery as unknown as Record<string, unknown>, keysOf(systemFixture.battery))
    expectKeys(system.storage as unknown as Record<string, unknown>, keysOf(systemFixture.storage))
    // The reliability facts are internally consistent: the fixture's device
    // (API 35) reports the grant, and the allowlisted app reads UNRESTRICTED.
    expect(system.sdkInt).toBeGreaterThanOrEqual(31)
    expect(system.canScheduleExactAlarms).toBe(true)
    expect(system.isIgnoringBatteryOptimizations).toBe(true)
    expect(system.batteryOptimizationState).toBe('UNRESTRICTED')
    // The telemetry blocks use the documented closed vocabularies, and the
    // fixture's state pair is coherent (a nonzero crash count is never ARM-
    // fresh-only, and the fixture's heartbeat carries a verdict tier).
    expect(system.crashRelaunch?.crashCount).toBeGreaterThanOrEqual(0)
    expect(['ARM', 'BACKOFF', 'GIVE_UP']).toContain(system.crashRelaunch?.state)
    expect(system.heartbeat?.armed).toBe(true)
    expect(system.heartbeat?.misses).toBeGreaterThanOrEqual(0)
    expect(['SOFT', 'MEDIUM', 'SOFT_RESTART', 'RELAUNCH']).toContain(system.heartbeat?.tier)
  })

  it('detection stats fixture assigns to DetectionStats', () => {
    const stats: DetectionStats = detectionStatsFixture as DetectionStats
    expectKeys(stats as unknown as Record<string, unknown>, keysOf(detectionStatsFixture))
    expect(stats.perDay.length).toBeGreaterThan(0)
    for (const day of stats.perDay) {
      expectKeys(day as unknown as Record<string, unknown>, ['day', 'count'])
    }
    // The motion block is optional on the wire; when it is there it is whole.
    expectKeys(stats.motion as unknown as Record<string, unknown>, [
      'sinceMs', 'episodes', 'gatePassed', 'gateSuppressed', 'gateNoVerdict', 'sessions', 'rebaselines',
    ])
  })

  it('detection stats without the motion block still assign to DetectionStats', () => {
    const { motion: _motion, ...withoutMotion } = detectionStatsFixture
    const stats: DetectionStats = withoutMotion as DetectionStats
    expectKeys(stats as unknown as Record<string, unknown>, ['last24h', 'last7d', 'allTime', 'perDay', 'totalEvents', 'topZones', 'topLabels'])
    expect(stats.motion).toBeUndefined()
  })

  it('motion live fixture assigns to MotionLive', () => {
    const live: MotionLive = motionLiveFixture as MotionLive
    expectKeys(live as unknown as Record<string, unknown>, keysOf(motionLiveFixture))
    expect(Array.isArray(live.detections)).toBe(true)
    for (const detection of live.detections) {
      expectKeys(detection as unknown as Record<string, unknown>, ['label', 'score', 'box'])
    }
  })

  it('a stale motion live sample carries nothing but the verdict and the detections', () => {
    const stale = { stale: true, detections: [] } as MotionLive
    expectKeys(stale as unknown as Record<string, unknown>, ['stale', 'detections'])
  })

  it('suppressed episodes fixture assigns to SuppressedEpisodesResponse', () => {
    const record: SuppressedEpisodesResponse = suppressedEpisodesFixture as SuppressedEpisodesResponse
    expectKeys(record as unknown as Record<string, unknown>, keysOf(suppressedEpisodesFixture))
    expect(record.entries.length).toBeGreaterThan(0)
    for (const entry of record.entries) {
      expectKeys(
        entry as unknown as Record<string, unknown>,
        ['id', 'timestampMs', 'labels', 'zones', 'snapshotUrl'],
        ['changedCells', 'threshold'],
      )
      // The route a client derives from the id is the one the entry names.
      expect(entry.snapshotUrl).toBe(`/api/detection/suppressed/${entry.id}/snapshot`)
    }
  })

  it('suppressed snapshot fixture assigns to SuppressedSnapshotResponse', () => {
    const snapshot: SuppressedSnapshotResponse = suppressedSnapshotFixture as SuppressedSnapshotResponse
    expectKeys(snapshot as unknown as Record<string, unknown>, keysOf(suppressedSnapshotFixture))
    expect(snapshot.snapshotJpegBase64?.startsWith('/9j/')).toBe(true)
    // The none snapshot is the empty object: the key is absent, not null.
    const none: SuppressedSnapshotResponse = {}
    expectKeys(none as unknown as Record<string, unknown>, [])
  })

  it('vapid public fixture assigns to the getVapidPublicKey return type', () => {
    const vapid: VapidPublicKeyResponse = vapidPublicFixture as VapidPublicKeyResponse
    expectKeys(vapid as unknown as Record<string, unknown>, VAPID_PUBLIC_KEY_KEYS)
    // The 65-byte uncompressed P-256 point, base64url without padding: 87
    // chars from the URL-safe alphabet, leading 'B' (the 0x04 prefix).
    expect(vapid.publicKey).toMatch(/^[A-Za-z0-9_-]{87}$/)
    expect(vapid.publicKey.startsWith('B')).toBe(true)
  })

  it('push subscriptions fixture assigns to the listPushSubscriptions return type', () => {
    const list: PushSubscriptionsListResponse = pushSubscriptionsFixture as PushSubscriptionsListResponse
    expectKeys(list as unknown as Record<string, unknown>, PUSH_SUBSCRIPTIONS_KEYS)
    expect(list.subscriptions.length).toBeGreaterThan(0)
    expect(list.count).toBe(list.subscriptions.length)
    for (const subscription of list.subscriptions) {
      const info: PushSubscriptionInfo = subscription
      // Redacted listing: endpoint and timestamp only, never key material.
      expectKeys(info as unknown as Record<string, unknown>, PUSH_SUBSCRIPTION_KEYS)
      expect(info.endpoint.startsWith('https://')).toBe(true)
      expect(info.createdAtMs).toBeGreaterThan(0)
    }
  })

  it('push subscribe and unsubscribe answers are the bare success shape', () => {
    const subscribed: PushSubscribeResponse = { success: true }
    expectKeys(subscribed as unknown as Record<string, unknown>, PUSH_SUCCESS_KEYS)
    const refused: PushSubscribeResponse = { success: false }
    expectKeys(refused as unknown as Record<string, unknown>, PUSH_SUCCESS_KEYS)
    const deleted: PushDeleteResponse = { success: true }
    expectKeys(deleted as unknown as Record<string, unknown>, PUSH_SUCCESS_KEYS)
    const missed: PushDeleteResponse = { success: false }
    expectKeys(missed as unknown as Record<string, unknown>, PUSH_SUCCESS_KEYS)
    // The request the dashboard sends is the flat endpoint/key-material body.
    const body: PushSubscribeRequestBody = {
      endpoint: 'https://push.example.com/send/a1b2c3d4',
      p256dh: 'BAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8gISIjJCUmJygpKissLS4vMDEyMzQ1Njc4OTo7PD0-P0A',
      auth: 'AAECAwQFBgcICQoLDA0ODw',
    }
    expectKeys(body as unknown as Record<string, unknown>, PUSH_SUBSCRIBE_REQUEST_KEYS)
  })

  it('unifiedpush targets fixture assigns to the listUnifiedPushTargets return type', () => {
    const targets: UnifiedPushTargetsListResponse = unifiedPushTargetsFixture as UnifiedPushTargetsListResponse
    expectKeys(targets as unknown as Record<string, unknown>, UNIFIEDPUSH_TARGETS_KEYS)
    expect(targets.count).toBe(targets.targets.length)
    // The server's receiver cap (PushSubscriptionPolicy.MAX_UNIFIEDPUSH_TARGETS).
    expect(targets.maxTargets).toBe(16)
    // The paired key is the same VAPID point the browser route serves.
    expect(targets.vapidPublicKey).toBe(vapidPublicFixture.publicKey)
    expect(targets.vapidPublicKey).toMatch(/^[A-Za-z0-9_-]{87}$/)
    for (const target of targets.targets) {
      const info: UnifiedPushTargetInfo = target
      // label/distributor are wire-optional (Moshi omits the nulls).
      expectKeys(
        info as unknown as Record<string, unknown>,
        UNIFIEDPUSH_TARGET_KEYS,
        UNIFIEDPUSH_TARGET_OPTIONAL_KEYS,
      )
      expect(info.endpoint.startsWith('https://')).toBe(true)
      expect(info.createdAtMs).toBeGreaterThan(0)
    }
    // The fixture models both target shapes: one fully labelled, one bare.
    expect(targets.targets[0].label).toBeDefined()
    expect(targets.targets[0].distributor).toBeDefined()
    expect(targets.targets[1].label).toBeUndefined()
    expect(targets.targets[1].distributor).toBeUndefined()
  })

  it('unifiedpush remove fixture assigns to the removeUnifiedPushTarget return type', () => {
    const result: UnifiedPushRemoveResponse = unifiedPushRemoveFixture as UnifiedPushRemoveResponse
    expectKeys(result as unknown as Record<string, unknown>, UNIFIEDPUSH_REMOVE_KEYS)
    expect(result.success).toBe(true)
    expect(result.removed).toBe(true)
    // Removal is idempotent: a retry succeeds without claiming a removal,
    // and a malformed body refuses with the same two keys.
    const retry: UnifiedPushRemoveResponse = { success: true, removed: false }
    expectKeys(retry as unknown as Record<string, unknown>, UNIFIEDPUSH_REMOVE_KEYS)
    expect(retry.removed).toBe(false)
    const malformed: UnifiedPushRemoveResponse = { success: false, removed: false }
    expectKeys(malformed as unknown as Record<string, unknown>, UNIFIEDPUSH_REMOVE_KEYS)
  })

  it('retention inputs share the 0–365 bound and contain their defaults', () => {
    expect(API_DEFAULTS.retentionMinDays).toBe(0)
    expect(API_DEFAULTS.retentionMaxDays).toBe(365)
    expect(streaming.captureRetentionDays).toBeGreaterThanOrEqual(API_DEFAULTS.retentionMinDays)
    expect(streaming.captureRetentionDays).toBeLessThanOrEqual(API_DEFAULTS.retentionMaxDays)
    expect(streaming.eventRetentionDays).toBeGreaterThanOrEqual(API_DEFAULTS.retentionMinDays)
    expect(streaming.eventRetentionDays).toBeLessThanOrEqual(API_DEFAULTS.retentionMaxDays)
    expect(streaming.statsRetentionDays).toBeGreaterThanOrEqual(API_DEFAULTS.retentionMinDays)
    expect(streaming.statsRetentionDays).toBeLessThanOrEqual(API_DEFAULTS.retentionMaxDays)
    expect(API_DEFAULTS.storageQuotaMinMb).toBe(100)
    expect(API_DEFAULTS.storageQuotaMaxMb).toBe(32768)
    expect(streaming.storageQuotaMb).toBeGreaterThanOrEqual(API_DEFAULTS.storageQuotaMinMb)
    expect(streaming.storageQuotaMb).toBeLessThanOrEqual(API_DEFAULTS.storageQuotaMaxMb)
    expect(API_DEFAULTS.mlMinScoreMinPercent).toBe(10)
    expect(API_DEFAULTS.mlMinScoreMaxPercent).toBe(95)
    expect(streaming.mlMinScorePercent).toBeGreaterThanOrEqual(API_DEFAULTS.mlMinScoreMinPercent)
    expect(streaming.mlMinScorePercent).toBeLessThanOrEqual(API_DEFAULTS.mlMinScoreMaxPercent)
    expect(API_DEFAULTS.continuousSegmentMinMinutes).toBe(5)
    expect(API_DEFAULTS.continuousSegmentMaxMinutes).toBe(60)
    expect(streaming.continuousSegmentMinutes).toBeGreaterThanOrEqual(API_DEFAULTS.continuousSegmentMinMinutes)
    expect(streaming.continuousSegmentMinutes).toBeLessThanOrEqual(API_DEFAULTS.continuousSegmentMaxMinutes)
  })

  it('automation fallbacks match the automation fixture defaults', () => {
    const automation: AutomationStateDto = automationFixture as AutomationStateDto
    // The master toggle defaults to off (AutomationStateDto.enabled); the
    // fixture carries a representative enabled=true device rather than the
    // fresh-install shape, so its enabled flag is only pinned to its type.
    expect(API_DEFAULTS.automationEnabled).toBe(false)
    expect(typeof automation.enabled).toBe('boolean')
    // The pre-fetch fallback shape mirrors the DTO's empty collections.
    expect(Array.isArray(API_DEFAULTS.automationRules)).toBe(true)
    expect((API_DEFAULTS.automationRules as readonly unknown[]).length).toBe(0)
    expect(Array.isArray(API_DEFAULTS.automationCatalog)).toBe(true)
    expect((API_DEFAULTS.automationCatalog as readonly unknown[]).length).toBe(0)
    // THE FENCE: every numeric automation fallback is now pinned to the
    // fixture's published `limits` block (one Kotlin source — StreamDefaults
    // — projected onto the wire). A Kotlin-side constant change that skips
    // the fixture fails DtoContractFixtureTest; a hand-edited fallback that
    // skips the fixture fails HERE — the hand-mirror can no longer drift.
    const limits = automation.limits
    expect(API_DEFAULTS.automationMaxRules).toBe(limits.maxRules)
    expect(API_DEFAULTS.automationMaxActionsPerRule).toBe(limits.maxActionsPerRule)
    expect(API_DEFAULTS.automationMaxConditionsPerRule).toBe(limits.maxConditionsPerRule)
    expect(API_DEFAULTS.automationCooldownMinSeconds).toBe(limits.cooldownMinSeconds)
    expect(API_DEFAULTS.automationCooldownMaxSeconds).toBe(limits.cooldownMaxSeconds)
    expect(API_DEFAULTS.automationCooldownDefaultSeconds).toBe(limits.cooldownDefaultSeconds)
    expect([...API_DEFAULTS.automationCooldownPresets]).toEqual(limits.cooldownPresetSeconds)
    expect(API_DEFAULTS.automationMissedWindowMinMinutes).toBe(limits.missedWindowMinMinutes)
    expect(API_DEFAULTS.automationMissedWindowMaxMinutes).toBe(limits.missedWindowMaxMinutes)
    expect(API_DEFAULTS.automationMissedWindowDefaultMinutes).toBe(limits.missedWindowDefaultMinutes)
    expect([...API_DEFAULTS.automationMissedWindowPresets]).toEqual(limits.missedWindowPresetMinutes)
    // The missed-run policies are the rule vocabulary (AutomationRule's
    // MISSED_RUN_* constants), not limits — pinned as the closed set.
    expect(API_DEFAULTS.automationMissedRunPolicies).toEqual(['catch_up', 'skip', 'window'])
    // The fixture's time rule pins a non-default window policy's wire shape;
    // its event rule pins the meaningless-for-events default.
    const sunrise = automation.rules.find((rule) => rule.triggerType === 'time_of_day')
    expect(sunrise).toBeDefined()
    expect(sunrise!.missedRunPolicy).toBe('window')
    expect(sunrise!.missedWindowMinutes).toBe(30)
    // The fixture's event rule pins the cooldown default's wire shape.
    const nightMotion = automation.rules.find((rule) => rule.triggerType === 'motion_detected')
    expect(nightMotion).toBeDefined()
    expect(nightMotion!.cooldownSeconds).toBe(120)
    expect(nightMotion!.missedRunPolicy).toBe('catch_up')
  })

  it('web UI layout fallbacks match the fixture defaults and sanitizer bounds', () => {
    const layout: WebUiLayoutDto = uiLayoutFixture as WebUiLayoutDto
    expect(API_DEFAULTS.webUiLayoutSchemaVersion).toBe(1)
    expect(layout.schemaVersion).toBe(API_DEFAULTS.webUiLayoutSchemaVersion)
    expect(layout.updatedAtMs).toBeGreaterThanOrEqual(0)
    expect(layout.activePresetId).toBe('default')
    expect(API_DEFAULTS.webUiLayoutColumnWidthMinPx).toBe(260)
    expect(API_DEFAULTS.webUiLayoutColumnWidthDefaultPx).toBe(320)
    expect(API_DEFAULTS.webUiLayoutColumnWidthMaxPx).toBe(560)
    expect(layout.column).toEqual({
      widthPx: API_DEFAULTS.webUiLayoutColumnWidthDefaultPx,
      widthPreset: 'default',
      collapsed: false,
    })
    expect(layout.sections).toEqual(DEFAULT_WEB_UI_SECTION_IDS.map((sectionId) => ({
      id: sectionId,
      kind: 'builtin',
      sectionId,
      visible: true,
      collapsed: false,
      hiddenItems: [],
      customTitle: null,
      items: [],
    })))
    expect(API_DEFAULTS.webUiLayoutMaxSections).toBe(48)
    expect(API_DEFAULTS.webUiLayoutMaxCustomPresets).toBe(12)
    expect(API_DEFAULTS.webUiLayoutMaxCustomItemsPerSection).toBe(24)
    expect(API_DEFAULTS.webUiLayoutMaxTitleLength).toBe(48)
    expect(API_DEFAULTS.webUiLayoutMaxPresetNameLength).toBe(40)
    expect(layout.sections.length).toBeLessThanOrEqual(API_DEFAULTS.webUiLayoutMaxSections)
    expect(layout.presets).toHaveLength(1)
    expect(layout.presets.length).toBeLessThanOrEqual(API_DEFAULTS.webUiLayoutMaxCustomPresets)
    for (const preset of layout.presets) {
      expect(preset.name.length).toBeLessThanOrEqual(API_DEFAULTS.webUiLayoutMaxPresetNameLength)
      expect(preset.sections.length).toBeLessThanOrEqual(API_DEFAULTS.webUiLayoutMaxSections)
      expect(preset.column.widthPx).toBeGreaterThanOrEqual(API_DEFAULTS.webUiLayoutColumnWidthMinPx)
      expect(preset.column.widthPx).toBeLessThanOrEqual(API_DEFAULTS.webUiLayoutColumnWidthMaxPx)
      for (const section of preset.sections) {
        expect(section.hiddenItems.length).toBeLessThanOrEqual(API_DEFAULTS.webUiLayoutMaxCustomItemsPerSection)
        expect(section.items.length).toBeLessThanOrEqual(API_DEFAULTS.webUiLayoutMaxCustomItemsPerSection)
        expect(section.customTitle?.length ?? 0).toBeLessThanOrEqual(API_DEFAULTS.webUiLayoutMaxTitleLength)
      }
    }
  })

  it('camera fallbacks match the settings fixture defaults', () => {
    expect(camera.exposureCompensation).toBe(API_DEFAULTS.cameraExposureCompensation)
    expect(camera.iso).toBe(API_DEFAULTS.cameraIso)
    expect(camera.exposureTime).toBe(API_DEFAULTS.cameraExposureTime)
    expect(camera.focusMode).toBe(API_DEFAULTS.cameraFocusMode)
    expect(camera.focusDistance).toBe(API_DEFAULTS.cameraFocusDistance)
    expect(camera.whiteBalance).toBe(API_DEFAULTS.cameraWhiteBalance)
    expect(camera.colorTemperature).toBe(API_DEFAULTS.cameraColorTemperature)
    expect(camera.zoomRatio).toBe(API_DEFAULTS.cameraZoomRatio)
    expect(camera.resolution).toBe(API_DEFAULTS.cameraResolution)
    expect(camera.stabilization).toBe(API_DEFAULTS.cameraStabilization)
    expect(camera.hdrMode).toBe(API_DEFAULTS.cameraHdrMode)
    expect(camera.sceneMode).toBe(API_DEFAULTS.cameraSceneMode)
    expect(camera.nightVisionMode).toBe(API_DEFAULTS.cameraNightVisionMode)
    expect(camera.outputRotation).toBe(API_DEFAULTS.cameraOutputRotation)
    expect(camera.orientationLocked).toBe(API_DEFAULTS.cameraOrientationLocked)
    // ISO floor matches CameraSettings.ISO_RANGE_MIN. cameraIsoMax is NOT
    // pinned to ISO_RANGE_MAX (3200): 32_000 is the declared pre-publish
    // fallback (see defaults.ts) — the device range wins when it lands.
    expect(API_DEFAULTS.cameraIsoMin).toBe(100)
    expect(camera.iso).toBeGreaterThanOrEqual(API_DEFAULTS.cameraIsoMin)
    // Zoom ceiling matches CameraSettings.ZOOM_RATIO_MAX (10f).
    expect(API_DEFAULTS.cameraZoomMaxRatio).toBe(10)
    expect(camera.zoomRatio).toBeLessThanOrEqual(API_DEFAULTS.cameraZoomMaxRatio)
    // Known divergence, kept intentionally: the Kotlin DTO default follows
    // StreamDefaults.STREAM_FPS (24) while the web select falls back to 30.
    // The fixture fps is locked loosely instead of by equality — it must stay
    // a value the web frame-rate select can actually display — while the
    // fallback itself is pinned exactly below: a declared pre-settings-load
    // fallback, an intentional divergence from STREAM_FPS (24), not drift.
    expect(FRAME_RATE_OPTIONS).toContain(camera.frameRate)
    expect(API_DEFAULTS.cameraFrameRate).toBe(30)
  })

  it('slider bounds match the Kotlin StreamDefaults bounds and contain their defaults', () => {
    expect(API_DEFAULTS.jpegQualityMin).toBe(10)
    expect(API_DEFAULTS.jpegQualityMax).toBe(100)
    expect(streaming.jpegQuality).toBeGreaterThanOrEqual(API_DEFAULTS.jpegQualityMin)
    expect(streaming.jpegQuality).toBeLessThanOrEqual(API_DEFAULTS.jpegQualityMax)

    expect(API_DEFAULTS.watchdogMaxRetriesMin).toBe(1)
    expect(API_DEFAULTS.watchdogMaxRetriesMax).toBe(20)
    expect(streaming.watchdogMaxRetries).toBeGreaterThanOrEqual(API_DEFAULTS.watchdogMaxRetriesMin)
    expect(streaming.watchdogMaxRetries).toBeLessThanOrEqual(API_DEFAULTS.watchdogMaxRetriesMax)

    expect(API_DEFAULTS.watchdogCheckIntervalMinSeconds).toBe(3)
    expect(API_DEFAULTS.watchdogCheckIntervalMaxSeconds).toBe(30)
    expect(streaming.watchdogCheckIntervalSeconds).toBeGreaterThanOrEqual(API_DEFAULTS.watchdogCheckIntervalMinSeconds)
    expect(streaming.watchdogCheckIntervalSeconds).toBeLessThanOrEqual(API_DEFAULTS.watchdogCheckIntervalMaxSeconds)

    expect(API_DEFAULTS.audioBitrateMinKbps).toBe(32)
    expect(API_DEFAULTS.audioBitrateMaxKbps).toBe(320)
    expect(streaming.streamAudioBitrateKbps).toBeGreaterThanOrEqual(API_DEFAULTS.audioBitrateMinKbps)
    expect(streaming.streamAudioBitrateKbps).toBeLessThanOrEqual(API_DEFAULTS.audioBitrateMaxKbps)

    expect(API_DEFAULTS.rtspPortMin).toBe(1024)
    expect(API_DEFAULTS.rtspPortMax).toBe(65535)
    expect(streaming.rtspPort).toBeGreaterThanOrEqual(API_DEFAULTS.rtspPortMin)
    expect(streaming.rtspPort).toBeLessThanOrEqual(API_DEFAULTS.rtspPortMax)

    expect(API_DEFAULTS.sirenDurationMinSeconds).toBe(5)
    expect(API_DEFAULTS.sirenDurationMaxSeconds).toBe(60)
    expect(streaming.sirenDurationSeconds).toBeGreaterThanOrEqual(API_DEFAULTS.sirenDurationMinSeconds)
    expect(streaming.sirenDurationSeconds).toBeLessThanOrEqual(API_DEFAULTS.sirenDurationMaxSeconds)

    expect(API_DEFAULTS.deterrenceCooldownMinSeconds).toBe(30)
    expect(API_DEFAULTS.deterrenceCooldownMaxSeconds).toBe(600)
    expect(streaming.autoDeterrenceCooldownSeconds).toBeGreaterThanOrEqual(API_DEFAULTS.deterrenceCooldownMinSeconds)
    expect(streaming.autoDeterrenceCooldownSeconds).toBeLessThanOrEqual(API_DEFAULTS.deterrenceCooldownMaxSeconds)

    expect(API_DEFAULTS.detectionCooldownMinSeconds).toBe(1)
    expect(API_DEFAULTS.detectionCooldownMaxSeconds).toBe(300)
    expect(streaming.motionCooldownSeconds).toBeGreaterThanOrEqual(API_DEFAULTS.detectionCooldownMinSeconds)
    expect(streaming.motionCooldownSeconds).toBeLessThanOrEqual(API_DEFAULTS.detectionCooldownMaxSeconds)
    expect(streaming.soundCooldownSeconds).toBeGreaterThanOrEqual(API_DEFAULTS.detectionCooldownMinSeconds)
    expect(streaming.soundCooldownSeconds).toBeLessThanOrEqual(API_DEFAULTS.detectionCooldownMaxSeconds)

    // Motion/sound slider bounds match StreamDefaults MOTION_SENSITIVITY_
    // MIN..MAX, MOTION_PRE_ROLL_MIN_SECONDS..MAX_SECONDS, MOTION_POST_ROLL_
    // MIN_SECONDS..MAX_SECONDS and SOUND_THRESHOLD_MIN..MAX exactly.
    expect(API_DEFAULTS.motionSensitivityMinPercent).toBe(1)
    expect(API_DEFAULTS.motionSensitivityMaxPercent).toBe(100)
    expect(streaming.motionSensitivityPercent).toBeGreaterThanOrEqual(API_DEFAULTS.motionSensitivityMinPercent)
    expect(streaming.motionSensitivityPercent).toBeLessThanOrEqual(API_DEFAULTS.motionSensitivityMaxPercent)

    expect(API_DEFAULTS.motionPreRollMinSeconds).toBe(0)
    expect(API_DEFAULTS.motionPreRollMaxSeconds).toBe(15)
    expect(streaming.motionPreRollSeconds).toBeGreaterThanOrEqual(API_DEFAULTS.motionPreRollMinSeconds)
    expect(streaming.motionPreRollSeconds).toBeLessThanOrEqual(API_DEFAULTS.motionPreRollMaxSeconds)

    expect(API_DEFAULTS.motionPostRollMinSeconds).toBe(0)
    expect(API_DEFAULTS.motionPostRollMaxSeconds).toBe(120)
    expect(streaming.motionPostRollSeconds).toBeGreaterThanOrEqual(API_DEFAULTS.motionPostRollMinSeconds)
    expect(streaming.motionPostRollSeconds).toBeLessThanOrEqual(API_DEFAULTS.motionPostRollMaxSeconds)

    expect(API_DEFAULTS.soundThresholdMinPercent).toBe(1)
    expect(API_DEFAULTS.soundThresholdMaxPercent).toBe(100)
    expect(streaming.soundThresholdPercent).toBeGreaterThanOrEqual(API_DEFAULTS.soundThresholdMinPercent)
    expect(streaming.soundThresholdPercent).toBeLessThanOrEqual(API_DEFAULTS.soundThresholdMaxPercent)

    // MQTT broker-port bounds match StreamDefaults MQTT_PORT_MIN..MAX exactly.
    expect(API_DEFAULTS.mqttBrokerPortMin).toBe(1)
    expect(API_DEFAULTS.mqttBrokerPortMax).toBe(65535)
    expect(streaming.mqttBrokerPort).toBeGreaterThanOrEqual(API_DEFAULTS.mqttBrokerPortMin)
    expect(streaming.mqttBrokerPort).toBeLessThanOrEqual(API_DEFAULTS.mqttBrokerPortMax)

    // Masking pixelate/blur bounds match OverlaySettings.MaskingZone
    // PIXELATE_SIZE_MIN..MAX / BLUR_RADIUS_MIN..MAX exactly.
    expect(API_DEFAULTS.maskingPixelateSizeMin).toBe(4)
    expect(API_DEFAULTS.maskingPixelateSizeMax).toBe(64)
    expect(API_DEFAULTS.maskingBlurRadiusMin).toBe(1)
    expect(API_DEFAULTS.maskingBlurRadiusMax).toBe(50)

    // Interval-capture bounds match IntervalCapturePolicy
    // MIN_INTERVAL_SECONDS..MAX_INTERVAL_SECONDS and the
    // TOTAL_CAPTURES_MAX slider span (1..1000, as CaptureScreen offers it).
    expect(API_DEFAULTS.intervalCaptureIntervalMinSeconds).toBe(1)
    expect(API_DEFAULTS.intervalCaptureIntervalMaxSeconds).toBe(3600)
    expect(API_DEFAULTS.intervalCaptureTotalCapturesMin).toBe(1)
    expect(API_DEFAULTS.intervalCaptureTotalCapturesMax).toBe(1000)

    // Manual-recording bounds match RecordingConfig MAX_DURATION_SECONDS /
    // MAX_REPEAT_SECONDS (3600 each, offered from the 0 unbounded/none
    // sentinel).
    expect(API_DEFAULTS.recordingDurationMinSeconds).toBe(0)
    expect(API_DEFAULTS.recordingDurationMaxSeconds).toBe(3600)
    expect(API_DEFAULTS.recordingRepeatIntervalMinSeconds).toBe(0)
    expect(API_DEFAULTS.recordingRepeatIntervalMaxSeconds).toBe(3600)

    // Declared web subsets — NOT Kotlin equality. Focus distance, colour
    // temperature and the overlay sliders deliberately offer narrower spans
    // than Kotlin's CameraSettings (FOCUS_DISTANCE_MAX 20;
    // COLOR_TEMPERATURE 1000..15000) and OverlaySettings (FONT_SIZE 8..120,
    // PADDING 0..48, LINE_HEIGHT 0..32) bounds. Pinned here as the declared
    // web values, inside those Kotlin spans (see defaults.ts).
    expect(API_DEFAULTS.cameraFocusDistanceMin).toBe(0)
    expect(API_DEFAULTS.cameraFocusDistanceMax).toBe(10)
    expect(API_DEFAULTS.cameraFocusDistanceMax).toBeLessThan(20)
    expect(camera.focusDistance).toBeGreaterThanOrEqual(API_DEFAULTS.cameraFocusDistanceMin)
    expect(camera.focusDistance).toBeLessThanOrEqual(API_DEFAULTS.cameraFocusDistanceMax)

    expect(API_DEFAULTS.cameraColorTemperatureMin).toBe(2000)
    expect(API_DEFAULTS.cameraColorTemperatureMax).toBe(9000)
    expect(API_DEFAULTS.cameraColorTemperatureMin).toBeGreaterThan(1000)
    expect(API_DEFAULTS.cameraColorTemperatureMax).toBeLessThan(15000)
    expect(camera.colorTemperature).toBeGreaterThanOrEqual(API_DEFAULTS.cameraColorTemperatureMin)
    expect(camera.colorTemperature).toBeLessThanOrEqual(API_DEFAULTS.cameraColorTemperatureMax)

    expect(API_DEFAULTS.overlayFontSizeMin).toBe(8)
    expect(API_DEFAULTS.overlayFontSizeMax).toBe(72)
    expect(API_DEFAULTS.overlayFontSizeMax).toBeLessThan(120)
    expect(API_DEFAULTS.overlayPaddingMin).toBe(0)
    expect(API_DEFAULTS.overlayPaddingMax).toBe(32)
    expect(API_DEFAULTS.overlayPaddingMax).toBeLessThan(48)
    expect(API_DEFAULTS.overlayLineHeightMin).toBe(0)
    expect(API_DEFAULTS.overlayLineHeightMax).toBe(20)
    expect(API_DEFAULTS.overlayLineHeightMax).toBeLessThan(32)
    expect(streaming.overlayFontSize).toBeGreaterThanOrEqual(API_DEFAULTS.overlayFontSizeMin)
    expect(streaming.overlayFontSize).toBeLessThanOrEqual(API_DEFAULTS.overlayFontSizeMax)
    expect(streaming.overlayPadding).toBeGreaterThanOrEqual(API_DEFAULTS.overlayPaddingMin)
    expect(streaming.overlayPadding).toBeLessThanOrEqual(API_DEFAULTS.overlayPaddingMax)
    expect(streaming.overlayLineHeight).toBeGreaterThanOrEqual(API_DEFAULTS.overlayLineHeightMin)
    expect(streaming.overlayLineHeight).toBeLessThanOrEqual(API_DEFAULTS.overlayLineHeightMax)
  })
})
