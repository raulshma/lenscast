package com.raulshma.lenscast.capture.motion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The per-sample verdict: a cell is changed when it stands at least the
 * threshold away from both backgrounds, after the frame-wide shift is
 * removed. Unless a test says otherwise, the detector is seeded on a flat
 * 10×10 grid (100 cells) at t = 0 and measures one sample 100 ms later, so
 * the backgrounds have barely moved since the seed.
 */
class MotionChangeDetectorTest {

    private val detector = MotionChangeDetector()

    private fun seeded(luma: Float = 50f) {
        detector.process(scene(luma), null, 0L)
    }

    /** The grid a measuring sample sees: [luma] everywhere, with [paint] drawing on it. */
    private fun scene(luma: Float, paint: LumaGrid.() -> Unit = {}): LumaGrid = gridOf(10, 10, luma, paint)

    @Test
    fun `the first sample seeds both backgrounds and reports nothing`() {
        val sample = detector.process(scene(50f), null, 0L)
        assertTrue(sample.rebaselined)
        assertEquals(0, sample.changedCells)
        assertEquals(0, sample.totalChangedCells)
        assertEquals(0f, sample.peakDelta, 0f)
    }

    @Test
    fun `a cell 12 luma from the scene is changed`() {
        seeded()
        val sample = detector.process(scene(50f) { cells[0] = 62f }, null, 100L)
        assertFalse(sample.rebaselined)
        assertEquals(1, sample.changedCells)
        assertEquals(1, sample.totalChangedCells)
        assertEquals(12f, sample.peakDelta, 0f)
        assertEquals(1, sample.changed[0].toInt())
        assertEquals(0, sample.changed[1].toInt())
    }

    @Test
    fun `a cell 11 luma away is not`() {
        seeded()
        val sample = detector.process(scene(50f) { cells[0] = 61f }, null, 100L)
        assertEquals(0, sample.changedCells)
        assertEquals(0f, sample.peakDelta, 0f)
    }

    @Test
    fun `a frame-wide shift is not motion`() {
        seeded(50f)
        val sample = detector.process(scene(80f), null, 100L)
        assertFalse(sample.rebaselined)
        assertEquals(0, sample.totalChangedCells)
    }

    @Test
    fun `a real change rides on a frame-wide shift`() {
        seeded(50f)
        // The whole frame brightened by 30; four cells stand 50 beyond that.
        val sample = detector.process(scene(80f) { paint(0, 0, 2, 2, 130f) }, null, 100L)
        assertEquals(4, sample.changedCells)
        assertEquals(50f, sample.peakDelta, 0f)
    }

    @Test
    fun `the threshold is four robust standard deviations of the frame, floored at 12 and capped at 40`() {
        // Measures a frame whose cells move in bands of (cell count, luma), 100 ms after a seed at 50.
        fun threshold(vararg bands: Pair<Int, Float>): Float {
            val fresh = MotionChangeDetector()
            fresh.process(scene(50f), null, 0L)
            return fresh.process(
                scene(50f) {
                    var i = 0
                    for ((count, luma) in bands) {
                        for (k in 0 until count) cells[i++] = luma
                    }
                },
                null,
                100L,
            ).threshold
        }
        // A quiet frame: the median cell did not move, so the floor holds.
        assertEquals(12f, threshold(40 to 54f), 0f)
        // A frame whose typical cell sits 4 luma from the median shift: the noise term takes over (23.7216).
        assertEquals(
            MotionDetectorPolicy.NOISE_MULTIPLIER * MotionDetectorPolicy.MAD_TO_SIGMA * 4f,
            threshold(30 to 50f, 40 to 54f, 30 to 58f),
            0.001f,
        )
        // Heavy noise saturates at the cap.
        assertEquals(MotionDetectorPolicy.THRESHOLD_CAP, threshold(30 to 50f, 40 to 110f, 30 to 170f), 0f)
    }

    @Test
    fun `a cell that holds still is forgotten by the fast background`() {
        seeded()
        val held = scene(50f) { cells[0] = 110f }
        assertEquals(1, detector.process(held, null, 100L).changedCells)
        var now = 100L
        lateinit var last: MotionChangeDetector.Sample
        repeat(100) {
            now += 100L
            last = detector.process(held, null, now)
        }
        // Ten seconds on, the fast background has learned the cell while the slow one still remembers the scene.
        assertEquals(0, last.changedCells)
    }

    @Test
    fun `a cell back where the scene left it is not motion`() {
        seeded()
        detector.process(scene(50f) { cells[0] = 110f }, null, 100L)
        assertEquals(0, detector.process(scene(50f), null, 200L).changedCells)
    }

    @Test
    fun `more than 60 percent of the grid changing at once is a scene change`() {
        seeded(100f)
        // 30 cells up and 31 down keeps the frame-wide shift at zero.
        val bump = scene(100f) {
            for (i in 0 until 30) cells[i] = 160f
            for (i in 30 until 61) cells[i] = 40f
        }
        val sample = detector.process(bump, null, 100L)
        assertTrue(sample.rebaselined)
        assertEquals(0, sample.changedCells)
        assertEquals(61, sample.totalChangedCells)

        // The detector carries on from the new scene.
        assertEquals(0, detector.process(bump, null, 200L).totalChangedCells)
        val hand = scene(100f) {
            for (i in 0 until 30) cells[i] = 160f
            for (i in 30 until 61) cells[i] = 40f
            cells[99] = 160f
        }
        assertEquals(1, detector.process(hand, null, 300L).changedCells)
    }

    @Test
    fun `60 percent of the grid is still reported as change`() {
        seeded(100f)
        val many = scene(100f) {
            for (i in 0 until 30) cells[i] = 160f
            for (i in 30 until 60) cells[i] = 40f
        }
        val sample = detector.process(many, null, 100L)
        assertFalse(sample.rebaselined)
        assertEquals(60, sample.changedCells)
    }

    @Test
    fun `a sample gap up to 2 s still compares against the old scene`() {
        seeded()
        val hand = scene(50f) { cells[0] = 110f }
        assertEquals(1, detector.process(hand, null, 2_000L).changedCells)
    }

    @Test
    fun `a longer gap re-seeds`() {
        seeded()
        val sample = detector.process(scene(50f) { cells[0] = 110f }, null, 2_001L)
        assertTrue(sample.rebaselined)
        assertEquals(0, sample.changedCells)
    }

    @Test
    fun `a clock that runs backwards re-seeds`() {
        detector.process(scene(50f), null, 1_000L)
        val sample = detector.process(scene(50f) { cells[0] = 110f }, null, 500L)
        assertTrue(sample.rebaselined)
        assertEquals(0, sample.changedCells)
    }

    @Test
    fun `a grid of another shape re-seeds`() {
        seeded()
        assertFalse(detector.process(scene(50f), null, 100L).rebaselined)
        assertTrue(detector.process(gridOf(4, 4, 50f), null, 200L).rebaselined)
    }

    @Test
    fun `the zone mask narrows the count and the peak, not the total`() {
        seeded()
        val hand = scene(50f) {
            cells[0] = 110f
            cells[1] = 70f
        }
        val inZone = ByteArray(100).also { it[1] = 1 }
        val sample = detector.process(hand, inZone, 100L)
        assertEquals(1, sample.changedCells)
        assertEquals(2, sample.totalChangedCells)
        assertEquals(20f, sample.peakDelta, 0f)
        assertEquals(1, sample.changed[0].toInt())
    }
}
