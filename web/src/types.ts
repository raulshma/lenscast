export type FocusMode = 'AUTO' | 'MANUAL' | 'MACRO' | 'CONTINUOUS_PICTURE' | 'CONTINUOUS_VIDEO'
export type WhiteBalance = 'AUTO' | 'DAYLIGHT' | 'CLOUDY' | 'INDOOR' | 'FLUORESCENT' | 'MANUAL'
export type Resolution = 'SD_480P' | 'HD_720P' | 'FHD_1080P' | 'QHD_1440P' | 'UHD_4K'
export type HdrMode = 'OFF' | 'ON' | 'AUTO'
export type NightVisionMode = 'OFF' | 'AUTO' | 'ON'
export type ThermalState = 'NORMAL' | 'LIGHT' | 'MODERATE' | 'SEVERE' | 'CRITICAL'
export type FlashMode = 'ON' | 'OFF' | 'AUTO'
export type RecordingQuality = 'HIGH' | 'MEDIUM' | 'LOW'
export type OverlayPosition = 'TOP_LEFT' | 'TOP_RIGHT' | 'BOTTOM_LEFT' | 'BOTTOM_RIGHT'
export type MaskingType = 'BLACKOUT' | 'PIXELATE' | 'BLUR'
export type RtspInputFormat = 'AUTO' | 'NV21' | 'NV12' | 'I420'
/** The RTSP output resolution wire names, mirroring the server's RtspResolution mapper. */
export type RtspResolution = '480p' | '720p' | '720p43' | '1080p' | '1080p43'

/** The RTSP output codec wire names, mirroring the server's RtspVideoCodec mapper. */
export type RtspVideoCodec = 'h264' | 'h265'

/** Still photo capture resolution mode (`PhotoResolution`). */
export type PhotoResolution = 'MAX' | 'MATCH_STREAM'

/** Still photo frame aspect ratio (`PhotoAspectRatio`). */
export type PhotoAspectRatio = 'R16_9' | 'R4_3'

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

export interface StreamAuthSettings {
  enabled: boolean
  username: string
  password: string
}

/** One vertex of a zone sub-region ring, normalized 0..1 from the picture's top-left corner. */
export interface ZonePoint {
  x: number
  y: number
}

/** One disconnected sub-region of a main zone: an ordered polygon ring (issue #36). */
export interface ZonePolygon {
  id: string
  points: ZonePoint[]
}

export interface MaskingZone {
  id: string
  label: string
  enabled: boolean
  type: MaskingType
  /** Legacy rectangle mirror: the first sub-region's bounds. */
  x: number
  y: number
  width: number
  height: number
  pixelateSize: number
  blurRadius: number
  /** Sub-region rings; absent on a legacy payload (the rectangle fields then describe the one sub-region). */
  polygons?: ZonePolygon[]
  /** The editor's paint for this main zone (`#rrggbb`); blank on zones saved before colours were stored. */
  color?: string
}

export interface MotionZone {
  id: string
  label: string
  enabled: boolean
  /** Legacy rectangle mirror: the first sub-region's bounds. */
  x: number
  y: number
  width: number
  height: number
  /** Sub-region rings; absent on a legacy payload (the rectangle fields then describe the one sub-region). */
  polygons?: ZonePolygon[]
  /** The editor's paint for this main zone (`#rrggbb`); blank on zones saved before colours were stored. */
  color?: string
}

export interface CameraSettings {
  exposureCompensation: number
  iso: number | null
  exposureTime: number | null
  focusMode: FocusMode
  focusDistance: number | null
  whiteBalance: WhiteBalance
  colorTemperature: number | null
  zoomRatio: number
  frameRate: number
  resolution: Resolution
  stabilization: boolean
  hdrMode: HdrMode
  sceneMode: string | null
  nightVisionMode: NightVisionMode
  outputRotation: OutputRotation
  orientationLocked: boolean
}

// The output-orientation correction for a mounted phone (issue #6) —
// clockwise degrees applied to every output (streams, snapshots, recordings).
export type OutputRotation = 0 | 90 | 180 | 270

export const OUTPUT_ROTATION_OPTIONS: OutputRotation[] = [0, 90, 180, 270]

// The backup destinations, matching the server's BackupTargetPolicy wire names.
export type BackupTarget = 'webdav' | 'telegram'

