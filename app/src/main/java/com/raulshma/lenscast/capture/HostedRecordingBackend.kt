package com.raulshma.lenscast.capture

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.raulshma.lenscast.R
import com.raulshma.lenscast.camera.CameraService
import com.raulshma.lenscast.capture.model.RecordingConfig
import com.raulshma.lenscast.capture.model.RecordingFailureReason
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
 * tears down what was holding the camera before it (issue #30). That take
 * lifecycle — ledger, write seam, start/stop/finalize/teardown ladders —
 * is [RecordingTakeSession]'s, shared with the service; this class is its
 * hosted adapter: the two-hop start, the microphone claim, and the ordinary
 * notification build/post/cancel hooks.
 *
 * The one behaviour that differs is audio: a hosted take can only capture the
 * microphone if the host's promotion carries the MICROPHONE type, so the
 * backend asks the host to gain that standing first and degrades to a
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

    private val mainHandler = Handler(Looper.getMainLooper())
    private val notificationManager = context.getSystemService(NotificationManager::class.java)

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

    private val hooks = object : RecordingTakeSession.Hooks {
        override val logTag: String = TAG

        override fun buildNotification(audioEnabled: Boolean): Notification {
            ForegroundNotifications.createChannel(context, CHANNEL_ID, context.getString(R.string.notif_channel_recording))
            return ForegroundNotifications.build(
                context,
                CHANNEL_ID,
                context.getString(R.string.notif_recording_title),
                context.getString(if (audioEnabled) R.string.notif_recording_audio else R.string.notif_recording_video),
                ongoing = true,
            )
        }

        override fun promote(notification: Notification, audioEnabled: Boolean) {
            // The whole point of this backend: no promotion. The runtime host
            // already holds the while-in-use standing this take runs inside,
            // and a second typed startForeground would be refused outright.
            notificationManager.notify(ForegroundNotifications.RECORDING_NOTIFICATION_ID, notification)
        }

        override fun teardownEpilogue() {
            // There is no service to retire — the backend is app-scoped and a
            // new take reuses it; the ordinary notification just goes away.
            runCatching {
                notificationManager.cancel(ForegroundNotifications.RECORDING_NOTIFICATION_ID)
            }.onFailure { Log.w(TAG, "Failed to clear the recording notification", it) }
        }

        override fun mapStartFailureCause(error: Exception): String? =
            error.javaClass.simpleName.takeIf { it.isNotBlank() }

        override fun onStopWhileIdle() {
            // A start still resolving its microphone standing has no phase of
            // its own: this stop is its verdict, and the take must not come
            // live behind it.
            stopBeforeStart = startPending
        }
    }

    /** The shared take lifecycle, collaborators passed explicitly. */
    private val session = RecordingTakeSession(
        context = context,
        scope = scope,
        cameraService = cameraService,
        streamingManager = streamingManager,
        settingsDataStore = settingsDataStore,
        captureHistoryStore = captureHistoryStore,
        mediaKeyProvider = mediaKeyProvider,
        callbacks = callbacks,
        hooks = hooks,
    )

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
        mainHandler.post { session.stopOnMain() }
    }

    /**
     * The main-thread half of a start: the phase guard first, so a start
     * landing on a draining take claims nothing, then the microphone claim
     * and the host's re-promotion off-main, then the session back on main.
     */
    private fun beginStart(config: RecordingConfig) {
        if (session.phase != RecordingTakeSession.Phase.Idle) {
            Log.w(TAG, "Dropping start while phase=${session.phase}")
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
     * [startOnMain] as the session's pre-claimed audio hold.
     */
    private suspend fun claimHostMicrophone(config: RecordingConfig): Boolean {
        if (!config.includeAudio || !MicAccess.isGranted(context)) return false
        val manager = streamingManager()
        manager.setRecordingAudioCaptureActive(true)
        val granted = try {
            ensureHostMicrophoneStanding?.invoke() == true
        } catch (e: SecurityException) {
            Log.w(TAG, "Microphone promotion refused, keeping camera-only recording", e)
            false
        } catch (e: IllegalStateException) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Log.w(TAG, "Microphone promotion unavailable, keeping camera-only recording", e)
            false
        }
        if (granted) return true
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
        if (session.phase != RecordingTakeSession.Phase.Idle || stopBeforeStart) {
            Log.w(TAG, "Dropping start while phase=${session.phase} stopBeforeStart=$stopBeforeStart")
            if (audioStanding) {
                session.releasePreclaimedAudioIfNotHeld()
            }
            stopBeforeStart = false
            callbacks.onFailed(RecordingFailureReason.START_DROPPED)
            return
        }
        if (config.includeAudio && MicAccess.isGranted(context) && !audioStanding) {
            Log.w(TAG, "Host could not gain MICROPHONE standing; recording a silent clip")
        }
        session.startOnMain(config, audioEnabled = audioStanding, audioPreclaimed = true)
    }

    companion object {
        private const val CHANNEL_ID = "recording_channel"
        private const val TAG = "HostedRecordingBackend"
    }
}
