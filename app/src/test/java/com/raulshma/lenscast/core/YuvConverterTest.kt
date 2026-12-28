package com.raulshma.lenscast.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.ByteBuffer

class YuvConverterTest {

    // Synthetic image: Y filled with a row-dependent pattern, U/V with their
    // own byte values, so any mix-up between planes or strides shows up.

    private fun expectedNv21(width: Int, height: Int): ByteArray {
        val out = ByteArray(width * height * 3 / 2)
        for (row in 0 until height) {
            for (col in 0 until width) {
                out[row * width + col] = yValue(row, col)
            }
        }
        var uv = width * height
        for (row in 0 until height / 2) {
            for (col in 0 until width / 2) {
                out[uv++] = vValue(row, col)
                out[uv++] = uValue(row, col)
            }
        }
        return out
    }

    private fun yValue(row: Int, col: Int) = ((row * 31 + col * 7) and 0xFF).toByte()
    private fun uValue(row: Int, col: Int) = ((row * 5 + col * 13 + 40) and 0xFF).toByte()
    private fun vValue(row: Int, col: Int) = ((row * 3 + col * 11 + 90) and 0xFF).toByte()

    /** Planar YU12 layout: full Y plane, then U plane, then V plane. */
    private fun planarBuffers(width: Int, height: Int): Triple<ByteBuffer, ByteBuffer, ByteBuffer> {
        val y = ByteBuffer.wrap(ByteArray(width * height) { i ->
            yValue(i / width, i % width)
        })
        val uw = width / 2
        val uh = height / 2
        val u = ByteBuffer.wrap(ByteArray(uw * uh) { i ->
            uValue(i / uw, i % uw)
        })
        val v = ByteBuffer.wrap(ByteArray(uw * uh) { i ->
            vValue(i / uw, i % uw)
        })
        return Triple(y, u, v)
    }

    /** NV21 interleaved layout: full Y plane, then VU pairs — pixelStride 2, contiguous VU. */
    private fun interleavedBuffers(width: Int, height: Int): Triple<ByteBuffer, ByteBuffer, ByteBuffer> {
        val y = ByteBuffer.wrap(ByteArray(width * height) { i ->
            yValue(i / width, i % width)
        })
        val uvWidth = width / 2
        val uvHeight = height / 2
        // V plane starts one byte before U, as on real NV21 devices: the V
        // view covers the whole VU region, the U view skips the first byte.
        val interleaved = ByteArray(uvWidth * uvHeight * 2)
        var i = 0
        for (row in 0 until uvHeight) {
            for (col in 0 until uvWidth) {
                interleaved[i++] = vValue(row, col)
                interleaved[i++] = uValue(row, col)
            }
        }
        val v = ByteBuffer.wrap(interleaved, 0, interleaved.size)
        val u = ByteBuffer.wrap(interleaved, 1, interleaved.size - 1)
        return Triple(y, u, v)
    }

    @Test
    fun `planar layout converts through the generic path`() {
        val width = 8
        val height = 8
        val (y, u, v) = planarBuffers(width, height)
        // Planar: pixelStride 1, U and V rows differ → generic per-pixel path.
        val result = YuvConverter.yuvToNv21(
            yBuffer = y, uBuffer = u, vBuffer = v,
            yRowStride = width, yPixelStride = 1,
            uRowStride = width / 2, uPixelStride = 1,
            vRowStride = width / 2, vPixelStride = 1,
            width = width, height = height, cropLeft = 0, cropTop = 0,
        )
        assertArrayEquals(expectedNv21(width, height), result)
    }

    @Test
    fun `interleaved nv21 layout converts through the bulk path`() {
        val width = 8
        val height = 8
        val (y, u, v) = interleavedBuffers(width, height)
        val result = YuvConverter.yuvToNv21(
            yBuffer = y, uBuffer = u, vBuffer = v,
            yRowStride = width, yPixelStride = 1,
            uRowStride = width, uPixelStride = 2,
            vRowStride = width, vPixelStride = 2,
            width = width, height = height, cropLeft = 0, cropTop = 0,
        )
        assertArrayEquals(expectedNv21(width, height), result)
    }

