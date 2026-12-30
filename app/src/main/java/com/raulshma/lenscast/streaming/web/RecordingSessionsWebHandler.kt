package com.raulshma.lenscast.streaming.web

import com.raulshma.lenscast.capture.DetectionEvent
import com.raulshma.lenscast.capture.DetectionEventLogPolicy
import com.raulshma.lenscast.capture.DetectionEventStore
import com.raulshma.lenscast.capture.RetainedMarkerIndex
import com.raulshma.lenscast.capture.model.CaptureHistory
import com.raulshma.lenscast.capture.model.RecordingMarkerResolver
import com.raulshma.lenscast.capture.model.RecordingSessionIndex
import com.raulshma.lenscast.core.AppJson
import com.raulshma.lenscast.data.CaptureHistoryStore
import com.raulshma.lenscast.streaming.model.RecordingMarkerDto
import com.raulshma.lenscast.streaming.model.RecordingSessionDto
import com.raulshma.lenscast.streaming.model.RecordingSessionsResponseDto
import java.util.TimeZone

/**
 * GET /api/recordings/sessions?day=YYYY-MM-DD — the NVR day timeline behind
 * the web dashboard's recording timeline. Sessions are the day's video
 * captures (day boundary in device-local time), each with an inferred end and
 * an attributed trigger: the capture's persisted provenance stamp when it
 * carries a known wire name, else reconstruction from the detection events.
 * The grouping and attribution decisions live in the pure
 * [RecordingSessionIndex], this handler only joins the two stores and
 * serializes. A missing, malformed, or impossible `day` answers today — the
 * timeline degrades, it never errors.
 *
 * Issue #50 additions (all additive; older clients read `[sessions]` alone):
 * the response also carries the day's half-open bounds and the camera's zone
 * id, and the day's compact markers resolved against verified playback
 * spans by the pure [RecordingMarkerResolver]. Markers come from the
 * retained marker index when the event store carries one — the index that
 * outlives the event log's 200-row cap — falling back to the log itself,
 * in which case a log at its cap reports [RecordingSessionsResponseDto.markersTruncated].
 * No snapshots or file paths cross here: a marker names only its jump
 * target (media id + offset) when — and only when — it resolves `ready`.
 */
class RecordingSessionsWebHandler(
    private val captureHistoryStore: CaptureHistoryStore,
    private val eventStore: DetectionEventStore,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {

    private val adapter by lazy { AppJson.moshi.adapter(RecordingSessionsResponseDto::class.java) }

    fun sessions(day: String?, type: String? = null, label: String? = null): String {
        val window = RecordingSessionIndex.dayWindow(day, nowMs())
        val captures = captureHistoryStore.history.value
        // The whole log: a busy day's sessions reach back past the log's
        // default page for their triggers.
        val events = eventStore.allEvents()
        val sessions = RecordingSessionIndex.buildSessions(
            captures = captures,
            events = events,
            window = window,
        )
        val labels = label.orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        val markers = resolveMarkers(window, captures, events, type?.trim(), labels)
        return adapter.toJson(
            RecordingSessionsResponseDto(
                sessions = sessions.map { session ->
                    RecordingSessionDto(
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
                dayStartMs = window.startMs,
                dayEndMs = window.endExclusiveMs,
                zoneId = TimeZone.getDefault().id,
                markers = markers.first,
                markersTruncated = markers.second,
            ),
        )
    }

    /**
     * The day's markers, resolved: the compact source rows (retained index
     * when present, else the retained log), filtered to the day window and
     * oldest first, mapped through [RecordingMarkerResolver] against every
     * capture (a marker today can sit in a segment that started yesterday).
     * The truncation flag reports whether the source behind the rows is at
     * its bound — the index's cap, or the log's when there is no index.
     */
    private fun resolveMarkers(
        window: RecordingSessionIndex.DayWindow,
        captures: List<CaptureHistory>,
        events: List<DetectionEvent>,
        type: String?,
        labels: Set<String>,
    ): Pair<List<RecordingMarkerDto>, Boolean> {
        val index: RetainedMarkerIndex? = eventStore.markerIndex
        val (sources, truncated) = if (index != null) {
            index.markersBetween(window.startMs, window.endExclusiveMs)
                .map { marker ->
                    RecordingMarkerResolver.MarkerSource(
                        id = marker.id,
                        type = marker.type,
                        timestampMs = marker.timestampMs,
                        labels = marker.labels,
                        durationMs = marker.durationMs,
                    )
                } to (index.count() >= RetainedMarkerIndex.MAX_MARKERS)
        } else {
            events
                .filter { it.timestampMs >= window.startMs && it.timestampMs < window.endExclusiveMs }
                .sortedBy { it.timestampMs }
                .map { event ->
                    RecordingMarkerResolver.MarkerSource(
                        id = event.id,
                        type = event.type,
                        timestampMs = event.timestampMs,
                        labels = event.labels,
                        durationMs = event.durationMs,
                    )
                } to (events.size >= DetectionEventLogPolicy.MAX_EVENTS)
        }
        // Keep the entire recording timeline and its trigger attribution intact.
        val matching = sources.filter { marker ->
            (type.isNullOrEmpty() || marker.type == type) &&
                (labels.isEmpty() || marker.labels.any { it in labels })
        }
        val resolved = RecordingMarkerResolver.resolve(matching, captures)
        return resolved.map { marker ->
            RecordingMarkerDto(
                id = marker.id,
                type = marker.type,
                timestampMs = marker.timestampMs,
                labels = marker.labels,
                durationMs = marker.durationMs,
                status = marker.status,
                mediaId = marker.mediaId,
                offsetMs = marker.offsetMs,
            )
        } to truncated
    }
}
