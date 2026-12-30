package com.raulshma.lenscast.camera

import android.util.Log
import android.util.Range
import androidx.camera.core.Camera
import androidx.camera.core.UseCase
import androidx.lifecycle.LifecycleOwner
import com.raulshma.lenscast.camera.model.BindChoreography.BindStep
import com.raulshma.lenscast.camera.model.BindChoreography.BindStep.BindSession
import com.raulshma.lenscast.camera.model.BindChoreography.SessionBindPlan
import com.raulshma.lenscast.camera.model.BindChoreography.SessionKind

/**
 * The one interpretation of a [SessionBindPlan] — the depth module behind
 * both of `CameraService`'s session producers (the standard bind and the
 * recording bind). The rung order and the standard-vs-recording
 * differences (D1–D5 in `BindChoreography`) are pure plan data; this
 * executor runs them, in order, over two narrow seams:
 *
 * - [CameraBinding] — the only CameraX surface (unbind, bind with an
 *   optional session frame-rate range, camera presence). Production rides
 *   [CameraXBinding] over the real provider; tests inject a recording
 *   fake, which is what makes the bind ladder JVM-testable at all —
 *   previously its only coverage was reflective reach-ins past the service.
 * - [BindEffects] — the service's own mutations (building the use-case
 *   ladder, detaching/attaching observations, capability reads, state
 *   publication). `CameraService` supplies the implementation; the
 *   executor owns only the sequencing.
 *
 * Invariants:
 * - Rungs run synchronously on the caller thread, strictly in plan order.
 * - `DetachOutgoingSession` is `sessionDetaching()` then `unbindAll()`.
 * - `BindSession` walks the build effect's combinations × passes,
 *   session-fps first (standard only, when a range is offered), legacy
 *   second, unbinding before every attempt — the shape the deleted
 *   shared ladder ran for both producers, so they fall back identically
 *   on constraint-limited devices.
 * - `IllegalArgumentException("No available camera…")` aborts the ladder
 *   at once (a missing camera retries nothing else); with
 *   `retryOnLensEnumeration`, a failed ladder gets `lensesEnumerated()`
 *   and one more pass when cameras exist.
 * - A failed bind ends in `sessionUnbound()` and false; no later rung
 *   runs. Only `PublishOutcome` writes camera state, through
 *   `published(...)` — so a recording bind (no such rung) publishes
 *   nothing on success or failure (D5).
 * - A `capabilitiesRead` verdict of true (a corrective rebind is owed)
 *   aborts the remaining rungs and returns false with the session still
 *   bound: the service then runs its corrective rebind, whose own bind
 *   publishes the outcome. Scheduling before that rebind would be wasted
 *   work — the rebind bumps the generation the scheduled rungs carry, so
 *   they would cancel as stale sight-unseen.
 *
 * This is an executor, NOT a lease: it sequences one bind the caller
 * already decided to run. Who may bind when (the recording bracket,
 * keep-alive/exclusive demand) stays caller-owned prose in
 * `CameraService`, defended by the recording-controller tests — the
 * deferred structural lease stays deferred.
 */
internal interface CameraBinding {
    fun unbindAll()

    /** Binds [useCases] into [owner]; [sessionFps] non-null rides `SessionConfig`, null the legacy vararg bind. */
    fun bind(owner: LifecycleOwner, useCases: List<UseCase>, sessionFps: Range<Int>?): Camera

    fun hasCameras(): Boolean
}

/** The bind's published outcome — carried to `published(...)` only when the plan has a `PublishOutcome` rung. */
internal sealed interface BindOutcome {
    data object Bound : BindOutcome

    /** [message] is the bind exception's message (nullable — some exceptions carry none). */
    data class Failed(val message: String?) : BindOutcome
}

/** `CameraService`'s side of one bind: every mutation the executor must not own. */
internal interface BindEffects {
    /**
     * The session frame-rate range the session-config pass offers, set by
     * [buildSession] (standard only; null disables the pass — the
     * recording bind never offers one).
     */
    val sessionFps: Range<Int>?

