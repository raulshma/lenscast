package com.raulshma.lenscast.capture

import com.squareup.moshi.JsonClass

import android.content.Context
import com.raulshma.lenscast.core.AppJson
import com.raulshma.lenscast.core.StreamDefaults
import com.raulshma.lenscast.core.readJsonOrDefault
import com.raulshma.lenscast.core.writeAtomicallyOrWarn
import com.raulshma.lenscast.data.RetentionPolicy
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
 * list. Serialized through App Json into
 * `filesDir/detection_events.json`, newest first, capped by
 * [DetectionEventLogPolicy].
 */
@JsonClass(generateAdapter = true)
data class DetectionEvent(
    val id: String,
    val type: String,
    val source: String,
    val timestampMs: Long,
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
) {

    /** The event with [clip] listed — once per clip. The first one also fills the two original fields. */
    fun withClip(clip: DetectionEventClip): DetectionEvent {
        if (clips.any { it.clipMediaId == clip.clipMediaId }) return this
        return copy(
            clips = clips + clip,
            clipMediaId = clipMediaId ?: clip.clipMediaId,
            clipFileName = clipFileName ?: clip.clipFileName,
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
 */
class DetectionEventStore private constructor(
    private val file: File,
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
    }

    /** Append one event (newest first), evict the oldest past the cap and the window, persist, publish. */
    fun record(event: DetectionEvent) {
        synchronized(lock) {
            events = DetectionEventLogPolicy.append(events, event)
            pruneRetentionLocked()
            persistLocked()
        }
        _eventsFlow.tryEmit(event)
    }

    /**
     * The post-event update path (the event→clip linkage): applies
     * [transform] to the event with [id] under the lock, persists, and
     * publishes the updated event. No-op when no event carries that id.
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
            }
        }
        // Same publish-outside-the-lock shape as [record] — tryEmit never
        // blocks, but the lock should not span the fan-out.
        updated?.let(_eventsFlow::tryEmit)
    }

    /**
     * Newest-first read, at most [limit] entries (clamped by the policy),
     * optionally narrowed to events whose wire-name [type] matches exactly
     * ("motion"/"sound"/"tamper"). Null or blank reads unfiltered; an
     * unknown type matches nothing — callers validate before they filter.
     */
    fun events(limit: Int? = null, type: String? = null): List<DetectionEvent> = synchronized(lock) {
        val filtered = if (type.isNullOrBlank()) events else events.filter { it.type == type }
        DetectionEventLogPolicy.readNewestFirst(filtered, limit)
    }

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

        /** Live-stream buffer: a stalled SSE reader drops old events, never blocks a writer. */
        const val SSE_BUFFER_CAPACITY = 16

        @Volatile
        private var instance: DetectionEventStore? = null

        fun get(context: Context, retentionDays: () -> Int = { StreamDefaults.RETENTION_DAYS_DISABLED }): DetectionEventStore =
            instance ?: synchronized(this) {
                instance ?: DetectionEventStore(
                    File(context.applicationContext.filesDir, FILE_NAME),
                    retentionDays,
                ).also { instance = it }
            }
    }
}
