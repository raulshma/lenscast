package com.raulshma.lenscast.capture.motion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The sensitivity ladder and the grid's shape, the only arithmetic the policy does. */
class MotionDetectorPolicyTest {

    @Test
    fun `the slider's ends and middle need 60, 6 and 2 changed cells`() {
        assertEquals(60, MotionDetectorPolicy.minAreaCells(0f))
        assertEquals(6, MotionDetectorPolicy.minAreaCells(0.5f))
        assertEquals(2, MotionDetectorPolicy.minAreaCells(1f))
    }

    @Test
    fun `a sensitivity outside 0 to 1 clamps to the ends`() {
        assertEquals(60, MotionDetectorPolicy.minAreaCells(-1f))
        assertEquals(2, MotionDetectorPolicy.minAreaCells(2f))
    }

    @Test
    fun `the ladder never needs more cells as the sensitivity rises`() {
        assertEquals(33, MotionDetectorPolicy.minAreaCells(0.25f))
        assertEquals(4, MotionDetectorPolicy.minAreaCells(0.75f))
        var previous = Int.MAX_VALUE
        for (percent in 0..100) {
            val cells = MotionDetectorPolicy.minAreaCells(percent / 100f)
            assertTrue("at $percent percent: $cells cells after $previous", cells <= previous)
            previous = cells
        }
    }

    @Test
    fun `a zone is named from a quarter of the minimum area, never from zero`() {
        assertEquals(15, MotionDetectorPolicy.zoneNamingFloor(60))
        assertEquals(2, MotionDetectorPolicy.zoneNamingFloor(6))
        assertEquals(1, MotionDetectorPolicy.zoneNamingFloor(2))
        assertEquals(1, MotionDetectorPolicy.zoneNamingFloor(1))
    }

    @Test
    fun `the production analysis frames get 8 px cells`() {
        assertEquals(MotionDetectorPolicy.GridDims(160, 90), MotionDetectorPolicy.gridDims(1280, 720))
        assertEquals(MotionDetectorPolicy.GridDims(120, 90), MotionDetectorPolicy.gridDims(960, 720))
        assertEquals(MotionDetectorPolicy.GridDims(160, 90), MotionDetectorPolicy.gridDims(1920, 1080))
    }

    @Test
    fun `a portrait picture swaps the grid's axes`() {
        assertEquals(MotionDetectorPolicy.GridDims(90, 160), MotionDetectorPolicy.gridDims(720, 1280))
        assertEquals(MotionDetectorPolicy.GridDims(90, 120), MotionDetectorPolicy.gridDims(720, 960))
    }

    @Test
    fun `pictures from aspect 1_4 up get the wide grid`() {
        assertEquals(MotionDetectorPolicy.GridDims(150, 90), MotionDetectorPolicy.gridDims(150, 100))
        assertEquals(MotionDetectorPolicy.GridDims(120, 90), MotionDetectorPolicy.gridDims(130, 100))
    }

    @Test
    fun `a tiny picture keeps one cell per pixel`() {
        assertEquals(MotionDetectorPolicy.GridDims(16, 12), MotionDetectorPolicy.gridDims(16, 12))
        assertEquals(MotionDetectorPolicy.GridDims(12, 16), MotionDetectorPolicy.gridDims(12, 16))
        assertEquals(MotionDetectorPolicy.GridDims(64, 32), MotionDetectorPolicy.gridDims(64, 32))
        assertEquals(MotionDetectorPolicy.GridDims(1, 1), MotionDetectorPolicy.gridDims(1, 1))
    }
}
