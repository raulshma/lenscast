package com.raulshma.lenscast.camera.model

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The photo choreography's rebuild verdict: a photo rebuilds the camera
 * session only when no other holder keeps it standing — the first photo of
 * a keep-alive span (its bind moves the session onto the keep-alive
 * lifecycle), and never under a capture already in flight. One fact per
 * case, every other fact held at the riding values.
 */
class PhotoCaptureSessionPolicyTest {

    private fun session(
        exclusiveSessionActive: Boolean = false,
        photoUseCaseBound: Boolean = true,
        cameraLive: Boolean = true,
        keepAliveHeld: Boolean = true,
    ) = PhotoCaptureSessionPolicy.LiveSession(
        exclusiveSessionActive = exclusiveSessionActive,
        photoUseCaseBound = photoUseCaseBound,
        cameraLive = cameraLive,
        keepAliveHeld = keepAliveHeld,
    )

    // ── acquire ──

    @Test
    fun `a photo joining a held live session rides it — no rebuild`() {
        // A stream or another photo already holds the camera: a rebuild here
        // would close the camera under that photo's in-flight capture.
        assertFalse(PhotoCaptureSessionPolicy.acquireNeedsRebuild(session()))
    }

    @Test
    fun `the first photo of a span rebuilds onto the keep-alive lifecycle`() {
        assertTrue(PhotoCaptureSessionPolicy.acquireNeedsRebuild(session(keepAliveHeld = false)))
    }

    @Test
    fun `a recording's exclusive hold goes through the rebuild consult`() {
        // The arbiter turns this one into its Noop — the photo never touches
        // the recording's session, exactly as before.
        assertTrue(PhotoCaptureSessionPolicy.acquireNeedsRebuild(session(exclusiveSessionActive = true)))
    }

    @Test
    fun `a session without a photo use case rebuilds`() {
        // Unbound (a web capture with the app in the background), or a
        // combination ladder that dropped it: there is nothing to ride.
        assertTrue(PhotoCaptureSessionPolicy.acquireNeedsRebuild(session(photoUseCaseBound = false)))
    }

    @Test
    fun `a camera that is not opening or open rebuilds`() {
        assertTrue(PhotoCaptureSessionPolicy.acquireNeedsRebuild(session(cameraLive = false)))
    }

    // ── release ──

    @Test
    fun `the release that ends the span rebuilds`() {
        // One ref before the release: it drops to zero, the keep-alive
        // lifecycle goes down, and the binding must return to the activity's
        // (or the camera be unbound) in the same step.
        assertTrue(PhotoCaptureSessionPolicy.releaseNeedsRebuild(keepAliveRefCount = 1))
        // A count already at zero (nothing held) is the same ending.
        assertTrue(PhotoCaptureSessionPolicy.releaseNeedsRebuild(keepAliveRefCount = 0))
    }

    @Test
    fun `a release that leaves a holder behind rides the session`() {
        // Another photo or a stream still holds the camera: a rebuild here is
        // the one that used to fail the queued capture under it.
        assertFalse(PhotoCaptureSessionPolicy.releaseNeedsRebuild(keepAliveRefCount = 2))
        assertFalse(PhotoCaptureSessionPolicy.releaseNeedsRebuild(keepAliveRefCount = 3))
    }
}
