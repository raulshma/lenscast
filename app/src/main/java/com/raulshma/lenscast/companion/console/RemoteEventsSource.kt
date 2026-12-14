package com.raulshma.lenscast.companion.console

import com.raulshma.lenscast.capture.DetectionEvent
import com.raulshma.lenscast.capture.DetectionEventClip
import com.raulshma.lenscast.capture.DetectionEventQuery
import com.raulshma.lenscast.capture.EventsSource
import com.raulshma.lenscast.capture.SuppressedEpisode
import com.raulshma.lenscast.capture.SuppressedSource
import com.raulshma.lenscast.capture.readableError
import com.raulshma.lenscast.companion.client.LenscastApiClient
import com.raulshma.lenscast.companion.client.dto.DetectionEventFilter
import com.raulshma.lenscast.companion.client.dto.RemoteDetectionEvent
import com.raulshma.lenscast.companion.session.DeviceSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The detection-event log's REMOTE backend: [EventsSource] over the paired
 * device — cursor pages through `GET /api/detection/events` (the full facet
 * set + `beforeId`), the ack/delete verbs on their REST routes, and the
 * session's live SSE feed merged into the loaded pages as upserts (the
 * buffer's dedupe makes a live frame beside a REST page one row, never two).
 * Built by [com.raulshma.lenscast.companion.di.CompanionGraph.eventsSource],
 * cached per device like the gallery source.
 *
 * Lifecycle/visibility contract: the source never starts or stops the
 * session — the console screen owns that lifecycle. It is self-sufficient
 * for a DEEP-LINKED visit with no live link: construction fires one
 * [DeviceSession.manualDetectionPoll] (the buffer's page merge, which works
 * on an IDLE session) plus its own first REST page, so the screen opens on
 * the device's newest events either way.
 *
 * Ordering: every publish is NEWEST-FIRST (the [EventsSource] order
 * contract), whether the row arrived by REST page or by live frame.
 *
 * Deletions are honored two ways: the SSE lane's named `deleted`/`cleared`
 * frames empty the session buffer (see DeviceSession), and the disappearance
 * sync below removes those ids from the loaded pages; locally confirmed
 * deletes tombstone their ids so a poll page captured before the delete
 * cannot resurrect them. Ack answers likewise override the buffered copy
 * until the next REST page lands. (Disappearance sync pauses while the
 * buffer sits at its 200 cap, where an absent id may be cap eviction
 * rather than a delete.)
 *
 * Clear: [DeviceSession.clearDetectionFeed] runs only after the device
 * confirmed `DELETE /api/detection/events`, single-flight; a follow-up
 * [DeviceSession.reconcileDetectionFeedAfterClear] closes the clear
 * boundary against in-flight pre-delete frames. Failures land on [error]
 * instead of vanishing. Role gates: [canClear]/[canDelete] hide the
 * destructive verbs for viewer pairings AND token credentials (tokens may
 * ack, never delete); [canAck] stays open to both.
 */
