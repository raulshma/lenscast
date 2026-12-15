package com.raulshma.lenscast.streaming.srt

import com.raulshma.lenscast.streaming.EncodedSource
import com.raulshma.lenscast.streaming.rtsp.EncodedNalUnit
import com.raulshma.lenscast.streaming.rtsp.RtspVideoCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.SocketAddress
import java.net.SocketException
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The publisher's API-mode negotiation against a scripted fake socket that
 * behaves like a stream-mode libsrt listener: the first (message-mode)
 * conclusion is answered with a `SRT_REJ_MESSAGEAPI` reject packet, and
 * the publisher must flip its HSREQ declaration to STREAM and connect on
 * the retry — instead of timing out the handshake on every attempt.
 * (The wire layouts themselves are pinned in [SrtHandshakeTest]; this
 * pins the publisher's reaction to the reject.)
 */
class SrtPublisherTest {

    private class FakeSource : EncodedSource {
        override val sps: ByteArray = byteArrayOf(0x67, 0x64, 0x00, 0x1F)
        override val pps: ByteArray = byteArrayOf(0x68.toByte(), 0xEB.toByte(), 0xEC.toByte())
        override val vps: ByteArray? = null
        override val videoCodec: RtspVideoCodec = RtspVideoCodec.H264
        override val audioSpecificConfig: ByteArray = byteArrayOf(0x12, 0x10)
        override fun requestKeyFrame() = Unit
    }

    /** A socket that answers handshakes from a script and records every send. */
    private class ScriptedSocket : DatagramSocket() {
        val sent = CopyOnWriteArrayList<ByteArray>()
        private val inbox = ConcurrentLinkedQueue<ByteArray>()

        @Volatile private var closed = true

        override fun connect(address: SocketAddress?) {
            closed = false
        }

        override fun close() {
            closed = true
        }

        override fun send(packet: DatagramPacket) {
            val bytes = packet.data.copyOfRange(packet.offset, packet.offset + packet.length)
            sent.add(bytes)
            respondTo(bytes)
        }

        override fun receive(packet: DatagramPacket) {
            val deadline = System.nanoTime() + 300_000_000L
            while (System.nanoTime() < deadline) {
                if (closed) throw SocketException("Socket closed")
                val next = inbox.poll()
                if (next != null) {
                    System.arraycopy(next, 0, packet.data, packet.offset, next.size)
                    packet.setLength(next.size)
                    return
                }
                Thread.sleep(10)
            }
            if (closed) throw SocketException("Socket closed")
            throw SocketTimeoutException("scripted timeout")
        }

        private fun respondTo(bytes: ByteArray) {
            if (bytes.size < 16 || bytes[0].toInt() and 0x80 == 0) return // data packet: no reply
            val type = readU16(bytes, 0) and 0x7FFF
            if (type != SrtPacket.TYPE_HANDSHAKE || bytes.size < 64) return
            val reqType = readU32(bytes, 36)
            val callerSockId = readU32(bytes, 40)
            when (reqType) {
                // libsrt echoes the CALLER's socket id in the induction
                // response body; its own id only appears from the
                // conclusion response on — mirror that here.
                SrtPacket.HS_INDUCTION -> inbox.add(
                    handshakeResponse(reqType = 1, callerSockId = callerSockId, bodySockId = callerSockId, cookie = COOKIE),
                )
                SrtPacket.HS_CONCLUSION -> {
                    val hsReqFlags = readU32(bytes, 16 + 48 + 8)
                    if (hsReqFlags and SrtPacket.SRT_FLAG_STREAM == 0) {
                        // Stream-mode listener: message declaration rejected.
                        inbox.add(
                            handshakeResponse(
                                reqType = SrtPacket.HS_FAILURE_TYPES + SrtPacket.REJECT_MESSAGEAPI,
                                callerSockId = callerSockId,
                                bodySockId = PEER_SOCK_ID,
                                cookie = COOKIE,
                            ),
                        )
                    } else {
                        inbox.add(
                            handshakeResponse(
                                reqType = SrtPacket.HS_CONCLUSION,
                                callerSockId = callerSockId,
                                bodySockId = PEER_SOCK_ID,
                                cookie = COOKIE,
                            ),
                        )
                    }
                }
            }
        }

        private fun handshakeResponse(reqType: Int, callerSockId: Int, bodySockId: Int, cookie: Int): ByteArray {
            val out = ByteArray(16 + 48)
            writeU16(out, 0, 0x8000 or SrtPacket.TYPE_HANDSHAKE)
            writeU32(out, 8, 0x00000100) // timestamp
            writeU32(out, 12, callerSockId) // dst = the caller's socket id
            writeU32(out, 16, SrtPacket.HS_VERSION_SRT)
            writeU32(out, 20, SrtPacket.HS_MAGIC)
            writeU32(out, 24, 0x01020304) // ISN
            writeU32(out, 28, 1500)
            writeU32(out, 32, 8192)
            writeU32(out, 36, reqType)
            writeU32(out, 40, bodySockId)
            writeU32(out, 44, cookie)
            return out
        }

        companion object {
            const val COOKIE = 0x11223344
            const val PEER_SOCK_ID = 0x0ABCDEF1.toInt()
        }
    }

    private fun conclusionFlags(packet: ByteArray): Int = readU32(packet, 16 + 48 + 8)

    private fun hsReqType(packet: ByteArray): Int = readU32(packet, 36)

    @Test
    fun `a MESSAGEAPI reject flips the next handshake to stream mode and connects`() {
        val socket = ScriptedSocket()
        val statuses = CopyOnWriteArrayList<SrtStatus>()
        val publisher = SrtPublisher(
            url = SrtUrl.parse("srt://127.0.0.1:9000?streamid=live/nokiatest")!!,
            source = FakeSource(),
            onStatus = { statuses.add(it) },
            socketFactory = { socket },
        )
        try {
            publisher.start()
            val deadline = System.currentTimeMillis() + 20_000
            var conclusions: List<ByteArray> = emptyList()
            while (System.currentTimeMillis() < deadline) {
                conclusions = socket.sent.filter { hsReqTypeOrNull(it) == SrtPacket.HS_CONCLUSION }
                if (conclusions.size >= 2 && publisher.status() == SrtStatus.Connected) break
                Thread.sleep(100)
            }
            assertEquals("expected two conclusion attempts (message, then stream)", 2, conclusions.size)
            assertEquals(
                "first declaration is message mode",
                SrtPacket.SRT_ADVERTISED_FLAGS,
                conclusionFlags(conclusions[0]),
            )
            assertEquals(
                "retry after the MESSAGEAPI reject declares stream mode",
                SrtPacket.SRT_ADVERTISED_FLAGS or SrtPacket.SRT_FLAG_STREAM,
                conclusionFlags(conclusions[1]),
            )
            assertEquals(SrtStatus.Connected, publisher.status())

            // Established-session packets must address the listener's
            // socket id from its CONCLUSION response — not the caller id
            // the induction response echoes (the mux drops either mismatch).
            publisher.feedVideo(listOf(EncodedNalUnit(data = byteArrayOf(0x67, 0x64, 0x00, 0x1F), isKeyFrame = true)))
            val dataDeadline = System.currentTimeMillis() + 10_000
            var dataPacket: ByteArray? = null
            while (System.currentTimeMillis() < dataDeadline && dataPacket == null) {
                dataPacket = socket.sent.firstOrNull { it.isNotEmpty() && (it[0].toInt() and 0x80) == 0 }
                if (dataPacket == null) Thread.sleep(100)
            }
            assertTrue(
                "data dst id is the listener's conclusion socket id",
                dataPacket?.let { readU32(it, 12) } == ScriptedSocket.PEER_SOCK_ID,
            )
        } finally {
            publisher.stop()
        }
    }

    private fun hsReqTypeOrNull(packet: ByteArray): Int? =
        if (packet.size >= 64 && (packet[0].toInt() and 0x80) != 0 && (readU16(packet, 0) and 0x7FFF) == SrtPacket.TYPE_HANDSHAKE) {
            hsReqType(packet)
        } else {
            null
        }

}

// ── byte helpers (file-level: the nested fake socket uses them too) ──

private fun readU16(b: ByteArray, o: Int): Int = ((b[o].toInt() and 0xFF) shl 8) or (b[o + 1].toInt() and 0xFF)

private fun readU32(b: ByteArray, o: Int): Int =
    (b[o].toInt() and 0xFF) shl 24 or
        ((b[o + 1].toInt() and 0xFF) shl 16) or
        ((b[o + 2].toInt() and 0xFF) shl 8) or
        (b[o + 3].toInt() and 0xFF)

private fun writeU16(b: ByteArray, o: Int, v: Int) {
    b[o] = (v shr 8).toByte()
    b[o + 1] = v.toByte()
}

private fun writeU32(b: ByteArray, o: Int, v: Int) {
    b[o] = (v shr 24).toByte()
    b[o + 1] = (v shr 16).toByte()
    b[o + 2] = (v shr 8).toByte()
    b[o + 3] = v.toByte()
}
