package com.raulshma.lenscast.onboarding

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The camera page's pure halves: the page list for an environment, and the
 * fold over the camera's two live facts (the observed open and an error).
 * The state machine itself lives in [OnboardingViewModel]; these are the
 * decisions it delegates to.
 */
class CameraValidationPolicyTest {

    private val today = SetupEnv(sdkInt = 34, targetSdk = 36)
    private val enforced = SetupEnv(sdkInt = 37, targetSdk = 37)

    /** Every state a page can be in once it is past its ask. */
    private val deciding =
        listOf(CameraValidation.Opening, CameraValidation.Open, CameraValidation.Failed, CameraValidation.Unconfirmed)

    @Test
    fun `the walk is welcome, highlights, camera, optional, all set`() {
        assertEquals(
            listOf(
                OnboardingPage.WELCOME,
                OnboardingPage.HIGHLIGHTS,
                OnboardingPage.CAMERA,
                OnboardingPage.OPTIONAL,
                OnboardingPage.ALL_SET,
            ),
            CameraValidationPolicy.pages(today),
        )
    }

    @Test
    fun `the local network page exists only where the permission is enforced`() {
        assertEquals(
            listOf(
                OnboardingPage.WELCOME,
                OnboardingPage.HIGHLIGHTS,
                OnboardingPage.CAMERA,
                OnboardingPage.LOCAL_NETWORK,
                OnboardingPage.OPTIONAL,
                OnboardingPage.ALL_SET,
            ),
            CameraValidationPolicy.pages(enforced),
        )
    }

    @Test
    fun `an observed open confirms and an error fails — the open first`() {
        // A stale error from before the open can't outrank the open.
        assertEquals(
            CameraValidation.Open,
            CameraValidationPolicy.onObserved(CameraValidation.Opening, openObserved = true, error = true),
        )
        assertEquals(
            CameraValidation.Failed,
            CameraValidationPolicy.onObserved(CameraValidation.Opening, openObserved = false, error = true),
        )
        // A late open still confirms an unconfirmed page.
        assertEquals(
            CameraValidation.Open,
            CameraValidationPolicy.onObserved(CameraValidation.Unconfirmed, openObserved = true, error = false),
        )
    }

    @Test
    fun `the absence of both facts never moves a validation`() {
        // cameraOpenObserved drops to false on the unbind after a page
        // change — that is not a failure, and a kept Open must not flash
        // back to "opening".
        (deciding + CameraValidation.Idle).forEach { state ->
            assertEquals(state, CameraValidationPolicy.onObserved(state, openObserved = false, error = false))
        }
    }

    @Test
    fun `only a still-pending open times out`() {
        assertEquals(CameraValidation.Unconfirmed, CameraValidationPolicy.onTimeout(CameraValidation.Opening))
        // Everything else is already decided — a timeout landing late is a no-op.
        assertEquals(CameraValidation.Open, CameraValidationPolicy.onTimeout(CameraValidation.Open))
        assertEquals(CameraValidation.Failed, CameraValidationPolicy.onTimeout(CameraValidation.Failed))
        assertEquals(CameraValidation.Unconfirmed, CameraValidationPolicy.onTimeout(CameraValidation.Unconfirmed))
        assertEquals(CameraValidation.Idle, CameraValidationPolicy.onTimeout(CameraValidation.Idle))
    }

    @Test
    fun `a validation starts on a granted camera from idle only`() {
        assertTrue(CameraValidationPolicy.shouldStart(CameraValidation.Idle, cameraGranted = true))
        assertFalse(CameraValidationPolicy.shouldStart(CameraValidation.Idle, cameraGranted = false))
        // A resume over a decided page re-runs nothing: a retry is the user's.
        deciding.forEach { assertFalse(CameraValidationPolicy.shouldStart(it, cameraGranted = true)) }
    }

    @Test
    fun `a lost camera grant drops whatever validation is up`() {
        deciding.forEach { assertTrue(CameraValidationPolicy.shouldReset(it, cameraGranted = false)) }
        assertFalse(CameraValidationPolicy.shouldReset(CameraValidation.Idle, cameraGranted = false))
        assertFalse(CameraValidationPolicy.shouldReset(CameraValidation.Open, cameraGranted = true))
    }
}
