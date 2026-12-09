package com.raulshma.lenscast.capture.motion

import com.raulshma.lenscast.camera.model.MotionZone
import com.raulshma.lenscast.camera.model.ZonePolygon
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The whole per-sample decision over 20×10 grids (200 cells): change
 * detection, zone narrowing, the sensitivity's minimum area and episode
 * tracking. Scenes sit on a 100-luma background; a changed cell is at 160.
 * The default sensitivity needs 6 changed cells and names a zone from 2.
 */
class MotionGridPipelineTest {

    private val pipeline = MotionGridPipeline()

    /** Seeds the backgrounds on the still scene at t = 0. */
    private fun seed() {
        pipeline.process(still(), 0L)
    }

    private var now = 0L

    /** Runs one sample 100 ms after the last. */
    private fun tick(grid: LumaGrid): MotionGridPipeline.Sample {
        now += 100L
        return pipeline.process(grid, now)
    }

    /** Six changed cells, the default minimum area, in a 3×2 block at the grid's top-left. */
    private fun hand() = gridOf(20, 10, 100f) { paint(0, 0, 3, 2, 160f) }

    private fun still() = gridOf(20, 10, 100f)

    @Test
    fun `without zones the whole grid counts and two hits open an episode`() {
        seed()
        val first = tick(hand())
        assertEquals(6, first.changedCells)
        assertTrue(first.hit)
        assertFalse(first.started)
        assertFalse(first.active)
        assertEquals(60f, first.peakDelta, 0f)

        val second = tick(hand())
        assertTrue(second.started)
        assertTrue(second.active)
        assertTrue(pipeline.active)
        assertEquals(6, second.changedCells)
        assertEquals(emptyList<String>(), second.zones)
    }

    @Test
    fun `below the minimum area nothing ever opens`() {
        seed()
        val five = gridOf(20, 10, 100f) { paint(0, 0, 5, 1, 160f) }
        repeat(10) {
            val sample = tick(five)
            assertEquals(5, sample.changedCells)
            assertFalse(sample.hit)
            assertFalse(sample.started)
            assertFalse(sample.active)
        }
    }

    @Test
    fun `a scene change re-baselines and is never a hit`() {
        seed()
        // 150 of 200 cells, 80 up and 70 down so the frame-wide shift stays at zero.
        val bump = gridOf(20, 10, 100f) {
            for (i in 0 until 80) cells[i] = 160f
            for (i in 80 until 150) cells[i] = 40f
        }
        var rebaselined = false
        var started = false
        repeat(5) {
            val sample = tick(bump)
            rebaselined = rebaselined || sample.rebaselined
            started = started || sample.started
            assertFalse(sample.hit)
        }
        assertTrue(rebaselined)
        assertFalse(started)
    }

    @Test
    fun `an episode survives a miss and closes after three quiet samples in a row`() {
        seed()
        tick(hand())
        assertTrue(tick(hand()).started)
        tick(still())
        tick(hand())
        assertTrue(pipeline.active)
        assertFalse(tick(still()).ended)
        assertFalse(tick(still()).ended)
        val end = tick(still())
        assertTrue(end.ended)
        assertFalse(end.active)
        assertFalse(pipeline.active)
        assertEquals(emptyList<String>(), end.zones)
    }

    @Test
    fun `with zones drawn only cells inside them count`() {
        seed()
        pipeline.setZones(listOf(zoneOf("Doorway", w = 0.5f)))
        val outside = gridOf(20, 10, 100f) { paint(10, 0, 6, 1, 160f) }
        repeat(4) {
            val sample = tick(outside)
            assertEquals(6, sample.totalChangedCells)
            assertEquals(0, sample.changedCells)
            assertFalse(sample.hit)
        }

        // The same six cells, four columns to the left, are inside.
        val inside = gridOf(20, 10, 100f) { paint(4, 0, 6, 1, 160f) }
        tick(inside)
        val start = tick(inside)
        assertTrue(start.started)
        assertEquals(listOf("Doorway"), start.zones)
    }

    @Test
    fun `an episode names every zone holding a quarter of the minimum area, in the operator's order`() {
        seed()
        pipeline.setZones(listOf(zoneOf("Doorway", w = 0.5f), zoneOf("Window", x = 0.5f, w = 0.5f)))
        // Two cells in Doorway, six in Window: Window alone reaches the
        // minimum of six (the hit is judged per main zone since #36), and
        // both zones reach the naming floor of two.
        val spread = gridOf(20, 10, 100f) {
            paint(0, 0, 2, 1, 160f)
            paint(14, 0, 6, 1, 160f)
        }
        tick(spread)
        val start = tick(spread)
        assertTrue(start.started)
        assertEquals(6, start.changedCells)
        assertEquals(listOf("Doorway", "Window"), start.zones)
    }