export interface StreamingSettings {
  port: number
  webStreamingEnabled: boolean
  jpegQuality: number
  showPreview: boolean
  streamAudioEnabled: boolean
  streamAudioBitrateKbps: number
  streamAudioChannels: number
  streamAudioEchoCancellation: boolean
  recordingAudioEnabled: boolean
  rtspEnabled: boolean
  /** The RTSP listener's own TLS setting (rtsps://), independent of httpsEnabled. */
  rtspTlsEnabled: boolean
  /** Advertise Basic instead of Digest for clients that cannot complete the Digest handshake. */
  rtspBasicAuthCompat: boolean
  rtspPort: number
  rtspInputFormat: RtspInputFormat
  rtspResolution: RtspResolution
  /** RTSP output codec: 'h264' (default, full HLS/WebCodecs compatibility) or 'h265'. */
  rtspVideoCodec: RtspVideoCodec
  /**
   * The RTMP push output (publish to an RTMP/RTMPS server). The server
   * judges the push URL (scheme, host, H.264 codec) at start time, not on
   * save.
   */
  rtmpEnabled: boolean
  /**
   * The push target: `rtmp(s)://[user:pass@]host[:port]/app/streamKey`.
   * Write-only, like whipToken: the URL embeds the stream key, so PUT
   * carries it and responses are blank (an empty PUT keeps the stored one).
   */
  rtmpUrl: string
  /**
   * The WHIP push output (WebRTC-HTTP egress, RFC 9725). The endpoint
   * round-trips over the Web API and carries no embedded secret; the
   * bearer token rides whipToken.
   */
  whipEnabled: boolean
  /** The WHIP endpoint: `http(s)://[user:pass@]host[:port]/endpoint`. */
  whipUrl: string
  /** Write-only, like mqttPassword: PUT carries it, responses are blank. */
  whipToken: string
  /**
   * The one STUN server for one-shot ICE gathering (`host[:port]`); blank
   * means no iceServers — host candidates only, i.e. LAN-only reachability.
   */
  whipStunServer: string
  /**
   * The SRT push output (publish MPEG-TS over SRT to an `srt://` listener).
   * H.264 only; the server judges the URL at start time.
   */
  srtEnabled: boolean
  /**
   * The SRT push target: `srt://[user:pass@]host[:port][?streamid=…]`.
   * Write-only, like rtmpUrl: the userinfo and stream id are credentials,
   * so PUT carries it and responses are blank (an empty PUT keeps the
   * stored one).
   */
  srtUrl: string
  adaptiveBitrateEnabled: boolean
  /**
   * The adaptive ENCODED-video bitrate: measured encoded-sink throughput
   * (RTSP/WS/HLS) + thermal scale the encoder's live target within its
   * configured bounds. Off by default like adaptiveBitrateEnabled.
   */
  adaptiveEncodedBitrateEnabled: boolean
  /** The RTSP low-res sub-stream (rtsp://…/sub) for NVR detect roles; a second encode, off by default. */
  rtspSubStreamEnabled: boolean
  /** The HLS DVR window in segments: 0 = sliding live playlist, >0 = EVENT with seekable history (~2s per segment). */
  hlsDvrSegments: number
  overlayEnabled: boolean
  showTimestamp: boolean
  timestampFormat: string
  showBranding: boolean
  brandingText: string
  showStatus: boolean
  showIlluminance: boolean
  showCustomText: boolean
  customText: string
  overlayPosition: OverlayPosition
  overlayFontSize: number
  overlayTextColor: string
  overlayBackgroundColor: string
  overlayPadding: number
  overlayLineHeight: number
  maskingEnabled: boolean
  maskingZones: MaskingZone[]
  watchdogEnabled: boolean
  /** MJPEG stale-client reap (issue #38): terminate viewer streams parked on a dead frame source. */
  mjpegStaleReapEnabled: boolean
  watchdogMaxRetries: number
  watchdogCheckIntervalSeconds: number
  /**
   * Opt-in, default off: after a process death or reboot lands the app back
   * in the server-only state, the phone posts a full-screen-intent prompt
   * (a content-tap heads-up when the FSI permission is revoked) that
   * restarts the journal-recorded outputs while visible — the only
   * unattended path that restores the camera. Off by default because it
   * lights the screen.
   */
  fsiCameraResumeEnabled: boolean
  mdnsEnabled: boolean
  motionDetectionEnabled: boolean
  motionSensitivityPercent: number
  motionZones: MotionZone[]
  motionRecordingEnabled: boolean
  motionPreRollSeconds: number
  motionPostRollSeconds: number
  motionArmScheduleEnabled: boolean
  motionArmStartMinute: number
  motionArmEndMinute: number
  /**
   * The arm schedule's day-of-week mask: bit 0 = Monday … bit 6 = Sunday
   * (127 = every day, the default — the schedule stays time-of-day-only
   * unless a day is explicitly cleared).
   */
  motionArmDaysMask: number
  soundDetectionEnabled: boolean
  soundThresholdPercent: number
  /** Sound trigger threshold rides a tracked ambient noise floor (adaptive). */
  soundAdaptiveNoiseFloor: boolean
  /** Sound events start a bounded clip (the motion post-roll duration). */
  soundRecordingEnabled: boolean
  /** Minimum seconds between two motion events. */
  motionCooldownSeconds: number
  /** Minimum seconds between two sound events. */
  soundCooldownSeconds: number
  /** YAMNet sound classification on top of sound detection: annotate-only labels ride sound events. */
  soundClassificationEnabled: boolean
  /** Minimum YAMNet confidence percent for a window's top label to count. */
  soundClassificationConfidencePercent: number
  /** The user-narrowed YAMNet allow-list (exact AudioSet class names). */
  soundClassificationAllowedClasses: string[]
  /** YAMNet class triggers: a chosen class at/above the confidence floor fires an event of its own. */
  soundTriggerEnabled: boolean
  /** The chosen sound-trigger class set (exact AudioSet names; empty list means the curated default). */
  soundTriggerClasses: string[]
  webhookEnabled: boolean
  webhookUrl: string
  /** Custom POST headers as a JSON `{"Name": "value"}` map string. */
  webhookHeaders: string
  autoSiren: boolean
  autoTorch: boolean
  sirenDurationSeconds: number
  autoDeterrenceCooldownSeconds: number
  backupEnabled: boolean
  backupWifiOnly: boolean
  backupTarget: BackupTarget
  backupWebdavUrl: string
  backupWebdavUsername: string
  backupWebdavPassword: string
  telegramChatId: string
  /** Write-only, like backupWebdavPassword: PUT carries it, responses are blank. */
  telegramBotToken: string
  apiTokenEnabled: boolean
  /** True when a token hash is stored server-side; the secret never round-trips. */
  apiTokenConfigured: boolean
  /** Write-only plaintext token: hashed server-side on save, never returned. */
  apiToken: string
  httpsEnabled: boolean
  audioDeviceId: string
  detectionNotificationsEnabled: boolean
  /**
   * Quiet hours for local detection alerts: heads-up notifications are held
   * inside the window (webhook/MQTT keep firing). Defaults 22:00→07:00.
   */
  alertQuietHoursEnabled: boolean
  alertQuietHoursStartMinute: number
  alertQuietHoursEndMinute: number
  /**
   * The keep-awake hold behind the security-phone posture: while on, the
   * device CPU stays awake for the process's whole life, so the automation
   * engine keeps ticking with the screen locked. On by default — quitting
   * the app releases the hold with the process.
   */
  keepAwakeEnabled: boolean
  tamperDetectionEnabled: boolean
  mqttEnabled: boolean
  mqttBrokerHost: string
  mqttBrokerPort: number
  mqttUsername: string
  /** Write-only, like backupWebdavPassword: PUT carries it, responses are blank. */
  mqttPassword: string
  mqttTls: boolean
  mqttDiscoveryPrefix: string
  /**
   * MQTT telemetry (client events + periodic sensor readings: battery,
   * thermal, encoded bitrate, active clients) riding the alert publisher's
   * connection. Alerts and stream states are unaffected by this toggle.
   */
  mqttTelemetryEnabled: boolean
  /**
   * Web Push alerts to subscribed browsers (RFC 8291/8292): the master gate
   * on the phone's push dispatches. Subscriptions are browser-session state
   * through the /api/push routes, never part of this settings document.
   */
  pushEnabled: boolean
  /**
   * UnifiedPush alerts to paired receiver endpoints: an independent master
   * gate. Targets are managed through the /api/push/unifiedpush routes,
   * never part of this settings document.
   */
  unifiedPushEnabled: boolean
  /** Capture retention window in days; 0 keeps captures forever. */
  captureRetentionDays: number
  /** Detection-event retention window in days; 0 keeps events forever. */
  eventRetentionDays: number
  /** Detection-statistics retention window in days; 0 keeps the lifetime statistics forever. */
  statsRetentionDays: number
  /** The capture-history storage quota in MB (100 MB–32 GB); oldest captures age out past it. */
  storageQuotaMb: number
  /**
   * Opt-in media-at-rest encryption (AES-256-GCM per file, one Keystore key).
   * Migration-free by design: flipping it never touches existing media — every
   * reader sniffs the per-file header, so plaintext and encrypted captures
   * coexist.
   */
  mediaEncryptionEnabled: boolean
  /** ML object-detection gate on top of motion detection. */
  mlDetectionEnabled: boolean
  /** Minimum ML confidence percent for a detected object to count. */
  mlMinScorePercent: number
  /** ML gate class groups: which detected classes count toward an alert. */
  mlIncludePerson: boolean
  mlIncludePets: boolean
  mlIncludeVehicles: boolean
  /** Response-only: on-demand detection model state. */
  mlModelState: MlModelState
  /** Response-only: model download progress 0..1; -1 when none is running. */
  mlModelProgress: number
  /** Response-only: failure reason when mlModelState is "failed". */
  mlModelError: string
  /** Continuous NVR-style loop recording (chained bounded segments). */
  continuousRecording: boolean
  continuousSegmentMinutes: number
  /** ONVIF Profile S device endpoint + WS-Discovery responder. */
  onvifEnabled: boolean
  /**
   * Eco idle-fps mode: while off charger, thermal NORMAL, and no stream
   * consumer connected, the frame rate drops to the eco floor and live-audio
   * encoding pauses; the first client, charger, or thermal event restores.
   */
  ecoIdleFpsEnabled: boolean
  /** Still photo resolution mode: 'MAX' (full standard sensor) or 'MATCH_STREAM'. */
  photoResolution: PhotoResolution
  /** Still photo frame aspect ratio: 'R16_9' or 'R4_3'. */
  photoAspectRatio: PhotoAspectRatio
  /** Still photo JPEG encoder quality (60–100). */
  photoJpegQuality: number
  /** Prioritize still image quality over capture latency. */
  photoMaximizeQuality: boolean
  /** Capture DNG RAW alongside JPEG when supported by the bound camera. */
  rawCaptureEnabled: boolean
}

