package com.raulshma.lenscast.streaming.web

import com.raulshma.lenscast.capture.DetectionEvent
import com.raulshma.lenscast.capture.DetectionEventStore
import com.raulshma.lenscast.capture.model.CaptureHistory
import com.raulshma.lenscast.capture.model.CaptureType
import com.raulshma.lenscast.capture.model.RecordingSessionIndex
import com.raulshma.lenscast.core.AppJson
import com.raulshma.lenscast.data.CaptureHistoryStore
import com.raulshma.lenscast.streaming.model.RecordingMarkerDto
import com.raulshma.lenscast.streaming.model.RecordingSessionDto
import com.raulshma.lenscast.streaming.model.RecordingSessionsResponseDto
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.TimeZone

/**
 * The maximal pass-through of [RecordingSessionsWebHandler.sessions]: the
 * handler joins the two stores and serializes [RecordingSessionIndex]'s
 * sessions — every DTO field (id, startMs, endMs, trigger, mediaId) must
 * carry its session value, with start != end on both sessions so a
 * startMs/endMs swap cannot hide. The stores are mocked (the event store's
 * constructor is private and file-backed; the handler only reads
 * `history.value` and `events()`), mirroring `DetectionEventsWebHandlerTest`,
 * and the clock is injected so the requested day is deterministic in any
 * zone: the day key and the day-start probe both go through
 * [RecordingSessionIndex.dayKeyFor] / `dayWindow` in the default zone the
 * handler itself uses.
 *
 * One session carries a persisted trigger stamp (`motion`); the other has
 * no stamp and reconstructs `sound` from an overlapping detection event.
 * Both sessions' mediaId is the capture id: `buildSessions` always sets
 * `mediaId = capture.id`, so a null mediaId is unreachable through this
 * handler — asserting the non-null id on both is what catches a dropped
 * `mediaId` mapping (the DTO default is null). That production invariant
 * (id == mediaId) also means the end-to-end test above cannot catch an
 * id↔mediaId swap in the handler's mapping, so a second test stubs the
 * [RecordingSessionIndex] object (`mockkObject` — the handler consumes it
 * as a singleton, with no constructor seam) to return sessions whose id
 * and mediaId are distinct values, pinning each mapping on its own.
 */
class RecordingSessionsWebHandlerTest {

    private inline fun <reified T> decode(json: String): T =
        AppJson.moshi.adapter(T::class.java).fromJson(json) ?: error("Decoded to null: $json")

    // Local midnight of the probe's day, in the default zone the handler
    // resolves `day` in — capture stamps derive from it, so the requested
    // day window always contains them.
    private val probeMs = 1_788_825_600_000L
    private val dayStartMs = RecordingSessionIndex.dayWindow(
        day = RecordingSessionIndex.dayKeyFor(probeMs),
        nowMs = probeMs,
    ).startMs
    private val day = RecordingSessionIndex.dayKeyFor(dayStartMs)

    private val startA = dayStartMs + 1_111_111L
    private val startB = dayStartMs + 3_722_222L

    private fun video(id: String, timestamp: Long, durationMs: Long, trigger: String?) =
        CaptureHistory(
            id = id,
            type = CaptureType.VIDEO,
            fileName = "VID_$id.mp4",
            filePath = "/Movies/VID_$id.mp4",
            timestamp = timestamp,
            durationMs = durationMs,
            trigger = trigger,
        )

    /** Session A: persisted `motion` stamp, known 42s duration. */
    private val captureA = video("sess-alpha-701", startA, durationMs = 42_000L, trigger = "motion")

    /** Session B: no stamp — the overlapping sound event attributes it. */
    private val captureB = video("sess-beta-702", startB, durationMs = 17_000L, trigger = null)

    private val expectedA = RecordingSessionDto(
        id = "sess-alpha-701",
        startMs = startA,
        endMs = startA + 42_000L,
        trigger = "motion",
        mediaId = "sess-alpha-701",
    )
    private val expectedB = RecordingSessionDto(
        id = "sess-beta-702",
        startMs = startB,
        endMs = startB + 17_000L,
        trigger = "sound",
        mediaId = "sess-beta-702",
    )

