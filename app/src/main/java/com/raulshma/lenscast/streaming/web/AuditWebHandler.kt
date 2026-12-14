package com.raulshma.lenscast.streaming.web

import com.raulshma.lenscast.core.AppJson
import com.raulshma.lenscast.streaming.model.AuditEntryDto
import com.raulshma.lenscast.streaming.model.AuditLogResponseDto
import com.raulshma.lenscast.streaming.model.SuccessResponse
import com.squareup.moshi.Types
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * GET /api/audit — the audit trail's read surface: newest-first entries,
 * filtered (`q`, `outcome`, `actorKind`, `role`, `from`/`to`), cursor-paged
 * (`beforeId` + `limit`; an absent or non-positive limit keeps the
 * historical whole-trail read), mapped to the wire DTO. DELETE /api/audit
 * — clears the trail; the router audits the clear itself right after, so
 * the fresh trail always opens with `DELETE /api/audit` (a cleared log
 * reads as cleared — the clear is never silent). Mutating routes audit
 * themselves inside the ApiRouter; this handler only reads, exports, and
 * clears.
 *
 * GET /api/audit/export downloads the filtered trail as CSV (default) or a
 * bare JSON array — the server-side shape behind the dashboard's Download
 * verb, so every client (web, companion, on-device) exports the same
 * bytes the server filtered.
 */
