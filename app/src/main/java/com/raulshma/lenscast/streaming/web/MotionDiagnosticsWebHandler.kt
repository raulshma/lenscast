package com.raulshma.lenscast.streaming.web

import com.raulshma.lenscast.capture.DetectionCoordinator
import com.raulshma.lenscast.capture.SuppressedEpisode
import com.raulshma.lenscast.capture.SuppressedEpisodeStore
import com.raulshma.lenscast.capture.motion.MotionDetectorPolicy
import com.raulshma.lenscast.core.AppJson
import com.raulshma.lenscast.core.Base64Codec
import com.raulshma.lenscast.streaming.model.MotionBoxDto
import com.raulshma.lenscast.streaming.model.MotionDetectionDto
import com.raulshma.lenscast.streaming.model.MotionLiveDto
import com.raulshma.lenscast.streaming.model.SuccessResponse
import com.raulshma.lenscast.streaming.model.SuppressedEpisodeDto
import com.raulshma.lenscast.streaming.model.SuppressedEpisodesResponseDto
import com.raulshma.lenscast.streaming.model.SuppressedSnapshotResponseDto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The motion diagnostics reads behind the tuning panel: what the detector
 * and the gate see right now (/api/detection/motion/live), and the rolling
 * record of episodes the gate suppressed (/api/detection/suppressed, each
 * entry's snapshot, and DELETE to clear it).
 *
 * The live read is cheap by construction — a sample the detector already
 * keeps, with no work on the frame path — because it is meant to be polled,
 * about five times a second, for as long as the Live stage is open.
 */
class MotionDiagnosticsWebHandler(
    private val coordinator: () -> DetectionCoordinator?,
    private val suppressedStore: () -> SuppressedEpisodeStore?,
) {

    private val liveAdapter by lazy { AppJson.moshi.adapter(MotionLiveDto::class.java) }
    private val listAdapter by lazy { AppJson.moshi.adapter(SuppressedEpisodesResponseDto::class.java) }
    private val snapshotAdapter by lazy { AppJson.moshi.adapter(SuppressedSnapshotResponseDto::class.java) }
    private val successAdapter by lazy { AppJson.moshi.adapter(SuccessResponse::class.java) }

    /**
     * GET /api/detection/motion/live. A sample older than the detector's
     * own gap (a stopped camera, detection off) is stale: it answers with
     * `stale` and nothing of the sample, so no overlay draws motion that
     * is no longer there.
     */
    fun live(): String {
        val view = coordinator()?.motionLive()
        val sample = view?.sample
        // A sample older than the detector's own gap is no look at the scene.
        val seen = sample?.takeIf { (view.ageMs ?: Long.MAX_VALUE) < MotionDetectorPolicy.GAP_RESEED_MS }
        return liveAdapter.toJson(
            MotionLiveDto(
                stale = seen == null,
                cols = seen?.cols,
                rows = seen?.rows,
                changed = seen?.let { MotionLiveMask.encode(it.changed, it.cols, it.rows) },
                changedCells = seen?.changedCells,
                threshold = seen?.threshold,
                minAreaCells = seen?.minAreaCells,
                hit = seen?.hit,
                active = seen?.active,
                detections = view?.detections.orEmpty().map { detection ->
                    MotionDetectionDto(
                        label = detection.label,
                        score = detection.score,
                        box = detection.box?.let { MotionBoxDto(it.left, it.top, it.right, it.bottom) },
                    )
                },
            ),
        )
    }

    /** GET /api/detection/suppressed — the record, newest first. */
    suspend fun suppressed(): String {
        val store = suppressedStore()
        val (entries, cap) = withContext(Dispatchers.IO) {
            if (store == null) emptyList<SuppressedEpisode>() to 0 else store.entries() to store.capacity()
        }
        return listAdapter.toJson(
            SuppressedEpisodesResponseDto(
                entries = entries.map { it.toDto() },
                cap = cap,
            ),
        )
    }

    /** GET /api/detection/suppressed/{id}/snapshot — the entry's snapshot, or none. */
    suspend fun suppressedSnapshot(id: String): String {
        val snapshot = withContext(Dispatchers.IO) { suppressedStore()?.snapshot(id) }
        return snapshotAdapter.toJson(SuppressedSnapshotResponseDto(snapshotJpegBase64 = snapshot))
    }

    /** DELETE /api/detection/suppressed. */
    suspend fun clearSuppressed(): String {
        withContext(Dispatchers.IO) { suppressedStore()?.clear() }
        return successAdapter.toJson(SuccessResponse())
    }

    private fun SuppressedEpisode.toDto() = SuppressedEpisodeDto(
        id = id,
        timestampMs = timestampMs,
        labels = labels,
        zones = zones,
        changedCells = changedCells,
        threshold = threshold,
        snapshotUrl = ApiRouter.suppressedSnapshotRoute(id),
    )
}

/**
 * The overlay's changed-cell mask on the wire: bit-packed, row-major from
 * the upright picture's top-left, the leftmost cell of each byte in its
 * highest bit, base64. A 160×90 grid is 1,800 bytes, where the cell indices
 * as numbers would be tens of kilobytes on a busy frame.
 */
internal object MotionLiveMask {

    fun encode(changed: ByteArray, cols: Int, rows: Int): String {
        val cells = cols * rows
        val bytes = ByteArray((cells + 7) / 8)
        for (index in 0 until minOf(changed.size, cells)) {
            if (changed[index].toInt() != 0) bytes[index ushr 3] = (bytes[index ushr 3].toInt() or (0x80 ushr (index and 7))).toByte()
        }
        return Base64Codec.encode(bytes)
    }
}
