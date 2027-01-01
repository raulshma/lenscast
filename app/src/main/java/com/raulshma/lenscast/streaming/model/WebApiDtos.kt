package com.raulshma.lenscast.streaming.model
import com.squareup.moshi.JsonClass

import com.raulshma.lenscast.automation.schedule.AutomationRule
import com.raulshma.lenscast.core.Secret
import com.raulshma.lenscast.capture.ml.DownloadedModelStore
import com.raulshma.lenscast.camera.model.MaskingZone
import com.raulshma.lenscast.camera.model.MotionZone
import com.raulshma.lenscast.camera.model.OverlaySettings
import com.raulshma.lenscast.camera.model.PhotoAspectRatio
import com.raulshma.lenscast.camera.model.PhotoCapturePlan
import com.raulshma.lenscast.camera.model.PhotoResolution
import com.raulshma.lenscast.core.BackupTargetPolicy
import com.raulshma.lenscast.core.StreamDefaults
import com.raulshma.lenscast.streaming.rtsp.RtspResolution
import com.raulshma.lenscast.streaming.rtsp.RtspVideoCodec

/**
 * Data Transfer Objects for the Web API.
 * These replace manual JSONObject construction with type-safe Moshi serialization.
 * Adapters are compile-time generated (moshi-kotlin-codegen) via @JsonClass.
 */

// ── Settings DTOs ──

@JsonClass(generateAdapter = true)
data class CameraSettingsDto(
    val exposureCompensation: Int = 0,
    val iso: Int? = null,
    val exposureTime: Long? = null,
    val focusMode: String = "AUTO",
    val focusDistance: Float? = null,
    val whiteBalance: String = "AUTO",
    val colorTemperature: Int? = null,
    val zoomRatio: Double = 1.0,
    val frameRate: Int = StreamDefaults.STREAM_FPS,
    val resolution: String = "FHD_1080P",
    val stabilization: Boolean = true,
    val hdrMode: String = "OFF",
    val sceneMode: String? = null,
    val nightVisionMode: String = "OFF",
    val outputRotation: Int = 0,
    val orientationLocked: Boolean = false,
)

/** One vertex of a zone sub-region ring, normalized to the upright picture (issue #36). */
@JsonClass(generateAdapter = true)
data class ZonePointDto(
    val x: Double = 0.0,
    val y: Double = 0.0,
)

/**
 * One disconnected sub-region of a main zone: an ordered polygon ring of
 * normalized picture points. A rectangle is its 4 corners in order.
 */
@JsonClass(generateAdapter = true)
data class ZonePolygonDto(
    val id: String = "",
    val points: List<ZonePointDto> = emptyList(),
)

@JsonClass(generateAdapter = true)
data class MaskingZoneDto(
    val id: String = "",
    val label: String = "",
    val enabled: Boolean = MaskingZone.DEFAULT.enabled,
    val type: String = MaskingZone.DEFAULT.type.name,
    // Legacy rectangle mirror: the first sub-region's bounds, kept so a
    // client too old for `polygons` still paints the zone's main area.
    val x: Double = MaskingZone.DEFAULT.x.toDouble(),
    val y: Double = MaskingZone.DEFAULT.y.toDouble(),
    val width: Double = MaskingZone.DEFAULT.width.toDouble(),
    val height: Double = MaskingZone.DEFAULT.height.toDouble(),
    val pixelateSize: Int = MaskingZone.DEFAULT.pixelateSize,
    val blurRadius: Double = MaskingZone.DEFAULT.blurRadius.toDouble(),
    /**
     * Sub-region rings. Absent on a legacy payload, whose rectangle fields
     * then describe the one sub-region; an explicitly empty list is a real
     * zone that paints nothing.
     */
    val polygons: List<ZonePolygonDto>? = null,
    /**
     * The editor's paint for this main zone (issue #36): a `#rrggbb` string
     * the console assigns so every main zone is told apart by colour. Blank
     * on zones saved before colours were stored — the editor then falls back
     * to its palette by list position.
     */
    val color: String = MaskingZone.DEFAULT.color,
)

@JsonClass(generateAdapter = true)
data class MotionZoneDto(
    val id: String = "",
    val label: String = "",
    val enabled: Boolean = MotionZone.DEFAULT.enabled,
    // Legacy rectangle mirror: the first sub-region's bounds (see MaskingZoneDto).
    val x: Double = MotionZone.DEFAULT.x.toDouble(),
    val y: Double = MotionZone.DEFAULT.y.toDouble(),
    val width: Double = MotionZone.DEFAULT.width.toDouble(),
    val height: Double = MotionZone.DEFAULT.height.toDouble(),
    /**
     * Sub-region rings. Absent on a legacy payload, whose rectangle fields
     * then describe the one sub-region; an explicitly empty list is a real
     * zone that watches nothing.
     */
    val polygons: List<ZonePolygonDto>? = null,
    /** The editor's paint for this main zone (see [MaskingZoneDto.color]). */
    val color: String = MotionZone.DEFAULT.color,
)

