package com.raulshma.lenscast.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The statistics' pure decisions, over snapshots rather than event lists:
 * where an event lands, how the housekeeping folds and prunes, and how a
 * snapshot reads back into the response's windows, series and top lists.
 */
class DetectionStatsPolicyTest {

    private fun event(type: String, timestampMs: Long, zones: List<String> = emptyList(), labels: List<String> = emptyList()) =
        DetectionEvent(id = "$type-$timestampMs", type = type, source = "lenscast", timestampMs = timestampMs, zones = zones, labels = labels)

    /** The snapshot a store would hold after recording [events] — no housekeeping. */
    private fun snapshotOf(vararg events: DetectionEvent): DetectionStatsSnapshot =
        events.fold(DetectionStatsSnapshot()) { counts, e -> DetectionStatsPolicy.record(counts, e) }

    private val hour = DetectionStatsPolicy.HOUR_MS
    private val day = DetectionStatsPolicy.DAY_MS

    // ── record ──

    @Test
    fun `record counts an event into its clock hour, once per type, zone and label`() {
        val at = 1_788_825_600_000L + 30 * 60 * 1000L // 2026-09-08T00:30:00Z
        val snapshot = snapshotOf(
            event("motion", at, zones = listOf("Porch", "Driveway"), labels = listOf("person")),
            event("motion", at + 20 * 60 * 1000L, zones = listOf("Porch"), labels = listOf("person", "dog")),
            event("sound", at + hour, zones = listOf("Porch"), labels = listOf("person")),
        )

        assertEquals(listOf("2026-09-08T00", "2026-09-08T01"), snapshot.hours.keys.toList())
        // Same-hour events share a bucket; a multi-zone event counts on both.
        assertEquals(DetectionStatsCounts(types = mapOf("motion" to 2), zones = mapOf("Porch" to 2, "Driveway" to 1), labels = mapOf("person" to 2, "dog" to 1)), snapshot.hours.getValue("2026-09-08T00"))
        assertEquals(3, snapshot.hours.values.sumOf { it.total })
    }

    // ── windows ──

    @Test
    fun `windows split at the 24h and 7d boundaries`() {
        val now = 1_788_825_600_000L // 2026-09-08T00:00:00Z (a UTC midnight)
        val snapshot = snapshotOf(
            event("motion", now - 1000),
            event("sound", now - 23 * hour),
            event("motion", now - 3 * day),
            event("tamper", now - 10 * day),
        )
        val stats = DetectionStatsPolicy.build(snapshot, now)
        assertEquals(mapOf("motion" to 1, "sound" to 1), stats.last24h)
        assertEquals(mapOf("motion" to 2, "sound" to 1), stats.last7d)
        assertEquals(mapOf("motion" to 2, "sound" to 1, "tamper" to 1), stats.allTime)
        assertEquals(4, stats.totalEvents)
    }

    @Test
    fun `a window covers at least its own length - the boundary hour is whole`() {
        // 2026-09-08T00:30:00Z: the 24 h boundary falls mid-hour. Everything
        // from that hour's start on is inside — an event 23 h 59 min old is
        // never dropped for the boundary's sake — at the price of up to one
        // extra hour at the far edge.
        val now = 1_788_825_600_000L + 30 * 60 * 1000L
        val snapshot = snapshotOf(
            event("motion", now - 24 * hour + 60_000L), // 23 h 59 min old
            event("sound", now - 24 * hour), // 24 h 30 min old: the boundary's own hour, inside
            event("tamper", now - 24 * hour - 31 * 60 * 1000L), // 2026-09-06T23:59Z, 25 h 31 min old: the hour before it, outside
        )
        val stats = DetectionStatsPolicy.build(snapshot, now)
        assertEquals(mapOf("motion" to 1, "sound" to 1), stats.last24h)
        assertEquals(mapOf("motion" to 1, "sound" to 1, "tamper" to 1), stats.last7d)
        assertEquals(mapOf("motion" to 1, "sound" to 1, "tamper" to 1), stats.allTime)
    }

