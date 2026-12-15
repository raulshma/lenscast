package com.raulshma.lenscast.streaming

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger

/**
 * Keeps the [StreamStateJournal] in step with the StreamingManager's live
 * output inventory — all five outputs, read off the one per-output liveness
 * map ([OutputSet.activeStates], exposed as `outputActiveStates`) — so the
 * journal always holds the last observed stream state without any start/stop
 * call site knowing the journal exists (StreamingManager itself stays
 * untouched).
 *
 * Design choice: the manager's flows do not distinguish a user-initiated stop
 * from a crash or process death, so the journal records the last *observed*
 * live state — a crash while live also resumes at boot, which is the
 * surveillance-friendly reading. The first emission (a fresh process's
 * all-off snapshot) is dropped so it can never erase the state the previous
 * run recorded.
 *
 * **The restart hold.** An in-app restart is not a stop: its quit ladder
 * tears every output down on the way to replacing the process, and recorded
 * plainly that transition reads as "the user stopped everything" — which is
 * why the push outputs stayed dark after a restart (issue #41; web and RTSP
 * came back only because their re-arm keys on the persisted enables instead).
 * [hold] freezes the record from the moment the restart is scheduled, so the
 * relaunch lands on what the user actually left live. A plain quit never
 * holds: its teardown is a stop, and the journal says so.
 *
 * **The soft restart's hold.** The in-process soft restart is a restart too:
 * its stop step darkens every output on the way to the start step that runs
 * them back up, and recorded plainly that reads as the same all-off
 * transition. The process is meant to survive it, so that hold is scoped —
 * [holdAcross] stands over the ladder alone and is released however the
 * ladder ends — since the user's later stops must go on being recorded.
 *
 * **The prompted-marker recovery clear.** The FSI camera-resume prompt's
 * once-per-death marker ([StreamStateJournal.State.fsiResumePrompted])
 * clears here, on the camera-access fact ([cameraAccessObservedOpen] —
 * Ready AND observed open), NOT on an output going live: a relaunched
 * session is live while its bind is policy-denied, and clearing there
 * would spend the death event's one prompt on a camera that never came
 * back. The clear is not gated by [frozen]: recovery is a fact about the
 * camera, not a recorded transition — a hold spans a restart ladder (the
 * camera standing survives a soft restart by construction, and a deep
 * restart's process is about to be replaced), so gating it could strand
 * the marker set past a recovery that happened inside the hold, muting
 * the NEXT death's prompt.
 */
class StreamStateJournalWriter(
    private val journal: StreamStateJournal,
    /** The per-output liveness inventory, keyed by [OutputId] — the manager's `outputActiveStates`. */
    private val outputStates: StateFlow<Map<OutputId, Boolean>>,
    private val scope: CoroutineScope,
    /** Actual camera access (Ready AND observed open) — the prompt marker's recovery trigger. */
    private val cameraAccessObservedOpen: StateFlow<Boolean>,
) {
    @Volatile
    private var held = false

    /** The ladders the record is held across right now — a depth, since the dashboard's and the heartbeat's can queue on the ladder's lock. */
    private val laddersInProgress = AtomicInteger(0)

    private val frozen: Boolean
        get() = held || laddersInProgress.get() > 0

    /**
     * Freezes the record for the rest of this process: no later transition
     * reaches the journal. Called once a restart's relaunch is registered,
     * and never released — the process that holds is the one the restart is
     * about to replace.
     */
    fun hold() {
        held = true
    }

    /**
     * Holds the record across an in-process soft restart — [ladder] — and
     * lets transitions through again once it has run, however it ended. The
     * record the ladder leaves standing is the one it began on: what the
     * user left live, which is what a relaunch restores should the process
     * die inside the ladder, or a failed ladder escalate to one. The first
     * transition after the ladder records the live state as usual.
     */
    suspend fun <T> holdAcross(ladder: suspend () -> T): T {
        laddersInProgress.incrementAndGet()
        try {
            return ladder()
        } finally {
            laddersInProgress.decrementAndGet()
        }
    }

    fun start() {
        scope.launch {
            outputStates
                .drop(1)
                .collect { states ->
                    if (frozen) return@collect
                    journal.recordLiveOutputs(
                        web = states[OutputId.WEB] == true,
                        rtsp = states[OutputId.RTSP] == true,
                        rtmp = states[OutputId.RTMP] == true,
                        whip = states[OutputId.WHIP] == true,
                        srt = states[OutputId.SRT] == true,
                    )
                }
        }
        scope.launch {
            cameraAccessObservedOpen.collect { accessOpen ->
                if (accessOpen) journal.clearFsiResumePrompted()
            }
        }
    }
}
