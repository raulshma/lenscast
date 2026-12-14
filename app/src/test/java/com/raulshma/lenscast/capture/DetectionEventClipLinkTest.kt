package com.raulshma.lenscast.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The pure half of the event→clip linkage: extracting the MediaStore numeric
 * id from the saved clip's content URI (the coordinator links the rest of the
 * clip reference — file name — straight from the capture history entry).
 */
class DetectionEventClipLinkTest {

    @Test
    fun `a media-store video uri yields its numeric id`() {
        assertEquals(
            123456L,
            DetectionEvent.clipMediaIdFromContentUri("content://media/external/video/media/123456"),
        )
    }

    @Test
    fun `a photo content uri parses the same way`() {
        assertEquals(
            42L,
            DetectionEvent.clipMediaIdFromContentUri("content://media/external/images/media/42"),
        )
    }

    @Test
    fun `file paths and legacy schemes yield null`() {
        assertNull(DetectionEvent.clipMediaIdFromContentUri("/storage/emulated/0/Movies/LensCast/VID_1.mp4"))
        assertNull(DetectionEvent.clipMediaIdFromContentUri("file:///Movies/LensCast/VID_1.mp4"))
    }

    @Test
    fun `a non-numeric tail yields null`() {
        assertNull(DetectionEvent.clipMediaIdFromContentUri("content://media/external/video/media/not-a-number"))
        assertNull(DetectionEvent.clipMediaIdFromContentUri("content://media/"))
    }

    @Test
    fun `null and blank paths yield null`() {
        assertNull(DetectionEvent.clipMediaIdFromContentUri(null))
        assertNull(DetectionEvent.clipMediaIdFromContentUri(""))
    }

    @Test
    fun `the linked event carries both clip fields`() {
        val event = DetectionEvent(
            id = "e1",
            type = "motion",
            source = "lenscast",
            timestampMs = 1_000L,
        )
        assertNull(event.clipMediaId)
        assertNull(event.clipFileName)

        val linked = event.copy(
            clipMediaId = DetectionEvent.clipMediaIdFromContentUri("content://media/external/video/media/77"),
            clipFileName = "VID_20260908_10153100.mp4",
        )
        assertEquals(77L, linked.clipMediaId)
        assertEquals("VID_20260908_10153100.mp4", linked.clipFileName)
    }

    @Test
    fun `every clip of a session is listed once, and the first fills the two original fields`() {
        val event = DetectionEvent(id = "e1", type = "motion", source = "lenscast", timestampMs = 1_000L)
        val first = DetectionEventClip(77L, "VID_1.mp4")
        val second = DetectionEventClip(78L, "VID_2.mp4")

        val linked = event.withClip(first).withClip(second)

        assertEquals(listOf(first, second), linked.clips)
        assertEquals(listOf(first, second), linked.everyClip())
        assertEquals(77L, linked.clipMediaId)
        assertEquals("VID_1.mp4", linked.clipFileName)
        // The same clip linked twice (a watcher that ran again) adds nothing.
        assertEquals(linked, linked.withClip(second))
    }

    @Test
    fun `linking a clip claims the recording action - and only linking does`() {
        // The "Recorded" chip is the linkage's claim, not the recording
        // start's: an event whose clip never finalized reads without it
        // (issue #30's dashboard lie), and the saved clip's arrival is
        // what earns it.
        val event = DetectionEvent(
            id = "e1",
            type = "motion",
            source = "lenscast",
            timestampMs = 1_000L,
            dispatchedActions = listOf("webhook", "push"),
        )
        assertEquals(listOf("webhook", "push"), event.dispatchedActions)

        val linked = event.withClip(DetectionEventClip(77L, "VID_1.mp4"))
        assertEquals("the clip's arrival claims recording, after the dispatch-time actions", listOf("webhook", "push", "recording"), linked.dispatchedActions)

        // A second segment of the same session's clip does not claim it twice.
        val relinked = linked.withClip(DetectionEventClip(78L, "VID_2.mp4"))
        assertEquals(listOf("webhook", "push", "recording"), relinked.dispatchedActions)
    }

    @Test
    fun `an event recorded before the clip list still reads as its one clip`() {
        val legacy = DetectionEvent(
            id = "e2",
            type = "motion",
            source = "lenscast",
            timestampMs = 1_000L,
            clipMediaId = 9L,
            clipFileName = "VID_9.mp4",
        )
        assertEquals(emptyList<DetectionEventClip>(), legacy.clips)
        assertEquals(listOf(DetectionEventClip(9L, "VID_9.mp4")), legacy.everyClip())

        val unlinked = DetectionEvent(id = "e3", type = "sound", source = "lenscast", timestampMs = 1_000L)
        assertEquals(emptyList<DetectionEventClip>(), unlinked.everyClip())
    }
}
