package com.raulshma.lenscast.streaming

import com.raulshma.lenscast.camera.model.MaskingZone
import com.raulshma.lenscast.camera.model.OverlaySettings
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Test

/**
 * The shared upright-rotate + stamp contract for the WHEP tap, the WHIP
 * publisher, and the detection snapshot fallback (formerly
 * `WhepTapFrameTest`, `WhipFramePreparationTest`, and
 * `SnapshotFrameStoreMaskingTest`, one copy each): viewers/snapshots see the
 * same burned-in overlay as every other output, rotation happens before
 * masking (zones are upright-normalized), and the caller's array — the
 * camera's shared analysis frame or the snapshot store's retained frame —
 * stays clean. Pure NV21 through fake rasterizers; the libwebrtc transports
 * around the WHEP/WHIP call sites stay device-only.
 */
class UprightStampedFrameTest {

    /** An opaque 4x2 strip at Y=200, so a stamped pixel reads exactly 200. */
    private class FakeRasterizer : EncodedOverlayCompositor.Rasterizer {
        override fun render(
            settings: OverlaySettings,
            targetWidth: Int,
            nowMs: Long,
        ): EncodedOverlayCompositor.YuvaStrip {
            val strip = ByteArray(4 * 2 * 4)
            for (i in 0 until 4 * 2) {
                strip[i * 4] = 200.toByte()
                strip[i * 4 + 1] = 54
                strip[i * 4 + 2] = 242.toByte()
                strip[i * 4 + 3] = 0xFF.toByte()
            }
            return EncodedOverlayCompositor.YuvaStrip(strip, 4, 2)
        }
    }

    private val noStrip = EncodedOverlayCompositor.Rasterizer { _, _, _ -> null }

    private fun textCompositor(): EncodedOverlayCompositor =
        EncodedOverlayCompositor(FakeRasterizer()).apply {
            setOverlaySettings(OverlaySettings(enabled = true, showTimestamp = true))
        }

    private fun maskingCompositor(): EncodedOverlayCompositor =
        EncodedOverlayCompositor(noStrip).apply {
            setOverlaySettings(
                OverlaySettings(
                    enabled = false,
                    maskingEnabled = true,
                    maskingZones = listOf(MaskingZone(x = 0.25f, y = 0.25f, width = 0.25f, height = 0.25f)),
                ),
            )
        }

    private fun disabledCompositor(): EncodedOverlayCompositor =
        EncodedOverlayCompositor(noStrip).apply {
            setOverlaySettings(OverlaySettings(enabled = false, showTimestamp = true))
        }

    @Test
    fun `the frame carries the burned-in text overlay at rotation 0`() {
        val cameraFrame = ByteArray(64 * 64 * 3 / 2)
        val prepared = UprightStampedFrame.prepare(cameraFrame, 64, 64, rotation = 0, textCompositor(), nowMs = 0)

        assertEquals(64, prepared.width)
        assertEquals(64, prepared.height)
        assertEquals(200, prepared.nv21[16 * 64 + 16].toInt() and 0xFF)
        // The camera array feeds the other taps clean.
        assertNotSame(cameraFrame, prepared.nv21)
        assertArrayEquals(ByteArray(cameraFrame.size), cameraFrame)
    }

    @Test
    fun `rotation 90 swaps dimensions and still stamps`() {
        val cameraFrame = ByteArray(64 * 32 * 3 / 2)
        val prepared = UprightStampedFrame.prepare(cameraFrame, 64, 32, rotation = 90, textCompositor(), nowMs = 0)

        assertEquals(32, prepared.width)
        assertEquals(64, prepared.height)
        assertEquals(200, prepared.nv21[16 * 32 + 16].toInt() and 0xFF)
        assertArrayEquals(ByteArray(cameraFrame.size), cameraFrame)
    }

    @Test
    fun `privacy masks stamp at rotation 0 without mutating the source`() {
        val cameraFrame = ByteArray(64 * 64 * 3 / 2) { 90.toByte() }

        val prepared = UprightStampedFrame.prepare(cameraFrame, 64, 64, rotation = 0, maskingCompositor(), nowMs = 0)

        assertEquals(0, prepared.nv21[20 * 64 + 20].toInt() and 0xFF)
        assertEquals(90, cameraFrame[20 * 64 + 20].toInt() and 0xFF)
        assertNotSame(cameraFrame, prepared.nv21)
    }

