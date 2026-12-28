package com.raulshma.lenscast.core

import java.nio.ByteBuffer
import java.util.concurrent.ForkJoinTask

/**
 * Pure YUV_420_888 → NV21 conversion, extracted from CameraService so it can
 * be unit-tested on the JVM (the same profile as H264NalParser). The caller
 * supplies the plane buffers and strides; this module owns the pixel logic.
 */
object YuvConverter {

    fun yuvToNv21(
        yBuffer: ByteBuffer,
        uBuffer: ByteBuffer,
        vBuffer: ByteBuffer,
        yRowStride: Int,
        yPixelStride: Int,
        uRowStride: Int,
        uPixelStride: Int,
        vRowStride: Int,
        vPixelStride: Int,
        width: Int,
        height: Int,
        cropLeft: Int,
        cropTop: Int,
    ): ByteArray? {
        if (width <= 0 || height <= 0) return null

        val ySize = width * height
        val uvSize = ySize / 2
        val nv21 = ByteArray(ySize + uvSize)

        // Copy Y plane — single bulk transfer when unpadded/uncropped, row bulk when pixelStride==1
        val y = yBuffer.duplicate()
        if (yPixelStride == 1 && yRowStride == width && cropLeft == 0 && cropTop == 0) {
            y.position(0)
            y.get(nv21, 0, ySize)
        } else if (yPixelStride == 1) {
            var yOut = 0
            for (row in 0 until height) {
                y.position((row + cropTop) * yRowStride + cropLeft)
                y.get(nv21, yOut, width)
                yOut += width
            }
        } else {
            var yOut = 0
            for (row in 0 until height) {
                var srcIndex = (row + cropTop) * yRowStride + cropLeft * yPixelStride
                for (col in 0 until width) {
                    nv21[yOut++] = y.get(srcIndex)
                    srcIndex += yPixelStride
                }
            }
        }

        // Copy UV planes interleaved as VU (NV21)
        val u = uBuffer.duplicate()
        val v = vBuffer.duplicate()
        val uvWidth = width / 2
        val uvHeight = height / 2
        val uvCropTop = cropTop / 2
        val uvCropLeft = cropLeft / 2
        var uvPos = ySize

        // Fast path: interleaved NV21/NV12 with pixelStride==2 and equal rowStride
        if (vPixelStride == 2 && uPixelStride == 2 && vRowStride == uRowStride
            && v.capacity() > 0
        ) {
            val vStart = vBuffer.position()
            val uStart = uBuffer.position()
            // NV21: VU interleaved, V plane starts 1 byte before U in same backing view
            if (uStart - vStart == 1 && vStart == 0) {
                if (vRowStride == width && cropLeft == 0 && cropTop == 0 && v.limit() >= uvSize) {
                    v.position(0)
                    v.get(nv21, ySize, uvSize)
                } else {
                    for (row in 0 until uvHeight) {
                        val rowOffset = (row + uvCropTop) * vRowStride + uvCropLeft * vPixelStride
                        v.position(rowOffset)
                        v.get(nv21, uvPos, uvWidth * 2)
                        uvPos += uvWidth * 2
                    }
                }
            } else if (vStart - uStart == 1 && uStart == 0) {
                // NV12 interleaved (UV) in same backing view: bulk-copy row, swap UV→VU
                val rowBytes = uvWidth * 2
                val rowBuf = ByteArray(rowBytes)
                for (row in 0 until uvHeight) {
                    val rowOffset = (row + uvCropTop) * uRowStride + uvCropLeft * uPixelStride
                    u.position(rowOffset)
                    u.get(rowBuf, 0, rowBytes)
                    var col = 0
                    while (col < rowBytes) {
                        nv21[uvPos++] = rowBuf[col + 1] // V
                        nv21[uvPos++] = rowBuf[col]     // U
                        col += 2
                    }
                }
            } else if (vStart == 0 && uStart == 0 && uvWidth > 0) {
                // Separate DirectByteBuffers (real Camera2 ImageProxy): bulk-copy one row
                // per plane (uvHeight calls instead of uvWidth*uvHeight*2 single-byte JNI gets).
                val span = uvWidth * 2 - 1
                val vRowBuf = ByteArray(span)
                val uRowBuf = ByteArray(span)
                for (row in 0 until uvHeight) {
                    val rowOffset = (row + uvCropTop) * vRowStride + uvCropLeft * 2
                    v.position(rowOffset)
                    v.get(vRowBuf, 0, span)
                    u.position(rowOffset)
                    u.get(uRowBuf, 0, span)
                    var col = 0
                    while (col < span) {
                        nv21[uvPos++] = vRowBuf[col]
                        nv21[uvPos++] = uRowBuf[col]
                        col += 2
                    }
                }
            } else {
                // Per-pixel fallback for offset views with non-contiguous layout
                for (row in 0 until uvHeight) {
                    var uIndex = (row + uvCropTop) * uRowStride + uvCropLeft * uPixelStride
                    var vIndex = (row + uvCropTop) * vRowStride + uvCropLeft * vPixelStride
                    for (col in 0 until uvWidth) {
                        nv21[uvPos++] = v.get(vIndex)
                        nv21[uvPos++] = u.get(uIndex)
                        uIndex += uPixelStride
                        vIndex += vPixelStride
                    }
                }
            }
        } else if (uPixelStride == 1 && vPixelStride == 1 &&
            uBuffer.position() == 0 && vBuffer.position() == 0
        ) {
            // Planar YU12/YV12 fast path: bulk-copy one U row + one V row per chroma row
            val uRowBuf = ByteArray(uvWidth)
            val vRowBuf = ByteArray(uvWidth)
            for (row in 0 until uvHeight) {
                u.position((row + uvCropTop) * uRowStride + uvCropLeft)
                u.get(uRowBuf, 0, uvWidth)
                v.position((row + uvCropTop) * vRowStride + uvCropLeft)
                v.get(vRowBuf, 0, uvWidth)
                for (col in 0 until uvWidth) {
                    nv21[uvPos++] = vRowBuf[col]
                    nv21[uvPos++] = uRowBuf[col]
                }
            }
        } else {
            // Generic slow path (odd strides)
            for (row in 0 until uvHeight) {
                var uIndex = (row + uvCropTop) * uRowStride + uvCropLeft * uPixelStride
                var vIndex = (row + uvCropTop) * vRowStride + uvCropLeft * vPixelStride
                for (col in 0 until uvWidth) {
                    nv21[uvPos++] = v.get(vIndex)
                    nv21[uvPos++] = u.get(uIndex)
                    uIndex += uPixelStride
                    vIndex += vPixelStride
                }
            }
        }

        return nv21
    }

