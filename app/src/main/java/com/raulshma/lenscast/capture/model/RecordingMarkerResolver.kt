package com.raulshma.lenscast.capture.model

/**
 * The pure mapping from detection markers to playable footage offsets
 * (issue #50): for each marker, the one continuous segment whose verified
 * playback span contains the marker's detection instant, and the offset
 * inside that file to seek to. Shared by the sessions handler here and,
 * later, the native event surfaces — one resolver, so a jump offered on
 * any surface means the same thing.
 *
 * Containment is strict and trigger-blind: `start <= event < end` over
 * verified spans only ([RecordingSessionIndex.isReliableSpan]), with the
 * offset `eventMs - playbackStartMs`. At a shared boundary between two
 * chained segments the later file wins (its start is the earlier file's
 * exclusive end), so a rollover instant never resolves to the wrong file.
 * The session index's trigger-attribution tolerance is deliberately NOT
 * applied: that tolerance exists to name who started a clip, never to
 * move a jump target. Time-lapse captures are excluded — their files are
 * not real-time footage, so no real-time event belongs inside them.
 *
 * Every marker stays visible whatever the verdict: exactly one containing
 * span resolves `ready` with its media id and offset; none (a gap between
 * segments, an event inside an approximate or legacy span, a segment
 * whose media was deleted) resolves `unresolved`; two or more (overlapping
 * verified spans — only possible when recordings overlapped in time)
 * resolve `ambiguous`. Only `ready` carries a jump target.
 */
object RecordingMarkerResolver {

    /** The marker sits in exactly one verified span; [ResolvedMarker.mediaId]/[ResolvedMarker.offsetMs] name the jump. */
    const val STATUS_READY = "ready"

    /** No verified span contains the marker — a gap, an approximate/legacy span, or deleted media. No jump is offered. */
    const val STATUS_UNRESOLVED = "unresolved"

    /** Two or more verified spans contain the marker; picking either could open the wrong file, so neither is offered. */
    const val STATUS_AMBIGUOUS = "ambiguous"

    /** One compact marker's facts, detached from the snapshot-heavy event log (see Retained Marker Index). */
    data class MarkerSource(
        val id: String,
        val type: String,
        val timestampMs: Long,
        val labels: List<String> = emptyList(),
        /** The event's own span (motion session length), when it has closed; null while open or on kinds without one. */
        val durationMs: Long? = null,
    )

    /** A marker with its resolution verdict: the jump target when [status] is [STATUS_READY], never otherwise. */
    data class ResolvedMarker(
        val id: String,
        val type: String,
        val timestampMs: Long,
        val labels: List<String>,
        val durationMs: Long?,
        val status: String,
        /** The capture-history id of the containing segment; only on [STATUS_READY]. */
        val mediaId: String?,
        /** Milliseconds from the segment's first frame to the marker; only on [STATUS_READY]. */
        val offsetMs: Long?,
    )

    /** One verified span: the capture behind it and its half-open filming interval. */
    private data class Span(
        val mediaId: String,
        val startMs: Long,
        val endMs: Long,
    )

    /**
     * Resolve every [markers] against the verified spans in [captures]
     * (all of them, not just one day's — a marker today can sit inside a
     * segment that started yesterday). Markers keep their input order;
     * callers pass them in timeline order.
     */
    fun resolve(
        markers: List<MarkerSource>,
        captures: List<CaptureHistory>,
    ): List<ResolvedMarker> {
        val spans = captures
            .filter { it.type == CaptureType.VIDEO }
            .filter { it.trigger != RecordingTrigger.INTERVAL.wireName }
            .filter { RecordingSessionIndex.isReliableSpan(it) }
            .map { capture ->
                val startMs = capture.playbackStartMs ?: capture.timestamp
                Span(mediaId = capture.id, startMs = startMs, endMs = startMs + capture.durationMs)
            }
            .sortedBy { it.startMs }
        return markers.map { marker ->
            val containing = spans.filter { marker.timestampMs >= it.startMs && marker.timestampMs < it.endMs }
            when (containing.size) {
                1 -> {
                    val span = containing.single()
                    ResolvedMarker(
                        id = marker.id,
                        type = marker.type,
                        timestampMs = marker.timestampMs,
                        labels = marker.labels,
                        durationMs = marker.durationMs,
                        status = STATUS_READY,
                        mediaId = span.mediaId,
                        offsetMs = marker.timestampMs - span.startMs,
                    )
                }
                0 -> marker.unresolved(STATUS_UNRESOLVED)
                else -> marker.unresolved(STATUS_AMBIGUOUS)
            }
        }
    }

    private fun MarkerSource.unresolved(status: String): ResolvedMarker = ResolvedMarker(
        id = id,
        type = type,
        timestampMs = timestampMs,
        labels = labels,
        durationMs = durationMs,
        status = status,
        mediaId = null,
        offsetMs = null,
    )
}
