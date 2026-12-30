package com.raulshma.lenscast.camera

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * One shared, adjustable, fully on-device skin-smoothing effect (issue #49)
 * for live streams, recordings (the CameraEffect twin lives in
 * `SkinSmoothingEffect`), and photos/snapshots. No model, no network — the
 * GPUPixel lesson applied as a source-built LensCast effect (docs/research/
 * gpupixel.md): a blurred copy of the frame blended back where the picture
 * is locally flat, so skin texture softens while edges (hair, text, patterned
 * walls) stay put. There is deliberately NO face mask in this first release;
 * flat backgrounds soften too, exactly like the stock GPUPixel filter.
 *
 * [strength] is 0..1 throughout (callers map the 0..100 setting down).
 * Zero is a true bypass: every entry point returns without touching a
 * single sample, so the off state is byte-identical to no effect.
 *
 * The live path ([smoothNv21InPlace]) runs on a conflated lane owned by the
 * streaming manager — never the analysis thread — over NV21 frames, and
 * only ever mutates the caller's private copy: motion detection, ML, and
 * event snapshots keep the original (§StreamingManager.pushFrame).
 * The photo path ([smoothBitmap]) runs the same blend math over ARGB
 * pixels, one-shot off the main thread.
 */
class SkinSmoothingEngine {

    private var scratch = ByteArray(0)
    private var samples = IntArray(0)
    private var blurred = IntArray(0)
    private var temp = IntArray(0)
    private val weights = IntArray(256)

    /** The caller owns the frame. One engine serves one serial consumer. */
    fun smoothNv21InPlace(data: ByteArray, width: Int, height: Int, strength: Float) {
        if (strength <= 0f || width < 4 || height < 4 || width % 2 != 0 || height % 2 != 0) return
        val pixels = width.toLong() * height
        if (pixels + pixels / 2 > data.size) return
        val s = strength.coerceAtMost(1f)
        val radius = (1f + 2f * s).roundToInt()
        val percent = (s * 100).roundToInt()
        val div = if (width >= 640) 4 else 2
        val size = ((width + div - 1) / div) * ((height + div - 1) / div)
        if (scratch.size < size) scratch = ByteArray(size)
        if (com.raulshma.lenscast.core.NeonRotation.trySmooth(data, scratch, width, height, radius, percent)) return

        // Portable fallback. Only the reduced planes need integer scratch.
        if (samples.size < size) {
            samples = IntArray(size)
            blurred = IntArray(size)
            temp = IntArray(size)
        }
        for (d in 0 until EDGE_RANGE_PX) {
            weights[d] = (255 - d * 255 / EDGE_RANGE_PX) * percent / 100 * 256 / 255
        }
        smoothPlane(data, 0, width, height, 1, div, radius)
        for (offset in 0..1) {
            smoothPlane(data, pixels.toInt() + offset, width / 2, height / 2, 2, 2, 1)
        }
    }

    private fun smoothPlane(
        data: ByteArray, offset: Int, width: Int, height: Int, step: Int, div: Int, radius: Int,
    ) {
        val cols = (width + div - 1) / div
        val rows = (height + div - 1) / div
        for (y in 0 until rows) {
            val row = offset + y * div * width * step
            for (x in 0 until cols) samples[y * cols + x] = data[row + x * div * step].toInt() and 255
        }
        blurInto(samples, blurred, temp, cols, rows, radius)
        for (y in 0 until height) {
            val row = offset + y * width * step
            val source = (y / div) * cols
            for (x in 0 until width) {
                val i = row + x * step
                val original = data[i].toInt() and 255
                val delta = blurred[source + x / div] - original
                data[i] = (original + delta * weights[abs(delta)] / 256).toByte()
            }
        }
    }

    companion object {
        /** The downscale factor the blur source is built at: 2 (light) .. 6 (max). */
        fun downscaleFactor(strength: Float): Int =
            (2f + strength.coerceIn(0f, 1f) * 4f).roundToInt().coerceIn(2, 6)

        /**
         * Edge weight for one sample: 1 where original and blurred agree
         * (flat skin/background — full smoothing), 0 once they diverge by
         * [EDGE_RANGE] or more (a real edge — keep the original).
         */
        fun edgeWeight(original: Int, blurred: Int): Float =
            (1f - abs(original - blurred) / EDGE_RANGE).coerceIn(0f, 1f)

        const val EDGE_RANGE = 96f

        /** [EDGE_RANGE] in whole sample units for the integer live path. */
        const val EDGE_RANGE_PX = 96

    }
}

/**
 * Separable sliding-window box blur (clamped edges): [src] -> [tmp] ->
 * [dst], all caller-owned scratch (steady state allocates nothing).
 */
internal fun blurInto(src: IntArray, dst: IntArray, tmp: IntArray, width: Int, height: Int, radius: Int) {
    val window = 2 * radius + 1
    // Horizontal pass.
    for (y in 0 until height) {
        val row = y * width
        var sum = 0
        for (dx in -radius..radius) sum += src[row + dx.coerceIn(0, width - 1)]
        for (x in 0 until width) {
            tmp[row + x] = sum / window
            sum += src[row + (x + radius + 1).coerceIn(0, width - 1)] -
                src[row + (x - radius).coerceIn(0, width - 1)]
        }
    }
    // Vertical pass.
    for (x in 0 until width) {
        var sum = 0
        for (dy in -radius..radius) sum += tmp[dy.coerceIn(0, height - 1) * width + x]
        for (y in 0 until height) {
            dst[y * width + x] = (sum / window).coerceIn(0, 255)
            sum += tmp[(y + radius + 1).coerceIn(0, height - 1) * width + x] -
                tmp[(y - radius).coerceIn(0, height - 1) * width + x]
        }
    }
}

/**
 * The photo-path blend over packed ARGB pixels: the blurred source is a
 * downscaled+blurred copy of the same pixels ([blurredSmall] at
 * [smallWidth]×[smallHeight]); each pixel blends toward its bilinear
 * blurred sample by strength × luma edge weight. Pure IntArray math so the
 * JVM tests cover it without a Bitmap.
 */
internal fun smoothArgbInPlace(
    pixels: IntArray,
    width: Int,
    height: Int,
    blurredSmall: IntArray,
    smallWidth: Int,
    smallHeight: Int,
    strength: Float,
    firstRow: Int = 0,
    rowCount: Int = height,
) {
    if (strength <= 0f) return
    val s = strength.coerceIn(0f, 1f)
    // Bilinear weights are shared by all three channels and hoisted per
    // row/pixel (the naive form divided per channel per pixel — seconds
    // at 12 MP on a low-end SoC, past the capture handler's budget).
    for (y in firstRow until firstRow + rowCount) {
        val fy = if (height <= 1) 0f else (y.toFloat() / (height - 1) * (smallHeight - 1))
            .coerceIn(0f, (smallHeight - 1).toFloat())
        val y0 = fy.toInt()
        val y1 = minOf(smallHeight - 1, y0 + 1)
        val ty = ((fy - y0) * 256).toInt()
        val rowTop = y0 * smallWidth
        val rowBottom = y1 * smallWidth
        for (x in 0 until width) {
            val index = (y - firstRow) * width + x
            val argb = pixels[index]
            val fx = if (width <= 1) 0f else (x.toFloat() / (width - 1) * (smallWidth - 1))
                .coerceIn(0f, (smallWidth - 1).toFloat())
            val x0 = fx.toInt()
            val x1 = minOf(smallWidth - 1, x0 + 1)
            val tx = ((fx - x0) * 256).toInt()
            fun bilinear(shift: Int): Int {
                val c00 = blurredSmall[rowTop + x0] ushr shift and 0xFF
                val c01 = blurredSmall[rowTop + x1] ushr shift and 0xFF
                val c10 = blurredSmall[rowBottom + x0] ushr shift and 0xFF
                val c11 = blurredSmall[rowBottom + x1] ushr shift and 0xFF
                val top = c00 * (256 - tx) + c01 * tx
                val bottom = c10 * (256 - tx) + c11 * tx
                return (top * (256 - ty) + bottom * ty) ushr 16
            }
            val blurredR = bilinear(16)
            val blurredG = bilinear(8)
            val blurredB = bilinear(0)
            val luma = (((argb ushr 16) and 0xFF) * 77 + ((argb ushr 8) and 0xFF) * 150 + (argb and 0xFF) * 29) shr 8
            val blurredLuma = (blurredR * 77 + blurredG * 150 + blurredB * 29) shr 8
            val weight = s * SkinSmoothingEngine.edgeWeight(luma, blurredLuma)
            if (weight <= 0f) continue
            val r = blendChannel(argb ushr 16, blurredR, weight)
            val g = blendChannel(argb ushr 8, blurredG, weight)
            val b = blendChannel(argb, blurredB, weight)
            pixels[index] = (argb and 0xFF000000.toInt()) or (r shl 16) or (g shl 8) or b
        }
    }
}

private fun blendChannel(originalPacked: Int, blurred: Int, weight: Float): Int {
    val original = originalPacked and 0xFF
    return (original + (blurred - original) * weight).roundToInt().coerceIn(0, 255)
}

/**
 * Work in strips to avoid a second full-resolution IntArray. The caller
 * owns the decoded bitmap and discards it on timeout, so a partial image
 * can never replace the original JPEG.
 */
internal fun smoothBitmap(source: Bitmap, strength: Float): Bitmap? {
    if (strength <= 0f) return source
    val deadline = System.nanoTime() + 1_800_000_000L
    val factor = SkinSmoothingEngine.downscaleFactor(strength)
    val width = source.width
    val height = source.height
    val smallW = maxOf(1, width / factor)
    val smallH = maxOf(1, height / factor)
    val small = Bitmap.createScaledBitmap(source, smallW, smallH, true)
    val smallPixels = IntArray(smallW * smallH)
    small.getPixels(smallPixels, 0, smallW, 0, 0, smallW, smallH)
    if (small !== source) small.recycle()
    val pixels = IntArray(width * minOf(height, 64))
    val result = if (source.isMutable) source else source.copy(Bitmap.Config.ARGB_8888, true) ?: return null
    for (row in 0 until height step 64) {
        if (System.nanoTime() > deadline) {
            if (result !== source) result.recycle()
            return null
        }
        val rows = minOf(64, height - row)
        result.getPixels(pixels, 0, width, 0, row, width, rows)
        smoothArgbInPlace(pixels, width, height, smallPixels, smallW, smallH, strength, row, rows)
        result.setPixels(pixels, 0, width, 0, row, width, rows)
    }
    return result
}
