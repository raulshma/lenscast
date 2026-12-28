package com.raulshma.lenscast.streaming

import android.content.Context
import android.util.Log
import com.raulshma.lenscast.core.NetworkQualityMonitor
import com.raulshma.lenscast.core.StreamDefaults
import com.raulshma.lenscast.streaming.HttpResult.ResponseBody
import com.raulshma.lenscast.streaming.onvif.OnvifServer
import com.raulshma.lenscast.streaming.whep.WhepSdp
import com.raulshma.lenscast.streaming.whep.WhepServer
import com.raulshma.lenscast.streaming.web.ApiMethod
import com.raulshma.lenscast.streaming.web.ApiRequest
import com.raulshma.lenscast.streaming.web.AuditEntry
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.TimeoutCancellationException
import fi.iki.elonen.NanoHTTPD
import fi.iki.elonen.NanoHTTPD.IHTTPSession
import fi.iki.elonen.NanoWSD
import java.io.ByteArrayInputStream
import java.net.Socket
import javax.net.ssl.SSLServerSocketFactory
import javax.net.ssl.SSLSocket

/**
 * The HTTP transport: a thin dispatch table over deep responder modules.
 * Auth translation lives in [HttpAuthFilter], static assets in
 * [StaticAssetStore], the MJPEG pump in [MjpegStreamPump], and media /
 * snapshots / audio in [MediaResponder] — all received or built here at
 * construction, never grown per request. The `/api/` JSON routes stay on
 * the [WebApiStack] seam below.
 *
 * The server is a [NanoWSD] — a NanoHTTPD whose dispatch splits
 * `Connection: upgrade` requests off to [openWebSocket] — so the WebSocket
 * media routes ([WsMediaRoutes]: WebCodecs video, talkback) ride this same
 * port as same-origin /ws paths. One port serves the dashboard and its
 * sockets alike, and a reverse proxy needs a single forwarded hop with
 * upgrade passthrough; the former +1 sidecar socket is gone.
 */