    @Test
    fun `padded row stride is honored on the y plane`() {
        val width = 8
        val height = 8
        val stride = width + 8 // padding between rows, as sensors often produce
        val padded = ByteArray(stride * height) { i ->
            val row = i / stride
            val col = i % stride
            if (col < width) yValue(row, col) else 0xEE.toByte()
        }
        val (u, v) = planarBuffers(width, height).let { it.second to it.third }
        val result = YuvConverter.yuvToNv21(
            yBuffer = ByteBuffer.wrap(padded), uBuffer = u, vBuffer = v,
            yRowStride = stride, yPixelStride = 1,
            uRowStride = width / 2, uPixelStride = 1,
            vRowStride = width / 2, vPixelStride = 1,
            width = width, height = height, cropLeft = 0, cropTop = 0,
        )
        assertArrayEquals(expectedNv21(width, height), result)
    }

    @Test
    fun `crop rectangle offsets read from the middle of the buffers`() {
        val full = 16
        val cropSize = 8
        val fullY = ByteArray(full * full) { i -> yValue(i / full, i % full) }
        val (u, v) = planarBuffers(full, full).let { it.second to it.third }
        val result = YuvConverter.yuvToNv21(
            yBuffer = ByteBuffer.wrap(fullY), uBuffer = u, vBuffer = v,
            yRowStride = full, yPixelStride = 1,
            uRowStride = full / 2, uPixelStride = 1,
            vRowStride = full / 2, vPixelStride = 1,
            width = cropSize, height = cropSize, cropLeft = 8, cropTop = 8,
        )
        val expected = ByteArray(cropSize * cropSize * 3 / 2)
        for (row in 0 until cropSize) {
            for (col in 0 until cropSize) {
                expected[row * cropSize + col] = yValue(row + 8, col + 8)
            }
        }
        // UV crops read quarter coordinates relative to the full image.
        var uv = cropSize * cropSize
        for (row in 0 until cropSize / 2) {
            for (col in 0 until cropSize / 2) {
                expected[uv++] = vValue(row + 4, col + 4)
                expected[uv++] = uValue(row + 4, col + 4)
            }
        }
        assertArrayEquals(expected, result)
    }

    @Test
    fun `degenerate dimensions return null`() {
        val (y, u, v) = planarBuffers(4, 4)
        assertNull(
            YuvConverter.yuvToNv21(
                y, u, v,
                yRowStride = 4, yPixelStride = 1,
                uRowStride = 2, uPixelStride = 1,
                vRowStride = 2, vPixelStride = 1,
                width = 0, height = 4, cropLeft = 0, cropTop = 0,
            )
        )
    }

    @Test
    fun `round trip sizes are consistent`() {
        val width = 64
        val height = 48
        val (y, u, v) = interleavedBuffers(width, height)
        val result = YuvConverter.yuvToNv21(
            yBuffer = y, uBuffer = u, vBuffer = v,
            yRowStride = width, yPixelStride = 1,
            uRowStride = width, uPixelStride = 2,
            vRowStride = width, vPixelStride = 2,
            width = width, height = height, cropLeft = 0, cropTop = 0,
        )
        assertEquals(width * height * 3 / 2, result!!.size)
        assertArrayEquals(expectedNv21(width, height), result)
    }

    // ── NV21 → NV12 / I420 (moved from H264Encoder) ──

    /** Opaque pattern buffer so any pair mix-up shows up; already valid NV21 shape. */
    private fun patternNv21(width: Int, height: Int): ByteArray =
        ByteArray(width * height * 3 / 2) { ((it * 37 + 11) and 0xFF).toByte() }

    @Test
    fun `nv21ToNv12 swaps every VU pair to UV and leaves Y untouched`() {
        val width = 8
        val height = 8
        val nv21 = patternNv21(width, height)
        val nv12 = YuvConverter.nv21ToNv12(nv21, width, height)

        assertEquals(nv21.size, nv12.size)
        val ySize = width * height
        for (i in 0 until ySize) {
            assertEquals("Y byte $i", nv21[i], nv12[i])
        }
        var pairs = 0
        for (i in ySize until nv21.size step 2) {
            assertEquals("U at pair $pairs", nv21[i + 1], nv12[i]) // U first in NV12
            assertEquals("V at pair $pairs", nv21[i], nv12[i + 1]) // V second
            pairs++
        }
        assertEquals(width / 2 * (height / 2), pairs)
    }

