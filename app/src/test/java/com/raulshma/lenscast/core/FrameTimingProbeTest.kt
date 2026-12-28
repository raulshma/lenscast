package com.raulshma.lenscast.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FrameTimingProbeTest {
    @Test
    fun reportsCompletedSamplesAndStartsANewWindow() {
        val window = TimingWindow()
        assertNull(window.record(0, 1_000_000))
        assertEquals("n=2 spanMs=2000 meanUs=2000 maxUs=3000", window.record(1_997_000_000, 2_000_000_000))
        assertNull(window.record(2_100_000_000, 2_101_000_000))
    }

    @Test
    fun idleGapDiscardsPartialWindow() {
        val window = TimingWindow()
        assertNull(window.record(0, 50_000_000))
        assertNull(window.record(4_000_000_000, 4_001_000_000))
        assertEquals("n=2 spanMs=2000 meanUs=1000 maxUs=1000", window.record(5_999_000_000, 6_000_000_000))
    }
}
