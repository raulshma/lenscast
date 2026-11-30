package com.raulshma.lenscast.camera.model

/**
 * The verdict behind [com.raulshma.lenscast.camera.CameraService]'s photo
 * acquire and release: does this photo's step REBUILD the camera session, or
 * does it ride the one already standing?
 *
 * A rebuild is `unbindAll` plus a fresh bind. It closes the camera under any
 * capture still in flight on it — CameraX fails that capture with "Camera
 * is closed" — and restarts the preview, the torch and every control with
 * it. Every photo used to rebuild twice, once per step, so a second photo
 * arriving while the first was still capturing (a motion auto-photo under
 * the user's shutter press) tore the first one down: neither survived.
 *
 * The photo choreography is a keep-alive span. The first photo to acquire
 * with no other holder still rebuilds — that bind takes the session onto
 * the keep-alive lifecycle, so its capture survives the activity stopping
 * under it. Every later photo of the span, and every release that leaves
 * another holder behind, rides the standing session: CameraX itself queues
 * overlapping `takePicture` calls on one photo use case, each with the
 * flash mode it was given, so nothing is dropped and nothing is torn down.
 * The invariant that keeps a capture alive: **a rebuild happens only while
 * no photo, stream or recording holds the camera.**
 *
 * A photo that cannot ride the standing session still rebuilds: a recording
 * owns the camera (the arbiter turns that rebuild into its Noop, exactly as
 * before), the standing session carries no photo use case (the combination
 * ladder may have dropped it), or the camera is not opening or open.
 */
object PhotoCaptureSessionPolicy {

    /**
     * The standing session as the acquire sees it — every fact read BEFORE
     * the acquire's own keep-alive ref lands.
     */
    data class LiveSession(
        /** A recording's exclusive hold on the camera. */
        val exclusiveSessionActive: Boolean,
        /** Whether the standing session carries a photo use case to hand out. */
        val photoUseCaseBound: Boolean,
        /**
         * The camera is pending, opening or open with no error — not closing,
         * closed or failed. The opening states count: a bind returns before
         * the camera opens, and a photo arriving in that window must not
         * rebuild under the capture the fresh session is still waiting to
         * start.
         */
        val cameraLive: Boolean,
        /** A photo, stream or recording already holds a keep-alive ref. */
        val keepAliveHeld: Boolean,
    )

    /** Whether the acquire must rebuild the session before handing out the photo use case. */
    fun acquireNeedsRebuild(session: LiveSession): Boolean =
        session.exclusiveSessionActive ||
            !session.photoUseCaseBound ||
            !session.cameraLive ||
            !session.keepAliveHeld

    /**
     * Whether the release must rebuild once this photo's ref is gone: only
     * the release that ends the span, after which no keep-alive ref remains
     * (the keep-alive lifecycle drops and the binding goes back to the
     * activity's, or the camera is unbound). [keepAliveRefCount] is the count
     * BEFORE the release.
     */
    fun releaseNeedsRebuild(keepAliveRefCount: Int): Boolean = keepAliveRefCount <= 1
}
