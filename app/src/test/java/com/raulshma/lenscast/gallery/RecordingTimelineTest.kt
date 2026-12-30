package com.raulshma.lenscast.gallery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The native timeline review's pure core (issue #50): marker filtering,
 * the ready-only seek verdict, the synchronized playback clock, and the
 * tolerant wire parser (new camera fields present, old camera fields
 * absent, malformed body).
 */
class RecordingTimelineTest {

    private fun marker(
        id: String = "e-1",
        type: String = "motion",
        labels: List<String> = listOf("person"),
        status: String = "ready",
        mediaId: String? = "seg-a",
        offsetMs: Long? = 120_000L,
    ) = TimelineMarker(
        id = id,
        type = type,
        timestampMs = 1_700_000_120_000L,
        labels = labels,
        durationMs = 5_000L,
        status = status,
        mediaId = mediaId,
        offsetMs = offsetMs,
    )

    private fun session(
        playbackStartMs: Long? = 1_700_000_000_000L,
        timingQuality: String? = "verified",
        hasAudio: Boolean? = true,
    ) = TimelineSession(
        id = "seg-a",
        startMs = 1_700_000_010_000L,
        endMs = 1_700_000_310_000L,
        trigger = "continuous",
        mediaId = "seg-a",
        playbackStartMs = playbackStartMs,
        hasAudio = hasAudio,
        timingQuality = timingQuality,
    )

    // ── seek verdict ──

    @Test
    fun `a ready marker with media and offset seeks to the exact offset`() {
        assertEquals(
            TimelineSeekTarget(mediaId = "seg-a", offsetMs = 120_000L),
            RecordingTimelinePolicy.seekTarget(marker()),
        )
    }

    @Test
    fun `no non-ready marker ever seeks`() {
        for (status in listOf("unresolved", "ambiguous", "gap", "pending", "missing", "unavailable", "")) {
            assertNull(status, RecordingTimelinePolicy.seekTarget(marker(status = status)))
        }
    }

    @Test
    fun `a ready marker without media, offset, or with a negative offset does not seek`() {
        assertNull(RecordingTimelinePolicy.seekTarget(marker(mediaId = null)))
        assertNull(RecordingTimelinePolicy.seekTarget(marker(mediaId = " ")))
        assertNull(RecordingTimelinePolicy.seekTarget(marker(offsetMs = null)))
        assertNull(RecordingTimelinePolicy.seekTarget(marker(offsetMs = -1L)))
    }

    @Test
    fun `an offset of zero is a valid seek to the top`() {
        assertEquals(
            TimelineSeekTarget(mediaId = "seg-a", offsetMs = 0L),
            RecordingTimelinePolicy.seekTarget(marker(offsetMs = 0L)),
        )
    }

    // ── playback clock ──

    @Test
    fun `the clock anchors on the measured playback origin`() {
        val session = session()
        assertEquals(
            1_700_000_000_000L + 120_000L,
            RecordingTimelinePolicy.playbackClockMs(session, 120_000L),
        )
        // The marker's own timestamp sits at the same instant the clock
        // shows at its offset: origin + offset == event time.
        val ready = marker()
        assertEquals(
            ready.timestampMs,
            RecordingTimelinePolicy.playbackClockMs(session, ready.offsetMs!!),
        )
    }

    @Test
    fun `the clock falls back to the session start without a measured origin`() {
        val session = session(playbackStartMs = null, timingQuality = null)
        assertEquals(session.startMs + 60_000L, RecordingTimelinePolicy.playbackClockMs(session, 60_000L))
        assertEquals(session.startMs + 60_000L, RecordingTimelinePolicy.playbackClockMs(session, 60_000L))
    }

    @Test
    fun `a negative player position never rewinds the clock`() {
        val session = session()
        assertEquals(session.originMs, RecordingTimelinePolicy.playbackClockMs(session, -5_000L))
    }

    @Test
    fun `verified needs both a measured origin and the verified verdict`() {
        assertTrue(RecordingTimelinePolicy.isVerified(session()))
        assertTrue(RecordingTimelinePolicy.isVerified(session(timingQuality = "VERIFIED")))
        assertFalse(RecordingTimelinePolicy.isVerified(session(timingQuality = "approximate")))
        assertFalse(RecordingTimelinePolicy.isVerified(session(timingQuality = null)))
        assertFalse(
            RecordingTimelinePolicy.isVerified(session(playbackStartMs = null, timingQuality = "verified")),
        )
    }

    @Test
    fun `the marker's session resolves by media id`() {
        val sessions = listOf(session(), session().copy(id = "seg-b", mediaId = "seg-b"))
        assertEquals("seg-a", RecordingTimelinePolicy.sessionForMarker(marker(), sessions)?.id)
        assertNull(RecordingTimelinePolicy.sessionForMarker(marker(mediaId = "gone"), sessions))
        assertNull(RecordingTimelinePolicy.sessionForMarker(marker(mediaId = null), sessions))
    }

