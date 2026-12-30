package com.raulshma.lenscast.capture.model

import com.raulshma.lenscast.capture.DetectionEvent
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * The pure grouping/classification behind GET /api/recordings/sessions: the
 * requested local day's video captures turned into NVR timeline sessions,
 * each with an inferred end and an attributed trigger.
 *
 * Triggers ride the capture's persisted provenance stamp
 * ([CaptureHistory.trigger], set at creation by the recording chain) when it
 * carries a known [RecordingTrigger] wire name — `manual`, `motion`, `sound`,
 * `scheduled`, `continuous`, `interval`. Entries created before the field
 * existed (or adopted from device media, `trigger == null`) reconstruct the
 * way they always did: a capture whose window overlaps a motion or sound
 * detection event is attributed to it, everything else reads as `manual`.
 * Session ends ride the same honesty: a known `durationMs` wins, else the
 * next capture pins the end (gap inference, capped), else a fixed one-minute
 * fallback.
 *
 * All decisions are functions of the passed lists and stamps — caller-supplied
 * clock and zone — so the whole index is JVM-tested.
 *
 * Playback spans (issue #50): a capture carrying a playback origin
 * ([CaptureHistory.playbackStartMs]) starts its bar at that origin, not at
 * the save-finish timestamp, and a span whose timing verified
 * ([RecordingPlaybackTiming.VERIFIED]) ends exactly at origin + measured
 * duration — never inferred. Every other capture keeps the legacy
 * inference above. Sessions are the segments *intersecting* the day, so a
 * segment that started yesterday and runs past midnight carries into the
 * day it overlaps (the client clips the drawing); an event later today
 * inside it still resolves against the whole span.
 */
object RecordingSessionIndex {

    /** Session length when neither a duration nor a next capture pins the end. */
    const val FALLBACK_SESSION_MS = 60_000L

    /**
     * The gap-inference cap: an unknown-length session never stretches past
     * this bound even when the next capture lands much later (a bounded bar
     * beats a day-spanning one on a timeline).
     */
    const val MAX_GAP_INFERENCE_MS = 60 * 60_000L

    /**
     * How far before a capture's start a detection event may sit and still
     * attribute: the coordinator logs the event and starts the clip in the
     * same choreography, so a small lead tolerance only absorbs stamp jitter.
     */
    const val TRIGGER_TOLERANCE_MS = 10_000L

    const val TRIGGER_MANUAL = "manual"
    const val TRIGGER_MOTION = "motion"
    const val TRIGGER_SOUND = "sound"

    private val DAY_PATTERN = Regex("""^\d{4}-\d{2}-\d{2}$""")

    /** One local calendar day as a half-open millisecond window. */
    data class DayWindow(val startMs: Long, val endExclusiveMs: Long)

    /** One timeline session: the capture's identity plus the inferred end and trigger. */
    data class Session(
        val id: String,
        val startMs: Long,
        val endMs: Long,
        val trigger: String,
        val mediaId: String?,
        /**
         * The capture's playback origin when it carries one (issue #50) —
         * the instant its first frame belongs to. Null on legacy/adopted
         * rows and producers that stamp no origin; [startMs] is then the
         * save-finish timestamp, exactly as before.
         */
        val playbackStartMs: Long? = null,
        /** Whether the file carries an audio track; null when unknown. */
        val hasAudio: Boolean? = null,
        /** `verified`/`approx` for [playbackStartMs]; null when there is none. */
        val timingQuality: String? = null,
    )

    /**
     * The day window for a `yyyy-MM-dd` query value in [zone]. A missing,
     * malformed, or impossible date (February 30th) answers today's window —
     * the route degrades, it never errors.
     */
    fun dayWindow(day: String?, nowMs: Long, zone: TimeZone = TimeZone.getDefault()): DayWindow {
        val parsed = day?.takeIf { DAY_PATTERN.matches(it) }?.let { value ->
            runCatching {
                val (year, month, dayOfMonth) = value.split('-').map { it.toInt() }
                windowFor(year, month, dayOfMonth, zone)
            }.getOrNull()
        }
        return parsed ?: run {
            val today = Calendar.getInstance(zone).apply { timeInMillis = nowMs }
            windowFor(
                today.get(Calendar.YEAR),
                today.get(Calendar.MONTH) + 1,
                today.get(Calendar.DAY_OF_MONTH),
                zone,
            )
        }
    }

    /**
     * The day's sessions: video captures whose span intersects [window]
     * (including one that started the day before and runs into it), ends
     * exact for verified playback spans and inferred per capture otherwise,
     * triggers taken from the persisted provenance stamp when known, else
     * attributed from the motion/sound events. Ordered by start time;
     * `captures` and `events` may arrive in any order.
     */
    fun buildSessions(
        captures: List<CaptureHistory>,
        events: List<DetectionEvent>,
        window: DayWindow,
    ): List<Session> {
        val videos = captures.filter { it.type == CaptureType.VIDEO }
            .sortedBy { it.playbackStartMs ?: it.timestamp }
        val triggerEvents = events.filter { it.type == TRIGGER_MOTION || it.type == TRIGGER_SOUND }
        return videos.mapIndexedNotNull { index, capture ->
            val startMs = capture.playbackStartMs ?: capture.timestamp
            val nextStart = if (capture.durationMs > 0) null else {
                videos.asSequence().drop(index + 1).map { it.playbackStartMs ?: it.timestamp }
                    .firstOrNull { it > startMs }
            }
            val endMs = inferEndMs(capture.durationMs, startMs, nextStart)
            // Intersecting the day, not starting in it: a carry-in from
            // yesterday belongs to today's timeline (clipped when
            // drawn), and a segment starting today but ending tomorrow
            // still belongs to today. Half-open on both sides, so a
            // segment ending exactly at midnight is yesterday's alone.
            if (endMs <= window.startMs || startMs >= window.endExclusiveMs) {
                null
            } else {
                Session(
                    id = capture.id,
                    startMs = startMs,
                    endMs = endMs,
                    // The creation-time stamp wins when it carries a known wire
                    // name; unknown spellings and the pre-field null fall back
                    // to the event-overlap reconstruction (below).
                    trigger = capture.trigger
                        ?.let { raw -> RecordingTrigger.entries.firstOrNull { it.wireName == raw }?.wireName }
                        ?: attributeTrigger(startMs, endMs, triggerEvents),
                    mediaId = capture.id,
                    playbackStartMs = capture.playbackStartMs,
                    hasAudio = capture.hasAudio,
                    timingQuality = capture.timingQuality,
                )
            }
        }
    }

    /**
     * Whether [capture]'s playback span is exact enough to resolve an
     * event jump (issue #50): a stamped origin, a measured non-zero
     * duration, and timing that verified at finalize. The one predicate
     * the index and the marker resolver share, so a bar drawn as exact and
     * a jump offered into it can never disagree. Time-lapse captures are
     * excluded by the resolver, not here — for the timeline they are
     * ordinary sessions.
     */
    fun isReliableSpan(capture: CaptureHistory): Boolean =
        capture.playbackStartMs != null &&
            capture.durationMs > 0 &&
            capture.timingQuality == RecordingPlaybackTiming.VERIFIED

    /**
     * End inference, in priority order: a persisted duration wins; else the
     * next capture pins the end while within [MAX_GAP_INFERENCE_MS]; else the
     * fixed [FALLBACK_SESSION_MS] bar. Always strictly greater than the start,
     * so a session never reads as empty.
     */
    fun inferEndMs(durationMs: Long, startMs: Long, nextCaptureStartMs: Long?): Long = when {
        durationMs > 0 -> startMs + durationMs
        nextCaptureStartMs != null && nextCaptureStartMs > startMs &&
            nextCaptureStartMs - startMs <= MAX_GAP_INFERENCE_MS -> nextCaptureStartMs
        else -> startMs + FALLBACK_SESSION_MS
    }

    /**
     * Trigger attribution: the nearest motion/sound event overlapping
     * `[start - tolerance, end]` names the trigger (`motion`/`sound`); a tie
     * on distance reads as motion; no overlapping event reads as [TRIGGER_MANUAL].
     */
    fun attributeTrigger(startMs: Long, endMs: Long, triggerEvents: List<DetectionEvent>): String {
        val overlapping = triggerEvents.filter { it.timestampMs >= startMs - TRIGGER_TOLERANCE_MS && it.timestampMs <= endMs }
        val best = overlapping.minWithOrNull(
            compareBy(
                { kotlin.math.abs(it.timestampMs - startMs) },
                { triggerPriority(it.type) },
            ),
        ) ?: return TRIGGER_MANUAL
        // Defensive: callers pre-filter to motion/sound, but an unexpected
        // event type must never leak onto the wire as a trigger — the
        // dashboard's trigger enum is closed.
        return if (best.type == TRIGGER_MOTION || best.type == TRIGGER_SOUND) best.type else TRIGGER_MANUAL
    }

    /** Tie-break order when a motion and a sound event sit equally near a start. */
    private fun triggerPriority(type: String): Int = when (type) {
        TRIGGER_MOTION -> 0
        else -> 1
    }

    /** Local midnight of the given calendar day through local midnight of the next. */
    private fun windowFor(year: Int, month: Int, dayOfMonth: Int, zone: TimeZone): DayWindow {
        val calendar = Calendar.getInstance(zone).apply {
            clear()
            set(year, month - 1, dayOfMonth, 0, 0, 0)
            isLenient = false
        }
        val startMs = calendar.timeInMillis // Throws on an impossible date (Feb 30) under the strict calendar.
        calendar.add(Calendar.DAY_OF_MONTH, 1)
        return DayWindow(startMs, calendar.timeInMillis)
    }

    /** "yyyy-MM-dd" for a local millisecond stamp — the inverse of [dayWindow]'s parse. */
    fun dayKeyFor(timestampMs: Long, zone: TimeZone = TimeZone.getDefault()): String {
        val calendar = Calendar.getInstance(zone).apply { timeInMillis = timestampMs }
        return String.format(
            Locale.US,
            "%04d-%02d-%02d",
            calendar.get(Calendar.YEAR),
            calendar.get(Calendar.MONTH) + 1,
            calendar.get(Calendar.DAY_OF_MONTH),
        )
    }
}
