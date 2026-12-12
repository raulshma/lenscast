package com.raulshma.lenscast.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The pure half of the event→photo linkage: once an armed event's auto-photo
 * saves, the event names the photo's gallery entry, and a photo stands in as
 * the event's snapshot only when the stream had no frame for it (the
 * coordinator reads the saved file and drives these — `DetectionCoordinatorTest`).
 */
class DetectionEventPhotoLinkTest {

    private fun event() = DetectionEvent(
        id = "e1",
        type = "motion",
        source = "lenscast",
        timestampMs = 1_000L,
    )

    @Test
    fun `the linked event carries the photo's gallery entry id and file name`() {
        assertNull(event().photoId)
        assertNull(event().photoFileName)

        val linked = event().withPhoto("gallery-entry-7", "IMG_20260908_10153000.jpg")

        assertEquals("gallery-entry-7", linked.photoId)
        assertEquals("IMG_20260908_10153000.jpg", linked.photoFileName)
    }

    @Test
    fun `a photo linked once is kept — a second save for the same event replaces nothing`() {
        val first = event().withPhoto("gallery-entry-7", "IMG_7.jpg")

        assertEquals(first, first.withPhoto("gallery-entry-8", "IMG_8.jpg"))
    }

    @Test
    fun `the link drops as a pair when the photo goes, and the picture it stood in for stays`() {
        val linked = event().withPhoto("gallery-entry-7", "IMG_7.jpg").withSnapshotIfMissing("cGhvdG8=")

        val unlinked = linked.withoutPhoto()

        assertNull(unlinked.photoId)
        assertNull(unlinked.photoFileName)
        assertEquals("cGhvdG8=", unlinked.snapshotJpegBase64)
        // Unlinked is a clean slate: a later save links again.
        assertEquals("gallery-entry-8", unlinked.withPhoto("gallery-entry-8", "IMG_8.jpg").photoId)
    }

    @Test
    fun `a photo stands in as the snapshot only when the event has none`() {
        val bare = event()

        assertEquals("c25hcHNoYXQ=", bare.withSnapshotIfMissing("c25hcHNoYXQ=").snapshotJpegBase64)
        assertEquals(bare, bare.withSnapshotIfMissing(null))
    }

    @Test
    fun `the stream's own frame is kept over the photo`() {
        val fromStream = event().copy(snapshotJpegBase64 = "ZnJhbWU=")

        assertEquals(fromStream, fromStream.withSnapshotIfMissing("cGhvdG8="))
    }
}
