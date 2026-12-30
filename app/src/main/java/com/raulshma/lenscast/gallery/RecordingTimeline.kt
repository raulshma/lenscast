package com.raulshma.lenscast.gallery

import com.raulshma.lenscast.core.AppJson
import com.squareup.moshi.JsonClass

/**
 * The native day-timeline models behind the Android event-review surface
 * (issue #50): one camera day's recording sessions plus the detection
 * markers resolved onto the original footage by the camera.
 *
 * The wire contract is GET /api/recordings/sessions (see
 * `streaming/web/RecordingSessionsWebHandler` on the camera side and
 * `LenscastApiClient.recordingsSessions` remotely). The camera-side
 * resolver stamps each session with an optional [TimelineSession.playbackStartMs]
 * (the wall-clock origin of the file's first frame), [TimelineSession.hasAudio]
 * and [TimelineSession.timingQuality], and each marker with its coverage
 * verdict: only a `ready` marker carries a trustworthy
 * [TimelineMarker.mediaId] + [TimelineMarker.offsetMs] pair a player may
 * seek to. Every other status (gap, pending, ambiguous, missing) stays
 * visible in the review list but must never produce a jump — a wrong-file
 * jump is worse than no jump (docs/research/issue-50.md).
 *
 * Everything here is UI-side and tolerant by construction: an older camera
 * whose sessions answer carries none of the new fields parses to sessions
 * with a null origin and no markers, which the review screen renders as
 * the pre-#50 day (browse-only bars, no event jumps) instead of failing.
 */
data class TimelineMarker(
    /** The detection event's id. */
    val id: String,
    /** `motion` | `sound` | `tamper` (other spellings pass through for filtering). */
    val type: String,
    /** The event's wall-clock time, epoch ms (camera clock). */
    val timestampMs: Long,
    /** ML/sound labels attached to the event (person, car, dog, …). */
    val labels: List<String> = emptyList(),
    /** The event's own duration once closed, when the camera reports it. */
    val durationMs: Long? = null,
    /**
     * Coverage verdict: `ready` means [mediaId]/[offsetMs] name the exact
     * original-footage position; the camera's other verdicts (`unresolved`
     * — no verified span, `ambiguous` — overlapping spans) are shown
     * without a jump.
     */
    val status: String,
    /** The gallery media id of the original recording segment, when resolved. */
    val mediaId: String? = null,
    /** Milliseconds into [mediaId]'s file where the event sits, when resolved. */
    val offsetMs: Long? = null,
)

data class TimelineSession(
    val id: String,
    val startMs: Long,
    val endMs: Long,
    val trigger: String,
    val mediaId: String? = null,
    /**
     * Wall-clock origin of the file's first frame (epoch ms), when the
     * camera measured it. Null on legacy/inferred rows — those stay
     * browsable with approximate positions and no precise jump (the
     * marker's own [TimelineMarker.offsetMs] is the jump authority; this
     * origin drives the playback clock).
     */
    val playbackStartMs: Long? = null,
    /** Whether the file actually carries an audio track; null when unknown. */
    val hasAudio: Boolean? = null,
    /** Timing verdict spelling from the camera (`verified` is the trusted one). */
    val timingQuality: String? = null,
) {
    /** The wall-clock origin the playback clock anchors on. */
    val originMs: Long get() = playbackStartMs ?: startMs
}

data class RecordingTimelineData(
    /** Camera-local midnight starting the requested day (epoch ms), when reported. */
    val dayStartMs: Long? = null,
    /** Camera-local midnight ending the requested day, exclusive, when reported. */
    val dayEndMs: Long? = null,
    /** The camera's zone id for the day bounds, when reported. */
    val zoneId: String? = null,
    val sessions: List<TimelineSession> = emptyList(),
    val markers: List<TimelineMarker> = emptyList(),
    /**
     * True when the camera's retained marker history is at its bound and
     * older markers may have been evicted — the day can be incomplete.
     */
    val markersTruncated: Boolean = false,
) {
    companion object {
        val EMPTY = RecordingTimelineData()
    }
}

/** A playable jump into an original recording: open [mediaId] at [offsetMs]. */
data class TimelineSeekTarget(
    val mediaId: String,
    val offsetMs: Long,
)

/**
 * The pure review decisions: which markers a filter keeps, which markers
 * may jump into footage, and how the playback clock is derived from the
 * same origin the jump used. JVM-tested like every other gallery policy.
 */
object RecordingTimelinePolicy {

    /** The only coverage verdict that may seek into the original footage. */
    const val STATUS_READY = "ready"

    /** The timing verdict spelling that marks a playback origin as measured. */
    const val TIMING_VERIFIED = "verified"

    /**
     * The kinds present in [markers], in first-seen order — the filter
     * chips offer exactly what the day contains, nothing more.
     */
    fun availableKinds(markers: List<TimelineMarker>): List<String> =
        markers.map { it.type }.distinct()

    /** Every label any marker carries, alphabetical for a stable chip row. */
    fun availableLabels(markers: List<TimelineMarker>): List<String> =
        markers.flatMap { it.labels }.distinct().sorted()

