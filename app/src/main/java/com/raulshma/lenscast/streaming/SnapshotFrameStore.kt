package com.raulshma.lenscast.streaming

import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.YuvImage
import java.io.ByteArrayOutputStream

/**
 * The detection snapshot's frame source when the M-JPEG pipeline has none:
 * the pipeline only encodes while an actual M-JPEG viewer pulls frames, so a
 * headless camera (or a WebRTC-only dashboard) has no web frame for the event
 * snapshot. The store retains a defensive copy of the newest camera frame at
 * most once per [REFRESH_INTERVAL_MS] — one copy a second, never the recycled
 * frame-path buffer — and encodes it to a display-orientation JPEG on demand,
 * once per detection event.
 */
class SnapshotFrameStore {

    private class RetainedFrame(
        val nv21: ByteArray,
        val width: Int,
        val height: Int,
        val rotationDegrees: Int,
    )

    @Volatile private var frame: RetainedFrame? = null
    @Volatile private var lastRetainMs = 0L

    /** Called on the camera frame path; copies at most once per interval. */
    fun maybeRetain(yuv: ByteArray, width: Int, height: Int, rotation: Int, nowMs: Long) {
        if (nowMs - lastRetainMs < REFRESH_INTERVAL_MS) return
        lastRetainMs = nowMs
        frame = RetainedFrame(yuv.copyOf(), width, height, rotation)
    }

    /**
     * The retained frame as a JPEG, or null when no frame was retained yet or
     * the encode failed — the event logs fine without it.
     */
    internal fun encodeJpeg(
        quality: Int,
        compositor: EncodedOverlayCompositor? = null,
        nowMs: Long = System.currentTimeMillis(),
    ): ByteArray? {
        val retained = frame ?: return null
        return try {
            // The shared prep copies exactly when rotation aliases the
            // retained array, so stamping here can never bake a mask into
            // the store's raw source across settings changes.
            val prepared = UprightStampedFrame.prepare(
                retained.nv21,
                retained.width,
                retained.height,
                retained.rotationDegrees,
                compositor,
                nowMs,
            )
            val yuvImage = YuvImage(prepared.nv21, ImageFormat.NV21, prepared.width, prepared.height, null)
            ByteArrayOutputStream().also { out ->
                yuvImage.compressToJpeg(Rect(0, 0, prepared.width, prepared.height), quality, out)
            }.toByteArray()
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        /** Retention cadence: fresh enough for an event snapshot, ~free next to 30 fps. */
        private const val REFRESH_INTERVAL_MS = 1_000L
    }
}
