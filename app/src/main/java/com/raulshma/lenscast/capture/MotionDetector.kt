package com.raulshma.lenscast.capture

import android.util.Log
import com.raulshma.lenscast.camera.model.MotionZone
import java.util.concurrent.atomic.AtomicLong

/**
 * Stateful motion detector over [MotionEventPolicy]: keeps the last tile-luma
 * grid, warmup count, and last-fire time; calls [onMotion] off the frame path
 * (caller dispatches) with the triggered zones' labels. Disabled by default;
 * sensitivity scales threshold; detection narrows to the enabled [zones] when
 * any exist. The grid verdict fires when any considered tile breaches the
 * threshold, so motion inside a zone is not washed out by a still
 * rest-of-frame.
 *
 * [zones] are picture-space (see [MotionZone]); the frame fed in is the raw
 * sensor frame, so every evaluation works on the zones carried into sensor
 * space by [MotionZone.toSensorFrame] at [rotation] — the effective output
 * rotation of the frame on its way to the viewer. The mapping is cached and
 * re-derived only when zones or rotation actually change — never per frame —
 * so the rotation the frame path writes on every frame allocates nothing
 * while the rotation holds.
 */
class MotionDetector(
    private val onMotion: (delta: Double, zones: List<String>) -> Unit,
) {
    @Volatile var enabled: Boolean = false
    @Volatile var sensitivity: Float = 0.5f

    /** The enabled zones in picture space, as persisted. */
    @Volatile var zones: List<MotionZone> = emptyList()
        set(value) {
            field = value
            remapZones()
        }

    /**
     * The clockwise degrees the sensor frame is rotated by on its way to the
     * upright picture (0/90/180/270). Written per frame by the frame path;
     * an unchanged write costs nothing.
     */
    @Volatile var rotation: Int = 0
        set(value) {
            if (field == value) return
            field = value
            remapZones()
        }

    /** Minimum ms between two motion events; persisted via the settings store. */
    @Volatile var cooldownMs: Long = MotionEventPolicy.DEFAULT_COOLDOWN_MS

    /** [zones] carried into sensor space at the current [rotation]; swapped whole under [zoneLock]. */
    @Volatile private var sensorZones: List<MotionZone> = emptyList()
    private val zoneLock = Any()

    private var lastGrid: DoubleArray? = null
    private var lastFireMs = 0L
    private val framesSeen = AtomicLong(0)

    fun threshold(): Double = MotionEventPolicy.thresholdFor(sensitivity)

    private fun remapZones() {
        // Both inputs are read inside the lock so a zones write and a rotation
        // write racing from two threads always leave a list derived from one
        // consistent pair — the last writer re-derives over the other's value.
        synchronized(zoneLock) {
            sensorZones = zones.map { MotionZone.toSensorFrame(it, rotation) }
        }
    }

    fun feed(yuv: ByteArray, width: Int, height: Int, nowMs: Long = System.currentTimeMillis()) {
        if (!enabled) return
        try {
            val grid = MotionEventPolicy.lumaGrid(yuv, width, height)
            val seen = framesSeen.incrementAndGet()
            val verdict = MotionEventPolicy.evaluateGrid(
                lastGrid = lastGrid,
                currentGrid = grid,
                zones = sensorZones,
                nowMs = nowMs,
                lastFireMs = lastFireMs,
                threshold = threshold(),
                cooldownMs = cooldownMs,
                framesSeen = seen,
            )
            lastGrid = grid
            if (verdict.fire) {
                lastFireMs = nowMs
                Log.d(TAG, "Motion event (delta=${String.format(java.util.Locale.US, "%.1f", verdict.delta)}, zones=${verdict.zones})")
                onMotion(verdict.delta, verdict.zones)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Motion feed failed", e)
        }
    }

    fun reset() {
        lastGrid = null
        lastFireMs = 0L
        framesSeen.set(0)
    }

    companion object {
        private const val TAG = "MotionDetector"
    }
}
