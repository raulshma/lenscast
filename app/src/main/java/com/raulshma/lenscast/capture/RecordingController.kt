package com.raulshma.lenscast.capture

import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.raulshma.lenscast.capture.model.RecordingConfig
import com.raulshma.lenscast.capture.model.RecordingDurationPolicy
import com.raulshma.lenscast.capture.model.RecordingFailure
import com.raulshma.lenscast.capture.model.RecordingFailurePolicy
import com.raulshma.lenscast.capture.model.RecordingFailureReason
import com.raulshma.lenscast.capture.model.RecordingTriggerPolicy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * What the recording pipeline is doing. Published by [RecordingController];
 * [RecordingService] is the truth source, so every consumer — camera screen,
 * capture screen, Web API — sees the same state and optimistic copies become
 * impossible.
 */
sealed interface RecordingState {
    /** No recording live and none scheduled. */
    data object Idle : RecordingState

    /** A start is waiting for [startAtMs]; the service is not yet running. */
    data class Scheduled(val startAtMs: Long, val config: RecordingConfig) : RecordingState

    /** The service is holding a recording (or draining its last bytes). */
    data class Recording(
        val startedAtMs: Long,
        val config: RecordingConfig?,
        val finalizing: Boolean = false,
    ) : RecordingState
}

/**
 * What a start became. Everything but [Accepted] is a refusal: no intent
 * left, and nothing about the live recording was touched. The service drops
 * a START that reaches it while a recording is live or draining (it guards
 * on its own phase), so a start issued then used to be reported as taken
 * and produce no file (issue #31).
 */
sealed interface RecordingStart {
    /** The start is on its way to the service, or armed for its scheduled time. */
    data object Accepted : RecordingStart

    /** A recording is live — or another start, or a fired schedule, is already on its way. */
    data object AlreadyActive : RecordingStart

    /** The previous recording is on its way out: its stop was requested, or its drain is reported. */
    data object StillFinalizing : RecordingStart

    /** The system refused to launch the service; nothing is on its way. */
    data object StartDenied : RecordingStart
}

/**
 * Backend transport for [RecordingController]: either [RecordingService]
 * (CameraX VideoCapture) or an in-process muxer ([PreRollMuxerRecorder]).
 * Both report transitions back through [Callbacks] — [RecordingController]
 * itself implements it, its overrides delegating to its `onService*` bodies.
 */
interface RecordingBackend {
    interface Callbacks {
        /**
         * A take came live. [config] is nullable for the one transport that
         * can carry no decodable config — [RecordingService] started from a
         * malformed intent reports null, exactly as it always has; the
         * in-process backends (pre-roll, hosted) always pass their config.
         */
        fun onStarted(startedAtMs: Long, config: RecordingConfig?)
        fun onFinalizing()
        fun onFailed(reason: RecordingFailureReason, detail: String? = null)
        fun onStopped()
    }

    fun start(config: RecordingConfig): Boolean
    fun stop()
}

/**
 * Single owner of recording choreography: intent construction for
 * [RecordingService] (or an injected pre-roll [RecordingBackend]), delay-until
 * scheduling, and the observable [RecordingState]. The backend reports what
 * actually happened through [RecordingBackend.Callbacks] — implemented by
 * this controller itself, its overrides delegating to the `onService*`
 * bodies — so the controller never guesses live state; callers only ever
 * start/stop and observe.
 *
 * All mutators are serialized on [lock]: they are called from Main (service,
 * ViewModels) and from the scheduler scope concurrently.
 */
