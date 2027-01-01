package com.raulshma.lenscast.data

import android.content.ContentResolver
import android.content.Context
import android.database.MatrixCursor
import android.net.Uri
import android.provider.MediaStore
import io.mockk.every
import io.mockk.mockk
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The MediaStore refresh against a capture that lands while its query is
 * out (issue #42): the refresh merges what the device has into the list as
 * it stands when the query comes back, never over the list as it stood
 * before. It used to write a merge of the older list back over the store —
 * dropping a capture recorded in between, and with it the gallery entry a
 * detection event's photo link names. The refresh is the store's own, over
 * a temp dir; the [Context] is mocked only to point filesDir/cacheDir at
 * the temp dir and to hold the photo query on a latch until the test has
 * recorded a capture.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CaptureHistoryStoreRefreshTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `append and manual cleanup never evict against a stale display quota`() {
        val context = mockk<Context>()
        every { context.filesDir } returns tmp.root
        val resolver = mockk<ContentResolver>()
        every { resolver.query(any(), any(), any(), any(), any()) } returns null
        every { context.contentResolver } returns resolver
        val store = CaptureHistoryStore(context, quotaMb = { 100 }, evictionQuotaMb = { 262144 })
        val entry = store.createPhotoEntry("kept.jpg", "content://media/external/images/media/5", 200L * 1024 * 1024)
        store.add(entry)
        assertEquals(100L * 1024 * 1024, store.quotaBytes())
        assertTrue(store.enforceQuota().isEmpty())
        assertTrue(store.history.value.contains(entry))
    }

    /** The photo the device holds: MediaStore id 7, under the LensCast folder. */
    private val devicePhoto = "content://media/external/images/media/7"

    @Test
    fun `a capture recorded while the MediaStore query was out survives the refresh`() {
        val querying = CountDownLatch(1)
        val answer = CountDownLatch(1)
        val resolver = mockk<ContentResolver>(relaxed = true)
        every { resolver.query(any(), any(), any(), any(), any()) } answers {
            // The photo query waits on the test; the video one finds nothing.
            if (firstArg<Uri>() != MediaStore.Images.Media.EXTERNAL_CONTENT_URI) return@answers null
            querying.countDown()
            check(answer.await(10, TimeUnit.SECONDS)) { "the test never answered the photo query" }
            // Columned by the projection the query asked for (its second argument).
            MatrixCursor(secondArg<Array<String>>()).apply {
                addRow(arrayOf(7L, "on-device.jpg", 2048L, 1_700_000_000_000L, 1_700_000_000L, "Pictures/LensCast/"))
            }
        }
        val context = mockk<Context>()
        every { context.filesDir } returns tmp.root
        every { context.cacheDir } returns tmp.root
        every { context.contentResolver } returns resolver
        every { context.applicationContext } returns context

        val store = CaptureHistoryStore(context = context, retentionDays = { 0 }, quotaMb = { 2048 })

        // The open-time refresh is out on its query.
        assertTrue("the refresh never asked the device", querying.await(10, TimeUnit.SECONDS))

        // A capture lands meanwhile — a detection photo saving in about a
        // second, a recording finalizing, while the gallery is refreshing.
        val capture = store.createPhotoEntry("mid-query.jpg", "content://media/external/images/media/5", 10L)
        store.add(capture)
        assertEquals(capture, store.history.value.single { it.id == capture.id })

        // The device answers with one photo: the refresh adopts it…
        answer.countDown()
        awaitUntil("the refresh never adopted the device's photo") {
            store.history.value.any { it.filePath == devicePhoto }
        }
        // …and the capture recorded while it was out still stands, by its id.
        assertEquals(capture, store.history.value.single { it.id == capture.id })
        assertEquals(2, store.history.value.size)
    }

    private fun awaitUntil(message: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (!condition()) {
            if (System.currentTimeMillis() > deadline) throw AssertionError(message)
            Thread.sleep(10)
        }
    }
}
