package com.raulshma.lenscast.streaming.web

import com.raulshma.lenscast.core.AppJson
import com.raulshma.lenscast.core.readJsonOrDefault
import com.raulshma.lenscast.core.writeAtomicallyOrWarn
import com.raulshma.lenscast.data.RetentionPolicy
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Types
import java.io.File
import java.util.UUID

/**
 * One audited action: a mutating Web API dispatch (`PUT /api/settings`), an
 * auth outcome (`login.failed`), a sensitive read, or an on-device action.
 * Newest first, capped — the same shape the detection event log
 * popularized, minus the snapshots.
 */
@JsonClass(generateAdapter = true)
data class AuditEntry(
    val timestampMs: Long,
    /** `"$method $path"` for a route dispatch, `login.success` / `login.failed` for auth. */
    val action: String,
    val detail: String = "",
    val outcome: String = OUTCOME_OK,
    /**
     * The address the request came from (issue #41) — the "who" beside the
     * "what", so a config change or a refused access can be traced to a
     * machine. Empty where none is known, and on every entry recorded before
     * the field existed (a log read back keeps them).
     */
    val remoteIp: String = "",
    /**
     * The entry's own id (a UUID minted at record time; minted at load for
     * entries recorded before the field existed). The cursor paging anchor.
     */
    val id: String = "",
    /**
     * Which credential lane acted: `session`, `basic`, `token`, or `local`
     * (an on-device UI action). Empty on entries recorded before lanes were
     * named.
     */
    val actorKind: String = "",
    /** The caller's role wire name (`admin`|`viewer`); token/local record `admin`. Empty on pre-lane entries. */
    val role: String = "",
    /**
     * The first 12 hex characters of the session token (the
     * `SESSION_TOKEN_PREFIX_CHARS` convention the sessions list names a
     * session by) — session lane only, empty otherwise. Never a secret: it
     * is the public name of a session, not a credential.
     */
    val sessionPrefix: String = "",
) {
    companion object {
        const val OUTCOME_OK = "ok"
        const val OUTCOME_ERROR = "error"

        const val ACTOR_SESSION = "session"
        const val ACTOR_BASIC = "basic"
        const val ACTOR_TOKEN = "token"
        const val ACTOR_LOCAL = "local"
    }
}

/** The audit list's filter facets: AND across, substring-insensitive `q` over action/detail/IP/actor fields. */
data class AuditQuery(
    val query: String? = null,
    val outcome: String? = null,
    val actorKind: String? = null,
    val role: String? = null,
    val fromMs: Long? = null,
    val toMs: Long? = null,
) {
    fun matches(entry: AuditEntry): Boolean {
        if (!outcome.isNullOrBlank() && entry.outcome != outcome) return false
        if (!actorKind.isNullOrBlank() && entry.actorKind != actorKind) return false
        if (!role.isNullOrBlank() && entry.role != role) return false
        if (fromMs != null && entry.timestampMs < fromMs) return false
        if (toMs != null && entry.timestampMs >= toMs) return false
        val q = query?.trim()?.lowercase()
        if (!q.isNullOrEmpty()) {
            val haystacks = listOf(entry.action, entry.detail, entry.remoteIp, entry.actorKind, entry.role, entry.sessionPrefix)
            if (haystacks.none { it.lowercase().contains(q) }) return false
        }
        return true
    }
}

/** One cursor page of the audit trail: the page, the filtered [total], and the next-page anchor. */
data class AuditPage(
    val entries: List<AuditEntry>,
    val total: Int,
    val nextBeforeId: String?,
)

/**
 * The file-backed audit trail for the Web API's mutating surface and the
 * on-device actions. The writers are the ApiRouter (every POST/PUT/DELETE
 * it dispatches, plus the sensitive-read allow-list), the StreamingServer
 * (login outcomes), the HttpAuthFilter (viewer denials, CSRF denials,
 * failed-auth 401s, logout), and the on-device UI sources (settings saves
 * and log/stream/record actions, actor `local`); the readers are the
 * dashboard's audit card through [AuditWebHandler] and the on-device
 * audit section. One instance per process — the graph owns it and the Web
 * API stack, the transport, and the local sources all share the reference,
 * like every other shared store. Writes are atomic (tmp + rename), so a
 * crash mid-write never corrupts the log; losing the persisted copy only
 * costs the history.
 *
 * The audit must never break the audited path: every append is wrapped by
 * the callers' runCatching, and the class itself only does synchronous,
 * allocation-bounded work — string fields, a capped list, one file write.
 */
