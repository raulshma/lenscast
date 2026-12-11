package com.raulshma.lenscast.streaming.rtsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AbstractVideoRtpPacketizerTest {

    /** A test subclass whose fragment header is [headerSize] bytes, whatever the contract expects. */
    private fun packetizerReturning(headerSize: Int): AbstractVideoRtpPacketizer =
        object : AbstractVideoRtpPacketizer() {
            override val nalHeaderSize: Int = 1

            override fun fragmentHeader(nalUnit: ByteArray, first: Boolean, last: Boolean): ByteArray =
                ByteArray(headerSize)
        }

    @Test
    fun `fragmentation rejects a fragment header of the wrong size`() {
        // Over MAX_PACKET_SIZE (1400), so packetizeNalUnit takes the fragmentation path.
        val nal = ByteArray(2000).also { it[0] = 0x67 }

        assertThrows(IllegalArgumentException::class.java) {
            packetizerReturning(headerSize = 3).packetizeNalUnit(nal, 0, marker = true)
        }
        assertThrows(IllegalArgumentException::class.java) {
            packetizerReturning(headerSize = 1).packetizeNalUnit(nal, 0, marker = true)
        }
    }

    @Test
    fun `a correct-sized fragment header fragments normally`() {
        // nalHeaderSize 1 expects a 2-byte fragment header — the H.264 FU-A size.
        val nal = ByteArray(2000).also { it[0] = 0x67 }
        val packets = packetizerReturning(headerSize = 2).packetizeNalUnit(nal, 0, marker = true)

        assertTrue(packets.size > 1)
        // First fragment fills the 1400-byte packet: 12 RTP + 2 FU header + 1386 payload.
        assertEquals(1400, packets.first().size)
    }
}
