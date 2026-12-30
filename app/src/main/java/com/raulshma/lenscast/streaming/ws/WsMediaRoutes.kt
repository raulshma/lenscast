package com.raulshma.lenscast.streaming.ws

import android.util.Log
import com.raulshma.lenscast.streaming.AudioStreamingManager
import com.raulshma.lenscast.streaming.WebAuthGate
import fi.iki.elonen.NanoHTTPD.IHTTPSession
import fi.iki.elonen.NanoWSD.WebSocket
import fi.iki.elonen.NanoWSD.WebSocketFrame
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

/**
 * The WebSocket media routes on the streaming server's port: `/ws/video`
 * pushes H.264 or H.265 AUs (length-prefixed, configured via a cached avcC or
 * hvcC) for WebCodecs playback — sub-second latency at a fraction of MJPEG's
 * bandwidth — and `/ws/talkback` takes continuous PCM16 chunks for
 * push-to-talk. The sockets ride the main [com.raulshma.lenscast.streaming.StreamingServer]
 * (a NanoWSD, whose `openWebSocket` hands every `Connection: upgrade` request
 * here), so the dashboard's WS URLs are same-origin: one port, one reverse-
 * proxy hop, no sidecar socket.
 *
 * Handshakes pass the same [WebAuthGate] as the HTTP surface: auth off lets
 * everything through, auth on requires the session cookie (SameSite=Lax
 * keeps a cross-site page's handshake from attaching it). The handshake stays
 * cookie-only by design — browsers cannot set `Authorization`/`X-Api-Token`
 * headers on a WebSocket, so the read-only API-token path never applies to
 * the WebSocket paths; programmatic consumers use the HTTP surface instead. A
 * rejected handshake throws, which aborts the upgrade with an HTTP error — no
 * 101, no media.
 *
 * Video frames arrive through [feedVideo], one of the encoded-stream hub's
 * sinks alongside the RTSP and HLS paths. Clients joining mid-stream receive the
 * cached parameter sets with their config message and wait for the next
 * keyframe, so no keyframe storms are requested from the encoder. The config
 * message is self-describing — 'LCCF' carries an avcC (H.264), 'LCHC' an
 * hvcC (H.265) — so a browser that cannot decode HEVC can fail cleanly at
 * the config step instead of misparsing frames.
 */
