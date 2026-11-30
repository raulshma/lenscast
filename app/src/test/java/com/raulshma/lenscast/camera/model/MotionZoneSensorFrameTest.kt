package com.raulshma.lenscast.camera.model

import com.raulshma.lenscast.capture.MotionEventPolicy
import com.raulshma.lenscast.capture.frameWithBlock
import com.raulshma.lenscast.core.YuvConverter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The picture→sensor mapping the detector relies on. The first block pins
 * the algebra on the unit square; the last block closes the loop against the
 * real rotation code: a bright block rotated by [YuvConverter.rotateNv21]
 * must land inside the rect the mapping predicts, which is what makes a
 * zone drawn on the picture mean the same thing to the detector.
 */
class MotionZoneSensorFrameTest {

    private fun zone(x: Float, y: Float, w: Float, h: Float) = MotionZone(x = x, y = y, width = w, height = h)

    private fun assertRect(expected: MotionZone, actual: MotionZone) {
        assertEquals(expected.x, actual.x, 1e-6f)
        assertEquals(expected.y, actual.y, 1e-6f)
        assertEquals(expected.width, actual.width, 1e-6f)
        assertEquals(expected.height, actual.height, 1e-6f)
    }

    // ── the algebra on the unit square ──

    @Test
    fun `rotation 0 and off-ladder angles are the identity`() {
        val z = zone(0.1f, 0.2f, 0.3f, 0.4f)
        assertEquals(z, MotionZone.toSensorFrame(z, 0))
        assertEquals(z, MotionZone.toSensorFrame(z, 45))
        assertEquals(z, MotionZone.toSensorFrame(z, -90))
        assertEquals(z, MotionZone.toSensorFrame(z, 360))
    }

    @Test
    fun `rotation 90 maps the picture top-left corner to the sensor bottom-left`() {
        // Clockwise: the sensor's left column becomes the picture's top row.
        assertRect(zone(0f, 0.75f, 0.25f, 0.25f), MotionZone.toSensorFrame(zone(0f, 0f, 0.25f, 0.25f), 90))
    }

    @Test
    fun `rotation 90 maps the picture bottom-right corner to the sensor top-right`() {
        assertRect(zone(0.75f, 0f, 0.25f, 0.25f), MotionZone.toSensorFrame(zone(0.75f, 0.75f, 0.25f, 0.25f), 90))
    }

    @Test
    fun `a quarter turn swaps width and height`() {
        assertRect(zone(0.5f, 0.25f, 0.25f, 0.5f), MotionZone.toSensorFrame(zone(0.25f, 0.5f, 0.5f, 0.25f), 90))
        assertRect(zone(0.25f, 0.25f, 0.25f, 0.5f), MotionZone.toSensorFrame(zone(0.25f, 0.5f, 0.5f, 0.25f), 270))
    }

    @Test
    fun `rotation 180 flips both axes and keeps the size`() {
        assertRect(zone(0.65f, 0.4f, 0.35f, 0.6f), MotionZone.toSensorFrame(zone(0f, 0f, 0.35f, 0.6f), 180))
        assertRect(zone(0f, 0f, 0.35f, 0.6f), MotionZone.toSensorFrame(zone(0.65f, 0.4f, 0.35f, 0.6f), 180))
    }

    @Test
    fun `rotation 270 maps the picture top-left corner to the sensor top-right`() {
        // Counter-clockwise: the sensor's top row becomes the picture's left column.
        assertRect(zone(0.75f, 0f, 0.25f, 0.25f), MotionZone.toSensorFrame(zone(0f, 0f, 0.25f, 0.25f), 270))
    }

    @Test
    fun `rotation 270 maps the picture bottom-right corner to the sensor bottom-left`() {
        assertRect(zone(0f, 0.75f, 0.25f, 0.25f), MotionZone.toSensorFrame(zone(0.75f, 0.75f, 0.25f, 0.25f), 270))
    }

    @Test
    fun `a rect stays inside the frame under every rotation`() {
        val z = zone(0.15f, 0.25f, 0.3f, 0.2f)
        for (rotation in listOf(0, 90, 180, 270)) {
            val mapped = MotionZone.toSensorFrame(z, rotation)
            assertTrue("x @ $rotation", mapped.x >= 0f && mapped.x + mapped.width <= 1f + 1e-6f)
            assertTrue("y @ $rotation", mapped.y >= 0f && mapped.y + mapped.height <= 1f + 1e-6f)
        }
    }

