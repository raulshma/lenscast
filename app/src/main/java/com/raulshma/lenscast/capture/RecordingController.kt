package com.raulshma.lenscast.capture

import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.raulshma.lenscast.capture.model.RecordingConfig
import com.raulshma.lenscast.capture.model.RecordingDurationPolicy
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
 * Single owner of recording choreography: intent construction for
 * [RecordingService], delay-until scheduling, and the observable
 * [RecordingState]. The service reports what actually happened through the
 * `onService*` callbacks — the controller never guesses live state; callers
 * only ever start/stop and observe.
 *
 * All mutators are serialized on [lock]: they are called from Main (service,
 * ViewModels) and from the scheduler scope concurrently.
 */
class RecordingController(
    private val context: Context,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) : ClipRecorder {

    private val lock = Any()

    private val _state = MutableStateFlow<RecordingState>(RecordingState.Idle)
    override val state: StateFlow<RecordingState> = _state.asStateFlow()

    override val isRecording: StateFlow<Boolean> = state
        .map { it is RecordingState.Recording }
        .stateIn(scope, SharingStarted.Eagerly, false)

    private var scheduledJob: Job? = null
    private var durationJob: Job? = null
    private var repeatJob: Job? = null

    // Set from the moment a START intent leaves until the service confirms
    // it: inside that window [extendTo] has no armed job to re-aim, so its
    // deadline waits in [pendingStopAtMs] and the confirmation arms to it
    // instead of to the config's own duration. Every START launch clears the
    // pending deadline, so one never lands on a recording it was not aimed at.
    private var startInFlight = false
    private var pendingStopAtMs: Long? = null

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

    /**
     * Start recording with [config]. When [startAtMs] (or the config's own
     * `startTimeMs`) is in the future, the state becomes [RecordingState.Scheduled]
     * and the service is launched once that time arrives. A pending schedule
     * is always superseded.
     */
    override fun start(config: RecordingConfig, startAtMs: Long?) {
        val scheduledStartAtMs = (startAtMs ?: config.startTimeMs)
            ?.takeIf { it > System.currentTimeMillis() }
        synchronized(lock) {
            policyEpoch++
            cancelScheduleLocked()
            // A brand-new start supersedes any pending auto-stop/repeat cycle.
            cancelDurationPolicyLocked()
            // ...and owns its own duration: no extension survives from before it.
            pendingStopAtMs = null
            startInFlight = scheduledStartAtMs == null
        }
        if (scheduledStartAtMs != null) {
            schedule(config, scheduledStartAtMs)
        } else {
            launchService(startIntent(config), foreground = true)
        }
    }

    /** Start now — the same start through the concrete class, where an override carries no default. */
    fun start(config: RecordingConfig) = start(config, null)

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
        if (!startInFlight) return false
        pendingStopAtMs = stopAtMs
        true
    }

    /** Stop any live recording and cancel any pending scheduled start. */
    fun stop() {
        synchronized(lock) {
            policyEpoch++
            if (_state.value is RecordingState.Scheduled) {
                cancelScheduleLocked()
            }
            // A user stop also kills the auto-stop/repeat cycle — the one
            // cause ([RecordingDurationPolicy.StopCause.USER]) no armed step
            // survives, cancelled here rather than at the stop report.
            cancelDurationPolicyLocked()
            startInFlight = false
            pendingStopAtMs = null
        }
        // Always send the stop intent, even straight after a cancel: the
        // scheduled job may have already fired (cancel no-ops past its delay
        // point), and the queued STOP then lands after the START in the
        // service's serialized onStartCommand. The service reports
        // Finalizing/Stopped as it drains — no optimistic writes here, so a
        // stop aimed at a dead service cannot wedge the state either.
        launchService(stopIntent(), foreground = false)
    }

    /** Cancel a pending scheduled start without touching a live recording. */
    fun cancelSchedule() {
        synchronized(lock) { cancelScheduleLocked() }
    }

    // ── Service reports: the only writers of live state ──

    fun onServiceStarted(startedAtMs: Long, config: RecordingConfig?) {
        synchronized(lock) {
            scheduledJob = null
            durationJob?.cancel()
            durationJob = null
            _state.value = RecordingState.Recording(startedAtMs, config)
            startInFlight = false
            val pendingStopAtMs = pendingStopAtMs
            this.pendingStopAtMs = null
            if (RecordingDurationPolicy.shouldArm(config)) {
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
            synchronized(lock) {
                if (!RecordingDurationPolicy.shouldFireAutoStop(
                        autoStopJobIsCurrent = durationJob === self,
                        epochUnchanged = policyEpoch == epoch,
                    )
                ) return@launch
                durationJob = null
                policyStopPending = true
            }
            // Stop through the service intent — not [stop] — so this job's own
            // repeat follow-up survives.
            launchService(stopIntent(), foreground = false)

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
                                // A fresh start on its way: it owns its duration.
                                pendingStopAtMs = null
                                startInFlight = true
                                launchService(startIntent(config), foreground = true)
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

    fun onServiceStopped() {
        synchronized(lock) {
            scheduledJob?.cancel()
            scheduledJob = null
            durationJob?.cancel()
            durationJob = null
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
                        pendingStopAtMs = null
                        startInFlight = true
                        launchService(startIntent(scheduled), foreground = true)
                    }
                }
            }
        }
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

    private fun launchService(intent: Intent, foreground: Boolean) {
        runCatching {
            if (foreground && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }.onFailure { Log.e(TAG, "Failed to launch RecordingService", it) }
    }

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
