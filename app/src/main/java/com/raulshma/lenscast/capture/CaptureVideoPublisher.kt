package com.raulshma.lenscast.capture

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import com.raulshma.lenscast.capture.model.CaptureMediaFormat
import com.raulshma.lenscast.core.MediaCrypto
import java.io.File

/**
 * Shared MP4 publish ladder for temp-file video producers (`TimelapseComposer`
 * and `PreRollMuxerRecorder`): promotes an assembled `.mp4` through
 * [EncryptedMediaSink] when media encryption is enabled and a key exists,
 * through plain MediaStore `Movies/LensCast/` on API 29+, or to the legacy
 * public Movies folder below API 29. Partial MediaStore rows are deleted on
 * failure so half-written entries never linger.
 */
internal object CaptureVideoPublisher {

    private const val TAG = "CaptureVideoPublisher"

    data class Published(val uriString: String, val sizeBytes: Long)

    fun publish(
        context: Context,
        fileName: String,
        sourceFile: File,
        encrypt: Boolean,
        mediaKeyProvider: MediaCrypto.KeyProvider?,
    ): Published? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            @Suppress("DEPRECATION")
            val dir = CaptureMediaFormat.videoDir(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES),
            ).apply { mkdirs() }
            val target = File(dir, fileName)
            if (!sourceFile.renameTo(target) && !sourceFile.copyTo(target, overwrite = true).exists()) {
                return null
            }
            return Published(target.absolutePath, target.length())
        }

        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, CaptureMediaFormat.MIME_VIDEO)
            put(MediaStore.MediaColumns.RELATIVE_PATH, CaptureMediaFormat.VIDEOS_WRITE_RELATIVE_PATH)
        }
        val collection = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        if (encrypt && mediaKeyProvider != null) {
            val saved = EncryptedMediaSink(context.contentResolver, mediaKeyProvider)
                .writeFileToMediaStore(collection, values, sourceFile)
                ?: return null
            return Published(saved.uriString, saved.storedSizeBytes)
        }

        var insertedUri: Uri? = null
        return runCatching {
            val uri: Uri = context.contentResolver.insert(collection, values) ?: return null
            insertedUri = uri
            context.contentResolver.openOutputStream(uri)?.use { out ->
                sourceFile.inputStream().use { it.copyTo(out) }
            } ?: error("MediaStore output stream unavailable")
            val size = context.contentResolver.query(
                uri, arrayOf(MediaStore.MediaColumns.SIZE), null, null, null,
            )?.use { c -> if (c.moveToFirst()) c.getLong(0) else 0L } ?: 0L
            Published(uri.toString(), if (size > 0L) size else sourceFile.length())
        }.onFailure { cause ->
            Log.e(TAG, "Video publish failed", cause)
            insertedUri?.let { runCatching { context.contentResolver.delete(it, null, null) } }
        }.getOrNull()
    }
}
