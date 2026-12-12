package com.raulshma.lenscast.streaming.web

import com.raulshma.lenscast.capture.DetectionEvent
import com.raulshma.lenscast.capture.DetectionEventLogPolicy
import com.raulshma.lenscast.capture.DetectionEventStore
import com.raulshma.lenscast.capture.DetectionStatsPolicy
import com.raulshma.lenscast.capture.DetectionStatsStore
import com.raulshma.lenscast.capture.model.DetectionEventDeepLink
import com.raulshma.lenscast.capture.motion.MotionCounters
import com.raulshma.lenscast.core.AppJson
import com.raulshma.lenscast.core.EventKind
import com.raulshma.lenscast.streaming.model.DailyCountDto
import com.raulshma.lenscast.streaming.model.DetectionEventClipDto
import com.raulshma.lenscast.streaming.model.DetectionEventDto
import com.raulshma.lenscast.streaming.model.DetectionEventsResponseDto
import com.raulshma.lenscast.streaming.model.DetectionStatsResponseDto
import com.raulshma.lenscast.streaming.model.LabeledCountDto
import com.raulshma.lenscast.streaming.model.MotionCountersDto
import com.raulshma.lenscast.streaming.model.SuccessResponse
import kotlinx.coroutines.flow.SharedFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * /api/detection/events — the detection event feed: GET lists the persisted
 * events newest first (bounded by the `limit` query param, narrowed by the
 * `type` and `day` params), DELETE clears the log, GET …/export downloads the
 * log as JSON or CSV, and GET /api/detection/stats reads the lifetime
 * statistics. Reads and writes go through the shared [DetectionEventStore];
 * the store's own policy owns the cap and the limit clamp. The per-event JSON
 * serializer ([eventJson]) is the one the SSE stream reuses, so both the
 * polling GET and the live stream carry the exact same event object shape.
 *
 * The log is a bounded feed, so the list reads page it while the export —
 * and the day-filtered `total` — cover everything still retained. The
 * statistics never read the log at all: the log counts each event into
 * [DetectionStatsStore], which keeps them for as long as the operator does.
 *
 * The export deliberately omits the base64 snapshots — the JSON body would be
 * megabytes and the CSV column meaningless; the fields survive in the
 * regular feed.
 */