@JsonClass(generateAdapter = true)
data class StreamingSettingsDto(
    val port: Int = StreamDefaults.WEB_PORT,
    /**
     * The web listener's bind setting (issue #44): "all" (the default —
     * every interface), "loopback" (127.0.0.1 only, for a local reverse
     * proxy), or a custom IP literal (e.g. a Tailscale 100.x address). A
     * custom address no interface holds fails the server start closed —
     * it never falls back to all interfaces.
     */
    val bindAddress: String = StreamDefaults.WEB_BIND_DEFAULT,
    val webStreamingEnabled: Boolean = true,
    val jpegQuality: Int = StreamDefaults.JPEG_QUALITY,
    val showPreview: Boolean = true,
    val streamAudioEnabled: Boolean = true,
    val streamAudioBitrateKbps: Int = StreamDefaults.AUDIO_BITRATE_KBPS,
    val streamAudioChannels: Int = StreamDefaults.AUDIO_CHANNELS,
    val streamAudioEchoCancellation: Boolean = true,
    val streamAudioGainBoost: Boolean = false,
    val skinSmoothingPercent: Int = StreamDefaults.SMOOTHING_MIN_PERCENT,
    val videoBitrateKbps: Int = StreamDefaults.BITRATE_AUTO_KBPS,
    val recordingBitrateKbps: Int = StreamDefaults.BITRATE_AUTO_KBPS,
    val recordingAudioEnabled: Boolean = true,
    val rtspEnabled: Boolean = false,
    /**
     * The RTSP listener's own TLS setting (issue #18): rtsps:// when true,
     * independent of `httpsEnabled` — an HTTPS dashboard no longer forces
     * the RTSP listener to TLS.
     */
    val rtspTlsEnabled: Boolean = false,
    /** Advertise Basic instead of Digest for incompatibly strict clients. */
    val rtspBasicAuthCompat: Boolean = StreamDefaults.RTSP_BASIC_AUTH_COMPAT_DEFAULT,
    val rtspPort: Int = StreamDefaults.RTSP_PORT,
    /**
     * The RTSP listener's own bind setting (issue #44) — independent of
     * [bindAddress]: "all" (the default dual-stack wildcard), "loopback",
     * or a custom IP literal, with the same fail-closed start semantics.
     */
    val rtspBindAddress: String = StreamDefaults.RTSP_BIND_DEFAULT,
    val rtspInputFormat: String = StreamDefaults.RTSP_INPUT_FORMAT_AUTO,
    /** The RTSP output resolution wire name: "480p" | "720p" | "720p43" | "1080p" | "1080p43" | "1440p" | "2160p". */
    val rtspResolution: String = RtspResolution.DEFAULT_WIRE_NAME,
    /**
     * The RTSP video codec wire name: "h264" | "h265". Persisted as
     * `rtsp_video_codec` and re-applied on process start; a live swap
     * restarts the RTSP output via its NEEDS_RESTART ladder.
     */
    val rtspVideoCodec: String = RtspVideoCodec.DEFAULT_WIRE_NAME,
    /**
     * The RTMP push output (publish to an RTMP/RTMPS server), off by default.
     * Unlike the WHIP bearer token the push URL round-trips over the Web API
     * raw: validity is judged at start time by RtmpUrl.parse (scheme + host +
     * H.264 codec), a readable error beats silently "fixing" a pasted target.
     */
    val rtmpEnabled: Boolean = false,
    /**
     * The push target: `rtmp(s)://[user:pass@]host[:port]/app/streamKey`.
     * A [Secret]: the URL embeds the stream key, a credential that never
     * round-trips (see docs/rtmp.md) — accepted on PUT, always blank in
     * responses; an empty update keeps the stored URL.
     */
    val rtmpUrl: Secret = Secret(""),
    /**
     * The WHIP push output (WebRTC-HTTP egress, RFC 9725), off by default.
     * Like the RTMP push URL it round-trips over the Web API, but the
     * endpoint carries no embedded secret; the bearer token rides [whipToken].
     */
    val whipEnabled: Boolean = false,
    /** The WHIP endpoint: `http(s)://[user:pass@]host[:port]/endpoint`. */
    val whipUrl: String = "",
    /**
     * The WHIP bearer token. A [Secret]: accepted on PUT, persisted raw, and
     * always serialized blank in responses; an empty update keeps the
     * stored token.
     */
    val whipToken: Secret = Secret(""),
    /**
     * The one STUN server for one-shot ICE gathering, `host[:port]`; blank
     * (the default) means no iceServers — host candidates only, i.e.
     * LAN-only reachability with no third-party STUN contact.
     */
    val whipStunServer: String = StreamDefaults.WHIP_STUN_SERVER,
    /**
     * The SRT push output (publish MPEG-TS over SRT to an `srt://` listener),
     * off by default. H.264 only, like the RTMP push — the encoded-AU tap is
     * the same one.
     */
    val srtEnabled: Boolean = false,
    /**
     * The SRT push target: `srt://[user:pass@]host[:port][?streamid=…]`.
     * A [Secret]: the userinfo and stream id are credentials, so PUT carries
     * it and responses are always blank; an empty update keeps the stored URL.
     */
    val srtUrl: Secret = Secret(""),
    val adaptiveBitrateEnabled: Boolean = false,
    /**
     * The adaptive ENCODED-video bitrate: measured encoded-sink throughput
     * (RTSP RTP / WS video / HLS writes) + thermal scale the encoder's live
     * target within [StreamDefaults.VIDEO_BITRATE_MIN]..configured, through
     * the pure EncodedBitratePolicy. Off by default like [adaptiveBitrateEnabled].
     */
    val adaptiveEncodedBitrateEnabled: Boolean = false,
    /**
     * The RTSP low-res sub-stream (rtsp://…/sub): a fixed 480p H.264 second
     * encode for NVR detect roles, served only while the RTSP output runs.
     */
    val rtspSubStreamEnabled: Boolean = false,
    /**
     * The HLS DVR window in segments: 0 keeps the sliding live playlist;
     * above that the playlist renders as EVENT with seekable history
     * (≈2 s per segment, up to [StreamDefaults.HLS_DVR_SEGMENTS_MAX]).
     */
    val hlsDvrSegments: Int = StreamDefaults.HLS_DVR_SEGMENTS_DEFAULT,
    val overlayEnabled: Boolean = OverlaySettings.DEFAULT.enabled,
    val showTimestamp: Boolean = OverlaySettings.DEFAULT.showTimestamp,
    val timestampFormat: String = OverlaySettings.DEFAULT.timestampFormat,
    val showBranding: Boolean = OverlaySettings.DEFAULT.showBranding,
    val brandingText: String = OverlaySettings.DEFAULT.brandingText,
    val showStatus: Boolean = OverlaySettings.DEFAULT.showStatus,
    val showIlluminance: Boolean = OverlaySettings.DEFAULT.showIlluminance,
    val showCustomText: Boolean = OverlaySettings.DEFAULT.showCustomText,
    val customText: String = OverlaySettings.DEFAULT.customText,
    val overlayPosition: String = OverlaySettings.DEFAULT.position.name,
    val overlayFontSize: Int = OverlaySettings.DEFAULT.fontSize,
    val overlayTextColor: String = OverlaySettings.DEFAULT.textColor,
    val overlayBackgroundColor: String = OverlaySettings.DEFAULT.backgroundColor,
    val overlayPadding: Int = OverlaySettings.DEFAULT.padding,
    val overlayLineHeight: Int = OverlaySettings.DEFAULT.lineHeight,
    val maskingEnabled: Boolean = false,
    val maskingZones: List<MaskingZoneDto> = emptyList(),
    val watchdogEnabled: Boolean = StreamDefaults.WATCHDOG_ENABLED_DEFAULT,
    /**
     * The MJPEG stale-client reap (issue #38): on (default) the pump
     * terminates viewer streams parked on a dead frame source; off restores
     * the historical wait-forever behavior.
     */
    val mjpegStaleReapEnabled: Boolean = StreamDefaults.MJPEG_STALE_REAP_ENABLED_DEFAULT,
    val watchdogMaxRetries: Int = StreamDefaults.WATCHDOG_MAX_RETRIES,
    val watchdogCheckIntervalSeconds: Int = StreamDefaults.WATCHDOG_CHECK_INTERVAL_SECONDS,
    /**
     * The FSI camera-resume prompt (blueprint P1 item 11): opt-in, default
     * OFF. When a process death or reboot lands the app back in the
     * SERVER-ONLY state with the journal still recording live outputs, the
     * prompt posts a full-screen-intent notification (high-priority content
     * tap when the FSI permission is revoked) that restarts the
     * journal-recorded outputs while visible — the only unattended path
     * that restores CAMERA. Off by default because it lights the screen.
     */
    val fsiCameraResumeEnabled: Boolean = false,
    val mdnsEnabled: Boolean = true,
    val motionDetectionEnabled: Boolean = false,
    val motionSensitivityPercent: Int = StreamDefaults.MOTION_SENSITIVITY_PERCENT_DEFAULT,
    val motionZones: List<MotionZoneDto> = emptyList(),
    val motionRecordingEnabled: Boolean = false,
    val motionPreRollSeconds: Int = StreamDefaults.MOTION_PRE_ROLL_SECONDS_DEFAULT,
    val motionPostRollSeconds: Int = StreamDefaults.MOTION_POST_ROLL_SECONDS_DEFAULT,
    val motionArmScheduleEnabled: Boolean = false,
    val motionArmStartMinute: Int = StreamDefaults.MOTION_ARM_START_MINUTE_DEFAULT,
    val motionArmEndMinute: Int = StreamDefaults.MOTION_ARM_END_MINUTE_DEFAULT,
    /**
     * The arm schedule's day-of-week mask: bit 0 = Monday … bit 6 = Sunday
     * (127 = every day, the default — the schedule stays time-of-day-only
     * unless a day is explicitly cleared).
     */
    val motionArmDaysMask: Int = StreamDefaults.MOTION_ARM_DAYS_MASK_DEFAULT,
    val soundDetectionEnabled: Boolean = false,
    val soundThresholdPercent: Int = StreamDefaults.SOUND_THRESHOLD_PERCENT_DEFAULT,
    /** Sound trigger threshold rides a tracked ambient noise floor (adaptive). */
    val soundAdaptiveNoiseFloor: Boolean = false,
    /** Sound events start a bounded clip (the motion post-roll duration). */
    val soundRecordingEnabled: Boolean = false,
    /** Minimum seconds between two motion events. */
    val motionCooldownSeconds: Int = StreamDefaults.MOTION_COOLDOWN_SECONDS_DEFAULT,
    /** Minimum seconds between two sound events. */
    val soundCooldownSeconds: Int = StreamDefaults.SOUND_COOLDOWN_SECONDS_DEFAULT,
    /** YAMNet sound classification on top of sound detection: annotate-only labels ride sound events. */
    val soundClassificationEnabled: Boolean = false,
    /** Minimum YAMNet confidence percent for a window's top label to count. */
    val soundClassificationConfidencePercent: Int = StreamDefaults.SOUND_CLASSIFICATION_PERCENT_DEFAULT,
    /**
     * The user-narrowed YAMNet allow-list (exact AudioSet class names). An
     * empty list folds back to the curated default on save ([com.raulshma.lenscast.capture.model.SoundClassPolicy]),
     * so a document that omits the list never silently disarms the gate.
     */
    val soundClassificationAllowedClasses: List<String> = emptyList(),
    /** YAMNet class triggers: a chosen class at/above the confidence floor fires an event of its own. */
    val soundTriggerEnabled: Boolean = false,
    /**
     * The chosen sound-trigger class set (exact AudioSet names). An empty
     * list folds back to the curated trigger default on save
     * ([com.raulshma.lenscast.capture.model.SoundClassPolicy]), the same
     * narrowing convention as the allow-list above.
     */
    val soundTriggerClasses: List<String> = emptyList(),
    val webhookEnabled: Boolean = false,
    val webhookUrl: String = "",
    /** Custom POST headers as a JSON `{"Name": "value"}` map string. */
    val webhookHeaders: String = "",
    val autoSiren: Boolean = false,
    val autoTorch: Boolean = false,
    val sirenDurationSeconds: Int = StreamDefaults.SIREN_DURATION_SECONDS_DEFAULT,
    val autoDeterrenceCooldownSeconds: Int = StreamDefaults.AUTO_DETERRENCE_COOLDOWN_SECONDS_DEFAULT,
    val backupEnabled: Boolean = false,
    val backupWifiOnly: Boolean = true,
    /** `"webdav"` or `"telegram"` — the BackupWorker's routing selection. */
    val backupTarget: String = BackupTargetPolicy.DEFAULT_WIRE_NAME,
    val backupWebdavUrl: String = "",
    val backupWebdavUsername: String = "",
    /**
     * The WebDAV password. A [Secret]: requests carry it, responses always
     * serialize it blank — the stored secret never round-trips; an empty
     * update keeps the stored password.
     */
    val backupWebdavPassword: Secret = Secret(""),
    val telegramChatId: String = "",
    /**
     * The Telegram bot token. A [Secret]: accepted on PUT, never serialized
     * back out; an empty update keeps the stored token.
     */
    val telegramBotToken: Secret = Secret(""),
    /** Whether the read-only API token path is armed. */
    val apiTokenEnabled: Boolean = false,
    /** True when a token hash is stored; the token and the hash never round-trip. */
    val apiTokenConfigured: Boolean = false,
    /**
     * Write-only plaintext token: the dashboard generates it client-side and
     * sends it once; the server stores only its SHA-256 hex hash and this
     * field always serializes blank (a [Secret]). The one layered exception
     * to the plain keep-or-overwrite rule — a hash-and-gate on the enable
     * flag — lives in the PUT path (see the Web API Settings Handler).
     */
    val apiToken: Secret = Secret(""),
    val httpsEnabled: Boolean = false,
    val audioDeviceId: String = "",
    val detectionNotificationsEnabled: Boolean = true,
    /**
     * Quiet hours for local detection alerts: heads-up notifications are
     * held inside the window (webhook/MQTT keep firing). Defaults 22:00→07:00.
     */
    val alertQuietHoursEnabled: Boolean = false,
    val alertQuietHoursStartMinute: Int = StreamDefaults.QUIET_HOURS_START_MINUTE_DEFAULT,
    val alertQuietHoursEndMinute: Int = StreamDefaults.QUIET_HOURS_END_MINUTE_DEFAULT,
    /**
     * The keep-awake hold behind the security-phone posture: while on, the
     * device CPU stays awake for the process's whole life, so the automation
     * engine (a poll loop with no alarms) keeps ticking with the screen
     * locked. On by default — unattended operation is the app's purpose, and
     * quitting releases the hold with the process.
     */
    val keepAwakeEnabled: Boolean = true,
    val tamperDetectionEnabled: Boolean = false,
    val mqttEnabled: Boolean = false,
    val mqttBrokerHost: String = "",
    val mqttBrokerPort: Int = StreamDefaults.MQTT_PORT_DEFAULT,
    val mqttUsername: String = "",
    /**
     * The MQTT broker password. A [Secret]: accepted on PUT, always
     * serialized blank in responses; an empty update keeps the stored
     * password.
     */
    val mqttPassword: Secret = Secret(""),
    val mqttTls: Boolean = false,
    val mqttDiscoveryPrefix: String = StreamDefaults.MQTT_DISCOVERY_PREFIX_DEFAULT,
    /**
     * MQTT telemetry (client events + periodic sensor readings: battery,
     * thermal, encoded bitrate, active clients) riding the alert publisher's
     * connection. Alerts and stream states are unaffected by this toggle.
     */
    val mqttTelemetryEnabled: Boolean = false,
    /**
     * Web Push alerts to subscribed browsers (RFC 8291/8292): the master
     * gate on the phone's push dispatches. Subscriptions themselves are
     * browser-session state managed through the /api/push routes, not this
     * settings document.
     */
    val pushEnabled: Boolean = false,
    /**
     * UnifiedPush alerts to registered receiver endpoints (an Android
     * distributor or any UnifiedPush app): an independent master gate.
     * Targets themselves are managed through the `/api/push/unifiedpush`
     * routes, not this settings document.
     */
    val unifiedPushEnabled: Boolean = false,
    /** Capture retention window in days; 0 keeps captures forever. */
    val captureRetentionDays: Int = StreamDefaults.RETENTION_DAYS_DISABLED,
    /** Detection-event retention window in days; 0 keeps events forever. */
    val eventRetentionDays: Int = StreamDefaults.RETENTION_DAYS_DISABLED,
    /**
     * Detection-statistics retention window in days; 0 keeps the lifetime
     * statistics forever. Independent of the event log's own window: the
     * statistics outlive the events they count.
     */
    val statsRetentionDays: Int = StreamDefaults.RETENTION_DAYS_DISABLED,
    /** Audit-trail retention window in days; 0 keeps the trail forever (subject to its entry cap). */
    val auditRetentionDays: Int = StreamDefaults.RETENTION_DAYS_DISABLED,
    /**
     * The capture-history storage quota in MB (100 MB–256 GiB): the oldest
     * captures age out once LensCast's media passes it.
     */
    val storageQuotaMb: Int = StreamDefaults.STORAGE_QUOTA_MB_DEFAULT,
    /**
     * Opt-in media-at-rest encryption (AES-256-GCM per file, one Keystore
     * key). Migration-free by design: flipping it never touches existing
     * media — every reader sniffs the per-file header, so plaintext and
     * encrypted captures coexist.
     */
    val mediaEncryptionEnabled: Boolean = false,
    /** ML object-detection gate on top of motion detection. */
    val mlDetectionEnabled: Boolean = false,
    /** Minimum ML confidence percent for a detected object to count. */
    val mlMinScorePercent: Int = StreamDefaults.ML_SCORE_PERCENT_DEFAULT,
    /** ML gate class groups: which detected classes count toward an alert. */
    val mlIncludePerson: Boolean = true,
    val mlIncludePets: Boolean = true,
    val mlIncludeVehicles: Boolean = true,
    /**
     * Response-only: the on-demand detection model's state —
     * `not_downloaded` | `downloading` | `ready` | `failed` (the
     * DownloadedModelStore wire names). Accepted-but-ignored on PUT; the
     * dashboard cannot write the model's lifecycle, only request its
     * download through the dedicated POST route.
     */
    val mlModelState: String = DownloadedModelStore.STATE_NOT_DOWNLOADED,
    /** Response-only: download progress 0..1; [DownloadedModelStore.PROGRESS_NONE] when none is running. */
    val mlModelProgress: Double = DownloadedModelStore.PROGRESS_NONE,
    /** Response-only: the failure reason when [mlModelState] is `failed`. */
    val mlModelError: String = "",
    /** Continuous NVR-style loop recording (chained bounded segments). */
    val continuousRecording: Boolean = false,
    val continuousSegmentMinutes: Int = StreamDefaults.CONTINUOUS_SEGMENT_MINUTES_DEFAULT,
    /** ONVIF Profile S device endpoint + WS-Discovery responder. */
    val onvifEnabled: Boolean = false,
    /**
     * Eco idle-fps mode: while the device is off charger, thermal is NORMAL,
     * and no stream consumer is connected (no MJPEG/RTSP/WS clients, no HLS
     * fetch, no RTMP push), the frame rate drops to the eco floor
     * ([StreamDefaults.ECO_IDLE_FPS]) and live-audio encoding pauses; the
     * first client, charger, or thermal event restores the full rate.
     */
    val ecoIdleFpsEnabled: Boolean = false,
    /** Photo resolution mode: `"MAX"` (full standard sensor) | `"MATCH_STREAM"` (video-tier bound). */
    val photoResolution: String = PhotoResolution.MAX.name,
    /** Photo frame aspect ratio: `"R16_9"` | `"R4_3"`. */
    val photoAspectRatio: String = PhotoAspectRatio.R16_9.name,
    /** Still photo JPEG encoder quality (60–100). */
    val photoJpegQuality: Int = PhotoCapturePlan.PHOTO_JPEG_QUALITY_DEFAULT,
    /** Prioritize still image quality over capture latency. */
    val photoMaximizeQuality: Boolean = false,
    /** Capture DNG RAW alongside JPEG when supported by the bound camera. */
    val rawCaptureEnabled: Boolean = false,
)