class WsMediaRoutes(
    private val audioStreamingManager: AudioStreamingManager,
    private val authGate: WebAuthGate,
    /** Aggregate encoded-sink send samples (bytes, ms) from the WS video fan-out. */
    private val encodedSendTap: ((bytes: Int, durationMs: Long) -> Unit)? = null,
) {

    private val videoClients = CopyOnWriteArrayList<VideoSocket>()

    // Talkback hold ownership (issue #48): each talkback socket owns the
    // hold it opens. Tokens are positive and monotonically unique; 0 is
    // the audio manager's unowned/internal sentinel.
    private val nextTalkbackOwner = AtomicLong(1L)

    /**
     * The cached parameter sets + their codec identity as ONE immutable
     * record, published by a single volatile-reference swap. The retired
     * four-field cluster (three nullable arrays + a boolean) could be read
     * torn by a WS handshake joining mid codec flip — the HEVC flag already
     * written, the AVC SPS still cached — and the mismatched config frame
     * fails the client's decoder config step. Atomic now: a reader sees
     * either the whole AVC config or the whole HEVC one.
     */
    data class CachedVideoConfig(
        val isHevc: Boolean,
        /** HEVC only — the AVC pair carries no VPS. */
        val vps: ByteArray?,
        val sps: ByteArray,
        val pps: ByteArray,
    ) {
        fun matches(other: CachedVideoConfig): Boolean =
            isHevc == other.isHevc &&
                ((vps == null && other.vps == null) ||
                    (vps != null && other.vps != null && vps.contentEquals(other.vps))) &&
                sps.contentEquals(other.sps) &&
                pps.contentEquals(other.pps)

        fun toConfigPayload(): ByteArray? =
            if (isHevc) {
                val v = vps ?: return null
                WsVideoProtocol.hevcVideoConfig(v, sps, pps)
            } else {
                WsVideoProtocol.videoConfig(sps, pps)
            }
    }

    @Volatile private var cachedVideoConfig: CachedVideoConfig? = null

    /** The fan-out sink; wired once by the Streaming Manager at the RTSP output. */
    fun videoSink(): (List<com.raulshma.lenscast.streaming.rtsp.EncodedNalUnit>) -> Unit =
        { nalUnits -> feedVideo(nalUnits) }

    fun feedVideo(nalUnits: List<com.raulshma.lenscast.streaming.rtsp.EncodedNalUnit>) {
        if (nalUnits.isEmpty()) return
        val raw = nalUnits.map { it.data }
        // Codec/parameter-set detection per AU: the HEVC VPS/SPS/PPS triple is
        // only present in HEVC keyframes, the AVC SPS/PPS pair in H.264 ones.
        // Whenever parameter sets change (codec flip, resolution, or
        // orientation flip), update the cached config AND push a fresh
        // LCCF/LCHC config frame ahead of the keyframe to connected clients so
        // WebCodecs decoders reconfigure before decoding the new geometry.
        val previousConfig = cachedVideoConfig
        var configChanged = false
        val hevcSets = WsVideoProtocol.extractHevcParameterSets(raw)
        when {
            hevcSets != null -> {
                val next = CachedVideoConfig(isHevc = true, vps = hevcSets.vps, sps = hevcSets.sps, pps = hevcSets.pps)
                if (previousConfig == null || !previousConfig.matches(next)) {
                    cachedVideoConfig = next
                    configChanged = previousConfig != null
                }
            }
            else -> WsVideoProtocol.extractParameterSets(raw)?.let { (sps, pps) ->
                val next = CachedVideoConfig(isHevc = false, vps = null, sps = sps, pps = pps)
                if (previousConfig == null || !previousConfig.matches(next)) {
                    cachedVideoConfig = next
                    configChanged = previousConfig != null
                }
            }
        }
        if (videoClients.isEmpty()) return
        val configFrame = if (configChanged) {
            cachedVideoConfig?.toConfigPayload()?.let {
                WebSocketFrame(WebSocketFrame.OpCode.Binary, true, it)
            }
        } else {
            null
        }
        val isKey = WsVideoProtocol.containsKeyframe(nalUnits)
        val wsFrame = WebSocketFrame(
            WebSocketFrame.OpCode.Binary, true,
            WsVideoProtocol.videoFrameAvcc(WsVideoProtocol.nalUnitsToAvcc(raw), isKey),
        )
        // The fan-out doubles as the adaptive encoded-bitrate tap: frame bytes
        // handed to clients over the send loop's wall time.
        var sentBytes = 0L
        val sendStartNanos = System.nanoTime()
        videoClients.forEach { client ->
            runCatching {
                if (configFrame != null) {
                    client.sendFrame(configFrame)
                }
                client.sendFrame(wsFrame)
                sentBytes += wsFrame.binaryPayload?.size ?: 0
            }
        }
        val sendDurationMs = (System.nanoTime() - sendStartNanos) / 1_000_000
        if (sentBytes > 0) {
            encodedSendTap?.invoke(sentBytes.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), sendDurationMs)
        }
    }

    /** Live /ws/video client count — the encoded-stream policy's WS input. */
    fun videoClientCount(): Int = videoClients.size

    /**
     * NanoWSD's handler thread reads the socket with NanoHTTPD's 5s
     * `SOCKET_READ_TIMEOUT`, and browsers send nothing after the handshake
     * — so an un-pinged video socket was closed ~5s in and the dashboard
     * preview froze for good (issue #23, every browser). A server Ping every
     * [KEEPALIVE_INTERVAL_MS] makes the browser answer with a Pong, which
     * resets the read window. Pings ride [WebSocket.ping] (sendFrame), so
     * they serialize with the video frames. Ends when the socket closes or
     * a write fails; [stopKeepAlive] interrupts a sleeping waiter.
     */
    private fun startKeepAlive(socket: WebSocket): Thread {
        val thread = Thread({
            while (socket.isOpen) {
                try {
                    Thread.sleep(KEEPALIVE_INTERVAL_MS)
                } catch (_: InterruptedException) {
                    return@Thread
                }
                if (!socket.isOpen) return@Thread
                if (runCatching { socket.ping(KEEPALIVE_PING) }.isFailure) return@Thread
            }
        }, "ws-keepalive")
        thread.isDaemon = true
        thread.start()
        return thread
    }

    private fun stopKeepAlive(thread: Thread?) {
        thread?.interrupt()
    }

    /** The transport's single upgrade entry: path gate, cookie gate, then the socket. */
    fun openWebSocket(handshake: IHTTPSession): WebSocket {
        val path = handshake.uri?.substringBefore("?") ?: ""
        if (path != VIDEO_PATH && path != TALKBACK_PATH) {
            throw IllegalArgumentException("Unknown WS path: $path")
        }
        if (!authGate.authenticate(handshake.headers["cookie"])) {
            throw IllegalStateException("WS handshake rejected on $path: authentication required")
        }
        return when (path) {
            VIDEO_PATH -> VideoSocket(handshake)
            else -> TalkbackSocket(handshake)
        }
    }

    private inner class VideoSocket(handshake: IHTTPSession) : WebSocket(handshake) {
        private var keepAlive: Thread? = null

        init {
            videoClients.add(this)
        }

        override fun onOpen() {
            // One atomic read: the config is either the whole AVC one or the
            // whole HEVC one — never a flip-torn mix (see CachedVideoConfig).
            when (val config = cachedVideoConfig) {
                null -> Unit // joined before the first keyframe: config follows the next AU
                else -> runCatching {
                    val payload = config.toConfigPayload() ?: return@runCatching
                    sendFrame(WebSocketFrame(WebSocketFrame.OpCode.Binary, true, payload))
                }
            }
            keepAlive = startKeepAlive(this)
            Log.d(TAG, "WS video client connected (${videoClients.size})")
        }

        override fun onClose(code: WebSocketFrame.CloseCode, reason: String?, initiatedByRemote: Boolean) {
            stopKeepAlive(keepAlive)
            keepAlive = null
            videoClients.remove(this)
            Log.d(TAG, "WS video client gone (${videoClients.size})")
        }

        override fun onMessage(message: WebSocketFrame) = Unit

        override fun onPong(pong: WebSocketFrame) = Unit

        override fun onException(exception: java.io.IOException) {
            Log.w(TAG, "WS video client error: ${exception.message}")
        }
    }

    private inner class TalkbackSocket(handshake: IHTTPSession) : WebSocket(handshake) {
        private val ownerId: Long = nextTalkbackOwner.getAndIncrement()
        private var keepAlive: Thread? = null

        override fun onOpen() {
            keepAlive = startKeepAlive(this)
        }

        override fun onClose(code: WebSocketFrame.CloseCode, reason: String?, initiatedByRemote: Boolean) {
            stopKeepAlive(keepAlive)
            keepAlive = null
            // Only THIS socket's own hold ends — a second socket closing
            // must never tear down the active holder's stream.
            audioStreamingManager.stopTalkback(ownerId)
        }

        override fun onMessage(message: WebSocketFrame) {
            // First binary after a gap (re)opens the speaker stream; the
            // client signals end-of-talk with a zero-length payload or a
            // text "stop".
            when (message.opCode) {
                WebSocketFrame.OpCode.Binary -> {
                    val payload = message.binaryPayload ?: return
                    if (payload.isEmpty()) {
                        audioStreamingManager.stopTalkback(ownerId)
                    } else {
                        audioStreamingManager.playUplink(payload, ownerId)
                    }
                }
                WebSocketFrame.OpCode.Text -> {
                    if (message.textPayload == "stop") audioStreamingManager.stopTalkback(ownerId)
                }
                else -> Unit
            }
        }

        override fun onPong(pong: WebSocketFrame) = Unit

        override fun onException(exception: java.io.IOException) {
            Log.w(TAG, "WS talkback error: ${exception.message}")
            audioStreamingManager.stopTalkback(ownerId)
        }
    }

    companion object {
        private const val TAG = "WsMediaRoutes"
        const val VIDEO_PATH = "/ws/video"
        const val TALKBACK_PATH = "/ws/talkback"

        /** Comfortably inside NanoHTTPD's 5s socket read timeout. */
        private const val KEEPALIVE_INTERVAL_MS = 2_000L
        private val KEEPALIVE_PING = byteArrayOf(0)
    }
}