class DetectionEventsWebHandler(
    private val eventStore: DetectionEventStore,
    private val statsStore: DetectionStatsStore,
    private val nowMs: () -> Long = System::currentTimeMillis,
    /** The motion pipeline's counters, for the stats' `motion` block; absent when there is no coordinator to ask. */
    private val motionCounters: () -> MotionCounters? = { null },
) {

    private val responseAdapter by lazy { AppJson.moshi.adapter(DetectionEventsResponseDto::class.java) }
    private val eventAdapter by lazy { AppJson.moshi.adapter(DetectionEventDto::class.java) }
    private val exportAdapter by lazy {
        AppJson.moshi.adapter<List<DetectionEventDto>>(
            com.squareup.moshi.Types.newParameterizedType(List::class.java, DetectionEventDto::class.java),
        )
    }
    private val statsAdapter by lazy { AppJson.moshi.adapter(DetectionStatsResponseDto::class.java) }
    private val successAdapter by lazy { AppJson.moshi.adapter(SuccessResponse::class.java) }

    /**
     * The event feed's list read: newest first, the `limit` clamp and `type`
     * wire-name filter, plus the optional `day=YYYY-MM-DD` local-calendar-day
     * filter the web timeline rides. A malformed `day` (or unknown `type`)
     * answers the handler-error payload — a silently empty or silently
     * unfiltered feed would lie.
     */
    fun list(limit: Int?, type: String? = null, day: String? = null): String {
        val kind = typeFilterOrNull(type)
        if (kind == null && !type.isNullOrBlank()) return unknownTypeError(type)
        val window = DetectionEventDayFilter.windowOrNull(day)
        if (window == null && !day.isNullOrBlank()) return dayTypeError(day)
        // Day filter first, limit clamp after: a page must be able to fill
        // its limit from the filtered set, and `total` counts that same set.
        val dayFiltered = eventStore.allEvents(type = kind?.wireName).let { events ->
            if (window == null) {
                events
            } else {
                val (startInclusive, endExclusive) = window
                events.filter { it.timestampMs >= startInclusive && it.timestampMs < endExclusive }
            }
        }
        val events = DetectionEventLogPolicy.readNewestFirst(dayFiltered, limit)
        return responseAdapter.toJson(
            DetectionEventsResponseDto(
                events = events.map(::toDto),
                total = dayFiltered.size,
            ),
        )
    }

    fun clear(): String {
        eventStore.clear()
        return successAdapter.toJson(SuccessResponse())
    }

    /** DELETE /api/detection/stats — the statistics' own reset; the event log keeps its events. */
    fun resetStats(): String {
        statsStore.reset()
        return successAdapter.toJson(SuccessResponse())
    }

    /**
     * GET /api/detection/events/export — the whole log (type-filtered) as
     * `format=csv` (default) or `format=json`, snapshots omitted in both
     * shapes (the JSON body would be megabytes and the CSV column
     * meaningless; the fields survive in the regular feed). The JSON shape is
     * a bare array of the feed's event objects minus `snapshotJpegBase64`;
     * the CSV is RFC-4180-quoted with an ISO-8601 UTC timestamp column and
     * rides a text/csv content type so a browser download lands as a real
     * CSV.
     */
    fun export(format: String?, type: String? = null): ApiResponse {
        val kind = typeFilterOrNull(type)
        if (kind == null && !type.isNullOrBlank()) return ApiResponse.ok(unknownTypeError(type))
        val events = eventStore.allEvents(type = kind?.wireName).map(::toDto)
        return if (format.equals("json", ignoreCase = true)) {
            ApiResponse.ok(exportAdapter.toJson(events.map { it.copy(snapshotJpegBase64 = null) }))
        } else {
            ApiResponse(200, "text/csv", toCsv(events))
        }
    }

    /** GET /api/detection/stats — the lifetime statistics' windows, and the motion pipeline's own counters. */
    fun stats(): String {
        val stats = DetectionStatsPolicy.build(statsStore.snapshot(), nowMs())
        val motion = motionCounters()?.let {
            MotionCountersDto(
                sinceMs = it.sinceMs,
                episodes = it.episodes,
                gatePassed = it.gatePassed,
                gateSuppressed = it.gateSuppressed,
                gateNoVerdict = it.gateNoVerdict,
                sessions = it.sessions,
                rebaselines = it.rebaselines,
            )
        }
        return statsAdapter.toJson(
            DetectionStatsResponseDto(
                last24h = stats.last24h,
                last7d = stats.last7d,
                allTime = stats.allTime,
                perDay = stats.perDay.map { (day, count) -> DailyCountDto(day, count) },
                totalEvents = stats.totalEvents,
                topZones = stats.topZones.map { (label, count) -> LabeledCountDto(label, count) },
                topLabels = stats.topLabels.map { (label, count) -> LabeledCountDto(label, count) },
                motion = motion,
            ),
        )
    }

    /** The one DetectionEvent → wire-JSON mapping, shared by the poll and the SSE stream. */
    fun eventJson(event: DetectionEvent): String = eventAdapter.toJson(toDto(event))

    /**
     * The `?type=` query filter, validated: null or blank means unfiltered,
     * a known wire name decodes to its kind — the store's KDoc contract
     * ("callers validate before they filter") is kept here, so an unknown
     * name can never read as an empty feed.
     */
    private fun typeFilterOrNull(type: String?): EventKind? =
        EventKind.fromWireNameOrNull(type)

    /** The unknown-`type` answer: the handler-error payload, per the 200-shape contract. */
    private fun unknownTypeError(type: String): String =
        ApiResponse.error(IllegalArgumentException("Unknown event type '$type' (expected motion, sound, or tamper)"))

    /** The malformed-`day` answer: the handler-error payload, same contract. */
    private fun dayTypeError(day: String): String =
        ApiResponse.error(IllegalArgumentException("Invalid day '$day' — expected YYYY-MM-DD"))

    /** The SSE connect-time backlog: the latest [limit] events, chronological (oldest first). */
    fun replayBacklog(limit: Int): List<DetectionEvent> = eventStore.events(limit).reversed()

    /** The store's live event stream (record + clip-link updates), the SSE tail. */
    fun eventFlow(): SharedFlow<DetectionEvent> = eventStore.eventsFlow

    private fun toCsv(events: List<DetectionEventDto>): String {
        val timestampFormat = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        timestampFormat.timeZone = TimeZone.getTimeZone("UTC")
        val header = "id,type,source,timestamp,timestampMs,zones,labels,dispatchedActions,clipFileName"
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
                // Every clip of the event, its first on a single-clip one.
                event.clips.joinToString("; ") { it.clipFileName },
            ).joinToString(",") { DetectionEventCsv.escape(it) }
        }
        return if (rows.isEmpty()) header else "$header\r\n$rows"
    }

    private fun toDto(event: DetectionEvent) = DetectionEventDto(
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
    )
}

