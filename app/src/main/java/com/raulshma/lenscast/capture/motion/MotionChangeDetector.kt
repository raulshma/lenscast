package com.raulshma.lenscast.capture.motion

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * One sample's change verdict over a [LumaGrid]: which cells differ from the
 * recent past right now.
 *
 * Two exponential backgrounds follow every cell — a slow one (20 s time
 * constant) that learns the scene and a fast one (2 s) that forgets a person
 * who stood still and anything that merely changed lighting. A cell is
 * *changed* when it stands at least the sample's threshold away from BOTH,
 * after the frame-wide median shift is removed (a cloud passing, auto-exposure
 * settling: the whole frame moves together, and that is not motion).
 *
 * The threshold adapts to the frame's noise: the larger of
 * [MotionDetectorPolicy.BASE_THRESHOLD] and four robust standard deviations
 * (1.4826 × the median absolute deviation), capped at
 * [MotionDetectorPolicy.THRESHOLD_CAP].
 *
 * A sample that changes most of the grid at once (a bumped camera, a light
 * switched on) re-baselines both backgrounds on the spot and reports nothing
 * changed. Single-threaded by contract: its owner calls [process] on one
 * thread and reads the result before the next call.
 */
class MotionChangeDetector {

    class Sample(
        /** Changed cells inside the considered area — what the minimum area compares against. */
        val changedCells: Int,
        /** Changed cells over the whole grid, considered or not. */
        val totalChangedCells: Int,
        val threshold: Float,
        /** The strongest considered changed cell's distance from the slow background, in luma. */
        val peakDelta: Float,
        /** Both backgrounds were seeded on this sample; nothing is changed in it. */
        val rebaselined: Boolean,
        /** Per-cell changed flags (1 = changed). Borrowed: valid until the next sample. */
        val changed: ByteArray,
    )

    private var size = 0
    private lateinit var slow: FloatArray
    private lateinit var fast: FloatArray

    /** Scratch: `cur − slow` on the first pass, then each cell's distance from the median. */
    private lateinit var diff: FloatArray
    private var changed = ByteArray(0)
    private val shiftHist = IntArray(SHIFT_BINS)
    private val devHist = IntArray(DEV_BINS)
    private var lastMs: Long = NO_SAMPLE

    /** Forgets both backgrounds; the next sample seeds them. */
    fun reset() {
        lastMs = NO_SAMPLE
    }

    /**
     * Compares [grid] against the backgrounds. [inZone] narrows the count (and
     * the peak) to the cells it marks; null considers the whole grid. [nowMs]
     * must come from a monotonic clock.
     */
    fun process(grid: LumaGrid, inZone: ByteArray?, nowMs: Long): Sample {
        val n = grid.cells.size
        if (n != size) allocate(n)
        val cur = grid.cells
        if (lastMs == NO_SAMPLE || nowMs - lastMs < 0 || nowMs - lastMs > MotionDetectorPolicy.GAP_RESEED_MS) {
            return seed(cur, nowMs)
        }
        val dtMs = (nowMs - lastMs).toFloat()
        lastMs = nowMs

        // Frame-wide shift: the lower median of cur − slow.
        shiftHist.fill(0)
        for (i in 0 until n) {
            val d = cur[i] - slow[i]
            diff[i] = d
            shiftHist[((d + 256f) * BINS_PER_LUMA).toInt().coerceIn(0, SHIFT_BINS - 1)]++
        }
        val median = kth(shiftHist, (n - 1) / 2) / BINS_PER_LUMA - 256f

        // Noise: the median distance from that shift.
        devHist.fill(0)
        for (i in 0 until n) {
            val dev = abs(diff[i] - median)
            diff[i] = dev
            devHist[(dev * BINS_PER_LUMA).toInt().coerceIn(0, DEV_BINS - 1)]++
        }
        val mad = kth(devHist, (n - 1) / 2) / BINS_PER_LUMA
        val threshold = min(
            MotionDetectorPolicy.THRESHOLD_CAP,
            max(MotionDetectorPolicy.BASE_THRESHOLD, MotionDetectorPolicy.NOISE_MULTIPLIER * MotionDetectorPolicy.MAD_TO_SIGMA * mad),
        )

        var considered = 0
        var total = 0
        var peak = 0f
        for (i in 0 until n) {
            val fromSlow = diff[i]
            if (fromSlow >= threshold && abs(cur[i] - fast[i] - median) >= threshold) {
                changed[i] = 1
                total++
                if (inZone == null || inZone[i].toInt() != 0) {
                    considered++
                    if (fromSlow > peak) peak = fromSlow
                }
            } else {
                changed[i] = 0
            }
        }

        if (total > MotionDetectorPolicy.REBASELINE_FRACTION * n) {
            seed(cur, nowMs)
            return Sample(0, total, threshold, 0f, rebaselined = true, changed)
        }

        val slowAlpha = min(1f, dtMs / MotionDetectorPolicy.SLOW_BACKGROUND_TAU_MS)
        val fastAlpha = min(1f, dtMs / MotionDetectorPolicy.FAST_BACKGROUND_TAU_MS)
        for (i in 0 until n) {
            val c = cur[i]
            slow[i] += slowAlpha * (c - slow[i])
            fast[i] += fastAlpha * (c - fast[i])
        }
        return Sample(considered, total, threshold, peak, rebaselined = false, changed)
    }

    private fun allocate(n: Int) {
        size = n
        slow = FloatArray(n)
        fast = FloatArray(n)
        diff = FloatArray(n)
        changed = ByteArray(n)
        lastMs = NO_SAMPLE
    }

    private fun seed(cur: FloatArray, nowMs: Long): Sample {
        cur.copyInto(slow)
        cur.copyInto(fast)
        changed.fill(0)
        lastMs = nowMs
        return Sample(0, 0, MotionDetectorPolicy.BASE_THRESHOLD, 0f, rebaselined = true, changed)
    }

    /** Index of the k-th smallest value (0-based) in a histogram of bins. */
    private fun kth(hist: IntArray, k: Int): Int {
        var remaining = k
        for (bin in hist.indices) {
            remaining -= hist[bin]
            if (remaining < 0) return bin
        }
        return hist.size - 1
    }

    private companion object {
        /** Histogram resolution: two bins per luma step. */
        const val BINS_PER_LUMA = 2f

        /** `cur − slow` spans −255..255; a distance spans 0..255. */
        const val SHIFT_BINS = 1024
        const val DEV_BINS = 512
        const val NO_SAMPLE = Long.MIN_VALUE
    }
}
