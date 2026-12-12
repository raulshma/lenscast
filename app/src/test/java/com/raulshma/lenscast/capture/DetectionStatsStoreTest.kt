package com.raulshma.lenscast.capture

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * The lifetime statistics' file-backed half: what the log's seed, a recorded
 * event, a reset and the retention window leave on disk, and what the next
 * open reads back. The counts themselves and the housekeeping arithmetic are
 * [DetectionStatsPolicyTest]'s; this pins the store's own rules — seed once,
 * never re-seed a reset, outlive the log's cap, age out on the window.
 */
class DetectionStatsStoreTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val now = 1_789_041_600_000L // 2026-09-10T12:00:00Z
    private val day = DetectionStatsPolicy.DAY_MS

    private fun file(): File = File(temp.newFolder(), "detection_stats.json")

    private fun store(file: File, retentionDays: Int = 0) =
        DetectionStatsStore(file, retentionDays = { retentionDays }, nowMs = { now })

    private fun event(id: String, type: String = "motion", atMs: Long = now) = DetectionEvent(
        id = id,
        type = type,
        source = "lenscast",
        timestampMs = atMs,
        zones = listOf("Porch"),
        labels = listOf("person"),
    )

    /** Everything the snapshot counts, both tiers: hours exact, then the days. */
    private fun total(snapshot: DetectionStatsSnapshot): Int =
        snapshot.hours.values.sumOf { it.total } + snapshot.days.values.sumOf { it.total }

    @Test
    fun `a store with no file starts empty, and counts from the first recorded event`() {
        val file = file()
        val store = store(file)

        assertEquals(DetectionStatsSnapshot(), store.snapshot())
        store.record(event("a"))
        store.record(event("b", type = "sound"))
        store.record(event("c"))

        val snapshot = store.snapshot()
        assertEquals(listOf("2026-09-10T12"), snapshot.hours.keys.toList())
        assertEquals(mapOf("motion" to 2, "sound" to 1), snapshot.hours.getValue("2026-09-10T12").types)
        // Persisted by the record itself: the next open reads the same counts.
        assertEquals(snapshot, store(file).snapshot())
    }

    @Test
    fun `the seed counts the log once, and a restored store is never seeded again`() {
        val file = file()
        val log = listOf(event("a"), event("b", type = "sound"), event("c", atMs = now - day))
        store(file).seed(log)

        // The reopened store owns its counts: a second seed — a later open of
        // a log that still holds the same events — must not double them.
        val reopened = store(file)
        assertEquals(3, total(reopened.snapshot()))
        reopened.seed(log + event("d"))
        assertEquals(3, total(reopened.snapshot()))
    }

    @Test
    fun `a reset empties the counts, survives a reopen, and is never re-seeded`() {
        val file = file()
        val log = listOf(event("a"), event("b", type = "sound"), event("c"))
        val store = store(file)
        store.seed(log)
        assertEquals(3, total(store.snapshot()))

        store.reset()
        assertEquals(DetectionStatsSnapshot(), store.snapshot())

        // The log still holds its events; the statistics stay reset.
        val reopened = store(file)
        reopened.seed(log)
        assertEquals(0, total(reopened.snapshot()))
        // And counting resumes from zero.
        reopened.record(event("d"))
        assertEquals(1, total(store(file).snapshot()))
    }

    @Test
    fun `a file that cannot be read is seeded from the log`() {
        val file = file()
        file.writeText("{\"hours\": [not json")

        val store = store(file)
        store.seed(listOf(event("a"), event("b")))

        assertEquals(2, total(store.snapshot()))
        assertEquals(2, total(store(file).snapshot()))
    }

    @Test
    fun `the statistics outlive the log's cap`() {
        // More events than the log can hold — the log drops its oldest past
        // DetectionEventLogPolicy.MAX_EVENTS, the statistics keep every one.
        val count = DetectionEventLogPolicy.MAX_EVENTS + 50
        val log = (1..count).map { event("evt-$it", atMs = now - it * 60_000L) }
        val file = file()

        store(file).seed(log)

        val stats = DetectionStatsPolicy.build(store(file).snapshot(), now)
        assertEquals(count, stats.totalEvents)
        assertEquals(mapOf("motion" to count), stats.allTime)
        assertEquals(listOf("Porch" to count), stats.topZones)
    }

    @Test
    fun `hours past the tier fold onto their day, and stay in the lifetime totals`() {
        val file = file()
        val store = store(file)

        store.record(event("now"))
        store.record(event("old", type = "tamper", atMs = now - 10 * day))
        store.record(event("older", type = "tamper", atMs = now - 10 * day - 3_600_000L))

        val snapshot = store.snapshot()
        assertEquals(listOf("2026-09-10T12"), snapshot.hours.keys.toList())
        assertEquals(listOf("2026-08-31"), snapshot.days.keys.toList())
        assertEquals(mapOf("tamper" to 2), snapshot.days.getValue("2026-08-31").types)
        // Folded counts read back exactly as they were written.
        assertEquals(snapshot, store(file).snapshot())
        assertEquals(3, DetectionStatsPolicy.build(store(file).snapshot(), now).totalEvents)
    }

    @Test
    fun `the retention window ages counts out of both tiers, on the seed and on every event`() {
        val file = file()
        val log = listOf(
            event("fresh"),
            event("yesterday", atMs = now - day),
            event("aged-out", type = "sound", atMs = now - 4 * day),
            event("long-gone", type = "tamper", atMs = now - 30 * day),
        )

        val store = store(file, retentionDays = 3)
        store.seed(log)
        assertEquals(mapOf("motion" to 2), DetectionStatsPolicy.build(store.snapshot(), now).allTime)

        // A late count lands in an hour the window already dropped: it folds
        // and leaves again in the same pass.
        store.record(event("late", type = "sound", atMs = now - 4 * day))
        assertEquals(mapOf("motion" to 2), DetectionStatsPolicy.build(store.snapshot(), now).allTime)
        assertEquals(mapOf("motion" to 2), DetectionStatsPolicy.build(store(file, retentionDays = 3).snapshot(), now).allTime)
    }

    @Test
    fun `a wider window keeps what a narrower one would have dropped, and vice versa`() {
        val file = file()
        val log = listOf(event("fresh"), event("ten-days", type = "sound", atMs = now - 10 * day))
        store(file).seed(log)
        assertEquals(2, total(store(file).snapshot()))

        // Narrowing the window prunes on the next open.
        val narrowed = store(file, retentionDays = 3)
        assertEquals(1, total(narrowed.snapshot()))
        // The next write carries the pruned state to the file: widening the
        // window again does not bring the dropped counts back.
        narrowed.record(event("another"))
        assertEquals(2, total(store(file).snapshot()))
    }
}
