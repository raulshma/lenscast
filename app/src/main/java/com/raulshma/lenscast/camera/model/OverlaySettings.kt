package com.raulshma.lenscast.camera.model

import java.util.UUID

enum class OverlayPosition {
    TOP_LEFT,
    TOP_RIGHT,
    BOTTOM_LEFT,
    BOTTOM_RIGHT
}

enum class MaskingType {
    BLACKOUT,
    PIXELATE,
    BLUR
}

/**
 * A privacy-masking zone: one treatment ([type] + its parameter) over one
 * or more disconnected sub-regions ([polygons]) — the masking twin of a
 * `MotionZone` (issue #36). A rectangle drawn before sub-regions existed
 * is the 4-point polygon its corners spell (see the secondary
 * constructor), so stored zones migrate by decoding alone. Points are
 * normalized to the upright picture (0..1, top-left origin).
 */
data class MaskingZone(
    val id: String = UUID.randomUUID().toString(),
    val label: String = "",
    val enabled: Boolean = true,
    val type: MaskingType = MaskingType.BLACKOUT,
    val polygons: List<ZonePolygon> = listOf(ZonePolygon.rect(x = 0f, y = 0f, width = 0.2f, height = 0.2f)),
    val pixelateSize: Int = 16,
    val blurRadius: Float = 10f,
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
        type: MaskingType = MaskingType.BLACKOUT,
        x: Float = 0f,
        y: Float = 0f,
        width: Float = 0.2f,
        height: Float = 0.2f,
        pixelateSize: Int = 16,
        blurRadius: Float = 10f,
        color: String = "",
    ) : this(id, label, enabled, type, listOf(ZonePolygon.rect(id = "$id#0", x = x, y = y, width = width, height = height)), pixelateSize, blurRadius, color)

    companion object {
        /** Single source for the fallback values used when parsing persisted or wire data. */
        val DEFAULT = MaskingZone()

        /** The rectangle a zone with no surviving sub-region reports as its legacy bbox. */
        val DEFAULT_RECT = ZoneRect(0f, 0f, 0.2f, 0.2f)

        // Wire/persistence clamp bounds — the one place they are written down.
        const val COORD_MIN = 0f
        const val COORD_MAX = 1f
        const val SIZE_MIN = 0.01f
        const val SIZE_MAX = 1f
        const val PIXELATE_SIZE_MIN = 4
        const val PIXELATE_SIZE_MAX = 64
        const val BLUR_RADIUS_MIN = 1f
        const val BLUR_RADIUS_MAX = 50f

        /**
         * Pure clamp policy for a zone coming from persisted or wire data:
         * every sub-region polygon clamps and validates through
         * [ZonePolygonPolicy], pixelate size coerces to 4..64 and blur
         * radius to 1..50. Identity and metadata (id/label/enabled/type)
         * pass through untouched.
         */
        fun normalized(zone: MaskingZone): MaskingZone = zone.copy(
            polygons = ZonePolygonPolicy.normalizedPolygons(zone.polygons),
            pixelateSize = zone.pixelateSize.coerceIn(PIXELATE_SIZE_MIN, PIXELATE_SIZE_MAX),
            blurRadius = zone.blurRadius.coerceIn(BLUR_RADIUS_MIN, BLUR_RADIUS_MAX),
        )
    }
}

data class OverlaySettings(
    val enabled: Boolean = false,
    val showTimestamp: Boolean = true,
    val timestampFormat: String = "yyyy-MM-dd HH:mm:ss",
    val showBranding: Boolean = false,
    val brandingText: String = "LensCast",
    val showStatus: Boolean = false,
    val showIlluminance: Boolean = false,
    val customText: String = "",
    val showCustomText: Boolean = false,
    val position: OverlayPosition = OverlayPosition.TOP_LEFT,
    val fontSize: Int = 28,
    val textColor: String = "#FFFFFF",
    val backgroundColor: String = "#80000000",
    val padding: Int = 8,
    val lineHeight: Int = 4,
    val maskingEnabled: Boolean = false,
    val maskingZones: List<MaskingZone> = emptyList(),
) {
    companion object {
        /** Single source for the fallback values used when parsing persisted or wire data. */
        val DEFAULT = OverlaySettings()

        // Wire/persistence clamp bounds — the one place they are written down.
        const val FONT_SIZE_MIN = 8
        const val FONT_SIZE_MAX = 120
        const val PADDING_MIN = 0
        const val PADDING_MAX = 48
        const val LINE_HEIGHT_MIN = 0
        const val LINE_HEIGHT_MAX = 32

        /**
         * Pure clamp policy for settings coming from persisted or wire data:
         * font size coerces to 8..120, padding to 0..48 and line height to
         * 0..32; every masking zone clamps through [MaskingZone.normalized].
         * Everything else (flags, text, colors, position) passes through.
         */
        fun normalized(candidate: OverlaySettings): OverlaySettings = candidate.copy(
            fontSize = candidate.fontSize.coerceIn(FONT_SIZE_MIN, FONT_SIZE_MAX),
            padding = candidate.padding.coerceIn(PADDING_MIN, PADDING_MAX),
            lineHeight = candidate.lineHeight.coerceIn(LINE_HEIGHT_MIN, LINE_HEIGHT_MAX),
            maskingZones = candidate.maskingZones.map { MaskingZone.normalized(it) },
        )
    }
}
