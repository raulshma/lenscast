/**
 * Single home for the fallback values and slider bounds the web UI shows
 * before (or instead of) a device answer. Every value the wire document
 * publishes is read from the generated constants — `WIRE` (each DTO's
 * documented default) and `WIRE_BOUNDS` (each documented clamp) in
 * src/api/generated/wire.ts, emitted from contract/openapi.json — so a
 * Kotlin-side default or bound change reaches this file by regeneration,
 * never by re-typing. Components reference these instead of repeating
 * literals, so a default or bound cannot drift per-component.
 *
 * What stays literal here, deliberately:
 *
 *  - WEB_OVERRIDES below: the web-declared divergences from the wire spans,
 *    each with its rationale. The contract test pins every subset override
 *    inside its generated span.
 *  - Pre-answer status placeholders (clientCount, the streaming actives,
 *    illuminanceLux/lightSensorAvailable/rawCaptureSupported): "not
 *    answered yet" UI states, never claims about the device.
 *  - UI fallbacks for nullable wire fields (cameraIso and friends) and the
 *    web-declared exposure-time bounds, which have no wire counterpart.
 *  - The automation editor limits: the limits DTO's own defaults are zero
 *    placeholders (the device publishes the real block on GET from
 *    StreamDefaults), so the pre-fetch fallbacks below mirror that block
 *    and src/contract.test.ts pins them to the checked-in fixture's limits.
 *
 * src/contract.test.ts locks the generated values to the checked-in DTO
 * fixtures in web/contract/, and the app's DtoContractFixtureTest pins the
 * same fixtures to the Kotlin DTOs. See CONTEXT.md "Wire Shape".
 */
import { VOCABULARY, WIRE, WIRE_BOUNDS } from './generated/wire'

/**
 * The deliberate web-only divergences from the generated spans, each tested
 * by src/contract.test.ts to sit inside its generated span:
 *
 *  - cameraFrameRate: the select's declared pre-settings-load fallback is
 *    30 while the DTO default is STREAM_FPS (24) — intentional divergence,
 *    not drift (the pre-load select offers 30fps first).
 *  - cameraIsoMax: 32_000 deliberately exceeds CameraSettings.ISO_RANGE_MAX
 *    (3200) — it is the declared pre-publish fallback ceiling, so the slider
 *    does not clamp short before the device range lands; the published
 *    /api/status range always wins once it does. (The one override wider
 *    than its span, by design; the contract test pins it as such.)
 *  - cameraFocusDistanceMax / cameraColorTemperatureMin/Max: declared web
 *    subsets, deliberately narrower than the Kotlin bounds they sit inside
 *    (focus 0..10 inside 0..20; colour temperature 2000..9000 inside
 *    1000..15000). The store/server accept the wider Kotlin spans; the web
 *    sliders' declared bounds are the offered verdict (the exposure-time
 *    precedent). Do not widen without a product decision.
 *  - overlayFontSizeMax / overlayPaddingMax / overlayLineHeightMax:
 *    declared web subsets inside the Kotlin overlay spans (8..120,
 *    0..48, 0..32): the web sliders offer font 8..72, padding 0..32 and
 *    line-height 0..20 even though the server's normalized would accept
 *    the wider spans. Do not widen without a product decision.
 */
export const WEB_OVERRIDES = {
  cameraFrameRate: 30,
  cameraIsoMax: 32_000,
  cameraFocusDistanceMax: 10,
  cameraColorTemperatureMin: 2000,
  cameraColorTemperatureMax: 9000,
  overlayFontSizeMax: 72,
  overlayPaddingMax: 32,
  overlayLineHeightMax: 20,
} as const

