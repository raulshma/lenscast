package com.raulshma.lenscast.streaming.rtsp

import com.raulshma.lenscast.core.StreamAuthCrypto
import com.raulshma.lenscast.core.StreamDefaults
import com.raulshma.lenscast.streaming.EncodedSource
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.BufferedReader
import java.io.Closeable
import java.io.DataInputStream
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger

/**
 * Loopback integration pin on the real [RtspServer] session wiring — the
 * socket-level counterpart to the pure seams (RtspSessionProtocol,
 * SdpBuilder, RtspSubStreamState), which cannot see wrong-field wiring
 * inside the server (health counters swapped, main/sub parameter sets
 * crossed, SETUP channels defaulted instead of echoed, describe()'s
 * remote address/transport crossed).
 *
 * Plain JVM on purpose: the server's only Android reaches are Log and
 * SystemClock, and unitTests.returnDefaultValues turns those into no-ops
 * (the RtmpPublisherTest precedent). The port is probed free rather than
 * passed as 0 because the constructor port is the one Content-Base
 * advertises and the server exposes no bound-port accessor; a failed bind
 * retries with a fresh probe instead of flaking. All client reads carry
 * socket timeouts and every server/client closes in finally.
 */
class RtspServerLoopbackTest {

    // ── fake encoded source: every parameter set a distinct byte pattern ──

    private val mainSps = byteArrayOf(0x67, 0x42, 0xC0.toByte(), 0x1F, 0x11, 0x22, 0x33)
    private val mainPps = byteArrayOf(0x68, 0xCE.toByte(), 0x38.toByte(), 0x44)
    private val subSps = byteArrayOf(0x67, 0x4D, 0x40, 0x1E, 0x55, 0x66)
    private val subPps = byteArrayOf(0x68, 0xEE.toByte(), 0x3C.toByte(), 0x77)

    private class FakeEncodedSource(
        override val sps: ByteArray,
        override val pps: ByteArray,
        override val subSps: ByteArray,
        override val subPps: ByteArray,
    ) : EncodedSource {
        override val vps: ByteArray? = null
        override val videoCodec: RtspVideoCodec = RtspVideoCodec.H264
        override val audioSpecificConfig: ByteArray = byteArrayOf(0x12, 0x10)
        val unavailableReads = AtomicInteger(0)
        override fun videoParameters(sub: Boolean): EncodedSource.VideoParameters? {
            if (!sub && unavailableReads.getAndDecrement() > 0) return null
            return super<EncodedSource>.videoParameters(sub)
        }
        val keyFrameRequests = AtomicInteger(0)
        val subKeyFrameRequests = AtomicInteger(0)

        override fun requestKeyFrame() {
            keyFrameRequests.incrementAndGet()
        }

        override fun requestSubKeyFrame() {
            subKeyFrameRequests.incrementAndGet()
        }
    }

    private fun fakeSource() = FakeEncodedSource(mainSps, mainPps, subSps, subPps)

    private fun keyframeAu(): List<EncodedNalUnit> =
        listOf(EncodedNalUnit(byteArrayOf(0x65, 0x01, 0x02, 0x03), isKeyFrame = true))

    // ── raw-socket RTSP client ──

    private data class Response(val statusLine: String, val headers: Map<String, String>, val body: String) {
        val ok: Boolean get() = statusLine.contains(" 200 ")

        fun header(name: String): String? = headers[name.lowercase()]

        fun sessionId(): String? = header("session")?.substringBefore(';')?.trim()
    }

    private class RawRtspClient(private val port: Int) : Closeable {
        private val socket = Socket()
        private val reader: BufferedReader
        private var cseq = 1
        private var closed = false

        val localPort: Int get() = socket.localPort