    @Test
    fun `nv21ToNv12 copies without mutating its input`() {
        val nv21 = patternNv21(4, 4)
        val before = nv21.copyOf()
        YuvConverter.nv21ToNv12(nv21, 4, 4)
        assertArrayEquals(before, nv21)
    }

    @Test
    fun `nv21ToNv12 handles non-square and odd widths`() {
        for (dims in listOf(6 to 4, 4 to 6, 5 to 4, 2 to 2)) {
            val (w, h) = dims
            val nv21 = patternNv21(w, h)
            val nv12 = YuvConverter.nv21ToNv12(nv21, w, h)
            assertEquals("$w x $h size", nv21.size, nv12.size)
            val ySize = w * h
            var i = ySize
            while (i < nv21.size) {
                assertEquals("$w x $h pair at $i", nv21[i + 1], nv12[i])
                assertEquals("$w x $h pair at $i", nv21[i], nv12[i + 1])
                i += 2
            }
        }
    }

    @Test
    fun `nv21ToI420 deinterleaves into a full U plane then a full V plane`() {
        val width = 8
        val height = 8
        val nv21 = patternNv21(width, height)
        val i420 = YuvConverter.nv21ToI420(nv21, width, height)

        val ySize = width * height
        val uvPlaneSize = ySize / 4
        assertEquals(ySize + uvPlaneSize * 2, i420.size)

        // Y plane is a straight copy.
        for (i in 0 until ySize) {
            assertEquals("Y byte $i", nv21[i], i420[i])
        }
        // I420 plane order: U first, V second; NV21 interleaves V then U.
        for (p in 0 until uvPlaneSize) {
            assertEquals("U sample $p", nv21[ySize + p * 2 + 1], i420[ySize + p])
            assertEquals("V sample $p", nv21[ySize + p * 2], i420[ySize + uvPlaneSize + p])
        }
    }

    @Test
    fun `nv21ToI420 handles non-square and odd widths`() {
        for (dims in listOf(6 to 4, 4 to 6, 5 to 4, 2 to 2)) {
            val (w, h) = dims
            val nv21 = patternNv21(w, h)
            val i420 = YuvConverter.nv21ToI420(nv21, w, h)
            val ySize = w * h
            val uvPlaneSize = ySize / 4
            assertEquals("$w x $h size", ySize + uvPlaneSize * 2, i420.size)
            for (p in 0 until minOf(uvPlaneSize, (nv21.size - ySize) / 2)) {
                assertEquals("$w x $h U $p", nv21[ySize + p * 2 + 1], i420[ySize + p])
                assertEquals("$w x $h V $p", nv21[ySize + p * 2], i420[ySize + uvPlaneSize + p])
            }
        }
    }

    @Test
    fun `nv21ToNv12 is an involution - swapping twice restores the original`() {
        val nv21 = patternNv21(8, 8)
        val nv12 = YuvConverter.nv21ToNv12(nv21, 8, 8)
        val back = YuvConverter.nv21ToNv12(nv12, 8, 8)
        assertArrayEquals(nv21, back) // swap(swap(x)) == x
    }

    // ── NV21 rotation (moved from the RTSP transport) ──

    @Test
    fun `rotation 0 and unknown angles return the source array unchanged`() {
        val src = patternNv21(4, 4)
        org.junit.Assert.assertSame(src, YuvConverter.rotateNv21(src, 4, 4, 0))
        org.junit.Assert.assertSame(src, YuvConverter.rotateNv21(src, 4, 4, 45))
        org.junit.Assert.assertSame(src, YuvConverter.rotateNv21(src, 4, 4, -90))
    }

    @Test
    fun `rotation 180 reverses Y and reverses chroma pairs preserving VU order`() {
        val width = 4
        val height = 4
        val src = patternNv21(width, height)
        val dst = YuvConverter.rotateNv21(src, width, height, 180)

        val ySize = width * height
        val uvSize = ySize / 2
        assertEquals(src.size, dst.size)
        for (i in 0 until ySize) {
            assertEquals("Y $i", src[ySize - 1 - i], dst[i])
        }
        var j = 0
        for (pair in (uvSize / 2 - 1) downTo 0) {
            assertEquals("V pair $pair", src[ySize + pair * 2], dst[ySize + j])
            assertEquals("U pair $pair", src[ySize + pair * 2 + 1], dst[ySize + j + 1])
            j += 2
        }
    }