/** The DownloadedModelStore wire names the settings DTO carries for mlModelState. */
export type MlModelState = 'not_downloaded' | 'downloading' | 'ready' | 'failed'

export interface AllSettings {
  camera: CameraSettings
  streaming: StreamingSettings
}

/** The persisted inspector column geometry on GET/PUT/DELETE /api/ui/layout. */
export interface WebUiColumnDto {
  widthPx: number
  widthPreset: 'compact' | 'default' | 'wide' | 'custom'
  collapsed: boolean
}

/** One ordered built-in or custom section placement in a web UI layout. */
export interface WebUiSectionPlacementDto {
  id: string
  kind: 'builtin' | 'custom'
  sectionId: string
  visible: boolean
  collapsed: boolean
  hiddenItems: string[]
  customTitle: string | null
  items: string[]
}

/** A saved custom snapshot of the inspector column and section placements. */
export interface WebUiLayoutPresetDto {
  id: string
  name: string
  column: WebUiColumnDto
  sections: WebUiSectionPlacementDto[]
}

/** The versioned web UI layout document returned by /api/ui/layout. */
export interface WebUiLayoutDto {
  schemaVersion: number
  updatedAtMs: number
  activePresetId: string
  column: WebUiColumnDto
  sections: WebUiSectionPlacementDto[]
  presets: WebUiLayoutPresetDto[]
}

/** A device control range, min inclusive / max inclusive. */
export interface ControlRange {
  min: number
  max: number
}

export interface DeviceStatus {
  streaming: {
    isActive: boolean
    url: string
    webStreamingEnabled: boolean
    webStreamingActive: boolean
    clientCount: number
    audioEnabled: boolean
    audioUrl: string
    rtspEnabled: boolean
    rtspStreamingActive: boolean
    rtspUrl: string
    /** The RTMP push output; absent on older devices (pre-RTMP firmware). */
    rtmpEnabled?: boolean
    rtmpActive?: boolean
    rtmpStatus?: 'idle' | 'connecting' | 'connected' | 'error'
    rtmpError?: string | null
    /** The WHIP push output; absent on older devices (pre-WHIP firmware). */
    whipEnabled?: boolean
    whipActive?: boolean
    whipStatus?: 'idle' | 'connecting' | 'connected' | 'error'
    whipError?: string | null
    /** The SRT push output; absent on older devices (pre-SRT firmware). */
    srtEnabled?: boolean
    srtActive?: boolean
    srtStatus?: 'idle' | 'connecting' | 'connected' | 'error'
    srtError?: string | null
    /** The SRT push's measured round-trip time in ms (from full ACKs); absent while not connected. */
    srtRttMs?: number | null
    /** The live WHEP (WebRTC viewer) session count; absent on pre-WHEP firmware. */
    whepClients?: number
  }
  thermal: ThermalState
  battery: {
    level: number
    isCharging: boolean
    isPowerSaveMode: boolean
  }
  /** Latest ambient-light sample in lux; null while no reading is available. */
  illuminanceLux: number | null
  /**
   * Whether the device exposes an ambient-light sensor. Null = no answer yet
   * (older firmware omits the field) — never rendered as "no sensor"; only a
   * known false is that claim (lib/illuminance.ts is the one verdict).
   */
  lightSensorAvailable: boolean | null
  camera: string
  /** Live torch state, so dashboard toggles mirror the device. */
  torchOn: boolean
  /** Live siren state, so dashboard toggles mirror the device. */
  sirenActive: boolean
  /**
   * A live stream's camera bind is being denied because the device is locked —
   * the outputs run but no camera frames flow (the locked-mount start's
   * "on but black" state). Absent on older devices (pre-flag firmware); false
   * when the camera is delivering or nothing is streaming.
   */
  cameraBlockedByLock?: boolean
  /** The zoom ratio the camera is currently applying. */
  zoomRatio: number
  /** The selected lens; absent before the lens enumeration lands. */
  lensId?: string
  lensLabel?: string
  /** The device's live control ranges, so sliders stop hardcoding bounds. */
  zoomRange?: ControlRange
  exposureCompensationRange?: ControlRange
  isoRange?: ControlRange
  adaptiveBitrate?: {
    enabled: boolean
    qualityLevel: string
    currentQuality: number
    targetQuality: number
    currentFps: number
    targetFps: number
    estimatedBandwidthKbps: number
    minClientThroughputKbps: number
    activeClients: number
    adjustmentCount: number
  }
  connectionQuality?: ConnectionQualityStatus
  watchdog?: {
    enabled: boolean
    status: string
    consecutiveFailures: number
    totalRecoveries: number
    lastRecoveryTimestamp: number
    lastFailureReason: string | null
  }
  /** The encoded pipeline's effective target bitrate in bps (the adaptive encoded-bitrate ladder's current value). */
  encodedVideoBitrate?: number
  /**
   * The encoded lane's MEASURED stream status (issue #25): what the shared
   * encoder actually produced, measured over a sliding window at the encoder
   * output — bitrate/fps decay to 0 when it stalls. Presence IS the running
   * fact: the block is absent while no encoded stream runs. Absent on
   * pre-issue-25 firmware.
   */
  encodedStream?: EncodedStreamStatus
  /**
   * The WHEP (WebRTC preview) lane's MEASURED stream status (issue #25):
   * what libwebrtc actually sent to the viewers, summed over the live viewer
   * sessions — bitrate/fps over the same sliding window as `encodedStream`.
   * Independent of `encodedStream` (WHEP never crosses the shared encoder,
   * so both may be present at once). Presence means at least one viewer
   * session has reported — the block is absent while none has, and absent on
   * pre-issue-25 firmware.
   */
  whepStream?: WhepStreamStatus
  /** Whether the bound camera supports RAW+JPEG still capture. */
  rawCaptureSupported?: boolean
}