    /**
     * Converts pre-copied cropped plane byte arrays (already anchored at crop
     * origin `(0, 0)`) into packed NV21 purely in JVM array space without
     * touching DirectByteBuffers. Used by CameraService's async converter
     * stage after closing ImageProxy.
     */
    fun rawPlanesToNv21(
        yBytes: ByteArray,
        uBytes: ByteArray,
        vBytes: ByteArray,
        yRowStride: Int,
        yPixelStride: Int,
        uRowStride: Int,
        uPixelStride: Int,
        vRowStride: Int,
        vPixelStride: Int,
        width: Int,
        height: Int,
        // The caller relinquishes this exact-size packed buffer before publishing it.
        takeYBuffer: Boolean = false,
    ): ByteArray? {
        if (width <= 0 || height <= 0) return null

        val ySize = width * height
        val uvSize = ySize / 2
        val packed = yPixelStride == 1 && yRowStride == width
        val nv21 = if (takeYBuffer && packed && yBytes.size == ySize + uvSize) {
            yBytes
        } else {
            ByteArray(ySize + uvSize)
        }

        if (packed) {
            if (nv21 !== yBytes) System.arraycopy(yBytes, 0, nv21, 0, ySize)
        } else if (yPixelStride == 1) {
            var yOut = 0
            for (row in 0 until height) {
                System.arraycopy(yBytes, row * yRowStride, nv21, yOut, width)
                yOut += width
            }
        } else {
            var yOut = 0
            for (row in 0 until height) {
                var srcIndex = row * yRowStride
                for (col in 0 until width) {
                    nv21[yOut++] = yBytes[srcIndex]
                    srcIndex += yPixelStride
                }
            }
        }

        val uvWidth = width / 2
        val uvHeight = height / 2
        var uvPos = ySize

        if (vPixelStride == 2 && uPixelStride == 2 && vRowStride == uRowStride) {
            for (row in 0 until uvHeight) {
                var idx = row * vRowStride
                for (col in 0 until uvWidth) {
                    nv21[uvPos++] = vBytes[idx]
                    nv21[uvPos++] = uBytes[idx]
                    idx += 2
                }
            }
        } else if (uPixelStride == 1 && vPixelStride == 1) {
            for (row in 0 until uvHeight) {
                val uRow = row * uRowStride
                val vRow = row * vRowStride
                for (col in 0 until uvWidth) {
                    nv21[uvPos++] = vBytes[vRow + col]
                    nv21[uvPos++] = uBytes[uRow + col]
                }
            }
        } else {
            for (row in 0 until uvHeight) {
                var uIndex = row * uRowStride
                var vIndex = row * vRowStride
                for (col in 0 until uvWidth) {
                    nv21[uvPos++] = vBytes[vIndex]
                    nv21[uvPos++] = uBytes[uIndex]
                    uIndex += uPixelStride
                    vIndex += vPixelStride
                }
            }
        }

        return nv21
    }
    /**
     * NV21 rotation for the encode paths (90/180/270). Moved here from the
     * RTSP transport so all pixel logic lives in one testable module.
     */
    fun rotateNv21(src: ByteArray, width: Int, height: Int, rotation: Int): ByteArray =
        rotateNv21(src, width, height, rotation, null)

