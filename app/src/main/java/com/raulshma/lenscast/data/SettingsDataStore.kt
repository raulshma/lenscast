package com.raulshma.lenscast.data


import android.content.Context
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.raulshma.lenscast.camera.model.CameraSettings
import com.raulshma.lenscast.camera.model.FocusMode
import com.raulshma.lenscast.camera.model.GridStyle
import com.raulshma.lenscast.camera.model.HdrMode
import com.raulshma.lenscast.camera.model.NightVisionMode
import com.raulshma.lenscast.camera.model.OutputRotationPolicy
import com.raulshma.lenscast.camera.model.SelfTimerMode
import com.raulshma.lenscast.camera.model.TorchStrengthPolicy
import com.raulshma.lenscast.camera.model.MaskingType
import com.raulshma.lenscast.camera.model.MaskingZone
import com.raulshma.lenscast.camera.model.MotionZone
import com.raulshma.lenscast.camera.model.ZonePoint
import com.raulshma.lenscast.camera.model.ZonePolygon
import com.raulshma.lenscast.camera.model.ZonePolygonPolicy
import com.raulshma.lenscast.camera.model.OverlayPosition
import com.raulshma.lenscast.camera.model.OverlaySettings
import com.raulshma.lenscast.camera.model.PhotoAspectRatio
import com.raulshma.lenscast.camera.model.PhotoResolution
import com.raulshma.lenscast.camera.model.Resolution
import com.raulshma.lenscast.camera.model.WhiteBalance
import com.raulshma.lenscast.camera.model.PhotoCapturePlan
import com.raulshma.lenscast.automation.schedule.AutomationRule
import com.raulshma.lenscast.automation.schedule.AutomationRuleJson
import com.raulshma.lenscast.automation.schedule.AutomationSchedulePolicy
import com.raulshma.lenscast.capture.model.FlashMode
import com.raulshma.lenscast.capture.model.SoundClassPolicy
import com.raulshma.lenscast.core.AppJson
import com.raulshma.lenscast.core.BackupTargetPolicy
import com.raulshma.lenscast.core.StreamAuthCrypto
import com.raulshma.lenscast.core.StreamDefaults
import com.raulshma.lenscast.core.parseEnum
import com.raulshma.lenscast.core.push.VapidSubjectPolicy
import com.raulshma.lenscast.streaming.model.WebUiLayoutDto
import com.raulshma.lenscast.streaming.rtsp.RtspInputFormat
import com.raulshma.lenscast.streaming.rtsp.RtspResolution
import com.raulshma.lenscast.streaming.rtsp.RtspVideoCodec
import com.raulshma.lenscast.streaming.web.WebUiLayoutPolicy
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Types
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/**
 * Plain value type for stream-auth settings. All crypto decisions live in
 * [com.raulshma.lenscast.core.StreamAuthCrypto] — the single home the RTSP
 * server and the Web Auth Gate also verify through.
 *
 * The optional viewer pair is null when no read-only viewer access is
 * configured; both fields are set/cleared together by the auth handler. The
 * viewer hash rides the same PBKDF2 pipeline as the admin hash.
 *
 * Each account's sign-ins run out after a day unless its expiry flag is off
 * (issue #41): a session then lasts until it is revoked, the credentials
 * change, or the browser forgets its cookie.
 *
 * [trustForwardedClientIp] (issue #41 follow-up) lets a reverse proxy's
 * `X-Forwarded-For` / `X-Real-IP` headers name the caller in the recorded
 * addresses instead of the socket peer; off (the default), the peer always
 * wins and a direct client cannot forge its recorded address.
 */
@JsonClass(generateAdapter = true)
data class StreamAuthSettings(
    val enabled: Boolean = false,
    val username: String = "",
    val passwordHash: String = "",
    val rtspDigestHa1: String = "",
    val viewerUsername: String? = null,
    val viewerPasswordHash: String? = null,
    val sessionsExpire: Boolean = true,
    val viewerSessionsExpire: Boolean = true,
    val trustForwardedClientIp: Boolean = false,
)

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "camera_settings")

private object Keys {
    val EXPOSURE_COMPENSATION = intPreferencesKey("exposure_compensation")
    val ISO = intPreferencesKey("iso")
    val ISO_AUTO = stringPreferencesKey("iso_auto")
    val EXPOSURE_TIME = longPreferencesKey("exposure_time")
    val EXPOSURE_TIME_AUTO = stringPreferencesKey("exposure_time_auto")
    val FOCUS_MODE = stringPreferencesKey("focus_mode")
    val FOCUS_DISTANCE = floatPreferencesKey("focus_distance")
    val FOCUS_DISTANCE_NULL = stringPreferencesKey("focus_distance_null")
    val WHITE_BALANCE = stringPreferencesKey("white_balance")
    val COLOR_TEMPERATURE = intPreferencesKey("color_temperature")
    val COLOR_TEMPERATURE_NULL = stringPreferencesKey("color_temperature_null")
    val ZOOM_RATIO = floatPreferencesKey("zoom_ratio")
    val FRAME_RATE = intPreferencesKey("frame_rate")
    val RESOLUTION = stringPreferencesKey("resolution")
    val STABILIZATION = stringPreferencesKey("stabilization")
    val TORCH_ENABLED = stringPreferencesKey("torch_enabled")
    val GRID_STYLE = stringPreferencesKey("grid_style")
    val SELF_TIMER = stringPreferencesKey("self_timer")
    val SPIRIT_LEVEL_ENABLED = stringPreferencesKey("spirit_level_enabled")
    val HISTOGRAM_ENABLED = stringPreferencesKey("histogram_enabled")
    val ZEBRAS_ENABLED = stringPreferencesKey("zebras_enabled")
    val PEAKING_ENABLED = stringPreferencesKey("peaking_enabled")
    val PHOTO_JPEG_QUALITY = intPreferencesKey("photo_jpeg_quality")
    val PHOTO_MAXIMIZE_QUALITY = stringPreferencesKey("photo_maximize_quality")
    val RAW_CAPTURE_ENABLED = stringPreferencesKey("raw_capture_enabled")
    val GEOTAG_ENABLED = stringPreferencesKey("geotag_enabled")
    val FLASH_MODE = stringPreferencesKey("flash_mode")
    val PHOTO_ASPECT_RATIO = stringPreferencesKey("photo_aspect_ratio")
    val PHOTO_RESOLUTION = stringPreferencesKey("photo_resolution")
    val AUTO_TIMELAPSE_ENABLED = stringPreferencesKey("auto_timelapse_enabled")
    val HDR_MODE = stringPreferencesKey("hdr_mode")
    val SCENE_MODE = stringPreferencesKey("scene_mode")
    val STREAMING_PORT = intPreferencesKey("streaming_port")
    val JPEG_QUALITY = intPreferencesKey("jpeg_quality")
    val STREAM_AUDIO_ENABLED = stringPreferencesKey("stream_audio_enabled")
    val STREAM_AUDIO_BITRATE_KBPS = intPreferencesKey("stream_audio_bitrate_kbps")
    val STREAM_AUDIO_CHANNELS = intPreferencesKey("stream_audio_channels")
    val STREAM_AUDIO_ECHO_CANCELLATION = stringPreferencesKey("stream_audio_echo_cancellation")
    val RECORDING_AUDIO_ENABLED = stringPreferencesKey("recording_audio_enabled")
    val WEB_STREAMING_ENABLED = stringPreferencesKey("web_streaming_enabled")
    val WEB_UI_LAYOUT_JSON = stringPreferencesKey("web_ui_layout_json")
    val AUTH_ENABLED = stringPreferencesKey("auth_enabled")
    val AUTH_USERNAME = stringPreferencesKey("auth_username")
    val AUTH_PASSWORD_HASH = stringPreferencesKey("auth_password_hash")
    val AUTH_RTSP_DIGEST_HA1 = stringPreferencesKey("auth_rtsp_digest_ha1")
    val AUTH_VIEWER_USERNAME = stringPreferencesKey("auth_viewer_username")
    val AUTH_VIEWER_PASSWORD_HASH = stringPreferencesKey("auth_viewer_password_hash")
    val AUTH_SESSIONS_EXPIRE = stringPreferencesKey("auth_sessions_expire")
    val AUTH_VIEWER_SESSIONS_EXPIRE = stringPreferencesKey("auth_viewer_sessions_expire")
    val AUTH_TRUST_FORWARDED_CLIENT_IP = stringPreferencesKey("auth_trust_forwarded_client_ip")
    val SHOW_PREVIEW = stringPreferencesKey("show_preview")
    val DYNAMIC_THEMING_ENABLED = stringPreferencesKey("dynamic_theming_enabled")
    val RTSP_ENABLED = stringPreferencesKey("rtsp_enabled")
    val RTSP_PORT = intPreferencesKey("rtsp_port")
    val RTSP_INPUT_FORMAT = stringPreferencesKey("rtsp_input_format")
    val RTSP_RESOLUTION = stringPreferencesKey("rtsp_resolution")
    val RTSP_VIDEO_CODEC = stringPreferencesKey("rtsp_video_codec")
    val RTMP_ENABLED = stringPreferencesKey("rtmp_enabled")
    val RTMP_URL = stringPreferencesKey("rtmp_url")
    val WHIP_ENABLED = stringPreferencesKey("whip_enabled")
    val WHIP_URL = stringPreferencesKey("whip_url")
    val WHIP_TOKEN = stringPreferencesKey("whip_token")
    val WHIP_STUN_SERVER = stringPreferencesKey("whip_stun_server")
    val SRT_ENABLED = stringPreferencesKey("srt_enabled")
    val SRT_URL = stringPreferencesKey("srt_url")
    val ADAPTIVE_BITRATE_ENABLED = stringPreferencesKey("adaptive_bitrate_enabled")
    val ENCODED_ADAPTIVE_BITRATE_ENABLED = stringPreferencesKey("encoded_adaptive_bitrate_enabled")
    val RTSP_SUB_STREAM_ENABLED = stringPreferencesKey("rtsp_sub_stream_enabled")
    val HLS_DVR_SEGMENTS = intPreferencesKey("hls_dvr_segments")
    val MDNS_ENABLED = stringPreferencesKey("mdns_enabled")
    val MOTION_DETECTION_ENABLED = stringPreferencesKey("motion_detection_enabled")
    val NIGHT_VISION_MODE = stringPreferencesKey("night_vision_mode")
    val OUTPUT_ROTATION = intPreferencesKey("output_rotation")
    val ORIENTATION_LOCKED = stringPreferencesKey("orientation_locked")
    val OVERLAY_ENABLED = stringPreferencesKey("overlay_enabled")
    val OVERLAY_SHOW_TIMESTAMP = stringPreferencesKey("overlay_show_timestamp")
    val OVERLAY_TIMESTAMP_FORMAT = stringPreferencesKey("overlay_timestamp_format")
    val OVERLAY_SHOW_BRANDING = stringPreferencesKey("overlay_show_branding")
    val OVERLAY_BRANDING_TEXT = stringPreferencesKey("overlay_branding_text")
    val OVERLAY_SHOW_STATUS = stringPreferencesKey("overlay_show_status")
    val OVERLAY_SHOW_ILLUMINANCE = stringPreferencesKey("overlay_show_illuminance")
    val OVERLAY_SHOW_CUSTOM_TEXT = stringPreferencesKey("overlay_show_custom_text")
    val OVERLAY_CUSTOM_TEXT = stringPreferencesKey("overlay_custom_text")
    val OVERLAY_POSITION = stringPreferencesKey("overlay_position")
    val OVERLAY_FONT_SIZE = intPreferencesKey("overlay_font_size")
    val OVERLAY_TEXT_COLOR = stringPreferencesKey("overlay_text_color")
    val OVERLAY_BG_COLOR = stringPreferencesKey("overlay_bg_color")
    val OVERLAY_PADDING = intPreferencesKey("overlay_padding")
    val OVERLAY_LINE_HEIGHT = intPreferencesKey("overlay_line_height")
    val MASKING_ENABLED = stringPreferencesKey("masking_enabled")
    val MASKING_ZONES = stringPreferencesKey("masking_zones")
    val WATCHDOG_ENABLED = stringPreferencesKey("watchdog_enabled")
    val MJPEG_STALE_REAP_ENABLED = stringPreferencesKey("mjpeg_stale_reap_enabled")
    val WATCHDOG_MAX_RETRIES = intPreferencesKey("watchdog_max_retries")
    val WATCHDOG_CHECK_INTERVAL_SECONDS = intPreferencesKey("watchdog_check_interval_seconds")
    val UPDATE_AUTO_CHECK_ENABLED = stringPreferencesKey("update_auto_check_enabled")
    val UPDATE_INCLUDE_BETA = stringPreferencesKey("update_include_beta")
    val UPDATE_LAST_CHECK_TIME = longPreferencesKey("update_last_check_time")
    val UPDATE_DISMISSED_VERSION = stringPreferencesKey("update_dismissed_version")
    val MOTION_SENSITIVITY = intPreferencesKey("motion_sensitivity_percent")
    val MOTION_ZONES = stringPreferencesKey("motion_zones")
    val MOTION_RECORDING_ENABLED = stringPreferencesKey("motion_recording_enabled")
    val MOTION_POST_ROLL_SECONDS = intPreferencesKey("motion_post_roll_seconds")
    val MOTION_PRE_ROLL_SECONDS = intPreferencesKey("motion_pre_roll_seconds")
    val MOTION_ARM_SCHEDULE_ENABLED = stringPreferencesKey("motion_arm_schedule_enabled")
    val MOTION_ARM_START_MINUTE = intPreferencesKey("motion_arm_start_minute")
    val MOTION_ARM_END_MINUTE = intPreferencesKey("motion_arm_end_minute")
    val MOTION_ARM_DAYS_MASK = intPreferencesKey("motion_arm_days_mask")
    val SOUND_DETECTION_ENABLED = stringPreferencesKey("sound_detection_enabled")
    val SOUND_THRESHOLD_PERCENT = intPreferencesKey("sound_threshold_percent")
    val SOUND_ADAPTIVE_NOISE_FLOOR = stringPreferencesKey("sound_adaptive_noise_floor")
    val ALERT_QUIET_HOURS_ENABLED = stringPreferencesKey("alert_quiet_hours_enabled")
    val ALERT_QUIET_HOURS_START_MINUTE = intPreferencesKey("alert_quiet_hours_start_minute")
    val ALERT_QUIET_HOURS_END_MINUTE = intPreferencesKey("alert_quiet_hours_end_minute")
    val SOUND_RECORDING_ENABLED = stringPreferencesKey("sound_recording_enabled")
    val MOTION_COOLDOWN_SECONDS = intPreferencesKey("motion_cooldown_seconds")
    val SOUND_COOLDOWN_SECONDS = intPreferencesKey("sound_cooldown_seconds")
    val ML_INCLUDE_PERSON = stringPreferencesKey("ml_include_person")
    val ML_INCLUDE_PETS = stringPreferencesKey("ml_include_pets")
    val ML_INCLUDE_VEHICLES = stringPreferencesKey("ml_include_vehicles")
    val ML_DETECTION_ENABLED = stringPreferencesKey("ml_detection_enabled")
    val ML_MIN_SCORE_PERCENT = intPreferencesKey("ml_min_score_percent")
    val SOUND_CLASSIFICATION_ENABLED = stringPreferencesKey("sound_classification_enabled")
    val SOUND_CLASSIFICATION_CONFIDENCE_PERCENT = intPreferencesKey("sound_classification_confidence_percent")
    val SOUND_CLASSIFICATION_ALLOWED_CLASSES = stringSetPreferencesKey("sound_classification_allowed_classes")
    val SOUND_TRIGGER_ENABLED = stringPreferencesKey("sound_trigger_enabled")
    val SOUND_TRIGGER_CLASSES = stringSetPreferencesKey("sound_trigger_classes")
    val CONTINUOUS_RECORDING = stringPreferencesKey("continuous_recording")
    val CONTINUOUS_SEGMENT_MINUTES = intPreferencesKey("continuous_segment_minutes")
    val ONVIF_ENABLED = stringPreferencesKey("onvif_enabled")
    val ECO_IDLE_FPS_ENABLED = stringPreferencesKey("eco_idle_fps_enabled")
    val WEBHOOK_ENABLED = stringPreferencesKey("webhook_enabled")
    val WEBHOOK_URL = stringPreferencesKey("webhook_url")
    val WEBHOOK_HEADERS = stringPreferencesKey("webhook_headers")
    val AUTO_SIREN = stringPreferencesKey("auto_siren")
    val AUTO_TORCH = stringPreferencesKey("auto_torch")
    val SIREN_DURATION_SECONDS = intPreferencesKey("siren_duration_seconds")
    val AUTO_DETERRENCE_COOLDOWN_SECONDS = intPreferencesKey("auto_deterrence_cooldown_seconds")
    val BACKUP_ENABLED = stringPreferencesKey("backup_enabled")
    val BACKUP_WIFI_ONLY = stringPreferencesKey("backup_wifi_only")
    val BACKUP_TARGET = stringPreferencesKey("backup_target")
    val BACKUP_WEBDAV_URL = stringPreferencesKey("backup_webdav_url")
    val BACKUP_WEBDAV_USERNAME = stringPreferencesKey("backup_webdav_username")
    val BACKUP_WEBDAV_PASSWORD = stringPreferencesKey("backup_webdav_password")
    val TELEGRAM_BOT_TOKEN = stringPreferencesKey("telegram_bot_token")
    val TELEGRAM_CHAT_ID = stringPreferencesKey("telegram_chat_id")
    val API_TOKEN_ENABLED = stringPreferencesKey("api_token_enabled")
    val API_TOKEN_HASH = stringPreferencesKey("api_token_hash")
    val HTTPS_ENABLED = stringPreferencesKey("https_enabled")
    val RTSP_TLS = stringPreferencesKey("rtsp_tls")
    val RTSP_BASIC_AUTH_COMPAT = stringPreferencesKey("rtsp_basic_auth_compat")
    val RTSP_BASIC_AUTH_COMPAT_DEFAULTED = stringPreferencesKey("rtsp_basic_auth_compat_defaulted")
    val AUDIO_DEVICE_ID = stringPreferencesKey("audio_device_id")
    val RESUME_STREAMS_ON_BOOT = stringPreferencesKey("resume_streams_on_boot")
    val FSI_CAMERA_RESUME = stringPreferencesKey("fsi_camera_resume")
    val DETECTION_NOTIFICATIONS_ENABLED = stringPreferencesKey("detection_notifications_enabled")
    val TAMPER_DETECTION_ENABLED = stringPreferencesKey("tamper_detection_enabled")
    val MQTT_ENABLED = stringPreferencesKey("mqtt_enabled")
    val MQTT_BROKER_HOST = stringPreferencesKey("mqtt_broker_host")
    val MQTT_BROKER_PORT = intPreferencesKey("mqtt_broker_port")
    val MQTT_USERNAME = stringPreferencesKey("mqtt_username")
    val MQTT_PASSWORD = stringPreferencesKey("mqtt_password")
    val MQTT_TLS = stringPreferencesKey("mqtt_tls")
    val MQTT_DISCOVERY_PREFIX = stringPreferencesKey("mqtt_discovery_prefix")
    val MQTT_TELEMETRY_ENABLED = stringPreferencesKey("mqtt_telemetry_enabled")
    val PUSH_ENABLED = stringPreferencesKey("push_enabled")
    val UNIFIED_PUSH_ENABLED = stringPreferencesKey("unified_push_enabled")
    val PUSH_VAPID_SUBJECT = stringPreferencesKey("push_vapid_subject")
    val CAPTURE_RETENTION_DAYS = intPreferencesKey("capture_retention_days")
    val EVENT_RETENTION_DAYS = intPreferencesKey("event_retention_days")
    val STATS_RETENTION_DAYS = intPreferencesKey("stats_retention_days")
    val STORAGE_QUOTA_MB = intPreferencesKey("storage_quota_mb")
    val MEDIA_ENCRYPTION_ENABLED = stringPreferencesKey("media_encryption_enabled")
    val AUTOMATION_ENABLED = stringPreferencesKey("automation_enabled")
    val AUTOMATION_RULES = stringPreferencesKey("automation_rules")
    val KEEP_AWAKE_ENABLED = stringPreferencesKey("keep_awake_enabled")
    val TORCH_STRENGTH = intPreferencesKey("torch_strength")
    val ONBOARDING_COMPLETED = stringPreferencesKey("onboarding_completed")
    val SETUP_CARD_DISMISSED = stringPreferencesKey("setup_card_dismissed")
    val CAMERA_PERMISSION_ASKED = intPreferencesKey("camera_permission_asked")
    val MICROPHONE_PERMISSION_ASKED = intPreferencesKey("microphone_permission_asked")
    val NOTIFICATION_PERMISSION_ASKED = intPreferencesKey("notification_permission_asked")
    val LOCAL_NETWORK_PERMISSION_ASKED = intPreferencesKey("local_network_permission_asked")
}

