/**
 * The dashboard's API types: re-exports of the generated wire types
 * (src/api/generated/wire.ts, emitted by `npm run gen` from
 * contract/openapi.json — the document the device derives from its own DTOs
 * and route table), under the names this codebase has always used. The
 * generated interfaces are the one declaration; this file only renames
 * them (the server's `Dto`-suffixed names read awkwardly in dashboard code)
 * and keeps the pieces a generator cannot know:
 *
 *  - [StreamAuthSettings]: the write-only auth fields the client composes
 *    into a settings PUT by hand (see its note);
 *  - [SystemRestartResponse]'s `step`: a field the dashboard synthesizes
 *    locally for its soft-restart poll window — the device never sends it;
 *  - the option lists and label maps below ([RESOLUTION_LABELS],
 *    [FRAME_RATE_OPTIONS], [SCENE_MODE_OPTIONS], [OUTPUT_ROTATION_OPTIONS])
 *    and the client-only [GalleryFilter] union.
 *
 * Optionality mirrors the wire: a property is optional when the device may
 * omit it (nullable in Kotlin) plus the generator's explicit WEB_OPTIONAL
 * list for fields older firmware omits. See CONTEXT.md "Wire Shape".
 */

// ── vocabularies, under their generated names ──
export type {
  AuditActorKind,
  AutomationCatchUp,
  AutomationIconVocabulary,
  AutomationMissedRunPolicy,
  AutomationParamKind,
  BackupTarget,
  DetectionEventType,
  FlashMode,
  FocusMode,
  HdrMode,
  LensKind,
  MaskingType,
  MlModelState,
  NightVisionMode,
  OutputRotation,
  OverlayPosition,
  PhotoAspectRatio,
  PhotoResolution,
  RecordingMarkerStatus,
  RecordingQuality,
  RecordingTimingQuality,
  RecordingTrigger,
  Resolution,
  RtspInputFormat,
  RtspResolution,
  RtspVideoCodec,
  SessionRole,
  ThermalState,
  WhiteBalance,
} from './api/generated/wire'

// ── interfaces whose generated names already match ──
export type {
  AckEventsRequestDto,
  AutomationCatalogActionDto,
  AutomationCatalogConditionDto,
  AutomationCatalogParamDto,
  AutomationCatalogTriggerDto,
  AutomationLimitsDto,
  AutomationTestArmRequestDto,
  AutomationTestResponseDto,
  CameraResetResponse,
  IntervalCaptureConfig,
  RecordingConfig,
  RecordingStartResponse,
  WebUiColumnDto,
} from './api/generated/wire'

// ── interfaces under the dashboard's names ──
export type {
  AuditEntryDto as AuditEntry,
  AuditLogResponseDto as AuditLogResponse,
  AuthConfigDto as AuthConfig,
  AutomationActionSpec as AutomationActionDto,
  AutomationConditionSpec as AutomationConditionDto,
  CameraSettingsDto as CameraSettings,
  ClientConnectionDetailDto as ClientConnectionDetail,
  ConnectionQualityStatusDto as ConnectionQualityStatus,
  CrashRelaunchTelemetryDto as CrashRelaunchTelemetry,
  DailyCountDto as DailyCount,
  DetectionEventClipDto as DetectionEventClip,
  DetectionEventDto as DetectionEvent,
  DetectionEventFilterDto as DetectionEventFilter,
  DetectionEventMutationResponseDto as DetectionEventMutationResponse,
  DetectionEventsResponseDto as DetectionEventsResponse,
  DetectionStatsResponseDto as DetectionStats,
  DetectionTestResponseDto as DetectionTestResponse,
  EncodedStreamStatusDto as EncodedStreamStatus,
  GalleryItemDto as GalleryItem,
  GalleryResponseDto as GalleryResponse,
  HeartbeatTelemetryDto as HeartbeatTelemetry,
  IntervalCaptureStatusDto as IntervalCaptureStatus,
  LabeledCountDto as LabeledCount,
  MotionBoxDto as MotionBox,
  MotionCaptureResponseDto as MotionCaptureResponse,
  MotionCountersDto as MotionCounters,
  MotionDetectionDto as MotionDetection,
  RangeDto as ControlRange,
  RecordingFailureDto as RecordingFailure,
  RecordingSessionsResponseDto as RecordingSessionsResponse,
  RecordingMarkerDto as RecordingTimelineMarker,
  RecordingStatusDto as RecordingStatus,
  RtspClientDto as RtspClient,
  StorageInfoDto as StorageInfo,
  StreamClientsResponseDto as StreamClients,
  SuppressedEpisodeDto as SuppressedEpisode,
  SuppressedEpisodesResponseDto as SuppressedEpisodesResponse,
  SuppressedSnapshotResponseDto as SuppressedSnapshotResponse,
  ZonePointDto as ZonePoint,
  ZonePolygonDto as ZonePolygon,
} from './api/generated/wire'

