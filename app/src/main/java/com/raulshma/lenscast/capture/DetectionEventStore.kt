package com.raulshma.lenscast.capture

import android.content.Context
import android.util.Log
import com.raulshma.lenscast.core.AppJson
import com.raulshma.lenscast.core.StreamDefaults
import com.raulshma.lenscast.core.readJsonOrDefault
import com.raulshma.lenscast.core.writeAtomicallyOrWarn
import com.raulshma.lenscast.data.RetentionPolicy
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Types
import java.io.File
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow

/** One clip of an event: a segment of the recording a motion session ran. */
@JsonClass(generateAdapter = true)
data class DetectionEventClip(
    /** MediaStore numeric id of the clip, once its recording finalized. */
    val clipMediaId: Long,
    /** File name of the clip. */
    val clipFileName: String,
)

/**
 * One persisted detection event: what fired, when, the snapshot at trigger
 * time, the actions the coordinator dispatched, and — for a motion event that
 * triggered a bounded recording — the resulting clip reference once the
 * recording finalized. A motion session's clip follows the motion in
 * segments, and each one is listed in [DetectionEvent.clips]; the two
 * original clip fields keep naming the first, for readers that predate the
 * list. An event that auto-captured a photo links it the same way, once it
 * saves ([DetectionEvent.photoId]). Serialized through App Json into
 * `filesDir/detection_events.json`, newest first, capped by
 * [DetectionEventLogPolicy].
 */