        init {
            socket.connect(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 5_000)
            socket.soTimeout = 5_000
            socket.tcpNoDelay = true
            reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.US_ASCII))
        }

        fun request(method: String, uri: String, headers: Map<String, String> = emptyMap()): Response =
            requestAtCSeq(method, uri, cseq, headers)

        /**
         * One request at an explicit CSeq (the post-401 same-CSeq retry spelling
         * some clients use); the auto counter resumes at [cseqValue] + 1.
         */
        fun requestAtCSeq(
            method: String,
            uri: String,
            cseqValue: Int,
            headers: Map<String, String> = emptyMap(),
        ): Response {
            val request = buildString {
                append("$method $uri RTSP/1.0\r\n")
                append("CSeq: $cseqValue\r\n")
                headers.forEach { (name, value) -> append("$name: $value\r\n") }
                append("\r\n")
            }
            cseq = cseqValue + 1
            socket.getOutputStream().write(request.toByteArray(Charsets.US_ASCII))
            socket.getOutputStream().flush()
            return readResponse()
        }

        private fun readResponse(): Response {
            val statusLine = reader.readLine()
                ?: throw AssertionError("server closed the connection without a response")
            val headers = mutableMapOf<String, String>()
            while (true) {
                val line = reader.readLine() ?: throw AssertionError("EOF inside response headers: $statusLine")
                if (line.isEmpty()) break
                val split = line.indexOf(':')
                if (split > 0) headers[line.substring(0, split).lowercase()] = line.substring(split + 1).trim()
            }
            val length = headers["content-length"]?.toIntOrNull() ?: 0
            val body = CharArray(length)
            var read = 0
            while (read < length) {
                val n = reader.read(body, read, length - read)
                if (n < 0) throw AssertionError("EOF inside response body: $statusLine")
                read += n
            }
            return Response(statusLine, headers, String(body))
        }

        // Called only after both PLAY responses have been read and the test starts feeding AUs.
        fun readFrame(channel: Int): ByteArray {
            val input = DataInputStream(socket.getInputStream())
            assertEquals('$'.code, input.readUnsignedByte())
            assertEquals(channel, input.readUnsignedByte())
            return ByteArray(input.readUnsignedShort()).also { input.readFully(it) }
        }

        override fun close() {
            if (closed) return
            closed = true
            try {
                socket.close()
            } catch (_: Exception) {
            }
        }
    }

    // ── harness ──

    private fun freePort(): Int = ServerSocket().use { probe ->
        probe.bind(InetSocketAddress(InetAddress.getLoopbackAddress(), 0))
        probe.localPort
    }

    /** Starts a server on a probed-free port; a lost probe race retries instead of flaking. */
    private fun startServer(
        source: FakeEncodedSource,
        subActive: Boolean = true,
        auth: RtspAuthSpec? = null,
        audioEnabled: Boolean = false,
    ): Pair<RtspServer, Int> {
        repeat(5) {
            val port = freePort()
            val server = RtspServer(
                port = port,
                encodedSource = source,
                subStreamActive = { subActive },
            )
            if (server.start(
                    RtspConfig(
                        videoBitrate = StreamDefaults.RTSP_VIDEO_BITRATE,
                        audioEnabled = audioEnabled,
                        auth = auth,
                    ),
                )
            ) {
                return server to port
            }
            server.stop()
        }
        fail("RtspServer never bound a probed port (loopback/:: bind unavailable?)")
        error("unreachable")
    }

    private fun streamUrl(port: Int) = "rtsp://127.0.0.1:$port/stream"

    private fun await(description: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + 5_000_000_000L
        while (System.nanoTime() < deadline) {
            if (condition()) return
            Thread.sleep(10)
        }
        fail("timed out waiting for: $description")
    }

    private fun b64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)

    // ── health: accepted vs dropped ──

    @Test(timeout = 30_000)
    fun `health distinguishes accepted from dropped frames before and after start`() {
        // The shared startServer helper's retry-probe (5 attempts) instead
        // of a single-shot freePort(): the probe race that makes other
        // tests retry would flake this one's lone bind the same way. The
        // helper returns a started server; stop it so the not-running
        // phase below runs on the same instance (a subsequent start()
        // re-binds and zeroes both counters, which is itself asserted).
        val (server, _) = startServer(fakeSource())
        try {
            server.stop()
            // Not running: feeds drop, nothing accepts.
            server.feedVideo(keyframeAu())
            server.feedVideo(keyframeAu())
            var health = server.health()
            assertEquals(0L, health.acceptedFrames)
            assertEquals(2L, health.droppedFrames)
            assertFalse(health.healthy)

            // start() zeroes both counters.
            assertTrue(server.start(RtspConfig(videoBitrate = StreamDefaults.RTSP_VIDEO_BITRATE, audioEnabled = false)))
            health = server.health()
            assertEquals(0L, health.acceptedFrames)
            assertEquals(0L, health.droppedFrames)
            assertTrue(health.healthy)

            // Running: feeds accept synchronously; an empty AU never counts.
            server.feedVideo(keyframeAu())
            server.feedVideo(keyframeAu())
            server.feedVideo(keyframeAu())
            server.feedVideo(emptyList())
            health = server.health()
            assertEquals(3L, health.acceptedFrames)
            assertEquals(0L, health.droppedFrames)

            // Stopped again: feeds drop, the accepted tally stands.
            server.stop()
            server.feedVideo(keyframeAu())
            server.feedVideo(keyframeAu())
            health = server.health()
            assertEquals(3L, health.acceptedFrames)
            assertEquals(2L, health.droppedFrames)
            assertFalse(health.healthy)
        } finally {
            server.stop()
        }
    }

    // ── health: playing vs total ──

    @Test(timeout = 30_000)
    fun `health distinguishes playing from total clients across setup play and teardown`() {
        val source = fakeSource()
        val (server, port) = startServer(source)
        // Clients are constructed inside the try and registered in vars the
        // finally closes, so a connect throw leaks neither the server nor
        // an already-constructed peer client.
        var playerOrNull: RawRtspClient? = null
        var bystanderOrNull: RawRtspClient? = null
        try {
            val player = RawRtspClient(port).also { playerOrNull = it }
            val bystander = RawRtspClient(port).also { bystanderOrNull = it }
            // Both connected (OPTIONS proves the accept registered them), neither playing.
            assertTrue(player.request("OPTIONS", streamUrl(port)).ok)
            assertTrue(bystander.request("OPTIONS", streamUrl(port)).ok)
            await("two registered clients") { server.health().totalClients == 2 }
            var health = server.health()
            assertEquals(2, health.totalClients)
            assertEquals(0, health.playingClients)

            // SETUP alone is not playing.
            val setup = player.request(
                "SETUP", "${streamUrl(port)}/trackID=0",
                mapOf("Transport" to "RTP/AVP/TCP;unicast;interleaved=0-1"),
            )
            assertTrue(setup.statusLine, setup.ok)
            val session = setup.sessionId()
            assertFalse(session.isNullOrBlank())
            health = server.health()
            assertEquals(2, health.totalClients)
            assertEquals(0, health.playingClients)

            // PLAY flips only this client: playing=1 while total=2.
            val play = player.request("PLAY", streamUrl(port), mapOf("Session" to session!!))
            assertTrue(play.statusLine, play.ok)
            await("one playing client") { server.health().playingClients == 1 }
            health = server.health()
            assertEquals(2, health.totalClients)
            assertEquals(1, health.playingClients)
            assertTrue("PLAY must request a keyframe", source.keyFrameRequests.get() >= 1)

            // TEARDOWN drops to INIT but the connection stays registered.
            val teardown = player.request("TEARDOWN", streamUrl(port), mapOf("Session" to session))
            assertTrue(teardown.statusLine, teardown.ok)
            await("no playing clients after teardown") { server.health().playingClients == 0 }
            health = server.health()
            assertEquals(2, health.totalClients)
            assertEquals(0, health.playingClients)
        } finally {
            bystanderOrNull?.close()
            playerOrNull?.close()
            server.stop()
        }
    }

    // ── clients(): remoteAddress vs transport ──

    @Test(timeout = 30_000)
    fun `client describe distinguishes remote address from transport across setup and play`() {
        val (server, port) = startServer(fakeSource())
        var clientOrNull: RawRtspClient? = null
        try {
            val client = RawRtspClient(port).also { clientOrNull = it }
            assertTrue(client.request("OPTIONS", streamUrl(port)).ok)
            await("one described client") { server.clients().size == 1 }
            val before = server.clients().single()
            // The remote address is this socket's peer — loopback host + the
            // client's own ephemeral port — never the transport string.
            assertTrue(before.remoteAddress, before.remoteAddress.endsWith(":${client.localPort}"))
            assertTrue(before.remoteAddress, before.remoteAddress.contains("127.0.0.1"))
            assertNotEquals(before.remoteAddress, before.transport)
            assertEquals("TCP", before.transport) // nothing SETUP yet
            assertEquals(emptyList<String>(), before.media)
            assertFalse(before.playing)

            val setup = client.request(
                "SETUP", "${streamUrl(port)}/trackID=0",
                mapOf("Transport" to "RTP/AVP/TCP;unicast;interleaved=0-1"),
            )
            assertTrue(setup.ok)
            // The session fields are set before the SETUP response is sent
            // (RtspServer's setup handler), so this await is formally
            // race-free rather than relying on that ordering informally.
            await("described client reports setup media and transport") {
                server.clients().singleOrNull()?.let { described ->
                    described.remoteAddress == before.remoteAddress &&
                        described.transport == "RTP/AVP/TCP;interleaved" &&
                        described.media == listOf("video") &&
                        !described.playing
                } == true
            }
            val afterSetup = server.clients().single()
            assertEquals(before.remoteAddress, afterSetup.remoteAddress)
            assertEquals("RTP/AVP/TCP;interleaved", afterSetup.transport)
            assertEquals(listOf("video"), afterSetup.media)
            assertFalse(afterSetup.playing)

            val play = client.request(
                "PLAY", streamUrl(port),
                mapOf("Session" to setup.sessionId()!!),
            )
            assertTrue(play.ok)
            await("described client reports playing") { server.clients().single().playing }
            val afterPlay = server.clients().single()
            assertEquals(before.remoteAddress, afterPlay.remoteAddress)
            assertEquals("RTP/AVP/TCP;interleaved", afterPlay.transport)
            assertEquals(listOf("video"), afterPlay.media)
            assertTrue(afterPlay.playing)
        } finally {
            clientOrNull?.close()
            server.stop()
        }
    }

    // ── DESCRIBE SDP inputs: main vs sub parameter sets ──

    @Test(timeout = 30_000)
    fun `describe waits for parameters or returns temporary failure and leaves sub independent`() {
        val source = fakeSource()
        val (server, port) = startServer(source)
        try {
            RawRtspClient(port).use { client ->
                source.unavailableReads.set(100)
                val pending = client.request("DESCRIBE", streamUrl(port))
                assertTrue(pending.statusLine, pending.statusLine.contains(" 503 "))
                assertEquals("1", pending.header("retry-after"))
                assertTrue(client.request("DESCRIBE", "rtsp://127.0.0.1:$port/sub").ok)
                source.unavailableReads.set(2)
                val ready = client.request("DESCRIBE", streamUrl(port))
                assertTrue(ready.ok)
                assertTrue(ready.body.contains(b64(mainSps)))
            }
        } finally {
            server.stop()
        }
    }

    @Test(timeout = 30_000)
    fun `describe advertises the main then sub parameter sets from the right source fields`() {
        val (server, port) = startServer(fakeSource(), subActive = true)
        var clientOrNull: RawRtspClient? = null
        try {
            val client = RawRtspClient(port).also { clientOrNull = it }
            val main = client.request("DESCRIBE", streamUrl(port))
            assertTrue(main.statusLine, main.ok)
            assertEquals("application/sdp", main.header("content-type"))
            assertTrue(main.header("content-base") ?: "", main.header("content-base")!!.endsWith("/stream/"))
            // SPS first, PPS second — exact substring plus a decode check, so
            // either a swap or a main/sub cross changes the bytes.
            val expectedMain = "sprop-parameter-sets=${b64(mainSps)},${b64(mainPps)}"
            assertTrue("main sprop missing from:\n${main.body}", main.body.contains(expectedMain))
            val mainPair = main.body.substringAfter("sprop-parameter-sets=").substringBefore("\r\n").split(',')
            assertEquals(2, mainPair.size)
            assertArrayEquals(mainSps, Base64.getDecoder().decode(mainPair[0]))
            assertArrayEquals(mainPps, Base64.getDecoder().decode(mainPair[1]))
            assertTrue(main.body.indexOf(b64(mainSps)) < main.body.indexOf(b64(mainPps)))
            assertFalse(main.body.contains(b64(subSps)))
            assertFalse(main.body.contains(b64(subPps)))
            // The main SPS's profile/level bytes drive the fmtp profile-level-id.
            assertTrue(main.body.contains("profile-level-id=42c01f"))

            val sub = client.request("DESCRIBE", "rtsp://127.0.0.1:$port/sub")
            assertTrue(sub.statusLine, sub.ok)
            assertTrue(sub.header("content-base") ?: "", sub.header("content-base")!!.endsWith("/sub/"))
            val expectedSub = "sprop-parameter-sets=${b64(subSps)},${b64(subPps)}"
            assertTrue("sub sprop missing from:\n${sub.body}", sub.body.contains(expectedSub))
            val subPair = sub.body.substringAfter("sprop-parameter-sets=").substringBefore("\r\n").split(',')
            assertEquals(2, subPair.size)
            assertArrayEquals(subSps, Base64.getDecoder().decode(subPair[0]))
            assertArrayEquals(subPps, Base64.getDecoder().decode(subPair[1]))
            assertFalse(sub.body.contains(b64(mainSps)))
            assertFalse(sub.body.contains(b64(mainPps)))
            assertFalse("sub SDP is video-only", sub.body.contains("m=audio"))
        } finally {
            clientOrNull?.close()
            server.stop()
        }
    }

    // ── SETUP channels echo the request ──

    @Test(timeout = 30_000)
    fun `setup transport echoes the requested interleaved pair for main sub and default`() {
        val (server, port) = startServer(fakeSource(), subActive = true)
        var clientOrNull: RawRtspClient? = null
        try {
            val client = RawRtspClient(port).also { clientOrNull = it }
            fun setup(uri: String, transport: String, session: String? = null): Response {
                val headers = mutableMapOf("Transport" to transport)
                if (session != null) headers["Session"] = session
                val response = client.request("SETUP", uri, headers)
                assertTrue(response.statusLine, response.ok)
                return response
            }

            // The requested 0-1 pair comes back verbatim...
            val first = setup(
                "${streamUrl(port)}/trackID=0",
                "RTP/AVP/TCP;unicast;interleaved=0-1",
            )
            assertEquals(
                "RTP/AVP/TCP;unicast;interleaved=0-1",
                first.header("transport"),
            )
            val session = first.sessionId()
            assertFalse(session.isNullOrBlank())

            // ...and a second SETUP asking 2-3 echoes 2-3 (rtp even, rtcp odd),
            // proving the server echoes the request instead of re-assigning
            // its 0-1 default.
            val second = setup(
                "${streamUrl(port)}/trackID=0",
                "RTP/AVP/TCP;unicast;interleaved=2-3",
                session,
            )
            assertEquals(
                "RTP/AVP/TCP;unicast;interleaved=2-3",
                second.header("transport"),
            )

            // The sub track echoes on its own pair, distinct from both above.
            val sub = setup(
                "rtsp://127.0.0.1:$port/sub/trackID=0",
                "RTP/AVP/TCP;unicast;interleaved=4-5",
                session,
            )
            assertEquals(
                "RTP/AVP/TCP;unicast;interleaved=4-5",
                sub.header("transport"),
            )

            // A bare `interleaved` (no pair) keeps the default 0-1 — the one
            // case where echo intentionally does not apply (fresh connection).
            // Already inside the outer try, so a connect throw here still
            // reaches the outer finally; registered the same way regardless.
            var bareOrNull: RawRtspClient? = null
            try {
                val bare = RawRtspClient(port).also { bareOrNull = it }
                val bareSetup = bare.request(
                    "SETUP", "${streamUrl(port)}/trackID=0",
                    mapOf("Transport" to "RTP/AVP/TCP;unicast;interleaved"),
                )
                assertTrue(bareSetup.statusLine, bareSetup.ok)
                assertEquals(
                    "RTP/AVP/TCP;unicast;interleaved=0-1",
                    bareSetup.header("transport"),
                )
            } finally {
                bareOrNull?.close()
            }
        } finally {
            clientOrNull?.close()
            server.stop()
        }
    }

    // ── auth handshake (issue #37): the FFmpeg-shaped sequence ──
    //
    // Captured from real clients (FFmpeg 6.1/9.1, Agent DVR's bundled
    // FFmpeg 9.1): OPTIONS free, DESCRIBE answered 401, DESCRIBE retry with
    // Authorization, then SETUP per track and PLAY — every request after the
    // first carrying Authorization, PLAY addressed at the stream URL with the
    // trailing slash Content-Base resolution produces. The pure authorizer
    // tests pin the verifier; these pin the socket wiring around it (CSeq
    // floor across the 401 retry, per-method authorization on SETUP/PLAY).

    private fun authSpec(basicAdvertised: Boolean) = RtspAuthSpec(
        username = "cam",
        passwordHash = StreamAuthCrypto.hashPassword("pw"),
        digestHa1 = StreamAuthCrypto.computeRtspDigestHa1("cam", "pw"),
        basicAuthCompat = basicAdvertised,
    )

    private fun basicAuthHeader(password: String = "pw") =
        "Basic " + b64("cam:$password".toByteArray(Charsets.UTF_8))

    /** A Digest Authorization built exactly like FFmpeg's httpauth does. */
    private fun digestAuthHeader(
        method: String,
        uri: String,
        challenge: String,
        nc: Int,
    ): String {
        fun param(name: String): String =
            Regex("""$name="([^"]+)"""").find(challenge)!!.groupValues[1]
        val ha1 = StreamAuthCrypto.computeRtspDigestHa1("cam", "pw")
        val ha2 = StreamAuthCrypto.md5Hex("$method:$uri")
        val nonce = param("nonce")
        val ncHex = "%08x".format(nc)
        val cnonce = "cnonce-$nc"
        val response = StreamAuthCrypto.md5Hex("$ha1:$nonce:$ncHex:$cnonce:auth:$ha2")
        return "Digest username=\"cam\", realm=\"${param("realm")}\", nonce=\"$nonce\", " +
            "uri=\"$uri\", response=\"$response\", algorithm=\"MD5\", " +
            "opaque=\"${param("opaque")}\", qop=\"auth\", cnonce=\"$cnonce\", nc=$ncHex"
    }

    /** The full handshake; [authFor] builds the Authorization value per method+uri+nc. */
    private fun runHandshake(
        client: RawRtspClient,
        port: Int,
        authFor: (method: String, uri: String) -> String,
    ) {
        assertTrue(client.request("OPTIONS", streamUrl(port)).ok)
        val described = client.request(
            "DESCRIBE",
            streamUrl(port),
            mapOf("Authorization" to authFor("DESCRIBE", streamUrl(port))),
        )
        assertTrue(described.statusLine, described.ok)
        val videoSetup = client.request(
            "SETUP",
            "${streamUrl(port)}/trackID=0",
            mapOf(
                "Authorization" to authFor("SETUP", "${streamUrl(port)}/trackID=0"),
                "Transport" to "RTP/AVP/TCP;unicast;interleaved=0-1",
            ),
        )
        assertTrue(videoSetup.statusLine, videoSetup.ok)
        val session = videoSetup.sessionId()
        assertFalse(session.isNullOrBlank())
        val audioSetup = client.request(
            "SETUP",
            "${streamUrl(port)}/trackID=1",
            mapOf(
                "Authorization" to authFor("SETUP", "${streamUrl(port)}/trackID=1"),
                "Transport" to "RTP/AVP/TCP;unicast;interleaved=2-3",
                "Session" to session!!,
            ),
        )
        assertTrue(audioSetup.statusLine, audioSetup.ok)
        val playUri = "${streamUrl(port)}/"
        val play = client.request(
            "PLAY",
            playUri,
            mapOf(
                "Authorization" to authFor("PLAY", playUri),
                "Session" to session,
            ),
        )
        assertTrue(play.statusLine, play.ok)
    }

    @Test(timeout = 30_000)
    fun `two listeners receive the same contiguous AAC sequence`() {
        val (server, port) = startServer(fakeSource(), audioEnabled = true)
        try {
            RawRtspClient(port).use { first ->
                RawRtspClient(port).use { second ->
                    runHandshake(first, port) { _, _ -> basicAuthHeader() }
                    runHandshake(second, port) { _, _ -> basicAuthHeader() }
                    repeat(3) { index ->
                        server.feedAudio(byteArrayOf(1, 2, 3))
                        val report = if (index == 0) first.readFrame(3) else null
                        if (report != null) {
                            assertArrayEquals(report, second.readFrame(3))
                            assertEquals(200, report[1].toInt() and 0xff)
                        }
                        val packet = first.readFrame(2)
                        assertArrayEquals(packet, second.readFrame(2))
                        assertEquals(97, packet[1].toInt() and 0x7f)
                        assertEquals(index, ((packet[2].toInt() and 0xff) shl 8) or (packet[3].toInt() and 0xff))
                        if (report != null) {
                            // SSRC and RTP timestamp identify the same audio clock.
                            assertArrayEquals(packet.copyOfRange(8, 12), report.copyOfRange(4, 8))
                            assertArrayEquals(packet.copyOfRange(4, 8), report.copyOfRange(16, 20))
                        }
                    }
                }
            }
        } finally {
            server.stop()
        }
    }

    @Test(timeout = 30_000)
    fun `basic advertised handshake authorizes describe setup and play over the socket`() {
        val (server, port) = startServer(
            fakeSource(),
            auth = authSpec(basicAdvertised = true),
            audioEnabled = true,
        )
        var clientOrNull: RawRtspClient? = null
        try {
            val client = RawRtspClient(port).also { clientOrNull = it }
            val rejected = client.request("DESCRIBE", streamUrl(port))
            assertEquals("RTSP/1.0 401 Unauthorized", rejected.statusLine)
            assertTrue(rejected.header("www-authenticate") ?: "", rejected.header("www-authenticate")!!.startsWith("Basic "))

            runHandshake(client, port) { _, _ -> basicAuthHeader() }

            await("authenticated client reports playing") { server.clients().single().playing }
            assertEquals(listOf("video", "audio"), server.clients().single().media)

            val wrongPassword = client.request(
                "DESCRIBE",
                streamUrl(port),
                mapOf("Authorization" to basicAuthHeader(password = "wrong")),
            )
            assertEquals("RTSP/1.0 401 Unauthorized", wrongPassword.statusLine)
            assertTrue(wrongPassword.header("www-authenticate")!!.startsWith("Basic "))
        } finally {
            clientOrNull?.close()
            server.stop()
        }
    }

    @Test(timeout = 30_000)
    fun `digest advertised handshake authorizes describe setup and play over the socket`() {
        val (server, port) = startServer(
            fakeSource(),
            auth = authSpec(basicAdvertised = false),
            audioEnabled = true,
        )
        var clientOrNull: RawRtspClient? = null
        try {
            val client = RawRtspClient(port).also { clientOrNull = it }
            val rejected = client.request("DESCRIBE", streamUrl(port))
            assertEquals("RTSP/1.0 401 Unauthorized", rejected.statusLine)
            val challenge = rejected.header("www-authenticate")!!
            assertTrue(challenge, challenge.startsWith("Digest "))

            var ncCounter = 0
            runHandshake(client, port) { method, uri ->
                ncCounter++
                digestAuthHeader(method, uri, challenge, ncCounter)
            }

            await("digest-authenticated client reports playing") { server.clients().single().playing }
            assertEquals(listOf("video", "audio"), server.clients().single().media)
        } finally {
            clientOrNull?.close()
            server.stop()
        }
    }

    @Test(timeout = 30_000)
    fun `same-cseq retry after a 401 authorizes and fresh-connection setup still challenges`() {
        val (server, port) = startServer(
            fakeSource(),
            auth = authSpec(basicAdvertised = true),
            audioEnabled = true,
        )
        var clientOrNull: RawRtspClient? = null
        var freshOrNull: RawRtspClient? = null
        try {
            val client = RawRtspClient(port).also { clientOrNull = it }
            assertTrue(client.request("OPTIONS", streamUrl(port)).ok)
            val rejected = client.requestAtCSeq("DESCRIBE", streamUrl(port), 2)
            assertEquals("RTSP/1.0 401 Unauthorized", rejected.statusLine)
            // The retry spelling several clients use: same CSeq, now carrying
            // credentials. The 401 must not have advanced the CSeq floor.
            val retried = client.requestAtCSeq(
                "DESCRIBE",
                streamUrl(port),
                2,
                mapOf("Authorization" to basicAuthHeader()),
            )
            assertTrue(retried.statusLine, retried.ok)
            val setup = client.request(
                "SETUP",
                "${streamUrl(port)}/trackID=0",
                mapOf(
                    "Authorization" to basicAuthHeader(),
                    "Transport" to "RTP/AVP/TCP;unicast;interleaved=0-1",
                ),
            )
            assertTrue(setup.statusLine, setup.ok)

            // Authorization never leaks across connections: a fresh socket's
            // SETUP without credentials is challenged, not waved through.
            val fresh = RawRtspClient(port).also { freshOrNull = it }
            val freshSetup = fresh.request(
                "SETUP",
                "${streamUrl(port)}/trackID=0",
                mapOf("Transport" to "RTP/AVP/TCP;unicast;interleaved=0-1"),
            )
            assertEquals("RTSP/1.0 401 Unauthorized", freshSetup.statusLine)
        } finally {
            freshOrNull?.close()
            clientOrNull?.close()
            server.stop()
        }
    }
}
