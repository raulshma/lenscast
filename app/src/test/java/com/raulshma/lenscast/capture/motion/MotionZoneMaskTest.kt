package com.raulshma.lenscast.capture.motion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A zone owns the cells whose centers lie inside it, so neighbouring zones never share one. */
class MotionZoneMaskTest {

    @Test
    fun `a cell belongs when its center lies inside the zone`() {
        val mask = MotionZoneMask.cellsInside(zoneOf("Doorway", w = 0.5f, h = 0.5f), 10, 10)
        assertEquals(25, mask.sum())
        assertEquals(1, mask[0].toInt())
        assertEquals(1, mask[4 * 10 + 4].toInt())
        assertEquals(0, mask[4 * 10 + 5].toInt())
        assertEquals(0, mask[5 * 10 + 4].toInt())
        assertEquals(0, mask[9 * 10 + 9].toInt())
    }

    @Test
    fun `the zone's top and left edges are inclusive and its bottom and right edges are not`() {
        // Cell centers on a 4×2 grid sit at x 0.125, 0.375, 0.625, 0.875 and y 0.25, 0.75.
        val wide = MotionZoneMask.cellsInside(zoneOf("Window", x = 0.375f, w = 0.5f), 4, 2)
        assertEquals(4, wide.sum())
        assertEquals(0, wide[0].toInt())
        assertEquals(1, wide[1].toInt())
        assertEquals(1, wide[2].toInt())
        assertEquals(0, wide[3].toInt())
        assertEquals(1, wide[4 + 1].toInt())

        val low = MotionZoneMask.cellsInside(zoneOf("Sill", y = 0.5f, h = 0.5f), 4, 2)
        assertEquals(4, low.sum())
        assertEquals(0, low[0].toInt())
        assertEquals(1, low[4].toInt())
    }

    @Test
    fun `a zone thinner than a cell still watches the cell its center falls in`() {
        // No cell center of a 10×10 grid lies in x 0.11..0.13, y 0.41..0.43; the zone's center (0.12, 0.42) is in cell (1, 4).
        val mask = MotionZoneMask.cellsInside(zoneOf("Beam", x = 0.11f, y = 0.41f, w = 0.02f, h = 0.02f), 10, 10)
        assertEquals(1, mask.sum())
        assertEquals(1, mask[4 * 10 + 1].toInt())
    }

    @Test
    fun `neighbouring zones tile the grid without sharing a cell`() {
        val left = MotionZoneMask.cellsInside(zoneOf("A", w = 0.5f), 10, 10)
        val right = MotionZoneMask.cellsInside(zoneOf("B", x = 0.5f, w = 0.5f), 10, 10)
        assertEquals(50, left.sum())
        assertEquals(50, right.sum())
        assertTrue((0 until 100).none { left[it].toInt() == 1 && right[it].toInt() == 1 })
    }
}
