package com.raulshma.lenscast.capture

import android.content.Context
import android.util.Log
import com.raulshma.lenscast.capture.model.RecordingTrigger
import com.raulshma.lenscast.data.CaptureHistoryStore
import java.io.File
import java.util.Date

/**
 * The one timelapse assembly pipeline, shared by the manual capture-screen
 * path and the interval worker's on-completion auto-assembly: select sources
 * (pure [TimelapseAssembler.selectSources]), decrypt them into cacheDir
 * frames through the capture-media resolver (so encrypted-at-rest interval
 * photos work like any other read), assemble to a temp MP4, then publish
 * through the same MediaStore + encryption seam every capture uses —
 * [EncryptedMediaSink] while media encryption is on, a plain resolver insert
 * otherwise. The one documented plaintext exception is pre-Q: below
 * Android 10 the output is a plain file in the public Movies folder (the
 * OS has no writable MediaStore row for third-party writes there). The
 * history entry and the backup enqueue ride the same write.
 *
 * All Android/IO work; the decisions (source count, floors) stay in the pure
 * assembler and [com.raulshma.lenscast.capture.model.TimelapseCompletionPolicy].
 */
class TimelapseComposer(
    private val context: Context,
    private val captureHistoryStore: CaptureHistoryStore,
    /** Live media-encryption gate + key seam, read per assembly. */
    private val encryptionEnabled: () -> Boolean = { false },
    private val mediaKeyProvider: com.raulshma.lenscast.core.MediaCrypto.KeyProvider? = null,
) {

    sealed interface Result {
        /** Saved: the output's file name and the frame count it was built from. */
        data class Saved(val fileName: String, val frameCount: Int) : Result

        /** Skipped/failed with a human-readable reason (already localized by the caller). */
        data class NotSaved(val reason: Reason, val detail: String = "") : Result
    }

    enum class Reason { NOT_ENOUGH_SOURCES, UNREADABLE_SOURCES, ASSEMBLY_FAILED, PUBLISH_FAILED }

    /**
     * Assembles the newest [lastN] photos at [fps]. Runs on the caller's
     * worker thread (long MediaCodec work — never Main). Serialized: the
     * manual path and the interval worker share this instance and the
     * decrypted-frames cache dir, so concurrent assemblies would clear each
     * other's frames. A failure is logged and swallowed — the photos are
     * safe either way.
     */
    fun assembleLatest(lastN: Int, fps: Int = 30): Result = synchronized(this) {
        val photos = TimelapseAssembler.selectSources(captureHistoryStore.history.value, lastN)
        if (photos.size < TimelapseAssembler.MIN_SOURCES) {
            return Result.NotSaved(Reason.NOT_ENOUGH_SOURCES, "have ${photos.size}")
        }

        // Keyed with the app's media key so encrypted-at-rest interval photos
        // decrypt into timelapse frames like any other read.
        val resolver = CaptureMediaResolver(
            context.contentResolver,
            mediaKeyProvider,
        )
        val tmpDir = File(context.cacheDir, "timelapse_frames").apply { mkdirs() }
        val result: Result = try {
            tmpDir.listFiles()?.forEach { it.delete() }
            var index = 0
            for (entry in photos) {
                val bytes = try {
                    resolver.openStream(entry.filePath)?.use { it.readBytes() }
                } catch (_: Exception) {
                    null
                } ?: continue
                val frame = File(tmpDir, MediaFileNaming.timelapseFrameName(index))
                try {
                    frame.writeBytes(bytes)
                } catch (e: Exception) {
                    Log.w(TAG, "Timelapse frame write failed for ${entry.fileName}", e)
                    continue
                }
                index++
            }
            if (index < TimelapseAssembler.MIN_SOURCES) {
                Result.NotSaved(Reason.UNREADABLE_SOURCES, "read $index")
            } else {
                assembleFrom(tmpDir, index, fps)
            }
        } finally {
            // Decrypted plaintext frames never outlive the assembly attempt.
            tmpDir.listFiles()?.forEach { it.delete() }
        }
        result
    }

    /** Muxes the decrypted frames in [tmpDir] and publishes the result. */
    private fun assembleFrom(tmpDir: File, frameCount: Int, fps: Int): Result {
        val outName = MediaFileNaming.timelapseName(Date())
        val outFile = File.createTempFile("lenscast_timelapse_", ".mp4", context.cacheDir)
        return try {
            val ok = TimelapseAssembler.assemble(tmpDir, outFile, fps)
            if (!ok) {
                return Result.NotSaved(Reason.ASSEMBLY_FAILED)
            }
            val published = CaptureVideoPublisher.publish(
                context = context,
                fileName = outName,
                sourceFile = outFile,
                encrypt = encryptionEnabled(),
                mediaKeyProvider = mediaKeyProvider,
            )
            if (published == null) {
                Result.NotSaved(Reason.PUBLISH_FAILED)
            } else {
                captureHistoryStore.add(
                    captureHistoryStore.createVideoEntry(
                        fileName = outName,
                        filePath = published.uriString,
                        fileSizeBytes = published.sizeBytes,
                        durationMs = frameCount * 1000L / fps,
                        // An assembled timelapse is interval-capture output;
                        // the timeline attributes it accordingly.
                        trigger = RecordingTrigger.INTERVAL,
                    )
                )
                BackupWorker.enqueue(context, published.uriString)
                Result.Saved(outName, frameCount)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Timelapse assembly failed", e)
            Result.NotSaved(Reason.ASSEMBLY_FAILED, e.message ?: "")
        } finally {
            outFile.delete()
        }
    }

    companion object {
        private const val TAG = "TimelapseComposer"
    }
}
