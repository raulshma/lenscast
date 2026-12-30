package com.raulshma.lenscast.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * The compact retained marker index's own rules (issue #50): keyed upserts
 * (record at creation, refresh at close — one row), the restart reconcile
 * from the log, explicit delete/clear, the shared retention window, the
 * storage bound, and a persistence round-trip across instances the way a
 * process restart reads it. The mirror wiring from [DetectionEventStore]
 * is pinned separately in DetectionEventMarkerMirrorTest; the log's
 * 200-row cap divergence lives there too.
 */
class RetainedMarkerIndexTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val now = 10_000_000_000L
    private val dayMs = 86_400_000L

    private fun file(): File = File(temp.newFolder(), "detection_markers.json")

    private fun index(file: File, retentionDays: Int = 0, atMs: Long = now) =
        RetainedMarkerIndex(file, retentionDays = { retentionDays }, nowMs = { atMs })

    private fun marker(id: String, atMs: Long = now, labels: List<String> = listOf("person"), durationMs: Long? = null) =
        RetainedMarker(id = id, type = "motion", timestampMs = atMs, labels = labels, durationMs = durationMs)

    private fun event(id: String, atMs: Long = now) = DetectionEvent(
        id = id,
        type = "motion",
        source = "test",
        timestampMs = atMs,
        labels = listOf("dog"),
        durationMs = 12_000L,
    )

    @Test
    fun `upsert inserts then refreshes the same row by id as the event closes`() {
        val index = index(file())
        index.upsert(marker("e1", durationMs = null))
        index.upsert(marker("e1", labels = listOf("person", "dog"), durationMs = 45_000L))

        val markers = index.allMarkers()
        assertEquals(1, markers.size)
        assertEquals(listOf("person", "dog"), markers.single().labels)
        assertEquals(45_000L, markers.single().durationMs)
    }

    @Test
    fun `rows persist across instances like a process restart`() {
        val file = file()
        index(file).upsert(marker("e1", atMs = now - 5_000L))

        val reopened = index(file)
        assertEquals(listOf("e1"), reopened.allMarkers().map { it.id })
    }

    @Test
    fun `markersBetween filters to the half-open window, oldest first`() {
        val index = index(file())
        index.upsert(marker("late", atMs = now + 2_000L))
        index.upsert(marker("early", atMs = now))
        index.upsert(marker("outside", atMs = now + 9_000L))

        val inWindow = index.markersBetween(now, now + 5_000L)
        assertEquals(listOf("early", "late"), inWindow.map { it.id })
    }

    @Test
    fun `the restart reconcile folds in log events the index lacks, without disturbing held rows`() {
        val index = index(file())
        index.upsert(marker("held", labels = listOf("person")))

        index.reconcileFrom(listOf(event("held"), event("missing", atMs = now + 1_000L)))

        val byId = index.allMarkers().associateBy { it.id }
        assertEquals(2, byId.size)
        // The held row wins untouched — reconcile never rewrites what it has.
        assertEquals(listOf("person"), byId.getValue("held").labels)
        assertEquals(listOf("dog"), byId.getValue("missing").labels)
        assertEquals(12_000L, byId.getValue("missing").durationMs)
    }

    @Test
    fun `explicit delete and clear remove rows`() {
        val index = index(file())
        index.upsert(marker("a"))
        index.upsert(marker("b", atMs = now + 1L))

        index.delete(listOf("a", "not-present"))
        assertEquals(listOf("b"), index.allMarkers().map { it.id })

        index.clear()
        assertEquals(0, index.count())
    }

    @Test
    fun `the retention window ages rows out on open and on write`() {
        val file = file()
        val writer = index(file, retentionDays = 7)
        writer.upsert(marker("old", atMs = now - 8 * dayMs))
        writer.upsert(marker("fresh", atMs = now))
        // The aged row left with the write that followed it.
        assertEquals(listOf("fresh"), writer.allMarkers().map { it.id })

        // And a fresh write does not resurrect it on reopen.
        index(file, retentionDays = 7).upsert(marker("newer", atMs = now + 1L))
        assertTrue(index(file, retentionDays = 7).allMarkers().none { it.id == "old" })
    }

    @Test
    fun `the bound drops the oldest rows`() {
        val index = index(file())
        val events = (0..RetainedMarkerIndex.MAX_MARKERS).map { i ->
            event("e$i", atMs = now + i.toLong())
        }
        index.reconcileFrom(events)

        assertEquals(RetainedMarkerIndex.MAX_MARKERS, index.count())
        val ids = index.allMarkers().map { it.id }
        assertTrue("e0" !in ids)
        assertTrue("e${RetainedMarkerIndex.MAX_MARKERS}" in ids)
    }
}