/**
 * The `?day=YYYY-MM-DD` query filter behind the event feed's list read, pure
 * for tests (the [DetectionEventCsv] pattern): a strict calendar day window
 * in device-local time. A null or blank day means "no filter"; anything else
 * that is not a real calendar date (wrong shape, month 13, February 30) is
 * null — the handler turns that into the handler-error payload rather than a
 * silently filtered feed.
 */
internal object DetectionEventDayFilter {

    private val PATTERN = Regex("""^\d{4}-\d{2}-\d{2}$""")

    /**
     * [startInclusive, endExclusive) in epoch ms for a strict `YYYY-MM-DD`
     * day, or null when absent or malformed. The DST rule is honored by
     * deriving the end from the next local midnight, never by adding a fixed
     * 24 h.
     */
    fun windowOrNull(
        day: String?,
        zone: java.util.TimeZone = java.util.TimeZone.getDefault(),
    ): Pair<Long, Long>? {
        if (day.isNullOrEmpty() || !PATTERN.matches(day)) return null
        return runCatching {
            val calendar = java.util.Calendar.getInstance(zone).apply {
                isLenient = false
                clear()
                set(
                    day.substring(0, 4).toInt(),
                    day.substring(5, 7).toInt() - 1,
                    day.substring(8, 10).toInt(),
                    0,
                    0,
                    0,
                )
            }
            val start = calendar.timeInMillis
            calendar.add(java.util.Calendar.DAY_OF_YEAR, 1)
            start to calendar.timeInMillis
        }.getOrNull()
    }
}

/** RFC 4180 field escaping for the CSV export, pure for tests. */
internal object DetectionEventCsv {

    /** Characters a spreadsheet app treats as a formula prefix in a cell. */
    private val FORMULA_PREFIXES = charArrayOf('=', '+', '-', '@', '\t')

    /**
     * Quote a field when it carries a comma, quote, newline, or CR, and
     * prefix a guard apostrophe when it *begins* with a formula trigger
     * (`=`, `+`, `-`, `@`, TAB) — otherwise a user-authored zone label like
     * `=SUM(A1)` or `@cmd` would execute as a formula when the operator opens
     * the export in Excel/LibreOffice. A leading `-` is common in harmless
     * labels, so the guard is a quote-free `'` that consumers never see as
     * data.
     */
    fun escape(field: String): String {
        val needsQuote = field.any { it == ',' || it == '"' || it == '\n' || it == '\r' }
        val guarded = if (field.isNotEmpty() && field[0] in FORMULA_PREFIXES) "'$field" else field
        return when {
            needsQuote -> "\"${guarded.replace("\"", "\"\"")}\""
            else -> guarded
        }
    }
}
