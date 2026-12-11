package com.raulshma.lenscast.capture

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Pure capture file naming: one timestamp format, one photo pattern, one
 * video pattern. PhotoCaptureManager and RecordingService both name their
 * output here, so the on-disk naming cannot drift between them.
 */
object MediaFileNaming {
    // SimpleDateFormat is mutable and not thread-safe, and naming is called
    // from the main thread, the pre-roll writer thread and IO (timelapse) —
    // so one instance per thread (GalleryMedia/RtspServer precedent).
    private val DATE_FORMAT = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue(): SimpleDateFormat = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
    }

    private fun stamp(now: Date): String = checkNotNull(DATE_FORMAT.get()).format(now)

    fun photoName(now: Date): String = "IMG_${stamp(now)}.jpg"

    fun videoName(now: Date): String = "VID_${stamp(now)}.mp4"

    /** Timelapse outputs share the video stamp with their own prefix. */
    fun timelapseName(now: Date): String = "TIMELAPSE_${stamp(now)}.mp4"

    /** Zero-padded staging name for decoded frames, Locale.US-pinned. */
    fun timelapseFrameName(index: Int): String = String.format(Locale.US, "frame_%05d.jpg", index)
}