@JsonClass(generateAdapter = true)
data class SettingsResponseDto(
    val camera: CameraSettingsDto,
    val streaming: StreamingSettingsDto,
)

@JsonClass(generateAdapter = true)
data class SettingsUpdateRequestDto(
    val camera: CameraSettingsDto? = null,
    val streaming: StreamingSettingsDto? = null,
)

// ── Web UI Layout DTOs ──

/** The inspector column's persisted width and display state. */
@JsonClass(generateAdapter = true)
data class WebUiColumnDto(
    val widthPx: Int = StreamDefaults.COLUMN_WIDTH_DEFAULT_PX,
    val widthPreset: String = "default",
    val collapsed: Boolean = false,
)

/**
 * One built-in or custom section placement. [id] identifies the placement
 * (including a custom section's identity); [sectionId] identifies the built-in
 * catalog entry, or the custom section's derived id.
 */
@JsonClass(generateAdapter = true)
data class WebUiSectionPlacementDto(
    val id: String = "",
    val kind: String = "builtin",
    val sectionId: String = "",
    val visible: Boolean = true,
    val collapsed: Boolean = false,
    val hiddenItems: List<String> = emptyList(),
    val customTitle: String? = null,
    val items: List<String> = emptyList(),
)

/** A named, recursively sanitized snapshot of a column and its placements. */
@JsonClass(generateAdapter = true)
data class WebUiLayoutPresetDto(
    val id: String = "",
    val name: String = "",
    val column: WebUiColumnDto = WebUiColumnDto(),
    val sections: List<WebUiSectionPlacementDto> = WebUiLayoutDto.defaultSections(),
)

/**
 * GET/PUT /api/ui/layout's persisted document. Every field has a constructor
 * default so partial documents decode; the server policy remains the single
 * owner of normalization and bounds before anything is returned or saved.
 */
@JsonClass(generateAdapter = true)
data class WebUiLayoutDto(
    val schemaVersion: Int = StreamDefaults.WEB_UI_LAYOUT_SCHEMA_VERSION,
    val updatedAtMs: Long = 0L,
    val activePresetId: String = "default",
    val column: WebUiColumnDto = WebUiColumnDto(),
    val sections: List<WebUiSectionPlacementDto> = defaultSections(),
    val presets: List<WebUiLayoutPresetDto> = emptyList(),
) {
    companion object {
        /** The five placements a fresh install and the Default preset use. */
        internal val DEFAULT_SECTION_IDS = listOf(
            "channels",
            "storage",
            "clients",
            "masking-quick",
            "system-info",
        )

        internal fun defaultSections(): List<WebUiSectionPlacementDto> =
            DEFAULT_SECTION_IDS.map { sectionId ->
                WebUiSectionPlacementDto(
                    id = sectionId,
                    kind = "builtin",
                    sectionId = sectionId,
                )
            }
    }
}

/**
 * The versioned settings-export envelope behind GET /api/settings/export:
 * the current settings document (secrets blanked, exactly as GET /api/settings
 * serializes them) plus the import-side identity fields. Import accepts this
 * envelope — or the bare settings document — and rejects unknown versions.
 */
@JsonClass(generateAdapter = true)
data class SettingsExportDto(
    val schemaVersion: Int = SETTINGS_SCHEMA_VERSION,
    val exportedAtMs: Long = 0,
    val app: String = APP_IDENTITY,
    val settings: SettingsResponseDto? = null,
) {
    companion object {
        /** Bumped only when the settings document's shape breaks decode compat. */
        const val SETTINGS_SCHEMA_VERSION = 1
        const val APP_IDENTITY = "lenscast"
    }
}

// ── Status DTOs ──

@JsonClass(generateAdapter = true)
data class StreamingStatusDto(
    val isActive: Boolean,
    val url: String,
    val webStreamingEnabled: Boolean = true,
    val webStreamingActive: Boolean = false,
    val clientCount: Int,
    val audioEnabled: Boolean,
    val audioUrl: String,
    val rtspEnabled: Boolean = false,
    val rtspStreamingActive: Boolean = false,
    val rtspUrl: String = "",
    val rtspError: String? = null,
    val rtspSubState: String? = null,
    /** The RTMP push output: enabled gate, live flag, and its lifecycle state. */
    val rtmpEnabled: Boolean = false,
    val rtmpActive: Boolean = false,
    val rtmpStatus: String = "idle",
    /** The readable reason while [rtmpStatus] is "error"; null otherwise. */
    val rtmpError: String? = null,
    /** The WHIP push output: enabled gate, live flag, and its lifecycle state. */
    val whipEnabled: Boolean = false,
    val whipActive: Boolean = false,
    val whipStatus: String = "idle",
    /** The readable reason while [whipStatus] is "error"; null otherwise. */
    val whipError: String? = null,
    /** The SRT push output: enabled gate, live flag, and its lifecycle state. */
    val srtEnabled: Boolean = false,
    val srtActive: Boolean = false,
    val srtStatus: String = "idle",
    /** The readable reason while [srtStatus] is "error"; null otherwise. */
    val srtError: String? = null,
    /** The push's measured round-trip time in ms (from full ACKs); null while not connected. */
    val srtRttMs: Int? = null,
    /** The live WHEP (WebRTC viewer) session count; absent on pre-WHEP firmware. */
    val whepClients: Int = 0,
)

@JsonClass(generateAdapter = true)
data class BatteryStatusDto(
    val level: Int,
    val isCharging: Boolean,
    val isPowerSaveMode: Boolean,
)

