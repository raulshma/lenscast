package com.raulshma.lenscast.streaming

import com.raulshma.lenscast.core.NetworkQualityMonitor
import com.raulshma.lenscast.core.StreamAuthCrypto
import com.raulshma.lenscast.streaming.onvif.OnvifServer
import com.raulshma.lenscast.streaming.web.ApiMethod
import com.raulshma.lenscast.streaming.web.ApiRequest
import com.raulshma.lenscast.streaming.web.ApiResponse
import com.raulshma.lenscast.streaming.web.ApiRouter
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.Socket
import java.net.URL
import java.nio.charset.StandardCharsets

/**
 * Embedded-server smoke pass over the real [StreamingServer]: a NanoHTTPD
 * instance on an ephemeral loopback port with a mocked [WebApiStack] behind
 * the router seam, hit with real HTTP. Pins the four transport contracts the
 * pure tests can't see: the router dispatch translation (200 JSON + the
 * security headers), the auth gate's 401 in front of every /api route, the
 * login route's cookie contract end to end, the 64 KiB login-body 413, and
 * the SSE gzip exclusion that keeps the dashboard's EventSource alive.
 *
 * **Not coverable here:** the SSE client cap's 503 (four concurrently
 * half-open sockets + a fifth — the cap itself is pinned at the pump level in
 * [SseClientPumpTest]) and MJPEG/media egress (device-only frame sources).
 */
class StreamingServerEmbeddedTest {

    private val context: android.content.Context = mockk()
    private val router: ApiRouter = mockk()
    private val statusHandler: com.raulshma.lenscast.streaming.web.StatusWebHandler = mockk()
    private val streamHandler: com.raulshma.lenscast.streaming.web.StreamWebHandler = mockk()
    private val auditLog: com.raulshma.lenscast.streaming.web.AuditLog = mockk(relaxed = true)
    private val authGate = WebAuthGate()
    private val webApi: WebApiStack = mockk()
    private val networkQualityMonitor: NetworkQualityMonitor = mockk(relaxed = true)

    private lateinit var server: StreamingServer
    private var port = 0

    /** One real server on an ephemeral port behind the mocked stack — the bind-host cases build their own. */
    private fun newServer(bindHost: String = ServerBindPolicy.ALL_HOST): StreamingServer = StreamingServer(
        port = 0,
        context = context,
        audioStreamingManager = mockk(relaxed = true),
        webApi = webApi,
        networkQualityMonitor = networkQualityMonitor,
        webAuthGate = authGate,
        encodedStreamActive = { false },
        bindHost = bindHost,
        onvifServer = mockk(relaxed = true),
        whepServer = null,
    )

    @Before
    fun setUp() {
        every { webApi.router } returns router
        every { webApi.status } returns statusHandler
        every { webApi.stream } returns streamHandler
        every { webApi.gallery } returns mockk()
        every { webApi.capture } returns mockk()
        every { webApi.detectionEvents } returns mockk()
        every { webApi.auditLog } returns auditLog
        // The dashboard-demand gate (light-sensor sampling follows live
        // dashboards) — StreamingServer forwards the SSE client-count pulses.
        every { webApi.onDashboardClientsChanged } returns {}
        server = newServer()
        server.start(5_000, true)
        port = server.listeningPort
        assertTrue(port > 0)
        coEvery { router.dispatch(any()) } returns ApiResponse.ok("""{"streaming":true}""")
    }

    @After
    fun tearDown() {
        server.stop()
    }

    // ── helpers ──

    private class HttpReply(val status: Int, val headers: Map<String, List<String>>, val body: ByteArray) {
        val bodyText: String get() = String(body, StandardCharsets.UTF_8)
        fun header(name: String): String? = headers.entries
            .firstOrNull { it.key.equals(name, ignoreCase = true) }?.value?.firstOrNull()
    }

    private fun exchange(
        method: String,
        path: String,
        body: ByteArray? = null,
        headers: Map<String, String> = emptyMap(),
    ): HttpReply {
        val conn = URL("http://127.0.0.1:$port$path").openConnection() as HttpURLConnection
        conn.requestMethod = method
        conn.connectTimeout = 5_000
        conn.readTimeout = 5_000
        headers.forEach { (name, value) -> conn.setRequestProperty(name, value) }
        if (body != null) {
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.outputStream.use { it.write(body) }
        }
        val reply = try {
            val out = ByteArrayOutputStream()
            conn.inputStream.use { it.copyTo(out) }
            HttpReply(conn.responseCode, conn.headerFields, out.toByteArray())
        } catch (e: java.io.IOException) {
            // Non-2xx answers surface as IOException on the input stream.
            val out = ByteArrayOutputStream()
            conn.errorStream?.use { it.copyTo(out) }
            HttpReply(conn.responseCode, conn.headerFields, out.toByteArray())
        }
        conn.disconnect()
        return reply
    }