    /** Builds the session's use-case ladder, largest first — instances resolved per attempt by the service. */
    fun buildSession(kind: SessionKind): List<List<UseCase>>

    /** Detach the outgoing session: settle window, rebind notification, observation detach — before the unbind. */
    fun sessionDetaching()

    /** The bind failed: drop the bound use cases and the live camera. */
    fun sessionUnbound()

    /**
     * A combination bound: make it the live session (and, when [writeBack],
     * the standard fields). [appliedSessionFps] is the range the winning
     * pass carried, null on the legacy pass — the standard bind records
     * it as the bound fps range so later applies can diff against it.
     */
    fun sessionBound(camera: Camera, useCases: List<UseCase>, writeBack: Boolean, appliedSessionFps: Range<Int>?)

    /** Re-enumerate the lenses after a failed ladder (the standard bind's one retry). */
    fun lensesEnumerated()

    /** Attach both observations to the camera that just bound. */
    fun observationsAttached(camera: Camera)

    /** Read the bound camera's capabilities back. @return true when a corrective rebind is owed. */
    fun capabilitiesRead(camera: Camera): Boolean

    fun postBindAppliesScheduled()

    /** Writes camera state — invoked only at the plan's `PublishOutcome` rung (and on its failure path). */
    fun published(outcome: BindOutcome)
}

internal class SessionBindExecutor(private val binding: () -> CameraBinding?) {

    /**
     * Runs [plan] over [binding]/[effects] for [owner].
     *
     * @return true when every rung ran (the standard bind published Ready;
     *   the recording bind published nothing). False when the bind failed
     *   (the session was unbound; a publishing plan already published its
     *   Error), when the capability read reported a corrective rebind
     *   owed (the session stays bound; the caller rebinds), or when no
     *   binding is available.
     */
    fun run(plan: SessionBindPlan, owner: LifecycleOwner, effects: BindEffects): Boolean {
        val binding = binding() ?: return false
        val publishesOutcome = plan.steps.any { it is BindStep.PublishOutcome }
        var boundCamera: Camera? = null
        for (step in plan.steps) {
            when (step) {
                BindStep.DetachOutgoingSession -> {
                    effects.sessionDetaching()
                    binding.unbindAll()
                }
                is BindSession -> {
                    try {
                        boundCamera = bindWithRetry(binding, owner, effects, step)
                    } catch (e: Exception) {
                        effects.sessionUnbound()
                        if (publishesOutcome) effects.published(BindOutcome.Failed(e.message))
                        return false
                    }
                }
                BindStep.AttachObservations -> effects.observationsAttached(boundCamera!!)
                BindStep.ReadBoundCapabilities -> {
                    // Corrective abort: stop before schedule/publish (see
                    // the class KDoc — the corrective rebind supersedes
                    // both, and its own bind publishes).
                    if (effects.capabilitiesRead(boundCamera!!)) return false
                }
                BindStep.SchedulePostBindApplies -> effects.postBindAppliesScheduled()
                BindStep.PublishOutcome -> effects.published(BindOutcome.Bound)
            }
        }
        return true
    }

    private fun bindWithRetry(
        binding: CameraBinding,
        owner: LifecycleOwner,
        effects: BindEffects,
        step: BindSession,
    ): Camera {
        // Built once: the retry re-walks the same instances (re-enumeration
        // may change the selected lens the binding reads per attempt, but
        // the built use cases are the session's either way).
        val combinations = effects.buildSession(step.kind)
        try {
            return walkLadder(binding, owner, effects, step, combinations)
        } catch (e: Exception) {
            if (step.retryOnLensEnumeration && e is IllegalArgumentException && binding.hasCameras()) {
                Log.w(EXECUTOR_TAG, "bind ladder failed (${e.message}); re-enumerating lenses and retrying once", e)
                effects.lensesEnumerated()
                return walkLadder(binding, owner, effects, step, combinations)
            }
            throw e
        }
    }

