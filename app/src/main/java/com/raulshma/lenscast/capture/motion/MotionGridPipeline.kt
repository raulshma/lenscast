package com.raulshma.lenscast.capture.motion

import com.raulshma.lenscast.camera.model.MotionZone

/**
 * The detector's per-sample decision over [LumaGrid]s: change detection,
 * zone narrowing, the sensitivity's minimum area, and episode tracking. Pure
 * Kotlin and single-threaded by contract (its owner calls [process] on one
 * thread), so the JVM replay harness drives exactly the code the phone runs.
 *
 * The caller sets [sensitivity] and [zones] from other threads between
 * samples; a new zones list takes effect on the next sample.
 */
class MotionGridPipeline {

    class Sample(
        /**
         * Changed cells in the strongest main zone (the whole grid when
         * there are no zones) — the count the minimum area judges a hit
         * by, since issue #36: a main zone's disconnected sub-regions sum
         * as one unit, but main zones never sum across each other.
         */
        val changedCells: Int,
        val totalChangedCells: Int,
        val threshold: Float,
        /** The strongest considered changed cell's distance from the slow background, in luma. */
        val peakDelta: Float,
        /** Enough changed cells for one sample; 2 of 3 open an episode. */
        val hit: Boolean,
        val active: Boolean,
        /** This sample opened an episode; [zones] names the zones it started in. */
        val started: Boolean,
        val ended: Boolean,
        /** Most of the grid changed: both backgrounds re-seeded, nothing reported. */
        val rebaselined: Boolean,
        val zones: List<String>,
        /** Per-cell changed flags (1 = changed). Borrowed: valid until the next sample. */
        val changed: ByteArray,
    )

    private val change = MotionChangeDetector()
    private val tracker = MotionEpisodeTracker()

    @Volatile private var sensitivity: Float = MotionDetectorPolicy.DEFAULT_SENSITIVITY

    /** The enabled zones in picture space, exactly as the operator drew them. */
    @Volatile private var zones: List<MotionZone> = emptyList()
    private var maskedZones: List<MotionZone>? = null
    private var maskCols = 0
    private var maskRows = 0
    private var zoneLabels: List<String> = emptyList()
    private var zoneMasks: Array<ByteArray> = emptyArray()

    /** The union of the zone masks; null when no zone exists and the whole grid counts. */
    private var considered: ByteArray? = null

    /** 0 (deaf) .. 1 (eager). */
    fun setSensitivity(sensitivity01: Float) {
        sensitivity = sensitivity01
    }

    fun setZones(zones: List<MotionZone>) {
        this.zones = zones
    }

    /** Forgets both backgrounds and any open episode; the next sample seeds. */
    fun reset() {
        change.reset()
        tracker.reset()
    }

    /** Changed cells a sample needs at the current sensitivity. */
    fun minAreaCells(): Int = MotionDetectorPolicy.minAreaCells(sensitivity)

    val active: Boolean get() = tracker.active

    fun process(grid: LumaGrid, nowMs: Long): Sample {
        ensureMasks(grid)
        val verdict = change.process(grid, considered, nowMs)
        val minArea = minAreaCells()
        // The hit is judged per main zone: the strongest zone's changed
        // count (its sub-regions summed) against the minimum area. With
        // no zones the change detector's whole-grid count is the judge.
        val judgedCells = if (zoneMasks.isEmpty()) {
            verdict.changedCells
        } else {
            zoneCounts(verdict.changed).max()
        }
        val hit = !verdict.rebaselined && judgedCells >= minArea
        val edge = tracker.onSample(hit)
        val started = edge == MotionEpisodeTracker.Edge.STARTED
        return Sample(
            changedCells = judgedCells,
            totalChangedCells = verdict.totalChangedCells,
            threshold = verdict.threshold,
            peakDelta = verdict.peakDelta,
            hit = hit,
            active = tracker.active,
            started = started,
            ended = edge == MotionEpisodeTracker.Edge.ENDED,
            rebaselined = verdict.rebaselined,
            zones = if (started) namedZones(verdict.changed, minArea) else emptyList(),
            changed = verdict.changed,
        )
    }

    private fun ensureMasks(grid: LumaGrid) {
        val current = zones
        if (current === maskedZones && maskCols == grid.cols && maskRows == grid.rows) return
        maskedZones = current
        maskCols = grid.cols
        maskRows = grid.rows
        zoneLabels = current.map { it.label }
        zoneMasks = current.map { MotionZoneMask.cellsInside(it, grid.cols, grid.rows) }.toTypedArray()
        considered = if (zoneMasks.isEmpty()) {
            null
        } else {
            ByteArray(grid.size).also { union ->
                for (mask in zoneMasks) {
                    for (i in union.indices) union[i] = (union[i].toInt() or mask[i].toInt()).toByte()
                }
            }
        }
    }

    /**
     * The zones an episode started in: every zone holding at least a quarter
     * of the minimum area, in the operator's order. An episode can open on
     * changed cells spread thin over many zones; it then names the largest.
     */
    /** Changed cells per main zone (each zone mask already unions its sub-regions). */
    private fun zoneCounts(changed: ByteArray): IntArray {
        val counts = IntArray(zoneMasks.size)
        for (i in changed.indices) {
            if (changed[i].toInt() == 0) continue
            for (z in zoneMasks.indices) {
                if (zoneMasks[z][i].toInt() != 0) counts[z]++
            }
        }
        return counts
    }

    private fun namedZones(changed: ByteArray, minArea: Int): List<String> {
        if (zoneMasks.isEmpty()) return emptyList()
        val floor = MotionDetectorPolicy.zoneNamingFloor(minArea)
        val counts = zoneCounts(changed)
        var largest = -1
        val named = ArrayList<String>()
        for (z in zoneMasks.indices) {
            if (counts[z] >= floor) named += zoneLabels[z]
            if (largest < 0 || counts[z] > counts[largest]) largest = z
        }
        if (named.isEmpty() && counts[largest] > 0) named += zoneLabels[largest]
        return named
    }
}