/**
 * A (descriptor → value) pair for the section-atomic save
 * ([SettingsDataStore.saveEntries]): the typed [SettingPref] and the value it
 * should encode, carried past the generic erasure so entries of different
 * setting types can share one list — one DataStore transaction — without the
 * store re-widening each descriptor.
 */
internal class SettingEntry<T> internal constructor(
    internal val pref: SettingPref<T>,
    private val value: T,
) {
    /** Encodes exactly as the descriptor's own saver does — same coercion. */
    internal fun encode(prefs: MutablePreferences) {
        pref.encode(prefs, value)
    }
}

/**
 * Every persisted setting declared exactly once as a [SettingPref] descriptor:
 * key, decode convention, encode convention, and bounds live together, so a
 * key's read side, write side, and clamp can never drift. The SettingsDataStore
 * derives each public StateFlow and saver from one descriptor. The bounded
 * descriptors are internal so JVM tests can verify every clamp without a
 * Context or DataStore.
 */
internal val cameraSettingsPref = SettingPref(
    default = CameraSettings(),
    decode = ::decodeCameraSettings,
    encode = ::encodeCameraSettings,
)

internal val streamingPortPref = intPref(
    Keys.STREAMING_PORT,
    StreamDefaults.WEB_PORT,
    IntBounds(StreamDefaults.WEB_PORT_MIN, StreamDefaults.WEB_PORT_MAX),
)

internal val jpegQualityPref = intPref(
    Keys.JPEG_QUALITY,
    StreamDefaults.JPEG_QUALITY,
    IntBounds(StreamDefaults.JPEG_QUALITY_MIN, StreamDefaults.JPEG_QUALITY_MAX),
)

internal val showPreviewPref = boolPref(Keys.SHOW_PREVIEW, defaultTrue = true)

/**
 * Material You dynamic color (wallpaper-derived scheme) on Android 12+;
 * default-on, matching the theme's pre-setting behavior. Below S the theme
 * ignores it and falls back to the static expressive scheme.
 */
internal val dynamicThemingEnabledPref = boolPref(Keys.DYNAMIC_THEMING_ENABLED, defaultTrue = true)

// ── Camera pro-mode settings ──
// Viewfinder aids (grid, self-timer, spirit level) and the pro-tools
// overlays (histogram, zebras, focus peaking) plus the photo-capture
// quality/RAW/EXIF knobs — all camera-screen-facing, all default-off
// (default-90 for the quality slider), persisted through their own
// descriptors so the composite camera-settings decode stays untouched.

/** The viewfinder grid overlay style. */
internal val gridStylePref = enumPref(Keys.GRID_STYLE, GridStyle.OFF)

/** The self-timer duration; OFF captures immediately. */
internal val selfTimerPref = enumPref(Keys.SELF_TIMER, SelfTimerMode.OFF)

/** The two-axis spirit-level overlay. */
internal val spiritLevelEnabledPref = boolPref(Keys.SPIRIT_LEVEL_ENABLED, defaultTrue = false)

/** Luma histogram overlay over the analysis frames. */
internal val histogramEnabledPref = boolPref(Keys.HISTOGRAM_ENABLED, defaultTrue = false)

/** Over/under-exposure zebra overlay over the analysis frames. */
internal val zebrasEnabledPref = boolPref(Keys.ZEBRAS_ENABLED, defaultTrue = false)

/** Focus-peaking (edge contrast) overlay over the analysis frames. */
internal val peakingEnabledPref = boolPref(Keys.PEAKING_ENABLED, defaultTrue = false)

/**
 * The photo-capture JPEG encoder quality, clamped to the Photo Capture
 * Plan's bounds (the one home for the 60–100 range and the 90 default).
 */
internal val photoJpegQualityPref = intPref(
    Keys.PHOTO_JPEG_QUALITY,
    PhotoCapturePlan.PHOTO_JPEG_QUALITY_DEFAULT,
    IntBounds(PhotoCapturePlan.PHOTO_JPEG_QUALITY_MIN, PhotoCapturePlan.PHOTO_JPEG_QUALITY_MAX),
)

/** CAPTURE_MODE_MAXIMIZE_QUALITY vs MINIMIZE_LATENCY on the photo use case. */
internal val photoMaximizeQualityPref = boolPref(Keys.PHOTO_MAXIMIZE_QUALITY, defaultTrue = false)

/**
 * Per-shot RAW+JPEG request; the CameraService folds it back to plain JPEG
 * on devices without `OUTPUT_FORMAT_RAW_JPEG` support.
 */
internal val rawCaptureEnabledPref = boolPref(Keys.RAW_CAPTURE_ENABLED, defaultTrue = false)

/** Opt-in GPS geotagging on captured photos (needs location permission). */
internal val geotagEnabledPref = boolPref(Keys.GEOTAG_ENABLED, defaultTrue = false)

/**
 * The main-shutter flash mode (OFF / AUTO / ON), applied per capture through
 * the pure [com.raulshma.lenscast.capture.model.FlashModePolicy] mapping —
 * the same [FlashMode] enum the interval capture already persists, so one
 * spelling serves both shutters.
 */
internal val flashModePref = enumPref(Keys.FLASH_MODE, FlashMode.OFF)

/**
 * The photo aspect: 16:9 (the historical behavior — the photo use case rode
 * the video resolution) or 4:3 (the wider, full-sensor-ish frame), resolved
 * onto the ImageCapture bind through [com.raulshma.lenscast.camera.model.PhotoAspectRatioPolicy].
 */
internal val photoAspectRatioPref = enumPref(Keys.PHOTO_ASPECT_RATIO, PhotoAspectRatio.R16_9)

/**
 * The photo capture resolution mode: MAX (full standard sensor resolution,
 * decoupled from the video stream) or MATCH_STREAM (bounded to the video tier).
 */
internal val photoResolutionPref = enumPref(Keys.PHOTO_RESOLUTION, PhotoResolution.MAX)

/**
 * Auto-assemble a timelapse when an interval series completes — the
 * [com.raulshma.lenscast.capture.model.TimelapseCompletionPolicy] handoff's
 * master toggle. Default on: a finished series that leaves only loose photos
 * is the worse default (the assembly itself is bounded by the policy).
 */
internal val autoTimelapseEnabledPref = boolPref(Keys.AUTO_TIMELAPSE_ENABLED, defaultTrue = true)

internal val streamAudioEnabledPref = boolPref(Keys.STREAM_AUDIO_ENABLED, defaultTrue = true)

internal val streamAudioBitrateKbpsPref = intPref(
    Keys.STREAM_AUDIO_BITRATE_KBPS,
    StreamDefaults.AUDIO_BITRATE_KBPS,
    IntBounds(StreamDefaults.AUDIO_BITRATE_MIN_KBPS, StreamDefaults.AUDIO_BITRATE_MAX_KBPS),
)

internal val streamAudioChannelsPref = intPref(
    Keys.STREAM_AUDIO_CHANNELS,
    StreamDefaults.AUDIO_CHANNELS,
    IntBounds(StreamDefaults.AUDIO_CHANNELS_MIN, StreamDefaults.AUDIO_CHANNELS_MAX),
)

internal val streamAudioEchoCancellationPref =
    boolPref(Keys.STREAM_AUDIO_ECHO_CANCELLATION, defaultTrue = true)

internal val recordingAudioEnabledPref = boolPref(Keys.RECORDING_AUDIO_ENABLED, defaultTrue = true)

internal val webStreamingEnabledPref = boolPref(Keys.WEB_STREAMING_ENABLED, defaultTrue = true)

/**
 * The whole inspector-layout document behind one JSON preference. Decode is
 * total (null/corrupt JSON folds to the default) and both directions run
 * through the pure policy, so every writer persists the same bounded shape.
 */
internal val webUiLayoutPref = SettingPref(
    default = WebUiLayoutPolicy.defaultLayout(),
    decode = { prefs -> parseWebUiLayout(prefs[Keys.WEB_UI_LAYOUT_JSON]) },
    encode = { prefs, layout ->
        prefs[Keys.WEB_UI_LAYOUT_JSON] = serializeWebUiLayout(layout)
    },
)

internal val authSettingsPref = SettingPref(
    default = StreamAuthSettings(),
    decode = { prefs ->
        StreamAuthSettings(
            enabled = readBool(prefs, Keys.AUTH_ENABLED, defaultTrue = false),
            username = prefs[Keys.AUTH_USERNAME] ?: "",
            passwordHash = prefs[Keys.AUTH_PASSWORD_HASH] ?: "",
            rtspDigestHa1 = prefs[Keys.AUTH_RTSP_DIGEST_HA1] ?: "",
            viewerUsername = prefs[Keys.AUTH_VIEWER_USERNAME],
            viewerPasswordHash = prefs[Keys.AUTH_VIEWER_PASSWORD_HASH],
            // Default-true: a record from before the flags existed expires.
            sessionsExpire = readBool(prefs, Keys.AUTH_SESSIONS_EXPIRE, defaultTrue = true),
            viewerSessionsExpire = readBool(prefs, Keys.AUTH_VIEWER_SESSIONS_EXPIRE, defaultTrue = true),
            // Default-off: a record from before the flag trusts no header.
            trustForwardedClientIp = readBool(prefs, Keys.AUTH_TRUST_FORWARDED_CLIENT_IP, defaultTrue = false),
        )
    },
    encode = { prefs, settings ->
        writeBool(prefs, Keys.AUTH_ENABLED, settings.enabled)
        prefs[Keys.AUTH_USERNAME] = settings.username
        if (settings.passwordHash.isNotEmpty()) {
            prefs[Keys.AUTH_PASSWORD_HASH] = settings.passwordHash
        }
        if (settings.rtspDigestHa1.isNotEmpty()) {
            prefs[Keys.AUTH_RTSP_DIGEST_HA1] = settings.rtspDigestHa1
        } else {
            prefs.remove(Keys.AUTH_RTSP_DIGEST_HA1)
        }
        // The viewer pair is stored only when both halves exist; clearing
        // either one clears both (the handler keeps them set/cleared together).
        if (!settings.viewerUsername.isNullOrEmpty() && !settings.viewerPasswordHash.isNullOrEmpty()) {
            prefs[Keys.AUTH_VIEWER_USERNAME] = settings.viewerUsername
            prefs[Keys.AUTH_VIEWER_PASSWORD_HASH] = settings.viewerPasswordHash
        } else {
            prefs.remove(Keys.AUTH_VIEWER_USERNAME)
            prefs.remove(Keys.AUTH_VIEWER_PASSWORD_HASH)
        }
        writeBool(prefs, Keys.AUTH_SESSIONS_EXPIRE, settings.sessionsExpire)
        writeBool(prefs, Keys.AUTH_VIEWER_SESSIONS_EXPIRE, settings.viewerSessionsExpire)
        writeBool(prefs, Keys.AUTH_TRUST_FORWARDED_CLIENT_IP, settings.trustForwardedClientIp)
    },
)

internal val rtspEnabledPref = boolPref(Keys.RTSP_ENABLED, defaultTrue = false)