    /** A synchronous consumer can reuse its private output after the previous frame is consumed. */
    internal fun rotateNv21(
        src: ByteArray, width: Int, height: Int, rotation: Int, scratch: ByteArray?,
    ): ByteArray {
        if (rotation != 90 && rotation != 180 && rotation != 270) return src
        val ySize = width * height
        val size = ySize * 3 / 2
        val dst = scratch?.takeIf { it !== src && it.size == size } ?: ByteArray(size)
        if (rotation != 180) {
            rotateQuarterTurn(src, dst, width, height, rotation == 90, swapUv = false)
            return dst
        }

        for (i in 0 until ySize) {
            dst[i] = src[ySize - 1 - i]
        }

        val uvSize = ySize / 2
        for (i in 0 until uvSize step 2) {
            dst[ySize + i] = src[ySize + uvSize - 2 - i]
            dst[ySize + i + 1] = src[ySize + uvSize - 1 - i]
        }

        return dst
    }

    /** Quarter-turn directly into the encoder's UV order, without a second chroma pass. */
    internal fun rotateNv21ToNv12(
        src: ByteArray, width: Int, height: Int, rotation: Int, scratch: ByteArray?,
    ): ByteArray {
        require(rotation == 90 || rotation == 270)
        val size = width * height * 3 / 2
        val dst = scratch?.takeIf { it !== src && it.size == size } ?: ByteArray(size)
        if (!NeonRotation.tryRotate(src, dst, width, height, rotation == 90)) {
            rotateQuarterTurn(src, dst, width, height, rotation == 90, swapUv = true)
        }
        return dst
    }

    private fun rotateQuarterTurn(
        src: ByteArray, dst: ByteArray, width: Int, height: Int, clockwise: Boolean, swapUv: Boolean,
    ) {
        val ySize = width * height
        if (ySize >= 2560 * 1440) {
            // Each half writes separate output rows. Keep VU pairs together even
            // when width / 2 is odd, and join before the caller reuses either array.
            val split = (width / 2) and -2
            val otherHalf = ForkJoinTask.adapt(Runnable {
                rotateColumns(src, dst, width, height, clockwise, swapUv, split, width)
            }).fork()
            try {
                rotateColumns(src, dst, width, height, clockwise, swapUv, 0, split)
            } finally {
                otherHalf.join()
            }
        } else {
            rotateColumns(src, dst, width, height, clockwise, swapUv, 0, width)
        }
    }

