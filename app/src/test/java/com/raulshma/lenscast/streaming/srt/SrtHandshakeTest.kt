package com.raulshma.lenscast.streaming.srt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The SRT caller handshake, pinned byte-for-byte against libsrt's own
 * layout (`handshake.h`/`packet.h` — the implementation real listeners
 * run) and round-tripped through the parsers: the induction request's
 * exact field values, a libsrt-shaped induction response (Version 5,
 * magic 0x4A17, cookie), the conclusion request with its HSREQ extension
 * block, and the HSRESP parse.
 *
 * The pinned values are libsrt's, not the draft's: request types are
 * `URQ_INDUCTION = 1` / `URQ_CONCLUSION = -1`, the HSREQ flag is `BIT(0)`
 * of the type word's low half, and the handshake body is 48 bytes
 * (`m_iContentSize`) — the earlier draft-derived pins (type 2, flag
 * 0x8000, 52-byte body) described packets no libsrt listener accepts,
 * which is how the publisher shipped handshake-broken while these tests
 * stayed green. The literals below are the regression pin.
 */
class SrtHandshakeTest {

    @Test
    fun `the induction request matches the spec field table byte for byte`() {
        val packet = SrtPacket.inductionRequest(
            timestampUs = 0x11223344L,
            socketId = 0x0A0B0C0D.toInt(),
            initialSequence = 0x55667788,
        )

        // Control header: F=1, type 0 (handshake), subtype 0, type-specific 0.
        assertEquals(0x8000, ((packet[0].toInt() and 0xFF) shl 8) or (packet[1].toInt() and 0xFF))
        assertEquals(0, ((packet[2].toInt() and 0xFF) shl 8) or (packet[3].toInt() and 0xFF))
        assertEquals(0, readU32(packet, 4))
        assertEquals(0x11223344L, readU32(packet, 8).toLong() and 0xFFFFFFFFL)
        assertEquals(0, readU32(packet, 12)) // dst socket id 0 = connection request

        // Handshake struct (48 bytes): Version 4, Encryption 0, type word = UDT_DGRAM (2).
        assertEquals(4, readU32(packet, 16))
        assertEquals(0, readU16(packet, 20))
        assertEquals(2, readU16(packet, 22))
        assertEquals(0x55667788, readU32(packet, 24)) // ISN
        assertEquals(1500, readU32(packet, 28)) // MTU
        assertEquals(8192, readU32(packet, 32)) // flow window
        assertEquals(1, readU32(packet, 36)) // request type = URQ_INDUCTION
        assertEquals(0x0A0B0C0D, readU32(packet, 40)) // our socket id
        assertEquals(0, readU32(packet, 44)) // cookie 0
        // Peer IP: 16 zero bytes.
        for (offset in 48 until 64) {
            assertEquals(0, packet[offset].toInt())
        }
        // No extension blocks on induction.
        assertEquals(16 + 48, packet.size)
    }

    /** The 48-byte handshake struct out of the control frame's payload. */
    private fun payloadOf(packet: ByteArray): ByteArray = packet.copyOfRange(16, packet.size)

    @Test
    fun `an induction response parses into cookie and peer socket id`() {
        val response = knownInductionResponse()
        val handshake = SrtPacket.handshakeFrom(payloadOf(response))
        assertNotNull(handshake)
        with(handshake!!) {
            assertEquals(SrtPacket.HS_VERSION_SRT, version)
            assertEquals(SrtPacket.HS_MAGIC, extensionField)
            assertEquals(SrtPacket.HS_INDUCTION, handshakeType)
            assertEquals(0x1D2E3F40, socketId) // the listener's socket id
            assertEquals(0x05FA0C31, cookie) // the cookie the conclusion must echo
        }
    }

    @Test
    fun `the conclusion request echoes the cookie and carries the HSREQ block`() {
        val packet = SrtPacket.conclusionRequest(
            timestampUs = 0x000000FFL,
            socketId = 0x0A0B0C0D.toInt(),
            cookie = 0x05FA0C31,
            initialSequence = 0x55667788,
        )

        // Header id word on a handshake REQUEST is 0 (libsrt's caller does
        // the same): the listener mux routes requests by address, and a
        // nonzero id reads as "for an established socket" and is dropped.
        assertEquals(0, readU32(packet, 12))
        assertEquals(5, readU32(packet, 16)) // Version 5 on the conclusion
        // HSREQ extension flag: BIT(0) of the type word's low half (libsrt
        // HS_EXT_HSREQ) — pinned as the literal 1, not just via the constant.
        assertEquals(1, SrtPacket.HS_EXT_HSREQ)
        assertEquals(1, readU16(packet, 22))
        assertEquals(-1, readU32(packet, 36)) // request type = URQ_CONCLUSION (-1, libsrt verbatim)
        assertEquals(0x05FA0C31, readU32(packet, 44)) // the echoed cookie

        // The HSREQ extension block: type 1, four words.
        val ext = 16 + 48
        assertEquals(1, readU16(packet, ext))
        assertEquals(4, readU16(packet, ext + 2))
        assertEquals(SrtPacket.SRT_VERSION, readU32(packet, ext + 4))
        // TSBPDSND | TSBPDRCV | CRYPT — message-API declaration (the
        // ffmpeg/GStreamer ingest default); STREAM joins only after a
        // listener MESSAGEAPI-rejects this declaration (publisher flip).
        assertEquals(0x07, SrtPacket.SRT_ADVERTISED_FLAGS)
        assertEquals(SrtPacket.SRT_ADVERTISED_FLAGS, readU32(packet, ext + 8))
        assertEquals(SrtPacket.LATENCY_MS, readU16(packet, ext + 12))
        assertEquals(SrtPacket.LATENCY_MS, readU16(packet, ext + 14))
        assertEquals(ext + 20, packet.size)
    }