    private fun armAuth() {
        authGate.setCredentials("admin", StreamAuthCrypto.hashPassword("s3cret-pw"))
    }

    /** One full login over HTTP; returns the session cookie header value. */
    private fun login(password: String): HttpReply =
        exchange(
            "POST",
            "/api/auth/login",
            body = """{"username":"admin","password":"$password"}""".toByteArray(),
        )

    // ── bind host (issue #44) ──

    @Test
    fun `loopback bind serves http on 127 dot 0 dot 0 dot 1`() {
        val loopbackServer = newServer(bindHost = "127.0.0.1")
        try {
            assertTrue(loopbackServer.startServer())
            val boundPort = loopbackServer.listeningPort
            assertTrue(boundPort > 0)
            val conn = URL("http://127.0.0.1:$boundPort/api/status").openConnection() as HttpURLConnection
            conn.connectTimeout = 5_000
            conn.readTimeout = 5_000
            assertEquals(200, conn.responseCode)
            conn.disconnect()
        } finally {
            loopbackServer.stopServer()
        }
    }

    @Test
    fun `an unassigned bind address fails the start instead of widening to all interfaces`() {
        // 203.0.113.0/24 is TEST-NET-3: documentation range, never assigned
        // to an interface, so the bind must refuse — the FailedStart state
        // (and stopServer's release discipline), never a wildcard fallback.
        val refusedServer = newServer(bindHost = "203.0.113.9")
        assertFalse(refusedServer.startServer())
        refusedServer.stopServer()
    }

    // ── router dispatch translation ──

    @Test
    fun `api status dispatches through the router seam and answers 200 JSON with security headers`() {
        val reply = exchange("GET", "/api/status")
        assertEquals(200, reply.status)
        assertEquals("""{"streaming":true}""", reply.bodyText)
        assertEquals("application/json", reply.header("Content-Type")?.substringBefore(";"))
        assertEquals("nosniff", reply.header("X-Content-Type-Options"))
        assertEquals("DENY", reply.header("X-Frame-Options"))
        assertNotNull(reply.header("Content-Security-Policy"))
        // The dispatch the transport made: auth-off callers speak as ADMIN,
        // and the request carries its peer address — the field the session
        // roster and the audit log name the requester by (issue #41).
        coVerify(exactly = 1) {
            router.dispatch(
                ApiRequest(
                    method = ApiMethod.GET,
                    path = "/api/status",
                    remoteIp = "127.0.0.1",
                    // Auth-off requests ride the session lane in the audit actor fields.
                    actorKind = "session",
                    actorRole = "admin",
                ),
            )
        }
    }

    // ── auth gate in front of /api ──

    @Test
    fun `armed auth answers 401 for a cookieless api request before the router is reached`() {
        armAuth()
        val reply = exchange("GET", "/api/status")
        assertEquals(401, reply.status)
        coVerify(exactly = 0) { router.dispatch(any()) }
    }

    @Test
    fun `login round trip wrong password 401 then right password 200 with a session cookie that passes the gate`() {
        armAuth()
        assertEquals(401, login("wrong-pw").status)

        val ok = login("s3cret-pw")
        assertEquals(200, ok.status)
        assertTrue(ok.bodyText.contains(""""success":true"""))
        val setCookie = ok.header("Set-Cookie")
        assertNotNull(setCookie)
        assertTrue(setCookie!!.startsWith("${WebAuthGate.COOKIE_NAME}="))
        assertTrue(setCookie.contains("HttpOnly"))

        val token = setCookie.substringBefore(";").substringAfter("=")
        val reply = exchange(
            "GET",
            "/api/status",
            headers = mapOf("Cookie" to "${WebAuthGate.COOKIE_NAME}=$token"),
        )
        assertEquals("the session cookie must clear the gate", 200, reply.status)
        assertEquals("""{"streaming":true}""", reply.bodyText)
    }

    // ── request-body cap ──

