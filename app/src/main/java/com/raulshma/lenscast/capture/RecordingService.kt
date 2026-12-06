package com.raulshma.lenscast.capture

import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Build
import android.Manifest
import android.content.pm.PackageManager
import android.os.IBinder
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
import com.raulshma.lenscast.capture.model.CaptureMediaFormat
import com.raulshma.lenscast.core.ForegroundNotifications
import com.raulshma.lenscast.core.MicAccess
import com.raulshma.lenscast.capture.model.RecordingConfig
import com.raulshma.lenscast.capture.model.RecordingFailurePolicy
import com.raulshma.lenscast.capture.model.RecordingFailureReason
import com.raulshma.lenscast.capture.model.RecordingQuality
import com.raulshma.lenscast.capture.model.RecordingTrigger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Date
import java.util.EnumSet

/**
 * The foreground service that holds the live recording. It owns no public
 * state: every transition is reported to the app-scoped [RecordingController],
 * which all consumers observe. Camera binding goes through
 * CameraService's `bindRecording` seam — never through the provider directly.
 * What the service takes from the camera and the stream it keeps on a
 * ledger ([holds]) and gives back exactly, so a start that fails partway
 * never tears down what was holding the camera before it (issue #30).
 *
 * The write seam: plaintext recordings go straight to MediaStore through
 * CameraX's [MediaStoreOutputOptions]. With media encryption on, the Recorder
 * instead writes a temp file in cacheDir ([FileOutputOptions] — CameraX's
 * recorder cannot write through an app-owned stream), and the Finalize path
 * promotes it into MediaStore through the shared [EncryptedMediaSink] — the
 * same seam photos use — before the history entry and the backup enqueue
 * read the at-rest size. The extension stays `.mp4`; decryption is the
 * resolver's job.
 */
class RecordingService : Service() {

    /**
     * The service's shadow of RecordingController.state (Idle/Recording/
     * Finalizing — the service never holds Scheduled; scheduling lives in the
     * controller). Main-thread-written only; the controller's state remains
     * the only public truth — the reports (Started on the camera's Start
     * event, Finalizing on the stop intent, Stopped from the teardown ladder
     * and from onDestroy) go there.
     */
    private enum class Phase { Idle, Recording, Finalizing }

    private var phase = Phase.Idle
    private var retired = false
    private var startTimeMs: Long = 0
    private var recordingConfig: RecordingConfig? = null
    private var activeRecording: Recording? = null

    /**
     * A hold this recording can take from the camera and the stream, in the
     * order a start takes it.
     */
    private enum class Hold { RECORDING_AUDIO, KEEP_ALIVE, EXCLUSIVE_SESSION, RECORDING_BIND }

    /**
     * Everything this recording currently holds and has not given back. A
     * start records each hold as it takes it; the teardown releases only
     * what is here. The old teardown ran the whole ladder unconditionally,
     * so a start whose foreground promotion Android refused (issue #30) —
     * before it touched the camera at all — still dropped the live stream's
     * keep-alive, ended a session it never began, and rebound the stream's
     * camera: the camera closed the moment a background start was refused.
     */
    private val holds = EnumSet.noneOf(Hold::class.java)

    /** Drains the encrypted Finalize promotion off the main executor. */
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** The encrypted/MediaStore output target for the active recording, if any. */
    private data class PendingOutput(
        val tempFile: File?,
        val contentValues: ContentValues,
        val fileName: String,
    )

    private var pendingOutput: PendingOutput? = null

