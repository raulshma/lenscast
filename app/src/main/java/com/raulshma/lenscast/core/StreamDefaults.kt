package com.raulshma.lenscast.core

/**
 * Single home for stream configuration defaults and validation bounds.
 * SettingsDataStore, StreamingManager, the encoders, the watchdog and the
 * Web API DTOs all reference these — never re-copy a default literal or a
 * (min,max) bound, so changing one lands everywhere at once.
 */
object StreamDefaults {
    const val WEB_PORT = 8080
    const val RTSP_PORT = 8554
    const val JPEG_QUALITY = 70
    const val STREAM_FPS = 24
    const val AUDIO_BITRATE_KBPS = 128
    const val AUDIO_CHANNELS = 1
    const val WATCHDOG_MAX_RETRIES = 5
    const val WATCHDOG_CHECK_INTERVAL_SECONDS = 5

    // Boolean and string setting defaults. Each is the ONE value that both
    // the wire DTO default (StreamingSettingsDto — what the OpenAPI document
    // publishes and what a GET answers) and the store descriptor
    // (data/SettingsDataStore — what a fresh install decodes) name, so a
    // default is declared once and never re-typed on either side. The wire
    // invariant is a documented default MUST equal the store default: PUT
    // writes only the keys it carries, so a DTO default is never a write
    // fallback — a mismatch here would only mislead every client's UI.
    const val RTSP_BASIC_AUTH_COMPAT_DEFAULT = true
    // The neutral encoder-input value (RtspInputFormat.AUTO's wire name);
    // declared as the literal because core must not depend on the rtsp
    // package — StoreDefaultsTest pins the enum to it.
    const val RTSP_INPUT_FORMAT_AUTO = "AUTO"
    const val WATCHDOG_ENABLED_DEFAULT = true
    const val MJPEG_STALE_REAP_ENABLED_DEFAULT = true

    // Bind-address settings (issue #44): the persisted grammar is "all"
    // (every interface — the dual-stack wildcard the concrete host lives
    // in ServerBindPolicy), "loopback", or a custom IP literal. These are
    // the preset spellings both listeners' descriptors and wire DTO
    // defaults name, so a default is declared once here.
    const val BIND_ALL = "all"
    const val BIND_LOOPBACK = "loopback"
    const val WEB_BIND_DEFAULT = BIND_ALL
    const val RTSP_BIND_DEFAULT = BIND_ALL

    // Validation bounds. The store coerces persisted values into these;
    // StreamingManager, NetworkQualityMonitor and the Web API DTO mapping
    // coerce runtime values with the same pairs.
    const val WEB_PORT_MIN = 1024
    const val WEB_PORT_MAX = 65535
    const val RTSP_PORT_MIN = 1024
    const val RTSP_PORT_MAX = 65535
    const val JPEG_QUALITY_MIN = 10
    const val JPEG_QUALITY_MAX = 100
    const val ADAPTIVE_JPEG_QUALITY_MIN = 15
    const val ADAPTIVE_JPEG_QUALITY_MAX = 95
    const val ADAPTIVE_FPS_MIN = 3
    const val ADAPTIVE_FPS_MAX = 60
    // Eco idle-fps mode: the frame-rate floor while on battery with no stream
    // consumers (clamped against ADAPTIVE_FPS_MIN and the user's own rate).
    const val ECO_IDLE_FPS = 5
    const val AUDIO_BITRATE_MIN_KBPS = 32
    const val AUDIO_BITRATE_MAX_KBPS = 320
    const val AUDIO_CHANNELS_MIN = 1
    const val AUDIO_CHANNELS_MAX = 2
    const val AUDIO_SAMPLE_RATE_HZ = 48_000
    const val WATCHDOG_MAX_RETRIES_MIN = 1
    const val WATCHDOG_MAX_RETRIES_MAX = 20
    const val WATCHDOG_CHECK_INTERVAL_MIN_SECONDS = 3
    const val WATCHDOG_CHECK_INTERVAL_MAX_SECONDS = 30

