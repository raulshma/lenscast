package com.raulshma.lenscast.companion.client.dto

import com.raulshma.lenscast.streaming.model.AdaptiveBitrateStatusDto
import com.raulshma.lenscast.streaming.model.AuditEntryDto
import com.raulshma.lenscast.streaming.model.AuditLogResponseDto
import com.raulshma.lenscast.streaming.model.BatteryDetailDto
import com.raulshma.lenscast.streaming.model.BatteryStatusDto
import com.raulshma.lenscast.streaming.model.ClientConnectionDetailDto
import com.raulshma.lenscast.streaming.model.ConnectionQualityStatusDto
import com.raulshma.lenscast.streaming.model.CrashRelaunchTelemetryDto
import com.raulshma.lenscast.streaming.model.DailyCountDto
import com.raulshma.lenscast.streaming.model.DetectionEventClipDto
import com.raulshma.lenscast.streaming.model.DetectionEventDto
import com.raulshma.lenscast.streaming.model.DetectionEventsResponseDto
import com.raulshma.lenscast.streaming.model.DetectionStatsResponseDto
import com.raulshma.lenscast.streaming.model.EncodedStreamStatusDto
import com.raulshma.lenscast.streaming.model.GalleryItemDto
import com.raulshma.lenscast.streaming.model.GalleryResponseDto
import com.raulshma.lenscast.streaming.model.HeartbeatTelemetryDto
import com.raulshma.lenscast.streaming.model.IntervalCaptureStatusDto
import com.raulshma.lenscast.streaming.model.LabeledCountDto
import com.raulshma.lenscast.streaming.model.LensDto
import com.raulshma.lenscast.streaming.model.LensesResponseDto
import com.raulshma.lenscast.streaming.model.MotionCountersDto
import com.raulshma.lenscast.streaming.model.RangeDto
import com.raulshma.lenscast.streaming.model.RecordingFailureDto
import com.raulshma.lenscast.streaming.model.RecordingSessionDto
import com.raulshma.lenscast.streaming.model.RecordingSessionsResponseDto
import com.raulshma.lenscast.streaming.model.RecordingStatusDto
import com.raulshma.lenscast.streaming.model.RtspClientDto
import com.raulshma.lenscast.streaming.model.StatusResponseDto
import com.raulshma.lenscast.streaming.model.StorageInfoDto
import com.raulshma.lenscast.streaming.model.StreamClientsResponseDto
import com.raulshma.lenscast.streaming.model.StreamingStatusDto
import com.raulshma.lenscast.streaming.model.SystemInfoResponseDto
import com.raulshma.lenscast.streaming.model.WatchdogStatusDto
import com.raulshma.lenscast.streaming.model.WhepStreamStatusDto
import com.squareup.moshi.JsonClass

/**
 * The companion client's status-family wire types: typealiases to the
 * server's own DTOs (streaming/model/WebApiDtos) — ONE declaration, so a
 * server field can never again gain a wire key with no companion mirror
 * (the failure mode the old hand transcriptions guarded against by
 * decode→re-encode fixture equality, now structural). Same package, names
 * and members as the transcriptions they replace, so companion/console
 * compiles untouched. Field-level meaning lives on the server DTOs.
 *
 * Leniency is declared once, on the shared server types: every field the
 * old mirrors read as nullable-with-null-default — the ones with live
 * null-branches in companion code (`rawCaptureSupported`,
 * `lightSensorAvailable`, `LensDto.kind`) and the system/encoded-lane
 * fields older firmware omits outright (`isIgnoringBatteryOptimizations`,
 * the battery-detail trio, the encoded/WHEP lane facts) — is
 * nullable-with-null-default there, so an older device's payload missing
 * those keys decodes to "no answer" exactly as the mirrors read it, never
 * a throw. Fields the server defaults (the push-output blocks and lane
 * counts) decode to their defaults on old firmware — the one shared
 * reading; there is no second, softer one to drift.
 *
 * What stays a companion declaration here: the auth-filter answers
 * ([AuthStatusInfo], [AuthSessionInfo], [LoginResponse]) — those routes
 * answer outside the router and have no server DTO. The settings family
 * (SettingsDtos.kt) likewise stays its own mirror: the companion reads
 * secrets as plain strings and `focusDistance` as `Double?` where the
 * server declares `Secret`/`Float?`, so it cannot alias; SettingsDtosTest
 * gates it against the server types instead.
 *
 * `Remote`-prefixed names stay: the plain name is an app-side class the
 * companion UI imports alongside these (`DetectionEvent` in
 * capture.DetectionEventStore, `AuditEntry` in streaming.web.AuditLog,
 * `RecordingFailure` in capture.model).
 */