    /**
     * The markers surviving the kind/label filters. An empty selection on
     * either axis means "no restriction on that axis" (the chips start
     * unfiltered); a marker must match the kind axis AND carry at least
     * one selected label when labels are selected. Filtering never drops
     * sessions or coverage — non-ready markers stay listed (unfiltered),
     * they just never jump.
     */
    fun filterMarkers(
        markers: List<TimelineMarker>,
        selectedKinds: Set<String>,
        selectedLabels: Set<String>,
    ): List<TimelineMarker> = markers.filter { marker ->
        (selectedKinds.isEmpty() || marker.type in selectedKinds) &&
            (selectedLabels.isEmpty() || marker.labels.any { it in selectedLabels })
    }

    /**
     * The jump for [marker], or null when the marker must not seek: only a
     * `ready` verdict with a media id and a non-negative offset may open
     * the original footage at that offset.
     */
    fun seekTarget(marker: TimelineMarker): TimelineSeekTarget? {
        if (!marker.status.equals(STATUS_READY, ignoreCase = true)) return null
        val mediaId = marker.mediaId?.takeIf { it.isNotBlank() } ?: return null
        val offsetMs = marker.offsetMs?.takeIf { it >= 0 } ?: return null
        return TimelineSeekTarget(mediaId = mediaId, offsetMs = offsetMs)
    }

    /** Whether [session]'s origin is a measured one the clock may present as exact. */
    fun isVerified(session: TimelineSession): Boolean =
        session.playbackStartMs != null &&
            session.timingQuality.equals(TIMING_VERIFIED, ignoreCase = true)

    /**
     * The synchronized playback clock for [session] at a player position:
     * the session's origin (measured playback start when present, else the
     * session start) plus the position inside the file. This is the same
     * mapping the marker offsets were computed with, so the clock over
     * playback and the event list can never disagree about which second
     * is showing.
     */
    fun playbackClockMs(session: TimelineSession, positionMs: Long): Long =
        session.originMs + positionMs.coerceAtLeast(0L)

    /** The session a ready marker jumps into, matched by media id. */
    fun sessionForMarker(
        marker: TimelineMarker,
        sessions: List<TimelineSession>,
    ): TimelineSession? {
        val mediaId = marker.mediaId ?: return null
        return sessions.firstOrNull { it.mediaId == mediaId || it.id == mediaId }
    }
}

/**
 * The tolerant wire parser for GET /api/recordings/sessions answers. The
 * UI parses the raw JSON (locally the handler's own answer string;
 * remotely the typed DTO maps onto the same models) instead of depending
 * on the typed DTO locally so a
 * camera predating the #50 fields — or one carrying them — both decode
 * without a version gate: every new field is optional with a null/empty
 * default, and unknown keys are ignored by Moshi. A malformed body parses
 * to [RecordingTimelineData.EMPTY] (browse-nothing) rather than throwing
 * into the review screen.
 */
object RecordingTimelineParser {

    fun parse(json: String): RecordingTimelineData = runCatching {
        val wire = AppJson.moshi.adapter(WireTimeline::class.java).fromJson(json)
            ?: return RecordingTimelineData.EMPTY
        RecordingTimelineData(
            dayStartMs = wire.dayStartMs,
            dayEndMs = wire.dayEndMs,
            zoneId = wire.zoneId,
            sessions = wire.sessions.map { session ->
                TimelineSession(
                    id = session.id,
                    startMs = session.startMs,
                    endMs = session.endMs,
                    trigger = session.trigger,
                    mediaId = session.mediaId,
                    playbackStartMs = session.playbackStartMs,
                    hasAudio = session.hasAudio,
                    timingQuality = session.timingQuality,
                )
            },
            markers = wire.markers.map { marker ->
                TimelineMarker(
                    id = marker.id,
                    type = marker.type,
                    timestampMs = marker.timestampMs,
                    labels = marker.labels,
                    durationMs = marker.durationMs,
                    status = marker.status,
                    mediaId = marker.mediaId,
                    offsetMs = marker.offsetMs,
                )
            },
            markersTruncated = wire.markersTruncated,
        )
    }.getOrDefault(RecordingTimelineData.EMPTY)

}

/** The tolerant wire shape (Moshi needs a non-private class to generate its adapter). */
@JsonClass(generateAdapter = true)
internal data class WireTimeline(
    val dayStartMs: Long? = null,
    val dayEndMs: Long? = null,
    val zoneId: String? = null,
    val sessions: List<WireSession> = emptyList(),
    val markers: List<WireMarker> = emptyList(),
    val markersTruncated: Boolean = false,
)

@JsonClass(generateAdapter = true)
internal data class WireSession(
    val id: String,
    val startMs: Long,
    val endMs: Long,
    val trigger: String = "",
    val mediaId: String? = null,
    val playbackStartMs: Long? = null,
    val hasAudio: Boolean? = null,
    val timingQuality: String? = null,
)

@JsonClass(generateAdapter = true)
internal data class WireMarker(
    val id: String,
    val type: String = "",
    val timestampMs: Long,
    val labels: List<String> = emptyList(),
    val durationMs: Long? = null,
    val status: String = "",
    val mediaId: String? = null,
    val offsetMs: Long? = null,
)
