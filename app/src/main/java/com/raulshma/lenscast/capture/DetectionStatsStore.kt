package com.raulshma.lenscast.capture

import android.content.Context
import android.util.Log
import com.raulshma.lenscast.core.AppJson
import com.raulshma.lenscast.core.StreamDefaults
import com.raulshma.lenscast.core.writeAtomicallyOrWarn
import com.squareup.moshi.JsonClass
import java.io.File

/** The counts of one bucket — an hour or a day — of the detection statistics. */
@JsonClass(generateAdapter = true)
data class DetectionStatsCounts(
    /** Events per wire-name type ("motion", "sound", "tamper"). */
    val types: Map<String, Int> = emptyMap(),
    /** One per zone an event names: a two-zone event counts on both. */
    val zones: Map<String, Int> = emptyMap(),
    /** One per ML class label an event carries: a two-label event counts on both. */
    val labels: Map<String, Int> = emptyMap(),
) {
    /** The events in the bucket. The zone and label counts add up to more. */
    val total: Int get() = types.values.sum()

    /** [this] with [event] counted. */
    fun plus(event: DetectionEvent): DetectionStatsCounts = DetectionStatsCounts(
        types = types.withOne(event.type),
        zones = event.zones.fold(zones) { counts, zone -> counts.withOne(zone) },
        labels = event.labels.fold(labels) { counts, label -> counts.withOne(label) },
    )

    /** [this] with every count of [other] added — the fold, and the all-time merge. */
    fun plus(other: DetectionStatsCounts): DetectionStatsCounts = DetectionStatsCounts(
        types = types.withAll(other.types),
        zones = zones.withAll(other.zones),
        labels = labels.withAll(other.labels),
    )

    private fun Map<String, Int>.withOne(key: String): Map<String, Int> = this + (key to ((this[key] ?: 0) + 1))

    private fun Map<String, Int>.withAll(other: Map<String, Int>): Map<String, Int> =
        if (other.isEmpty()) {
            this
        } else {
            other.entries.fold(this) { counts, (key, value) -> counts + (key to ((counts[key] ?: 0) + value)) }
        }
}

/**
 * The detection statistics as they persist: two tiers of
 * [DetectionStatsCounts]. The hour tier keeps the last
 * [DetectionStatsPolicy.HOUR_TIER_DAYS] days exact per UTC clock hour, for
 * the rolling windows and the seven-day series; the day tier keeps one
 * bucket per UTC day for everything older, for the all-time totals. The
 * event log it sums stops at its cap; this does not. Serialized through App
 * Json into `filesDir/detection_stats.json`.
 */
@JsonClass(generateAdapter = true)
data class DetectionStatsSnapshot(
    /** UTC clock hour ("yyyy-MM-dd'T'HH") → its counts. */
    val hours: Map<String, DetectionStatsCounts> = emptyMap(),
    /** UTC day ("yyyy-MM-dd") → its counts. */
    val days: Map<String, DetectionStatsCounts> = emptyMap(),
)

/**
 * File-backed, lifetime detection statistics: what GET /api/detection/stats
 * reads. The event log caps at [DetectionEventLogPolicy.MAX_EVENTS] entries
 * and ages out besides, so an aggregate taken over it could only ever report
 * the newest of it (issue #42: the statistics stopped at one page). This
 * store counts every event the log records, for as long as the operator
 * keeps them.
 *
 * Resolved per process through [get]. [DetectionEventStore] owns the
 * connection: it counts each recorded event in through [record], and hands a
 * store with no file of its own the events it still holds on open
 * ([seed]). Writes are atomic (tmp file + rename), so a crash mid-write
 * never corrupts the counts. Two rules run on open and after every event,
 * through [DetectionStatsPolicy.prune]: hours past the hour tier fold into
 * the day tier, and the retention window (the injected days provider, 0 =
 * keep forever) empties both.
 */
class DetectionStatsStore internal constructor(
    private val file: File,
    /** The live statistics-retention window in days (0 = keep forever). */
    private val retentionDays: () -> Int = { StreamDefaults.RETENTION_DAYS_DISABLED },
    private val nowMs: () -> Long = System::currentTimeMillis,
) {

    private val lock = Any()

    private val adapter by lazy { AppJson.moshi.adapter(DetectionStatsSnapshot::class.java) }

    /** Guarded by [lock]. */
    private var snapshot = DetectionStatsSnapshot()

    /**
     * Whether [snapshot] is the store's own, read back from its file. False
     * on a first open, while [seed] still owes the starting counts — and
     * never again once they land: a reset writes the empty file, so no later
     * open reads as a first one and counts the log again.
     */
    private var restored = false

    init {
        synchronized(lock) {
            readLocked()?.let {
                snapshot = it
                restored = true
            }
            snapshot = DetectionStatsPolicy.prune(snapshot, nowMs(), retentionDays()) ?: snapshot
        }
    }

    /**
     * The starting counts: every event of [events] — the log, as it stands
     * when its store opens — into a store that has none of its own. A
     * restored store keeps its lifetime counts instead: seeding it again
     * would count the log's events a second time.
     */
    fun seed(events: List<DetectionEvent>) {
        synchronized(lock) {
            if (restored) return
            snapshot = events.fold(snapshot) { counts, event -> DetectionStatsPolicy.record(counts, event) }
            restored = true
            snapshot = DetectionStatsPolicy.prune(snapshot, nowMs(), retentionDays()) ?: snapshot
            persistLocked()
        }
    }

    /** Counts [event], keeps the tiers in shape, persists. */
    fun record(event: DetectionEvent) {
        synchronized(lock) {
            snapshot = DetectionStatsPolicy.record(snapshot, event)
            snapshot = DetectionStatsPolicy.prune(snapshot, nowMs(), retentionDays()) ?: snapshot
            persistLocked()
        }
    }

    /** The counts as they stand; the aggregation over them is [DetectionStatsPolicy]'s. */
    fun snapshot(): DetectionStatsSnapshot = synchronized(lock) { snapshot }

    /** Empties both tiers — the operator's reset. The event log is not touched. */
    fun reset() {
        synchronized(lock) {
            snapshot = DetectionStatsSnapshot()
            persistLocked()
        }
    }

    /** Caller holds [lock]. Null when there is no file yet, or its JSON does not parse. */
    private fun readLocked(): DetectionStatsSnapshot? = try {
        if (!file.exists()) null else adapter.fromJson(file.readText())
    } catch (e: Exception) {
        Log.w(TAG, "Failed to read detection statistics; starting from the event log", e)
        null
    }

    /** Caller holds [lock]. */
    private fun persistLocked() {
        // Losing the persisted copy only costs the statistics, never an event.
        file.writeAtomicallyOrWarn(
            adapter.toJson(snapshot),
            warn = "Failed to persist detection statistics",
        )
    }

    companion object {
        private const val FILE_NAME = "detection_stats.json"
        private const val TAG = "DetectionStatsStore"

        @Volatile
        private var instance: DetectionStatsStore? = null

        fun get(context: Context, retentionDays: () -> Int = { StreamDefaults.RETENTION_DAYS_DISABLED }): DetectionStatsStore =
            instance ?: synchronized(this) {
                instance ?: DetectionStatsStore(
                    File(context.applicationContext.filesDir, FILE_NAME),
                    retentionDays,
                ).also { instance = it }
            }
    }
}
