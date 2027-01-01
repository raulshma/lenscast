package com.raulshma.lenscast.capture

import android.Manifest
import android.app.Notification
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import android.os.SystemClock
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
import com.raulshma.lenscast.capture.model.RecordingPlaybackTiming
import com.raulshma.lenscast.capture.model.RecordingFailurePolicy
import com.raulshma.lenscast.capture.model.RecordingFailureReason
import com.raulshma.lenscast.capture.model.RecordingQuality
import com.raulshma.lenscast.capture.model.RecordingTrigger
import com.raulshma.lenscast.core.MediaCrypto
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
 * The one take lifecycle behind [RecordingService] and
 * [HostedRecordingBackend]: phase shadow, the hold ledger, the write seam,
 * and the start / stop / finalize / teardown ladders — identical in both
 * adapters and, before this extraction, copy-pasted between them.
 *
 * What the session takes from the camera and the stream it keeps on a ledger
 * ([holds]) and gives back exactly, so a start that fails partway never tears
 * down what was holding the camera before it (issue #30). The bind goes on
 * the ledger *before* `bindRecording()` because the seam's own ladder unbinds
 * the standard session before each attempt: a refused bind owes the
 * `unbindRecording()` rebind.
 *
 * The write seam: plaintext recordings go straight to MediaStore through
 * CameraX's [MediaStoreOutputOptions]. With media encryption on, the Recorder
 * instead writes a temp file in cacheDir ([androidx.camera.video.FileOutputOptions]
 * — CameraX's recorder cannot write through an app-owned stream), and the
 * Finalize path promotes it into MediaStore through the shared
 * [EncryptedMediaSink] — the same seam photos use — before the history entry
 * and the backup enqueue read the at-rest size. The extension stays `.mp4`;
 * decryption is the resolver's job.
 *
 * Threading is the contract both adapters already had: every entry point here
 * is main-thread-written (the service's intents and lifecycle arrive on Main;
 * the hosted backend marshals through its Main `Handler`), and only the
 * encrypted Finalize promotion runs on [scope], hopping back to Main to
 * finish. CameraX events arrive on the main executor, so [onFinalized] is
 * entered on Main.
 *
 * Everything genuinely different between the two transports enters through
 * [Hooks] — promotion, notification build, teardown epilogue, start-failure
 * cause mapping, the stop-while-idle window, and the log tag — each with a
 * real service adapter and a real hosted adapter. Collaborators arrive as
 * constructor parameters only; the session never casts a context to a graph.
 * Transitions are reported through [RecordingBackend.Callbacks] (the
 * controller's `onServiceStarted`/`Finalizing`/`Failed`/`Stopped` behind it).
 */
internal class RecordingTakeSession(
    private val context: Context,
    private val scope: CoroutineScope,
    private val cameraService: CameraService,
    /**
     * Resolved on use, never stored: the streaming manager's own
     * initialization builds the Web API stack, which resolves the recording
     * controller — a constructor-time read in the hosted wiring would close
     * that lazy cycle and deadlock the composition root.
     */
    private val streamingManager: () -> StreamingManager,
    private val settingsDataStore: SettingsDataStore,
    private val captureHistoryStore: CaptureHistoryStore,
    private val mediaKeyProvider: () -> MediaCrypto.KeyProvider?,
    private val callbacks: RecordingBackend.Callbacks,
    private val hooks: Hooks,
) {

    /** The adapter-owned differences, each with a service and a hosted implementation. */
    interface Hooks {
        /** The log tag this transport's ladders were logging under before extraction. */
        val logTag: String

        /**
         * Build the recording notification for the take about to start. Called
         * before the start ladder's `try`, exactly where both adapters built
         * it. The service builds the foreground notification (ongoing off);
         * the hosted backend creates the channel here and builds it ongoing.
         */
        fun buildNotification(audioEnabled: Boolean): Notification

        /**
         * Make the take visible inside its transport's standing: the service
         * promotes itself with a typed `startForeground` (CAMERA, plus
         * MICROPHONE when audio is live); the hosted backend posts an
         * ordinary notification inside the runtime host's existing promotion
         * and promotes nothing at all. Called inside the start ladder's
         * `try`, after the audio claim/hold, before the camera holds.
         */
        fun promote(notification: Notification, audioEnabled: Boolean)

        /**
         * What retires after a teardown has reported stopped: the service
         * drops its foreground state and stops itself; the hosted backend
         * cancels the ordinary notification (there is no service to retire —
         * the app-scoped backend is reused by the next take).
         */
        fun teardownEpilogue()

        /**
         * Map a start-ladder exception to the failure detail token. The
         * service maps Android's refused foreground-service start to
         * `foreground_start_refused`; the hosted backend has no promotion to
         * refuse and reports the exception's simple name.
         */
        fun mapStartFailureCause(error: Exception): String?

        /**
         * A stop landed while no take is live. The service has no pre-start
         * window (its next start is a fresh intent), so its adapter does
         * nothing here; the hosted backend records the stop against its
         * still-resolving start so the take never comes live behind it.
         */
        fun onStopWhileIdle()
    }

    /**
     * The session's shadow of RecordingController.state (Idle/Recording/
     * Finalizing — the session never holds Scheduled; scheduling lives in the
     * controller). Main-thread-written only; the controller's state remains
     * the only public truth — the reports (Started on the camera's Start
     * event, Finalizing on the stop intent, Stopped from the teardown ladder
     * and from [retire]) go there.
     */
    enum class Phase { Idle, Recording, Finalizing }

    internal var phase = Phase.Idle
        private set

    /**
     * Set only by the service's destroy path ([retire]); the hosted backend
     * is app-scoped and reused, so it never retires and its guard never
     * trips. Once true, a late CameraX Finalize landing after destroy logs
     * and returns without touching holds, files, or the controller.
     */
    private var retired = false

    private var startTimeMs: Long = 0

    /**
     * The playback-origin samples for the live take (issue #50): the
     * wall/elapsed pair at the CameraX Start event, and whether the
     * audio-enabled recording path was actually taken. Reset per start;
     * read at Finalize and folded by [RecordingPlaybackTiming] into the
     * history entry's origin — the finalize-time wall stamp alone would
     * date a segment by when its save finished, not by what it filmed.
     */
    private var startEventWallMs: Long? = null
    private var startEventElapsedMs: Long? = null
    private var audioTrackEnabled: Boolean? = null

    /**
     * The live take's config, as reported at Started. Nullable because the
     * service's intent may carry no decodable config; the hosted adapter
     * always passes a non-null one.
     */
    internal var recordingConfig: RecordingConfig? = null
        private set

    private var activeRecording: Recording? = null

    /**
     * A hold this recording can take from the camera and the stream, in the
     * order a start takes it.
     */
    enum class Hold { RECORDING_AUDIO, KEEP_ALIVE, EXCLUSIVE_SESSION, RECORDING_BIND }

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

    /** The encrypted/MediaStore output target for the active recording, if any. */
    data class PendingOutput(
        val tempFile: File?,
        val contentValues: ContentValues,
        val fileName: String,
    )

    private var pendingOutput: PendingOutput? = null

    /**
     * The main-thread start ladder. [audioEnabled] is the adapter's verdict
     * (the service derives it from the config and the mic permission here;
     * the hosted backend passes the microphone standing its off-main claim
     * resolved). [audioPreclaimed] says the mic claim was already taken
     * off-main (the hosted claim precedes its ask) and must not be re-claimed
     * — the hold is still recorded here, which is what gives it back.
     */
    fun startOnMain(config: RecordingConfig?, audioEnabled: Boolean, audioPreclaimed: Boolean) {
        // A start while the previous recording is still draining would
        // overwrite activeRecording and lose the session when the pending
        // Finalize fires — drop it instead (the repeat policy re-issues) and
        // surface the dropped start on status.
        if (phase != Phase.Idle) {
            Log.w(hooks.logTag, "Dropping start intent while phase=$phase")
            callbacks.onFailed(RecordingFailureReason.START_DROPPED)
            return
        }
        recordingConfig = config
        startEventWallMs = null
        startEventElapsedMs = null
        audioTrackEnabled = null
        // The old `isFinalizingRecording = false` here is subsumed: the Idle
        // guard above already guarantees the phase is not Finalizing.
        startTimeMs = System.currentTimeMillis()

        val notification = hooks.buildNotification(audioEnabled)
        val fileName = MediaFileNaming.videoName(Date())

        try {
            if (audioEnabled) {
                if (!audioPreclaimed) {
                    streamingManager().setRecordingAudioCaptureActive(true)
                }
                holds += Hold.RECORDING_AUDIO
            }

            hooks.promote(notification, audioEnabled)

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

            val quality = when (config?.quality ?: RecordingQuality.HIGH) {
                RecordingQuality.HIGH -> Quality.HIGHEST
                RecordingQuality.MEDIUM -> Quality.FHD
                RecordingQuality.LOW -> Quality.HD
            }

            val recorder = Recorder.Builder()
                .setQualitySelector(QualitySelector.from(quality))
                .apply {
                    val kbps = streamingManager().recordingBitrateKbps
                    if (kbps > 0) setTargetVideoEncodingBitRate(kbps * 1000)
                }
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
                Log.e(hooks.logTag, "Could not bind camera for recording")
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
            audioTrackEnabled = audioEnabled &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
            if (audioTrackEnabled == true) {
                pendingRecording = pendingRecording.withAudioEnabled()
            }

            val currentRecording = pendingRecording
                .start(ContextCompat.getMainExecutor(context)) { event ->
                    when (event) {
                        is VideoRecordEvent.Start -> {
                            // The playback-origin sample (issue #50): both
                            // clocks at the moment CameraX reports the
                            // recording live, the closest observable to the
                            // first frame. Folded at Finalize by
                            // RecordingPlaybackTiming.
                            startEventWallMs = System.currentTimeMillis()
                            startEventElapsedMs = SystemClock.elapsedRealtime()
                            Log.d(hooks.logTag, "Recording started: $fileName")
                            // The real nullable config: null only when the
                            // service intent carried no decodable config
                            // (the hosted adapter always passes non-null).
                            callbacks.onStarted(startTimeMs, recordingConfig)
                        }
                        is VideoRecordEvent.Finalize -> {
                            val savedUri = event.outputResults.outputUri.takeIf {
                                it.toString().isNotBlank()
                            }
                            // The recorder's own measured duration (issue
                            // #50): elapsed recording time excluding pauses,
                            // nanoseconds — the duration the playback mapping
                            // pairs with the Start-event origin.
                            val recordedDurationMs = event.recordingStats
                                ?.recordedDurationNanos
                                ?.let { it / 1_000_000L }
                            onFinalized(event.error, savedUri, recordedDurationMs)
                        }
                    }
                }

            activeRecording = currentRecording
            phase = Phase.Recording
        } catch (e: Exception) {
            Log.e(hooks.logTag, "Failed to start recording", e)
            cleanupFailedStart(hooks.mapStartFailureCause(e))
        }
    }

    /**
     * Give back a microphone claim taken off-main for a start that is being
     * dropped before its session began — unless the live take holds the
     * claim, in which case the claim being handed back is not this start's.
     * The hosted backend's dropped-start path.
     */
    fun releasePreclaimedAudioIfNotHeld() {
        if (!holds.contains(Hold.RECORDING_AUDIO)) {
            streamingManager().setRecordingAudioCaptureActive(false)
        }
    }

    fun stopOnMain() {
        when (phase) {
            Phase.Recording -> {
                // Fall through to the drain below.
            }
            Phase.Idle, Phase.Finalizing -> {
                // Nothing live to drain. Report anyway so a stop aimed at a
                // stale take can never wedge the controller in a non-Idle
                // state. (Finalizing: the drain is already running; the
                // re-report is the same idempotent no-op.)
                hooks.onStopWhileIdle()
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
        Log.d(hooks.logTag, "Recording stopped. Duration: ${duration}ms")

        callbacks.onFinalizing()
        currentRecording.stop()
    }

    fun onFinalized(error: Int, savedUri: Uri?, recordedDurationMs: Long? = null) {
        if (retired) {
            Log.d(hooks.logTag, "Ignoring late Finalize after destroy (error=$error, uri=$savedUri)")
            return
        }
        val output = pendingOutput
        val tempFile = output?.tempFile
        // The playback origin and measured duration are Finalize-time facts,
        // sampled here at the event — before any encrypted promotion spends
        // IO time below, so a slow promotion can neither stretch the span
        // nor date the segment by its save-finish time (issue #50).
        // [pendingOutput] keeps `tempFile` through the drain so a teardown
        // can clean the plaintext temp. The fallback duration (no Start
        // sample, no recorder stats) is the pre-existing wall span from the
        // start ladder, so a take that measured nothing still stamps what
        // it always stamped.
        val estimate = RecordingPlaybackTiming.estimate(
            startEventWallMs = startEventWallMs,
            startEventElapsedMs = startEventElapsedMs,
            finalizeWallMs = System.currentTimeMillis(),
            finalizeElapsedMs = SystemClock.elapsedRealtime(),
            recordedDurationMs = recordedDurationMs,
            audioTrackEnabled = audioTrackEnabled,
        )
        val duration = estimate.durationMs.takeIf { it > 0 }
            ?: (System.currentTimeMillis() - startTimeMs).coerceAtLeast(0L)

        if (error == VideoRecordEvent.Finalize.ERROR_NONE && (savedUri != null || tempFile != null)) {
            scope.launch {
                val filePath: String
                val fileSizeBytes: Long
                val fileName = output?.fileName.orEmpty()
                // Inspect the finalized container before encryption removes the
                // plaintext. Enabling the microphone alone doesn't prove a track.
                val hasAudio = if (estimate.hasAudio == false) false else withContext(Dispatchers.IO) {
                    readAudioTrack(tempFile, savedUri)
                }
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
                        Log.e(hooks.logTag, "Encrypted recording promotion failed; clip discarded")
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
                    // Issue #50: the origin sampled at the Start/Finalize
                    // events above, stamped now that the file exists — the
                    // entry's own timestamp stays the save-finish stamp the
                    // gallery ordering and retention read.
                    playbackStartMs = estimate.playbackStartMs,
                    hasAudio = hasAudio,
                    timingQuality = estimate.timingQuality,
                    detectionClipId = recordingConfig?.detectionClipId,
                )
                captureHistoryStore.add(entry)
                BackupWorker.enqueue(context.applicationContext, filePath)
                Log.d(hooks.logTag, "Recording saved: $fileName at $filePath ($fileSizeBytes bytes)")
                withContext(Dispatchers.Main) { finishRecordingSession() }
            }
        } else {
            Log.e(hooks.logTag, "Recording error: $error, uri=$savedUri")
            clearPendingOutput(deleteTemp = true)
            savedUri?.let { failedUri ->
                runCatching {
                    context.contentResolver.delete(failedUri, null, null)
                }.onFailure { deleteError ->
                    Log.w(hooks.logTag, "Failed to clean up incomplete recording $failedUri", deleteError)
                }
            }
            finishRecordingSession()
            callbacks.onFailed(
                RecordingFailureReason.RECORDING_ERROR,
                RecordingFailurePolicy.cameraXErrorName(error),
            )
        }
    }

    /**
     * The service destroy ladder, called only from the service adapter's
     * `onDestroy`: retire first so any late CameraX Finalize landing on Main
     * after destroy logs and returns without touching holds or the
     * controller. Destroy mid-recording or mid-drain: no stop intent or
     * promotion will finish this session — stop the recorder if it is not
     * already stopping, delete any temp plaintext, give back every hold, and
     * report stopped once so the controller and camera session cannot outlive
     * the service. The clip's history entry is not written, and the teardown
     * epilogue does not run (the service is already going away). The hosted
     * backend never calls this: it is app-scoped and reused.
     */
    fun retire() {
        retired = true
        when (phase) {
            Phase.Recording, Phase.Finalizing -> {
                val alreadyStopping = phase == Phase.Finalizing
                phase = Phase.Idle
                if (!alreadyStopping) {
                    runCatching { activeRecording?.stop() }
                }
                clearPendingOutput(deleteTemp = true)
                releaseHolds()
                callbacks.onStopped()
            }
            Phase.Idle -> {}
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
        callbacks.onFailed(RecordingFailureReason.START_FAILED, cause)
    }

    private fun clearPendingOutput(deleteTemp: Boolean) {
        if (deleteTemp) pendingOutput?.tempFile?.delete()
        pendingOutput = null
    }

    /**
     * The one teardown ladder both a normal finish and a failed start run:
     * give back what the recording holds ([releaseHolds]), report stopped,
     * then the transport's epilogue ([Hooks.teardownEpilogue]).
     */
    private fun teardownSession() {
        clearPendingOutput(deleteTemp = false)
        releaseHolds()

        callbacks.onStopped()

        hooks.teardownEpilogue()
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
            runCatching(release).onFailure { Log.w(hooks.logTag, "Failed to $what", it) }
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

    private fun readAudioTrack(tempFile: File?, savedUri: Uri?): Boolean? = runCatching {
        val extractor = MediaExtractor()
        try {
            if (tempFile != null) extractor.setDataSource(tempFile.absolutePath)
            else extractor.setDataSource(context, requireNotNull(savedUri), null)
            (0 until extractor.trackCount).any { index ->
                extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            }
        } finally {
            extractor.release()
        }
    }.getOrNull()

    private fun queryMediaSize(uri: Uri): Long {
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
}