@JsonClass(generateAdapter = true)
data class StatusResponseDto(
    val streaming: StreamingStatusDto,
    val thermal: String,
    val camera: String,
    val battery: BatteryStatusDto,
    /** Live torch state, so the dashboard's toggles mirror the device instead of guessing. */
    val torchOn: Boolean = false,
    /** Live siren state, the siren toggle's device truth (auto-deterrence can start it). */
    val sirenActive: Boolean = false,
    /**
     * A live stream's camera bind is being denied because the device is
     * locked — the outputs run but no camera frames flow (the locked-mount
     * start's "on but black" state). Absent on older firmware; false when
     * the camera is delivering or nothing is streaming.
     */
    val cameraBlockedByLock: Boolean = false,
    /** The persisted zoom ratio the camera is currently applying. */
    val zoomRatio: Double = 1.0,
    /** The selected lens's camera id and label; null before the lens enumeration lands. */
    val lensId: String? = null,
    val lensLabel: String? = null,
    /** The device's live control ranges, so web sliders stop hardcoding bounds. */
    val zoomRange: RangeDto? = null,
    val exposureCompensationRange: RangeDto? = null,
    val isoRange: RangeDto? = null,
    val adaptiveBitrate: AdaptiveBitrateStatusDto? = null,
    val connectionQuality: ConnectionQualityStatusDto? = null,
    val watchdog: WatchdogStatusDto? = null,
    /**
     * The encoded pipeline's effective target bitrate in bps — the value the
     * adaptive encoded-bitrate ladder last set (or the configured default).
     * ONVIF profiles read the same number through the manager.
     */
    val encodedVideoBitrate: Int = 0,
    /**
     * The encoded lane's MEASURED stream status (issue #25): the encoder
     * output's real bitrate and frame rate, measured over a sliding window —
     * never a drain-rate artifact or an invented default. Null (absent on the
     * wire) while no encoded stream runs.
     */
    val encodedStream: EncodedStreamStatusDto? = null,
    /**
     * The WHEP (WebRTC preview) lane's MEASURED stream status (issue #25):
     * what libwebrtc actually sent to the viewers — the same sliding-window
     * bitrate/fps, summed over the live viewer sessions. Independent of
     * [encodedStream]: WHEP never crosses the shared encoder, so both may be
     * present at once. Null (absent on the wire) while no viewer session has
     * reported stats. Absent on pre-issue-25 firmware.
     */
    val whepStream: WhepStreamStatusDto? = null,
    /** Upper bound of the target range applied at bind, independent of measured encoder throughput. */
    val sessionMaxFps: Int? = null,
    val analysisSize: String? = null,
    /** Smoothed ambient illuminance; absent while no demand gate is active or no sample has arrived. */
    val illuminanceLux: Int? = null,
    /**
     * Whether the device exposes an ambient-light sensor. The device always
     * answers true or false; null is only what a payload from before the key
     * existed decodes to — the companion reads an older device's silence as
     * "no answer", never as the false claim a `false` default would invent.
     */
    val lightSensorAvailable: Boolean? = null,
    /** Whether the bound camera supports RAW+JPEG still capture (`OUTPUT_FORMAT_RAW_JPEG`); null as above on a pre-key payload. */
    val rawCaptureSupported: Boolean? = null,
    /**
     * Gallery freshness signal for the web gallery's "N new" affordance: the
     * capture-history size and its newest timestamp, read off the same store
     * snapshot /api/gallery serves. The pair (not either alone) distinguishes
     * a fresh capture (latest rises) from a delete elsewhere (count falls) —
     * and because the status lane pushes every second, the gallery learns of
     * new captures without a second streaming surface. Zero on both until the
     * store wires a signal (older firmware simply never carries the keys).
     */
    val mediaCount: Int = 0,
    val latestMediaTimestamp: Long = 0,
)

/** A device control range, min inclusive / max inclusive. */
@JsonClass(generateAdapter = true)
data class RangeDto(
    val min: Double,
    val max: Double,
)

@JsonClass(generateAdapter = true)
data class WatchdogStatusDto(
    val enabled: Boolean,
    val status: String,
    val consecutiveFailures: Int,
    val totalRecoveries: Int,
    val lastRecoveryTimestamp: Long,
    val lastFailureReason: String? = null,
)

@JsonClass(generateAdapter = true)
data class AdaptiveBitrateStatusDto(
    val enabled: Boolean,
    val qualityLevel: String,
    val currentQuality: Int,
    val targetQuality: Int,
    val currentFps: Int,
    val targetFps: Int,
    val estimatedBandwidthKbps: Int,
    val minClientThroughputKbps: Int,
    val activeClients: Int,
    val adjustmentCount: Int,
)

@JsonClass(generateAdapter = true)
data class ConnectionQualityStatusDto(
    val qualityLevel: String,
    val estimatedBandwidthKbps: Int,
    val avgThroughputKbps: Int,
    val minThroughputKbps: Int,
    val worstLatencyMs: Long,
    val avgFrameSizeBytes: Int,
    val totalBytesSent: Long,
    val activeClients: Int,
    val framesPerSecond: Double,
    val clientDetails: Map<String, ClientConnectionDetailDto>,
)

@JsonClass(generateAdapter = true)
data class ClientConnectionDetailDto(
    val framesSent: Long,
    val bytesSent: Long,
    val avgThroughputKbps: Int,
    val lastFrameSizeBytes: Int,
    val lastSendDurationMs: Long,
)

/**
 * The encoded lane's measured-stream block (issue #25): what the shared
 * encoder actually produced, measured over a sliding window at the encoder
 * output — measuredBitrateKbps/fps decay to 0 when the encoder stalls or
 * stops (and the whole block goes null then), while targetBitrateKbps is the
 * configured target the adaptive ladder drives. Presence IS the running
 * fact — the block is omitted on the wire while no encoded stream runs —
 * so there is no redundant running flag. Absent on pre-issue-25 firmware;
 * every dashboard consumer must treat it as optional.
 */
@JsonClass(generateAdapter = true)
data class EncodedStreamStatusDto(
    val measuredBitrateKbps: Int,
    val fps: Double,
    val targetBitrateKbps: Int,
    val codec: String,
    val width: Int,
    val height: Int,
    /**
     * Where the encoded sinks' lane sits on the quality ladder (issue #41):
     * the level the adaptive ladder adapts through, graded over the drain
     * rate the sinks report (`EXCELLENT` | `GOOD` | `FAIR` | `POOR` |
     * `CRITICAL`). Absent on pre-issue-41 firmware — null here is only what
     * such a payload decodes to (the device always grades a measured block).
     */
    val qualityLevel: String? = null,
)

/**
 * The WHEP lane's measured-stream block (issue #25): what libwebrtc sent to
 * the WebRTC preview's viewers, measured over a sliding window at the
 * session send side and summed over the live viewer sessions — there is no
 * shared encoder here, so there is no configured target or geometry to
 * carry. [codec] is the negotiated codec's lowercase wire name (`vp8`,
 * `h264`); it and [width]/[height] are what the busiest viewer's session
 * reported and are omitted on the wire until a report resolved them.
 * measuredBitrateKbps/fps decay to 0 when the sends stall; presence IS the
 * fact that viewers are being measured — the block is omitted while none
 * has reported. Absent on pre-issue-25 firmware; every dashboard consumer
 * must treat it as optional.
 *
 * [roundTripTimeMs], [packetLossPercent] and [qualityLevel] are what the
 * viewers' receivers reported back about the path (issue #41): the
 * describing session's last round trip, the share of its packets the viewer
 * never got over the loss window, and the level those two grade to (the
 * same vocabulary as the encoded block's). Each is omitted on the wire
 * until a report established it, and all three are absent on pre-issue-41
 * firmware.
 */
@JsonClass(generateAdapter = true)
data class WhepStreamStatusDto(
    val measuredBitrateKbps: Int,
    val fps: Double,
    val codec: String? = null,
    val width: Int? = null,
    val height: Int? = null,
    val roundTripTimeMs: Double? = null,
    val packetLossPercent: Double? = null,
    val qualityLevel: String? = null,
)

// ── API Response DTOs ──

@JsonClass(generateAdapter = true)
data class SuccessResponse(
    val success: Boolean = true,
    /** Optional client-facing reason on a refused 200-carrier write. */
    val error: String? = null,
)

/**
 * POST /api/system/restart — the additive extension of [SuccessResponse]: a
 * success serializes as exactly the old `{"success":true}` (nulls omitted on
 * the wire), while the typed refusal (unattended-reliability-blueprint.md
 * P0-B item 8, restart-reliability.md §5 option D) adds `success:false` plus
 * a machine-readable [reason] the dashboard maps to a localized message and
 * a device-side [hint] fallback. The refusal answers BEFORE the quit seam
 * runs — the button can never read a silent no-op as a restart.
 *
 * Wave 4's soft mode (P1 item 9) extends the shape additively: the soft
 * answers carry [mode]`:"soft"` — `{"success":true,"mode":"soft"}` is the
 * ACKNOWLEDGMENT (accepted, the ladder launching off the request thread,
 * whose verdict lands in the device log — the ladder's stop step tears down
 * the listener socket the request rode on, so a verdict awaited inline was
 * never deliverable). The server's own soft answer is that acknowledgment,
 * unconditionally; the typed soft refusal (`success:false` +
 * [reason]`:"soft_restart_failed"` + [step] + [hint]) survives only as the
 * dashboard's locally synthesized answer when a dropped-connection poll
 * window closes without the re-armed server answering. The deep restart's
 * answers never carry [mode], so the legacy wire contract
 * (`{"success":true}`) stays byte-identical.
 */
@JsonClass(generateAdapter = true)
data class SystemRestartResponse(
    val success: Boolean = true,
    /** The restart mode actually run; `"soft"` on the soft ladder, absent for the deep (process) restart. */
    val mode: String? = null,
    /** Machine-readable refusal reason ("exact_alarm_not_granted", "soft_restart_failed"); null on success. */
    val reason: String? = null,
    /** The soft-restart failure step ("rebindCamera", "startServer"); null otherwise — the server never carries it; the dashboard synthesizes "startServer" for its poll-window refusal. */
    val step: String? = null,
    /** Device-side fallback text for the refusal; the dashboard's own localized message wins. */
    val hint: String? = null,
)

/**
 * POST /api/system/reset-camera (unattended-reliability-blueprint.md P1
 * item 10) — the targeted camera-subsystem recovery the market was missing:
 * one bounded `rebindUseCases` lever without touching the server (the
 * server NEVER stops — that is what separates this from the soft restart).
 * [verdict] carries the [com.raulshma.lenscast.camera.model.CameraErrorPolicy]
 * wire name that drove the answer (`REBIND`, `CAMERAX_HANDLES`,
 * `REBOOT_REQUIRED`, `WAIT_CAMERA_ADDED`), so the dashboard can tell "the
 * lever fired" from "the taxonomy says reboot the phone" from "the bounded
 * budget is spent". Success is `{"success":true,"verdict":"REBIND"}`;
 * every failure is typed ([reason]) instead of a bare 200.
 */
@JsonClass(generateAdapter = true)
data class CameraResetResponse(
    val success: Boolean = true,
    /** The CameraErrorPolicy verdict that drove the answer; null only on a handler-level error. */
    val verdict: String? = null,
    /** Machine-readable failure reason ("rebind_denied", "rebind_budget_spent", "camera_removed"); null on success. */
    val reason: String? = null,
    /** Device-side fallback text for the failure; the dashboard's own localized message wins. */
    val hint: String? = null,
)

/**
 * POST /api/recording/start — the additive extension of [SuccessResponse],
 * in the shape of [SystemRestartResponse]: a taken start serializes as
 * exactly the old `{"success":true}` (nulls omitted on the wire), while a
 * refused one answers `success:false` plus a machine-readable [reason] the
 * dashboard maps to a localized message and a device-side [hint] fallback.
 * The route used to answer success for every start, including the ones the
 * service dropped on arrival — a start while any recording was live
 * (issue #31) — so the client showed a recording that never existed.
 */
