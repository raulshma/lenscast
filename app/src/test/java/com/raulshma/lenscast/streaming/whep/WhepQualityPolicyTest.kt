package com.raulshma.lenscast.streaming.whep

import com.raulshma.lenscast.core.NetworkQualityMonitor.NetworkQualityLevel.CRITICAL
import com.raulshma.lenscast.core.NetworkQualityMonitor.NetworkQualityLevel.EXCELLENT
import com.raulshma.lenscast.core.NetworkQualityMonitor.NetworkQualityLevel.FAIR
import com.raulshma.lenscast.core.NetworkQualityMonitor.NetworkQualityLevel.GOOD
import com.raulshma.lenscast.core.NetworkQualityMonitor.NetworkQualityLevel.POOR
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The WHEP lane's network verdict ([WhepQualityPolicy]) — the two ladders a
 * WebRTC viewer's session is graded on (issue #41), and the rule that joins
 * them. The rungs answer in the vocabulary every other lane's level uses
 * (`NetworkQualityLevel`), so each boundary is pinned from both sides.
 */
class WhepQualityPolicyTest {

    // ── the round-trip ladder ──

    @Test
    fun `each round-trip rung is inclusive at its top`() {
        mapOf(
            0.0 to EXCELLENT,
            45.0 to EXCELLENT,
            100.0 to EXCELLENT,
            100.001 to GOOD,
            200.0 to GOOD,
            200.001 to FAIR,
            350.0 to FAIR,
            350.001 to POOR,
            600.0 to POOR,
            600.001 to CRITICAL,
            2_500.0 to CRITICAL,
        ).forEach { (ms, level) ->
            assertEquals("$ms ms", level, WhepQualityPolicy.levelForRoundTrip(ms))
        }
    }

    // ── the packet-loss ladder ──

    @Test
    fun `each loss rung is inclusive at its top`() {
        mapOf(
            0.0 to EXCELLENT,
            0.4 to EXCELLENT,
            1.0 to EXCELLENT,
            1.001 to GOOD,
            3.0 to GOOD,
            3.001 to FAIR,
            5.0 to FAIR,
            5.001 to POOR,
            10.0 to POOR,
            10.001 to CRITICAL,
            100.0 to CRITICAL,
        ).forEach { (percent, level) ->
            assertEquals("$percent%", level, WhepQualityPolicy.levelForLoss(percent))
        }
    }

    // ── joining them ──

    @Test
    fun `the verdict is the worse of the two rungs`() {
        // Both good…
        assertEquals(EXCELLENT, WhepQualityPolicy.levelFor(roundTripTimeMs = 45.0, packetLossPercent = 0.4))
        // …either one alone drags it down…
        assertEquals(FAIR, WhepQualityPolicy.levelFor(roundTripTimeMs = 45.0, packetLossPercent = 4.0))
        assertEquals(FAIR, WhepQualityPolicy.levelFor(roundTripTimeMs = 260.0, packetLossPercent = 0.4))
        assertEquals(CRITICAL, WhepQualityPolicy.levelFor(roundTripTimeMs = 45.0, packetLossPercent = 25.0))
        // …and when both are bad, the worse answers.
        assertEquals(CRITICAL, WhepQualityPolicy.levelFor(roundTripTimeMs = 250.0, packetLossPercent = 12.0))
        assertEquals(POOR, WhepQualityPolicy.levelFor(roundTripTimeMs = 450.0, packetLossPercent = 8.0))
    }

    @Test
    fun `one fact alone grades and the other is not assumed`() {
        // The viewer's receiver has reported the one and not the other: the
        // fact that is known still speaks.
        assertEquals(GOOD, WhepQualityPolicy.levelFor(roundTripTimeMs = 150.0, packetLossPercent = null))
        assertEquals(POOR, WhepQualityPolicy.levelFor(roundTripTimeMs = null, packetLossPercent = 7.0))
    }

    @Test
    fun `with neither fact there is no verdict`() {
        assertNull(WhepQualityPolicy.levelFor(roundTripTimeMs = null, packetLossPercent = null))
    }

    @Test
    fun `an unusable fact reads as not reported, never as a rung`() {
        // Not finite or negative: skipped like an absent one, so the other
        // fact still grades…
        assertEquals(EXCELLENT, WhepQualityPolicy.levelFor(roundTripTimeMs = Double.NaN, packetLossPercent = 0.5))
        assertEquals(FAIR, WhepQualityPolicy.levelFor(roundTripTimeMs = 260.0, packetLossPercent = -3.0))
        // …and alone it leaves no verdict — a NaN is not "EXCELLENT", nor is
        // a negative round trip "CRITICAL".
        assertNull(WhepQualityPolicy.levelFor(roundTripTimeMs = Double.NaN, packetLossPercent = null))
        assertNull(WhepQualityPolicy.levelFor(roundTripTimeMs = -1.0, packetLossPercent = null))
        assertNull(
            WhepQualityPolicy.levelFor(
                roundTripTimeMs = Double.POSITIVE_INFINITY,
                packetLossPercent = Double.NEGATIVE_INFINITY,
            ),
        )
    }
}
