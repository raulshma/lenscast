package com.raulshma.lenscast.capture.motion

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Reduces an NV21 frame's Y plane to an upright [LumaGrid] straight from the
 * sensor buffer: each cell averages a sparse 4×4 box, and [rotation] — the
 * clockwise degrees the sensor frame is turned by on its way to the viewer —
 * is applied while sampling. No rotated copy of the frame is ever made: the
 * sampler indexes the sensor buffer the way `rotateNv21` would read it.
 */
object LumaGridSampler {

    /** The upright picture's size once the sensor frame is turned by [rotation]. */
    fun uprightSize(sensorWidth: Int, sensorHeight: Int, rotation: Int): Pair<Int, Int> =
        if (rotation == 90 || rotation == 270) sensorHeight to sensorWidth else sensorWidth to sensorHeight

    /** Samples into a fresh grid of the shape [MotionDetectorPolicy.gridDims] picks. */
    fun sample(yuv: ByteArray, width: Int, height: Int, rotation: Int): LumaGrid {
        val (uprightWidth, uprightHeight) = uprightSize(width, height, rotation)
        val dims = MotionDetectorPolicy.gridDims(uprightWidth, uprightHeight)
        return LumaGrid(dims.cols, dims.rows).also { sample(yuv, width, height, rotation, it) }
    }

    /**
     * Samples into [out], which must already have the shape the upright
     * picture calls for. Cell means average [MotionDetectorPolicy.SAMPLES_PER_AXIS]²
     * points; a cell smaller than that box (tiny frames get one cell per
     * pixel) repeats its last pixel instead of reading into its neighbours. A
     * buffer shorter than the Y plane yields zeros where it is missing rather
     * than throwing onto the frame path.
     */
    fun sample(yuv: ByteArray, width: Int, height: Int, rotation: Int, out: LumaGrid) {
        val (uprightWidth, uprightHeight) = uprightSize(width, height, rotation)
        val dims = MotionDetectorPolicy.gridDims(uprightWidth, uprightHeight)
        require(out.cols == dims.cols && out.rows == dims.rows) {
            "Grid is ${out.cols}×${out.rows} but a ${uprightWidth}×${uprightHeight} picture needs ${dims.cols}×${dims.rows}"
        }
        if (width <= 0 || height <= 0 || yuv.isEmpty()) {
            out.cells.fill(0f)
            return
        }

        // Sensor x/y for the upright picture's pixel X/Y:
        //   x = px·X + py·Y + ox   and   y = qx·X + qy·Y + oy
        // — the inverse of the pipeline's `rotateNv21`, rotation ladder and
        // all (anything off it is the identity).
        val px: Int
        val py: Int
        val ox: Int
        val qx: Int
        val qy: Int
        val oy: Int
        when (rotation) {
            90 -> {
                px = 0; py = 1; ox = 0; qx = -1; qy = 0; oy = height - 1
            }
            180 -> {
                px = -1; py = 0; ox = width - 1; qx = 0; qy = -1; oy = height - 1
            }
            270 -> {
                px = 0; py = -1; ox = width - 1; qx = 1; qy = 0; oy = 0
            }
            else -> {
                px = 1; py = 0; ox = 0; qx = 0; qy = 1; oy = 0
            }
        }

        val cols = out.cols
        val rows = out.rows
        val cells = out.cells
        val cellW = uprightWidth / cols
        val cellH = uprightHeight / rows
        val samples = MotionDetectorPolicy.SAMPLES_PER_AXIS
        val probeX = probeOffsets(cellW, samples)
        val probeY = probeOffsets(cellH, samples)

        // Buffer index steps for one picture pixel along each axis.
        val stepX = qx * width + px
        val stepY = qy * width + py
        // The 16 probes' offsets from the cell's top-left pixel, the axis
        // whose probes sit next to each other in the buffer innermost: the box
        // then reads neighbouring sensor bytes instead of hopping rows on a
        // quarter turn.
        val xInner = abs(stepX) <= abs(stepY)
        val innerStep = if (xInner) stepX else stepY
        val outerStep = if (xInner) stepY else stepX
        val innerProbe = if (xInner) probeX else probeY
        val outerProbe = if (xInner) probeY else probeX
        val probeOffsets = IntArray(samples * samples).also { offsets ->
            var n = 0
            for (a in 0 until samples) {
                for (b in 0 until samples) {
                    offsets[n++] = outerProbe[a] * outerStep + innerProbe[b] * innerStep
                }
            }
        }

        val scale = 1f / (samples * samples)
        val checked = yuv.size < width * height
        var i = 0
        for (cy in 0 until rows) {
            val y0 = cy * cellH
            for (cx in 0 until cols) {
                val x0 = cx * cellW
                val corner = (qx * x0 + qy * y0 + oy) * width + px * x0 + py * y0 + ox
                var sum = 0
                for (offset in probeOffsets) {
                    val probe = corner + offset
                    if (!checked || probe in 0 until yuv.size) sum += yuv[probe].toInt() and 0xFF
                }
                cells[i++] = sum * scale
            }
        }
    }

    /** Where the box's probes sit inside a cell [cellSize] pixels wide: evenly spaced, never past its last pixel. */
    private fun probeOffsets(cellSize: Int, samples: Int): IntArray =
        IntArray(samples) { min(it * max(1, cellSize / samples), cellSize - 1) }
}