@JsonClass(generateAdapter = true)
data class RecordingStartResponse(
    val success: Boolean = true,
    /** Machine-readable refusal reason ("recording_active", "recording_finalizing", "start_denied"); null on success. */
    val reason: String? = null,
    /** Device-side fallback text for the refusal; the dashboard's own localized message wins. */
    val hint: String? = null,
)

@JsonClass(generateAdapter = true)
data class ErrorResponse(val success: Boolean = false, val error: String)

@JsonClass(generateAdapter = true)
data class StreamActionResponse(
    val success: Boolean = true,
    val isActive: Boolean = false,
    val url: String? = null,
    val error: String? = null,
)

@JsonClass(generateAdapter = true)
data class CaptureResponse(
    val success: Boolean = true,
    val fileName: String? = null,
    val error: String? = null,
)

// ── Lens DTOs ──

@JsonClass(generateAdapter = true)
data class LensDto(
    val index: Int,
    val id: String,
    /** English base label — kept so stale cached dashboards still render something
     * (telephoto bases are now generic ratios, e.g. "3.4x", not the old fixed bands). */
    val label: String,
    /**
     * Display role — a LensLabelKind name ("WIDE", "FRONT", "ULTRAWIDE",
     * "ZOOM", …) — the dashboard builds its localized chip label from this
     * instead of the English label. Null on a payload from before the field
     * existed, so the companion decodes an older device's lens list instead
     * of refusing it.
     */
    val kind: String? = null,
    val focalLength: Double,
    /**
     * Magnification relative to the main wide lens for ZOOM lenses; null for
     * other kinds or when the 1x reference is unknown (dashboard falls back
     * to the focal length). Absent on pre-generic firmware.
     */
    val zoomRatio: Double? = null,
    val isFront: Boolean,
    val selected: Boolean,
)

@JsonClass(generateAdapter = true)
data class LensesResponseDto(
    val lenses: List<LensDto>,
    val selectedIndex: Int,
)

@JsonClass(generateAdapter = true)
data class LensSelectRequest(val index: Int)

// ── Interval Capture DTOs ──

@JsonClass(generateAdapter = true)
data class IntervalCaptureStatusDto(
    val isRunning: Boolean,
    val completedCaptures: Int,
)

// ── Recording DTOs ──

@JsonClass(generateAdapter = true)
data class RecordingFailureDto(
    val reason: String,
    val detail: String? = null,
    val atMs: Long,
)

@JsonClass(generateAdapter = true)
data class RecordingStatusDto(
    val isRecording: Boolean,
    val elapsedSeconds: Int,
    val isScheduled: Boolean = false,
    val scheduledStartTimeMs: Long? = null,
    val lastFailure: RecordingFailureDto? = null,
)

// ── Gallery DTOs ──

@JsonClass(generateAdapter = true)
data class GalleryItemDto(
    val id: String,
    val type: String,
    val fileName: String,
    val timestamp: Long,
    val fileSizeBytes: Long,
    val durationMs: Long,
    /** The user-marked favorite flag (app gallery star); false when unset. */
    val favorite: Boolean = false,
    /** Grid thumbnail: the downscaled photo route or the video frame route. */
    val thumbnailUrl: String,
    /** The full-size media route — the viewer's source for photos. */
    val url: String,
    val downloadUrl: String,
)

@JsonClass(generateAdapter = true)
data class GalleryResponseDto(
    val items: List<GalleryItemDto>,
    val total: Int,
    val page: Int = 0,
    val pageSize: Int = 0,
    val hasMore: Boolean = false,
)

@JsonClass(generateAdapter = true)
data class BatchDeleteRequest(val ids: List<String>)

@JsonClass(generateAdapter = true)
data class BatchDeleteResponse(
    val success: Boolean = true,
    val deleted: List<String>,
)

@JsonClass(generateAdapter = true)
data class BatchFavoriteRequest(
    val ids: List<String>,
    /** The flag to set (explicit value, never a toggle verb — the detection-ack precedent). */
    val favorite: Boolean,
)

@JsonClass(generateAdapter = true)
data class BatchFavoriteResponse(
    val success: Boolean = true,
    /** Ids whose flag actually changed (unknown ids skipped, re-setting the current value is a no-op). */
    val favorited: List<String>,
)

@JsonClass(generateAdapter = true)
data class TapFocusRequest(
    val x: Double,
    val y: Double,
)

@JsonClass(generateAdapter = true)
data class ZoomRequest(
    val zoomRatio: Double? = null,
    val ratio: Double? = null,
)

@JsonClass(generateAdapter = true)
data class TorchRequest(val enabled: Boolean? = null)

@JsonClass(generateAdapter = true)
data class StreamClientsResponseDto(
    val httpClients: List<String>,
    /** Connected HTTP viewers — the merged MJPEG (`mjpeg_*`) and muxed-TS (`ts_*`) count. */
    val httpCount: Int,
    val rtspCount: Int,
    val maxHttp: Int = StreamDefaults.MAX_HTTP_CLIENTS,
    /**
     * The connected RTSP sessions — the RTSP half of the client-parity
     * surface: id (the kick target for /api/stream/clients/{id}), remote
     * address, connect time, transport, the SETUPed media (`video`, `audio`,
     * or the sub-stream's `sub`), whether any PLAY landed, and delivered
     * video AUs.
     */
    val rtspClients: List<RtspClientDto> = emptyList(),
    /**
     * The remaining lanes' counts (issue #38), additive with 0 defaults so
     * older readers ignore them: [whepCount] live WHEP viewer sessions,
     * [h264Count] `/ws/video` (WebCodecs preview) sockets, [hlsCount]
     * distinct HLS viewer addresses inside the demand window, and the push
     * lanes' connected-phase counts (1 while RTMP/WHIP/SRT holds a
     * connected publisher session, else 0 — the device is the client there).
     */
    val whepCount: Int = 0,
    val h264Count: Int = 0,
    val hlsCount: Int = 0,
    val rtmpCount: Int = 0,
    val whipCount: Int = 0,
    val srtCount: Int = 0,
    /**
     * Each HTTP viewer's address (MJPEG or muxed-TS), by its id in [httpClients]
     * (issue #41) — additive like the lane counts, so older readers ignore it. The address
     * carries no port (the HTTP server's session exposes none — unlike the
     * RTSP roster's `remoteAddress`), and a viewer whose address is unknown
     * has no entry.
     */
    val httpClientAddresses: Map<String, String> = emptyMap(),
)

/** One connected RTSP session, additive to the clients DTO. */
@JsonClass(generateAdapter = true)
data class RtspClientDto(
    val id: String,
    val remoteAddress: String,
    val connectedAtMs: Long,
    val transport: String,
    val media: List<String> = emptyList(),
    val playing: Boolean = false,
    val framesSent: Long = 0,
)

// ── Detection Event DTOs ──

/**
 * One clip of an event. A motion session's clip follows the motion in
 * segments, and each is listed on the event by the same two fields the event
 * itself carried when it could have only one.
 */
@JsonClass(generateAdapter = true)
data class DetectionEventClipDto(
    val clipMediaId: Long,
    val clipFileName: String,
)

@JsonClass(generateAdapter = true)
data class DetectionEventDto(
    val id: String,
    val type: String,
    val source: String,
    val timestampMs: Long,
    val snapshotJpegBase64: String? = null,
    val dispatchedActions: List<String> = emptyList(),
    /** Labels of the motion zones that fired; empty for whole-frame or non-motion events. */
    val zones: List<String> = emptyList(),
    /** ML class labels (person, dog, car...) attached by the object-detection gate; empty when the gate is off. */
    val labels: List<String> = emptyList(),
    /** MediaStore numeric id of the motion clip once its bounded recording finalized; null until (or unless) linked. The first clip, on an event with several. */
    val clipMediaId: Long? = null,
    /** File name of the motion clip, linked together with [clipMediaId]. */
    val clipFileName: String? = null,
    /**
     * Every clip of the event, oldest first: a motion session that ran longer
     * than one segment lists them all. Empty until they finalize, and on
     * devices that predate the list — [clipMediaId] and [clipFileName] name
     * the one clip such an event can have.
     */
    val clips: List<DetectionEventClipDto> = emptyList(),
    /**
     * The photo the event's auto-capture saved, once it saved: the id of its
     * gallery entry — the gallery's own id space, which `/api/media/<id>` and
     * the gallery page resolve directly, unlike [clipMediaId]'s MediaStore
     * number — and its file name, linked together. Absent until it saved, and
     * on events that took no photo or predate the link.
     */
    val photoId: String? = null,
    /** File name of the event's photo, linked together with [photoId]. */
    val photoFileName: String? = null,
    /**
     * The dashboard deep link for the event: `#/gallery/<clipMediaId>` once a
     * clip is linked, else `#/events` — the value push notifications and the
     * MQTT/webhook bodies carry (see
     * [com.raulshma.lenscast.capture.model.DetectionEventDeepLink]). Null
     * never serializes, so the field is absent on error payloads.
     */
    val url: String? = null,
    /**
     * Motion diagnostics, on motion events only; null — and so absent — on
     * the other kinds and on events logged before they existed. The first two
     * are the detector's verdict at the trigger: the cells that changed inside
     * the zones, and the luma distance a cell had to move to count.
     */
    val changedCells: Int? = null,
    val threshold: Float? = null,
    /** The session's, first motion to last — written when it closes. */
    val durationMs: Long? = null,
    /** The most changed cells any of the session's episodes showed at once. */
    val peakChangedCells: Int? = null,
    /** `passed` | `no_verdict` | `off`. */
    val gateOutcome: String? = null,
    /** Which frame passed (`first_frame`, `second_frame`, `recheck`), or why there was no verdict. */
    val gateReason: String? = null,
    /** The score each label was seen at, by label. */
    val labelScores: Map<String, Float>? = null,
    /**
     * The detector's metric for the event — motion: the episode's peak luma
     * distance at the opening sample; sound: RMS percent; tamper: battery
     * percent. Absent on events recorded before the log persisted it.
     */
    val value: Double? = null,
    /** When the event was triaged read; absent while it stands unread, and on events recorded before ack existed. */
    val acknowledgedAtMs: Long? = null,
)

@JsonClass(generateAdapter = true)
data class DetectionEventsResponseDto(
    val events: List<DetectionEventDto>,
    val total: Int,
    /** Retained events nobody has triaged read yet — the unread badge's count, unfiltered by the list's facets. */
    val unread: Int = 0,
    /** The last loaded event's id when another cursor page stands behind it; absent at the end of the filtered log. */
    val nextBeforeId: String? = null,
)

/**
 * The bulk-ack-by-filter body: the same facets the list read takes, as a
 * JSON object. Every facet optional; absent facets do not filter.
 */
