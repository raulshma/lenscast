package com.raulshma.lenscast.capture.motion

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The first-stage motion detector's constants and the pure arithmetic over
 * them. None of these is a user setting — the sensitivity slider is the only
 * knob, and [minAreaCells] is what it means — so, like every policy-internal
 * constant, they live here rather than in `StreamDefaults`.
 *
 * The detector runs over a [LumaGrid]: the upright picture cut into 160×90
 * cells (16:9) or 120×90 (4:3) — 8 px cells at the 720p analysis sizes. Every
 * [SAMPLE_INTERVAL_MS], whatever the stream fps, the grid is compared against
 * a slow and a fast background; a cell is *changed* when it stands at least
 * the frame's threshold away from both ([MotionChangeDetector]). A sample is
 * a *hit* when enough changed cells fall inside the motion zones; 2 hits in 3
 * samples open an episode and 3 quiet samples close it
 * ([MotionEpisodeTracker]).
 */
object MotionDetectorPolicy {

    /** The newest analysis frame is sampled at most this often, whatever the stream fps. */
    const val SAMPLE_INTERVAL_MS = 100L

    /** Grid long edge in cells: 16:9 and wider pictures get 160, 4:3 pictures 120. */
    const val WIDE_GRID_LONG_EDGE_CELLS = 160
    const val FOUR_THREE_GRID_LONG_EDGE_CELLS = 120
    const val GRID_SHORT_EDGE_CELLS = 90

    /** Aspect ratios from here up count as wide. */
    const val WIDE_ASPECT_MIN = 1.4f

    /** Samples per axis inside a cell: a 4×4 box, stride 2 at the 8 px production cells. */
    const val SAMPLES_PER_AXIS = 4

    /** A changed cell stands at least this far from both backgrounds, noisy frame or not. */
    const val BASE_THRESHOLD = 12f

    /** Or this many robust standard deviations of the frame's noise, whichever is larger. */
    const val NOISE_MULTIPLIER = 4f
    const val THRESHOLD_CAP = 40f

    /** Scales a median absolute deviation into a standard deviation. */
    const val MAD_TO_SIGMA = 1.4826f

    /** Time constants of the two backgrounds: the scene, and the recent past. */
    const val SLOW_BACKGROUND_TAU_MS = 20_000f
    const val FAST_BACKGROUND_TAU_MS = 2_000f

    /** A sampling gap longer than this (stream pause, stalled app) re-seeds both backgrounds. */
    const val GAP_RESEED_MS = 2_000f

    /**
     * Settle window after a camera session rebind (`bindUseCases` /
     * `bindRecording` / `unbindRecording`), anchored on the first post-rebind
     * sample: backgrounds re-seed continuously while AE/AWB ramp so camera
     * restarts cannot open false episodes or loop when cooldown <= post-roll.
     */
    const val REBIND_SETTLE_MS = 1_500L

    /** More changed cells than this fraction of the grid is a scene change: re-baseline, report nothing. */
    const val REBASELINE_FRACTION = 0.6f

    const val CONFIRM_WINDOW_SAMPLES = 3
    const val CONFIRM_HITS = 2
    const val QUIET_SAMPLES_TO_END = 3

    /** Changed cells a sample needs at the deaf end, the default, and the eager end of the slider. */
    const val MIN_AREA_DEAF_CELLS = 60
    const val MIN_AREA_DEFAULT_CELLS = 6
    const val MIN_AREA_EAGER_CELLS = 2

    const val DEFAULT_SENSITIVITY = 0.5f

    /** The grid's shape, `cols × rows` in the upright picture. */
    data class GridDims(val cols: Int, val rows: Int)

    /**
     * Changed cells (inside the zones) a sample needs before it counts as
     * motion, piecewise linear through 60 / 6 / 2 cells at sensitivity
     * 0 / 0.5 / 1 — the stored 0–100 slider values carry over unchanged.
     */
    fun minAreaCells(sensitivity01: Float): Int {
        val s = sensitivity01.coerceIn(0f, 1f)
        return if (s <= DEFAULT_SENSITIVITY) {
            (MIN_AREA_DEAF_CELLS + (MIN_AREA_DEFAULT_CELLS - MIN_AREA_DEAF_CELLS) * (s / DEFAULT_SENSITIVITY)).roundToInt()
        } else {
            (MIN_AREA_DEFAULT_CELLS + (MIN_AREA_EAGER_CELLS - MIN_AREA_DEFAULT_CELLS) * ((s - DEFAULT_SENSITIVITY) / DEFAULT_SENSITIVITY)).roundToInt()
        }
    }

    /**
     * Changed cells a zone needs before an episode names it: at least a
     * quarter of the minimum area, never zero.
     */
    fun zoneNamingFloor(minAreaCells: Int): Int = max(1, ceil(minAreaCells / 4f).toInt())

    /**
     * Grid for an upright picture of [width]×[height] px: the long edge gets
     * 160 cells (wide) or 120 (4:3), the short edge 90 — both clipped so a
     * cell never falls below a pixel, which keeps tiny test frames addressable.
     */
    fun gridDims(width: Int, height: Int): GridDims {
        val longEdge = max(width, height)
        val shortEdge = min(width, height)
        val nominalLong = if (shortEdge > 0 && longEdge.toFloat() / shortEdge >= WIDE_ASPECT_MIN) {
            WIDE_GRID_LONG_EDGE_CELLS
        } else {
            FOUR_THREE_GRID_LONG_EDGE_CELLS
        }
        val longCells = min(nominalLong, max(1, longEdge))
        val shortCells = min(GRID_SHORT_EDGE_CELLS, max(1, shortEdge))
        return if (width >= height) GridDims(longCells, shortCells) else GridDims(shortCells, longCells)
    }
}