internal val rtspPortPref = intPref(
    Keys.RTSP_PORT,
    StreamDefaults.RTSP_PORT,
    IntBounds(StreamDefaults.RTSP_PORT_MIN, StreamDefaults.RTSP_PORT_MAX),
)

internal val rtspInputFormatPref = enumPref(Keys.RTSP_INPUT_FORMAT, RtspInputFormat.AUTO)

/**
 * The RTSP output resolution, stored as its wire name
 * ("480p"/"720p"/"720p43"/"1080p"/"1080p43");
 * the decode folds an absent or unknown value back to the default through the
 * pure [RtspResolution.fromWireName] mapper.
 */
internal val rtspResolutionPref = SettingPref(
    default = RtspResolution.DEFAULT,
    decode = { prefs -> RtspResolution.fromWireName(prefs[Keys.RTSP_RESOLUTION]) },
    encode = { prefs, value -> prefs[Keys.RTSP_RESOLUTION] = value.wireName },
)

/**
 * The RTSP output codec, stored as its wire name ("h264"/"h265"); the decode
 * folds an absent or unknown value back to H.264 through
 * [RtspVideoCodec.fromWireName]. HLS and WS stay H.264-only (see the hub).
 */
internal val rtspVideoCodecPref = SettingPref(
    default = RtspVideoCodec.H264,
    decode = { prefs -> RtspVideoCodec.fromWireName(prefs[Keys.RTSP_VIDEO_CODEC]) },
    encode = { prefs, value -> prefs[Keys.RTSP_VIDEO_CODEC] = value.wireName },
)

internal val adaptiveBitrateEnabledPref = boolPref(Keys.ADAPTIVE_BITRATE_ENABLED, defaultTrue = false)

/**
 * The adaptive ENCODED-video bitrate: measured encoded-sink throughput (RTSP
 * RTP / WS video / HLS writes) + thermal scale the encoder's live target down
 * and back up through the pure EncodedBitratePolicy, clamped to
 * [StreamDefaults.VIDEO_BITRATE_MIN]..configured. Off by default, matching
 * the MJPEG adaptive toggle's convention.
 */
internal val encodedAdaptiveBitrateEnabledPref =
    boolPref(Keys.ENCODED_ADAPTIVE_BITRATE_ENABLED, defaultTrue = false)

/**
 * The RTSP low-res sub-stream (rtsp://…/sub): a fixed 480p H.264 second
 * encode for NVR detect roles, only while the RTSP output runs. Off by
 * default — it is a second always-on encode.
 */
internal val rtspSubStreamEnabledPref = boolPref(Keys.RTSP_SUB_STREAM_ENABLED, defaultTrue = false)

/**
 * The HLS DVR window in segments: 0 keeps the sliding live ring; above that
 * the playlist renders as EVENT and the ring retains up to the value
 * (≈2 s per segment, so 120 ≈ 4 minutes of seekable history).
 */
internal val hlsDvrSegmentsPref = intPref(
    Keys.HLS_DVR_SEGMENTS,
    StreamDefaults.HLS_DVR_SEGMENTS_DEFAULT,
    IntBounds(0, StreamDefaults.HLS_DVR_SEGMENTS_MAX),
)

/**
 * The RTMP push output (publish to an RTMP/RTMP(S) server), off by default.
 * The URL itself carries the stream key (a credential), so it persists raw
 * but never round-trips over the Web API — see [rtmpUrlPref].
 */
internal val rtmpEnabledPref = boolPref(Keys.RTMP_ENABLED, defaultTrue = false)

/**
 * The push target — `rtmp://[user:pass@]host[:port]/app/streamKey` (or
 * `rtmps://…`). Trimmed on save like the MQTT host; validity is judged at
 * start time by the output (a readable error beats silently "fixing" a URL
 * the user mistyped).
 */
internal val rtmpUrlPref = stringPref(Keys.RTMP_URL, "") { it.trim() }

/**
 * The WHIP push output (WebRTC-HTTP egress, RFC 9725), off by default.
 * The endpoint URL carries no embedded secret (auth rides the separate
 * token), so unlike the RTMP push URL it round-trips over the Web API;
 * the token is write-only — see [whipTokenPref].
 */
internal val whipEnabledPref = boolPref(Keys.WHIP_ENABLED, defaultTrue = false)

/**
 * The WHIP endpoint — `http(s)://[user:pass@]host[:port]/endpoint`. Trimmed
 * on save like the MQTT host; validity is judged at start time by the output
 * (a readable error beats silently "fixing" a URL the user mistyped).
 */
internal val whipUrlPref = stringPref(Keys.WHIP_URL, "") { it.trim() }

/**
 * The WHIP bearer token — write-only exactly like the MQTT password:
 * accepted on PUT, persisted raw, never serialized back out in a response.
 */
internal val whipTokenPref = stringPref(Keys.WHIP_TOKEN, "") { it.trim() }

/**
 * The one STUN server for one-shot ICE gathering, `host[:port]`. The default
 * is Google's public resolver; a blank setting means no iceServers at all —
 * host candidates only, i.e. LAN-only reachability.
 */
internal val whipStunServerPref = stringPref(Keys.WHIP_STUN_SERVER, StreamDefaults.WHIP_STUN_SERVER) { it.trim() }

/**
 * The SRT push output (publish MPEG-TS over Secure Reliable Transport to an
 * `srt://` listener), off by default. The target URL carries the stream id
 * (and optional userinfo credentials), so like the RTMP push URL it persists
 * raw but never round-trips over the Web API — see [srtUrlPref].
 */
internal val srtEnabledPref = boolPref(Keys.SRT_ENABLED, defaultTrue = false)

/**
 * The SRT push target — `srt://[user:pass@]host[:port][?streamid=…]`. Trimmed
 * on save like the MQTT host; validity is judged at start time by the output
 * (a readable error beats silently "fixing" a URL the user mistyped), and
 * the userinfo/streamid are write-only credentials the Web API never echoes.
 */
internal val srtUrlPref = stringPref(Keys.SRT_URL, "") { it.trim() }

internal val mdnsEnabledPref = boolPref(Keys.MDNS_ENABLED, defaultTrue = true)

internal val motionDetectionEnabledPref = boolPref(Keys.MOTION_DETECTION_ENABLED, defaultTrue = false)

internal val motionSensitivityPref = intPref(
    Keys.MOTION_SENSITIVITY,
    StreamDefaults.MOTION_SENSITIVITY_PERCENT_DEFAULT,
    IntBounds(StreamDefaults.MOTION_SENSITIVITY_MIN, StreamDefaults.MOTION_SENSITIVITY_MAX),
)

internal val motionZonesPref = SettingPref(
    default = emptyList<MotionZone>(),
    decode = { prefs -> parseMotionZones(prefs[Keys.MOTION_ZONES]) },
    encode = { prefs, zones ->
        prefs[Keys.MOTION_ZONES] = serializeMotionZones(zones)
    },
)

internal val motionRecordingEnabledPref = boolPref(Keys.MOTION_RECORDING_ENABLED, defaultTrue = false)

internal val motionPostRollSecondsPref = intPref(
    Keys.MOTION_POST_ROLL_SECONDS,
    StreamDefaults.MOTION_POST_ROLL_SECONDS_DEFAULT,
    IntBounds(StreamDefaults.MOTION_POST_ROLL_MIN_SECONDS, StreamDefaults.MOTION_POST_ROLL_MAX_SECONDS),
)

internal val motionPreRollSecondsPref = intPref(
    Keys.MOTION_PRE_ROLL_SECONDS,
    StreamDefaults.MOTION_PRE_ROLL_SECONDS_DEFAULT,
    IntBounds(StreamDefaults.MOTION_PRE_ROLL_MIN_SECONDS, StreamDefaults.MOTION_PRE_ROLL_MAX_SECONDS),
)

internal val motionArmScheduleEnabledPref = boolPref(Keys.MOTION_ARM_SCHEDULE_ENABLED, defaultTrue = false)

internal val motionArmStartMinutePref = intPref(
    Keys.MOTION_ARM_START_MINUTE,
    StreamDefaults.MOTION_ARM_START_MINUTE_DEFAULT,
    IntBounds(0, StreamDefaults.MINUTES_PER_DAY - 1),
)

internal val motionArmEndMinutePref = intPref(
    Keys.MOTION_ARM_END_MINUTE,
    StreamDefaults.MOTION_ARM_END_MINUTE_DEFAULT,
    IntBounds(0, StreamDefaults.MINUTES_PER_DAY - 1),
)

/**
 * The arm schedule's day-of-week mask: one bit per ISO day (bit 0 = Monday …
 * bit 6 = Sunday). Clamped to at least one day armed — a zero mask would
 * disarm the schedule silently, which the enabled toggle already expresses.
 */
internal val motionArmDaysMaskPref = intPref(
    Keys.MOTION_ARM_DAYS_MASK,
    StreamDefaults.MOTION_ARM_DAYS_MASK_DEFAULT,
    IntBounds(StreamDefaults.MOTION_ARM_DAYS_MASK_MIN, StreamDefaults.MOTION_ARM_DAYS_MASK_MAX),
)

internal val soundDetectionEnabledPref = boolPref(Keys.SOUND_DETECTION_ENABLED, defaultTrue = false)

internal val soundThresholdPercentPref = intPref(
    Keys.SOUND_THRESHOLD_PERCENT,
    StreamDefaults.SOUND_THRESHOLD_PERCENT_DEFAULT,
    IntBounds(StreamDefaults.SOUND_THRESHOLD_MIN, StreamDefaults.SOUND_THRESHOLD_MAX),
)

/** Sound trigger threshold rides a tracked ambient noise floor (adaptive). */
internal val soundAdaptiveNoiseFloorPref = boolPref(Keys.SOUND_ADAPTIVE_NOISE_FLOOR, defaultTrue = false)

/** Local detection alerts are held inside the quiet-hours window. */
internal val alertQuietHoursEnabledPref = boolPref(Keys.ALERT_QUIET_HOURS_ENABLED, defaultTrue = false)

internal val alertQuietHoursStartMinutePref = intPref(
    Keys.ALERT_QUIET_HOURS_START_MINUTE,
    StreamDefaults.QUIET_HOURS_START_MINUTE_DEFAULT,
    IntBounds(0, StreamDefaults.MINUTES_PER_DAY - 1),
)

internal val alertQuietHoursEndMinutePref = intPref(
    Keys.ALERT_QUIET_HOURS_END_MINUTE,
    StreamDefaults.QUIET_HOURS_END_MINUTE_DEFAULT,
    IntBounds(0, StreamDefaults.MINUTES_PER_DAY - 1),
)

/** Sound events start a bounded clip (the motion post-roll duration) like motion does. */
internal val soundRecordingEnabledPref = boolPref(Keys.SOUND_RECORDING_ENABLED, defaultTrue = false)

internal val motionCooldownSecondsPref = intPref(
    Keys.MOTION_COOLDOWN_SECONDS,
    StreamDefaults.MOTION_COOLDOWN_SECONDS_DEFAULT,
    IntBounds(StreamDefaults.MOTION_COOLDOWN_MIN_SECONDS, StreamDefaults.MOTION_COOLDOWN_MAX_SECONDS),
)

internal val soundCooldownSecondsPref = intPref(
    Keys.SOUND_COOLDOWN_SECONDS,
    StreamDefaults.SOUND_COOLDOWN_SECONDS_DEFAULT,
    IntBounds(StreamDefaults.SOUND_COOLDOWN_MIN_SECONDS, StreamDefaults.SOUND_COOLDOWN_MAX_SECONDS),
)

/** ML gate class groups: which detected classes count toward an alert. All on by default. */
internal val mlIncludePersonPref = boolPref(Keys.ML_INCLUDE_PERSON, defaultTrue = true)

internal val mlIncludePetsPref = boolPref(Keys.ML_INCLUDE_PETS, defaultTrue = true)

internal val mlIncludeVehiclesPref = boolPref(Keys.ML_INCLUDE_VEHICLES, defaultTrue = true)

/** ML object detection gate: motion still triggers, but alerts ride a class verdict. */
internal val mlDetectionEnabledPref = boolPref(Keys.ML_DETECTION_ENABLED, defaultTrue = false)

internal val mlMinScorePercentPref = intPref(
    Keys.ML_MIN_SCORE_PERCENT,
    StreamDefaults.ML_SCORE_PERCENT_DEFAULT,
    IntBounds(StreamDefaults.ML_SCORE_MIN_PERCENT, StreamDefaults.ML_SCORE_MAX_PERCENT),
)

/** YAMNet sound classification: annotate-only labels ride sound events. */
internal val soundClassificationEnabledPref =
    boolPref(Keys.SOUND_CLASSIFICATION_ENABLED, defaultTrue = false)

internal val soundClassificationConfidencePercentPref = intPref(
    Keys.SOUND_CLASSIFICATION_CONFIDENCE_PERCENT,
    StreamDefaults.SOUND_CLASSIFICATION_PERCENT_DEFAULT,
    IntBounds(StreamDefaults.SOUND_CLASSIFICATION_MIN_PERCENT, StreamDefaults.SOUND_CLASSIFICATION_MAX_PERCENT),
)

/**
 * The user-narrowed YAMNet allow-list, stored as a string set. Both sides
 * run through the policy's normalize (unknown spellings drop out; an empty
 * set folds back to the curated default) — "persist a valid value" — so a
 * restored backup can never widen or empty the gate.
 */
internal val soundClassificationAllowedClassesPref = SettingPref(
    default = SoundClassPolicy.DEFAULT_ALLOWED_CLASSES,
    decode = { prefs ->
        SoundClassPolicy.normalizeAllowed(prefs[Keys.SOUND_CLASSIFICATION_ALLOWED_CLASSES] ?: emptySet())
    },
    encode = { prefs, value ->
        prefs[Keys.SOUND_CLASSIFICATION_ALLOWED_CLASSES] = SoundClassPolicy.normalizeAllowed(value)
    },
)

/**
 * YAMNet class triggers: when on, a window whose top label is one of the
 * chosen trigger classes at/above the confidence floor fires a detection
 * event of its own — additive to the RMS detector, never a replacement.
 */
internal val soundTriggerEnabledPref = boolPref(Keys.SOUND_TRIGGER_ENABLED, defaultTrue = false)

/**
 * The user-narrowed trigger class set, stored as a string set and normalized
 * through the policy exactly like the allow-list: unknown spellings drop
 * out, an empty set folds back to the curated default — the chips narrow,
 * they never disarm silently.
 */
internal val soundTriggerClassesPref = SettingPref(
    default = SoundClassPolicy.DEFAULT_TRIGGER_CLASSES,
    decode = { prefs ->
        SoundClassPolicy.normalizeTriggerClasses(prefs[Keys.SOUND_TRIGGER_CLASSES] ?: emptySet())
    },
    encode = { prefs, value ->
        prefs[Keys.SOUND_TRIGGER_CLASSES] = SoundClassPolicy.normalizeTriggerClasses(value)
    },
)

/** Continuous NVR-style loop recording: chained bounded segments while the camera is free. */
internal val continuousRecordingPref = boolPref(Keys.CONTINUOUS_RECORDING, defaultTrue = false)

internal val continuousSegmentMinutesPref = intPref(
    Keys.CONTINUOUS_SEGMENT_MINUTES,
    StreamDefaults.CONTINUOUS_SEGMENT_MINUTES_DEFAULT,
    IntBounds(StreamDefaults.CONTINUOUS_SEGMENT_MIN_MINUTES, StreamDefaults.CONTINUOUS_SEGMENT_MAX_MINUTES),
)

/** ONVIF Profile S device endpoint + WS-Discovery responder. */
internal val onvifEnabledPref = boolPref(Keys.ONVIF_ENABLED, defaultTrue = false)

/**
 * Eco idle-fps mode: while the device runs on battery with no stream
 * consumers, drop the frame rate to the eco floor and pause live-audio
 * encoding; restore on the first client, charger, or thermal event.
 */
