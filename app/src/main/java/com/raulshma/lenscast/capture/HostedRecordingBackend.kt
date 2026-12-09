package com.raulshma.lenscast.capture

import android.Manifest
import android.app.NotificationManager
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Log
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.core.content.ContextCompat
import com.raulshma.lenscast.camera.CameraService
import com.raulshma.lenscast.capture.model.CaptureMediaFormat
import com.raulshma.lenscast.capture.model.RecordingConfig
import com.raulshma.lenscast.capture.model.RecordingFailurePolicy
import com.raulshma.lenscast.capture.model.RecordingFailureReason
import com.raulshma.lenscast.capture.model.RecordingQuality
import com.raulshma.lenscast.capture.model.RecordingTrigger
import com.raulshma.lenscast.core.ForegroundNotifications
import com.raulshma.lenscast.core.MediaCrypto
import com.raulshma.lenscast.core.MicAccess
import com.raulshma.lenscast.data.CaptureHistoryStore
import com.raulshma.lenscast.data.SettingsDataStore
import com.raulshma.lenscast.streaming.StreamingManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Date
import java.util.EnumSet

/**
 * The recording that runs INSIDE the runtime host's own foreground promotion
 * instead of promoting a service of its own.
 *
 * Why this backend exists: on stock Android a while-in-use `startForeground`
 * is refused for a *newly started* service while the app is in the background
 * — the service start is allowed (the UID is already in FGS state) but its
 * while-in-use allowance is not, so `RecordingService`'s promotion throws
 * `SecurityException` and the clip is lost. An already-foreground service may
 * be re-typed freely, which the runtime host's surveillance/streaming
 * promotion already is. Measured on Android 17 / SDK 37: a new service's
 * CAMERA and CAMERA|MICROPHONE promotions were both refused from the
 * background, while the host re-typed to CAMERA and then CAMERA|MICROPHONE
 * from the same state without trouble.
 *
 * So this backend takes no Intent and calls no `startForeground` at all: it
 * runs in-process on the app scope, posts an ordinary (non-foreground)
 * notification on the recording slot, and keeps every camera/stream hold
 * [RecordingService] keeps — the same ledger, the same order, the same
 * give-back-only-what-was-taken rule, so a start that fails partway never
 * tears down what was holding the camera before it (issue #30).
 *
 * The write seam is [RecordingService]'s: plaintext rides MediaStore directly,
 * encryption rides a temp file promoted through [EncryptedMediaSink] on
 * Finalize. The one behaviour that differs is audio: a hosted take can only
 * capture the microphone if the host's promotion carries the MICROPHONE type,
 * so the backend asks the host to gain that standing first and degrades to a
 * silent clip when it cannot — a lost clip is the failure this whole path
 * exists to remove, and a silent one still records the event.
 */
