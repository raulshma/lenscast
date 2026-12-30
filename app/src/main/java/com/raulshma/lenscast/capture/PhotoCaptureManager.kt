package com.raulshma.lenscast.capture

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.ExifInterface
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.core.content.ContextCompat
import com.raulshma.lenscast.capture.model.CaptureMediaFormat
import com.raulshma.lenscast.core.StreamDefaults
import com.raulshma.lenscast.data.CaptureHistoryStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.Date
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Owns the photo-capture choreography: acquire the use case, take the photo,
 * record it in the capture history, release the use case. The camera screen,
 * the capture screen, and the Web API all go through this one interface.
 *
 * The write seam: with media encryption off, photos land in MediaStore
 * directly (CameraX writes the plaintext). With [encryptionEnabled] on, the
 * capture lands in a cacheDir temp file and [EncryptedMediaSink] streams it
 * into the same MediaStore row encrypted — one seam per state, both served
 * transparently by [CaptureMediaResolver] afterwards. Pre-Q devices keep the
 * legacy public-folder file path in both modes (ciphertext in the shared
 * Pictures folder would be unreadable noise to other apps).
 */
class PhotoCaptureManager(
    private val context: Context,
    private val cameraService: com.raulshma.lenscast.camera.CameraService,
    private val captureHistoryStore: CaptureHistoryStore,
    /** Live media-encryption gate, read per capture so a toggle needs no restart. */
    private val encryptionEnabled: () -> Boolean = { false },
    /** The key seam for the encrypted destination; required only while encrypting. */
    private val mediaKeyProvider: com.raulshma.lenscast.core.MediaCrypto.KeyProvider? = null,
    /**
     * Live RAW+JPEG gate, read per capture from the camera's effective photo
     * config (the device capability fold included). CameraX throws unless a
     * simultaneous RAW capture gets its own OutputFileOptions.
     */
    private val rawRequested: () -> Boolean = { false },
    /**
     * Live skin-smoothing strength 0..100 (issue #49), read per capture.
     * Applies to gallery photos and snapshots (the JPEG output only — a
     * RAW sibling stays raw); detection-evidence reads stay original.
     */
    private val smoothingStrengthPercent: () -> Int = { 0 },
) {

    private val smoothingScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // Read-back goes through the same transparent decrypt as every other
    // consumer, so a snapshot saved while encryption is on still returns
    // plaintext JPEG bytes to the /snapshot route.
    private val mediaResolver = CaptureMediaResolver(context.contentResolver, mediaKeyProvider)

    /**
     * Capture a photo into the gallery (MediaStore / Pictures/LensCast) and
     * record it in history. Returns the generated file name, or null when the
     * camera use case could not be acquired. [onSaved]/[onError] fire
     * asynchronously. [flashMode] is an [ImageCapture.FLASH_MODE_*] value.
     */
    fun captureToGallery(
        flashMode: Int = ImageCapture.FLASH_MODE_OFF,
        onSaved: (filePath: String, fileSizeBytes: Long) -> Unit = { _, _ -> },
        onError: (ImageCaptureException) -> Unit = {},
    ): String? {
        // CameraX use-case work must run on Main. UI callers are already
        // there — hop directly (a Dispatchers.Main dispatch from a blocked
        // Main looper would deadlock). Off-Main callers (server threads) go
        // through the same bounded Main hop as snapshots, via runBlocking.
        val imageCapture = if (android.os.Looper.getMainLooper().isCurrentThread) {
            cameraService.acquirePhotoCapture()
        } else {
            runBlocking { acquireUseCase() }
        }
        if (imageCapture == null) {
            return null
        }
        imageCapture.flashMode = flashMode
        val fileName = generateFileName()
        var destination: PhotoDestination? = null
        try {
            destination = destinationFor(fileName)
            takePicture(
                imageCapture,
                destination,
                takePictureCallback(
                    destination,
                    onSaved = { filePath, fileSizeBytes ->
                        finishCapture(fileName, filePath, fileSizeBytes, onSaved)
                    },
                    onError = { exception ->
                        cameraService.releasePhotoCapture()
                        onError(exception)
                    },
                ),
            )
        } catch (t: Throwable) {
            destination?.cleanup()
            releasePhotoCaptureOnMain()
            throw t
        }
        return fileName
    }

    /**
     * The gallery capture's save tail (issue #49's seam): history is
     * best-effort; the use-case release and the caller's completion signal
     * are unconditional — a throw above must not leak the photo slot or
     * strand the caller's callback (AutomationReceiver's goAsync window
     * would hold until the OS timeout). Runs on the callback thread (off
     * path) or dispatched to Main after smoothing (on path).
     */
    private fun finishCapture(
        fileName: String,
        filePath: String,
        fileSizeBytes: Long,
        onSaved: (filePath: String, fileSizeBytes: Long) -> Unit,
    ) {
        try {
            recordInHistory(fileName, filePath, fileSizeBytes)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to record capture in history", e)
        }
        cameraService.releasePhotoCapture()
        onSaved(filePath, fileSizeBytes)
    }

    /**
     * A saved photo as an event-log snapshot — the backfill for an event the
     * stream had no frame for: the photo taken for it, read back through the
     * transparent decrypt and sent down the same ladder as a frame
     * ([StreamDefaults.SNAPSHOT_TARGET_WIDTH_PX], the log policy's size cap).
     * Null when the photo cannot be read or decoded. Blocking, so callers
     * read off their own thread — the save callback arrives on the main one.
     */
    fun readEventSnapshot(filePath: String, recordedSizeBytes: Long): ByteArray? = readDownscaledCapture(
        mediaResolver = mediaResolver,
        filePath = filePath,
        recordedSizeBytes = recordedSizeBytes,
        targetMaxPx = StreamDefaults.SNAPSHOT_TARGET_WIDTH_PX,
        quality = StreamDefaults.SNAPSHOT_JPEG_QUALITY,
        accepts = DetectionEventLogPolicy::acceptsSnapshot,
    )

    sealed class GalleryCaptureResult {
        data class Success(val fileName: String) : GalleryCaptureResult()
        data class Error(val message: String) : GalleryCaptureResult()
    }

    /**
     * Suspend twin of [captureToGallery]: acquires the use case on Main,
     * awaits `takePicture` completion (or failure/timeout), records history
     * best-effort, and always releases the use-case slot before returning.
     * Used by the Web API capture handler so `POST /api/capture` only reports
     * success once the photo has actually landed.
     */
    suspend fun captureToGalleryAwait(
        flashMode: Int = ImageCapture.FLASH_MODE_OFF,
    ): GalleryCaptureResult = captureToGalleryAwait(flashMode, GALLERY_CAPTURE_TIMEOUT_MS)

    internal suspend fun captureToGalleryAwait(
        flashMode: Int,
        timeoutMs: Long,
    ): GalleryCaptureResult {
        return try {
            withAcquiredUseCase(
                flashMode = flashMode,
                unavailable = GalleryCaptureResult.Error("Camera not available"),
            ) { imageCapture ->
                val fileName = generateFileName()
                val destination = destinationFor(fileName)
                val (filePath, fileSizeBytes) = takePictureAwait(
                    imageCapture,
                    destination,
                    timeoutMs,
                ) ?: return@withAcquiredUseCase GalleryCaptureResult.Error("Capture timed out")

                if (filePath.isEmpty()) {
                    return@withAcquiredUseCase GalleryCaptureResult.Error("Photo could not be saved")
                }

                try {
                    recordInHistory(fileName, filePath, fileSizeBytes)
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to record capture in history", e)
                }
                GalleryCaptureResult.Success(fileName)
            }
        } catch (e: ImageCaptureException) {
            GalleryCaptureResult.Error(errorMessage("Capture failed", e))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Gallery capture failed", e)
            GalleryCaptureResult.Error(errorMessage("Capture error", e))
        }
    }

    sealed class SnapshotResult {
        data class Success(val data: ByteArray, val savedPath: String? = null) : SnapshotResult()
        data class Error(val message: String) : SnapshotResult()
    }

    /**
     * High-resolution snapshot returning the JPEG bytes. With
     * [saveToDisk] the photo also lands in the gallery and history.
     * Snapshots never fire the flash: a photo use case now outlives the
     * capture that took it, so it keeps that capture's flash mode until the
     * next capture says otherwise.
     */
    suspend fun captureSnapshot(saveToDisk: Boolean): SnapshotResult {
        return try {
            withAcquiredUseCase(
                flashMode = ImageCapture.FLASH_MODE_OFF,
                unavailable = SnapshotResult.Error("Camera not available"),
            ) { imageCapture ->
                if (saveToDisk) {
                    captureSnapshotToDisk(imageCapture)
                } else {
                    captureSnapshotToMemory(imageCapture)
                }
            }
        } catch (e: ImageCaptureException) {
            SnapshotResult.Error("Snapshot failed: ${e.message}")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "High-res snapshot failed", e)
            SnapshotResult.Error("Snapshot error: ${e.message}")
        }
    }

    private suspend fun <T> withAcquiredUseCase(
        flashMode: Int,
        unavailable: T,
        block: suspend (ImageCapture) -> T,
    ): T {
        val imageCapture = acquireUseCase() ?: return unavailable
        return try {
            imageCapture.flashMode = flashMode
            block(imageCapture)
        } finally {
            // NonCancellable keeps the keep-alive ref from leaking when an
            // outer timeout (e.g. StreamingServer's API dispatch cap) cancels
            // the capture coroutine.
            withContext(Dispatchers.Main + NonCancellable) {
                cameraService.releasePhotoCapture()
            }
        }
    }

    private fun releasePhotoCaptureOnMain() {
        if (android.os.Looper.getMainLooper().isCurrentThread) {
            cameraService.releasePhotoCapture()
        } else {
            runBlocking {
                withContext(Dispatchers.Main + NonCancellable) {
                    cameraService.releasePhotoCapture()
                }
            }
        }
    }

    private fun errorMessage(prefix: String, error: Throwable): String {
        val detail = error.message?.takeIf { it.isNotBlank() }
        return if (detail != null) "$prefix: $detail" else prefix
    }

    /**
     * The single acquire seam: a bounded hop onto Main. Both the gallery
     * path (off-Main callers) and the snapshot path funnel through here.
     */
    private suspend fun acquireUseCase(): ImageCapture? =
        withTimeoutOrNull(ACQUIRE_TIMEOUT_MS) {
            withContext(Dispatchers.Main) { cameraService.acquirePhotoCapture() }
        }

    private suspend fun captureSnapshotToDisk(imageCapture: ImageCapture): SnapshotResult {
        val fileName = generateFileName()
        val (filePath, fileSizeBytes) = takePictureAwait(imageCapture, destinationFor(fileName))
            ?: return SnapshotResult.Error("Snapshot timed out")

        recordInHistory(fileName, filePath, fileSizeBytes)
        val bytes = withContext(Dispatchers.IO) { loadCapturedBytes(filePath) }
            ?: return SnapshotResult.Error("No image data returned")
        return SnapshotResult.Success(bytes, filePath)
    }

    private suspend fun captureSnapshotToMemory(imageCapture: ImageCapture): SnapshotResult {
        val tempFile = File.createTempFile("lenscast_snapshot_", ".jpg", context.cacheDir)
        return try {
            takePictureAwait(imageCapture, FileDestination(tempFile, temporary = true))
                ?: return SnapshotResult.Error("Snapshot timed out")
            val bytes = withContext(Dispatchers.IO) { tempFile.readBytes() }
            SnapshotResult.Success(bytes)
        } finally {
            tempFile.delete()
        }
    }

    /**
     * The single picture-taking primitive: one callback shape, one timeout,
     * serving both disk and memory destinations.
     */
    private suspend fun takePictureAwait(
        imageCapture: ImageCapture,
        destination: PhotoDestination,
        timeoutMs: Long = SNAPSHOT_TIMEOUT_MS,
    ): Pair<String, Long>? =
        withTimeoutOrNull(timeoutMs) {
            try {
                suspendCancellableCoroutine { cont ->
                    takePicture(
                        imageCapture,
                        destination,
                        takePictureCallback(
                            destination,
                            onSaved = { filePath, fileSizeBytes ->
                                if (cont.isActive) cont.resume(filePath to fileSizeBytes)
                            },
                            onError = {
                                if (cont.isActive) cont.resumeWithException(it)
                            },
                        ),
                    )
                }
            } finally {
                // The encrypted destination's temp file (and any later temp
                // shape) dies with the attempt; a success already consumed it.
                destination.cleanup()
            }
        }

    /**
     * The one take-picture dispatch: RAW+JPEG needs the two-output-options
     * overload (CameraX throws `Simultaneous capture RAW and JPEG needs two
     * output file options` otherwise). A destination without a raw sink stays
     * on the single-output overload even if the setting asks for RAW.
     */
    private fun takePicture(
        imageCapture: ImageCapture,
        destination: PhotoDestination,
        callback: ImageCapture.OnImageSavedCallback,
    ) {
        val executor = ContextCompat.getMainExecutor(context)
        val rawOptions = destination.rawOutputOptions
        if (rawRequested() && rawOptions != null) {
            imageCapture.takePicture(rawOptions, destination.outputOptions, executor, callback)
        } else {
            imageCapture.takePicture(destination.outputOptions, executor, callback)
        }
    }

    private fun takePictureCallback(
        destination: PhotoDestination,
        onSaved: (filePath: String, fileSizeBytes: Long) -> Unit,
        onError: (ImageCaptureException) -> Unit,
    ) = object : ImageCapture.OnImageSavedCallback {
        override fun onImageSaved(output: ImageCapture.OutputFileResults) {
            // RAW+JPEG delivers two callbacks. Only JPEG completes this request.
            if (output.imageFormat == android.graphics.ImageFormat.RAW_SENSOR) return
            if (destination.strength <= 0f) {
                val saved = destination.saved(output)
                onSaved(saved.path, saved.sizeBytes)
                return
            }
            smoothingScope.launch {
                val result = runCatching { destination.saved(output) }
                withContext(Dispatchers.Main) {
                    result.fold(
                        onSuccess = { onSaved(it.path, it.sizeBytes) },
                        onFailure = {
                            destination.cleanup()
                            onError(ImageCaptureException(ImageCapture.ERROR_FILE_IO, "Photo save failed", it))
                        },
                    )
                }
            }
        }

        override fun onError(exception: ImageCaptureException) {
            // Drop the encrypted path's temp file (no-op elsewhere) before
            // the caller's error handler runs.
            destination.cleanup()
            onError(exception)
        }
    }

    /** A destination's post-save answer: where the photo landed, and the size to record. */
    private data class SavedPhoto(val path: String, val sizeBytes: Long)

    /** Where a photo lands, and how a saved result maps back to path + size. */
    private sealed interface PhotoDestination {
        val strength: Float get() = 0f
        val outputOptions: ImageCapture.OutputFileOptions

        /** The DNG sink, present when this destination can hold a RAW file. */
        val rawOutputOptions: ImageCapture.OutputFileOptions? get() = null

        /**
         * The one post-save hook: maps the saved output onto the path + size
         * the history records. The encrypted destination promotes its temp
         * file into MediaStore here — a write, never hidden behind a getter.
         */
        fun saved(output: ImageCapture.OutputFileResults): SavedPhoto

        /** Frees any intermediate artifact (the encrypted path's temp file). */
        fun cleanup() {}
    }

    private inner class MediaStoreDestination(private val fileName: String) : PhotoDestination {
        override val strength = smoothingStrength()
        private val staged = if (strength > 0f) File.createTempFile("lenscast_photo_", ".jpg", context.cacheDir) else null

        override fun cleanup() { staged?.delete() }

        @androidx.annotation.RequiresApi(Build.VERSION_CODES.Q)
        private fun publish(file: File): SavedPhoto {
            val resolver = context.contentResolver
            val values = contentValues(fileName, CaptureMediaFormat.MIME_PHOTO).apply {
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = checkNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values))
            try {
                checkNotNull(resolver.openOutputStream(uri)).use { sink ->
                    file.inputStream().use { it.copyTo(sink) }
                }
                values.clear()
                values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                check(resolver.update(uri, values, null, null) == 1)
                return SavedPhoto(uri.toString(), file.length())
            } catch (failure: Throwable) {
                runCatching { resolver.delete(uri, null, null) }
                throw failure
            }
        }

        private fun contentValues(name: String, mime: String) = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, CaptureMediaFormat.PHOTOS_WRITE_RELATIVE_PATH)
        }

        override val outputOptions = staged?.let { ImageCapture.OutputFileOptions.Builder(it).build() }
            ?: ImageCapture.OutputFileOptions.Builder(
            context.contentResolver,
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            contentValues(fileName, CaptureMediaFormat.MIME_PHOTO),
        ).build()

        override val rawOutputOptions = ImageCapture.OutputFileOptions.Builder(
            context.contentResolver,
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            contentValues(rawName(fileName), CaptureMediaFormat.MIME_RAW),
        ).build()

        override fun saved(output: ImageCapture.OutputFileResults): SavedPhoto {
            if (staged != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                try {
                    smoothFile(staged, strength)
                    return publish(staged)
                } finally {
                    cleanup()
                }
            }
            val uri = output.savedUri ?: return SavedPhoto("", 0L)
            // Query MediaStore SIZE post-save instead of recording 0 ("Unknown size").
            val size = try {
                context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.SIZE), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getLong(0) else 0L
                } ?: 0L
            } catch (_: Exception) {
                0L
            }
            return SavedPhoto(uri.toString(), size)
        }
    }

    private inner class FileDestination(val file: File, val temporary: Boolean = false) : PhotoDestination {
        override val strength = smoothingStrength()
        private val rawFile = File(file.parentFile, file.nameWithoutExtension + ".dng")

        override val outputOptions: ImageCapture.OutputFileOptions =
            ImageCapture.OutputFileOptions.Builder(file).build()

        override val rawOutputOptions: ImageCapture.OutputFileOptions =
            ImageCapture.OutputFileOptions.Builder(rawFile).build()

        override fun saved(output: ImageCapture.OutputFileResults): SavedPhoto {
            smoothFile(file, strength)
            return SavedPhoto(file.absolutePath, file.length())
        }

        override fun cleanup() {
            if (temporary) rawFile.delete()
        }
    }

    private fun destinationFor(fileName: String): PhotoDestination =
        when {
            Build.VERSION.SDK_INT < Build.VERSION_CODES.Q -> legacyFileDestination(fileName)
            encryptionEnabled() && mediaKeyProvider != null ->
                EncryptedMediaStoreDestination(fileName)
            else -> MediaStoreDestination(fileName)
        }

    /**
     * The encrypted variant of the MediaStore destination: CameraX writes the
     * photo into a cacheDir temp file, and [saved] — the one post-save hook
     * in the callback ladder — promotes it into MediaStore through the
     * [EncryptedMediaSink]. A failed promotion returns a blank path (the
     * history merge tolerates it, exactly like a provider rejection today).
     */
    private inner class EncryptedMediaStoreDestination(fileName: String) : PhotoDestination {
        override val strength = smoothingStrength()
        private val tempFile = File.createTempFile("lenscast_enc_", ".jpg", context.cacheDir)
        private val rawTempFile = File.createTempFile("lenscast_enc_", ".dng", context.cacheDir)
        private val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, CaptureMediaFormat.MIME_PHOTO)
            put(MediaStore.MediaColumns.RELATIVE_PATH, CaptureMediaFormat.PHOTOS_WRITE_RELATIVE_PATH)
        }

        @Volatile
        private var promoted: EncryptedMediaSink.SavedMedia? = null

        override val outputOptions: ImageCapture.OutputFileOptions =
            ImageCapture.OutputFileOptions.Builder(tempFile).build()

        // The RAW sibling stays a cacheDir temp file: the encrypted sink
        // promotes only the JPEG, and cleanup removes this before it can
        // land as plaintext in shared storage.
        override val rawOutputOptions: ImageCapture.OutputFileOptions =
            ImageCapture.OutputFileOptions.Builder(rawTempFile).build()

        override fun saved(output: ImageCapture.OutputFileResults): SavedPhoto {
            promote()
            return SavedPhoto(promoted?.uriString.orEmpty(), promoted?.storedSizeBytes ?: 0L)
        }

        override fun cleanup() {
            tempFile.delete()
            rawTempFile.delete()
        }

        private fun promote() {
            if (promoted != null) return
            // Skin smoothing (issue #49) lands on the PLAINTEXT temp here —
            // the one point where encrypted captures can still be smoothed
            // before the sink encrypts. The RAW temp is never touched.
            smoothFile(tempFile, strength)
            val provider = mediaKeyProvider ?: return
            val sink = EncryptedMediaSink(context.contentResolver, provider)
            promoted = runCatching {
                sink.writeFileToMediaStore(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    values,
                    tempFile,
                )
            }.getOrNull()
            tempFile.delete()
            rawTempFile.delete()
        }
    }

    @Suppress("DEPRECATION")
    private fun legacyFileDestination(fileName: String): PhotoDestination {
        val dir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
            CaptureMediaFormat.PHOTO_DIR_NAME,
        )
        if (!dir.exists()) dir.mkdirs()
        return FileDestination(File(dir, fileName))
    }

    private fun recordInHistory(fileName: String, filePath: String, fileSizeBytes: Long) {
        val entry = captureHistoryStore.createPhotoEntry(
            fileName = fileName,
            filePath = filePath,
            fileSizeBytes = fileSizeBytes,
        )
        captureHistoryStore.add(entry)
        enqueueBackup(filePath)
    }

    /** WebDAV backup, when enabled: one WorkManager request per capture. */
    private fun enqueueBackup(filePath: String) {
        runCatching { BackupWorker.enqueue(context, filePath) }
    }

    private fun smoothingStrength(): Float =
        smoothingStrengthPercent().coerceIn(0, 100) / 100f

    // Keep the original JPEG until its replacement is complete, including
    // metadata. Filtering in sensor coordinates preserves all EXIF orientations.
    private fun smoothFile(file: File, strength: Float) {
        if (strength <= 0f) return
        runCatching {
            val options = BitmapFactory.Options().apply { inMutable = true }
            val decoded = BitmapFactory.decodeFile(file.absolutePath, options) ?: return
            val temp = try {
                File.createTempFile("lenscast_filter_", ".jpg", file.parentFile)
            } catch (e: Exception) {
                decoded.recycle()
                throw e
            }
            try {
                val result = com.raulshma.lenscast.camera.smoothBitmap(decoded, strength) ?: return
                try {
                    temp.outputStream().use {
                        check(result.compress(Bitmap.CompressFormat.JPEG, SMOOTHED_JPEG_QUALITY, it))
                    }
                } finally {
                    if (result !== decoded) result.recycle()
                }
                val source = ExifInterface(file.absolutePath)
                val target = ExifInterface(temp.absolutePath)
                for (tag in PRESERVED_EXIF_TAGS) {
                    source.getAttribute(tag)?.let { target.setAttribute(tag, it) }
                }
                target.saveAttributes()
                check(temp.length() > 0 && temp.renameTo(file))
            } finally {
                decoded.recycle()
                temp.delete()
            }
        }.onFailure { Log.w(TAG, "Keeping original JPEG after smoothing failure", it) }
    }

    private fun loadCapturedBytes(filePath: String): ByteArray? {
        return try {
            // One scheme ladder: content URIs open through the resolver,
            // file URIs and plain paths from disk.
            mediaResolver.openStream(filePath)?.use { it.readBytes() }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load captured bytes", e)
            null
        }
    }

    companion object {
        private const val TAG = "PhotoCaptureManager"
        private const val ACQUIRE_TIMEOUT_MS = 2_000L
        // Bounded under StreamingServer's 10 s API_DISPATCH_TIMEOUT_MS (together
        // with ACQUIRE_TIMEOUT_MS) so a slow/wedged POST /api/capture returns a
        // JSON CaptureResponse error instead of timing out as HTTP 504.
        private const val GALLERY_CAPTURE_TIMEOUT_MS = 7_500L
        // Full-sensor MAXIMIZE_QUALITY + RAW+JPEG captures on HALs with
        // multi-frame HDR/MFNR can take several seconds before writing JPEG.
        private const val SNAPSHOT_TIMEOUT_MS = 15_000L
        private const val SMOOTHED_JPEG_QUALITY = 95

        private val PRESERVED_EXIF_TAGS = listOf(
            ExifInterface.TAG_ORIENTATION,
            ExifInterface.TAG_DATETIME,
            ExifInterface.TAG_DATETIME_ORIGINAL,
            ExifInterface.TAG_DATETIME_DIGITIZED,
            ExifInterface.TAG_MAKE,
            ExifInterface.TAG_MODEL,
            ExifInterface.TAG_SOFTWARE,
            ExifInterface.TAG_ARTIST,
            ExifInterface.TAG_USER_COMMENT,
            ExifInterface.TAG_EXPOSURE_TIME,
            ExifInterface.TAG_F_NUMBER,
            ExifInterface.TAG_ISO_SPEED_RATINGS,
            ExifInterface.TAG_FOCAL_LENGTH,
            ExifInterface.TAG_FLASH,
            ExifInterface.TAG_WHITE_BALANCE,
            ExifInterface.TAG_GPS_TIMESTAMP,
            ExifInterface.TAG_GPS_LATITUDE,
            ExifInterface.TAG_GPS_LATITUDE_REF,
            ExifInterface.TAG_GPS_LONGITUDE,
            ExifInterface.TAG_GPS_LONGITUDE_REF,
            ExifInterface.TAG_GPS_ALTITUDE,
            ExifInterface.TAG_GPS_ALTITUDE_REF,
            ExifInterface.TAG_GPS_PROCESSING_METHOD,
        )

        internal fun generateFileName(): String = MediaFileNaming.photoName(Date())

        /** The DNG sibling of a generated JPEG name (RAW+JPEG capture). */
        internal fun rawName(fileName: String): String =
            fileName.substringBeforeLast('.', fileName) + ".dng"
    }
}