class StreamingServer(
    private val port: Int = StreamDefaults.WEB_PORT,
    context: Context,
    audioStreamingManager: AudioStreamingManager,
    // Received at the seam, never manufactured here: the transport layer must
    // not grow its own Web API modules per instance.
    private val webApi: WebApiStack,
    networkQualityMonitor: NetworkQualityMonitor,
    // Auth policy (sessions, rate limiting, CSRF) lives behind this seam; the
    // transport only translates requests to it.
    private val webAuthGate: WebAuthGate,
    // True while the encoded-stream hub feeds HLS/WS — drives HLS
    // availability independent of the MJPEG pump's enabled flag, so HLS and
    // the h264 player mode work in every configuration (RTSP-only included).
    private val encodedStreamActive: () -> Boolean,
    // True while the HLS ring is wanted (web streaming started it). The
    // playlist route gates on this, NOT on [encodedStreamActive]: a stopped
    // hub answering 503 before the request can register demand would
    // deadlock the ring — the encoders stay off because nobody asks, and
    // nobody can ask because the route answers 503. The request registers
    // demand and the hub's frame-path refresh restarts the encoders.
    private val hlsRingEnabled: () -> Boolean = { true },
    // Whether viewer-facing stream audio is wanted right now — the hub's
    // own TS-audio feed gate (toggle on, no recording claim, no eco drop),
    // read live by the TS pump's PMT declaration so the PMT declares AAC
    // exactly while the hub will feed it. Distinct from the mic merely
    // running (pre-roll-only capture must not declare a silent track).
    private val streamAudioWanted: () -> Boolean = { true },
    // Whether a reverse proxy's forwarding headers may name the caller
    // (issue #41 follow-up): a live read like the lambdas above, so the
    // setting hot-swaps over the manager-owned update and survives this
    // server's recreation on a port/TLS change. Off, [ClientAddressResolver]
    // always verdicts the socket peer.
    private val trustForwardedClientIp: () -> Boolean = { false },
    // Non-null when the server should serve HTTPS (self-signed cert owned
    // by TlsCertManager). Must be provided at construction: NanoHTTPD makes the
    // server socket secure before start().
    tlsServerSocketFactory: SSLServerSocketFactory? = null,
    // The concrete host the listener binds (issue #44), resolved from the
    // persisted bind setting by ServerBindPolicy manager-side: the
    // dual-stack wildcard for "all", loopback for "loopback", or the custom
    // literal. NanoWSD's hostname constructor binds exactly this one
    // address — an address no interface holds fails start() below, in the
    // FailedStart state, never a fallback to every interface.
    private val bindHost: String = ServerBindPolicy.ALL_HOST,
    // ONVIF Profile S device service: composed in MainApplication (the MQTT
    // publisher's pattern) because the manager that builds servers stays free
    // of device-metadata concerns — the transport only translates
    // /onvif/device_service requests onto it. Null (the production wiring)
    // resolves the composed process instance per request (see
    // resolvedOnvifServer): resolving at dispatch makes the answer
    // independent of whether this server was built before or after
    // MainApplication's lazy compose ran; tests inject their own instance.
    private val onvifServer: OnvifServer? = null,
    // The WHEP viewer endpoint (streaming/whep/), owned by the Streaming
    // Manager and received at construction like the ONVIF service: the
    // transport only translates POST /whep + DELETE /whep/{id} onto it — the
    // SDP offer/answer and the session registry live behind the seam.
    private val whepServer: com.raulshma.lenscast.streaming.whep.WhepServer? = null,
    requestTsKeyFrame: () -> Unit = {},
) : NanoWSD(bindHost, port), WebServerHandle {

    val isSecure: Boolean = tlsServerSocketFactory != null

    // The ONVIF instance dispatch serves: the injected one, or the process
    // default resolved now — never a constructor-time capture, which could
    // freeze the pre-composition fallback when this server is built before
    // the composed instance registers.
    private val resolvedOnvifServer: OnvifServer
        get() = onvifServer ?: OnvifServer.shared

    // NanoHTTPD executes every keep-alive request on one handler. Retain
    // the socket through auth retries and clear it when the connection ends.
    private val acceptedSocketForThread = ThreadLocal<Socket?>()

    override fun createClientHandler(socket: Socket, inputStream: java.io.InputStream): ClientHandler =
        object : ClientHandler(inputStream, socket) {
            override fun run() {
                try {
                    socket.tcpNoDelay = true
                } catch (_: java.net.SocketException) {
                    // Best effort if the peer disconnected during setup.
                }
                if (socket !is SSLSocket) acceptedSocketForThread.set(socket)
                try {
                    super.run()
                } finally {
                    acceptedSocketForThread.remove()
                }
            }
        }

    /**
     * The current request's socket-close hook for a metered pump's
     * kick/stale-reap path, consumed here where serve() still runs on
     * the socket's handler thread. A missing socket (TLS, tests) makes
     * the hook a no-op — the pump's read-side flag remains the only
     * termination path, as before.
     */
    private fun socketCloseHook(): () -> Unit {
        val socket = acceptedSocketForThread.get()
        if (socket == null) return {}
        return {
            // Abortive close: linger-0 sends RST and discards the send
            // buffer, so a non-draining viewer stops at once. A graceful
            // close still delivers every buffered byte first — at the
            // viewer's drain rate that delayed the kick's effect by the
            // full buffer (26 s at ~5 KB/s on device). Live streams carry
            // no complete message to lose, so RST here is honest.
            try {
                socket.setSoLinger(true, 0)
            } catch (_: Exception) {
                // Best-effort: the graceful close below still applies.
            }
            try {
                socket.close()
            } catch (_: Exception) {
                // Already closed by the framework's own teardown.
            }
        }
    }

    init {
        if (tlsServerSocketFactory != null) {
            makeSecure(tlsServerSocketFactory, null)
        }
    }

    private val authFilter = HttpAuthFilter(
        webAuthGate,
        port,
        scheme = if (tlsServerSocketFactory != null) "https" else "http",
        auditLog = webApi.auditLog,
    )
    // The same-port WebSocket media routes (path gate + cookie gate + the
    // video/talkback sockets) — the transport only hands upgrades over.
    private val wsMedia = com.raulshma.lenscast.streaming.ws.WsMediaRoutes(
        audioStreamingManager,
        webAuthGate,
    )
    private val assetStore = StaticAssetStore(context)
    private val mjpegPump = MjpegStreamPump(networkQualityMonitor, BOUNDARY_MARKER)
    private val mediaResponder = MediaResponder(
        webApi.gallery,
        webApi.capture,
        audioStreamingManager,
        com.raulshma.lenscast.streaming.hls.HlsManager,
    )
    private val audioManager = audioStreamingManager
    // The muxed-TS pump behind /stream.ts: the encoded hub's sink, fed by
    // the manager through feedTsVideo/feedTsAudio below. Its ADTS format
    // is the hub's latch, forwarded through setTsAudioFormat; the provider
    // lambdas (the same AudioStreamingManager the /audio route answers its
    // X-Audio-* headers from) are only the pre-latch fallback. Its PMT
    // audio declaration reads [streamAudioWanted] — the hub's feed gate —
    // not the mic's run state.
    private val tsPump = TsStreamPump(
        audioSampleRateHz = { audioStreamingManager.getSampleRateHz() },
        audioChannelCount = { audioStreamingManager.getChannelCount() },
        networkQualityMonitor = networkQualityMonitor,
        audioEnabled = { streamAudioWanted() },
        requestKeyFrame = requestTsKeyFrame,
    )
    private val sseStatusStream = SseStatusStream(
        webApi.status,
        onClientCountChanged = webApi.onDashboardClientsChanged,
    )
    private val sseDetectionEventStream = SseDetectionEventStream(webApi.detectionEvents)

    /**
     * The server's run-state machine — the one encoding behind what used to
     * be the `isRunning`/`startAttempted` boolean pair (whose four nominal
     * combinations collapse to three reachable states, since a start that
     * reports running always counts as attempted):
     *
     * - [RunState.NeverTried] — [startServer] never ran (or a previous
     *   [stopServer] fully succeeded); no socket is held. A fresh instance
     *   starts here.
     * - [RunState.FailedStart] — [startServer] was attempted but did not
     *   report running. NanoHTTPD binds on its server thread before the call
     *   reports the failure, so a failed start can still own a socket;
     *   [stopServer] must run for it or the port stays held until the
     *   process dies.
     * - [RunState.Running] — [startServer] reported running.
     *
     * The deliberate dirty-stopped retryability: [stopServer] moves any
     * attempted state to [RunState.FailedStart] before releasing, and clears
     * to [RunState.NeverTried] only when the socket release actually
     * succeeded — a throwing stop leaves [RunState.FailedStart], so the next
     * [stopServer] still runs (and the release is retried), exactly the
     * contract the boolean pair encoded.
     */
    private enum class RunState {
        NeverTried,
        FailedStart,
        Running,
    }

    private var runState = RunState.NeverTried

    // The [WebServerHandle] members: the exact surface [StreamingManager]'s
    // web transport drives — the interface adds nothing new, it only lets
    // [WebTransport] swap real servers for fakes in the JVM tests.
    override fun updateFrame(jpegData: ByteArray) = mjpegPump.updateFrame(jpegData)

    /**
     * NanoHTTPD auto-gzips every text response when the client accepts
     * gzip — a never-ending `text/event-stream` included. The gzip deflater
     * buffers the small per-second SSE frames, so the browser's EventSource
     * opens but never receives a complete event, freezing the dashboard at
     * its load-time status (its poll fallback stays disarmed while the
     * connection reports OPEN). SSE must stay uncompressed; the finite
     * text and json bodies keep the default behavior.
     *
     * NanoHTTPD's rule (gzip text and /json mimes) is restated here rather than
     * delegated to super: NanoWSD's own override returns false
     * unconditionally — its concern is the WS handshake path, which never
     * goes through this hook — and would silently strip the HTTP surface's
     * compression.
     */
    override fun useGzipWhenAccepted(r: Response): Boolean {
        val mime = r.mimeType ?: return false
        if (mime.startsWith("text/event-stream")) return false
        return mime.lowercase().contains("text/") || mime.lowercase().contains("/json")
    }

    override fun setWebStreamingEnabled(enabled: Boolean) {
        mjpegPump.setEnabled(enabled)
        tsPump.setEnabled(enabled)
    }

    override fun setHttpStaleReapEnabled(enabled: Boolean) {
        mjpegPump.setStaleReapEnabled(enabled)
        tsPump.setStaleReapEnabled(enabled)
    }

    /**
     * Tells every open dashboard that the listener about to replace this one
     * speaks [scheme] (http/https), so the page can reload onto it instead of
     * sitting on a dead socket after a TLS toggle. True when the notice was
     * queued for at least one dashboard.
     */
    override fun notifyTransportSwitch(scheme: String): Boolean = sseStatusStream.notifyTransportSwitch(scheme)

    override fun getClientCount(): Int = mjpegPump.getClientCount()

    // The roster merges both pumps' viewers (issue #41's list plus the
    // /stream.ts viewers); getClientCount above stays the MJPEG count the
    // interface documents.
    override fun httpClientIds(): List<String> = mjpegPump.clientIds() + tsPump.clientIds()

    override fun httpClientAddresses(): Map<String, String> =
        mjpegPump.clientAddresses() + tsPump.clientAddresses()

    override fun kickHttpClient(clientId: String): Boolean =
        if (clientId.startsWith("ts_")) tsPump.kickClient(clientId) else mjpegPump.kickClient(clientId)

    /** The encoded hub's WS video fan-out sink (same-port `/ws/video` clients). */
    override fun feedVideo(nalUnits: List<com.raulshma.lenscast.streaming.rtsp.EncodedNalUnit>) =
        wsMedia.feedVideo(nalUnits)

    /** Live `/ws/video` client count — the encoded-stream policy's WS input. */
    override fun videoClientCount(): Int = wsMedia.videoClientCount()

    /** The encoded hub's muxed-TS fan-out sink (`/stream.ts` viewers). */
    override fun feedTsVideo(nalUnits: List<com.raulshma.lenscast.streaming.rtsp.EncodedNalUnit>) =
        tsPump.feedVideo(nalUnits)

    /** The encoded hub's muxed-TS audio fan-out. */
    override fun feedTsAudio(aacData: ByteArray) = tsPump.feedAudio(aacData)

    /** Live `/stream.ts` viewer count — the encoded-stream policy's TS input. */
    override fun tsStreamClientCount(): Int = tsPump.getClientCount()

    /** Codec-flip seam: restart the TS muxer so the next keyframe reopens with the new codec's PSI. */
    override fun resetTsStream() = tsPump.resetForCodecChange()

    /** The hub's AAC-format latch in: the TS pump frames ADTS from it (the transport retains it across replaces). */
    override fun setTsAudioFormat(sampleRateHz: Int, channelCount: Int) =
        tsPump.setAudioFormat(sampleRateHz, channelCount)

    /**
     * The NanoWSD upgrade hook: every `Connection: upgrade` request lands
     * here (plain HTTP dispatch continues in [serveHttp]). The path and
     * cookie gates live in [WsMediaRoutes.openWebSocket]; a rejection throws,
     * which aborts the handshake with an HTTP error — no 101, no media.
     */
    override fun openWebSocket(handshake: IHTTPSession): fi.iki.elonen.NanoWSD.WebSocket =
        wsMedia.openWebSocket(handshake)

    override fun serveHttp(session: IHTTPSession): Response {
        val uri = session.uri.substringBefore("?")
        val method = session.method
        // The one address verdict for this request (issue #41 follow-up):
        // login record and lockout key, refusal audits, the clients roster,
        // the HLS viewer identity and the API audit all read it.
        val clientIp = clientIpOf(session)

        if (authFilter.isLoginRoute(method.name, uri)) {
            val contentLength = session.headers["content-length"]?.toLongOrNull() ?: 0L
            val body = readRequestBody(session, LOGIN_BODY_MAX_BYTES)
                ?: return translate(tooLargeResult(LOGIN_BODY_MAX_BYTES)).apply { addSecurityHeaders() }
            val result = authFilter.handleLogin(
                remoteIp = clientIp,
                contentLength = contentLength.toInt(),
                body = body,
            )
            // When auth is off the route short-circuits to 200 before any
            // credential check — every scanner probe would otherwise write a
            // false "login.success". Only real authentication attempts audit.
            if (webAuthGate.isEnabled) {
                auditAuthOutcome(
                    succeeded = result.statusCode == 200,
                    remoteIp = clientIp,
                    role = loginRoleOf(result),
                    sessionPrefix = loginTokenOf(result)?.let {
                        webAuthGate.sessionPrefixFor("${WebAuthGate.COOKIE_NAME}=$it")
                    }.orEmpty(),
                )
            }
            return translate(result).apply { addSecurityHeaders() }
        }

        authFilter.handleBodylessAuthRoute(method.name, uri, session.headers, clientIp)?.let {
            return translate(it).apply { addSecurityHeaders() }
        }

        // ONVIF device service, served BEFORE the auth gate and without
        // authentication by design: LAN ONVIF clients cannot hold the web
        // session cookie. The endpoint exposes only static device metadata
        // plus the stream/snapshot URIs — the RTSP stream keeps its own
        // Digest/Basic auth, and the snapshot stays behind the web gate.
        if (uri.startsWith(OnvifServer.DEVICE_SERVICE_PATH)) {
            return serveOnvif(session)
        }

        if (!authFilter.isProtectedRoute(uri)) {
            // Public static assets deliberately skip the security headers,
            // preserving the client's caching contract.
            return translateStatic(assetStore.load(uri), secure = false)
        }

        authFilter.authorize(method.name, uri, session.headers, remoteIp = clientIp)?.let {
            return translate(it).apply { addSecurityHeaders() }
        }

        val response = when {
            uri == "/stream" || uri == "/stream.ts" -> {
                // The listener outlives the outputs. A viewer is demand, so
                // start the web output before registering either kind of viewer.
                val ts = uri == "/stream.ts"
                val enabled = if (ts) tsPump.isEnabled() else mjpegPump.isEnabled()
                val result = when {
                    !enabled -> HttpResult.streamingDisabled()
                    !demandWebOutput() -> HttpResult.plainText(503, "Web streaming unavailable")
                    ts -> tsPump.openStream(remoteAddress = clientIp, onTerminate = socketCloseHook())
                    else -> mjpegPump.openStream(remoteAddress = clientIp, onTerminate = socketCloseHook())
                }
                translate(result)
            }
            uri == "/audio" -> translate(
                mediaResponder.serveAudio(mjpegPump.isEnabled()),
            )
            // SSE status channel: push replaces the dashboard's 1s status poll.
            uri == "/api/events" && method == Method.GET -> {
                val stream = sseStatusStream.open()
                    ?: return translate(HttpResult.jsonError(503, "Too many event streams"))
                        .apply { addSecurityHeaders() }
                val response = newChunkedResponse(Response.Status.OK, "text/event-stream", stream)
                response.addHeader("Cache-Control", "no-store")
                response.addHeader("X-Accel-Buffering", "no")
                response
            }
            // SSE detection-event channel: the /api/detection/events poll's
            // live twin — backlog replay then push, served outside the JSON
            // router like every binary/never-ending response. The auth gate
            // above is the identical /api/* ladder the poll rides.
            uri == "/api/detection/events/stream" && method == Method.GET -> {
                val stream = sseDetectionEventStream.open()
                    ?: return translate(HttpResult.jsonError(503, "Too many event streams"))
                        .apply { addSecurityHeaders() }
                val response = newChunkedResponse(Response.Status.OK, "text/event-stream", stream)
                response.addHeader("Cache-Control", "no-store")
                response.addHeader("X-Accel-Buffering", "no")
                response
            }
            // Half-duplex talkback uplink: binary PCM16 mono bypasses the JSON router.
            uri == "/api/audio/uplink" && method == Method.POST -> {
                val pcm = readRequestBody(session, MAX_BODY_BYTES)
                    ?: return translate(tooLargeResult(MAX_BODY_BYTES)).apply { addSecurityHeaders() }
                val ok = try {
                    audioManager.playUplink(pcm)
                } catch (_: Exception) {
                    false
                }
                translate(if (ok) HttpResult.jsonError(200, "Talkback played") else HttpResult.jsonError(503, "Speaker unavailable"))
            }
            // WHEP (WebRTC-HTTP egress): the SDP POST and the session DELETE
            // ride the auth gate above (session cookie or the API token's
            // read verdict — media egress is a read) and are served here,
            // outside the JSON router like every non-JSON contract.
            uri.startsWith(WHEP_OFFER_PATH) -> serveWhep(method, uri, session)
            uri == "/hls/playlist.m3u8" -> translate(
                mediaResponder.serveHlsPlaylist(hlsRingEnabled(), hlsViewerKey(clientIp, session)),
            )
            uri.startsWith("/hls/seg") && uri.endsWith(".ts") -> translate(
                mediaResponder.serveHlsSegment(
                    name = uri.substringAfterLast("/"),
                    enabled = encodedStreamActive(),
                    viewerKey = hlsViewerKey(clientIp, session),
                ),
            )
            uri.startsWith("/snapshot") -> translate(
                mediaResponder.serveSnapshot(
                    query = session.queryParameterString,
                    latestFrame = mjpegPump.latestFrame(),
                    enabled = mjpegPump.isEnabled(),
                ),
            )
            uri.startsWith("/api/media/") && method == Method.GET -> translate(
                mediaResponder.serveMediaFile(
                    uri = uri,
                    hasDownloadParam = session.parameters?.containsKey("download") == true,
                    rangeHeader = session.headers["range"],
                ),
            )
            uri.startsWith("/api/") -> handleApiRoute(uri, method, session, clientIp)
            else -> return translateStatic(assetStore.load(uri), secure = true)
        }

        response.addSecurityHeaders()
        return response
    }

    /**
     * The WHEP branch: `POST /whep` carries the viewer's SDP offer and is
     * answered `201 Created` with the answer SDP (`application/sdp`) and the
     * session resource in `Location: /whep/{id}` (the WHEP convention);
     * `DELETE /whep/{id}` (or `DELETE /whep` with the id as the body) tears
     * the session down. Any other method on the path answers 405. The
     * endpoint is composed in — never grown by — the transport; a null
     * endpoint (a test construction without one) answers 503.
     */
    private fun serveWhep(method: Method, uri: String, session: IHTTPSession): Response {
        val whep = whepServer
            ?: return translate(HttpResult.jsonError(503, "WHEP endpoint unavailable"))
        val pathId = uri.removePrefix(WHEP_OFFER_PATH).removePrefix("/")
        if (method == Method.POST && pathId.isEmpty()) {
            val body = readRequestBody(session, WhepSdp.MAX_OFFER_BYTES.toLong())
                ?: return translate(tooLargeResult(WhepSdp.MAX_OFFER_BYTES.toLong()))
            return when (val result = whep.handleOffer(body.toString(Charsets.UTF_8))) {
                is WhepServer.Handshake.Created ->
                    newFixedLengthResponse(Response.Status.CREATED, SDP_CONTENT_TYPE, result.answerSdp).apply {
                        addHeader("Location", "${WhepServer.OFFER_PATH}/${result.sessionId}")
                    }
                is WhepServer.Handshake.Rejected ->
                    translate(HttpResult.jsonError(result.statusCode, result.message))
            }
        }
        if (method == Method.DELETE) {
            // The id rides the path; a bare `DELETE /whep` tolerates it in the body.
            val id = pathId.ifEmpty {
                readRequestBody(session, SESSION_ID_BODY_MAX_BYTES)
                    ?.toString(Charsets.UTF_8)?.trim().orEmpty()
            }
            if (id.isEmpty()) {
                return translate(HttpResult.jsonError(400, "Missing WHEP session id (path or body)"))
            }
            return translate(
                if (whep.teardown(id)) {
                    HttpResult.jsonError(200, "WHEP session ended")
                } else {
                    HttpResult.jsonError(404, "Unknown WHEP session")
                },
            )
        }
        return translate(HttpResult.jsonError(405, "Method not allowed on $WHEP_OFFER_PATH"))
    }

    /**
     * The ONVIF branch's whole body: read the (possibly absent) SOAP body,
     * hand it to the resolved service, and answer SOAP. A GET with no body
     * still lands here — the service answers it with the
     * GetSystemDateAndTime response (some clients probe that way, and it is
     * harmless static metadata).
     */
    private fun serveOnvif(session: IHTTPSession): Response {        val body = readRequestBody(session, MAX_BODY_BYTES)
            ?: return translate(tooLargeResult(MAX_BODY_BYTES)).apply { addSecurityHeaders() }
        return newFixedLengthResponse(
            Response.Status.OK,
            ONVIF_CONTENT_TYPE,
            resolvedOnvifServer.handle(body.toString(Charsets.UTF_8)),
        ).apply { addSecurityHeaders() }
    }

    /**
     * The request caller's resolved address (issue #41 follow-up): the socket
     * peer, or — when forwarding trust is on — the address the reverse proxy
     * reported for the real client. [ClientAddressResolver] is the whole
     * verdict; this only hands it the session's peer and headers.
     */
    private fun clientIpOf(session: IHTTPSession): String =
        ClientAddressResolver.resolve(
            remoteIp = session.remoteIpAddress,
            headers = session.headers,
            trustForwarded = trustForwardedClientIp(),
        )

    /**
     * The HLS viewer identity for the ring's address-window count (issue
     * #38): the caller's resolved address + user-agent. HLS players poll
     * statelessly, so this key is the only viewer identity a serve carries;
     * two tabs behind one address collapse to one key, which the roster
     * documents.
     */
    private fun hlsViewerKey(clientIp: String, session: IHTTPSession): String =
        "$clientIp|${session.headers["user-agent"].orEmpty()}"

    /**
     * The `/stream` and `/stream.ts` viewer demand: awaits the start ladder on this request's
     * worker thread (never Main) under the same bounded-dispatch discipline
     * the API routes use, so a wedged start can't hold the viewer's socket
     * open indefinitely. False on timeout or failure — the route answers 503.
     */
    private fun demandWebOutput(): Boolean = try {
        runBlocking {
            withTimeout(WEB_DEMAND_TIMEOUT_MS) { webApi.stream.ensureWebLive() }
        }
    } catch (_: TimeoutCancellationException) {
        Log.w(TAG, "Web stream demand timed out")
        false
    } catch (e: Exception) {
        Log.e(TAG, "Web stream demand failed", e)
        false
    }

    private fun translate(result: HttpResult): Response {
        val status = Response.Status.lookup(result.statusCode) ?: Response.Status.OK
        val response = when (val body = result.body) {
            is ResponseBody.Text -> newFixedLengthResponse(status, result.mimeType, body.text)
            is ResponseBody.Bytes -> newFixedLengthResponse(
                status,
                result.mimeType,
                ByteArrayInputStream(body.bytes),
                body.bytes.size.toLong(),
            )
            is ResponseBody.Stream -> if (body.contentLength != null) {
                newFixedLengthResponse(status, result.mimeType, body.stream, body.contentLength)
            } else {
                newChunkedResponse(status, result.mimeType, body.stream)
            }
        }
        result.headers.forEach { (name, value) -> response.addHeader(name, value) }
        return response
    }

    private fun translateStatic(asset: StaticAssetStore.StaticAsset, secure: Boolean): Response {
        val response = when (asset) {
            StaticAssetStore.StaticAsset.InvalidPath -> newFixedLengthResponse(
                Response.Status.BAD_REQUEST,
                MIME_PLAINTEXT,
                "Invalid asset path",
            )
            is StaticAssetStore.StaticAsset.Found -> {
                val streamResponse = newFixedLengthResponse(
                    Response.Status.OK,
                    asset.mimeType,
                    ByteArrayInputStream(asset.bytes),
                    asset.bytes.size.toLong(),
                )
                if (asset.noStore) {
                    HttpResult.NO_STORE_HEADERS.forEach { (name, value) ->
                        streamResponse.addHeader(name, value)
                    }
                } else {
                    streamResponse.addHeader("Cache-Control", "no-cache")
                }
                streamResponse
            }
            is StaticAssetStore.StaticAsset.FallbackPage -> newFixedLengthResponse(
                Response.Status.OK,
                "text/html",
                asset.html,
            )
        }
        // The fallback page carries its own security headers on every path.
        if (secure || asset is StaticAssetStore.StaticAsset.FallbackPage) {
            response.addSecurityHeaders()
        }
        return response
    }

    private fun Response.addSecurityHeaders() {
        addHeader("X-Content-Type-Options", "nosniff")
        addHeader("X-Frame-Options", "DENY")
        addHeader("X-XSS-Protection", "1; mode=block")
        addHeader("Referrer-Policy", "no-referrer")
        addHeader(
            "Permissions-Policy",
            "camera=(), microphone=(), geolocation=(), payment=()"
        )
        addHeader(
            "Content-Security-Policy",
            "default-src 'self'; img-src 'self' data: blob:; media-src 'self' blob:; " +
                "style-src 'self' 'unsafe-inline'; script-src 'self'; connect-src 'self'; " +
                "object-src 'none'; base-uri 'self'; frame-ancestors 'none'"
        )
    }

    private fun handleApiRoute(uri: String, method: Method, session: IHTTPSession, clientIp: String): Response {
        val body = readRequestBody(session, MAX_BODY_BYTES)?.toString(Charsets.UTF_8)
            ?: return translate(tooLargeResult(MAX_BODY_BYTES))

        // HEAD rides the GET route and answers headers only: monitoring
        // clients (`curl -I`) and the token ladder's HEAD admission get a
        // truthful status without the body.
        val isHead = method == Method.HEAD
        val apiMethod = when (method) {
            Method.GET, Method.HEAD -> ApiMethod.GET
            Method.PUT -> ApiMethod.PUT
            Method.POST -> ApiMethod.POST
            Method.DELETE -> ApiMethod.DELETE
            // Unknown /api route with an unhandled method — same 404 the
            // router returns, preserving the client's contract.
            else -> return translate(HttpResult.jsonError(404, "Not found"))
        }
        val query = session.parameters?.mapValues { it.value.firstOrNull() ?: "" } ?: emptyMap()

        // The single place the transport blocks on a handler: this dedicated
        // server thread awaits the suspend router with a bounded timeout so a
        // slow Capture/Gallery handler can't stall all /api/* workers. The
        // caller's role rides the request (ADMIN for token-authorized calls —
        // the token path above never carries a session — and the cookie
        // session's role otherwise; the role gate already rejected viewers
        // past their allowance before dispatch).
        val sessionRole = authFilter.callerRole(session.headers)
        val auditActor = authFilter.auditActor(session.headers)
        val response = try {
            runBlocking {
                withTimeout(API_DISPATCH_TIMEOUT_MS) {
                    webApi.router.dispatch(
                        ApiRequest(
                            method = apiMethod,
                            path = uri,
                            body = body,
                            query = query,
                            sessionRole = sessionRole,
                            remoteIp = clientIp,
                            actorKind = auditActor.kind,
                            actorRole = auditActor.role,
                            sessionPrefix = auditActor.sessionPrefix,
                        ),
                    )
                }
            }
        } catch (_: TimeoutCancellationException) {
            android.util.Log.w(TAG, "API dispatch timed out: $uri")
            return translate(HttpResult.jsonError(504, "Handler timed out"))
        } catch (e: Exception) {
            android.util.Log.e(TAG, "API dispatch failed: $uri", e)
            return translate(HttpResult.jsonError(500, "Internal handler error"))
        }

        val apiResponse = newFixedLengthResponse(
            Response.Status.lookup(response.httpStatus) ?: Response.Status.OK,
            response.contentType,
            if (isHead) "" else response.body,
        )
        response.headers.forEach { (name, value) -> apiResponse.addHeader(name, value) }
        return apiResponse
    }

    /**
     * The login outcome's audit line, beside the router's route-dispatch
     * entries: `login.success` / `login.failed`, carrying the remote address
     * the attempt came from, so credential-guessing attempts are visible in
     * the trail a broken login would never reach. The address rides
     * `remoteIp` (issue #41, the field every entry has now); the line's
     * `detail` stays free. Auditing must never break login — failures are
     * swallowed.
     */
    private fun auditAuthOutcome(succeeded: Boolean, remoteIp: String, role: String = "", sessionPrefix: String = "") {
        runCatching {
            if (succeeded) {
                webApi.auditLog.record(
                    action = "login.success",
                    outcome = AuditEntry.OUTCOME_OK,
                    remoteIp = remoteIp,
                    actorKind = AuditEntry.ACTOR_SESSION,
                    role = role,
                    sessionPrefix = sessionPrefix,
                )
            } else {
                // Failures ride the throttled lane: a password-spraying run
                // cannot flood the trail cap and evict the evidence.
                webApi.auditLog.recordAuthFailure(
                    action = "login.failed",
                    detail = "",
                    remoteIp = remoteIp,
                    actorKind = AuditEntry.ACTOR_SESSION,
                )
            }
        }
    }

    /** The minted session's role, asked of the gate itself (never scraped from the answer body); empty on a failure (no session was minted). */
    private fun loginRoleOf(result: HttpResult): String {
        val token = loginTokenOf(result) ?: return ""
        return webAuthGate.sessionRoleFor("${WebAuthGate.COOKIE_NAME}=$token").wireName
    }

    /** The minted session token off the login answer's Set-Cookie header; null on a failure answer. */
    private fun loginTokenOf(result: HttpResult): String? {
        val cookie = result.headers.entries.firstOrNull { it.key.equals("Set-Cookie", ignoreCase = true) }?.value
            ?: return null
        val prefix = "${WebAuthGate.COOKIE_NAME}="
        val start = cookie.indexOf(prefix).takeIf { it >= 0 } ?: return null
        return cookie.substring(start + prefix.length).substringBefore(';').takeIf { it.isNotEmpty() }
    }

    /** The 413 answer for a body beyond its route's cap — the one `{"error":…}` shape, via [HttpResult]. */
    private fun tooLargeResult(capBytes: Long): HttpResult =
        HttpResult.jsonError(413, "Request body too large (max ${describeCap(capBytes)})")

    private fun describeCap(capBytes: Long): String = when {
        capBytes >= 1024 * 1024 && capBytes % (1024 * 1024) == 0L -> "${capBytes / (1024 * 1024)}MB"
        capBytes >= 1024 && capBytes % 1024 == 0L -> "${capBytes / 1024}KB"
        else -> "${capBytes}B"
    }

    /**
     * The one capped request-body reader, shared by the login and API paths.
     * Reads the declared Content-Length in a loop — a single `read` short-reads
     * under TCP scheduling and silently truncates the body — and fails closed
     * with null when the declared length exceeds [capBytes], leaving the error
     * response to the caller. EOF or an IO error mid-body returns whatever was
     * read so far; downstream parsing fails the request exactly as before.
     */
    private fun readRequestBody(session: IHTTPSession, capBytes: Long): ByteArray? {
        val contentLength = session.headers["content-length"]?.toLongOrNull() ?: 0L
        if (contentLength > capBytes) {
            Log.w(TAG, "Request body too large: $contentLength bytes (max $capBytes)")
            return null
        }
        if (contentLength <= 0L) return ByteArray(0)
        return readCappedBody(contentLength, capBytes, session.inputStream)
    }

    /** The pure loop behind [readRequestBody] — [contentLength] must already be within [capBytes]. */
    internal fun readCappedBody(contentLength: Long, capBytes: Long, input: java.io.InputStream): ByteArray {
        val body = ByteArray(contentLength.toInt())
        var total = 0
        try {
            while (total < body.size) {
                val read = input.read(body, total, body.size - total)
                if (read < 0) break
                total += read
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to read request body", e)
        }
        return body
    }

    override fun startServer(): Boolean {
        runState = RunState.FailedStart
        return try {
            start()
            runState = RunState.Running
            Log.d(TAG, "Streaming server started on $bindHost:$port")
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start server", e)
            false
        }
    }

    override fun stopServer() {
        // Release every instance a start was attempted for, not just the ones
        // that reported running: a bind failure can leave the socket owned by
        // an instance the Running state never saw, and the next create → bind
        // would answer EADDRINUSE. stop() is only safe after start() touched
        // the thread/socket, hence the NeverTried guard rather than a bare call.
        if (runState == RunState.NeverTried) return
        runState = RunState.FailedStart
        runCatching { stop() }
            .also { sseStatusStream.close() }
            .also {
                // The socket release above cannot reach a viewer parked on
                // an empty queue (no write is ever attempted, so the handler
                // thread only wakes on the stale reap — never, with the reap
                // off): end the HTTP viewer streams here so a replace frees
                // them, their slots and their monitor entries at once.
                mjpegPump.closeAll()
                tsPump.closeAll()
            }
            .onSuccess {
                // Clear only after the socket release succeeded: a throwing
                // stop must stay retryable, or the port leaks until the
                // process dies.
                runState = RunState.NeverTried
                // Sessions live in the manager-owned WebAuthGate — they survive
                // a server recreation (e.g. a port change) by design.
                Log.d(TAG, "Streaming server stopped")
            }
            .onFailure { Log.w(TAG, "Server stop failed", it) }
    }

    companion object {
        private const val TAG = "StreamingServer"
        const val BOUNDARY_MARKER = "LensCastBoundary"
        private const val MAX_BODY_BYTES = 1L * 1024 * 1024
        /** SOAP 1.2 over HTTP — the ONVIF transport's mandated content type. */
        private const val ONVIF_CONTENT_TYPE = "application/soap+xml; charset=utf-8"
        /** Bounded wait for a suspend handler so one slow route can't wedge the NanoHTTPD pool. */
        private const val API_DISPATCH_TIMEOUT_MS = 10_000L

        /**
         * The `/stream` and `/stream.ts` viewer demands' bound: the start ladder's camera
         * attach dispatches to Main with its own 2 s cap, so this only needs
         * to cover a queue of those — long enough for a legitimate cold
         * start, short enough that a wedged start answers 503, not a hang.
         */
        private const val WEB_DEMAND_TIMEOUT_MS = 10_000L

        /**
         * The credential-body cap for the login route: the JSON login body is
         * two short strings, so 64 KiB is orders of magnitude above any real
         * request while keeping an attacker's allocation bounded.
         */
        private const val LOGIN_BODY_MAX_BYTES = 64L * 1024

        /** The WHEP offer route (the id-suffixed DELETE shares the prefix). */
        private const val WHEP_OFFER_PATH = com.raulshma.lenscast.streaming.whep.WhepServer.OFFER_PATH

        /** SDP bodies ride this content type, request and response. */
        private const val SDP_CONTENT_TYPE = "application/sdp"

        /** A DELETE-body session id is 32 hex characters — the cap is generous. */
        private const val SESSION_ID_BODY_MAX_BYTES = 256L
    }
}