    // RTSP output bounds. VIDEO_BITRATE_* is the H.264 encoder ceiling;
    // RTSP_FPS_* is the encoder ceiling — the persisted frame
    // rate setting may range wider (CameraSettings.FRAME_RATE_MAX), the RTSP
    // output clamps to this.
    const val VIDEO_BITRATE_MIN = 500_000
    const val VIDEO_BITRATE_MAX = 8_000_000
    const val BITRATE_AUTO_KBPS = 0
    const val SMOOTHING_MIN_PERCENT = 0
    const val SMOOTHING_MAX_PERCENT = 100
    const val VIDEO_BITRATE_MIN_KBPS = VIDEO_BITRATE_MIN / 1000
    const val VIDEO_BITRATE_MAX_KBPS = VIDEO_BITRATE_MAX / 1000
    const val RECORDING_BITRATE_MAX_KBPS = 50_000

    /** Zero lets the resolution tier or CameraX choose the target. */
    fun bitrateKbps(value: Int, max: Int): Int =
        if (value <= BITRATE_AUTO_KBPS) BITRATE_AUTO_KBPS else value.coerceIn(VIDEO_BITRATE_MIN_KBPS, max)

    const val RTSP_FPS_MIN = 1
    const val RTSP_FPS_MAX = 60
    const val RTSP_VIDEO_WIDTH = 1280
    const val RTSP_VIDEO_HEIGHT = 720
    const val RTSP_VIDEO_BITRATE = 2_000_000

    // The RTSP sub-stream: a fixed-size low-res H.264 second encode for
    // NVR detect roles. Fixed dimensions by design — the detect pipeline wants
    // a stable, small frame — and the bitrate cap sits at VIDEO_BITRATE_MIN.
    // The /sub URL path itself is RtspUriPolicy.SUB_STREAM_PATH — one source,
    // not a re-copied default literal.
    const val RTSP_SUB_VIDEO_WIDTH = 640
    const val RTSP_SUB_VIDEO_HEIGHT = 480
    const val RTSP_SUB_VIDEO_BITRATE = 500_000

    // HTTP fan-out guard: one hotspot phone can't serve unlimited browsers.
    const val MAX_HTTP_CLIENTS = 8

    // Web inspector layout: the persisted column, section placements and
    // custom-preset bounds. The server sanitizer and the web editor both
    // enforce these caps so a restored or hostile document stays bounded.
    const val WEB_UI_LAYOUT_SCHEMA_VERSION = 1
    const val COLUMN_WIDTH_MIN_PX = 260
    const val COLUMN_WIDTH_DEFAULT_PX = 320
    const val COLUMN_WIDTH_MAX_PX = 560
    const val MAX_SECTIONS = 48
    const val MAX_CUSTOM_PRESETS = 12
    const val MAX_CUSTOM_ITEMS_PER_SECTION = 24
    const val MAX_TITLE_LENGTH = 48
    const val MAX_PRESET_NAME_LENGTH = 40

    // Stream stats display: the sliding window (SlidingRateWindow) over
    // (timestamp, bytes, frames) samples every measured display rate reads
    // from — the MJPEG per-client windows, the encoded-output window and the
    // WHEP lane's per-viewer windows. The divisor of the measured
    // bitrate/fps, so a steady stream reads its true rate and a partial
    // window reads LOW (never the bytes-over-drain-ms spike issue #25
    // describes).
    const val STATS_WINDOW_MS = 5_000L

    // The WHEP lane (streaming/whep/WhepStreamStats.kt) learns its counters
    // only once per stats poll, so it spreads each poll's delta over fixed
    // cells of this length on one time lattice — every cell carries the
    // poll's average rate, so a steady stream reads the same whichever cells
    // the window holds. MUST divide STATS_WINDOW_MS exactly: the window then
    // always spans a whole number of cells (WhepStreamStats refuses a pair
    // that does not).
    const val STATS_SUB_SAMPLE_MS = 250L

    // The WHEP lane's packet-loss window: each accounted interval between two
    // polls adds one (sent, lost) sample to it, and the session's loss is the
    // window's totals divided. Five of the owner's 2 s polls — enough
    // intervals to average a count that moves in whole packets.
    const val WHEP_LOSS_WINDOW_MS = 10_000L

    // Storage manager bounds.
    const val STORAGE_QUOTA_MB_MIN = 100
    const val STORAGE_QUOTA_MB_MAX = 262_144
    const val STORAGE_QUOTA_MB_DEFAULT = 2048
    const val STORAGE_LOW_SPACE_MIN_MB = 200

