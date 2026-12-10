package com.raulshma.lenscast.camera.model

import com.raulshma.lenscast.camera.model.CameraApplyPlanPolicy.ResSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The three-axis rebind matrix behind `CameraService.applySettings`, pinned
 * axis by axis: rotation (the output-rotation pair), frame rate (axis move ×
 * resolved-range move × no bound range on record), and resolution (changed
 * vs the service's current-resolution field) — plus the combined-axis order
 * and the parked-resolution flush plan. Plain JVM: the policy carries
 * sizes as [ResSize] width/height, so no android Size equality (stubbed
 * constant-false in the mockable jar) is ever read; the test supplies the
 * effective size as the same plain conversion the service performs.
 */
class CameraApplyPlanPolicyTest {

    private val base = CameraSettings(
        frameRate = 24,
        resolution = Resolution.FHD_1080P,
        nightVisionMode = NightVisionMode.OFF,
        outputRotation = 0,
        orientationLocked = false,
    )
    private val fps24 = CaptureSupport.FpsRange(24, 24)
    private val fps60 = CaptureSupport.FpsRange(30, 60)

    /** The plain-size conversion the Android-bound caller performs from `Resolution.size`. */
    private fun resSizeOf(resolution: Resolution): ResSize = when (resolution) {
        Resolution.SD_480P -> ResSize(720, 480)
        Resolution.HD_720P -> ResSize(1280, 720)
        Resolution.FHD_1080P -> ResSize(1920, 1080)
        Resolution.QHD_1440P -> ResSize(2560, 1440)
        Resolution.UHD_4K -> ResSize(3840, 2160)
    }

    private fun plan(
        effective: CameraSettings = base,
        bound: CameraSettings = base,
        currentResolution: ResSize = resSizeOf(Resolution.FHD_1080P),
        boundFpsRange: CaptureSupport.FpsRange? = fps24,
        nextFpsRange: CaptureSupport.FpsRange? = fps24,
    ) = CameraApplyPlanPolicy.plan(
        CameraApplyPlanPolicy.Inputs(
            bound = bound,
            effective = effective,
            currentResolution = currentResolution,
            effectiveResolution = resSizeOf(effective.resolution),
            boundFpsRange = boundFpsRange,
            nextFpsRange = nextFpsRange,
        )
    )

    // ── no axis moved ──

    @Test
    fun `unchanged settings produce an empty plan with no resolution flags`() {
        val result = plan(effective = base.copy(zoomRatio = 2.0f))

        assertEquals(emptyList<CameraApplyPlanPolicy.Step>(), result.steps)
        assertFalse(result.updateCurrentResolution)
        assertFalse(result.resolutionRebindAppliesControlsAndReturns)
    }

    // ── rotation axis ──

    @Test
    fun `output rotation move rebinds rotation only`() {
        val result = plan(effective = base.copy(outputRotation = 90))

        assertEquals(listOf(CameraApplyPlanPolicy.Step.RebindRotation), result.steps)
        assertFalse(result.updateCurrentResolution)
    }

    @Test
    fun `orientation lock flip rebinds rotation only`() {
        val result = plan(effective = base.copy(orientationLocked = true))

        assertEquals(listOf(CameraApplyPlanPolicy.Step.RebindRotation), result.steps)
    }

    // ── frame-rate axis ──

    @Test
    fun `frame rate move with a changed resolved range rebinds fps`() {
        val result = plan(
            effective = base.copy(frameRate = 60),
            nextFpsRange = fps60,
        )

        assertEquals(listOf(CameraApplyPlanPolicy.Step.RebindFps), result.steps)
    }

    @Test
    fun `frame rate move whose resolved range already matches the bound range skips the rebind`() {
        // The fold can land on the bound range (e.g. clamped by the advertised
        // ranges) even though the settings moved — no SessionConfig bake changes.
        val result = plan(
            effective = base.copy(frameRate = 60),
            nextFpsRange = fps24,
        )

        assertEquals(emptyList<CameraApplyPlanPolicy.Step>(), result.steps)
    }

    @Test
    fun `night vision flip with a changed resolved range rebinds fps`() {
        val result = plan(
            effective = base.copy(nightVisionMode = NightVisionMode.ON),
            nextFpsRange = CaptureSupport.FpsRange(10, 15),
        )

        assertEquals(listOf(CameraApplyPlanPolicy.Step.RebindFps), result.steps)
    }

    @Test
    fun `night vision flip whose resolved range matches skips the rebind`() {
        val result = plan(
            effective = base.copy(frameRate = 15, nightVisionMode = NightVisionMode.ON),
            bound = base.copy(frameRate = 15),
            boundFpsRange = CaptureSupport.FpsRange(15, 15),
            nextFpsRange = CaptureSupport.FpsRange(15, 15),
        )

        assertEquals(emptyList<CameraApplyPlanPolicy.Step>(), result.steps)
    }

    @Test
    fun `frame rate move with no bound range on record rebinds on the raw move`() {
        val result = plan(
            effective = base.copy(frameRate = 60),
            boundFpsRange = null,
            nextFpsRange = null,
        )

        assertEquals(listOf(CameraApplyPlanPolicy.Step.RebindFps), result.steps)
    }

    @Test
    fun `night vision flip alone with no bound range does not rebind`() {
        // The legacy fallback: without a bound range only a raw frameRate move
        // counts, so a night-vision-only flip waits for the next natural rebind.
        val result = plan(
            effective = base.copy(nightVisionMode = NightVisionMode.ON),
            boundFpsRange = null,
            nextFpsRange = null,
        )

        assertEquals(emptyList<CameraApplyPlanPolicy.Step>(), result.steps)
    }

    @Test
    fun `no bound range and no frame rate move never rebinds fps`() {
        val result = plan(
            effective = base.copy(zoomRatio = 3.0f),
            boundFpsRange = null,
            nextFpsRange = null,
        )

        assertEquals(emptyList<CameraApplyPlanPolicy.Step>(), result.steps)
    }

    @Test
    fun `a stale next range without an fps axis move never rebinds fps`() {
        // The axis gate comes first: an unrelated write whose resolved range
        // happens to differ from the bound range must not rebind.
        val result = plan(
            effective = base.copy(zoomRatio = 2.0f),
            nextFpsRange = fps60,
        )

        assertEquals(emptyList<CameraApplyPlanPolicy.Step>(), result.steps)
    }

    @Test
    fun `a missing next range against a bound range reads as different`() {
        val result = plan(
            effective = base.copy(frameRate = 60),
            nextFpsRange = null,
        )

        assertEquals(listOf(CameraApplyPlanPolicy.Step.RebindFps), result.steps)
    }

    // ── resolution axis ──

    @Test
    fun `resolution change against the current field parks with both flags set`() {
        val result = plan(effective = base.copy(resolution = Resolution.HD_720P))

        assertEquals(
            listOf(CameraApplyPlanPolicy.Step.ParkResolution(ResSize(1280, 720))),
            result.steps,
        )
        assertTrue(result.updateCurrentResolution)
        assertTrue(result.resolutionRebindAppliesControlsAndReturns)
    }

    @Test
    fun `resolution already on the current field skips the step even when the bound settings differ`() {
        // The field is the truth the consult compares against (it was assigned
        // pre-consult by an earlier apply), not the bound settings' resolution.
        val result = plan(
            effective = base.copy(resolution = Resolution.HD_720P),
            currentResolution = ResSize(1280, 720),
        )

        assertEquals(emptyList<CameraApplyPlanPolicy.Step>(), result.steps)
        assertFalse(result.updateCurrentResolution)
        assertFalse(result.resolutionRebindAppliesControlsAndReturns)
    }

    @Test
    fun `resolution step carries the effective size`() {
        val result = plan(effective = base.copy(resolution = Resolution.QHD_1440P))

        val step = result.steps.single() as CameraApplyPlanPolicy.Step.ParkResolution
        assertEquals(ResSize(2560, 1440), step.size)
    }

    // ── combined axes: order is rotation, fps, resolution ──

    @Test
    fun `all three axes moved run in rotation fps resolution order`() {
        val result = plan(
            effective = base.copy(
                outputRotation = 180,
                frameRate = 60,
                resolution = Resolution.UHD_4K,
            ),
            nextFpsRange = fps60,
        )

        assertEquals(
            listOf(
                CameraApplyPlanPolicy.Step.RebindRotation,
                CameraApplyPlanPolicy.Step.RebindFps,
                CameraApplyPlanPolicy.Step.ParkResolution(ResSize(3840, 2160)),
            ),
            result.steps,
        )
        assertTrue(result.updateCurrentResolution)
        assertTrue(result.resolutionRebindAppliesControlsAndReturns)
    }

    @Test
    fun `rotation and resolution without an fps move keep their relative order`() {
        val result = plan(
            effective = base.copy(
                orientationLocked = true,
                resolution = Resolution.SD_480P,
            ),
            nextFpsRange = fps60,
        )

        assertEquals(
            listOf(
                CameraApplyPlanPolicy.Step.RebindRotation,
                CameraApplyPlanPolicy.Step.ParkResolution(ResSize(720, 480)),
            ),
            result.steps,
        )
    }

    // ── parked-resolution flush ──

    @Test
    fun `pending resolution plan is the single flush step with no apply flags`() {
        val result = CameraApplyPlanPolicy.pendingResolutionPlan(ResSize(1280, 720))

        assertEquals(
            listOf(CameraApplyPlanPolicy.Step.FlushPendingResolution(ResSize(1280, 720))),
            result.steps,
        )
        assertFalse(result.updateCurrentResolution)
        assertFalse(result.resolutionRebindAppliesControlsAndReturns)
    }
}