    private fun rotateColumns(
        src: ByteArray, dst: ByteArray, width: Int, height: Int,
        clockwise: Boolean, swapUv: Boolean, startX: Int, endX: Int,
    ) {
        val ySize = width * height
        val first = if (swapUv) 1 else 0
        val second = 1 - first
        // Work on a strip of source rows at a time. Adjacent output rows
        // reuse the same cache lines, and destination writes are contiguous.
        val step = if (clockwise) -1 else 1
        for (top in 0 until height step 32) {
            val end = minOf(top + 32, height)
            val column = if (clockwise) height - 1 - top else top
            for (x in startX until endX) {
                val row = if (clockwise) x else width - 1 - x
                var out = row * height + column
                var input = top * width + x
                repeat(end - top) {
                    dst[out] = src[input]
                    input += width
                    out += step
                }
            }
            // Chroma samples are interleaved VU pairs at half resolution.
            val uvColumn = if (clockwise) height - 2 - top else top
            for (x in startX / 2 until endX / 2) {
                val row = if (clockwise) x else width / 2 - 1 - x
                var out = ySize + row * height + uvColumn
                var input = ySize + top / 2 * width + x * 2
                repeat((end - top) / 2) {
                    dst[out] = src[input + first]
                    dst[out + 1] = src[input + second]
                    input += width
                    out += step * 2
                }
            }
        }
    }

    /**
     * NV21 aspect-fill rescale for the encode paths: scales [src] so it
     * covers the [outWidth]x[outHeight] target entirely (the larger per-axis
     * scale factor wins) and center-crops the overflow on the other axis, so
     * an encoder configured at a fixed size receives exactly that size no
     * matter what analysis resolution the camera produces. Nearest-neighbor
     * sampling; both dimensions must be even (NV21 chroma is 2x2 subsampled —
     * every encode-path size is). Returns [src] unchanged when the sizes
     * already match or a dimension is degenerate.
     */
    fun scaleNv21(src: ByteArray, width: Int, height: Int, outWidth: Int, outHeight: Int): ByteArray {
        if (width == outWidth && height == outHeight) return src
        if (width <= 0 || height <= 0 || outWidth <= 0 || outHeight <= 0 ||
            width % 2 != 0 || height % 2 != 0 || outWidth % 2 != 0 || outHeight % 2 != 0
        ) {
            return src
        }

        val out = ByteArray(outWidth * outHeight * 3 / 2)

        // The visible source window: scale-to-cover, centered. The binding
        // axis is the one with the larger target/source ratio; the other axis
        // keeps a narrower window that center-crops away.
        val bindsX = outWidth.toLong() * height >= outHeight.toLong() * width
        val winW = if (bindsX) width else outWidth * height / outHeight
        val winH = if (bindsX) outHeight * width / outWidth else height
        val winLeft = (width - winW) / 2
        val winTop = (height - winH) / 2

        for (outY in 0 until outHeight) {
            val srcRow = (winTop + outY * winH / outHeight) * width + winLeft
            val dstRow = outY * outWidth
            for (outX in 0 until outWidth) {
                out[dstRow + outX] = src[srcRow + outX * winW / outWidth]
            }
        }

        // Chroma covers the luma window on its own halved lattice — derived
        // FROM the luma window, never recomputed independently, so the color
        // planes stay registered with the luma crop.
        val cwOut = outWidth / 2
        val chOut = outHeight / 2
        val cLeft = winLeft / 2
        val cTop = winTop / 2
        val cW = (winLeft + winW + 1) / 2 - cLeft
        val cH = (winTop + winH + 1) / 2 - cTop

        val srcUvStart = width * height
        val dstUvStart = outWidth * outHeight
        for (cy in 0 until chOut) {
            val srcCY = cTop + cy * cH / chOut
            val dstRow = dstUvStart + cy * outWidth
            for (cx in 0 until cwOut) {
                val srcIdx = srcUvStart + srcCY * width + (cLeft + cx * cW / cwOut) * 2
                val dstIdx = dstRow + cx * 2
                out[dstIdx] = src[srcIdx]
                out[dstIdx + 1] = src[srcIdx + 1]
            }
        }

        return out
    }

