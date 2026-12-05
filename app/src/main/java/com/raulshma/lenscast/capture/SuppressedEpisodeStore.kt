package com.raulshma.lenscast.capture

import com.raulshma.lenscast.core.AppJson
import com.raulshma.lenscast.core.Base64Codec
import com.raulshma.lenscast.core.readJsonOrDefault
import com.raulshma.lenscast.core.writeAtomicallyOrWarn
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Types
import java.io.File

/**
 * One episode the ML gate suppressed, as the rolling record keeps it: when,
 * what the gate's last frame saw, where the motion was, how much of the
 * frame moved. The snapshot is a file beside the index, not a field.
 */
@JsonClass(generateAdapter = true)
data class SuppressedEpisode(
    val id: String,
    val timestampMs: Long,
    /** Every label the gate's last frame found, with its score, whatever the confidence floor. */
    val labels: Map<String, Float>,
    val zones: List<String>,
    /** Changed cells inside the zones when the episode opened; null when the detector did not report them. */
    val changedCells: Int?,
    /** The luma threshold the episode was judged by; null likewise. */
    val threshold: Float?,
)

/**
 * The rolling record of episodes the ML gate suppressed: the answer to "why
 * did nothing fire", on a day the event log says nothing. A suppression
 * never alerts and never reaches the event log, so without this a user
 * cannot tell a deaf detector from a gate that is doing its job on the wrong
 * things.
 *
 * Lives in the cache directory, never the event log's home: [MAX_ENTRIES]
 * at most, each with one snapshot, and the system may reclaim the lot. The
 * index is one JSON file, newest first; each snapshot a JPEG beside it. A
 * corrupt or missing index starts the record clean.
 */
class SuppressedEpisodeStore(
    private val directory: File,
    private val maxEntries: Int = MAX_ENTRIES,
) {

    private val lock = Any()
    private val indexFile get() = File(directory, INDEX_FILE)
    private val listAdapter by lazy {
        AppJson.moshi.adapter<List<SuppressedEpisode>>(
            Types.newParameterizedType(List::class.java, SuppressedEpisode::class.java),
        )
    }

    /** Newest first. */
    private var entries: List<SuppressedEpisode> = load()

    init {
        // Snapshots the index no longer names (a crashed prune, an older
        // cap) are the only bytes here without a reader.
        synchronized(lock) { deleteUnreferencedFiles() }
    }

    /** The record, newest first. */
    fun entries(): List<SuppressedEpisode> = synchronized(lock) { entries }

    fun count(): Int = synchronized(lock) { entries.size }

    /** How many entries the record keeps at most. */
    fun capacity(): Int = maxEntries.coerceAtLeast(1)

    /**
     * Puts [entry] on top of the record and drops the oldest past the cap,
     * snapshot files with them. [snapshotJpegBase64] is written beside the
     * index when present; an entry without one still records.
     */
    fun add(entry: SuppressedEpisode, snapshotJpegBase64: String?) {
        require(!entry.id.contains('/') && !entry.id.contains('\\') && entry.id != INDEX_FILE) { "Invalid entry id" }
        synchronized(lock) {
            if (!directory.isDirectory && !directory.mkdirs()) return
            if (snapshotJpegBase64 != null) {
                // One that is not base64 leaves the entry without its snapshot; it still records.
                Base64Codec.decodeOrNull(snapshotJpegBase64)?.let { bytes ->
                    runCatching { File(directory, snapshotName(entry.id)).writeBytes(bytes) }
                }
            }
            val kept = (listOf(entry) + entries).take(maxEntries.coerceAtLeast(1))
            // What the cap pushed out: the tail of the old record the kept head no longer reaches.
            entries.drop(kept.size - 1).forEach { File(directory, snapshotName(it.id)).delete() }
            entries = kept
            indexFile.writeAtomicallyOrWarn(listAdapter.toJson(entries), warn = "Failed to persist suppressed episodes")
        }
    }

    /** The snapshot of the entry [id] on the record, base64 JPEG; null for an id that is not on it, or has none. */
    fun snapshot(id: String): String? {
        // Only ids the record names are ever turned into file names.
        if (synchronized(lock) { entries.none { it.id == id } }) return null
        val file = File(directory, snapshotName(id))
        if (!file.isFile) return null
        return runCatching { Base64Codec.encode(file.readBytes()) }.getOrNull()
    }

    /** Empties the record, snapshots included. */
    fun clear() {
        synchronized(lock) {
            entries.forEach { File(directory, snapshotName(it.id)).delete() }
            entries = emptyList()
            indexFile.writeAtomicallyOrWarn(listAdapter.toJson(entries), warn = "Failed to persist suppressed episodes")
        }
    }

    private fun snapshotName(id: String): String = "$id.jpg"

    private fun load(): List<SuppressedEpisode> = indexFile.readJsonOrDefault(
        listAdapter,
        emptyList(),
        warn = "Failed to read suppressed episodes; starting clean",
    ).sortedByDescending { it.timestampMs }

    /** Caller holds [lock]. */
    private fun deleteUnreferencedFiles() {
        val referenced = entries.mapTo(mutableSetOf()) { snapshotName(it.id) }
        directory.listFiles()?.forEach { file ->
            if (file.name != INDEX_FILE && file.name !in referenced) file.delete()
        }
    }

    companion object {
        /** The cap: about 2 MB with one snapshot each. */
        const val MAX_ENTRIES = 50
        const val INDEX_FILE = "suppressed_episodes.json"
    }
}
