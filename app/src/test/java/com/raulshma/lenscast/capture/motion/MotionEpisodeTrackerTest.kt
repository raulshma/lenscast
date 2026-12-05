package com.raulshma.lenscast.capture.motion

import com.raulshma.lenscast.capture.motion.MotionEpisodeTracker.Edge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Hits become episodes: 2 of 3 samples open one, 3 quiet samples in a row close it. */
class MotionEpisodeTrackerTest {

    private val tracker = MotionEpisodeTracker()

    private fun feed(vararg hits: Boolean): List<Edge> = hits.map { tracker.onSample(it) }

    @Test
    fun `one hit is not an episode`() {
        assertEquals(listOf(Edge.NONE), feed(true))
        assertFalse(tracker.active)
    }

    @Test
    fun `two hits in a row open an episode on the second`() {
        assertEquals(listOf(Edge.NONE, Edge.STARTED), feed(true, true))
        assertTrue(tracker.active)
    }

    @Test
    fun `a miss between two hits is forgiven`() {
        assertEquals(listOf(Edge.NONE, Edge.NONE, Edge.STARTED), feed(true, false, true))
        assertTrue(tracker.active)
    }

    @Test
    fun `two hits three samples apart are two spikes`() {
        assertEquals(listOf(Edge.NONE, Edge.NONE, Edge.NONE, Edge.NONE), feed(true, false, false, false))
        assertEquals(Edge.NONE, tracker.onSample(true))
        assertEquals(Edge.STARTED, tracker.onSample(true))
    }

    @Test
    fun `an episode survives isolated misses and closes on the third in a row`() {
        feed(true, true)
        assertEquals(listOf(Edge.NONE, Edge.NONE), feed(false, true))
        assertEquals(listOf(Edge.NONE, Edge.NONE), feed(false, false))
        assertTrue(tracker.active)
        assertEquals(Edge.ENDED, tracker.onSample(false))
        assertFalse(tracker.active)
    }

    @Test
    fun `after an episode closes it takes two hits to open the next`() {
        feed(true, true)
        assertEquals(Edge.ENDED, feed(false, false, false).last())
        assertEquals(Edge.NONE, tracker.onSample(true))
        assertEquals(Edge.STARTED, tracker.onSample(true))
    }

    @Test
    fun `reset forgets an open episode`() {
        feed(true, true)
        tracker.reset()
        assertFalse(tracker.active)
        assertEquals(Edge.NONE, tracker.onSample(true))
        assertEquals(Edge.STARTED, tracker.onSample(true))
    }
}