@JsonClass(generateAdapter = true)
data class DetectionEvent(
    val id: String,
    val type: String,
    val source: String,
    val timestampMs: Long,
    /**
     * The snapshot at trigger time, base64 JPEG: the stream's retained frame,
     * or — on an event the stream had no frame for — the event's own photo,
     * once it saved. Null on both counts, and on events logged without one.
     */
    val snapshotJpegBase64: String? = null,
    val dispatchedActions: List<String> = emptyList(),
    /** Labels of the motion zones that fired; empty for whole-frame or non-motion events. */
    val zones: List<String> = emptyList(),
    /**
     * ML class labels (person, dog, car...) the object-detection gate attached
     * to this motion event; empty when the gate is off, unavailable, or the
     * event was not motion-gated.
     */
    val labels: List<String> = emptyList(),
    /** MediaStore numeric id of the motion clip, once the bounded recording finalized; null until (or unless) linked. */
    val clipMediaId: Long? = null,
    /** File name of the motion clip, linked together with [clipMediaId]. */
    val clipFileName: String? = null,
    /** Every clip of the event, oldest first; empty until they finalize — and on events recorded before the list existed. */
    val clips: List<DetectionEventClip> = emptyList(),
    /**
     * The photo an event's auto-capture saved, once it saved: the id of its
     * gallery entry — the gallery's own id space, which `/api/media` and the
     * gallery page both resolve directly, unlike [clipMediaId]'s MediaStore
     * number — and its file name, linked together. Null until it saved, and
     * on events that took no photo or were recorded before the link existed.
     */
    val photoId: String? = null,
    /** File name of the event's photo, linked together with [photoId]. */
    val photoFileName: String? = null,
    /**
     * Motion diagnostics, for motion events only: null on the other kinds, and
     * on events recorded before them existed. [changedCells] and [threshold]
     * are the detector's verdict at the trigger — the cells that changed
     * inside the zones, and the luma distance a cell had to move to count.
     * [durationMs] (first motion to last) and [peakChangedCells] (the most it
     * showed at once) describe the whole session, and land when it closes.
     */
    val changedCells: Int? = null,
    val threshold: Float? = null,
    val durationMs: Long? = null,
    val peakChangedCells: Int? = null,
    /**
     * How the ML gate ruled on the event: `passed` (an allowed class seen),
     * `no_verdict` (no model, a failed inference, or no frame), or `off`.
     * [gateReason] says which frame passed, or why there was no verdict, and
     * [labelScores] the score each label was seen at. Null on the other kinds.
     */
    val gateOutcome: String? = null,
    val gateReason: String? = null,
    val labelScores: Map<String, Float>? = null,
) {

    /**
     * The event with [clip] listed — once per clip. The first one also fills
     * the two original fields, and listing a clip claims the `recording`
     * action: that claim is the linkage's, never the recording start's, so
     * an event reads "Recorded" only once a clip actually finalized and
     * linked to it (issue #30). An event that already carries the action
     * (recorded before this rule, or a later segment linking) keeps its
     * list untouched.
     */
    fun withClip(clip: DetectionEventClip): DetectionEvent {
        if (clips.any { it.clipMediaId == clip.clipMediaId }) return this
        val recordingAction = DetectionEventAction.RECORDING.wireName
        return copy(
            clips = clips + clip,
            clipMediaId = clipMediaId ?: clip.clipMediaId,
            clipFileName = clipFileName ?: clip.clipFileName,
            dispatchedActions = if (recordingAction in dispatchedActions) {
                dispatchedActions
            } else {
                dispatchedActions + recordingAction
            },
        )
    }

    /**
     * Every clip of the event. The two original fields name the first one, so
     * on an event recorded before the list existed they stand in for it.
     */
    fun everyClip(): List<DetectionEventClip> {
        val id = clipMediaId ?: return clips
        val name = clipFileName ?: return clips
        val first = DetectionEventClip(id, name)
        return if (clips.any { it.clipMediaId == id }) clips else clips + first
    }

    /**
     * The event with the photo taken for it linked: its gallery entry [id]
     * and file name together, the way the clip fields pair. A photo already
     * linked stands — one event, one photo.
     */
    fun withPhoto(id: String, fileName: String): DetectionEvent {
        if (photoId != null) return this
        return copy(photoId = id, photoFileName = fileName)
    }

    /**
     * The event with its photo link dropped as a pair — id and file name
     * together, as they were linked. The picture the photo stood in for
     * stays: once backfilled, the snapshot is the event's own.
     */
    fun withoutPhoto(): DetectionEvent = copy(photoId = null, photoFileName = null)

    /**
     * The event with [snapshotJpegBase64] — its photo, read back and
     * downscaled — standing in for a snapshot it has none of. A snapshot the
     * event already has is kept: that one is the picture at the trigger,
     * stamps included.
     */
    fun withSnapshotIfMissing(snapshotJpegBase64: String?): DetectionEvent {
        if (this.snapshotJpegBase64 != null || snapshotJpegBase64 == null) return this
        return copy(snapshotJpegBase64 = snapshotJpegBase64)
    }

    companion object {
        /**
         * The MediaStore numeric id behind a content URI (`.../media/<id>`),
         * or null for non-content paths and non-numeric tails — the pure half
         * of the event→clip linkage the coordinator performs.
         */
        fun clipMediaIdFromContentUri(filePath: String?): Long? {
            if (filePath == null || !filePath.startsWith("content://")) return null
            return filePath.substringAfterLast('/').toLongOrNull()
        }
    }
}

/**
 * File-backed detection-event log for the Web API event feed, the SSE stream,
 * and the webhook payloads. Resolved per process through [get] — the writer
 * ([DetectionCoordinator]) and the readers (`DetectionEventsWebHandler`,
 * the SSE pump) must share one in-memory list, since every mutation persists
 * the whole log; two instances would fork it. Writes are atomic (tmp file +
 * rename, via [com.raulshma.lenscast.core.writeAtomically]), so a crash
 * mid-write never corrupts the log.
 *
 * Two live surfaces ride every mutation: the retention sweep
 * ([RetentionPolicy] over the injected days provider — consulted on open and
 * after each append) and the [eventsFlow] hot stream (drop-oldest, no
 * replay) the SSE endpoint tails.
 *
 * The log is bounded — [DetectionEventLogPolicy.MAX_EVENTS] entries and the
 * retention window — so it is a feed, not a history. Whatever must see
 * everything reads [allEvents] for what is still retained, or, for the
 * statistics, the [DetectionStatsStore] this log counts every recorded
 * event into.
 */