    @Test
    fun `login body beyond the 64 KiB cap answers 413 without reaching the credential check`() {
        armAuth()
        val oversized = """{"username":"admin","password":"""" +
            "x".repeat(64 * 1024 + 1) +
            """"}"""
        val reply = exchange("POST", "/api/auth/login", body = oversized.toByteArray())
        assertEquals(413, reply.status)
        assertTrue(reply.bodyText.contains("Request body too large"))
        coVerify(exactly = 0) { router.dispatch(any()) }
    }

    // ── SSE gzip exclusion ──

    @Test
    fun `the sse status channel answers uncompressed while finite json keeps the default gzip`() {
        coEvery { statusHandler.get() } returns """{"tick":1}"""

        val sse = rawHeadersFor("GET", "/api/events")
        assertTrue(sse.statusLine.contains(" 200 "))
        assertTrue(
            "the SSE channel must answer as text/event-stream",
            sse.headers.entries.any { it.key.equals("Content-Type", true) && it.value.first().startsWith("text/event-stream") },
        )
        assertNull(
            "NanoHTTPD's gzip deflater buffers SSE frames — the exclusion is the dashboard fix",
            sse.header("Content-Encoding"),
        )

        val json = rawHeadersFor("GET", "/api/status", acceptEncoding = "gzip")
        assertEquals("finite JSON keeps NanoHTTPD's default compression", "gzip", json.header("Content-Encoding"))
    }

    @Test
    fun `live ts viewers answer uncompressed even when gzip is accepted`() {
        // /stream.ts carries already-compressed H.264/AAC over an endless
        // chunked body; keep it identity-encoded even when a client sends
        // Accept-Encoding: gzip (matching StreamingServer.useGzipWhenAccepted).
        coEvery { streamHandler.ensureWebLive() } returns true

        val ts = rawHeadersFor("GET", "/stream.ts", acceptEncoding = "gzip")

        assertTrue(ts.statusLine.contains(" 200 "))
        assertNull(
            "the TS stream must answer identity-encoded",
            ts.header("Content-Encoding"),
        )
    }

    // ── /stream viewer demand ──

    @Test
    fun `a stream viewer whose demand start fails answers 503 instead of hanging`() {
        coEvery { streamHandler.ensureWebLive() } returns false

        val reply = exchange("GET", "/stream")

        assertEquals(503, reply.status)
        assertEquals("Web streaming unavailable", reply.bodyText)
        coVerify(exactly = 1) { streamHandler.ensureWebLive() }
    }

    @Test
    fun `a disabled web output answers 503 before any demand start is attempted`() {
        server.setWebStreamingEnabled(false)

        val reply = exchange("GET", "/stream")

        assertEquals(503, reply.status)
        assertTrue(reply.bodyText.contains("disabled"))
        coVerify(exactly = 0) { streamHandler.ensureWebLive() }
    }

    @Test
    fun `a ts viewer whose demand start fails answers 503 instead of hanging`() {
        coEvery { streamHandler.ensureWebLive() } returns false

        val reply = exchange("GET", "/stream.ts")

        assertEquals(503, reply.status)
        assertEquals("Web streaming unavailable", reply.bodyText)
        coVerify(exactly = 1) { streamHandler.ensureWebLive() }
        assertEquals(0, server.tsStreamClientCount())
    }

    @Test
    fun `a disabled web output answers 503 to a ts viewer before any demand start is attempted`() {
        server.setWebStreamingEnabled(false)

        val reply = exchange("GET", "/stream.ts")

        assertEquals(503, reply.status)
        assertTrue(reply.bodyText.contains("disabled"))
        coVerify(exactly = 0) { streamHandler.ensureWebLive() }
        assertEquals(0, server.tsStreamClientCount())
    }

    // ── /stream.ts viewer kick dispatch ──