/**
 * The WHEP lane's measured-stream block: `measuredBitrateKbps`/`fps` are
 * window-measured at each viewer session's send side (never a drain-rate
 * artifact or an invented default). There is no configured target or
 * geometry to carry — libwebrtc negotiates per viewer — so `codec` (the
 * lowercase wire name, e.g. `vp8`/`h264`), `width` and `height` are what the
 * busiest viewer's session reported, and are omitted until a report resolved
 * them. The network facts (issue #41) — `roundTripTimeMs` and
 * `packetLossPercent` (packets lost over the last polls, of sent + lost) —
 * are that session's too, and `qualityLevel`
 * (`EXCELLENT`|`GOOD`|`FAIR`|`POOR`|`CRITICAL`) is the device's verdict over
 * the two; all three are omitted until a report measured them, and absent on
 * pre-issue-41 firmware.
 */
export interface WhepStreamStatus {
  measuredBitrateKbps: number
  fps: number
  codec?: string
  width?: number
  height?: number
  roundTripTimeMs?: number
  packetLossPercent?: number
  qualityLevel?: string
}

/**
 * The encoded lane's measured-stream block: `measuredBitrateKbps`/`fps` are
 * window-measured from the encoder output's production cadence (never a
 * drain-rate artifact or an invented default), while `targetBitrateKbps` is
 * the configured target the adaptive ladder drives. Presence is the running
 * fact — the device omits the whole block when nothing encodes.
 * `qualityLevel` (issue #41) is the encoded sinks' send-side verdict on the
 * MJPEG lane's ladder; absent on pre-issue-41 firmware.
 */
export interface EncodedStreamStatus {
  measuredBitrateKbps: number
  fps: number
  targetBitrateKbps: number
  codec: string
  width: number
  height: number
  qualityLevel?: string
}

/** One connected RTSP session, additive to the /api/stream/clients payload. */
export interface RtspClient {
  id: string
  remoteAddress: string
  connectedAtMs: number
  transport: string
  /** SETUPed media: 'video', 'audio', and/or the sub-stream's 'sub'. */
  media: string[]
  playing: boolean
  framesSent: number
}

/** GET /api/stream/clients — the viewer roster and every lane's count (issue #38). */
export interface StreamClients {
  httpClients: string[]
  httpCount: number
  rtspCount: number
  maxHttp: number
  rtspClients?: RtspClient[]
  /**
   * Each HTTP (MJPEG) viewer's address, by the id it is listed under (issue
   * #41). The device's HTTP server reports no port, so this is the bare
   * address — unlike the RTSP roster's `host:port`. Absent on older firmware;
   * a viewer the device has no address for is simply missing from it.
   */
  httpClientAddresses?: Record<string, string>
  /** The remaining lanes; absent on older firmware, whose badges withhold themselves. */
  whepCount?: number
  h264Count?: number
  hlsCount?: number
  rtmpCount?: number
  whipCount?: number
  srtCount?: number
}

export interface ClientConnectionDetail {
  framesSent: number
  bytesSent: number
  avgThroughputKbps: number
  lastFrameSizeBytes: number
  lastSendDurationMs: number
}

export interface ConnectionQualityStatus {
  qualityLevel: string
  estimatedBandwidthKbps: number
  avgThroughputKbps: number
  minThroughputKbps: number
  worstLatencyMs: number
  avgFrameSizeBytes: number
  totalBytesSent: number
  activeClients: number
  framesPerSecond: number
  clientDetails: Record<string, ClientConnectionDetail>
}

/**
 * Display role for a lens, from the backend's LensLabelKind — the chip label
 * is localized from this instead of the backend's English base label. Optional
 * so a stale cached dashboard against an older backend falls back to `label`.
 * ZOOM carries the relative magnification in `zoomRatio` (generic: 2x, 3.4x,
 * 10x — never a new enum value).
 */
export type LensKind =
  | 'FRONT'
  | 'BACK'
  | 'ULTRAWIDE'
  | 'WIDE'
  | 'ZOOM'
  | 'FOCAL_MM'
  | 'CAMERA_ID'

export interface LensInfo {
  index: number
  id: string
  label: string
  kind?: LensKind
  focalLength: number
  /** Relative magnification for ZOOM lenses; absent on pre-generic firmware. */
  zoomRatio?: number | null
  isFront: boolean
  selected: boolean
}

export interface LensesResponse {
  lenses: LensInfo[]
  selectedIndex: number
}

export const RESOLUTION_LABELS: Record<Resolution, string> = {
  SD_480P: '480p (720x480)',
  HD_720P: '720p (1280x720)',
  FHD_1080P: '1080p (1920x1080)',
  QHD_1440P: '1440p (2560x1440)',
  UHD_4K: '4K (3840x2160)',
}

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

export interface IntervalCaptureConfig {
  intervalSeconds: number
  totalCaptures: number
  flashMode: FlashMode
}

export interface RecordingConfig {
  durationSeconds: number
  repeatIntervalSeconds: number
  quality: RecordingQuality
  includeAudio: boolean
  startTimeMs?: number | null
}

export interface IntervalCaptureStatus {
  isRunning: boolean
  completedCaptures: number
}

export interface RecordingFailure {
  /** Failure category: `"start_failed"` | `"recording_error"` | `"start_dropped"`. */
  reason: string
  /** Optional diagnostic detail (`"foreground_start_refused"`, `"camera_bind_refused"`, `"launch_refused"`, or a CameraX error name). */
  detail?: string | null
  atMs: number
}

export interface RecordingStatus {
  isRecording: boolean
  elapsedSeconds: number
  isScheduled?: boolean
  scheduledStartTimeMs?: number | null
  lastFailure?: RecordingFailure | null
}

/**
 * POST /api/recording/start — a taken start is the bare `{"success":true}`
 * the route always answered; a refused one (issue #31) adds `success:false`
 * plus a machine-readable reason the dashboard maps to a localized message.
 * The device refuses a start it would have had to drop — over a live,
 * draining, or already-starting recording — where it used to answer success
 * for a recording that never existed.
 */
export interface RecordingStartResponse {
  success: boolean
  /** Machine-readable refusal reason ("recording_active", "recording_finalizing", "start_denied"); absent on success. */
  reason?: string
  /** Device-side fallback text for the refusal; the dashboard's localized message wins. */
  hint?: string
}

export type GalleryFilter = 'ALL' | 'PHOTO' | 'VIDEO'