@JsonClass(generateAdapter = true)
data class DetectionEventFilterDto(
    val type: String? = null,
    val zones: List<String> = emptyList(),
    val labels: List<String> = emptyList(),
    val actions: List<String> = emptyList(),
    val gateOutcome: String? = null,
    val hasClip: Boolean? = null,
    val hasPhoto: Boolean? = null,
    val acknowledged: Boolean? = null,
    val q: String? = null,
    val fromMs: Long? = null,
    val toMs: Long? = null,
)

/**
 * POST /api/detection/events/ack's body: ack (or un-ack, with
 * [acknowledged] false) either the named [ids] or, when [filter] is
 * present, every retained event matching it.
 */
@JsonClass(generateAdapter = true)
data class AckEventsRequestDto(
    val ids: List<String> = emptyList(),
    val acknowledged: Boolean = true,
    val filter: DetectionEventFilterDto? = null,
)

/** The ack/delete verbs' answer: what was actually removed or re-stamped. */
@JsonClass(generateAdapter = true)
data class DetectionEventMutationResponseDto(
    val success: Boolean = true,
    val deletedIds: List<String> = emptyList(),
    val updatedCount: Int = 0,
)

// ── Detection Test-Alert DTOs ──

/**
 * The POST /api/detection/test answer: which alert sinks actually dispatched
 * the synthetic test alert (the same action names the event log uses —
 * `webhook`, `mqtt`, `notify`), so the dashboard can show a per-channel
 * verdict instead of a bare success flag.
 */
@JsonClass(generateAdapter = true)
data class DetectionTestResponseDto(
    val success: Boolean = true,
    val dispatchedActions: List<String> = emptyList(),
)

// ── Motion Capture DTOs ──

/**
 * The POST /api/detection/capture answer, and /capture/stop's: a start
 * answers `started` with the length limit it took; a stop answers `stopped`
 * with the file that landed — its grid shape, sample count, and size — or
 * `success` false and the reason no file did.
 */
@JsonClass(generateAdapter = true)
data class MotionCaptureResponseDto(
    val success: Boolean = true,
    /** `started` or `stopped`. */
    val state: String,
    /** The capture's length limit in seconds; a start's answer. */
    val seconds: Int? = null,
    /** Whether the file carries the raw Y plane under every grid. */
    val rawPlanes: Boolean = true,
    /** The upright grid's shape and the sensor's turn to upright; a stopped capture's answer. */
    val cols: Int? = null,
    val rows: Int? = null,
    val rotation: Int? = null,
    /** The file's name under the app's `cache/motion-capture/`. */
    val fileName: String? = null,
    val samples: Int? = null,
    val bytes: Long? = null,
    /** Frames that arrived faster than the writer took them; the file has a gap. */
    val droppedSamples: Int? = null,
    /** Why there is no file; omitted when one landed. */
    val error: String? = null,
)

/**
 * The POST /api/automation/test answer: whether the rule armed (its actions
 * fired once, restore pending) and which id is now armed, or the arm/restore
 * failure reason. `armedRuleId` null means nothing is armed after this call
 * (a failed arm, or a successful restore).
 */
@JsonClass(generateAdapter = true)
data class AutomationTestResponseDto(
    val success: Boolean = true,
    val armedRuleId: String? = null,
    val error: String? = null,
)

/** The POST /api/automation/test body: the rule to fire once. */
@JsonClass(generateAdapter = true)
data class AutomationTestArmRequestDto(
    val ruleId: String? = null,
)

// ── Audit Log DTOs ──

/** One audited action: a write-route dispatch or a login outcome. */
@JsonClass(generateAdapter = true)
data class AuditEntryDto(
    val timestampMs: Long,
    /** The action verb — `"$method $path"` for a route dispatch, `login.success` / `login.failed`. */
    val action: String,
    /** Human-readable context: the error message for failures. */
    val detail: String = "",
    /** `ok` or `error`. */
    val outcome: String = "ok",
    /**
     * The address the request came from (issue #41). Empty where none is
     * known and on entries recorded before the field existed.
     */
    val remoteIp: String = "",
    /** The entry's own id — the cursor paging anchor. Empty only on entries recorded before ids existed and not yet re-minted. */
    val id: String = "",
    /** The credential lane that acted: `session` | `basic` | `token` | `local`. Empty on pre-lane entries. */
    val actorKind: String = "",
    /** The caller's role: `admin` | `viewer`. Empty on pre-lane entries. */
    val role: String = "",
    /** The session token's public prefix (session lane only); empty otherwise. */
    val sessionPrefix: String = "",
)

@JsonClass(generateAdapter = true)
data class AuditLogResponseDto(
    val entries: List<AuditEntryDto>,
    val total: Int,
    /** The last loaded entry's id when another cursor page stands behind it; absent at the end of the filtered trail. */
    val nextBeforeId: String? = null,
)

// ── System Info DTOs ──

/**
 * GET /api/system — the headless-triage snapshot: what build is running, on
 * what device, for how long, and how the battery and storage are holding up.
 * Read-only; nothing here is writable.
 */
@JsonClass(generateAdapter = true)
data class SystemInfoResponseDto(
    val appVersion: String,
    val deviceModel: String,
    val deviceManufacturer: String,
    val androidVersion: String,
    val sdkInt: Int,
    /** Ms since the OS booted (elapsedRealtime) — the live session's age. */
    val osUptimeMs: Long,
    /** Ms since this process started; 0 when the platform cannot tell. */
    val processUptimeMs: Long,
    val battery: BatteryDetailDto,
    val storage: StorageInfoDto,
    /**
     * The torch strength ceiling the bound camera's HAL reports
     * (FLASH_INFO_STRENGTH_MAXIMUM_LEVEL); null when unknown — pre-33, no
     * flash unit, or the key is missing. A reported max of 1 is the
     * binary-torch fallback: the per-level API exists but the HAL drives no
     * brightness ladder, so a persisted strength level is silently a plain
     * on/off (the issue #16b "brightness does nothing" class — the
     * diagnostics here make that verdict visible without logcat).
     */
    val torchStrengthMaxLevel: Int? = null,
    /**
     * AlarmManager.canScheduleExactAlarms(): true with SCHEDULE_EXACT_ALARM
     * granted or the app on the power-save exemption list — the allowlist
     * already folds into the platform answer (restart-reliability.md §1.3).
     * Null below API 31, where exact alarms need no permission and there is
     * no grant to report. False is the dashboard-restart blocker: the
     * AppRelaunch relaunch alarm cannot arm (blueprint P0-B item 7).
     */
    val canScheduleExactAlarms: Boolean? = null,
    /**
     * The app is on the battery-optimization allowlist — the "Unrestricted"
     * state. Null only on a payload from firmware predating the field (the
     * device always answers): "no answer", never a fabricated verdict.
     */
    val isIgnoringBatteryOptimizations: Boolean? = null,
    /** The device is in doze (device-idle) mode at snapshot time; null as above on pre-field firmware. */
    val isDeviceInDozeMode: Boolean? = null,
    /**
     * The Settings > Battery per-app state as UNRESTRICTED / OPTIMIZED /
     * RESTRICTED (android-14-15-background-limits.md §4.2: Restricted
     * "fully prevents an app from running in the background" — no FGS
     * launches, existing FGS demoted, alarms untriggered; Unrestricted means
     * "alarms: no execution limits; network: unrestricted"). Derived
     * allowlist-first — see SystemWebHandler.batteryOptimizationState. Null
     * only on a payload from firmware predating the field.
     */
    val batteryOptimizationState: String? = null,
    /**
     * The crash-relaunch loop guard's state (blueprint P0 item 1's telemetry,
     * the deferred half of item 7): the persisted consecutive-crash count and
     * the derived verdict wire name. Absent only when the graph seam is not
     * wired (unit-test construction) — in production the journal always
     * answers, `crashCount 0` + `ARM` being the healthy shape.
     */
    val crashRelaunch: CrashRelaunchTelemetryDto? = null,
    /**
     * The alarm heartbeat's live state (blueprint P0 item 3's telemetry, the
     * deferred half of item 7): armed flag, consecutive-miss bookkeeping and
     * the last escalation tier the policy handed out (omitted until a verdict
     * exists). Absent only when the graph seam is not wired (unit-test
     * construction).
     */
    val heartbeat: HeartbeatTelemetryDto? = null,
)

/**
 * The crash-relaunch loop guard's telemetry block: [crashCount] is the
 * persisted consecutive-crash counter ([com.raulshma.lenscast.core.CrashMarkerJournal]),
 * [state] its derived verdict wire name — `ARM` (fresh or one-off; the next
 * crash relaunches at base delay), `BACKOFF` (a loop is forming; the relaunch
 * pace doubles) or `GIVE_UP` (the handler stopped arming; the OS sticky
 * restart is the only tier left).
 */
@JsonClass(generateAdapter = true)
data class CrashRelaunchTelemetryDto(
    val crashCount: Int,
    val state: String,
)

/**
 * The alarm heartbeat's telemetry block: [armed] mirrors the controller's
 * arming seam, [misses] the consecutive-miss bookkeeping, [tier] the last
 * escalation tier the policy emitted (`SOFT`, `MEDIUM`, `SOFT_RESTART`,
 * `RELAUNCH`) — omitted until a verdict exists (a healthy heartbeat carries
 * no tier).
 */
@JsonClass(generateAdapter = true)
data class HeartbeatTelemetryDto(
    val armed: Boolean,
    val misses: Int,
    val tier: String? = null,
)

/** Battery facts beyond the status DTO's level/charging trio. */
@JsonClass(generateAdapter = true)
data class BatteryDetailDto(
    val level: Int,
    val isCharging: Boolean,
    /** Tenths of a degree Celsius, as the platform reports it; null when absent. */
    val temperatureTenthsC: Int? = null,
    /** Millivolts; null when absent. */
    val voltageMillivolts: Int? = null,
    /** The platform's health constant name ("good", "overheat", ...); null when unknown. */
    val health: String? = null,
    /**
     * The battery charge counter (BATTERY_PROPERTY_CHARGE_COUNTER) in mAh;
     * null when the device does not report it. Full-charge drift across
     * months is the 24/7-device wear signal.
     */
    val batteryChargeCounterMah: Int? = null,
    /**
     * The instant battery current in microamperes
     * (BATTERY_PROPERTY_CURRENT_NOW), signed as the platform reports it —
     * the sign convention varies per device (negative usually charging);
     * null when unsupported.
     */
    val batteryCurrentMicroAmps: Int? = null,
    /**
     * The charge-cycle count (BATTERY_PROPERTY_CYCLE_COUNT, API 34+); null
     * below Android 14 or when the hardware does not track it.
     */
    val batteryCycleCount: Int? = null,
)