    // Time-based retention bounds, in days. 0 (the persisted default) means
    // keep forever — the one sentinel [com.raulshma.lenscast.data.RetentionPolicy]
    // folds into a null cutoff.
    const val RETENTION_DAYS_MIN = 0
    const val RETENTION_DAYS_MAX = 365
    const val RETENTION_DAYS_DISABLED = 0

    // Motion & sound detection bounds. Sensitivity and sound threshold are
    // persisted as percents (1..100); the Settings Applier converts to
    // MotionDetector's 0..1 scale.
    const val MOTION_SENSITIVITY_MIN = 1
    const val MOTION_SENSITIVITY_MAX = 100
    const val MOTION_SENSITIVITY_PERCENT_DEFAULT = 50
    const val MOTION_POST_ROLL_MIN_SECONDS = 0
    const val MOTION_POST_ROLL_MAX_SECONDS = 120
    const val MOTION_POST_ROLL_SECONDS_DEFAULT = 10
    const val MOTION_PRE_ROLL_MIN_SECONDS = 0
    const val MOTION_PRE_ROLL_MAX_SECONDS = 15
    const val MOTION_PRE_ROLL_SECONDS_DEFAULT = 0
    const val MINUTES_PER_DAY = 1_440
    const val MOTION_ARM_START_MINUTE_DEFAULT = 0
    const val MOTION_ARM_END_MINUTE_DEFAULT = 1_439

    // Day-of-week arm schedule: one bit per ISO day index (bit 0 = Monday …
    // bit 6 = Sunday), so 0b1111111 (127) arms every day — the persisted
    // default, and the mask that keeps the schedule purely time-of-day.
    const val MOTION_ARM_DAYS_MONDAY = 0
    const val MOTION_ARM_DAYS_SUNDAY = 6
    const val MOTION_ARM_DAYS_MASK_MIN = 1
    const val MOTION_ARM_DAYS_MASK_MAX = 127
    const val MOTION_ARM_DAYS_MASK_DEFAULT = 127
    const val SOUND_THRESHOLD_MIN = 1
    const val SOUND_THRESHOLD_MAX = 100
    const val SOUND_THRESHOLD_PERCENT_DEFAULT = 30

    // Ambient illuminance shared by the light sensor, overlay and automation.
    const val LIGHT_SENSOR_MIN_LUX = 0
    const val LIGHT_SENSOR_MAX_LUX = 100_000
    const val LIGHT_SENSOR_TRIGGER_DEFAULT_LUX = 100

    // Adaptive sound noise floor: the trigger threshold rides above a slow
    // exponential moving average of the measured RMS, so a constant ambient
    // (HVAC, traffic) stops masking or tripping the detector.
    const val SOUND_ADAPTIVE_FLOOR_HEADROOM_PERCENT = 10.0

    // Detection-alert quiet hours: local heads-up notifications are held
    // inside this minute-of-day window (webhook/MQTT keep firing). Defaults
    // 22:00 → 07:00; the wrap semantics mirror the arm schedule.
    const val QUIET_HOURS_START_MINUTE_DEFAULT = 22 * 60
    const val QUIET_HOURS_END_MINUTE_DEFAULT = 7 * 60


    // Detection event cooldowns: the minimum seconds between two events of
    // one kind. The motion/sound policies' DEFAULT_COOLDOWN_MS derives from
    // these, so the persisted default and the runtime fallback are one value.
    const val MOTION_COOLDOWN_MIN_SECONDS = 1
    const val MOTION_COOLDOWN_MAX_SECONDS = 300
    const val MOTION_COOLDOWN_SECONDS_DEFAULT = 10
    const val SOUND_COOLDOWN_MIN_SECONDS = 1
    const val SOUND_COOLDOWN_MAX_SECONDS = 300
    const val SOUND_COOLDOWN_SECONDS_DEFAULT = 10

    // ML object detection (LiteRT EfficientDet-Lite0). Minimum confidence a
    // detected object must reach before it counts toward an alert, persisted
    // as a percent.
    const val ML_SCORE_MIN_PERCENT = 10
    const val ML_SCORE_MAX_PERCENT = 95
    const val ML_SCORE_PERCENT_DEFAULT = 60

    // Sound classification (YAMNet): minimum confidence a window's top label
    // must reach before it annotates a sound event, persisted as a percent —
    // the same span the ML score keeps.
    const val SOUND_CLASSIFICATION_MIN_PERCENT = 10
    const val SOUND_CLASSIFICATION_MAX_PERCENT = 95
    const val SOUND_CLASSIFICATION_PERCENT_DEFAULT = 60