    /**
     * The ONE cast the service makes into the app: the narrow
     * [RecordingHost], never the full graph — see the interface for why.
     */
    private val app: RecordingHost by lazy { applicationContext as RecordingHost }
    private val recordingController: RecordingController by lazy { app.recordingController }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ForegroundNotifications.createChannel(this, CHANNEL_ID, "Recording")
    }

    override fun onDestroy() {
        // Retire first so any late CameraX Finalize landing on Main after
        // onDestroy logs and returns without touching holds or the controller.
        retired = true
        when (phase) {
            // Destroy mid-recording or mid-drain: no stop intent or promotion
            // will finish this session. Stop the recorder if it is not already
            // stopping, delete any temp plaintext, give back every hold, and
            // report stopped once so the controller and camera session cannot
            // outlive the service. Unchanged cost: the clip's history entry
            // is not written.
            Phase.Recording, Phase.Finalizing -> {
                val alreadyStopping = phase == Phase.Finalizing
                phase = Phase.Idle
                if (!alreadyStopping) {
                    runCatching { activeRecording?.stop() }
                }
                clearPendingOutput(deleteTemp = true)
                releaseHolds()
                recordingController.onServiceStopped()
            }
            Phase.Idle -> {}
        }
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val config = intent.getStringExtra(EXTRA_CONFIG)?.let { json ->
                    runCatching { RecordingConfigJson.decode(json) }.getOrNull()
                }
                startRecording(config)
            }
            ACTION_STOP -> stopRecording()
        }
        return START_NOT_STICKY
    }

    private fun startRecording(config: RecordingConfig?) {
        // A start while the previous recording is still draining would
        // overwrite activeRecording and lose the session when the pending
        // Finalize fires — drop it instead (the repeat policy re-issues) and
        // surface the dropped start on status.
        if (phase != Phase.Idle) {
            Log.w(TAG, "Dropping start intent while phase=$phase")
            recordingController.onServiceFailed(RecordingFailureReason.START_DROPPED)
            return
        }
        recordingConfig = config
        // The old `isFinalizingRecording = false` here is subsumed: the Idle
        // guard above already guarantees the phase is not Finalizing.
        startTimeMs = System.currentTimeMillis()

        val shouldIncludeAudio = config?.includeAudio ?: true
        val audioEnabled = shouldIncludeAudio && MicAccess.isGranted(this)

        val notification = ForegroundNotifications.build(
            this,
            CHANNEL_ID,
            "LensCast Recording",
            if (audioEnabled) "Recording video and audio..." else "Recording video...",
        )
        val cameraService = app.cameraService
        val fileName = MediaFileNaming.videoName(Date())

        try {
            if (audioEnabled) {
                app.streamingManager.setRecordingAudioCaptureActive(true)
                holds += Hold.RECORDING_AUDIO
            }

            ForegroundNotifications.startCameraForeground(
                this, ForegroundNotifications.RECORDING_NOTIFICATION_ID, notification, audioEnabled
            )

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
            val encrypting = app.settingsDataStore.mediaEncryptionEnabled.value &&
                app.mediaKeyProvider != null
            val tempFile = if (encrypting) {
                File.createTempFile("lenscast_enc_", ".mp4", cacheDir)
            } else {
                null
            }
            pendingOutput = PendingOutput(tempFile, contentValues, fileName)

            val quality = when (config?.quality ?: RecordingQuality.HIGH) {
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
                    this,
                    androidx.camera.video.FileOutputOptions.Builder(tempFile).build(),
                )
            } else {
                videoCapture.output.prepareRecording(
                    this,
                    MediaStoreOutputOptions
                        .Builder(contentResolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
                        .setContentValues(contentValues)
                        .build(),
                )
            }
            // Degrade to video-only rather than throwing if RECORD_AUDIO was
            // revoked between the camera screen's gate and the service start.
            if (audioEnabled &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
            ) {
                pendingRecording = pendingRecording.withAudioEnabled()
            }

            val currentRecording = pendingRecording
                .start(ContextCompat.getMainExecutor(this)) { event ->
                    when (event) {
                        is VideoRecordEvent.Start -> {
                            Log.d(TAG, "Recording started: $fileName")
                            recordingController.onServiceStarted(startTimeMs, recordingConfig)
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
            val cause = if (
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                e is android.app.ForegroundServiceStartNotAllowedException
            ) {
                RecordingFailurePolicy.DETAIL_FOREGROUND_START_REFUSED
            } else {
                e.javaClass.simpleName.takeIf { it.isNotBlank() }
            }
            cleanupFailedStart(cause)
        }
    }

    private fun stopRecording() {
        when (phase) {
            Phase.Recording -> {
                // Fall through to the drain below.
            }
            Phase.Idle, Phase.Finalizing -> {
                // Nothing live to drain. Report anyway so a stop aimed at a
                // stale service instance can never wedge the controller in a
                // non-Idle state. (Finalizing: the drain is already running;
                // the re-report is the same idempotent no-op.)
                recordingController.onServiceStopped()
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

        recordingController.onServiceFinalizing()
        currentRecording.stop()
    }

    internal fun onFinalized(error: Int, savedUri: android.net.Uri?) {
        if (retired) {
            Log.d(TAG, "Ignoring late Finalize after destroy (error=$error, uri=$savedUri)")
            return
        }
        val output = pendingOutput
        val tempFile = output?.tempFile
        // The duration is a Finalize-time fact; the encrypted promotion below
        // only spends IO time. [pendingOutput] keeps `tempFile` through the
        // drain so a service teardown can clean the plaintext temp.
        val duration = System.currentTimeMillis() - startTimeMs

        if (error == VideoRecordEvent.Finalize.ERROR_NONE && (savedUri != null || tempFile != null)) {
            serviceScope.launch {
                val filePath: String
                val fileSizeBytes: Long
                val fileName = output?.fileName.orEmpty()
                if (tempFile != null) {
                    // One encrypt-on-write seam for both capture types: the
                    // temp recording streams into the new MediaStore row as
                    // ciphertext; any failure removes the row (a lost clip,
                    // never a broken one).
                    val saved = EncryptedMediaSink(
                        contentResolver,
                        app.mediaKeyProvider!!,
                    ).writeFileToMediaStore(
                        MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                        output.contentValues,
                        tempFile,
                    )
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
                val entry = app.captureHistoryStore.createVideoEntry(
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
                app.captureHistoryStore.add(entry)
                BackupWorker.enqueue(applicationContext, filePath)
                Log.d(TAG, "Recording saved: $fileName at $filePath ($fileSizeBytes bytes)")
                withContext(Dispatchers.Main) { finishRecordingSession() }
            }
        } else {
            Log.e(TAG, "Recording error: $error, uri=$savedUri")
            clearPendingOutput(deleteTemp = true)
            savedUri?.let { failedUri ->
                runCatching {
                    contentResolver.delete(failedUri, null, null)
                }.onFailure { deleteError ->
                    Log.w(TAG, "Failed to clean up incomplete recording $failedUri", deleteError)
                }
            }
            finishRecordingSession()
            recordingController.onServiceFailed(
                RecordingFailureReason.RECORDING_ERROR,
                RecordingFailurePolicy.cameraXErrorName(error),
            )
        }
    }

    /** A completed recording: leave Finalizing, then the shared teardown. */
    private fun finishRecordingSession() {
        if (retired) return
        phase = Phase.Idle
        teardownSession()
    }

    /** A start that never came live: back to Idle, teardown, then record the failure. */
    private fun cleanupFailedStart(cause: String? = null) {
        phase = Phase.Idle
        // A failed start never promotes the encrypted temp output.
        clearPendingOutput(deleteTemp = true)
        teardownSession()
        recordingController.onServiceFailed(RecordingFailureReason.START_FAILED, cause)
    }

    private fun clearPendingOutput(deleteTemp: Boolean) {
        if (deleteTemp) pendingOutput?.tempFile?.delete()
        pendingOutput = null
    }

    /**
     * The one teardown ladder both a normal finish and a failed start run:
     * give back what the recording holds ([releaseHolds]), report stopped,
     * then retire the service.
     */
    private fun teardownSession() {
        clearPendingOutput(deleteTemp = false)
        releaseHolds()

        recordingController.onServiceStopped()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            // The boolean overload is the API-23 equivalent of REMOVE.
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        stopSelf()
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
            app.streamingManager.setRecordingAudioCaptureActive(false)
        }
        giveBack(Hold.EXCLUSIVE_SESSION, "end the recording's exclusive session") {
            app.cameraService.endExclusiveSession()
        }
        giveBack(Hold.KEEP_ALIVE, "release the recording's keep-alive") {
            app.cameraService.releaseKeepAlive()
        }
        giveBack(Hold.RECORDING_BIND, "restore the standard camera binding") {
            app.cameraService.unbindRecording()
        }
    }

    private fun queryMediaSize(uri: android.net.Uri): Long {
        return runCatching {
            contentResolver.query(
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
        const val ACTION_START = "com.raulshma.lenscast.START_RECORDING"
        const val ACTION_STOP = "com.raulshma.lenscast.STOP_RECORDING"
        const val EXTRA_CONFIG = "recording_config"
        private const val CHANNEL_ID = "recording_channel"
        private const val TAG = "RecordingService"
    }
}