    /** Independent 90°-clockwise reference: dst(x', y') = src(y', h-1-x'), dstW = h. */
    private fun expectedRotate90(src: ByteArray, w: Int, h: Int): ByteArray {
        val dstW = h
        val dst = ByteArray(src.size)
        val ySize = w * h
        for (y in 0 until h) {
            for (x in 0 until w) {
                dst[x * dstW + (dstW - 1 - y)] = src[y * w + x]
            }
        }
        for (cy in 0 until h / 2) {
            for (cx in 0 until w / 2) {
                val v = src[ySize + cy * w + cx * 2]
                val u = src[ySize + cy * w + cx * 2 + 1]
                val idx = ySize + cx * dstW + (dstW / 2 - 1 - cy) * 2
                dst[idx] = v
                dst[idx + 1] = u
            }
        }
        return dst
    }

    /** Independent 270°-clockwise reference: dst(x', y') = src(w-1-y', x), dstW = h. */
    private fun expectedRotate270(src: ByteArray, w: Int, h: Int): ByteArray {
        val dstW = h
        val dst = ByteArray(src.size)
        val ySize = w * h
        for (y in 0 until h) {
            for (x in 0 until w) {
                dst[(w - 1 - x) * dstW + y] = src[y * w + x]
            }
        }
        for (cy in 0 until h / 2) {
            for (cx in 0 until w / 2) {
                val v = src[ySize + cy * w + cx * 2]
                val u = src[ySize + cy * w + cx * 2 + 1]
                val idx = ySize + (w / 2 - 1 - cx) * dstW + cy * 2
                dst[idx] = v
                dst[idx + 1] = u
            }
        }
        return dst
    }

    @Test
    fun `reuse across strip boundaries overwrites all chroma and never aliases the camera`() {
        val src = patternNv21(46, 70)
        val original = src.copyOf()
        val scratch = ByteArray(src.size)
        for (angle in listOf(90, 270, 180, 90)) {
            val dst = YuvConverter.rotateNv21(src, 46, 70, angle, scratch)
            org.junit.Assert.assertSame(scratch, dst)
            val expected = when (angle) {
                90 -> expectedRotate90(original, 46, 70)
                270 -> expectedRotate270(original, 46, 70)
                else -> YuvConverter.rotateNv21(original, 46, 70, angle)
            }
            assertArrayEquals(expected, dst)
            assertArrayEquals(expected, YuvConverter.rotateNv21(src, 46, 70, angle, src))
            assertArrayEquals(original, src)
        }
    }

    @Test
    fun `fused quarter turns match rotation then NV12 conversion across worker and strip boundaries`() {
        for ((w, h) in listOf(2 to 4, 46 to 70, 72 to 40, 1920 to 1080, 2562 to 1442)) {
            val src = patternNv21(w, h)
            val original = src.copyOf()
            val scratch = ByteArray(src.size)
            for (angle in listOf(90, 270)) {
                val rotated = if (angle == 90) expectedRotate90(src, w, h) else expectedRotate270(src, w, h)
                val expected = YuvConverter.nv21ToNv12(rotated, h, w)
                val actual = YuvConverter.rotateNv21ToNv12(src, w, h, angle, scratch)
                org.junit.Assert.assertSame(scratch, actual)
                assertArrayEquals(expected, actual)
                assertArrayEquals(expected, YuvConverter.rotateNv21ToNv12(src, w, h, angle, src))
                assertArrayEquals(original, src)
            }
        }
    }

    @Test
    fun `large quarter turns preserve chroma across uneven worker halves and partial strips`() {
        val w = 2562
        val h = 1442
        val src = patternNv21(w, h)
        val scratch = ByteArray(src.size)
        assertArrayEquals(expectedRotate90(src, w, h), YuvConverter.rotateNv21(src, w, h, 90, scratch))
        assertArrayEquals(expectedRotate270(src, w, h), YuvConverter.rotateNv21(src, w, h, 270, scratch))
    }