    private fun handler(): RecordingSessionsWebHandler {
        val photo = CaptureHistory(
            id = "photo-ignored-703",
            type = CaptureType.PHOTO,
            fileName = "IMG_703.jpg",
            filePath = "/Pictures/IMG_703.jpg",
            timestamp = dayStartMs + 2_000_000L,
        )
        val historyStore = mockk<CaptureHistoryStore>()
        // Deliberately unordered: the index orders sessions by start time.
        every { historyStore.history } returns MutableStateFlow(listOf(captureB, photo, captureA))
        val eventStore = mockk<DetectionEventStore>()
        // No retained marker index in this harness: the handler derives
        // markers from the log fallback, exactly as production would
        // before the index is wired.
        every { eventStore.markerIndex } returns null
        every { eventStore.allEvents(type = null) } returns listOf(
            DetectionEvent(
                id = "evt-sound-902",
                type = "sound",
                source = "porch-mic",
                timestampMs = startB + 5_000L,
            ),
        )
        return RecordingSessionsWebHandler(
            captureHistoryStore = historyStore,
            eventStore = eventStore,
            nowMs = { dayStartMs + 5_000_000L },
        )
    }

    private fun assertSession(expected: RecordingSessionDto, actual: RecordingSessionDto) {
        assertEquals("id", expected.id, actual.id)
        assertEquals("startMs", expected.startMs, actual.startMs)
        assertEquals("endMs", expected.endMs, actual.endMs)
        assertEquals("trigger", expected.trigger, actual.trigger)
        assertEquals("mediaId", expected.mediaId, actual.mediaId)
        assertEquals("playbackStartMs", expected.playbackStartMs, actual.playbackStartMs)
        assertEquals("hasAudio", expected.hasAudio, actual.hasAudio)
        assertEquals("timingQuality", expected.timingQuality, actual.timingQuality)
    }

    /** The day bounds every response in this harness carries (issue #50). */
    private val dayWindow: RecordingSessionIndex.DayWindow =
        RecordingSessionIndex.dayWindow(day, probeMs)

    private fun expectedResponse(sessions: List<RecordingSessionDto>) = RecordingSessionsResponseDto(
        sessions = sessions,
        dayStartMs = dayWindow.startMs,
        dayEndMs = dayWindow.endExclusiveMs,
        zoneId = TimeZone.getDefault().id,
        markers = listOf(
            // The harness's one sound event, in capture B's window but with
            // no verified span behind it: visible, unresolved, no jump.
            RecordingMarkerDto(
                id = "evt-sound-902",
                type = "sound",
                timestampMs = startB + 5_000L,
                status = "unresolved",
            ),
        ),
        markersTruncated = false,
    )

    @Test
    fun `every session field passes through for the stamped and the reconstructed session`() {
        val response = decode<RecordingSessionsResponseDto>(handler().sessions(day))

        // Whole-object equality first (the photo is not a session), then
        // field-by-field so a failure names the surface it broke.
        assertEquals(expectedResponse(listOf(expectedA, expectedB)), response)
        assertEquals(2, response.sessions.size)
        assertSession(expectedA, response.sessions[0])
        assertSession(expectedB, response.sessions[1])
        // startMs/endMs are pinned distinct above; restate the literal
        // arithmetic so a swap reads as the wrong end, not a mystery diff.
        assertEquals(startA + 42_000L, response.sessions[0].endMs)
        assertEquals(startB + 17_000L, response.sessions[1].endMs)
        assertEquals("sess-alpha-701", response.sessions[0].mediaId)
        assertEquals("sess-beta-702", response.sessions[1].mediaId)
    }

    @Test
    fun `id and mediaId map distinctly when the index separates them`() {
        // The real day window is resolved before the object is stubbed; the
        // handler re-resolves it through the stubbed seam to the same value.
        val window = RecordingSessionIndex.dayWindow(day, dayStartMs + 5_000_000L)
        val indexed = listOf(
            RecordingSessionIndex.Session(
                id = "session-alpha-id",
                startMs = startA,
                endMs = startA + 42_000L,
                trigger = "motion",
                mediaId = "media-alpha-9001",
            ),
            RecordingSessionIndex.Session(
                id = "session-beta-id",
                startMs = startB,
                endMs = startB + 17_000L,
                trigger = "sound",
                mediaId = "media-beta-9002",
            ),
        )
        mockkObject(RecordingSessionIndex)
        try {
            every { RecordingSessionIndex.dayWindow(any(), any(), any()) } returns window
            every { RecordingSessionIndex.buildSessions(any(), any(), any()) } returns indexed

            val response = decode<RecordingSessionsResponseDto>(handler().sessions(day))

            // Production buildSessions sets mediaId = capture.id, so only a
            // stubbed index can tell an id<->mediaId swap apart: the DTO id
            // must be the session id and the DTO mediaId the media id, on
            // both sessions.
            val expected = listOf(
                RecordingSessionDto(
                    id = "session-alpha-id",
                    startMs = startA,
                    endMs = startA + 42_000L,
                    trigger = "motion",
                    mediaId = "media-alpha-9001",
                ),
                RecordingSessionDto(
                    id = "session-beta-id",
                    startMs = startB,
                    endMs = startB + 17_000L,
                    trigger = "sound",
                    mediaId = "media-beta-9002",
                ),
            )
            assertEquals(expectedResponse(expected), response)
            assertSession(expected[0], response.sessions[0])
            assertSession(expected[1], response.sessions[1])
            assertEquals("session-alpha-id", response.sessions[0].id)
            assertEquals("media-alpha-9001", response.sessions[0].mediaId)
            assertEquals("session-beta-id", response.sessions[1].id)
            assertEquals("media-beta-9002", response.sessions[1].mediaId)
        } finally {
            unmockkObject(RecordingSessionIndex)
        }
    }