class AuditLog(
    private val file: File,
    private val maxEntries: Int = MAX_ENTRIES,
    private val nowMs: () -> Long = System::currentTimeMillis,
    /** The live audit-retention window in days (0 = keep forever, subject to the cap). */
    private val retentionDays: () -> Int = { 0 },
) {

    private val lock = Any()

    // Declared before [entries]: load() runs in the entries initializer, and
    // declaration-order init (not lazy) is what keeps load() seeing it.
    private val listAdapter = AppJson.moshi.adapter<List<AuditEntry>>(
        Types.newParameterizedType(List::class.java, AuditEntry::class.java),
    )

    private var entries: List<AuditEntry> = load()

    /**
     * Failed-auth stamps per remote IP, for the [recordAuthFailure]
     * throttle: a credential-stuffing run must not be able to evict the
     * whole forensic trail at [MAX_ENTRIES] apiece. Bounded alongside the
     * trail itself.
     */
    private val authFailureStamps = HashMap<String, Long>()

    init {
        // The open-time sweep: entries the window already aged out never
        // reach the trail, and ids recorded before they existed are minted
        // now (persisted with the next append, like every load repair).
        synchronized(lock) {
            val kept = RetentionPolicy.pruneEntries(entries, { it.timestampMs }, nowMs(), retentionDays())
            val withIds = (kept ?: entries).map { entry ->
                if (entry.id.isEmpty()) entry.copy(id = UUID.randomUUID().toString()) else entry
            }
            if (kept != null || withIds != entries) {
                entries = withIds.take(maxEntries)
                persistLocked()
            }
        }
    }

    /** Append newest-first, evict past the cap, persist. */
    fun record(
        action: String,
        detail: String = "",
        outcome: String = AuditEntry.OUTCOME_OK,
        remoteIp: String = "",
        actorKind: String = "",
        role: String = "",
        sessionPrefix: String = "",
    ) {
        synchronized(lock) {
            entries = (
                listOf(
                    AuditEntry(
                        timestampMs = nowMs(),
                        action = action,
                        detail = detail,
                        outcome = outcome,
                        remoteIp = remoteIp,
                        id = UUID.randomUUID().toString(),
                        actorKind = actorKind,
                        role = role,
                        sessionPrefix = sessionPrefix,
                    ),
                ) + entries
                ).take(maxEntries)
            pruneRetentionLocked()
            persistLocked()
        }
    }

    /** An on-device UI action: actor `local`, role `admin` (the phone's own user holds the device). */
    fun recordLocal(action: String, detail: String = "") {
        record(
            action = action,
            detail = detail,
            outcome = AuditEntry.OUTCOME_OK,
            actorKind = AuditEntry.ACTOR_LOCAL,
            role = "admin",
        )
    }

    /**
     * A failed-auth entry (`auth.failed` / `login.failed`), throttled to
     * one per remote IP per [AUTH_FAILURE_THROTTLE_MS]: the request still
     * fails exactly as before — only the second and later trail entries
     * inside the window are dropped, so an attacker cannot flood the cap
     * and evict the very evidence of the attack. Successes never route
     * here and are never throttled.
     */
    fun recordAuthFailure(action: String, detail: String, remoteIp: String, actorKind: String = "", role: String = "") {
        val now = nowMs()
        synchronized(lock) {
            val last = authFailureStamps[remoteIp]
            if (last != null && now - last < AUTH_FAILURE_THROTTLE_MS) return
            if (authFailureStamps.size >= AUTH_FAILURE_IP_CAP && remoteIp !in authFailureStamps) {
                authFailureStamps.keys.firstOrNull()?.let { authFailureStamps.remove(it) }
            }
            authFailureStamps[remoteIp] = now
        }
        record(
            action = action,
            detail = detail,
            outcome = AuditEntry.OUTCOME_ERROR,
            remoteIp = remoteIp,
            actorKind = actorKind,
            role = role,
        )
    }

    /** Newest-first read, at most [limit] entries (null, zero, or negative = all). */
    fun entries(limit: Int? = null): List<AuditEntry> = synchronized(lock) {
        val list = entries
        if (limit == null || limit <= 0 || limit >= list.size) list else list.take(limit)
    }

    /**
     * One cursor page of the [query]-filtered trail, mirroring the event
     * feed's contract exactly: items strictly after [beforeId] in the
     * current order, [total] before paging, null when the anchor names no
     * entry in the filtered set. [limit] defaults to [DEFAULT_PAGE_LIMIT]
     * and clamps to the cap — the whole-trail read is [entries], and the
     * export passes [MAX_ENTRIES] explicitly.
     */
    fun query(
        query: AuditQuery = AuditQuery(),
        beforeId: String? = null,
        limit: Int? = null,
        newestFirst: Boolean = true,
    ): AuditPage? = synchronized(lock) {
        val filtered = entries.filter(query::matches)
        val ordered = if (newestFirst) filtered else filtered.reversed()
        val start = if (beforeId == null) {
            0
        } else {
            val anchor = ordered.indexOfFirst { it.id == beforeId }
            if (anchor < 0) return@synchronized null
            anchor + 1
        }
        val page = ordered.drop(start).take((limit ?: DEFAULT_PAGE_LIMIT).coerceIn(1, maxEntries))
        AuditPage(
            entries = page,
            total = filtered.size,
            nextBeforeId = if (page.isNotEmpty() && start + page.size < ordered.size) page.last().id else null,
        )
    }

    fun count(): Int = synchronized(lock) { entries.size }

    fun clear() {
        synchronized(lock) {
            entries = emptyList()
            persistLocked()
        }
    }

    /** Drops window-aged entries; caller holds [lock]. Only persists when something actually aged out (the caller's append persists anyway). */
    private fun pruneRetentionLocked() {
        val kept = RetentionPolicy.pruneEntries(entries, { it.timestampMs }, nowMs(), retentionDays())
        if (kept != null) entries = kept
    }

    private fun load(): List<AuditEntry> = file.readJsonOrDefault(
        listAdapter,
        emptyList(),
        warn = "Failed to read audit log; starting clean",
    )

    private fun persistLocked() {
        file.writeAtomicallyOrWarn(
            listAdapter.toJson(entries),
            warn = "Failed to persist audit log",
        )
    }

    companion object {
        /** Audit history cap: plenty for a review window, bounded on disk. */
        const val MAX_ENTRIES = 1000

        /** The list read's default page — the same 50 the event feed pages by. */
        const val DEFAULT_PAGE_LIMIT = 50

        /** One failed-auth entry per IP per window; the request itself is never slowed. */
        const val AUTH_FAILURE_THROTTLE_MS = 60_000L

        private const val AUTH_FAILURE_IP_CAP = 256
    }
}

/**
 * The audit export's CSV shape, single-homed: the server export route and
 * the on-device source's local export write byte-identical files from the
 * same entries (append-only columns after the historical five).
 */
object AuditCsvExport {

    /** The header row, byte-identical on every export surface. */
    const val HEADER = "timestamp,action,detail,outcome,ip,actorKind,role,sessionPrefix,id"

    /** The trail as CSV (ISO-8601 UTC stamps, RFC-4180 quoting via the one escaper). */
    fun csv(entries: List<AuditEntry>): String {
        val timestampFormat = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US)
        timestampFormat.timeZone = java.util.TimeZone.getTimeZone("UTC")
        val rows = entries.joinToString("\r\n") { entry ->
            listOf(
                timestampFormat.format(java.util.Date(entry.timestampMs)),
                entry.action,
                entry.detail,
                entry.outcome,
                entry.remoteIp,
                entry.actorKind,
                entry.role,
                entry.sessionPrefix,
                entry.id,
            ).joinToString(",") { DetectionEventCsv.escape(it) }
        }
        return if (rows.isEmpty()) HEADER else "$HEADER\r\n$rows"
    }
}