    @Test
    fun `rotation 90 matches a clockwise transform for square and non-square frames`() {
        for (dims in listOf(4 to 4, 4 to 2, 2 to 4)) {
            val (w, h) = dims
            val src = patternNv21(w, h)
            assertArrayEquals("$w x $h", expectedRotate90(src, w, h), YuvConverter.rotateNv21(src, w, h, 90))
        }
    }

    @Test
    fun `rotation 270 matches a counter-clockwise transform for square and non-square frames`() {
        for (dims in listOf(4 to 4, 4 to 2, 2 to 4)) {
            val (w, h) = dims
            val src = patternNv21(w, h)
            assertArrayEquals("$w x $h", expectedRotate270(src, w, h), YuvConverter.rotateNv21(src, w, h, 270))
        }
    }

    @Test
    fun `rotating 90 three times equals rotating 270 once`() {
        val src = patternNv21(4, 2)
        val threeTimes = YuvConverter.rotateNv21(
            YuvConverter.rotateNv21(YuvConverter.rotateNv21(src, 4, 2, 90), 2, 4, 90), 4, 2, 90
        )
        assertArrayEquals(YuvConverter.rotateNv21(src, 4, 2, 270), threeTimes)
    }

    // ── NV21 aspect-fill scale (the encode path's size fit) ──

    @Test
    fun `scale to the same size returns the source unchanged`() {
        val src = patternNv21(8, 6)
        org.junit.Assert.assertSame(src, YuvConverter.scaleNv21(src, 8, 6, 8, 6))
    }

    @Test
    fun `degenerate dimensions return the source unchanged`() {
        val src = patternNv21(8, 6)
        org.junit.Assert.assertSame(src, YuvConverter.scaleNv21(src, 8, 6, 0, 6))
        org.junit.Assert.assertSame(src, YuvConverter.scaleNv21(src, 0, 6, 8, 6))
        org.junit.Assert.assertSame(src, YuvConverter.scaleNv21(src, 8, 6, 7, 6)) // odd target
    }

    @Test
    fun `two by two to four by four doubles each source pixel and replicates chroma`() {
        val width = 2
        val height = 2
        val src = ByteArray(width * height * 3 / 2)
        src[0] = 1; src[1] = 2; src[2] = 3; src[3] = 4 // Y
        src[4] = 77; src[5] = 78 // V, U

        val out = YuvConverter.scaleNv21(src, width, height, 4, 4)

        val expectedY = byteArrayOf(
            1, 1, 2, 2,
            1, 1, 2, 2,
            3, 3, 4, 4,
            3, 3, 4, 4,
        )
        for (i in expectedY.indices) {
            assertEquals("Y $i", expectedY[i], out[i])
        }
        val expectedUv = byteArrayOf(77, 78, 77, 78, 77, 78, 77, 78)
        for (i in expectedUv.indices) {
            assertEquals("UV $i", expectedUv[i], out[16 + i])
        }
    }

    @Test
    fun `aspect fill center-crops the wider axis`() {
        // 4x2 source into a square target: the height binds, so the visible
        // window is the centered 2-wide band (columns 1 and 2).
        val src = ByteArray(4 * 2 * 3 / 2)
        val srcY = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
        System.arraycopy(srcY, 0, src, 0, srcY.size)
        src[8] = 100; src[9] = 101 // first VU pair
        src[10] = 102; src[11] = 103 // second VU pair

        val out = YuvConverter.scaleNv21(src, 4, 2, 2, 2)

        val expectedY = byteArrayOf(2, 3, 6, 7)
        for (i in expectedY.indices) {
            assertEquals("Y $i", expectedY[i], out[i])
        }
        assertEquals(100.toByte(), out[4]) // V
        assertEquals(101.toByte(), out[5]) // U
    }

    @Test
    fun `same-aspect upscale samples every output pixel from the source lattice`() {
        // 16:9 → 16:9: no crop, the direct out*src/out mapping, spot-checked.
        val w = 8
        val h = 4
        val ow = 16
        val oh = 8
        val src = patternNv21(w, h)
        val out = YuvConverter.scaleNv21(src, w, h, ow, oh)

        assertEquals(ow * oh * 3 / 2, out.size)
        for (y in intArrayOf(0, 3, 7)) {
            for (x in intArrayOf(0, 5, 15)) {
                val expected = src[(y * h / oh) * w + (x * w / ow)]
                assertEquals("Y($x,$y)", expected, out[y * ow + x])
            }
        }
    }

