package com.raulshma.lenscast.capture

import android.app.Notification
import android.app.Service
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.IBinder
import com.raulshma.lenscast.capture.model.RecordingConfig
import com.raulshma.lenscast.capture.model.RecordingFailurePolicy
import com.raulshma.lenscast.capture.model.RecordingFailureReason
import com.raulshma.lenscast.core.ForegroundNotifications
import com.raulshma.lenscast.core.MicAccess
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel

/**
 * The foreground service that holds the live recording. It owns no public
 * state: every transition is reported to the app-scoped [RecordingController],
 * which all consumers observe. Camera binding goes through CameraService's
 * `bindRecording` seam — never through the provider directly.
 *
 * The take lifecycle itself — phase shadow, hold ledger, write seam, and the
 * start/stop/finalize/teardown ladders — lives in [RecordingTakeSession],
 * shared with [HostedRecordingBackend]; this class is its service adapter:
 * the intent surface, the typed CAMERA promotion, the foreground-refusal
 * cause mapping, and the `stopForeground` + `stopSelf` epilogue. What the
 * session takes from the camera and the stream it keeps on a ledger and
 * gives back exactly, so a start that fails partway never tears down what
 * was holding the camera before it (issue #30).
 */
class RecordingService : Service() {

    /**
     * The ONE cast the service makes into the app: the narrow
     * [RecordingHost], never the full graph — see the interface for why.
     */
    private val app: RecordingHost by lazy { applicationContext as RecordingHost }
    private val recordingController: RecordingController by lazy { app.recordingController }

    /** Drains the encrypted Finalize promotion off the main executor. */
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * The session reports Started through [RecordingBackend.Callbacks] with
     * the real (nullable) config — null when the intent carried no decodable
     * config, as the service has always reported — so this adapter forwards
     * the parameter straight to the controller.
     */
    private val callbacks = object : RecordingBackend.Callbacks {
        override fun onStarted(startedAtMs: Long, config: RecordingConfig?) {
            recordingController.onServiceStarted(startedAtMs, config)
        }

        override fun onFinalizing() = recordingController.onServiceFinalizing()

        override fun onFailed(reason: RecordingFailureReason, detail: String?) =
            recordingController.onServiceFailed(reason, detail)

        override fun onStopped() = recordingController.onServiceStopped()
    }

    private val hooks = object : RecordingTakeSession.Hooks {
        override val logTag: String = TAG

        override fun buildNotification(audioEnabled: Boolean): Notification =
            ForegroundNotifications.build(
                this@RecordingService,
                CHANNEL_ID,
                "LensCast Recording",
                if (audioEnabled) "Recording video and audio..." else "Recording video...",
            )

        override fun promote(notification: Notification, audioEnabled: Boolean) {
            ForegroundNotifications.startCameraForeground(
                this@RecordingService, ForegroundNotifications.RECORDING_NOTIFICATION_ID, notification, audioEnabled
            )
        }

        override fun teardownEpilogue() {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                // The boolean overload is the API-23 equivalent of REMOVE.
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
            stopSelf()
        }

        override fun mapStartFailureCause(error: Exception): String? = if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            error is android.app.ForegroundServiceStartNotAllowedException
        ) {
            RecordingFailurePolicy.DETAIL_FOREGROUND_START_REFUSED
        } else {
            error.javaClass.simpleName.takeIf { it.isNotBlank() }
        }

        override fun onStopWhileIdle() {
            // Nothing to record: the service has no pre-start window — its
            // next start arrives as a fresh intent, so a stop-while-idle
            // report is the whole story.
        }
    }

    /** The shared take lifecycle, resolved collaborators passed explicitly. */
    internal val takeSession: RecordingTakeSession by lazy {
        RecordingTakeSession(
            context = this,
            scope = serviceScope,
            cameraService = app.cameraService,
            streamingManager = { app.streamingManager },
            settingsDataStore = app.settingsDataStore,
            captureHistoryStore = app.captureHistoryStore,
            mediaKeyProvider = { app.mediaKeyProvider },
            callbacks = callbacks,
            hooks = hooks,
        )
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ForegroundNotifications.createChannel(this, CHANNEL_ID, "Recording")
    }

    override fun onDestroy() {
        // Retire first (inside the session) so any late CameraX Finalize
        // landing on Main after onDestroy logs and returns without touching
        // holds or the controller.
        takeSession.retire()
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
            ACTION_STOP -> takeSession.stopOnMain()
        }
        return START_NOT_STICKY
    }

    private fun startRecording(config: RecordingConfig?) {
        val shouldIncludeAudio = config?.includeAudio ?: true
        val audioEnabled = shouldIncludeAudio && MicAccess.isGranted(this)
        takeSession.startOnMain(config, audioEnabled, audioPreclaimed = false)
    }

    internal fun onFinalized(error: Int, savedUri: Uri?) {
        takeSession.onFinalized(error, savedUri)
    }

    companion object {
        const val ACTION_START = "com.raulshma.lenscast.START_RECORDING"
        const val ACTION_STOP = "com.raulshma.lenscast.STOP_RECORDING"
        const val EXTRA_CONFIG = "recording_config"
        private const val CHANNEL_ID = "recording_channel"
        private const val TAG = "RecordingService"
    }
}
