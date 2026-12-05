package com.raulshma.lenscast.capture.motion

/**
 * A luma frame reduced to [cols]×[rows] cell means (0..255), row-major in the
 * upright picture's orientation — cell 0 is the top-left of what the viewer
 * sees, so motion zones (picture-space) address it directly. The detector,
 * the live overlay, and the capture format all speak this grid.
 */
class LumaGrid(val cols: Int, val rows: Int) {
    val cells = FloatArray(cols * rows)
    val size: Int get() = cells.size
}