    // Continuous (NVR-style) loop recording: chain bounded segments back to
    // back while the camera is free; old segments age out through the
    // capture-retention policy.
    const val CONTINUOUS_SEGMENT_MIN_MINUTES = 5
    const val CONTINUOUS_SEGMENT_MAX_MINUTES = 60
    const val CONTINUOUS_SEGMENT_MINUTES_DEFAULT = 15

    // Webhook notification bounds — a URL the notifier will actually POST to.
    const val WEBHOOK_TIMEOUT_MS = 10_000

    // Detection-event snapshot downscale: the MJPEG frame is re-encoded at a
    // thumbnail size before it rides the event store and the webhook payload.
    const val SNAPSHOT_TARGET_WIDTH_PX = 640
    const val SNAPSHOT_JPEG_QUALITY = 60

    // Gallery photo thumbnail: /api/media/{id}/thumbnail re-encodes the photo
    // with its longest side at or under this many pixels.
    const val PHOTO_THUMBNAIL_MAX_PX = 512
    const val PHOTO_THUMBNAIL_JPEG_QUALITY = 75

    // Deterrence automation bounds — auto-siren duration and the per-event
    // cooldown that keeps a detection cluster from re-triggering constantly.
    const val SIREN_DURATION_MIN_SECONDS = 5
    const val SIREN_DURATION_MAX_SECONDS = 60
    const val SIREN_DURATION_SECONDS_DEFAULT = 10
    const val AUTO_DETERRENCE_COOLDOWN_MIN_SECONDS = 30
    const val AUTO_DETERRENCE_COOLDOWN_MAX_SECONDS = 600
    const val AUTO_DETERRENCE_COOLDOWN_SECONDS_DEFAULT = 60

    // MQTT alert publishing — broker transport and the Home Assistant
    // discovery prefix the entity configs publish under.
    const val MQTT_PORT_DEFAULT = 1883
    const val MQTT_PORT_MIN = 1
    const val MQTT_PORT_MAX = 65535
    const val MQTT_KEEPALIVE_SECONDS = 60
    const val MQTT_CONNECT_TIMEOUT_MS = 10_000
    const val MQTT_PUBLISH_ACK_TIMEOUT_MS = 5_000
    const val MQTT_DISCOVERY_PREFIX_DEFAULT = "homeassistant"

    // Web Push alerts (core/push/): the RFC 8292 `sub` contact carried in
    // every VAPID JWT — a mailto: or https: URI the push services can use to
    // reach the operator. The persisted setting normalizes back to this
    // default when blank or malformed.
    const val PUSH_VAPID_SUBJECT_DEFAULT = "mailto:lenscast@localhost"

    // DVR window: how many segments the ring may retain when the DVR setting
    // is raised above the sliding 5-segment live window (0 keeps LIVE mode).
    const val HLS_DVR_SEGMENTS_MAX = 120
    const val HLS_DVR_SEGMENTS_DEFAULT = 0

    // HTTP stale-client reap (streaming/MjpegStreamPump + TsStreamPump):
    // an open viewer stream whose source has produced nothing new for this
    // long is terminated server-side. Without it, a dead camera parks every
    // viewer thread in the pump's wait loop forever — disconnects go
    // unnoticed (no write is ever attempted) and the slots stay eaten. The
    // persisted mjpegStaleReapEnabled setting (default on) disables the
    // reap on both pumps.
    const val HTTP_STALE_CLIENT_TIMEOUT_MS = 10_000L

    // WHIP push (streaming/whip/): the STUN default is blank (no iceServers,
    // host candidates only, LAN-only reachability) so a fresh install never
    // contacts Google's STUN resolver — neither for WHIP push nor for the
    // WHEP viewer endpoint, which shares this setting as its ICE config.
    // Users pushing to a remote ingest behind NAT opt in by setting a server.
    // The dedicated audio capture's rate: libwebrtc encodes it as 16 kHz mono
    // Opus at its default ~32 kbps mono bitrate.
    const val WHIP_STUN_SERVER = ""
    const val WHIP_AUDIO_SAMPLE_RATE_HZ = 16_000

    // WHEP viewer endpoint (streaming/whep/): the concurrent-viewer cap —
    // each viewer owns a libwebrtc hardware H.264 encoder, so the RTSP
    // server's max-4 convention (not MJPEG's 8) is the ceiling.
    const val WHEP_MAX_VIEWERS = 4

