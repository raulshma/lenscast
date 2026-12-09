package com.raulshma.lenscast.camera.model

import java.util.UUID
import kotlin.math.abs

/**
 * The shape vocabulary both editable zone kinds share (issue #36): a main
 * zone is a label, an on/off flag (and, for masking, a treatment) plus one
 * or more disconnected sub-regions. A sub-region is a [ZonePolygon] — an
 * ordered ring of normalized picture points (0..1, top-left origin, the
 * upright picture the viewer sees; the same space the old zone rectangle
 * lived in, so a rectangle is exactly the 4-point polygon its corners
 * spell). Motion detection and privacy masking both address the picture
 * through this one shape, so the web editor draws both kinds the same way.
 */
data class ZonePoint(
    val x: Float = 0f,
    val y: Float = 0f,
)

/** An axis-aligned bounding box in normalized picture space. */
data class ZoneRect(
    val x: Float = 0f,
    val y: Float = 0f,
    val width: Float = 0f,
    val height: Float = 0f,
)

/**
 * A bare ring's min and max corners, or null when it has no points. The one
 * place the bounds scan is written: [ZonePolygon.bbox] and the pixel-space
 * bounds in `OverlayLayoutPolicy` both read it, so a ring's extent is
 * computed the same way on the model and on the frame.
 */
fun ringCorners(points: List<ZonePoint>): Pair<ZonePoint, ZonePoint>? {
    if (points.isEmpty()) return null
    var minX = Float.POSITIVE_INFINITY
    var minY = Float.POSITIVE_INFINITY
    var maxX = Float.NEGATIVE_INFINITY
    var maxY = Float.NEGATIVE_INFINITY
    for (point in points) {
        if (point.x < minX) minX = point.x
        if (point.y < minY) minY = point.y
        if (point.x > maxX) maxX = point.x
        if (point.y > maxY) maxY = point.y
    }
    return ZonePoint(minX, minY) to ZonePoint(maxX, maxY)
}

/**
 * One sub-region of a main zone: a simple (non-self-intersecting) polygon
 * ring. [points] carries no closing duplicate — the last point connects
 * back to the first. Validity (≥3 distinct points, non-zero area, simple)
 * is [ZonePolygonPolicy]'s call, applied at the persistence/wire boundary
 * through each zone kind's `normalized`.
 */
data class ZonePolygon(
    val id: String = UUID.randomUUID().toString(),
    val points: List<ZonePoint> = emptyList(),
) {
    /** The polygon's axis-aligned bounds, or null when it has no points. */
    fun bbox(): ZoneRect? {
        val (lo, hi) = ringCorners(points) ?: return null
        return ZoneRect(lo.x, lo.y, hi.x - lo.x, hi.y - lo.y)
    }

    /** Shoelace area in normalized units² (0 for fewer than 3 points). */
    fun area(): Double {
        if (points.size < 3) return 0.0
        var sum = 0.0
        for (i in points.indices) {
            val a = points[i]
            val b = points[(i + 1) % points.size]
            sum += a.x.toDouble() * b.y.toDouble() - b.x.toDouble() * a.y.toDouble()
        }
        return abs(sum) / 2.0
    }

    /** Area-weighted centroid, or the bbox centre for a degenerate ring. */
    fun centroid(): ZonePoint {
        if (points.isEmpty()) return ZonePoint()
        if (points.size < 3) return points[0]
        var cx = 0.0
        var cy = 0.0
        var crossSum = 0.0
        for (i in points.indices) {
            val a = points[i]
            val b = points[(i + 1) % points.size]
            val cross = a.x.toDouble() * b.y.toDouble() - b.x.toDouble() * a.y.toDouble()
            crossSum += cross
            cx += (a.x.toDouble() + b.x.toDouble()) * cross
            cy += (a.y.toDouble() + b.y.toDouble()) * cross
        }
        if (abs(crossSum) < 1e-12) {
            val box = bbox()!!
            return ZonePoint(box.x + box.width / 2f, box.y + box.height / 2f)
        }
        val factor = 1.0 / (3.0 * crossSum)
        return ZonePoint((cx * factor).toFloat(), (cy * factor).toFloat())
    }

    companion object {
        /** The rectangle (x, y, width, height) as a 4-point polygon ring. */
        fun rect(id: String = UUID.randomUUID().toString(), x: Float, y: Float, width: Float, height: Float): ZonePolygon =
            ZonePolygon(
                id = id,
                points = listOf(
                    ZonePoint(x, y),
                    ZonePoint(x + width, y),
                    ZonePoint(x + width, y + height),
                    ZonePoint(x, y + height),
                ),
            )
    }
}

