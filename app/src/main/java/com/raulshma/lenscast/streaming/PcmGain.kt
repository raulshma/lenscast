package com.raulshma.lenscast.streaming

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The camera-mic gain switch's PCM16 math (issue #48): a +6 dB boost
 * (amplitude ×2) for quiet speech, applied AFTER sound detection has tapped
 * the raw chunk and only to unmuted outgoing PCM — detection thresholds
 * therefore never move, and a talkback-held (muted) chunk is never gained.
 *
 * Two safeguards ride along:
 * - a soft limiter above the −6 dBFS knee compresses peaks instead of
 *   hard-clipping them at ±32767;
 * - a short linear ramp (100 ms of samples) carries the gain between unity
 *   and the boost, so toggling the switch mid-speech never clicks.
 *
 * The transformer is stateful (the ramp position) and single-threaded by
 * contract: [AudioStreamingManager]'s reader thread is its only caller.
 * Once the ramp settles at unity the input passes through verbatim.
 */
class PcmGainBoost(sampleRateHz: Int = 16_000, channels: Int = 1) {
    private val rampSamples = (sampleRateHz.toLong() * channels / 10).coerceAtLeast(1L)

    /** The gain this ramp leg started from, its target, and progress in samples. */
    private var rampFrom: Float = UNITY
    private var rampTo: Float = UNITY
    private var rampPos: Long = rampSamples

    /**
     * Returns the input at settled unity, otherwise a new little-endian PCM16 buffer with [targetGain] applied
     * (2.0 for the +6 dB boost); the input is never mutated — the detection
     * tap may still hold it.
     */
    fun applyPcm16Le(input: ByteArray, targetGain: Float): ByteArray {
        if (targetGain == UNITY && rampTo == UNITY && rampPos >= rampSamples) return input
        val out = input.copyOf()
        if (input.size < 2) return out
        val src = ByteBuffer.wrap(input).order(ByteOrder.LITTLE_ENDIAN)
        val dst = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        val sampleCount = input.size / 2
        for (i in 0 until sampleCount) {
            val sample = src.getShort(i * 2).toInt()
            val gain = rampGain(targetGain)
            val boosted = softLimit(sample * BOOST_GAIN)
            val output = sample + (boosted - sample) * (gain - UNITY)
            dst.putShort(i * 2, output.toInt().coerceIn(-32768, 32767).toShort())
        }
        return out
    }

    /** The next sample's ramped gain toward [targetGain], advancing the ramp. */
    private fun rampGain(targetGain: Float): Float {
        val target = targetGain.coerceAtLeast(UNITY)
        if (target != rampTo) {
            // A flip mid-ramp re-aims from the gain reached so far, never
            // from unity — the audible result is one continuous glide.
            rampFrom = gainAt(rampPos)
            rampTo = target
            rampPos = 0L
        }
        if (rampPos < rampSamples) rampPos++
        return gainAt(rampPos)
    }

    private fun gainAt(pos: Long): Float {
        if (pos >= rampSamples) return rampTo
        val fraction = pos.toFloat() / rampSamples.toFloat()
        return rampFrom + (rampTo - rampFrom) * fraction
    }

    companion object {
        /** Unity gain — the ramp's rest position and floor. */
        const val UNITY = 1f

        /** The +6 dB boost: roughly twice the amplitude. */
        const val BOOST_GAIN = 2f

        /** Ramp length: 100 ms at the 16 kHz uplink cadence. */
        const val RAMP_SAMPLES = 1_600L

        /** Soft-limiter knee at −6 dBFS; peaks above it compress 4:1. */
        const val LIMITER_KNEE = 16_384f

        /** Saturating soft clip: identity below the knee, 4:1 above it. */
        fun softLimit(value: Float): Float {
            val magnitude = kotlin.math.abs(value)
            if (magnitude <= LIMITER_KNEE) return value
            val compressed = LIMITER_KNEE + (magnitude - LIMITER_KNEE) / 4f
            return if (value < 0f) -compressed else compressed
        }
    }
}