import type {
  AdaptiveBitrateStatusDto,
  AutomationRule,
  AutomationStateDto as WireAutomationStateDto,
  AutomationUpdateRequestDto as WireAutomationUpdateRequestDto,
  BatteryDetailDto,
  ConnectionQualityStatusDto,
  CrashRelaunchTelemetryDto,
  EncodedStreamStatusDto,
  HeartbeatTelemetryDto,
  LensDto,
  LensKind,
  LensesResponseDto,
  MaskingZoneDto,
  MotionLiveDto,
  MotionZoneDto,
  OutputRotation,
  RangeDto,
  RecordingSessionDto,
  Resolution,
  SettingsExportDto,
  SettingsResponseDto,
  StreamingSettingsDto,
  StatusResponseDto,
  SystemInfoResponseDto,
  WebUiLayoutDto as WireWebUiLayoutDto,
  WebUiLayoutPresetDto as WireWebUiLayoutPresetDto,
  WebUiSectionPlacementDto as WireWebUiSectionPlacementDto,
  SystemRestartResponse as WireSystemRestartResponse,
  WatchdogStatusDto,
  WhepStreamStatusDto,
  ZonePolygonDto,
} from './api/generated/wire'

// ── hand-tightened aliases ──
//
// A few of the dashboard's pre-existing type readings are stricter than the
// generated optionality — a required-with-null where the wire type is
// optional-with-null (the key rides every answer the dashboard serves), an
// optional-without-null where the generated type admits null, a closed
// union where the document carries a plain string. Those readings are the
// contract ~208 importers were written against, so they are kept here as
// intersections over the generated shapes: the generated type stays the
// source for keys and defaults, and each tightening names the hand field
// it restores. (The reverse direction — fields the hand types tolerated
// absent on older firmware — lives in the generator's WEB_OPTIONAL list,
// not here.) src/contract.test.ts pins the tightened key sets against the
// fixtures, so a tightening cannot drift from the wire keys.

/** A persisted rule's id: GET answers always carry the minted one. */
export type AutomationRuleDto = Omit<AutomationRule, 'id'> & { id: string }

/** The automation state with its rules under the dashboard's rule name. */
export type AutomationStateDto = Omit<WireAutomationStateDto, 'rules'> & { rules: AutomationRuleDto[] }

/** The automation PUT body, rules under the dashboard's rule name. */
export type AutomationUpdateRequestDto = Omit<WireAutomationUpdateRequestDto, 'rules'> & { rules: AutomationRuleDto[] }

/** A masking zone: sub-regions are absent-or-list, never null. */
export type MaskingZone = Omit<MaskingZoneDto, 'polygons'> & { polygons?: ZonePolygonDto[] }

/** A motion zone: sub-regions are absent-or-list, never null. */
export type MotionZone = Omit<MotionZoneDto, 'polygons'> & { polygons?: ZonePolygonDto[] }

/** A lens: `kind` is absent-or-role, never null. */
export type LensInfo = Omit<LensDto, 'kind'> & { kind?: LensKind }

/**
 * GET /api/status: the optional blocks are absent-or-present (never null),
 * and the illuminance pair always rides the key (null = no sample/answer).
 */