    @Test
    fun `four quarter-turns return the original`() {
        val original = zone(0.15f, 0.25f, 0.3f, 0.2f)
        var clockwise = original
        repeat(4) { clockwise = MotionZone.toSensorFrame(clockwise, 90) }
        assertRect(original, clockwise)
        var counterClockwise = original
        repeat(4) { counterClockwise = MotionZone.toSensorFrame(counterClockwise, 270) }
        assertRect(original, counterClockwise)
    }

    @Test
    fun `identity and metadata pass through untouched`() {
        val z = MotionZone(id = "id", label = "Doorway", enabled = true, x = 0.1f, y = 0.2f, width = 0.3f, height = 0.4f)
        val mapped = MotionZone.toSensorFrame(z, 90)
        assertEquals("id", mapped.id)
        assertEquals("Doorway", mapped.label)
        assertEquals(true, mapped.enabled)
    }

    // ── the loop closed against the real rotation code ──

    @Test
    fun `a block the real rotation moves lands inside the mapped rect`() {
        // A sensor frame 64 wide × 32 tall with a bright block in its top-left.
        val width = 64
        val height = 32
        val sensorBlock = zone(0f, 0f, 0.25f, 0.5f)
        val frame = frameWithBlock(width, height, x = 0, y = 0, w = 16, h = 16)

        for (rotation in listOf(0, 90, 180, 270)) {
            // Where the block ends up in the picture: the forward transform of
            // its sensor rect, written out per rotation as an independent
            // reference (the inverse of what toSensorFrame does).
            val pictureBlock = when (rotation) {
                90 -> zone(1f - sensorBlock.y - sensorBlock.height, sensorBlock.x, sensorBlock.height, sensorBlock.width)
                180 -> zone(1f - sensorBlock.x - sensorBlock.width, 1f - sensorBlock.y - sensorBlock.height, sensorBlock.width, sensorBlock.height)
                270 -> zone(sensorBlock.y, 1f - sensorBlock.x - sensorBlock.width, sensorBlock.height, sensorBlock.width)
                else -> sensorBlock
            }
            // The operator draws a zone on the picture exactly over the block.
            val sensorZone = MotionZone.toSensorFrame(pictureBlock, rotation)

            val rotated = YuvConverter.rotateNv21(frame, width, height, rotation)
            val picW = if (rotation == 90 || rotation == 270) height else width
            val picH = if (rotation == 90 || rotation == 270) width else height

            // 1. The bright block really is where the reference says, in the real rotated output.
            val cx = ((pictureBlock.x + pictureBlock.width / 2) * picW).toInt().coerceIn(0, picW - 1)
            val cy = ((pictureBlock.y + pictureBlock.height / 2) * picH).toInt().coerceIn(0, picH - 1)
            assertEquals("block centre is bright @ $rotation", 235, rotated[cy * picW + cx].toInt() and 0xFF)

            // 2. The sensor-space zone really covers the block in the sensor frame.
            val sx = ((sensorBlock.x + sensorBlock.width / 2) * width).toInt()
            val sy = ((sensorBlock.y + sensorBlock.height / 2) * height).toInt()
            assertTrue(
                "sensor zone covers the block @ $rotation",
                MotionZone.overlapsSample(sensorZone, sx.toFloat() / width, sy.toFloat() / height, 1f / width, 1f / height),
            )
            // 3. The mapping is the exact inverse of the independent forward reference.
            assertRect(sensorBlock, MotionZone.toSensorFrame(pictureBlock, rotation))
        }
    }

    @Test
    fun `motion in the picture's zone fires on the rotated frame`() {
        // Portrait phone: the sensor frame is landscape, the picture is upright.
        val width = 64
        val height = 32
        // A hand in the picture's top-left quadrant...
        val pictureZone = zone(0f, 0f, 0.5f, 0.5f)
        val sensorZone = MotionZone.toSensorFrame(pictureZone, 90)
        // ...is physically the sensor's bottom-left quadrant.
        assertRect(zone(0f, 0.5f, 0.5f, 0.5f), sensorZone)

        val still = frameWithBlock(width, height, x = 0, y = 0, w = 0, h = 0)
        val moved = frameWithBlock(width, height, x = 0, y = 16, w = 32, h = 16)
        val last = MotionEventPolicy.lumaGrid(still, width, height)
        val current = MotionEventPolicy.lumaGrid(moved, width, height)
        val verdict = MotionEventPolicy.evaluateGrid(
            lastGrid = last, currentGrid = current, zones = listOf(sensorZone),
            nowMs = 100_000, lastFireMs = 0, framesSeen = MotionEventPolicy.WARMUP_FRAMES,
        )
        assertTrue(verdict.fire)
    }
}