    @Test
    fun `encode-path resolution ladders produce the configured sizes`() {
        val src = patternNv21(1280, 720)
        val before = src.copyOf()
        for (target in listOf(640 to 480, 1920 to 1080, 1280 to 720, 960 to 720, 1440 to 1080)) {
            val out = YuvConverter.scaleNv21(src, 1280, 720, target.first, target.second)
            assertEquals("$target size", target.first * target.second * 3 / 2, out.size)
        }
        assertArrayEquals("input must not be mutated", before, src)
    }

    @Test
    fun `four-three analysis to four-three encode upscales without cropping`() {
        // 960x720 → 1440x1080: aspects match, so the scale-to-cover window is
        // the full source — every output pixel maps the direct src lattice.
        val w = 960
        val h = 720
        val ow = 1440
        val oh = 1080
        val src = patternNv21(w, h)
        val before = src.copyOf()
        val out = YuvConverter.scaleNv21(src, w, h, ow, oh)

        assertEquals(ow * oh * 3 / 2, out.size)
        for (y in intArrayOf(0, 539, 1079)) {
            for (x in intArrayOf(0, 719, 1439)) {
                val expected = src[(y * h / oh) * w + (x * w / ow)]
                assertEquals("Y($x,$y)", expected, out[y * ow + x])
            }
        }
        assertArrayEquals("input must not be mutated", before, src)
    }

    @Test
    fun `interleaved nv12 layout converts through the nv12 bulk path`() {
        val width = 8
        val height = 8
        val y = ByteBuffer.wrap(ByteArray(width * height) { i -> yValue(i / width, i % width) })
        val uvWidth = width / 2
        val uvHeight = height / 2
        val interleaved = ByteArray(uvWidth * uvHeight * 2)
        var i = 0
        for (row in 0 until uvHeight) {
            for (col in 0 until uvWidth) {
                interleaved[i++] = uValue(row, col)
                interleaved[i++] = vValue(row, col)
            }
        }
        val u = ByteBuffer.wrap(interleaved, 0, interleaved.size)
        val v = ByteBuffer.wrap(interleaved, 1, interleaved.size - 1)
        val result = YuvConverter.yuvToNv21(
            yBuffer = y, uBuffer = u, vBuffer = v,
            yRowStride = width, yPixelStride = 1,
            uRowStride = width, uPixelStride = 2,
            vRowStride = width, vPixelStride = 2,
            width = width, height = height, cropLeft = 0, cropTop = 0,
        )
        assertArrayEquals(expectedNv21(width, height), result)
    }

    @Test
    fun `rotateAndScaleNv21 matches separate rotateNv21 then scaleNv21 across rotations`() {
        val w = 12
        val h = 8
        val src = patternNv21(w, h)
        for (rotation in listOf(0, 90, 180, 270)) {
            val rotW = if (rotation == 90 || rotation == 270) h else w
            val rotH = if (rotation == 90 || rotation == 270) w else h
            for ((outW, outH) in listOf(16 to 12, 8 to 8, 6 to 10, rotW to rotH)) {
                val expected = YuvConverter.scaleNv21(
                    YuvConverter.rotateNv21(src, w, h, rotation),
                    rotW,
                    rotH,
                    outW,
                    outH,
                )
                val actual = YuvConverter.rotateAndScaleNv21(src, w, h, rotation, outW, outH)
                assertArrayEquals("rot=$rotation out=${outW}x$outH", expected, actual)
            }
        }
    }

    @Test
    fun `nv21ToNv12Into and nv21ToI420Into write exact bytes into caller buffer`() {
        val w = 8
        val h = 6
        val src = patternNv21(w, h)
        val nv12Dst = ByteArray(src.size + 16)
        YuvConverter.nv21ToNv12Into(src, w, h, nv12Dst)
        assertArrayEquals(YuvConverter.nv21ToNv12(src, w, h), nv12Dst.copyOf(src.size))

        val i420Dst = ByteArray(src.size + 16)
        YuvConverter.nv21ToI420Into(src, w, h, i420Dst)
        assertArrayEquals(YuvConverter.nv21ToI420(src, w, h), i420Dst.copyOf(src.size))
    }

