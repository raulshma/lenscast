package com.raulshma.lenscast.capture

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/**
 * The event log's mirror into the compact retained marker index
 * (issue #50): a recorded event lands as a marker row, its closing update
 * refreshes that row, and explicit deletes/clears remove rows from both
 * stores — while the log's automatic 200-row eviction deliberately does
 * NOT reach the index, which is the divergence the day timeline exists
 * for. Robolectric like the sibling store suites; the log is built
 * directly (internal constructor) over temp files with a real index, so
 * the process singleton other suites share cannot leak into the mirror.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DetectionEventMarkerMirrorTest {

    private lateinit var context: Context
    private lateinit var markerIndex: RetainedMarkerIndex
    private lateinit var store: DetectionEventStore

    private fun event(id: String, atMs: Long = 1_000_000L) = DetectionEvent(
        id = id,
        type = "motion",
        source = "lenscast",
        timestampMs = atMs,
        labels = listOf("person"),
    )

    @Before
    fun setUp() {
        // Direct construction (the internal constructor, like the stats
        // store's) rather than the process singleton: the singleton's
        // first wiring wins for the whole sandbox, and sibling suites
        // legitimately build it without a marker index.
        context = RuntimeEnvironment.getApplication()
        val dir = File(context.cacheDir, "marker-mirror-${System.nanoTime()}").apply { mkdirs() }
        markerIndex = RetainedMarkerIndex(File(dir, "detection_markers.json"))
        store = DetectionEventStore(
            file = File(dir, "detection_events.json"),
            statsStore = DetectionStatsStore(File(dir, "detection_stats.json")),
            markerIndex = markerIndex,
        )
    }

    @Test
    fun `a recorded event lands in the index, and its closing update refreshes the row`() {
        store.record(event("e1"))
        assertEquals(listOf("e1"), markerIndex.allMarkers().map { it.id })
        assertEquals(null, markerIndex.allMarkers().single().durationMs)

        store.updateEvent("e1") { it.copy(labels = listOf("person", "dog"), durationMs = 45_000L) }

        val row = markerIndex.allMarkers().single()
        assertEquals(listOf("person", "dog"), row.labels)
        assertEquals(45_000L, row.durationMs)
    }

    @Test
    fun `explicit delete and clear remove markers with their events`() {
        store.record(event("e1"))
        store.record(event("e2", atMs = 2_000_000L))

        store.deleteEvents(listOf("e1"))
        assertEquals(listOf("e2"), markerIndex.allMarkers().map { it.id })

        store.clear()
        assertEquals(0, markerIndex.count())
    }

    @Test
    fun `the log's automatic cap eviction keeps the marker`() {
        // One past the log's cap: the oldest event leaves the log but its
        // compact marker stays retained for the timeline.
        val total = DetectionEventLogPolicy.MAX_EVENTS + 1
        for (i in 0 until total) {
            store.record(event("cap-$i", atMs = 1_000_000L + i))
        }

        assertEquals(DetectionEventLogPolicy.MAX_EVENTS, store.allEvents().size)
        assertTrue(store.allEvents().none { it.id == "cap-0" })
        assertEquals(total, markerIndex.count())
        assertTrue(markerIndex.allMarkers().any { it.id == "cap-0" })
    }
}
