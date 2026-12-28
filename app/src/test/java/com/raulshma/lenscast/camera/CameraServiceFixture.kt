package com.raulshma.lenscast.camera

import android.app.Application
import android.hardware.camera2.CaptureRequest
import android.util.Range
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.core.Camera
import androidx.camera.core.CameraControl
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraState
import androidx.camera.core.ExposureState
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.FocusMeteringResult
import androidx.camera.core.SessionConfig
import androidx.camera.core.UseCase
import androidx.camera.core.ZoomState
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.MutableLiveData
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import com.raulshma.lenscast.camera.model.CameraSettings
import com.raulshma.lenscast.camera.model.CaptureSupport
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.robolectric.RuntimeEnvironment

/** The plain application both CameraService Robolectric suites pin in @Config — see robolectric.properties. */
class CameraServiceTestApplication : Application()

/**
 * The test adapter for [CameraBinding] — the recording fake the bind
 * ladder runs over on the JVM. Records every successful bind (split by
 * shape: legacy vararg vs session-config) and every unbind, returns the
 * fixture's stand-in camera, and scripts failures: [failNextBinds] queues
 * one exception per upcoming attempt, [refuseSessionFpsBinds] refuses
 * every session-config bind (the legacy fallback's trigger),
 * [hasCamerasOverride] stands in for the provider's camera list, and
 * [onBind] runs inside a landed bind (the torch suite's hardware-reset
 * simulation). This fake replaces the suites' old stubbing of the real
 * provider's `bindToLifecycle` — the executor's only CameraX surface is
 * this interface, so the ladder's fallback order is asserted here
 * directly instead of through a provider mock's answer blocks.
 */
internal class RecordingCameraBinding(
    private val camera: Camera,
) : CameraBinding {

    /** Every successful bind's use-case list, in bind order. */
    val binds = ArrayList<List<UseCase>>()

    /** Every successful session-config bind, in bind order. */
    val sessionConfigs = ArrayList<SessionConfig>()

    lateinit var boundOwner: LifecycleOwner
        private set

    var bindAttempts = 0
        private set

    var unbindCalls = 0
        private set

    /** When true, every session-fps bind throws before landing. */
    var refuseSessionFpsBinds = false

    /** The camera-presence answer; null means cameras exist. */
    var hasCamerasOverride: (() -> Boolean)? = null

    /** Runs inside each landed bind, before it is recorded. */
    var onBind: (() -> Unit)? = null

    private val failures = ArrayDeque<Exception>()

    fun failNextBinds(vararg errors: Exception) {
        failures.addAll(errors)
    }

    override fun unbindAll() {
        unbindCalls++
    }

    override fun bind(owner: LifecycleOwner, useCases: List<UseCase>, sessionFps: Range<Int>?): Camera {
        bindAttempts++
        failures.removeFirstOrNull()?.let { throw it }
        if (sessionFps != null && refuseSessionFpsBinds) {
            throw IllegalArgumentException("SessionConfig frame rate rejected by mock HAL")
        }
        onBind?.invoke()
        boundOwner = owner
        binds += useCases
        if (sessionFps != null) {
            sessionConfigs += SessionConfig.Builder(useCases).setFrameRateRange(sessionFps).build()
        }
        return camera
    }

    override fun hasCameras(): Boolean = hasCamerasOverride?.invoke() ?: true
}

/**
 * The shared Robolectric stand-in for the [CameraService] suites (the
 * one-bundle, the read-back, the lifecycle, and the torch tests): a bound
 * camera with no flash unit, a recording [CaptureOptionsSubmitter] that
 * records every bundle, a recording [RecordingCameraBinding] the binds
 * run over, and direct internal seams for the state the suites plant
 * (`liveCamera`, `captureSupport`) — no reflective reach-ins.
 *
 * JVM-level limits, deliberately not papered over: the bound camera is a
 * mock standing in as `liveCamera`, and the capability lists
 * (`captureSupport`) are planted rather than read at a real bind — the
 * bind-time query itself is device-only code.
 */
