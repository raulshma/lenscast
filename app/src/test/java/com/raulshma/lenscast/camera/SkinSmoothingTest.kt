package com.raulshma.lenscast.camera

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * The shared skin-smoothing effect (issue #49): zero strength is a true
 * bypass (byte-identical), flat areas actually smooth, and a hard edge
 * survives — the edge-preservation contract every output (live, recording,
 * photo) shares through this one engine.
 */
class SkinSmoothingTest {

    private fun nv21(width: Int, height: Int, yValue: (x: Int, y: Int) -> Int): ByteArray {
        val data = ByteArray(width * height * 3 / 2)
        for (y in 0 until height) for (x in 0 until width) {
            data[y * width + x] = yValue(x, y).toByte()
        }
        // Neutral chroma.
        for (i in width * height until data.size) data[i] = 128.toByte()
        return data
    }

    private fun variance(values: IntArray): Double {
        val mean = values.average()
        return values.map { (it - mean) * (it - mean) }.average()
    }

    @Test
    fun `zero strength is a byte identical bypass`() {
        val engine = SkinSmoothingEngine()
        val frame = nv21(32, 24) { x, y -> (x * 37 + y * 91) % 256 }
        val original = frame.copyOf()
        engine.smoothNv21InPlace(frame, 32, 24, strength = 0f)
        assertArrayEquals(original, frame)
    }

    @Test
    fun `a uniform frame stays uniform`() {
        val engine = SkinSmoothingEngine()
        val frame = nv21(32, 24) { _, _ -> 180 }
        engine.smoothNv21InPlace(frame, 32, 24, strength = 1f)
        val y = IntArray(32 * 24) { frame[it].toInt() and 0xFF }
        assertTrue(y.all { abs(it - 180) <= 1 })
    }

    @Test
    fun `flat-area noise variance drops under smoothing`() {
        val engine = SkinSmoothingEngine()
        // Deterministic pseudo-noise around a flat skin tone.
        val frame = nv21(64, 48) { x, y -> 160 + (((x * 2654435761L + y * 40503L) ushr 8) % 41L).toInt() - 20 }
        val before = IntArray(64 * 48) { frame[it].toInt() and 0xFF }
        engine.smoothNv21InPlace(frame, 64, 48, strength = 0.8f)
        val after = IntArray(64 * 48) { frame[it].toInt() and 0xFF }
        assertTrue(
            "variance ${variance(after)} should be below ${variance(before)}",
            variance(after) < variance(before) * 0.7,
        )
    }

    @Test
    fun `a hard edge keeps its contrast`() {
        val engine = SkinSmoothingEngine()
        val frame = nv21(64, 48) { x, _ -> if (x < 32) 40 else 220 }
        engine.smoothNv21InPlace(frame, 64, 48, strength = 1f)
        val darkSide = frame[24 * 64 + 8].toInt() and 0xFF
        val brightSide = frame[24 * 64 + 60].toInt() and 0xFF
        // Well inside each flat side the original level survives (the blur
        // of a constant region is that constant) and the step stays a step.
        assertTrue("dark side $darkSide", abs(darkSide - 40) <= 6)
        assertTrue("bright side $brightSide", abs(brightSide - 220) <= 6)
        assertTrue("contrast ${brightSide - darkSide}", brightSide - darkSide > 150)
    }

    @Test
    fun `strength grows the blur source`() {
        assertTrue(SkinSmoothingEngine.downscaleFactor(0f) < SkinSmoothingEngine.downscaleFactor(0.5f))
        assertTrue(SkinSmoothingEngine.downscaleFactor(0.5f) < SkinSmoothingEngine.downscaleFactor(1f))
    }

    @Test
    fun `odd dimensions pass through untouched`() {
        val engine = SkinSmoothingEngine()
        val data = ByteArray(33 * 25)
        val original = data.copyOf()
        engine.smoothNv21InPlace(data, 33, 25, strength = 1f)
        assertArrayEquals(original, data)
    }

    @Test
    fun `argb blend smooths flat noise and keeps alpha`() {
        val width = 32
        val height = 24
        val pixels = IntArray(width * height) { i ->
            val noise = (((i * 2654435761L) ushr 8) % 31L).toInt() - 15
            val v = 170 + noise
            (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
        val before = pixels.copyOf()
        // Blurred source: solid mid-tone at quarter resolution.
        val smallW = 8
        val smallH = 6
        val small = IntArray(smallW * smallH) { (0xFF shl 24) or (170 shl 16) or (170 shl 8) or 170 }
        smoothArgbInPlace(pixels, width, height, small, smallW, smallH, strength = 0.8f)
        val channel = { p: Int -> (p ushr 16) and 0xFF }
        val beforeVariance = variance(IntArray(pixels.size) { channel(before[it]) })
        val afterVariance = variance(IntArray(pixels.size) { channel(pixels[it]) })
        assertTrue("variance $afterVariance < $beforeVariance", afterVariance < beforeVariance * 0.7)
        assertTrue(pixels.all { (it ushr 24) == 0xFF })
    }

    @Test fun `partial blocks preserve constant planes and do not touch trailing bytes`() {
        val engine = SkinSmoothingEngine()
        for (width in listOf(6, 642, 640, 14)) {
            val frame = nv21(width, 10) { _, _ -> 92 } + byteArrayOf(7, 9)
            val original = frame.copyOf()
            engine.smoothNv21InPlace(frame, width, 10, 0.6f)
            assertArrayEquals(original, frame)
        }
    }
}