    @Test
    fun `a zone under the naming floor is left out`() {
        seed()
        pipeline.setZones(listOf(zoneOf("Doorway", w = 0.5f), zoneOf("Window", x = 0.5f, w = 0.5f)))
        // One cell in Doorway, six in Window: Window hits on its own, and
        // only Window has the naming floor of two.
        val spread = gridOf(20, 10, 100f) {
            paint(0, 0, 1, 1, 160f)
            paint(14, 0, 6, 1, 160f)
        }
        tick(spread)
        assertEquals(listOf("Window"), tick(spread).zones)
    }

    @Test
    fun `motion spread thin across main zones sums to no hit`() {
        // Five zones of four columns each. Sensitivity 0 needs 60 cells in
        // ONE main zone; 12 / 12 / 62 / 12 / 12 hits through C alone, while
        // the same total spread without a zone reaching 60 never opens
        // (issue #36: main zones are judged independently).
        seed()
        pipeline.setSensitivity(0f)
        assertEquals(60, pipeline.minAreaCells())
        pipeline.setZones(
            listOf("A", "B", "C", "D", "E").mapIndexed { i, label -> zoneOf(label, x = i * 0.2f, w = 0.2f) },
        )
        val spread = gridOf(20, 10, 100f) {
            paint(0, 0, 4, 3, 160f)
            paint(4, 0, 4, 3, 160f)
            paint(8, 0, 4, 3, 160f)
            paint(8, 3, 2, 1, 160f)
            paint(12, 0, 4, 3, 160f)
            paint(16, 0, 4, 2, 160f)
            paint(18, 2, 2, 1, 160f)
        }
        tick(spread)
        val thin = tick(spread)
        assertFalse(thin.hit)
        assertFalse(thin.started)
        assertEquals(14, thin.changedCells)
    }

    @Test
    fun `a main zone's disconnected sub-regions sum as one unit`() {
        // "Yard" watches two patches (left quarter and right quarter) as
        // ONE zone: three changed cells in each reach the minimum of six
        // together, though neither patch alone would.
        seed()
        pipeline.setZones(
            listOf(
                MotionZone(
                    label = "Yard",
                    polygons = listOf(
                        ZonePolygon.rect(x = 0f, y = 0f, width = 0.25f, height = 1f),
                        ZonePolygon.rect(x = 0.75f, y = 0f, width = 0.25f, height = 1f),
                    ),
                ),
            ),
        )
        val spread = gridOf(20, 10, 100f) {
            paint(0, 0, 3, 1, 160f)
            paint(17, 0, 3, 1, 160f)
        }
        tick(spread)
        val start = tick(spread)
        assertTrue(start.started)
        assertEquals(6, start.changedCells)
        assertEquals(listOf("Yard"), start.zones)
    }

    @Test
    fun `zones are named only when the episode opens`() {
        seed()
        pipeline.setZones(listOf(zoneOf("Doorway", w = 0.5f)))
        tick(hand())
        assertEquals(listOf("Doorway"), tick(hand()).zones)
        assertEquals(emptyList<String>(), tick(hand()).zones)
    }

    @Test
    fun `a new zones list takes effect on the next sample`() {
        seed()
        val right = gridOf(20, 10, 100f) { paint(10, 0, 6, 1, 160f) }
        assertTrue(tick(right).hit)
        pipeline.setZones(listOf(zoneOf("Doorway", w = 0.5f)))
        val after = tick(right)
        assertEquals(6, after.totalChangedCells)
        assertEquals(0, after.changedCells)
        assertFalse(after.hit)
        assertFalse(after.started)
    }

    @Test
    fun `a new sensitivity takes effect on the next sample`() {
        seed()
        val three = gridOf(20, 10, 100f) { paint(0, 0, 3, 1, 160f) }
        assertFalse(tick(three).hit)
        pipeline.setSensitivity(1f)
        assertTrue(tick(three).hit)
    }

    @Test
    fun `the same zones follow the grid when its shape changes`() {
        seed()
        pipeline.setZones(listOf(zoneOf("Doorway", w = 0.5f)))
        // A 10×10 grid: the zone's half is now five columns wide.
        assertTrue(pipeline.process(gridOf(10, 10, 100f), 1_000L).rebaselined)
        val outside = gridOf(10, 10, 100f) { paint(6, 0, 3, 2, 160f) }
        assertEquals(0, tick(outside).changedCells)
        val inside = gridOf(10, 10, 100f) { paint(0, 0, 3, 2, 160f) }
        tick(inside)
        assertEquals(listOf("Doorway"), tick(inside).zones)
    }

    @Test
    fun `reset forgets the scene and any open episode`() {
        seed()
        tick(hand())
        assertTrue(tick(hand()).started)
        pipeline.reset()
        assertFalse(pipeline.active)
        val after = tick(hand())
        assertTrue(after.rebaselined)
        assertFalse(after.hit)
        assertFalse(after.started)
    }
}
