package com.raulshma.lenscast.companion.console

import android.app.Activity
import com.raulshma.lenscast.camera.CameraSettingsEditor
import com.raulshma.lenscast.camera.model.CameraSettings
import com.raulshma.lenscast.camera.model.GridStyle
import com.raulshma.lenscast.camera.model.PhotoAspectRatio
import com.raulshma.lenscast.camera.model.PhotoCapturePlan
import com.raulshma.lenscast.camera.model.PhotoResolution
import com.raulshma.lenscast.camera.model.QuickSettingCatalog
import com.raulshma.lenscast.camera.model.QuickSettingType
import com.raulshma.lenscast.camera.model.SelfTimerMode
import com.raulshma.lenscast.capture.ml.DownloadedModelStore
import com.raulshma.lenscast.capture.motion.MotionCounters
import com.raulshma.lenscast.companion.client.LenscastApiClient
import com.raulshma.lenscast.companion.client.dto.AllSettings
import com.raulshma.lenscast.companion.client.dto.AuthConfigInfo
import com.raulshma.lenscast.companion.client.dto.MotionCounters as MotionCountersDto
import com.raulshma.lenscast.companion.client.dto.RemoteCameraSettings
import com.raulshma.lenscast.companion.client.dto.SettingsUpdate
import com.raulshma.lenscast.companion.client.dto.StreamingSettings
import com.raulshma.lenscast.core.SecretUpdate
import com.raulshma.lenscast.core.parseEnum
import com.raulshma.lenscast.data.SettingPref
import com.raulshma.lenscast.data.SettingsDataStore
import com.raulshma.lenscast.data.StreamAuthSettings
import com.raulshma.lenscast.data.authSettingsPref
import com.raulshma.lenscast.data.cameraSettingsPref
import com.raulshma.lenscast.settings.SettingsCapabilities
import com.raulshma.lenscast.settings.SettingsLane
import com.raulshma.lenscast.settings.SettingsLanes
import com.raulshma.lenscast.settings.SettingsSource
import com.raulshma.lenscast.streaming.rtsp.RtspInputFormat
import com.raulshma.lenscast.streaming.web.StreamingFieldCatalog
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The settings screens' REMOTE backend: [SettingsSource] over the paired
 * device's settings document — `GET /api/settings` on a beat (the whole
 * camera + streaming doc), `PUT /api/settings` for every device-side write,
 * and `GET/PUT /api/auth/config` for the credential section. Built by
 * [com.raulshma.lenscast.companion.di.CompanionGraph.settingsSource], cached
 * per device beside the other sources.
 *
 * **The lane partition** ([SettingsLanes], as bound HERE):
 *
 * - **Device-side** prefs ride the document: the camera section maps onto
 *   [CameraSettings] through [RemoteSettingsMapper] (the dashboard's existing
 *   pure mapper — same wire, same round-trip discipline), every streaming
 *   pref derives read/write through the `StreamingFieldCatalog` lens over
 *   the wire value tree (one catalog entry per pref — no per-field ladder
 *   lives here), and `authSettings` maps the redacted `/api/auth/config`
 *   read. Writes are the
 *   established whole-section GET-merge-PUT (never a hand-built partial — a
 *   present section persists wholesale server-side), serialized through one
 *   mutex and launched in submission order ([launchWrite]'s chain), so
 *   overlapping writes cannot interleave their GET-merge-PUT chains and the
 *   last submitted edit is the saved one.
 * - **Viewer-local** lanes — showPreview, dynamic theming, and the viewfinder
 *   aids (grid/self-timer/spirit level/histogram/zebras/peaking) — bind the
 *   LOCAL [SettingsDataStore] injected at construction: they are THIS phone's
 *   viewing/theming preferences (the
 *   [DeviceConsoleViewModel] wave-3 precedent), the device's document never
 *   carries them, and their writes ignore [canEdit] (a viewer still themes
 *   their own app). The network surface therefore exposes only device-side
 *   members; the screens read the viewer-local lanes through this source and
 *   stay branch-free.
 * - **Phone-only** facts degrade honestly: the camera control ranges and RAW
 *   capability ride a `GET /api/status` fetch on the same beat (mapped
 *   through [DeviceStatusMappers], the shared fallback spans before the first
 *   answer), the battery-optimization state pins false with a no-op request
 *   (the row is capability-hidden), and the phone-only prefs (geotag, the
 *   VAPID subject, the resume levers) pin their descriptor defaults with
 *   no-op writes through the [SettingsLane.PhoneOnly] lane.
 * - **The motion counters** ride `GET /api/detection/stats` (`motion`) on
 *   their own WhileSubscribed beat: only the object-detection row subscribes,
 *   so the other settings screens never ask for it.
 *
 * Write shape: an edit re-fetches the document, applies its transform onto
 * the FRESH section, PUTs the whole section, and adopts the merged answer as
 * confirmed state — the companion settings save discipline (a fresh GET
 * merged before each PUT). A streaming write additionally renders through an
 * optimistic pending-edit overlay so a switch shows without waiting the
 * round trip — the overlay is kept SEPARATE from the confirmed document, and
 * a failed write drops only its own edit (later pending edits stay) until a
 * successful read re-publishes the device's truth. Camera writes go through
 * [RemoteSettingsMapper.toPatch] with the fresh wire section as the base, and
 * never PUT a zoom-only change: zoom rides `POST /api/camera/zoom` (which
 * persists its accepted value server-side) — the mapper's own contract,
 * honored here. The poll reads serialize with the writes through the same
 * mutex, so a poll that started before a completed PUT cannot replace the
 * write's newer document.
 *
 * The document poll runs only while a screen is subscribed (the
 * WhileSubscribed beat the other sources use), so a deep-linked settings
 * screen works without any live link and costs nothing when closed.
 *
 * Role gate: [canEdit] is the roster role's verdict; a gated device-side
 * write is a no-op at the source (the screens' read-only banner is
 * [SettingsCapabilities.canEdit], published here).
 */
class RemoteSettingsSource(
    /**
     * The device's JSON client; null when the roster lost the device — a
     * settled no-dial state (the wire defaults, viewer-local lanes live).
     */
    private val api: LenscastApiClient?,
    /** The roster role's config-write verdict (admin pairings only). */
    override val canEdit: Boolean,
    /**
     * THIS phone's settings store — the viewer-local lanes' backend in
     * remote mode (and nothing else: no device-side member reads it).
     */
    private val localSettings: SettingsDataStore,
    /** The poll beat (the injectable record; tests shrink it). */
    private val timings: ConsoleTimings = ConsoleTimings(),
    /** The scope the beat and the write round trips run on (the graph's app scope). */
    private val scope: CoroutineScope,
) : SettingsSource {

    override val capabilities: SettingsCapabilities = SettingsCapabilities.remote(canEdit = canEdit)

    // The device's last CONFIRMED document — a successful read or write
    // answer; never an optimistic guess. The beat refreshes it while a screen
    // is subscribed (serialized against the writes so a poll that started
    // before a completed PUT cannot replace the write's newer document).
    private val _doc = MutableStateFlow<AllSettings?>(null)

    /**
     * The streaming edits whose writes are still in flight — the optimistic
     * overlay, kept SEPARATE from [_doc]'s confirmed state (a failed write
     * drops only its own edit; later pending edits stay rendered). Applied
     * over the confirmed document at publication time, never written into it.
     */
    private val pendingStreamingEdits =
        CopyOnWriteArrayList<(StreamingSettings) -> StreamingSettings>()

    /** Bumped whenever [pendingStreamingEdits] moves, so the view re-emits. */
    private val pendingEditsRevision = MutableStateFlow(0L)

    /** The redacted auth-config read; lands on the beat (admin-only route). */
    private val _auth = MutableStateFlow(toAuthSettings(AuthConfigInfo()))

    /** The status ranges — mapped once the beat's status fetch lands. */
    private val _zoomRange = MutableStateFlow(DeviceStatusMappers.zoomRange(null))
    private val _isoRange = MutableStateFlow(DeviceStatusMappers.isoRange(null))
    private val _exposureRange =
        MutableStateFlow(DeviceStatusMappers.exposureCompensationRange(null))

    /**
     * The camera's RAW capability. "No unsupported claim" until the status
     * answer says otherwise — and a device on older firmware that omits the
     * field never says it: an absent answer is unknown, not unsupported.
     */
    private val _rawCaptureSupported = MutableStateFlow(true)

    /** Monotonic beat tick: each fetch bumps it, so the StateFlow never conflates two beats. */
    private val beat: StateFlow<Long> = flow {
        var tick = 0L
        while (true) {
            fetchDoc()
            fetchAuthConfig()
            fetchRanges()
            emit(++tick)
            delay(timings.settingsPollMs)
        }
    }.stateIn(scope, SharingStarted.WhileSubscribed(SUBSCRIBE_GRACE_MS), 0L)

    /**
     * One merged view: re-emitted by every beat tick, every write answer,
     * and every pending-edit change, as the confirmed document overlaid with
     * the optimistic pending edits. SHARED (`stateIn`, the beat's own
     * WhileSubscribed grace — no second stop grace on top of it): the many
     * per-pref projections below consume one computed snapshot instead of
     * each subscription independently re-running [publishedDoc] on every
     * upstream emission.
     */
    private val doc: StateFlow<AllSettings?> =
        merge(beat, _doc, pendingEditsRevision)
            .map { publishedDoc() }
            .stateIn(scope, WhileSubscribed, null)

    /** The companion adapter for the streaming section (the client's own wire type). */
    private val streamingAdapter = com.raulshma.lenscast.core.AppJson.moshi.adapter(StreamingSettings::class.java)

    /**
     * The published streaming section as a wire value tree — converted ONCE
     * per document emission and shared by every per-pref projection below,
     * so each flow's read is a lens lookup, not a re-serialization. Null
     * until the first document lands (the projections hold their pref's
     * descriptor default until then).
     */
    private val streamingTree: StateFlow<Map<String, Any?>?> = doc
        .map { published ->
            @Suppress("UNCHECKED_CAST")
            published?.let { streamingAdapter.toJsonValue(it.streaming) as Map<String, Any?> }
        }
        .stateIn(scope, WhileSubscribed, null)

    /**
     * The confirmed document with the in-flight optimistic edits folded over
     * its streaming section. The write-only secrets never render from a
     * pending edit: whatever the user submitted, the published view carries
     * the device's read-side redacted values (the GET answer's blanks), so
     * the embedded stream keys and the submitted WHIP token / WebDAV
     * password stay out of every published state.
     */
    private fun publishedDoc(): AllSettings? {
        val confirmed = _doc.value ?: return null
        if (pendingStreamingEdits.isEmpty()) return confirmed
        var streaming = confirmed.streaming
        for (edit in pendingStreamingEdits) streaming = edit(streaming)
        return confirmed.copy(
            streaming = streaming.copy(
                rtmpUrl = confirmed.streaming.rtmpUrl,
                srtUrl = confirmed.streaming.srtUrl,
                whipToken = confirmed.streaming.whipToken,
                backupWebdavPassword = confirmed.streaming.backupWebdavPassword,
            ),
        )
    }

    /** The doc's streaming section, or the wire defaults before the first answer. */
    private val streaming: Flow<StreamingSettings> =
        doc.map { it?.streaming ?: StreamingSettings() }

    /**
     * The beat's document read, serialized with the writes: a poll that
     * started before a completed PUT acquires [writeMutex] only after the
     * write released it, so its answer cannot replace the write's newer
     * document with the pre-write state.
     */
    private suspend fun fetchDoc() {
        val client = api ?: return
        writeMutex.withLock { readDoc(client) }
    }

    /**
     * The raw document read — callers either hold [writeMutex] (a write's own
     * failure recovery and re-reads: the lock is held, never reacquired) or
     * accept racing one.
     */
    private suspend fun readDoc(client: LenscastApiClient) {
        val fetched = try {
            client.getSettings()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return // a read: transient failure keeps the last document
        }
        _doc.value = fetched
    }

    /**
     * The redacted credential read, serialized with the auth writes (the same
     * [writeMutex] discipline as [fetchDoc]): a poll that started before a
     * completed `/api/auth/config` PUT cannot publish the pre-write config
     * after the write's own publication.
     */
    private suspend fun fetchAuthConfig() {
        val client = api ?: return
        writeMutex.withLock {
            val config = try {
                client.authConfig()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                return
            }
            _auth.value = toAuthSettings(config)
        }
    }

    /** The camera's live control ranges (the settings sliders' spans). */
    private suspend fun fetchRanges() {
        val client = api ?: return
        val status = try {
            client.getStatus()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return
        }
        _zoomRange.value = DeviceStatusMappers.zoomRange(status.zoomRange)
        _isoRange.value = DeviceStatusMappers.isoRange(status.isoRange)
        _exposureRange.value =
            DeviceStatusMappers.exposureCompensationRange(status.exposureCompensationRange)
        _rawCaptureSupported.value = status.rawCaptureSupported ?: true
    }

    // ── Device-side reads (the document, mapped) ──

    private val cameraSettingsFlow: StateFlow<CameraSettings> = doc
        .map { RemoteSettingsMapper.toCameraSettings(it?.camera ?: RemoteCameraSettings()) }
        .stateIn(scope, WhileSubscribed, CameraSettings())

    override val availableZoomRange: StateFlow<ClosedFloatingPointRange<Float>> = _zoomRange
    override val availableIsoRange: StateFlow<ClosedRange<Int>> = _isoRange
    override val availableExposureRange: StateFlow<ClosedRange<Int>> = _exposureRange
    override val isRawCaptureSupported: StateFlow<Boolean> = _rawCaptureSupported

    override val detectionModelState: StateFlow<DownloadedModelStore.State> =
        streaming.map {
            RemoteSettingsMap.toDetectionModelState(
                state = it.mlModelState,
                progress = it.mlModelProgress,
                error = it.mlModelError,
            )
        }.stateIn(scope, WhileSubscribed, DownloadedModelStore.State.NotDownloaded)

    // No audio-model carrier on the wire: the null-means-no-carrier degrade.
    override val audioModelState: StateFlow<DownloadedModelStore.State?> =
        MutableStateFlow(null)

    /**
     * The stats route's `motion` block, for the object-detection row's read
     * of the gate. A failed read keeps the last counters — a read must never
     * blank what the row is showing — while a device whose stats carry no
     * `motion` (an older build) reads as null, and the row stays off.
     */
    override val motionCounters: StateFlow<MotionCounters?> = flow {
        var last: MotionCounters? = null
        while (true) {
            last = fetchMotionCounters(last)
            emit(last)
            delay(timings.settingsPollMs)
        }
    }.stateIn(scope, SharingStarted.WhileSubscribed(SUBSCRIBE_GRACE_MS), null)

    /** One beat's read; [last] is what the row keeps when the read fails. */
    private suspend fun fetchMotionCounters(last: MotionCounters?): MotionCounters? {
        val client = api ?: return last
        val stats = try {
            client.getDetectionStats()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return last // a read: transient failure keeps the last counters
        }
        return RemoteSettingsMap.toMotionCounters(stats.motion)
    }

    /**
     * The redacted credential read, derived from the document flow so
     * collecting it drives the beat (the auth fetch rides the same tick) —
     * and so a fresh config read re-emits without an extra channel.
     */
    private val authSettingsFlow: StateFlow<StreamAuthSettings> =
        merge(doc, _auth)
            .onStart { emit(_auth.value) }
            .map { _auth.value }
            .stateIn(scope, WhileSubscribed, _auth.value)

    // ── Phone-only facts (honest absence; rows are capability-hidden) ──

    override val isIgnoringBatteryOptimizations: androidx.compose.runtime.State<Boolean> =
        androidx.compose.runtime.mutableStateOf(false)

    override fun refreshBatteryOptimizationStatus() = Unit

    override fun requestIgnoreBatteryOptimization(activity: Activity) = Unit

    // ── The write funnels ──

    /** Serializes the GET-merge-PUT chains (one write round trip at a time). */
    private val writeMutex = Mutex()

    /**
     * The write lane, opened to the console: the dashboard's quick-edit
     * ([DeviceConsoleViewModel.putSettingsSection]) runs its own
     * GET-merge-PUT against the same document, and both sides PUT whole
     * sections — the server's key-level merge cannot rescue two interleaved
     * chains from a lost update, so the console's edit must serialize with
     * [putStreaming]/[putCamera]/[resetToDefaults]/[putAuthConfig]/
     * [putAuthPassword] (and the poll) through THIS mutex, not a copy of it.
     * Not reentrant (kotlinx Mutex): a caller already inside a write path
     * must never re-enter — the gated block dials the client directly.
     */
    override suspend fun <R> withSettingsWrite(block: suspend () -> R): R =
        writeMutex.withLock { block() }

    // ── The descriptor core (lane-dispatched) ──

    /** One memoized projection per pref descriptor (the interface's [flow] contract). */
    private val prefFlows = ConcurrentHashMap<SettingPref<*>, StateFlow<*>>()

    @Suppress("UNCHECKED_CAST")
    override fun <T> flow(pref: SettingPref<T>): StateFlow<T> =
        prefFlows.getOrPut(pref) { createFlow(pref) } as StateFlow<T>

    @Suppress("UNCHECKED_CAST")
    private fun <T> createFlow(pref: SettingPref<T>): StateFlow<T> = when (SettingsLanes.laneOf(pref)) {
        SettingsLane.ViewerLocal -> localSettings.shared(pref)
        SettingsLane.Streaming -> streamingTree
            .map { tree ->
                if (tree == null) pref.default
                else StreamingFieldCatalog.value(pref, tree)
            }
            .stateIn(scope, WhileSubscribed, pref.default)
        SettingsLane.Camera -> cameraSettingsFlow as StateFlow<T>
        SettingsLane.PhoneOnly -> MutableStateFlow(pref.default)
        SettingsLane.Auth -> authSettingsFlow as StateFlow<T>
    }

    @Suppress("UNCHECKED_CAST")
    override fun <T> set(pref: SettingPref<T>, value: T) {
        when (SettingsLanes.laneOf(pref)) {
            SettingsLane.ViewerLocal -> scope.launch { localSettings.set(pref, value) }
            SettingsLane.Streaming -> putStreaming { streaming -> patchStreaming(streaming, pref, value) }
            SettingsLane.Camera -> putCamera { value as CameraSettings }
            SettingsLane.PhoneOnly -> Unit
            SettingsLane.Auth -> putAuthDocument { value as StreamAuthSettings }
        }
    }

    @Suppress("UNCHECKED_CAST")
    override fun <T> edit(pref: SettingPref<T>, transform: (T) -> T) {
        when (SettingsLanes.laneOf(pref)) {
            SettingsLane.ViewerLocal -> scope.launch { localSettings.update(pref, transform) }
            SettingsLane.Streaming -> putStreaming { streaming ->
                val tree = streamingTreeOf(streaming)
                patchStreaming(streaming, pref, transform(StreamingFieldCatalog.value(pref, tree)))
            }
            SettingsLane.Camera -> putCamera { transform(it as T) as CameraSettings }
            SettingsLane.PhoneOnly -> Unit
            SettingsLane.Auth -> putAuthDocument { current ->
                transform(current as T) as StreamAuthSettings
            }
        }
    }

    /** One companion streaming section as a wire value tree (the lens's input shape). */
    @Suppress("UNCHECKED_CAST")
    private fun streamingTreeOf(streaming: StreamingSettings): Map<String, Any?> =
        streamingAdapter.toJsonValue(streaming) as Map<String, Any?>

    /** [value] patched into [streaming] through the catalog lens (tree in, section out). */
    private fun <T> patchStreaming(
        streaming: StreamingSettings,
        pref: SettingPref<T>,
        value: T,
    ): StreamingSettings {
        val patched = streamingTreeOf(streaming) + StreamingFieldCatalog.wireValue(pref, value)
        return requireNotNull(streamingAdapter.fromJsonValue(patched)) {
            "The patched streaming tree produced no section"
        }
    }

    /**
     * One whole-document auth write through the existing config merge: the
     * transformed document's admin/viewer fields ride the PUT (passwords
     * stay null = keep the stored hashes; expiry flags are never echoed —
     * [putAuthConfig]'s contract). The plaintext password rotation stays
     * the named [updateAuthPassword]'s alone.
     */
    private fun putAuthDocument(transform: (StreamAuthSettings) -> StreamAuthSettings) {
        putAuthConfig { fresh ->
            val next = transform(toAuthSettings(fresh))
            // The viewer-enabled flag has no StreamAuthSettings field (the
            // mapping never carried it): the fresh read's verdict rides the
            // copy untouched, exactly as the named config transforms leave it.
            fresh.copy(
                enabled = next.enabled,
                username = next.username,
                viewerUsername = next.viewerUsername,
            )
        }
    }

    /**
     * The writes' tail — the last submitted edit's [Job]. kotlinx Mutex
     * serializes the round trips but does not ORDER them: two edits launched
     * in quick succession on the multi-threaded app scope can acquire
     * [writeMutex] in either order and save the FIRST submission. Every
     * write funnel launches through [launchWrite], whose chain pins
     * execution to submission order — the last submitted edit is the last
     * GET-merge-PUT, so the saved setting is its — while [writeMutex] keeps
     * serializing against the poll and the console's own
     * [withSettingsWrite] callers.
     */
    @Volatile
    private var writeTail: Job = Job().apply { complete() }

    private val writes = MutableStateFlow(SettingsSource.WriteStatus())
    override val writeStatus: StateFlow<SettingsSource.WriteStatus> = writes
    override fun dismissWriteFailure() {
        writes.update { it.copy(failed = false) }
    }

    /**
     * One ordered write: joins [writeTail] before taking [writeMutex] (a
     * failed predecessor releases its successor — join does not propagate
     * failure), so funnel submissions run in submission order.
     */
    private fun launchWrite(block: suspend () -> Unit) {
        writes.update { it.copy(pending = it.pending + 1) }
        val previous = writeTail
        val next = scope.launch {
            previous.join()
            writeMutex.withLock {
                try {
                    block()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    writes.update { it.copy(failed = true) }
                }
            }
        }
        next.invokeOnCompletion { writes.update { it.copy(pending = it.pending - 1) } }
        writeTail = next
    }

    /**
     * One streaming-section write: the edit rides the optimistic overlay
     * ([pendingStreamingEdits] — the confirmed document stays clean), then
     * the serialized, submission-ordered GET-merge-PUT lands its merged
     * answer as the confirmed document. On failure the write's outcome on
     * the device is UNKNOWN — the edit leaves the overlay (later pending
     * edits stay rendered) and is never written into the confirmed
     * document; only a successful read — this path's immediate recovery
     * read or the beat's next one — re-publishes what the device actually
     * kept.
     */
    private fun putStreaming(transform: (StreamingSettings) -> StreamingSettings) {
        val client = api ?: return
        if (!canEdit) return
        pendingStreamingEdits.add(transform)
        pendingEditsRevision.value += 1
        launchWrite {
            try {
                val fresh = client.getSettings()
                val merged = transform(fresh.streaming)
                check(client.putSettings(SettingsUpdate(streaming = merged)).success)
                // Confirmed: the write's merged answer, with the submitted
                // write-only secrets redacted back to the read-side values
                // before they are published (the GETs' blanks — the embedded
                // stream keys and the WHIP token / WebDAV password never echo
                // into the confirmed state either; the submitted values rode
                // the request above).
                _doc.value = fresh.copy(
                    streaming = merged.copy(
                        rtmpUrl = fresh.streaming.rtmpUrl,
                        srtUrl = fresh.streaming.srtUrl,
                        whipToken = fresh.streaming.whipToken,
                        backupWebdavPassword = fresh.streaming.backupWebdavPassword,
                    ),
                )
                pendingStreamingEdits.remove(transform)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The write did not confirm — it may or may not have been
                // accepted. Drop ONLY this edit from the optimistic
                // overlay (later pending edits stay), then re-read so the
                // device's truth re-lands; if that read fails too, the
                // beat keeps polling until a successful one clears the
                // uncertainty.
                pendingStreamingEdits.remove(transform)
                pendingEditsRevision.value += 1
                readDoc(client)
                throw e
            }
        }
    }

    /**
     * One camera-section write through the mapper's patch discipline: a
     * fresh GET, the transform onto the fresh snapshot, the wholesale
     * camera-section PUT whose section is the fresh wire document with only
     * the edit applied ([RemoteSettingsMapper.toPatch]'s fresh base —
     * unedited wire values and the device's zoom ride the fresh read). A
     * zoom-only change rides `POST /api/camera/zoom` instead — the endpoint
     * that owns live zoom and persists its accepted value.
     */
    private fun putCamera(transform: (CameraSettings) -> CameraSettings) {
        val client = api ?: return
        if (!canEdit) return
        launchWrite {
            try {
                val fresh = client.getSettings()
                val current = RemoteSettingsMapper.toCameraSettings(fresh.camera)
                val next = transform(current)
                val patch = RemoteSettingsMapper.toPatch(current, next, fresh.camera)
                if (patch != null) {
                    check(client.putSettings(patch).success)
                    _doc.value = fresh.copy(camera = requireNotNull(patch.camera))
                } else if (current.zoomRatio != next.zoomRatio) {
                    check(client.setZoom(next.zoomRatio.toDouble()).success)
                    readDoc(client)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                readDoc(client)
                throw e
            }
        }
    }

    // ── Kept named writes (per-field writes ride the descriptor core above) ──

    override fun resetToDefaults() {
        // The camera section resets to the app defaults wholesale (the same
        // scope the local Reset has — camera settings, not the streaming
        // section); streaming stays untouched (a null section on the wire).
        val client = api ?: return
        if (!canEdit) return
        launchWrite {
            val defaults = RemoteSettingsMapper.toRemoteSection(CameraSettings())
            check(client.putSettings(SettingsUpdate(camera = defaults)).success)
            readDoc(client)
        }
    }

    override fun downloadDetectionModel() {
        val client = api ?: return
        if (!canEdit) return
        scope.launch {
            try {
                client.downloadDetectionModel()
                fetchDoc() // the model lifecycle is response-only doc state
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
        }
    }

    override fun downloadAudioModel() {
        val client = api ?: return
        if (!canEdit) return
        scope.launch {
            try {
                client.downloadAudioModel()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
        }
    }

    // ── The device's web-auth credentials (the /api/auth/config merge) ──

    override fun updateAuthEnabled(enabled: Boolean) {
        putAuthConfig { it.copy(enabled = enabled) }
    }

    override fun updateAuthUsername(username: String) {
        putAuthConfig { it.copy(username = username) }
    }

    override fun updateAuthPassword(password: String) {
        // A rotation only: the plaintext rides once and is never echoed back.
        putAuthPassword(password)
    }

    /**
     * The `/api/auth/config` GET-merge-PUT: fetch the redacted config, apply
     * the transform, PUT with the viewer pair PRESERVED (the typed client's
     * contract — an omitted viewer section DISABLES it server-side, so a
     * change touching only the admin half must echo the viewer fields).
     *
     * The expiry flags are deliberately NOT echoed (issue #41): the server
     * keeps the stored value for a flag the write leaves out, whereas an
     * echo would be the GET's copy — stale the moment a dashboard flips the
     * switch between the two requests.
     */
    private fun putAuthConfig(transform: (AuthConfigInfo) -> AuthConfigInfo) {
        val client = api ?: return
        if (!canEdit) return
        launchWrite {
            val current = client.authConfig()
            val next = transform(current)
            check(client.putAuthConfig(
                enabled = next.enabled,
                username = next.username.orEmpty(),
                password = null, // redacted read: keep the stored hash
                viewerEnabled = next.viewerEnabled ?: false,
                viewerUsername = next.viewerUsername,
                viewerPassword = null, // keep
            ).success)
            _auth.value = toAuthSettings(next)
        }
    }

    private fun putAuthPassword(password: String) {
        val client = api ?: return
        if (!canEdit) return
        launchWrite {
            val current = client.authConfig()
            check(client.putAuthConfig(
                enabled = current.enabled,
                username = current.username.orEmpty(),
                password = password, // the one rotation carrier
                viewerEnabled = current.viewerEnabled ?: false,
                viewerUsername = current.viewerUsername,
                viewerPassword = null,
            ).success)
        }
    }

    companion object {

        /** The subscribe grace that parks the beat when no screen shows. */
        private const val SUBSCRIBE_GRACE_MS = 5_000L

        /**
         * The sharing start for every document-derived flow. NO stop grace
         * of its own: the beat's own WhileSubscribed is the poll's ONLY stop
         * grace, so these projections unsubscribe from the beat the moment
         * their last collector leaves — the poll parks on that single grace
         * (a chain of per-flow graces would re-arm it flow by flow and keep
         * the poll running long after the screen closed), while a quick
         * reopen finds the beat still alive and reuses it without a restart
         * (the cached document/auth StateFlows republish instantly).
         */
        private val WhileSubscribed = SharingStarted.WhileSubscribed()

        /**
         * The redacted config read → the screen's [StreamAuthSettings]. The
         * password hash NEVER crosses back (server-redacted), so the mapped
         * settings carry an empty hash and a blank RTSP HA1 — the honest
         * "unknown" that still renders the enabled state and the username.
         * A server that predates the expiry flags sends none; those read as
         * the expiring default, which is what that server does.
         */
        fun toAuthSettings(config: AuthConfigInfo): StreamAuthSettings = StreamAuthSettings(
            enabled = config.enabled,
            username = config.username.orEmpty(),
            passwordHash = "",
            rtspDigestHa1 = "",
            viewerUsername = config.viewerUsername,
            viewerPasswordHash = null,
            sessionsExpire = config.sessionsExpire ?: true,
            viewerSessionsExpire = config.viewerSessionsExpire ?: true,
            // An older server names no trust, and trusts no header either.
            trustForwardedClientIp = config.trustForwardedClientIp ?: false,
        )
    }
}

/**
 * The settings document's pure wire→model pieces that are not already
 * [RemoteSettingsMapper]'s (which owns the camera section) — JVM-pure so the
 * mapping tests can pin them without a client or a scope.
 */
object RemoteSettingsMap {

    /**
     * The document's response-only model-lifecycle fields → the screen's
     * [DownloadedModelStore.State] echo. `ready` maps to a marker file whose
     * path is never meaningful on this side — the wire carries no path, and
     * the settings screen renders the Ready verdict, not the file.
     */
    fun toDetectionModelState(state: String, progress: Double, error: String): DownloadedModelStore.State =
        when (state) {
            DownloadedModelStore.STATE_DOWNLOADING -> DownloadedModelStore.State.Downloading(progress.toFloat())
            DownloadedModelStore.STATE_READY -> DownloadedModelStore.State.Ready(File(""))
            DownloadedModelStore.STATE_FAILED -> DownloadedModelStore.State.Failed(error)
            else -> DownloadedModelStore.State.NotDownloaded
        }

    /**
     * The stats wire's `motion` block → the counters the object-detection row
     * reads. Absent on a device that predates them, and then there is
     * nothing to say.
     */
    fun toMotionCounters(dto: MotionCountersDto?): MotionCounters? = dto?.let {
        MotionCounters(
            sinceMs = it.sinceMs,
            episodes = it.episodes,
            gatePassed = it.gatePassed,
            gateSuppressed = it.gateSuppressed,
            gateNoVerdict = it.gateNoVerdict,
            sessions = it.sessions,
            rebaselines = it.rebaselines,
        )
    }
}
