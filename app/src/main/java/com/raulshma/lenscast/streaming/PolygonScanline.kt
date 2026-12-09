package com.raulshma.lenscast.streaming

import kotlin.math.ceil
import kotlin.math.floor

/**
 * Scanline spans for a polygon ring in pixel space: for each row, the
 * x-ranges the ring covers. Pure math (no Android types), so the NV21
 * compositor's polygon painting is JVM-tested without a Canvas.
 *
 * Coverage is conservative — a span starts at the floor of its left
 * crossing and ends at the ceil of its right crossing (exclusive), so a
 * pixel the polygon merely touches is still covered. For privacy masking
 * that is the safe direction: an edge pixel is painted rather than
 * leaked. (Motion detection uses centre-inside sampling instead — see
 * `MotionZoneMask` — because there a touched cell is not motion.)
 */
object PolygonScanline {

    /**
     * Row → covered x-ranges, for rows in [top, bottom). [pointsPx] is
     * the ring in pixels (either winding). Rows with no crossing are
     * absent from the map.
     */
    fun spans(pointsPx: List<Pair<Float, Float>>, top: Int, bottom: Int): Map<Int, List<IntRange>> {
        if (pointsPx.size < 3 || bottom <= top) return emptyMap()
        val out = HashMap<Int, List<IntRange>>()
        val crossings = ArrayList<Float>(pointsPx.size)
        for (y in top until bottom) {
            val centerY = y + 0.5f
            crossings.clear()
            for (i in pointsPx.indices) {
                val a = pointsPx[i]
                val b = pointsPx[(i + 1) % pointsPx.size]
                // Half-open on the row centre, matching the ray-cast rule:
                // a vertex sitting on the scanline toggles exactly once.
                if ((a.second > centerY) != (b.second > centerY)) {
                    val t = (centerY - a.second) / (b.second - a.second)
                    crossings += a.first + t * (b.first - a.first)
                }
            }
            if (crossings.size < 2) continue
            crossings.sort()
            val ranges = ArrayList<IntRange>(crossings.size / 2)
            var i = 0
            while (i + 1 < crossings.size) {
                val start = floor(crossings[i].toDouble()).toInt()
                val endExclusive = ceil(crossings[i + 1].toDouble()).toInt()
                if (endExclusive > start) ranges += start until endExclusive
                i += 2
            }
            if (ranges.isNotEmpty()) out[y] = ranges
        }
        return out
    }
}