    @Test
    fun `filtered motion at a continuous recording cut seeks to the correct side of the cut`() {
        val cut = dayStartMs + 10_000_000L
        fun segment(id: String, start: Long) = CaptureHistory(
            id = id, type = CaptureType.VIDEO, fileName = "$id.mp4", filePath = "/Movies/$id.mp4",
            timestamp = start + 60_000L, durationMs = 60_000L, trigger = "continuous",
            playbackStartMs = start, timingQuality = "verified",
        )
        val historyStore = mockk<CaptureHistoryStore>()
        every { historyStore.history } returns MutableStateFlow(
            listOf(segment("before", cut - 60_000), segment("after", cut)),
        )
        val store = mockk<DetectionEventStore>()
        every { store.markerIndex } returns null
        every { store.allEvents(type = null) } returns listOf(-1L, 0L, 1L, 60_000L).map { offset ->
            DetectionEvent(
                id = "event-$offset", type = "motion", source = "camera",
                timestampMs = cut + offset, labels = listOf("person"),
            )
        }
        val handler = RecordingSessionsWebHandler(historyStore, store, nowMs = { cut + 90_000L })
        val result = decode<RecordingSessionsResponseDto>(handler.sessions(day, "motion", "person"))
        val markers = result.markers.sortedBy { it.timestampMs }
        assertEquals(listOf("before", "after", "after", null), markers.map { it.mediaId })
        assertEquals(listOf(59_999L, 0L, 1L, null), markers.map { it.offsetMs })
        assertEquals("unresolved", markers.last().status)
    }

    @Test
    fun `a marker inside a verified span resolves ready with its jump target end to end`() {
        // A continuous segment filmed [origin, origin+300 s) but saved (and
        // timestamp-stamped) at its end — the issue #50 defect shape. The
        // session must start at the origin and the marker two minutes in
        // must resolve into this file at offset 120 s.
        val origin = dayStartMs + 10_000_000L
        val capture = CaptureHistory(
            id = "sess-continuous-1",
            type = CaptureType.VIDEO,
            fileName = "VID_continuous.mp4",
            filePath = "/Movies/VID_continuous.mp4",
            timestamp = origin + 300_000L,
            durationMs = 300_000L,
            trigger = "continuous",
            playbackStartMs = origin,
            hasAudio = true,
            timingQuality = "verified",
        )
        val historyStore = mockk<CaptureHistoryStore>()
        every { historyStore.history } returns MutableStateFlow(listOf(capture))
        val eventStore = mockk<DetectionEventStore>()
        every { eventStore.markerIndex } returns null
        every { eventStore.allEvents(type = null) } returns listOf(
            DetectionEvent(
                id = "evt-motion-1",
                type = "motion",
                source = "porch-cam",
                timestampMs = origin + 120_000L,
                labels = listOf("person"),
                durationMs = 45_000L,
            ),
        )
        val handler = RecordingSessionsWebHandler(
            captureHistoryStore = historyStore,
            eventStore = eventStore,
            nowMs = { dayStartMs + 5_000_000L },
        )

        val response = decode<RecordingSessionsResponseDto>(handler.sessions(day))

        val session = response.sessions.single()
        assertEquals(origin, session.startMs)
        assertEquals(origin, session.playbackStartMs)
        assertEquals(origin + 300_000L, session.endMs)
        assertEquals(true, session.hasAudio)
        assertEquals("verified", session.timingQuality)

        val marker = response.markers.single()
        assertEquals("ready", marker.status)
        assertEquals("sess-continuous-1", marker.mediaId)
        assertEquals(120_000L, marker.offsetMs)
        assertEquals(listOf("person"), marker.labels)
        assertEquals(45_000L, marker.durationMs)
        val filtered = decode<RecordingSessionsResponseDto>(handler.sessions(day, "sound", "person"))
        assertEquals(response.sessions, filtered.sessions)
        assertEquals(emptyList<Any>(), filtered.markers)
        assertEquals(emptyList<Any>(), decode<RecordingSessionsResponseDto>(handler.sessions(day, label = "cat")).markers)
        assertEquals(response.markers, decode<RecordingSessionsResponseDto>(handler.sessions(day, "motion", "cat, person")).markers)
    }
}