/** A device control range, min inclusive / max inclusive (GET /api/status). */
typealias ControlRange = RangeDto

/** The streaming block of GET /api/status — every output's live state. */
typealias StreamingStatus = StreamingStatusDto

/** The battery trio inside GET /api/status. */
typealias BatteryStatus = BatteryStatusDto

/** The adaptive-bitrate block of GET /api/status. */
typealias AdaptiveBitrateStatus = AdaptiveBitrateStatusDto

/** One web-stream client's throughput detail inside [ConnectionQualityStatus]. */
typealias ClientConnectionDetail = ClientConnectionDetailDto

/** The per-client connection-quality block of GET /api/status. */
typealias ConnectionQualityStatus = ConnectionQualityStatusDto

/** The watchdog block of GET /api/status. */
typealias WatchdogStatus = WatchdogStatusDto

/** The encoded lane's measured-stream block of GET /api/status (issue #25). */
typealias EncodedStreamStatus = EncodedStreamStatusDto

/** The WHEP lane's measured-stream block of GET /api/status (issue #25). */
typealias WhepStreamStatus = WhepStreamStatusDto

/** GET /api/status — the dashboard poll: stream outputs, power, camera controls. */
typealias DeviceStatus = StatusResponseDto

/** The battery detail block of GET /api/system. */
typealias BatteryDetail = BatteryDetailDto

/** The storage block of GET /api/system. */
typealias StorageInfo = StorageInfoDto

/** The crash-relaunch loop guard's telemetry block of GET /api/system. */
typealias CrashRelaunchTelemetry = CrashRelaunchTelemetryDto

/** The alarm heartbeat's telemetry block of GET /api/system. */
typealias HeartbeatTelemetry = HeartbeatTelemetryDto

/** GET /api/system — the read-only diagnostics snapshot for a headless phone. */
typealias SystemInfo = SystemInfoResponseDto

/** One camera lens on GET /api/camera/lenses. */
typealias LensInfo = LensDto

/** GET /api/camera/lenses — the enumerated lens list plus the selection. */
typealias LensesResponse = LensesResponseDto

/** One connected RTSP session, additive to the /api/stream/clients payload. */
typealias RtspClient = RtspClientDto

/** GET /api/stream/clients — the HTTP viewer roster, RTSP session list, and lane counts (issue #38). */
typealias StreamClientsInfo = StreamClientsResponseDto

/** One clip of a [RemoteDetectionEvent]: a segment of a motion session's recording. */
typealias RemoteDetectionEventClip = DetectionEventClipDto

/**
 * One detection event on GET /api/detection/events (and the SSE event feed).
 * `Remote`-prefixed: the plain name is the capture package's own
 * [com.raulshma.lenscast.capture.DetectionEvent], which companion UI files
 * import alongside this wire type.
 */
typealias RemoteDetectionEvent = DetectionEventDto

/** GET /api/detection/events — the event-log page. */
typealias DetectionEventsResponse = DetectionEventsResponseDto

