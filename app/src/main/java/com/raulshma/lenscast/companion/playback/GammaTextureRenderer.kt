package com.raulshma.lenscast.companion.playback

import android.content.Context
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.view.TextureView
import org.webrtc.EglBase
import org.webrtc.EglRenderer
import org.webrtc.GlRectDrawer
import org.webrtc.RendererCommon
import org.webrtc.VideoFrame
import org.webrtc.VideoSink

/**
 * The WHEP rung's render surface (issue #45): a [TextureView] backed by an
 * [EglRenderer] drawing straight into its [SurfaceTexture] — the shape the
 * upstream `TextureViewRenderer` has, which this WebRTC build does not ship
 * (only `SurfaceViewRenderer` is in the AAR).
 *
 * Why a TextureView at all: a `SurfaceView`'s surface is composited outside
 * the window's render layers, so no `RenderEffect` — the Android gamma
 * curve — can ever reach its pixels; a TextureView's content is drawn by
 * the view system and the effect applies. At the neutral gamma no effect
 * is set and the rung renders exactly as the SurfaceViewRenderer did
 * (modulo the EGL-to-texture hop every TextureView renderer pays).
 *
 * The first-frame beat the peer's watchdog watches arrives through a frame
 * listener at a tiny scale (its bitmap is throwaway — the listener exists
 * for the signal, and is removed on the first frame so no per-frame bitmap
 * conversion survives it).
 *
 * Lifecycle mirrors the SurfaceViewRenderer it replaces: [init] once per
 * instance (the peer guards re-init by identity), EGL surface created when
 * the SurfaceTexture arrives (either order), [release] at dispose.
 */
class GammaTextureRenderer(context: Context) :
    TextureView(context),
    VideoSink,
    TextureView.SurfaceTextureListener {

    private val eglRenderer = EglRenderer(TAG)
    private val lock = Any()

    @Volatile
    private var events: RendererCommon.RendererEvents? = null

    private var initialized = false
    private var surfaceTexture: SurfaceTexture? = null
    private var eglSurfaceCreated = false
    private var firstFrameReported = false
    private var lastWidth = -1
    private var lastHeight = -1

    // This WebRTC build's FrameListener is bitmap-only (no frame metadata):
    // the bitmap's size is the resolution report and its arrival the
    // first-frame beat. The listener is removed on that first beat so no
    // later frame pays a bitmap conversion.
    private val frameListener = object : EglRenderer.FrameListener {
        override fun onFrame(output: Bitmap) {
            if (output.width != lastWidth || output.height != lastHeight) {
                lastWidth = output.width
                lastHeight = output.height
                events?.onFrameResolutionChanged(output.width, output.height, 0)
            }
            if (!firstFrameReported) {
                firstFrameReported = true
                events?.onFirstFrameRendered()
                runCatching { eglRenderer.removeFrameListener(this) }
            }
        }
    }

    init {
        surfaceTextureListener = this
    }

    /**
     * Starts the EGL context (once) and binds [events]. Mirrors
     * `SurfaceViewRenderer.init`: a second call on the same instance is a
     * no-op (the peer's identity guard should already prevent it).
     */
    fun init(eglContext: EglBase.Context, events: RendererCommon.RendererEvents) {
        synchronized(lock) {
            if (initialized) return
            initialized = true
            this.events = events
        }
        // The upstream default attributes, exactly as SurfaceViewRenderer
        // passes them (CONFIG_PLAIN carries the ES2 renderable-type bit;
        // a hand-spelled attribute list without it silently creates an
        // ES1 context — no frames, and a native crash in EglRenderer's
        // release runnable, both observed on device).
        eglRenderer.init(eglContext, EglBase.CONFIG_PLAIN, GlRectDrawer(), false)
        runCatching { eglRenderer.addFrameListener(frameListener, FIRST_FRAME_LISTENER_SCALE) }
        createEglSurfaceIfReady()
    }

    /** [VideoSink]: frames render through the EglRenderer into the SurfaceTexture. */
    override fun onFrame(frame: VideoFrame) {
        eglRenderer.onFrame(frame)
    }

    /** Releases the EGL renderer; the caller owns this lifecycle (the stage's dispose). */
    fun release() {
        // Flags first: the TextureView may report its surface destroyed
        // AFTER this call (AndroidView teardown order), and that callback
        // must then find nothing left to release (see the ownership guard
        // in onSurfaceTextureDestroyed).
        synchronized(lock) {
            initialized = false
            eglSurfaceCreated = false
            firstFrameReported = false
            events = null
        }
        runCatching { eglRenderer.removeFrameListener(frameListener) }
        runCatching { eglRenderer.release() }
    }

    private fun createEglSurfaceIfReady() {
        val texture: SurfaceTexture?
        synchronized(lock) {
            if (!initialized || eglSurfaceCreated) return
            texture = surfaceTexture ?: return
            eglSurfaceCreated = true
        }
        runCatching { eglRenderer.createEglSurface(texture) }
    }

    // TextureView.SurfaceTextureListener — the EGL surface follows the texture.

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        synchronized(lock) { surfaceTexture = surface }
        createEglSurfaceIfReady()
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) = Unit

    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        // Release the EGL surface we own, upstream-style — with a NON-NULL
        // completion runnable: this build's releaseEglSurface(Runnable)
        // runs the callback unconditionally on the EglThread, so the null
        // this class originally passed NPE'd there (FATAL EXCEPTION:
        // EglThread on device). The ownership guard keeps the call single:
        // release() clearing the flags first (dispose order) makes this a
        // no-op, and this callback winning makes release()'s own teardown
        // the EglRenderer's already-released path. A recreated texture
        // re-creates the surface via createEglSurfaceIfReady.
        val shouldRelease = synchronized(lock) {
            val created = initialized && eglSurfaceCreated
            surfaceTexture = null
            eglSurfaceCreated = false
            created
        }
        if (shouldRelease) runCatching { eglRenderer.releaseEglSurface(NO_OP_RUNNABLE) }
        return true
    }

    @Volatile
    var displayedFrames = 0
        private set

    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {
        displayedFrames++
    }

    private companion object {
        const val TAG = "GammaTextureRenderer"

        /** Bitmap scale for the throwaway first-frame listener (see the class KDoc). */
        const val FIRST_FRAME_LISTENER_SCALE = 0.01f

        /** The releaseEglSurface completion callback — must never be null (see onSurfaceTextureDestroyed). */
        val NO_OP_RUNNABLE = Runnable { }
    }
}
