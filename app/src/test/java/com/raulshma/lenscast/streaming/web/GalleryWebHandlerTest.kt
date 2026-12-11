package com.raulshma.lenscast.streaming.web

import android.content.ContentResolver
import android.content.Context
import com.raulshma.lenscast.capture.model.CaptureHistory
import com.raulshma.lenscast.capture.model.CaptureType
import com.raulshma.lenscast.core.AppJson
import com.raulshma.lenscast.data.CaptureHistoryStore
import com.raulshma.lenscast.streaming.model.GalleryItemDto
import com.raulshma.lenscast.streaming.model.GalleryResponseDto
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The maximal pass-through of [GalleryWebHandler.getGallery]: every
 * [CaptureHistory] field lands on its own [GalleryItemDto] field (distinct
 * timestamp / size / duration / type / id / fileName per entry, so a swapped
 * or dropped mapping cannot hide behind equal values), the three media URLs
 * carry their exact suffixes, and the response echoes total/page/pageSize
 * with honest hasMore on both pages. The handler and the store are real —
 * the store is the file-backed [CaptureHistoryStore] over a temp dir (the
 * [Context] is mocked only to point `filesDir`/`cacheDir` at that dir and to
 * answer the MediaStore refresh with an empty cursor: no device media, so
 * the refresh merges to the same sorted list the adds produced).
 */
class GalleryWebHandlerTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private inline fun <reified T> decode(json: String): T =
        AppJson.moshi.adapter(T::class.java).fromJson(json) ?: error("Decoded to null: $json")

    /**
     * Newest-first by timestamp (the store sorts on add). Every numeric
     * field is a different number on every entry, and the two URL-bearing
     * fields differ only by suffix, so any pairwise swap breaks equality.
     */
    private val photo = CaptureHistory(
        id = "gal-photo-001",
        type = CaptureType.PHOTO,
        fileName = "IMG_20260911_101530.jpg",
        filePath = "/capture/IMG_20260911_101530.jpg",
        timestamp = 1_788_826_333_333L,
        fileSizeBytes = 333_444_555L,
        durationMs = 0L,
        favorite = true,
    )
    private val videoTwo = CaptureHistory(
        id = "gal-video-002",
        type = CaptureType.VIDEO,
        fileName = "VID_20260911_093015.mp4",
        filePath = "/capture/VID_20260911_093015.mp4",
        timestamp = 1_788_826_222_222L,
        fileSizeBytes = 222_333_444L,
        durationMs = 47_000L,
        favorite = false,
    )
    private val videoThree = CaptureHistory(
        id = "gal-video-003",
        type = CaptureType.VIDEO,
        fileName = "VID_20260911_074500.mp4",
        filePath = "/capture/VID_20260911_074500.mp4",
        timestamp = 1_788_826_111_111L,
        fileSizeBytes = 111_222_333L,
        durationMs = 91_000L,
        favorite = true,
    )

    private fun expectedItem(entry: CaptureHistory) = GalleryItemDto(
        id = entry.id,
        type = entry.type.name,
        fileName = entry.fileName,
        timestamp = entry.timestamp,
        fileSizeBytes = entry.fileSizeBytes,
        durationMs = entry.durationMs,
        favorite = entry.favorite,
        thumbnailUrl = "/api/media/${entry.id}/thumbnail",
        url = "/api/media/${entry.id}",
        downloadUrl = "/api/media/${entry.id}?download=1",
    )

    private fun handlerWith(vararg entries: CaptureHistory): GalleryWebHandler {
        val context = mockk<Context>()
        every { context.filesDir } returns tmp.root
        every { context.cacheDir } returns tmp.root
        every { context.contentResolver } returns mockk<ContentResolver>(relaxed = true)
        every { context.applicationContext } returns context
        val store = CaptureHistoryStore(
            context = context,
            retentionDays = { 0 },
            quotaMb = { 2048 },
        )
        entries.forEach(store::add)
        return GalleryWebHandler(context, store)
    }

    private fun assertItem(expected: GalleryItemDto, actual: GalleryItemDto) {
        assertEquals("id", expected.id, actual.id)
        assertEquals("type", expected.type, actual.type)
        assertEquals("fileName", expected.fileName, actual.fileName)
        assertEquals("timestamp", expected.timestamp, actual.timestamp)
        assertEquals("fileSizeBytes", expected.fileSizeBytes, actual.fileSizeBytes)
        assertEquals("durationMs", expected.durationMs, actual.durationMs)
        assertEquals("favorite", expected.favorite, actual.favorite)
        assertEquals("thumbnailUrl", expected.thumbnailUrl, actual.thumbnailUrl)
        assertEquals("url", expected.url, actual.url)
        assertEquals("downloadUrl", expected.downloadUrl, actual.downloadUrl)
    }

    @Test
    fun `first page carries every field of the first two entries and reports more`() {
        val handler = handlerWith(photo, videoTwo, videoThree)

        val response = decode<GalleryResponseDto>(handler.getGallery(type = null, page = 0, pageSize = 2))

        // Whole-object equality first, then field-by-field so a failure
        // names the surface it broke.
        assertEquals(
            GalleryResponseDto(
                items = listOf(expectedItem(photo), expectedItem(videoTwo)),
                total = 3,
                page = 0,
                pageSize = 2,
                hasMore = true,
            ),
            response,
        )
        assertEquals(3, response.total)
        assertEquals(0, response.page)
        assertEquals(2, response.pageSize)
        assertEquals(true, response.hasMore)
        assertEquals(2, response.items.size)
        assertItem(expectedItem(photo), response.items[0])
        assertItem(expectedItem(videoTwo), response.items[1])
        // The literal URL spellings, pinned independently of the helper.
        assertEquals("/api/media/gal-photo-001/thumbnail", response.items[0].thumbnailUrl)
        assertEquals("/api/media/gal-photo-001", response.items[0].url)
        assertEquals("/api/media/gal-photo-001?download=1", response.items[0].downloadUrl)
        assertEquals("/api/media/gal-video-002/thumbnail", response.items[1].thumbnailUrl)
        assertEquals("/api/media/gal-video-002", response.items[1].url)
        assertEquals("/api/media/gal-video-002?download=1", response.items[1].downloadUrl)
    }

    @Test
    fun `second page carries the last entry whole and reports no more`() {
        val handler = handlerWith(photo, videoTwo, videoThree)

        val response = decode<GalleryResponseDto>(handler.getGallery(type = null, page = 1, pageSize = 2))

        assertEquals(
            GalleryResponseDto(
                items = listOf(expectedItem(videoThree)),
                total = 3,
                page = 1,
                pageSize = 2,
                hasMore = false,
            ),
            response,
        )
        assertEquals(3, response.total)
        assertEquals(1, response.page)
        assertEquals(2, response.pageSize)
        assertEquals(false, response.hasMore)
        assertEquals(1, response.items.size)
        assertItem(expectedItem(videoThree), response.items[0])
        assertEquals("/api/media/gal-video-003/thumbnail", response.items[0].thumbnailUrl)
        assertEquals("/api/media/gal-video-003", response.items[0].url)
        assertEquals("/api/media/gal-video-003?download=1", response.items[0].downloadUrl)
    }
}