    // SRT push (streaming/srt/): the default UDP port (the IANA-registered
    // SRT value), the handshake/socket timeouts, and the wire pacing — one
    // SRT data packet carries 7 MPEG-TS packets (1316 bytes, the SRT/TS
    // convention that keeps a TS packet from straddling UDP datagrams).
    const val SRT_PORT_DEFAULT = 9710
    const val SRT_CONNECT_TIMEOUT_MS = 10_000
    const val SRT_IDLE_TIMEOUT_MS = 15_000
    const val SRT_KEEPALIVE_INTERVAL_MS = 5_000
    const val SRT_TS_PACKETS_PER_DATAGRAM = 7
    const val SRT_TS_PAYLOAD_BYTES = SRT_TS_PACKETS_PER_DATAGRAM * 188

    // Time-of-day automation (automation/schedule/). POLL_SECONDS is the
    // background check cadence — each tick evaluates which rules are due.
    // ONESHOT_GRACE_MS is how far past the scheduled minute a one-shot action
    // (a photo capture) may still fire: it exists so a device that was asleep
    // or process-dead at the exact minute still catches up, while a stale
    // occurrence from hours ago does not replay. The two caps bound the
    // persisted rule list and each rule's action list, so a corrupted or
    // hostile payload can never inflate the decode or the per-tick work.
    // Rule minute bounds reuse MINUTES_PER_DAY, day-mask bounds reuse
    // MOTION_ARM_DAYS_MASK_* — the same ISO day-bit convention.
    const val AUTOMATION_POLL_SECONDS = 30
    const val AUTOMATION_ONESHOT_GRACE_MS = 10 * 60 * 1000L
    // Stateful catch-up is a convergence, not a replay: past this window a
    // missed light/stream/torch change is stale enough that applying it can
    // contradict the current time of day. The next scheduled occurrence still
    // fires normally once its own minute arrives.
    const val AUTOMATION_STATEFUL_CATCHUP_GRACE_MS = 6 * 60 * 60 * 1000L
    const val AUTOMATION_MAX_RULES = 16
    const val AUTOMATION_MAX_ACTIONS_PER_RULE = 8

    // Event-trigger rule caps: a rule may carry at most this many
    // preconditions (the "ONLY WHEN" clause), and its cooldown — the minimum
    // seconds between two firings, enforced from the persisted fire journal —
    // is bounded so a hostile payload can neither tight-loop (0 allowed, an
    // event rule may legitimately fire back-to-back) nor lock out forever.
    const val AUTOMATION_MAX_CONDITIONS_PER_RULE = 8
    const val AUTOMATION_COOLDOWN_MIN_SECONDS = 0
    const val AUTOMATION_COOLDOWN_MAX_SECONDS = 86_400
    const val AUTOMATION_COOLDOWN_DEFAULT_SECONDS = 60

    // The cooldown preset chips both editors (app screen and web dashboard)
    // offer, in display order — the ONE source the GET /api/automation limits
    // publish, so the web chips cannot drift from the app's. The last entry
    // matches the cooldown editors' display ceiling (an hour; the persisted
    // bound allows a day).
    val AUTOMATION_COOLDOWN_PRESET_SECONDS: List<Int> = listOf(30, 60, 300, 900, 1_800, 3_600)

    // Missed-run policy ("window" mode): how many minutes past its scheduled
    // instant a time rule may still fire. Bounded in minute-space — the same
    // units the occurrence keys measure lateness in — with 1440 (a full day)
    // as the ceiling, so a window can never reach into the next occurrence.
    // The default shapes the editor's initial window pick; 1 is the floor
    // (a zero-minute window is what "skip" already means).
    const val AUTOMATION_MISSED_WINDOW_MIN_MINUTES = 1
    const val AUTOMATION_MISSED_WINDOW_MAX_MINUTES = 1_440
    const val AUTOMATION_MISSED_WINDOW_DEFAULT_MINUTES = 30

    // The missed-window preset chips both editors (app screen and web
    // dashboard) offer, in display order — the ONE source the GET
    // /api/automation limits publish, all inside the clamp span above.
    val AUTOMATION_MISSED_WINDOW_PRESET_MINUTES: List<Int> = listOf(5, 15, 30, 60, 180)
}