export interface GalleryItem {
  id: string
  type: 'PHOTO' | 'VIDEO'
  fileName: string
  timestamp: number
  fileSizeBytes: number
  durationMs: number
  /** The user-marked favorite flag (app gallery star). */
  favorite: boolean
  thumbnailUrl: string
  /** Full-size media route — the viewer's source for photos. */
  url: string
  downloadUrl: string
}

export interface GalleryResponse {
  items: GalleryItem[]
  total: number
  page: number
  pageSize: number
  hasMore: boolean
}

export type DetectionEventType = 'motion' | 'sound' | 'tamper'

export interface DetectionEvent {
  id: string
  type: DetectionEventType
  source: string
  timestampMs: number
  snapshotJpegBase64?: string | null
  dispatchedActions: string[]
  /** Labels of the motion zones that fired; empty for whole-frame or non-motion events. */
  zones: string[]
  /** ML class labels (person, dog, car...) attached by the object-detection gate. */
  labels?: string[]
  /** MediaStore numeric id of the motion clip once its bounded recording finalized; absent until (or unless) linked. */
  clipMediaId?: number | null
  /** File name of the motion clip, linked together with clipMediaId. */
  clipFileName?: string | null
  /**
   * Every clip of the event, in order. A motion session that keeps going (or
   * resumes) records more than one clip, each listed here; the two fields
   * above keep naming the first one for older consumers.
   */
  clips?: DetectionEventClip[]
  /**
   * The photo the event's auto-capture saved, once it saved: the id of its
   * gallery entry — the gallery's own id space, which `/api/media/<id>` and
   * the gallery page resolve directly, unlike `clipMediaId` — and its file
   * name, linked together. Absent until it saved, and on events that took no
   * photo or predate the link.
   */
  photoId?: string | null
  /** File name of the event's photo, linked together with photoId. */
  photoFileName?: string | null
  /**
   * The dashboard deep link for the event: `#/gallery/<clipMediaId>` once a
   * clip is linked, else `#/events` — the same value push notifications and
   * the MQTT/webhook bodies carry.
   */
  url?: string | null
  /** Changed cells inside the zones when the episode opened; absent when the detector reported none. */
  changedCells?: number | null
  /** The luma distance a cell had to move to count as changed, as it was at the trigger. */
  threshold?: number | null
  /** How long the motion session ran, first motion to last; written when it closes. */
  durationMs?: number | null
  /** The most changed cells one sample had during the session. */
  peakChangedCells?: number | null
  /** How the object-detection gate ruled: a pass, a pass with no verdict (no model or no frame), or no gate at all. */
  gateOutcome?: 'passed' | 'no_verdict' | 'off' | null
  /** Why it ruled so: `first_frame` | `second_frame` | `recheck` on a pass; `model_unavailable` | `inference_failed` | `no_frame` | `busy` with no verdict. */
  gateReason?: string | null
  /** Every class the gate accepted, with its confidence. */
  labelScores?: Record<string, number> | null
}

/** What the detector and the gate have done since `sinceMs`; see DetectionStats. */
export interface MotionCounters {
  /** When the counting started: the app process's start, in wall-clock ms. */
  sinceMs: number
  /** Motion episodes the detector reported. */
  episodes: number
  /** Episodes the gate let through on a class at or above the floor. */
  gatePassed: number
  /** Episodes the gate suppressed: two frames with nothing allowed. */
  gateSuppressed: number
  /** Episodes that passed with no verdict — no model, a failed inference, no frame. */
  gateNoVerdict: number
  /** Motion sessions that opened: one event each. */
  sessions: number
  /** Samples that re-seeded both backgrounds because most of the grid changed at once. */
  rebaselines: number
}

/** One box the gate accepted on the scene. */
export interface MotionDetection {
  label: string
  score: number
  /** Where it sits in the upright picture, as fractions of its width and height from the top-left; absent when the model gave no box. */
  box?: MotionBox
}

export interface MotionBox {
  left: number
  top: number
  right: number
  bottom: number
}

/**
 * GET /api/detection/motion/live — the detector's latest sample, for the Live
 * overlay. `changed` is the changed cells bit-packed row-major from the
 * upright picture's top-left (MSB first, base64): a set bit is a changed cell.
 * `stale` is true when no sample landed in the last two seconds; then nothing
 * but `detections` is current.
 */
export interface MotionLive {
  stale: boolean
  cols?: number
  rows?: number
  changed?: string
  /** Changed cells inside the zones: the count an episode is judged by. */
  changedCells?: number
  /** The luma distance a cell had to move to count as changed. */
  threshold?: number
  /** Changed cells an episode needs at the current sensitivity. */
  minAreaCells?: number
  /** Whether this sample alone cleared the minimum area. */
  hit?: boolean
  /** Whether a motion episode is open. */
  active?: boolean
  detections: MotionDetection[]
}

/** One entry of the record of episodes the gate suppressed. */
export interface SuppressedEpisode {
  id: string
  timestampMs: number
  /** Every label the gate's last frame found, with its score — whatever the confidence floor. */
  labels: Record<string, number>
  zones: string[]
  /** Changed cells inside the zones when the episode opened; absent when the detector did not report them. */
  changedCells?: number
  threshold?: number
  /** GET route of the snapshot: `/api/detection/suppressed/{id}/snapshot`. */
  snapshotUrl: string
}

/** GET /api/detection/suppressed — the rolling record, newest first. */
export interface SuppressedEpisodesResponse {
  entries: SuppressedEpisode[]
  /** How many the record keeps at most. */
  cap: number
}

/** GET /api/detection/suppressed/{id}/snapshot — the entry's snapshot, or none. */
export interface SuppressedSnapshotResponse {
  snapshotJpegBase64?: string | null
}

/** One recorded clip attached to a detection event. */
export interface DetectionEventClip {
  clipMediaId: number
  clipFileName: string
}

export interface DetectionEventsResponse {
  events: DetectionEvent[]
  total: number
}

export interface DetectionTestResponse {
  success: boolean
  /** The alert sinks that actually dispatched the synthetic test alert. */
  dispatchedActions: string[]
}

/**
 * POST /api/detection/capture (+ /capture/stop): a start answers `started`
 * with its length limit; a stop answers `stopped` with the file that landed,
 * or `success` false and the reason no file did.
 */
export interface MotionCaptureResponse {
  success: boolean
  /** `started` (the capture is recording) or `stopped`. */
  state: 'started' | 'stopped'
  /** The capture's length limit in seconds; a start's answer. */
  seconds?: number
  /** Whether the file carries the raw Y plane under every grid. */
  rawPlanes: boolean
  /** The upright grid's shape and the sensor's turn to upright; a stopped capture's answer. */
  cols?: number
  rows?: number
  rotation?: number
  /** The file's name under the app's `cache/motion-capture/`. */
  fileName?: string
  samples?: number
  bytes?: number
  /** Frames that arrived faster than the writer took them; the file has a gap. */
  droppedSamples?: number
  /** Why there is no file; absent when one landed. */
  error?: string
}

