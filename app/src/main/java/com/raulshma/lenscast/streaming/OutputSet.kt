package com.raulshma.lenscast.streaming

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/** The five live outputs the manager fans lifecycle out to — one identity per transport. */
enum class OutputId {
    WEB, RTSP, RTMP, SRT, WHIP;

    companion object {
        /**
         * The three push outputs, in the manager's lifecycle order (WHIP
         * before SRT, as the fan-outs run them). A push output's enable only
         * arms it — the start is always an explicit action — so "was it
         * live" has no persisted-setting equivalent: the resume paths read
         * it off the journal and name these by id.
         */
        val PUSH: List<OutputId> = listOf(RTMP, WHIP, SRT)
    }
}

/**
 * One live output behind the narrow seam [OutputSet] drives: the enabled gate,
 * the live bit (both as a synchronous read and as the mirror flow
 * [OutputSet.activeStates] combines), the gated start/stop, and the roster
 * count. The
 * production adapters are thin wrappers over the existing manager/output
 * lifecycle methods, so every transport's coupling (web server bring-up,
 * encoded-hub refresh ordering, push validation ladders) stays exactly where
 * it was; JVM tests substitute fakes.
 *
 * [setEnabled] flips the underlying enabled flag and answers whether it
 * actually changed — the early-return the manager's per-output setters always
 * made. It performs no start/stop *policy*: the adapters own only their
 * transport's flag mechanics (for the push outputs the deep module's
 * disable-stop rides inside the flip, exactly as it always has), while the
 * suspend/resume gate matrix lives here in the set.
 */
internal interface LiveOutput {
    val id: OutputId

    fun isEnabled(): Boolean

    /** Flips the enabled flag; true when it actually changed. */
    fun setEnabled(on: Boolean): Boolean

    /** True from a passing start until stop — connecting/reconnecting gaps included. */
    fun isActive(): Boolean

    /** The [isActive] mirror as a flow — written by the owner at the transition itself. */
    val activeState: StateFlow<Boolean>

    /** The gated start: false when refused (disabled, unusable config, failed bind/server). */
    fun start(): Boolean

    /** The stop; a no-op while stopped (each adapter keeps its transport's guard). */
    fun stop()

    /** The roster's connected-client count for this lane (0/1 for the push lanes). */
    fun connectedCount(): Int
}

/**
 * The recovery snapshot: the set of outputs that were live when it was taken.
 * Deliberately opaque — the session choreography holds it and hands it back
 * to [OutputSet.restore] without ever reading which outputs it names, so the
 * output inventory stays the set's own concern (the direct successor of the
 * manager's old five-boolean `LiveOutputs` record).
 */
class LiveOutputSnapshot internal constructor(
    internal val live: Set<OutputId>,
)

/**
 * The deep module behind the manager's five-output lifecycle fan-outs: the
 * start-all ladder with its decisive-output short-circuit, the stop/pause
 * fan-outs, the recovery snapshot/restore pair, the enable-gate
 * suspend/resume matrix, the roster counts, the [activeStates] liveness
 * inventory, and the any-live flow derived from it.
 * The manager keeps the public surface and the transport couplings; every
 * place that used to re-assemble the five outputs by hand (start/stop/pause,
 * snapshot, the derived streaming flow, the connect-info roster) now reads
 * through this one inventory, in the [outputs] list order.
 *
 * The matrix, preserved verbatim from the hand-rolled setters:
 * - [decisive] outputs short-circuit [startAllEnabled] on a failed start.
 *   Production registers WEB only, as the old ladder did — a web failure
 *   answered the whole start `false` before any other output was touched,
 *   while an RTSP/RTMP/WHIP/SRT failure never stopped the remaining starts
 *   and never flipped the overall verdict.
 * - [resumeOnEnable] outputs resume on re-enable: when the disable that
 *   preceded it suspended a live output, or when some other output is live
 *   at enable time (plus any per-output extra gate in [resumeGateExtra] —
 *   RTMP's configured-URL condition rides there as a provider lambda, since
 *   it reads facts the set does not own). Production registers WEB, RTSP and
 *   RTMP. **SRT and WHIP are deliberately absent**: their setters only ever
 *   stopped on disable and never resumed on enable — a preserved asymmetry,
 *   not yet unified (see CONTEXT.md, "Output Set").
 * - The suspend ledger is consumed on enable (exactly like the old
 *   `getAndSet(false)` flags — it is removed whether or not the resume fires)
 *   and cleared wholesale by [stopAll]/[pauseAll], as the old stop/pause
 *   cleared the three flags before stopping.
 *
 * [restore] is deliberately not decisive: it attempts every snapshot-live,
 * enabled, currently-dark output through the same gated starts, in list
 * order, composing with a preceding [startAllEnabled] without double-starts.
 */