internal class CameraServiceFixture {

    /** Every bundle handed to the device, in submit order. */
    val submitted = ArrayList<CaptureRequestOptions>()

    /** The future each submit handed back — completed by the failure-visibility tests. */
    val submitFutures = ArrayList<SettableFuture<Void?>>()

    /** Every center AF/AE metering the applies fired, in order (the force-focus reapply's record). */
    val meteringActions = ArrayList<FocusMeteringAction>()

    /** The bound camera's open-state LiveData — empty until a test publishes a state. */
    val cameraState = MutableLiveData<CameraState>()

    val cameraInfo = mockk<CameraInfo>(relaxed = true)
    val cameraControl = mockk<CameraControl>(relaxed = true)
    val camera = mockk<Camera>(relaxed = true)

    /** The recording bind surface every bind runs over. */
    val binding = RecordingCameraBinding(camera)

    /** Every successful bind's use-case list, in bind order — what the fake binding was handed. */
    val binds: List<List<UseCase>> get() = binding.binds

    /** Every session-config bind, in bind order. */
    val sessionConfigs: List<SessionConfig> get() = binding.sessionConfigs

    /** Runs inside the submit seam after a bundle is recorded — a concurrency test's parking spot. */
    val onSubmitInterceptors = ArrayList<(CaptureRequestOptions) -> Unit>()

    lateinit var service: CameraService
        private set

    fun install() {
        every { camera.cameraInfo } returns cameraInfo
        every { camera.cameraControl } returns cameraControl
        every { cameraInfo.hasFlashUnit() } returns false
        // CameraX types zoomState @NonNull: an empty LiveData is the "no
        // live zoom state yet" stand-in, so the zoom clamp falls open to the
        // persistence ceiling exactly as it does before the first state.
        every { cameraInfo.zoomState } returns MutableLiveData<ZoomState>()
        every { cameraInfo.cameraState } returns cameraState
        every { cameraInfo.exposureState } returns mockk<ExposureState>(relaxed = true).also { state ->
            every { state.exposureCompensationRange } returns Range(-12, 12)
            every { state.exposureCompensationIndex } returns 0
        }
        // The metering reapply leaves a record: which applies forced it and
        // which skipped it (FocusApplyPolicy's verdict, visible).
        every { cameraControl.startFocusAndMetering(any()) } answers {
            meteringActions += firstArg<FocusMeteringAction>()
            mockk<ListenableFuture<FocusMeteringResult>>(relaxed = true)
        }
        service = CameraService(
            RuntimeEnvironment.getApplication(),
            CaptureOptionsSubmitter { _, bundle ->
                submitted += bundle
                onSubmitInterceptors.forEach { it(bundle) }
                SettableFuture.create<Void?>().also { submitFutures += it }
            },
            bindingFactory = { _, _ -> binding },
        )
        setLiveCamera(camera)
    }

    /**
     * Plants the provider stand-in the service's non-bind paths read
     * (`availableCameraInfos` for the missing-lens check, enumeration, and
     * the pre-bind support query) and ties the fake binding's camera
     * presence to it. Binds themselves never touch this mock — they run
     * over [binding].
     */
    fun plantStandardProvider(): ProcessCameraProvider {
        val provider = mockk<ProcessCameraProvider>(relaxed = true)
        service.cameraProvider = provider
        binding.hasCamerasOverride = { provider.availableCameraInfos.isNotEmpty() }
        return provider
    }

    fun setLiveCamera(cam: Camera) {
        service.liveCamera = cam
    }

    fun setCaptureSupport(support: CaptureSupport) {
        service.captureSupport = support
    }

    fun apply(settings: CameraSettings) = runBlocking { service.applySettings(settings) }

    companion object {
        /** The Camera2 key NAME of [key] — bundle readers key on names. */
        fun keyName(key: CaptureRequest.Key<*>): String = key.name
    }
}