internal val ecoIdleFpsEnabledPref = boolPref(Keys.ECO_IDLE_FPS_ENABLED, defaultTrue = false)

internal val webhookEnabledPref = boolPref(Keys.WEBHOOK_ENABLED, defaultTrue = false)

internal val webhookUrlPref = stringPref(Keys.WEBHOOK_URL, "")

/** Custom webhook POST headers as a JSON `{"Name": "value"}` map string. */
internal val webhookHeadersPref = stringPref(Keys.WEBHOOK_HEADERS, "")

internal val autoSirenPref = boolPref(Keys.AUTO_SIREN, defaultTrue = false)

internal val autoTorchPref = boolPref(Keys.AUTO_TORCH, defaultTrue = false)

internal val sirenDurationSecondsPref = intPref(
    Keys.SIREN_DURATION_SECONDS,
    StreamDefaults.SIREN_DURATION_SECONDS_DEFAULT,
    IntBounds(StreamDefaults.SIREN_DURATION_MIN_SECONDS, StreamDefaults.SIREN_DURATION_MAX_SECONDS),
)

internal val autoDeterrenceCooldownSecondsPref = intPref(
    Keys.AUTO_DETERRENCE_COOLDOWN_SECONDS,
    StreamDefaults.AUTO_DETERRENCE_COOLDOWN_SECONDS_DEFAULT,
    IntBounds(
        StreamDefaults.AUTO_DETERRENCE_COOLDOWN_MIN_SECONDS,
        StreamDefaults.AUTO_DETERRENCE_COOLDOWN_MAX_SECONDS,
    ),
)

/**
 * The time-of-day automation master toggle, off by default: a fresh install
 * must not start executing rules the user has never seen.
 */
internal val automationEnabledPref = boolPref(Keys.AUTOMATION_ENABLED, defaultTrue = false)

/**
 * The time-of-day rule list, the JSON-list pattern of [motionZonesPref]: a
 * Moshi codec behind AppJson's one instance with a total decode (malformed
 * payload → empty list) and "persist a valid value" on both sides — decode
 * mints ids for rules that lost theirs and sanitizes the whole list, encode
 * sanitizes before writing, so no writer (settings screen, Web API, backup
 * restore) can persist an out-of-bounds rule or an unknown action.
 */
internal val automationRulesPref = SettingPref(
    default = emptyList<AutomationRule>(),
    decode = { prefs -> parseAutomationRules(prefs[Keys.AUTOMATION_RULES]) },
    encode = { prefs, rules ->
        prefs[Keys.AUTOMATION_RULES] = serializeAutomationRules(rules)
    },
)

internal val backupEnabledPref = boolPref(Keys.BACKUP_ENABLED, defaultTrue = false)

internal val backupWifiOnlyPref = boolPref(Keys.BACKUP_WIFI_ONLY, defaultTrue = true)

/** `"webdav"` (default) or `"telegram"`; anything else decodes back to webdav at the policy. */
internal val backupTargetPref = stringPref(Keys.BACKUP_TARGET, BackupTargetPolicy.DEFAULT_WIRE_NAME)

internal val backupWebdavUrlPref = stringPref(Keys.BACKUP_WEBDAV_URL, "")

internal val backupWebdavUsernamePref = stringPref(Keys.BACKUP_WEBDAV_USERNAME, "")

internal val backupWebdavPasswordPref = stringPref(Keys.BACKUP_WEBDAV_PASSWORD, "")

internal val telegramBotTokenPref = stringPref(Keys.TELEGRAM_BOT_TOKEN, "")

internal val telegramChatIdPref = stringPref(Keys.TELEGRAM_CHAT_ID, "")

/** Whether the read-only API token path is armed; the hash gates nothing while this is off. */
internal val apiTokenEnabledPref = boolPref(Keys.API_TOKEN_ENABLED, defaultTrue = false)

/** SHA-256 hex of the API token — the token itself is never persisted. */
internal val apiTokenHashPref = stringPref(Keys.API_TOKEN_HASH, "")

internal val httpsEnabledPref = boolPref(Keys.HTTPS_ENABLED, defaultTrue = false)

// RTSP TLS is its own setting (issue #18: HTTPS and RTSP/RTSPS are chosen
// independently — an HTTPS dashboard must not force rtsps:// on an RTSP
// client that only speaks plain RTSP). Before the key existed the scheme was
// implied by the HTTPS flag; the store's init seeds it once from the stored
// HTTPS value so existing rtsps users keep their scheme across the update.
internal val rtspTlsEnabledPref = boolPref(Keys.RTSP_TLS, defaultTrue = false)

/**
 * Compatibility switch: advertise RTSP Basic instead of Digest. Digest
 * remains accepted either way; this only changes the challenge a client
 * sees, for players that cannot complete the Digest handshake.
 */
// Default-on since issue #37: Basic is the advertised RTSP scheme unless the
// user turns the toggle off, because mainstream camera clients (FFmpeg under
// Agent DVR, tinyCam) complete Basic reliably while implementations of the
// Digest handshake vary — Digest stays accepted either way, so compat-off
// installs keep working. The descriptor default covers never-written keys;
// [migrateRtspBasicAuthCompatDefault] covers installs whose stored value is
// the old default materialized by a settings save.
internal val rtspBasicAuthCompatPref = boolPref(Keys.RTSP_BASIC_AUTH_COMPAT, defaultTrue = true)

/**
 * The one-time Basic-compat default flip (issue #37), as a pure map edit:
 * the first store init after the upgrade writes the compat key ON and
 * stamps the marker; every later run is a no-op, so a user who turns the
 * toggle back off keeps Digest advertised. The marker exists because the
 * compat key alone cannot tell "deliberately off" from "old default
 * materialized by a settings-section save" — installs in the second shape
 * (the common one) must flip once or the new default never reaches them.
 * A deliberate pre-upgrade opt-out is flipped once too and can be re-set;
 * Digest stays accepted throughout, so the flip cannot lock anyone out.
 * JVM-tested against `preferencesOf` maps (RtspBasicAuthCompatMigrationTest).
 */
internal fun migrateRtspBasicAuthCompatDefault(prefs: MutablePreferences) {
    if (prefs[Keys.RTSP_BASIC_AUTH_COMPAT_DEFAULTED] == null) {
        writeBool(prefs, Keys.RTSP_BASIC_AUTH_COMPAT, true)
        writeBool(prefs, Keys.RTSP_BASIC_AUTH_COMPAT_DEFAULTED, true)
    }
}

/**
 * The one-time RTSP-TLS seeding, as a pure map edit: while the `rtsp_tls`
 * key is absent, write the value the HTTPS flag implied before the split
 * (`"true"` when HTTPS was stored on, `"false"` otherwise); a present key is
 * never touched, so every later run is a no-op and the two toggles stay
 * independent. JVM-tested against `preferencesOf` maps (RtspTlsMigrationTest).
 */
internal fun migrateRtspTlsPrefs(prefs: MutablePreferences) {
    if (prefs[Keys.RTSP_TLS] == null) {
        writeBool(prefs, Keys.RTSP_TLS, readBool(prefs, Keys.HTTPS_ENABLED, defaultTrue = false))
    }
}

internal val audioDeviceIdPref = stringPref(Keys.AUDIO_DEVICE_ID, "")

internal val resumeStreamsOnBootPref = boolPref(Keys.RESUME_STREAMS_ON_BOOT, defaultTrue = false)

/**
 * The FSI camera-resume prompt (blueprint P1 item 11 — the tier ladder's T6):
 * opt-in, default OFF. It is the only unattended path that restores CAMERA
 * after a process death or reboot, and it buys that by lighting the screen
 * (a full-screen intent auto-launches over locked/off screens) — directly
 * against the service-first relaunch's headless promise, so a fresh install
 * must never wake its owner's phone at 3 a.m. without having asked.
 */
internal val fsiCameraResumePref = boolPref(Keys.FSI_CAMERA_RESUME, defaultTrue = false)

/**
 * The keep-awake master toggle, on by default: the app's posture is
 * unattended operation (a mounted security phone must not go dark because
 * the screen locked), quitting is an explicit act, so staying awake is the
 * default and the battery cost is what the user opts out of — the mirror of
 * the automation toggle's fresh-install conservatism.
 */
internal val keepAwakeEnabledPref = boolPref(Keys.KEEP_AWAKE_ENABLED, defaultTrue = true)

/** Local detection notifications: on by default — the channel is opt-out. */
internal val detectionNotificationsEnabledPref =
    boolPref(Keys.DETECTION_NOTIFICATIONS_ENABLED, defaultTrue = true)

/**
 * The first-run guide's completion flag, default OFF: a fresh install owes
 * its user the onboarding once. The Onboarding Gate decides off the disk
 * twin (`onboardingCompletedFromDisk`) — never this descriptor's shared
 * flow, whose default-first replay would show the guide to every upgrade.
 */
internal val onboardingCompletedPref = boolPref(Keys.ONBOARDING_COMPLETED, defaultTrue = false)

/** The Finish-setup card's dismissal — one persisted "stop reminding me". */
internal val setupCardDismissedPref = boolPref(Keys.SETUP_CARD_DISMISSED, defaultTrue = false)

/**
 * The asks-since-the-last-grant counters (camera, microphone, notifications,
 * local network): the one fact the platform cannot answer for us. A count,
 * not a flag — "not granted, no rationale" is a permanent denial only after
 * two unanswered asks; one is a dismissed dialog or an expired one-time
 * grant, both of which still have a dialog to show. The count resets to
 * zero whenever a probe sees a grant, so nothing about a GRANT is otherwise
 * stored or trusted — grants are re-probed live on every resume (one-time
 * grants expire, unused permissions auto-reset, Settings can revoke at any
 * time).
 */
internal val cameraPermissionAskedPref = intPref(Keys.CAMERA_PERMISSION_ASKED, default = 0)

internal val microphonePermissionAskedPref =
    intPref(Keys.MICROPHONE_PERMISSION_ASKED, default = 0)

internal val notificationPermissionAskedPref =
    intPref(Keys.NOTIFICATION_PERMISSION_ASKED, default = 0)

internal val localNetworkPermissionAskedPref =
    intPref(Keys.LOCAL_NETWORK_PERMISSION_ASKED, default = 0)

internal val tamperDetectionEnabledPref = boolPref(Keys.TAMPER_DETECTION_ENABLED, defaultTrue = false)

internal val mqttEnabledPref = boolPref(Keys.MQTT_ENABLED, defaultTrue = false)

internal val mqttBrokerHostPref = stringPref(Keys.MQTT_BROKER_HOST, "") { it.trim() }

internal val mqttBrokerPortPref = intPref(
    Keys.MQTT_BROKER_PORT,
    StreamDefaults.MQTT_PORT_DEFAULT,
    IntBounds(StreamDefaults.MQTT_PORT_MIN, StreamDefaults.MQTT_PORT_MAX),
)

internal val mqttUsernamePref = stringPref(Keys.MQTT_USERNAME, "")

/** Stored raw like the WebDAV password; the wire contract keeps it write-only. */
internal val mqttPasswordPref = stringPref(Keys.MQTT_PASSWORD, "")

internal val mqttTlsPref = boolPref(Keys.MQTT_TLS, defaultTrue = false)

/** The save-side normalization home: whitespace and trailing slashes never persist. */
internal val mqttDiscoveryPrefixPref = stringPref(Keys.MQTT_DISCOVERY_PREFIX, StreamDefaults.MQTT_DISCOVERY_PREFIX_DEFAULT) {
    it.trim().trimEnd('/')
}

/**
 * MQTT telemetry: client events and the periodic sensor readings (battery,
 * thermal, encoded bitrate, clients) ride the alert publisher's connection.
 * Off by default — the alert entities are the MQTT feature's core.
 */
internal val mqttTelemetryEnabledPref = boolPref(Keys.MQTT_TELEMETRY_ENABLED, defaultTrue = false)

/** Web Push alerts to subscribed browsers: the phone-side master gate, off by default. */
internal val pushEnabledPref = boolPref(Keys.PUSH_ENABLED, defaultTrue = false)

/**
 * UnifiedPush alerts to registered receiver endpoints: an independent gate,
 * off by default. A paired Android receiver (or any UnifiedPush app) can be
 * armed without also arming browser dashboards.
 */
internal val unifiedPushEnabledPref = boolPref(Keys.UNIFIED_PUSH_ENABLED, defaultTrue = false)

/**
 * The RFC 8292 `sub` contact — a mailto: URI carried in every VAPID JWT. A
 * device-local setting (push services may use it to contact the operator);
 * it does not round-trip over the Web API, like the update-check settings.
 */
internal val pushVapidSubjectPref = stringPref(Keys.PUSH_VAPID_SUBJECT, StreamDefaults.PUSH_VAPID_SUBJECT_DEFAULT) {
    // The sub grammar has one home: VapidSubjectPolicy (also drives the
    // settings field's live error and the sender's fail-open). URI schemes
    // are case-insensitive, so a persisted "Mailto:…" survives decode.
    val trimmed = it.trim()
    if (VapidSubjectPolicy.isUsable(trimmed)) {
        trimmed
    } else {
        StreamDefaults.PUSH_VAPID_SUBJECT_DEFAULT
    }
}

/** Capture retention in days; 0 keeps captures forever. Clamped to 0..365. */
internal val captureRetentionDaysPref = intPref(
    Keys.CAPTURE_RETENTION_DAYS,
    StreamDefaults.RETENTION_DAYS_DISABLED,
    IntBounds(StreamDefaults.RETENTION_DAYS_MIN, StreamDefaults.RETENTION_DAYS_MAX),
)

/** Detection-event retention in days; 0 keeps events forever. Clamped to 0..365. */
internal val eventRetentionDaysPref = intPref(
    Keys.EVENT_RETENTION_DAYS,
    StreamDefaults.RETENTION_DAYS_DISABLED,
    IntBounds(StreamDefaults.RETENTION_DAYS_MIN, StreamDefaults.RETENTION_DAYS_MAX),
)

/** Detection-statistics retention in days; 0 keeps the lifetime statistics forever. Clamped to 0..365. */
internal val statsRetentionDaysPref = intPref(
    Keys.STATS_RETENTION_DAYS,
    StreamDefaults.RETENTION_DAYS_DISABLED,
    IntBounds(StreamDefaults.RETENTION_DAYS_MIN, StreamDefaults.RETENTION_DAYS_MAX),
)

/**
 * The capture-history storage quota in MB: the oldest captures age out once
 * LensCast's media passes it. 0 is not a valid quota (the clamp floor is the
 * 100 MB minimum); "keep forever" is the retention-days setting's 0 sentinel.
 */
internal val storageQuotaMbPref = intPref(
    Keys.STORAGE_QUOTA_MB,
    StreamDefaults.STORAGE_QUOTA_MB_DEFAULT,
    IntBounds(StreamDefaults.STORAGE_QUOTA_MB_MIN, StreamDefaults.STORAGE_QUOTA_MB_MAX),
)

/**
 * Opt-in media-at-rest encryption (AES-256-GCM per file, one Keystore key):
 * default off, and deliberately migration-free — flipping it never
 * re-encrypts or decrypts existing media, because the reader sniffs each
 * file's magic header, so a mixed library stays readable in any direction.
 */
internal val mediaEncryptionEnabledPref = boolPref(Keys.MEDIA_ENCRYPTION_ENABLED, defaultTrue = false)


// On by default: without it a mid-stream camera death (an OEM background
// sweep, the while-in-use camera policy denying a reopen) leaves a zombie —
// the dashboard reports active while no frame reaches any client, forever.
// The watchdog's escalating tiers are the only in-process cure, and its HARD
// tier's re-initialization is what un-poisons CameraX's "Cams:0" empty list.
internal val watchdogEnabledPref = boolPref(Keys.WATCHDOG_ENABLED, defaultTrue = true)

// On by default (issue #38): a viewer stream parked on a dead frame source
// is reaped server-side instead of holding its slot forever. Off restores
// the wait-forever behavior for viewers riding out a long camera stall.
internal val mjpegStaleReapEnabledPref = boolPref(Keys.MJPEG_STALE_REAP_ENABLED, defaultTrue = true)