internal class OutputSet(
    /** The output inventory, in lifecycle iteration order (the historical start/stop order). */
    val outputs: List<LiveOutput>,
    /** Outputs whose failed start short-circuits [startAllEnabled] (production: WEB). */
    private val decisive: Set<OutputId>,
    /** Outputs that resume on enable per the matrix above (production: WEB, RTSP, RTMP). */
    private val resumeOnEnable: Set<OutputId>,
    /**
     * Per-output extra resume-gate inputs for the any-live branch, supplied as
     * provider lambdas — RTMP's non-blank configured URL is the production
     * entry. Absent means no extra condition.
     */
    private val resumeGateExtra: Map<OutputId, () -> Boolean> = emptyMap(),
    /** The scope the derived [activeStates]/[anyLive] flows share in on (the manager's monitor scope in production). */
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) {
    init {
        require(outputs.distinctBy { it.id }.size == outputs.size) {
            "Output ids must be unique: ${outputs.map { it.id }}"
        }
    }

    private val byId: Map<OutputId, LiveOutput> = outputs.associateBy { it.id }

    // The outputs a disable suspended while live — consumed on the matching
    // enable, cleared wholesale by stopAll/pauseAll. Guarded because the
    // setters run on the applier/service threads; the set is tiny.
    private val suspendLock = Any()
    private val suspended = mutableSetOf<OutputId>()

    /**
     * The single per-output liveness inventory: every output's active
     * mirror keyed by [OutputId], as a flow. Every input is a mirror written
     * by its owner at the transition itself, so the flow emits at (a dispatch
     * after) every transition with no second writer able to drift from the
     * synchronous truth ([isActive]). Callers that need per-output liveness
     * (the MQTT retained stream states, the widget refresh) read this — never
     * a transport status, which alone cannot name liveness (a push `Error`
     * is live-reconnecting while active and refused while inactive; see
     * [PushOutput.phase]). Deliberately [SharingStarted.Eagerly]: late or
     * never subscribers must still see the transitions flow.
     */
    val activeStates: StateFlow<Map<OutputId, Boolean>> =
        combine(outputs.map { it.activeState }) { states ->
            outputs.mapIndexed { index, output -> output.id to states[index] }.toMap()
        }.stateIn(
            scope,
            SharingStarted.Eagerly,
            outputs.associate { it.id to it.isActive() },
        )

    /**
     * The derived any-output-live state: the OR of [activeStates]' values,
     * derived from that one inventory so the two can never disagree. See
     * [activeStates] for the mirror discipline.
     */
    val anyLive: StateFlow<Boolean> =
        activeStates.map { states -> states.values.any { it } }
            .stateIn(scope, SharingStarted.Eagerly, activeStates.value.values.any { it })

    /** True while the named output is live; false for an unregistered id. */
    fun isActive(id: OutputId): Boolean = byId[id]?.isActive() ?: false

    /** True while the named output is enabled; false for an unregistered id. */
    fun isEnabled(id: OutputId): Boolean = byId[id]?.isEnabled() ?: false

    /**
     * The gated start of the named output — the one start path: the set's
     * own fan-outs ([startAllEnabled], [restore], the resume branch of
     * [setEnabled]) call this, and so does the manager's by-id push seam.
     * Throws for an unregistered id (the inventory is fixed at construction;
     * callers that name outputs conditionally guard with [byId]-registered
     * ids, as the manager's push seam does with [OutputId.PUSH]).
     */
    fun start(id: OutputId): Boolean = byId.getValue(id).start()

    /** The named output's stop — the stop half of the one by-id path. */
    fun stop(id: OutputId) = byId.getValue(id).stop()

    /** The named output's roster count (0/1 for the push lanes). */
    fun connectedCount(id: OutputId): Int = byId.getValue(id).connectedCount()

    /** The synchronous any-live read — the [anyLive] flow's predicate, read off the outputs directly. */
    fun isAnyLive(): Boolean = outputs.any { it.isActive() }

    /**
     * True while a Stream Toggle kind (WEB or RTSP) is live — the tile's
     * toggle truth. A push-only session is not toggle-live: the tile tap
     * then runs its manual start (web/RTSP join the running push) instead
     * of stopping a session it never started (TC-41-REG-16's tile leg).
     */
    fun isToggleLive(): Boolean = isActive(OutputId.WEB) || isActive(OutputId.RTSP)

    /** True when at least one output is enabled (the start-all gate's first check). */
    fun anyEnabled(): Boolean = outputs.any { it.isEnabled() }

    /**
     * Starts every enabled output in list order. False when nothing is
     * enabled, and false the moment a [decisive] output's start fails — no
     * later output is touched. A non-decisive failure neither stops the
     * ladder nor flips the verdict: the historical contract is "true once
     * the ladder ran, unless web refused".
     */
    fun startAllEnabled(): Boolean {
        if (!anyEnabled()) return false
        for (output in outputs) {
            if (!output.isEnabled()) continue
            if (!start(output.id) && output.id in decisive) return false
        }
        return true
    }

    /**
     * Stops every output (each adapter guards its own stopped state). The
     * suspend ledger clears first, exactly where the old stop cleared the
     * flags. The manager distinguishes stop from pause above this level —
     * stop additionally drops the web transport and its mDNS advert.
     */
    fun stopAll() {
        clearSuspended()
        outputs.forEach { stop(it.id) }
    }

    /** The pause fan-out: identical at this level — the manager keeps the server up around it. */
    fun pauseAll() = stopAll()

    /** The recovery snapshot: exactly the outputs live right now (isActive, never stored intent). */
    fun snapshot(): LiveOutputSnapshot =
        LiveOutputSnapshot(outputs.filter { it.isActive() }.map { it.id }.toSet())

    /**
     * Restarts exactly the snapshot-live, enabled, currently-dark outputs,
     * through the same gated starts [startAllEnabled] uses: an output
     * disabled during the disturbance stays dark, one already back up is a
     * no-op, and no output's failure stops the rest (restore was never
     * decisive — the web failure that short-circuits a fresh start does not
     * skip the remaining restores).
     */
    fun restore(snapshot: LiveOutputSnapshot) {
        for (output in outputs) {
            if (output.id in snapshot.live && output.isEnabled() && !output.isActive()) {
                start(output.id)
            }
        }
    }

    /**
     * The one enable setter — the suspend/resume gate matrix the five
     * hand-rolled setters encoded. An unchanged flag is a full no-op (read
     * before any was-active capture can matter). On disable the was-live
     * read lands *before* the flag flip, because the push outputs' flip
     * stops them internally — capturing after it would lose the suspend.
     * On enable a [resumeOnEnable] output consumes its suspend entry whether
     * or not the resume fires, then starts when it was suspended or when the
     * any-live gate (plus the output's [resumeGateExtra] provider) passes;
     * outputs outside [resumeOnEnable] never resume here (the preserved
     * SRT/WHIP asymmetry).
     */
    fun setEnabled(id: OutputId, on: Boolean) {
        val output = byId.getValue(id)
        if (!on) {
            val wasActive = output.isActive()
            if (!output.setEnabled(false)) return
            if (wasActive && id in resumeOnEnable) {
                synchronized(suspendLock) { suspended += id }
            }
            stop(id)
        } else {
            if (!output.setEnabled(true)) return
            if (id !in resumeOnEnable) return
            val wasSuspended = synchronized(suspendLock) { suspended.remove(id) }
            if (wasSuspended || resumeGate(id)) {
                start(id)
            }
        }
    }

    /** The any-live resume branch: some output live now, plus the output's extra provider when registered. */
    private fun resumeGate(id: OutputId): Boolean =
        isAnyLive() && (resumeGateExtra[id]?.invoke() ?: true)

    private fun clearSuspended() {
        synchronized(suspendLock) { suspended.clear() }
    }

    /** Every output's roster count, keyed by output — the connect surfaces' one assembly. */
    fun rosterCounts(): Map<OutputId, Int> =
        outputs.associate { it.id to connectedCount(it.id) }
}
