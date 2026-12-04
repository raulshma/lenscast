package com.raulshma.lenscast.onboarding

import com.raulshma.lenscast.camera.CameraService

/**
 * The guide's pages in walking order:
 * - [LOCAL_NETWORK] exists only while the platform enforces the permission.
 * - [OPTIONAL] exists whenever the environment has optional accesses to review.
 */
enum class OnboardingPage { WELCOME, HIGHLIGHTS, CAMERA, LOCAL_NETWORK, OPTIONAL, ALL_SET }

/**
 * The camera page's validation — proof that the grant actually opened a
 * camera, not just that the dialog said yes.
 */
sealed interface CameraValidation {
    /** No grant to validate: the page is still at its ask. */
    data object Idle : CameraValidation
    /** The camera is binding; the preview card is up but not yet confirmed live. */
    data object Opening : CameraValidation
    /** [CameraService.cameraOpenObserved] saw the camera open: the preview is live. */
    data object Open : CameraValidation
    /** The camera reported an error. */
    data object Failed : CameraValidation
    /** The open never confirmed within the window — neither proven nor disproven. */
    data object Unconfirmed : CameraValidation
}

/**
 * The pure halves of the camera page's validation and onboarding walk:
 * the page list for an environment, and the fold over the camera's two
 * live facts.
 */
object CameraValidationPolicy {

    /** How long the page waits for the camera's open before calling it unconfirmed. */
    const val OPEN_TIMEOUT_MS = 8_000L

    /** The walking order for [env]. */
    fun pages(env: SetupEnv): List<OnboardingPage> = buildList {
        add(OnboardingPage.WELCOME)
        add(OnboardingPage.HIGHLIGHTS)
        add(OnboardingPage.CAMERA)
        if (env.localNetworkRequired) add(OnboardingPage.LOCAL_NETWORK)
        if (SetupPolicy.optional(env).isNotEmpty()) add(OnboardingPage.OPTIONAL)
        add(OnboardingPage.ALL_SET)
    }

    /**
     * One observation of the camera while a validation is up. An open
     * confirms and an error fails — in that order, so a stale error from
     * before the open can't outrank it; anything else keeps the current
     * state, because only those two facts move a validation, never their
     * absence ([CameraService.cameraOpenObserved] drops to false on the
     * unbind that follows a page change, and that is not a failure).
     */
    fun onObserved(current: CameraValidation, openObserved: Boolean, error: Boolean): CameraValidation = when {
        openObserved -> CameraValidation.Open
        error -> CameraValidation.Failed
        else -> current
    }

    /** The timeout verdict: only a still-pending open becomes unconfirmed. */
    fun onTimeout(current: CameraValidation): CameraValidation =
        if (current == CameraValidation.Opening) CameraValidation.Unconfirmed else current

    /** Whether the page should run a validation for a camera grant. */
    fun shouldStart(current: CameraValidation, cameraGranted: Boolean): Boolean =
        cameraGranted && current == CameraValidation.Idle

    /** Whether a lost camera grant drops the validation. */
    fun shouldReset(current: CameraValidation, cameraGranted: Boolean): Boolean =
        !cameraGranted && current != CameraValidation.Idle
}