export const API_DEFAULTS = {
  // StreamingSettingsDto defaults (generated WIRE)
  webPort: WIRE['StreamingSettingsDto.port'],
  webStreamingEnabled: WIRE['StreamingSettingsDto.webStreamingEnabled'],
  jpegQuality: WIRE['StreamingSettingsDto.jpegQuality'],
  adaptiveBitrateEnabled: WIRE['StreamingSettingsDto.adaptiveBitrateEnabled'],
  adaptiveEncodedBitrateEnabled: WIRE['StreamingSettingsDto.adaptiveEncodedBitrateEnabled'],
  showPreview: WIRE['StreamingSettingsDto.showPreview'],
  streamAudioEnabled: WIRE['StreamingSettingsDto.streamAudioEnabled'],
  streamAudioBitrateKbps: WIRE['StreamingSettingsDto.streamAudioBitrateKbps'],
  streamAudioChannels: WIRE['StreamingSettingsDto.streamAudioChannels'],
  streamAudioEchoCancellation: WIRE['StreamingSettingsDto.streamAudioEchoCancellation'],
  streamAudioGainBoost: WIRE['StreamingSettingsDto.streamAudioGainBoost'],
  skinSmoothingPercent: WIRE['StreamingSettingsDto.skinSmoothingPercent'],
  smoothingMinPercent: WIRE_BOUNDS['StreamingSettingsDto.skinSmoothingPercent'].min,
  smoothingMaxPercent: WIRE_BOUNDS['StreamingSettingsDto.skinSmoothingPercent'].max,
  videoBitrateKbps: WIRE['StreamingSettingsDto.videoBitrateKbps'],
  videoBitrateMaxKbps: WIRE_BOUNDS['StreamingSettingsDto.videoBitrateKbps'].max,
  recordingBitrateKbps: WIRE['StreamingSettingsDto.recordingBitrateKbps'],
  recordingBitrateMaxKbps: WIRE_BOUNDS['StreamingSettingsDto.recordingBitrateKbps'].max,
  recordingAudioEnabled: WIRE['StreamingSettingsDto.recordingAudioEnabled'],
  rtspEnabled: WIRE['StreamingSettingsDto.rtspEnabled'],
  // RTSP TLS is its own toggle (issue #18) — HTTPS on the web port no longer
  // implies rtsps://. Before the setting existed the scheme followed
  // httpsEnabled; the device seeds the toggle once from that stored value.
  rtspTlsEnabled: WIRE['StreamingSettingsDto.rtspTlsEnabled'],
  rtspBasicAuthCompat: WIRE['StreamingSettingsDto.rtspBasicAuthCompat'],
  rtspSubStreamEnabled: WIRE['StreamingSettingsDto.rtspSubStreamEnabled'],
  rtspPort: WIRE['StreamingSettingsDto.rtspPort'],
  // The RTSP listener's own bind setting (issue #44): "all" | "loopback" |
  // a custom IP literal — independent of the web bind below.
  rtspBindAddress: WIRE['StreamingSettingsDto.rtspBindAddress'],
  // Pre-/api/status fallbacks for DeviceStatus.streaming's actives (with
  // clientCount among the status fallbacks below): "not answered yet" reads
  // inactive — a UI placeholder, never a claim about the device, and not a
  // Kotlin default to pin to.
  rtspStreamingActive: false,
  webStreamingActive: false,
  // The neutral encoder-input value the server DTO defaults to; the web UI
  // selects and sends it. (RTSP_INPUT_FORMAT_AUTO on the Kotlin side.)
  rtspInputFormat: WIRE['StreamingSettingsDto.rtspInputFormat'],
  // RTSP output resolution wire name (RtspResolution mapper). Applies only
  // after an RTSP restart — the running pipeline keeps the old size.
  rtspResolution: WIRE['StreamingSettingsDto.rtspResolution'],
  // RTSP video codec wire name (RtspVideoCodec mapper). The swap restarts a
  // live RTSP output; HLS/WebCodecs stay H.264-only until it flips back.
  rtspVideoCodec: WIRE['StreamingSettingsDto.rtspVideoCodec'],
  // RTMP push output (StreamingSettingsDto). rtmpUrl is write-only like
  // whipToken (the stream key is embedded in it): sent once, blank in every
  // response; the server's RtmpUrl.parse judges it at start time.
  rtmpEnabled: WIRE['StreamingSettingsDto.rtmpEnabled'],
  rtmpUrl: WIRE['StreamingSettingsDto.rtmpUrl'],
  // WHIP push output (StreamingSettingsDto / StreamDefaults.WHIP_STUN_SERVER).
  // whipToken is write-only: the dashboard sends it once, responses are blank.
  whipEnabled: WIRE['StreamingSettingsDto.whipEnabled'],
  whipUrl: WIRE['StreamingSettingsDto.whipUrl'],
  whipToken: WIRE['StreamingSettingsDto.whipToken'],
  whipStunServer: WIRE['StreamingSettingsDto.whipStunServer'],
  // SRT push output (StreamingSettingsDto.srtEnabled; store default false).
  srtEnabled: WIRE['StreamingSettingsDto.srtEnabled'],

  // Slider bounds (generated WIRE_BOUNDS)
  jpegQualityMin: WIRE_BOUNDS['StreamingSettingsDto.jpegQuality'].min,
  jpegQualityMax: WIRE_BOUNDS['StreamingSettingsDto.jpegQuality'].max,
  audioBitrateMinKbps: WIRE_BOUNDS['StreamingSettingsDto.streamAudioBitrateKbps'].min,
  audioBitrateMaxKbps: WIRE_BOUNDS['StreamingSettingsDto.streamAudioBitrateKbps'].max,
  rtspPortMin: WIRE_BOUNDS['StreamingSettingsDto.rtspPort'].min,
  rtspPortMax: WIRE_BOUNDS['StreamingSettingsDto.rtspPort'].max,
  watchdogMaxRetriesMin: WIRE_BOUNDS['StreamingSettingsDto.watchdogMaxRetries'].min,
  watchdogMaxRetriesMax: WIRE_BOUNDS['StreamingSettingsDto.watchdogMaxRetries'].max,
  watchdogCheckIntervalMinSeconds: WIRE_BOUNDS['StreamingSettingsDto.watchdogCheckIntervalSeconds'].min,
  watchdogCheckIntervalMaxSeconds: WIRE_BOUNDS['StreamingSettingsDto.watchdogCheckIntervalSeconds'].max,

  // Watchdog settings (StreamingSettingsDto defaults)
  watchdogEnabled: WIRE['StreamingSettingsDto.watchdogEnabled'],
  mjpegStaleReapEnabled: WIRE['StreamingSettingsDto.mjpegStaleReapEnabled'],
  watchdogMaxRetries: WIRE['StreamingSettingsDto.watchdogMaxRetries'],
  watchdogCheckIntervalSeconds: WIRE['StreamingSettingsDto.watchdogCheckIntervalSeconds'],
  // The post-death camera bring-up prompt (opt-in, default off).
  fsiCameraResumeEnabled: WIRE['StreamingSettingsDto.fsiCameraResumeEnabled'],

  // Detection (motion/sound), discovery, webhook and backup settings
  mdnsEnabled: WIRE['StreamingSettingsDto.mdnsEnabled'],
  motionDetectionEnabled: WIRE['StreamingSettingsDto.motionDetectionEnabled'],
  motionSensitivityPercent: WIRE['StreamingSettingsDto.motionSensitivityPercent'],
  motionRecordingEnabled: WIRE['StreamingSettingsDto.motionRecordingEnabled'],
  motionPreRollSeconds: WIRE['StreamingSettingsDto.motionPreRollSeconds'],
  motionPostRollSeconds: WIRE['StreamingSettingsDto.motionPostRollSeconds'],
  motionArmScheduleEnabled: WIRE['StreamingSettingsDto.motionArmScheduleEnabled'],
  motionArmStartMinute: WIRE['StreamingSettingsDto.motionArmStartMinute'],
  motionArmEndMinute: WIRE['StreamingSettingsDto.motionArmEndMinute'],
  /** Day-of-week arm mask: bit 0 = Monday … bit 6 = Sunday; 127 = every day. */
  motionArmDaysMask: WIRE['StreamingSettingsDto.motionArmDaysMask'],
  soundDetectionEnabled: WIRE['StreamingSettingsDto.soundDetectionEnabled'],
  soundThresholdPercent: WIRE['StreamingSettingsDto.soundThresholdPercent'],
  soundAdaptiveNoiseFloor: WIRE['StreamingSettingsDto.soundAdaptiveNoiseFloor'],
  soundRecordingEnabled: WIRE['StreamingSettingsDto.soundRecordingEnabled'],
  motionCooldownSeconds: WIRE['StreamingSettingsDto.motionCooldownSeconds'],
  soundCooldownSeconds: WIRE['StreamingSettingsDto.soundCooldownSeconds'],
  soundClassificationEnabled: WIRE['StreamingSettingsDto.soundClassificationEnabled'],
  soundClassificationConfidencePercent: WIRE['StreamingSettingsDto.soundClassificationConfidencePercent'],
  soundClassificationAllowedClasses: WIRE['StreamingSettingsDto.soundClassificationAllowedClasses'],
  webhookEnabled: WIRE['StreamingSettingsDto.webhookEnabled'],
  webhookUrl: WIRE['StreamingSettingsDto.webhookUrl'],
  webhookHeaders: WIRE['StreamingSettingsDto.webhookHeaders'],
  autoSiren: WIRE['StreamingSettingsDto.autoSiren'],
  autoTorch: WIRE['StreamingSettingsDto.autoTorch'],
  sirenDurationSeconds: WIRE['StreamingSettingsDto.sirenDurationSeconds'],
  autoDeterrenceCooldownSeconds: WIRE['StreamingSettingsDto.autoDeterrenceCooldownSeconds'],

  // Deterrence slider bounds (generated WIRE_BOUNDS)
  sirenDurationMinSeconds: WIRE_BOUNDS['StreamingSettingsDto.sirenDurationSeconds'].min,
  sirenDurationMaxSeconds: WIRE_BOUNDS['StreamingSettingsDto.sirenDurationSeconds'].max,
  deterrenceCooldownMinSeconds: WIRE_BOUNDS['StreamingSettingsDto.autoDeterrenceCooldownSeconds'].min,
  deterrenceCooldownMaxSeconds: WIRE_BOUNDS['StreamingSettingsDto.autoDeterrenceCooldownSeconds'].max,

  // Detection-event cooldown bounds in seconds (generated WIRE_BOUNDS;
  // the motion and sound spans are the same pair on the wire)
  detectionCooldownMinSeconds: WIRE_BOUNDS['StreamingSettingsDto.motionCooldownSeconds'].min,
  detectionCooldownMaxSeconds: WIRE_BOUNDS['StreamingSettingsDto.motionCooldownSeconds'].max,

  // Motion/sound slider bounds (generated WIRE_BOUNDS): MOTION_SENSITIVITY_MIN..MAX /
  // SOUND_THRESHOLD_MIN..MAX (1..100 percents, the mlMinScoreMinPercent naming),
  // MOTION_PRE_ROLL_MIN_SECONDS..MAX_SECONDS (0..15) and
  // MOTION_POST_ROLL_MIN_SECONDS..MAX_SECONDS (0..120).
  motionSensitivityMinPercent: WIRE_BOUNDS['StreamingSettingsDto.motionSensitivityPercent'].min,
  motionSensitivityMaxPercent: WIRE_BOUNDS['StreamingSettingsDto.motionSensitivityPercent'].max,
  motionPreRollMinSeconds: WIRE_BOUNDS['StreamingSettingsDto.motionPreRollSeconds'].min,
  motionPreRollMaxSeconds: WIRE_BOUNDS['StreamingSettingsDto.motionPreRollSeconds'].max,
  motionPostRollMinSeconds: WIRE_BOUNDS['StreamingSettingsDto.motionPostRollSeconds'].min,
  motionPostRollMaxSeconds: WIRE_BOUNDS['StreamingSettingsDto.motionPostRollSeconds'].max,
  soundThresholdMinPercent: WIRE_BOUNDS['StreamingSettingsDto.soundThresholdPercent'].min,
  soundThresholdMaxPercent: WIRE_BOUNDS['StreamingSettingsDto.soundThresholdPercent'].max,

  backupEnabled: WIRE['StreamingSettingsDto.backupEnabled'],
  backupWifiOnly: WIRE['StreamingSettingsDto.backupWifiOnly'],
  backupTarget: WIRE['StreamingSettingsDto.backupTarget'],
  backupWebdavUrl: WIRE['StreamingSettingsDto.backupWebdavUrl'],
  backupWebdavUsername: WIRE['StreamingSettingsDto.backupWebdavUsername'],
  backupWebdavPassword: WIRE['StreamingSettingsDto.backupWebdavPassword'],
  telegramChatId: WIRE['StreamingSettingsDto.telegramChatId'],
  telegramBotToken: WIRE['StreamingSettingsDto.telegramBotToken'],
  apiTokenEnabled: WIRE['StreamingSettingsDto.apiTokenEnabled'],
  apiTokenConfigured: WIRE['StreamingSettingsDto.apiTokenConfigured'],
  apiToken: WIRE['StreamingSettingsDto.apiToken'],
  httpsEnabled: WIRE['StreamingSettingsDto.httpsEnabled'],
  // The web listener's bind setting (issue #44), same grammar as RTSP's.
  bindAddress: WIRE['StreamingSettingsDto.bindAddress'],
  audioDeviceId: WIRE['StreamingSettingsDto.audioDeviceId'],
  detectionNotificationsEnabled: WIRE['StreamingSettingsDto.detectionNotificationsEnabled'],
  alertQuietHoursEnabled: WIRE['StreamingSettingsDto.alertQuietHoursEnabled'],
  alertQuietHoursStartMinute: WIRE['StreamingSettingsDto.alertQuietHoursStartMinute'],
  alertQuietHoursEndMinute: WIRE['StreamingSettingsDto.alertQuietHoursEndMinute'],
  keepAwakeEnabled: WIRE['StreamingSettingsDto.keepAwakeEnabled'],
  tamperDetectionEnabled: WIRE['StreamingSettingsDto.tamperDetectionEnabled'],
  mqttEnabled: WIRE['StreamingSettingsDto.mqttEnabled'],
  mqttTelemetryEnabled: WIRE['StreamingSettingsDto.mqttTelemetryEnabled'],
  mqttBrokerHost: WIRE['StreamingSettingsDto.mqttBrokerHost'],
  mqttBrokerPort: WIRE['StreamingSettingsDto.mqttBrokerPort'],
  // Broker-port bounds (generated WIRE_BOUNDS), following the
  // rtspPortMin/Max precedent above.
  mqttBrokerPortMin: WIRE_BOUNDS['StreamingSettingsDto.mqttBrokerPort'].min,
  mqttBrokerPortMax: WIRE_BOUNDS['StreamingSettingsDto.mqttBrokerPort'].max,
  mqttUsername: WIRE['StreamingSettingsDto.mqttUsername'],
  mqttPassword: WIRE['StreamingSettingsDto.mqttPassword'],
  mqttTls: WIRE['StreamingSettingsDto.mqttTls'],
  mqttDiscoveryPrefix: WIRE['StreamingSettingsDto.mqttDiscoveryPrefix'],

  // Web Push alerts (StreamingSettingsDto.pushEnabled): the phone-side
  // master gate. Subscriptions are browser-session state via /api/push.
  pushEnabled: WIRE['StreamingSettingsDto.pushEnabled'],

  // UnifiedPush alerts (StreamingSettingsDto.unifiedPushEnabled): an
  // independent gate for paired receiver endpoints.
  unifiedPushEnabled: WIRE['StreamingSettingsDto.unifiedPushEnabled'],

  // Detection suite extensions (StreamingSettingsDto defaults)
  mlDetectionEnabled: WIRE['StreamingSettingsDto.mlDetectionEnabled'],
  mlMinScorePercent: WIRE['StreamingSettingsDto.mlMinScorePercent'],
  mlIncludePerson: WIRE['StreamingSettingsDto.mlIncludePerson'],
  mlIncludePets: WIRE['StreamingSettingsDto.mlIncludePets'],
  mlIncludeVehicles: WIRE['StreamingSettingsDto.mlIncludeVehicles'],
  mlModelState: WIRE['StreamingSettingsDto.mlModelState'],
  mlModelProgress: WIRE['StreamingSettingsDto.mlModelProgress'],
  mlModelError: WIRE['StreamingSettingsDto.mlModelError'],
  /** Human-facing model size for the Detection Model row (DetectionModelSpec.displaySizeMb). */
  mlModelSizeLabel: '4.4 MB',
  mlMinScoreMinPercent: WIRE_BOUNDS['StreamingSettingsDto.mlMinScorePercent'].min,
  mlMinScoreMaxPercent: WIRE_BOUNDS['StreamingSettingsDto.mlMinScorePercent'].max,
  continuousRecording: WIRE['StreamingSettingsDto.continuousRecording'],
  continuousSegmentMinutes: WIRE['StreamingSettingsDto.continuousSegmentMinutes'],
  continuousSegmentMinMinutes: WIRE_BOUNDS['StreamingSettingsDto.continuousSegmentMinutes'].min,
  continuousSegmentMaxMinutes: WIRE_BOUNDS['StreamingSettingsDto.continuousSegmentMinutes'].max,
  onvifEnabled: WIRE['StreamingSettingsDto.onvifEnabled'],
  // Eco idle-fps mode: drop to the eco floor (StreamDefaults.ECO_IDLE_FPS = 5)
  // while on battery with no stream consumers.
  ecoIdleFpsEnabled: WIRE['StreamingSettingsDto.ecoIdleFpsEnabled'],
  // Photo capture knobs (StreamingSettingsDto / PhotoCapturePlan).
  photoResolution: WIRE['StreamingSettingsDto.photoResolution'],
  photoAspectRatio: WIRE['StreamingSettingsDto.photoAspectRatio'],
  photoJpegQuality: WIRE['StreamingSettingsDto.photoJpegQuality'],
  photoJpegQualityMin: WIRE_BOUNDS['StreamingSettingsDto.photoJpegQuality'].min,
  photoJpegQualityMax: WIRE_BOUNDS['StreamingSettingsDto.photoJpegQuality'].max,
  photoMaximizeQuality: WIRE['StreamingSettingsDto.photoMaximizeQuality'],
  rawCaptureEnabled: WIRE['StreamingSettingsDto.rawCaptureEnabled'],
  // Privacy-masking master and the sound-trigger master
  // (StreamingSettingsDto.maskingEnabled / soundTriggerEnabled, both false).
  maskingEnabled: WIRE['StreamingSettingsDto.maskingEnabled'],
  soundTriggerEnabled: WIRE['StreamingSettingsDto.soundTriggerEnabled'],

  // Retention windows in days; 0 keeps captures/events/statistics forever.
  captureRetentionDays: WIRE['StreamingSettingsDto.captureRetentionDays'],
  eventRetentionDays: WIRE['StreamingSettingsDto.eventRetentionDays'],
  statsRetentionDays: WIRE['StreamingSettingsDto.statsRetentionDays'],
  // Shared 0–365 bound for the three retention number inputs (0 = forever) —
  // the one generated span all three fields share.
  retentionMinDays: WIRE_BOUNDS['StreamingSettingsDto.captureRetentionDays'].min,
  retentionMaxDays: WIRE_BOUNDS['StreamingSettingsDto.captureRetentionDays'].max,

  // Storage quota in MB and its slider bounds (generated).
  storageQuotaMb: WIRE['StreamingSettingsDto.storageQuotaMb'],
  storageQuotaMinMb: WIRE_BOUNDS['StreamingSettingsDto.storageQuotaMb'].min,
  storageQuotaMaxMb: WIRE_BOUNDS['StreamingSettingsDto.storageQuotaMb'].max,

  // Opt-in media-at-rest encryption (StreamingSettingsDto.mediaEncryptionEnabled).
  mediaEncryptionEnabled: WIRE['StreamingSettingsDto.mediaEncryptionEnabled'],

  // Automation (AutomationStateDto): the master toggle and rule list default
  // off/empty; the catalogs and the `limits` block are device truth and only
  // ever arrive from GET, so their empty-list/zero defaults are the pre-fetch
  // fallback shape. Every numeric value below mirrors StreamDefaults'
  // automation constants — the ONE Kotlin source GET publishes as the
  // `limits` block — and src/contract.test.ts pins each of them to the
  // checked-in fixture's limits, so a Kotlin-side change that skips the
  // fixture fails the fence on both sides. (The limits DTO's own generated
  // defaults are zero placeholders; the fixture block is the real span.)
  automationEnabled: WIRE['AutomationStateDto.enabled'],
  automationRules: WIRE['AutomationStateDto.rules'],
  automationCatalog: WIRE['AutomationStateDto.catalog'],
  automationMaxRules: 16,
  automationMaxActionsPerRule: 8,
  automationMaxConditionsPerRule: 8,
  automationCooldownMinSeconds: 0,
  automationCooldownMaxSeconds: 86_400,
  automationCooldownDefaultSeconds: 60,
  automationCooldownPresets: [30, 60, 300, 900, 1_800, 3_600],
  // Missed-run policy (time_of_day rules): the mode values are the generated
  // vocabulary; the window clamp span mirrors StreamDefaults'
  // AUTOMATION_MISSED_WINDOW_* — the editor's window presets are the same
  // spans the app editor chips offer.
  automationMissedRunPolicies: VOCABULARY.AutomationMissedRunPolicy,
  automationMissedWindowMinMinutes: 1,
  automationMissedWindowMaxMinutes: 1_440,
  automationMissedWindowDefaultMinutes: 30,
  automationMissedWindowPresets: [5, 15, 30, 60, 180],

  // Web UI layout (WebUiLayoutDto/WebUiColumnDto): schema/default column
  // values and the sanitizer bounds shared with the device — all generated.
  webUiLayoutSchemaVersion: WIRE['WebUiLayoutDto.schemaVersion'],
  webUiLayoutColumnWidthMinPx: WIRE_BOUNDS['WebUiColumnDto.widthPx'].min,
  webUiLayoutColumnWidthDefaultPx: WIRE['WebUiColumnDto.widthPx'],
  webUiLayoutColumnWidthMaxPx: WIRE_BOUNDS['WebUiColumnDto.widthPx'].max,
  webUiLayoutMaxSections: WIRE_BOUNDS['WebUiLayoutDto.sections'].maxItems,
  webUiLayoutMaxCustomPresets: WIRE_BOUNDS['WebUiLayoutDto.presets'].maxItems,
  webUiLayoutMaxCustomItemsPerSection: WIRE_BOUNDS['WebUiSectionPlacementDto.items'].maxItems,
  webUiLayoutMaxTitleLength: WIRE_BOUNDS['WebUiSectionPlacementDto.customTitle'].maxLength,
  webUiLayoutMaxPresetNameLength: WIRE_BOUNDS['WebUiLayoutPresetDto.name'].maxLength,

  // Overlay block (OverlaySettings.DEFAULT, embedded in StreamingSettingsDto)
  overlayEnabled: WIRE['StreamingSettingsDto.overlayEnabled'],
  overlayPosition: WIRE['StreamingSettingsDto.overlayPosition'],
  overlayTextColor: WIRE['StreamingSettingsDto.overlayTextColor'],
  overlayBackgroundColor: WIRE['StreamingSettingsDto.overlayBackgroundColor'],
  overlayFontSize: WIRE['StreamingSettingsDto.overlayFontSize'],
  overlayPadding: WIRE['StreamingSettingsDto.overlayPadding'],
  overlayLineHeight: WIRE['StreamingSettingsDto.overlayLineHeight'],
  // Overlay slider bounds: the maxima are WEB_OVERRIDES (declared web
  // subsets); the minima are the generated span's own.
  overlayFontSizeMin: WIRE_BOUNDS['StreamingSettingsDto.overlayFontSize'].min,
  overlayFontSizeMax: WEB_OVERRIDES.overlayFontSizeMax,
  overlayPaddingMin: WIRE_BOUNDS['StreamingSettingsDto.overlayPadding'].min,
  overlayPaddingMax: WEB_OVERRIDES.overlayPaddingMax,
  overlayLineHeightMin: WIRE_BOUNDS['StreamingSettingsDto.overlayLineHeight'].min,
  overlayLineHeightMax: WEB_OVERRIDES.overlayLineHeightMax,
  // Masking-zone pixelate/blur slider bounds — generated WIRE_BOUNDS
  // (OverlaySettings.MaskingZone PIXELATE_SIZE_MIN..MAX 4..64 and
  // BLUR_RADIUS_MIN..MAX 1..50).
  maskingPixelateSizeMin: WIRE_BOUNDS['MaskingZoneDto.pixelateSize'].min,
  maskingPixelateSizeMax: WIRE_BOUNDS['MaskingZoneDto.pixelateSize'].max,
  maskingBlurRadiusMin: WIRE_BOUNDS['MaskingZoneDto.blurRadius'].min,
  maskingBlurRadiusMax: WIRE_BOUNDS['MaskingZoneDto.blurRadius'].max,
  // The overlay's per-facet toggles (OverlaySettings.DEFAULT, embedded in
  // StreamingSettingsDto): only the timestamp ships enabled.
  showTimestamp: WIRE['StreamingSettingsDto.showTimestamp'],
  showBranding: WIRE['StreamingSettingsDto.showBranding'],
  showStatus: WIRE['StreamingSettingsDto.showStatus'],
  showIlluminance: WIRE['StreamingSettingsDto.showIlluminance'],
  showCustomText: WIRE['StreamingSettingsDto.showCustomText'],

  // CameraSettingsDto generated defaults + UI fallbacks for its nullable
  // fields (the Kotlin defaults are null), kept here so they live in one
  // place.
  cameraExposureCompensation: WIRE['CameraSettingsDto.exposureCompensation'],
  cameraIso: 800,
  // cameraIsoMin is the generated CameraSettings.ISO_RANGE_MIN (100).
  // cameraIsoMax is a WEB_OVERRIDES entry (see its rationale): the declared
  // pre-publish fallback ceiling above the Kotlin ISO_RANGE_MAX (3200), so
  // the slider does not clamp short before the device range lands; the
  // published range always wins once it does.
  cameraIsoMin: WIRE_BOUNDS['CameraSettingsDto.iso'].min,
  cameraIsoMax: WEB_OVERRIDES.cameraIsoMax,
  cameraExposureTime: 10_000_000,
  // The exposure-time bounds are web-declared fallbacks: there is no Kotlin
  // const for them to pin to (both panels always declared them).
  cameraExposureTimeMinMs: 0.1,
  cameraExposureTimeMaxMs: 500,
  // Focus-distance and colour-temperature slider bounds: the generated
  // span endpoints where the web offers the full span, WEB_OVERRIDES where
  // the web deliberately narrows it (see WEB_OVERRIDES).
  cameraFocusDistanceMin: WIRE_BOUNDS['CameraSettingsDto.focusDistance'].min,
  cameraFocusDistanceMax: WEB_OVERRIDES.cameraFocusDistanceMax,
  cameraColorTemperatureMin: WEB_OVERRIDES.cameraColorTemperatureMin,
  cameraColorTemperatureMax: WEB_OVERRIDES.cameraColorTemperatureMax,
  cameraFocusMode: WIRE['CameraSettingsDto.focusMode'],
  cameraFocusDistance: 0,
  cameraWhiteBalance: WIRE['CameraSettingsDto.whiteBalance'],
  cameraColorTemperature: 5500,
  cameraZoomRatio: WIRE['CameraSettingsDto.zoomRatio'],
  /** Zoom ceiling the device range is clamped to (CameraSettings.ZOOM_RATIO_MAX) — the slider bound before /api/status delivers zoomRange. */
  cameraZoomMaxRatio: WIRE_BOUNDS['CameraSettingsDto.zoomRatio'].max,
  // Known divergence (WEB_OVERRIDES): the Kotlin DTO default is
  // StreamDefaults.STREAM_FPS (24) while the web select's declared
  // pre-settings-load fallback is 30.
  cameraFrameRate: WEB_OVERRIDES.cameraFrameRate,
  cameraResolution: WIRE['CameraSettingsDto.resolution'],
  cameraStabilization: WIRE['CameraSettingsDto.stabilization'],
  cameraHdrMode: WIRE['CameraSettingsDto.hdrMode'],
  cameraSceneMode: '',
  cameraNightVisionMode: WIRE['CameraSettingsDto.nightVisionMode'],
  cameraOutputRotation: WIRE['CameraSettingsDto.outputRotation'],
  cameraOrientationLocked: WIRE['CameraSettingsDto.orientationLocked'],

  // Interval-capture and manual-recording slider bounds. The maxima are
  // generated WIRE_BOUNDS (IntervalCapturePolicy MIN_INTERVAL_SECONDS..
  // MAX_INTERVAL_SECONDS (1..3600) and TOTAL_CAPTURES_MAX (1000, offered
  // from a slider minimum of 1, as CaptureScreen offers it);
  // RecordingConfig MAX_DURATION_SECONDS / MAX_REPEAT_SECONDS (3600 each,
  // offered from 0 — 0 is the unbounded / no-repeat sentinel on both the
  // Kotlin and web sliders), so the minima the wire does not publish stay
  // literal here.
  intervalCaptureIntervalMinSeconds: WIRE_BOUNDS['IntervalCaptureConfig.intervalSeconds'].min,
  intervalCaptureIntervalMaxSeconds: WIRE_BOUNDS['IntervalCaptureConfig.intervalSeconds'].max,
  intervalCaptureTotalCapturesMin: 1,
  intervalCaptureTotalCapturesMax: WIRE_BOUNDS['IntervalCaptureConfig.totalCaptures'].max,
  recordingDurationMinSeconds: 0,
  recordingDurationMaxSeconds: WIRE_BOUNDS['RecordingConfig.durationSeconds'].max,
  recordingRepeatIntervalMinSeconds: 0,
  recordingRepeatIntervalMaxSeconds: WIRE_BOUNDS['RecordingConfig.repeatIntervalSeconds'].max,

  // Status fallbacks (used when /api/status has not loaded yet)
  clientCount: 0,
  illuminanceLux: null,
  // The pre-answer verdict is "no answer", never "no sensor" — a known false
  // is the only absence claim (lib/illuminance.ts's one-verdict rule). The
  // RAW capability follows the same rule (lib/photoCapture.ts): an older
  // firmware that omits the field has not said "unsupported".
  lightSensorAvailable: null,
  rawCaptureSupported: null,
} as const
