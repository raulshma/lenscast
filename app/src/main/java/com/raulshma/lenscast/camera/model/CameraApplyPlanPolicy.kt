package com.raulshma.lenscast.camera.model

/**
 * The pure three-axis rebind matrix behind
 * [com.raulshma.lenscast.camera.CameraService.applySettings] (rotation, frame
 * rate, resolution) — the torch half of the same apply already rides
 * [TorchConvergencePolicy.resolveApply]; this policy owns the rebind half.
 *
 * The verdict is an ordered [Plan] of steps, executed sequentially by the
 * service with a FRESH [CameraSessionArbiter] consult per step. The order and
 * the per-axis conditions mirror the inline blocks this replaced exactly —
 * this is a pure extraction, not a re-tuning:
 *
 *  - Rotation: the two settings that steer the capture target rotation
 *    (`outputRotation` / `orientationLocked`) moved between the bound and the
 *    effective settings.
 *  - Frame rate: the fps axis (`frameRate` / `nightVisionMode`) moved AND the
 *    resolved range moved. With no bound range on record (no SessionConfig
 *    bind has landed yet) only a raw `frameRate` move counts — a night-vision
 *    flip alone does not rebind then, the documented legacy fallback. With a
 *    bound range, the [Inputs.nextFpsRange] the service resolved through
 *    [CameraControlPlan.from] decides: equal ranges skip the rebind even when
 *    the settings moved (the fold already landed on the bound range).
 *  - Resolution: the effective size differs from the service's
 *    `currentResolution` field. The step assigns that field BEFORE its arbiter
 *    consult ([Plan.updateCurrentResolution]) — so a consult that denies the
 *    rebind still leaves the field on the new size and parks the change
 *    ([Step.ParkResolution] on a denied verdict); a consult that allows it
 *    rebinds, applies controls, and returns from the apply
 *    ([Plan.resolutionRebindAppliesControlsAndReturns]), skipping the trailing
 *    controls apply because the step already ran it.
 *
 * Combined-axis applies run every step in order (up to three rebinds), exactly
 * as the inline blocks did; a denied step never stops the later steps.
 */
object CameraApplyPlanPolicy {

    /**
     * A resolution size as plain width/height — the policy carries no
     * android Size (its equality and fields are stubbed in plain JVM
     * tests). The Android-bound caller converts at the boundary
     * (`Size.width`/`height` in, `Size(width, height)` out).
     */
    data class ResSize(val width: Int, val height: Int)

    /** The apply inputs, snapshotted from the service's live fields. */
    data class Inputs(
        /** The settings the live session was bound/applied with. */
        val bound: CameraSettings,
        /** The settings being applied (post torch-convergence). */
        val effective: CameraSettings,
        /** The service's current resolution field — the size the next bind reads. */
        val currentResolution: ResSize,
        /**
         * [effective]'s resolution size, supplied alongside it because
         * the policy must not read `effective.resolution.size` (an
         * android Size) to learn it — the caller converts it at the same
         * boundary as [currentResolution].
         */
        val effectiveResolution: ResSize,
        /** The fps range baked into the live session, or null before any SessionConfig bind landed. */
        val boundFpsRange: CaptureSupport.FpsRange?,
        /**
         * The range [CameraControlPlan.from] resolves [effective] to, or null
         * when the service supplied none. Compared against [boundFpsRange]
         * only on the fps axis; a null next range against a non-null bound
         * range reads as "different" (rebind), matching the range-compare the
         * inline block ran whenever it had a bound range to compare against.
         */
        val nextFpsRange: CaptureSupport.FpsRange?,
    )

    /** One rebind-axis step of the apply, in execution order. */
    sealed interface Step {

        /** The output-rotation pair moved: rebind so ImageCapture bakes the new target rotation. */
        data object RebindRotation : Step

        /** The fps axis moved and the resolved range moved: rebind so the session range re-negotiates. */
        data object RebindFps : Step

        /**
         * The resolution changed to [size]: the executor assigns
         * `currentResolution` first, then consults the arbiter — a binding
         * verdict rebinds and applies controls (and the apply returns), any
         * other verdict parks [size] as the pending resolution.
         */
        data class ParkResolution(val size: ResSize) : Step

        /**
         * A previously parked resolution flush ([CameraService.applyPendingResolution]):
         * the executor consults BEFORE clearing the park — a binding verdict
         * clears it, assigns `currentResolution`, and binds; any other verdict
         * keeps the change parked.
         */
        data class FlushPendingResolution(val size: ResSize) : Step
    }

    /**
     * The ordered apply verdict. [updateCurrentResolution] and
     * [resolutionRebindAppliesControlsAndReturns] both ride the resolution
     * step: they name the two side effects the inline block interleaved with
     * its consult (the pre-consult field assignment and the apply-and-return),
     * so the executor's step handling stays a faithful transcription.
     */
    data class Plan(
        val steps: List<Step>,
        /** True when the resolution changed: assign `currentResolution` to the step's size before the resolution consult. */
        val updateCurrentResolution: Boolean,
        /** True when a resolution rebind must apply controls and return from the apply instead of falling through to the trailing controls apply. */
        val resolutionRebindAppliesControlsAndReturns: Boolean,
    )

    fun plan(inputs: Inputs): Plan {
        val bound = inputs.bound
        val effective = inputs.effective
        val resolutionChanged = inputs.effectiveResolution != inputs.currentResolution
        val steps = buildList {
            if (outputRotationChanged(bound, effective)) {
                add(Step.RebindRotation)
            }
            if (needsFpsRebind(inputs)) {
                add(Step.RebindFps)
            }
            if (resolutionChanged) {
                add(Step.ParkResolution(inputs.effectiveResolution))
            }
        }
        return Plan(
            steps = steps,
            updateCurrentResolution = resolutionChanged,
            resolutionRebindAppliesControlsAndReturns = resolutionChanged,
        )
    }

    /** The one-step plan a parked-resolution flush executes. */
    fun pendingResolutionPlan(pending: ResSize): Plan = Plan(
        steps = listOf(Step.FlushPendingResolution(pending)),
        updateCurrentResolution = false,
        resolutionRebindAppliesControlsAndReturns = false,
    )

    /** True when the two settings that steer the capture target rotation moved. */
    private fun outputRotationChanged(bound: CameraSettings, effective: CameraSettings): Boolean =
        bound.outputRotation != effective.outputRotation ||
            bound.orientationLocked != effective.orientationLocked

    private fun needsFpsRebind(inputs: Inputs): Boolean {
        val bound = inputs.bound
        val effective = inputs.effective
        val fpsAxisChanged = effective.frameRate != bound.frameRate ||
            effective.nightVisionMode != bound.nightVisionMode
        if (!fpsAxisChanged) return false
        val boundFpsRange = inputs.boundFpsRange ?: return effective.frameRate != bound.frameRate
        return inputs.nextFpsRange != boundFpsRange
    }
}
