package com.raulshma.lenscast.streaming

import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.raulshma.lenscast.camera.CameraService
import com.raulshma.lenscast.camera.model.CameraErrorPolicy
import com.raulshma.lenscast.camera.model.CameraState
import com.raulshma.lenscast.camera.model.StreamStartOutcome
import com.raulshma.lenscast.core.KeyguardMonitor
import com.raulshma.lenscast.core.LockBypassController
import com.raulshma.lenscast.core.PowerManager
import com.raulshma.lenscast.core.SoftRestartLadder
import com.raulshma.lenscast.core.StreamWatchdog
import com.raulshma.lenscast.core.ThermalMonitor
import com.raulshma.lenscast.core.WatchdogPolicy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Owns the live-streaming session choreography: wake lock, thermal monitoring,
 * battery optimization, camera keep-alive, foreground service and watchdog.
 * It also owns the runtime foreground service's server-only mode: when the
 * camera web server is up with no live output, [ensureServerForeground] keeps
 * the service (and therefore outbound alert delivery) out of Android's
 * background-network firewall without holding the camera or a wake lock.
 *
 * And it owns armed detection's camera hold ([holdCameraForDetection] /
 * [releaseDetectionHold]): the detector's frames — and the clips they start —
 * need a camera of their own and a camera-typed foreground promotion to keep
 * that camera lawful once the app is no longer visible. That promotion can
 * only be taken while the app is visible, so the hold stands from the moment
 * detection is armed and [reassertDetectionForegroundIfHeld] retries a denied
 * promotion on the next visible resume.
 *
 * One begin()/end() pair per session replaces the per-caller copies that used
 * to live in Web API callers, CameraViewModel and StreamWatchdog. begin() is
 * idempotent — an already-active session is left alone — and end() tears down
 * only when no stream is live, so overlapping web/app sessions are safe.
 * begin/end/recovery are serialized on a mutex: a begin racing an end can
 * never leave a new stream attached to a session that is being torn down.
 * [recover] owns all three watchdog recovery tiers' mechanics — the watchdog
 * keeps only the tier decision, backoff, and verification — and [softRestart]
 * owns the soft-restart ladder's assembly around the same lock: callers
 * supply only the recording/server steps, never the choreography itself.
 *
 * The watchdog is resolved lazily because the watchdog itself receives this
 * session for recovery; neither side may touch the other at construction time.
 */
