package com.raulshma.lenscast.capture.motion

import com.raulshma.lenscast.camera.model.MotionZone
import com.raulshma.lenscast.camera.model.ZonePolygon

/**
 * Which cells of an upright [LumaGrid] a picture-space motion zone covers:
 * a cell belongs to the zone when its center lies inside one of the zone's
 * sub-region polygons (issue #36), so the zone's edge is accurate to one
 * cell (8 px at the production grid) and a main zone's disconnected
 * sub-regions watch as one unit. Point-in-polygon is the even-odd ray
 * cast; a point exactly on an edge follows the cast's half-open rule, so
 * neighbouring polygons never share a boundary cell.
 */
object MotionZoneMask {

    /** 1 where the cell's center lies inside [zone] (any sub-region), else 0. */
    fun cellsInside(zone: MotionZone, cols: Int, rows: Int): ByteArray {
        val polygons = zone.polygons
        if (polygons.isEmpty()) return ByteArray(cols * rows)
        if (polygons.size == 1) return cellsInside(polygons[0], cols, rows)
        val mask = ByteArray(cols * rows)
        for (polygon in polygons) {
            val part = cellsInside(polygon, cols, rows)
            for (i in mask.indices) {
                if (part[i].toInt() != 0) mask[i] = 1
            }
        }
        if (mask.none { it.toInt() != 0 }) markCentroidCell(polygons.first(), cols, rows, mask)
        return mask
    }

    /** 1 where the cell's center lies inside [polygon], else 0. */
    fun cellsInside(polygon: ZonePolygon, cols: Int, rows: Int): ByteArray {
        val mask = ByteArray(cols * rows)
        val points = polygon.points
        if (points.size < 3 || cols <= 0 || rows <= 0) return mask
        var any = false
        for (cy in 0 until rows) {
            val centerY = (cy + 0.5f) / rows
            val rowBase = cy * cols
            for (cx in 0 until cols) {
                if (pointInPolygon((cx + 0.5f) / cols, centerY, points)) {
                    mask[rowBase + cx] = 1
                    any = true
                }
            }
        }
        if (!any) markCentroidCell(polygon, cols, rows, mask)
        return mask
    }

    /** A sub-region thinner than a cell still watches the cell its centroid falls in. */
    private fun markCentroidCell(polygon: ZonePolygon, cols: Int, rows: Int, mask: ByteArray) {
        if (polygon.points.isEmpty()) return
        val centroid = polygon.centroid()
        val cx = (centroid.x * cols).toInt().coerceIn(0, cols - 1)
        val cy = (centroid.y * rows).toInt().coerceIn(0, rows - 1)
        mask[cy * cols + cx] = 1
    }

    /** Even-odd ray cast: is (x, y) inside the ring? Points are normalized. */
    fun pointInPolygon(x: Float, y: Float, points: List<com.raulshma.lenscast.camera.model.ZonePoint>): Boolean {
        var inside = false
        var j = points.lastIndex
        for (i in points.indices) {
            val xi = points[i].x
            val yi = points[i].y
            val xj = points[j].x
            val yj = points[j].y
            // Half-open on y: an edge crossing the horizontal ray at y counts
            // once, so vertices on the ray never double-toggle.
            if ((yi > y) != (yj > y)) {
                val xCross = xi + (y - yi) * (xj - xi) / (yj - yi)
                if (x < xCross) inside = !inside
            }
            j = i
        }
        return inside
    }
}