    @Test
    fun `separate ByteBuffer views with position zero use row bulk path for pixelStride 2`() {
        val width = 8
        val height = 8
        val y = ByteBuffer.wrap(ByteArray(width * height) { i -> yValue(i / width, i % width) })
        val uvWidth = width / 2
        val uvHeight = height / 2
        // Separate buffers both starting at position 0, just like real Camera2 ImageProxy planes
        val vArr = ByteArray(uvWidth * uvHeight * 2)
        val uArr = ByteArray(uvWidth * uvHeight * 2)
        for (row in 0 until uvHeight) {
            for (col in 0 until uvWidth) {
                val idx = (row * uvWidth + col) * 2
                vArr[idx] = vValue(row, col)
                uArr[idx] = uValue(row, col)
            }
        }
        val result = YuvConverter.yuvToNv21(
            yBuffer = y,
            uBuffer = ByteBuffer.wrap(uArr),
            vBuffer = ByteBuffer.wrap(vArr),
            yRowStride = width, yPixelStride = 1,
            uRowStride = width, uPixelStride = 2,
            vRowStride = width, vPixelStride = 2,
            width = width, height = height, cropLeft = 0, cropTop = 0,
        )
        assertArrayEquals(expectedNv21(width, height), result)
    }

    @Test
    fun `only a transferred packed luma buffer becomes the published frame`() {
        val packed = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, -1, -1, -1, -1)
        val padded = byteArrayOf(1, 2, 3, 4, 0, 0, 5, 6, 7, 8, 0, 0)
        val expected = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 21, 11, 22, 12)
        fun convert(y: ByteArray, stride: Int, transfer: Boolean) =
            YuvConverter.rawPlanesToNv21(
                y, byteArrayOf(11, 0, 12), byteArrayOf(21, 0, 22),
                stride, 1, 4, 2, 4, 2, 4, 2, takeYBuffer = transfer,
            )
        val copy = convert(packed, 4, false)
        org.junit.Assert.assertNotSame(packed, copy)
        assertArrayEquals(expected, copy)
        val cropped = convert(padded, 6, true)
        org.junit.Assert.assertNotSame(padded, cropped)
        assertArrayEquals(expected, cropped)
        org.junit.Assert.assertSame(packed, convert(packed, 4, true))
        assertArrayEquals(expected, packed)
    }

    @Test
    fun `rawPlanesToNv21 matches yuvToNv21 for semi-planar and planar layouts`() {
        val width = 8
        val height = 8
        val yArr = ByteArray(width * height) { i -> yValue(i / width, i % width) }
        val uvWidth = width / 2
        val uvHeight = height / 2

        // Semi-planar pixelStride=2
        val vSemi = ByteArray(uvWidth * uvHeight * 2)
        val uSemi = ByteArray(uvWidth * uvHeight * 2)
        for (row in 0 until uvHeight) {
            for (col in 0 until uvWidth) {
                val idx = (row * uvWidth + col) * 2
                vSemi[idx] = vValue(row, col)
                uSemi[idx] = uValue(row, col)
            }
        }
        assertArrayEquals(
            expectedNv21(width, height),
            YuvConverter.rawPlanesToNv21(
                yArr, uSemi, vSemi,
                yRowStride = width, yPixelStride = 1,
                uRowStride = width, uPixelStride = 2,
                vRowStride = width, vPixelStride = 2,
                width = width, height = height,
            ),
        )

        // Planar pixelStride=1
        val uPlanar = ByteArray(uvWidth * uvHeight) { i -> uValue(i / uvWidth, i % uvWidth) }
        val vPlanar = ByteArray(uvWidth * uvHeight) { i -> vValue(i / uvWidth, i % uvWidth) }
        assertArrayEquals(
            expectedNv21(width, height),
            YuvConverter.rawPlanesToNv21(
                yArr, uPlanar, vPlanar,
                yRowStride = width, yPixelStride = 1,
                uRowStride = uvWidth, uPixelStride = 1,
                vRowStride = uvWidth, vPixelStride = 1,
                width = width, height = height,
            ),
        )
    }
}