internal val watchdogMaxRetriesPref = intPref(
    Keys.WATCHDOG_MAX_RETRIES,
    StreamDefaults.WATCHDOG_MAX_RETRIES,
    IntBounds(StreamDefaults.WATCHDOG_MAX_RETRIES_MIN, StreamDefaults.WATCHDOG_MAX_RETRIES_MAX),
)

internal val watchdogCheckIntervalSecondsPref = intPref(
    Keys.WATCHDOG_CHECK_INTERVAL_SECONDS,
    StreamDefaults.WATCHDOG_CHECK_INTERVAL_SECONDS,
    IntBounds(
        StreamDefaults.WATCHDOG_CHECK_INTERVAL_MIN_SECONDS,
        StreamDefaults.WATCHDOG_CHECK_INTERVAL_MAX_SECONDS,
    ),
)

internal val overlaySettingsPref = SettingPref(
    default = OverlaySettings.DEFAULT,
    decode = ::decodeOverlaySettings,
    encode = ::encodeOverlaySettings,
)

internal val updateAutoCheckEnabledPref = boolPref(Keys.UPDATE_AUTO_CHECK_ENABLED, defaultTrue = true)

// Opt-in GitHub pre-release channel. Stable-only by default; the fdroid
// flavor has no self-updater, so nothing reads this there.
internal val updateIncludeBetaPref = boolPref(Keys.UPDATE_INCLUDE_BETA, defaultTrue = false)

internal val updateLastCheckTimePref = longPref(Keys.UPDATE_LAST_CHECK_TIME, default = 0L)

internal val updateDismissedVersionPref = stringPref(Keys.UPDATE_DISMISSED_VERSION, default = "")

private val webUiLayoutAdapter by lazy {
    AppJson.moshi.adapter(WebUiLayoutDto::class.java)
}

/**
 * The UI-layout persistence codec. Missing or malformed JSON is a total decode
 * to [WebUiLayoutPolicy.defaultLayout]; a decoded document is sanitized before
 * any caller sees it. Internal so JVM tests can pin corrupt-input handling
 * without a Context or DataStore.
 */
internal fun parseWebUiLayout(jsonString: String?): WebUiLayoutDto {
    val fallback = WebUiLayoutPolicy.defaultLayout()
    if (jsonString.isNullOrEmpty()) return fallback
    return runCatching {
        val layout = webUiLayoutAdapter.fromJson(jsonString) ?: return fallback
        WebUiLayoutPolicy.sanitize(layout)
    }.getOrDefault(fallback)
}

/** Encode only a sanitized layout; an adapter failure persists the default document. */
internal fun serializeWebUiLayout(layout: WebUiLayoutDto): String = runCatching {
    webUiLayoutAdapter.toJson(WebUiLayoutPolicy.sanitize(layout))
}.getOrElse {
    webUiLayoutAdapter.toJson(WebUiLayoutPolicy.defaultLayout())
}

/** The composite camera-settings decode: every key keeps its exact read convention. */
private fun decodeCameraSettings(prefs: Preferences): CameraSettings = CameraSettings(
    exposureCompensation = prefs[Keys.EXPOSURE_COMPENSATION] ?: 0,
    iso = if (prefs[Keys.ISO_AUTO] == "false") prefs[Keys.ISO] else null,
    exposureTime = if (prefs[Keys.EXPOSURE_TIME_AUTO] == "false") prefs[Keys.EXPOSURE_TIME] else null,
    focusMode = parseEnum(prefs[Keys.FOCUS_MODE], FocusMode.AUTO),
    focusDistance = if (prefs[Keys.FOCUS_DISTANCE_NULL] != "true") prefs[Keys.FOCUS_DISTANCE] else null,
    whiteBalance = parseEnum(prefs[Keys.WHITE_BALANCE], WhiteBalance.AUTO),
    colorTemperature = if (prefs[Keys.COLOR_TEMPERATURE_NULL] != "true") prefs[Keys.COLOR_TEMPERATURE] else null,
    zoomRatio = prefs[Keys.ZOOM_RATIO] ?: 1.0f,
    frameRate = prefs[Keys.FRAME_RATE] ?: StreamDefaults.STREAM_FPS,
    resolution = parseEnum(prefs[Keys.RESOLUTION], Resolution.FHD_1080P),
    stabilization = readBool(prefs, Keys.STABILIZATION, defaultTrue = true),
    hdrMode = parseEnum(prefs[Keys.HDR_MODE], HdrMode.OFF),
    sceneMode = prefs[Keys.SCENE_MODE],
    nightVisionMode = parseEnum(prefs[Keys.NIGHT_VISION_MODE], NightVisionMode.OFF),
    torchEnabled = readBool(prefs, Keys.TORCH_ENABLED, defaultTrue = false),
    // Absent = device default strength; a present key is the API 33+ override.
    torchStrength = prefs[Keys.TORCH_STRENGTH],
    outputRotation = OutputRotationPolicy.coerce(prefs[Keys.OUTPUT_ROTATION] ?: 0),
    orientationLocked = readBool(prefs, Keys.ORIENTATION_LOCKED, defaultTrue = false),
)

private fun encodeCameraSettings(prefs: MutablePreferences, settings: CameraSettings) {
    // The save-side clamp owner (the Settings Store invariant): every
    // bounded camera field coerces HERE, whatever the writer (in-app
    // editor, automation merge, Web API catalog rebuild) — the bounds are
    // the CameraSettings companion's persistence bounds, and the device's
    // live ranges still win at apply time. One deliberate exception:
    // exposure compensation is NOT clamped here, because the in-app
    // quick-setting slider spans the device's live AE-compensation range
    // verbatim (CameraService publishes it uncapped, unlike zoom's
    // effectiveZoomRange) — a device advertising wider than the web
    // persistence bound legitimately persists beyond it, and the plan
    // clamps to the live range at apply. The web boundary keeps its ±12
    // clamp in CameraFieldCatalog, byte-identical to the hand ladder this
    // replaced. The nullable-positive rule (iso/exposureTime) also lives
    // here: a non-positive manual value is auto, never a stored manual 0.
    prefs[Keys.EXPOSURE_COMPENSATION] = settings.exposureCompensation
    val iso = settings.iso?.takeIf { it > 0 }
    if (iso != null) {
        prefs[Keys.ISO] = iso
        prefs[Keys.ISO_AUTO] = "false"
    } else {
        prefs[Keys.ISO_AUTO] = "true"
    }
    val exposureTime = settings.exposureTime?.takeIf { it > 0 }
    if (exposureTime != null) {
        prefs[Keys.EXPOSURE_TIME] = exposureTime
        prefs[Keys.EXPOSURE_TIME_AUTO] = "false"
    } else {
        prefs[Keys.EXPOSURE_TIME_AUTO] = "true"
    }
    prefs[Keys.FOCUS_MODE] = settings.focusMode.name
    val focusDistance = settings.focusDistance?.coerceIn(0f, CameraSettings.FOCUS_DISTANCE_MAX)
    if (focusDistance != null) {
        prefs[Keys.FOCUS_DISTANCE] = focusDistance
        prefs[Keys.FOCUS_DISTANCE_NULL] = "false"
    } else {
        prefs[Keys.FOCUS_DISTANCE_NULL] = "true"
    }
    prefs[Keys.WHITE_BALANCE] = settings.whiteBalance.name
    val colorTemperature = settings.colorTemperature?.coerceIn(
        CameraSettings.COLOR_TEMPERATURE_MIN,
        CameraSettings.COLOR_TEMPERATURE_MAX,
    )
    if (colorTemperature != null) {
        prefs[Keys.COLOR_TEMPERATURE] = colorTemperature
        prefs[Keys.COLOR_TEMPERATURE_NULL] = "false"
    } else {
        prefs[Keys.COLOR_TEMPERATURE_NULL] = "true"
    }
    prefs[Keys.ZOOM_RATIO] = settings.zoomRatio.coerceIn(
        CameraSettings.ZOOM_RATIO_MIN,
        CameraSettings.ZOOM_RATIO_MAX,
    )
    prefs[Keys.FRAME_RATE] = settings.frameRate.coerceIn(
        CameraSettings.FRAME_RATE_MIN,
        CameraSettings.FRAME_RATE_MAX,
    )
    prefs[Keys.RESOLUTION] = settings.resolution.name
    writeBool(prefs, Keys.STABILIZATION, settings.stabilization)
    prefs[Keys.HDR_MODE] = settings.hdrMode.name
    if (settings.sceneMode != null) {
        prefs[Keys.SCENE_MODE] = settings.sceneMode
    } else {
        prefs.remove(Keys.SCENE_MODE)
    }
    prefs[Keys.NIGHT_VISION_MODE] = settings.nightVisionMode.name
    writeBool(prefs, Keys.TORCH_ENABLED, settings.torchEnabled)
    // Optional like sceneMode: written only when set, removed when null so a
    // cleared strength decodes back to the device default, never a stale key.
    // The write clamps into the persistence bound (1..MAX_REQUESTED_LEVEL):
    // every other bounded CameraSettings field clamps at the store, so a
    // writer that sends a raw out-of-span strength still persists a valid
    // one — the device's real max keeps winning at apply time.
    if (settings.torchStrength != null) {
        prefs[Keys.TORCH_STRENGTH] = settings.torchStrength.coerceIn(
            TorchStrengthPolicy.MIN_LEVEL,
            TorchStrengthPolicy.MAX_REQUESTED_LEVEL,
        )
    } else {
        prefs.remove(Keys.TORCH_STRENGTH)
    }
    prefs[Keys.OUTPUT_ROTATION] = OutputRotationPolicy.coerce(settings.outputRotation)
    writeBool(prefs, Keys.ORIENTATION_LOCKED, settings.orientationLocked)
}

private fun decodeOverlaySettings(prefs: Preferences): OverlaySettings {
    val defaults = OverlaySettings.DEFAULT
    return OverlaySettings(
        enabled = readBool(prefs, Keys.OVERLAY_ENABLED, defaultTrue = false),
        showTimestamp = readBool(prefs, Keys.OVERLAY_SHOW_TIMESTAMP, defaultTrue = true),
        timestampFormat = prefs[Keys.OVERLAY_TIMESTAMP_FORMAT] ?: defaults.timestampFormat,
        showBranding = readBool(prefs, Keys.OVERLAY_SHOW_BRANDING, defaultTrue = false),
        brandingText = prefs[Keys.OVERLAY_BRANDING_TEXT] ?: defaults.brandingText,
        showStatus = readBool(prefs, Keys.OVERLAY_SHOW_STATUS, defaultTrue = false),
        showIlluminance = readBool(prefs, Keys.OVERLAY_SHOW_ILLUMINANCE, defaultTrue = false),
        showCustomText = readBool(prefs, Keys.OVERLAY_SHOW_CUSTOM_TEXT, defaultTrue = false),
        customText = prefs[Keys.OVERLAY_CUSTOM_TEXT] ?: defaults.customText,
        position = parseEnum(prefs[Keys.OVERLAY_POSITION], OverlayPosition.TOP_LEFT),
        fontSize = prefs[Keys.OVERLAY_FONT_SIZE] ?: defaults.fontSize,
        textColor = prefs[Keys.OVERLAY_TEXT_COLOR] ?: defaults.textColor,
        backgroundColor = prefs[Keys.OVERLAY_BG_COLOR] ?: defaults.backgroundColor,
        padding = prefs[Keys.OVERLAY_PADDING] ?: defaults.padding,
        lineHeight = prefs[Keys.OVERLAY_LINE_HEIGHT] ?: defaults.lineHeight,
        maskingEnabled = readBool(prefs, Keys.MASKING_ENABLED, defaultTrue = false),
        maskingZones = parseMaskingZones(prefs[Keys.MASKING_ZONES]),
    )
}

private fun encodeOverlaySettings(prefs: MutablePreferences, settings: OverlaySettings) {
    // The save-side clamp owner: out-of-range overlay/masking values are
    // coerced here, whatever the writer (settings screen or Web API).
    val normalized = OverlaySettings.normalized(settings)
    writeBool(prefs, Keys.OVERLAY_ENABLED, normalized.enabled)
    writeBool(prefs, Keys.OVERLAY_SHOW_TIMESTAMP, normalized.showTimestamp)
    prefs[Keys.OVERLAY_TIMESTAMP_FORMAT] = normalized.timestampFormat
    writeBool(prefs, Keys.OVERLAY_SHOW_BRANDING, normalized.showBranding)
    prefs[Keys.OVERLAY_BRANDING_TEXT] = normalized.brandingText
    writeBool(prefs, Keys.OVERLAY_SHOW_STATUS, normalized.showStatus)
    writeBool(prefs, Keys.OVERLAY_SHOW_ILLUMINANCE, normalized.showIlluminance)
    writeBool(prefs, Keys.OVERLAY_SHOW_CUSTOM_TEXT, normalized.showCustomText)
    prefs[Keys.OVERLAY_CUSTOM_TEXT] = normalized.customText
    prefs[Keys.OVERLAY_POSITION] = normalized.position.name
    prefs[Keys.OVERLAY_FONT_SIZE] = normalized.fontSize
    prefs[Keys.OVERLAY_TEXT_COLOR] = normalized.textColor
    prefs[Keys.OVERLAY_BG_COLOR] = normalized.backgroundColor
    prefs[Keys.OVERLAY_PADDING] = normalized.padding
    prefs[Keys.OVERLAY_LINE_HEIGHT] = normalized.lineHeight
    writeBool(prefs, Keys.MASKING_ENABLED, normalized.maskingEnabled)
    prefs[Keys.MASKING_ZONES] = serializeMaskingZones(normalized.maskingZones)
}

/**
 * The persisted masking-zone JSON shape, behind [AppJson]'s one Moshi
 * instance. The field names, types, and declaration order mirror the original
 * hand-typed org.json writer byte for byte — they are frozen so
 * previously persisted DataStore values keep decoding. Every field is
 * nullable so an absent key can fold back to its documented per-field
 * fallback exactly as the old `opt*` reads did (DEFAULT values, fresh UUID
 * for an absent id) — never make these fields non-nullable, or old payloads
 * with partial zones stop decoding.
 */
/**
 * The persisted sub-region ring (issue #36), shared by both zone codecs.
 * Nullable fields fold to fallbacks exactly like the zone fields around
 * them; a ring that does not survive [ZonePolygonPolicy] simply drops.
 */
@JsonClass(generateAdapter = true)
internal data class ZonePointJson(
    val x: Double? = null,
    val y: Double? = null,
)

@JsonClass(generateAdapter = true)
internal data class ZonePolygonJson(
    val id: String? = null,
    val points: List<ZonePointJson>? = null,
)

internal fun ZonePolygon.toJson() = ZonePolygonJson(
    id = id,
    points = points.map { ZonePointJson(x = it.x.toDouble(), y = it.y.toDouble()) },
)

internal fun ZonePolygonJson.toPolygon(): ZonePolygon = ZonePolygon(
    id = id ?: java.util.UUID.randomUUID().toString(),
    points = points.orEmpty().map { ZonePoint((it.x ?: 0.0).toFloat(), (it.y ?: 0.0).toFloat()) },
)

@JsonClass(generateAdapter = true)
internal data class MaskingZoneJson(
    val id: String? = null,
    val label: String? = null,
    val enabled: Boolean? = null,
    val type: String? = null,
    val x: Double? = null,
    val y: Double? = null,
    val width: Double? = null,
    val height: Double? = null,
    val pixelateSize: Int? = null,
    val blurRadius: Double? = null,
    /** Sub-region rings (issue #36); absent on legacy payloads, which decode from the rectangle fields. */
    val polygons: List<ZonePolygonJson>? = null,
    /** The editor's paint (issue #36); blank on payloads saved before colours were stored. */
    val color: String? = null,
)

private val maskingZonesType = Types.newParameterizedType(
    List::class.java,
    MaskingZoneJson::class.java,
)

