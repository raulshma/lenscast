package com.raulshma.lenscast.capture

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The other end of the event→photo linkage: the gallery removes a photo, and
 * the events that linked it let go (`DetectionEventStore.unlinkPhotos`, run
 * from the capture history's deletion hook). The store half of what
 * `DetectionEventPhotoLinkTest` pins on the event alone.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DetectionEventPhotoUnlinkTest {

    private lateinit var context: Context
    private lateinit var store: DetectionEventStore

    /** Everything the store publishes while a test runs, in order. */
    private val published = CopyOnWriteArrayList<DetectionEvent>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    private var stampMs = 1_000L

    private fun event(id: String, photoId: String? = null): DetectionEvent =
        DetectionEvent(
            id = id,
            type = "motion",
            source = "lenscast",
            timestampMs = stampMs++,
            snapshotJpegBase64 = "c25hcA==",
            photoId = photoId,
            photoFileName = photoId?.let { "$it.jpg" },
        )

    /** The event [id] as the log holds it now, or null. */
    private fun held(id: String): DetectionEvent? = store.allEvents().associateBy { it.id }[id]

    /**
     * The log as this process's store writes it. The store is the process's
     * one ([DetectionEventStore.get]), opened by whichever test came first —
     * on that test's directory — so the file is read off the store, not
     * built from this test's `filesDir`.
     */
    private fun onDisk(): String {
        val file = DetectionEventStore::class.java.getDeclaredField("file").apply { isAccessible = true }.get(store) as File
        return file.readText()
    }

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        store = DetectionEventStore.get(
            context,
            statsStore = DetectionStatsStore(File(context.filesDir, "unlink_detection_stats.json")),
        )
        store.clear()
        published.clear()
        scope.launch { store.eventsFlow.collect { published.add(it) } }
    }

    @After
    fun tearDown() {
        scope.cancel()
        store.clear()
    }

    @Test
    fun `a removed photo is unlinked from every event that names it, and from no other`() {
        store.record(event("e1", photoId = "p1"))
        store.record(event("e2", photoId = "p1"))
        store.record(event("e3", photoId = "p2"))
        store.record(event("e4"))
        val untouched = store.allEvents().filter { it.id == "e3" || it.id == "e4" }

        store.unlinkPhotos(listOf("p1"))

        assertNull(held("e1")!!.photoId)
        assertNull(held("e1")!!.photoFileName)
        assertNull(held("e2")!!.photoId)
        assertNull(held("e2")!!.photoFileName)
        assertEquals(untouched, store.allEvents().filter { it.id == "e3" || it.id == "e4" })
        assertEquals("p2", held("e3")!!.photoId)
        // The row keeps its picture: the snapshot is the event's own.
        assertEquals("c25hcA==", held("e1")!!.snapshotJpegBase64)
        assertEquals(4, store.count())
    }

    @Test
    fun `an unlinked event is published, so a feed showing it drops the key without a reload`() {
        store.record(event("e1", photoId = "p1"))
        published.clear()

        store.unlinkPhotos(listOf("p1"))

        assertEquals(listOf("e1"), published.map { it.id })
        assertNull(published.single().photoId)
        assertNull(published.single().photoFileName)
    }

    @Test
    fun `the unlink is on disk, and a call with nothing to unlink publishes nothing`() {
        store.record(event("e1", photoId = "p1"))
        assertTrue(onDisk().contains("p1"))

        store.unlinkPhotos(listOf("p1"))

        assertFalse(onDisk().contains("p1"))

        published.clear()
        val afterUnlink = onDisk()
        store.unlinkPhotos(listOf("p1", "never-linked"))
        store.unlinkPhotos(emptyList())
        assertTrue(published.isEmpty())
        assertEquals(afterUnlink, onDisk())
    }

    @Test
    fun `a later event may link a fresh photo after an unlink — one event, one photo at a time`() {
        store.record(event("e1", photoId = "p1"))
        store.unlinkPhotos(listOf("p1"))

        // The update path the coordinator drives on save.
        store.updateEvent("e1") { it.withPhoto("p9", "IMG_9.jpg") }

        assertEquals("p9", held("e1")!!.photoId)
        assertEquals("IMG_9.jpg", held("e1")!!.photoFileName)
    }
}