    @Test
    fun `per-day series covers seven UTC days oldest first with zeros`() {
        val now = 1_788_825_600_000L
        val snapshot = snapshotOf(
            event("motion", now),
            event("sound", now - day),
            event("motion", now - day),
        )
        val stats = DetectionStatsPolicy.build(snapshot, now)
        assertEquals(7, stats.perDay.size)
        assertEquals("2026-09-02", stats.perDay.first().first)
        assertEquals("2026-09-08", stats.perDay.last().first)
        assertEquals(2, stats.perDay.last { it.first == "2026-09-07" }.second)
        assertEquals(1, stats.perDay.last { it.first == "2026-09-08" }.second)
        assertEquals(0, stats.perDay.last { it.first == "2026-09-02" }.second)
    }

    @Test
    fun `top zones and labels rank by count then name`() {
        val now = 1_788_825_600_000L
        val snapshot = snapshotOf(
            *(0 until 3).map { event("motion", now - it, zones = listOf("B")) }.toTypedArray(),
            *(0 until 2).map { event("motion", now - 10 - it, zones = listOf("A")) }.toTypedArray(),
            event("motion", now - 20, labels = listOf("person", "car")),
            event("motion", now - 21, labels = listOf("person")),
        )
        val stats = DetectionStatsPolicy.build(snapshot, now)
        assertEquals(listOf("B" to 3, "A" to 2), stats.topZones)
        assertEquals(listOf("person" to 2, "car" to 1), stats.topLabels)
    }

    @Test
    fun `top lists keep five at most`() {
        val now = 1_788_825_600_000L
        val snapshot = snapshotOf(*(1..7).map { event("motion", now - it, zones = listOf("zone-$it")) }.toTypedArray())
        val stats = DetectionStatsPolicy.build(snapshot, now)
        // All tie at one: the five first by name.
        assertEquals(listOf("zone-1", "zone-2", "zone-3", "zone-4", "zone-5"), stats.topZones.map { it.first })
    }

    @Test
    fun `empty snapshot yields empty maps and a zeroed series`() {
        val stats = DetectionStatsPolicy.build(DetectionStatsSnapshot(), nowMs = 1_788_825_600_000L)
        assertEquals(emptyMap<String, Int>(), stats.last24h)
        assertEquals(emptyMap<String, Int>(), stats.last7d)
        assertEquals(emptyMap<String, Int>(), stats.allTime)
        assertEquals(0, stats.totalEvents)
        assertEquals(emptyList<Pair<String, Int>>(), stats.topZones)
        assertEquals(7, stats.perDay.size)
        assertEquals(0, stats.perDay.sumOf { it.second })
    }

    // ── housekeeping ──

    @Test
    fun `prune returns null when there is nothing to do`() {
        val now = 1_789_041_600_000L // 2026-09-10T12:00:00Z
        val snapshot = snapshotOf(event("motion", now - 7 * day), event("sound", now))
        assertNull(DetectionStatsPolicy.prune(snapshot, now, retentionDays = 0))
    }

    @Test
    fun `prune folds the hours past the tier onto their day`() {
        val now = 1_789_041_600_000L // 2026-09-10T12:00:00Z; the tier edge is the 2026-09-02T12 hour
        val snapshot = snapshotOf(
            event("motion", now - 7 * day, zones = listOf("Porch")), // recent: stays exact
            event("sound", 1_788_825_600_000L), // 2026-09-08T00:00Z: stays exact
            event("motion", now - 8 * day), // 2026-09-02T12:00Z: the edge hour itself, still exact
            event("tamper", now - 8 * day - hour, zones = listOf("Porch")), // 2026-09-02T11:00Z: folds
            event("sound", now - 8 * day - 2 * hour, labels = listOf("dog")), // 2026-09-02T10:00Z: folds onto the same day
        )

        val pruned = DetectionStatsPolicy.prune(snapshot, now, retentionDays = 0)!!

        assertEquals(listOf("2026-09-02T12", "2026-09-03T12", "2026-09-08T00"), pruned.hours.keys.toList().sorted())
        assertEquals(listOf("2026-09-02"), pruned.days.keys.toList())
        assertEquals(
            DetectionStatsCounts(types = mapOf("tamper" to 1, "sound" to 1), zones = mapOf("Porch" to 1), labels = mapOf("dog" to 1)),
            pruned.days.getValue("2026-09-02"),
        )
        // Idempotent: a second pass over the result has nothing left to do.
        assertNull(DetectionStatsPolicy.prune(pruned, now, retentionDays = 0))
    }