class AuditWebHandler(
    private val auditLog: AuditLog,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {

    private val adapter by lazy { AppJson.moshi.adapter(AuditLogResponseDto::class.java) }
    private val successAdapter by lazy { AppJson.moshi.adapter(SuccessResponse::class.java) }
    private val exportAdapter by lazy {
        AppJson.moshi.adapter<List<AuditEntryDto>>(
            Types.newParameterizedType(List::class.java, AuditEntryDto::class.java),
        )
    }

    fun list(limit: Int? = null): String = listQuery(
        if (limit == null) emptyMap() else mapOf("limit" to limit.toString()),
    )

    /**
     * The filtered, cursor-paged read. Unknown facet values, a malformed
     * range, or an unknown cursor anchor answer the handler-error payload.
     */
    fun listQuery(params: Map<String, String>): String {
        val parsed = when (val result = parseQuery(params)) {
            is Parsed.Error -> return result.json
            is Parsed.Ok -> result.value
        }
        val page = auditLog.query(parsed.query, params["beforeId"], params["limit"]?.toIntOrNull(), parsed.newestFirst)
            ?: return ApiResponse.error(IllegalArgumentException("Unknown cursor '${params["beforeId"]}'"))
        return adapter.toJson(
            AuditLogResponseDto(
                entries = page.entries.map(::toDto),
                total = page.total,
                nextBeforeId = page.nextBeforeId,
            ),
        )
    }

    /**
     * GET /api/audit/export — the filtered trail (paging params ignored
     * except `order`) as CSV (default) or a bare JSON array, with a
     * server-set filename. An unknown format answers the handler-error
     * payload.
     */
    fun export(params: Map<String, String>): ApiResponse {
        val parsed = when (val result = parseQuery(params)) {
            is Parsed.Error -> return ApiResponse.ok(result.json)
            is Parsed.Ok -> result.value
        }
        val format = params["format"]?.trim()?.lowercase()
        if (format != null && format.isNotEmpty() && format != "csv" && format != "json") {
            return ApiResponse.ok(
                ApiResponse.error(IllegalArgumentException("Unknown export format '${params["format"]}' (expected csv or json)")),
            )
        }
        // The whole filtered trail: the cap is the whole of it (the retained
        // trail can hold no more), passed explicitly now that the list
        // default is one page.
        val page = auditLog.query(parsed.query, null, AuditLog.MAX_ENTRIES, parsed.newestFirst)
            ?: return ApiResponse.ok(ApiResponse.error(IllegalArgumentException("Unknown cursor")))
        val entries = page.entries
        val stampFormat = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)
        stampFormat.timeZone = TimeZone.getTimeZone("UTC")
        val headers = mapOf(
            "Content-Disposition" to "attachment; filename=\"lenscast-audit-${stampFormat.format(Date(nowMs()))}." +
                "${if (format == "json") "json" else "csv"}\"",
        )
        return if (format == "json") {
            ApiResponse(200, "application/json", exportAdapter.toJson(entries.map(::toDto)), headers)
        } else {
            ApiResponse(200, "text/csv", toCsv(entries), headers)
        }
    }

    fun clear(): String {
        auditLog.clear()
        return successAdapter.toJson(SuccessResponse())
    }

    private fun toDto(entry: AuditEntry) = AuditEntryDto(
        timestampMs = entry.timestampMs,
        action = entry.action,
        detail = entry.detail,
        outcome = entry.outcome,
        remoteIp = entry.remoteIp,
        id = entry.id,
        actorKind = entry.actorKind,
        role = entry.role,
        sessionPrefix = entry.sessionPrefix,
    )

    /** The CSV shape, single-homed in [AuditCsvExport] (the local export writes the same bytes). */
    private fun toCsv(entries: List<AuditEntry>): String = AuditCsvExport.csv(entries)

    private sealed interface Parsed<out T> {
        data class Ok<T>(val value: T) : Parsed<T>
        data class Error(val json: String) : Parsed<Nothing>
    }

    private data class ParsedQuery(val query: AuditQuery, val newestFirst: Boolean)

    /** The list/export shared validation ladder (one predicate for both reads). */
    private fun parseQuery(params: Map<String, String>): Parsed<ParsedQuery> {
        val outcome = params["outcome"]?.takeIf { it.isNotBlank() }
        if (outcome != null && outcome != AuditEntry.OUTCOME_OK && outcome != AuditEntry.OUTCOME_ERROR) {
            return Parsed.Error(
                ApiResponse.error(IllegalArgumentException("Unknown outcome '$outcome' (expected ok or error)")),
            )
        }
        val actorKind = params["actorKind"]?.takeIf { it.isNotBlank() }
        val actorKinds = setOf(
            AuditEntry.ACTOR_SESSION, AuditEntry.ACTOR_BASIC, AuditEntry.ACTOR_TOKEN, AuditEntry.ACTOR_LOCAL,
        )
        if (actorKind != null && actorKind !in actorKinds) {
            return Parsed.Error(
                ApiResponse.error(
                    IllegalArgumentException(
                        "Unknown actorKind '$actorKind' (expected session, basic, token, or local)",
                    ),
                ),
            )
        }
        val role = params["role"]?.takeIf { it.isNotBlank() }
        if (role != null && role != "admin" && role != "viewer") {
            return Parsed.Error(
                ApiResponse.error(IllegalArgumentException("Unknown role '$role' (expected admin or viewer)")),
            )
        }
        val order = params["order"]?.takeIf { it.isNotBlank() }
        if (order != null && order != "newest" && order != "oldest") {
            return Parsed.Error(
                ApiResponse.error(IllegalArgumentException("Unknown order '$order' (expected newest or oldest)")),
            )
        }
        val fromRaw = params["from"]
        val fromMs = if (fromRaw.isNullOrBlank()) null else fromRaw.toLongOrNull()
            ?: return Parsed.Error(
                ApiResponse.error(IllegalArgumentException("Invalid from '$fromRaw' — expected epoch milliseconds")),
            )
        val toRaw = params["to"]
        val toMs = if (toRaw.isNullOrBlank()) null else toRaw.toLongOrNull()
            ?: return Parsed.Error(
                ApiResponse.error(IllegalArgumentException("Invalid to '$toRaw' — expected epoch milliseconds")),
            )
        if (fromMs != null && toMs != null && fromMs >= toMs) {
            return Parsed.Error(ApiResponse.error(IllegalArgumentException("Invalid range: from must be before to")))
        }
        return Parsed.Ok(
            ParsedQuery(
                query = AuditQuery(
                    query = params["q"],
                    outcome = outcome,
                    actorKind = actorKind,
                    role = role,
                    fromMs = fromMs,
                    toMs = toMs,
                ),
                newestFirst = order != "oldest",
            ),
        )
    }
}