/** GET /api/system — the read-only diagnostics snapshot for a headless phone. */
export interface SystemInfo {
  appVersion: string
  deviceModel: string
  deviceManufacturer: string
  androidVersion: string
  sdkInt: number
  /** Ms since the OS booted (elapsedRealtime). */
  osUptimeMs: number
  /** Ms since this process started; 0 when the platform cannot tell. */
  processUptimeMs: number
  battery: {
    level: number
    isCharging: boolean
    /** Tenths of a degree Celsius; absent when the platform reports none. */
    temperatureTenthsC?: number | null
    voltageMillivolts?: number | null
    health?: string | null
    /** Charge counter in mAh (BatteryManager CHARGE_COUNTER); absent when the device does not report it. */
    batteryChargeCounterMah?: number
    /** Instant current in µA (CURRENT_NOW), signed as the platform reports it; absent when unsupported. */
    batteryCurrentMicroAmps?: number
    /** Charge-cycle count (API 34+); absent below Android 14 or when the hardware does not track it. */
    batteryCycleCount?: number
  }
  storage: {
    usedBytes: number
    quotaBytes: number
    freeBytes: number
    totalBytes: number
  }
  /** The bound camera's torch strength ceiling (FLASH_INFO_STRENGTH_MAXIMUM_LEVEL); absent when unknown. */
  torchStrengthMaxLevel?: number
  /**
   * AlarmManager.canScheduleExactAlarms(): true with the exact-alarm grant or the
   * battery-allowlist equivalent; absent below API 31 (no grant model there).
   * False = the dashboard's App-Restart button cannot relaunch the app.
   */
  canScheduleExactAlarms?: boolean
  /** The app is on the battery-optimization allowlist — the "Unrestricted" state. */
  isIgnoringBatteryOptimizations: boolean
  /** The device is in doze (device-idle) mode at snapshot time. */
  isDeviceInDozeMode: boolean
  /** The Settings > Battery per-app state (UNRESTRICTED | OPTIMIZED | RESTRICTED). */
  batteryOptimizationState: 'UNRESTRICTED' | 'OPTIMIZED' | 'RESTRICTED'
  /**
   * The crash-relaunch loop guard's live state (blueprint P0 item 1 telemetry,
   * the deferred item-7 half): the persisted consecutive-crash count plus the
   * derived verdict — ARM (fresh guard or a one-off crash; the next crash
   * relaunches at base delay), BACKOFF (a loop is forming; the pace doubles),
   * GIVE_UP (the handler stopped arming; the OS sticky restart is the only
   * tier left). Absent on responses whose graph seam is unwired.
   */
  crashRelaunch?: { crashCount: number; state: 'ARM' | 'BACKOFF' | 'GIVE_UP' }
  /**
   * The alarm heartbeat's live state (blueprint P0 item 3 telemetry): armed
   * flag, consecutive-miss bookkeeping, and the last escalation tier the
   * policy emitted (SOFT | MEDIUM | SOFT_RESTART | RELAUNCH — absent until a
   * verdict exists). Absent on responses whose graph seam is unwired.
   */
  heartbeat?: { armed: boolean; misses: number; tier?: string }
}

/**
 * POST /api/system/restart — the deep restart's success shape is the bare
 * `{"success":true}` (byte-identical with the pre-soft contract); the typed
 * refusal (blueprint item 8) adds `success:false` plus a machine-readable
 * reason the dashboard maps to a localized message. The soft mode (blueprint
 * item 9) carries `mode:"soft"` — success adds it to the bare shape, failure
 * additionally names the failed ladder `step`.
 */
export interface SystemRestartResponse {
  success: boolean
  /** The mode actually run: `"soft"` on the soft ladder's answers; absent for the deep restart. */
  mode?: string
  /** Machine-readable refusal reason ("exact_alarm_not_granted"); absent on success. `soft_restart_failed` is the dashboard's locally synthesized poll-window answer, never sent by the device. */
  reason?: string
  /** Always absent in device answers; the dashboard's synthesized soft-restart failure names the step locally ("rebindCamera", "startServer"). */
  step?: string
  /** Device-side fallback text for the refusal; the dashboard's localized message wins. */
  hint?: string
}

/**
 * POST /api/system/reset-camera (blueprint item 10) — the targeted camera
 * recovery that never stops the server. `verdict` carries the device's
 * CameraErrorPolicy verdict that drove the answer; every non-REBIND answer is
 * a typed failure with a machine-readable reason.
 */
export interface CameraResetResponse {
  success: boolean
  verdict?: 'REBIND' | 'CAMERAX_HANDLES' | 'REBOOT_REQUIRED' | 'WAIT_CAMERA_ADDED'
  /** Machine-readable failure reason ("rebind_denied", "rebind_budget_spent", "reboot_required", "camera_removed"); absent on success. */
  reason?: string
  /** Device-side fallback text for the failure; the dashboard's localized message wins. */
  hint?: string
}

/** One per-UTC-day total in the detection stats series. */
export interface DailyCount {
  day: string
  count: number
}

/** One zone/label count row in the detection stats. */
export interface LabeledCount {
  label: string
  count: number
}

/**
 * GET /api/detection/stats — the lifetime statistics: counted by their own
 * store since the last reset (DELETE /api/detection/stats), so the event
 * log's retention and size cap do not reach them.
 */
export interface DetectionStats {
  last24h: Record<string, number>
  last7d: Record<string, number>
  allTime: Record<string, number>
  perDay: DailyCount[]
  totalEvents: number
  topZones: LabeledCount[]
  topLabels: LabeledCount[]
  /**
   * The motion pipeline's own counters. Unlike the windows above, which are
   * persisted with the statistics, these count since the app process started
   * and include what never became an event. Absent on a device without them.
   */
  motion?: MotionCounters
}

/** The recording-session trigger wire names on GET /api/recordings/sessions. */
export type RecordingTrigger = 'manual' | 'motion' | 'sound' | 'continuous' | 'scheduled' | 'interval'

/** One NVR recording session overlapping the requested day; `endMs` may sit past midnight for cross-day sessions. */
export interface RecordingSession {
  id: string
  startMs: number
  endMs: number
  trigger: RecordingTrigger
  /** MediaStore id of the finalized clip; null while (or if) none is linked. */
  mediaId: string | null
}

/** GET /api/recordings/sessions?day=YYYY-MM-DD — the day's recording sessions. */
export interface RecordingSessionsResponse {
  sessions: RecordingSession[]
}

export interface AuditEntry {
  timestampMs: number
  /** `"POST /api/settings"`, `"login.failed"`, … */
  action: string
  detail: string
  outcome: 'ok' | 'error'
  /**
   * The address the request came from (issue #41). Empty on entries written
   * before the device recorded it, and absent from an older device's wire.
   */
  remoteIp?: string
}