/**
 * The one clamp/validity policy for sub-region polygons, applied by each
 * zone kind's `normalized` at the persistence and wire boundaries — the
 * store invariant ("persist a valid value") extended from rectangles to
 * rings: points clamp to 0..1, non-finite points drop, consecutive
 * duplicates (and a closing repeat of the first point) collapse, and a
 * ring survives only with at least 3 distinct points, non-zero area and
 * no self-intersection. Counts are capped so a pathological payload
 * cannot bloat the stored document.
 */
object ZonePolygonPolicy {

    const val MAX_POLYGONS_PER_ZONE = 16
    const val MAX_POINTS_PER_POLYGON = 64

    /** A ring thinner than this (normalized²) watches nothing and is dropped. */
    const val MIN_AREA = 1e-7

    /** [polygon] clamped and validated, or null when nothing usable remains. */
    fun normalized(polygon: ZonePolygon): ZonePolygon? {
        val cleaned = ArrayList<ZonePoint>(polygon.points.size)
        for (point in polygon.points) {
            if (!point.x.isFinite() || !point.y.isFinite()) continue
            val clamped = ZonePoint(
                point.x.coerceIn(MotionZone.COORD_MIN, MotionZone.COORD_MAX),
                point.y.coerceIn(MotionZone.COORD_MIN, MotionZone.COORD_MAX),
            )
            if (cleaned.lastOrNull() == clamped) continue
            cleaned += clamped
            if (cleaned.size >= MAX_POINTS_PER_POLYGON) break
        }
        // A ring may repeat its first point at the end to close itself.
        if (cleaned.size > 1 && cleaned.first() == cleaned.last()) cleaned.removeAt(cleaned.lastIndex)
        if (cleaned.size < 3) return null
        val ring = ZonePolygon(id = polygon.id, points = cleaned)
        if (ring.area() < MIN_AREA) return null
        if (!isSimple(cleaned)) return null
        return ring
    }

    /**
     * [polygons] each normalized, invalid ones dropped, the list capped.
     * Ids are made unique within the zone (a repeated id mints a fresh
     * one) so an editor can address each sub-region unambiguously.
     */
    fun normalizedPolygons(polygons: List<ZonePolygon>): List<ZonePolygon> {
        val seen = HashSet<String>()
        val out = ArrayList<ZonePolygon>(minOf(polygons.size, MAX_POLYGONS_PER_ZONE))
        for (polygon in polygons) {
            val ring = normalized(polygon) ?: continue
            val unique = if (ring.id.isBlank() || !seen.add(ring.id)) {
                ring.copy(id = UUID.randomUUID().toString()).also { seen += it.id }
            } else {
                ring
            }
            out += unique
            if (out.size >= MAX_POLYGONS_PER_ZONE) break
        }
        return out
    }

    /**
     * True when no two non-adjacent edges of the ring intersect (touching
     * counts as intersecting). Segments are checked pairwise — rings are
     * capped at [MAX_POINTS_PER_POLYGON], so this stays trivial.
     */
    fun isSimple(points: List<ZonePoint>): Boolean {
        val n = points.size
        if (n < 3) return false
        for (i in 0 until n) {
            val a = points[i]
            val b = points[(i + 1) % n]
            for (j in i + 1 until n) {
                // Adjacent edges share a vertex by construction.
                if (j == i + 1) continue
                if (i == 0 && j == n - 1) continue
                val c = points[j]
                val d = points[(j + 1) % n]
                if (segmentsIntersect(a, b, c, d)) return false
            }
        }
        return true
    }

    private fun segmentsIntersect(a: ZonePoint, b: ZonePoint, c: ZonePoint, d: ZonePoint): Boolean {
        val d1 = direction(c, d, a)
        val d2 = direction(c, d, b)
        val d3 = direction(a, b, c)
        val d4 = direction(a, b, d)
        if (((d1 > 0f && d2 < 0f) || (d1 < 0f && d2 > 0f)) && ((d3 > 0f && d4 < 0f) || (d3 < 0f && d4 > 0f))) {
            return true
        }
        // Collinear/touching cases: an endpoint on the other segment counts.
        if (d1 == 0f && onSegment(c, d, a)) return true
        if (d2 == 0f && onSegment(c, d, b)) return true
        if (d3 == 0f && onSegment(a, b, c)) return true
        if (d4 == 0f && onSegment(a, b, d)) return true
        return false
    }

    private fun direction(p: ZonePoint, q: ZonePoint, r: ZonePoint): Float =
        (q.x - p.x) * (r.y - p.y) - (q.y - p.y) * (r.x - p.x)

    private fun onSegment(p: ZonePoint, q: ZonePoint, r: ZonePoint): Boolean =
        r.x.coerceIn(minOf(p.x, q.x), maxOf(p.x, q.x)) == r.x &&
            r.y.coerceIn(minOf(p.y, q.y), maxOf(p.y, q.y)) == r.y
}