    /**
     * Opens a `/stream.ts` viewer over a real socket and waits for its
     * `ts_N` id; the socket stays open (the caller closes it).
     */
    private fun connectTsViewer(reuseConnection: Boolean = false): Pair<Socket, String> {
        val socket = Socket("127.0.0.1", port)
        socket.soTimeout = 5_000
        if (reuseConnection) {
            val status = "GET /api/status HTTP/1.1\r\nHost: 127.0.0.1:$port\r\n\r\n"
            socket.getOutputStream().write(status.toByteArray(StandardCharsets.US_ASCII))
            val reader = socket.getInputStream().bufferedReader(StandardCharsets.US_ASCII)
            assertTrue(reader.readLine().contains(" 200 "))
            val headers = generateSequence { reader.readLine() }.takeWhile { it.isNotEmpty() }.toList()
            val length = headers.first { it.startsWith("Content-Length:", ignoreCase = true) }
                .substringAfter(':').trim().toInt()
            repeat(length) { assertTrue(reader.read() >= 0) }
        }
        val request = "GET /stream.ts HTTP/1.1\r\nHost: 127.0.0.1:$port\r\nConnection: close\r\n\r\n"
        socket.getOutputStream().write(request.toByteArray(StandardCharsets.US_ASCII))
        socket.getOutputStream().flush()

        // Read the response head; the chunked body then streams live.
        val head = StringBuilder()
        val input = socket.getInputStream()
        while (!head.endsWith("\r\n\r\n")) {
            val b = input.read()
            assertTrue("response head never completed", b >= 0)
            head.append(b.toChar())
        }
        assertTrue(head.toString().contains(" 200 "))

        var tsId: String? = null
        val deadline = System.currentTimeMillis() + 5_000
        while (tsId == null && System.currentTimeMillis() < deadline) {
            tsId = server.httpClientIds().firstOrNull { it.startsWith("ts_") }
            if (tsId == null) Thread.sleep(25)
        }
        assertNotNull("the TS viewer registered with the server", tsId)
        return socket to tsId!!
    }

    @Test
    fun `a kick resets the socket even after a previous keep-alive request`() {
        coEvery { streamHandler.ensureWebLive() } returns true
        val (socket, id) = connectTsViewer(reuseConnection = true)
        socket.use {
            assertTrue(server.kickHttpClient(id))
            org.junit.Assert.assertThrows(java.net.SocketException::class.java) {
                socket.getInputStream().read()
            }
        }
    }

    @Test
    fun `a ts viewer is kicked by its ts id through the server dispatch`() {
        // The kick path is prefix-dispatched in the server (ts_ → TS pump,
        // anything else → MJPEG pump): only an end-to-end pass over a real
        // socket proves a ts_N id lands on the TS pump and terminates the
        // viewer (the pumps' own kick semantics are pinned at pump level).
        coEvery { streamHandler.ensureWebLive() } returns true

        val (socket, tsId) = connectTsViewer()
        socket.use {
            val input = socket.getInputStream()

            assertTrue("kick by ts id routes to the TS pump", server.kickHttpClient(tsId))

            val dropDeadline = System.currentTimeMillis() + 5_000
            while (server.tsStreamClientCount() != 0 && System.currentTimeMillis() < dropDeadline) {
                Thread.sleep(25)
            }
            assertEquals(0, server.tsStreamClientCount())

            // The abortive socket close ends the viewer's body: EOF or RST.
            val terminated = try {
                input.read() == -1
            } catch (_: java.io.IOException) {
                true
            }
            assertTrue("the kicked viewer's socket terminated", terminated)
        }
    }

    @Test
    fun `stopping the server ends a connected ts viewer at once`() {
        // The socket release cannot reach a viewer parked on an empty queue
        // (no write is attempted, so the handler thread only wakes on the
        // stale reap — never, with the reap off): stopServer must end the
        // pump streams itself, or the viewer's slot and monitor entry
        // outlive the server.
        coEvery { streamHandler.ensureWebLive() } returns true
        // The production start path: the fixture's bare start() leaves the
        // run-state gate stopServer reads at NeverTried.
        server.stop()
        server = newServer()
        assertTrue(server.startServer())
        port = server.listeningPort

        val (socket, tsId) = connectTsViewer()
        socket.use {
            server.stopServer()

            assertEquals("the viewer ended with the server", 0, server.tsStreamClientCount())
            assertTrue(server.httpClientIds().none { it == tsId })
            verify { networkQualityMonitor.unregisterClient(tsId) }
        }
    }