private val maskingZonesAdapter by lazy {
    AppJson.moshi.adapter<List<MaskingZoneJson>>(maskingZonesType)
}

/**
 * The masking-zone persistence codec. Decode is total: a null/empty string
 * decodes to an empty list, any malformed payload logs and falls back to an
 * empty list, and absent fields fold to their fallbacks. Internal so JVM
 * tests can pin the persisted shape and the legacy/malformed handling
 * without a Context or DataStore.
 */
internal fun parseMaskingZones(jsonString: String?): List<MaskingZone> {
    if (jsonString.isNullOrEmpty()) return emptyList()
    return try {
        val defaults = MaskingZone.DEFAULT
        val dtos = maskingZonesAdapter.fromJson(jsonString) ?: return emptyList()
        dtos.map { dto ->
            val id = dto.id ?: java.util.UUID.randomUUID().toString()
            val type = dto.type?.let { parseEnum(it, MaskingType.BLACKOUT) } ?: MaskingType.BLACKOUT
            val pixelateSize = dto.pixelateSize ?: defaults.pixelateSize
            val blurRadius = (dto.blurRadius ?: defaults.blurRadius.toDouble()).toFloat()
            // Sub-region rings win when present (explicitly empty included:
            // an inert zone stays inert); a legacy payload (rectangle
            // fields only, rings absent) decodes as its one rectangle polygon.
            val rings = dto.polygons
            val color = dto.color ?: defaults.color
            if (rings != null) {
                MaskingZone(
                    id = id,
                    label = dto.label ?: defaults.label,
                    enabled = dto.enabled ?: defaults.enabled,
                    type = type,
                    polygons = ZonePolygonPolicy.normalizedPolygons(rings.map { it.toPolygon() }),
                    pixelateSize = pixelateSize,
                    blurRadius = blurRadius,
                    color = color,
                )
            } else {
                MaskingZone(
                    id = id,
                    label = dto.label ?: defaults.label,
                    enabled = dto.enabled ?: defaults.enabled,
                    type = type,
                    x = (dto.x ?: defaults.x.toDouble()).toFloat(),
                    y = (dto.y ?: defaults.y.toDouble()).toFloat(),
                    width = (dto.width ?: defaults.width.toDouble()).toFloat(),
                    height = (dto.height ?: defaults.height.toDouble()).toFloat(),
                    pixelateSize = pixelateSize,
                    blurRadius = blurRadius,
                    color = color,
                )
            }
        }
    } catch (e: Exception) {
        Log.e("SettingsDataStore", "Failed to parse masking zones", e)
        emptyList()
    }
}

internal fun serializeMaskingZones(zones: List<MaskingZone>): String {
    return try {
        val dtos = zones.map { zone ->
            MaskingZoneJson(
                id = zone.id,
                label = zone.label,
                enabled = zone.enabled,
                type = zone.type.name,
                x = zone.x.toDouble(),
                y = zone.y.toDouble(),
                width = zone.width.toDouble(),
                height = zone.height.toDouble(),
                pixelateSize = zone.pixelateSize,
                blurRadius = zone.blurRadius.toDouble(),
                // The rectangle fields stay as the first sub-region's bounds
                // mirror, so a downgraded build still paints the main area.
                polygons = zone.polygons.map { it.toJson() },
                color = zone.color,
            )
        }
        maskingZonesAdapter.toJson(dtos)
    } catch (e: Exception) {
        Log.e("SettingsDataStore", "Failed to serialize masking zones", e)
        "[]"
    }
}

/**
 * The persisted motion-zone JSON shape. New persistence (no legacy payload to
 * stay decode-compatible with), but the same nullable-field + total-decode
 * conventions as the masking codec, so a malformed payload degrades to an
 * empty zone list instead of killing the whole store decode.
 */
@JsonClass(generateAdapter = true)
internal data class MotionZoneJson(
    val id: String? = null,
    val label: String? = null,
    val enabled: Boolean? = null,
    val x: Double? = null,
    val y: Double? = null,
    val width: Double? = null,
    val height: Double? = null,
    /** Sub-region rings (issue #36); absent on legacy payloads, which decode from the rectangle fields. */
    val polygons: List<ZonePolygonJson>? = null,
    /** The editor's paint (issue #36); blank on payloads saved before colours were stored. */
    val color: String? = null,
)

private val motionZonesType = Types.newParameterizedType(
    List::class.java,
    MotionZoneJson::class.java,
)

private val motionZonesAdapter by lazy {
    AppJson.moshi.adapter<List<MotionZoneJson>>(motionZonesType)
}

internal fun parseMotionZones(jsonString: String?): List<MotionZone> {
    if (jsonString.isNullOrEmpty()) return emptyList()
    return try {
        val defaults = MotionZone.DEFAULT
        val dtos = motionZonesAdapter.fromJson(jsonString) ?: return emptyList()
        dtos.map { dto ->
            val id = dto.id ?: java.util.UUID.randomUUID().toString()
            val label = dto.label ?: defaults.label
            val enabled = dto.enabled ?: defaults.enabled
            // Sub-region rings win when present (explicitly empty included:
            // an inert zone stays inert); a legacy payload (rectangle
            // fields only, rings absent) decodes as its one rectangle polygon.
            val rings = dto.polygons
            val color = dto.color ?: defaults.color
            MotionZone.normalized(
                if (rings != null) {
                    MotionZone(
                        id = id,
                        label = label,
                        enabled = enabled,
                        polygons = rings.map { it.toPolygon() },
                        color = color,
                    )
                } else {
                    MotionZone(
                        id = id,
                        label = label,
                        enabled = enabled,
                        x = (dto.x ?: defaults.x.toDouble()).toFloat(),
                        y = (dto.y ?: defaults.y.toDouble()).toFloat(),
                        width = (dto.width ?: defaults.width.toDouble()).toFloat(),
                        height = (dto.height ?: defaults.height.toDouble()).toFloat(),
                        color = color,
                    )
                },
            )
        }
    } catch (e: Exception) {
        Log.e("SettingsDataStore", "Failed to parse motion zones", e)
        emptyList()
    }
}

internal fun serializeMotionZones(zones: List<MotionZone>): String {
    return try {
        val dtos = zones.map { zone ->
            val normalized = MotionZone.normalized(zone)
            MotionZoneJson(
                id = normalized.id,
                label = normalized.label,
                enabled = normalized.enabled,
                x = normalized.x.toDouble(),
                y = normalized.y.toDouble(),
                width = normalized.width.toDouble(),
                height = normalized.height.toDouble(),
                // The rectangle fields stay as the first sub-region's bounds
                // mirror, so a downgraded build still watches the main area.
                polygons = normalized.polygons.map { it.toJson() },
                color = normalized.color,
            )
        }
        motionZonesAdapter.toJson(dtos)
    } catch (e: Exception) {
        Log.e("SettingsDataStore", "Failed to serialize motion zones", e)
        "[]"
    }
}

/**
 * The automation-rule persistence codec, behind [AppJson]'s one Moshi
 * instance. The persisted shape IS the domain [AutomationRule] (@JsonClass,
 * one declaration — there is no separate persistence mirror to keep in
 * lockstep). The same total-decode conventions as the masking/motion codecs
 * hold: Moshi codegen folds every absent key to the data class's documented
 * default (so pre-if/then payloads decode unchanged), a malformed payload
 * degrades to an empty rule list instead of killing the whole store decode,
 * and params ride a string map so the shape never needs versioning when an
 * action gains a parameter. [AutomationRule.lastFiredAt] never persists:
 * the sanitize below resets it, and this serializer never sees it set.
 */
private val automationRulesType = Types.newParameterizedType(
    List::class.java,
    AutomationRule::class.java,
)

private val automationRulesAdapter by lazy {
    // The rule graph's adapters ride AutomationRuleJson — AppJson plus the
    // vocabulary enums' wire-id adapters — so the persisted triggerType/
    // conditionMode/missedRunPolicy stay the exact canonical string ids the
    // String fields wrote (plain AppJson would emit the enums' NAMES, a
    // byte break against every existing document).
    AutomationRuleJson.moshi.adapter<List<AutomationRule>>(automationRulesType)
}

/**
 * The automation-rule persistence codec: total decode to [AutomationRule]s,
 * then straight through [AutomationSchedulePolicy.sanitizeRules] — which
 * clamps every field, drops unknown actions, caps the list, and strips a
 * smuggled `lastFiredAt` — so a decoded rule list is always executable
 * as-is. The id mint happens here (upstream of the sanitize, per its
 * contract): a rule without an id could never be journaled and would
 * re-fire on every poll tick. Internal so JVM tests can pin the shape and
 * the malformed handling without a Context or DataStore.
 */
internal fun parseAutomationRules(jsonString: String?): List<AutomationRule> {
    if (jsonString.isNullOrEmpty()) return emptyList()
    return try {
        val rules = automationRulesAdapter.fromJson(jsonString).orEmpty().map { rule ->
            rule.copy(
                id = rule.id?.takeIf { it.isNotBlank() } ?: java.util.UUID.randomUUID().toString(),
            )
        }
        AutomationSchedulePolicy.sanitizeRules(rules)
    } catch (e: Exception) {
        Log.e("SettingsDataStore", "Failed to parse automation rules", e)
        emptyList()
    }
}

internal fun serializeAutomationRules(rules: List<AutomationRule>): String {
    return try {
        // The save-side clamp owner, same as the overlay/masking saves:
        // whatever the writer sent, a valid value is what lands on disk.
        val sanitized = AutomationSchedulePolicy.sanitizeRules(rules).map { rule ->
            // The save-side identity owner: a rule persisted without an id
            // re-mints on every decode, orphaning its fire-journal entries and
            // re-firing the rule whenever its trigger is still due. Whatever
            // the writer sent, an id lands in the persisted JSON itself — one
            // id field per rule, not something only the decode mint supplies.
            rule.copy(id = rule.id ?: java.util.UUID.randomUUID().toString())
        }
        automationRulesAdapter.toJson(sanitized)
    } catch (e: Exception) {
        Log.e("SettingsDataStore", "Failed to serialize automation rules", e)
        "[]"
    }
}

