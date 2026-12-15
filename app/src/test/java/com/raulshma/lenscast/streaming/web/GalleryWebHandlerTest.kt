package com.raulshma.lenscast.streaming.web

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import com.raulshma.lenscast.capture.model.CaptureHistory
import com.raulshma.lenscast.capture.model.CaptureType
import com.raulshma.lenscast.core.AppJson
import com.raulshma.lenscast.core.MediaCrypto
import com.raulshma.lenscast.data.CaptureHistoryStore
import com.raulshma.lenscast.streaming.model.BatchDeleteRequest
import com.raulshma.lenscast.streaming.model.BatchDeleteResponse
import com.raulshma.lenscast.streaming.model.BatchFavoriteRequest
import com.raulshma.lenscast.streaming.model.BatchFavoriteResponse
import com.raulshma.lenscast.streaming.model.ErrorResponse
import com.raulshma.lenscast.streaming.model.GalleryItemDto
import com.raulshma.lenscast.streaming.model.GalleryResponseDto
import com.raulshma.lenscast.streaming.model.SuccessResponse
import io.mockk.every
import io.mockk.mockk
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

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
 *
 * Also pinned here against the same real store: [GalleryWebHandler.deleteMedia]
 * / `batchDelete` (response DTO plus the store's post-delete history), and the
 * MediaResponder-facing resolvers — the photo/video thumbnail type gates and
 * the numeric MediaStore clip-id fallback in `resolveMediaFile`. The runner is
 * Robolectric native graphics (the MjpegPlayerTest precedent) because those
 * resolvers need real `BitmapFactory` JPEG decode and real `Uri.parse`; the
 * getGallery tests above run unchanged under it — the mocked context still
 * answers the MediaStore refresh with an empty cursor.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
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

    /**
     * The loop7 harness, plus the store handed back so delete tests can
     * re-read `history` after the handler call. [configureResolver] runs
     * before the store/handler capture the resolver (the content-URI clip
     * test answers `openInputStream` through it).
     */
    private fun seeded(
        configureResolver: (ContentResolver) -> Unit = {},
        vararg entries: CaptureHistory,
    ): Pair<GalleryWebHandler, CaptureHistoryStore> {
        val context = mockk<Context>()
        val resolver = mockk<ContentResolver>(relaxed = true)
        // The MediaStore refresh answers an empty cursor (null) immediately —
        // no relaxed-mock Cursor fabrication on the store's IO thread.
        every { resolver.query(any(), any(), any(), any(), any()) } answers { null }
        configureResolver(resolver)
        every { context.filesDir } returns tmp.root
        every { context.cacheDir } returns tmp.root
        every { context.contentResolver } returns resolver
        every { context.applicationContext } returns context
        // The store queues its MediaStore refresh at construction; that
        // refresh merges the snapshot it took before querying, so entries
        // added/deleted while its query is in flight can be overwritten by
        // the stale merge. Wait for it to settle before seeding: the refresh
        // ends with an enforceRetention sweep, whose retentionDays read is
        // the second one (the first is the init sweep) — after that read the
        // merge assignment is already done and later adds/deletes are safe.
        val refreshSettled = CountDownLatch(1)
        val retentionReads = AtomicInteger(0)
        val store = CaptureHistoryStore(
            context = context,
            retentionDays = {
                if (retentionReads.incrementAndGet() >= 2) refreshSettled.countDown()
                0
            },
            quotaMb = { 2048 },
        )
        assertTrue("init MediaStore refresh settled", refreshSettled.await(10, TimeUnit.SECONDS))
        entries.forEach(store::add)
        return GalleryWebHandler(context, store) to store
    }

    private fun handlerWith(vararg entries: CaptureHistory): GalleryWebHandler =
        seeded({}, *entries).first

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

    // ── deleteMedia / batchDelete ──────────────────────────────────────

    private fun batchBody(ids: List<String>): String =
        AppJson.moshi.adapter(BatchDeleteRequest::class.java).toJson(BatchDeleteRequest(ids))

    @Test
    fun `deleteMedia removes only the named entry and answers success`() {
        val (handler, store) = seeded({}, photo, videoTwo)
        assertEquals(listOf(photo.id, videoTwo.id), store.history.value.map { it.id })

        val response = decode<SuccessResponse>(handler.deleteMedia(photo.id))

        assertEquals(SuccessResponse(), response)
        assertEquals(true, response.success)
        assertNull(response.error)
        assertEquals(listOf(videoTwo.id), store.history.value.map { it.id })
    }

    @Test
    fun `deleteMedia for an unknown id answers Media not found and removes nothing`() {
        val (handler, store) = seeded({}, photo, videoTwo)

        val response = decode<ErrorResponse>(handler.deleteMedia("gal-missing-999"))

        assertEquals(ErrorResponse(success = false, error = "Media not found"), response)
        assertEquals(false, response.success)
        assertEquals("Media not found", response.error)
        assertEquals(listOf(photo.id, videoTwo.id), store.history.value.map { it.id })
    }

    @Test
    fun `batchDelete deletes exactly the requested ids and reports them in request order`() {
        val (handler, store) = seeded({}, photo, videoTwo, videoThree)
        val requested = listOf(videoThree.id, photo.id)

        val response = decode<BatchDeleteResponse>(handler.batchDelete(batchBody(requested)))

        assertEquals(BatchDeleteResponse(success = true, deleted = requested), response)
        assertEquals(true, response.success)
        assertEquals(requested, response.deleted)
        assertEquals(listOf(videoTwo.id), store.history.value.map { it.id })
    }

    @Test
    fun `batchDelete with a mixed known and unknown id reports and removes only the known one`() {
        // deleteAll filters unknown ids out (it `continue`s past entries
        // with no history record) rather than echoing the request: the
        // response carries exactly the deleted ids, and the store loses
        // only the known entry.
        val (handler, store) = seeded({}, photo, videoTwo)
        val requested = listOf(photo.id, "gal-missing-999")

        val response = decode<BatchDeleteResponse>(handler.batchDelete(batchBody(requested)))

        assertEquals(BatchDeleteResponse(success = true, deleted = listOf(photo.id)), response)
        assertEquals(listOf(photo.id), response.deleted)
        assertEquals(listOf(videoTwo.id), store.history.value.map { it.id })
    }

    @Test
    fun `getGallery with favoriteOnly returns only the starred entries`() {
        val handler = handlerWith(photo, videoTwo, videoThree)

        val response = decode<GalleryResponseDto>(
            handler.getGallery(type = null, page = 0, pageSize = 50, favoriteOnly = true),
        )

        assertEquals(2, response.total)
        assertEquals(listOf(photo.id, videoThree.id), response.items.map { it.id })
        assertTrue(response.items.all { it.favorite })
    }

    @Test
    fun `getGallery with order oldest walks the timeline forward`() {
        val handler = handlerWith(photo, videoTwo, videoThree)

        val response = decode<GalleryResponseDto>(
            handler.getGallery(type = null, page = 0, pageSize = 50, order = "oldest"),
        )

        assertEquals(listOf(videoThree.id, videoTwo.id, photo.id), response.items.map { it.id })
        assertEquals(3, response.total)
    }

    @Test
    fun `batchFavorite reports only ids whose flag actually changed`() {
        val (handler, store) = seeded({}, photo, videoTwo, videoThree)
        fun favBody(ids: List<String>, favorite: Boolean): String =
            AppJson.moshi.adapter(BatchFavoriteRequest::class.java)
                .toJson(BatchFavoriteRequest(ids = ids, favorite = favorite))

        // videoTwo flips on; photo is already starred (reported as no
        // change); the unknown id is skipped; the duplicate collapses.
        val response = decode<BatchFavoriteResponse>(
            handler.batchFavorite(favBody(listOf(videoTwo.id, photo.id, "gal-missing-999", videoTwo.id), favorite = true)),
        )
        assertEquals(BatchFavoriteResponse(success = true, favorited = listOf(videoTwo.id)), response)
        assertEquals(
            mapOf(photo.id to true, videoTwo.id to true, videoThree.id to true),
            store.history.value.associate { it.id to it.favorite },
        )

        // Un-starring reports both currently-starred ids in request order.
        val cleared = decode<BatchFavoriteResponse>(
            handler.batchFavorite(favBody(listOf(videoThree.id, photo.id), favorite = false)),
        )
        assertEquals(listOf(videoThree.id, photo.id), cleared.favorited)
        assertEquals(
            mapOf(photo.id to false, videoTwo.id to true, videoThree.id to false),
            store.history.value.associate { it.id to it.favorite },
        )
    }

    @Test
    fun `batchFavorite with empty ids changes nothing`() {
        val (handler, store) = seeded({}, photo, videoTwo)
        val body = AppJson.moshi.adapter(BatchFavoriteRequest::class.java)
            .toJson(BatchFavoriteRequest(ids = emptyList(), favorite = true))

        val response = decode<BatchFavoriteResponse>(handler.batchFavorite(body))

        assertEquals(BatchFavoriteResponse(success = true, favorited = emptyList()), response)
        assertEquals(
            mapOf(photo.id to true, videoTwo.id to false),
            store.history.value.associate { it.id to it.favorite },
        )
    }

    @Test
    fun `batchDelete with empty ids deletes nothing and reports an empty list`() {
        val (handler, store) = seeded({}, photo, videoTwo, videoThree)

        val response = decode<BatchDeleteResponse>(handler.batchDelete(batchBody(emptyList())))

        assertEquals(BatchDeleteResponse(success = true, deleted = emptyList()), response)
        assertEquals(emptyList<String>(), response.deleted)
        assertEquals(
            listOf(photo.id, videoTwo.id, videoThree.id),
            store.history.value.map { it.id },
        )
    }

    // ── Thumbnail gates and the numeric clip-id fallback ───────────────

    /** A genuinely decodable JPEG file (a compressed bitmap), MjpegPlayerTest-style. */
    private fun realJpegFile(name: String, width: Int, height: Int): File {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.rgb(186, 41, 41))
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)
        bitmap.recycle()
        return File(tmp.root, name).apply { writeBytes(out.toByteArray()) }
    }

    private fun jpegEntry(base: CaptureHistory, name: String, width: Int, height: Int): CaptureHistory {
        val file = realJpegFile(name, width, height)
        return base.copy(filePath = file.absolutePath, fileSizeBytes = file.length())
    }

    @Test
    fun `photo thumbnail is the downscaled jpeg of the real photo file`() {
        // 1024x768 at the 512 target: sample size 2 → a 512x384 thumbnail.
        val entry = jpegEntry(photo, "real-photo.jpg", width = 1024, height = 768)
        val (handler, _) = seeded({}, entry)

        val thumbnail = handler.resolvePhotoThumbnail(entry.id)

        assertNotNull(thumbnail)
        assertTrue(thumbnail!!.isNotEmpty())
        // JPEG SOI marker — the downscale ladder re-encoded real JPEG bytes.
        assertEquals(0xFF, thumbnail[0].toInt() and 0xFF)
        assertEquals(0xD8, thumbnail[1].toInt() and 0xFF)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(thumbnail, 0, thumbnail.size, bounds)
        assertEquals(512, bounds.outWidth)
        assertEquals(384, bounds.outHeight)
        // The same photo through the video resolver: the type gate refuses it.
        assertNull(handler.resolveVideoThumbnail(entry.id))
    }

    @Test
    fun `photo thumbnail gate rejects a video entry even when its file is a readable jpeg`() {
        // The backing file decodes as a JPEG, so only the type gate can
        // produce null here — removing or swapping the gate would let the
        // downscale ladder return bytes.
        val entry = jpegEntry(videoTwo, "video-backed-by-jpeg.mp4", width = 32, height = 24)
        val (handler, _) = seeded({}, entry)

        assertNull(handler.resolvePhotoThumbnail(entry.id))
    }

    @Test
    fun `video thumbnail gate rejects a photo entry even when its file is encrypted at rest`() {
        // An LCE1-headered photo file: were the video gate removed or swapped
        // to PHOTO, the encrypted-at-rest branch would answer the generated
        // placeholder (non-null) — so null can only come from the gate.
        val file = File(tmp.root, "photo-encrypted.jpg").apply {
            writeBytes(
                MediaCrypto.headerFor(ByteArray(MediaCrypto.NONCE_SIZE_BYTES)) +
                    byteArrayOf(1, 2, 3, 4, 5),
            )
        }
        val entry = photo.copy(filePath = file.absolutePath, fileSizeBytes = file.length())
        val (handler, _) = seeded({}, entry)

        assertNull(handler.resolveVideoThumbnail(entry.id))
    }

    @Test
    fun `video thumbnail for an encrypted-at-rest video is the generated placeholder`() {
        // The positive twin of the gate test above: a VIDEO entry whose
        // file carries the LCE1 header takes the encrypted-at-rest branch
        // and answers the generated filmstrip placeholder — non-null JPEG
        // bytes at the placeholder's exact size (PHOTO_THUMBNAIL_MAX_PX
        // wide, 9/16 as tall), cached and re-served as the same array.
        val file = File(tmp.root, "video-encrypted.mp4").apply {
            writeBytes(
                MediaCrypto.headerFor(ByteArray(MediaCrypto.NONCE_SIZE_BYTES)) +
                    byteArrayOf(1, 2, 3, 4, 5),
            )
        }
        val entry = videoTwo.copy(filePath = file.absolutePath, fileSizeBytes = file.length())
        val (handler, _) = seeded({}, entry)

        val thumbnail = handler.resolveVideoThumbnail(entry.id)

        assertNotNull(thumbnail)
        assertTrue(thumbnail!!.isNotEmpty())
        // JPEG SOI marker — the placeholder is served as a real JPEG.
        assertEquals(0xFF, thumbnail[0].toInt() and 0xFF)
        assertEquals(0xD8, thumbnail[1].toInt() and 0xFF)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(thumbnail, 0, thumbnail.size, bounds)
        assertEquals(512, bounds.outWidth)
        assertEquals(288, bounds.outHeight)
        // Rendered once and reused: the same cached array answers again.
        assertSame(thumbnail, handler.resolveVideoThumbnail(entry.id))
    }

    private val clipBytes = "lenscast-clip-payload-0123456789".toByteArray()
    private val clipUri = "content://media/external/video/media/424242"
    private val clipRecordedSize = 987_654L
    private val clipEntry = CaptureHistory(
        id = "gal-clip-001",
        type = CaptureType.VIDEO,
        fileName = "VID_clip.mp4",
        filePath = clipUri,
        timestamp = 1_788_826_444_444L,
        fileSizeBytes = clipRecordedSize,
        durationMs = 12_345L,
        favorite = false,
    )

    private fun clipHandler(): GalleryWebHandler = seeded(
        { resolver ->
            every { resolver.openInputStream(Uri.parse(clipUri)) } answers {
                ByteArrayInputStream(clipBytes)
            }
        },
        clipEntry,
    ).first

    @Test
    fun `media file resolves by numeric clip id through the content uri fallback`() {
        val handler = clipHandler()

        val resolved = handler.resolveMediaFile("424242")

        assertNotNull(resolved)
        assertEquals("video/mp4", resolved!!.mimeType)
        // Content URIs report the recorded size, not the stream length.
        assertEquals(clipRecordedSize, resolved.fileSizeBytes)
        assertArrayEquals(clipBytes, resolved.stream.use { it.readBytes() })

        // The history UUID resolves to the same entry through the direct path.
        val byId = handler.resolveMediaFile(clipEntry.id)
        assertNotNull(byId)
        assertEquals("video/mp4", byId!!.mimeType)
        assertEquals(clipRecordedSize, byId.fileSizeBytes)
        assertArrayEquals(clipBytes, byId.stream.use { it.readBytes() })
    }

    @Test
    fun `resolvers return null for unknown ids including an unknown numeric clip id`() {
        val handler = clipHandler()

        assertNull(handler.resolveMediaFile("987654"))
        assertNull(handler.resolveMediaFile("gal-nope-999"))
        assertNull(handler.resolvePhotoThumbnail("gal-nope-999"))
        assertNull(handler.resolveVideoThumbnail("gal-nope-999"))
    }
}
