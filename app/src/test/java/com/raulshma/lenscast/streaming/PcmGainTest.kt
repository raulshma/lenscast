package com.raulshma.lenscast.streaming

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The camera-mic +6 dB boost (issue #48): silence stays zero, quiet speech
 * doubles, loud speech compresses instead of clipping, the ramp glides,
 * and the input buffer is never mutated (the detection tap may hold it).
 */
class PcmGainTest {

    private fun pcm(vararg samples: Int): ByteArray {
        val buffer = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (sample in samples) buffer.putShort(sample.toShort())
        return buffer.array()
    }

    private fun shortAt(bytes: ByteArray, index: Int): Int =
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).getShort(index * 2).toInt()

    @Test
    fun `silence stays zero under the boost`() {
        val gain = PcmGainBoost()
        val out = gain.applyPcm16Le(pcm(0, 0, 0, 0), PcmGainBoost.BOOST_GAIN)
        assertArrayEquals(pcm(0, 0, 0, 0), out)
    }

    @Test
    fun `quiet speech doubles once the ramp completes`() {
        val gain = PcmGainBoost()
        // Long enough to finish the 100 ms ramp, then a steady quiet tone.
        val warmup = IntArray(PcmGainBoost.RAMP_SAMPLES.toInt()) { 1000 }
        gain.applyPcm16Le(pcm(*warmup), PcmGainBoost.BOOST_GAIN)
        val out = gain.applyPcm16Le(pcm(1000, -1000, 500), PcmGainBoost.BOOST_GAIN)
        assertEquals(2000, shortAt(out, 0))
        assertEquals(-2000, shortAt(out, 1))
        assertEquals(1000, shortAt(out, 2))
    }

    @Test
    fun `the ramp starts near unity instead of jumping`() {
        val gain = PcmGainBoost()
        val out = gain.applyPcm16Le(pcm(10000), PcmGainBoost.BOOST_GAIN)
        val first = shortAt(out, 0)
        assertTrue("first sample $first should still be near unity", first in 9000..11000)
    }

    @Test
    fun `loud speech compresses instead of hard clipping`() {
        val gain = PcmGainBoost()
        val warmup = IntArray(PcmGainBoost.RAMP_SAMPLES.toInt()) { 30000 }
        gain.applyPcm16Le(pcm(*warmup), PcmGainBoost.BOOST_GAIN)
        val out = gain.applyPcm16Le(pcm(30000, 32767, -32768), PcmGainBoost.BOOST_GAIN)
        for (i in 0..2) {
            val sample = shortAt(out, i)
            assertTrue(sample in -32768..32767)
        }
        // ×2 of 30000 soft-limits well below full scale but above the knee.
        assertTrue(shortAt(out, 0) in PcmGainBoost.LIMITER_KNEE.toInt()..32767)
        // Monotonic: louder in, louder (or equal) out — never a wrap-around.
        assertTrue(shortAt(out, 1) >= shortAt(out, 0))
    }

    @Test
    fun `the input buffer is never mutated`() {
        val gain = PcmGainBoost()
        val input = pcm(1000, -2000, 30000)
        val snapshot = input.copyOf()
        gain.applyPcm16Le(input, PcmGainBoost.BOOST_GAIN)
        assertArrayEquals(snapshot, input)
    }

    @Test
    fun `toggling back to unity ramps down without a click`() {
        val gain = PcmGainBoost()
        val warmup = IntArray(PcmGainBoost.RAMP_SAMPLES.toInt()) { 1000 }
        gain.applyPcm16Le(pcm(*warmup), PcmGainBoost.BOOST_GAIN)
        val firstBack = gain.applyPcm16Le(pcm(1000), PcmGainBoost.UNITY)
        // Still near the boosted gain on the first sample back — a glide.
        assertTrue(shortAt(firstBack, 0) > 1500)
        val settle = IntArray(PcmGainBoost.RAMP_SAMPLES.toInt()) { 1000 }
        val out = gain.applyPcm16Le(pcm(*settle), PcmGainBoost.UNITY)
        assertEquals(1000, shortAt(out, out.size / 2 - 1))
    }
}
