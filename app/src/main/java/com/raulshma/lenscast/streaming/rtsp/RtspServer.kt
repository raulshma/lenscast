package com.raulshma.lenscast.streaming.rtsp

import android.os.SystemClock
import android.util.Log
import com.raulshma.lenscast.core.StreamDefaults
import com.raulshma.lenscast.streaming.EncodedSource
import com.raulshma.lenscast.streaming.RtspHealth
import com.raulshma.lenscast.streaming.RtspServerHandle
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

// RtspServerHandle: the server-lifecycle seam [com.raulshma.lenscast.streaming.RtspOutput]
// drives this class through; the method set is already this interface's shape.
// The H.264/AAC encoders live in the shared
// [com.raulshma.lenscast.streaming.EncodedStreamHub]; this server is a sink
// consumer of encoded access units ([feedVideo]/[feedAudio]) and reads the
// encoder state for SDP through [EncodedSource]. The optional low-res
// sub-stream rides its own URL ([RtspUriPolicy.SUB_STREAM_PATH]) on the same
// listener: DESCRIBE /sub answers its own video-only SDP and the hub's sub
// feed arrives through [feedSubVideo].
//
// TLS: when [sslServerSocketFactory] is non-null the listener wraps in
// SSLServerSocket using the same self-signed identity as HTTPS mode — same
// port, TLS on/off follows the HTTPS setting, clients use rtsps://.
class RtspServer(
    private val port: Int = DEFAULT_PORT,
    /**
     * The concrete host the listener binds (issue #44), resolved from the
     * persisted RTSP bind setting by ServerBindPolicy output-side: the
     * dual-stack wildcard by default, loopback, or a custom literal — an
     * address no interface holds fails [start] instead of widening.
     */
    private val bindHost: String = RtspAddressing.BIND_HOST,
    private val encodedSource: EncodedSource,
    /** Non-null when HTTPS mode is on: the listener serves TLS (rtsps://) on the same port. */
    private val sslServerSocketFactory: javax.net.ssl.SSLServerSocketFactory? = null,
    /** Whether the optional low-res sub-stream is enabled — DESCRIBE/SETUP/PLAY on /sub answer 404 while false. */
    private val subStreamActive: () -> Boolean = { false },
    /** Aggregate encoded-sink send samples (bytes, ms) from the RTP fan-out — the adaptive encoded-bitrate tap. */
    private val encodedSendTap: ((bytes: Int, durationMs: Long) -> Unit)? = null,
) : RtspServerHandle {

    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private val running = AtomicBoolean(false)

    // Fresh packetizers per start replace the old global reset() ritual. The
    // video packetizer is picked per codec at start (RtpPacketizer for H.264,
    // H265RtpPacketizer for H.265); behind the shared [VideoPacketizer] seam
    // the fan-out and the RTCP counters stay codec-blind. The sub-stream
    // packetizer is always H.264 (the sub encode is codec-fixed).
    private var videoPacketizer: VideoPacketizer = RtpPacketizer()
    private var subVideoPacketizer: VideoPacketizer = RtpPacketizer()
    private var audioPacketizer = AacRtpPacketizer()

    // One wall-clock epoch shared by all three media clocks keeps A/V aligned;
    // each clock scales the elapsed span to its own rate (90 kHz video, the
    // configured AAC sample rate audio). The fixed per-frame increment these
    // replace froze players through delivery gaps and fast-forwarded bursts
    // (issue #17) — the timestamps now owe real elapsed time, whatever the
    // throttle/lag gate/thermal adaptation did to the cadence.
    private var rtpEpoch = RtpEpoch { SystemClock.elapsedRealtime() }
    private var videoClock = RtpTimestampClock(VIDEO_RTP_CLOCK_HZ, rtpEpoch)
    private var subClock = RtpTimestampClock(VIDEO_RTP_CLOCK_HZ, rtpEpoch)
    private var audioClock = RtpTimestampClock(StreamDefaults.AUDIO_SAMPLE_RATE_HZ.toLong(), rtpEpoch)

    private val clients = ConcurrentHashMap<String, ClientSession>()
    private val sessionIdCounter = AtomicInteger(0)

    // Protocol/auth/URI knowledge lives behind the pure seams; the server
    // keeps sockets, fan-out, and the session state machine. The authorizer
    // is per-instance so its nonce store survives stop/start, reading the
    // (restart-applied) auth spec dynamically like the old authSpec getter.
    private val authorizer = RtspSessionAuthorizer(specProvider = { config.auth })

    // One immutable config value replaces the old order-sensitive setter bag.
    @Volatile
    private var config = RtspConfig()

    private val distributedAus = AtomicLong(0)
    private val distributedPackets = AtomicLong(0)

    // AU counters for the encoded-feed path, mirroring the FramePipeline
    // pair: accepted = AUs distributed from the encoded-stream hub; dropped
    // = AUs that arrived while the server was not running.
    private val acceptedFrames = AtomicLong(0)
    private val droppedFrames = AtomicLong(0)

    @Volatile
    private var firstKeyframeLogged = false

    @Volatile
    private var lastSenderReportTime = 0L
    private var lastAudioReportTime = 0L

    /**
     * Start with a complete [RtspConfig] — the old "configure via setters,
     * then start" ordering contract is now enforced by construction. The
     * audio track arrives as AAC access units through [feedAudio] from the
     * encoded-stream hub.
     */
    override fun start(initial: RtspConfig): Boolean {
        if (running.getAndSet(true)) return true
        config = normalize(initial)

        return try {
            serverSocket = openBoundSocket()
            rtpEpoch.reset()
            videoClock.reset()
            subClock.reset()
            // The audio rate is a NEEDS_RESTART field, so the configured rate
            // is authoritative for this run's audio clock.
            audioClock = RtpTimestampClock(config.audioSampleRateHz.toLong(), rtpEpoch)
            firstKeyframeLogged = false
            lastSenderReportTime = 0L
            lastAudioReportTime = 0L
            distributedAus.set(0)
            distributedPackets.set(0)
            acceptedFrames.set(0)
            droppedFrames.set(0)
            videoPacketizer = when (config.videoCodec) {
                RtspVideoCodec.H264 -> RtpPacketizer()
                RtspVideoCodec.H265 -> H265RtpPacketizer()
            }
            subVideoPacketizer = RtpPacketizer()
            audioPacketizer = AacRtpPacketizer()

            acceptThread = Thread({ acceptLoop() }, "RtspServer-Accept").apply {
                isDaemon = true
                priority = Thread.NORM_PRIORITY - 1
                start()
            }

            Log.d(
                TAG,
                "RTSP server started on $bindHost:$port${if (isTls()) " (TLS — clients use rtsps://)" else ""}" +
                    " auth=${authorizer.advertisedScheme()}",
            )
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start RTSP server", e)
            running.set(false)
            false
        }
    }

    /**
     * The one listener factory, shared by [start] and the accept-loop's
     * SocketException reopen: bind on [bindHost] — the dual-stack `::` by
     * default (v4 peers arrive as v4-mapped), or the loopback/custom host
     * the bind setting resolved to (issue #44) — wrapped in SSL when TLS
     * mode is on.
     */
    private fun openBoundSocket(): ServerSocket {
        val socket: ServerSocket = sslServerSocketFactory?.createServerSocket() ?: ServerSocket()
        socket.reuseAddress = true
        socket.bind(InetSocketAddress(InetAddress.getByName(bindHost), port), 5)
        return socket
    }

    private fun isTls(): Boolean = sslServerSocketFactory != null

    /** The URL scheme matching the listener's transport — rtsps under TLS. */
    private fun urlScheme(): String = if (isTls()) "rtsps" else "rtsp"

    override fun stop() {
        if (!running.getAndSet(false)) return

        // Capture the caller: an unexpected stop() is the prime suspect when the
        // RTSP port silently dies while the app keeps running, so make the
        // initiator visible in logcat.
        val caller = Throwable().stackTrace.drop(1).take(6).joinToString(" <- ")
        Log.d(TAG, "RTSP server stopped; stop() called from: $caller")

        // Encoder teardown lives in the encoded-stream hub — this stop only
        // ends the wire sessions.
        clients.values.forEach { it.close() }
        clients.clear()

        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverSocket = null

        try {
            acceptThread?.join(3000)
        } catch (_: InterruptedException) {
        }
        acceptThread = null

        Log.d(TAG, "RTSP server stopped")
    }

    /** Entry-point validation: fps/bitrate clamped to their StreamDefaults bounds. */
    private fun normalize(config: RtspConfig): RtspConfig = config.copy(
        videoFrameRate = config.videoFrameRate.coerceIn(StreamDefaults.RTSP_FPS_MIN, StreamDefaults.RTSP_FPS_MAX),
        videoBitrate = config.videoBitrate.coerceIn(StreamDefaults.VIDEO_BITRATE_MIN, StreamDefaults.VIDEO_BITRATE_MAX),
    )

    /**
     * Live-update with a new config. The encoder-side hot-swaps (video
     * bitrate, input format) live in the encoded-stream hub; this retained
     * config drives the SDP and the audio track gate. NEEDS_RESTART fields
     * stay the output's restart decision.
     */
    override fun apply(update: RtspConfig) {
        config = normalize(update)
        Log.d(TAG, "RTSP config applied: auth=${authorizer.advertisedScheme()}")
    }

    /**
     * One encoded H.264 access unit from the encoded-stream hub: the RTP
     * fan-out (packetization, RTCP sender reports, per-client writes). The
     * hub fans the same AUs out to HLS and WS video, so no tee lives here.
     */
    override fun feedVideo(nalUnits: List<EncodedNalUnit>) {
        if (!running.get()) {
            droppedFrames.incrementAndGet()
            return
        }
        if (nalUnits.isEmpty()) return

        val rtpTimestamp = videoClock.next()

        if (nalUnits.any { it.isKeyFrame } && !firstKeyframeLogged) {
            firstKeyframeLogged = true
            // NAL-type decode differs per codec (1- vs 2-byte header); the
            // diagnostic must read the active codec's layout.
            val nalType: (ByteArray) -> Int = when (config.videoCodec) {
                RtspVideoCodec.H264 -> H264NalParser::nalType
                RtspVideoCodec.H265 -> H265NalParser::nalType
            }
            Log.d(
                TAG,
                "First keyframe AU distributed: " +
                    nalUnits.joinToString { "${nalType(it.data)}:${it.data.size}" }
            )
        }
        acceptedFrames.incrementAndGet()

        val auCount = distributedAus.incrementAndGet()
        if (auCount % 300L == 0L) {
            Log.d(
                TAG,
                "RTSP video stats: AUs=$auCount packets=${distributedPackets.get()} accepted=${acceptedFrames.get()} dropped=${droppedFrames.get()} rtpTimestamp=$rtpTimestamp playingClients=${getClientCount()}"
            )
        }

        val senderReport = if (System.currentTimeMillis() - lastSenderReportTime >= RTCP_SR_INTERVAL_MS) {
            lastSenderReportTime = System.currentTimeMillis()
            RtspSessionProtocol.senderReport(
                ssrc = videoPacketizer.wireSsrc,
                rtpTimestamp = rtpTimestamp,
                packets = videoPacketizer.sentPacketCount,
                octets = videoPacketizer.sentOctetCount,
                wallClockMs = System.currentTimeMillis(),
            )
        } else {
            null
        }

        val isKeyframeAu = nalUnits.any { it.isKeyFrame }

        // One packetization per AU: the packetizer's sequence state is shared,
        // so per-client packetizing would advance the seq N times per frame —
        // every client after the first would see sequence gaps. All playing
        // clients receive the same packets. The fan-out only enqueues: each
        // client's writer thread owns the blocking socket writes, so one slow
        // client can no longer stall the drain thread (and every other sink).
        // The adaptive encoded-bitrate tap moved to the writers with them —
        // it must measure real blocking writes, not queue offers.
        val packets = videoPacketizer.packetizeAccessUnit(nalUnits.map { it.data }, rtpTimestamp)
        distributedPackets.addAndGet(packets.size.toLong())
        for (client in clients.values) {
            // Mid-join discipline: a client that reached PLAY mid-GOP waits
            // for the next keyframe AU before its first byte — P-frames
            // referencing unseen frames are undecodable filler.
            if (!client.acceptVideoAu(isKeyframeAu)) continue
            client.enqueueVideoAu(packets, senderReport, isKeyframeAu)
        }
    }

    /** One encoded AAC access unit from the hub: the RTP audio fan-out. */
    override fun feedAudio(aacData: ByteArray) {
        if (!running.get()) return
        val audioTimestamp = audioClock.next()

        // All listeners share one SSRC and sequence. Packetize once, only if someone is listening.
        var packet: ByteArray? = null
        var report: ByteArray? = null
        for (client in clients.values) {
            if (!client.isPlaying || !client.isAudioSetup) continue
            if (packet == null) {
                // Give receivers the same wall-clock reference for AAC as for video.
                val now = System.currentTimeMillis()
                if (now - lastAudioReportTime >= RTCP_SR_INTERVAL_MS) {
                    report = audioPacketizer.senderReport(audioTimestamp, now)
                    lastAudioReportTime = now
                }
                packet = audioPacketizer.packetize(aacData, audioTimestamp)
            }
            client.enqueueAudioPacket(packet, report)
        }
    }

    /**
     * One encoded H.264 access unit for the low-res sub-stream, fanned out to
     * the clients that PLAYed `/sub` (own keyframe gate, own interleaved
     * channels, own packetizer + RTP timestamp — the main stream's state is
     * never touched). No-op while nobody subscribed to the sub.
     */
    override fun feedSubVideo(nalUnits: List<EncodedNalUnit>) {
        if (!running.get() || nalUnits.isEmpty()) return
        val hasSubListeners = clients.values.any { it.sub.isWanted }
        if (!hasSubListeners) return

        val subRtpTimestamp = subClock.next()
        val isKeyframeAu = nalUnits.any { it.isKeyFrame }

        // Same once-per-AU packetization discipline as the main fan-out — the
        // sub packetizer's sequence state is shared across sub clients.
        val packets = subVideoPacketizer.packetizeAccessUnit(nalUnits.map { it.data }, subRtpTimestamp)
        for (client in clients.values) {
            if (!client.sub.acceptAu(isKeyframeAu)) continue
            client.enqueueSubAu(packets, isKeyframeAu)
        }
    }

    private fun acceptLoop() {
        while (running.get()) {
            try {
                val currentSocket = serverSocket
                if (currentSocket == null || currentSocket.isClosed) {
                    // Transient null during reopen — wait and retry instead of killing the loop.
                    try {
                        Thread.sleep(500)
                    } catch (_: InterruptedException) {
                        break
                    }
                    continue
                }
                currentSocket.soTimeout = 2000
                val socket = try {
                    currentSocket.accept()
                } catch (_: SocketTimeoutException) {
                    continue
                }

                if (clients.size >= MAX_CLIENTS) {
                    Log.w(TAG, "Rejecting client: max connections ($MAX_CLIENTS) reached")
                    try {
                        socket.close()
                    } catch (_: Exception) {
                    }
                    continue
                }

                socket.soTimeout = SESSION_TIMEOUT_MS.toInt()
                socket.tcpNoDelay = true

                val sessionId = sessionIdCounter.incrementAndGet().toString()
                val client = ClientSession(socket, sessionId)
                clients[sessionId] = client

                Thread({
                    try {
                        client.handle()
                    } catch (e: Exception) {
                        Log.d(TAG, "Client session ended: ${e.message}")
                    } finally {
                        clients.remove(sessionId)
                        client.close()
                    }
                }, "RtspClient-$sessionId").apply {
                    isDaemon = true
                    priority = Thread.NORM_PRIORITY - 1
                    start()
                }
            } catch (_: SocketTimeoutException) {
            } catch (_: SocketException) {
                if (!running.get()) break
                try {
                    serverSocket?.close()
                } catch (_: Exception) {
                }
                serverSocket = null
                try {
                    serverSocket = openBoundSocket()
                    Log.w(TAG, "Accept socket reopened after SocketException — resuming accept loop")
                    continue
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to reopen server socket", e)
                    running.set(false)
                    break
                }
            } catch (e: Exception) {
                if (running.get()) Log.e(TAG, "Accept error", e)
            }
        }
    }

    private fun getClientCount(): Int = clients.count { it.value.isPlaying }

    private fun getTotalClients(): Int = clients.size

    private fun isHealthy(): Boolean = running.get() && serverSocket?.isBound == true && serverSocket?.isClosed == false

    override fun health(): RtspHealth = RtspHealth(
        playingClients = getClientCount(),
        totalClients = getTotalClients(),
        acceptedFrames = acceptedFrames.get(),
        droppedFrames = droppedFrames.get(),
        healthy = isHealthy(),
    )

    /** The connected RTSP sessions, for the Web API's clients list. */
    override fun clients(): List<com.raulshma.lenscast.streaming.RtspClientDescriptor> =
        clients.values.map { it.describe() }

    /** True kick: closes the session's socket like a TEARDOWN the client did not ask for. */
    override fun kickClient(clientId: String): Boolean {
        val client = clients[clientId] ?: return false
        Log.d(TAG, "Kicking RTSP client $clientId")
        client.close()
        return true
    }

    /**
     * One client connection: reads the wire (via [RtspWireReader]), parses
     * (via [RtspRequestParser]), authorizes (via [RtspSessionAuthorizer]),
     * routes URIs (via [RtspUriPolicy]), and drives the SETUP/PLAY/TEARDOWN
     * state machine plus the interleaved-frame writers. One connection can
     * carry the main stream (video+audio), the low-res sub-stream, or both —
     * each side keeps its own SETUP/PLAY/keyframe-gate state.
     */
    private inner class ClientSession(
        private val socket: Socket,
        private val sessionId: String
    ) {
        private var state = SessionState.INIT
        private var cSeq = 0
        private var lastCSeq = -1
        private var rtspSessionId = ""
        private var lastActivity = System.currentTimeMillis()
        private val connectedAtMs = System.currentTimeMillis()

        /** Video AUs actually delivered to this client (main + sub), for the clients list. */
        private val framesSent = AtomicLong(0)

        // ── Per-client send decoupling (issue #17) ──
        // One bounded queue of whole AUs in wire order (video RTP + RTCP,
        // audio, sub — a single typed queue preserves the interleaved-channel
        // ordering) and one daemon writer thread that owns the blocking
        // socket writes. The drain thread only offers; a congested client
        // drops its oldest AUs instead of stalling the encoder and every
        // other sink. The queue bound is RtspSendPolicy.DEFAULT_CAPACITY_AUS.
        private val sendQueue = LinkedBlockingQueue<RtspQueuedAu>()
        @Volatile private var writerThread: Thread? = null
        private var lastKeyframeRequestMs = -1L
        private var lastSubKeyframeRequestMs = -1L
        // The adaptive encoded-bitrate tap fires here, at the real blocking
        // writes — windowed, because per-AU LAN writes finish sub-millisecond
        // and NetworkQualityMonitor drops durationMs <= 0 samples.
        private val sendTap = RtspSendTap { bytes, ms -> encodedSendTap?.invoke(bytes, ms) }

        private val tracks = mutableMapOf<Int, TrackState>()

        init {
            // Default video track on channels 0-1
            tracks[RtspUriPolicy.VIDEO_TRACK_ID] =
                TrackState(trackId = RtspUriPolicy.VIDEO_TRACK_ID, rtpChannel = 0, rtcpChannel = 1)
            // Default audio track on channels 2-3
            tracks[RtspUriPolicy.AUDIO_TRACK_ID] =
                TrackState(trackId = RtspUriPolicy.AUDIO_TRACK_ID, rtpChannel = 2, rtcpChannel = 3)
        }

        val isAudioSetup: Boolean get() = tracks[RtspUriPolicy.AUDIO_TRACK_ID]?.isSetup == true

        private val videoRtpChannel: Int get() = tracks[RtspUriPolicy.VIDEO_TRACK_ID]?.rtpChannel ?: 0
        private val videoRtcpChannel: Int get() = tracks[RtspUriPolicy.VIDEO_TRACK_ID]?.rtcpChannel ?: 1
        private val audioRtpChannel: Int get() = tracks[RtspUriPolicy.AUDIO_TRACK_ID]?.rtpChannel ?: 2
        private val audioRtcpChannel: Int get() = tracks[RtspUriPolicy.AUDIO_TRACK_ID]?.rtcpChannel ?: 3

        // Sub-stream state: its own SETUP gate, channels, PLAY gate, and the
        // same keyframe-wait discipline as the main video track — the twin
        // machine lives in [RtspSubStreamState], named and JVM-tested beside
        // the protocol module. Public within this private inner class — the
        // server-level sub fan-out ([feedSubVideo]) reads it, and Kotlin (unlike
        // Java) does not let the outer class touch a private member of its
        // inner class.
        val sub = RtspSubStreamState()

        /**
         * The aggregate stream's playing verdict, derived from [state] — the
         * one encoding of the fact (the stored `isPlaying` flag it replaces
         * was set/reset alongside the state machine, plus two off-machine
         * resets that now land as [SessionState.INIT] transitions: the
         * interleaved-write failure and [close], the TEARDOWN-equivalent
         * "this connection is done sending" verdicts). Read from the fan-out
         * threads while the session thread writes [state], like the flag it
         * replaced — a benign racing read either way.
         */
        val isPlaying: Boolean
            get() = state == SessionState.PLAYING

        /** Set at PLAY; cleared on the first keyframe AU that follows (see [acceptVideoAu]). */
        private var awaitingKeyframe = true

        /**
         * The per-client video gate, run on every AU: false while the client
         * must keep waiting for a keyframe (not playing, or joined mid-GOP),
         * true on the client's first keyframe AU — which also clears the
         * wait. Clients that TEARDOWN and re-PLAY re-arm it via [handlePlay].
         */
        fun acceptVideoAu(isKeyframeAu: Boolean): Boolean {
            if (!isPlaying) return false
            if (awaitingKeyframe) {
                if (!isKeyframeAu) return false
                awaitingKeyframe = false
            }
            return true
        }

        /** The Web API clients-list entry for this connection. */
        fun describe(): com.raulshma.lenscast.streaming.RtspClientDescriptor {
            val media = buildList {
                if (tracks[RtspUriPolicy.VIDEO_TRACK_ID]?.isSetup == true) add("video")
                if (isAudioSetup) add("audio")
                if (sub.advertised) add(RtspUriPolicy.SUB_STREAM_PATH)
            }
            val transport = if (media.isEmpty()) "TCP" else "RTP/AVP/TCP;interleaved"
            return com.raulshma.lenscast.streaming.RtspClientDescriptor(
                id = sessionId,
                remoteAddress = try {
                    "${socket.inetAddress?.hostAddress}:${socket.port}"
                } catch (_: Exception) {
                    "unknown"
                },
                connectedAtMs = connectedAtMs,
                transport = transport,
                media = media,
                playing = isPlaying || sub.isWanted,
                framesSent = framesSent.get(),
            )
        }

        private val outputStream: OutputStream?
            get() = try {
                if (!socket.isClosed) socket.getOutputStream() else null
            } catch (_: Exception) {
                null
            }

        fun handle() {
            val input = socket.getInputStream()
            val output = socket.getOutputStream()
            val wireReader = RtspWireReader(input)

            var requestLines = mutableListOf<String>()

            while (!socket.isClosed && running.get()) {
                try {
                    if (System.currentTimeMillis() - lastActivity > SESSION_TIMEOUT_MS) {
                        Log.d(TAG, "Client session timed out: $sessionId")
                        break
                    }

                    val firstByte = input.read()
                    if (firstByte < 0) break

                    if (firstByte == RtspSessionProtocol.INTERLEAVED_FRAME_MAGIC) {
                        val channel = input.read()
                        val sizeHi = input.read()
                        val sizeLo = input.read()
                        if (channel < 0 || sizeHi < 0 || sizeLo < 0) break

                        val frameSize = (sizeHi shl 8) or sizeLo
                        if (!wireReader.discardBytes(frameSize)) break

                        lastActivity = System.currentTimeMillis()
                        continue
                    }

                    val line = wireReader.readLine(firstByte) ?: break

                    lastActivity = System.currentTimeMillis()

                    if (line.isNotEmpty()) {
                        // Hostile-input bound: header lines without a terminating
                        // blank line otherwise accumulate until the heap dies.
                        if (requestLines.size >= MAX_REQUEST_LINES) {
                            Log.d(TAG, "Client $sessionId sent too many header lines; dropping")
                            break
                        }
                        requestLines.add(line)
                    } else if (requestLines.isNotEmpty()) {
                        val contentLength = RtspRequestParser.extractContentLength(requestLines)
                        if (contentLength > 0) {
                            if (!wireReader.discardBytes(contentLength)) break
                        }
                        processRequest(requestLines, output)
                        requestLines = mutableListOf()
                    }
                } catch (_: SocketTimeoutException) {
                    continue
                } catch (_: Exception) {
                    break
                }
            }
        }

        private fun processRequest(lines: List<String>, output: OutputStream) {
            val request = RtspRequestParser.parse(lines) ?: return

            // The CSeq monotonicity ladder lives in the pure protocol module;
            // a violation answers 400 with the verdict's response CSeq.
            when (val verdict = RtspSessionProtocol.cseqVerdict(lastCSeq, request.headers["cseq"])) {
                is RtspSessionProtocol.CSeqVerdict.Reject -> {
                    cSeq = verdict.cseq
                    Log.d(
                        TAG,
                        "RTSP request rejected: ${request.method} " +
                            "${RtspUriPolicy.normalizedPath(request.uri)} cseq=${verdict.cseq} reason=${verdict.reason}",
                    )
                    sendResponse(output, "400 Bad Request")
                    return
                }
                is RtspSessionProtocol.CSeqVerdict.Ok -> {
                    cSeq = verdict.cseq
                }
            }

            if (authorizer.requiresAuthentication(request.method)) {
                when (
                    val verdict = authorizer.authorizeVerdict(
                        request.method,
                        request.uri,
                        request.headers["authorization"],
                    )
                ) {
                    is RtspSessionAuthorizer.AuthVerdict.Unauthorized -> {
                        // A 401 does not advance the CSeq floor: clients
                        // routinely retry the same request with the same
                        // CSeq after completing the Digest handshake.
                        Log.d(
                            TAG,
                            "RTSP auth rejected: ${request.method} " +
                                "${RtspUriPolicy.normalizedPath(request.uri)} " +
                                "scheme=${authSchemeWord(request.headers["authorization"])} " +
                                "reason=${verdict.reason} stale=${verdict.stale}",
                        )
                        sendUnauthorized(output, stale = verdict.stale)
                        return
                    }
                    RtspSessionAuthorizer.AuthVerdict.Allowed -> {
                        Log.d(
                            TAG,
                            "RTSP auth ok: ${request.method} " +
                                "${RtspUriPolicy.normalizedPath(request.uri)} " +
                                "scheme=${authSchemeWord(request.headers["authorization"])}",
                        )
                    }
                }
            }
            lastCSeq = cSeq

            if (!RtspUriPolicy.isRequestUriAllowed(request.method, request.uri)) {
                sendResponse(output, "404 Not Found")
                return
            }

            when (request.method) {
                "OPTIONS" -> handleOptions(output)
                "DESCRIBE" -> handleDescribe(output, request.uri)
                "SETUP" -> handleSetup(output, request.headers, request.uri)
                "PLAY" -> handlePlay(output, request.headers, request.uri)
                "TEARDOWN" -> handleTeardown(output, request.headers)
                "GET_PARAMETER" -> if (isValidSession(request.headers)) sendOk(output) else sendResponse(output, "454 Session Not Found")
                "SET_PARAMETER" -> if (isValidSession(request.headers)) sendOk(output) else sendResponse(output, "454 Session Not Found")
                else -> sendResponse(output, "405 Method Not Allowed")
            }
        }

        private fun handleOptions(output: OutputStream) {
            sendResponse(
                output, "200 OK", mapOf(
                    "Public" to "OPTIONS, DESCRIBE, SETUP, PLAY, TEARDOWN, GET_PARAMETER, SET_PARAMETER"
                )
            )
        }

        /**
         * The advertised host for SDP/URLs: the accepted socket's local
         * address normalized through [RtspAddressing] (a dual-stack bind's
         * v4-mapped literal reduces to plain IPv4; a genuine IPv6 literal
         * passes through and switches the SDP address family).
         */
        private fun advertisedHost(): String {
            val raw = try {
                socket.localAddress.hostAddress
            } catch (_: Exception) {
                null
            }
            return RtspAddressing.advertisedHost(raw) ?: (raw ?: "0.0.0.0")
        }

        private fun handleDescribe(output: OutputStream, requestUri: String) {
            val isSub = RtspUriPolicy.isSubStreamUri(requestUri)
            if (isSub && !subStreamActive()) {
                sendResponse(output, "404 Not Found")
                return
            }
            if (rtspSessionId.isEmpty()) {
                rtspSessionId = sessionId + "_" + System.currentTimeMillis().toString(16)
            }

            val host = advertisedHost()
            val addressType = RtspAddressing.networkType(host)
            // The Content-Base is what distinguishes the two streams: the
            // media-section control is always the track-level trackID=0 (see
            // SdpBuilder), resolved against this base by every client.
            val controlPath = if (isSub) RtspUriPolicy.SUB_STREAM_PATH else RtspUriPolicy.DEFAULT_STREAM_PATH
            val sdp = if (isSub) {
                // The sub-stream's own video-only SDP: its encoder's parameter
                // sets, its fixed bitrate, control anchored at /sub.
                SdpBuilder.build(
                    sessionId = sessionId,
                    ip = host,
                    videoBitrate = StreamDefaults.RTSP_SUB_VIDEO_BITRATE,
                    audioEnabled = false,
                    audioSampleRateHz = config.audioSampleRateHz,
                    audioChannelCount = config.audioChannelCount,
                    sps = encodedSource.subSps,
                    pps = encodedSource.subPps,
                    audioSpecificConfig = null,
                    codec = RtspVideoCodec.H264,
                    vps = null,
                    addressType = addressType,
                )
            } else {
                SdpBuilder.build(
                    sessionId = sessionId,
                    ip = host,
                    videoBitrate = config.videoBitrate,
                    audioEnabled = config.audioEnabled,
                    audioSampleRateHz = config.audioSampleRateHz,
                    audioChannelCount = config.audioChannelCount,
                    sps = encodedSource.sps,
                    pps = encodedSource.pps,
                    audioSpecificConfig = encodedSource.audioSpecificConfig,
                    codec = encodedSource.videoCodec,
                    vps = encodedSource.vps,
                    addressType = addressType,
                )
            }
            sendResponse(
                output, "200 OK", mapOf(
                    "Content-Type" to "application/sdp",
                    "Content-Base" to "${urlScheme()}://${RtspAddressing.urlHost(host)}:$port/$controlPath/"
                ), sdp.toByteArray(Charsets.UTF_8)
            )
        }

        private fun handleSetup(output: OutputStream, headers: Map<String, String>, requestUri: String) {
            // The sub-stream owns /sub and /sub/trackID=0 — the main track
            // grammar never matches those paths.
            if (RtspUriPolicy.isSubControlUri(requestUri)) {
                setupSubStream(output, headers)
                return
            }

            val trackId = RtspUriPolicy.resolveTrackId(requestUri)
            if (trackId == null) {
                sendResponse(output, "404 Not Found")
                return
            }

            // Reject audio track if audio is not enabled
            if (trackId == RtspUriPolicy.AUDIO_TRACK_ID && !config.audioEnabled) {
                sendResponse(output, "404 Not Found")
                return
            }

            val transportVerdict = RtspSessionProtocol.parseTransportHeader(headers["transport"])
            if (transportVerdict is RtspSessionProtocol.TransportVerdict.Unsupported) {
                sendResponse(output, "461 Unsupported Transport")
                return
            }

            if (rtspSessionId.isNotEmpty()) {
                val requestedSession = RtspSessionProtocol.parseSessionHeader(headers["session"])
                if (requestedSession != null && requestedSession != rtspSessionId) {
                    sendResponse(output, "454 Session Not Found")
                    return
                }
            }

            val trackState = tracks[trackId] ?: run {
                sendResponse(output, "404 Not Found")
                return
            }

            if (transportVerdict is RtspSessionProtocol.TransportVerdict.Interleaved) {
                transportVerdict.channels?.let { channels ->
                    trackState.rtpChannel = channels.rtp
                    trackState.rtcpChannel = channels.rtcp
                }
            }

            trackState.isSetup = true

            if (rtspSessionId.isEmpty()) {
                rtspSessionId = sessionId + "_" + System.currentTimeMillis().toString(16)
            }

            state = SessionState.READY

            sendResponse(
                output, "200 OK", mapOf(
                    "Transport" to "RTP/AVP/TCP;unicast;interleaved=${trackState.rtpChannel}-${trackState.rtcpChannel}",
                    "Session" to "$rtspSessionId;timeout=$SESSION_TIMEOUT_HEADER_SECONDS"
                )
            )
        }

        /**
         * The sub-stream's SETUP: video-only, its own interleaved channel pair
         * (the client picks, same response shape as the main video track).
         * Answers 404 while the sub stream is disabled.
         */
        private fun setupSubStream(output: OutputStream, headers: Map<String, String>) {
            if (!subStreamActive()) {
                sendResponse(output, "404 Not Found")
                return
            }

            val transportVerdict = RtspSessionProtocol.parseTransportHeader(headers["transport"])
            if (transportVerdict is RtspSessionProtocol.TransportVerdict.Unsupported) {
                sendResponse(output, "461 Unsupported Transport")
                return
            }

            if (rtspSessionId.isNotEmpty()) {
                val requestedSession = RtspSessionProtocol.parseSessionHeader(headers["session"])
                if (requestedSession != null && requestedSession != rtspSessionId) {
                    sendResponse(output, "454 Session Not Found")
                    return
                }
            }

            if (transportVerdict is RtspSessionProtocol.TransportVerdict.Interleaved) {
                transportVerdict.channels?.let { channels ->
                    sub.onChannelsNegotiated(rtp = channels.rtp, rtcp = channels.rtcp)
                }
            }

            sub.onSetupAccepted()

            if (rtspSessionId.isEmpty()) {
                rtspSessionId = sessionId + "_" + System.currentTimeMillis().toString(16)
            }

            // Demote-safe: a /sub-only client still walks INIT → READY (its
            // aggregate PLAY passes the handlePlay state guard, byte-identical
            // response), but a sub SETUP during PLAYING can no longer demote
            // PLAYING → READY — that demotion flipped isPlaying false and
            // froze the MAIN stream until the client re-PLAYed.
            if (state == SessionState.INIT) state = SessionState.READY

            sendResponse(
                output, "200 OK", mapOf(
                    "Transport" to "RTP/AVP/TCP;unicast;interleaved=${sub.rtpChannel}-${sub.rtcpChannel}",
                    "Session" to "$rtspSessionId;timeout=$SESSION_TIMEOUT_HEADER_SECONDS"
                )
            )
        }

        private fun handlePlay(output: OutputStream, headers: Map<String, String>, requestUri: String) {
            if (!isValidSession(headers)) {
                sendResponse(output, "454 Session Not Found")
                return
            }

            val isSubPlay = !RtspUriPolicy.isAggregateOrStreamUri(requestUri) &&
                RtspUriPolicy.isSubControlUri(requestUri)

            if (isSubPlay) {
                if (!subStreamActive() || !sub.isSetup) {
                    sendResponse(output, "455 Method Not Valid In This State")
                    return
                }
                // Every PLAY (re)arms the sub keyframe wait, then forces a
                // sync frame from the sub encoder — the main stream's gate
                // discipline, per stream.
                sub.onPlayArmed()
                encodedSource.requestSubKeyFrame()

                val streamBase = buildAbsoluteRtspUrl("/${RtspUriPolicy.SUB_STREAM_PATH}")
                val nextSeq = (subVideoPacketizer.currentSeq + 1) and 0xFFFF
                val nextRtpTime = subClock.peekNext() and 0xFFFFFFFFL
                sendResponse(
                    output, "200 OK", mapOf(
                        "Session" to rtspSessionId,
                        "Range" to "npt=0.000-",
                        "RTP-Info" to RtspSessionProtocol.buildRtpInfo(
                            RtspSessionProtocol.RtpInfoEntry(url = streamBase, seq = nextSeq, rtpTime = nextRtpTime),
                            null,
                        )
                    )
                )
                ensureWriter()
                return
            }

            if (state != SessionState.READY && !isPlaying) {
                sendResponse(output, "455 Method Not Valid In This State")
                return
            }

            state = SessionState.PLAYING
            // Every PLAY (re)arms the keyframe wait, then forces a sync frame
            // so a mid-GOP join resolves within one encoder GOP.
            awaitingKeyframe = true
            encodedSource.requestKeyFrame()

            val streamBase = buildAbsoluteRtspUrl("/${RtspUriPolicy.DEFAULT_STREAM_PATH}")
            val nextSeq = (videoPacketizer.currentSeq + 1) and 0xFFFF
            val nextRtpTime = videoClock.peekNext() and 0xFFFFFFFFL
            val audioEntry = if (isAudioSetup && config.audioEnabled) {
                RtspSessionProtocol.RtpInfoEntry(
                    url = buildAbsoluteRtspUrl("/${RtspUriPolicy.DEFAULT_STREAM_PATH}/trackID=${RtspUriPolicy.AUDIO_TRACK_ID}"),
                    seq = audioPacketizer.nextSeq,
                    rtpTime = audioClock.peekNext() and 0xFFFFFFFFL,
                )
            } else {
                null
            }

            sendResponse(
                output, "200 OK", mapOf(
                    "Session" to rtspSessionId,
                    "Range" to "npt=0.000-",
                    "RTP-Info" to RtspSessionProtocol.buildRtpInfo(
                        RtspSessionProtocol.RtpInfoEntry(url = streamBase, seq = nextSeq, rtpTime = nextRtpTime),
                        audioEntry,
                    )
                )
            )
            ensureWriter()
        }

        private fun handleTeardown(output: OutputStream, headers: Map<String, String>) {
            if (!isValidSession(headers)) {
                sendResponse(output, "454 Session Not Found")
                return
            }

            // TEARDOWN is aggregate: both streams end, the session drops to
            // INIT. The sub SETUP gate drops with the rest — describe() kept
            // advertising "/sub" for a torn-down stream otherwise. The
            // keyframe wait re-arms for the same reason the gates do (the
            // next sub PLAY re-arms it anyway). Bug fix only: the TEARDOWN
            // response bytes are untouched.
            sub.onTeardown()
            state = SessionState.INIT
            stopWriter()
            sendResponse(
                output, "200 OK", mapOf(
                    "Session" to rtspSessionId
                )
            )
        }

        private fun sendOk(output: OutputStream) {
            sendResponse(output, "200 OK")
        }

        private fun sendUnauthorized(output: OutputStream, stale: Boolean = false) {
            sendResponse(
                output, "401 Unauthorized",
                mapOf("WWW-Authenticate" to authorizer.challengeHeader(stale = stale))
            )
        }

        /** The Authorization scheme word for auth logging — never the header value itself. */
        private fun authSchemeWord(authorization: String?): String = when {
            authorization.isNullOrEmpty() -> "none"
            authorization.startsWith("Basic ", ignoreCase = true) -> "Basic"
            authorization.startsWith("Digest ", ignoreCase = true) -> "Digest"
            else -> "other"
        }

        private fun isValidSession(headers: Map<String, String>): Boolean {
            if (rtspSessionId.isEmpty()) return false
            val providedSession = RtspSessionProtocol.parseSessionHeader(headers["session"]) ?: return false
            return providedSession == rtspSessionId
        }

        private fun buildAbsoluteRtspUrl(requestUri: String): String {
            if (requestUri.startsWith("rtsp://", ignoreCase = true) ||
                requestUri.startsWith("rtsps://", ignoreCase = true)
            ) {
                return requestUri
            }
            val normalizedPath = if (requestUri.startsWith("/")) requestUri else "/$requestUri"
            return "${urlScheme()}://${RtspAddressing.urlHost(advertisedHost())}:$port$normalizedPath"
        }

        // ── The send seam: enqueue on the drain thread, write on the writer ──

        /** One main-stream video AU (plus its RTCP sender report when due). */
        fun enqueueVideoAu(packets: List<ByteArray>, senderReport: ByteArray?, isKeyframeAu: Boolean) {
            val frames = buildList {
                if (senderReport != null) add(RtspSessionProtocol.interleavedFrame(videoRtcpChannel, senderReport))
                for (packet in packets) add(RtspSessionProtocol.interleavedFrame(videoRtpChannel, packet))
            }
            enqueueAu(RtspQueuedAu(frames, isKeyframe = isKeyframeAu, isVideoAu = true), isSub = false)
        }

        /** One audio packet — rides the same queue, never counts as a frame. */
        fun enqueueAudioPacket(packet: ByteArray, senderReport: ByteArray?) {
            val frames = buildList {
                if (senderReport != null) add(RtspSessionProtocol.interleavedFrame(audioRtcpChannel, senderReport))
                add(RtspSessionProtocol.interleavedFrame(audioRtpChannel, packet))
            }
            enqueueAu(RtspQueuedAu(frames, isKeyframe = false, isVideoAu = false), isSub = false)
        }

        /** One sub-stream video AU on the sub's own interleaved channel. */
        fun enqueueSubAu(packets: List<ByteArray>, isKeyframeAu: Boolean) {
            val frames = packets.map { RtspSessionProtocol.interleavedFrame(sub.rtpChannel, it) }
            enqueueAu(RtspQueuedAu(frames, isKeyframe = isKeyframeAu, isVideoAu = true), isSub = true)
        }

        /**
         * The congestion verdict applied at the offer: drop the oldest whole
         * AUs to make room, re-arm the stream's keyframe gate when the drop
         * may have broken the queued reference chain, and ask the encoder
         * for a sync frame under the policy's cooldown — then the
         * non-blocking offer. queue.size is a lock-free read; the bound is
         * soft by one AU under race, which the policy's room-making absorbs.
         */
        private fun enqueueAu(au: RtspQueuedAu, isSub: Boolean) {
            val nowMs = System.currentTimeMillis()
            val verdict = RtspSendPolicy.onOffer(
                queueSize = sendQueue.size,
                capacity = RtspSendPolicy.DEFAULT_CAPACITY_AUS,
                isKeyframeAu = au.isKeyframe,
                nowMs = nowMs,
                lastKeyframeRequestMs = if (isSub) lastSubKeyframeRequestMs else lastKeyframeRequestMs,
            )
            repeat(verdict.dropCount) { sendQueue.poll() }
            if (verdict.rearmKeyframe) {
                if (isSub) sub.onDropRearm() else awaitingKeyframe = true
            }
            if (verdict.requestKeyframe) {
                if (isSub) {
                    lastSubKeyframeRequestMs = nowMs
                    encodedSource.requestSubKeyFrame()
                } else {
                    lastKeyframeRequestMs = nowMs
                    encodedSource.requestKeyFrame()
                }
            }
            sendQueue.offer(au)
        }

        /**
         * Idempotent writer start, called at the end of both PLAY paths. A
         * writer that died on a write failure is replaced here — the field
         * may still point at the dead thread (only [stopWriter] nulls it).
         */
        private fun ensureWriter() {
            val existing = writerThread
            if (existing != null && existing.isAlive) return
            writerThread = Thread({ writeLoop() }, "RtspClient-Writer-$sessionId").apply {
                isDaemon = true
                priority = Thread.NORM_PRIORITY - 1
                start()
            }
        }

        private fun stopWriter() {
            val writer = writerThread ?: return
            writerThread = null
            sendQueue.clear()
            writer.interrupt()
        }

        /**
         * The only blocking-write site for this client: one AU per lock
         * acquisition (an RTSP response may interleave between AUs, never
         * inside one), real send time measured into the windowed tap, and
         * the frame counter advanced on delivery — not on offer.
         */
        private fun writeLoop() {
            while (running.get() && !socket.isClosed) {
                val au = try {
                    sendQueue.poll(500, TimeUnit.MILLISECONDS) ?: continue
                } catch (_: InterruptedException) {
                    break
                }
                val output = outputStream ?: break
                val startNanos = System.nanoTime()
                try {
                    synchronized(output) {
                        for (frame in au.frames) {
                            output.write(frame)
                        }
                        output.flush()
                    }
                } catch (_: Exception) {
                    // The connection is done sending — the TEARDOWN-equivalent
                    // drop to INIT (the old isPlaying = false here), so the
                    // derived isPlaying stops every send tap for this client.
                    state = SessionState.INIT
                    break
                }
                sendTap.record(au.bytes, System.nanoTime() - startNanos)
                if (au.isVideoAu) framesSent.incrementAndGet()
            }
            sendQueue.clear()
        }

        fun close() {
            // The kicked/closed connection stops playing — the drop to INIT
            // that feeds the derived isPlaying (the old isPlaying = false).
            state = SessionState.INIT
            stopWriter()
            try {
                socket.close()
            } catch (_: Exception) {
            }
        }

        private fun sendResponse(
            output: OutputStream,
            status: String,
            headers: Map<String, String> = emptyMap(),
            body: ByteArray? = null
        ) {
            synchronized(output) {
                val writer = OutputStreamWriter(output, Charsets.UTF_8)
                writer.write("RTSP/1.0 $status\r\n")
                writer.write("CSeq: $cSeq\r\n")
                writer.write("Server: LensCast\r\n")
                writer.write("Date: ${rfc1123Now()}\r\n")
                for ((key, value) in headers) {
                    writer.write("$key: $value\r\n")
                }
                if (body != null) {
                    writer.write("Content-Length: ${body.size}\r\n")
                }
                writer.write("\r\n")
                writer.flush()
                if (body != null) {
                    output.write(body)
                    output.flush()
                }
            }
        }

        private fun rfc1123Now(): String = checkNotNull(RFC_1123_FORMAT.get()).format(Date())
    }

    private enum class SessionState {
        INIT, READY, PLAYING
    }

    private class TrackState(
        val trackId: Int,
        var rtpChannel: Int,
        var rtcpChannel: Int,
        var isSetup: Boolean = false,
    )

    companion object {
        private const val TAG = "RtspServer"

        const val DEFAULT_PORT = StreamDefaults.RTSP_PORT

        // ── Session lifecycle constants (one home) ──
        // MAX_CLIENTS caps concurrent client connections; the accept loop rejects beyond it.
        private const val MAX_CLIENTS = 4
        // SESSION_TIMEOUT_MS is the enforced idle timeout (socket read timeout and
        // the handle() loop check). We advertise a slightly smaller timeout in the
        // SETUP "Session" header so an idle-but-alive client times itself out
        // before we would drop it — the 5s skew is deliberate grace.
        private const val SESSION_TIMEOUT_MS = 65_000L
        private const val SESSION_TIMEOUT_HEADER_SECONDS = 60L
        private const val RTCP_SR_INTERVAL_MS = 5_000L

        // Header lines buffered per request before the connection is dropped —
        // generous against every real request, hostile-input bound otherwise.
        private const val MAX_REQUEST_LINES = 64

        /** The RTP media clock rate for video (main and sub), per RFC 3551. */
        private const val VIDEO_RTP_CLOCK_HZ = 90_000L

        private val RFC_1123_FORMAT = object : ThreadLocal<SimpleDateFormat>() {
            override fun initialValue(): SimpleDateFormat {
                return SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("GMT")
                }
            }
        }
    }
}
