/**
 * Single home for the fallback values and slider bounds the web UI re-types
 * from the Kotlin side (StreamDefaults, the WebApiDtos defaults and the
 * OverlaySettings.DEFAULT overlay block). Components reference these instead
 * of repeating literals, so a default or bound cannot drift per-component.
 *
 * src/contract.test.ts locks these values to the checked-in DTO fixtures in
 * web/contract/, and app's DtoContractFixtureTest pins the same fixtures to
 * the Kotlin DTOs — the three-way lockstep keeps this file honest.
 * See CONTEXT.md "Web API Handlers".
 */
export const API_DEFAULTS = {
  // StreamingSettingsDto / StreamDefaults
  webPort: 8080,
  webStreamingEnabled: true,
  jpegQuality: 70,
  adaptiveBitrateEnabled: false,
  adaptiveEncodedBitrateEnabled: false,
  showPreview: true,
  streamAudioEnabled: true,
  streamAudioBitrateKbps: 128,
  streamAudioChannels: 1,
  streamAudioEchoCancellation: true,
  recordingAudioEnabled: true,
  rtspEnabled: false,
  // RTSP TLS is its own toggle (issue #18) — HTTPS on the web port no longer
  // implies rtsps://. Before the setting existed the scheme followed
  // httpsEnabled; the device seeds the toggle once from that stored value.
  rtspTlsEnabled: false,
  rtspBasicAuthCompat: false,
  rtspSubStreamEnabled: false,
  rtspPort: 8554,
  // Pre-/api/status fallbacks for DeviceStatus.streaming's actives (with
  // clientCount among the status fallbacks below): "not answered yet" reads
  // inactive — a UI placeholder, never a claim about the device, and not a
  // Kotlin default to pin to.
  rtspStreamingActive: false,
  webStreamingActive: false,
  // The DTO default on the Kotlin side is '' (unset); 'AUTO' is the neutral
  // encoder-input value the web UI selects and sends.
  rtspInputFormat: 'AUTO',
  // RTSP output resolution wire name (RtspResolution mapper). Applies only
  // after an RTSP restart — the running pipeline keeps the old size.
  rtspResolution: '720p',
  // RTSP video codec wire name (RtspVideoCodec mapper). The swap restarts a
  // live RTSP output; HLS/WebCodecs stay H.264-only until it flips back.
  rtspVideoCodec: 'h264',
  // RTMP push output (StreamingSettingsDto). rtmpUrl is write-only like
  // whipToken (the stream key is embedded in it): sent once, blank in every
  // response; the server's RtmpUrl.parse judges it at start time.
  rtmpEnabled: false,
  rtmpUrl: '',
  // WHIP push output (StreamingSettingsDto / StreamDefaults.WHIP_STUN_SERVER).
  // whipToken is write-only: the dashboard sends it once, responses are blank.
  whipEnabled: false,
  whipUrl: '',
  whipToken: '',
  whipStunServer: '',
  // SRT push output (StreamingSettingsDto.srtEnabled; store default false).
  srtEnabled: false,

  // Slider bounds (StreamDefaults validation bounds)
  jpegQualityMin: 10,
  jpegQualityMax: 100,
  audioBitrateMinKbps: 32,
  audioBitrateMaxKbps: 320,
  rtspPortMin: 1024,
  rtspPortMax: 65535,
  watchdogMaxRetriesMin: 1,
  watchdogMaxRetriesMax: 20,
  watchdogCheckIntervalMinSeconds: 3,
  watchdogCheckIntervalMaxSeconds: 30,

  // Watchdog settings
  watchdogEnabled: false,
  mjpegStaleReapEnabled: false,
  watchdogMaxRetries: 5,
  watchdogCheckIntervalSeconds: 5,
  // The post-death camera bring-up prompt (opt-in, default off).
  fsiCameraResumeEnabled: false,

  // Detection (motion/sound), discovery, webhook and backup settings
  mdnsEnabled: true,
  motionDetectionEnabled: false,
  motionSensitivityPercent: 50,
  motionRecordingEnabled: false,
  motionPreRollSeconds: 0,
  motionPostRollSeconds: 10,
  motionArmScheduleEnabled: false,
  motionArmStartMinute: 0,
  motionArmEndMinute: 1439,
  /** Day-of-week arm mask: bit 0 = Monday … bit 6 = Sunday; 127 = every day. */
  motionArmDaysMask: 127,
  soundDetectionEnabled: false,
  soundThresholdPercent: 30,
  soundAdaptiveNoiseFloor: false,
  soundRecordingEnabled: false,
  motionCooldownSeconds: 10,
  soundCooldownSeconds: 10,
  soundClassificationEnabled: false,
  soundClassificationConfidencePercent: 60,
  soundClassificationAllowedClasses: [],
  webhookEnabled: false,
  webhookUrl: '',
  webhookHeaders: '',
  autoSiren: false,
  autoTorch: false,
  sirenDurationSeconds: 10,
  autoDeterrenceCooldownSeconds: 60,

  // Deterrence slider bounds (StreamDefaults validation bounds)
  sirenDurationMinSeconds: 5,
  sirenDurationMaxSeconds: 60,
  deterrenceCooldownMinSeconds: 30,
  deterrenceCooldownMaxSeconds: 600,

  // Detection-event cooldown bounds in seconds (StreamDefaults validation bounds)
  detectionCooldownMinSeconds: 1,
  detectionCooldownMaxSeconds: 300,

  // Motion/sound slider bounds (StreamDefaults validation bounds). These
  // match Kotlin exactly: MOTION_SENSITIVITY_MIN..MAX / SOUND_THRESHOLD_MIN..
  // MAX (1..100 percents, the mlMinScoreMinPercent naming), MOTION_PRE_ROLL_
  // MIN_SECONDS..MAX_SECONDS (0..15) and MOTION_POST_ROLL_MIN_SECONDS..
  // MAX_SECONDS (0..120).
  motionSensitivityMinPercent: 1,
  motionSensitivityMaxPercent: 100,
  motionPreRollMinSeconds: 0,
  motionPreRollMaxSeconds: 15,
  motionPostRollMinSeconds: 0,
  motionPostRollMaxSeconds: 120,
  soundThresholdMinPercent: 1,
  soundThresholdMaxPercent: 100,

  backupEnabled: false,
  backupWifiOnly: true,
  backupTarget: 'webdav',
  backupWebdavUrl: '',
  backupWebdavUsername: '',
  backupWebdavPassword: '',
  telegramChatId: '',
  telegramBotToken: '',
  apiTokenEnabled: false,
  apiTokenConfigured: false,
  apiToken: '',
  httpsEnabled: false,
  audioDeviceId: '',
  detectionNotificationsEnabled: true,
  alertQuietHoursEnabled: false,
  alertQuietHoursStartMinute: 1320,
  alertQuietHoursEndMinute: 420,
  keepAwakeEnabled: true,
  tamperDetectionEnabled: false,
  mqttEnabled: false,
  mqttTelemetryEnabled: false,
  mqttBrokerHost: '',
  mqttBrokerPort: 1883,
  // Broker-port bounds (StreamDefaults.MQTT_PORT_MIN..MAX), following the
  // rtspPortMin/Max precedent above.
  mqttBrokerPortMin: 1,
  mqttBrokerPortMax: 65535,
  mqttUsername: '',
  mqttPassword: '',
  mqttTls: false,
  mqttDiscoveryPrefix: 'homeassistant',

  // Web Push alerts (StreamingSettingsDto.pushEnabled): the phone-side
  // master gate. Subscriptions are browser-session state via /api/push.
  pushEnabled: false,

  // UnifiedPush alerts (StreamingSettingsDto.unifiedPushEnabled): an
  // independent gate for paired receiver endpoints.
  unifiedPushEnabled: false,

  // Detection suite extensions (StreamDefaults / StreamingSettingsDto)
  mlDetectionEnabled: false,
  mlMinScorePercent: 60,
  mlIncludePerson: true,
  mlIncludePets: true,
  mlIncludeVehicles: true,
  mlModelState: 'not_downloaded',
  mlModelProgress: -1,
  mlModelError: '',
  /** Human-facing model size for the Detection Model row (DetectionModelSpec.displaySizeMb). */
  mlModelSizeLabel: '4.4 MB',
  mlMinScoreMinPercent: 10,
  mlMinScoreMaxPercent: 95,
  continuousRecording: false,
  continuousSegmentMinutes: 15,
  continuousSegmentMinMinutes: 5,
  continuousSegmentMaxMinutes: 60,
  onvifEnabled: false,
  // Eco idle-fps mode: drop to the eco floor (StreamDefaults.ECO_IDLE_FPS = 5)
  // while on battery with no stream consumers.
  ecoIdleFpsEnabled: false,
  // Photo capture knobs (StreamingSettingsDto / PhotoCapturePlan).
  photoResolution: 'MAX',
  photoAspectRatio: 'R16_9',
  photoJpegQuality: 90,
  photoJpegQualityMin: 60,
  photoJpegQualityMax: 100,
  photoMaximizeQuality: false,
  rawCaptureEnabled: false,
  // Privacy-masking master and the sound-trigger master
  // (StreamingSettingsDto.maskingEnabled / soundTriggerEnabled, both false).
  maskingEnabled: false,
  soundTriggerEnabled: false,

  // Retention windows in days; 0 keeps captures/events/statistics forever.
  captureRetentionDays: 0,
  eventRetentionDays: 0,
  statsRetentionDays: 0,
  // Shared 0–365 bound for the three retention number inputs (0 = forever).
  retentionMinDays: 0,
  retentionMaxDays: 365,

  // Storage quota in MB and its slider bounds (StreamDefaults).
  storageQuotaMb: 2048,
  storageQuotaMinMb: 100,
  storageQuotaMaxMb: 32768,

  // Opt-in media-at-rest encryption (StreamingSettingsDto.mediaEncryptionEnabled).
  mediaEncryptionEnabled: false,

  // Automation (AutomationStateDto): the master toggle and rule list default
  // off/empty; the catalogs and the `limits` block are device truth and only
  // ever arrive from GET, so their empty-list/zero defaults are the pre-fetch
  // fallback shape. Every numeric value below mirrors StreamDefaults'
  // automation constants — the ONE Kotlin source GET publishes as the
  // `limits` block — and src/contract.test.ts pins each of them to the
  // checked-in fixture's limits, so a Kotlin-side change that skips the
  // fixture fails the fence on both sides.
  automationEnabled: false,
  automationRules: [],
  automationCatalog: [],
  automationMaxRules: 16,
  automationMaxActionsPerRule: 8,
  automationMaxConditionsPerRule: 8,
  automationCooldownMinSeconds: 0,
  automationCooldownMaxSeconds: 86_400,
  automationCooldownDefaultSeconds: 60,
  automationCooldownPresets: [30, 60, 300, 900, 1_800, 3_600],
  // Missed-run policy (time_of_day rules): the mode values and the window
  // clamp span mirror StreamDefaults' AUTOMATION_MISSED_WINDOW_* — the
  // editor's window presets are the same spans the app editor chips offer.
  automationMissedRunPolicies: ['catch_up', 'skip', 'window'],
  automationMissedWindowMinMinutes: 1,
  automationMissedWindowMaxMinutes: 1_440,
  automationMissedWindowDefaultMinutes: 30,
  automationMissedWindowPresets: [5, 15, 30, 60, 180],

  // Web UI layout (WebUiLayoutDto): schema/default column values and the
  // sanitizer bounds shared with the device. The contract fixture pins the
  // schema and default width; the remaining bounds cap persisted placements,
  // custom presets, item lists and user-authored labels.
  webUiLayoutSchemaVersion: 1,
  webUiLayoutColumnWidthMinPx: 260,
  webUiLayoutColumnWidthDefaultPx: 320,
  webUiLayoutColumnWidthMaxPx: 560,
  webUiLayoutMaxSections: 48,
  webUiLayoutMaxCustomPresets: 12,
  webUiLayoutMaxCustomItemsPerSection: 24,
  webUiLayoutMaxTitleLength: 48,
  webUiLayoutMaxPresetNameLength: 40,

  // Overlay block (OverlaySettings.DEFAULT, embedded in StreamingSettingsDto)
  overlayEnabled: false,
  overlayPosition: 'TOP_LEFT',
  overlayTextColor: '#FFFFFF',
  overlayBackgroundColor: '#80000000',
  overlayFontSize: 28,
  overlayPadding: 8,
  overlayLineHeight: 4,
  // Overlay slider bounds. Declared web subsets, deliberately narrower
  // than the Kotlin bounds they sit inside (OverlaySettings FONT_SIZE_MIN..
  // MAX 8..120, PADDING_MIN..MAX 0..48, LINE_HEIGHT_MIN..MAX 0..32): the web
  // sliders offer font 8..72, padding 0..32 and line-height 0..20 even
  // though the server's `normalized` would accept the wider Kotlin spans.
  // Do not widen these to the Kotlin bounds without a product decision —
  // they are web-declared, mirroring the exposure-time precedent below.
  overlayFontSizeMin: 8,
  overlayFontSizeMax: 72,
  overlayPaddingMin: 0,
  overlayPaddingMax: 32,
  overlayLineHeightMin: 0,
  overlayLineHeightMax: 20,
  // Masking-zone pixelate/blur slider bounds — these match Kotlin
  // OverlaySettings.MaskingZone PIXELATE_SIZE_MIN..MAX (4..64) and
  // BLUR_RADIUS_MIN..MAX (1..50) exactly.
  maskingPixelateSizeMin: 4,
  maskingPixelateSizeMax: 64,
  maskingBlurRadiusMin: 1,
  maskingBlurRadiusMax: 50,
  // The overlay's per-facet toggles (OverlaySettings.DEFAULT, embedded in
  // StreamingSettingsDto): only the timestamp ships enabled.
  showTimestamp: true,
  showBranding: false,
  showStatus: false,
  showIlluminance: false,
  showCustomText: false,

  // CameraSettingsDto. cameraIso/cameraExposureTime/cameraColorTemperature/
  // cameraFocusDistance/cameraSceneMode are the UI fallbacks for nullable DTO
  // fields (the Kotlin defaults are null), kept here so they live in one place.
  cameraExposureCompensation: 0,
  cameraIso: 800,
  // ISO bounds before the device publishes its range on /api/status, and
  // the exposure-time bounds (ms) both panels always declared — the single
  // home for the camera field bounds (`cameraControlsPolicy.ts`'s
  // `ISO_FALLBACK_RANGE` / `EXPOSURE_TIME_MIN_MS` / `_MAX_MS` read from here,
  // and `fields.tsx` re-exports them). cameraIsoMin matches Kotlin
  // CameraSettings.ISO_RANGE_MIN (100, contract-pinned); cameraIsoMax
  // deliberately diverges from ISO_RANGE_MAX (3200) — 32_000 is the declared
  // pre-publish fallback, so the slider does not clamp short before the
  // device range lands; the published range always wins once it does, and
  // the contract test intentionally does not pin it to the Kotlin bound.
  // The exposure-time bounds are likewise web-declared fallbacks: there is
  // no Kotlin const for them to pin to.
  cameraIsoMin: 100,
  cameraIsoMax: 32_000,
  cameraExposureTime: 10_000_000,
  cameraExposureTimeMinMs: 0.1,
  cameraExposureTimeMaxMs: 500,
  // Focus-distance and colour-temperature slider bounds. Declared web
  // subsets, deliberately narrower than the Kotlin bounds they sit inside:
  // focus distance 0..10 inside CameraSettings FOCUS_DISTANCE_MAX's 0..20,
  // and colour temperature 2000..9000 inside COLOR_TEMPERATURE_MIN..MAX
  // (1000..15000). The store/server accept the wider Kotlin spans; the web
  // sliders' declared bounds are the offered verdict (the exposure-time
  // precedent above). Do not widen without a product decision.
  cameraFocusDistanceMin: 0,
  cameraFocusDistanceMax: 10,
  cameraColorTemperatureMin: 2000,
  cameraColorTemperatureMax: 9000,
  cameraFocusMode: 'AUTO',
  cameraFocusDistance: 0,
  cameraWhiteBalance: 'AUTO',
  cameraColorTemperature: 5500,
  cameraZoomRatio: 1,
  /** Zoom ceiling the device range is clamped to (CameraSettings.ZOOM_RATIO_MAX) — the slider bound before /api/status delivers zoomRange. */
  cameraZoomMaxRatio: 10,
  // Known divergence: the Kotlin DTO default is StreamDefaults.STREAM_FPS (24)
  // while the web select's declared pre-settings-load fallback is 30; pinned by
  // contract test (intentional divergence, not drift).
  cameraFrameRate: 30,
  cameraResolution: 'FHD_1080P',
  cameraStabilization: true,
  cameraHdrMode: 'OFF',
  cameraSceneMode: '',
  cameraNightVisionMode: 'OFF',
  cameraOutputRotation: 0,
  cameraOrientationLocked: false,

  // Interval-capture and manual-recording slider bounds. These match the
  // Kotlin slider bounds exactly: IntervalCapturePolicy MIN_INTERVAL_SECONDS..
  // MAX_INTERVAL_SECONDS (1..3600) and TOTAL_CAPTURES_MAX (1000, offered from
  // a slider minimum of 1, as CaptureScreen offers it); RecordingConfig
  // MAX_DURATION_SECONDS / MAX_REPEAT_SECONDS (3600 each, offered from 0 —
  // 0 is the unbounded / no-repeat sentinel on both the Kotlin and web
  // sliders).
  intervalCaptureIntervalMinSeconds: 1,
  intervalCaptureIntervalMaxSeconds: 3600,
  intervalCaptureTotalCapturesMin: 1,
  intervalCaptureTotalCapturesMax: 1000,
  recordingDurationMinSeconds: 0,
  recordingDurationMaxSeconds: 3600,
  recordingRepeatIntervalMinSeconds: 0,
  recordingRepeatIntervalMaxSeconds: 3600,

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