    @Test
    fun `onvif dispatch resolves the composed instance at request time`() {
        // The constructor default used to capture OnvifServer.shared once, at
        // construction: a server built before MainApplication's lazy compose
        // ran kept the pre-composition fallback for its whole lifetime
        // (firmware "unknown", enabled always true — the HTTP surface answered
        // while the toggle was off and never saw the composed device's
        // metadata). Dispatch must resolve the composed instance per request.
        // Composing here leaves a fake as the process default for the rest of
        // the JVM run; no other test resolves shared (every other server
        // injects its own instance), so the pollution is inert.
        val lateServer = StreamingServer(
            port = 0,
            context = context,
            audioStreamingManager = mockk(relaxed = true),
            webApi = webApi,
            networkQualityMonitor = networkQualityMonitor,
            webAuthGate = authGate,
            encodedStreamActive = { false },
            bindHost = ServerBindPolicy.ALL_HOST,
            whepServer = null,
        )
        fun fake(enabled: Boolean, firmware: String) = OnvifServer(
            ipAddress = { "127.0.0.1" },
            rtspPort = { 8554 },
            webPort = { 8080 },
            audioEnabled = { true },
            enabled = { enabled },
            firmwareVersion = firmware,
            serialNumber = "composed-serial",
            model = "ComposedModel",
        )
        fun soapInfo(serverPort: Int): String {
            val conn = URL("http://127.0.0.1:$serverPort/onvif/device_service")
                .openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.connectTimeout = 5_000
            conn.readTimeout = 5_000
            conn.setRequestProperty("Content-Type", "application/soap+xml")
            conn.doOutput = true
            val body = """<?xml version="1.0"?><s:Envelope xmlns:s="http://www.w3.org/2003/05/soap-envelope" xmlns:tds="http://www.onvif.org/ver10/device/wsdl"><s:Body><tds:GetDeviceInformation/></s:Body></s:Envelope>"""
            conn.outputStream.use { it.write(body.toByteArray(StandardCharsets.UTF_8)) }
            return conn.inputStream.readBytes().toString(StandardCharsets.UTF_8)
        }
        OnvifServer.compose(fake(enabled = false, firmware = "first-fw"))
        lateServer.start(5_000, true)
        try {
            val latePort = lateServer.listeningPort
            assertTrue(latePort > 0)
            // The composed instance's toggle wins, not the captured fallback's.
            assertTrue(soapInfo(latePort).contains("The device service is disabled"))
            // Re-composition after construction takes effect too.
            OnvifServer.compose(fake(enabled = true, firmware = "second-fw"))
            val second = soapInfo(latePort)
            assertTrue(second.contains("<tt:FirmwareVersion>second-fw</tt:FirmwareVersion>"))
            assertTrue(second.contains("<tt:Model>ComposedModel</tt:Model>"))
        } finally {
            lateServer.stop()
        }
    }

    /** Raw-socket GET that reads only the response head — the SSE body never ends. */
    private fun rawHeadersFor(method: String, path: String, acceptEncoding: String? = null): RawHead {
        Socket("127.0.0.1", port).use { socket ->
            socket.soTimeout = 5_000
            val request = buildString {
                append("$method $path HTTP/1.1\r\n")
                append("Host: 127.0.0.1:$port\r\n")
                if (acceptEncoding != null) append("Accept-Encoding: $acceptEncoding\r\n")
                append("Connection: close\r\n")
                append("\r\n")
            }
            socket.getOutputStream().write(request.toByteArray(Charsets.US_ASCII))
            socket.getOutputStream().flush()

            val raw = ByteArray(4 * 1024)
            var count = 0
            val input = socket.getInputStream()
            val deadline = System.currentTimeMillis() + 5_000
            // Read until the header/body separator or the deadline — enough
            // bytes arrive for the head on the first TCP segment.
            while (count < raw.size && System.currentTimeMillis() < deadline) {
                val n = input.read(raw, count, raw.size - count)
                if (n < 0) break
                count += n
                if (String(raw, 0, count, StandardCharsets.US_ASCII).contains("\r\n\r\n")) break
            }
            val head = String(raw, 0, count, StandardCharsets.US_ASCII)
            val separator = head.indexOf("\r\n\r\n")
            val headerBlock = if (separator >= 0) head.substring(0, separator) else head
            val lines = headerBlock.split("\r\n")
            val headers = mutableMapOf<String, MutableList<String>>()
            lines.drop(1).forEach { line ->
                val split = line.indexOf(':')
                if (split > 0) {
                    headers.getOrPut(line.substring(0, split).trim()) { mutableListOf() }
                        .add(line.substring(split + 1).trim())
                }
            }
            return RawHead(statusLine = lines.first(), headers = headers)
        }
    }

    private class RawHead(val statusLine: String, val headers: Map<String, List<String>>) {
        fun header(name: String): String? = headers.entries
            .firstOrNull { it.key.equals(name, ignoreCase = true) }?.value?.firstOrNull()
    }
}