internal class HostedRecordingBackend(
    private val context: Context,
    private val scope: CoroutineScope,
    private val cameraService: CameraService,
    /**
     * Resolved on use, never at construction: the streaming manager's own
     * initialization builds the Web API stack, which resolves the recording
     * controller — a constructor-time read here would close that lazy cycle
     * and deadlock the composition root.
     */
    private val streamingManager: () -> StreamingManager,
    private val settingsDataStore: SettingsDataStore,
    private val captureHistoryStore: CaptureHistoryStore,
    private val mediaKeyProvider: () -> MediaCrypto.KeyProvider?,
    /**
     * Asks the runtime host to gain MICROPHONE standing and resolves once it
     * has (or could not). Null when no such seam is wired — the take then runs
     * video-only rather than opening the mic with no while-in-use grant.
     */
    private val ensureHostMicrophoneStanding: (suspend () -> Boolean)?,
    private val callbacks: RecordingBackend.Callbacks,
) : RecordingBackend {

    /**
     * The backend's shadow of the controller's state. Main-thread-written only;
     * the controller remains the only public truth.
     */
    private enum class Phase { Idle, Recording, Finalizing }

    /**
     * A hold this recording can take from the camera and the stream, in the
     * order a start takes it.
     */
    private enum class Hold { RECORDING_AUDIO, KEEP_ALIVE, EXCLUSIVE_SESSION, RECORDING_BIND }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val notificationManager = context.getSystemService(NotificationManager::class.java)

    private var phase = Phase.Idle
    private var startTimeMs: Long = 0
    private var recordingConfig: RecordingConfig? = null
    private var activeRecording: Recording? = null

    /** Everything this recording holds and has not given back. */
    private val holds = EnumSet.noneOf(Hold::class.java)

    /** The encrypted/MediaStore output target for the active recording, if any. */
    private data class PendingOutput(
        val tempFile: File?,
        val contentValues: ContentValues,
        val fileName: String,
    )

    private var pendingOutput: PendingOutput? = null

    /**
     * A start has passed the phase guard and is resolving its microphone
     * standing; the session itself has not begun yet. Main-thread-written.
     */
    private var startPending = false

    /**
     * A stop landed inside that window. The stop already reported `onStopped`,
     * so the take must never come live — an unstoppable recording is worse
     * than a lost one. Main-thread-written.
     */
    private var stopBeforeStart = false

    override fun start(config: RecordingConfig): Boolean {
        // The start is on its way: the mic standing is resolved off the main
        // thread and the camera work lands on it, so the caller must not be
        // told the launch was refused before anything was attempted. A start
        // that never comes live reports failed + stopped, which retires the
        // controller's in-flight mark.
        mainHandler.post { beginStart(config) }
        return true
    }

    override fun stop() {
        mainHandler.post { stopOnMain() }
    }

    /**
     * The main-thread half of a start: the phase guard first, so a start
     * landing on a draining take claims nothing, then the microphone claim
     * and the host's re-promotion off-main, then the session back on main.
     */
    private fun beginStart(config: RecordingConfig) {
        if (phase != Phase.Idle) {
            Log.w(TAG, "Dropping start while phase=$phase")
            callbacks.onFailed(RecordingFailureReason.START_DROPPED)
            return
        }
        startPending = true
        stopBeforeStart = false
        scope.launch {
            val audioStanding = claimHostMicrophone(config)
            withContext(Dispatchers.Main) { startOnMain(config, audioStanding) }
        }
    }

    /**
     * Claim the microphone for this take and wait for the host's promotion to
     * carry the MICROPHONE type. The claim has to precede the ask: the host's
     * `microphoneTypeNeeded()` verdict is what decides whether its next typed
     * promotion carries MICROPHONE, so a claim taken after the ask leaves the
     * host camera-only and every hosted clip silent. A claim the host could
     * not honour is released here; a claim the take keeps is handed to
     * [startOnMain] as [Hold.RECORDING_AUDIO].
     */
    private suspend fun claimHostMicrophone(config: RecordingConfig): Boolean {
        if (!config.includeAudio || !MicAccess.isGranted(context)) return false
        val manager = streamingManager()
        manager.setRecordingAudioCaptureActive(true)
        if (ensureHostMicrophoneStanding?.invoke() == true) return true
        manager.setRecordingAudioCaptureActive(false)
        return false
    }

    private fun startOnMain(config: RecordingConfig, audioStanding: Boolean) {
        startPending = false
        // A start that landed while the previous recording was still draining
        // would overwrite activeRecording and lose the session when the
        // pending Finalize fires — drop it instead (the repeat policy
        // re-issues) and surface the dropped start on status. A take that
        // already owns the phase owns the microphone claim too, so this
        // start's own claim is released only when the live take holds none.
        if (phase != Phase.Idle || stopBeforeStart) {
            Log.w(TAG, "Dropping start while phase=$phase stopBeforeStart=$stopBeforeStart")
            if (audioStanding && !holds.contains(Hold.RECORDING_AUDIO)) {
                streamingManager().setRecordingAudioCaptureActive(false)
            }
            stopBeforeStart = false
            callbacks.onFailed(RecordingFailureReason.START_DROPPED)
            return
        }
        recordingConfig = config
        startTimeMs = System.currentTimeMillis()

        val audioEnabled = audioStanding
        if (config.includeAudio && MicAccess.isGranted(context) && !audioStanding) {
            Log.w(TAG, "Host could not gain MICROPHONE standing; recording a silent clip")
        }

        ForegroundNotifications.createChannel(context, CHANNEL_ID, "Recording")
        val notification = ForegroundNotifications.build(
            context,
            CHANNEL_ID,
            "LensCast Recording",
            if (audioEnabled) "Recording video and audio..." else "Recording video...",
            ongoing = true,
        )
        val fileName = MediaFileNaming.videoName(Date())

        try {
            // The microphone was already claimed off-main (the host's verdict
            // depends on it); the hold is what gives it back.
            if (audioEnabled) {
                holds += Hold.RECORDING_AUDIO
            }

            // The whole point of this backend: no promotion. The runtime host
            // already holds the while-in-use standing this take runs inside,
            // and a second typed startForeground would be refused outright.
            notificationManager.notify(ForegroundNotifications.RECORDING_NOTIFICATION_ID, notification)

            cameraService.acquireKeepAlive()
            holds += Hold.KEEP_ALIVE
            cameraService.beginExclusiveSession()
            holds += Hold.EXCLUSIVE_SESSION

            val contentValues = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                put(MediaStore.MediaColumns.MIME_TYPE, CaptureMediaFormat.MIME_VIDEO)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.MediaColumns.RELATIVE_PATH, CaptureMediaFormat.VIDEOS_WRITE_RELATIVE_PATH)
                }
            }

            // The write seam: plaintext rides MediaStore directly; encryption
            // rides a temp file promoted through the EncryptedMediaSink on
            // Finalize (CameraX's recorder cannot write through an app-owned
            // stream). A keyless encryption flip fails open to plaintext
            // rather than losing the recording.
            val encrypting = settingsDataStore.mediaEncryptionEnabled.value &&
                mediaKeyProvider() != null
            val tempFile = if (encrypting) {
                File.createTempFile("lenscast_enc_", ".mp4", context.cacheDir)
            } else {
                null
            }
            pendingOutput = PendingOutput(tempFile, contentValues, fileName)

            val quality = when (config.quality) {
                RecordingQuality.HIGH -> Quality.HIGHEST
                RecordingQuality.MEDIUM -> Quality.FHD
                RecordingQuality.LOW -> Quality.HD
            }

            val recorder = Recorder.Builder()
                .setQualitySelector(QualitySelector.from(quality))
                .build()

            val videoCapture = VideoCapture.withOutput(recorder)

            // The MP4 carries the effective output rotation as track metadata
            // (issue #6): the target rotation is computed fresh per recording
            // start, so players show the file upright on a mounted phone
            // without any transcode.
            videoCapture.targetRotation = cameraService.captureTargetRotation()

            // On the ledger BEFORE the bind: the camera seam's ladder unbinds
            // the standard session before each attempt, so a bind it refuses
            // leaves that session down — and only the teardown's unbind (the
            // standard rebind) puts it back.
            holds += Hold.RECORDING_BIND
            if (!cameraService.bindRecording(videoCapture)) {
                Log.e(TAG, "Could not bind camera for recording")
                cleanupFailedStart(RecordingFailurePolicy.DETAIL_CAMERA_BIND_REFUSED)
                return
            }

            // prepareRecording's two concrete OutputOptions overloads don't
            // accept the if/else's common supertype, so the output choice and
            // the prepare call stay in the same branch.
            var pendingRecording = if (tempFile != null) {
                videoCapture.output.prepareRecording(
                    context,
                    androidx.camera.video.FileOutputOptions.Builder(tempFile).build(),
                )
            } else {
                videoCapture.output.prepareRecording(
                    context,
                    MediaStoreOutputOptions
                        .Builder(context.contentResolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
                        .setContentValues(contentValues)
                        .build(),
                )
            }
            // Degrade to video-only rather than throwing if RECORD_AUDIO was
            // revoked between the start and the bind.
            if (audioEnabled &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
            ) {
                pendingRecording = pendingRecording.withAudioEnabled()
            }

            val currentRecording = pendingRecording
                .start(ContextCompat.getMainExecutor(context)) { event ->
                    when (event) {
                        is VideoRecordEvent.Start -> {
                            Log.d(TAG, "Recording started: $fileName")
                            callbacks.onStarted(startTimeMs, config)
                        }
                        is VideoRecordEvent.Finalize -> {
                            val savedUri = event.outputResults.outputUri.takeIf {
                                it.toString().isNotBlank()
                            }
                            onFinalized(event.error, savedUri)
                        }
                    }
                }

            activeRecording = currentRecording
            phase = Phase.Recording
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start recording", e)
            cleanupFailedStart(e.javaClass.simpleName.takeIf { it.isNotBlank() })
        }
    }

    private fun stopOnMain() {
        when (phase) {
            Phase.Recording -> {
                // Fall through to the drain below.
            }
            Phase.Idle, Phase.Finalizing -> {
                // Nothing live to drain. Report anyway so a stop aimed at a
                // stale take can never wedge the controller in a non-Idle
                // state. (Finalizing: the drain is already running; the
                // re-report is the same idempotent no-op.)
                // A start still resolving its microphone standing has no phase
                // of its own: this stop is its verdict, and the take must not
                // come live behind it.
                stopBeforeStart = startPending
                callbacks.onStopped()
                return
            }
        }
        phase = Phase.Finalizing

        val currentRecording = activeRecording
        if (currentRecording == null) {
            finishRecordingSession()
            return
        }

        val duration = System.currentTimeMillis() - startTimeMs
        Log.d(TAG, "Recording stopped. Duration: ${duration}ms")

        callbacks.onFinalizing()
        currentRecording.stop()
    }

    private fun onFinalized(error: Int, savedUri: android.net.Uri?) {
        val output = pendingOutput
        val tempFile = output?.tempFile
        // The duration is a Finalize-time fact; the encrypted promotion below
        // only spends IO time. [pendingOutput] keeps `tempFile` through the
        // drain so a teardown can clean the plaintext temp.
        val duration = System.currentTimeMillis() - startTimeMs

        if (error == VideoRecordEvent.Finalize.ERROR_NONE && (savedUri != null || tempFile != null)) {
            scope.launch {
                val filePath: String
                val fileSizeBytes: Long
                val fileName = output?.fileName.orEmpty()
                if (tempFile != null) {
                    // One encrypt-on-write seam for both capture types: the
                    // temp recording streams into the new MediaStore row as
                    // ciphertext; any failure removes the row (a lost clip,
                    // never a broken one).
                    val saved = withContext(Dispatchers.IO) {
                        EncryptedMediaSink(
                            context.contentResolver,
                            mediaKeyProvider()!!,
                        ).writeFileToMediaStore(
                            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                            output.contentValues,
                            tempFile,
                        )
                    }
                    clearPendingOutput(deleteTemp = true)
                    if (saved == null) {
                        Log.e(TAG, "Encrypted recording promotion failed; clip discarded")
                        withContext(Dispatchers.Main) { finishRecordingSession() }
                        return@launch
                    }
                    filePath = saved.uriString
                    fileSizeBytes = saved.storedSizeBytes
                } else {
                    clearPendingOutput(deleteTemp = false)
                    filePath = savedUri!!.toString()
                    fileSizeBytes = queryMediaSize(savedUri)
                }
                val entry = captureHistoryStore.createVideoEntry(
                    fileName = fileName,
                    filePath = filePath,
                    fileSizeBytes = fileSizeBytes,
                    durationMs = duration,
                    // Provenance stamped at creation: the config's trigger
                    // (folded to SCHEDULED by the controller's schedule path,
                    // MOTION/SOUND by the detection coordinator, CONTINUOUS_LOOP
                    // by the loop controller) — never reconstructed.
                    trigger = recordingConfig?.trigger ?: RecordingTrigger.MANUAL,
                )
                captureHistoryStore.add(entry)
                BackupWorker.enqueue(context, filePath)
                Log.d(TAG, "Recording saved: $fileName at $filePath ($fileSizeBytes bytes)")
                withContext(Dispatchers.Main) { finishRecordingSession() }
            }
        } else {
            Log.e(TAG, "Recording error: $error, uri=$savedUri")
            clearPendingOutput(deleteTemp = true)
            savedUri?.let { failedUri ->
                runCatching {
                    context.contentResolver.delete(failedUri, null, null)
                }.onFailure { deleteError ->
                    Log.w(TAG, "Failed to clean up incomplete recording $failedUri", deleteError)
                }
            }
            finishRecordingSession()
            callbacks.onFailed(
                RecordingFailureReason.RECORDING_ERROR,
                RecordingFailurePolicy.cameraXErrorName(error),
            )
        }
    }

    /** A completed recording: leave Finalizing, then the shared teardown. */
    private fun finishRecordingSession() {
        phase = Phase.Idle
        teardownSession()
    }

    /** A start that never came live: back to Idle, teardown, then record the failure. */
    private fun cleanupFailedStart(cause: String? = null) {
        phase = Phase.Idle
        // A failed start never promotes the encrypted temp output.
        clearPendingOutput(deleteTemp = true)
        teardownSession()
        callbacks.onFailed(RecordingFailureReason.START_FAILED, cause)
    }

    private fun clearPendingOutput(deleteTemp: Boolean) {
        if (deleteTemp) pendingOutput?.tempFile?.delete()
        pendingOutput = null
    }

    /**
     * The one teardown ladder both a normal finish and a failed start run:
     * give back what the recording holds ([releaseHolds]), report stopped,
     * then drop the notification. There is no service to retire — the backend
     * is app-scoped and a new take reuses it.
     */
    private fun teardownSession() {
        clearPendingOutput(deleteTemp = false)
        releaseHolds()

        callbacks.onStopped()

        runCatching {
            notificationManager.cancel(ForegroundNotifications.RECORDING_NOTIFICATION_ID)
        }.onFailure { Log.w(TAG, "Failed to clear the recording notification", it) }
    }

    /**
     * Give back exactly what this recording took, in the teardown's order —
     * audio, exclusive session, keep-alive, binding — and only what the
     * ledger still holds, so a re-run is a no-op and a start that died before
     * the camera never touches the camera. The exclusive session ends before
     * the binding is restored: the camera seam skips a rebind while an
     * exclusive session is active. Each step is best-effort — one release
     * throwing must not leave the rest held, nor the controller unreported.
     */
    private fun releaseHolds() {
        activeRecording = null

        fun giveBack(hold: Hold, what: String, release: () -> Unit) {
            if (!holds.remove(hold)) return
            runCatching(release).onFailure { Log.w(TAG, "Failed to $what", it) }
        }

        giveBack(Hold.RECORDING_AUDIO, "give the mic back to the stream") {
            streamingManager().setRecordingAudioCaptureActive(false)
        }
        giveBack(Hold.EXCLUSIVE_SESSION, "end the recording's exclusive session") {
            cameraService.endExclusiveSession()
        }
        giveBack(Hold.KEEP_ALIVE, "release the recording's keep-alive") {
            cameraService.releaseKeepAlive()
        }
        giveBack(Hold.RECORDING_BIND, "restore the standard camera binding") {
            cameraService.unbindRecording()
        }
    }

    private fun queryMediaSize(uri: android.net.Uri): Long {
        return runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(MediaStore.MediaColumns.SIZE),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val sizeIndex = cursor.getColumnIndex(MediaStore.MediaColumns.SIZE)
                    if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) {
                        cursor.getLong(sizeIndex)
                    } else {
                        0L
                    }
                } else {
                    0L
                }
            } ?: 0L
        }.getOrDefault(0L)
    }

    companion object {
        private const val CHANNEL_ID = "recording_channel"
        private const val TAG = "HostedRecordingBackend"
    }
}
