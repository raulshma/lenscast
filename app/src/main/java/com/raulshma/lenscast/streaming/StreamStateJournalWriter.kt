package com.raulshma.lenscast.streaming

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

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
 */
class StreamStateJournalWriter(
    private val journal: StreamStateJournal,
    /** The per-output liveness inventory, keyed by [OutputId] — the manager's `outputActiveStates`. */
    private val outputStates: StateFlow<Map<OutputId, Boolean>>,
    private val scope: CoroutineScope,
) {
    @Volatile
    private var held = false

    /**
     * Freezes the record for the rest of this process: no later transition
     * reaches the journal. Called once a restart's relaunch is registered,
     * and never released — the process that holds is the one the restart is
     * about to replace.
     */
    fun hold() {
        held = true
    }

    fun start() {
        scope.launch {
            outputStates
                .drop(1)
                .collect { states ->
                    if (held) return@collect
                    journal.recordLiveOutputs(
                        web = states[OutputId.WEB] == true,
                        rtsp = states[OutputId.RTSP] == true,
                        rtmp = states[OutputId.RTMP] == true,
                        whip = states[OutputId.WHIP] == true,
                        srt = states[OutputId.SRT] == true,
                    )
                }
        }
    }
}