class SettingsDataStore(
    private val context: Context,
    private val shareInScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) {

    init {
        // One-time migrations — idempotent, only write while their keys are
        // absent: the RTSP-TLS seeding (see migrateRtspTlsPrefs) and the
        // issue-#37 Basic-compat default flip (see
        // migrateRtspBasicAuthCompatDefault).
        shareInScope.launch {
            context.dataStore.edit {
                migrateRtspTlsPrefs(it)
                migrateRtspBasicAuthCompatDefault(it)
            }
        }
    }

    // Every setting is shared exactly once, derived from its descriptor.
    // Consumers (the settings screens' source, Web API handlers, SettingsApplier) read
    // these StateFlows directly instead of re-wrapping the flows with
    // hand-retyped initial values.
    private fun <T> SettingPref<T>.shared(): StateFlow<T> = context.dataStore.data.map(decode)
        .stateIn(shareInScope, SharingStarted.Eagerly, default)

    /**
     * The disk-truth read: one setting's current value, decoded straight
     * from the DataStore file through its descriptor's own [SettingPref.decode]
     * (one [readFresh] pass), suspending until DataStore's first read lands —
     * never lags the share-in. The shared StateFlows above start at the
     * descriptor default, so an immediate `.value` read from a fresh process
     * (the boot receiver) can race the disk — startup-critical reads go
     * through here.
     *
     * This is the ONE disk-read seam beside the flows: every `...FromDisk()` /
     * `...Now()` twin below is a one-line delegate to it, so a setting can
     * never grow a second, drifting read convention.
     */
    internal suspend fun <T> disk(pref: SettingPref<T>): T = readFresh(pref.decode)

    private suspend fun <T> SettingPref<T>.save(value: T) {
        context.dataStore.edit { prefs -> encode(prefs, value) }
    }

    /**
     * Atomically adds one to an int preference — read-modify-write inside ONE
     * `dataStore.edit` pass, through the descriptor's own decode/encode so the
     * conventions cannot drift. A `flow.value + 1` saver would read the
     * share-in's possibly-stale value and lose one of two overlapping
     * increments; the ask counters (setup verdict ladder) must not.
     */
    private suspend fun increment(pref: SettingPref<Int>) {
        context.dataStore.edit { prefs -> pref.encode(prefs, pref.decode(prefs) + 1) }
    }

    val settings: StateFlow<CameraSettings> = cameraSettingsPref.shared()

    /**
     * The current disk value of the camera settings, suspending until
     * DataStore's read lands (the [disk] discipline). The
     * read-your-write seam for the Automation Test's snapshot: an arm right
     * after the implicit restore's saves must not answer from the shared
     * flow's lagging `.value` (the async share-in hop) — the pre-restore
     * values would become the "pre-test" snapshot and the next restore would
     * faithfully restore the state it was supposed to have rewound.
     */
    suspend fun settingsFromDisk(): CameraSettings = disk(cameraSettingsPref)

    /**
     * Field-level camera-settings write: [transform] runs against the DISK
     * truth inside ONE `dataStore.edit {}` pass (read-modify-write in a
     * single DataStore transaction — the truest atomicity [SettingPref]'s
     * descriptor mechanism allows), and the result encodes through the same
     * [cameraSettingsPref] descriptor — the identical clamp its whole-document
     * saver applies. The shared flow is never read and never the base: this
     * is the write seam for writers that hold one field's fact instead of a
     * whole document (the torch convergence's [Boolean] fact, issue #25) —
     * a concurrent write that lands just before it survives, where the old
     * whole-snapshot persister would have overwritten it.
     */
    suspend fun updateCameraSettings(transform: (CameraSettings) -> CameraSettings) {
        context.dataStore.edit { prefs ->
            cameraSettingsPref.encode(prefs, transform(cameraSettingsPref.decode(prefs)))
        }
    }

    /**
     * One untorn pass over the DataStore file, handed to the caller for
     * descriptor decodes. The read-your-write seam for whole documents: a
     * GET or PUT reply landing right after a save answers from the file,
     * never from the shared flows' lagging collector beat — the same race
     * [settingsFromDisk] exists for, one file pass instead of per-pref
     * hops, so the decoded document can never straddle a concurrent save.
     */
    internal suspend fun <R> readFresh(block: (Preferences) -> R): R =
        context.dataStore.data.map(block).first()

    /**
     * One atomic section save: every entry encodes into the SAME
     * `dataStore.edit {}` pass, and each through its own descriptor's
     * [SettingPref.encode] — the identical clamp/normalize its per-setting
     * saver would apply, so the section path can never drift from them.
     * DataStore commits the pass whole or not at all: a crash mid-write
     * leaves the previous document, and a concurrent disk-truth reader
     * ([readFresh], the automation executor's snapshot) sees either the old
     * or the new document, never a half-applied section.
     */
    internal suspend fun saveEntries(entries: List<SettingEntry<*>>) {
        context.dataStore.edit { prefs ->
            for (entry in entries) entry.encode(prefs)
        }
    }

    val streamingPort: StateFlow<Int> = streamingPortPref.shared()

    val jpegQuality: StateFlow<Int> = jpegQualityPref.shared()

    val showPreview: StateFlow<Boolean> = showPreviewPref.shared()

    val dynamicThemingEnabled: StateFlow<Boolean> = dynamicThemingEnabledPref.shared()

    // ── Camera pro-mode settings ──

    val gridStyle: StateFlow<GridStyle> = gridStylePref.shared()

    val selfTimer: StateFlow<SelfTimerMode> = selfTimerPref.shared()

    val spiritLevelEnabled: StateFlow<Boolean> = spiritLevelEnabledPref.shared()

    val histogramEnabled: StateFlow<Boolean> = histogramEnabledPref.shared()

    val zebrasEnabled: StateFlow<Boolean> = zebrasEnabledPref.shared()

    val peakingEnabled: StateFlow<Boolean> = peakingEnabledPref.shared()

    val photoJpegQuality: StateFlow<Int> = photoJpegQualityPref.shared()

    val photoMaximizeQuality: StateFlow<Boolean> = photoMaximizeQualityPref.shared()

    val rawCaptureEnabled: StateFlow<Boolean> = rawCaptureEnabledPref.shared()

    val geotagEnabled: StateFlow<Boolean> = geotagEnabledPref.shared()

    val flashMode: StateFlow<FlashMode> = flashModePref.shared()

    val photoAspectRatio: StateFlow<PhotoAspectRatio> = photoAspectRatioPref.shared()

    val photoResolution: StateFlow<PhotoResolution> = photoResolutionPref.shared()

    val autoTimelapseEnabled: StateFlow<Boolean> = autoTimelapseEnabledPref.shared()

    val streamAudioEnabled: StateFlow<Boolean> = streamAudioEnabledPref.shared()

    val streamAudioBitrateKbps: StateFlow<Int> = streamAudioBitrateKbpsPref.shared()

    val streamAudioChannels: StateFlow<Int> = streamAudioChannelsPref.shared()

    val streamAudioEchoCancellation: StateFlow<Boolean> = streamAudioEchoCancellationPref.shared()

    val recordingAudioEnabled: StateFlow<Boolean> = recordingAudioEnabledPref.shared()

    /** The disk-read twin of [recordingAudioEnabled] — see [settingsFromDisk]. */
    suspend fun recordingAudioEnabledFromDisk(): Boolean = disk(recordingAudioEnabledPref)

    val webStreamingEnabled: StateFlow<Boolean> = webStreamingEnabledPref.shared()

    val webUiLayout: StateFlow<WebUiLayoutDto> = webUiLayoutPref.shared()

    /** The layout's disk truth, never the shared flow's default-first placeholder. */
    suspend fun webUiLayoutFromDisk(): WebUiLayoutDto = disk(webUiLayoutPref)

    val authSettings: StateFlow<StreamAuthSettings> = authSettingsPref.shared()

    val rtspEnabled: StateFlow<Boolean> = rtspEnabledPref.shared()

    val rtspPort: StateFlow<Int> = rtspPortPref.shared()

    val rtspInputFormat: StateFlow<RtspInputFormat> = rtspInputFormatPref.shared()

    val rtspResolution: StateFlow<RtspResolution> = rtspResolutionPref.shared()

    val rtspVideoCodec: StateFlow<RtspVideoCodec> = rtspVideoCodecPref.shared()

    val rtmpEnabled: StateFlow<Boolean> = rtmpEnabledPref.shared()

    val rtmpUrl: StateFlow<String> = rtmpUrlPref.shared()

    val whipEnabled: StateFlow<Boolean> = whipEnabledPref.shared()

    val whipUrl: StateFlow<String> = whipUrlPref.shared()

    val whipToken: StateFlow<String> = whipTokenPref.shared()

    val whipStunServer: StateFlow<String> = whipStunServerPref.shared()

    val srtEnabled: StateFlow<Boolean> = srtEnabledPref.shared()

    val srtUrl: StateFlow<String> = srtUrlPref.shared()

    val adaptiveBitrateEnabled: StateFlow<Boolean> = adaptiveBitrateEnabledPref.shared()

    val encodedAdaptiveBitrateEnabled: StateFlow<Boolean> = encodedAdaptiveBitrateEnabledPref.shared()

    val rtspSubStreamEnabled: StateFlow<Boolean> = rtspSubStreamEnabledPref.shared()

    val hlsDvrSegments: StateFlow<Int> = hlsDvrSegmentsPref.shared()

    val mdnsEnabled: StateFlow<Boolean> = mdnsEnabledPref.shared()

    val motionDetectionEnabled: StateFlow<Boolean> = motionDetectionEnabledPref.shared()

    /** The disk-read twin of [motionDetectionEnabled] — see [settingsFromDisk]. */
    suspend fun motionDetectionEnabledFromDisk(): Boolean = disk(motionDetectionEnabledPref)

    val motionSensitivity: StateFlow<Int> = motionSensitivityPref.shared()

    val motionZones: StateFlow<List<MotionZone>> = motionZonesPref.shared()

    val motionRecordingEnabled: StateFlow<Boolean> = motionRecordingEnabledPref.shared()

    val mlDetectionEnabled: StateFlow<Boolean> = mlDetectionEnabledPref.shared()

    val mlMinScorePercent: StateFlow<Int> = mlMinScorePercentPref.shared()

    val continuousRecording: StateFlow<Boolean> = continuousRecordingPref.shared()

    val continuousSegmentMinutes: StateFlow<Int> = continuousSegmentMinutesPref.shared()

    val onvifEnabled: StateFlow<Boolean> = onvifEnabledPref.shared()

    val ecoIdleFpsEnabled: StateFlow<Boolean> = ecoIdleFpsEnabledPref.shared()

    val motionPostRollSeconds: StateFlow<Int> = motionPostRollSecondsPref.shared()

    val motionPreRollSeconds: StateFlow<Int> = motionPreRollSecondsPref.shared()

    val motionArmScheduleEnabled: StateFlow<Boolean> = motionArmScheduleEnabledPref.shared()

    val motionArmStartMinute: StateFlow<Int> = motionArmStartMinutePref.shared()

    val motionArmEndMinute: StateFlow<Int> = motionArmEndMinutePref.shared()

    val motionArmDaysMask: StateFlow<Int> = motionArmDaysMaskPref.shared()

    val soundDetectionEnabled: StateFlow<Boolean> = soundDetectionEnabledPref.shared()

    /** The disk-read twin of [soundDetectionEnabled] — see [settingsFromDisk]. */
    suspend fun soundDetectionEnabledFromDisk(): Boolean = disk(soundDetectionEnabledPref)

    val soundThresholdPercent: StateFlow<Int> = soundThresholdPercentPref.shared()

    val soundAdaptiveNoiseFloor: StateFlow<Boolean> = soundAdaptiveNoiseFloorPref.shared()

    val alertQuietHoursEnabled: StateFlow<Boolean> = alertQuietHoursEnabledPref.shared()

    val alertQuietHoursStartMinute: StateFlow<Int> = alertQuietHoursStartMinutePref.shared()

    val alertQuietHoursEndMinute: StateFlow<Int> = alertQuietHoursEndMinutePref.shared()

    val soundRecordingEnabled: StateFlow<Boolean> = soundRecordingEnabledPref.shared()

    val motionCooldownSeconds: StateFlow<Int> = motionCooldownSecondsPref.shared()

    val soundCooldownSeconds: StateFlow<Int> = soundCooldownSecondsPref.shared()

    val mlIncludePerson: StateFlow<Boolean> = mlIncludePersonPref.shared()

    val mlIncludePets: StateFlow<Boolean> = mlIncludePetsPref.shared()

    val mlIncludeVehicles: StateFlow<Boolean> = mlIncludeVehiclesPref.shared()

    val soundClassificationEnabled: StateFlow<Boolean> = soundClassificationEnabledPref.shared()

    val soundClassificationConfidencePercent: StateFlow<Int> = soundClassificationConfidencePercentPref.shared()

    val soundClassificationAllowedClasses: StateFlow<Set<String>> = soundClassificationAllowedClassesPref.shared()

    val soundTriggerEnabled: StateFlow<Boolean> = soundTriggerEnabledPref.shared()

    val soundTriggerClasses: StateFlow<Set<String>> = soundTriggerClassesPref.shared()

    val webhookEnabled: StateFlow<Boolean> = webhookEnabledPref.shared()

    val webhookUrl: StateFlow<String> = webhookUrlPref.shared()

    val webhookHeaders: StateFlow<String> = webhookHeadersPref.shared()

    val autoSiren: StateFlow<Boolean> = autoSirenPref.shared()

    val autoTorch: StateFlow<Boolean> = autoTorchPref.shared()

    val sirenDurationSeconds: StateFlow<Int> = sirenDurationSecondsPref.shared()

    val autoDeterrenceCooldownSeconds: StateFlow<Int> = autoDeterrenceCooldownSecondsPref.shared()

    val automationEnabled: StateFlow<Boolean> = automationEnabledPref.shared()

    val automationRules: StateFlow<List<AutomationRule>> = automationRulesPref.shared()

    val backupEnabled: StateFlow<Boolean> = backupEnabledPref.shared()

    val backupWifiOnly: StateFlow<Boolean> = backupWifiOnlyPref.shared()

    val backupTarget: StateFlow<String> = backupTargetPref.shared()

    val backupWebdavUrl: StateFlow<String> = backupWebdavUrlPref.shared()

    val backupWebdavUsername: StateFlow<String> = backupWebdavUsernamePref.shared()

    val backupWebdavPassword: StateFlow<String> = backupWebdavPasswordPref.shared()

    val telegramBotToken: StateFlow<String> = telegramBotTokenPref.shared()

    val telegramChatId: StateFlow<String> = telegramChatIdPref.shared()

    val apiTokenEnabled: StateFlow<Boolean> = apiTokenEnabledPref.shared()

    val apiTokenHash: StateFlow<String> = apiTokenHashPref.shared()

    val httpsEnabled: StateFlow<Boolean> = httpsEnabledPref.shared()

    val rtspTlsEnabled: StateFlow<Boolean> = rtspTlsEnabledPref.shared()

    val rtspBasicAuthCompat: StateFlow<Boolean> = rtspBasicAuthCompatPref.shared()

    val audioDeviceId: StateFlow<String> = audioDeviceIdPref.shared()

    val resumeStreamsOnBoot: StateFlow<Boolean> = resumeStreamsOnBootPref.shared()

    val fsiCameraResume: StateFlow<Boolean> = fsiCameraResumePref.shared()

    /** Startup-critical: suspends on the disk value, immune to the flow's default-first race. */
    suspend fun resumeStreamsOnBootNow(): Boolean = disk(resumeStreamsOnBootPref)

    val onboardingCompleted: StateFlow<Boolean> = onboardingCompletedPref.shared()

    /**
     * Startup-critical: the Onboarding Gate's first-run decision suspends on
     * the disk value — the shared flow above replays `false` until DataStore's
     * first read lands, and deciding off that replay would flash the guide at
     * every upgrade for the length of the race.
     */
    suspend fun onboardingCompletedFromDisk(): Boolean = disk(onboardingCompletedPref)

    val setupCardDismissed: StateFlow<Boolean> = setupCardDismissedPref.shared()

    val cameraPermissionAsked: StateFlow<Int> = cameraPermissionAskedPref.shared()

    val microphonePermissionAsked: StateFlow<Int> = microphonePermissionAskedPref.shared()

    val notificationPermissionAsked: StateFlow<Int> = notificationPermissionAskedPref.shared()

    val localNetworkPermissionAsked: StateFlow<Int> = localNetworkPermissionAskedPref.shared()

    /**
     * The ask counters' disk-truth twins (the verdict ladder's reset guard
     * reads these): the shared flows start at zero and propagate writes on
     * their own schedule, so a resume-time decision made from `.value` can
     * miss a just-landed count — the same default-first race every `...Now()`
     * twin exists for.
     */
    suspend fun cameraPermissionAskedNow(): Int = disk(cameraPermissionAskedPref)

    suspend fun microphonePermissionAskedNow(): Int = disk(microphonePermissionAskedPref)

    suspend fun notificationPermissionAskedNow(): Int = disk(notificationPermissionAskedPref)

    suspend fun localNetworkPermissionAskedNow(): Int = disk(localNetworkPermissionAskedPref)

    /**
     * Untorn disk-truth snapshot for [com.raulshma.lenscast.onboarding.SetupStatus]
     * in one file pass: suspends until DataStore's first read lands, so neither
     * the ask counts nor [setupCardDismissed] ever expose their placeholder defaults.
     */
    internal data class SetupPersistedState(
        val cameraAsked: Int,
        val microphoneAsked: Int,
        val notificationsAsked: Int,
        val localNetworkAsked: Int,
        val cardDismissed: Boolean,
    )

    internal suspend fun setupStateFromDisk(): SetupPersistedState = readFresh { prefs ->
        SetupPersistedState(
            cameraAsked = cameraPermissionAskedPref.decode(prefs),
            microphoneAsked = microphonePermissionAskedPref.decode(prefs),
            notificationsAsked = notificationPermissionAskedPref.decode(prefs),
            localNetworkAsked = localNetworkPermissionAskedPref.decode(prefs),
            cardDismissed = setupCardDismissedPref.decode(prefs),
        )
    }

    /**
     * The web-streaming enable's disk value, for the startup-critical read:
     * the post-death relaunch re-arm must see the persisted flags, not the
     * shared flows' descriptor defaults (the same race the boot receiver
     * dodges with [resumeStreamsOnBootNow]).
     */
    suspend fun webStreamingEnabledFromDisk(): Boolean = disk(webStreamingEnabledPref)

    /** The RTSP enable's disk value — the relaunch re-arm's other persisted gate. */
    suspend fun rtspEnabledFromDisk(): Boolean = disk(rtspEnabledPref)

    /**
     * The push outputs' disk values — enable and target for each of RTMP,
     * WHIP and SRT — for the resume re-arm's push landing
     * ([com.raulshma.lenscast.settings.SettingsApplier.applyPushSettingsNow]).
     * A push output cannot start ahead of either, and in a fresh process the
     * applier's collectors may not have landed them yet.
     */
    suspend fun rtmpEnabledFromDisk(): Boolean = disk(rtmpEnabledPref)
    suspend fun rtmpUrlFromDisk(): String = disk(rtmpUrlPref)
    suspend fun whipEnabledFromDisk(): Boolean = disk(whipEnabledPref)
    suspend fun whipUrlFromDisk(): String = disk(whipUrlPref)
    suspend fun whipTokenFromDisk(): String = disk(whipTokenPref)
    suspend fun whipStunServerFromDisk(): String = disk(whipStunServerPref)
    suspend fun srtEnabledFromDisk(): Boolean = disk(srtEnabledPref)
    suspend fun srtUrlFromDisk(): String = disk(srtUrlPref)

    val keepAwakeEnabled: StateFlow<Boolean> = keepAwakeEnabledPref.shared()

    /** Startup-critical: suspends on the disk value, immune to the flow's default-first race. */
    suspend fun keepAwakeEnabledFromDisk(): Boolean = disk(keepAwakeEnabledPref)

    val detectionNotificationsEnabled: StateFlow<Boolean> = detectionNotificationsEnabledPref.shared()

    val tamperDetectionEnabled: StateFlow<Boolean> = tamperDetectionEnabledPref.shared()

    val mqttEnabled: StateFlow<Boolean> = mqttEnabledPref.shared()

    val mqttBrokerHost: StateFlow<String> = mqttBrokerHostPref.shared()

    val mqttBrokerPort: StateFlow<Int> = mqttBrokerPortPref.shared()

    val mqttUsername: StateFlow<String> = mqttUsernamePref.shared()

    val mqttPassword: StateFlow<String> = mqttPasswordPref.shared()

    val mqttTls: StateFlow<Boolean> = mqttTlsPref.shared()

    val mqttDiscoveryPrefix: StateFlow<String> = mqttDiscoveryPrefixPref.shared()

    val mqttTelemetryEnabled: StateFlow<Boolean> = mqttTelemetryEnabledPref.shared()

    val pushEnabled: StateFlow<Boolean> = pushEnabledPref.shared()

    val unifiedPushEnabled: StateFlow<Boolean> = unifiedPushEnabledPref.shared()

    val pushVapidSubject: StateFlow<String> = pushVapidSubjectPref.shared()

    val captureRetentionDays: StateFlow<Int> = captureRetentionDaysPref.shared()

    val eventRetentionDays: StateFlow<Int> = eventRetentionDaysPref.shared()

    val statsRetentionDays: StateFlow<Int> = statsRetentionDaysPref.shared()

    val storageQuotaMb: StateFlow<Int> = storageQuotaMbPref.shared()

    val mediaEncryptionEnabled: StateFlow<Boolean> = mediaEncryptionEnabledPref.shared()


    val watchdogEnabled: StateFlow<Boolean> = watchdogEnabledPref.shared()

    val mjpegStaleReapEnabled: StateFlow<Boolean> = mjpegStaleReapEnabledPref.shared()

    val watchdogMaxRetries: StateFlow<Int> = watchdogMaxRetriesPref.shared()

    val watchdogCheckIntervalSeconds: StateFlow<Int> = watchdogCheckIntervalSecondsPref.shared()

    val overlaySettings: StateFlow<OverlaySettings> = overlaySettingsPref.shared()

    val updateAutoCheckEnabled: StateFlow<Boolean> = updateAutoCheckEnabledPref.shared()

    val updateIncludeBeta: StateFlow<Boolean> = updateIncludeBetaPref.shared()

    val updateLastCheckTime: StateFlow<Long> = updateLastCheckTimePref.shared()

    val updateDismissedVersion: StateFlow<String> = updateDismissedVersionPref.shared()

    suspend fun saveSettings(settings: CameraSettings) = cameraSettingsPref.save(settings)

    suspend fun saveStreamingPort(port: Int) = streamingPortPref.save(port)

    suspend fun saveJpegQuality(quality: Int) = jpegQualityPref.save(quality)

    suspend fun saveShowPreview(show: Boolean) = showPreviewPref.save(show)

    suspend fun saveDynamicThemingEnabled(enabled: Boolean) = dynamicThemingEnabledPref.save(enabled)

    suspend fun saveGridStyle(style: GridStyle) = gridStylePref.save(style)

    suspend fun saveSelfTimer(mode: SelfTimerMode) = selfTimerPref.save(mode)

    /** The disk-read twin of [selfTimer] — see [settingsFromDisk]. */
    suspend fun selfTimerFromDisk(): SelfTimerMode = disk(selfTimerPref)

    suspend fun saveSpiritLevelEnabled(enabled: Boolean) = spiritLevelEnabledPref.save(enabled)

    suspend fun saveHistogramEnabled(enabled: Boolean) = histogramEnabledPref.save(enabled)

    suspend fun saveZebrasEnabled(enabled: Boolean) = zebrasEnabledPref.save(enabled)

    suspend fun savePeakingEnabled(enabled: Boolean) = peakingEnabledPref.save(enabled)

    suspend fun savePhotoJpegQuality(quality: Int) = photoJpegQualityPref.save(quality)

    suspend fun savePhotoMaximizeQuality(enabled: Boolean) = photoMaximizeQualityPref.save(enabled)

    suspend fun saveRawCaptureEnabled(enabled: Boolean) = rawCaptureEnabledPref.save(enabled)

    suspend fun saveGeotagEnabled(enabled: Boolean) = geotagEnabledPref.save(enabled)

    suspend fun saveFlashMode(mode: FlashMode) = flashModePref.save(mode)

    suspend fun savePhotoAspectRatio(aspect: PhotoAspectRatio) = photoAspectRatioPref.save(aspect)

    suspend fun savePhotoResolution(resolution: PhotoResolution) = photoResolutionPref.save(resolution)

    suspend fun saveAutoTimelapseEnabled(enabled: Boolean) = autoTimelapseEnabledPref.save(enabled)

    suspend fun saveStreamAudioEnabled(enabled: Boolean) = streamAudioEnabledPref.save(enabled)

    suspend fun saveStreamAudioBitrateKbps(bitrateKbps: Int) = streamAudioBitrateKbpsPref.save(bitrateKbps)

    suspend fun saveStreamAudioChannels(channels: Int) = streamAudioChannelsPref.save(channels)

    suspend fun saveStreamAudioEchoCancellation(enabled: Boolean) =
        streamAudioEchoCancellationPref.save(enabled)

    suspend fun saveRecordingAudioEnabled(enabled: Boolean) = recordingAudioEnabledPref.save(enabled)

    suspend fun saveWebStreamingEnabled(enabled: Boolean) = webStreamingEnabledPref.save(enabled)

    suspend fun saveWebUiLayout(layout: WebUiLayoutDto) = webUiLayoutPref.save(layout)

    /**
     * The atomic auth-record write: the transform runs on the value decoded
     * from the SAME `dataStore.edit` pass that encodes its result — under
     * DataStore's own write lock — so both auth writers (the settings drain
     * and the web credential rotation) fold onto the record as it exists
     * inside their transaction, and neither can clobber the other's
     * read-modify-write. There is deliberately no whole-record saver beside
     * it: a bare record save would re-open the lost-update race this closes.
     */
    suspend fun editAuthSettings(transform: (StreamAuthSettings) -> StreamAuthSettings) {
        context.dataStore.edit { prefs ->
            authSettingsPref.encode(prefs, transform(authSettingsPref.decode(prefs)))
        }
    }

    suspend fun saveRtspEnabled(enabled: Boolean) = rtspEnabledPref.save(enabled)

    suspend fun saveRtspPort(port: Int) = rtspPortPref.save(port)

    suspend fun saveRtspInputFormat(format: RtspInputFormat) = rtspInputFormatPref.save(format)

    suspend fun saveRtmpEnabled(enabled: Boolean) = rtmpEnabledPref.save(enabled)

    suspend fun saveRtmpUrl(url: String) = rtmpUrlPref.save(url)

    suspend fun saveWhipEnabled(enabled: Boolean) = whipEnabledPref.save(enabled)

    suspend fun saveWhipUrl(url: String) = whipUrlPref.save(url)

    suspend fun saveWhipToken(token: String) = whipTokenPref.save(token)

    suspend fun saveWhipStunServer(server: String) = whipStunServerPref.save(server)

    suspend fun saveSrtEnabled(enabled: Boolean) = srtEnabledPref.save(enabled)

    suspend fun saveSrtUrl(url: String) = srtUrlPref.save(url)

    suspend fun saveAdaptiveBitrateEnabled(enabled: Boolean) = adaptiveBitrateEnabledPref.save(enabled)

    suspend fun saveEncodedAdaptiveBitrateEnabled(enabled: Boolean) =
        encodedAdaptiveBitrateEnabledPref.save(enabled)

    suspend fun saveRtspSubStreamEnabled(enabled: Boolean) = rtspSubStreamEnabledPref.save(enabled)

    suspend fun saveHlsDvrSegments(segments: Int) = hlsDvrSegmentsPref.save(segments)

    suspend fun saveWatchdogEnabled(enabled: Boolean) = watchdogEnabledPref.save(enabled)

    suspend fun saveMjpegStaleReapEnabled(enabled: Boolean) = mjpegStaleReapEnabledPref.save(enabled)

    suspend fun saveWatchdogMaxRetries(maxRetries: Int) = watchdogMaxRetriesPref.save(maxRetries)

    suspend fun saveWatchdogCheckIntervalSeconds(seconds: Int) =
        watchdogCheckIntervalSecondsPref.save(seconds)

    suspend fun saveMdnsEnabled(enabled: Boolean) = mdnsEnabledPref.save(enabled)

    suspend fun saveMotionDetectionEnabled(enabled: Boolean) = motionDetectionEnabledPref.save(enabled)

    suspend fun saveMotionSensitivity(percent: Int) = motionSensitivityPref.save(percent)

    suspend fun saveMotionRecordingEnabled(enabled: Boolean) = motionRecordingEnabledPref.save(enabled)

    suspend fun saveMlDetectionEnabled(enabled: Boolean) = mlDetectionEnabledPref.save(enabled)

    suspend fun saveMlMinScorePercent(percent: Int) = mlMinScorePercentPref.save(percent)

    suspend fun saveContinuousRecording(enabled: Boolean) = continuousRecordingPref.save(enabled)

    suspend fun saveContinuousSegmentMinutes(minutes: Int) = continuousSegmentMinutesPref.save(minutes)

    suspend fun saveEcoIdleFpsEnabled(enabled: Boolean) = ecoIdleFpsEnabledPref.save(enabled)

    suspend fun saveMotionPostRollSeconds(seconds: Int) = motionPostRollSecondsPref.save(seconds)

    suspend fun saveMotionPreRollSeconds(seconds: Int) = motionPreRollSecondsPref.save(seconds)

    suspend fun saveMotionArmScheduleEnabled(enabled: Boolean) = motionArmScheduleEnabledPref.save(enabled)

    suspend fun saveMotionArmStartMinute(minute: Int) = motionArmStartMinutePref.save(minute)

    suspend fun saveMotionArmEndMinute(minute: Int) = motionArmEndMinutePref.save(minute)

    suspend fun saveMotionArmDaysMask(mask: Int) = motionArmDaysMaskPref.save(mask)

    suspend fun saveSoundDetectionEnabled(enabled: Boolean) = soundDetectionEnabledPref.save(enabled)

    suspend fun saveSoundThresholdPercent(percent: Int) = soundThresholdPercentPref.save(percent)

    suspend fun saveSoundAdaptiveNoiseFloor(enabled: Boolean) = soundAdaptiveNoiseFloorPref.save(enabled)

    suspend fun saveAlertQuietHoursEnabled(enabled: Boolean) = alertQuietHoursEnabledPref.save(enabled)

    suspend fun saveAlertQuietHoursStartMinute(minute: Int) = alertQuietHoursStartMinutePref.save(minute)

    suspend fun saveAlertQuietHoursEndMinute(minute: Int) = alertQuietHoursEndMinutePref.save(minute)

    suspend fun saveSoundRecordingEnabled(enabled: Boolean) = soundRecordingEnabledPref.save(enabled)

    suspend fun saveMotionCooldownSeconds(seconds: Int) = motionCooldownSecondsPref.save(seconds)

    suspend fun saveSoundCooldownSeconds(seconds: Int) = soundCooldownSecondsPref.save(seconds)

    suspend fun saveMlIncludePerson(enabled: Boolean) = mlIncludePersonPref.save(enabled)

    suspend fun saveMlIncludePets(enabled: Boolean) = mlIncludePetsPref.save(enabled)

    suspend fun saveMlIncludeVehicles(enabled: Boolean) = mlIncludeVehiclesPref.save(enabled)

    suspend fun saveSoundClassificationEnabled(enabled: Boolean) =
        soundClassificationEnabledPref.save(enabled)

    suspend fun saveSoundClassificationConfidencePercent(percent: Int) =
        soundClassificationConfidencePercentPref.save(percent)

    suspend fun saveSoundClassificationAllowedClasses(classes: Set<String>) =
        soundClassificationAllowedClassesPref.save(classes)

    suspend fun saveSoundTriggerEnabled(enabled: Boolean) = soundTriggerEnabledPref.save(enabled)

    suspend fun saveSoundTriggerClasses(classes: Set<String>) = soundTriggerClassesPref.save(classes)

    suspend fun saveWebhookHeaders(headersJson: String) = webhookHeadersPref.save(headersJson)

    suspend fun saveAutomationEnabled(enabled: Boolean) = automationEnabledPref.save(enabled)

    suspend fun saveKeepAwakeEnabled(enabled: Boolean) = keepAwakeEnabledPref.save(enabled)

    suspend fun saveAutomationRules(rules: List<AutomationRule>) = automationRulesPref.save(rules)

    /**
     * The automation master toggle and rule list, read fresh from disk. The
     * shared StateFlows above re-decode on a collector's beat after a save
     * completes, so a write path that answers with the persisted truth (PUT
     * /api/automation) reads through here instead of racing its own write —
     * the same disk-over-flow convention as the startup-critical [disk]
     * reads.
     */
    suspend fun automationEnabledFromDisk(): Boolean = disk(automationEnabledPref)

    suspend fun automationRulesFromDisk(): List<AutomationRule> = disk(automationRulesPref)

    suspend fun saveBackupEnabled(enabled: Boolean) = backupEnabledPref.save(enabled)

    suspend fun saveBackupWifiOnly(wifiOnly: Boolean) = backupWifiOnlyPref.save(wifiOnly)

    suspend fun saveBackupWebdavUrl(url: String) = backupWebdavUrlPref.save(url)

    suspend fun saveBackupWebdavUsername(username: String) = backupWebdavUsernamePref.save(username)

    suspend fun saveBackupWebdavPassword(password: String) = backupWebdavPasswordPref.save(password)

    suspend fun saveTelegramBotToken(token: String) = telegramBotTokenPref.save(token)

    suspend fun saveApiTokenEnabled(enabled: Boolean) = apiTokenEnabledPref.save(enabled)

    suspend fun saveApiTokenHash(hash: String) = apiTokenHashPref.save(hash)

    suspend fun saveHttpsEnabled(enabled: Boolean) = httpsEnabledPref.save(enabled)

    suspend fun saveRtspTlsEnabled(enabled: Boolean) = rtspTlsEnabledPref.save(enabled)

    suspend fun saveRtspBasicAuthCompat(enabled: Boolean) = rtspBasicAuthCompatPref.save(enabled)

    suspend fun saveAudioDeviceId(id: String) = audioDeviceIdPref.save(id)

    suspend fun saveResumeStreamsOnBoot(enabled: Boolean) = resumeStreamsOnBootPref.save(enabled)

    suspend fun saveFsiCameraResume(enabled: Boolean) = fsiCameraResumePref.save(enabled)

    suspend fun saveDetectionNotificationsEnabled(enabled: Boolean) =
        detectionNotificationsEnabledPref.save(enabled)

    suspend fun saveTamperDetectionEnabled(enabled: Boolean) = tamperDetectionEnabledPref.save(enabled)

    suspend fun saveMqttPassword(password: String) = mqttPasswordPref.save(password)

    suspend fun savePushEnabled(enabled: Boolean) = pushEnabledPref.save(enabled)

    suspend fun saveUnifiedPushEnabled(enabled: Boolean) = unifiedPushEnabledPref.save(enabled)

    suspend fun savePushVapidSubject(subject: String) = pushVapidSubjectPref.save(subject)

    suspend fun saveStorageQuotaMb(quotaMb: Int) = storageQuotaMbPref.save(quotaMb)

    suspend fun saveMediaEncryptionEnabled(enabled: Boolean) = mediaEncryptionEnabledPref.save(enabled)

    suspend fun saveOverlaySettings(settings: OverlaySettings) = overlaySettingsPref.save(settings)

    suspend fun overlaySettingsFromDisk(): OverlaySettings = disk(overlaySettingsPref)

    suspend fun saveUpdateAutoCheckEnabled(enabled: Boolean) = updateAutoCheckEnabledPref.save(enabled)

    suspend fun saveUpdateIncludeBeta(enabled: Boolean) = updateIncludeBetaPref.save(enabled)

    suspend fun saveUpdateLastCheckTime(timeMs: Long) = updateLastCheckTimePref.save(timeMs)

    suspend fun saveUpdateDismissedVersion(version: String) = updateDismissedVersionPref.save(version)

    suspend fun saveOnboardingCompleted(completed: Boolean) = onboardingCompletedPref.save(completed)

    suspend fun saveSetupCardDismissed(dismissed: Boolean) = setupCardDismissedPref.save(dismissed)

    suspend fun saveCameraPermissionAsked(asks: Int) = cameraPermissionAskedPref.save(asks)

    suspend fun saveMicrophonePermissionAsked(asks: Int) = microphonePermissionAskedPref.save(asks)

    suspend fun saveNotificationPermissionAsked(asks: Int) = notificationPermissionAskedPref.save(asks)

    suspend fun saveLocalNetworkPermissionAsked(asks: Int) = localNetworkPermissionAskedPref.save(asks)

    /**
     * The ask counters' write-increasing half: +1 under the atomic
     * [increment], so two asks racing one scope still count twice. The only
     * other move a counter ever makes is back to zero ([save…PermissionAsked]
     * callers — the reset-on-grant in SetupStatus).
     */
    suspend fun incrementCameraPermissionAsked() = increment(cameraPermissionAskedPref)

    suspend fun incrementMicrophonePermissionAsked() = increment(microphonePermissionAskedPref)

    suspend fun incrementNotificationPermissionAsked() = increment(notificationPermissionAskedPref)

    suspend fun incrementLocalNetworkPermissionAsked() = increment(localNetworkPermissionAskedPref)
}