    /**
     * Single-pass NV21 rotation + aspect-fill rescale: avoids the intermediate
     * rotated buffer allocation and extra full-frame pass when both rotation
     * and scaling are required. Byte-identical to `scaleNv21(rotateNv21(...))`.
     */
    fun rotateAndScaleNv21(
        src: ByteArray,
        width: Int,
        height: Int,
        rotation: Int,
        outWidth: Int,
        outHeight: Int,
    ): ByteArray {
        if (rotation != 90 && rotation != 180 && rotation != 270) {
            return scaleNv21(src, width, height, outWidth, outHeight)
        }
        val rotW = if (rotation == 90 || rotation == 270) height else width
        val rotH = if (rotation == 90 || rotation == 270) width else height
        if (rotW == outWidth && rotH == outHeight) {
            return rotateNv21(src, width, height, rotation)
        }
        if (width <= 0 || height <= 0 || outWidth <= 0 || outHeight <= 0 ||
            width % 2 != 0 || height % 2 != 0 || outWidth % 2 != 0 || outHeight % 2 != 0
        ) {
            return rotateNv21(src, width, height, rotation)
        }

        val out = ByteArray(outWidth * outHeight * 3 / 2)

        val bindsX = outWidth.toLong() * rotH >= outHeight.toLong() * rotW
        val winW = if (bindsX) rotW else outWidth * rotH / outHeight
        val winH = if (bindsX) outHeight * rotW / outWidth else rotH
        val winLeft = (rotW - winW) / 2
        val winTop = (rotH - winH) / 2

        when (rotation) {
            90 -> {
                for (outY in 0 until outHeight) {
                    val ry = winTop + outY * winH / outHeight
                    val dstRow = outY * outWidth
                    for (outX in 0 until outWidth) {
                        val rx = winLeft + outX * winW / outWidth
                        val sy = height - 1 - rx
                        out[dstRow + outX] = src[sy * width + ry]
                    }
                }
            }
            270 -> {
                for (outY in 0 until outHeight) {
                    val ry = winTop + outY * winH / outHeight
                    val sx = width - 1 - ry
                    val dstRow = outY * outWidth
                    for (outX in 0 until outWidth) {
                        val rx = winLeft + outX * winW / outWidth
                        out[dstRow + outX] = src[rx * width + sx]
                    }
                }
            }
            else -> { // 180
                for (outY in 0 until outHeight) {
                    val ry = winTop + outY * winH / outHeight
                    val sy = height - 1 - ry
                    val srcRow = sy * width
                    val dstRow = outY * outWidth
                    for (outX in 0 until outWidth) {
                        val rx = winLeft + outX * winW / outWidth
                        out[dstRow + outX] = src[srcRow + (width - 1 - rx)]
                    }
                }
            }
        }

        val cwOut = outWidth / 2
        val chOut = outHeight / 2
        val cLeft = winLeft / 2
        val cTop = winTop / 2
        val cW = (winLeft + winW + 1) / 2 - cLeft
        val cH = (winTop + winH + 1) / 2 - cTop
        val srcUvStart = width * height
        val dstUvStart = outWidth * outHeight
        val srcHalfW = width / 2
        val srcHalfH = height / 2

        when (rotation) {
            90 -> {
                for (cy in 0 until chOut) {
                    val rcy = cTop + cy * cH / chOut
                    val dstRow = dstUvStart + cy * outWidth
                    for (cx in 0 until cwOut) {
                        val rcx = cLeft + cx * cW / cwOut
                        val scy = srcHalfH - 1 - rcx
                        val srcIdx = srcUvStart + scy * width + rcy * 2
                        val dstIdx = dstRow + cx * 2
                        out[dstIdx] = src[srcIdx]
                        out[dstIdx + 1] = src[srcIdx + 1]
                    }
                }
            }
            270 -> {
                for (cy in 0 until chOut) {
                    val rcy = cTop + cy * cH / chOut
                    val scx = srcHalfW - 1 - rcy
                    val dstRow = dstUvStart + cy * outWidth
                    for (cx in 0 until cwOut) {
                        val rcx = cLeft + cx * cW / cwOut
                        val srcIdx = srcUvStart + rcx * width + scx * 2
                        val dstIdx = dstRow + cx * 2
                        out[dstIdx] = src[srcIdx]
                        out[dstIdx + 1] = src[srcIdx + 1]
                    }
                }
            }
            else -> { // 180
                for (cy in 0 until chOut) {
                    val rcy = cTop + cy * cH / chOut
                    val scy = srcHalfH - 1 - rcy
                    val srcRow = srcUvStart + scy * width
                    val dstRow = dstUvStart + cy * outWidth
                    for (cx in 0 until cwOut) {
                        val rcx = cLeft + cx * cW / cwOut
                        val scx = srcHalfW - 1 - rcx
                        val srcIdx = srcRow + scx * 2
                        val dstIdx = dstRow + cx * 2
                        out[dstIdx] = src[srcIdx]
                        out[dstIdx + 1] = src[srcIdx + 1]
                    }
                }
            }
        }

        return out
    }