export type DeviceStatus = Omit<
  StatusResponseDto,
  | 'lensId' | 'lensLabel' | 'illuminanceLux' | 'lightSensorAvailable'
  | 'zoomRange' | 'exposureCompensationRange' | 'isoRange'
  | 'adaptiveBitrate' | 'connectionQuality' | 'watchdog' | 'encodedStream' | 'whepStream'
> & {
  lensId?: string
  lensLabel?: string
  illuminanceLux: number | null
  lightSensorAvailable: boolean | null
  zoomRange?: RangeDto
  exposureCompensationRange?: RangeDto
  isoRange?: RangeDto
  adaptiveBitrate?: AdaptiveBitrateStatusDto
  connectionQuality?: ConnectionQualityStatusDto
  watchdog?: WatchdogStatusDto
  encodedStream?: EncodedStreamStatusDto
  whepStream?: WhepStreamStatus
}

/** The WHEP lane block: measured facts are absent-or-value, never null. */
export type WhepStreamStatus = Omit<
  WhepStreamStatusDto,
  'codec' | 'width' | 'height' | 'roundTripTimeMs' | 'packetLossPercent' | 'qualityLevel'
> & {
  codec?: string
  width?: number
  height?: number
  roundTripTimeMs?: number
  packetLossPercent?: number
  qualityLevel?: string
}

/** The motion-live sample: grid facts are absent-or-value, never null. */
export type MotionLive = Omit<
  MotionLiveDto,
  'cols' | 'rows' | 'changed' | 'changedCells' | 'threshold' | 'minAreaCells' | 'hit' | 'active'
> & {
  cols?: number
  rows?: number
  changed?: string
  changedCells?: number
  threshold?: number
  minAreaCells?: number
  hit?: boolean
  active?: boolean
}

/** The battery block: charge facts are absent-or-value, never null. */
export type BatteryDetail = Omit<
  BatteryDetailDto,
  'batteryChargeCounterMah' | 'batteryCurrentMicroAmps' | 'batteryCycleCount'
> & {
  batteryChargeCounterMah?: number
  batteryCurrentMicroAmps?: number
  batteryCycleCount?: number
}

/** GET /api/system: telemetry blocks are absent-or-present, never null. */
export type SystemInfo = Omit<SystemInfoResponseDto, 'battery' | 'crashRelaunch' | 'heartbeat'> & {
  battery: BatteryDetail
  crashRelaunch?: CrashRelaunchTelemetryDto
  heartbeat?: HeartbeatTelemetryDto
}

/** A recording session: `mediaId` always rides the key (null = unlinked). */
export type RecordingSession = Omit<RecordingSessionDto, 'mediaId'> & { mediaId: string | null }

/** The export envelope: `settings` always rides the key (null = no document). */
export type SettingsExport = Omit<SettingsExportDto, 'settings'> & { settings: AllSettings | null }

/** The settings sections with their zone lists under the dashboard's zone names. */
export type StreamingSettings = Omit<StreamingSettingsDto, 'maskingZones' | 'motionZones'> & {
  maskingZones: MaskingZone[]
  motionZones: MotionZone[]
}

/** GET /api/settings: the streaming section under the dashboard's name. */
export type AllSettings = Omit<SettingsResponseDto, 'streaming'> & { streaming: StreamingSettings }

/** GET /api/camera/lenses: the lens list under the dashboard's lens name. */
export type LensesResponse = Omit<LensesResponseDto, 'lenses'> & { lenses: LensInfo[] }

/** A layout placement: `kind` is the closed builtin/custom pair. */
export type WebUiSectionPlacementDto = Omit<WireWebUiSectionPlacementDto, 'kind'> & {
  kind: 'builtin' | 'custom'
}

/** A saved layout preset, its placements under the dashboard's placement name. */
export type WebUiLayoutPresetDto = Omit<WireWebUiLayoutPresetDto, 'sections'> & {
  sections: WebUiSectionPlacementDto[]
}

/** The layout document, its placements and presets under the dashboard's names. */
export type WebUiLayoutDto = Omit<WireWebUiLayoutDto, 'sections' | 'presets'> & {
  sections: WebUiSectionPlacementDto[]
  presets: WebUiLayoutPresetDto[]
}


