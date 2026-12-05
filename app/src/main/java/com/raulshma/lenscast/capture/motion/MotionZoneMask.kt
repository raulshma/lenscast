package com.raulshma.lenscast.capture.motion

import com.raulshma.lenscast.camera.model.MotionZone

/**
 * Which cells of an upright [LumaGrid] a picture-space motion zone covers: a
 * cell belongs to the zone when its center lies inside it, so the zone's
 * edge is accurate to one cell (8 px at the production grid) and adjacent
 * zones never double-count a cell.
 */
object MotionZoneMask {

    /** 1 where the cell's center lies inside [zone], else 0. */
    fun cellsInside(zone: MotionZone, cols: Int, rows: Int): ByteArray {
        val mask = ByteArray(cols * rows)
        val right = zone.x + zone.width
        val bottom = zone.y + zone.height
        var any = false
        for (cy in 0 until rows) {
            val centerY = (cy + 0.5f) / rows
            if (centerY < zone.y || centerY >= bottom) continue
            val rowBase = cy * cols
            for (cx in 0 until cols) {
                if ((cx + 0.5f) / cols >= zone.x && (cx + 0.5f) / cols < right) {
                    mask[rowBase + cx] = 1
                    any = true
                }
            }
        }
        if (!any) {
            // A zone thinner than a cell still watches the cell its center falls in.
            val cx = ((zone.x + zone.width / 2f) * cols).toInt().coerceIn(0, cols - 1)
            val cy = ((zone.y + zone.height / 2f) * rows).toInt().coerceIn(0, rows - 1)
            mask[cy * cols + cx] = 1
        }
        return mask
    }
}
