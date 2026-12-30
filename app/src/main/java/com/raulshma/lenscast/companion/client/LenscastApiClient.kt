package com.raulshma.lenscast.companion.client

import com.raulshma.lenscast.companion.client.dto.AuditResponse
import com.raulshma.lenscast.companion.client.dto.AuthSessionInfo
import com.raulshma.lenscast.companion.client.dto.AuthStatusInfo
import com.raulshma.lenscast.companion.client.dto.BatchDeleteRequest
import com.raulshma.lenscast.companion.client.dto.BatchDeleteResponse
import com.raulshma.lenscast.companion.client.dto.CommandResponse
import com.raulshma.lenscast.companion.client.dto.AckEventsRequest
import com.raulshma.lenscast.companion.client.dto.DetectionEventFilter
import com.raulshma.lenscast.companion.client.dto.DetectionEventMutationResponse
import com.raulshma.lenscast.companion.client.dto.DetectionEventsResponse
import com.raulshma.lenscast.companion.client.dto.DetectionStats
import com.raulshma.lenscast.companion.client.dto.RemoteDetectionEvent
import com.raulshma.lenscast.companion.client.dto.SuppressedEpisodesResponse
import com.raulshma.lenscast.companion.client.dto.SuppressedSnapshotResponse
import com.raulshma.lenscast.companion.client.dto.DetectionTestResponse
import com.raulshma.lenscast.companion.client.dto.AllSettings
import com.raulshma.lenscast.companion.client.dto.AuthConfigInfo
import com.raulshma.lenscast.companion.client.dto.AuthConfigPutRequest
import com.raulshma.lenscast.companion.client.dto.AuthSessionsResponse
import com.raulshma.lenscast.companion.client.dto.FocusRequest
import com.raulshma.lenscast.companion.client.dto.GalleryResponse
import com.raulshma.lenscast.companion.client.dto.IntervalCaptureStartRequest
import com.raulshma.lenscast.companion.client.dto.IntervalCaptureStatus
import com.raulshma.lenscast.companion.client.dto.LensSelectRequest
import com.raulshma.lenscast.companion.client.dto.LensesResponse
import com.raulshma.lenscast.companion.client.dto.LoginRequest
import com.raulshma.lenscast.companion.client.dto.LoginResponse
import com.raulshma.lenscast.companion.client.dto.RecordingStartRequest
import com.raulshma.lenscast.companion.client.dto.RecordingStatus
import com.raulshma.lenscast.companion.client.dto.RecordingsResponse
import com.raulshma.lenscast.companion.client.dto.RemoteCameraSettings
import com.raulshma.lenscast.companion.client.dto.SettingsUpdate
import com.raulshma.lenscast.companion.client.dto.SirenRequest
import com.raulshma.lenscast.companion.client.dto.StreamingSettings
import com.raulshma.lenscast.companion.client.dto.StreamClientsInfo
import com.raulshma.lenscast.companion.client.dto.SystemInfo
import com.raulshma.lenscast.companion.client.dto.DeviceStatus
import com.raulshma.lenscast.companion.client.dto.TorchRequest
import com.raulshma.lenscast.companion.client.dto.ZoomRequest
import com.raulshma.lenscast.companion.model.CompanionAuthKind
import com.raulshma.lenscast.companion.model.CompanionDevice
import com.raulshma.lenscast.companion.model.StoredCredentials
import com.raulshma.lenscast.core.AppJson
import com.raulshma.lenscast.streaming.WebAuthGate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Credentials
import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * One paired device's JSON API client — the Kotlin twin of the web
 * dashboard's fetch layer (web/src/api/client.ts), giving the app parity with
 * the embedded console: status polls, system diagnostics, lens enumeration,
 * client rosters, detection events, gallery/recording/interval-capture
 * control, camera commands, stream toggles, and the auth surface.
 *
 * One shared OkHttp engine per device ([buildEngine], connection pool + TLS
 * session reuse across the poll/SSE/media lanes — wave-2 sessions pull the
 * same engine via [sharedEngine] for SSE, talkback, and media). Auth follows
 * the remote's ladder per request from the live [credentials] provider: a
 * stored token sends `X-Api-Token`, basic credentials send RFC 7617 —
 * re-read per call so a re-pair takes effect without rebuilding the client.
 * Every non-GET carries `X-Requested-With: XMLHttpRequest` (the CSRF header
 * the server's write gate demands of cookie-authenticated callers). A
 * `lenscast_session` cookie captured from a [login] answer rides later
 * requests ONLY while no stored credential answers the provider — explicit
 * credentials must win the ladder alone, because the server only treats
 * `Authorization: Bearer`/`X-Api-Token` as token presentations and a Basic
 * header beside a stale cookie would silently authenticate as the cookie's
 * (possibly viewer/revoked) session instead. With a pinned fingerprint
 * ([CompanionDevice.tlsFingerprint], from the QR's `#fp=` fragment) the
 * engine trusts exactly that cert — see [buildEngine] for the MITM model.
 *
 * Failures are the [CompanionApiException] taxonomy: 401 → [CompanionApiException.Auth]
 * (re-pair cue), 403 → [CompanionApiException.Forbidden] (read-only banner),
 * other non-2xx → [CompanionApiException.Http], transport errors →
 * [CompanionApiException.Network], and a failed pin check →
 * [CompanionApiException.PinMismatch]. Response bodies are always consumed
 * and closed before resumption, success or not.
 *
 * Endpoint routes mirror streaming/web/ApiRouter.kt exactly; implemented in
 * wave 1 (signatures beyond the frozen four are additive).
 */
class LenscastApiClient(
    private val device: CompanionDevice,
    /**
     * The dial budget for this client's engine (the TLS handshake rides the
     * connect timeout). Production default; the session manager passes its
     * [com.raulshma.lenscast.companion.session.SessionTimings] value so
     * tests can shrink a failed dial from seconds to milliseconds.
     */
    connectTimeoutMs: Long = CONNECT_TIMEOUT_S * 1000L,
    private val credentials: () -> StoredCredentials?,
) {

    private val moshi = AppJson.moshi

    /** The per-device engine; the shared pool the SSE and media lanes reuse. */
    private val http: OkHttpClient = device.buildEngine(connectTimeoutMs)

    /**
     * The session cookie captured from the latest [login] (bare
     * `lenscast_session` value, no attributes). Cleared when the device
     * revokes it (401 while riding the cookie) or [logout] answers.
     */
    @Volatile
    private var sessionCookie: String? = null

    /** The device snapshot this client dials; wave-2 lanes re-read it for URLs. */
    fun device(): CompanionDevice = device

    /**
     * The shared OkHttp engine (pool + pinning + budgets) — SSE, talkback,
     * and media lanes build their long-lived connections from it so every
     * lane of one device shares connections and the same trust decision.
     */
    fun sharedEngine(): OkHttpClient = http

    // ── Status & diagnostics ──

    /** GET /api/status — the dashboard poll. */
    suspend fun getStatus(): DeviceStatus = decode(send(Verb.GET, "/api/status"))

    /** GET /api/system — the diagnostics snapshot. */
    suspend fun getSystemInfo(): SystemInfo = decode(send(Verb.GET, "/api/system"))

    /** GET /api/camera/lenses — the lens list plus selection. */
    suspend fun getLenses(): LensesResponse = decode(send(Verb.GET, "/api/camera/lenses"))

    /** GET /api/stream/clients — the HTTP + RTSP client rosters. */
    suspend fun getStreamClients(): StreamClientsInfo =
        decode(send(Verb.GET, "/api/stream/clients"))

    // ── Detection ──

    /**
     * GET /api/detection/events — the event-log page. `limit <= 0` omitted
     * (server's default page size); `type` is `motion`|`sound`|`tamper`;
     * `day` (YYYY-MM-DD) narrows to one day on newer servers and is omitted
     * otherwise — older devices still answer the unfiltered route. The facet
     * params mirror the server's list read exactly: `zone`/`label`/`action`
     * comma-separated, `gateOutcome`, `hasClip`/`hasPhoto` booleans,
     * `acknowledged`, substring `q`, epoch-ms `from`/`to`, `order`
     * (`newest`|`oldest`), and the `beforeId` cursor anchor.
     */
    suspend fun getDetectionEvents(
        limit: Int? = null,
        type: String? = null,
        day: String? = null,
        zones: List<String>? = null,
        labels: List<String>? = null,
        actions: List<String>? = null,
        gateOutcome: String? = null,
        hasClip: Boolean? = null,
        hasPhoto: Boolean? = null,
        acknowledged: Boolean? = null,
        q: String? = null,
        fromMs: Long? = null,
        toMs: Long? = null,
        order: String? = null,
        beforeId: String? = null,
    ): DetectionEventsResponse =
        decode(
            send(
                Verb.GET,
                queryUrl(
                    "/api/detection/events",
                    "limit" to limit?.takeIf { it > 0 }?.toString(),
                    "type" to type,
                    "day" to day?.takeIf { DAY_REGEX.matches(it) },
                    "zone" to zones?.takeIf { it.isNotEmpty() }?.joinToString(","),
                    "label" to labels?.takeIf { it.isNotEmpty() }?.joinToString(","),
                    "action" to actions?.takeIf { it.isNotEmpty() }?.joinToString(","),
                    "gateOutcome" to gateOutcome,
                    "hasClip" to hasClip?.toString(),
                    "hasPhoto" to hasPhoto?.toString(),
                    "acknowledged" to acknowledged?.toString(),
                    "q" to q?.takeIf { it.isNotBlank() },
                    "from" to fromMs?.toString(),
                    "to" to toMs?.toString(),
                    "order" to order,
                    "beforeId" to beforeId,
                ),
            ),
        )

    /** GET /api/detection/events/{id} — the one event, feed shape. */
    suspend fun getDetectionEvent(id: String): RemoteDetectionEvent =
        decode(send(Verb.GET, "/api/detection/events/${encodeSegment(id)}"))

    /** DELETE /api/detection/events/{id} — row-only removal; the answer names what went. */
    suspend fun deleteDetectionEvent(id: String): DetectionEventMutationResponse =
        decode(send(Verb.DELETE, "/api/detection/events/${encodeSegment(id)}"))

    /** POST /api/detection/events/batch-delete — bulk row removal; the answer names what went. */
    suspend fun batchDeleteDetectionEvents(ids: List<String>): DetectionEventMutationResponse =
        decode(send(Verb.POST, "/api/detection/events/batch-delete", BatchDeleteRequest(ids)))

    /** POST /api/detection/events/{id}/ack — triage one event read (or back to unread). */
    suspend fun ackDetectionEvent(id: String, acknowledged: Boolean): DetectionEventMutationResponse =
        decode(
            send(
                Verb.POST,
                "/api/detection/events/${encodeSegment(id)}/ack",
                AckEventsRequest(ids = listOf(id), acknowledged = acknowledged),
            ),
        )

    /**
     * POST /api/detection/events/ack — bulk triage: the named [ids], or every
     * retained event matching [filter] when one is present.
     */
    suspend fun ackDetectionEvents(
        ids: List<String> = emptyList(),
        acknowledged: Boolean,
        filter: DetectionEventFilter? = null,
    ): DetectionEventMutationResponse =
        decode(
            send(
                Verb.POST,
                "/api/detection/events/ack",
                AckEventsRequest(ids = ids, acknowledged = acknowledged, filter = filter),
            ),
        )

    /**
     * GET /api/detection/events/export?format=csv|json — the filtered log as
     * a download body (raw text; the caller saves/shares it). Same facets as
     * [getDetectionEvents]; the server sets the filename, snapshots omitted.
     */
    suspend fun exportDetectionEvents(
        format: String = "csv",
        type: String? = null,
        zones: List<String>? = null,
        labels: List<String>? = null,
        actions: List<String>? = null,
        gateOutcome: String? = null,
        hasClip: Boolean? = null,
        hasPhoto: Boolean? = null,
        acknowledged: Boolean? = null,
        q: String? = null,
        fromMs: Long? = null,
        toMs: Long? = null,
        order: String? = null,
        day: String? = null,
    ): String =
        send(
            Verb.GET,
            queryUrl(
                "/api/detection/events/export",
                "format" to format,
                "type" to type,
                "day" to day?.takeIf { DAY_REGEX.matches(it) },
                "zone" to zones?.takeIf { it.isNotEmpty() }?.joinToString(","),
                "label" to labels?.takeIf { it.isNotEmpty() }?.joinToString(","),
                "action" to actions?.takeIf { it.isNotEmpty() }?.joinToString(","),
                "gateOutcome" to gateOutcome,
                "hasClip" to hasClip?.toString(),
                "hasPhoto" to hasPhoto?.toString(),
                "acknowledged" to acknowledged?.toString(),
                "q" to q?.takeIf { it.isNotBlank() },
                "from" to fromMs?.toString(),
                "to" to toMs?.toString(),
                "order" to order,
            ),
        )

    // ── Suppressed episodes (the ML gate's rolling record) ──

    /** GET /api/detection/suppressed — the record, newest first. */
    suspend fun getSuppressedEpisodes(): SuppressedEpisodesResponse =
        decode(send(Verb.GET, "/api/detection/suppressed"))

    /** GET /api/detection/suppressed/{id}/snapshot — one entry's snapshot base64, or none. */
    suspend fun getSuppressedSnapshot(id: String): SuppressedSnapshotResponse =
        decode(send(Verb.GET, "/api/detection/suppressed/${encodeSegment(id)}/snapshot"))

    /** DELETE /api/detection/suppressed — clear the record, snapshots included. */
    suspend fun clearSuppressedEpisodes(): CommandResponse =
        decode(send(Verb.DELETE, "/api/detection/suppressed"))

    /** GET /api/detection/stats — the lifetime detection statistics, kept by their own store. */
    suspend fun getDetectionStats(): DetectionStats =
        decode(send(Verb.GET, "/api/detection/stats"))

    /** DELETE /api/detection/events — clear the whole event log. */
    suspend fun clearDetectionEvents(): CommandResponse =
        decode(send(Verb.DELETE, "/api/detection/events"))

    /** POST /api/detection/test — one synthetic alert through the real alert sinks. */
    suspend fun detectionTest(): DetectionTestResponse =
        decode(send(Verb.POST, "/api/detection/test"))

    // ── Media ──

    /**
     * GET /api/gallery — one page of the remote capture library, mirroring
     * the web client's param semantics: `page`/`pageSize` ride only when
     * positive (0 = server default page), `type` filters PHOTO|VIDEO, `q`
     * is a filename substring (trimmed; server-side filter on newer builds).
     */
    suspend fun getGallery(page: Int, pageSize: Int, type: String? = null, q: String? = null): GalleryResponse =
        decode(
            send(
                Verb.GET,
                queryUrl(
                    "/api/gallery",
                    "type" to type,
                    "page" to page.takeIf { it > 0 }?.toString(),
                    "pageSize" to pageSize.takeIf { it > 0 }?.toString(),
                    "q" to q?.trim()?.takeIf { it.isNotEmpty() },
                ),
            ),
        )

    /** DELETE /api/media/{id} — one capture off the remote device. */
    suspend fun deleteMedia(id: String): CommandResponse =
        decode(send(Verb.DELETE, "/api/media/${encodeSegment(id)}"))

    /** POST /api/media/batch-delete — bulk remove; the answer names what went. */
    suspend fun batchDeleteMedia(ids: List<String>): BatchDeleteResponse =
        decode(send(Verb.POST, "/api/media/batch-delete", BatchDeleteRequest(ids)))

    /** GET /api/recordings/sessions?day=YYYY-MM-DD — the NVR day timeline. */
    suspend fun recordingsSessions(day: String? = null): RecordingsResponse =
        decode(send(Verb.GET, queryUrl("/api/recordings/sessions", "day" to day)))


    /** GET /api/recording/status — the manual/scheduled recording state. */
    suspend fun recordingStatus(): RecordingStatus =
        decode(send(Verb.GET, "/api/recording/status"))

    /**
     * POST /api/recording/start — omitted arguments take the device's
     * defaults (unbounded duration, HIGH quality, audio on, start now).
     */
    suspend fun recordingStart(
        durationSeconds: Long? = null,
        repeatIntervalSeconds: Long? = null,
        quality: String? = null,
        includeAudio: Boolean? = null,
        startTimeMs: Long? = null,
    ): CommandResponse =
        decode(
            send(
                Verb.POST,
                "/api/recording/start",
                RecordingStartRequest(
                    durationSeconds = durationSeconds,
                    repeatIntervalSeconds = repeatIntervalSeconds,
                    quality = quality,
                    includeAudio = includeAudio,
                    startTimeMs = startTimeMs,
                ),
            ),
        )

    /** POST /api/recording/stop. */
    suspend fun recordingStop(): CommandResponse =
        decode(send(Verb.POST, "/api/recording/stop"))

    /**
     * POST /api/recording/cancel-schedule — the schedule-only cancel: drops
     * a pending scheduled start atomically server-side (the device's
     * controller state check), leaving a live recording untouched — a
     * schedule that became due before the call lands no-ops.
     */
    suspend fun recordingCancelSchedule(): CommandResponse =
        decode(send(Verb.POST, "/api/recording/cancel-schedule"))

    /** GET /api/capture/interval/status — the interval-capture scheduler state. */
    suspend fun intervalCaptureStatus(): IntervalCaptureStatus =
        decode(send(Verb.GET, "/api/capture/interval/status"))

    /** POST /api/capture/interval/start — periodic photos on the remote device. */
    suspend fun intervalCaptureStart(
        intervalSeconds: Int,
        totalCaptures: Int? = null,
        flashMode: String? = null,
    ): CommandResponse =
        decode(
            send(
                Verb.POST,
                "/api/capture/interval/start",
                IntervalCaptureStartRequest(
                    intervalSeconds = intervalSeconds,
                    totalCaptures = totalCaptures,
                    flashMode = flashMode,
                ),
            ),
        )

    /** POST /api/capture/interval/stop. */
    suspend fun intervalCaptureStop(): CommandResponse =
        decode(send(Verb.POST, "/api/capture/interval/stop"))

    // ── Camera controls ──

    /** POST /api/capture — one photo through the device's capture pipeline. */
    suspend fun capturePhoto(): CommandResponse =
        decode(send(Verb.POST, "/api/capture"))

    /** POST /api/camera/torch — the device's live torch state. */
    suspend fun setTorch(enabled: Boolean): CommandResponse =
        decode(send(Verb.POST, "/api/camera/torch", TorchRequest(enabled)))

    /** POST /api/camera/zoom — zoom ratio within the device's live zoom range. */
    suspend fun setZoom(zoomRatio: Double): CommandResponse =
        decode(send(Verb.POST, "/api/camera/zoom", ZoomRequest(zoomRatio)))

    /** POST /api/camera/focus — normalized (0..1) tap coordinates. */
    suspend fun setFocus(x: Double, y: Double): CommandResponse =
        decode(send(Verb.POST, "/api/camera/focus", FocusRequest(x, y)))

    /** PUT /api/camera/lens — bind the enumerated lens [index] (the router accepts POST too; PUT is the browser parity verb). */
    suspend fun setLens(index: Int): CommandResponse =
        decode(send(Verb.PUT, "/api/camera/lens", LensSelectRequest(index)))

    /** POST /api/deterrence/siren — the device's siren; the wire field is `siren`. */
    suspend fun setSiren(on: Boolean): CommandResponse =
        decode(send(Verb.POST, "/api/deterrence/siren", SirenRequest(on)))

    // ── Streams ──

    /**
     * POST /api/stream/web/start|stop — the MJPEG output toggle; on start the
     * answer's [CommandResponse.url] carries the MJPEG stream URL the viewer
     * lane opens.
     */
    suspend fun setWebStreamRunning(start: Boolean): CommandResponse =
        decode(send(Verb.POST, if (start) "/api/stream/web/start" else "/api/stream/web/stop"))

    /** POST /api/stream/rtsp/start|stop — the RTSP output toggle. */
    suspend fun setRtspStreamRunning(start: Boolean): CommandResponse =
        decode(send(Verb.POST, if (start) "/api/stream/rtsp/start" else "/api/stream/rtsp/stop"))

    /**
     * POST /api/stream/start|stop — the device's WHOLE-stream toggle
     * (StreamWebHandler.startAll/stopAll: web first then RTSP through the
     * device-side Stream Toggle's ladder, stop pauses everything). The
     * remote console backend's server-panel toggle drives this pair — the
     * honest mapping of "the whole server" onto a device whose HTTP listener
     * is always-on (the answer carries `success:false` + the device-side
     * error string when the device's own enable gates refused).
     */
    suspend fun setAllStreamsRunning(start: Boolean): CommandResponse =
        decode(send(Verb.POST, if (start) "/api/stream/start" else "/api/stream/stop"))

    /** DELETE /api/stream/clients/{id} — drop one HTTP viewer's connection. */
    suspend fun kickClient(id: String): CommandResponse =
        decode(send(Verb.DELETE, "/api/stream/clients/${encodeSegment(id)}"))

    // ── Auth ──

    /** GET /api/auth/status — whether the remote requires a sign-in at all. */
    suspend fun authStatus(): AuthStatusInfo =
        decode(send(Verb.GET, "/api/auth/status"))

    /** GET /api/auth/session — whether the held session cookie is live, and its role. */
    suspend fun authSession(): AuthSessionInfo =
        decode(send(Verb.GET, "/api/auth/session"))

    /**
     * POST /api/auth/login — sign in and capture the minted
     * `lenscast_session` cookie for later cookie-authed requests (the
     * companion's answer to the browser session, used whenever no stored
     * token/basic credential answers the provider).
     */
    suspend fun login(username: String, password: String): LoginResponse {
        val exchange = exchange(request(Verb.POST, "/api/auth/login", LoginRequest(username, password)))
        captureSessionCookie(exchange.headers)
        return decode(exchange.body)
    }

    /** POST /api/auth/logout — drop the session server-side and forget the cookie. */
    suspend fun logout(): CommandResponse {
        val response = decode<CommandResponse>(send(Verb.POST, "/api/auth/logout"))
        sessionCookie = null
        return response
    }

    /** GET /api/auth/config — the (server-redacted) credential config read. */
    suspend fun authConfig(): AuthConfigInfo =
        decode(send(Verb.GET, "/api/auth/config"))

    /**
     * PUT /api/auth/config with a pre-built body — the escape hatch for the
     * raw JSON surface (the typed overload below is the normal path). The
     * write-only-password semantics live in the body's omitted fields.
     */
    suspend fun putAuthConfig(json: RequestBody?): CommandResponse =
        decode(send(Verb.PUT, "/api/auth/config", json))

    /**
     * PUT /api/auth/config, typed. Pass passwords ONLY when rotating them
     * (a null password is omitted = "keep the stored hash"). Passing
     * `viewerEnabled = false` (or omitting it) DISABLES the viewer pair
     * server-side — preserve the device's current viewer section when the
     * change touches only the admin pair (see [AuthConfigPutRequest]).
     */
    suspend fun putAuthConfig(
        enabled: Boolean,
        username: String,
        password: String? = null,
        viewerEnabled: Boolean? = null,
        viewerUsername: String? = null,
        viewerPassword: String? = null,
    ): CommandResponse =
        putAuthConfig(
            encodeBody(
                AuthConfigPutRequest(
                    enabled = enabled,
                    username = username,
                    password = password,
                    viewerEnabled = viewerEnabled,
                    viewerUsername = viewerUsername,
                    viewerPassword = viewerPassword,
                ),
            ),
        )

    /** GET /api/auth/sessions — the live session roster (admin-only). */
    suspend fun authSessions(): AuthSessionsResponse =
        decode(send(Verb.GET, "/api/auth/sessions"))

    /** DELETE /api/auth/sessions/{prefix} — revoke one session by its token prefix. */
    suspend fun revokeSession(prefix: String): CommandResponse =
        decode(send(Verb.DELETE, "/api/auth/sessions/${encodeSegment(prefix)}"))

    // ── Audit ──

    /**
     * GET /api/audit — the audit trail page; `limit <= 0` means the server
     * default. Facets mirror the server's list read: substring `q`,
     * `outcome` (`ok`|`error`), `actorKind`, `role`, epoch-ms `from`/`to`,
     * `order` (`newest`|`oldest`), and the `beforeId` cursor anchor.
     */
    suspend fun auditEntries(
        limit: Int = 100,
        q: String? = null,
        outcome: String? = null,
        actorKind: String? = null,
        role: String? = null,
        fromMs: Long? = null,
        toMs: Long? = null,
        order: String? = null,
        beforeId: String? = null,
    ): AuditResponse =
        decode(
            send(
                Verb.GET,
                queryUrl(
                    "/api/audit",
                    "limit" to limit.takeIf { it > 0 }?.toString(),
                    "q" to q?.takeIf { it.isNotBlank() },
                    "outcome" to outcome,
                    "actorKind" to actorKind,
                    "role" to role,
                    "from" to fromMs?.toString(),
                    "to" to toMs?.toString(),
                    "order" to order,
                    "beforeId" to beforeId,
                ),
            ),
        )

    /** DELETE /api/audit — clear the trail (the clear itself opens the fresh trail server-side). */
    suspend fun clearAudit(): CommandResponse =
        decode(send(Verb.DELETE, "/api/audit"))

    /**
     * GET /api/audit/export?format=csv|json — the filtered trail as a
     * download body (raw text). Same facets as [auditEntries].
     */
    suspend fun exportAudit(
        format: String = "csv",
        q: String? = null,
        outcome: String? = null,
        actorKind: String? = null,
        role: String? = null,
        fromMs: Long? = null,
        toMs: Long? = null,
        order: String? = null,
    ): String =
        send(
            Verb.GET,
            queryUrl(
                "/api/audit/export",
                "format" to format,
                "q" to q?.takeIf { it.isNotBlank() },
                "outcome" to outcome,
                "actorKind" to actorKind,
                "role" to role,
                "from" to fromMs?.toString(),
                "to" to toMs?.toString(),
                "order" to order,
            ),
        )

    // ── Pure URL builders (no network) ──
    // The playback/media/UI lanes open these directly (media player, image
    // loader, WebSocket) — they need the addresses without a JSON round trip.
    // All ride the same auth the request headers carry: cookie consumers add
    // `Cookie: lenscast_session=…` themselves; token/basic lanes append their
    // header. See sharedAuthHeaders() for the header set.

    /**
     * GET /api/events — the status/transport SSE push lane (the device emits
     * a named `status` event with the newest [DeviceStatus] every ~1 s plus a
     * named `transport` event when the listener rebinds to another scheme).
     * Wave-2 sessions open it through [com.raulshma.lenscast.companion.client.sse.SseEventSource]
     * with [sharedAuthHeaders]; this builder exists so every lane's URL
     * semantics (IPv6 bracketing, scheme) stay in this one class.
     */
    fun statusEventsUrl(): String = url("/api/events")

    /** GET /api/detection/events/stream — the detection-event SSE push lane (data-only frames). */
    fun detectionEventsStreamUrl(): String = url("/api/detection/events/stream")

    /** The MJPEG stream — `<img>`-renderable multipart feed. */
    fun streamUrl(): String = url("/stream")

    /** The preview snapshot; `highres` pulls the full-res still (`?highres=1`). */
    fun snapshotUrl(highres: Boolean = false): String =
        url(if (highres) "/snapshot?highres=1" else "/snapshot")

    /** The live audio feed (raw PCM). */
    fun audioUrl(): String = url("/audio")

    /** The HLS muxed-A/V playlist the player lane segments from. */
    fun hlsPlaylistUrl(): String = url("/hls/playlist.m3u8")

    /** Muxed MPEG-TS live stream (video + AAC in one HTTP body). */
    fun tsStreamUrl(): String = url("/stream.ts")

    /** The WHEP (WebRTC egress) offer endpoint. */
    fun whepUrl(): String = url("/whep")

    /** A gallery capture's media route (image loader / player source). */
    fun mediaUrl(id: String): String = url("/api/media/${encodeSegment(id)}")

    /**
     * The same capture's downscaled grid-thumbnail route (`/thumbnail`) —
     * the server decodes+downscales once, so a grid page of tiles moves
     * tile-sized bytes instead of full-size originals.
     */
    fun mediaThumbnailUrl(id: String): String = url("/api/media/${encodeSegment(id)}/thumbnail")

    /** The same media, forced download (`?download=1` — Content-Disposition). */
    fun mediaDownloadUrl(id: String): String = "${mediaUrl(id)}?download=1"

    /** The encoded-hub WebSocket video fan-out (`ws(s)://…/ws/video`). */
    fun videoWsUrl(): String = wsUrl("/ws/video")

    /** The Basic-auth alternative to the cookie-only WebSocket. */
    internal suspend fun sendTalkback(pcm: ByteArray) {
        send(Verb.POST, "/api/audio/uplink", pcm.toRequestBody("application/octet-stream".toMediaType()))
    }

    /** The talkback uplink WebSocket (`ws(s)://…/ws/talkback`). */
    fun talkbackWsUrl(): String = wsUrl("/ws/talkback")

    /**
     * The request headers the JSON lane authenticates with, for the lanes
     * that build their own connections from [sharedEngine] (SSE EventSource
     * builder, WebSocket upgrade, media fetch) — the same token/basic/cookie
     * ladder, evaluated live so a re-pair applies to new connections.
     */
    fun sharedAuthHeaders(): Map<String, String> {
        val headers = mutableMapOf<String, String>()
        val creds = credentials()
        when {
            creds == null -> sessionCookie?.let { headers["Cookie"] = "$COOKIE_NAME=$it" }
            creds.kind == CompanionAuthKind.TOKEN ->
                creds.token?.takeIf { it.isNotEmpty() }?.let { headers["X-Api-Token"] = it }
            else -> creds.username?.let { user ->
                headers["Authorization"] = Credentials.basic(user, creds.password.orEmpty())
            }
        }
        return headers
    }

    // ── Internals ──

    private enum class Verb { GET, POST, PUT, DELETE }

    /** One completed exchange: the body text plus the response headers. */
    private class Exchange(val body: String, val headers: Headers)

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val emptyBody = ByteArray(0).toRequestBody()

    /** The device's base URL; hosts carrying `:` (bare IPv6) get bracketed. */
    private val baseUrl: String = run {
        val host = if (device.host.contains(':') && !device.host.startsWith("[")) {
            "[${device.host}]"
        } else {
            device.host
        }
        "${if (device.useTls) "https" else "http"}://$host:${device.port}"
    }

    private fun url(path: String): String = "$baseUrl$path"

    private fun wsUrl(path: String): String {
        val scheme = if (device.useTls) "wss" else "ws"
        val httpScheme = if (device.useTls) "https" else "http"
        return "$scheme://${url(path).removePrefix("$httpScheme://")}"
    }

    /** Percent-encodes a path segment (URLEncoder is form-encoding, so `+` → `%20`). */
    private fun encodeSegment(raw: String): String =
        java.net.URLEncoder.encode(raw, "UTF-8").replace("+", "%20")

    /** Joins non-null `key=value` pairs onto [path]; no pairs → [path] bare. */
    private fun queryUrl(path: String, vararg params: Pair<String, String?>): String {
        val query = params.filter { it.second != null }
            .joinToString("&") { (key, value) -> "$key=${encodeSegment(value!!)}" }
        return if (query.isEmpty()) path else "$path?$query"
    }

    private fun encodeBody(payload: Any?): RequestBody? = when (payload) {
        null -> null
        is RequestBody -> payload
        else -> moshi.adapter(payload.javaClass).toJson(payload).toRequestBody(jsonMediaType)
    }

    /**
     * One request around the auth ladder. Returns the request and whether it
     * rides the captured cookie — the 401 handler clears that stale cookie
     * only when the failure happened on the cookie path (a 401 against
     * stored credentials means re-pair, not "cookie expired").
     */
    private fun request(verb: Verb, path: String, payload: Any? = null): Pair<Request, Boolean> {
        val builder = Request.Builder().url(url(path))
        var rodeCookie = false
        val creds = credentials()
        when {
            creds == null ->
                sessionCookie?.let {
                    builder.header("Cookie", "$COOKIE_NAME=$it")
                    rodeCookie = true
                }
            creds.kind == CompanionAuthKind.TOKEN ->
                creds.token?.takeIf { it.isNotEmpty() }?.let { builder.header("X-Api-Token", it) }
            else ->
                creds.username?.let {
                    builder.header("Authorization", Credentials.basic(it, creds.password.orEmpty()))
                }
        }
        // The CSRF gate: cookie-authenticated writes must carry the header or
        // the device 403s. Header-authenticated (token/basic) requests pass
        // the gate regardless; carrying it always is the browser-parity shape.
        if (verb != Verb.GET) builder.header(CSRF_HEADER, CSRF_VALUE)
        when (verb) {
            Verb.GET -> builder.get()
            Verb.POST -> builder.post(encodeBody(payload) ?: emptyBody)
            Verb.PUT -> builder.put(encodeBody(payload) ?: emptyBody)
            Verb.DELETE -> builder.delete(encodeBody(payload) ?: emptyBody)
        }
        return builder.build() to rodeCookie
    }

    /** Builds and runs one request, handing back the raw body. */
    private suspend fun send(verb: Verb, path: String, payload: Any? = null): String =
        exchange(request(verb, path, payload)).body

    /**
     * The single execution seam: enqueue + suspend (cancellation aborts the
     * in-flight call), body consumed and response closed ALWAYS, then the
     * answer translated to the [CompanionApiException] taxonomy — 401 (and a
     * stale-cookie cleanup), 403, other non-2xx with the raw envelope, pin
     * mismatch out of the transport error's cause chain, everything else
     * Network. Off Main: the TLS init and body drain run on Dispatchers.IO.
     */
    private suspend fun exchange(prepared: Pair<Request, Boolean>): Exchange =
        withContext(Dispatchers.IO) {
            val (request_, rodeCookie) = prepared
            val response = try {
                http.newCall(request_).await()
            } catch (e: IOException) {
                if (e.hasPinMismatchCause()) {
                    throw CompanionApiException.PinMismatch(
                        normalizeFingerprint(device.tlsFingerprint.orEmpty()),
                    )
                }
                throw CompanionApiException.Network(e)
            }
            response.use { answered ->
                val bodyText = answered.body?.string().orEmpty()
                when {
                    answered.code == 401 -> {
                        // A cookie-path 401 means the session died (rotated
                        // or revoked) — forget it so the next login mint is
                        // the only source of a fresh one.
                        if (rodeCookie) sessionCookie = null
                        throw CompanionApiException.Auth()
                    }
                    answered.code == 403 -> throw CompanionApiException.Forbidden(device.role)
                    !answered.isSuccessful -> throw CompanionApiException.Http(answered.code, bodyText)
                }
                Exchange(bodyText, answered.headers)
            }
        }

    /** Harvests `lenscast_session` off the login/logout answer's Set-Cookie headers. */
    private fun captureSessionCookie(headers: Headers) {
        val cookie = headers.values("Set-Cookie")
            .firstOrNull { it.startsWith("$COOKIE_NAME=") }
            ?.removePrefix("$COOKIE_NAME=")
            ?.substringBefore(';')
            ?.trim()
        sessionCookie = cookie?.takeIf { it.isNotEmpty() }
    }

    /** Moshi decode through the app's one instance; null body is a bug, not a state. */
    private inline fun <reified T : Any> decode(body: String): T =
        moshi.adapter(T::class.java).fromJson(body)
            ?: error("${T::class.simpleName} decoded to null: ${body.take(200)}")

    private companion object {
        /**
         * The CSRF header the server's write gate demands (`X-Requested-With:
         * XMLHttpRequest` — the same constant value the web client sends).
         */
        const val CSRF_HEADER = "X-Requested-With"
        const val CSRF_VALUE = "XMLHttpRequest"

        /**
         * The session cookie's name, lifted from the gate itself so a server
         * rename cannot silently desync the companion client.
         */
        const val COOKIE_NAME = WebAuthGate.COOKIE_NAME

        /** The calendar-day shape the device's event filter accepts. */
        val DAY_REGEX = Regex("""\d{4}-\d{2}-\d{2}""")
    }

    // ── Settings (wave 3, the system tab) ──
    // Appended additively after the companion object; the members above are
    // the frozen wave-0/1 surface. See SettingsDtos.kt for the wire contract:
    // a PUT section persists wholesale, so callers MUST merge their patch
    // into a freshly fetched document (the web console's GET-merge-PUT rule)
    // rather than PUT a hand-built partial section.

    /** GET /api/settings — the whole settings document (camera + streaming). */
    suspend fun getSettings(): AllSettings =
        decode(send(Verb.GET, "/api/settings"))

    suspend fun setCameraCodec(codec: String): CommandResponse {
        require(codec == "h264" || codec == "h265")
        val patch = """{"streaming":{"rtspVideoCodec":"$codec"}}"""
        return decode(send(Verb.PUT, "/api/settings", patch.toRequestBody(jsonMediaType)))
    }

    /**
     * PUT /api/settings — persists every section present in [update]
     * wholesale; a null section is omitted from the wire and leaves that
     * section untouched server-side. Carries only configuration: the auth
     * lane rides this class's normal credential ladder, and the body itself
     * never contains the local app's credentials (the write-only secrets in
     * a fetched document are blank, and a blank echo is the server's
     * keep-stored-value contract).
     *
     * The camera section rides WITH explicit JSON nulls
     * ([settingsUpdateBody]): the server merges a section at the sent-key
     * level — an omitted key keeps the stored value — so clearing an
     * optional camera override (`updateFocusDistance(null)`, and the same
     * nullable iso/exposureTime/colorTemperature/sceneMode overrides) must
     * ride as a visible `"field":null`, never as an omitted key.
     */
    suspend fun putSettings(update: SettingsUpdate): CommandResponse =
        decode(send(Verb.PUT, "/api/settings", settingsUpdateBody(update)))

    /**
     * The PUT body assembly: the top level keeps Moshi's nulls-off default
     * (a null section stays ABSENT — the server decodes absent = untouched),
     * while the camera section is written with serializeNulls ON so its
     * nullable overrides travel as explicit JSON nulls. The streaming
     * section carries no nullable fields, so the default writer is exact
     * there.
     */
    private fun settingsUpdateBody(update: SettingsUpdate): RequestBody {
        val buffer = okio.Buffer()
        val writer = com.squareup.moshi.JsonWriter.of(buffer)
        writer.serializeNulls = false
        writer.beginObject()
        update.camera?.let {
            writer.name("camera")
            writer.serializeNulls = true
            moshi.adapter(RemoteCameraSettings::class.java).toJson(writer, it)
            writer.serializeNulls = false
        }
        update.streaming?.let {
            writer.name("streaming")
            moshi.adapter(StreamingSettings::class.java).toJson(writer, it)
        }
        writer.endObject()
        writer.close()
        return buffer.readUtf8().toRequestBody(jsonMediaType)
    }

    // ── Automation (P5, the capture/automation screen seams) ──
    // Appended additively after the settings block. The rule graph rides
    // AutomationRuleJson's Moshi instance (the vocabulary enums' wire-id
    // adapters — plain AppJson would emit enum NAMES, a wire break against
    // every persisted document and the web/contract fixtures), so these
    // methods bypass the AppJson-based decode helper.

    /** The one adapter pair for the automation document graph. */
    private val automationStateAdapter by lazy {
        com.raulshma.lenscast.automation.schedule.AutomationRuleJson.moshi
            .adapter(com.raulshma.lenscast.companion.client.dto.RemoteAutomationState::class.java)
    }

    private val automationUpdateAdapter by lazy {
        com.raulshma.lenscast.automation.schedule.AutomationRuleJson.moshi
            .adapter(com.raulshma.lenscast.companion.client.dto.RemoteAutomationUpdateRequest::class.java)
    }

    /** GET /api/automation — the state document (enabled, rules, armed test id). */
    suspend fun getAutomation(): com.raulshma.lenscast.companion.client.dto.RemoteAutomationState =
        automationStateAdapter.fromJson(send(Verb.GET, "/api/automation"))
            ?: error("RemoteAutomationState decoded to null")

    /**
     * PUT /api/automation — persists the master toggle and the rule list
     * wholesale and answers the persisted sanitized truth (clamped values,
     * minted ids), which becomes the caller's new document.
     */
    suspend fun putAutomation(
        enabled: Boolean,
        rules: List<com.raulshma.lenscast.automation.schedule.AutomationRule>,
    ): com.raulshma.lenscast.companion.client.dto.RemoteAutomationState {
        val body = automationUpdateAdapter.toJson(
            com.raulshma.lenscast.companion.client.dto.RemoteAutomationUpdateRequest(
                enabled = enabled,
                rules = rules,
            ),
        ).toRequestBody(jsonMediaType)
        return automationStateAdapter.fromJson(send(Verb.PUT, "/api/automation", body))
            ?: error("RemoteAutomationState decoded to null")
    }

    /** POST /api/automation/test — fire [ruleId]'s actions once (snapshot held for the restore). */
    suspend fun automationTest(ruleId: String): com.raulshma.lenscast.companion.client.dto.RemoteAutomationTestResponse {
        val requestAdapter = AppJson.moshi.adapter(
            com.raulshma.lenscast.companion.client.dto.RemoteAutomationTestRequest::class.java,
        )
        val responseAdapter = AppJson.moshi.adapter(
            com.raulshma.lenscast.companion.client.dto.RemoteAutomationTestResponse::class.java,
        )
        return responseAdapter.fromJson(
            send(Verb.POST, "/api/automation/test", requestAdapter.toJson(
                com.raulshma.lenscast.companion.client.dto.RemoteAutomationTestRequest(ruleId),
            ).toRequestBody(jsonMediaType)),
        ) ?: error("RemoteAutomationTestResponse decoded to null")
    }

    /** POST /api/automation/test/restore — wind the armed test back (a no-op success when nothing is armed). */
    suspend fun automationTestRestore(): com.raulshma.lenscast.companion.client.dto.RemoteAutomationTestResponse =
        AppJson.moshi.adapter(
            com.raulshma.lenscast.companion.client.dto.RemoteAutomationTestResponse::class.java,
        ).fromJson(send(Verb.POST, "/api/automation/test/restore"))
            ?: error("RemoteAutomationTestResponse decoded to null")

    // ── Diagnostics & maintenance (P6, the settings screens' remote seams) ──
    // Appended additively after the automation block. The system routes'
    // richer answer shapes (SystemRestartResponse's mode/reason/step/hint)
    // decode-ignore into [CommandResponse] — the settings surfaces render the
    // success verdict, not the refusal taxonomy.

    /**
     * POST /api/system/restart — the device's app restart. `mode = "soft"`
     * runs the in-process soft-restart ladder; null (absent query) keeps the
     * deep (quit + relaunch) restart. The device answers OK before its
     * teardown, so the OK here lands before the connection dies.
     */
    suspend fun restartApp(mode: String? = null): CommandResponse =
        decode(send(Verb.POST, queryUrl("/api/system/restart", "mode" to mode)))

    /** POST /api/system/reset-camera — the bounded camera-subsystem recovery. */
    suspend fun resetCamera(): CommandResponse =
        decode(send(Verb.POST, "/api/system/reset-camera"))

    /** POST /api/settings/ml-model/download — the device's on-demand detection model fetch. */
    suspend fun downloadDetectionModel(): CommandResponse =
        decode(send(Verb.POST, "/api/settings/ml-model/download"))

    /** POST /api/settings/audio-model/download — the device's on-demand YAMNet model fetch. */
    suspend fun downloadAudioModel(): CommandResponse =
        decode(send(Verb.POST, "/api/settings/audio-model/download"))

    /**
     * GET /api/settings/export — the versioned export envelope's RAW JSON
     * (deliberately not decoded: the caller passes it through to a share
     * sheet or back to [importSettings] verbatim, and the envelope's shape
     * is the route's own parser's contract).
     */
    suspend fun exportSettings(): String = send(Verb.GET, "/api/settings/export")

    /**
     * POST /api/settings/import — the raw-body passthrough twin of
     * [exportSettings]: an export envelope or a bare settings document, parsed
     * by the device through the exact save path a dashboard PUT uses.
     */
    suspend fun importSettings(json: String): CommandResponse =
        decode(send(Verb.POST, "/api/settings/import", json.toRequestBody(jsonMediaType)))
}

/**
 * The cancellable suspension point for one OkHttp call: resumes with the
 * response on success, the failure on error, and cancels the underlying call
 * (closing the socket) when the calling coroutine is cancelled — leaving a
 * device screen mid-fetch kills the connection instead of leaking it.
 */
private suspend fun Call.await(): Response = suspendCancellableCoroutine { continuation ->
    enqueue(object : Callback {
        override fun onResponse(call: Call, response: Response) {
            continuation.resume(response)
        }

        override fun onFailure(call: Call, e: IOException) {
            if (continuation.isActive) continuation.resumeWithException(e)
        }
    })
    continuation.invokeOnCancellation { runCatching { cancel() } }
}