class StreamingSession(
    private val context: Context,
    private val cameraService: CameraService,
    streamingManagerProvider: () -> StreamingManager,
    private val powerManager: PowerManager,
    private val thermalMonitor: ThermalMonitor,
    private val keyguardMonitor: KeyguardMonitor,
    private val lockBypassController: LockBypassController,
    watchdogProvider: () -> StreamWatchdog,
) {

    private val streamWatchdog: StreamWatchdog by lazy(watchdogProvider)

    // Provider, not a direct reference: the manager constructs the Web API
    // stack (and through it this session) during its own lazy initialization,
    // so touching the manager here would re-enter that initializer.
    private val streamingManager: StreamingManager by lazy(streamingManagerProvider)

    private val active = AtomicBoolean(false)
    // Armed detection's own camera standing: one keep-alive ref plus the
    // camera-typed foreground promotion that keeps it lawful once the app is
    // no longer visible. Independent of [active] — a stream session ending
    // must not take the detector's camera with it, and arming detection must
    // not pretend a stream is live. Flipped only under [foregroundModeLock],
    // so every foreground handoff reads it atomically with [active].
    private val detectionHold = AtomicBoolean(false)
    // Serializes the foreground-service mode handoff with the session's
    // active bit. begin() and the server-state controller can otherwise
    // interleave a server promotion after a stream promotion, downgrading a
    // live stream to the camera-free CONNECTED_DEVICE type.
    private val foregroundModeLock = Any()
    // The recorder owns its camera binding. This hold keeps the host's
    // camera permission alive from backend selection through finalization.
    private val recordingHold = AtomicBoolean(false)

    private fun needsIdleCamera() = detectionHold.get() || recordingHold.get()

    internal fun tryHoldRecordingForeground(): Boolean = synchronized(foregroundModeLock) {
        // A queued server-only handoff may already have retired the host
        // even though the service has not processed the intent yet.
        if ((!active.get() && !detectionHold.get()) || !RuntimeForegroundStanding.holdsCameraTypedForeground) {
            return@synchronized false
        }
        recordingHold.compareAndSet(false, true)
    }

    internal fun releaseRecordingForeground() {
        synchronized(foregroundModeLock) {
            if (!recordingHold.getAndSet(false) || active.get() || detectionHold.get()) return
            if (streamingManager.isServerRunning.value) {
                sendIdleForegroundIntentBestEffort()
            } else if (!softRestartInProgress) {
                stopForegroundServiceLocked()
            }
        }
    }

    private val lifecycleMutex = Mutex()
    // The choreography lock: one owner at a time for the two whole-session
    // orchestrations that stop and start the server — a recovery tier
    // ([recover]) and the soft-restart ladder (held across its entire run
    // through [softRestart], via [MainApplication.launchSoftRestart] and
    // the heartbeat's SOFT_RESTART tier).
    // Without it the two flows interleave their stop/start legs over the
    // manager's lock-free fan-outs: a recovery's ensureServerRunning can
    // restart the server behind a ladder's back between its stopServer and
    // startServer steps, and the ladder's start then finds the port unusable
    // — StepFailed(startServer), server dark on every port, every later
    // start killed by the stale stop leg (the 0.2.3-beta.1 on-device repro
    // of the soft-restart × MEDIUM-recovery race; 7775db8's serialization
    // covers only the grace-window disarm leg). Lock order everywhere is
    // choreography BEFORE lifecycle (the ladder's end()/begin() and the HARD
    // tier take lifecycleMutex inside), so no ordering cycle exists.
    private val choreographyMutex = Mutex()
    @Volatile
    private var softRestartInProgress = false
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var optimizationJob: Job? = null
    private var cameraStateJob: Job? = null

    val isActive: Boolean get() = active.get()

    /**
     * Attach everything a live stream needs. Call once the stream started
     * successfully. When a session is already active (a second output
     * starting late) only the foreground-service type is re-asserted, so a
     * newly audio-carrying output always runs under the MICROPHONE type. On
     * failure the partially-attached pieces are unwound before rethrowing.
     */
    suspend fun begin() {
        lifecycleMutex.withLock {
            if (active.get()) {
                // A second output started late (or re-armed during a soft
                // restart): re-assert the foreground service type so a newly
                // audio-carrying output gets MICROPHONE. Tolerate background
                // FGS-start denial because the FGS itself is already live.
                try {
                    sendForegroundIntent(StreamingService.ACTION_START)
                } catch (e: Exception) {
                    if (isBackgroundStartRestriction(e)) {
                        Log.w(TAG, "Streaming FGS re-assert skipped in background: ${e.javaClass.simpleName}")
                    } else {
                        throw e
                    }
                }
                healLostKeepAlive()
                Log.d(TAG, "Streaming session foreground type re-asserted for late output start")
                return
            }
            synchronized(foregroundModeLock) { active.set(true) }
            var keepAliveAcquired = false
            var foregroundStarted = false
            try {
                powerManager.refreshBatteryState()
                powerManager.acquireWakeLock()
                thermalMonitor.startMonitoring()
                streamingManager.applyBatteryOptimization(powerManager.optimizationResult.value)
                if (!acquireKeepAliveAndRebind(allowPreviewReuse = true)) {
                    // A session without the camera keep-alive is a lie — fail
                    // loudly so the caller can stop the stream it just started.
                    throw IllegalStateException("Camera keep-alive attach timed out")
                }
                keepAliveAcquired = true
                startOptimizationPolling()
                startCameraStateWatch()
                try {
                    sendForegroundIntent(StreamingService.ACTION_START)
                    foregroundStarted = true
                } catch (e: Exception) {
                    if (isBackgroundStartRestriction(e)) {
                        // Background/locked start denied FGS promotion: keep
                        // server-only standing if alive and heal on resume.
                        Log.w(TAG, "Streaming FGS start denied in background; keeping session active", e)
                        sendIdleForegroundIntentBestEffort()
                    } else {
                        throw e
                    }
                }
                streamWatchdog.startMonitoring()
                Log.d(TAG, "Streaming session begun")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to begin streaming session; unwinding", e)
                unwind(keepAliveAcquired, foregroundStarted)
                synchronized(foregroundModeLock) { active.set(false) }
                throw e
            }
        }
    }

    /**
     * The resume seam: while a session is live, re-assert its streaming
     * foreground promotion and re-arm the watchdog. A start that happened
     * while the app was not visible (tile, boot resume, automation on a
     * locked mount) could not take the CAMERA/MICROPHONE typed promotion —
     * the while-in-use camera policy denies it — and the stall watch may
     * have exhausted its retries into FAILED while the camera stayed denied.
     * The moment the app is visible again both heal: the typed promotion
     * lands, and a fresh watchdog pass rebinds the camera the policy just
     * allowed back.
     */
    fun reassertStreamingForegroundIfActive() {
        // Read-then-send under the same lock the end path flips the bit
        // under: a re-assert racing a session end must never promote a
        // streaming notification over a torn-down session.
        val sent = synchronized(foregroundModeLock) {
            if (active.get()) {
                sendForegroundIntent(StreamingService.ACTION_START)
                true
            } else {
                false
            }
        }
        if (!sent) return
        Log.d(TAG, "Streaming session foreground re-asserted on resume")
        runCatching { streamWatchdog.startMonitoring() }
        scope.launch {
            lifecycleMutex.withLock {
                if (active.get()) healLostKeepAlive()
            }
        }
    }

    /**
     * Re-takes the camera keep-alive a live session lost out from under it
     * (issue #30): a recording start that failed partway used to give back a
     * ref it never took, dropping the count to zero while the session stayed
     * active — so the app going visible again restored the foreground
     * promotion over a camera that was already closed.
     *
     * Only when nothing at all holds a ref. With any ref outstanding the
     * session cannot tell its own from another holder's, and re-acquiring on
     * a guess would strand a ref the camera never gives back — worse than
     * the state it is healing. Call under [lifecycleMutex].
     */
    private suspend fun healLostKeepAlive() {
        if (cameraService.keepAliveRefCount > 0) return
        if (acquireKeepAliveAndRebind()) {
            Log.w(TAG, "Streaming session re-took a lost camera keep-alive")
        }
    }

    /**
     * Arm detection's camera hold: one keep-alive ref of the detector's own,
     * plus the camera-typed foreground promotion that keeps that camera
     * lawful once the app is no longer visible. Idempotent — a second arm is a
     * no-op, never a second ref.
     *
     * The promotion is best-effort: while the app is not visible the
     * while-in-use policy denies a camera-typed start, and the hold still
     * stands — the ref keeps the camera bound the moment anything makes the
     * app eligible again, and [reassertDetectionForegroundIfHeld] takes the
     * promotion on the next visible resume.
     */
    suspend fun holdCameraForDetection() {
        lifecycleMutex.withLock {
            if (detectionHold.get()) return
            if (!acquireDetectionKeepAliveAndRebind()) {
                Log.w(TAG, "Detection camera hold attach did not land; detection stays unarmed")
                return
            }
            synchronized(foregroundModeLock) {
                detectionHold.set(true)
                // A live session already owns the stronger streaming
                // promotion; re-typing it here would sever its own camera.
                if (!active.get()) sendIdleForegroundIntentBestEffort()
            }
            Log.d(TAG, "Detection camera hold armed")
        }
    }

    /**
     * Give detection's camera hold back and hand the foreground slot to
     * whatever still needs it: a live stream keeps its own promotion, a
     * running server falls back to server-only, and nothing left standing
     * stops the service. Idempotent.
     */
    suspend fun releaseDetectionHold() {
        lifecycleMutex.withLock {
            if (!detectionHold.get()) return
            // The blocked-by-lock verdict belongs to a live session; a
            // detection-only release must not clear a stream's truth.
            if (!releaseKeepAliveAndRebind(clearBlockedVerdict = false)) {
                // The ref is still held, so the hold is still real — recording
                // a release that did not land would strand the camera.
                Log.w(TAG, "Detection camera hold release did not land; the hold stands")
                return
            }
            synchronized(foregroundModeLock) {
                detectionHold.set(false)
                if (active.get()) return@synchronized
                if (needsIdleCamera() || streamingManager.isServerRunning.value) {
                    sendIdleForegroundIntentBestEffort()
                } else {
                    stopForegroundServiceLocked()
                }
            }
            Log.d(TAG, "Detection camera hold released")
        }
    }

    /**
     * The resume seam for the detection hold: a surveillance promotion denied
     * while the app was in the background is retried the moment the app is
     * visible again. No-op without a hold, and under a live session — which
     * already owns the stronger streaming promotion.
     */
    fun reassertDetectionForegroundIfHeld() {
        val sent = synchronized(foregroundModeLock) {
            if (!needsIdleCamera() || active.get()) {
                false
            } else {
                sendIdleForegroundIntentBestEffort()
                true
            }
        }
        if (sent) Log.d(TAG, "Detection hold foreground re-asserted on resume")
    }

    /**
     * Re-asserts the foreground service's type after a mic-capture verdict
     * flip the stream lifecycle did not cause - arming sound detection starts
     * a headless capture, disarming stops it, and the service must carry (or
     * drop) the MICROPHONE type accordingly. With no live session, re-asserts
     * the idle mode when the server is up — or when detection holds the
     * camera, which needs the same re-typed promotion.
     */
    suspend fun refreshForegroundMicVerdict() {
        lifecycleMutex.withLock {
            if (active.get()) {
                sendForegroundIntent(StreamingService.ACTION_START)
                Log.d(TAG, "Foreground mic verdict re-asserted")
            } else if (needsIdleCamera() || streamingManager.isServerRunning.value) {
                // Sound detection can hold the mic with no stream session;
                // the idle mode must gain/lose the MICROPHONE type just like a
                // live stream does.
                ensureServerForeground()
                Log.d(TAG, "Idle foreground mic verdict re-asserted")
            }
        }
    }

    /**
     * Promote the runtime foreground service in its idle mode. No-op while
     * a stream session is active: that mode already owns the one notification
     * slot and carries the stronger camera/microphone types.
     *
     * Best-effort by design. Android can deny a foreground-service start from
     * the background (or from a background app-start); the server keeps
     * running and the next visible resume retries through
     * [ServerForegroundController.sync]. The caller is never crashed by a
     * policy denial here.
     */
    fun ensureServerForeground() {
        synchronized(foregroundModeLock) {
            if (active.get()) return
            sendIdleForegroundIntentBestEffort()
        }
    }

    /**
     * The foreground action the idle runtime service should carry right now:
     * the camera-typed surveillance promotion while detection holds the
     * camera, the camera-free server-only one otherwise. A detection hold must
     * never be downgraded to CONNECTED_DEVICE — that re-typing is what severs
     * while-in-use camera access on Android 14+.
     */
    private fun idleForegroundAction(): String =
        if (needsIdleCamera()) StreamingService.ACTION_SURVEILLANCE else StreamingService.ACTION_SERVER

    private fun sendIdleForegroundIntentBestEffort() {
        runCatching { sendForegroundIntent(idleForegroundAction()) }
            .onFailure {
                Log.w(TAG, "Idle foreground start deferred: ${it.javaClass.simpleName}")
            }
    }

    /**
     * Remove the server-only notification when the server is gone. No-op while
     * a stream session is active, and while detection holds the camera — the
     * service going away would take the detector's while-in-use camera access
     * with it. [end] and [releaseDetectionHold] own those handoffs.
     */
    fun stopServerForegroundIfIdle() {
        synchronized(foregroundModeLock) {
            if (active.get() || softRestartInProgress || needsIdleCamera()) return
            stopForegroundServiceLocked()
        }
    }

    private fun stopForegroundServiceLocked() {
        // The start side already tolerates a denied/odd harness; the stop is
        // just as non-fatal (the service simply stays until the next sync).
        runCatching { context.stopService(Intent(context, StreamingService::class.java)) }
            .onFailure {
                Log.w(TAG, "Server foreground stop failed: ${it.javaClass.simpleName}")
            }
    }

    /**
     * Tear the session down. No-op while another output is still live. When no
     * session is active, a stopped server still drops the server-only
     * foreground service.
     */
    suspend fun end() {
        lifecycleMutex.withLock {
            if (!active.get()) {
                if (!streamingManager.isServerRunning.value) stopServerForegroundIfIdle()
                return
            }
            if (streamingManager.isLiveStreaming()) return
            // Keep the session active through teardown so a concurrent server
            // sync cannot promote server mode over a still-live stream.
            stopOptimizationPolling()
            stopCameraStateWatch()
            streamWatchdog.stopMonitoring()
            powerManager.releaseWakeLock()
            thermalMonitor.stopMonitoring()
            releaseKeepAliveAndRebind()
            // Publish the session end and the new foreground mode atomically.
            synchronized(foregroundModeLock) {
                active.set(false)
                if (needsIdleCamera() || streamingManager.isServerRunning.value) {
                    sendIdleForegroundIntentBestEffort()
                } else {
                    stopForegroundServiceLocked()
                }
            }
            Log.d(TAG, "Streaming session ended")
        }
    }

    /**
     * The single owner of every recovery tier's mechanics. The watchdog
     * decides *when* (WatchdogPolicy's tier ladder), applies backoff, and
     * verifies afterwards; this owns *what happens*: the stream-activity
     * snapshot, the camera rebind (through the bounded Main seam), and the
     * manager-owned restore of whatever went dark.
     *
     * Tiers, per the watchdog's historical semantics:
     *  - SOFT — rebind the camera use cases only.
     *  - MEDIUM — snapshot the live outputs, pause them, restart the server,
     *    rebind, and restart what was live.
     *  - HARD — snapshot, stop streaming entirely, re-initialize the camera,
     *    refresh the disturbed session state, restart streaming and the
     *    outputs that did not come back.
     *
     * False means the tier's hard step failed (server or camera could not
     * restart); the caller verifies stream health either way.
     */
    suspend fun recover(tier: WatchdogPolicy.RecoveryTier): Boolean {
        // Every tier runs under the choreography lock: the watchdog, the
        // heartbeat, and a soft-restart ladder can never interleave their
        // stop/start legs mid-choreography (see [choreographyMutex]).
        return choreographyMutex.withLock { recoverLocked(tier) }
    }

    /**
     * The choreography lock's non-locking half, for a caller that ALREADY
     * holds it — [recover] itself, and [softRestart]'s SOFT rebind step,
     * whose whole run holds the lock. Mutexes are not reentrant: calling
     * the locking [recover] from inside a ladder run would deadlock on the
     * ladder's own lock. Private: the protocol is assembled only inside
     * this session, never by a caller.
     */
    private suspend fun recoverLocked(tier: WatchdogPolicy.RecoveryTier): Boolean {
        return when (tier) {
            WatchdogPolicy.RecoveryTier.SOFT -> {
                Log.d(TAG, "Soft recovery: rebinding CameraX use cases")
                var bound = rebindCamera()
                if (!bound && cameraService.hasMissingSelectedLens()) {
                    Log.w(TAG, "Soft recovery: selected lens missing; recovering provider and retrying bind")
                    if (cameraService.recoverProviderAndReenumerate()) {
                        bound = rebindCamera()
                    }
                }
                bound.also {
                    if (!it) Log.w(TAG, "Soft recovery: camera rebind failed (timed out or denied)")
                }
            }

            WatchdogPolicy.RecoveryTier.MEDIUM -> {
                Log.d(TAG, "Medium recovery: restarting streaming server + rebinding camera")
                val live = streamingManager.snapshotLiveOutputs()
                streamingManager.pauseStreaming()
                if (!streamingManager.ensureServerRunning()) {
                    Log.e(TAG, "Medium recovery: failed to restart server")
                    return false
                }
                rebindCamera()
                streamingManager.restoreLiveOutputs(live)
                true
            }

            WatchdogPolicy.RecoveryTier.HARD -> {
                Log.d(TAG, "Hard recovery: full re-initialization")
                val live = streamingManager.snapshotLiveOutputs()
                streamingManager.stopStreaming()
                val cameraResult = withContext(Dispatchers.Main) {
                    cameraService.initialize()
                }
                if (cameraResult.isFailure) {
                    Log.e(TAG, "Hard recovery: camera re-initialization failed", cameraResult.exceptionOrNull())
                    return false
                }
                // The session stayed active through recovery, so keep-alive and
                // the foreground service are still held; only refresh what the
                // recovery disturbed.
                lifecycleMutex.withLock {
                    if (active.get()) refreshDisturbedState()
                }
                if (!streamingManager.startStreaming()) {
                    Log.e(TAG, "Hard recovery: failed to restart streaming")
                    return false
                }
                streamingManager.restoreLiveOutputs(live)
                true
            }
        }
    }

    /**
     * The steps only the composition root supplies to [softRestart]: the
     * recording stop, the server stop, and the whole-server re-arm. The
     * ladder's camera-rebind step is deliberately NOT among them — it is
     * this session's own SOFT recovery mechanics ([recoverLocked]), which
     * must run as the choreography lock's non-locking half from inside the
     * ladder's lock hold; the locking [recover] would deadlock on it.
     */
    data class SoftRestartSteps(
        /** Stop a live recording; best-effort (the quit ladder's shape). */
        val stopRecording: suspend () -> Unit,
        /** Stop the whole server without ending this session mid-ladder. */
        val stopServer: suspend () -> Unit,
        /** The whole-server start ladder; any start failure is decisive. */
        val startServer: suspend () -> StreamStartOutcome,
    )

    /**
     * Runs the soft-restart ladder — stop recording → stop server → camera
     * rebind (this session's SOFT mechanics) → re-arm — under the
     * choreography lock, so no recovery tier can interleave its legs with
     * the ladder's (the race that left the server dead on every port,
     * issue-class of the 0.2.3-beta.1 on-device repro; see
     * [choreographyMutex]). The in-flight recovery a restart meets either
     * finished before the ladder's first step or runs after the ladder
     * released the lock — never beside it. [softRestartInProgress] stands
     * for the whole run, so an idle server transition cannot drop the
     * foreground service out from under the ladder. The steps must not
     * take the choreography lock themselves (a step calling [recover]
     * would deadlock on the ladder's own hold) and must not suspend
     * indefinitely — the watchdog's recovery waits on this lock with its
     * backoff.
     */
    suspend fun softRestart(steps: SoftRestartSteps): SoftRestartLadder.Result =
        choreographyMutex.withLock {
            softRestartInProgress = true
            try {
                SoftRestartLadder(
                    stopRecording = steps.stopRecording,
                    stopServer = steps.stopServer,
                    rebindCamera = { recoverLocked(WatchdogPolicy.RecoveryTier.SOFT) },
                    startServer = steps.startServer,
                ).run()
            } finally {
                softRestartInProgress = false
            }
        }

    private fun isBackgroundStartRestriction(error: Exception): Boolean {
        if (error is SecurityException) return true
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            error is android.app.ForegroundServiceStartNotAllowedException
    }

    /**
     * The session-attached state a recovery disturbed: battery state, thermal
     * monitoring, and the battery-optimization application, then the camera
     * rebind. Runs under [lifecycleMutex].
     */
    private suspend fun refreshDisturbedState() {
        powerManager.refreshBatteryState()
        thermalMonitor.startMonitoring()
        streamingManager.applyBatteryOptimization(powerManager.optimizationResult.value)
        if (!rebindCamera()) {
            Log.w(TAG, "Post-recovery camera rebind failed (timed out or denied)")
        }
    }

    // Best-effort reverse of begin(). Runs when the attach failed midway; the
    // foreground handoff is attempted only if the START may have gone through.
    // If the server is still up, fall back to server mode instead of dropping
    // the process back to the background-network firewall.
    private suspend fun unwind(keepAliveAcquired: Boolean, foregroundStarted: Boolean) {
        stopOptimizationPolling()
        runCatching { streamWatchdog.stopMonitoring() }
        // The watch must be down before the rollback clears the flag: an
        // in-flight verdict could otherwise re-flag (or re-request a wake)
        // after startup already failed, resurrecting state the rollback
        // just buried.
        stopCameraStateWatch()
        // The begin failed — nothing stayed live, so a blocked-by-lock flag
        // recorded mid-attach is stale the moment the rollback lands.
        streamingManager.setCameraBlockedByLock(false)
        runCatching { powerManager.releaseWakeLock() }
        runCatching { thermalMonitor.stopMonitoring() }
        if (keepAliveAcquired) {
            runCatching {
                withTimeoutOrNull(MAIN_DISPATCH_TIMEOUT_MS) {
                    withContext(Dispatchers.Main) {
                        cameraService.releaseKeepAlive()
                    }
                }
            }
        }
        if (foregroundStarted) {
            runCatching {
                if (needsIdleCamera() || streamingManager.isServerRunning.value) {
                    sendForegroundIntent(idleForegroundAction())
                } else {
                    context.stopService(Intent(context, StreamingService::class.java))
                }
            }
        }
    }

    private fun startOptimizationPolling() {
        optimizationJob?.cancel()
        optimizationJob = scope.launch {
            while (true) {
                powerManager.refreshBatteryState()
                // A live session must never outlive its wake lock: the renew
                // call no-ops until the lock is halfway to its timeout, and
                // re-acquires if it was lost — a suspended CPU stalls the
                // frame pump and every detection path with it.
                powerManager.renewWakeLock()
                streamingManager.applyBatteryOptimization(powerManager.optimizationResult.value)
                // A live session never gives up on its camera. A watchdog
                // that exhausted its retries sits in FAILED with a dead
                // loop; on ROMs whose while-in-use camera policy denies
                // recovery while the app is backgrounded, every pass fails
                // until the policy relents (screen unlocked, app visible).
                // Re-arm on each poll so the ladder keeps running at this
                // cadence for as long as the session lives — the unattended
                // mount has no one to restart the stream by hand.
                if (!streamWatchdog.isMonitoring) streamWatchdog.startMonitoring()
                delay(OPTIMIZATION_POLL_MS)
            }
        }
    }

    private fun stopOptimizationPolling() {
        optimizationJob?.cancel()
        optimizationJob = null
    }

    /**
     * The blocked verdict rides the camera's observed state, not the bind
     * result: a bind can return true while the open is still denied (CameraX
     * reports the while-in-use refusal asynchronously). Watch the camera
     * state for the session's lifetime — a Ready paired with an observed
     * OPEN clears the blocked-by-lock flag no matter which path landed the
     * open (the shim, the unlock heal, the resume seam, a recovery pass),
     * and an observed policy denial under lock re-flags it. The keyguard
     * truth is re-read at the denial so a broadcast the monitor missed
     * cannot flip the verdict.
     */
    private fun startCameraStateWatch() {
        cameraStateJob?.cancel()
        cameraStateJob = scope.launch {
            // The pair, not the state alone: a bind's claimed Ready arrives
            // before the open, and the verdict completes when the open lands
            // — the collect must wake on that flip even though the state
            // value itself never changed.
            combine(cameraService.cameraState, cameraService.cameraOpenObserved) { state, openObserved ->
                state to openObserved
            }.collect { (state, openObserved) ->
                when {
                    state is CameraState.Ready && openObserved ->
                        streamingManager.setCameraBlockedByLock(false)
                    // The typed verdict, not the message: CameraService's
                    // error observer carries CameraErrorPolicy.POLICY_DENIED
                    // for the device-policy denial (ERROR_CAMERA_DISABLED,
                    // the locked-mount while-in-use case) — the recovery
                    // channel is the signal, the message stays display text.
                    state is CameraState.Error &&
                        state.recovery == CameraErrorPolicy.Verdict.POLICY_DENIED -> {
                        keyguardMonitor.refresh()
                        if (keyguardMonitor.isKeyguardLocked.value) {
                            streamingManager.setCameraBlockedByLock(true)
                            // The bind accepted and the open was denied later —
                            // the same locked-mount hole the denied-promotion
                            // path covers; the policy ladder and throttle make
                            // the re-request safe.
                            lockBypassController.requestWake()
                        }
                    }
                }
            }
        }
    }

    private suspend fun stopCameraStateWatch() {
        // Cancel AND join: an in-flight verdict (a flag write, a wake
        // request) must finish before the caller touches the blocked truth,
        // so the watch can neither re-flag nor re-wake after teardown.
        cameraStateJob?.cancel()
        cameraStateJob?.join()
        cameraStateJob = null
    }

    private suspend fun onMain(timeoutMs: Long, block: () -> Unit): Boolean {
        return withTimeoutOrNull(timeoutMs) {
            withContext(Dispatchers.Main) { block() }
        } != null
    }

    /**
     * @return false only when the Main thread didn't service the attach in
     * time. A *denied bind* (the locked device's while-in-use policy — the
     * attach hop completes but the camera never opens) no longer passes
     * silently: the blocked-by-lock truth is recorded for the status wire.
     * The session still begins — the locked-mount start's contract is
     * "streaming on, server-only foreground, heal on visibility", and every
     * headless start path (tile, boot resume, automation, the dashboard)
     * depends on it.
     */
    private suspend fun acquireKeepAliveAndRebind(allowPreviewReuse: Boolean = false): Boolean {
        var bound = false
        val dispatched = onMain(MAIN_DISPATCH_TIMEOUT_MS) {
            cameraService.acquireKeepAlive()
            bound = (allowPreviewReuse && cameraService.retainPreviewForStream()) || cameraService.rebindUseCases()
        }
        if (!dispatched) return false
        if (bound) {
            // A returned-true bind is bind-accepted, not open-verified: under
            // lock the blocked verdict waits for the camera-state watch (OPEN
            // clears it, an observed ERROR_CAMERA_DISABLED sets it). Unlocked,
            // the app is visible enough that a landed bind is the readiness
            // contract — clear any stale flag.
            if (!keyguardMonitor.isKeyguardLocked.value) {
                streamingManager.setCameraBlockedByLock(false)
            }
        } else {
            // The flag can have flipped since the monitor registered — a
            // process alive since before the screen went off re-reads here
            // rather than trusting a broadcast it may never have seen.
            keyguardMonitor.refresh()
            val locked = keyguardMonitor.isKeyguardLocked.value
            Log.w(TAG, "Keep-alive attach rebind failed (keyguardLocked=$locked)")
            if (locked) {
                streamingManager.setCameraBlockedByLock(true)
                // The promotion can have landed while the open still got
                // denied — some OEM while-in-use policies split the two. The
                // wake is what makes the bind legitimate, so a denied bind
                // under lock asks for it exactly like a denied promotion;
                // its policy ladder decides whether a post is warranted.
                lockBypassController.requestWake()
            }
        }
        return true
    }

    /**
     * Detection's attach seam: the keep-alive ref plus the rebind that turns
     * it into a bound camera. Deliberately quieter than the session's own
     * attach — a denied bind under lock belongs to the streaming session's
     * lock-bypass story, not to an armed detector, so it is only logged.
     *
     * @return whether the ref was actually taken. A Main thread that never
     * serviced the hop leaves nothing acquired, so the caller must not record
     * a hold it does not hold.
     */
    private suspend fun acquireDetectionKeepAliveAndRebind(): Boolean {
        var acquired = false
        var bound = false
        onMain(MAIN_DISPATCH_TIMEOUT_MS) {
            cameraService.acquireKeepAlive()
            acquired = true
            bound = cameraService.rebindUseCases()
        }
        if (acquired && !bound) {
            Log.w(TAG, "Detection hold rebind was refused")
        }
        return acquired
    }

    /**
     * @return whether the release actually ran — a Main thread that never
     * serviced the hop leaves the ref held, so a caller that owns the hold
     * must keep standing until a release lands.
     */
    private suspend fun releaseKeepAliveAndRebind(clearBlockedVerdict: Boolean = true): Boolean {
        var released = false
        val completed = onMain(MAIN_DISPATCH_TIMEOUT_MS) {
            cameraService.releaseKeepAlive()
            released = true
            cameraService.rebindUseCases()
        }
        if (!completed) {
            Log.w(TAG, "Keep-alive release did not complete within ${MAIN_DISPATCH_TIMEOUT_MS}ms")
        }
        if (clearBlockedVerdict) {
            // A torn-down session can never be blocked — stale truth off the wire
            // even when the unbind verdict skips an actual bind.
            streamingManager.setCameraBlockedByLock(false)
        }
        return released
    }

    private suspend fun rebindCamera(): Boolean {
        var bound = false
        val dispatched = onMain(MAIN_DISPATCH_TIMEOUT_MS) {
            bound = cameraService.rebindUseCases()
        }
        // Bind acceptance is bookkeeping, not an open: a landed bind
        // publishes a claimed Ready, and clearing the blocked verdict here
        // would overwrite a denial the camera-state watch observed (or one
        // still pending). The watch owns the flag for a live session — its
        // observed OPEN clears it, its denial branch re-flags under lock —
        // so only a denied dispatch touches the flag here.
        if (dispatched && !bound) {
            // A recovery bind that came back denied under lock re-flags the
            // blocked truth, matching the startup attach's handling: the
            // wire must say LOCKED while the camera stays denied, not flip
            // clear between recovery attempts. The unlock cue re-reads the
            // keyguard first for the same reason the attach path does.
            keyguardMonitor.refresh()
            if (keyguardMonitor.isKeyguardLocked.value) {
                streamingManager.setCameraBlockedByLock(true)
            }
        }
        return dispatched && bound
    }

    /**
     * The unlock heal: the earliest a blocked bind can be retried. Called
     * from the app runtime on the keyguard's user-present cue — before the
     * app-visible resume seam — so a stream that started blocked comes back
     * at the moment the user unlocks, not on the next watchdog cadence. A
     * no-op without a live session; a still-denied bind (the unlocked
     * device's policy can keep refusing when no activity is visible) just
     * leaves the flag standing for the resume seam or the shim to clear.
     */
    suspend fun rebindOnUnlock() {
        if (!active.get()) return
        if (!rebindCamera()) {
            Log.d(TAG, "Unlock rebind did not land; leaving the heal to the resume seam")
        }
    }

    private fun sendForegroundIntent(action: String) {
        val intent = Intent(context, StreamingService::class.java).apply {
            this.action = action
            putExtra(StreamingService.EXTRA_URL, streamingManager.streamUrl.value)
            when (action) {
                StreamingService.ACTION_START, StreamingService.ACTION_SURVEILLANCE -> {
                    putExtra(
                        StreamingService.EXTRA_AUDIO_ACTIVE,
                        streamingManager.microphoneTypeNeeded(),
                    )
                }
                StreamingService.ACTION_SERVER -> {
                    // Server mode is camera-free; only a headless sound-detection
                    // hold can legitimately need the MICROPHONE type here.
                    if (streamingManager.isSharedMicCapturing()) {
                        putExtra(StreamingService.EXTRA_AUDIO_ACTIVE, true)
                    }
                }
            }
        }
        val promote = action == StreamingService.ACTION_START ||
            action == StreamingService.ACTION_SERVER ||
            action == StreamingService.ACTION_SURVEILLANCE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && promote) {
            context.startForegroundService(intent)
        } else {
            context.startService(intent)
        }
    }

    companion object {
        private const val TAG = "StreamingSession"
        private const val OPTIMIZATION_POLL_MS = 30_000L
        private const val MAIN_DISPATCH_TIMEOUT_MS = 2_000L
    }
}
