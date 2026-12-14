package com.raulshma.lenscast.capture

import com.raulshma.lenscast.core.AuditActions
import com.raulshma.lenscast.streaming.web.AuditLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The detection-event log's one seam — the exact surface DetectionEventsScreen
 * consumes (the paged, filterable event list newest-first, ack/delete/clear
 * verbs, the loading + error + unread reads, and the one-event fetch the
 * detail route renders), as a plain interface. One interface, two backends
 * (the [com.raulshma.lenscast.camera.CameraConsole] pattern):
 *
 * - the **local** backend — [LocalEventsSource], this phone's file-backed
 *   [DetectionEventStore]; or
 * - the **remote** backend — [com.raulshma.lenscast.companion.console.RemoteEventsSource],
 *   the paired device's REST pages plus its live SSE lane.
 *
 * ORDER CONTRACT: [events] follows the order [applyFilter] selected
 * (newest-first by default; oldest-first reads the same retained log
 * backwards), accumulated one cursor page at a time ([loadOlder] appends
 * the next page behind the loaded ones). [totalCount] is the FILTERED total (what the current filter matches
 * in the retained log), [unreadCount] the retained log's unread count,
 * unfiltered — the badge's number. [applyFilter] swaps the filter facet set
 * and restarts paging at the first page; [refresh] re-reads the first pages
 * at the depth already loaded.
 *
 * Mutation gates: [canClear] / [canDelete] — clearing and deleting are
 * device-state writes, so a viewer-role pairing hides them; a token-paired
 * device hides delete/clear too (tokens may ack, never delete).
 * [canAck] stays open for viewer and token pairings alike (the device's own
 * role gate allows the ack lane). [clearNeedsConfirm] is true on both
 * backends: clearing is destructive wherever it lands (the local log is
 * app-private, but one mistyped tap must never wipe it unasked — the
 * parity rule from the web journal's confirmed clear). Data-driven
 * divergence owned by the source; the screen carries no backend branch.
 *
 * Failures surface on [error] (the last operation's readable message) instead
 * of being swallowed — the screen renders it with a retry. [isLoading]
 * tracks the in-flight page loads/transactions.
 */
interface EventsSource {

    /** The loaded event pages, NEWEST-FIRST (see the order contract above). */
    val events: StateFlow<List<DetectionEvent>>

    /** The filtered total: every retained event matching the current filter. */
    val totalCount: StateFlow<Int>

    /** Retained events nobody has triaged read yet (unfiltered). */
    val unreadCount: StateFlow<Int>

    /** True while a page load or a mutation transaction is in flight. */
    val isLoading: StateFlow<Boolean>

    /** The last failed operation's readable message; null when the last op landed. */
    val error: StateFlow<String?>

    /** Whether Clear renders at all (the role's deletion verdict). */
    val canClear: Boolean

    /** Whether row deletion renders at all (the role+credential verdict; defaults to [canClear]). */
    val canDelete: Boolean get() = canClear

    /** Whether ack/unack renders at all (viewer and token pairings both may ack). */
    val canAck: Boolean get() = true

    /** Whether Clear needs its confirm dialog before executing (remote wipe: yes; local log: no). */
    val clearNeedsConfirm: Boolean

    /**
     * A manual pull of the device's truth at the depth already loaded.
     * Local: re-reads the store (the live flow tails already keep the list
     * fresh). Remote: re-reads the first page through REST, so a pull also
     * reconciles deletions a missed SSE frame never delivered.
     */
    fun refresh()

    /**
     * Swaps the filter facet set (and the sort order: [newestFirst] = false
     * reads oldest-first) and restarts paging at the first page.
     */
    fun applyFilter(query: DetectionEventQuery, newestFirst: Boolean = true)

    /** Appends the next cursor page behind the loaded ones; a no-op at the end. */
    fun loadOlder()

    /** Clears the log. Caller-gated by [canClear]; remote clears only after the device confirms. */
    fun clear()

    /** Triages the named events read ([acknowledged] = true) or back to unread. Caller-gated by [canAck]. */
    fun setAcknowledged(ids: List<String>, acknowledged: Boolean)

    /** [setAcknowledged] over every retained event matching [query] (the bulk-ack-by-filter verb). */
    fun setAcknowledgedMatching(query: DetectionEventQuery, acknowledged: Boolean)

    /** Removes the named event rows (media files untouched). Caller-gated by [canDelete]. */
    fun deleteEvents(ids: List<String>)

    /** The one event with [id] for the detail route, or null when it is not retained. */
    suspend fun fetchEvent(id: String): DetectionEvent?

    /**
     * The filtered log as a downloadable document (`format` = `csv` | `json`),
     * honouring the current filter exactly like the server export route —
     * snapshots omitted, server column order. Null when this backend cannot
     * export (test doubles) or the fetch failed (see [error]).
     */
    suspend fun exportEvents(format: String): String? = null
}

/**
 * The detection-event log's LOCAL backend: [EventsSource] over this phone's
 * [DetectionEventStore] — cursor pages through
 * [DetectionEventStore.queryEvents], mutations through its
 * delete/ack verbs, and BOTH live tails ([DetectionEventStore.eventsFlow]
 * for record/update, [DetectionEventStore.mutationsFlow] for ack/delete/
 * clear) re-reading at the loaded depth, so a mutation made anywhere (web,
 * automation unlink, another surface) lands in the list without a restart.
 *
 * Clear persists the emptied log off-main and records the local audit action;
 * every backend confirms before clearing ([clearNeedsConfirm] = true), so a
 * mistyped tap never wipes the log unasked. Every mutation (and the sensitive
 * export read) records its `local.events.*` audit action through [auditLog]
 * when one is wired.
 */
class LocalEventsSource(
    private val store: DetectionEventStore,
    /** The scope the live store tails and the off-main I/O run on. */
    private val scope: CoroutineScope,
    /** The one audit trail; null in unit tests that don't assert the trail. */
    private val auditLog: AuditLog? = null,
) : EventsSource {

    private val _events = MutableStateFlow(emptyList<DetectionEvent>())
    override val events: StateFlow<List<DetectionEvent>> = _events.asStateFlow()

    private val _totalCount = MutableStateFlow(0)
    override val totalCount: StateFlow<Int> = _totalCount.asStateFlow()

    private val _unreadCount = MutableStateFlow(0)
    override val unreadCount: StateFlow<Int> = _unreadCount.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    override val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    override val error: StateFlow<String?> = _error.asStateFlow()

    /**
     * Pairs every store read with its publish, and wraps each mutation's
     * store write + re-read in the same critical section. The collectors,
     * [refresh], and the verbs run on different threads, and the flow's
     * last-write-wins would otherwise let a snapshot read before a clear
     * publish after the emptied one — resurrecting the wiped list.
     */
    private val publishLock = Any()

    /** The live filter the pages answer (guarded by [publishLock]). */
    private var currentQuery: DetectionEventQuery = DetectionEventQuery()

    /** How deep the list has paged (guarded by [publishLock]); the tails re-read to this depth. */
    private var loadedLimit: Int = PAGE_SIZE

    /** The next-page anchor of the last settled page (guarded by [publishLock]). */
    private var nextBeforeId: String? = null

    /** The sort direction of the loaded pages (guarded by [publishLock]). */
    private var newestFirst: Boolean = true

    override val canClear: Boolean = true
    override val clearNeedsConfirm: Boolean = true
    override val canDelete: Boolean = true
    override val canAck: Boolean = true

    init {
        synchronized(publishLock) { reloadLocked(loadedLimit) }
        // The live tails: every record/update (eventsFlow) and every
        // ack/delete/clear (mutationsFlow) re-reads the store at the loaded
        // depth — the flows carry the change, but the list is the render truth.
        scope.launch {
            store.eventsFlow.collect { reloadPreservingDepth() }
        }
        scope.launch {
            store.mutationsFlow.collect { reloadPreservingDepth() }
        }
    }

    override fun refresh() = reloadPreservingDepth()

    override fun applyFilter(query: DetectionEventQuery, newestFirst: Boolean) {
        synchronized(publishLock) {
            if (query == currentQuery && newestFirst == this.newestFirst) return
            currentQuery = query
            this.newestFirst = newestFirst
            loadedLimit = PAGE_SIZE
            reloadLocked(loadedLimit)
        }
        _error.value = null
    }

    override fun loadOlder() {
        synchronized(publishLock) {
            val anchor = nextBeforeId ?: return
            val page = store.queryEvents(currentQuery, anchor, PAGE_SIZE, newestFirst)
            if (page == null) {
                // The anchor left the filtered set between pages (deleted or
                // evicted): restart at the loaded depth instead of silently
                // stopping, and say so on the error line.
                _error.value = EventErrorCodes.PAGE_CHANGED
                reloadLocked(loadedLimit)
                return
            }
            val known = _events.value.mapTo(mutableSetOf()) { it.id }
            _events.value = _events.value + page.events.filterNot { it.id in known }
            loadedLimit += page.events.size
            _totalCount.value = page.total
            _unreadCount.value = page.unread
            nextBeforeId = page.nextBeforeId
        }
    }

    override fun clear() {
        scope.launch(Dispatchers.IO) {
            _isLoading.value = true
            try {
                synchronized(publishLock) {
                    store.clear()
                    loadedLimit = PAGE_SIZE
                    reloadLocked(loadedLimit)
                }
                auditLog?.let { runCatching { it.recordLocal(AuditActions.EVENTS_CLEAR) } }
                _error.value = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _error.value = readableError(e)
            } finally {
                _isLoading.value = false
            }
        }
    }

    override fun setAcknowledged(ids: List<String>, acknowledged: Boolean) {
        if (ids.isEmpty()) return
        scope.launch(Dispatchers.IO) {
            _isLoading.value = true
            try {
                val changed = synchronized(publishLock) {
                    store.setAcknowledged(ids, acknowledged).also { reloadLocked(loadedLimit) }
                }
                _error.value = null
                if (changed.isNotEmpty()) {
                    auditLog?.let {
                        runCatching {
                            it.recordLocal(AuditActions.EVENTS_ACK, ids.joinToString(",").take(MAX_AUDIT_DETAIL))
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _error.value = readableError(e)
            } finally {
                _isLoading.value = false
            }
        }
    }

    override fun setAcknowledgedMatching(query: DetectionEventQuery, acknowledged: Boolean) {
        scope.launch(Dispatchers.IO) {
            _isLoading.value = true
            try {
                val changed = synchronized(publishLock) {
                    store.acknowledgeMatching(query, acknowledged).also { reloadLocked(loadedLimit) }
                }
                _error.value = null
                if (changed.isNotEmpty()) {
                    auditLog?.let {
                        runCatching {
                            it.recordLocal(
                                AuditActions.EVENTS_ACK,
                                changed.joinToString(",") { it.id }.take(MAX_AUDIT_DETAIL),
                            )
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _error.value = readableError(e)
            } finally {
                _isLoading.value = false
            }
        }
    }

    override fun deleteEvents(ids: List<String>) {
        if (ids.isEmpty()) return
        scope.launch(Dispatchers.IO) {
            _isLoading.value = true
            try {
                val removed = synchronized(publishLock) {
                    store.deleteEvents(ids).also { reloadLocked(loadedLimit) }
                }
                _error.value = null
                if (removed.isNotEmpty()) {
                    auditLog?.let {
                        runCatching {
                            it.recordLocal(AuditActions.EVENTS_DELETE, removed.joinToString(",").take(MAX_AUDIT_DETAIL))
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _error.value = readableError(e)
            } finally {
                _isLoading.value = false
            }
        }
    }

    override suspend fun fetchEvent(id: String): DetectionEvent? =
        withContext(Dispatchers.IO) { store.eventById(id) }

    /**
     * The local export: the filtered retained log in the server export's own
     * shapes (same columns/order, snapshots omitted) — built here off the
     * store so the on-device file matches the web download byte conventions.
     * Audited as a sensitive read (`local.events.export`).
     */
    override suspend fun exportEvents(format: String): String? = withContext(Dispatchers.IO) {
        try {
            val query = synchronized(publishLock) { currentQuery }
            val events = synchronized(publishLock) { store.allEvents().filter(query::matches) }
            val text = if (format.equals("json", ignoreCase = true)) {
                DetectionEventExport.json(events)
            } else {
                DetectionEventExport.csv(events)
            }
            auditLog?.let { runCatching { it.recordLocal(AuditActions.EVENTS_EXPORT, format) } }
            _error.value = null
            text
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _error.value = readableError(e)
            null
        }
    }

    /** One depth-preserving re-read; caller pairs it with [publishLock] discipline. */
    private fun reloadPreservingDepth() {
        synchronized(publishLock) { reloadLocked(loadedLimit) }
    }

    /** Reads one page of [currentQuery] at [limit] and publishes it. Caller holds [publishLock]. */
    private fun reloadLocked(limit: Int) {
        val page = store.queryEvents(currentQuery, null, limit, newestFirst) ?: return
        _events.value = page.events
        _totalCount.value = page.total
        _unreadCount.value = page.unread
        nextBeforeId = page.nextBeforeId
    }

    companion object {
        /** One cursor page: the screen's first load and each load-older step. */
        const val PAGE_SIZE = 50

        private const val MAX_AUDIT_DETAIL = 180
    }
}

/**
 * The error line's coded messages: the sources emit codes, never user copy,
 * and the screen maps each code to its localized string (raw exception
 * messages still ride through verbatim — they are system text, not authored
 * copy). Authored sentences at the seam would be untranslatable and slip
 * the hardcoded-string guard.
 */
object EventErrorCodes {
    /** The loaded page's anchor left the filtered set mid-paging; the list re-read from the top. */
    const val PAGE_CHANGED = "error.page_changed"

    /** The paired device refused the remote clear. */
    const val CLEAR_REFUSED = "error.clear_refused"
}

/** The readable form of an operation failure for the error line. */
internal fun readableError(error: Exception): String =
    error.message?.takeIf { it.isNotBlank() } ?: error.javaClass.simpleName


/**
 * The suppressed-episode record's seam — the events screen's second tab:
 * the rolling list of episodes the ML gate suppressed, each entry's snapshot
 * on demand, and the confirmed clear. One interface, two backends: the local
 * [SuppressedEpisodeStore] (this phone's coordinator-owned record) and the
 * paired device's `/api/detection/suppressed` routes (remote backend in the
 * companion console package).
 */
interface SuppressedSource {

    /** The record, NEWEST-FIRST. */
    val episodes: StateFlow<List<SuppressedEpisode>>

    /** Whether the clear affordance renders (local always; remote admin/non-token only). */
    val canClear: Boolean

    /** True while a load/clear is in flight. */
    val isLoading: StateFlow<Boolean>

    /** The last failed operation's readable message; null when the last op landed. */
    val error: StateFlow<String?>

    /** Re-reads the record (local: the store's index; remote: the list route). */
    fun refresh()

    /** Empties the record, snapshots included. Caller-gated by [canClear]. */
    fun clear()

    /** One entry's snapshot, base64 JPEG; null for an unknown id or an entry without one. */
    suspend fun snapshotBase64(id: String): String?
}

/**
 * The suppressed record's LOCAL backend over the coordinator-owned
 * [SuppressedEpisodeStore] — resolved through [storeProvider] because the
 * composition root builds the store inside the DetectionCoordinator (one
 * instance per process; a second store over the same directory would fork
 * the record). The store has no live flow, so [refresh] is the read; the
 * screen pulls it on entry and on its refresh affordance.
 */
class LocalSuppressedSource(
    private val storeProvider: () -> SuppressedEpisodeStore?,
    /** The scope the off-main reads/clear run on. */
    private val scope: CoroutineScope,
) : SuppressedSource {

    private val _episodes = MutableStateFlow(storeProvider()?.entries().orEmpty())
    override val episodes: StateFlow<List<SuppressedEpisode>> = _episodes.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    override val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    override val error: StateFlow<String?> = _error.asStateFlow()

    override val canClear: Boolean = true

    override fun refresh() {
        scope.launch(Dispatchers.IO) {
            _isLoading.value = true
            try {
                _episodes.value = storeProvider()?.entries().orEmpty()
                _error.value = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _error.value = readableError(e)
            } finally {
                _isLoading.value = false
            }
        }
    }

    override fun clear() {
        scope.launch(Dispatchers.IO) {
            _isLoading.value = true
            try {
                storeProvider()?.clear()
                _episodes.value = storeProvider()?.entries().orEmpty()
                _error.value = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _error.value = readableError(e)
            } finally {
                _isLoading.value = false
            }
        }
    }

    override suspend fun snapshotBase64(id: String): String? =
        withContext(Dispatchers.IO) { storeProvider()?.snapshot(id) }
}
