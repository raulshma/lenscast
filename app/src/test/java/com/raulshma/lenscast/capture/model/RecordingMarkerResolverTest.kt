package com.raulshma.lenscast.capture.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the pure marker resolver (issue #50), starting from the
 * research probe's reproduction table: two 5-minute continuous segments
 * filmed back to back (A 00:00:00–00:05:00, B 00:05:01–00:10:01) whose
 * save-finish stamps used to shift every bar by a full segment. Solved by
 * playback origins, an event at 00:02:00 must land in A at +120 s and an
 * event at 00:07:01 in B at +120 s — never in the neighbouring file.
 */
class RecordingMarkerResolverTest {

    private fun segment(
        id: String,
        playbackStartMs: Long,
        durationMs: Long = 300_000L,
        quality: String? = RecordingPlaybackTiming.VERIFIED,
        trigger: String? = RecordingTrigger.CONTINUOUS_LOOP.wireName,
        timestampMs: Long = playbackStartMs + durationMs,
    ) = CaptureHistory(
        id = id,
        type = CaptureType.VIDEO,
        fileName = "VID_$id.mp4",
        filePath = "/Movies/VID_$id.mp4",
        timestamp = timestampMs,
        durationMs = durationMs,
        trigger = trigger,
        playbackStartMs = playbackStartMs,
        timingQuality = quality,
    )

    private fun marker(id: String, atMs: Long, type: String = "motion") =
        RecordingMarkerResolver.MarkerSource(
            id = id,
            type = type,
            timestampMs = atMs,
            labels = listOf("person"),
            durationMs = 45_000L,
        )

    // The reproduction: A filmed [0, 300_000), B filmed [301_000, 601_000).
    private val segA = segment("a", playbackStartMs = 0L)
    private val segB = segment("b", playbackStartMs = 301_000L)
    private val captures = listOf(segA, segB)

    @Test
    fun `an event in the first segment resolves into it at the filming offset`() {
        val resolved = RecordingMarkerResolver.resolve(listOf(marker("e1", 120_000L)), captures)
        val result = resolved.single()
        assertEquals(RecordingMarkerResolver.STATUS_READY, result.status)
        assertEquals("a", result.mediaId)
        assertEquals(120_000L, result.offsetMs)
    }

    @Test
    fun `an event in the second segment resolves into the second file, not the first`() {
        val resolved = RecordingMarkerResolver.resolve(listOf(marker("e2", 421_000L)), captures)
        val result = resolved.single()
        assertEquals(RecordingMarkerResolver.STATUS_READY, result.status)
        assertEquals("b", result.mediaId)
        assertEquals(120_000L, result.offsetMs)
    }

    @Test
    fun `labels and duration ride through untouched`() {
        val result = RecordingMarkerResolver.resolve(listOf(marker("e1", 120_000L)), captures).single()
        assertEquals(listOf("person"), result.labels)
        assertEquals(45_000L, result.durationMs)
        assertEquals("motion", result.type)
    }

    @Test
    fun `an event in the one-second gap between segments stays visible, unresolved`() {
        val result = RecordingMarkerResolver.resolve(listOf(marker("gap", 300_500L)), captures).single()
        assertEquals(RecordingMarkerResolver.STATUS_UNRESOLVED, result.status)
        assertNull(result.mediaId)
        assertNull(result.offsetMs)
    }

    @Test
    fun `the exact end of a segment belongs to the next segment, never the ending one`() {
        // Chained segments share the boundary instant: A [0, 300_000),
        // B [300_000, 600_000). 300_000 is B's first frame, offset 0.
        val chained = listOf(segment("a", 0L), segment("b", 300_000L))
        val result = RecordingMarkerResolver.resolve(listOf(marker("edge", 300_000L)), chained).single()
        assertEquals(RecordingMarkerResolver.STATUS_READY, result.status)
        assertEquals("b", result.mediaId)
        assertEquals(0L, result.offsetMs)
    }

    @Test
    fun `the exact end of the last segment resolves nowhere`() {
        val result = RecordingMarkerResolver.resolve(listOf(marker("tail", 601_000L)), captures).single()
        assertEquals(RecordingMarkerResolver.STATUS_UNRESOLVED, result.status)
    }

    @Test
    fun `an event before the first segment and after the last stays unresolved`() {
        val results = RecordingMarkerResolver.resolve(
            listOf(marker("early", -1L), marker("late", 700_000L)),
            captures,
        )
        assertTrue(results.all { it.status == RecordingMarkerResolver.STATUS_UNRESOLVED })
        assertTrue(results.all { it.mediaId == null && it.offsetMs == null })
    }

    @Test
    fun `an approximate span never answers a jump, however well it contains the event`() {
        val approx = segment("approx", playbackStartMs = 0L, quality = RecordingPlaybackTiming.APPROX)
        val result = RecordingMarkerResolver.resolve(listOf(marker("e1", 120_000L)), listOf(approx)).single()
        assertEquals(RecordingMarkerResolver.STATUS_UNRESOLVED, result.status)
        assertNull(result.offsetMs)
    }

    @Test
    fun `a legacy row with no playback origin never answers, even with a duration`() {
        val legacy = CaptureHistory(
            id = "legacy",
            type = CaptureType.VIDEO,
            fileName = "VID_legacy.mp4",
            filePath = "/Movies/VID_legacy.mp4",
            timestamp = 300_000L,
            durationMs = 300_000L,
            trigger = "continuous",
        )
        val result = RecordingMarkerResolver.resolve(listOf(marker("e1", 120_000L)), listOf(legacy)).single()
        assertEquals(RecordingMarkerResolver.STATUS_UNRESOLVED, result.status)
    }

    @Test
    fun `overlapping verified spans read ambiguous with no guessed target`() {
        val overlap = segment("overlap", playbackStartMs = 100_000L)
        val result = RecordingMarkerResolver.resolve(
            listOf(marker("e1", 150_000L)),
            listOf(segA, overlap),
        ).single()
        assertEquals(RecordingMarkerResolver.STATUS_AMBIGUOUS, result.status)
        assertNull(result.mediaId)
        assertNull(result.offsetMs)
    }

    @Test
    fun `time-lapse captures are excluded from real-time matching`() {
        val timelapse = segment(
            "tl",
            playbackStartMs = 0L,
            trigger = RecordingTrigger.INTERVAL.wireName,
        )
        val result = RecordingMarkerResolver.resolve(listOf(marker("e1", 120_000L)), listOf(timelapse)).single()
        assertEquals(RecordingMarkerResolver.STATUS_UNRESOLVED, result.status)
    }

    @Test
    fun `photos never answer, and input order is preserved`() {
        val photo = CaptureHistory(
            id = "photo",
            type = CaptureType.PHOTO,
            fileName = "IMG.jpg",
            filePath = "/Pictures/IMG.jpg",
            timestamp = 120_000L,
            playbackStartMs = 0L,
            durationMs = 300_000L,
            timingQuality = RecordingPlaybackTiming.VERIFIED,
        )
        val results = RecordingMarkerResolver.resolve(
            listOf(marker("second", 421_000L), marker("first", 120_000L)),
            listOf(photo, segA, segB),
        )
        assertEquals(listOf("second", "first"), results.map { it.id })
        assertEquals("b", results[0].mediaId)
        assertEquals("a", results[1].mediaId)
    }

    @Test
    fun `no tolerance is borrowed from trigger attribution`() {
        // 5 s before A's origin: trigger attribution would still name this
        // segment's trigger; a jump must not be invented for it.
        val result = RecordingMarkerResolver.resolve(listOf(marker("lead", -5_000L)), captures).single()
        assertEquals(RecordingMarkerResolver.STATUS_UNRESOLVED, result.status)
    }
}