class RemoteEventsSource(
    private val session: DeviceSession,
    /**
     * The device's JSON client (the roster snapshot + live credentials, the
     * tab factories' idiom); null when the roster lost the device — the feed
     * still renders whatever the session holds, and the verbs no-op.
     */
    private val api: LenscastApiClient?,
    /** The roster role's clear verdict (admin pairings only; tokens excluded by the factory). */
    override val canClear: Boolean,
    /** The scope the page loads, merges, and verbs run on. */
    private val scope: CoroutineScope,
    /** The delete verdict (defaults to [canClear]; the factory pins token pairings false). */
    override val canDelete: Boolean = canClear,
    /** The ack verdict (viewer and token pairings may ack; false only without a client). */
    override val canAck: Boolean = true,
) : EventsSource {

    // The remote wipe empties the DEVICE's persisted log permanently — the
    // confirm dialog (the events tab's single-homed copy) guards it.
    override val clearNeedsConfirm: Boolean = true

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

    /** Serializes page loads and verbs so two transactions never interleave a publish. */
    private val opMutex = Mutex()

    /** Guards the merge bookkeeping below (feed tail vs. verb threads). */
    private val mergeLock = Any()

    /** The live filter the pages answer (guarded by [mergeLock]). */
    private var currentQuery: DetectionEventQuery = DetectionEventQuery()

    /** The sort direction the pages/merges follow. */
    @Volatile
    private var newestFirstState: Boolean = true

    /** This list in the current sort direction (the order contract's remote enforcement). */
    private fun List<DetectionEvent>.orderedForCurrent(): List<DetectionEvent> =
        if (newestFirstState) newestFirst() else newestFirst().reversed()

    /** The next-page anchor of the last settled page (guarded by [mergeLock]). */
    private var nextBeforeId: String? = null

    /** Ids this source deleted and the lane hasn't caught up with yet (guarded by [mergeLock]). */
    private val tombstones = mutableSetOf<String>()

    /** Locally confirmed ack stamps winning over the buffered copy (guarded by [mergeLock]). */
    private val ackOverrides = mutableMapOf<String, Long?>()

    /** The session feed's ids at its last emission — the disappearance sync's baseline. */
    private var previousFeedIds: Set<String> = emptySet()

    private val clearInFlight = AtomicBoolean(false)

    init {
        // Live tail: every session-feed emission (SSE upsert, poll merge,
        // deleted/cleared frame) folds into the loaded pages.
        scope.launch {
            session.detectionEvents.collect { feed -> mergeLiveFeed(feed) }
        }
        // Deep-link seed: the session poll (buffer truth) plus this source's
        // own first REST page (the filtered truth), deduped by id.
        scope.launch {
            session.manualDetectionPoll()
            reloadFirstPage(replace = false)
        }
    }

    override fun refresh() {
        scope.launch {
            session.manualDetectionPoll()
            reloadFirstPage(replace = false)
        }
    }

    override fun applyFilter(query: DetectionEventQuery, newestFirst: Boolean) {
        synchronized(mergeLock) {
            currentQuery = query
            newestFirstState = newestFirst
        }
        scope.launch { reloadFirstPage(replace = true) }
    }

    override fun loadOlder() {
        scope.launch { loadOlderPage() }
    }

    override fun clear() {
        val client = api ?: return
        if (!canClear) return
        // Single-flight: a second tap while the round trip runs is dropped,
        // not queued behind a wipe that already reflects the first.
        if (!clearInFlight.compareAndSet(false, true)) return
        scope.launch {
            try {
                val answer = client.clearDetectionEvents()
                if (answer.success) {
                    // The device log is emptied — mirror it in the session's
                    // feed right away instead of waiting for the lane's next
                    // poll refresh to reconcile (the wave-4 buffer-clear seam).
                    session.clearDetectionFeed()
                    synchronized(mergeLock) {
                        tombstones += _events.value.map { it.id }
                        _events.value = emptyList()
                        _totalCount.value = 0
                        _unreadCount.value = 0
                        nextBeforeId = null
                    }
                    _error.value = null
                    // Then close the clear boundary: one post-clear GET
                    // replaces the buffer with the device's emptied truth,
                    // scrubbing any pre-delete frame the SSE lane was still
                    // delivering across the wipe (see
                    // DeviceSession.reconcileDetectionFeedAfterClear). The
                    // tombstones above keep such a frame out of this list
                    // even if the reconcile page predates the wipe.
                    session.reconcileDetectionFeedAfterClear()
                } else {
                    _error.value = com.raulshma.lenscast.capture.EventErrorCodes.CLEAR_REFUSED
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _error.value = readableError(e)
            } finally {
                clearInFlight.set(false)
            }
        }
    }

    override fun setAcknowledged(ids: List<String>, acknowledged: Boolean) {
        val client = api ?: return
        if (!canAck || ids.isEmpty()) return
        scope.launch {
            opMutex.withLock {
                _isLoading.value = true
                try {
                    client.ackDetectionEvents(ids = ids, acknowledged = acknowledged)
                    val stamp = if (acknowledged) System.currentTimeMillis() else null
                    synchronized(mergeLock) {
                        ids.forEach { ackOverrides[it] = stamp }
                        val flipped = _events.value.count {
                            it.id in ids && ((it.acknowledgedAtMs != null) != acknowledged)
                        }
                        _events.value = _events.value.map { event ->
                            if (event.id in ids) event.copy(acknowledgedAtMs = stamp) else event
                        }
                        _unreadCount.value = if (acknowledged) {
                            (_unreadCount.value - flipped).coerceAtLeast(0)
                        } else {
                            _unreadCount.value + flipped
                        }
                    }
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
    }

    override fun setAcknowledgedMatching(query: DetectionEventQuery, acknowledged: Boolean) {
        val client = api ?: return
        if (!canAck) return
        scope.launch {
            opMutex.withLock {
                _isLoading.value = true
                try {
                    client.ackDetectionEvents(
                        acknowledged = acknowledged,
                        filter = query.toFilterDto(),
                    )
                    val stamp = if (acknowledged) System.currentTimeMillis() else null
                    synchronized(mergeLock) {
                        val matching = _events.value.filter { query.matches(it) }
                        matching.forEach { ackOverrides[it.id] = stamp }
                        _events.value = _events.value.map { event ->
                            if (query.matches(event)) event.copy(acknowledgedAtMs = stamp) else event
                        }
                        _unreadCount.value = if (acknowledged) {
                            (_unreadCount.value - matching.size).coerceAtLeast(0)
                        } else {
                            _unreadCount.value + matching.size
                        }
                    }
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
    }

    override fun deleteEvents(ids: List<String>) {
        val client = api ?: return
        if (!canDelete || ids.isEmpty()) return
        scope.launch {
            opMutex.withLock {
                _isLoading.value = true
                try {
                    val deleted = if (ids.size == 1) {
                        client.deleteDetectionEvent(ids.single()).deletedIds.ifEmpty { ids }
                    } else {
                        client.batchDeleteDetectionEvents(ids).deletedIds.ifEmpty { ids }
                    }
                    synchronized(mergeLock) {
                        tombstones += deleted
                        val removedUnread = _events.value.count {
                            it.id in deleted && it.acknowledgedAtMs == null
                        }
                        _events.value = _events.value.filterNot { it.id in deleted }
                        _totalCount.value = (_totalCount.value - deleted.size).coerceAtLeast(0)
                        _unreadCount.value = (_unreadCount.value - removedUnread).coerceAtLeast(0)
                    }
                    session.removeDetectionEvents(deleted)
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
    }

    override suspend fun fetchEvent(id: String): DetectionEvent? {
        _events.value.firstOrNull { it.id == id }?.let { return it }
        val client = api ?: return null
        return try {
            client.getDetectionEvent(id).toDetectionEvent()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _error.value = readableError(e)
            null
        }
    }

    /** The device-side export under the current filter — the server audits this sensitive read itself. */
    override suspend fun exportEvents(format: String): String? {
        val client = api ?: return null
        val query = synchronized(mergeLock) { currentQuery }
        val order = if (newestFirstState) "newest" else "oldest"
        return try {
            client.exportDetectionEvents(
                format = format,
                type = query.type,
                zones = query.zones.ifEmpty { null },
                labels = query.labels.ifEmpty { null },
                actions = query.actions.ifEmpty { null },
                gateOutcome = query.gateOutcome,
                hasClip = query.hasClip,
                hasPhoto = query.hasPhoto,
                acknowledged = query.acknowledged,
                q = query.query,
                fromMs = query.fromMs,
                toMs = query.toMs,
                order = order,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _error.value = readableError(e)
            null
        }
    }

    // ── Paging ──

    /**
     * The current filter's first page from REST. [replace] (a filter swap)
     * drops the loaded pages for the new facet's first page; the merge form
     * (seed/refresh) unions the page into the loaded rows instead — a live
     * SSE frame that landed while the GET was in flight must not be
     * overwritten by the page that predates it.
     */
    private suspend fun reloadFirstPage(replace: Boolean) {
        val client = api ?: return
        opMutex.withLock {
            _isLoading.value = true
            try {
                val query = synchronized(mergeLock) { currentQuery }
                val order = if (newestFirstState) "newest" else "oldest"
                val page = client.getDetectionEvents(
                    limit = PAGE_SIZE,
                    type = query.type,
                    zones = query.zones.ifEmpty { null },
                    labels = query.labels.ifEmpty { null },
                    actions = query.actions.ifEmpty { null },
                    gateOutcome = query.gateOutcome,
                    hasClip = query.hasClip,
                    hasPhoto = query.hasPhoto,
                    acknowledged = query.acknowledged,
                    q = query.query,
                    fromMs = query.fromMs,
                    toMs = query.toMs,
                    order = order,
                )
                synchronized(mergeLock) {
                    tombstones.clear()
                    ackOverrides.clear()
                    val pageEvents = page.events.map { it.toDetectionEvent() }
                    _events.value = if (replace) {
                        pageEvents.orderedForCurrent()
                    } else {
                        // Page rows win per id; live rows the page predates
                        // (or never carried) survive beside them.
                        (pageEvents + _events.value)
                            .associateBy { it.id }.values.toList().orderedForCurrent()
                    }
                    _totalCount.value = page.total
                    _unreadCount.value = page.unread
                    nextBeforeId = page.nextBeforeId
                }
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

    /** The next cursor page behind the loaded ones. */
    private suspend fun loadOlderPage() {
        val client = api ?: return
        opMutex.withLock {
            val (query, anchor) = synchronized(mergeLock) { currentQuery to nextBeforeId }
            val order = if (newestFirstState) "newest" else "oldest"
            anchor ?: return@withLock
            _isLoading.value = true
            try {
                val page = client.getDetectionEvents(
                    limit = PAGE_SIZE,
                    type = query.type,
                    zones = query.zones.ifEmpty { null },
                    labels = query.labels.ifEmpty { null },
                    actions = query.actions.ifEmpty { null },
                    gateOutcome = query.gateOutcome,
                    hasClip = query.hasClip,
                    hasPhoto = query.hasPhoto,
                    acknowledged = query.acknowledged,
                    q = query.query,
                    fromMs = query.fromMs,
                    toMs = query.toMs,
                    order = order,
                    beforeId = anchor,
                )
                synchronized(mergeLock) {
                    val known = _events.value.mapTo(mutableSetOf()) { it.id }
                    val fresh = page.events.map { it.toDetectionEvent() }
                        .filter { it.id !in known && it.id !in tombstones }
                    _events.value = (_events.value + fresh).orderedForCurrent()
                    _totalCount.value = page.total
                    _unreadCount.value = page.unread
                    nextBeforeId = page.nextBeforeId
                }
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

    // ── Live feed merge ──

    /**
     * Folds one session-feed emission into the loaded pages: upserts replace
     * in place (deduped by id), rows the current filter no longer matches
     * leave, locally tombstoned/acked rows keep this source's newer verdict,
     * and ids that vanished from a below-cap feed (a server-side delete or
     * clear the lane just applied) leave with the buffer.
     */
    private fun mergeLiveFeed(feed: List<RemoteDetectionEvent>) {
        val mapped = feed.map { it.toDetectionEvent() }
        synchronized(mergeLock) {
            val query = currentQuery
            val vanished = if (feed.size < FEED_BUFFER_CAP) {
                previousFeedIds - mapped.mapTo(mutableSetOf()) { it.id }
            } else {
                emptySet()
            }
            previousFeedIds = mapped.mapTo(mutableSetOf()) { it.id }
            var list = _events.value.filterNot { it.id in tombstones || it.id in vanished }
            for (raw in mapped) {
                if (raw.id in tombstones) continue
                val event = if (raw.id in ackOverrides) {
                    raw.copy(acknowledgedAtMs = ackOverrides[raw.id])
                } else {
                    raw
                }
                list = if (!query.matches(event)) {
                    list.filterNot { it.id == event.id }
                } else if (list.any { it.id == event.id }) {
                    list.map { if (it.id == event.id) event else it }
                } else {
                    list + event
                }
            }
            _events.value = list.orderedForCurrent()
        }
    }

    private companion object {
        const val PAGE_SIZE = 50

        /** The session buffer's cap: at it, a vanished id may be eviction, not a delete. */
        const val FEED_BUFFER_CAP = 200
    }
}

/** The wire filter twin of one [DetectionEventQuery] (the bulk-ack/export facets). */
internal fun DetectionEventQuery.toFilterDto(): DetectionEventFilter = DetectionEventFilter(
    type = type,
    zones = zones,
    labels = labels,
    actions = actions,
    gateOutcome = gateOutcome,
    hasClip = hasClip,
    hasPhoto = hasPhoto,
    acknowledged = acknowledged,
    q = query,
    fromMs = fromMs,
    toMs = toMs,
)

/**
 * The pure wire→domain projection: one device event onto the capture
 * package's log model, so the screen consumes [DetectionEvent] against both
 * backends. JVM-pure (both ends are Moshi data classes). The dashboard
 * deep-link `url` field is dropped — it points at the device's web
 * dashboard, which this screen replaces.
 */
internal fun RemoteDetectionEvent.toDetectionEvent(): DetectionEvent = DetectionEvent(
    id = id,
    type = type,
    source = source,
    timestampMs = timestampMs,
    snapshotJpegBase64 = snapshotJpegBase64,
    dispatchedActions = dispatchedActions,
    zones = zones,
    labels = labels,
    clipMediaId = clipMediaId,
    clipFileName = clipFileName,
    clips = clips.map { DetectionEventClip(it.clipMediaId, it.clipFileName) },
    photoId = photoId,
    photoFileName = photoFileName,
    changedCells = changedCells,
    threshold = threshold,
    durationMs = durationMs,
    peakChangedCells = peakChangedCells,
    gateOutcome = gateOutcome,
    gateReason = gateReason,
    labelScores = labelScores,
    value = value,
    acknowledgedAtMs = acknowledgedAtMs,
)

/**
 * The [EventsSource] order contract's remote half: NEWEST-FIRST, enforced
 * at the seam. Pure and JVM-tested.
 */
internal fun List<DetectionEvent>.newestFirst(): List<DetectionEvent> =
    sortedByDescending { it.timestampMs }

/**
 * The suppressed record's REMOTE backend over the paired device's
 * `/api/detection/suppressed` routes: the list read, the per-entry snapshot
 * fetch, and the admin-only clear (a token pairing pins [canClear] false —
 * the device's DELETE is a write a token never carries).
 */
class RemoteSuppressedSource(
    /** The device's JSON client; null when the roster lost the device. */
    private val api: LenscastApiClient?,
    /** The roster+credential clear verdict (admin, non-token pairings only). */
    override val canClear: Boolean,
    /** The scope the reads/clear run on. */
    private val scope: CoroutineScope,
) : SuppressedSource {

    private val _episodes = MutableStateFlow(emptyList<SuppressedEpisode>())
    override val episodes: StateFlow<List<SuppressedEpisode>> = _episodes.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    override val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    override val error: StateFlow<String?> = _error.asStateFlow()

    init {
        refresh()
    }

    override fun refresh() {
        val client = api ?: return
        scope.launch(Dispatchers.IO) {
            _isLoading.value = true
            try {
                _episodes.value = client.getSuppressedEpisodes().entries.map { it.toDomain() }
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
        val client = api ?: return
        if (!canClear) return
        scope.launch(Dispatchers.IO) {
            _isLoading.value = true
            try {
                client.clearSuppressedEpisodes()
                _episodes.value = emptyList()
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

    override suspend fun snapshotBase64(id: String): String? {
        val client = api ?: return null
        return try {
            client.getSuppressedSnapshot(id).snapshotJpegBase64
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _error.value = readableError(e)
            null
        }
    }

    private fun com.raulshma.lenscast.companion.client.dto.RemoteSuppressedEpisode.toDomain() =
        SuppressedEpisode(
            id = id,
            timestampMs = timestampMs,
            labels = labels,
            zones = zones,
            changedCells = changedCells,
            threshold = threshold,
        )
}