class DetectionEventStore private constructor(
    private val file: File,
    /** Counts every recorded event, for as long as it is kept; seeded from this log on open. */
    private val statsStore: DetectionStatsStore,
    /** The live event-retention window in days (0 = keep forever). */
    private val retentionDays: () -> Int = { StreamDefaults.RETENTION_DAYS_DISABLED },
    private val nowMs: () -> Long = System::currentTimeMillis,
) {

    private val lock = Any()

    // Declared before [events]: load() runs in the events initializer, and a
    // `by lazy` here would still be null at that point (declaration-order init).
    private val listAdapter = AppJson.moshi.adapter<List<DetectionEvent>>(
        Types.newParameterizedType(List::class.java, DetectionEvent::class.java),
    )

    private var events: List<DetectionEvent> = load()

    private val _eventsFlow = MutableSharedFlow<DetectionEvent>(
        replay = 0,
        extraBufferCapacity = SSE_BUFFER_CAPACITY,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    /** Every recorded or updated event, live. No replay: SSE clients read the backlog through [events]. */
    val eventsFlow: SharedFlow<DetectionEvent> = _eventsFlow

    /**
     * Updates that arrived before their event, by id: applied when the event
     * is recorded. The log write comes last in an event's dispatch — after
     * the alert fan-out, which a retrying webhook can hold for longer than a
     * motion session lasts — so the session's closing facts, and even a
     * short clip's link, would otherwise land on an event that is not there
     * yet and be lost.
     */
    private val parked = LinkedHashMap<String, MutableList<(DetectionEvent) -> DetectionEvent>>()

    init {
        // The open-time sweep: entries the window already aged out never
        // reach the feed.
        synchronized(lock) {
            val kept = RetentionPolicy.pruneEntries(events, { it.timestampMs }, nowMs(), retentionDays())
            if (kept != null) {
                events = kept
                persistLocked()
            }
        }
        // The statistics count what this log records. A store that predates
        // them — or lost their file — hands over what it still holds, once;
        // the statistics keep their own when they have any.
        statsStore.seed(allEvents())
    }

    /** Append one event (newest first), evict the oldest past the cap and the window, persist, publish. */
    fun record(event: DetectionEvent) {
        var recorded = event
        synchronized(lock) {
            // Whatever landed for this event while it was on its way.
            parked.remove(event.id)?.forEach { recorded = it(recorded) }
            events = DetectionEventLogPolicy.append(events, recorded)
            pruneRetentionLocked()
            persistLocked()
        }
        _eventsFlow.tryEmit(recorded)
        // Last, and best-effort: the event is persisted and published by now,
        // and the statistics are only its tally — a failed count must not
        // turn a dispatched event into a failed one.
        runCatching { statsStore.record(recorded) }
            .onFailure { Log.w(TAG, "Failed to count a detection event in the statistics", it) }
    }

    /**
     * The post-event update path (the event→clip linkage, and a motion
     * session's closing facts): applies [transform] to the event with [id]
     * under the lock, persists, and publishes the updated event. An event
     * not recorded yet — its alert fan-out is still running — parks the
     * update for its arrival instead of losing it.
     */
    fun updateEvent(id: String, transform: (DetectionEvent) -> DetectionEvent) {
        var updated: DetectionEvent? = null
        synchronized(lock) {
            val index = events.indexOfFirst { it.id == id }
            if (index >= 0) {
                val newEvent = transform(events[index])
                events = events.toMutableList().also { it[index] = newEvent }
                persistLocked()
                updated = newEvent
            } else {
                // Bounded: an id that never records (the dispatch gave up)
                // must not hold its transforms for the life of the process.
                val waiting = parked[id]
                if (waiting == null) {
                    if (parked.size >= PARKED_MAX) parked.keys.firstOrNull()?.let { parked.remove(it) }
                    parked[id] = mutableListOf(transform)
                } else {
                    waiting.add(transform)
                }
            }
        }
        // Same publish-outside-the-lock shape as [record] — tryEmit never
        // blocks, but the lock should not span the fan-out.
        updated?.let(_eventsFlow::tryEmit)
    }

    /**
     * Drops the photo link of every event whose photo is among [photoIds]:
     * the gallery has removed the photo — by hand, or aged out — and a key
     * into a file that is gone is no key. One rewrite for the lot, and each
     * unlinked event is published like any update, so a feed already showing
     * it drops the key without a reload. Nothing to unlink writes nothing.
     */
    fun unlinkPhotos(photoIds: Collection<String>) {
        val gone = photoIds.toSet()
        if (gone.isEmpty()) return
        val unlinked = mutableListOf<DetectionEvent>()
        synchronized(lock) {
            if (events.none { it.photoId != null && it.photoId in gone }) return
            events = events.map { event ->
                if (event.photoId != null && event.photoId in gone) event.withoutPhoto().also(unlinked::add) else event
            }
            persistLocked()
        }
        unlinked.forEach { _eventsFlow.tryEmit(it) }
    }

    /**
     * Newest-first read, at most [limit] entries (clamped by the policy),
     * optionally narrowed to events whose wire-name [type] matches exactly
     * ("motion"/"sound"/"tamper"). Null or blank reads unfiltered; an
     * unknown type matches nothing — callers validate before they filter.
     *
     * A null [limit] is a page, not the whole log: the policy's default,
     * [DetectionEventLogPolicy.DEFAULT_LIST_LIMIT]. A read that must cover
     * everything retained — an aggregate, an export — takes [allEvents].
     */
    fun events(limit: Int? = null, type: String? = null): List<DetectionEvent> = synchronized(lock) {
        val filtered = if (type.isNullOrBlank()) events else events.filter { it.type == type }
        DetectionEventLogPolicy.readNewestFirst(filtered, limit)
    }

    /**
     * The whole retained log, newest first, with the same wire-name [type]
     * filter [events] applies. Never stops at a page: the log itself is
     * capped, so the cap is the whole of it.
     */
    fun allEvents(type: String? = null): List<DetectionEvent> =
        events(limit = DetectionEventLogPolicy.MAX_EVENTS, type = type)

    /** Entry count, narrowed by the same wire-name [type] filter [events] applies. */
    fun count(type: String? = null): Int = synchronized(lock) {
        if (type.isNullOrBlank()) events.size else events.count { it.type == type }
    }

    fun clear() {
        synchronized(lock) {
            events = emptyList()
            persistLocked()
        }
    }

    /**
     * Forces the in-memory log's current state to disk, atomically. Every
     * mutation already persists inline, so the ordinary cost is one extra
     * identical write — the call exists for the tamper response, where the
     * process's next act may be losing power and "the record call persists
     * anyway" is a bet, not a guarantee.
     */
    fun flush() {
        synchronized(lock) {
            persistLocked()
        }
    }

    /** Drops window-aged events; caller holds [lock]. Only rewrites when something actually aged out. */
    private fun pruneRetentionLocked() {
        val kept = RetentionPolicy.pruneEntries(events, { it.timestampMs }, nowMs(), retentionDays())
        if (kept != null) events = kept
    }

    private fun load(): List<DetectionEvent> = file.readJsonOrDefault(
        listAdapter,
        emptyList(),
        warn = "Failed to read detection events; starting clean",
    )

    private fun persistLocked() {
        // Losing the persisted copy only costs the event history.
        file.writeAtomicallyOrWarn(
            listAdapter.toJson(events),
            warn = "Failed to persist detection events",
        )
    }

    companion object {
        private const val FILE_NAME = "detection_events.json"
        private const val TAG = "DetectionEventStore"

        /** Live-stream buffer: a stalled SSE reader drops old events, never blocks a writer. */
        const val SSE_BUFFER_CAPACITY = 16

        @Volatile
        private var instance: DetectionEventStore? = null

        /** The most events whose early updates are kept; one dispatch is in flight at a time, as a rule. */
        private const val PARKED_MAX = 8

        /**
         * The process's one log. [statsStore] is the one the recorded events
         * are counted into — every caller must hand the same store, or two
         * logs would fork the statistics as surely as the list.
         */
        fun get(
            context: Context,
            statsStore: DetectionStatsStore,
            retentionDays: () -> Int = { StreamDefaults.RETENTION_DAYS_DISABLED },
        ): DetectionEventStore =
            instance ?: synchronized(this) {
                instance ?: DetectionEventStore(
                    File(context.applicationContext.filesDir, FILE_NAME),
                    statsStore,
                    retentionDays,
                ).also { instance = it }
            }
    }
}