/**
 * POST /api/system/restart's answer, plus the dashboard's own synthesized
 * `step`: the soft-restart poll window names the failed ladder step locally
 * ("rebindCamera", "startServer") — the device never sends the key (the
 * document's `neverSent` set in WireShape keeps it out), so it stays a
 * web-side addition on the generated shape. See the generated
 * SystemRestartResponse for the device-sent fields.
 */
export type SystemRestartResponse = WireSystemRestartResponse & {
  /** The locally synthesized failed ladder step; absent on device answers. */
  step?: string
}

// Stream auth contract: the web client sends the password as PLAINTEXT over
// the wire (e.g. POST /api/auth/login {username, password}); the server never
// stores or returns it — at rest it keeps only passwordHash and an RTSP
// digest HA1, and verifies logins against the hash.
//
// API token contract (same write-only pattern): the dashboard generates a
// random token client-side and sends it ONCE as the write-only `apiToken`
// field of StreamingSettings; the server stores only its SHA-256 hex hash and
// never returns the token or the hash — responses carry `apiTokenEnabled` and
// `apiTokenConfigured` instead. The token authorizes GET/HEAD requests and
// POST on the server's fixed write allow-list (stream/recording start-stop,
// photo capture, siren/torch deterrence — never /api/auth/*) via
// `Authorization: Bearer` or `X-Api-Token`.

/**
 * The stream-auth fields a settings PUT composes by hand: the client merges
 * these over the generated StreamingSettings shape when saving (the
 * dashboard's auth section edits them separately from the streaming
 * sections). Write-mostly: `password` travels only toward the device.
 */
export interface StreamAuthSettings {
  enabled: boolean
  username: string
  password: string
}

// The output-orientation correction for a mounted phone (issue #6) —
// clockwise degrees applied to every output (streams, snapshots, recordings).
// The generated OutputRotation vocabulary is the value set; this is its
// offered option list, a presentation choice no generator knows.
export const OUTPUT_ROTATION_OPTIONS: OutputRotation[] = [0, 90, 180, 270]

export const RESOLUTION_LABELS: Record<Resolution, string> = {
  SD_480P: '480p (720x480)',
  HD_720P: '720p (1280x720)',
  FHD_1080P: '1080p (1920x1080)',
  QHD_1440P: '1440p (2560x1440)',
  UHD_4K: '4K (3840x2160)',
}

/** The frame-rate select's offered values (a presentation subset of the wire's 1..120 span). */
export const FRAME_RATE_OPTIONS = [15, 24, 25, 30, 60]

export const SCENE_MODE_OPTIONS = [
  { value: '', label: 'Auto' },
  { value: 'ACTION', label: 'Action' },
  { value: 'BARCODE', label: 'Barcode' },
  { value: 'BEACH', label: 'Beach' },
  { value: 'CANDLELIGHT', label: 'Candlelight' },
  { value: 'FACE_PRIORITY', label: 'Face Priority' },
  { value: 'FACE_PRIORITY_LOW_LIGHT', label: 'Face Priority (Low Light)' },
  { value: 'FIREWORKS', label: 'Fireworks' },
  { value: 'HDR', label: 'HDR' },
  { value: 'HIGH_SPEED_VIDEO', label: 'High Speed Video' },
  { value: 'LANDSCAPE', label: 'Landscape' },
  { value: 'NIGHT', label: 'Night' },
  { value: 'NIGHT_PORTRAIT', label: 'Night Portrait' },
  { value: 'PARTY', label: 'Party' },
  { value: 'PORTRAIT', label: 'Portrait' },
  { value: 'SNOW', label: 'Snow' },
  { value: 'SPORTS', label: 'Sports' },
  { value: 'STEADYPHOTO', label: 'Steady Photo' },
  { value: 'SUNSET', label: 'Sunset' },
  { value: 'THEATRE', label: 'Theatre' },
]

/** The gallery page's client-side filter (the wire's CaptureType has no 'ALL'). */
export type GalleryFilter = 'ALL' | 'PHOTO' | 'VIDEO'
