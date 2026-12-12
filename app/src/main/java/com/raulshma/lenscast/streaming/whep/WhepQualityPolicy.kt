package com.raulshma.lenscast.streaming.whep

import com.raulshma.lenscast.core.NetworkQualityMonitor.NetworkQualityLevel

/**
 * The WHEP lane's network verdict, pure (issue #41): where a viewer's
 * session sits on the quality ladder, from the two facts only the viewer's
 * own receiver reports can tell the sender — the round trip of its RTCP
 * receiver reports, and the share of packets it never got. Sibling of
 * [com.raulshma.lenscast.core.NetworkAdaptationPolicy], which grades
 * throughput; the WebRTC preview has no throughput sample of its own
 * (libwebrtc paces its own sends), so its ladder runs on these instead.
 *
 * Each input is graded on its own ladder and the answer is the worse of the
 * two rungs — one bad input is enough to see it. An input the reports have
 * not carried yet is skipped rather than assumed good; with neither there
 * is no verdict at all (null), which the wire omits and the dashboard shows
 * as a dash.
 */
object WhepQualityPolicy {

    /** Round-trip rungs, in milliseconds: at or under each is its level. */
    const val EXCELLENT_RTT_MS = 100.0
    const val GOOD_RTT_MS = 200.0
    const val FAIR_RTT_MS = 350.0
    const val POOR_RTT_MS = 600.0

    /** Packet-loss rungs, in percent of the packets sent: at or under each is its level. */
    const val EXCELLENT_LOSS_PERCENT = 1.0
    const val GOOD_LOSS_PERCENT = 3.0
    const val FAIR_LOSS_PERCENT = 5.0
    const val POOR_LOSS_PERCENT = 10.0

    /**
     * The level for a session whose round trip is [roundTripTimeMs] and
     * which lost [packetLossPercent] of its packets. Either may be null (not
     * reported yet), and an unusable value — not finite, or negative — reads
     * as not reported.
     */
    fun levelFor(roundTripTimeMs: Double?, packetLossPercent: Double?): NetworkQualityLevel? {
        val byRtt = usable(roundTripTimeMs)?.let(::levelForRoundTrip)
        val byLoss = usable(packetLossPercent)?.let(::levelForLoss)
        return if (byRtt == null) byLoss else if (byLoss == null) byRtt else worseOf(byRtt, byLoss)
    }

    /** The round-trip ladder alone. */
    fun levelForRoundTrip(roundTripTimeMs: Double): NetworkQualityLevel = when {
        roundTripTimeMs <= EXCELLENT_RTT_MS -> NetworkQualityLevel.EXCELLENT
        roundTripTimeMs <= GOOD_RTT_MS -> NetworkQualityLevel.GOOD
        roundTripTimeMs <= FAIR_RTT_MS -> NetworkQualityLevel.FAIR
        roundTripTimeMs <= POOR_RTT_MS -> NetworkQualityLevel.POOR
        else -> NetworkQualityLevel.CRITICAL
    }

    /** The packet-loss ladder alone. */
    fun levelForLoss(packetLossPercent: Double): NetworkQualityLevel = when {
        packetLossPercent <= EXCELLENT_LOSS_PERCENT -> NetworkQualityLevel.EXCELLENT
        packetLossPercent <= GOOD_LOSS_PERCENT -> NetworkQualityLevel.GOOD
        packetLossPercent <= FAIR_LOSS_PERCENT -> NetworkQualityLevel.FAIR
        packetLossPercent <= POOR_LOSS_PERCENT -> NetworkQualityLevel.POOR
        else -> NetworkQualityLevel.CRITICAL
    }

    /** The lower of two rungs: the levels are ordered best first. */
    private fun worseOf(first: NetworkQualityLevel, second: NetworkQualityLevel): NetworkQualityLevel =
        if (first.ordinal >= second.ordinal) first else second

    private fun usable(value: Double?): Double? = value?.takeIf { it.isFinite() && it >= 0.0 }
}
