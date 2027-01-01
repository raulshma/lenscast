package com.raulshma.lenscast.data

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import com.raulshma.lenscast.capture.CaptureMediaResolver
import com.raulshma.lenscast.capture.model.CaptureHistory
import com.raulshma.lenscast.capture.model.CaptureMediaFormat
import com.raulshma.lenscast.capture.model.CaptureType
import com.raulshma.lenscast.capture.model.RecordingPlaybackTiming
import com.raulshma.lenscast.capture.model.RecordingTrigger
import com.raulshma.lenscast.core.AppJson
import com.raulshma.lenscast.core.StreamDefaults
import com.raulshma.lenscast.core.writeAtomicallyOrWarn
import com.squareup.moshi.Types
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.updateAndGet
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors

class CaptureHistoryStore(
    private val context: Context,
    /**
     * The live capture-retention window in days (0 = keep forever), read per
     * sweep so a settings change takes effect on the next pass without
     * re-creating the store.
     */
    private val retentionDays: () -> Int = { 0 },
    /**
     * The display quota for the gallery and system status. A cold shared
     * flow may still render its default while disk hydration is pending.
     */
    private val quotaMb: () -> Int = { StreamDefaults.STORAGE_QUOTA_MB_DEFAULT },
    /** The persisted quota for destructive decisions, read once per sweep. */
    private val evictionQuotaMb: () -> Int = quotaMb,
    /**
     * Runs after every successful delete (manual, batch, retention sweep,
     * quota eviction) with the removed entries. The composition root hangs
     * two cleanups on it, so nothing outlives the capture: the
     * decrypted-photo cache's file, and a detection event's link into it.
     */
    private val onEntriesDeleted: (List<CaptureHistory>) -> Unit = {},
) {

    private val listType = Types.newParameterizedType(
        MutableList::class.java, CaptureHistory::class.java
    )
    private val adapter = AppJson.moshi.adapter<List<CaptureHistory>>(listType)

    private val historyFile = File(context.filesDir, "capture_history.json")
    private val ioExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "CaptureHistoryIO").apply { isDaemon = true }
    }
    private val mediaResolver = CaptureMediaResolver(context.contentResolver)

    private val _history = MutableStateFlow<List<CaptureHistory>>(emptyList())
    val history: StateFlow<List<CaptureHistory>> = _history.asStateFlow()

    init {
        load()
        enforceRetention()
        refreshFromMediaStore()
    }

    private fun load() {
        try {
            if (historyFile.exists()) {
                val json = historyFile.readText()
                val items = adapter.fromJson(json) ?: emptyList()
                _history.value = items
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load capture history", e)
            _history.value = emptyList()
        }
    }

    private fun save() {
        val snapshot = _history.value
        ioExecutor.execute {
            // Atomic tmp+rename like every other file-backed store: a crash
            // mid-write must not leave a half-written capture_history.json.
            historyFile.writeAtomicallyOrWarn(
                adapter.toJson(snapshot),
                warn = "Failed to save capture history",
            )
        }
    }

    fun add(entry: CaptureHistory) {
        _history.value = mergeEntry(_history.value, entry)
        evictionLimit()?.let { limit ->
            enforceQuota(limit)
            enforceLowSpaceFloor(limit)
        }
        enforceRetention()
        save()
    }

    private fun evictionLimit(): Long? = try {
        StorageManager.quotaBytes(evictionQuotaMb())
    } catch (error: java.io.IOException) {
        Log.w(TAG, "Deferring quota eviction until the saved limit is readable", error)
        null
    }

    /** Display only. Never use a shared-flow placeholder to select eviction victims. */
    fun quotaBytes(): Long = StorageManager.quotaBytes(quotaMb())

    /**
     * The low-disk watchdog, run after each capture: quota enforcement alone
     * can leave the volume under its safety floor when a large capture lands
     * on an already tight disk. Below [StorageManager.LOW_SPACE_FLOOR_BYTES]
     * free, restore the floor even if the quota is larger than the volume.
     */
    private fun enforceLowSpaceFloor(quotaBytes: Long) {
        val free = availableBytes() ?: return
        if (free >= StorageManager.LOW_SPACE_FLOOR_BYTES) return
        StorageManager.lowSpaceTarget(totalBytes(), quotaBytes, free)?.let { enforceQuota(it) }
    }

    /** Storage manager: total bytes + quota verdicts, pure for tests. */
    fun totalBytes(): Long = _history.value.sumOf { it.fileSizeBytes.coerceAtLeast(0) }

    /**
     * The time-based retention sweep, run on store open, after each capture
     * append, and on every MediaStore refresh (the app-start prune point).
     * Victims come from [StorageManager.retentionVictims] over
     * [RetentionPolicy]; a disabled window (0 days) is a no-op.
     */
    fun enforceRetention(nowMs: Long = System.currentTimeMillis()): List<String> {
        val victims = StorageManager.retentionVictims(_history.value, nowMs, retentionDays())
        if (victims.isEmpty()) return emptyList()
        Log.d(TAG, "Retention: deleting ${victims.size} capture(s) older than ${retentionDays()} day(s)")
        return deleteAll(victims.map { it.id })
    }

    /** The storage bar at the configured quota. */
    fun storageBar(): StorageBar =
        StorageManager.storageBar(totalBytes(), quotaBytes())

    /** Guard before a capture: false when free space is below the safety floor. */
    fun hasFreeSpace(minFreeBytes: Long = StorageManager.LOW_SPACE_FLOOR_BYTES): Boolean =
        availableBytes()?.let { it >= minFreeBytes } ?: true

    // filesDir and cacheDir share a volume. Adding their free space counts it twice.
    private fun availableBytes(): Long? = runCatching { context.filesDir.usableSpace }.getOrNull()

    /** Auto-delete-oldest until under quota; returns evicted ids. */
    fun enforceQuota(): List<String> = evictionLimit()?.let { enforceQuota(it) }.orEmpty()

    fun enforceQuota(quotaBytes: Long): List<String> {
        val victims = StorageManager.evictionOrder(_history.value, totalBytes(), quotaBytes)
        if (victims.isEmpty()) return emptyList()
        return deleteAll(victims.map { it.id })
    }

    data class StorageBar(val usedBytes: Long, val quotaBytes: Long, val percent: Int)

    fun refreshFromMediaStore() {
        ioExecutor.execute {
            try {
                val deviceMedia = queryCapturedMedia()
                // Merge against the list as it stands once the query is back,
                // and swap the result in atomically. The merge was taken from
                // the list as it was *before* the query and written over
                // whatever stood after it: a capture recorded while the query
                // was out — the gallery refreshes on reopen, and a detection
                // photo saves in about a second — was dropped, and with it the
                // gallery entry an event's photo link names.
                val before = _history.value
                val merged = _history.updateAndGet { current -> mergeWithDeviceMedia(current, deviceMedia) }
                if (merged != before) save()
                // The MediaStore reconciliation is also the periodic prune
                // point: aged-out entries lose their backing media here too.
                enforceRetention()
            } catch (e: Exception) {
                Log.e(TAG, "Failed to refresh capture history from MediaStore", e)
            }
        }
    }

    /** Single-entry convenience over [deleteAll]. */
    fun deleteMedia(id: String) {
        deleteAll(listOf(id))
    }

    /**
     * Deletes the backing media for every [id] that resolves to a history
     * entry and returns the ids that were actually removed (backing media
     * deleted, or already gone). The history is rewritten once, after the
     * batch, when anything was removed. The scheme ladder is
     * [CaptureMediaResolver]'s — content URIs through the resolver, `file://`
     * URIs and plain paths through their file.
     */
    fun deleteAll(ids: List<String>): List<String> {
        val deleted = mutableListOf<String>()
        for (id in ids) {
            val entry = _history.value.find { it.id == id } ?: continue
            val ok = mediaResolver.delete(entry.filePath)
            if (ok || !mediaResolver.exists(entry.filePath)) {
                deleted.add(id)
            } else {
                Log.w(TAG, "Failed to delete media for history entry ${entry.filePath}")
            }
        }
        if (deleted.isNotEmpty()) {
            val idSet = deleted.toSet()
            val removed = _history.value.filter { it.id in idSet }
            _history.value = _history.value.filterNot { it.id in idSet }
            save()
            onEntriesDeleted(removed)
        }
        return deleted
    }

    fun createPhotoEntry(
        fileName: String,
        filePath: String,
        fileSizeBytes: Long,
    ): CaptureHistory {
        return CaptureHistory(
            id = UUID.randomUUID().toString(),
            type = CaptureType.PHOTO,
            fileName = fileName,
            filePath = filePath,
            timestamp = System.currentTimeMillis(),
            fileSizeBytes = fileSizeBytes,
        )
    }

    fun createVideoEntry(
        fileName: String,
        filePath: String,
        fileSizeBytes: Long,
        durationMs: Long,
        trigger: RecordingTrigger = RecordingTrigger.MANUAL,
        // The playback-origin facts (issue #50, see RecordingPlaybackTiming):
        // only the CameraX take session can stamp them; every other producer
        // (timelapse, pre-roll muxer) leaves them null and keeps the legacy
        // approximate timeline treatment.
        playbackStartMs: Long? = null,
        hasAudio: Boolean? = null,
        timingQuality: String? = null,
        detectionClipId: String? = null,
    ): CaptureHistory {
        return CaptureHistory(
            id = UUID.randomUUID().toString(),
            type = CaptureType.VIDEO,
            fileName = fileName,
            filePath = filePath,
            // The save-finish stamp: gallery ordering and retention read it,
            // and it must never be re-derived into a playback origin — the
            // origin rides playbackStartMs instead.
            timestamp = System.currentTimeMillis(),
            fileSizeBytes = fileSizeBytes,
            durationMs = durationMs,
            trigger = trigger.wireName,
            playbackStartMs = playbackStartMs,
            hasAudio = hasAudio,
            timingQuality = timingQuality,
            detectionClipId = detectionClipId,
        )
    }

    /**
     * The favorite write: one entry's flag flips and persists. The only
     * writer of the flag — merges keep favorites sticky (see [mergeFields]),
     * so a refresh can never wipe a star.
     */
    fun setFavorite(id: String, favorite: Boolean) {
        val index = _history.value.indexOfFirst { it.id == id }
        if (index < 0) return
        _history.value = _history.value.toMutableList().apply {
            set(index, get(index).copy(favorite = favorite))
        }
        save()
    }

    /**
     * The batch favorite write behind the web gallery's bulk star: sets one
     * flag value over many ids in a single persist. Returns the ids whose
     * flag actually changed, in request order (duplicates collapse) —
     * unknown ids are skipped and re-setting the current value changes
     * nothing, so the changed list is the honest report a client can sync
     * its grid from. No change, no save.
     */
    fun setFavorites(ids: List<String>, favorite: Boolean): List<String> {
        val current = _history.value
        val changed = ids.distinct().filter { id ->
            current.firstOrNull { it.id == id }?.let { it.favorite != favorite } == true
        }
        if (changed.isEmpty()) return emptyList()
        val changedSet = changed.toSet()
        _history.value = current.map { entry ->
            if (entry.id in changedSet) entry.copy(favorite = favorite) else entry
        }
        save()
        return changed
    }

    companion object {
        private const val TAG = "CaptureHistoryStore"

        /**
         * The one field-wise merge policy: keep the richer entry. The incoming
         * name wins unless blank, timestamps take the max, zero size or
         * duration never overwrites a real one, a known trigger survives a
         * merge with an unattributed copy (the first attribution is the truth),
         * and a favorite is sticky — un-favoriting happens only through the
         * explicit [setFavorite] write, never through a MediaStore refresh
         * merging an adopted copy that carries the default.
         */
        internal fun mergeFields(existing: CaptureHistory, incoming: CaptureHistory): CaptureHistory =
            existing.copy(
                fileName = incoming.fileName.ifBlank { existing.fileName },
                timestamp = maxOf(existing.timestamp, incoming.timestamp),
                fileSizeBytes = incoming.fileSizeBytes.takeIf { it > 0 } ?: existing.fileSizeBytes,
                durationMs = incoming.durationMs.takeIf { it > 0 } ?: existing.durationMs,
                trigger = existing.trigger ?: incoming.trigger,
                detectionClipId = existing.detectionClipId ?: incoming.detectionClipId,
                favorite = existing.favorite || incoming.favorite,
                // The playback origin (issue #50): the first stamp is the
                // truth in either merge order — a MediaStore refresh merging
                // an adopted copy (all three null) never erases it, and a
                // refresh landing first never blocks the real entry's stamp
                // from filling it in. Quality keeps the stronger verdict:
                // a verified span never downgrades to approx through a merge.
                playbackStartMs = existing.playbackStartMs ?: incoming.playbackStartMs,
                hasAudio = existing.hasAudio ?: incoming.hasAudio,
                timingQuality = when {
                    existing.timingQuality == RecordingPlaybackTiming.VERIFIED ||
                        incoming.timingQuality == RecordingPlaybackTiming.VERIFIED ->
                        RecordingPlaybackTiming.VERIFIED
                    else -> existing.timingQuality ?: incoming.timingQuality
                },
            )

        /**
         * Pure merge of a new entry into the history list: dedupes by
         * normalized file path (merging through [mergeFields]) and returns
         * the list sorted newest-first. Visible for tests.
         */
        internal fun mergeEntry(
            existing: List<CaptureHistory>,
            entry: CaptureHistory,
        ): List<CaptureHistory> {
            val index = existing.indexOfFirst {
                normalizePath(it.filePath) == normalizePath(entry.filePath)
            }
            val current = existing.toMutableList()

            if (index >= 0) {
                current[index] = mergeFields(current[index], entry)
            } else {
                current.add(0, entry)
            }

            return current.sortedByDescending { it.timestamp }
        }

        /**
         * Pure reconciliation of the persisted history with the device's
         * MediaStore entries: matched paths merge through [mergeFields]
         * (existing entry upgraded from device media), unseen media is
         * adopted with a fresh id, and the result is sorted newest-first.
         * Visible for tests; the instance-side MediaStore cursor work is a
         * thin adapter feeding this.
         */
        internal fun mergeWithDeviceMedia(
            current: List<CaptureHistory>,
            deviceMedia: List<CaptureHistory>,
        ): List<CaptureHistory> {
            if (deviceMedia.isEmpty()) {
                return current.sortedByDescending { it.timestamp }
            }

            val deviceByPath = deviceMedia.associateBy { normalizePath(it.filePath) }
            val merged = current.map { existing ->
                deviceByPath[normalizePath(existing.filePath)]
                    ?.let { mergeFields(existing, it) }
                    ?: existing
            }.toMutableList()

            val existingPaths = merged.mapTo(mutableSetOf()) { normalizePath(it.filePath) }
            deviceMedia.forEach { media ->
                if (existingPaths.add(normalizePath(media.filePath))) {
                    merged.add(media.copy(id = UUID.randomUUID().toString()))
                }
            }

            return merged.sortedByDescending { it.timestamp }
        }

        private fun normalizePath(filePath: String): String = filePath.trim()
    }

    private fun queryCapturedMedia(): List<CaptureHistory> {
        val photos = queryPhotos()
        val videos = queryVideos()
        return (photos + videos).sortedByDescending { it.timestamp }
    }

    private fun queryPhotos(): List<CaptureHistory> {
        return queryMediaCollection(
            collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            projection = arrayOf(
                MediaStore.Images.Media._ID,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.SIZE,
                MediaStore.Images.Media.DATE_TAKEN,
                MediaStore.MediaColumns.DATE_ADDED,
                MediaStore.MediaColumns.RELATIVE_PATH,
            ),
            folderPath = CaptureMediaFormat.PHOTOS_RELATIVE_PATH,
            type = CaptureType.PHOTO,
        )
    }

    private fun queryVideos(): List<CaptureHistory> {
        return queryMediaCollection(
            collection = MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            projection = arrayOf(
                MediaStore.Video.Media._ID,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.SIZE,
                MediaStore.Video.Media.DATE_TAKEN,
                MediaStore.MediaColumns.DATE_ADDED,
                MediaStore.MediaColumns.RELATIVE_PATH,
                MediaStore.Video.Media.DURATION,
            ),
            folderPath = CaptureMediaFormat.VIDEOS_RELATIVE_PATH,
            type = CaptureType.VIDEO,
        )
    }

    private fun queryMediaCollection(
        collection: Uri,
        projection: Array<String>,
        folderPath: String,
        type: CaptureType,
    ): List<CaptureHistory> {
        val entries = mutableListOf<CaptureHistory>()
        val (selection, selectionArgs) = mediaSelection(folderPath)

        context.contentResolver.query(
            collection,
            projection,
            selection,
            selectionArgs,
            "${MediaStore.MediaColumns.DATE_ADDED} DESC"
        )?.use { cursor ->
            val idIndex = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
            val nameIndex = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
            val sizeIndex = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
            val dateAddedIndex = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_ADDED)
            val dateTakenIndex = cursor.getColumnIndex(MediaStore.Images.Media.DATE_TAKEN)
            val durationIndex = cursor.getColumnIndex(MediaStore.Video.Media.DURATION)

            while (cursor.moveToNext()) {
                val id = cursor.getLong(idIndex)
                val displayName = cursor.getString(nameIndex).orEmpty()
                val fileSize = if (!cursor.isNull(sizeIndex)) cursor.getLong(sizeIndex) else 0L
                val dateTakenMs = if (dateTakenIndex >= 0 && !cursor.isNull(dateTakenIndex)) {
                    cursor.getLong(dateTakenIndex)
                } else {
                    0L
                }
                val dateAddedMs = if (!cursor.isNull(dateAddedIndex)) {
                    cursor.getLong(dateAddedIndex) * 1000L
                } else {
                    0L
                }
                val durationMs = if (durationIndex >= 0 && !cursor.isNull(durationIndex)) {
                    cursor.getLong(durationIndex)
                } else {
                    0L
                }

                entries.add(
                    CaptureHistory(
                        id = "",
                        type = type,
                        fileName = displayName,
                        filePath = ContentUris.withAppendedId(collection, id).toString(),
                        timestamp = maxOf(dateTakenMs, dateAddedMs),
                        fileSizeBytes = fileSize,
                        durationMs = durationMs,
                    )
                )
            }
        }

        return entries
    }

    private fun mediaSelection(folderPath: String): Pair<String, Array<String>> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            Pair(
                "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?",
                arrayOf("$folderPath%")
            )
        } else {
            @Suppress("DEPRECATION")
            Pair(
                "${MediaStore.MediaColumns.DATA} LIKE ?",
                arrayOf("%/$folderPath%")
            )
        }
    }
}
