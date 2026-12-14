package com.raulshma.lenscast.streaming.web

import com.raulshma.lenscast.capture.DetectionEvent
import com.raulshma.lenscast.capture.DetectionEventExport
import com.raulshma.lenscast.capture.DetectionEventLogPolicy
import com.raulshma.lenscast.capture.DetectionEventMutation
import com.raulshma.lenscast.capture.DetectionEventQuery
import com.raulshma.lenscast.capture.DetectionEventStore
import com.raulshma.lenscast.capture.DetectionStatsPolicy
import com.raulshma.lenscast.capture.DetectionStatsStore
import com.raulshma.lenscast.capture.motion.MotionCounters
import com.raulshma.lenscast.core.AppJson
import com.raulshma.lenscast.core.EventKind
import com.raulshma.lenscast.streaming.model.AckEventsRequestDto
import com.raulshma.lenscast.streaming.model.BatchDeleteRequest
import com.raulshma.lenscast.streaming.model.DailyCountDto
import com.raulshma.lenscast.streaming.model.DetectionEventDto
import com.raulshma.lenscast.streaming.model.DetectionEventFilterDto
import com.raulshma.lenscast.streaming.model.DetectionEventMutationResponseDto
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
    private val statsAdapter by lazy { AppJson.moshi.adapter(DetectionStatsResponseDto::class.java) }
    private val successAdapter by lazy { AppJson.moshi.adapter(SuccessResponse::class.java) }
    private val mutationAdapter by lazy { AppJson.moshi.adapter(DetectionEventMutationResponseDto::class.java) }
    private val batchDeleteAdapter by lazy { AppJson.moshi.adapter(BatchDeleteRequest::class.java) }
    private val ackRequestAdapter by lazy { AppJson.moshi.adapter(AckEventsRequestDto::class.java) }

    private val GATE_OUTCOMES = setOf("passed", "no_verdict", "off")

    /**
     * The event feed's list read: newest first, the `limit` clamp and `type`
     * wire-name filter, plus the optional `day=YYYY-MM-DD` local-calendar-day
     * filter the web timeline rides. A malformed `day` (or unknown `type`)
     * answers the handler-error payload — a silently empty or silently
     * unfiltered feed would lie.
     */
    fun list(limit: Int?, type: String? = null, day: String? = null): String =
        listQuery(
            buildMap {
                limit?.let { put("limit", it.toString()) }
                type?.let { put("type", it) }
                day?.let { put("day", it) }
            },
        )

    /**
     * The event feed's full read: every facet in [DetectionEventQuery]
     * (query params `type`, `zone`, `label`, `action` — comma-separated,
     * `gateOutcome`, `hasClip`, `hasPhoto`, `ack=true|false` for the
     * acknowledged facet, `q`, `from`/`to` epoch-ms, and the legacy `day`),
     * cursor paging (`beforeId`, `limit`, `order=newest|oldest`). Unknown
     * facet values, a malformed range, or an unknown cursor anchor answer
     * the handler-error payload — a silently wrong feed would lie. With no
     * `beforeId` this is the historical first page.
     */
    fun listQuery(params: Map<String, String>): String {
        val parsed = when (val result = parseQuery(params)) {
            is QueryParse.Error -> return result.json
            is QueryParse.Ok -> result.value
        }
        val page = eventStore.queryEvents(parsed.query, params["beforeId"], params["limit"]?.toIntOrNull(), parsed.newestFirst)
            ?: return ApiResponse.error(IllegalArgumentException("Unknown cursor '${params["beforeId"]}'"))
        return responseAdapter.toJson(
            DetectionEventsResponseDto(
                events = page.events.map(::toDto),
                total = page.total,
                unread = page.unread,
                nextBeforeId = page.nextBeforeId,
            ),
        )
    }

    /** GET /api/detection/events/{id} — the one event, feed shape; an unknown id is the handler-error payload. */
    fun getOne(id: String): String =
        eventStore.eventById(id)?.let(::eventJson)
            ?: ApiResponse.error(IllegalArgumentException("Unknown detection event '$id'"))

    /** DELETE /api/detection/events/{id} — row-only removal (media files untouched); answers what was removed. */
    fun deleteOne(id: String): String =
        mutationAdapter.toJson(DetectionEventMutationResponseDto(deletedIds = eventStore.deleteEvents(listOf(id))))

    /** POST /api/detection/events/batch-delete — the selected-ids form of [deleteOne]. */
    fun batchDelete(body: String): String {
        val request = batchDeleteAdapter.fromJson(body)
            ?: throw IllegalArgumentException("Invalid batch delete JSON")
        return mutationAdapter.toJson(
            DetectionEventMutationResponseDto(deletedIds = eventStore.deleteEvents(request.ids)),
        )
    }

    /** POST /api/detection/events/{id}/ack — triage one event read (or unread, with `acknowledged:false`). */
    fun ackOne(id: String, body: String): String {
        if (eventStore.eventById(id) == null) {
            return ApiResponse.error(IllegalArgumentException("Unknown detection event '$id'"))
        }
        val request = ackRequestAdapter.fromJson(body)
            ?: throw IllegalArgumentException("Invalid ack JSON")
        val updated = eventStore.setAcknowledged(listOf(id), request.acknowledged, nowMs())
        return mutationAdapter.toJson(DetectionEventMutationResponseDto(updatedCount = updated.size))
    }

    /**
     * POST /api/detection/events/ack — bulk triage: the named ids, or every
     * retained event matching the body's [DetectionEventFilterDto] when one
     * is present. Unknown filter values answer the handler-error payload,
     * like the list read.
     */
    fun ackBulk(body: String): String {
        val request = ackRequestAdapter.fromJson(body)
            ?: throw IllegalArgumentException("Invalid ack JSON")
        val updated = when (val filter = request.filter) {
            null -> eventStore.setAcknowledged(request.ids, request.acknowledged, nowMs())
            else -> when (val query = queryFromFilter(filter)) {
                is QueryParse.Error -> return query.json
                is QueryParse.Ok -> eventStore.acknowledgeMatching(query.value, request.acknowledged, nowMs())
            }
        }
        return mutationAdapter.toJson(DetectionEventMutationResponseDto(updatedCount = updated.size))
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
    fun export(format: String?, type: String? = null): ApiResponse =
        exportQuery(mapOf("format" to format, "type" to type).mapNotNull { (k, v) -> v?.let { k to it } }.toMap())

    /**
     * GET /api/detection/events/export — the whole retained log under the
     * FULL list filter (same params as [listQuery], paging params ignored
     * except `order`), as `format=csv` (default) or `format=json`,
     * snapshots omitted in both shapes. An unknown format or facet value
     * answers the handler-error payload — garbage no longer silently
     * downloads as CSV. The download carries a server-set filename.
     */
    fun exportQuery(params: Map<String, String>): ApiResponse {
        val parsed = when (val result = parseQuery(params)) {
            is QueryParse.Error -> return ApiResponse.ok(result.json)
            is QueryParse.Ok -> result.value
        }
        val format = params["format"]?.trim()?.lowercase()
        if (format != null && format.isNotEmpty() && format != "csv" && format != "json") {
            return ApiResponse.ok(
                ApiResponse.error(IllegalArgumentException("Unknown export format '${params["format"]}' (expected csv or json)")),
            )
        }
        val filtered = eventStore.allEvents().filter(parsed.query::matches)
        val ordered = if (parsed.newestFirst) filtered else filtered.reversed()
        val stamp = exportStamp(nowMs())
        val headers = mapOf(
            "Content-Disposition" to "attachment; filename=\"lenscast-events-$stamp.${if (format == "json") "json" else "csv"}\"",
        )
        return if (format == "json") {
            ApiResponse(200, "application/json", DetectionEventExport.json(ordered), headers)
        } else {
            ApiResponse(200, "text/csv", DetectionEventExport.csv(ordered), headers)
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

    /** Every log mutation (upsert/delete/clear) — the SSE stream's live tail, ack and delete included. */
    fun mutationFlow(): SharedFlow<DetectionEventMutation> = eventStore.mutationsFlow

    private sealed interface QueryParse<out T> {
        data class Ok<T>(val value: T) : QueryParse<T>
        data class Error(val json: String) : QueryParse<Nothing>
    }

    private data class ParsedQuery(val query: DetectionEventQuery, val newestFirst: Boolean)

    /**
     * The shared list/export filter parse: one validation ladder for both
     * reads, so the export can never quietly honour less of the filter than
     * the feed showed.
     */
    private fun parseQuery(params: Map<String, String>): QueryParse<ParsedQuery> {
        val type = params["type"]
        if (!type.isNullOrBlank() && EventKind.fromWireNameOrNull(type) == null) {
            return QueryParse.Error(unknownTypeError(type))
        }
        val gateOutcome = params["gateOutcome"]?.takeIf { it.isNotBlank() }
        if (gateOutcome != null && gateOutcome !in GATE_OUTCOMES) {
            return QueryParse.Error(
                ApiResponse.error(
                    IllegalArgumentException("Unknown gateOutcome '$gateOutcome' (expected passed, no_verdict, or off)"),
                ),
            )
        }
        val order = params["order"]?.takeIf { it.isNotBlank() }
        if (order != null && order != "newest" && order != "oldest") {
            return QueryParse.Error(
                ApiResponse.error(IllegalArgumentException("Unknown order '$order' (expected newest or oldest)")),
            )
        }
        val day = params["day"]
        val window = DetectionEventDayFilter.windowOrNull(day)
        if (window == null && !day.isNullOrBlank()) return QueryParse.Error(dayTypeError(day))
        val fromRaw = params["from"]
        val fromMs = if (fromRaw.isNullOrBlank()) null else fromRaw.toLongOrNull()
            ?: return QueryParse.Error(
                ApiResponse.error(IllegalArgumentException("Invalid from '$fromRaw' — expected epoch milliseconds")),
            )
        val toRaw = params["to"]
        val toMs = if (toRaw.isNullOrBlank()) null else toRaw.toLongOrNull()
            ?: return QueryParse.Error(
                ApiResponse.error(IllegalArgumentException("Invalid to '$toRaw' — expected epoch milliseconds")),
            )
        val effectiveFrom = listOfNotNull(fromMs, window?.first).maxOrNull()
        val effectiveTo = listOfNotNull(toMs, window?.second).minOrNull()
        if (effectiveFrom != null && effectiveTo != null && effectiveFrom >= effectiveTo) {
            return QueryParse.Error(
                ApiResponse.error(IllegalArgumentException("Invalid range: from must be before to")),
            )
        }
        fun boolParam(name: String): QueryParse<Boolean?> {
            val raw = params[name]?.takeIf { it.isNotBlank() } ?: return QueryParse.Ok(null)
            return when (raw.lowercase()) {
                "true" -> QueryParse.Ok(true)
                "false" -> QueryParse.Ok(false)
                else -> QueryParse.Error(
                    ApiResponse.error(IllegalArgumentException("Invalid $name '$raw' — expected true or false")),
                )
            }
        }
        val hasClip = when (val r = boolParam("hasClip")) {
            is QueryParse.Error -> return r
            is QueryParse.Ok -> r.value
        }
        val hasPhoto = when (val r = boolParam("hasPhoto")) {
            is QueryParse.Error -> return r
            is QueryParse.Ok -> r.value
        }
        val acknowledged = when (val r = boolParam("acknowledged")) {
            is QueryParse.Error -> return r
            is QueryParse.Ok -> r.value
        }
        fun listParam(name: String): List<String> =
            params[name]?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()
        return QueryParse.Ok(
            ParsedQuery(
                query = DetectionEventQuery(
                    type = type?.takeIf { it.isNotBlank() },
                    zones = listParam("zone"),
                    labels = listParam("label"),
                    actions = listParam("action"),
                    gateOutcome = gateOutcome,
                    hasClip = hasClip,
                    hasPhoto = hasPhoto,
                    acknowledged = acknowledged,
                    query = params["q"],
                    fromMs = effectiveFrom,
                    toMs = effectiveTo,
                ),
                newestFirst = order != "oldest",
            ),
        )
    }

    /** The bulk-ack filter DTO's validation, into the one [DetectionEventQuery] predicate. */
    private fun queryFromFilter(filter: DetectionEventFilterDto): QueryParse<DetectionEventQuery> {
        if (!filter.type.isNullOrBlank() && EventKind.fromWireNameOrNull(filter.type) == null) {
            return QueryParse.Error(unknownTypeError(filter.type))
        }
        if (!filter.gateOutcome.isNullOrBlank() && filter.gateOutcome !in GATE_OUTCOMES) {
            return QueryParse.Error(
                ApiResponse.error(
                    IllegalArgumentException(
                        "Unknown gateOutcome '${filter.gateOutcome}' (expected passed, no_verdict, or off)",
                    ),
                ),
            )
        }
        if (filter.fromMs != null && filter.toMs != null && filter.fromMs >= filter.toMs) {
            return QueryParse.Error(
                ApiResponse.error(IllegalArgumentException("Invalid range: from must be before to")),
            )
        }
        return QueryParse.Ok(
            DetectionEventQuery(
                type = filter.type?.takeIf { it.isNotBlank() },
                zones = filter.zones,
                labels = filter.labels,
                actions = filter.actions,
                gateOutcome = filter.gateOutcome?.takeIf { it.isNotBlank() },
                hasClip = filter.hasClip,
                hasPhoto = filter.hasPhoto,
                acknowledged = filter.acknowledged,
                query = filter.q,
                fromMs = filter.fromMs,
                toMs = filter.toMs,
            ),
        )
    }

    private fun exportStamp(atMs: Long): String {
        val format = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)
        format.timeZone = TimeZone.getTimeZone("UTC")
        return format.format(Date(atMs))
    }

    /** The one domain → wire mapping, shared with the local export (`DetectionEventExport`). */
    private fun toDto(event: DetectionEvent): DetectionEventDto = DetectionEventExport.toDto(event)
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
