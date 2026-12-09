package com.raulshma.lenscast.camera.model

import java.util.UUID

/**
 * A motion detection zone: the inclusive counterpart of a [MaskingZone].
 * When at least one zone exists, only motion inside the zones counts;
 * with no zones the whole frame is the detection area.
 *
 * A zone is a *main zone* (issue #36): one label and one enabled flag over
 * one or more disconnected sub-regions ([polygons]), judged as a unit —
 * the sensitivity's minimum area is reached by the union of a main zone's
 * sub-regions, never by summing across main zones. A rectangle drawn
 * before sub-regions existed is the 4-point polygon its corners spell
 * (see the secondary constructor), so stored zones migrate by decoding
 * alone.
 *
 * Points are normalized to the *upright picture* the viewer sees (0..1,
 * top-left origin) — the same space [MaskingZone] lives in, so the web
 * editor draws on what the stream shows. The detector's luma grid is
 * upright too (rotation is applied while sampling), so zones address it
 * directly; see CONTEXT.md "Motion Zone Space".
 */
data class MotionZone(
    val id: String = UUID.randomUUID().toString(),
    val label: String = "",
    val enabled: Boolean = true,
    val polygons: List<ZonePolygon> = listOf(ZonePolygon.rect(x = 0f, y = 0f, width = 0.25f, height = 0.25f)),
    /**
     * The editor's paint for this main zone (issue #36): a `#rrggbb` string
     * the web console assigns so every main zone is told apart by colour.
     * Blank on zones saved before colours were stored — the editor then falls
     * back to its palette by list position.
     */
    val color: String = "",
) {
    /** The legacy single-rectangle view: the first sub-region's bounds. */
    val legacyBbox: ZoneRect
        get() = polygons.firstOrNull()?.bbox() ?: DEFAULT_RECT

    // The pre-sub-region rectangle fields, read as the first sub-region's
    // bounds — wire mirrors and older callers keep reading one rectangle.
    val x: Float get() = legacyBbox.x
    val y: Float get() = legacyBbox.y
    val width: Float get() = legacyBbox.width
    val height: Float get() = legacyBbox.height

    /** The pre-sub-region constructor: one axis-aligned rectangle. */
    constructor(
        id: String = UUID.randomUUID().toString(),
        label: String = "",
        enabled: Boolean = true,
        x: Float = 0f,
        y: Float = 0f,
        width: Float = 0.25f,
        height: Float = 0.25f,
        color: String = "",
    ) : this(id, label, enabled, listOf(ZonePolygon.rect(id = "$id#0", x = x, y = y, width = width, height = height)), color)

    companion object {
        /** Single source for the fallback values used when parsing persisted or wire data. */
        val DEFAULT = MotionZone()

        /** The rectangle a zone with no surviving sub-region reports as its legacy bbox. */
        val DEFAULT_RECT = ZoneRect(0f, 0f, 0.25f, 0.25f)

        // Wire/persistence clamp bounds — the one place they are written down.
        const val COORD_MIN = 0f
        const val COORD_MAX = 1f
        const val SIZE_MIN = 0.01f
        const val SIZE_MAX = 1f

        /**
         * Pure clamp policy for a zone coming from persisted or wire data:
         * every sub-region polygon clamps and validates through
         * [ZonePolygonPolicy] (an all-invalid zone keeps an empty polygon
         * list and simply watches nothing). Identity and metadata
         * (id/label/enabled) pass through untouched.
         */
        fun normalized(zone: MotionZone): MotionZone = zone.copy(
            polygons = ZonePolygonPolicy.normalizedPolygons(zone.polygons),
        )
    }
}
