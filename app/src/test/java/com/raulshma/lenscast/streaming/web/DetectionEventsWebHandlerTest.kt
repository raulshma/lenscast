package com.raulshma.lenscast.streaming.web

import com.raulshma.lenscast.capture.DetectionEvent
import com.raulshma.lenscast.capture.DetectionEventClip
import com.raulshma.lenscast.capture.DetectionEventStore
import com.raulshma.lenscast.capture.model.DetectionEventDeepLink
import com.raulshma.lenscast.core.AppJson
import com.raulshma.lenscast.streaming.model.DetectionEventClipDto
import com.raulshma.lenscast.streaming.model.DetectionEventDto
import com.raulshma.lenscast.streaming.model.DetectionEventsResponseDto
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The maximal pass-through of [DetectionEventsWebHandler.toDto]: a fully
 * populated two-clip motion event must survive onto the wire — every domain
 * field, the `everyClip()` list, the first-clip-plus-derived-URL pair, and
 * the whole diagnostics block — through both the public serializer
 * ([DetectionEventsWebHandler.eventJson], the one the SSE stream reuses) and
 * the polling GET [DetectionEventsWebHandler.list]. The store is mocked
 * (its constructor is private and file-backed; the handler only reads
 * through `events(limit, type)` here), mirroring the mock-coordinator
 * pattern in `MotionDiagnosticsWebHandlerTest`.
 */
class DetectionEventsWebHandlerTest {

    private inline fun <reified T> decode(json: String): T =
        AppJson.moshi.adapter(T::class.java).fromJson(json) ?: error("Decoded to null: $json")

    /**
     * Every field set to a distinctive value (nothing left at a default a
     * dropped mapping could hide behind), two clips linked the production
     * way — [DetectionEvent.withClip] fills the first-clip fields from the
     * first clip linked, as `DetectionEventClipLinkTest` pins.
     */
    private fun fullyPopulatedEvent(): DetectionEvent = DetectionEvent(
        id = "evt-max-001",
        type = "motion",
        source = "porch-camera",
        timestampMs = 1_788_825_600_000L,
        snapshotJpegBase64 = "c25hcHNoYXQ=",
        dispatchedActions = listOf("recording", "webhook", "notify"),
        zones = listOf("Porch", "Driveway"),
        labels = listOf("person", "dog"),
        changedCells = 27,
        threshold = 13.5f,
        durationMs = 42_000L,
        peakChangedCells = 63,
        gateOutcome = "passed",
        gateReason = "second_frame",
        labelScores = mapOf("person" to 0.91f, "dog" to 0.44f),
    )
        .withClip(DetectionEventClip(91_001L, "VID_91001.mp4"))
        .withClip(DetectionEventClip(91_002L, "VID_91002.mp4"))

    private fun expectedDto() = DetectionEventDto(
        id = "evt-max-001",
        type = "motion",
        source = "porch-camera",
        timestampMs = 1_788_825_600_000L,
        snapshotJpegBase64 = "c25hcHNoYXQ=",
        dispatchedActions = listOf("recording", "webhook", "notify"),
        zones = listOf("Porch", "Driveway"),
        labels = listOf("person", "dog"),
        clipMediaId = 91_001L,
        clipFileName = "VID_91001.mp4",
        clips = listOf(
            DetectionEventClipDto(91_001L, "VID_91001.mp4"),
            DetectionEventClipDto(91_002L, "VID_91002.mp4"),
        ),
        // forClip semantics, pinned literally: the gallery viewer on the
        // FIRST clip's media id (not the events feed, not the last clip).
        url = "#/gallery/91001",
        changedCells = 27,
        threshold = 13.5f,
        durationMs = 42_000L,
        peakChangedCells = 63,
        gateOutcome = "passed",
        gateReason = "second_frame",
        labelScores = mapOf("person" to 0.91f, "dog" to 0.44f),
    )

