package com.raulshma.lenscast.capture

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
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
 * The event log's query/triage surface: filtered cursor paging
 * ([DetectionEventStore.queryEvents]), acknowledge stamps, and row-only
 * deletes — including the flow discipline that ack/delete publish on the
 * mutations flow only, never on the automation-facing [eventsFlow].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DetectionEventStoreQueryTest {

    private lateinit var context: Context
    private lateinit var store: DetectionEventStore

    private val mutations = CopyOnWriteArrayList<DetectionEventMutation>()
    private val automationFeed = CopyOnWriteArrayList<DetectionEvent>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    private fun event(
        id: String,
        type: String = "motion",
        timestampMs: Long = 1_000L,
        zones: List<String> = emptyList(),
        labels: List<String> = emptyList(),
        actions: List<String> = listOf("webhook"),
        gateOutcome: String? = null,
        photoId: String? = null,
        clip: DetectionEventClip? = null,
    ): DetectionEvent = DetectionEvent(
        id = id,
        type = type,
        source = "lenscast",
        timestampMs = timestampMs,
        dispatchedActions = actions,
        zones = zones,
        labels = labels,
        gateOutcome = gateOutcome,
        photoId = photoId,
        photoFileName = photoId?.let { "$it.jpg" },
    ).let { if (clip != null) it.withClip(clip) else it }

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        store = DetectionEventStore.get(
            context,
            statsStore = DetectionStatsStore(File(context.filesDir, "query_detection_stats.json")),
        )
        store.clear()
        mutations.clear()
        automationFeed.clear()
        scope.launch { store.mutationsFlow.collect { mutations.add(it) } }
        scope.launch { store.eventsFlow.collect { automationFeed.add(it) } }
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    private fun seed() {
        // Newest first (the store's append order after recording in this sequence).
        store.record(
            event(
                "c", type = "sound", timestampMs = 3_000L, zones = listOf("Porch"),
                labels = listOf("siren"), actions = listOf("notify"),
            ),
        )
        store.record(
            event(
                "b", timestampMs = 2_000L, zones = listOf("Door"), labels = listOf("person"),
                gateOutcome = "passed", photoId = "photo-b",
                clip = DetectionEventClip(42L, "VID_42.mp4"),
            ),
        )
        store.record(
            event(
                "a", timestampMs = 1_000L, zones = listOf("Door", "Yard"), labels = listOf("dog"),
                gateOutcome = "no_verdict", actions = listOf("recording", "siren"),
            ),
        )
        mutations.clear()
        automationFeed.clear()
    }

    @Test
    fun `query facets compose AND-across and OR-within`() {
        seed()

        fun ids(query: DetectionEventQuery): List<String> =
            store.queryEvents(query, limit = 50)!!.events.map { it.id }

        assertEquals(listOf("a", "b"), ids(DetectionEventQuery(type = "motion")))
        assertEquals(listOf("a", "b"), ids(DetectionEventQuery(zones = listOf("Door"))))
        assertEquals(listOf("a", "c"), ids(DetectionEventQuery(zones = listOf("Porch", "Yard"))))
        assertEquals(listOf("a", "b"), ids(DetectionEventQuery(labels = listOf("person", "dog"))))
        assertEquals(listOf("a"), ids(DetectionEventQuery(actions = listOf("siren"), zones = listOf("Yard"))))
        assertEquals(listOf("b"), ids(DetectionEventQuery(gateOutcome = "passed")))
        assertEquals(listOf("b"), ids(DetectionEventQuery(hasClip = true)))
        assertEquals(listOf("b"), ids(DetectionEventQuery(hasPhoto = true)))
        assertEquals(listOf("a", "c"), ids(DetectionEventQuery(hasClip = false)))
        assertEquals(listOf("b"), ids(DetectionEventQuery(query = "vid_42")))
        assertEquals(listOf("b"), ids(DetectionEventQuery(fromMs = 1_500L, toMs = 2_500L)))
        assertEquals(3, store.queryEvents(DetectionEventQuery(), limit = 50)!!.total)
    }

    @Test
    fun `cursor paging walks the filtered log and refuses unknown anchors`() {
        seed()

        val page1 = store.queryEvents(DetectionEventQuery(), limit = 2)!!
        // Store order is newest-first by append: last recorded (a) leads.
        assertEquals(listOf("a", "b"), page1.events.map { it.id })
        assertEquals(3, page1.total)
        assertEquals("b", page1.nextBeforeId)

        val page2 = store.queryEvents(DetectionEventQuery(), beforeId = page1.nextBeforeId, limit = 2)!!
        assertEquals(listOf("c"), page2.events.map { it.id })
        assertNull(page2.nextBeforeId)

        assertNull(store.queryEvents(DetectionEventQuery(), beforeId = "evicted"))

        val oldest = store.queryEvents(DetectionEventQuery(), limit = 1, newestFirst = false)!!
        assertEquals(listOf("c"), oldest.events.map { it.id })
        assertEquals("c", oldest.nextBeforeId)
    }

    @Test
    fun `acknowledge stamps, publishes on mutations only, and counts unread`() {
        seed()
        assertEquals(3, store.unreadCount())
        assertEquals(3, store.queryEvents(DetectionEventQuery(), limit = 1)!!.unread)

        val changed = store.setAcknowledged(listOf("a", "missing"), acknowledged = true, atMs = 9_000L)

        assertEquals(listOf("a"), changed.map { it.id })
        assertEquals(9_000L, store.eventById("a")!!.acknowledgedAtMs)
        assertEquals(2, store.unreadCount())
        assertEquals(listOf("a"), store.queryEvents(DetectionEventQuery(acknowledged = true), limit = 50)!!.events.map { it.id })
        assertEquals(listOf("b", "c"), store.queryEvents(DetectionEventQuery(acknowledged = false), limit = 50)!!.events.map { it.id })

        // The mutation flow heard it; the automation feed did not.
        assertEquals(listOf(DetectionEventMutation.Upsert(store.eventById("a")!!)), mutations.toList())
        assertTrue(automationFeed.isEmpty())

        // Un-acking clears the stamp; re-acking an acked event changes nothing.
        assertEquals(1, store.setAcknowledged(listOf("a"), acknowledged = false).size)
        assertNull(store.eventById("a")!!.acknowledgedAtMs)
        store.setAcknowledged(listOf("a"), acknowledged = true, atMs = 1L)
        assertEquals(0, store.setAcknowledged(listOf("a"), acknowledged = true, atMs = 2L).size)
        assertEquals(1L, store.eventById("a")!!.acknowledgedAtMs)
    }

    @Test
    fun `acknowledgeMatching resolves the filter server-side`() {
        seed()

        val changed = store.acknowledgeMatching(
            DetectionEventQuery(type = "motion", acknowledged = false),
            acknowledged = true,
            atMs = 7_000L,
        )

        assertEquals(setOf("a", "b"), changed.map { it.id }.toSet())
        assertEquals(1, store.unreadCount())
        assertEquals(7_000L, store.eventById("b")!!.acknowledgedAtMs)
    }

    @Test
    fun `delete removes rows only and publishes the tombstone`() {
        seed()

        val removed = store.deleteEvents(listOf("b", "missing"))

        assertEquals(listOf("b"), removed)
        assertNull(store.eventById("b"))
        assertEquals(2, store.allEvents().size)
        assertEquals(listOf(DetectionEventMutation.Deleted(listOf("b"))), mutations.toList())
        assertTrue(automationFeed.isEmpty())

        // No-op deletes publish nothing.
        mutations.clear()
        assertEquals(emptyList<String>(), store.deleteEvents(listOf("missing")))
        assertTrue(mutations.isEmpty())
    }

    @Test
    fun `clear publishes the cleared mutation`() {
        seed()

        store.clear()

        assertEquals(listOf(DetectionEventMutation.Cleared), mutations.toList())
        assertEquals(0, store.unreadCount())
        assertEquals(0, store.queryEvents(DetectionEventQuery(), limit = 50)!!.total)
    }
}
