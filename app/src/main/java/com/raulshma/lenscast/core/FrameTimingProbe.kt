package com.raulshma.lenscast.core

import android.util.Log
import com.raulshma.lenscast.BuildConfig

/** One probe per serial stage. Only the consumer updates the window. */
internal class FrameTimingProbe(private val stage: String) {
    private val window = TimingWindow()

    private var previousNs = 0L

    fun resetOutput() {
        previousNs = 0L
    }

    // Measure output cadence independently of how long individual stages took.
    fun markOutput() {
        val now = start()
        val gap = now - previousNs
        if (now != 0L && previousNs != 0L && gap >= 150_000_000L) {
            Log.d(TAG, "$stage gapMs=${gap / 1_000_000}")
        }
        previousNs = now
    }

    fun finish(startNs: Long) {
        if (startNs == 0L) return
        window.record(startNs, System.nanoTime())?.let { Log.d(TAG, "$stage $it") }
    }

    companion object {
        private const val TAG = "LensFrameTime"

        fun start(): Long =
            if (BuildConfig.DEBUG && Log.isLoggable(TAG, Log.DEBUG)) System.nanoTime() else 0L
    }
}

internal class TimingWindow {
    private var firstNs = 0L
    private var lastNs = 0L
    private var totalNs = 0L
    private var maxNs = 0L
    private var count = 0

    fun record(startNs: Long, endNs: Long): String? {
        if (count == 0 || endNs - lastNs >= WINDOW_NS) {
            firstNs = startNs
            totalNs = 0
            maxNs = 0
            count = 0
        }
        lastNs = endNs
        val duration = endNs - startNs
        totalNs += duration
        maxNs = maxOf(maxNs, duration)
        count++
        val span = endNs - firstNs
        if (span < WINDOW_NS) return null
        val report = "n=$count spanMs=${span / 1_000_000} meanUs=${totalNs / count / 1000} maxUs=${maxNs / 1000}"
        count = 0
        return report
    }

    private companion object {
        const val WINDOW_NS = 2_000_000_000L
    }
}
