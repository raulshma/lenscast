package com.raulshma.lenscast.camera

import android.os.Looper
import android.util.Range
import androidx.camera.core.CameraState as CameraXCameraState
import androidx.camera.core.Preview
import androidx.camera.core.SessionConfig
import androidx.camera.core.UseCase
import androidx.camera.view.PreviewView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.LifecycleOwner
import com.raulshma.lenscast.camera.model.CameraErrorPolicy
import com.raulshma.lenscast.camera.model.CameraSettings
import com.raulshma.lenscast.camera.model.CameraState
import com.raulshma.lenscast.camera.model.CaptureSupport
import com.raulshma.lenscast.camera.model.NightVisionMode
import com.raulshma.lenscast.camera.model.SessionDemand
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Lifecycle and bind-time session tests for [CameraService]:
 * - [CameraService.onActivityResume] recovery from [CameraErrorPolicy.Verdict.POLICY_DENIED]
 *   across cleared preview demand, keep-alive demand, and active preview demand, while
 *   leaving [CameraErrorPolicy.Verdict.REBOOT_REQUIRED] standing.
 * - Frame-rate changes in [CameraService.applySettings] rebinding through
 *   [SessionConfig] with the folded fps range, and fallback to the legacy vararg
 *   `bindToLifecycle` when all `SessionConfig` attempts throw.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = CameraServiceTestApplication::class)
class CameraServiceLifecycleTest {

    private val fixture = CameraServiceFixture()

    @Before
    fun setUp() {
        fixture.install()
        fixture.plantStandardProvider()
        fixture.service.setLifecycleOwner(mockk<LifecycleOwner>(relaxed = true))
    }

    private fun setCameraState(state: CameraState) {
        fixture.service._cameraState.value = state
    }

    private fun setErrorRebindAttempts(attempts: Int) {
        fixture.service.errorRebindAttempts.set(attempts)
    }

    private fun errorRebindAttempts(): Int =
        fixture.service.errorRebindAttempts.get()

    private fun setSessionDemand(demand: SessionDemand) {
        fixture.service.sessionDemand = demand
    }

