package com.raulshma.lenscast.capture.motion

import com.raulshma.lenscast.capture.model.DetectionClassPolicy

/**
 * What the detector saw, kept for everything that reads it after the frame
 * thread has moved on: the live overlay, the diagnostics an event carries,
 * and the detection stats. Pure data with no Android imports, like the rest
 * of this package.
 */

/**
 * The latest sample, as the live overlay draws it. [changed] is a private
 * copy, so a reader may hold it as long as it likes: the pipeline's own mask
 * is borrowed and valid only until the next sample.
 */
class MotionSampleView(
    /** When the sample landed, on the detector's clock. */
    val atMs: Long,
    /** The upright grid the sample was judged on. */
    val cols: Int,
    val rows: Int,
    /** One byte per cell, row-major from the upright picture's top-left: 1 where the cell changed. */
    val changed: ByteArray,
    /** Changed cells inside the zones — the count an episode is judged by. */
    val changedCells: Int,
    /** Changed cells on the whole grid, zones or none. */
    val totalChangedCells: Int,
    /** The luma distance a cell had to move to count as changed. */
    val threshold: Float,
    /** Changed cells an episode needs at the current sensitivity. */
    val minAreaCells: Int,
    /** Whether this sample alone cleared the minimum area. */
    val hit: Boolean,
    /** Whether an episode is open after this sample, whether or not detection is on. */
    val active: Boolean,
    /**
     * The most changed cells any sample of the latest episode showed — running
     * while the episode is open, final once it has ended, kept until the next
     * one opens.
     */
    val episodePeakCells: Int,
)

/** What the episode an [com.raulshma.lenscast.capture.MotionDetector] reports was, as it opened. */
data class MotionEpisodeFacts(
    /** Changed cells inside the zones in the sample that opened it. */
    val changedCells: Int,
    /** That sample's threshold, in luma. */
    val threshold: Float,
)

/** The motion pipeline's counters since [sinceMs] — since the app process started. */
data class MotionCounters(
    val sinceMs: Long,
    /** Motion episodes the detector reported. */
    val episodes: Long,
    /** Episodes the gate let through on a class at or above the floor. */
    val gatePassed: Long,
    /** Episodes the gate suppressed: two frames with nothing allowed. */
    val gateSuppressed: Long,
    /** Episodes that passed with no verdict from the gate — no model, a failed inference, no frame. */
    val gateNoVerdict: Long,
    /** Motion sessions that opened: one event each. */
    val sessions: Long,
    /** Samples that re-seeded both backgrounds because most of the grid changed at once. */
    val rebaselines: Long,
)

/** The live overlay's view: the detector's latest sample and the gate's latest verdict. */
data class MotionLiveView(
    val sample: MotionSampleView?,
    /** How long ago the sample landed, on the detector's clock; null until the first one. */
    val ageMs: Long?,
    /** The gate's last accepted detections, boxes in upright picture fractions; empty until it rules on a frame. */
    val detections: List<DetectionClassPolicy.Detection>,
)
