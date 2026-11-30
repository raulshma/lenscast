package com.raulshma.lenscast.capture

import com.raulshma.lenscast.camera.model.MotionZone
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Collections

/**
 * The detector's zone remapping: zones are picture-space, the frame is the
 * raw sensor frame, and the detector carries one into the other at the
 * rotation the frame path hands it. These pin the cache — a rotation write
 * re-targets the evaluation, an unchanged write is free, a zones write
 * re-maps — because the frame path writes [MotionDetector.rotation] on
 * every single frame.
 */
class MotionDetectorTest {

    private companion object {
        const val WIDTH = 64
        const val HEIGHT = 32
        const val WARM = MotionEventPolicy.WARMUP_FRAMES.toInt() + 2

        /** A frame of the rig's size; no block is the still frame. */
        fun frame(blockX: Int = 0, blockY: Int = 0, blockW: Int = 0, blockH: Int = 0): ByteArray =
            frameWithBlock(WIDTH, HEIGHT, x = blockX, y = blockY, w = blockW, h = blockH)
    }

    /**
     * A hand over the sensor's top-left, clear of the tile grid's lines (tile
     * rows are 5 px tall on a 32 px frame, so a block ending at pixel 15
     * would bleed into row 3 — the row the 90° zone starts on).
     */
    private fun topLeftHand() = frame(blockX = 0, blockY = 0, blockW = 32, blockH = 12)

    /** A hand over the sensor's bottom-left, clear of the tile grid's lines. */
    private fun bottomLeftHand() = frame(blockX = 0, blockY = 20, blockW = 32, blockH = 12)

    private fun zone(label: String, x: Float = 0f, y: Float = 0f, w: Float = 0.5f, h: Float = 0.5f) =
        MotionZone(label = label, x = x, y = y, width = w, height = h, enabled = true)

    /** The operator drew one zone over the picture's top-left quadrant. */
    private fun doorway() = listOf(zone("Doorway"))

    /** An enabled detector, past warmup on a still frame; [events] collects each fire's zone labels. */
    private class Rig {
        val events: MutableList<List<String>> = Collections.synchronizedList(mutableListOf())
        val detector = MotionDetector { _, zones -> events.add(zones) }
        // Far past the epoch so the cooldown gate (`now - lastFire >= cooldown`) clears.
        var now = 100_000L

        fun warm() {
            repeat(WARM) { detector.feed(frame(), WIDTH, HEIGHT, now++) }
        }
    }

    @Test
    fun `rotation 90 - the picture top-left zone watches the sensor bottom-left`() {
        val rig = Rig()
        rig.detector.enabled = true
        rig.detector.rotation = 90
        rig.detector.zones = doorway()
        rig.warm()

        rig.detector.feed(bottomLeftHand(), WIDTH, HEIGHT, rig.now)
        assertEquals(listOf(listOf("Doorway")), rig.events)

        rig.detector.reset()
        rig.warm()
        rig.detector.feed(topLeftHand(), WIDTH, HEIGHT, rig.now)
        assertEquals("the hand outside the zone is ignored", 1, rig.events.size)
    }

    @Test
    fun `rotation write re-targets the evaluation`() {
        val rig = Rig()
        rig.detector.enabled = true
        rig.detector.zones = doorway()

        // Rotation 0: the picture's top-left is the sensor's top-left — fires.
        rig.warm()
        rig.detector.feed(topLeftHand(), WIDTH, HEIGHT, rig.now)
        assertEquals(listOf(listOf("Doorway")), rig.events)

        // Same zone, same hand, quarter turn: the zone moved to the sensor's
        // bottom-left and the hand at the top-left is now outside it.
        rig.detector.reset()
        rig.detector.rotation = 90
        rig.warm()
        rig.detector.feed(topLeftHand(), WIDTH, HEIGHT, rig.now)
        assertEquals(1, rig.events.size)

        // ...and the bottom-left hand is now inside.
        rig.detector.feed(bottomLeftHand(), WIDTH, HEIGHT, rig.now)
        assertEquals(2, rig.events.size)
    }

    @Test
    fun `unchanged rotation write is a no-op`() {
        val rig = Rig()
        rig.detector.enabled = true
        rig.detector.zones = doorway()
        rig.warm()

        // The frame path writes the rotation on every frame; redundancy must not disturb anything.
        repeat(50) { rig.detector.rotation = 0 }
        rig.detector.feed(topLeftHand(), WIDTH, HEIGHT, rig.now)
        assertEquals(listOf(listOf("Doorway")), rig.events)
    }

    @Test
    fun `zones write re-maps immediately`() {
        val rig = Rig()
        rig.detector.enabled = true
        rig.detector.rotation = 90
        rig.detector.zones = doorway()
        rig.warm()

        // The operator moves the zone to the picture's top-right quadrant:
        // at 90° (clockwise) that is the sensor's top-left.
        rig.detector.zones = listOf(zone("Window", x = 0.5f))
        rig.detector.feed(topLeftHand(), WIDTH, HEIGHT, rig.now)
        assertEquals(listOf(listOf("Window")), rig.events)
    }
}