    private fun handlerFor(event: DetectionEvent): DetectionEventsWebHandler {
        val store = mockk<DetectionEventStore>()
        every { store.events(limit = null, type = null) } returns listOf(event)
        return DetectionEventsWebHandler(eventStore = store)
    }

    @Test
    fun `eventJson passes every populated field through to the wire, clips and diagnostics included`() {
        val event = fullyPopulatedEvent()
        val handler = handlerFor(event)

        val json = handler.eventJson(event)
        val wire = decode<DetectionEventDto>(json)

        // Whole-object equality first: any dropped or swapped mapping in
        // toDto (or a default silently substituted) mismatches here.
        assertEquals(expectedDto(), wire)

        // Field-by-field, so a failure names the surface it broke.
        assertEquals("evt-max-001", wire.id)
        assertEquals("motion", wire.type)
        assertEquals("porch-camera", wire.source)
        assertEquals(1_788_825_600_000L, wire.timestampMs)
        assertEquals("c25hcHNoYXQ=", wire.snapshotJpegBase64)
        assertEquals(listOf("recording", "webhook", "notify"), wire.dispatchedActions)
        assertEquals(listOf("Porch", "Driveway"), wire.zones)
        assertEquals(listOf("person", "dog"), wire.labels)
        assertEquals(91_001L, wire.clipMediaId)
        assertEquals("VID_91001.mp4", wire.clipFileName)
        assertEquals(2, wire.clips.size)
        assertEquals(DetectionEventClipDto(91_001L, "VID_91001.mp4"), wire.clips[0])
        assertEquals(DetectionEventClipDto(91_002L, "VID_91002.mp4"), wire.clips[1])
        assertEquals(DetectionEventDeepLink.forClip(91_001L), wire.url)
        assertEquals("#/gallery/91001", wire.url)
        assertEquals(27, wire.changedCells)
        assertEquals(13.5f, wire.threshold)
        assertEquals(42_000L, wire.durationMs)
        assertEquals(63, wire.peakChangedCells)
        assertEquals("passed", wire.gateOutcome)
        assertEquals("second_frame", wire.gateReason)
        assertEquals(mapOf("person" to 0.91f, "dog" to 0.44f), wire.labelScores)

        // Wire-level: the fully populated event serializes every key — no
        // null-omission can quietly swallow a field that is set.
        val keys = AppJson.moshi.adapter(Map::class.java).fromJson(json)!!.keys
        assertEquals(
            setOf(
                "id", "type", "source", "timestampMs", "snapshotJpegBase64",
                "dispatchedActions", "zones", "labels", "clipMediaId", "clipFileName",
                "clips", "url", "changedCells", "threshold", "durationMs",
                "peakChangedCells", "gateOutcome", "gateReason", "labelScores",
            ),
            keys,
        )
        assertTrue(json.contains("""{"clipMediaId":91001,"clipFileName":"VID_91001.mp4"}"""))
        assertTrue(json.contains("""{"clipMediaId":91002,"clipFileName":"VID_91002.mp4"}"""))
        assertTrue(json.contains(""""url":"#/gallery/91001""""))
        assertTrue(json.contains(""""changedCells":27"""))
        assertTrue(json.contains(""""threshold":13.5"""))
        assertTrue(json.contains(""""durationMs":42000"""))
        assertTrue(json.contains(""""peakChangedCells":63"""))
        assertTrue(json.contains(""""gateOutcome":"passed""""))
        assertTrue(json.contains(""""gateReason":"second_frame""""))
        assertTrue(json.contains(""""labelScores":{"person":0.91,"dog":0.44}"""))
    }

    @Test
    fun `the list read carries the same maximal mapping as eventJson`() {
        val event = fullyPopulatedEvent()
        val handler = handlerFor(event)

        val response = decode<DetectionEventsResponseDto>(handler.list(limit = null))

        assertEquals(1, response.total)
        assertEquals(listOf(expectedDto()), response.events)
    }
}
