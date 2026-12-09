package com.raulshma.lenscast.streaming

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.util.Log
import com.raulshma.lenscast.camera.model.MaskingType
import com.raulshma.lenscast.camera.model.MaskingZone
import com.raulshma.lenscast.camera.model.OverlaySettings

object StreamOverlayRenderer {

    private const val TAG = "StreamOverlayRenderer"

    private val reusableRect = android.graphics.Rect()

    // Reusable Paint objects to avoid per-frame allocations
    private val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        style = Paint.Style.FILL
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = android.graphics.Typeface.MONOSPACE
    }
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    fun applyOverlay(
        bitmap: Bitmap,
        settings: OverlaySettings,
        clientCount: Int = 0,
        illuminanceLux: Int? = null,
    ): Bitmap {
        if (!settings.enabled && !settings.maskingEnabled) return bitmap

        val maskingActive = settings.maskingEnabled && settings.maskingZones.any { it.enabled }
        return try {
            val mutableBitmap = bitmap.copy(Bitmap.Config.ARGB_8888, true)
            val canvas = Canvas(mutableBitmap)

            if (maskingActive) {
                applyMaskingZones(canvas, mutableBitmap, settings.maskingZones, bitmap.width, bitmap.height)
            }

            if (settings.enabled) {
                drawTextOverlay(canvas, settings, clientCount, System.currentTimeMillis(), illuminanceLux)
            }

            mutableBitmap
        } catch (e: Exception) {
            Log.e(TAG, "Failed to apply overlay", e)
            if (maskingActive) runCatching { bitmap.eraseColor(Color.BLACK) }
            bitmap
        }
    }

    private fun applyMaskingZones(
        canvas: Canvas,
        currentBitmap: Bitmap,
        zones: List<MaskingZone>,
        bitmapWidth: Int,
        bitmapHeight: Int,
    ) {
        for (zone in zones) {
            if (!zone.enabled) continue

            // A main zone paints each sub-region ring (issue #36); a legacy
            // single-rectangle zone is its one 4-point ring, drawn and
            // clipped exactly as the rectangle was.
            for (polygon in zone.polygons) {
                val rect = OverlayLayoutPolicy.polygonBoundsPixels(polygon.points, bitmapWidth, bitmapHeight)
                if (rect.isEmpty) continue
                val path = android.graphics.Path().apply {
                    polygon.points.forEachIndexed { index, point ->
                        val px = point.x * bitmapWidth
                        val py = point.y * bitmapHeight
                        if (index == 0) moveTo(px, py) else lineTo(px, py)
                    }
                    close()
                }

                val left = rect.left
                val top = rect.top
                val right = rect.right
                val bottom = rect.bottom

                // An axis-aligned ring keeps the plain rectangle paint (the
                // fast path, and the one shadowed canvases rasterize);
                // any other ring paints/clips through its Path.
                val isRect = polygon.points.size == 4 && run {
                    val corners = setOf(
                        polygon.points[0].x to polygon.points[0].y,
                        polygon.points[1].x to polygon.points[1].y,
                        polygon.points[2].x to polygon.points[2].y,
                        polygon.points[3].x to polygon.points[3].y,
                    )
                    val box = polygon.bbox()!!
                    corners == setOf(
                        box.x to box.y,
                        (box.x + box.width) to box.y,
                        (box.x + box.width) to (box.y + box.height),
                        box.x to (box.y + box.height),
                    )
                }
                val clip = if (isRect) null else path

                when (zone.type) {
                    MaskingType.BLACKOUT -> {
                        maskPaint.color = Color.BLACK
                        if (isRect) canvas.drawRect(Rect(left, top, right, bottom), maskPaint)
                        else canvas.drawPath(path, maskPaint)
                    }

                    MaskingType.PIXELATE -> {
                        applyPixelate(canvas, currentBitmap, left, top, right, bottom, zone.pixelateSize, clip)
                    }

                    MaskingType.BLUR -> {
                        applyBlur(canvas, currentBitmap, left, top, right, bottom, zone.blurRadius, clip)
                    }
                }
            }
        }
    }

    private fun applyPixelate(
        canvas: Canvas,
        currentBitmap: Bitmap,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        pixelSize: Int,
        clipPath: android.graphics.Path? = null,
    ) {
        val regionWidth = right - left
        val regionHeight = bottom - top
        if (regionWidth <= 0 || regionHeight <= 0) return

        val (smallWidth, smallHeight) =
            OverlayLayoutPolicy.pixelateDownscale(regionWidth, regionHeight, pixelSize)

        try {
            val regionBitmap = Bitmap.createBitmap(currentBitmap, left, top, regionWidth, regionHeight)
            val scaledDown = Bitmap.createScaledBitmap(regionBitmap, smallWidth, smallHeight, false)
            val scaledUp = Bitmap.createScaledBitmap(scaledDown, regionWidth, regionHeight, false)

            val saved = canvas.save()
            if (clipPath != null) canvas.clipPath(clipPath)
            canvas.drawBitmap(scaledUp, left.toFloat(), top.toFloat(), null)
            canvas.restoreToCount(saved)

            regionBitmap.recycle()
            scaledDown.recycle()
            scaledUp.recycle()
        } catch (e: Exception) {
            Log.e(TAG, "Pixelate failed, falling back to blackout", e)
            maskPaint.color = Color.BLACK
            if (clipPath != null) canvas.drawPath(clipPath, maskPaint)
            else canvas.drawRect(Rect(left, top, right, bottom), maskPaint)
        }
    }

    private fun applyBlur(
        canvas: Canvas,
        currentBitmap: Bitmap,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        radius: Float,
        clipPath: android.graphics.Path? = null,
    ) {
        val regionWidth = right - left
        val regionHeight = bottom - top
        if (regionWidth <= 0 || regionHeight <= 0) return

        val (smallWidth, smallHeight) =
            OverlayLayoutPolicy.blurDownscale(regionWidth, regionHeight, radius)

        try {
            val regionBitmap = Bitmap.createBitmap(currentBitmap, left, top, regionWidth, regionHeight)
            val scaledDown = Bitmap.createScaledBitmap(regionBitmap, smallWidth, smallHeight, true)
            val scaledUp = Bitmap.createScaledBitmap(scaledDown, regionWidth, regionHeight, true)

            val saved = canvas.save()
            if (clipPath != null) canvas.clipPath(clipPath)
            canvas.drawBitmap(scaledUp, left.toFloat(), top.toFloat(), null)
            canvas.restoreToCount(saved)

            regionBitmap.recycle()
            scaledDown.recycle()
            scaledUp.recycle()
        } catch (e: Exception) {
            Log.e(TAG, "Blur failed, falling back to blackout", e)
            maskPaint.color = Color.BLACK
            if (clipPath != null) canvas.drawPath(clipPath, maskPaint)
            else canvas.drawRect(Rect(left, top, right, bottom), maskPaint)
        }
    }

    /**
     * The text overlay box rasterized standalone: exactly the size
     * [OverlayLayoutPolicy.buildOverlayLines] content measures to, background
     * round-rect and all lines drawn from origin (0,0), scaled relative to
     * [targetWidth] like the frame it is meant for. Shared by both outputs —
     * the MJPEG path draws it onto the frame canvas at the computed position,
     * the encoded path converts it to a YUVA strip and blends it into NV21 —
     * so a timestamp looks identical on either stream. Returns null when
     * nothing renders (overlay disabled, or no lines); the caller recycles
     * the bitmap.
     */
    fun renderTextOverlayBitmap(
        settings: OverlaySettings,
        targetWidth: Int,
        clientCount: Int = 0,
        nowMs: Long = System.currentTimeMillis(),
        illuminanceLux: Int? = null,
    ): Bitmap? {
        if (!settings.enabled) return null
        val lines = OverlayLayoutPolicy.buildOverlayLines(settings, clientCount, nowMs, illuminanceLux)
        if (lines.isEmpty()) return null

        val scale = targetWidth / OverlayLayoutPolicy.REFERENCE_WIDTH
        val fontSize = (settings.fontSize * scale).coerceAtLeast(12f).toInt()
        val padding = (settings.padding * scale).coerceAtLeast(2f).toInt()
        val lineHeight = (settings.lineHeight * scale).coerceAtLeast(1f).toInt()

        textPaint.color = parseColor(settings.textColor, Color.WHITE)
        textPaint.textSize = fontSize.toFloat()
        bgPaint.color = parseColor(settings.backgroundColor, Color.parseColor("#80000000"))

        return synchronized(reusableRect) {
            var maxWidth = 0
            var totalHeight = 0
            for ((i, line) in lines.withIndex()) {
                textPaint.getTextBounds(line, 0, line.length, reusableRect)
                if (reusableRect.width() > maxWidth) maxWidth = reusableRect.width()
                totalHeight += reusableRect.height()
                if (i < lines.size - 1) totalHeight += lineHeight
            }
            totalHeight += padding * 2
            val bgWidth = maxWidth + padding * 2

            val box = Bitmap.createBitmap(bgWidth, totalHeight, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(box)
            canvas.drawRoundRect(
                RectF(0f, 0f, bgWidth.toFloat(), totalHeight.toFloat()),
                4f * scale,
                4f * scale,
                bgPaint,
            )
            var y = padding
            for (line in lines) {
                textPaint.getTextBounds(line, 0, line.length, reusableRect)
                y += reusableRect.height()
                canvas.drawText(line, padding.toFloat(), y.toFloat(), textPaint)
                y += lineHeight
            }
            box
        }
    }

    /** The MJPEG path: draw the rendered box at the pure position math's rect. */
    private fun drawTextOverlay(
        canvas: Canvas,
        settings: OverlaySettings,
        clientCount: Int,
        nowMs: Long,
        illuminanceLux: Int?,
    ) {
        val box = renderTextOverlayBitmap(settings, canvas.width, clientCount, nowMs, illuminanceLux) ?: return
        val position = OverlayLayoutPolicy.computeOverlayPosition(
            settings.position,
            canvas.width,
            canvas.height,
            box.width,
            box.height,
        )
        canvas.drawBitmap(box, position.left.toFloat(), position.top.toFloat(), null)
        box.recycle()
    }

    private fun parseColor(hex: String, fallback: Int): Int {
        return OverlayLayoutPolicy.parseColorOrNull(hex)?.toInt() ?: fallback
    }
}