    @Test
    fun `the fold keeps every count - all-time totals and tops take both tiers`() {
        val now = 1_789_041_600_000L
        val fresh = snapshotOf(
            event("motion", now, zones = listOf("Porch")),
            event("tamper", now - 10 * day, zones = listOf("Porch")),
            event("tamper", now - 10 * day - hour, labels = listOf("dog")),
        )
        val folded = DetectionStatsPolicy.prune(fresh, now, retentionDays = 0)!!

        val stats = DetectionStatsPolicy.build(folded, now)
        assertEquals(mapOf("motion" to 1, "tamper" to 2), stats.allTime)
        assertEquals(3, stats.totalEvents)
        assertEquals(listOf("Porch" to 2), stats.topZones)
        assertEquals(listOf("dog" to 1), stats.topLabels)
        // Only the exact tier feeds the windows and the series.
        assertEquals(mapOf("motion" to 1), stats.last7d)
        assertEquals(mapOf("motion" to 1), stats.last24h)
    }

    @Test
    fun `prune drops what a retention window shorter than the tier aged out`() {
        val now = 1_789_041_600_000L
        val snapshot = DetectionStatsSnapshot(
            hours = snapshotOf(
                event("motion", now - 2 * day),
                event("motion", now - 3 * day), // 2026-09-07T12:00Z: the cutoff hour itself stays
                event("sound", now - 3 * day - hour), // 2026-09-07T11:00Z: aged out
            ).hours,
            // A day left over from a wider window.
            days = mapOf("2026-09-01" to DetectionStatsCounts(types = mapOf("tamper" to 9))),
        )

        val pruned = DetectionStatsPolicy.prune(snapshot, now, retentionDays = 3)!!

        assertEquals(listOf("2026-09-08T12", "2026-09-07T12"), pruned.hours.keys.toList())
        assertEquals(mapOf("motion" to 2), pruned.hours.values.fold(DetectionStatsCounts()) { acc, counts -> acc.plus(counts) }.types)
        assertEquals(emptyMap<String, DetectionStatsCounts>(), pruned.days)
    }

    @Test
    fun `prune folds under a retention window wider than the tier and ages the days out`() {
        val now = 1_789_041_600_000L
        val snapshot = snapshotOf(
            event("motion", now),
            event("sound", now - 10 * day), // folds, and stays: 10 days is inside the window
            event("tamper", now - 31 * day), // folds, and drops: outside the window
        )
        val pruned = DetectionStatsPolicy.prune(snapshot, now, retentionDays = 30)!!
        assertEquals(listOf("2026-09-10T12"), pruned.hours.keys.toList())
        assertEquals(listOf("2026-08-31"), pruned.days.keys.toList())
        assertEquals(mapOf("sound" to 1), pruned.days.getValue("2026-08-31").types)
    }

    // ── keys ──

    @Test
    fun `hour and day keys are zero-padded UTC text that orders chronologically`() {
        val sep8 = 1_788_825_600_000L // 2026-09-08T00:00:00Z
        assertEquals("2026-09-08T00", DetectionStatsPolicy.hourKeyOf(sep8))
        assertEquals("2026-09-08", DetectionStatsPolicy.dayKeyOf(sep8))
        val jan1 = sep8 + 115 * 24 * hour // 2027-01-01T00:00:00Z
        assertEquals("2027-01-01T00", DetectionStatsPolicy.hourKeyOf(jan1))
        assertEquals("2027-01-01", DetectionStatsPolicy.dayKeyOf(jan1))
        // Across days and across years, a plain string sort is the timeline.
        val keys = listOf(
            DetectionStatsPolicy.hourKeyOf(sep8 + 9 * hour),
            DetectionStatsPolicy.hourKeyOf(jan1),
            DetectionStatsPolicy.hourKeyOf(sep8),
            DetectionStatsPolicy.hourKeyOf(sep8 + 10 * hour),
        )
        assertEquals(listOf("2026-09-08T00", "2026-09-08T09", "2026-09-08T10", "2027-01-01T00"), keys.sorted())
    }
}
