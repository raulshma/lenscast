package com.raulshma.lenscast.camera

import android.annotation.SuppressLint
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Surface
import androidx.camera.core.CameraEffect
import androidx.camera.core.ProcessingException
import androidx.camera.core.SurfaceOutput
import androidx.camera.core.SurfaceProcessor
import androidx.camera.core.SurfaceRequest
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit

/**
 * The recording/preview twin of the shared skin-smoothing effect
 * (issue #49): a CameraX [CameraEffect] over preview + video-capture
 * targets, rendered by a small OpenGL ES 2.0 [SurfaceProcessor] on its own
 * thread. The shader is the GPUPixel shape in GLSL — a 3×3 box blur blended
 * back by strength × local-edge weight (the CPU engine's EDGE_RANGE, in
 * normalized luma) — so recordings (which never pass through
 * StreamingManager.pushFrame) get the same feed as live streams and photos
 * ([SkinSmoothingEngine] / `smoothBitmap`). ImageAnalysis is not a target:
 * motion/ML keep the original frames.
 *
 * Zero strength is a bind-level bypass: the camera service only supplies
 * this effect while the setting is above zero, so the default pipeline is
 * CameraX's own, untouched. During recording a change to zero disables
 * the mix immediately and drops the processor at the next safe bind.
 *
 * Transform: TRANSFORMATION_PASSTHROUGH — the input SurfaceTexture's
 * matrix is applied in-shader per sample and no output transform contract
 * is owed. Any GL/bind failure throws [ProcessingException] from
 * [onInputSurface] and the binding layer retries the same rung without
 * the effect: capture is preserved, smoothing reports unavailable.
 */