    // ── filtering ──

    @Test
    fun `empty selections keep every marker`() {
        val markers = listOf(marker(id = "a"), marker(id = "b", type = "sound"))
        assertEquals(markers, RecordingTimelinePolicy.filterMarkers(markers, emptySet(), emptySet()))
    }

    @Test
    fun `kind and label filters both gate, coverage statuses included`() {
        val markers = listOf(
            marker(id = "person-motion"),
            marker(id = "car-motion", labels = listOf("car")),
            marker(id = "sound-event", type = "sound", labels = listOf("person")),
            marker(id = "gap-person", status = "gap", mediaId = null, offsetMs = null),
        )
        val filtered = RecordingTimelinePolicy.filterMarkers(
            markers,
            selectedKinds = setOf("motion"),
            selectedLabels = setOf("person"),
        )
        // The gap marker carries the person label: filtering keeps it
        // visible (unseekable) rather than hiding coverage entirely.
        assertEquals(listOf("person-motion", "gap-person"), filtered.map { it.id })
    }

    @Test
    fun `available kinds and labels derive from the day's markers`() {
        val markers = listOf(
            marker(id = "a", labels = listOf("person", "dog")),
            marker(id = "b", type = "sound", labels = listOf("car", "person")),
        )
        assertEquals(listOf("motion", "sound"), RecordingTimelinePolicy.availableKinds(markers))
        assertEquals(listOf("car", "dog", "person"), RecordingTimelinePolicy.availableLabels(markers))
    }

    // ── parser ──

    @Test
    fun `the full new-camera answer parses with coverage fields`() {
        val json = """
            {
              "dayStartMs": 1699920000000,
              "dayEndMs": 1700006400000,
              "zoneId": "Europe/Berlin",
              "sessions": [{
                "id": "seg-a", "startMs": 1700000010000, "endMs": 1700000310000,
                "trigger": "continuous", "mediaId": "seg-a",
                "playbackStartMs": 1700000000000, "hasAudio": true, "timingQuality": "verified"
              }],
              "markersTruncated": true,
              "markers": [{
                "id": "e-1", "type": "motion", "timestampMs": 1700000120000,
                "labels": ["person"], "durationMs": 5000, "status": "ready",
                "mediaId": "seg-a", "offsetMs": 120000
              }, {
                "id": "e-2", "type": "sound", "timestampMs": 1700000200000,
                "labels": [], "status": "gap"
              }]
            }
        """.trimIndent()
        val parsed = RecordingTimelineParser.parse(json)
        assertEquals(1_699_920_000_000L, parsed.dayStartMs)
        assertEquals(1_700_006_400_000L, parsed.dayEndMs)
        assertEquals("Europe/Berlin", parsed.zoneId)
        assertTrue(parsed.markersTruncated)
        val session = parsed.sessions.single()
        assertEquals(1_700_000_000_000L, session.playbackStartMs)
        assertEquals(true, session.hasAudio)
        assertEquals("verified", session.timingQuality)
        assertTrue(RecordingTimelinePolicy.isVerified(session))
        assertEquals(2, parsed.markers.size)
        val ready = parsed.markers[0]
        assertEquals(TimelineSeekTarget("seg-a", 120_000L), RecordingTimelinePolicy.seekTarget(ready))
        assertNull(RecordingTimelinePolicy.seekTarget(parsed.markers[1]))
    }

    @Test
    fun `an old-camera answer without the new fields parses to browse-only`() {
        val json = """
            {"sessions": [{
              "id": "seg-a", "startMs": 1700000010000, "endMs": 1700000310000,
              "trigger": "manual", "mediaId": "seg-a"
            }]}
        """.trimIndent()
        val parsed = RecordingTimelineParser.parse(json)
        assertNull(parsed.dayStartMs)
        assertNull(parsed.dayEndMs)
        assertTrue(parsed.markers.isEmpty())
        val session = parsed.sessions.single()
        assertNull(session.playbackStartMs)
        assertNull(session.hasAudio)
        assertNull(session.timingQuality)
        assertFalse(RecordingTimelinePolicy.isVerified(session))
        // The session start still anchors an approximate clock.
        assertEquals(session.startMs, session.originMs)
    }

    @Test
    fun `a malformed answer parses to the empty timeline`() {
        assertEquals(RecordingTimelineData.EMPTY, RecordingTimelineParser.parse("not json"))
        assertEquals(RecordingTimelineData.EMPTY, RecordingTimelineParser.parse(""))
        assertEquals(RecordingTimelineData.EMPTY, RecordingTimelineParser.parse("{}").let {
            // An empty object is a valid browse-nothing answer, equal by value.
            RecordingTimelineData(
                sessions = it.sessions,
                markers = it.markers,
            )
        })
    }
}
