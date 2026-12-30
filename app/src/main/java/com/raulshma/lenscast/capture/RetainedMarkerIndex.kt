package com.raulshma.lenscast.capture

import android.content.Context
import com.raulshma.lenscast.core.AppJson
import com.raulshma.lenscast.core.StreamDefaults
import com.raulshma.lenscast.core.readJsonOrDefault
import com.raulshma.lenscast.core.writeAtomicallyOrWarn
import com.raulshma.lenscast.data.RetentionPolicy
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Types
import java.io.File

/**
 * One compact marker row (issue #50): the facts the day timeline needs —
 * when it fired, what kind, which labels it carried, and how long its own
 * event ran — with none of the snapshot-heavy payload the event log rows
 * ride around. Keyed by event id in [RetainedMarkerIndex].
 */
@JsonClass(generateAdapter = true)
data class RetainedMarker(
    val id: String,
    val type: String,
    val timestampMs: Long,
    val labels: List<String> = emptyList(),
    /** The event's own span when it has closed; null while open or on kinds without one. */
    val durationMs: Long? = null,
) {
    companion object {
        /** The compact row for [event], taken at record/update time. */
        fun fromEvent(event: DetectionEvent): RetainedMarker = RetainedMarker(
            id = event.id,
            type = event.type,
            timestampMs = event.timestampMs,
            labels = event.labels,
            durationMs = event.durationMs,
        )
    }
}

/**
 * File-backed compact marker index (`filesDir/detection_markers.json`):
 * the retained history behind the recording timeline's markers, kept
 * apart from the snapshot-heavy event log because the log caps at
 * [DetectionEventLogPolicy.MAX_EVENTS] rows across all days — at one
 * event a minute that is about 3 h 20 min of a 24 h timeline. This index
 * keeps its own, much larger bound ([MAX_MARKERS]) of snapshot-free rows,
 * so a busy day stays searchable long after its events aged out of the
 * feed. Resolution against footage is never stored here — the marker
 * resolver recomputes it from the capture history at read time, so media
 * deletion expires a marker's coverage link by itself (the span is gone,
 * the marker reads unresolved) with nothing to unlink.
 *
 * Lifecycle mirrors the log beside it, with one deliberate divergence:
 * explicit deletes and clears apply to both stores, and the shared
 * retention window (the injected days provider) prunes both — but the
 * log's automatic 200-row eviction does NOT evict here. Eviction is the
 * log staying a feed; this index is the retained record, bounded only by
 * [MAX_MARKERS] and retention. [DetectionEventStore] mirrors every
 * record/update into here and reconciles on open (rows the log still
 * holds but the index lacks — written before the index existed, or lost
 * to a crash between the two persists — are re-derived from the log).
 *
 * Writes are atomic (tmp file + rename) under one lock, like the log.
 * Resolved per process through [get]; the constructor stays internal for
 * JVM tests over a temp file.
 */