class SkinSmoothingSurfaceProcessor(
    private val strengthProvider: () -> Float,
) : SurfaceProcessor {

    private val glThread = HandlerThread("skin-smoothing-gl").apply { start() }
    private val glHandler = Handler(glThread.looper)

    /**
     * The CameraEffect callback executor. Deliberately NOT the GL thread:
     * CameraX dispatches onInputSurface/onOutputSurface on the effect
     * executor, and output.getSurface can block ~3 s waiting for its
     * producer (measured on a POCO F1) — on the GL thread that starved
     * the input setup past its latch every bind. A cached pool also keeps
     * a blocking output fetch from queueing the input callback behind it.
     * All GL work itself still marshals onto [glHandler].
     */
    val executor: Executor = java.util.concurrent.Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "skin-effect-callback")
    }

    // ── GL-thread-confined state ──
    private var eglDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext = EGL14.EGL_NO_CONTEXT
    private var program = 0
    private var textureId = 0
    private var inputTexture: SurfaceTexture? = null
    private var inputSurface: Surface? = null
    private var inputWidth = 1
    private var inputHeight = 1
    private val texMatrix = FloatArray(16)
    private val outputs = LinkedHashMap<SurfaceOutput, OutputEntry>()

    private class OutputEntry(
        val surface: Surface,
        val eglSurface: android.opengl.EGLSurface,
        val width: Int,
        val height: Int,
    )

    override fun onInputSurface(request: SurfaceRequest) {
        val latch = java.util.concurrent.CountDownLatch(1)
        var failure: Throwable? = null
        glHandler.post {
            failure = runCatching { setupInput(request) }.exceptionOrNull()
            latch.countDown()
        }
        val ready = try {
            latch.await(3, TimeUnit.SECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
        if (!ready || failure != null) {
            Log.w(TAG, "Skin smoothing GL setup failed; recording without effect: ${failure?.message}")
            throw ProcessingException()
        }
    }

    override fun onOutputSurface(output: SurfaceOutput) {
        // getSurface may block waiting for the producer — never on the GL
        // thread (measured: it starved the input setup past its latch on
        // a POCO F1). Fetch here, create the EGL surface on the GL thread.
        val surface = runCatching {
            output.getSurface(executor) { event ->
                if (event.eventCode == SurfaceOutput.Event.EVENT_REQUEST_CLOSE) {
                    glHandler.post { removeOutput(event.surfaceOutput) }
                }
            }
        }.onFailure { Log.w(TAG, "Skin smoothing output surface fetch failed: ${it.message}") }
            .getOrNull() ?: return
        glHandler.post {
            runCatching { setupOutput(output, surface) }
                .onFailure { Log.w(TAG, "Skin smoothing output setup failed: ${it.message}") }
        }
    }

    private fun setupInput(request: SurfaceRequest) {
        ensureGl()
        teardownInputLocked()
        val resolution = request.resolution
        inputWidth = resolution.width.coerceAtLeast(1)
        inputHeight = resolution.height.coerceAtLeast(1)
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        textureId = ids[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
        GLES20.glTexParameterf(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR.toFloat())
        GLES20.glTexParameterf(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR.toFloat())
        GLES20.glTexParameterf(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE.toFloat())
        GLES20.glTexParameterf(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE.toFloat())
        val surfaceTexture = SurfaceTexture(textureId)
        surfaceTexture.setDefaultBufferSize(inputWidth, inputHeight)
        surfaceTexture.setOnFrameAvailableListener({ texture ->
            if (texture === inputTexture) drawFrame()
        }, glHandler)
        val surface = Surface(surfaceTexture)
        inputTexture = surfaceTexture
        inputSurface = surface
        request.provideSurface(surface, executor) { result ->
            glHandler.post {
                if (inputSurface === surface) teardownInputLocked()
            }
            if (result.resultCode != SurfaceRequest.Result.RESULT_SURFACE_USED_SUCCESSFULLY) {
                Log.w(TAG, "Skin smoothing input surface not used (code ${result.resultCode})")
            }
        }
    }

    private fun setupOutput(output: SurfaceOutput, surface: Surface) {
        ensureGl()
        val attribList = intArrayOf(EGL14.EGL_NONE)
        val eglSurface = EGL14.eglCreateWindowSurface(
            eglDisplay, eglConfigRef, surface, attribList, 0,
        )
        checkError("eglCreateWindowSurface")
        outputs[output] = OutputEntry(surface, eglSurface, output.size.width.coerceAtLeast(1), output.size.height.coerceAtLeast(1))
    }

    // The chosen EGL config, retained from ensureGl.
    private var eglConfigRef: android.opengl.EGLConfig? = null

    private fun removeOutput(output: SurfaceOutput) {
        val entry = outputs.remove(output) ?: return
        runCatching { EGL14.eglDestroySurface(eglDisplay, entry.eglSurface) }
        runCatching { output.close() }
    }

    private fun teardownInputLocked() {
        runCatching { inputSurface?.release() }
        runCatching { inputTexture?.release() }
        inputSurface = null
        inputTexture = null
        if (textureId != 0) {
            GLES20.glDeleteTextures(1, intArrayOf(textureId), 0)
            textureId = 0
        }
    }

    private fun drawFrame() {
        // The frame-available listener rides this thread: a throw here
        // kills it silently and starves every output forever. Never throw.
        try {
            drawFrameGuarded()
        } catch (e: Exception) {
            Log.w(TAG, "Skin smoothing draw failed (frame dropped): ${e.message}")
        }
    }

    private fun drawFrameGuarded() {
        val surfaceTexture = inputTexture ?: return
        if (program == 0) return
        try {
            surfaceTexture.updateTexImage()
            surfaceTexture.getTransformMatrix(texMatrix)
        } catch (e: Exception) {
            Log.w(TAG, "Skin smoothing frame fetch failed: ${e.message}")
            return
        }
        val strength = strengthProvider().coerceIn(0f, 1f)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
        GLES20.glUniform1f(uniformStrength, strength)
        GLES20.glUniform1f(uniformRadius, 1f + strength * 5f)
        GLES20.glUniform2f(uniformTexel, 1f / inputWidth, 1f / inputHeight)
        GLES20.glUniformMatrix4fv(uniformTexMatrix, 1, false, texMatrix, 0)
        VERTEX_BUFFER.position(0)
        UV_BUFFER.position(0)
        GLES20.glVertexAttribPointer(attribPosition, 2, GLES20.GL_FLOAT, false, 0, VERTEX_BUFFER)
        GLES20.glVertexAttribPointer(attribUv, 2, GLES20.GL_FLOAT, false, 0, UV_BUFFER)
        GLES20.glEnableVertexAttribArray(attribPosition)
        GLES20.glEnableVertexAttribArray(attribUv)
        for ((_, entry) in outputs) {
            if (!EGL14.eglMakeCurrent(eglDisplay, entry.eglSurface, entry.eglSurface, eglContext)) {
                Log.w(TAG, "Skin smoothing makeCurrent failed")
                continue
            }
            GLES20.glViewport(0, 0, entry.width, entry.height)
            GLES20.glClearColor(0f, 0f, 0f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            // Preserve the camera clock for video/audio synchronization.
            android.opengl.EGLExt.eglPresentationTimeANDROID(eglDisplay, entry.eglSurface, surfaceTexture.timestamp)
            EGL14.eglSwapBuffers(eglDisplay, entry.eglSurface)
        }
        GLES20.glDisableVertexAttribArray(attribPosition)
        GLES20.glDisableVertexAttribArray(attribUv)
    }

    private fun ensureGl() {
        if (eglContext != EGL14.EGL_NO_CONTEXT) return
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        check(eglDisplay != EGL14.EGL_NO_DISPLAY) { "no EGL display" }
        val version = IntArray(2)
        check(EGL14.eglInitialize(eglDisplay, version, 0, version, 1)) { "eglInitialize failed" }
        val configs = arrayOfNulls<android.opengl.EGLConfig>(1)
        val numConfigs = IntArray(1)
        val configAttribs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_NONE,
        )
        check(
            EGL14.eglChooseConfig(eglDisplay, configAttribs, 0, configs, 0, 1, numConfigs, 0) &&
                numConfigs[0] > 0,
        ) { "eglChooseConfig failed" }
        val config = configs[0] ?: error("eglChooseConfig returned no config")
        eglConfigRef = config
        val contextAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE)
        eglContext = EGL14.eglCreateContext(eglDisplay, eglConfigRef, EGL14.EGL_NO_CONTEXT, contextAttribs, 0)
        checkError("eglCreateContext")
        check(
            EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, eglContext),
        ) { "eglMakeCurrent failed" }
        buildProgram()
        checkError("program build")
    }

    private fun buildProgram() {
        fun compile(type: Int, source: String): Int {
            val shader = GLES20.glCreateShader(type)
            GLES20.glShaderSource(shader, source)
            GLES20.glCompileShader(shader)
            val status = IntArray(1)
            GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
            check(status[0] != 0) { "shader compile failed: ${GLES20.glGetShaderInfoLog(shader)}" }
            return shader
        }
        val vertex = compile(GLES20.GL_VERTEX_SHADER, VERTEX_SHADER)
        val fragment = compile(GLES20.GL_FRAGMENT_SHADER, FRAGMENT_SHADER)
        program = GLES20.glCreateProgram()
        GLES20.glAttachShader(program, vertex)
        GLES20.glAttachShader(program, fragment)
        GLES20.glLinkProgram(program)
        val linkStatus = IntArray(1)
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, linkStatus, 0)
        check(linkStatus[0] != 0) { "program link failed: ${GLES20.glGetProgramInfoLog(program)}" }
        GLES20.glDeleteShader(vertex)
        GLES20.glDeleteShader(fragment)
        GLES20.glUseProgram(program)
        attribPosition = GLES20.glGetAttribLocation(program, "aPosition")
        attribUv = GLES20.glGetAttribLocation(program, "aUv")
        uniformTexMatrix = GLES20.glGetUniformLocation(program, "uTexMatrix")
        uniformStrength = GLES20.glGetUniformLocation(program, "uStrength")
        GLES20.glUniform1i(GLES20.glGetUniformLocation(program, "uTex"), 0)
        uniformTexel = GLES20.glGetUniformLocation(program, "uTexel")
        uniformRadius = GLES20.glGetUniformLocation(program, "uRadius")
    }

    private var attribPosition = 0
    private var attribUv = 0
    private var uniformTexMatrix = 0
    private var uniformStrength = 0
    private var uniformTexel = 0
    private var uniformRadius = 0

    private fun checkError(what: String) {
        val error = EGL14.eglGetError()
        check(error == EGL14.EGL_SUCCESS) { "$what failed (EGL error $error)" }
    }

    companion object {
        private const val TAG = "SkinSmoothingEffect"

        private const val VERTEX_SHADER = """
            attribute vec2 aPosition;
            attribute vec2 aUv;
            varying vec2 vUv;
            void main() {
                vUv = aUv;
                gl_Position = vec4(aPosition, 0.0, 1.0);
            }
        """

        // The CPU engine's blend in GLSL: 3×3 box blur (radius scaled by
        // strength) mixed back by strength × edge weight, EDGE_RANGE/255.
        private const val FRAGMENT_SHADER = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            varying vec2 vUv;
            uniform samplerExternalOES uTex;
            uniform mat4 uTexMatrix;
            uniform float uStrength;
            uniform float uRadius;
            uniform vec2 uTexel;
            vec4 sampleAt(vec2 uv) {
                return texture2D(uTex, (uTexMatrix * vec4(uv, 0.0, 1.0)).xy);
            }
            void main() {
                vec2 o = uTexel * uRadius;
                vec4 center = sampleAt(vUv);
                vec4 blur = center;
                blur += sampleAt(vUv + vec2(o.x, 0.0));
                blur += sampleAt(vUv - vec2(o.x, 0.0));
                blur += sampleAt(vUv + vec2(0.0, o.y));
                blur += sampleAt(vUv - vec2(0.0, o.y));
                blur += sampleAt(vUv + o);
                blur += sampleAt(vUv - o);
                blur += sampleAt(vUv + vec2(o.x, -o.y));
                blur += sampleAt(vUv + vec2(-o.x, o.y));
                blur /= 9.0;
                float lumCenter = dot(center.rgb, vec3(0.299, 0.587, 0.114));
                float lumBlur = dot(blur.rgb, vec3(0.299, 0.587, 0.114));
                float weight = uStrength * clamp(1.0 - abs(lumCenter - lumBlur) / 0.376, 0.0, 1.0);
                gl_FragColor = mix(center, blur, weight);
            }
        """

        private fun directFloats(values: FloatArray): java.nio.FloatBuffer =
            java.nio.ByteBuffer.allocateDirect(values.size * 4)
                .order(java.nio.ByteOrder.nativeOrder())
                .asFloatBuffer()
                .apply { put(values); position(0) }

        // Direct native-order buffers: GLES20 rejects heap buffers here.
        private val VERTEX_BUFFER = directFloats(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
        private val UV_BUFFER = directFloats(floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f))
    }
}

/**
 * CameraService's smoothing state carrier (issue #49): the live strength
 * plus the one processor/effect pair. Constructor-held (rather than body
 * properties) so the service's default binding-factory lambda — a default
 * parameter, blind to body properties — can supply the effect while the
 * strength is above zero. The processor reads [percent] per frame, so a
 * slider move needs no rebind; binds at zero never see the effect at all.
 */
internal class SkinSmoothingControl {
    @Volatile var percent: Int = 0

    // Lazy: a service that never enables smoothing never spawns the GL
    // thread (and JVM tests over the fake binding never touch Android GL).
    val processor: SkinSmoothingSurfaceProcessor by lazy {
        SkinSmoothingSurfaceProcessor { percent / 100f }
    }
    val effect: SkinSmoothingCameraEffect by lazy { SkinSmoothingCameraEffect(processor) }
}

/** The CameraEffect binding the processor above into preview + video. */
@SuppressLint("RestrictedApi", "WrongConstant") // CameraEffect subclassing is the documented extension point; lint's group/constant checks predate cross-library effects.
internal class SkinSmoothingCameraEffect(processor: SkinSmoothingSurfaceProcessor) : CameraEffect(
    CameraEffect.PREVIEW or CameraEffect.VIDEO_CAPTURE,
    CameraEffect.TRANSFORMATION_PASSTHROUGH,
    CameraEffect.OUTPUT_OPTION_ONE_FOR_EACH_TARGET,
    processor.executor,
    processor,
    androidx.core.util.Consumer<Throwable> { error ->
        Log.w("SkinSmoothingEffect", "CameraEffect error (capture continues): ${error.message}")
    },
)