    @Test
    fun `stream mode adds the STREAM bit to the HSREQ flags`() {
        val packet = SrtPacket.conclusionRequest(
            timestampUs = 0x000000FFL,
            socketId = 0x0A0B0C0D.toInt(),
            cookie = 0x05FA0C31,
            initialSequence = 0x55667788,
            streamMode = true,
        )
        val ext = 16 + 48
        assertEquals(0x47, readU32(packet, ext + 8)) // base flags | SRT_FLAG_STREAM
    }

    @Test
    fun `a configured stream id rides the conclusion in libsrt word-swap form`() {
        val packet = SrtPacket.conclusionRequest(
            timestampUs = 0x000000FFL,
            socketId = 0x0A0B0C0D.toInt(),
            cookie = 0x05FA0C31,
            initialSequence = 0x55667788,
            streamId = "abcdefghij",
        )

        // After the HSREQ block: type 5, three words, each 4-byte chunk of
        // the zero-padded id byte-reversed (libsrt's ItoHLA convention):
        // "abcd"→"dcba", "efgh"→"hgfe", "ij\0\0"→"\0\0ji".
        val ext = 16 + 48 + 20
        assertEquals(5, readU16(packet, ext))
        assertEquals(3, readU16(packet, ext + 2))
        val expected = byteArrayOf(
            0x64, 0x63, 0x62, 0x61,
            0x68, 0x67, 0x66, 0x65,
            0x00, 0x00, 0x6A, 0x69,
        )
        expected.forEachIndexed { i, byte -> assertEquals(byte, packet[ext + 4 + i]) }
        assertEquals(ext + 4 + 12, packet.size)
    }

    @Test
    fun `a conclusion response parses and its HSRESP yields the peer config`() {
        val response = knownConclusionResponse()
        val handshake = SrtPacket.handshakeFrom(payloadOf(response))
        assertNotNull(handshake)
        assertEquals(SrtPacket.HS_CONCLUSION, handshake!!.handshakeType)

        val peer = SrtPacket.hsRespFrom(payloadOf(response))
        assertNotNull(peer)
        assertEquals(SrtPacket.SRT_VERSION, peer!!.version)
        assertEquals(0x07, peer.flags)
        assertEquals(120, peer.latencyMs)
    }

    @Test
    fun `a legacy version-4 induction response still parses`() {
        val response = knownInductionResponse().clone()
        // Version (u32 at 16) 5 → 4: the low byte carries the value;
        // Extension Field (u16 at 22) magic → 0.
        response[19] = 4
        response[22] = 0
        response[23] = 0
        val handshake = SrtPacket.handshakeFrom(payloadOf(response))
        assertNotNull(handshake)
        assertEquals(4, handshake!!.version)
        assertEquals(0x05FA0C31, handshake.cookie)
    }

    @Test
    fun `junk or truncated handshakes are rejected, never crash`() {
        assertNull(SrtPacket.handshakeFrom(ByteArray(47)))
        assertNull(SrtPacket.handshakeFrom(ByteArray(0)))
        val junk = ByteArray(48) { it.toByte() }
        assertNull(SrtPacket.handshakeFrom(junk)) // version 0x03020100 is neither 4 nor 5
        // The HSRESP scan tolerates truncation inside the extension area.
        assertNull(SrtPacket.hsRespFrom(payloadOf(knownInductionResponse())))
    }

    // ── recorded-form fixtures (spec-assembled, libsrt-shaped) ──

    /** An induction response the way a libsrt listener sends it (48-byte body). */
    private fun knownInductionResponse(): ByteArray {
        val out = ByteArray(16 + 48)
        writeU16(out, 0, 0x8000 or SrtPacket.TYPE_HANDSHAKE)
        writeU32(out, 8, 0x00000100) // timestamp
        writeU32(out, 12, 0x0A0B0C0D) // dst = the caller's socket id
        writeU32(out, 16, 5) // Version 5
        writeU32(out, 20, 0x00004A17) // Encryption 0 | Extension Field magic
        writeU32(out, 24, 0x55667788) // ISN
        writeU32(out, 28, 1500)
        writeU32(out, 32, 8192)
        writeU32(out, 36, SrtPacket.HS_INDUCTION)
        writeU32(out, 40, 0x1D2E3F40) // the listener's socket id
        writeU32(out, 44, 0x05FA0C31) // the cookie
        return out
    }

    /** A conclusion response with an HSRESP block (version, flags, latency). */
    private fun knownConclusionResponse(): ByteArray {
        val out = knownInductionResponse()
        writeU32(out, 36, SrtPacket.HS_CONCLUSION)
        writeU32(out, 44, 0) // no cookie on the conclusion response
        val extended = out + ByteArray(20)
        val ext = 16 + 48
        writeU16(extended, ext, SrtPacket.EXT_HSRESP)
        writeU16(extended, ext + 2, 4)
        writeU32(extended, ext + 4, SrtPacket.SRT_VERSION)
        writeU32(extended, ext + 8, 0x07)
        writeU16(extended, ext + 12, 120)
        writeU16(extended, ext + 14, 120)
        return extended
    }

    // ── byte helpers (test-local; the parsers are the code under test) ──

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
}