/** The role a web session was minted with; viewer is the read-only pair. */
export type SessionRole = 'admin' | 'viewer'

/**
 * GET /api/auth/config. The `username` field is the admin username and is
 * only populated for admin sessions — viewer sessions get the redacted view
 * (`username` omitted, their own `viewerUsername` visible).
 */
export interface AuthConfig {
  enabled: boolean
  username?: string
  password?: string
  viewerEnabled?: boolean
  viewerUsername?: string | null
  viewerPassword?: string
  viewerConfigured: boolean
  /**
   * Whether each account's sign-ins run out (issue #41). Absent from an
   * older device's wire — the 24-hour session, as `true` reads. Off, a
   * sign-in lasts until it is revoked, the password changes, or the browser
   * forgets its cookie.
   */
  sessionsExpire?: boolean
  viewerSessionsExpire?: boolean
  /**
   * Whether a reverse proxy's `X-Forwarded-For` / `X-Real-IP` headers may
   * name the caller in the recorded addresses (issue #41). Absent on an
   * older device's wire — off, and the socket peer's address is recorded.
   * Always sent on GET; left out on a write it keeps the stored value.
   */
  trustForwardedClientIp?: boolean
}

export interface AuditLogResponse {
  entries: AuditEntry[]
  total: number
}

/** The versioned envelope GET /api/settings/export downloads; import takes it back. */
export interface SettingsExport {
  schemaVersion: number
  exportedAtMs: number
  app: string
  settings: AllSettings | null
}

// ── Automation (time-of-day rules; GET/PUT /api/automation) ──
// Mirrors the app's automation wire shape (AutomationWebHandler/WebApiDtos.kt
// + the domain AutomationRule — the ONE declaration: the domain shape IS the
// wire shape): the whole automation surface in one document — master toggle,
// configured rules, the read-only catalogs the rule editor renders from, and
// the `limits` block that publishes the editor bounds/defaults/presets.

/** How a catalog param's string value is interpreted (AutomationParamSpec.kind). */
export type AutomationParamKind = 'BOOL' | 'INT' | 'FLOAT' | 'STRING'

/** What happens when a rule fires late (AutomationActionType catch-up policy). */
export type AutomationCatchUp = 'STATEFUL' | 'ONESHOT'

/**
 * What a time_of_day rule does when its scheduled moment passes without a
 * firing — the rule-level mirror of the per-action AutomationCatchUp.
 * `catch_up` (the default) keeps the historical behavior; `skip` never fires
 * late; `window` fires within AutomationRuleDto.missedWindowMinutes with
 * every action riding (the rule window overrides the per-action grace).
 */
export type AutomationMissedRunPolicy = 'catch_up' | 'skip' | 'window'

/**
 * One step inside an AutomationRuleDto: a catalog action id plus its raw
 * parameters. Everything is a string on the wire (the same convention as the
 * persisted AutomationActionSpec) so the shape never needs versioning when an
 * action gains a parameter — validity and typing are the catalog's job at
 * sanitize time.
 */
export interface AutomationActionDto {
  /** Catalog id, e.g. `"torch"`; an id outside the catalog is dropped on save. */
  type: string
  /** Raw parameter values, all serialized as strings; clamped to the catalog bounds on save. */
  params: Record<string, string>
}

/**
 * One precondition inside an AutomationRuleDto (the rule's "ONLY WHEN"
 * clause): a catalog condition id plus its raw parameters — the same string
 * convention as AutomationActionDto; an unknown condition is dropped on save.
 */
export interface AutomationConditionDto {
  /** Condition catalog id, e.g. `"time_window"`; unknown ids are dropped on save. */
  type: string
  /** Raw parameter values, all serialized as strings; clamped to the catalog bounds on save. */
  params: Record<string, string>
}

/**
 * One automation rule as the dashboard configured it: WHEN triggerType
 * (+ ONLY WHEN conditions) THEN actions. This is the app's ONE rule
 * declaration (the domain AutomationRule — no wire clone). Every field is
 * sanitized through the schedule policy on save: an unknown trigger folds to
 * time_of_day, unknown conditions/actions drop, and every bound clamps. A
 * blank `id` on write lets the device mint the fire-journal UUID; GET
 * responses always carry the persisted, minted, non-blank id.
 */
export interface AutomationRuleDto {
  /** Stable identity (the fire-journal key); blank on a new rule. */
  id: string
  /** Free-form display label; trimmed on save, never interpreted. */
  name: string
  /** Per-rule kill switch, independent of the master automation toggle. */
  enabled: boolean
  /** Which cue fires the rule — a trigger catalog id; unknown folds to time_of_day on save. */
  triggerType: string
  /**
   * The time_of_day fire minute, local wall-clock 0..1439; clamped into that
   * span on save. Meaningless for event triggers (the editor hides it) but
   * kept top-level so the original time-only wire shape never migrated.
   */
  minuteOfDay: number
  /**
   * The time_of_day day mask: one bit per ISO day index (bit 0 = Monday …
   * bit 6 = Sunday, 127 = every day); clamped to 1..127 on save.
   */
  daysMask: number
  /** Parameters for non-time triggers (e.g. battery_level's level); clamped on save. */
  triggerParams: Record<string, string>
  /** Preconditions that must hold when the trigger fires; unknown conditions drop on save. */
  conditions: AutomationConditionDto[]
  /** How multiple conditions combine: `"all"` | `"any"`; anything else folds to `all`. */
  conditionMode: string
  /** Minimum seconds between two firings (event rules); clamped to 0..86400 on save. */
  cooldownSeconds: number
  /**
   * What a time_of_day rule does when its scheduled moment passes without a
   * firing (device off, or ONLY WHEN conditions met later the same day):
   * `catch_up` fires however late (stateful actions always, one-shots within
   * the global grace), `skip` means "at the scheduled time or not at all",
   * `window` bounds the catch-up to missedWindowMinutes. Anything else folds
   * to catch_up on save. Meaningless for event triggers.
   */
  missedRunPolicy: AutomationMissedRunPolicy
  /** The `window` policy's catch-up span in minutes; clamped to 1..1440 on save. */
  missedWindowMinutes: number
  /** The ordered action list; each entry is validated against the catalog on save. */
  actions: AutomationActionDto[]
  /**
   * Epoch milliseconds (UTC) of the rule's last actual firing, decoded from
   * the device's fire journal; null/absent = never fired. Read-only — a
   * client echoing it back in a PUT body has it reset by the sanitizer (it
   * never persists); the response is a fresh GET-shaped read.
   */
  lastFiredAt?: number | null
}

/**
 * The editor contract's published bounds, defaults and preset chips
 * (AutomationLimitsDto — one Kotlin source in StreamDefaults), as GET
 * /api/automation's `limits` block. Read-only: never accepted back on the
 * wire. The dashboard's pre-fetch fallbacks (API_DEFAULTS) are pinned to
 * this block by the contract fixtures.
 */