    /**
     * NV21 → NV12: reorders the interleaved UV plane from VU to UV on a copy.
     * Moved here from H264Encoder — the encode-path pixel swaps live with the
     * rest of the YUV knowledge.
     */
    fun nv21ToNv12(nv21: ByteArray, width: Int, height: Int): ByteArray {
        val dst = ByteArray(nv21.size)
        nv21ToNv12Into(nv21, width, height, dst)
        return dst
    }

    /** Writes NV12 into caller-owned [dst] (length >= [nv21].size) with zero allocation. */
    fun nv21ToNv12Into(nv21: ByteArray, width: Int, height: Int, dst: ByteArray) {
        val ySize = width * height
        System.arraycopy(nv21, 0, dst, 0, ySize)
        writeNv12Chroma(nv21, ySize, dst, ySize)
    }

    internal fun writeNv12Chroma(nv21: ByteArray, ySize: Int, dst: ByteArray, offset: Int) {
        val uvEnd = ySize + ySize / 2
        var i = ySize
        var out = offset
        while (i + 1 < uvEnd) {
            dst[out++] = nv21[i + 1]
            dst[out++] = nv21[i]
            i += 2
        }
    }

    /**
     * ARGB pixels (as from `Bitmap.getPixels`) into the encoded-path overlay
     * strip format: one interleaved Y,U,V,A byte per pixel, BT.601 studio
     * swing (Y 16..235, chroma around 128) to match the camera NV21 range the
     * encoders receive. The conversion runs once per overlay re-render — the
     * per-frame blend ([blendNv21Overlay]) only reads the strip.
     */
    fun argbToYuvaStrip(pixels: IntArray, width: Int, height: Int): ByteArray {
        val strip = ByteArray(width * height * 4)
        var s = 0
        for (p in pixels) {
            val a = (p ushr 24) and 0xFF
            val r = (p ushr 16) and 0xFF
            val g = (p ushr 8) and 0xFF
            val b = p and 0xFF
            strip[s] = bt601Y(r, g, b)
            strip[s + 1] = bt601U(r, g, b)
            strip[s + 2] = bt601V(r, g, b)
            strip[s + 3] = a.toByte()
            s += 4
        }
        return strip
    }

    // BT.601 studio-swing fixed point (coefficients ×2^16, swing offset
    // folded into the rounding constant): white lands at Y=235 like the
    // camera's own NV21 range, black at Y=16.
    private fun bt601Y(r: Int, g: Int, b: Int): Byte =
        (16829 * r + 33039 * g + 6416 * b + 1_081_344 shr 16).coerceIn(16, 235).toByte()

    private fun bt601U(r: Int, g: Int, b: Int): Byte =
        (-9714 * r - 19070 * g + 28784 * b + 8_421_376 shr 16).coerceIn(0, 255).toByte()

    private fun bt601V(r: Int, g: Int, b: Int): Byte =
        (28784 * r - 24103 * g - 4681 * b + 8_421_376 shr 16).coerceIn(0, 255).toByte()