/** The ack/delete verbs' answer (POST …/ack, POST …/batch-delete, DELETE …/{id}). */
typealias DetectionEventMutationResponse = com.raulshma.lenscast.streaming.model.DetectionEventMutationResponseDto

/** POST /api/detection/events/ack's body (ids or a filter). */
typealias AckEventsRequest = com.raulshma.lenscast.streaming.model.AckEventsRequestDto

/** The bulk-ack/export filter facets on the wire. */
typealias DetectionEventFilter = com.raulshma.lenscast.streaming.model.DetectionEventFilterDto

/** GET /api/detection/suppressed — the suppressed-episode record page. */
typealias SuppressedEpisodesResponse = com.raulshma.lenscast.streaming.model.SuppressedEpisodesResponseDto

/** One suppressed episode on GET /api/detection/suppressed. */
typealias RemoteSuppressedEpisode = com.raulshma.lenscast.streaming.model.SuppressedEpisodeDto

/** GET /api/detection/suppressed/{id}/snapshot — the entry's snapshot base64, or none. */
typealias SuppressedSnapshotResponse = com.raulshma.lenscast.streaming.model.SuppressedSnapshotResponseDto

/** One per-UTC-day total in the detection stats series. */
typealias DailyCount = DailyCountDto

/** One zone/label count row in the detection stats. */
typealias LabeledCount = LabeledCountDto

/** What the detector and the gate have done since `sinceMs`; see [DetectionStats.motion]. */
typealias MotionCounters = MotionCountersDto

/** GET /api/detection/stats — the lifetime detection statistics, kept by their own store. */
typealias DetectionStats = DetectionStatsResponseDto

/** One gallery capture (photo or video) on GET /api/gallery. */
typealias GalleryItem = GalleryItemDto

/** GET /api/gallery — one page of the remote capture library. */
typealias GalleryResponse = GalleryResponseDto

/**
 * The latest post-accept recording failure on GET /api/recording/status.
 * `Remote`-prefixed: the plain name is the capture package's own
 * `capture.model.RecordingFailure`, which the console's capture mappers
 * import alongside this wire type.
 */
typealias RemoteRecordingFailure = RecordingFailureDto

/** GET /api/recording/status — the manual/scheduled recording state. */
typealias RecordingStatus = RecordingStatusDto

/** One NVR recording session overlapping the requested day on GET /api/recordings/sessions. */
typealias RecordingSession = RecordingSessionDto

/** GET /api/recordings/sessions?day=YYYY-MM-DD — the day's recording sessions. */
typealias RecordingsResponse = RecordingSessionsResponseDto

/**
 * One audited action on GET /api/audit. `Remote`-prefixed: the plain name
 * is the server's own [com.raulshma.lenscast.streaming.web.AuditEntry],
 * which the system tab imports alongside this wire type.
 */
typealias RemoteAuditEntry = AuditEntryDto

/** GET /api/audit — the audit trail page. */
typealias AuditResponse = AuditLogResponseDto

// ── auth-filter answers (outside the router; no server DTO) ──

/** GET /api/auth/status — whether the remote requires a sign-in at all. */
@JsonClass(generateAdapter = true)
data class AuthStatusInfo(
    val required: Boolean,
)

/** GET /api/auth/session — whether the held session cookie is live, and its role. */
@JsonClass(generateAdapter = true)
data class AuthSessionInfo(
    val authenticated: Boolean,
    /** `"admin"` | `"viewer"`; absent in pre-role responses — treated as admin. */
    val role: String? = null,
)

/**
 * POST /api/auth/login — the probe/sign-in answer, carrying the minted
 * session's role. The auth-off answer (`{"required":false}`) carries no
 * `success`, so it defaults to false rather than failing the decode.
 */
@JsonClass(generateAdapter = true)
data class LoginResponse(
    val success: Boolean = false,
    val required: Boolean? = null,
    /** `"admin"` | `"viewer"`, so the UI can gate immediately after sign-in. */
    val role: String? = null,
)
