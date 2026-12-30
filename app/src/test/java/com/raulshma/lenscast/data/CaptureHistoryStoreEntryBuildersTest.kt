package com.raulshma.lenscast.data

import android.content.ContentResolver
import android.content.Context
import com.raulshma.lenscast.capture.model.CaptureType
import com.raulshma.lenscast.capture.model.RecordingTrigger
import io.mockk.every
import io.mockk.mockk
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The real-builder hand-mapping of [CaptureHistoryStore.createPhotoEntry] /
 * [CaptureHistoryStore.createVideoEntry]: every argument lands on its own
 * [com.raulshma.lenscast.capture.model.CaptureHistory] field, so a swapped
 * fileName/filePath or a dropped duration/trigger stamping cannot hide. The
 * builders were previously exercised only through mockk stubs in the capture
 * tests, which answer canned entries and never run this mapping. The store is
 * real over a temp dir (the GalleryWebHandlerTest harness: the [Context] is
 * mocked only to point filesDir/cacheDir at the temp dir and to answer the
 * MediaStore refresh with no device media).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CaptureHistoryStoreEntryBuildersTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun realStore(): CaptureHistoryStore {
        val context = mockk<Context>()
        val resolver = mockk<ContentResolver>(relaxed = true)
        every { resolver.query(any(), any(), any(), any(), any()) } answers { null }
        every { context.filesDir } returns tmp.root
        every { context.cacheDir } returns tmp.root
        every { context.contentResolver } returns resolver
        every { context.applicationContext } returns context
        // The store queues its MediaStore refresh at construction. It merges
        // into the list as it stands once its query is back
        // (CaptureHistoryStoreRefreshTest), so nothing has to wait for it:
        // entries can be added at once.
        return CaptureHistoryStore(context = context)
    }

    @Test
    fun `createPhotoEntry maps every argument onto its own field`() {
        val store = realStore()
        // fileName and filePath deliberately differ beyond the shared basename
        // so a swap between them breaks equality instead of passing.
        val filePath = "/data/user/0/com.raulshma.lenscast/files/capture/IMG_X.jpg"

        val before = System.currentTimeMillis()
        val photo = store.createPhotoEntry(
            fileName = "IMG_X.jpg",
            filePath = filePath,
            fileSizeBytes = 123_456L,
        )
        val after = System.currentTimeMillis()

        assertEquals(CaptureType.PHOTO, photo.type)
        assertEquals("IMG_X.jpg", photo.fileName)
        assertEquals(filePath, photo.filePath)
        assertEquals(123_456L, photo.fileSizeBytes)
        assertEquals(0L, photo.durationMs)
        assertNull(photo.trigger)
        assertEquals(false, photo.favorite)
        assertTrue("id is a generated UUID", photo.id.isNotBlank())
        UUID.fromString(photo.id)
        assertTrue(
            "timestamp stamped at creation (${photo.timestamp} not in $before..$after)",
            photo.timestamp in before..after,
        )
        // A second build never reuses the id.
        val other = store.createPhotoEntry("IMG_Y.jpg", "/data/user/0/com.raulshma.lenscast/files/capture/IMG_Y.jpg", 1L)
        assertTrue(photo.id != other.id)

        // Round-trip through add() + history read: the persisted entry is the
        // built entry, field for field.
        store.add(photo)
        assertEquals(photo, store.history.value.single { it.id == photo.id })
    }

    @Test
    fun `createVideoEntry maps every argument onto its own field including the trigger wire name`() {
        val store = realStore()
        val filePath = "/data/user/0/com.raulshma.lenscast/files/capture/VID_X.mp4"

        val before = System.currentTimeMillis()
        val video = store.createVideoEntry(
            fileName = "VID_X.mp4",
            filePath = filePath,
            fileSizeBytes = 987_654L,
            durationMs = 47_000L,
            trigger = RecordingTrigger.MOTION,
        )
        val after = System.currentTimeMillis()

        assertEquals(CaptureType.VIDEO, video.type)
        assertEquals("VID_X.mp4", video.fileName)
        assertEquals(filePath, video.filePath)
        assertEquals(987_654L, video.fileSizeBytes)
        assertEquals(47_000L, video.durationMs)
        // The literal wire name, not RecordingTrigger.MOTION.name ("MOTION"):
        // the builder must stamp trigger.wireName.
        assertEquals("motion", video.trigger)
        // Producers that stamp no playback origin (issue #50) leave all
        // three null by default — the defaults this builder was called
        // with above.
        assertNull(video.playbackStartMs)
        assertNull(video.hasAudio)
        assertNull(video.timingQuality)
        assertEquals(false, video.favorite)
        assertTrue("id is a generated UUID", video.id.isNotBlank())
        UUID.fromString(video.id)
        assertTrue(
            "timestamp stamped at creation (${video.timestamp} not in $before..$after)",
            video.timestamp in before..after,
        )

        // The omitted-trigger default is MANUAL, stamped as its wire name.
        val defaulted = store.createVideoEntry(
            fileName = "VID_Y.mp4",
            filePath = "/data/user/0/com.raulshma.lenscast/files/capture/VID_Y.mp4",
            fileSizeBytes = 42L,
            durationMs = 1_000L,
        )
        assertEquals("manual", defaulted.trigger)
        assertTrue(video.id != defaulted.id)

        // Round-trip through add() + history read: the persisted entry is the
        // built entry, field for field.
        store.add(video)
        assertEquals(video, store.history.value.single { it.id == video.id })
    }

    @Test
    fun `createVideoEntry maps the playback origin arguments onto their fields`() {
        val store = realStore()
        val video = store.createVideoEntry(
            fileName = "VID_Z.mp4",
            filePath = "/data/user/0/com.raulshma.lenscast/files/capture/VID_Z.mp4",
            fileSizeBytes = 1_000L,
            durationMs = 300_000L,
            trigger = RecordingTrigger.CONTINUOUS_LOOP,
            playbackStartMs = 1_700_000_000_000L,
            hasAudio = true,
            timingQuality = "verified",
        )
        assertEquals(1_700_000_000_000L, video.playbackStartMs)
        assertEquals(true, video.hasAudio)
        assertEquals("verified", video.timingQuality)
        assertEquals("continuous", video.trigger)
    }
}