export interface AutomationLimitsDto {
  /** The persisted rule list's cap (StreamDefaults.AUTOMATION_MAX_RULES). */
  maxRules: number
  /** Each rule's action list cap (StreamDefaults.AUTOMATION_MAX_ACTIONS_PER_RULE). */
  maxActionsPerRule: number
  /** Each rule's condition ("ONLY WHEN") list cap (StreamDefaults.AUTOMATION_MAX_CONDITIONS_PER_RULE). */
  maxConditionsPerRule: number
  /** The event-rule cooldown clamp floor, seconds. */
  cooldownMinSeconds: number
  /** The event-rule cooldown clamp ceiling, seconds. */
  cooldownMaxSeconds: number
  /** The cooldown a fresh rule starts at. */
  cooldownDefaultSeconds: number
  /** The cooldown preset chips, seconds, in display order. */
  cooldownPresetSeconds: number[]
  /** The missed-run window clamp floor, minutes. */
  missedWindowMinMinutes: number
  /** The missed-run window clamp ceiling, minutes. */
  missedWindowMaxMinutes: number
  /** The window a fresh rule starts at. */
  missedWindowDefaultMinutes: number
  /** The missed-window preset chips, minutes, in display order. */
  missedWindowPresetMinutes: number[]
}

/**
 * One parameter of a catalog entry, as GET /api/automation publishes it: the
 * schema a rule editor needs to render and validate inputs. Read-only — the
 * catalog is device truth and never accepted back on the wire.
 */
export interface AutomationCatalogParamDto {
  /** The exact wire key inside AutomationActionDto.params. */
  name: string
  /** How the string value is interpreted. */
  kind: AutomationParamKind
  /** Lower bound, or null for unbounded; omitted on the wire when null. */
  min?: number | null
  /** Upper bound, or null for unbounded; omitted on the wire when null. */
  max?: number | null
  /** When true, an absent parameter means "leave the current setting unchanged". */
  optional: boolean
  /** The value an absent required or invalid value folds to; empty for optional params with no persisted default. */
  defaultValue: string
  /**
   * '0' is the auto/unlimited sentinel — clients may render an Auto toggle;
   * false = ordinary value. Always serialized (a non-nullable Kotlin boolean,
   * unlike the nullable min/max which are omitted on the wire when null).
   */
  autoAtZero: boolean
  /** The closed value set of a STRING param (canonical ids, in display order); omitted for BOOL/INT/FLOAT params. */
  values?: string[]
}

/**
 * One action the automation engine can execute, as GET /api/automation
 * publishes it. `group` and `icon` are the picker decorations as device
 * truth — both editors (app and web) group and badge from this one source.
 */
export interface AutomationCatalogActionDto {
  /** The action id an AutomationActionDto.type must name. */
  id: string
  /** The parameter schema, in display/contract order. */
  params: AutomationCatalogParamDto[]
  /** What happens when the rule fires late. */
  catchUp: AutomationCatchUp
  /**
   * UI warning flag; the executor does not force a teardown — the lens switch
   * rebinds when the camera is free (brief interruption) and defers to the
   * next natural rebind while a recording is active.
   */
  interruptsStream: boolean
  /** The picker group this entry lists under (e.g. `"camera"`, `"stream_capture"`). */
  group: string
  /** The icon kind (AutomationIconVocabulary's closed set); the web maps kind → glyph. */
  icon: string
}

/**
 * One trigger a rule may fire on, as GET /api/automation publishes it —
 * read-only device truth. time_of_day's params list is empty: its parameters
 * are the rule's own minuteOfDay/daysMask fields.
 */
export interface AutomationCatalogTriggerDto {
  /** The trigger id an AutomationRuleDto.triggerType must name. */
  id: string
  /** The parameter schema, in display/contract order. */
  params: AutomationCatalogParamDto[]
  /** The picker group this entry lists under (e.g. `"schedule"`, `"power"`). */
  group: string
  /** The icon kind (AutomationIconVocabulary's closed set); the web maps kind → glyph. */
  icon: string
}

/** One precondition a rule may require, as GET /api/automation publishes it — read-only device truth. */
export interface AutomationCatalogConditionDto {
  /** The condition id an AutomationConditionDto.type must name. */
  id: string
  /** The parameter schema, in display/contract order. */
  params: AutomationCatalogParamDto[]
  /** The picker group this entry lists under (e.g. `"time"`, `"connectivity"`). */
  group: string
  /** The icon kind (AutomationIconVocabulary's closed set); the web maps kind → glyph. */
  icon: string
}

/**
 * The closed vocabulary of published icon kinds (AutomationIconVocabulary) —
 * the app maps kind → Material drawable, the web maps kind → inline SVG
 * glyph. Pinned by the contract test: every catalog entry's `icon` must be
 * one of these.
 */
export type AutomationIconVocabulary =
  | 'schedule'
  | 'time_window'
  | 'sensor'
  | 'sound'
  | 'radar'
  | 'power'
  | 'battery_alert'
  | 'battery'
  | 'battery_saver'
  | 'shield'
  | 'cast'
  | 'eye'
  | 'rocket'
  | 'broadcast'
  | 'stream'
  | 'people'
  | 'wifi'
  | 'exposure'
  | 'tonality'
  | 'zoom'
  | 'speed'
  | 'lens'
  | 'camera'
  | 'torch'
  | 'lightbulb'
  | 'light_sensor'
  | 'siren'
  | 'nightlight'
  | 'videocam'
  | 'record'
  | 'thermostat'

/** GET /api/automation — the master toggle, the rules, the three read-only catalogs, and the published editor limits. */
export interface AutomationStateDto {
  enabled: boolean
  rules: AutomationRuleDto[]
  catalog: AutomationCatalogActionDto[]
  triggers: AutomationCatalogTriggerDto[]
  conditions: AutomationCatalogConditionDto[]
  limits: AutomationLimitsDto
  /** The armed Automation Test's rule id (omitted when nothing is armed). */
  testArmedRuleId?: string
}

/** POST /api/automation/test body: the rule to fire once (restore pending). */
export interface AutomationTestArmRequestDto {
  ruleId: string
}

/** POST /api/automation/test and /restore's answer. */
export interface AutomationTestResponseDto {
  success: boolean
  armedRuleId?: string
  error?: string
}

/**
 * PUT /api/automation body: the master toggle plus the full rule list (the
 * document persists wholesale, like the settings sections). The catalogs and
 * limits are read-only on the wire and never accepted here; a client-echoed
 * `lastFiredAt` is reset by the sanitizer; the response is a fresh
 * GET-shaped read, so the client sees the sanitized truth rather than what
 * it sent.
 */
export interface AutomationUpdateRequestDto {
  enabled: boolean
  rules: AutomationRuleDto[]
}

