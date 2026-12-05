package com.raulshma.lenscast.capture.motion

/**
 * Turns per-sample hits into *episodes*: a hit is one sample with enough
 * changed cells, an episode opens once 2 of the last 3 samples hit and closes
 * after 3 quiet samples in a row — a single-sample spike never opens one, and
 * a single miss inside one never closes it. Pure and single-threaded; the
 * detector owns one.
 */
class MotionEpisodeTracker {

    /** What a sample did to the episode state. */
    enum class Edge { NONE, STARTED, ENDED }

    var active: Boolean = false
        private set

    /** The last [MotionDetectorPolicy.CONFIRM_WINDOW_SAMPLES] hits, newest in the low bit. */
    private var history = 0
    private var quietRun = 0

    /** The low [MotionDetectorPolicy.CONFIRM_WINDOW_SAMPLES] bits of [history]. */
    private val windowMask = (1 shl MotionDetectorPolicy.CONFIRM_WINDOW_SAMPLES) - 1

    fun onSample(hit: Boolean): Edge {
        history = ((history shl 1) or (if (hit) 1 else 0)) and windowMask
        if (!active) {
            if (Integer.bitCount(history) < MotionDetectorPolicy.CONFIRM_HITS) return Edge.NONE
            active = true
            quietRun = 0
            return Edge.STARTED
        }
        if (hit) {
            quietRun = 0
            return Edge.NONE
        }
        quietRun++
        if (quietRun < MotionDetectorPolicy.QUIET_SAMPLES_TO_END) return Edge.NONE
        active = false
        history = 0
        quietRun = 0
        return Edge.ENDED
    }

    fun reset() {
        active = false
        history = 0
        quietRun = 0
    }
}
