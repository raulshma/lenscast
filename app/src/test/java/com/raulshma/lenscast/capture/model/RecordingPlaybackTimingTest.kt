package com.raulshma.lenscast.capture.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the pure playback-origin estimate (issue #50): the
 * Start/Finalize clock pairs and the recorder's measured duration folded
 * into an origin, a duration, and a timing verdict. The headline cases are
 * the downgrades — a wall-clock step mid-take, a recorder/clock duration
 * disagreement, a missing Start sample — each of which must read `approx`
 * (or carry no origin) rather than lending the timeline a false precision.
 */
class RecordingPlaybackTimingTest {

    // A stable 5-minute take: Start at wall 1_000_000 / elapsed 500_000,
    // Finalize 300_000 ms later on both clocks, recorder agrees exactly.
    private fun estimate(
        startWall: Long? = 1_000_000L,
        startElapsed: Long? = 500_000L,
        finalizeWall: Long = 1_300_000L,
        finalizeElapsed: Long = 800_000L,
        recordedMs: Long? = 300_000L,
        audio: Boolean? = true,
    ) = RecordingPlaybackTiming.estimate(
        startEventWallMs = startWall,
        startEventElapsedMs = startElapsed,
        finalizeWallMs = finalizeWall,
        finalizeElapsedMs = finalizeElapsed,
        recordedDurationMs = recordedMs,
        audioTrackEnabled = audio,
    )

    @Test
    fun `a stable take verifies with the Start-event origin and the recorder duration`() {
        val estimate = estimate()
        assertEquals(1_000_000L, estimate.playbackStartMs)
        assertEquals(300_000L, estimate.durationMs)
        assertEquals(RecordingPlaybackTiming.VERIFIED, estimate.timingQuality)
        assertEquals(true, estimate.hasAudio)
    }

    @Test
    fun `a wall-clock step forward mid-take downgrades to approx`() {
        // Wall jumped +60 s during the take; elapsed did not move.
        val estimate = estimate(finalizeWall = 1_360_000L)
        assertEquals(RecordingPlaybackTiming.APPROX, estimate.timingQuality)
        // The origin is still the Start stamp — only the trust changed.
        assertEquals(1_000_000L, estimate.playbackStartMs)
    }

    @Test
    fun `a wall-clock step backward mid-take downgrades to approx`() {
        val estimate = estimate(finalizeWall = 1_240_000L)
        assertEquals(RecordingPlaybackTiming.APPROX, estimate.timingQuality)
    }

    @Test
    fun `wall jitter inside the tolerance still verifies`() {
        val estimate = estimate(finalizeWall = 1_300_000L + RecordingPlaybackTiming.CLOCK_TOLERANCE_MS)
        assertEquals(RecordingPlaybackTiming.VERIFIED, estimate.timingQuality)
    }

    @Test
    fun `a recorder duration far from the elapsed span downgrades to approx`() {
        // Elapsed span is 300 s; the recorder claims 240 s — the clocks and
        // the recorder disagree about the same take.
        val estimate = estimate(recordedMs = 240_000L)
        assertEquals(RecordingPlaybackTiming.APPROX, estimate.timingQuality)
        // The recorder's measurement still wins the duration stamp.
        assertEquals(240_000L, estimate.durationMs)
    }

    @Test
    fun `finalize lag inside the duration tolerance still verifies`() {
        // Elapsed span runs 4 s past the recorder's duration (callback lag
        // after the last frame) — inside DURATION_TOLERANCE_MS.
        val estimate = estimate(finalizeElapsed = 804_000L, finalizeWall = 1_304_000L)
        assertEquals(RecordingPlaybackTiming.VERIFIED, estimate.timingQuality)
    }

    @Test
    fun `no recorder stats falls back to the elapsed span and can still verify`() {
        val estimate = estimate(recordedMs = null)
        assertEquals(300_000L, estimate.durationMs)
        assertEquals(RecordingPlaybackTiming.VERIFIED, estimate.timingQuality)
    }

    @Test
    fun `a missing Start sample derives the origin from finalize minus duration, as approx`() {
        val estimate = estimate(startWall = null, startElapsed = null)
        assertEquals(1_000_000L, estimate.playbackStartMs)
        assertEquals(300_000L, estimate.durationMs)
        assertEquals(RecordingPlaybackTiming.APPROX, estimate.timingQuality)
    }

    @Test
    fun `a missing Start sample with no recorder stats has no origin at all`() {
        val estimate = estimate(startWall = null, startElapsed = null, recordedMs = null)
        assertNull(estimate.playbackStartMs)
        assertNull(estimate.timingQuality)
        assertEquals(0L, estimate.durationMs)
    }

    @Test
    fun `a zero-length take never verifies`() {
        val estimate = estimate(finalizeWall = 1_000_000L, finalizeElapsed = 500_000L, recordedMs = 0L)
        assertTrue(estimate.timingQuality != RecordingPlaybackTiming.VERIFIED)
    }

    @Test
    fun `the audio verdict passes through untouched, including unknown`() {
        assertEquals(false, estimate(audio = false).hasAudio)
        assertNull(estimate(audio = null).hasAudio)
    }
}