    private fun walkLadder(
        binding: CameraBinding,
        owner: LifecycleOwner,
        effects: BindEffects,
        step: BindSession,
        combinations: List<List<UseCase>>,
    ): Camera {
        val offeredFps = if (step.sessionFpsPasses) effects.sessionFps else null
        // Combinations are outer so a rejected session-level fps range
        // falls back to the legacy bind for the FULL use-case set before
        // dropping a use case.
        val passes: List<Range<Int>?> =
            if (offeredFps != null) listOf(offeredFps, null) else listOf(null)
        var lastError: Exception? = null
        for (useCases in combinations) {
            if (useCases.isEmpty()) continue
            for (sessionFps in passes) {
                binding.unbindAll()
                try {
                    val camera = binding.bind(owner, useCases, sessionFps)
                    effects.sessionBound(camera, useCases, step.writeBackStandardFields, sessionFps)
                    return camera
                } catch (e: Exception) {
                    if (e is IllegalArgumentException && e.message?.contains("No available camera") == true) {
                        throw e
                    }
                    lastError = e
                    Log.w(
                        EXECUTOR_TAG,
                        "bind failed for ${useCases.joinToString { it.javaClass.simpleName }}" +
                            if (sessionFps != null) " (sessionFps=$sessionFps)" else "",
                        e,
                    )
                }
            }
        }
        throw lastError ?: IllegalStateException("No compatible camera use case combination found")
    }

    private companion object {
        const val EXECUTOR_TAG = "SessionBindExecutor"
    }
}

/**
 * The production [CameraBinding]: the real provider, the selected-lens
 * selector read at bind time (through [selector] — a re-enumeration retry
 * binds the lens it just re-selected, exactly as the inline ladder read
 * the field per attempt), and CameraX's two bind shapes — `SessionConfig`
 * when a session frame-rate range rides along, the legacy vararg bind
 * otherwise.
 *
 * Skin smoothing (issue #49): when [effectProvider] yields an effect, the
 * SessionConfig bind shape carries it (effects cannot ride the legacy
 * bind). A failed effect bind retries the same attempt effect-free, once,
 * and latches the effect off for this binding's lifetime — capture is
 * preserved and smoothing reports unavailable instead of wedging a rung
 * of the bind ladder.
 */
@androidx.annotation.OptIn(androidx.camera.camera2.interop.ExperimentalCamera2Interop::class)
internal class CameraXBinding(
    private val provider: androidx.camera.lifecycle.ProcessCameraProvider,
    private val selector: () -> androidx.camera.core.CameraSelector,
    private val effectProvider: () -> androidx.camera.core.CameraEffect? = { null },
) : CameraBinding {

    @Volatile private var effectFailed: Boolean = false

    override fun unbindAll() {
        provider.unbindAll()
    }

    override fun bind(owner: LifecycleOwner, useCases: List<UseCase>, sessionFps: Range<Int>?): Camera {
        val effect = if (effectFailed) null else runCatching { effectProvider() }.getOrNull()
        if (effect == null) return bindInternal(owner, useCases, sessionFps, null)
        return try {
            bindInternal(owner, useCases, sessionFps, effect)
        } catch (e: Exception) {
            effectFailed = true
            android.util.Log.w(
                "CameraXBinding",
                "CameraEffect bind failed; retrying without smoothing: ${e.message}",
            )
            bindInternal(owner, useCases, sessionFps, null)
        }
    }

    private fun bindInternal(
        owner: LifecycleOwner,
        useCases: List<UseCase>,
        sessionFps: Range<Int>?,
        effect: androidx.camera.core.CameraEffect?,
    ): Camera =
        if (sessionFps != null || effect != null) {
            val builder = androidx.camera.core.SessionConfig.Builder(useCases)
            sessionFps?.let { builder.setFrameRateRange(it) }
            effect?.let { builder.addEffect(it) }
            provider.bindToLifecycle(owner, selector(), builder.build())
        } else {
            provider.bindToLifecycle(owner, selector(), *useCases.toTypedArray())
        }

    override fun hasCameras(): Boolean = provider.availableCameraInfos.isNotEmpty()
}