class RecordingController(
    private val context: Context,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    preRollBackendFactory: ((RecordingBackend.Callbacks) -> RecordingBackend)? = null,
    hostedBackendFactory: ((RecordingBackend.Callbacks) -> RecordingBackend)? = null,
    /**
     * Retain the runtime host's existing while-in-use CAMERA foreground
     * standing. True is the only condition under which a recording may run
     * inside the host's promotion instead of promoting a service of its own:
     * a newly started service cannot take a while-in-use `startForeground`
     * from the background, so with no host standing [RecordingService]'s
     * promotion is refused outright and the clip is lost.
     */
    private val tryHoldRecordingForeground: () -> Boolean = { false },
    private val releaseRecordingForeground: () -> Unit = {},
) : ClipRecorder, RecordingBackend.Callbacks {

    private val lock = Any()

    private val _state = MutableStateFlow<RecordingState>(RecordingState.Idle)
    override val state: StateFlow<RecordingState> = _state.asStateFlow()

    override val isRecording: StateFlow<Boolean> = state
        .map { it is RecordingState.Recording }
        .stateIn(scope, SharingStarted.Eagerly, false)

    private val _lastFailure = MutableStateFlow<RecordingFailure?>(null)
    val lastFailure: StateFlow<RecordingFailure?> = _lastFailure.asStateFlow()

    private var scheduledJob: Job? = null
    private var durationJob: Job? = null
    private var repeatJob: Job? = null

    // Set from the moment a START intent leaves until the service confirms
    // or stops it: inside that window [extendTo] has no armed job to re-aim,
    // so its deadline waits in [pendingStopAtMs] and the confirmation arms to
    // it instead of to the config's own duration. Every START launch clears the
    // pending deadline, so one never lands on a recording it was not aimed at.
    // It is also [start]'s second busy verdict — a start on its way is taken
    // like a live one — so it must never outlive what it marks: the service's
    // Stopped report retires it (a failed start never reports Started, and
    // [stop] keeps it marked beside [stopRequested] until Stopped lands), and
    // so does a launch the system refuses.
    private var startInFlight = false
    private var pendingStopAtMs: Long? = null

    // Set by [stop] over a live recording or an unconfirmed start on its way,
    // until the service reports it stopped. The state stays Recording (or Idle
    // while in flight) through that window (reports are the only state
    // writers), so this is what tells a start landing in it that the stop is
    // still draining rather than ready for a new take.
    private var stopRequested = false

    // Bumped on every user-initiated stop()/start(). The policy compares it
    // under [lock] before arming its repeat, closing the window where a stop
    // landing between the auto-stop and the repeat arming would otherwise be
    // overridden by the restart. Also true (in [policyStopPending]) while the
    // service drains a policy-initiated stop, so an ordinary stop report
    // doesn't cancel the armed repeat. The verdicts over these inputs live in
    // [RecordingDurationPolicy]; the epochs and the flag are the bookkeeping
    // that makes them sound.
    private var policyEpoch = 0
    private var policyStopPending = false

    private val serviceBackend = object : RecordingBackend {
        override fun start(config: RecordingConfig): Boolean =
            launchService(startIntent(config), foreground = true)

        override fun stop() {
            launchService(stopIntent(), foreground = false)
        }
    }

    // `this` escapes into the factories at construction, but both backends
    // only store it and call back from start() onward — never during their
    // own construction — so no report can land before init finishes.
    private val preRollBackend: RecordingBackend? = preRollBackendFactory?.invoke(this)

    private val hostedBackend: RecordingBackend? = hostedBackendFactory?.invoke(this)

    private var activeBackend: RecordingBackend? = null
    private var foregroundHeld = false

    private fun retireBackendLocked() {
        activeBackend = null
        if (foregroundHeld) {
            foregroundHeld = false
            releaseRecordingForeground()
        }
    }

    /**
     * Start recording with [config] and say what became of it
     * ([RecordingStart]). When [startAtMs] (or the config's own
     * `startTimeMs`) is in the future, the state becomes [RecordingState.Scheduled]
     * and the service is launched once that time arrives. A pending schedule
     * is always superseded.
     *
     * A start over a live or draining recording, or over one already on its
     * way, is refused — the service would drop the intent. Verdict,
     * bookkeeping, and launch are one lock turn, so a refused start cancels
     * nothing: not the live recording's armed auto-stop or repeat.
     */
    override fun start(config: RecordingConfig, startAtMs: Long?): RecordingStart {
        val scheduledStartAtMs = (startAtMs ?: config.startTimeMs)
            ?.takeIf { it > System.currentTimeMillis() }
        return synchronized(lock) {
            (_state.value as? RecordingState.Recording)?.let { live ->
                val draining = live.finalizing || stopRequested
                return@synchronized refuse(
                    if (draining) RecordingStart.StillFinalizing else RecordingStart.AlreadyActive,
                )
            }
            if (stopRequested) return@synchronized refuse(RecordingStart.StillFinalizing)
            if (startInFlight) return@synchronized refuse(RecordingStart.AlreadyActive)
            policyEpoch++
            cancelScheduleLocked()
            // A brand-new start supersedes any pending auto-stop/repeat cycle.
            cancelDurationPolicyLocked()
            // ...and owns its own duration: no extension survives from before it.
            pendingStopAtMs = null
            if (scheduledStartAtMs != null) {
                startInFlight = false
                schedule(config, scheduledStartAtMs)
                RecordingStart.Accepted
            } else if (launchStartLocked(config)) {
                RecordingStart.Accepted
            } else {
                RecordingStart.StartDenied
            }
        }
    }

    /** Start now — the same start through the concrete class, where an override carries no default. */
    fun start(config: RecordingConfig) = start(config, null)

    /**
     * A refused [start]. Logged because the callers that ignore the verdict
     * — the camera screen's toggle, the capture control, an automation — go
     * visibly nowhere, and this is the only trace of why.
     */
    private fun refuse(verdict: RecordingStart): RecordingStart {
        Log.i(TAG, "Recording start refused: $verdict")
        return verdict
    }

    /**
     * Re-aims the end of a bounded recording to [stopAtMs] — a motion
     * session's clip runs on while motion recurs, so its end is a deadline
     * the session keeps moving rather than the duration the start carried.
     * True when the deadline was taken: a live recording's armed auto-stop is
     * replaced, and a start still on its way arms to it on confirmation.
     *
     * False when nothing can take it: no recording, an unbounded one, or one
     * whose stop is already on its way. A deadline already passed stops the
     * recording at once, through the same policy path as a natural end — so
     * it reads as an auto-stop everywhere, never as a user's stop.
     */
    override fun extendTo(stopAtMs: Long): Boolean = synchronized(lock) {
        val current = _state.value
        val job = durationJob
        val config = (current as? RecordingState.Recording)?.config
        if (job != null && config != null && RecordingDurationPolicy.shouldArm(config)) {
            job.cancel()
            armDurationPolicyLocked(config, stopAtMs, policyEpoch)
            return true
        }
        if (stopRequested || !startInFlight) return false
        pendingStopAtMs = stopAtMs
        true
    }

    /** Stop any live recording and cancel any pending scheduled start. */
    fun stop() {
        val targetBackend: RecordingBackend
        synchronized(lock) {
            policyEpoch++
            stopRequested = _state.value is RecordingState.Recording || startInFlight
            if (_state.value is RecordingState.Scheduled) {
                cancelScheduleLocked()
            }
            // A user stop also kills the auto-stop/repeat cycle — the one
            // cause ([RecordingDurationPolicy.StopCause.USER]) no armed step
            // survives, cancelled here rather than at the stop report.
            cancelDurationPolicyLocked()
            pendingStopAtMs = null
            targetBackend = activeBackend ?: serviceBackend
        }
        // Always dispatch stop even straight after a cancel: the scheduled job
        // may have already fired, and the backend serializes or ignores idle stops.
        targetBackend.stop()
    }

    /** Cancel a pending scheduled start without touching a live recording. */
    fun cancelSchedule() {
        synchronized(lock) { cancelScheduleLocked() }
    }

    // ── Service reports: the only writers of live state ──
    // ── RecordingBackend.Callbacks: the one name translation ──

    override fun onStarted(startedAtMs: Long, config: RecordingConfig?) =
        onServiceStarted(startedAtMs, config)

    override fun onFinalizing() = onServiceFinalizing()

    override fun onFailed(reason: RecordingFailureReason, detail: String?) =
        onServiceFailed(reason, detail)

    override fun onStopped() = onServiceStopped()

    fun onServiceStarted(startedAtMs: Long, config: RecordingConfig?) {
        synchronized(lock) {
            scheduledJob = null
            durationJob?.cancel()
            durationJob = null
            _state.value = RecordingState.Recording(startedAtMs, config)
            startInFlight = false
            val pendingStopAtMs = pendingStopAtMs
            this.pendingStopAtMs = null
            if (!stopRequested && RecordingDurationPolicy.shouldArm(config)) {
                armDurationPolicyLocked(
                    requireNotNull(config),
                    RecordingDurationPolicy.stopAtMs(config, startedAtMs, pendingStopAtMs),
                    policyEpoch,
                )
            }
        }
    }

    /**
     * Bounded-recording policy, armed on every service-confirmed start whose
     * config sets [RecordingConfig.durationSeconds] — and re-armed by
     * [extendTo] — to auto-stop at [stopAtMs], optionally re-start after
     * [RecordingConfig.repeatIntervalSeconds].
     * The policy lives here — not in any single caller — so every client
     * (camera screen, capture screen, Web API) gets the same behavior and its
     * lifetime is the controller's, not a screen's. [epoch] is the value of
     * [policyEpoch] at arm time; every step re-checks it under [lock] so a
     * user stop()/start() always wins. The decisions are pure verdicts in
     * [RecordingDurationPolicy]; this choreography (wait, lock, intents) is
     * all that remains here.
     */
    private fun armDurationPolicyLocked(config: RecordingConfig, stopAtMs: Long, epoch: Int) {
        durationJob = scope.launch {
            val self = kotlin.coroutines.coroutineContext[Job]
            val remainMs = RecordingDurationPolicy.autoStopDelayMs(stopAtMs, System.currentTimeMillis())
            if (remainMs > 0) delay(remainMs)
            val targetBackend: RecordingBackend
            synchronized(lock) {
                if (!RecordingDurationPolicy.shouldFireAutoStop(
                        autoStopJobIsCurrent = durationJob === self,
                        epochUnchanged = policyEpoch == epoch,
                    )
                ) return@launch
                durationJob = null
                policyStopPending = true
                targetBackend = activeBackend ?: serviceBackend
            }
            // Stop through the active backend — not [stop] — so this job's own
            // repeat follow-up survives.
            targetBackend.stop()

            synchronized(lock) {
                if (RecordingDurationPolicy.shouldArmRepeatAfterAutoStop(
                        config,
                        epochUnchanged = policyEpoch == epoch,
                    )
                ) {
                    repeatJob?.cancel()
                    repeatJob = scope.launch {
                        val repeatSelf = kotlin.coroutines.coroutineContext[Job]
                        delay(RecordingDurationPolicy.repeatDelayMs(config))
                        synchronized(lock) {
                            val fire = RecordingDurationPolicy.shouldFireRepeat(
                                repeatJobIsCurrent = repeatJob === repeatSelf,
                                epochUnchanged = policyEpoch == epoch,
                                stateIsIdle = _state.value is RecordingState.Idle,
                            )
                            if (fire) {
                                repeatJob = null
                                launchAsyncStartLocked(config)
                            }
                        }
                    }
                }
            }
        }
    }

    private fun cancelDurationPolicyLocked() {
        durationJob?.cancel()
        durationJob = null
        repeatJob?.cancel()
        repeatJob = null
    }

    fun onServiceFinalizing() {
        synchronized(lock) {
            val current = _state.value
            if (current is RecordingState.Recording) {
                _state.value = current.copy(finalizing = true)
            }
        }
    }

    fun onServiceFailed(reason: RecordingFailureReason, detail: String? = null) {
        synchronized(lock) {
            recordFailureLocked(reason, detail)
        }
    }

    private fun recordFailureLocked(reason: RecordingFailureReason, detail: String?) {
        val now = System.currentTimeMillis()
        val prev = _lastFailure.value?.atMs ?: 0L
        val atMs = if (now > prev) now else prev + 1
        _lastFailure.value = RecordingFailure(reason = reason, detail = detail, atMs = atMs)
    }

    fun onServiceStopped() {
        synchronized(lock) {
            scheduledJob?.cancel()
            scheduledJob = null
            durationJob?.cancel()
            durationJob = null
            // The service holds no start of ours any more. A failed start
            // reports Stopped without ever reporting Started (issue #30's
            // shape); nothing else would retire its in-flight mark.
            startInFlight = false
            stopRequested = false
            retireBackendLocked()
            // A policy-initiated stop marked itself in [policyStopPending]
            // before sending its intent; every other stop report — a user
            // stop already handled in [stop], an error, service death — is
            // service-reported.
            val cause = if (policyStopPending) {
                RecordingDurationPolicy.StopCause.AUTO
            } else {
                RecordingDurationPolicy.StopCause.SERVICE_REPORTED
            }
            if (RecordingDurationPolicy.doesRepeatSurviveStop(cause)) {
                policyStopPending = false
                // repeatJob survives: it is waiting out the repeat gap after
                // the policy's own auto-stop; it re-checks Idle and the epoch
                // before re-starting. A user stop() bumps the epoch and
                // cancels it there.
            } else {
                // The stop came from elsewhere (user, error, service death) —
                // an armed repeat must not fire behind it.
                repeatJob?.cancel()
                repeatJob = null
            }
            _state.value = RecordingState.Idle
        }
    }

    private fun cancelScheduleLocked() {
        scheduledJob?.cancel()
        scheduledJob = null
        if (_state.value is RecordingState.Scheduled) {
            _state.value = RecordingState.Idle
        }
    }

    private fun schedule(config: RecordingConfig, startAtMs: Long) {
        // Provenance fold at the scheduling boundary: a config that reaches
        // the scheduled-start path and was not already attributed (a motion
        // clip cannot be scheduled today, but the policy keeps that explicit)
        // carries SCHEDULED from here on — the Scheduled state and the fired
        // intent both hold the folded config, so the finalized capture's
        // history entry stamps it without the service guessing.
        val scheduled = config.copy(
            trigger = RecordingTriggerPolicy.forStart(config, scheduledStart = true),
        )
        synchronized(lock) {
            scheduledJob?.cancel()
            _state.value = RecordingState.Scheduled(startAtMs, scheduled)
            scheduledJob = scope.launch {
                val self = kotlin.coroutines.coroutineContext[Job]
                val delayMs = startAtMs - System.currentTimeMillis()
                if (delayMs > 0) delay(delayMs)
                // Fire-or-cancel is ONE lock turn: the still-current check and
                // the START launch share [lock] with cancelScheduleLocked/stop,
                // so a cancel either lands entirely before the fire (the check
                // fails, no intent) or entirely after it (a live recording the
                // cancel must not touch) — a cancel between verdict and launch
                // could otherwise slip a START past its own cancellation (the
                // same fire-time re-check discipline as the #14 grace window).
                synchronized(lock) {
                    if (scheduledJob === self) {
                        if (!launchAsyncStartLocked(scheduled)) {
                            // The time came and nothing could be launched, so
                            // no report will ever arrive for this schedule.
                            // Back to Idle: a Scheduled state with no job
                            // behind it would sit there until cancelled, and
                            // the continuous loop reads it as "leave alone".
                            _state.value = RecordingState.Idle
                        }
                    }
                }
            }
        }
    }

    private fun launchStartLocked(config: RecordingConfig): Boolean {
        pendingStopAtMs = null
        startInFlight = true
        val muxer = preRollBackend?.takeIf { config.usePreRollMuxer }
        foregroundHeld = (muxer != null || hostedBackend != null) && tryHoldRecordingForeground()
        val backend = when {
            // The pre-roll muxer is its own in-process path and never promotes;
            // it wins over the hosted backend because only it can prepend the
            // buffered seconds.
            muxer != null -> muxer
            // Inside the host's promotion — the only way a recording can start
            // while the app is in the background, since a newly started service
            // is refused a while-in-use promotion there.
            hostedBackend != null && foregroundHeld -> hostedBackend
            else -> serviceBackend
        }
        activeBackend = backend
        val launched = backend.start(config)
        if (!launched) {
            // Nothing is on its way, so no report will ever retire the mark —
            // left standing it would refuse every later start as busy.
            startInFlight = false
            retireBackendLocked()
        }
        return launched
    }

    private fun launchAsyncStartLocked(config: RecordingConfig): Boolean {
        if (launchStartLocked(config)) return true
        recordFailureLocked(
            RecordingFailureReason.START_FAILED,
            RecordingFailurePolicy.DETAIL_LAUNCH_REFUSED,
        )
        return false
    }

    private fun startIntent(config: RecordingConfig): Intent =
        Intent(context, RecordingService::class.java).apply {
            action = RecordingService.ACTION_START
            putExtra(RecordingService.EXTRA_CONFIG, RecordingConfigJson.encode(config))
        }

    private fun stopIntent(): Intent =
        Intent(context, RecordingService::class.java).apply {
            action = RecordingService.ACTION_STOP
        }

    /** False when the system threw on the launch (logged) — nothing is on its way then. */
    private fun launchService(intent: Intent, foreground: Boolean): Boolean = runCatching {
            if (foreground && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }.onFailure { Log.e(TAG, "Failed to launch RecordingService", it) }.isSuccess

    companion object {
        private const val TAG = "RecordingController"
    }
}

/** Moshi helper shared by everyone that puts a [RecordingConfig] on an intent. */
object RecordingConfigJson {
    private val adapter by lazy { com.raulshma.lenscast.core.AppJson.moshi.adapter(RecordingConfig::class.java) }

    fun encode(config: RecordingConfig): String = adapter.toJson(config)
    fun decode(json: String): RecordingConfig? = adapter.fromJson(json)
}