    @Test
    fun `rotation 90 rotates before masking and preserves the source`() {
        val cameraFrame = ByteArray(64 * 32 * 3 / 2) { 90.toByte() }

        val prepared = UprightStampedFrame.prepare(cameraFrame, 64, 32, rotation = 90, maskingCompositor(), nowMs = 0)

        assertEquals(32, prepared.width)
        assertEquals(64, prepared.height)
        assertEquals(0, prepared.nv21[20 * 32 + 10].toInt() and 0xFF)
        assertArrayEquals(ByteArray(cameraFrame.size) { 90.toByte() }, cameraFrame)
    }

    @Test
    fun `a disabled overlay passes a clean private copy`() {
        val cameraFrame = ByteArray(64 * 64 * 3 / 2) { (it % 251).toByte() }

        val prepared = UprightStampedFrame.prepare(cameraFrame, 64, 64, rotation = 0, disabledCompositor(), nowMs = 0)

        assertNotSame(cameraFrame, prepared.nv21)
        assertArrayEquals(cameraFrame, prepared.nv21)
    }

    @Test
    fun `rotation 180 keeps dimensions and rotates the content`() {
        // 4x2 NV21: luma 1..8, chroma pairs (9,10) (11,12). 180 reverses both.
        val cameraFrame = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12)

        val prepared = UprightStampedFrame.prepare(cameraFrame, 4, 2, rotation = 180, disabledCompositor(), nowMs = 0)

        assertEquals(4, prepared.width)
        assertEquals(2, prepared.height)
        assertArrayEquals(byteArrayOf(8, 7, 6, 5, 4, 3, 2, 1, 11, 12, 9, 10), prepared.nv21)
        assertNotSame(cameraFrame, prepared.nv21)
        assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12), cameraFrame)
    }

    @Test
    fun `rotation 270 swaps dimensions and rotates the content`() {
        // 4x2 NV21: luma 1..8, chroma pairs (9,10) (11,12). 270 -> 2x4.
        val cameraFrame = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12)

        val prepared = UprightStampedFrame.prepare(cameraFrame, 4, 2, rotation = 270, disabledCompositor(), nowMs = 0)

        assertEquals(2, prepared.width)
        assertEquals(4, prepared.height)
        assertArrayEquals(byteArrayOf(4, 8, 3, 7, 2, 6, 1, 5, 11, 12, 9, 10), prepared.nv21)
        assertNotSame(cameraFrame, prepared.nv21)
        assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12), cameraFrame)
    }

    @Test
    fun `an unrecognised rotation is treated as upright with a private copy`() {
        val cameraFrame = ByteArray(64 * 64 * 3 / 2) { (it % 251).toByte() }

        val prepared = UprightStampedFrame.prepare(cameraFrame, 64, 64, rotation = 45, disabledCompositor(), nowMs = 0)

        assertEquals(64, prepared.width)
        assertEquals(64, prepared.height)
        assertNotSame(cameraFrame, prepared.nv21)
        assertArrayEquals(cameraFrame, prepared.nv21)
    }

    @Test
    fun `no compositor still returns a private upright copy at rotation 0`() {
        val retained = ByteArray(64 * 64 * 3 / 2) { (it % 251).toByte() }

        val prepared = UprightStampedFrame.prepare(retained, 64, 64, rotation = 0, compositor = null, nowMs = 0)

        assertEquals(64, prepared.width)
        assertEquals(64, prepared.height)
        assertNotSame(retained, prepared.nv21)
        assertArrayEquals(retained, prepared.nv21)
    }

    @Test
    fun `no compositor rotates with swapped dimensions and no stamp`() {
        val retained = ByteArray(64 * 32 * 3 / 2) { 100.toByte() }

        val prepared = UprightStampedFrame.prepare(retained, 64, 32, rotation = 90, compositor = null, nowMs = 0)

        assertEquals(32, prepared.width)
        assertEquals(64, prepared.height)
        assertNotSame(retained, prepared.nv21)
        // No stamp: every luma byte is still the retained frame's 100.
        assertArrayEquals(ByteArray(64 * 32 * 3 / 2) { 100.toByte() }, prepared.nv21)
        assertArrayEquals(ByteArray(retained.size) { 100.toByte() }, retained)
    }
}