    /**
     * Alpha-blends an overlay strip ([argbToYuvaStrip] format) into an NV21
     * frame, in place — the caller must own the array (the hub blends into
     * encoder-private buffers and copies first when a frame aliases the
     * camera's own array, which the MJPEG pipeline and the WHIP/WHEP taps
     * still read). The strip lands at ([desiredLeft], [desiredTop]), snapped
     * onto the even chroma lattice and clamped to the frame; a strip that
     * fits nowhere leaves the frame untouched and returns false.
     *
     * Per 2×2 luma block the chroma is the alpha-weighted average of the
     * strip pixels covering it, so text edges stay chroma-clean. Alpha 0
     * pixels skip without touching the frame — a fully transparent strip is
     * a cheap no-op.
     */
    fun blendNv21Overlay(
        frame: ByteArray,
        frameWidth: Int,
        frameHeight: Int,
        strip: ByteArray,
        stripWidth: Int,
        stripHeight: Int,
        desiredLeft: Int,
        desiredTop: Int,
    ): Boolean {
        if (frameWidth < 2 || frameHeight < 2 || stripWidth < 2 || stripHeight < 2) return false
        if (frame.size < frameWidth * frameHeight * 3 / 2) return false

        // Snap onto the 2×2 lattice: even origin, even size, inside the frame.
        val left = desiredLeft.coerceIn(0, frameWidth - 2) and (Int.MAX_VALUE xor 1)
        val top = desiredTop.coerceIn(0, frameHeight - 2) and (Int.MAX_VALUE xor 1)
        val width = minOf(stripWidth, frameWidth - left) and (Int.MAX_VALUE xor 1)
        val height = minOf(stripHeight, frameHeight - top) and (Int.MAX_VALUE xor 1)
        if (width < 2 || height < 2) return false

        val ySize = frameWidth * frameHeight

        // Luma: per-pixel alpha blend.
        for (y in top until top + height) {
            val frameRow = y * frameWidth + left
            val stripRow = (y - top) * stripWidth
            for (x in 0 until width) {
                val s = (stripRow + x) * 4
                val a = strip[s + 3].toInt() and 0xFF
                if (a == 0) continue
                val dst = frameRow + x
                if (a == 0xFF) {
                    frame[dst] = strip[s]
                } else {
                    val srcY = strip[s].toInt() and 0xFF
                    val dstY = frame[dst].toInt() and 0xFF
                    frame[dst] = ((srcY * a + dstY * (255 - a) + 127) / 255).toByte()
                }
            }
        }

        // Chroma: one alpha-weighted sample per covered 2×2 block (V then U,
        // NV21 interleave). The block's average alpha drives the blend, its
        // alpha-weighted average chroma drives the source color, so text
        // edges stay chroma-clean.
        for (cy in top / 2 until (top + height) / 2) {
            val frameCol = ySize + cy * frameWidth + left
            val stripRow = (cy * 2 - top) * stripWidth
            for (cx in 0 until width / 2) {
                var uAcc = 0
                var vAcc = 0
                var aAcc = 0
                for (dy in 0 until 2) {
                    val rowBase = stripRow + dy * stripWidth + cx * 2
                    for (dx in 0 until 2) {
                        val s = (rowBase + dx) * 4
                        val a = strip[s + 3].toInt() and 0xFF
                        uAcc += (strip[s + 1].toInt() and 0xFF) * a
                        vAcc += (strip[s + 2].toInt() and 0xFF) * a
                        aAcc += a
                    }
                }
                if (aAcc == 0) continue
                val avgA = aAcc / 4
                val srcU = uAcc / aAcc
                val srcV = vAcc / aAcc
                val dst = frameCol + cx * 2
                // NV21 stores V first, U second.
                val dstV = frame[dst].toInt() and 0xFF
                val dstU = frame[dst + 1].toInt() and 0xFF
                frame[dst] = ((srcV * avgA + dstV * (255 - avgA) + 127) / 255).toByte()
                frame[dst + 1] = ((srcU * avgA + dstU * (255 - avgA) + 127) / 255).toByte()
            }
        }
        return true
    }

    /** NV21 → I420: deinterleaves the VU pairs into separate U and V planes. */
    fun nv21ToI420(nv21: ByteArray, width: Int, height: Int): ByteArray {
        val ySize = width * height
        val uvPlaneSize = ySize / 4
        val i420 = ByteArray(ySize + uvPlaneSize * 2)
        nv21ToI420Into(nv21, width, height, i420)
        return i420
    }

    /** Writes I420 into caller-owned [dst] with zero allocation. */
    fun nv21ToI420Into(nv21: ByteArray, width: Int, height: Int, dst: ByteArray) {
        val ySize = width * height
        System.arraycopy(nv21, 0, dst, 0, ySize)
        writeI420Chroma(nv21, ySize, dst, ySize)
    }

    internal fun writeI420Chroma(nv21: ByteArray, ySize: Int, dst: ByteArray, offset: Int) {
        val uvPlaneSize = ySize / 4
        var src = ySize
        var uDst = offset
        var vDst = offset + uvPlaneSize
        while (uDst < offset + uvPlaneSize) {
            val v = nv21[src]
            val u = nv21[src + 1]
            dst[uDst++] = u
            dst[vDst++] = v
            src += 2
        }
    }
}