class RetainedMarkerIndex internal constructor(
    private val file: File,
    /** The live retention window in days (0 = keep forever) — the same provider the event log reads. */
    private val retentionDays: () -> Int = { StreamDefaults.RETENTION_DAYS_DISABLED },
    private val nowMs: () -> Long = System::currentTimeMillis,
) {

    private val lock = Any()

    private val listAdapter = AppJson.moshi.adapter<List<RetainedMarker>>(
        Types.newParameterizedType(List::class.java, RetainedMarker::class.java),
    )

    // Newest first, the log's order: appends lead, the cap drops the tail.
    private var markers: List<RetainedMarker> = load()

    init {
        synchronized(lock) {
            pruneRetentionLocked()
            persistLocked()
        }
    }

    /**
     * Insert or refresh the row for [marker]: a marker recorded at event
     * creation and refreshed when the event closes (labels/duration land
     * then) is one row, keyed by id — a refresh never duplicates it and
     * never moves it (its timestamp is the event's own). Runs the retention
     * sweep too, so the index ages out on the same cadence as the log.
     * Returns the stored row.
     */
    fun upsert(marker: RetainedMarker): RetainedMarker = synchronized(lock) {
        val index = markers.indexOfFirst { it.id == marker.id }
        markers = if (index >= 0) {
            markers.toMutableList().also { it[index] = marker }
        } else {
            (listOf(marker) + markers).take(MAX_MARKERS)
        }
        pruneRetentionLocked()
        persistLocked()
        markers.firstOrNull { it.id == marker.id } ?: marker
    }

    /**
     * Fold [events] in without disturbing rows already held: the restart
     * reconcile — an event the log still holds whose marker is missing
     * (recorded before this index existed, or its mirror write was lost)
     * gains its row; a row already present wins untouched. One persist for
     * the lot, and nothing written when the index already covers the log.
     */
    fun reconcileFrom(events: List<DetectionEvent>) {
        if (events.isEmpty()) return
        synchronized(lock) {
            val held = markers.mapTo(mutableSetOf()) { it.id }
            val missing = events.filter { it.id !in held }
            if (missing.isEmpty()) return
            markers = (markers + missing.map { RetainedMarker.fromEvent(it) })
                .sortedByDescending { it.timestampMs }
                .take(MAX_MARKERS)
            pruneRetentionLocked()
            persistLocked()
        }
    }

    fun delete(ids: Collection<String>) {
        val wanted = ids.toSet()
        if (wanted.isEmpty()) return
        synchronized(lock) {
            if (markers.none { it.id in wanted }) return
            markers = markers.filterNot { it.id in wanted }
            persistLocked()
        }
    }

    fun clear() {
        synchronized(lock) {
            if (markers.isEmpty()) return
            markers = emptyList()
            persistLocked()
        }
    }

    /**
     * The retained markers inside `[fromMs, toMs)`, oldest first — the
     * timeline's order. Covers the whole index, never a feed page.
     */
    fun markersBetween(fromMs: Long, toMs: Long): List<RetainedMarker> = synchronized(lock) {
        markers
            .filter { it.timestampMs >= fromMs && it.timestampMs < toMs }
            .sortedBy { it.timestampMs }
    }

    /** Every retained marker, newest first. */
    fun allMarkers(): List<RetainedMarker> = synchronized(lock) { markers }

    /** Retained marker count. */
    fun count(): Int = synchronized(lock) { markers.size }

    /** Drops window-aged markers; caller holds [lock]. */
    private fun pruneRetentionLocked() {
        val kept = RetentionPolicy.pruneEntries(markers, { it.timestampMs }, nowMs(), retentionDays())
        if (kept != null) markers = kept
    }

    private fun load(): List<RetainedMarker> = file.readJsonOrDefault(
        listAdapter,
        emptyList(),
        warn = "Failed to read retained markers; starting clean",
    )

    private fun persistLocked() {
        file.writeAtomicallyOrWarn(
            listAdapter.toJson(markers),
            warn = "Failed to persist retained markers",
        )
    }

    companion object {
        private const val FILE_NAME = "detection_markers.json"

        /**
         * The index's own bound: snapshot-free rows are a few hundred bytes
         * each, so 5,000 rows (about 3.4 days at the one-event-a-minute
         * busy-day rate the 200-row log covers for 3 h 20 min) stay a small
         * file while reaching across a weekend of busy days. Past the cap
         * the oldest rows drop — the one automatic eviction this store
         * admits, and the sessions route surfaces it as truncated history
         * rather than pretending the day is complete.
         */
        const val MAX_MARKERS = 5_000

        @Volatile
        private var instance: RetainedMarkerIndex? = null

        /** The process's one index — the mirror writer (the event store) and the sessions reader must share it. */
        fun get(
            context: Context,
            retentionDays: () -> Int = { StreamDefaults.RETENTION_DAYS_DISABLED },
        ): RetainedMarkerIndex =
            instance ?: synchronized(this) {
                instance ?: RetainedMarkerIndex(
                    File(context.applicationContext.filesDir, FILE_NAME),
                    retentionDays,
                ).also { instance = it }
            }
    }
}