/** App-volume storage facts: configured quota plus live volume usage. */
@JsonClass(generateAdapter = true)
data class StorageInfoDto(
    /** LensCast media bytes tracked by the capture history. */
    val usedBytes: Long,
    /** The configured capture quota in bytes. */
    val quotaBytes: Long,
    /** Free bytes on the app's storage volume. */
    val freeBytes: Long,
    /** Total bytes on the app's storage volume. */
    val totalBytes: Long,
)

// ── Recording Session DTOs ──

/**
 * One NVR timeline session on GET /api/recordings/sessions: a video capture
 * from the history with an inferred end and an attributed trigger. The
 * trigger wire names are `manual` | `motion` | `sound` | `continuous` |
 * `scheduled` | `interval`. Creation-time provenance ([CaptureHistory.trigger])
 * answers directly; legacy entries without a stamp reconstruct `manual` /
 * `motion` / `sound` from overlapping detection events — a capture produced
 * by the continuous loop or a scheduled start was indistinguishable from a
 * manual one before the stamp existed.
 */
@JsonClass(generateAdapter = true)
data class RecordingSessionDto(
    val id: String,
    val startMs: Long,
    val endMs: Long,
    val trigger: String,
    /** The capture-history id behind the session; null when nothing is linked. */
    val mediaId: String? = null,
    /**
     * The wall-clock instant the file's first frame belongs to (issue #50);
     * when present, [startMs] is this origin rather than the save-finish
     * stamp. Omitted on rows that carry no origin (legacy/adopted captures).
     */
    val playbackStartMs: Long? = null,
    /** Whether the file carries an audio track; omitted when unknown. */
    val hasAudio: Boolean? = null,
    /**
     * `verified` | `approx` — how far [playbackStartMs] + the duration can
     * be trusted as a file-position mapping; omitted when there is no origin.
     */
    val timingQuality: String? = null,
)

/**
 * One detection marker on GET /api/recordings/sessions (issue #50): the
 * compact retained row (id, kind, detection instant, labels, event
 * duration) resolved against the day's footage. [status] is `ready` only
 * when the marker sits inside exactly one verified playback span — then
 * [mediaId] and [offsetMs] name the jump target (seek to `offsetMs` in
 * that capture). `unresolved` (a gap, an approximate span, deleted media)
 * and `ambiguous` (overlapping verified spans) markers stay visible with
 * no jump target, never a guessed one.
 */
@JsonClass(generateAdapter = true)
data class RecordingMarkerDto(
    val id: String,
    val type: String,
    val timestampMs: Long,
    val labels: List<String> = emptyList(),
    /** The event's own span when it has closed; omitted while open or on kinds without one. */
    val durationMs: Long? = null,
    /** `ready` | `unresolved` | `ambiguous`. */
    val status: String,
    /** The capture-history id to jump into; present only when [status] is `ready`. */
    val mediaId: String? = null,
    /** Milliseconds from the file's first frame to the marker; present only when `ready`. */
    val offsetMs: Long? = null,
)

@JsonClass(generateAdapter = true)
data class RecordingSessionsResponseDto(
    val sessions: List<RecordingSessionDto>,
    /**
     * The requested day as a half-open epoch-ms interval in [zoneId] —
     * 23 or 25 hours across a DST change — so the client draws the
     * timeline on the camera's clock, not its own (issue #50). Omitted by
     * older servers.
     */
    val dayStartMs: Long? = null,
    /** Exclusive end of [dayStartMs]'s day. */
    val dayEndMs: Long? = null,
    /** The camera's zone id (`TimeZone.getDefault().id`) the day was computed in. */
    val zoneId: String? = null,
    /**
     * The day's detection markers, oldest first, each resolved to a jump
     * target when one verifies (see [RecordingMarkerDto]). Sourced from
     * the retained marker index, so the day stays searchable past the
     * event log's 200-row cap. Empty on older servers.
     */
    val markers: List<RecordingMarkerDto> = emptyList(),
    /**
     * True when the retained marker history behind [markers] is at its
     * bound — older markers may have been evicted, so the day can be
     * incomplete. False guarantees nothing was dropped.
     */
    val markersTruncated: Boolean = false,
)

// ── Web Push DTOs ──

/**
 * GET /api/push/vapid-public — the VAPID server key for Web Push: the
 * 65-byte uncompressed P-256 point, base64url (the exact form the browser's
 * `pushManager.subscribe({ applicationServerKey })` consumes). Public by
 * design — it is a key, not a secret.
 */
@JsonClass(generateAdapter = true)
data class VapidPublicKeyDto(
    val publicKey: String,
)

/**
 * One stored browser push endpoint on GET /api/push/subscriptions, key
 * material redacted (`p256dh`/`auth` never leave the device): the list
 * exists for the dashboard's count/readout, not for redistribution.
 */
@JsonClass(generateAdapter = true)
data class PushSubscriptionDto(
    val endpoint: String,
    val createdAtMs: Long,
)

@JsonClass(generateAdapter = true)
data class PushSubscriptionsResponseDto(
    val subscriptions: List<PushSubscriptionDto>,
    val count: Int,
)

// ── UnifiedPush DTOs ──

/**
 * One registered UnifiedPush target on GET /api/push/unifiedpush. The
 * endpoint is the target's capability URL (a deliver-to address), listed so
 * a dashboard can remove it; the encryption key material never leaves the
 * device. [instance] is the distributor instance the receiver registered on,
 * [label] and [distributor] are informational.
 */
@JsonClass(generateAdapter = true)
data class UnifiedPushTargetDto(
    val endpoint: String,
    val instance: String,
    val label: String? = null,
    val distributor: String? = null,
    val createdAtMs: Long,
)

/**
 * GET /api/push/unifiedpush answer: the registered targets plus the camera's
 * VAPID public key, the value a receiver passes to
 * `UnifiedPush.register(context, instance, vapid = …)`. [maxTargets] is the
 * server's admission cap so a pairing client can fail early.
 */
@JsonClass(generateAdapter = true)
data class UnifiedPushTargetsResponseDto(
    val targets: List<UnifiedPushTargetDto>,
    val count: Int,
    val maxTargets: Int,
    val vapidPublicKey: String,
)

/** POST /api/push/unifiedpush answer; [error] is human-readable on rejection. */
@JsonClass(generateAdapter = true)
data class UnifiedPushRegisterResponseDto(
    val success: Boolean,
    val count: Int = 0,
    val error: String? = null,
)

/**
 * POST /api/push/unifiedpush/remove answer. [success] means the request was
 * well-formed (removal is idempotent, so a repeat retry still succeeds);
 * [removed] reports whether a target was actually present.
 */
@JsonClass(generateAdapter = true)
data class UnifiedPushRemoveResponseDto(
    val success: Boolean = true,
    val removed: Boolean = false,
)

// ── Detection Stats DTOs ──

/**
 * GET /api/detection/stats — the lifetime detection statistics: per-type
 * totals across three windows, a per-day series for the recent stretch, and
 * the most-fired zones/labels. Kept by their own store
 * (`DetectionStatsStore`) for as long as the statistics retention has them
 * — the event log's cap and window do not apply. DELETE on the same route
 * resets them.
 */
@JsonClass(generateAdapter = true)
data class DetectionStatsResponseDto(
    /** Event counts per wire-name type, per window. A window sums whole clock hours back to the hour holding its boundary, so it covers at least its own length. */
    val last24h: Map<String, Int>,
    val last7d: Map<String, Int>,
    val allTime: Map<String, Int>,
    /** Total events per UTC day ("yyyy-MM-dd"), oldest first, for the recent window. */
    val perDay: List<DailyCountDto>,
    /** Every event the statistics have counted since their last reset. */
    val totalEvents: Int,
    /** The most-fired motion-zone labels, most first. */
    val topZones: List<LabeledCountDto>,
    /** The most-seen ML class labels, most first. */
    val topLabels: List<LabeledCountDto>,
    /**
     * The motion pipeline's own counters. Unlike the windows above, which
     * count recorded events, these count since the app process started, and
     * they include what never became an event. Absent on a device without
     * them.
     */
    val motion: MotionCountersDto? = null,
)

/** What the motion detector and the gate have done since [sinceMs]; see [DetectionStatsResponseDto.motion]. */
@JsonClass(generateAdapter = true)
data class MotionCountersDto(
    /** When the counting started: the app process's start, in wall-clock ms. */
    val sinceMs: Long,
    /** Motion episodes the detector reported. */
    val episodes: Long,
    /** Episodes the gate let through on a class at or above the floor. */
    val gatePassed: Long,
    /** Episodes the gate suppressed: two frames with nothing allowed. */
    val gateSuppressed: Long,
    /** Episodes that passed with no verdict — no model, a failed inference, no frame. */
    val gateNoVerdict: Long,
    /** Motion sessions that opened: one event each. */
    val sessions: Long,
    /** Samples that re-seeded both backgrounds because most of the grid changed at once. */
    val rebaselines: Long,
)

@JsonClass(generateAdapter = true)
data class DailyCountDto(
    /** UTC day, "yyyy-MM-dd". */
    val day: String,
    val count: Int,
)

@JsonClass(generateAdapter = true)
data class LabeledCountDto(
    val label: String,
    val count: Int,
)

// ── Motion diagnostics DTOs ──

/**
 * GET /api/detection/motion/live — what the motion detector and the ML gate
 * see right now, for the Live stage's overlay: the cells that changed on the
 * latest sample, the level against the minimum area, the threshold, and the
 * gate's boxes when it has ruled. Meant to be polled, about five times a
 * second, and only while someone is watching.
 */
@JsonClass(generateAdapter = true)
data class MotionLiveDto(
    /**
     * True when no sample landed in the last two seconds — the camera is
     * off, or detection is idle — and nothing below is current. Only
     * [detections] may still be present then.
     */
    val stale: Boolean,
    val cols: Int? = null,
    val rows: Int? = null,
    /** The changed cells, bit-packed row-major from the upright picture's top-left, MSB first, base64: a set bit is a changed cell. */
    val changed: String? = null,
    /** Changed cells inside the zones: the count an episode is judged by. */
    val changedCells: Int? = null,
    /** The luma distance a cell had to move to count as changed. */
    val threshold: Float? = null,
    /** Changed cells an episode needs at the current sensitivity. */
    val minAreaCells: Int? = null,
    /** Whether this sample alone cleared the minimum area. */
    val hit: Boolean? = null,
    /** Whether a motion episode is open. */
    val active: Boolean? = null,
    /** The gate's last accepted detections, in upright picture fractions; empty until it rules on a frame. */
    val detections: List<MotionDetectionDto> = emptyList(),
)

/** One box the gate accepted on the scene. */
@JsonClass(generateAdapter = true)
data class MotionDetectionDto(
    val label: String,
    val score: Float,
    /** Where it sits in the upright picture, as fractions of its width and height from the top-left; null when the model gave no box. */
    val box: MotionBoxDto? = null,
)

@JsonClass(generateAdapter = true)
data class MotionBoxDto(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
)

