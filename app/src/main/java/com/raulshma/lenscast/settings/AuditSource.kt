package com.raulshma.lenscast.settings

import com.raulshma.lenscast.companion.client.dto.RemoteAuditEntry
import com.raulshma.lenscast.companion.console.AuditBlock
import com.raulshma.lenscast.streaming.model.AuditEntryDto
import com.raulshma.lenscast.streaming.web.AuditEntry
import com.raulshma.lenscast.streaming.web.AuditLog
import com.raulshma.lenscast.streaming.web.AuditQuery
import com.raulshma.lenscast.streaming.web.AuditCsvExport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The LOCAL audit trail's seam — the on-device twin of the remote
 * diagnostics audit card: cursor-paged reads over this phone's [AuditLog],
 * the load-more widening the shared [AuditCard] renders, the clear (which
 * reopens the trail with its own `local.audit.clear` entry), and the CSV
 * export built locally in the server's column shape.
 *
 * The page rides the same [AuditBlock] the remote card consumes, mapped
 * entry-for-entry ([AuditEntry] → [RemoteAuditEntry] is field-identical),
 * so one card renders both trails.
 */
interface AuditSource {

    /** The loaded audit page (newest-first) with its paging flags. */
    val entries: StateFlow<AuditBlock>

    /** The last failed operation's readable message; null when the last op landed. */
    val error: StateFlow<String?>

    /** Widens the page by one cursor page behind the loaded entries. */
    fun loadMore()

    /** Re-reads the trail at the depth already loaded. */
    fun refresh()

    /** Swaps the filter facet set and re-reads the first page under it. */
    fun applyFilter(query: AuditQuery)

    /**
     * Clears the trail, then records `local.audit.clear` — so the fresh
     * trail opens with the clear entry itself (a cleared log reads as
     * cleared, never silently empty), exactly the server route's shape.
     */
    fun clear()

    /** The whole trail as CSV text in the server export's columns. */
    suspend fun exportCsv(): String
}

/**
 * [AuditSource] over the graph's one [AuditLog]: cursor pages through
 * [AuditLog.query] (50 at a time, `beforeId` of the last loaded entry),
 * every read off-main (the log persists synchronously).
 */
class LocalAuditSource(
    private val auditLog: AuditLog,
    /** The scope the reads/clear/export run on. */
    private val scope: CoroutineScope,
) : AuditSource {

    private val _entries = MutableStateFlow(AuditBlock(emptyList(), 0, PAGE_SIZE, exhausted = true))
    override val entries: StateFlow<AuditBlock> = _entries.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    override val error: StateFlow<String?> = _error.asStateFlow()

    /** The live filter the pages answer. */
    @Volatile
    private var currentQuery: AuditQuery = AuditQuery()

    init {
        refresh()
    }

    override fun loadMore() {
        val current = _entries.value
        if (current.loadingMore || current.exhausted) return
        val anchor = current.entries.lastOrNull()?.id?.takeIf { it.isNotEmpty() } ?: return
        // Claim the page synchronously, before the launch: two rapid taps
        // must not both pass the guard and double-fetch the same cursor.
        _entries.value = current.copy(loadingMore = true)
        scope.launch(Dispatchers.IO) {
            try {
                val page = auditLog.query(currentQuery, anchor, PAGE_SIZE)
                if (page == null) {
                    // The anchor left the trail between pages: re-read at depth.
                    reloadAtDepth()
                    return@launch
                }
                val known = _entries.value.entries.mapTo(mutableSetOf()) { it.id }
                val merged = _entries.value.entries +
                    page.entries.filterNot { it.id in known }.map { it.toRemoteAuditEntry() }
                _entries.value = AuditBlock(
                    entries = merged,
                    total = page.total,
                    limit = merged.size,
                    exhausted = page.nextBeforeId == null,
                )
                _error.value = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _error.value = readable(e)
                _entries.value = _entries.value.copy(loadingMore = false)
            }
        }
    }

    override fun refresh() {
        scope.launch(Dispatchers.IO) { reloadAtDepth() }
    }

    override fun applyFilter(query: AuditQuery) {
        if (query == currentQuery) return
        currentQuery = query
        _entries.value = _entries.value.copy(entries = emptyList(), total = 0, exhausted = true)
        refresh()
    }

    override fun clear() {
        scope.launch(Dispatchers.IO) {
            try {
                auditLog.clear()
                // The clear audits itself into the fresh trail (the server
                // route's shape): the reopened page's first entry IS this
                // clear, so the wipe can never read as a silent empty log.
                auditLog.recordLocal(com.raulshma.lenscast.core.AuditActions.AUDIT_CLEAR)
                reloadAtDepth()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _error.value = readable(e)
            }
        }
    }

    override suspend fun exportCsv(): String = withContext(Dispatchers.IO) {
        // The whole filtered trail (the cap bounds it), in the server
        // export's single-homed CSV shape.
        val all = auditLog.query(currentQuery, null, AuditLog.MAX_ENTRIES)?.entries.orEmpty()
        AuditCsvExport.csv(all)
    }

    /** Re-reads the first [depth] entries and publishes them as the page. */
    private fun reloadAtDepth() {
        val depth = _entries.value.entries.size.coerceAtLeast(PAGE_SIZE)
        try {
            val page = auditLog.query(currentQuery, null, depth) ?: return
            _entries.value = AuditBlock(
                entries = page.entries.map { it.toRemoteAuditEntry() },
                total = page.total,
                limit = depth,
                exhausted = page.nextBeforeId == null,
            )
            _error.value = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _error.value = readable(e)
        }
    }

    private fun readable(error: Exception): String =
        error.message?.takeIf { it.isNotBlank() } ?: error.javaClass.simpleName

    companion object {
        /** One cursor page of the trail (the remote card's page size). */
        const val PAGE_SIZE = 50

    }
}

/** The local trail's entry onto the wire type the shared audit card renders. */
internal fun AuditEntry.toRemoteAuditEntry(): RemoteAuditEntry = AuditEntryDto(
    timestampMs = timestampMs,
    action = action,
    detail = detail,
    outcome = outcome,
    remoteIp = remoteIp,
    id = id,
    actorKind = actorKind,
    role = role,
    sessionPrefix = sessionPrefix,
)