    private fun bindForegroundPreview(): LifecycleRegistry {
        val owner = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry(this)
        }
        owner.lifecycle.currentState = Lifecycle.State.RESUMED
        fixture.service.setLifecycleOwner(owner)
        fixture.service.onActivityResume()
        fixture.service.startPreview(mockk<PreviewView>(relaxed = true))
        fixture.cameraState.value = CameraXCameraState.create(CameraXCameraState.Type.OPEN)
        return owner.lifecycle
    }

    @Test
    fun `open preview transfers to streaming without a stop even when activity is destroyed`() {
        val activity = bindForegroundPreview()
        val camera = fixture.binding.boundOwner.lifecycle
        val events = mutableListOf<Lifecycle.Event>()
        camera.addObserver(LifecycleEventObserver { _, event -> events.add(event) })
        fixture.service.acquireKeepAlive()
        assertTrue(fixture.service.retainPreviewForStream())
        activity.currentState = Lifecycle.State.DESTROYED
        fixture.service.onActivityStop()
        assertEquals(Lifecycle.State.STARTED, camera.currentState)
        assertTrue(Lifecycle.Event.ON_STOP !in events)
        fixture.service.releaseKeepAlive()
        assertEquals(Lifecycle.State.CREATED, camera.currentState)
        assertEquals(1, events.count { it == Lifecycle.Event.ON_STOP })
    }

    private fun stopStreamingPreview() {
        bindForegroundPreview()
        fixture.service.acquireKeepAlive()
        assertTrue(fixture.service.retainPreviewForStream())
        fixture.service.onActivityStop()
    }

    @Test
    fun `resuming the same streaming preview twice keeps the camera bound`() {
        stopStreamingPreview()
        val owner = fixture.binding.boundOwner
        val unbinds = fixture.binding.unbindCalls
        val preview = fixture.binding.binds.last().filterIsInstance<Preview>().single()
        val provider = requireNotNull(fixture.service.sessionDemand.currentPreviewView).surfaceProvider
        assertNull(preview.surfaceProvider)
        fixture.service.onActivityResume()
        assertSame(provider, preview.surfaceProvider)
        fixture.service.onActivityStop()
        assertNull(preview.surfaceProvider)
        fixture.service.onActivityResume()
        assertSame(provider, preview.surfaceProvider)
        assertSame(owner, fixture.binding.boundOwner)
        assertEquals(unbinds, fixture.binding.unbindCalls)
    }

    @Test
    fun `disposing the view in background preserves the stream across activity recreation`() {
        stopStreamingPreview()
        val unbinds = fixture.binding.unbindCalls
        val preview = fixture.binding.binds.last().filterIsInstance<Preview>().single()
        fixture.service.stopPreview()
        assertNull(fixture.service.sessionDemand.currentPreviewView)
        assertFalse(fixture.service.sessionDemand.previewRequested)
        fixture.service.setLifecycleOwner(mockk<LifecycleOwner>(relaxed = true))
        fixture.service.onActivityResume()
        assertNull(preview.surfaceProvider)
        val init = CoroutineScope(Dispatchers.Main).async { fixture.service.initialize(allowPreviewReuse = true) }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(init.isCompleted)
        runBlocking { init.await().getOrThrow() }
        val replacement = mockk<PreviewView>(relaxed = true)
        fixture.service.startPreview(replacement)
        assertSame(replacement.surfaceProvider, preview.surfaceProvider)
        assertEquals(unbinds, fixture.binding.unbindCalls)
    }

    @Test
    fun `a replacement view supplied before resume stays detached until foreground`() {
        stopStreamingPreview()
        val unbinds = fixture.binding.unbindCalls
        val preview = fixture.binding.binds.last().filterIsInstance<Preview>().single()
        fixture.service.stopPreview()
        val replacement = mockk<PreviewView>(relaxed = true)
        fixture.service.startPreview(replacement)
        assertNull(preview.surfaceProvider)
        fixture.service.onActivityResume()
        assertSame(replacement.surfaceProvider, preview.surfaceProvider)
        assertEquals(unbinds, fixture.binding.unbindCalls)
    }

    @Test
    fun `releasing the stream after disposal requires a new preview bind`() {
        stopStreamingPreview()
        fixture.service.stopPreview()
        val unbinds = fixture.binding.unbindCalls
        fixture.service.releaseKeepAlive()
        fixture.service.onActivityResume()
        fixture.service.startPreview(mockk<PreviewView>(relaxed = true))
        assertTrue(fixture.binding.unbindCalls > unbinds)
    }

    @Test
    fun `resume rebuilds a streaming preview after activity replacement`() {
        stopStreamingPreview()
        val unbinds = fixture.binding.unbindCalls
        fixture.service.setLifecycleOwner(mockk<LifecycleOwner>(relaxed = true))
        fixture.service.onActivityResume()
        assertTrue(fixture.binding.unbindCalls > unbinds)
    }

    @Test
    fun `exclusive use while stopped invalidates preview reuse`() {
        stopStreamingPreview()
        val unbinds = fixture.binding.unbindCalls
        fixture.service.beginExclusiveSession()
        fixture.service.onActivityResume()
        assertEquals(unbinds, fixture.binding.unbindCalls)
        fixture.service.endExclusiveSession()
        fixture.service.onActivityResume()
        assertTrue(fixture.binding.unbindCalls > unbinds)
    }

    @Test
    fun `resume rebuilds a closing streaming camera`() {
        stopStreamingPreview()
        val unbinds = fixture.binding.unbindCalls
        fixture.cameraState.value = CameraXCameraState.create(CameraXCameraState.Type.CLOSING)
        fixture.service.onActivityResume()
        assertTrue(fixture.binding.unbindCalls > unbinds)
    }

    @Test
    fun `a preview without a stream follows activity stop and cannot be retained while stopped`() {
        val activity = bindForegroundPreview()
        activity.currentState = Lifecycle.State.CREATED
        fixture.service.acquireKeepAlive()
        assertFalse(fixture.service.retainPreviewForStream())
        assertEquals(Lifecycle.State.CREATED, fixture.binding.boundOwner.lifecycle.currentState)
    }

    @Test
    fun `replacing the activity invalidates the old preview and rebind removes its observer`() {
        val previous = bindForegroundPreview()
        val camera = fixture.binding.boundOwner.lifecycle
        fixture.service.setLifecycleOwner(mockk<LifecycleOwner>(relaxed = true))
        fixture.service.acquireKeepAlive()
        assertFalse(fixture.service.retainPreviewForStream())
        assertTrue(fixture.service.rebindUseCases())
        assertEquals(0, previous.observerCount)
        assertEquals(Lifecycle.State.DESTROYED, camera.currentState)
        assertEquals(Lifecycle.State.STARTED, fixture.binding.boundOwner.lifecycle.currentState)
    }

    @Test
    fun `a preview with another keep alive holder cannot switch owners`() {
        bindForegroundPreview()
        fixture.service.acquireKeepAlive()
        fixture.service.acquireKeepAlive()
        assertFalse(fixture.service.retainPreviewForStream())
    }

    @Test
    fun `a closing preview requires a fresh bind`() {
        bindForegroundPreview()
        fixture.cameraState.value = CameraXCameraState.create(CameraXCameraState.Type.CLOSING)
        fixture.service.acquireKeepAlive()
        assertFalse(fixture.service.retainPreviewForStream())
    }

    @Test
    fun `onActivityResume clears POLICY_DENIED and resets attempts when no demand is active`() {
        setErrorRebindAttempts(2)
        setCameraState(
            CameraState.Error(
                "Camera disabled by policy (while-in-use denial)",
                CameraErrorPolicy.Verdict.POLICY_DENIED,
            ),
        )

        fixture.service.onActivityResume()

        assertEquals(CameraState.Ready, fixture.service.cameraState.value)
        assertEquals(0, errorRebindAttempts())
        assertTrue(fixture.binds.isEmpty())
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun `onActivityResume rebinds keep-alive session on POLICY_DENIED when preview is not requested`() {
        fixture.service.acquireKeepAlive()
        setErrorRebindAttempts(1)
        setCameraState(
            CameraState.Error(
                "Camera disabled by policy (while-in-use denial)",
                CameraErrorPolicy.Verdict.POLICY_DENIED,
            ),
        )

        fixture.service.onActivityResume()

        assertEquals(1, fixture.binds.size)
        assertEquals(CameraState.Ready, fixture.service.cameraState.value)
        assertEquals(0, errorRebindAttempts())
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun `onActivityResume rebinds preview on POLICY_DENIED when preview is requested`() {
        setSessionDemand(SessionDemand(previewRequested = true, isActivityForeground = false))
        setErrorRebindAttempts(3)
        setCameraState(
            CameraState.Error(
                "Camera disabled by policy (while-in-use denial)",
                CameraErrorPolicy.Verdict.POLICY_DENIED,
            ),
        )

        fixture.service.onActivityResume()

        assertEquals(1, fixture.binds.size)
        assertEquals(CameraState.Ready, fixture.service.cameraState.value)
        assertEquals(0, errorRebindAttempts())
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun `onActivityResume does not clear REBOOT_REQUIRED error`() {
        val fatal = CameraState.Error(
            CameraService.CAMERA_FATAL_MESSAGE,
            CameraErrorPolicy.Verdict.REBOOT_REQUIRED,
        )
        setCameraState(fatal)

        fixture.service.onActivityResume()

        assertEquals(fatal, fixture.service.cameraState.value)
        assertTrue(fixture.binds.isEmpty())
    }

    private fun applyOffMain(settings: CameraSettings) {
        val done = CompletableDeferred<Unit>()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                fixture.service.applySettings(settings)
                done.complete(Unit)
            } catch (t: Throwable) {
                done.completeExceptionally(t)
            }
        }
        val looper = shadowOf(Looper.getMainLooper())
        while (!done.isCompleted) {
            looper.idle()
            Thread.sleep(5)
        }
        runBlocking { done.await() }
    }

    @Test
    fun `applySettings changing frameRate rebinds via SessionConfig with folded fps range`() {
        fixture.service.acquireKeepAlive()
        fixture.setCaptureSupport(
            CaptureSupport(
                targetFpsRanges = setOf(
                    CaptureSupport.FpsRange(30, 30),
                    CaptureSupport.FpsRange(30, 60),
                ),
            ),
        )

        // Seed initial bound settings at 24 fps without triggering a rebind (24 == default).
        applyOffMain(CameraSettings(frameRate = 24))
        assertTrue(fixture.sessionConfigs.isEmpty())

        // Changing to 60 fps triggers a rebind using SessionConfig with the folded [30, 60] range.
        applyOffMain(CameraSettings(frameRate = 60))

        assertEquals(1, fixture.sessionConfigs.size)
        assertEquals(Range(30, 60), fixture.sessionConfigs.single().frameRateRange)
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun `the legacy vararg bind lands when SessionConfig binds throw`() {
        fixture.binding.refuseSessionFpsBinds = true

        fixture.service.acquireKeepAlive()
        val bound = fixture.service.rebindUseCases()

        assertTrue(bound)
        assertEquals(CameraState.Ready, fixture.service.cameraState.value)
        assertEquals(1, fixture.binds.size)
        assertTrue(fixture.sessionConfigs.isEmpty())
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun `startPreview under an exclusive session records the view and binds nothing`() {
        // The deliberate change: re-entering the camera screen mid-recording
        // records preview demand but must not run a standard bind (whose
        // unbindAll would drop the recording's VideoCapture). The viewfinder
        // stays dark until the recording's owed rebind attaches it.
        val view = mockk<PreviewView>(relaxed = true)
        fixture.service.beginExclusiveSession()

        fixture.service.startPreview(view)
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(0, fixture.binding.bindAttempts)
        assertEquals(0, fixture.binding.unbindCalls)
        assertTrue(fixture.service.sessionDemand.previewRequested)
        assertSame(view, fixture.service.sessionDemand.currentPreviewView)

        // Once the exclusive session ends, the owed rebind binds with the
        // recorded demand and view.
        fixture.service.endExclusiveSession()
        fixture.service.unbindRecording()
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(fixture.binding.bindAttempts >= 1)
        assertTrue(fixture.binds.any { bind -> bind.any { it is androidx.camera.core.Preview } })
    }

    @Test
    fun `startPreview ignores stale pre-bind POLICY_DENIED replay but publishes fresh denial`() {
        val staleError = CameraXCameraState.create(
            CameraXCameraState.Type.CLOSED,
            CameraXCameraState.StateError.create(CameraXCameraState.ERROR_CAMERA_DISABLED),
        )
        fixture.cameraState.value = staleError

        fixture.service.startPreview(mockk<PreviewView>(relaxed = true))
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals(CameraState.Ready, fixture.service.cameraState.value)

        val freshError = CameraXCameraState.create(
            CameraXCameraState.Type.CLOSED,
            CameraXCameraState.StateError.create(CameraXCameraState.ERROR_CAMERA_DISABLED),
        )
        fixture.cameraState.value = freshError
        shadowOf(Looper.getMainLooper()).idle()

        val state = fixture.service.cameraState.value
        assertTrue(state is CameraState.Error)
        assertEquals(CameraErrorPolicy.Verdict.POLICY_DENIED, (state as CameraState.Error).recovery)
    }

    @Test
    fun `rebindUseCases re-enumerates and binds available camera when selected lens disappears`() {
        val provider = fixture.service.cameraProvider!!
        val remainingInfo = mockk<androidx.camera.core.CameraInfo>(relaxed = true)
        every { remainingInfo.lensFacing } returns androidx.camera.core.CameraSelector.LENS_FACING_BACK
        every { provider.availableCameraInfos } returns listOf(remainingInfo)

        // The first bind reports the stale-selector miss; after the
        // executor re-enumerates the lenses, the retry bind lands.
        fixture.binding.failNextBinds(IllegalArgumentException("No available camera can be found"))

        fixture.service.acquireKeepAlive()
        val bound = fixture.service.rebindUseCases()

        assertTrue(bound)
        assertEquals(CameraState.Ready, fixture.service.cameraState.value)
        assertTrue(fixture.binding.bindAttempts >= 2)
    }

    @Test
    fun `applySettings rebinds SessionConfig when nightVisionMode toggles off at 60 fps`() {
        fixture.service.acquireKeepAlive()
        fixture.setCaptureSupport(
            CaptureSupport(
                targetFpsRanges = setOf(
                    CaptureSupport.FpsRange(15, 15),
                    CaptureSupport.FpsRange(30, 30),
                    CaptureSupport.FpsRange(30, 60),
                ),
            ),
        )

        // Bind initially with NightVisionMode.ON at 60 fps → SessionConfig baked to [15, 15].
        applyOffMain(CameraSettings(frameRate = 60, nightVisionMode = NightVisionMode.ON))
        assertEquals(1, fixture.sessionConfigs.size)
        assertEquals(Range(15, 15), fixture.sessionConfigs.last().frameRateRange)

        // Turning NightVisionMode.OFF keeps frameRate=60, so SessionConfig must rebind to [30, 60].
        applyOffMain(CameraSettings(frameRate = 60, nightVisionMode = NightVisionMode.OFF))
        assertEquals(2, fixture.sessionConfigs.size)
        assertEquals(Range(30, 60), fixture.sessionConfigs.last().frameRateRange)
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun `applySettings skips SessionConfig rebind when nightVisionMode flip keeps the same fps range`() {
        fixture.service.acquireKeepAlive()
        fixture.setCaptureSupport(
            CaptureSupport(
                targetFpsRanges = setOf(
                    CaptureSupport.FpsRange(15, 15),
                    CaptureSupport.FpsRange(30, 30),
                ),
            ),
        )

        applyOffMain(CameraSettings(frameRate = 15, nightVisionMode = NightVisionMode.ON))
        assertEquals(1, fixture.sessionConfigs.size)
        assertEquals(Range(15, 15), fixture.sessionConfigs.last().frameRateRange)

        // At 15 fps, OFF also resolves to [15, 15] — no redundant SessionConfig rebind needed.
        applyOffMain(CameraSettings(frameRate = 15, nightVisionMode = NightVisionMode.OFF))
        assertEquals(1, fixture.sessionConfigs.size)
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test
    fun `the legacy fallback keeps ImageCapture when SessionConfig rejects the full set`() {
        fixture.binding.refuseSessionFpsBinds = true

        fixture.service.acquireKeepAlive()
        applyOffMain(CameraSettings(frameRate = 60))

        // Must keep all bound use cases via legacy vararg bind instead of dropping ImageCapture,
        // and boundFpsRange must stay null since SessionConfig did not succeed.
        assertEquals(1, fixture.binds.size)
        assertTrue(fixture.binds.single().any { it is androidx.camera.core.ImageCapture })
        assertTrue(fixture.sessionConfigs.isEmpty())
        assertEquals(null, fixture.service.boundFpsRange)
        shadowOf(Looper.getMainLooper()).idle()
    }
}
