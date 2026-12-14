package com.raulshma.lenscast.capture

import com.raulshma.lenscast.capture.model.DetectionEventDeepLink
import com.raulshma.lenscast.core.AppJson
import com.raulshma.lenscast.streaming.model.DetectionEventClipDto
import com.raulshma.lenscast.streaming.model.DetectionEventDto
import com.raulshma.lenscast.streaming.web.DetectionEventCsv
import com.squareup.moshi.Types
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * The detection log's export shapes, single-homed: the web handler's
 * download route and the on-device source's local export build byte-identical
 * documents from the same domain events (a column change is one edit, not
 * four). Snapshots are omitted in both shapes, as the route always did.
 */
object DetectionEventExport {

    /** The one domain → wire mapping the feed, the SSE stream, and the export share. */
    fun toDto(event: DetectionEvent): DetectionEventDto = DetectionEventDto(
        id = event.id,
        type = event.type,
        source = event.source,
        timestampMs = event.timestampMs,
        snapshotJpegBase64 = event.snapshotJpegBase64,
        dispatchedActions = event.dispatchedActions,
        zones = event.zones,
        labels = event.labels,
        clipMediaId = event.clipMediaId,
        clipFileName = event.clipFileName,
        clips = event.everyClip().map { DetectionEventClipDto(it.clipMediaId, it.clipFileName) },
        photoId = event.photoId,
        photoFileName = event.photoFileName,
        url = DetectionEventDeepLink.forClip(event.clipMediaId),
        changedCells = event.changedCells,
        threshold = event.threshold,
        durationMs = event.durationMs,
        peakChangedCells = event.peakChangedCells,
        gateOutcome = event.gateOutcome,
        gateReason = event.gateReason,
        labelScores = event.labelScores,
        value = event.value,
        acknowledgedAtMs = event.acknowledgedAtMs,
    )

    private val jsonAdapter by lazy {
        AppJson.moshi.adapter<List<DetectionEventDto>>(
            Types.newParameterizedType(List::class.java, DetectionEventDto::class.java),
        )
    }

    /** The bare JSON array (snapshots stripped), as the export route answers it. */
    fun json(events: List<DetectionEvent>): String =
        jsonAdapter.toJson(events.map { toDto(it).copy(snapshotJpegBase64 = null) })

    /**
     * RFC-4180 CSV: the nine historical columns in order, diagnostics appended
     * (append-only — a column is added at the end, never inserted). Lists join
     * with `; `; formula-trigger cells carry the apostrophe guard
     * ([DetectionEventCsv.escape], the one escaper).
     */
    fun csv(events: List<DetectionEvent>): String {
        val timestampFormat = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        timestampFormat.timeZone = TimeZone.getTimeZone("UTC")
        val header = "id,type,source,timestamp,timestampMs,zones,labels,dispatchedActions,clipFileName," +
            "value,gateOutcome,gateReason,labelScores,changedCells,threshold,peakChangedCells,durationMs," +
            "photoId,photoFileName,clipMediaIds,acknowledgedAtMs"
        val rows = events.joinToString("\r\n") { event ->
            listOf(
                event.id,
                event.type,
                event.source,
                timestampFormat.format(Date(event.timestampMs)),
                event.timestampMs.toString(),
                event.zones.joinToString("; "),
                event.labels.joinToString("; "),
                event.dispatchedActions.joinToString("; "),
                event.everyClip().joinToString("; ") { it.clipFileName },
                event.value?.toString() ?: "",
                event.gateOutcome ?: "",
                event.gateReason ?: "",
                event.labelScores?.entries?.joinToString("; ") { (label, score) -> "$label=$score" } ?: "",
                event.changedCells?.toString() ?: "",
                event.threshold?.toString() ?: "",
                event.peakChangedCells?.toString() ?: "",
                event.durationMs?.toString() ?: "",
                event.photoId ?: "",
                event.photoFileName ?: "",
                event.everyClip().joinToString("; ") { it.clipMediaId.toString() },
                event.acknowledgedAtMs?.let { timestampFormat.format(Date(it)) } ?: "",
            ).joinToString(",") { DetectionEventCsv.escape(it) }
        }
        return if (rows.isEmpty()) header else "$header\r\n$rows"
    }
}