/**
 * GET /api/detection/suppressed — the rolling record of episodes the ML gate
 * suppressed, newest first: what a user who is missing events reads to tell
 * the detector from the gate. Never part of the event log, and not exported.
 */
@JsonClass(generateAdapter = true)
data class SuppressedEpisodesResponseDto(
    val entries: List<SuppressedEpisodeDto>,
    /** How many the record keeps at most. */
    val cap: Int,
)

@JsonClass(generateAdapter = true)
data class SuppressedEpisodeDto(
    val id: String,
    val timestampMs: Long,
    /** Every label the gate's last frame found, with its score — whatever the confidence floor. */
    val labels: Map<String, Float>,
    val zones: List<String>,
    /** Changed cells inside the zones when the episode opened; absent when the detector did not report them. */
    val changedCells: Int? = null,
    val threshold: Float? = null,
    /** GET route of the snapshot, `/api/detection/suppressed/{id}/snapshot`. */
    val snapshotUrl: String,
)

/** GET /api/detection/suppressed/{id}/snapshot — the entry's snapshot, or none. */
@JsonClass(generateAdapter = true)
data class SuppressedSnapshotResponseDto(
    val snapshotJpegBase64: String? = null,
)

// ── Automation DTOs ──
//
// The rule itself is NOT cloned here: the wire shape IS the domain
// `com.raulshma.lenscast.automation.schedule.AutomationRule` (@JsonClass,
// same field names), embedded directly in [AutomationStateDto] and
// [AutomationUpdateRequestDto]. Only the read-only catalog projections and
// the envelope documents live here.

/**
 * One parameter of a catalog entry, as GET /api/automation publishes it: the
 * schema a rule editor needs to render and validate inputs. A projection of
 * [com.raulshma.lenscast.automation.schedule.AutomationParamSpec] —
 * read-only, the catalog is device truth and never accepted back on the wire.
 */
@JsonClass(generateAdapter = true)
data class AutomationCatalogParamDto(
    /** The exact wire key inside the rule's `params` maps. */
    val name: String = "",
    /** How the string value is interpreted: `"BOOL"` | `"INT"` | `"FLOAT"` | `"STRING"`. */
    val kind: String = "BOOL",
    /** Lower bound, or null for unbounded. */
    val min: Double? = null,
    /** Upper bound, or null for unbounded. */
    val max: Double? = null,
    /** When true, an absent parameter means "leave the current setting unchanged". */
    val optional: Boolean = false,
    /** The value an absent required or invalid value folds to; empty for optional params with no persisted default. */
    val defaultValue: String = "",
    /**
     * '0' is the auto/unlimited sentinel — clients may render an Auto toggle;
     * false = ordinary value.
     */
    val autoAtZero: Boolean = false,
    /**
     * The closed value set of a `"STRING"` param (canonical lowercase ids, in
     * display order); null for BOOL/INT/FLOAT params. Omitted on the wire
     * when null, like min/max.
     */
    val values: List<String>? = null,
)

/**
 * One action the automation engine can execute, as GET /api/automation
 * publishes it. A projection of
 * [com.raulshma.lenscast.automation.schedule.AutomationActionType] —
 * read-only, the catalog is device truth and never accepted back on the wire.
 * `group` and `icon` carry the picker decorations so both editors (app screen
 * and web dashboard) group and badge the entries from this one source.
 */
@JsonClass(generateAdapter = true)
data class AutomationCatalogActionDto(
    /** The action id an `AutomationRule.actions[].type` must name. */
    val id: String = "",
    /** The parameter schema, in display/contract order. */
    val params: List<AutomationCatalogParamDto> = emptyList(),
    /** What happens when the rule fires late: `"STATEFUL"` | `"ONESHOT"`. */
    val catchUp: String = "STATEFUL",
    /** Whether applying the action tears down/rebinds the live stream. */
    val interruptsStream: Boolean = false,
    /**
     * The picker group this entry lists under — a semantic id
     * (`"camera"`, `"light_sound"`, `"stream_capture"`, `"detection"`),
     * the single source both editors derive their grouped pickers from.
     */
    val group: String = "",
    /** The icon kind — a closed vocabulary (AutomationIconVocabulary); clients map kind → glyph. */
    val icon: String = "",
)

/**
 * One trigger a rule may fire on, as GET /api/automation publishes it. A
 * projection of
 * [com.raulshma.lenscast.automation.schedule.AutomationTriggerType] —
 * read-only device truth. `time_of_day`'s params list is empty: its
 * parameters are the rule's own `minuteOfDay`/`daysMask` fields, which the
 * editor renders as its dedicated time inputs.
 */
@JsonClass(generateAdapter = true)
data class AutomationCatalogTriggerDto(
    /** The trigger id an `AutomationRule.triggerType` must name. */
    val id: String = "",
    /** The parameter schema, in display/contract order. */
    val params: List<AutomationCatalogParamDto> = emptyList(),
    /**
     * The picker group this entry lists under — a semantic id
     * (`"schedule"`, `"device_events"`, `"power"`, `"stream_app"`).
     */
    val group: String = "",
    /** The icon kind — a closed vocabulary (AutomationIconVocabulary); clients map kind → glyph. */
    val icon: String = "",
)

/**
 * One precondition a rule may require, as GET /api/automation publishes it.
 * A projection of
 * [com.raulshma.lenscast.automation.schedule.AutomationConditionType] —
 * read-only device truth.
 */
@JsonClass(generateAdapter = true)
data class AutomationCatalogConditionDto(
    /** The condition id an `AutomationRule.conditions[].type` must name. */
    val id: String = "",
    /** The parameter schema, in display/contract order. */
    val params: List<AutomationCatalogParamDto> = emptyList(),
    /**
     * The picker group this entry lists under — a semantic id
     * (`"time"`, `"power"`, `"connectivity"`, `"device_state"`).
     */
    val group: String = "",
    /** The icon kind — a closed vocabulary (AutomationIconVocabulary); clients map kind → glyph. */
    val icon: String = "",
)

/**
 * The editor contract's machine-published bounds, defaults and preset chips,
 * as GET /api/automation's `limits` block: the ONE Kotlin source
 * (StreamDefaults' automation constants) projected onto the wire, so the web
 * dashboard can stop hand-mirroring the numbers — its pre-fetch fallbacks
 * are pinned to this block by the three-way contract fixtures. Read-only:
 * never accepted back on the wire.
 *
 * There is deliberately no separate cap for `conditions` beyond
 * [com.raulshma.lenscast.core.StreamDefaults.AUTOMATION_MAX_CONDITIONS_PER_RULE]
 * (real, enforced by the sanitizer) and no limit that is not actually
 * enforced in code — only real constants are published.
 */
@JsonClass(generateAdapter = true)
data class AutomationLimitsDto(
    /** The persisted rule list's cap (StreamDefaults.AUTOMATION_MAX_RULES). */
    val maxRules: Int = 0,
    /** Each rule's action list cap (StreamDefaults.AUTOMATION_MAX_ACTIONS_PER_RULE). */
    val maxActionsPerRule: Int = 0,
    /** Each rule's condition ("ONLY WHEN") list cap (StreamDefaults.AUTOMATION_MAX_CONDITIONS_PER_RULE). */
    val maxConditionsPerRule: Int = 0,
    /** The event-rule cooldown clamp floor, seconds (StreamDefaults.AUTOMATION_COOLDOWN_MIN_SECONDS). */
    val cooldownMinSeconds: Int = 0,
    /** The event-rule cooldown clamp ceiling, seconds (StreamDefaults.AUTOMATION_COOLDOWN_MAX_SECONDS). */
    val cooldownMaxSeconds: Int = 0,
    /** The cooldown a fresh rule starts at (StreamDefaults.AUTOMATION_COOLDOWN_DEFAULT_SECONDS). */
    val cooldownDefaultSeconds: Int = 0,
    /** The cooldown preset chips, seconds, in display order (StreamDefaults.AUTOMATION_COOLDOWN_PRESET_SECONDS). */
    val cooldownPresetSeconds: List<Int> = emptyList(),
    /** The missed-run window clamp floor, minutes (StreamDefaults.AUTOMATION_MISSED_WINDOW_MIN_MINUTES). */
    val missedWindowMinMinutes: Int = 0,
    /** The missed-run window clamp ceiling, minutes (StreamDefaults.AUTOMATION_MISSED_WINDOW_MAX_MINUTES). */
    val missedWindowMaxMinutes: Int = 0,
    /** The window a fresh rule starts at (StreamDefaults.AUTOMATION_MISSED_WINDOW_DEFAULT_MINUTES). */
    val missedWindowDefaultMinutes: Int = 0,
    /** The missed-window preset chips, minutes, in display order (StreamDefaults.AUTOMATION_MISSED_WINDOW_PRESET_MINUTES). */
    val missedWindowPresetMinutes: List<Int> = emptyList(),
)

/**
 * GET /api/automation — the whole automation surface in one document: the
 * master toggle, the configured rules (the domain
 * [com.raulshma.lenscast.automation.schedule.AutomationRule] directly — one
 * declaration, no wire clone), the three catalogs (actions, triggers,
 * conditions) the rule editor renders from, and the `limits` block that
 * publishes the editor bounds/defaults/presets. The catalogs and limits are
 * read-only on the wire.
 */
@JsonClass(generateAdapter = true)
data class AutomationStateDto(
    val enabled: Boolean = false,
    val rules: List<AutomationRule> = emptyList(),
    val catalog: List<AutomationCatalogActionDto> = emptyList(),
    val triggers: List<AutomationCatalogTriggerDto> = emptyList(),
    val conditions: List<AutomationCatalogConditionDto> = emptyList(),
    val limits: AutomationLimitsDto = AutomationLimitsDto(),
    /**
     * The armed Automation Test's rule id (issue #18 item 3): a dashboard or
     * the app re-learns "this rule's test is live — restore pending" after a
     * reload. Response-only; null (omitted) when nothing is armed.
     */
    val testArmedRuleId: String? = null,
)

/**
 * PUT /api/automation body: the master toggle plus the full rule list (the
 * document persists wholesale, like the settings sections). The rules ride
 * the domain [com.raulshma.lenscast.automation.schedule.AutomationRule]
 * directly; a null/blank `id` lets the device mint the fire-journal UUID,
 * and a client-echoed `lastFiredAt` is ignored (the sanitizer resets it).
 * The catalog and limits are read-only on the wire and never accepted here;
 * every rule is sanitized through
 * [com.raulshma.lenscast.automation.schedule.AutomationSchedulePolicy]
 * before it persists.
 */
@JsonClass(generateAdapter = true)
data class AutomationUpdateRequestDto(
    val enabled: Boolean = false,
    val rules: List<AutomationRule> = emptyList(),
)
