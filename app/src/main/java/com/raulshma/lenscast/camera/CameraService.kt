package com.raulshma.lenscast.camera


import android.content.Context
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.util.Log
import android.util.Size
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.core.Camera
import androidx.camera.core.CameraControl
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceOrientedMeteringPointFactory
// Aliased: the model's own TorchState state machine is the published torch
// fact; this import stays for CameraX's torch-state constant.
import androidx.camera.core.TorchState as CameraXTorchState
import androidx.camera.core.CameraState as CameraXCameraState
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import android.hardware.camera2.CaptureRequest
import android.util.Range
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.core.UseCase
import androidx.camera.video.Recorder
import androidx.camera.video.VideoCapture
import com.raulshma.lenscast.camera.model.CameraApplyPlanPolicy
import com.raulshma.lenscast.camera.model.CameraErrorPolicy
import com.raulshma.lenscast.camera.model.CameraLensInfo
import com.raulshma.lenscast.camera.model.CameraSettings
import com.raulshma.lenscast.camera.model.CameraControlPlan
import com.raulshma.lenscast.camera.model.KelvinGainsPolicy
import com.raulshma.lenscast.camera.model.CameraResetResult
import com.raulshma.lenscast.camera.model.CameraState
import com.raulshma.lenscast.camera.model.BindChoreography
import com.raulshma.lenscast.camera.model.CaptureSupport
import com.raulshma.lenscast.camera.model.CaptureReadbackPolicy
import com.raulshma.lenscast.camera.model.CaptureReadbackTracker
import com.raulshma.lenscast.camera.model.CameraSessionArbiter
import com.raulshma.lenscast.camera.model.FocusApplyPolicy
import com.raulshma.lenscast.camera.model.FrameErrorPolicy
import com.raulshma.lenscast.camera.model.PhotoCapturePlan
import com.raulshma.lenscast.camera.model.PhotoCaptureSessionPolicy
import com.raulshma.lenscast.camera.model.OutputRotationPolicy
import com.raulshma.lenscast.camera.model.PhotoAspectRatio
import com.raulshma.lenscast.camera.model.SelectedLens
import com.raulshma.lenscast.camera.model.SessionDemand
import com.raulshma.lenscast.camera.model.StreamAspect
import com.raulshma.lenscast.camera.model.StreamTarget
import com.raulshma.lenscast.camera.model.TorchConvergencePolicy
import com.raulshma.lenscast.camera.model.TorchState
import com.raulshma.lenscast.camera.model.TorchStrengthPolicy
import com.raulshma.lenscast.camera.model.ControlsApplyPolicy
import com.raulshma.lenscast.core.FrameTimingProbe
import com.raulshma.lenscast.core.NeonRotation
import com.raulshma.lenscast.core.YuvConverter
import com.raulshma.lenscast.camera.model.WhiteBalance
import com.raulshma.lenscast.camera.model.HdrMode
import com.raulshma.lenscast.camera.model.NightVisionMode
import androidx.lifecycle.Observer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.max
import android.os.Build
import android.os.SystemClock
import com.google.common.util.concurrent.ListenableFuture
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit

@androidx.annotation.OptIn(androidx.camera.camera2.interop.ExperimentalCamera2Interop::class)
class CameraService internal constructor(
    private val context: Context,
    // The capture-request device write, injectable so the bundle a settings
    // apply submits is assertable on the JVM (see [CaptureOptionsSubmitter]).
    // This constructor is internal because the seam type is; the public
    // one below keeps every CameraService(context) call site unchanged.
    private val captureOptionsSubmitter: CaptureOptionsSubmitter,
    // Skin smoothing (issue #49) state + effect, a constructor-held control
    // so the default binding factory below can supply the effect while
    // the strength is above zero (default-parameter lambdas cannot read
    // body properties). See [SkinSmoothingControl].
    private val skinSmoothing: SkinSmoothingControl = SkinSmoothingControl(),
    // The CameraX bind surface, injectable so the bind ladder runs over a
    // recording fake on the JVM (see [CameraBinding]/[SessionBindExecutor])
    // instead of reflective reach-ins past this service. The factory also
    // takes the live selected-lens read: the production adapter binds the
    // lens selected at attempt time, as the inline ladder did per attempt.
    private val bindingFactory: (ProcessCameraProvider, () -> CameraSelector) -> CameraBinding =
        { provider, selector ->
            CameraXBinding(provider, selector) {
                if (skinSmoothing.percent > 0) skinSmoothing.effect else null
            }
        },
) {
    /** The production shape — the capture-request write rides CameraX. */
    constructor(context: Context) : this(context, DefaultCaptureOptionsSubmitter)

    private var outstandingPhotos = 0
    private var deferredEffectBind = false

    // Skin smoothing (issue #49) for preview + recordings: the shared
    // strength lands here from the Settings Applier (see [SkinSmoothingControl]
    // for why the state lives in a constructor-held control).
    fun setSkinSmoothingStrength(percent: Int) {
        val wasEnabled = skinSmoothing.percent > 0
        skinSmoothing.percent = percent.coerceIn(0, 100)
        if (wasEnabled == (skinSmoothing.percent > 0)) return
        // Only crossing zero changes the surface graph. The session arbiter
        // defers structural changes during an exclusive recording.
        controlsHandler.post {
            if (preview != null && liveCamera != null) {
                if (outstandingPhotos > 0) deferredEffectBind = true else rebindUseCases()
            }
        }
    }

    // CameraX binds to one owner for the lifetime of a session. A foreground
    // preview follows its activity until a stream takes over. Mirror the
    // current state (not each replayed event) so switching between two
    // started owners never delivers ON_STOP to the camera.
    private class PreviewLifecycle(owner: LifecycleOwner) : LifecycleOwner, LifecycleEventObserver {
        override val lifecycle = LifecycleRegistry(this)
        var source = owner
            private set

        init {
            lifecycle.currentState = owner.lifecycle.currentState
            owner.lifecycle.addObserver(this)
        }

        override fun onStateChanged(source: LifecycleOwner, event: Lifecycle.Event) {
            if (source === this.source) lifecycle.currentState = source.lifecycle.currentState
        }

        fun follow(owner: LifecycleOwner) {
            source.lifecycle.removeObserver(this)
            source = owner
            owner.lifecycle.addObserver(this)
        }

        fun dispose() {
            source.lifecycle.removeObserver(this)
            lifecycle.currentState = Lifecycle.State.DESTROYED
        }
    }

    private var previewLifecycle: PreviewLifecycle? = null

    // Main only. The bound Preview can accept another surface until session teardown.
    // A retained view belongs to its owner, but a released view can be replaced.
    private var surfaceDetachedForStream = false

    private fun clearPreviewLifecycle() {
        surfaceDetachedForStream = false
        previewLifecycle?.dispose()
        previewLifecycle = null
    }

    private class KeepAliveLifecycle : LifecycleOwner {
        private val registry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = registry
        private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

        init {
            runOnMainThread { registry.currentState = Lifecycle.State.CREATED }
        }

        fun activate() {
            runOnMainThread { registry.currentState = Lifecycle.State.STARTED }
        }

        fun deactivate() {
            runOnMainThread { registry.currentState = Lifecycle.State.CREATED }
        }

        private fun runOnMainThread(action: () -> Unit) {
            if (android.os.Looper.getMainLooper().isCurrentThread) {
                action()
            } else {
                mainHandler.post(action)
            }
        }
    }

    // Internal (not private) so JVM suites plant/read the provider stand-in
    // directly — the bind surface itself rides the injected [CameraBinding].
    internal var cameraProvider: ProcessCameraProvider? = null
    private var preview: Preview? = null
    private var imageCapture: ImageCapture? = null
    private var imageAnalysis: ImageAnalysis? = null

    /**
     * The camera of the LIVE session — the instance every control apply, remote
     * PTZ/torch flip, live-zoom read, and observation attach must reach. Set by
     * the session-bound effect on every successful bind — the normal bind and
     * the recording bind ([bindRecording]) alike, since a recording REPLACES
     * the session and a settings apply landing mid-recording must reach the
     * recording session's instance — and cleared by [clearBoundUseCases].
     * Without this seam, every settings apply landing mid-recording silently
     * targeted the closed session — manual ISO/exposure reset at recording
     * start and dashboard changes went dead until the next full rebind.
     */
    @Volatile
    internal var liveCamera: Camera? = null
    private var lifecycleOwner: LifecycleOwner? = null
    private var frameListener: ((ByteArray, Int, Int, Int) -> Unit)? = null
    private var timestampedFrameListener: ((ByteArray, Int, Int, Int, Long) -> Unit)? = null
    private var cameraRebindListener: (() -> Unit)? = null

    // Second frame consumer: the pro-tools analyzer (histogram / zebras /
    // peaking), registered while the camera screen shows the preview. Rides
    // the same tightly-packed NV21 frames as the streaming frame listener.
    @Volatile
    private var proToolsFrameListener: ((ByteArray, Int, Int, Int) -> Unit)? = null

    /**
     * The photo-capture build request (JPEG quality, capture mode, RAW
     * toggle) — applied by the Settings Applier and folded to the device's
     * live RAW capability at bind time. [boundPhotoConfig] is the effective
     * config the current ImageCapture was actually built with.
     */
    @Volatile
    private var photoConfig = PhotoCapturePlan.PhotoCaptureConfig()
    private var boundPhotoConfig: PhotoCapturePlan.PhotoCaptureConfig? = null
    // A HAL that advertises RAW but rejects CameraX's RAW stream config gets
    // one fallback per RAW request: later binds keep reporting JPEG capability
    // instead of retrying the failing config forever, until the user turns
    // RAW+JPEG off and on again ([applyPhotoCaptureConfig] lifts it).
    private var rawBindFallback = false

    private val _isRawCaptureSupported = MutableStateFlow(false)

    /** Whether the bound camera can produce RAW+JPEG output (OUTPUT_FORMAT_RAW_JPEG). */
    val isRawCaptureSupported: StateFlow<Boolean> = _isRawCaptureSupported.asStateFlow()

    /**
     * The one selected-lens fact ([SelectedLens]: selector + facing + index,
     * atomic by construction). Every lens-fact writer updates this single
     * flow; the facing/index flows below are projections of it, and binds
     * read the selector straight off its value.
     */
    private val _selectedLens = MutableStateFlow(
        SelectedLens(CameraSelector.DEFAULT_BACK_CAMERA, isFront = false, index = 0)
    )

    /** The published selected-lens fact; writers are [selectLens], [switchCamera]'s fallback, and [enumerateCameras]. */
    val selectedLens: StateFlow<SelectedLens> = _selectedLens.asStateFlow()

    /**
     * The scope behind the derived public flows below (the same Eagerly
     * stateIn idiom the ViewModels use). Process-lifetime: the service is an
     * app-graph singleton, so nothing cancels it.
     */
    private val derivedFlowsScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /**
     * The one session-demand record ([SessionDemand]): WHAT the camera session
     * is being asked to do — preview, exclusivity, keep-alive, foreground, and
     * whether a view surface exists — as one immutable value. Every writer
     * goes through [updateDemand]'s single copy-on-write seam; every reader
     * (including the frame-analysis thread's cross-thread arbiter consults)
     * sees whole-record snapshots instead of the old statement-at-a-time
     * loose fields. The BINDING side — the bound provider/use cases above —
     * stays in plain fields: it is what the camera is bound WITH, not what it
     * is asked to do.
     */
    internal var sessionDemand = SessionDemand()

    /**
     * The single mutation seam for [sessionDemand]: copies the record, swaps
     * it in wholesale, and returns the new value — the post-write refcounts
     * the keep-alive lifecycle toggles and the logs read off it. The old
     * discipline is preserved: all writers run on Main (RecordingService's
     * service callbacks, StreamingSession's and PhotoCaptureManager's explicit
     * Main hops, MainActivity's lifecycle observer, the Compose preview
     * start/stop), and a plain unsynchronized var under that single-writer
     * confinement gives the same benign-staleness reads the loose fields had —
     * with each multi-fact write now atomic instead of statement-at-a-time.
     */
    private fun updateDemand(
        transform: (SessionDemand) -> SessionDemand,
    ): SessionDemand {
        val updated = transform(sessionDemand)
        sessionDemand = updated
        return updated
    }

    @Volatile private var activeSettings = CameraSettings()

    // Whether [applySettings] has committed at least one snapshot. The FIRST
    // apply is the cold-start one — no previously applied settings exist, so
    // the stored intent applies verbatim (the restart contract: a reboot
    // re-lights the LED from the persisted torch pair), and only later
    // applies earn the untouched-write torch convergence.
    @Volatile private var settingsEverApplied = false

    /**
     * The torch-fact save path the untouched-write torch convergence
     * persists through — wired once by the Settings Applier at start
     * ([setTorchFactPersister]) against its DataStore, so this service never
     * depends on the store and the converged fact lands as a field-level
     * write (updateCameraSettings) whose base is the
     * disk truth inside one DataStore edit — never a whole-document snapshot
     * of this collector's view, which could overwrite a second camera write
     * landing milliseconds later (issue #25). Null when unwired (never
     * started, bare unit construction): the convergence still drives per the
     * live fact in memory, only the persisted flag is left for the next
     * wired apply to settle.
     */
    @Volatile
    private var persistTorchFact: (suspend (Boolean) -> Unit)? = null

    // Incremented on every successful bind. Post-bind control rungs capture
    // it and drop themselves when a newer bind has landed: the new bind
    // schedules its own rungs, and an old rung's force-focus reapply would
    // otherwise cancel a tap-to-focus on the session that replaced it.
    private var bindGeneration = 0

    /**
     * Whether THIS service last drove the torch on. A settings apply that
     * asks for off only disables a torch we own: force-off on every emission
     * stomped a torch lit elsewhere (the system's flashlight tile, another
     * camera app), while an externally-lit torch that we never touched is
     * not ours to extinguish.
     */
    @Volatile private var torchDrivenOn = false

    /**
     * Serializes torch state, live-only overrides, and post-bind settle flags
     * across Main (binds, [setTorchEnabled], post-bind rungs) and the Settings
     * Applier's dispatcher ([applySettings]). Never held across a `suspend` call.
     */
    private val torchLock = Any()

    /**
     * Live-only torch override set by [setTorchEnabled] (Web API, deterrence,
     * `SET_TORCH` receiver). Preserved across camera rebinds so stream start/stop
     * never snaps a live-flipped LED back to stale persisted settings; cleared by
     * an explicit persisted torch write or when the camera session unbinds.
     */
    private var liveTorchOverride: Boolean? = null

    /**
     * True from `unbindAll()` / rebind start until a post-bind settle apply
     * (`forceFocusReapply = true` from `OPEN` or [schedulePostBindControlsApply])
     * lands or `observeTorchState` observes `ON`. Prevents unrelated settings
     * writes from converging `torchEnabled` to `false` during CameraX's bind-reset
     * dark window.
     */
    private var torchSettlePending = false

    /**
     * Expected hardware torch target while an async `enableTorch` or strength
     * call is in flight and CameraX's `torchState` LiveData has not yet caught up.
     */
    private var pendingHardwareTorchTarget: Boolean? = null

    /** Monotonic token cancelling stale safety timeouts for [pendingHardwareTorchTarget]. */
    private var torchDriveToken = 0L

    // The streaming analysis window's tier, steered by the encode resolution
    // through the Settings Applier. Read live at bind time, so a busy camera
    // picks a change up at the next natural rebind.
    @Volatile private var streamTarget: StreamTarget =
        StreamTarget(WIDE_ANALYSIS_WIDTH, WIDE_ANALYSIS_HEIGHT, StreamAspect.WIDE_16_9)

    private val controlsHandler = android.os.Handler(android.os.Looper.getMainLooper())

    // Last settings whose center AF/AE metering was fired; the focus part of
    // the next apply is gated on it (see FocusApplyPolicy). Reset on release
    // so a fresh session re-establishes metering.
    private var lastFocusApplied: CameraSettings? = null

    private val keepAliveLifecycle = KeepAliveLifecycle()

    internal val _cameraState = MutableStateFlow<CameraState>(CameraState.Idle)
    val cameraState: StateFlow<CameraState> = _cameraState.asStateFlow()

    /** Which writer is claiming a [cameraState] publication — recorded on every publish so the one writer stays auditable. */
    internal enum class StateClaim { PROVIDER, BIND_CLAIM, OBSERVED, RECOVERY, LIFECYCLE }

    /**
     * The ONE writer of [cameraState]. Sixteen statement-at-a-time writes
     * used to land here from provider readiness, bind claims, the observed
     * open-state truth, recovery one-offs, and release; routing them all
     * through this seam (with the [StateClaim] named) keeps the writer
     * greppable to a single site and every claim attributable in the log.
     * StateFlow conflation is unchanged — a same-value claim emits nothing.
     */
    private fun publishCameraState(state: CameraState, claim: StateClaim) {
        _cameraState.value = state
        Log.d(TAG, "cameraState published: $state (claim=$claim)")
    }

    /**
     * The observed-open fact, separate from [cameraState]: a successful bind
     * CLAIMS Ready before the camera opens (and the open can still be denied
     * later by the while-in-use policy), so consumers that need actual camera
     * *access* — not bind bookkeeping — read this. True only while the
     * camera-open observer has seen OPEN on the currently bound camera; false
     * from bind acceptance until that open lands, on any observed error, and
     * whenever the observation dies with an unbind or a fresh bind.
     */
    private val _cameraOpenObserved = MutableStateFlow(false)
    val cameraOpenObserved: StateFlow<Boolean> = _cameraOpenObserved.asStateFlow()

    /**
     * Actual camera ACCESS, as one fact: the bind claims [CameraState.Ready]
     * AND the open observer has seen OPEN on the bound camera. This is the
     * pair every recovery decision must key on — a live streaming session is
     * NOT this (its bind can be policy-denied while the session runs), and a
     * claimed Ready is NOT this (the while-in-use denial lands after the
     * claim, as the observed state then corrects). Consumers: the FSI
     * camera-resume prompt's held-camera witness, the stream-state journal
     * writer's prompted-marker recovery clearing, and the lock-bypass shim's
     * readiness watch — one definition, so the three cannot drift apart on
     * what "the camera came back" means.
     */
    val cameraAccessObservedOpen: StateFlow<Boolean> =
        combine(cameraState, _cameraOpenObserved) { state, open -> state is CameraState.Ready && open }
            .stateIn(derivedFlowsScope, SharingStarted.Eagerly, false)

    // The facing flag is no longer its own store: a projection of the one
    // selected-lens fact above, so it can never disagree with the selector.
    val isFrontCamera: StateFlow<Boolean> = _selectedLens
        .map { it.isFront }
        .stateIn(derivedFlowsScope, SharingStarted.Eagerly, _selectedLens.value.isFront)

    // Defaults are the persistence-side bounds from the CameraSettings
    // companion; the device's live ranges replace them at bind time.
    private val _availableZoomRange =
        MutableStateFlow<ClosedFloatingPointRange<Float>>(CameraSettings.effectiveZoomRange(CameraSettings.ZOOM_RATIO_MAX))
    val availableZoomRange: StateFlow<ClosedFloatingPointRange<Float>> = _availableZoomRange.asStateFlow()

    private val _availableExposureRange =
        MutableStateFlow<ClosedRange<Int>>(CameraSettings.EXPOSURE_COMPENSATION_MIN..CameraSettings.EXPOSURE_COMPENSATION_MAX)
    val availableExposureRange: StateFlow<ClosedRange<Int>> = _availableExposureRange.asStateFlow()

    private val _availableIsoRange =
        MutableStateFlow<ClosedRange<Int>>(CameraSettings.ISO_RANGE_MIN..CameraSettings.ISO_RANGE_MAX)
    val availableIsoRange: StateFlow<ClosedRange<Int>> = _availableIsoRange.asStateFlow()

    // The bound camera's torch strength ceiling (API 33+
    // FLASH_INFO_STRENGTH_MAXIMUM_LEVEL), the same ladder shape as the ranges
    // above: null until a bind proves the device supports per-level torch at
    // all (pre-33, no flash unit, missing key, or failed query), and the
    // device's real max replaces it at bind time. Ladder semantics in
    // TorchStrengthPolicy.
    private val _torchStrengthMaxLevel = MutableStateFlow<Int?>(null)
    val torchStrengthMaxLevel: StateFlow<Int?> = _torchStrengthMaxLevel.asStateFlow()

    /**
     * The LIVE torch truth ([TorchState]): the bound camera's cameraInfo
     * torchState observation republished on every flip, combined with the
     * strength this service last drove. The persisted torch settings are
     * intent — remote writers flip the live torch without persisting — so
     * consumers must read the torch from here, never from a settings read.
     * [TorchState.Off] while no camera is bound (the live fact dies with the
     * session). Writers: the torch observation below and the apply seam's
     * strength bookkeeping.
     */
    internal val _torchState = MutableStateFlow<TorchState>(TorchState.Off)
    val torchState: StateFlow<TorchState> = _torchState.asStateFlow()

    /**
     * The strength level this service last drove onto the torch (the
     * [applyTorchStrength] verdict that reached the flash), null when the
     * device default applies — no level driven this torch-on epoch, an
     * apply-without-strength, or an unbound camera. Fed into [TorchState.from]
     * by every torch publication.
     */
    @Volatile
    private var drivenTorchStrengthLevel: Int? = null

    /**
     * The one registration fact of the torch observation: the observer
     * currently attached to the bound camera's cameraInfo torchState, null
     * while none is. Attach/detach ride [controlsHandler] — LiveData
     * observation is main-thread-only, and the bind paths can run off-main
     * (the frame-error recovery does).
     */
    private var torchStateObserver: Observer<Int>? = null
    private var cameraOpenStateObserver: Observer<CameraXCameraState>? = null

    private var sensorExposureTimeRange: LongRange = 1L..1_000_000_000L

    /**
     * The capture-request capability lists of the camera bound last — what
     * the session and the selected physical lens advertise for the keys
     * [CameraControlPlan] sets, read beside the sensor ranges in
     * [bindUseCases]. [CaptureSupport.UNRESTRICTED] until a bind reports
     * (and again after a failed query): unknown must keep sending, exactly
     * as before this field existed. Volatile because applies read it from
     * the applier's dispatchers while binds write it on main.
     */
    @Volatile internal var captureSupport: CaptureSupport = CaptureSupport.UNRESTRICTED

    // The capture-options future's listener runs on whatever thread
    // completes it; no hop is needed for a log line.
    private val directExecutor = Executor { it.run() }

    /**
     * The capture-result read-back — the on-device oracle for the one-bundle
     * submit: what the device *reports it is running*, checked against what
     * the last submit asked for (CONTEXT.md, "Capture Read-back"). Every
     * submit arms the tracker with the values it sent; the frame hook below
     * feeds it capture results and logs the single line an armed apply
     * concludes with. The sampling rules are [CaptureReadbackTracker]'s, the
     * verdict and the line format [CaptureReadbackPolicy]'s.
     */
    private val captureReadback = CaptureReadbackTracker()

    /**
     * Serialises the submit and its arm into one step. Applies arrive from
     * several threads — the Settings Applier's dispatchers, the settings
     * editor's scope, the post-bind rungs and the OPEN re-assert on main —
     * and the applier's own mutex does not cover the last three. Without
     * this lock two applies could interleave submit/submit/arm/arm and arm
     * the tracker with values that are not what the device is running.
     */
    private val captureSubmitLock = Any()

    /**
     * Whether the frame hook has given up for this process. The hook runs on
     * CameraX's callback executor for every frame of every session, so a
     * read-back must never be able to take that thread down with it: a hook
     * that throws is switched off for good, with one log line to say so.
     */
    @Volatile private var captureReadbackDisabled = false

    /**
     * The read-back's frame hook, registered on the analysis use case at
     * [bindUseCases] through Camera2Interop's session capture callback. It
     * belongs to the built use case — CameraX stores it as a config option
     * of the use case and re-registers it on every bind — so the recording
     * bind, which re-binds the same `imageAnalysis` instance, keeps the
     * read-back.
     *
     * The public interop route is deliberate: CameraX 1.6.2 offers no other
     * supported way to read `CaptureResult` values (there is no
     * `Camera2CameraCaptureResult` on the classpath), and the only
     * alternative is restricted `androidx.camera.core.impl` API.
     */
    internal val captureReadbackCallback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(
            session: CameraCaptureSession,
            request: CaptureRequest,
            result: TotalCaptureResult,
        ) {
            onCaptureResult(result)
        }
    }

    private val _availableLenses = MutableStateFlow<List<CameraLensInfo>>(emptyList())
    val availableLenses: StateFlow<List<CameraLensInfo>> = _availableLenses.asStateFlow()

    // Same projection shape as [isFrontCamera]: the inventory index the lens
    // row highlights, read off the one selected-lens fact.
    val selectedLensIndex: StateFlow<Int> = _selectedLens
        .map { it.index }
        .stateIn(derivedFlowsScope, SharingStarted.Eagerly, _selectedLens.value.index)

    fun setLifecycleOwner(owner: LifecycleOwner) {
        if (lifecycleOwner !== owner && sessionDemand.currentPreviewView != null) surfaceDetachedForStream = false
        lifecycleOwner = owner
    }

    fun acquireKeepAlive() {
        val updated = updateDemand { it.copy(keepAliveRefCount = it.keepAliveRefCount + 1) }
        if (updated.keepAliveRefCount == 1) {
            keepAliveLifecycle.activate()
            Log.d(TAG, "Keep-alive lifecycle activated")
        }
        Log.d(TAG, "Keep-alive ref count: ${updated.keepAliveRefCount}")
    }

    /** Called on Main immediately after the stream acquired its first ref. */
    internal fun retainPreviewForStream(): Boolean {
        val relay = previewLifecycle ?: return false
        val demand = sessionDemand
        if (demand.keepAliveRefCount != 1 || demand.exclusiveSessionRefCount != 0 ||
            !demand.previewRequested || !demand.isActivityForeground || relay.source !== lifecycleOwner ||
            !relay.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) ||
            !keepAliveLifecycle.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) ||
            !hasOpenAnalysisSession()
        ) return false
        relay.follow(keepAliveLifecycle)
        Log.d(TAG, "Streaming retained open preview session")
        return true
    }

    private fun hasOpenAnalysisSession(): Boolean {
        if (pendingResolution != null || imageAnalysis == null || cameraState.value != CameraState.Ready) return false
        val state = liveCamera?.cameraInfo?.cameraState?.value ?: return false
        return state.type == CameraXCameraState.Type.OPEN && state.error == null
    }

    fun releaseKeepAlive() {
        val updated = updateDemand { it.copy(keepAliveRefCount = max(0, it.keepAliveRefCount - 1)) }
        if (updated.keepAliveRefCount == 0) {
            surfaceDetachedForStream = false
            keepAliveLifecycle.deactivate()
            Log.d(TAG, "Keep-alive lifecycle deactivated")
        }
        Log.d(TAG, "Keep-alive ref count: ${updated.keepAliveRefCount}")
    }

    /**
     * How many keep-alive refs are outstanding right now. Zero means nothing
     * holds the camera, which is the only state in which a holder can prove
     * its own ref is gone — see `StreamingSession`'s resume heal.
     */
    val keepAliveRefCount: Int get() = sessionDemand.keepAliveRefCount

    fun beginExclusiveSession() {
        surfaceDetachedForStream = false
        val updated = updateDemand {
            it.copy(exclusiveSessionRefCount = it.exclusiveSessionRefCount + 1)
        }
        Log.d(TAG, "Exclusive camera session started (count=${updated.exclusiveSessionRefCount})")
    }

    fun endExclusiveSession() {
        val updated = updateDemand {
            it.copy(exclusiveSessionRefCount = max(0, it.exclusiveSessionRefCount - 1))
        }
        Log.d(TAG, "Exclusive camera session ended (count=${updated.exclusiveSessionRefCount})")
    }

    fun getEffectiveLifecycleOwner(): LifecycleOwner? {
        return if (sessionDemand.keepAliveRefCount > 0) keepAliveLifecycle else lifecycleOwner
    }

    fun tapToFocus(x: Float, y: Float) {
        val cam = liveCamera ?: run {
            Log.w(TAG, "tapToFocus: camera not available")
            return
        }
        try {
            startMetering(cam, x, y, CameraControlPlan.meteringOnTap())
            Log.d(TAG, "tapToFocus: x=$x, y=$y")
        } catch (e: Exception) {
            Log.w(TAG, "tapToFocus failed", e)
        }
    }

    /** Remote PTZ/torch seam for the Web API: zoom clamps to the live device range. */
    fun setZoomRatio(ratio: Float): Boolean {
        val cam = liveCamera ?: return false
        return try {
            cam.cameraControl.setZoomRatio(clampZoom(ratio, cam))
            true
        } catch (e: Exception) {
            Log.w(TAG, "setZoomRatio failed", e)
            false
        }
    }

    /**
     * The one zoom clamp for both zoom paths (the settings-apply path and the
     * remote one): the live device range, floored at 1x, falling open to the
     * persistence ceiling before the first zoom state arrives. Sharing the
     * clamp keeps a zoom preset requested for a wide-range lens from
     * desyncing when a smaller-range lens is selected — the apply path would
     * otherwise send the raw persisted ratio past the lens's max.
     */
    private fun clampZoom(ratio: Float, cam: Camera): Float {
        val max = cam.cameraInfo.zoomState.value?.maxZoomRatio
            ?: CameraSettings.ZOOM_RATIO_MAX
        return ratio.coerceIn(1f, max)
    }

    /**
     * The live zoom truth for the Web API's status: CameraX's observed zoom
     * state, not the persisted setting — a remote zoom takes effect without a
     * settings write, and the status must not keep reporting 1.0 while the
     * lens is physically at 3x. Null before the first camera bind; the caller
     * falls back to the persisted setting.
     */
    fun liveZoomRatio(): Float? = liveCamera?.cameraInfo?.zoomState?.value?.zoomRatio

    fun setTorchEnabled(on: Boolean): Boolean {
        val cam = liveCamera ?: return false
        return try {
            if (!cam.cameraInfo.hasFlashUnit()) {
                Log.w(TAG, "setTorchEnabled: no flash unit")
                return false
            }
            synchronized(torchLock) {
                drivenTorchStrengthLevel = null
                val future = cam.cameraControl.enableTorch(on)
                torchDrivenOn = on
                liveTorchOverride = on
                torchSettlePending = false
                armPendingHardwareTorchLocked(cam, targetOn = on, future = future)
            }
            true
        } catch (e: Exception) {
            Log.w(TAG, "setTorchEnabled failed", e)
            false
        }
    }

    /**
     * Marks an async hardware torch transition in flight until either
     * `observeTorchState` delivers the target state, [future] completes, or
     * [TORCH_HARDWARE_SETTLE_TIMEOUT_MS] elapses. Must hold [torchLock].
     */
    private fun armPendingHardwareTorchLocked(
        cam: Camera,
        targetOn: Boolean,
        future: ListenableFuture<*>?,
    ) {
        val observedOn = cam.cameraInfo.torchState.value == CameraXTorchState.ON
        if (observedOn == targetOn) {
            pendingHardwareTorchTarget = null
            return
        }
        val token = ++torchDriveToken
        pendingHardwareTorchTarget = targetOn
        future?.addListener({
            synchronized(torchLock) {
                if (torchDriveToken == token) {
                    pendingHardwareTorchTarget = null
                }
            }
        }, directExecutor)
        controlsHandler.postDelayed({
            synchronized(torchLock) {
                if (torchDriveToken == token) {
                    pendingHardwareTorchTarget = null
                }
            }
        }, TORCH_HARDWARE_SETTLE_TIMEOUT_MS)
    }

    /**
     * Toggle source of truth: the live CameraX torch, not the persisted setting
     * (deterrence drives torch without persisting). Derived from the published
     * [torchState] flow — the single torch fact this service publishes.
     */
    fun isTorchOn(): Boolean = _torchState.value is TorchState.On

    /**
     * Publish the torch fact from the live cameraInfo verdict plus the level
     * this service last drove — the one mapping ([TorchState.from]) every
     * publication goes through.
     */
    private fun publishTorchState(liveTorchOn: Boolean) {
        _torchState.value = TorchState.from(liveTorchOn, drivenTorchStrengthLevel)
    }

    /**
     * Attach the torch observation to the just-bound camera. The observer
     * publishes on every flip, and LiveData's initial dispatch publishes the
     * state the new session came up with; the identity guard drops a stale
     * attach when a fast rebind replaced the camera before this ran.
     */
    private fun observeTorchState(cam: Camera) {
        val observer = Observer<Int> { live ->
            val liveOn = live == CameraXTorchState.ON
            synchronized(torchLock) {
                if (pendingHardwareTorchTarget == liveOn) {
                    pendingHardwareTorchTarget = null
                }
                if (liveOn) {
                    torchSettlePending = false
                }
            }
            publishTorchState(liveOn)
        }
        torchStateObserver = observer
        controlsHandler.post {
            if (BindChoreography.observationAttachPlan(
                    observerIsCurrent = torchStateObserver === observer,
                    cameraIsLive = liveCamera === cam,
                ) == BindChoreography.ObservationAttach.Attach
            ) {
                cam.cameraInfo.torchState.observeForever(observer)
            }
        }
    }

    /**
     * Detach the torch observation from the bound camera's live data. The
     * live data reference is captured before posting: the live camera may
     * already be gone (unbind) by the time this lands on the main thread.
     */
    private fun stopTorchObservation() {
        val observer = torchStateObserver ?: return
        val liveData = liveCamera?.cameraInfo?.torchState
        torchStateObserver = null
        liveData?.let { controlsHandler.post { it.removeObserver(observer) } }
    }

    /**
     * Attach the camera-open observation to the just-bound camera. A bind
     * succeeding is bookkeeping — CameraX's bindToLifecycle returns before
     * the camera *opens*, and a while-in-use policy denial (the locked-mount
     * headline) surfaces later as a non-null StateError in cameraInfo's
     * camera state, not as a bind exception. The observed transitions are
     * the truth: a StateError republishes [CameraState.Error] carrying the
     * [CameraErrorPolicy] verdict (ERROR_CAMERA_DISABLED keeps the dedicated
     * disabled-by-policy message and the POLICY_DENIED verdict — the typed
     * channel streaming's blocked-by-lock detector reads; ERROR_CAMERA_FATAL_ERROR gets
     * [CAMERA_FATAL_MESSAGE] so the dashboard can tell "reboot the phone"
     * from "will self-heal" — blueprint P0 item 4), OPEN republishes Ready.
     * The policy verdict also DRIVES the shell: REBIND spends the bounded
     * `rebindUseCases` lever, WAIT_CAMERA_ADDED registers the
     * [CameraManager.AvailabilityCallback] wait, and an observed OPEN resets
     * the attempt counter — until the camera actually opens, every error
     * consumed a lever attempt. An observed OPEN additionally re-asserts the
     * controls on the open fact's rising edge — the event-driven rung beside
     * the timed post-bind ones, for a camera that opens after both fired.
     * LiveData's initial dispatch re-states the current state, so a rebind
     * into an already-open camera re-asserts Ready; the identity guard drops
     * a stale attach when a fast rebind replaced the camera before this ran.
     */
    private fun observeCameraOpenState(cam: Camera) {
        val preBindErrorState = cam.cameraInfo.cameraState.value?.takeIf { it.error != null }
        var seenLiveState = false
        val observer = Observer<CameraXCameraState> { state ->
            val isStalePreBindError = !seenLiveState && state === preBindErrorState
            if (state !== preBindErrorState) {
                seenLiveState = true
            }
            // CameraX carries errors as a non-null StateError on the emitted
            // state (the Type enum has no ERROR member — it stays one of the
            // five lifecycle states), so the error's presence, not the type,
            // is the check — a null code routes to the open-fact transition.
            when (
                val plan = BindChoreography.openStatePlan(
                    errorCode = state.error?.code,
                    typeOpen = state.type == CameraXCameraState.Type.OPEN,
                    rebindAttempts = errorRebindAttempts.get(),
                    readyAlreadyPublished = _cameraState.value is CameraState.Ready,
                    // Read before this emission's own verdict folds into the
                    // fact below: the edge is "OPEN while the fact was down".
                    previouslyObserved = _cameraOpenObserved.value,
                    cameraIsLive = liveCamera === cam,
                    isStalePreBindError = isStalePreBindError,
                )
            ) {
                BindChoreography.OpenStatePlan.IgnoreStaleError -> {
                    Log.d(TAG, "Ignoring stale pre-bind camera error (code=${state.error?.code})")
                }
                is BindChoreography.OpenStatePlan.ErrorObservation -> {
                    val disabled = plan.messageKind is BindChoreography.ErrorMessage.DisabledByPolicy
                    Log.w(TAG, "Observed camera-state error (disabled=$disabled, code=${plan.errorCode}, verdict=${plan.verdict})")
                    _cameraOpenObserved.value = false
                    publishCameraState(CameraState.Error(
                        when (plan.messageKind) {
                            BindChoreography.ErrorMessage.DisabledByPolicy ->
                                "Camera disabled by policy (while-in-use denial)"
                            BindChoreography.ErrorMessage.RebootRequired -> CAMERA_FATAL_MESSAGE
                            is BindChoreography.ErrorMessage.Code ->
                                "Camera error, code ${plan.messageKind.code}"
                        },
                        plan.verdict,
                    ), StateClaim.OBSERVED)
                    // Some HALs advertise RAW but reject CameraX's two
                    // RAW_SENSOR stream configuration (endConfigure ENOSYS).
                    // A failed RAW bind must not kill stills: fold RAW off,
                    // which also retracts the status/UI capability fact, and
                    // let the normal rebind (or one scheduled below for a
                    // verdict that has no rebind) come back on plain JPEG.
                    // The config the bound ImageCapture was built with
                    // decides, not the current request: a JPEG bind failing
                    // for its own reasons right after the user enabled RAW
                    // must not spend the fallback on a stream never configured.
                    val rawBindRequested = boundPhotoConfig?.rawRequested == true
                    if (rawBindRequested) {
                        Log.w(TAG, "RAW+JPEG bind failed (code=${plan.errorCode}) — falling back to JPEG stills")
                        rawBindFallback = true
                        _isRawCaptureSupported.value = false
                        boundPhotoConfig = null
                    }
                    when (plan.followUp) {
                        BindChoreography.ErrorFollowUp.PostRebind -> {
                            errorRebindAttempts.incrementAndGet()
                            // Posted, not inline: a bind inside the LiveData
                            // dispatch would re-enter this observer mid-transition
                            // (the bind's own ERROR → OPEN choreography) — the
                            // same reason the observation attach itself is posted.
                            controlsHandler.post {
                                Log.d(TAG, "CameraErrorPolicy: bounded error rebind (attempt $errorRebindAttempts)")
                                rebindUseCases()
                            }
                        }
                        BindChoreography.ErrorFollowUp.WaitCameraAdded -> registerCameraAddedWait()
                        // CAMERAX_HANDLES — CameraX's own retry (or the device
                        // policy / user toggle) owns the fix; REBOOT_REQUIRED —
                        // no sanctioned in-process lever exists. Both report only,
                        // except a RAW bind we just folded to JPEG: that one has
                        // a sanctioned fix, so rebind once on the plain config.
                        BindChoreography.ErrorFollowUp.ReportOnly -> {
                            if (rawBindRequested) {
                                controlsHandler.post { rebindUseCases() }
                            }
                        }
                    }
                }
                is BindChoreography.OpenStatePlan.StateObservation -> {
                    // The open fact rides every observed transition: OPEN confirms,
                    // anything else withdraws the confirmation.
                    _cameraOpenObserved.value = plan.openObserved
                    if (plan.resetRebindAttempts) {
                        // An open camera is the only receipt that the bounded rebind
                        // lever's budget restarts: until OPEN, each observed error
                        // spent one (CameraErrorPolicy's caller-owned bookkeeping).
                        if (errorRebindAttempts.getAndSet(0) > 0) {
                            Log.d(TAG, "CameraErrorPolicy: camera opened — rebind attempts reset")
                        }
                    }
                    if (plan.publishReady) {
                        publishCameraState(CameraState.Ready, StateClaim.OBSERVED)
                    }
                    if (plan.reassertControls) {
                        // The event-driven third rung: the timed ones count
                        // from the bind and both fire before a camera that
                        // opens late can take controls — this is the first
                        // moment the session is known to accept them. The
                        // same re-assert a post-bind rung performs, inline —
                        // it drives controls and never rebinds, so unlike
                        // the posted error rebind above it cannot re-enter
                        // this observer mid-transition. The plan has already
                        // dropped a late dispatch from a camera a newer bind
                        // replaced (the identity guard is its input).
                        applyCameraControls(activeSettings, forceFocusReapply = true)
                    }
                }
            }
        }
        cameraOpenStateObserver = observer
        controlsHandler.post {
            if (BindChoreography.observationAttachPlan(
                    observerIsCurrent = cameraOpenStateObserver === observer,
                    cameraIsLive = liveCamera === cam,
                ) == BindChoreography.ObservationAttach.Attach
            ) {
                cam.cameraInfo.cameraState.observeForever(observer)
            }
        }
    }

    /**
     * Error-driven rebind attempts since the last observed OPEN — the
     * caller-side bookkeeping [CameraErrorPolicy.decide] takes (the counter
     * itself stays out of the pure policy). Atomic because error observations
     * arrive on the main-thread LiveData dispatch while the OPEN reset and
     * the posted rebind hop through [controlsHandler].
     */
    internal val errorRebindAttempts = java.util.concurrent.atomic.AtomicInteger(0)

    /**
     * The pending ERROR_CAMERA_REMOVED wait, when one is registered — the
     * [CameraManager.AvailabilityCallback] that reopens the camera when the
     * hardware returns. At most one lives at a time.
     */
    @Volatile
    private var cameraAddedCallback: CameraManager.AvailabilityCallback? = null

    /**
     * The WAIT_CAMERA_ADDED half of [CameraErrorPolicy]: a removed (unplugged
     * USB) camera is a terminal state CameraX has already torn down — the
     * unbind half of the verdict is CameraX's own — so the app-side half is
     * waiting for the platform's availability callback and spending one
     * rebind on the camera's return (blueprint P0 item 4, self-healing §5).
     * The platform primitive is [CameraManager.AvailabilityCallback.onCameraAvailable]
     * — there is no dedicated "added" callback: a removed camera reports
     * unavailable, and its re-addition reports available (as does the
     * registration itself for cameras already present, which conveniently
     * covers the return racing this registration). Registration replaces any
     * pending wait (a flapping USB camera must not accumulate callbacks); the
     * wait is not a lever attempt — only actual rebinds count.
     */
    private fun registerCameraAddedWait() {
        unregisterCameraAddedWait()
        val manager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
        if (manager == null) {
            Log.w(TAG, "CameraErrorPolicy: no CameraManager — cannot wait for the camera's return")
            return
        }
        val callback = object : CameraManager.AvailabilityCallback() {
            override fun onCameraAvailable(cameraId: String) {
                Log.d(TAG, "CameraErrorPolicy: camera $cameraId available again — re-binding")
                unregisterCameraAddedWait()
                controlsHandler.post { rebindUseCases() }
            }
        }
        cameraAddedCallback = callback
        // The callback body posts to the main handler itself, so the executor
        // variant (28+) can stay on the caller's thread; below P the Handler
        // variant delivers on main — both land in the same posted rebind.
        // (minSdk 23: the Executor overload is API 28+.)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            manager.registerAvailabilityCallback({ r -> r.run() }, callback)
        } else {
            @Suppress("DEPRECATION")
            manager.registerAvailabilityCallback(callback, android.os.Handler(android.os.Looper.getMainLooper()))
        }
        Log.d(TAG, "CameraErrorPolicy: waiting for onCameraAdded before reopening")
    }

    private fun unregisterCameraAddedWait() {
        val pending = cameraAddedCallback ?: return
        cameraAddedCallback = null
        try {
            (context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager)
                ?.unregisterAvailabilityCallback(pending)
        } catch (e: Exception) {
            Log.w(TAG, "CameraErrorPolicy: camera-added wait unregister failed", e)
        }
    }

    /**
     * Detach the camera-open observation — the same lifecycle the torch one
     * rides. The observed-open confirmation dies with it: the next bind must
     * see OPEN again before [cameraOpenObserved] stands up.
     */
    private fun stopCameraOpenObservation() {
        val observer = cameraOpenStateObserver ?: return
        val liveData = liveCamera?.cameraInfo?.cameraState
        cameraOpenStateObserver = null
        _cameraOpenObserved.value = false
        liveData?.let { controlsHandler.post { it.removeObserver(observer) } }
    }

    /**
     * The one MeteringDecision → CameraX translation, shared by tap-to-focus
     * and the settings-apply metering: the plan owns which metering fires
     * ([CameraControlPlan.meteringOnApply]/[CameraControlPlan.meteringOnTap]);
     * this owns the [FocusMeteringAction] construction.
     */
    private fun startMetering(
        cam: Camera,
        x: Float,
        y: Float,
        decision: CameraControlPlan.MeteringDecision,
    ) {
        val factory = SurfaceOrientedMeteringPointFactory(1f, 1f)
        val point = factory.createPoint(x.coerceIn(0f, 1f), y.coerceIn(0f, 1f))
        val action = when (decision) {
            CameraControlPlan.MeteringDecision.None -> return
            CameraControlPlan.MeteringDecision.AutoCancelMetering ->
                FocusMeteringAction.Builder(point)
                    .setAutoCancelDuration(
                        CameraControlPlan.METERING_AUTO_CANCEL_SECONDS,
                        TimeUnit.SECONDS,
                    )
                    .build()
            CameraControlPlan.MeteringDecision.PlainMetering ->
                FocusMeteringAction.Builder(point).build()
        }
        cam.cameraControl.startFocusAndMetering(action)
    }

    fun setFrameListener(listener: ((ByteArray, Int, Int, Int) -> Unit)?) {
        frameListener = listener
    }

    /** Frame listener that also receives the sensor's monotonic capture timestamp (ns). */
    fun setTimestampedFrameListener(listener: ((ByteArray, Int, Int, Int, Long) -> Unit)?) {
        timestampedFrameListener = listener
    }

    /** Notified on Camera2 session teardown and bind so downstream detectors can settle AE/AWB transients. */
    fun setCameraRebindListener(listener: (() -> Unit)?) {
        cameraRebindListener = listener
    }

    /**
     * Registers the pro-tools frame consumer (histogram / zebras / focus
     * peaking). Receives the same tightly-packed NV21 frames as the
     * streaming listener, on the analysis thread — the consumer must be
     * cheap or self-throttling.
     */
    fun setProToolsFrameListener(listener: ((ByteArray, Int, Int, Int) -> Unit)?) {
        proToolsFrameListener = listener
    }

    /**
     * The photo-capture apply seam: stores the request and, when it changes
     * what the ImageCapture builder would produce on an already-bound
     * camera, rebinds through the arbiter's RebindIfFree verdict (the
     * resolution seam's twin — a busy camera picks the change up at the next
     * natural rebind). The plan owns the effective-config fold; this only
     * translates and rebinds.
     */
    fun applyPhotoCaptureConfig(config: PhotoCapturePlan.PhotoCaptureConfig) {
        // RAW turned back on lifts a spent bind fallback and forces the rebind
        // an unchanged effective config would skip: the bind re-queries the
        // camera's capability, so the toggle retries the refused config once.
        val rearmsRaw = rawBindFallback && PhotoCapturePlan.rearmsRaw(photoConfig, config)
        if (rearmsRaw) {
            Log.d(TAG, "applyPhotoCaptureConfig: RAW re-armed — lifting the bind fallback")
            rawBindFallback = false
        }
        photoConfig = config
        val effective = PhotoCapturePlan.effective(config, _isRawCaptureSupported.value)
        if (rearmsRaw || PhotoCapturePlan.needsRebind(boundPhotoConfig, effective)) {
            runVerdict(CameraSessionArbiter.Trigger.RebindIfFree, "applyPhotoCaptureConfig") { action ->
                if (action is CameraSessionArbiter.BindingAction) {
                    executeBinding(action)
                } else {
                    Log.d(TAG, "applyPhotoCaptureConfig: deferred until next active session")
                    true
                }
            }
        }
    }

    /**
     * Whether the applied photo config currently binds RAW+JPEG output. The
     * capture manager reads this at take-picture time to supply the second
     * OutputFileOptions CameraX requires for simultaneous RAW+JPEG.
     */
    fun isRawPhotoOutput(): Boolean =
        PhotoCapturePlan.outputFormat(
            PhotoCapturePlan.effective(photoConfig, _isRawCaptureSupported.value)
        ) == PhotoCapturePlan.PhotoOutputFormat.RAW_JPEG

    suspend fun initialize(allowPreviewReuse: Boolean = false): Result<Unit> = withContext(Dispatchers.Main) {
        try {
            // Recreating the camera screen must not reset the lens selection
            // to the default back camera while the old lens is still streaming.
            if (allowPreviewReuse && surfaceDetachedForStream && canKeepStreamingPreview()) {
                Log.d(TAG, "initialize: kept open streaming camera")
                return@withContext Result.success(Unit)
            }
            Log.d(TAG, "Starting camera initialization...")
            publishCameraState(CameraState.Initializing, StateClaim.PROVIDER)
            var provider = awaitProvider()
            // CameraX is a process-global singleton that snapshots the camera
            // list once at construction. A first snapshot taken while camera
            // access was not effective (permission not granted yet, the system
            // camera-access toggle off, a HAL restart) stays empty for the
            // life of the process — every later bind fails with
            // "No available camera can be found Cams:0". The only in-process
            // cure is shutting the singleton down so the next getInstance
            // re-queries the camera list.
            if (provider.availableCameraInfos.isEmpty()) {
                Log.w(TAG, "CameraX reports an empty camera list; forcing provider re-initialization")
                provider = recoverProvider()
                if (provider.availableCameraInfos.isEmpty()) {
                    throw Exception(
                        "No cameras are available to the system. Check the camera permission " +
                            "and the system camera-access toggle, or let the device cool down, then retry."
                    )
                }
            }
            cameraProvider = provider
            enumerateCameras(provider)
            publishCameraState(CameraState.Ready, StateClaim.PROVIDER)
            Log.d(TAG, "Camera initialized successfully")
            Result.success(Unit)
        } catch (e: Exception) {
            Log.e(TAG, "Camera initialization failed", e)
            publishCameraState(CameraState.Error(e.message ?: "Camera initialization failed"), StateClaim.PROVIDER)
            Result.failure(e)
        }
    }

    internal fun hasMissingSelectedLens(): Boolean {
        val provider = cameraProvider ?: return false
        val available = provider.availableCameraInfos
        if (available.isEmpty()) return false
        return try {
            _selectedLens.value.selector.filter(available).isEmpty()
        } catch (_: Exception) {
            true
        }
    }

    /**
     * Rebuilds the CameraX singleton and re-enumerates lenses when dynamic
     * HAL camera-presence updates dropped an active lens from `availableCameraInfos`
     * (issue #26 item 1). Must be called on Main or from a coroutine hopping to Main.
     */
    @androidx.annotation.OptIn(androidx.camera.camera2.interop.ExperimentalCamera2Interop::class)
    internal suspend fun recoverProviderAndReenumerate(): Boolean = withContext(Dispatchers.Main) {
        try {
            val recovered = recoverProvider()
            cameraProvider = recovered
            enumerateCameras(recovered)
            recovered.availableCameraInfos.isNotEmpty()
        } catch (e: Exception) {
            Log.w(TAG, "Provider recovery during lens refresh failed", e)
            false
        }
    }

    private suspend fun awaitProvider(): ProcessCameraProvider {
        val future = ProcessCameraProvider.getInstance(context)
        return withTimeoutOrNull(10_000L) {
            future.await()
        } ?: throw Exception("Camera initialization timed out")
    }

    /**
     * Tear the CameraX singleton down and rebuild it, so its camera-list
     * snapshot is retaken against the current camera-access state.
     */
    private suspend fun recoverProvider(): ProcessCameraProvider {
        try {
            cameraProvider?.shutdownAsync()?.await()
        } catch (e: Exception) {
            Log.w(TAG, "CameraX shutdown during recovery failed; re-initializing anyway", e)
        }
        cameraProvider = null
        return awaitProvider()
    }

    private fun ensureCameraProviderAvailable(): ProcessCameraProvider? {
        cameraProvider?.let { return it }

        // Never construct the provider without the permission: its first
        // camera-list snapshot would be empty and stay empty for the whole
        // process (see [initialize]). Fail fast into the retryable error
        // path instead.
        if (!hasCameraPermission()) {
            Log.w(TAG, "ensureCameraProviderAvailable: CAMERA permission not granted; refusing to initialize")
            publishCameraState(CameraState.Error(CAMERA_PERMISSION_REQUIRED_MESSAGE), StateClaim.PROVIDER)
            return null
        }

        return try {
            Log.d(TAG, "ensureCameraProviderAvailable: initializing camera provider")
            publishCameraState(CameraState.Initializing, StateClaim.PROVIDER)
            val provider = ProcessCameraProvider.getInstance(context).get(10, TimeUnit.SECONDS)
            cameraProvider = provider
            enumerateCameras(provider)
            publishCameraState(CameraState.Ready, StateClaim.PROVIDER)
            provider
        } catch (e: Exception) {
            Log.e(TAG, "ensureCameraProviderAvailable: failed", e)
            publishCameraState(CameraState.Error(e.message ?: "Camera initialization failed"), StateClaim.PROVIDER)
            null
        }
    }

    private fun hasCameraPermission(): Boolean =
        androidx.core.content.ContextCompat.checkSelfPermission(
            context, android.Manifest.permission.CAMERA,
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED

    private fun shouldAttachPreview(): Boolean {
        val demand = sessionDemand
        return demand.previewRequested && demand.currentPreviewView != null &&
            demand.isActivityForeground
    }

    /**
     * The one mapping of [sessionDemand] into the arbiter's
     * [CameraSessionArbiter.CameraDemandState], built fresh at every entry
     * point after the writer's [updateDemand] — the consult sees exactly the
     * state the old inline gates re-assembled by hand from different subsets
     * of the loose fields. No demand fact is read outside the record here
     * (`pendingResolution` is the settings side's parked change, not session
     * demand, and stays its own field).
     */
    private fun demandState(
        trigger: CameraSessionArbiter.Trigger,
    ): CameraSessionArbiter.CameraDemandState {
        val demand = sessionDemand
        return CameraSessionArbiter.CameraDemandState(
            previewRequested = demand.previewRequested,
            keepAliveRefCount = demand.keepAliveRefCount,
            exclusiveSessionRefCount = demand.exclusiveSessionRefCount,
            activityForeground = demand.isActivityForeground,
            previewSurfaceAttached = demand.currentPreviewView != null,
            resolutionChangePending = pendingResolution != null,
            trigger = trigger,
        )
    }

    /** One arbiter consult over a fresh [demandState] snapshot — the read half every verdict site shares. */
    private fun consultVerdict(
        trigger: CameraSessionArbiter.Trigger,
    ): CameraSessionArbiter.CameraSessionAction =
        CameraSessionArbiter.decide(demandState(trigger))

    /**
     * The one verdict executor, CALLER_THREAD mode: consult on the caller
     * thread and execute the action in place through [execute]. Every
     * entry point that used to hand-assemble its own
     * `when (CameraSessionArbiter.decide(...))` now funnels through here;
     * the per-site handling (skip logs, result plumbing) stays in the
     * lambda, the consult-and-dispatch shape does not repeat. The
     * off-main consults keep their pre-existing window against a
     * concurrently starting exclusive session — preserved, not fixed;
     * [runVerdictMainRechecked] is the mode that closes it.
     *
     * @return whatever [execute] returned for the consulted action.
     */
    private fun runVerdict(
        trigger: CameraSessionArbiter.Trigger,
        where: String,
        execute: (CameraSessionArbiter.CameraSessionAction) -> Boolean,
    ): Boolean {
        val action = consultVerdict(trigger)
        Log.d(TAG, "$where: verdict=$action")
        return execute(action)
    }

    /**
     * The one verdict executor, MAIN_RECHECKED mode: consult on the
     * caller thread, hop to Main, re-check `exclusiveSessionActive`
     * ([executeBindingUnlessExclusiveStarted]), then execute the same
     * action. For the applier-dispatched entries whose consult reads
     * [sessionDemand] off-main while its writers are Main-confined — the
     * stale-verdict window the recheck exists to close. A non-binding
     * verdict runs [onSkipped] (the site's deferral log) instead.
     */
    private suspend fun runVerdictMainRechecked(
        trigger: CameraSessionArbiter.Trigger,
        where: String,
        onSkipped: () -> Unit = {},
    ): Boolean {
        val action = consultVerdict(trigger)
        val binding = action as? CameraSessionArbiter.BindingAction
        Log.d(TAG, "$where: verdict=$action")
        if (binding == null) {
            onSkipped()
            return false
        }
        return withContext(Dispatchers.Main) {
            executeBindingUnlessExclusiveStarted(binding)
        }
    }

    @androidx.camera.camera2.interop.ExperimentalCamera2Interop
    private fun enumerateCameras(provider: ProcessCameraProvider) {
        try {
            val cameraInfos = provider.availableCameraInfos
            Log.d(TAG, "Found ${cameraInfos.size} cameras")

            val lenses = mutableListOf<CameraLensInfo>()

            for (info in cameraInfos) {
                try {
                    val camera2Info = Camera2CameraInfo.from(info)
                    val cameraId = camera2Info.cameraId
                    val lensFacing = info.lensFacing

                    // Catch any potential exceptions from experimental API calls
                    val physicalCameras = try {
                        info.physicalCameraInfos
                    } catch (e: Exception) {
                        emptySet()
                    }

                    // Always add the logical camera FIRST
                    val logicalFocalLength = getFocalLength(camera2Info)
                    val logicalSelector = buildCameraSelector(info)

                    val logicalCamInfo = CameraLensInfo(
                        id = cameraId,
                        labelKind = LensInventory.labelKind(lensFacing, logicalFocalLength),
                        lensFacing = lensFacing,
                        focalLength = logicalFocalLength,
                        cameraSelector = logicalSelector,
                        physicalCameraId = null,
                    )
                    lenses.add(logicalCamInfo)

                    // Then add physical cameras if available
                    if (physicalCameras.isNotEmpty() && physicalCameras.size > 1) {
                        for (physInfo in physicalCameras) {
                            val physCamera2Info = Camera2CameraInfo.from(physInfo)
                            val physId = physCamera2Info.cameraId
                            // Skip if physical ID matches logical ID to avoid duplicates
                            if (physId == cameraId) continue

                            val focalLength = getFocalLength(physCamera2Info)
                            val selector = CameraSelector.Builder()
                                .requireLensFacing(lensFacing)
                                .setPhysicalCameraId(physId)
                                .build()

                            lenses.add(
                                CameraLensInfo(
                                    id = physId,
                                    labelKind = LensInventory.labelKind(lensFacing, focalLength),
                                    lensFacing = lensFacing,
                                    focalLength = focalLength,
                                    cameraSelector = selector,
                                    physicalCameraId = physId,
                                )
                            )
                        }
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to enumerate camera", e)
                }
            }

            // Inventory decisions (dedup, zoom ratios, collision pass, order,
            // main-lens default) live in the tested LensInventory; the service
            // only publishes them.
            val sorted = LensInventory.sortLenses(
                LensInventory.disambiguate(
                    LensInventory.assignZoomRatios(LensInventory.deduplicate(lenses))
                )
            )

            _availableLenses.value = sorted

            // We MUST default to the MAIN logical back camera. Direct binding to physical
            // cameras on start causes black screen on many OEM drivers.
            val logicalBackIndex = LensInventory.defaultBackIndex(sorted)

            // One SelectedLens write for the whole default — selector, facing
            // and index land together. An empty enumeration leaves it alone:
            // nothing consumes the index while the inventory is empty, and
            // the previous selection is what a later rebind would use anyway.
            if (sorted.isNotEmpty()) {
                val defaultLens = sorted[logicalBackIndex]
                _selectedLens.value = SelectedLens(
                    defaultLens.cameraSelector,
                    defaultLens.lensFacing == CameraSelector.LENS_FACING_FRONT,
                    logicalBackIndex,
                )
            }

            Log.d(TAG, "Enumerated ${sorted.size} cameras, default index=$logicalBackIndex")
        } catch (e: Exception) {
            Log.e(TAG, "Camera enumeration failed, falling back to default", e)
            // Fallback — create basic entries
            val fallback = LensInventory.fallbackLenses()
            _availableLenses.value = fallback
            // All three facts reset together (the old fallback reset only the
            // index and left the selector and facing stale): the fallback
            // inventory's first entry is the default back camera.
            val fallbackLens = fallback.first()
            _selectedLens.value = SelectedLens(
                fallbackLens.cameraSelector,
                fallbackLens.lensFacing == CameraSelector.LENS_FACING_FRONT,
                index = 0,
            )
        }
    }

    @androidx.camera.camera2.interop.ExperimentalCamera2Interop
    private fun getFocalLength(camera2Info: Camera2CameraInfo): Float {
        return try {
            val focalLengths = camera2Info.getCameraCharacteristic(
                CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS
            )
            focalLengths?.firstOrNull() ?: 0f
        } catch (e: Exception) {
            0f
        }
    }

    @androidx.camera.camera2.interop.ExperimentalCamera2Interop
    private fun buildCameraSelector(info: CameraInfo): CameraSelector {
        val camera2Info = Camera2CameraInfo.from(info)
        val cameraId = camera2Info.cameraId
        return CameraSelector.Builder()
            .requireLensFacing(info.lensFacing)
            .addCameraFilter { cameraInfos ->
                cameraInfos.filter { cameraInfo ->
                    try {
                        Camera2CameraInfo.from(cameraInfo).cameraId == cameraId
                    } catch (_: Exception) {
                        false
                    }
                }
            }
            .build()
    }

    fun selectLens(index: Int) {
        val lenses = _availableLenses.value
        if (index < 0 || index >= lenses.size) {
            Log.w(TAG, "selectLens: index $index out of bounds (size ${lenses.size})")
            return
        }
        val lens = lenses[index]
        Log.d(TAG, "selectLens: switching to lens $index: ${LensInventory.baseLabel(lens)}, provider=${cameraProvider != null}, previewView=${sessionDemand.currentPreviewView != null}")

        // One atomic write: a deferred rebind (or a mid-flight second
        // selection) can only ever observe a complete lens fact.
        _selectedLens.value = SelectedLens(
            lens.cameraSelector,
            lens.lensFacing == CameraSelector.LENS_FACING_FRONT,
            index,
        )

        // One arbiter consult: rebind only while the camera is free (demand
        // active, no exclusive session) — the same verdict as switch/recover;
        // otherwise the selector lands on the next active session.
        runVerdict(CameraSessionArbiter.Trigger.RebindIfFree, "selectLens") { action ->
            if (action is CameraSessionArbiter.BindingAction) {
                executeBinding(action)
            } else {
                Log.d(TAG, "selectLens: selector updated; camera will switch on next active session")
                true
            }
        }
    }

    /**
     * The shared binding entry: one arbiter consult over the current demand
     * state, then the action — skip while an exclusive session holds the
     * camera, unbind when no demand remains, bind into the effective owner
     * otherwise. Callers that arrive through a freedom gate consult
     * [CameraSessionArbiter] themselves and land in [executeBinding] directly.
     *
     * @return whether the consult ended without a failed bind — a bound
     * camera, an unbind (no demand), or a skip (an exclusive session owns the
     * camera). False only when a *bind* was attempted and failed (the locked
     * device's while-in-use denial is the headline case); the streaming
     * session reads this to flag the stream blocked-by-lock instead of
     * believing the camera came up.
     */
    fun rebindUseCases(): Boolean =
        runVerdict(CameraSessionArbiter.Trigger.RebindCheck, "rebindUseCases") { action ->
            when (action) {
                CameraSessionArbiter.CameraSessionAction.Noop -> {
                    Log.d(TAG, "rebindUseCases: skipped while an exclusive session is active")
                    true
                }
                is CameraSessionArbiter.BindingAction -> executeBinding(action)
                else -> true
            }
        }

    /**
     * The remote reset-camera lever (blueprint P1 item 10, prior-art §7.2 —
     * the market's missing primitive): the dashboard's targeted
     * camera-subsystem recovery. It runs the SAME bounded rebind lever the
     * error observer runs — [CameraErrorPolicy.decideResetCamera] consults
     * the wave-1 attempt counter, so the HTTP path spends the identical
     * budget instead of bypassing it (a spam-clicked reset button dies at
     * [CameraErrorPolicy.MAX_REBIND_ATTEMPTS] exactly like a flapping
     * camera does), and a standing taxonomy verdict that is not REBIND
     * (REBOOT_REQUIRED / WAIT_CAMERA_ADDED / CAMERAX_HANDLES / POLICY_DENIED)
     * surfaces verbatim without spending anything. A spent attempt increments the
     * same counter, an observed OPEN still resets it — one budget, one
     * bookkeeping, two entry points (the observer and this lever).
     *
     * The bind hops through the main handler: CameraX binds are main-thread
     * work, and a wedged main thread must bound the wait (the same dispatch
     * discipline the session's recovery rebind uses), so this is suspend.
     * Distinct from the soft-restart tier: this NEVER stops the server.
     */
    suspend fun resetCamera(): CameraResetResult {
        val published = (_cameraState.value as? CameraState.Error)?.recovery
        val verdict = CameraErrorPolicy.decideResetCamera(published, errorRebindAttempts.get())
        if (verdict != CameraErrorPolicy.Verdict.REBIND) {
            Log.d(TAG, "resetCamera: verdict $verdict (published=$published) — no rebind spent")
            return CameraResetResult(verdict)
        }
        errorRebindAttempts.incrementAndGet()
        if (hasMissingSelectedLens()) {
            recoverProviderAndReenumerate()
        }
        var bound = withContext(Dispatchers.Main) { rebindUseCases() }
        if (!bound && (_cameraState.value as? CameraState.Error)?.message?.contains("No available camera") == true) {
            if (recoverProviderAndReenumerate()) {
                bound = withContext(Dispatchers.Main) { rebindUseCases() }
            }
        }
        Log.d(TAG, "resetCamera: bounded manual rebind (attempt $errorRebindAttempts, bound=$bound)")
        return CameraResetResult(CameraErrorPolicy.Verdict.REBIND, bound)
    }

    /**
     * The one action → CameraX execution for the binding verdicts, shared by
     * every gated entry point: ensure the provider — only actions that use it
     * reach here, the same passes the old inline gates allowed through — then
     * unbind or bind into the effective lifecycle owner. @return as in
     * [rebindUseCases].
     */
    private fun executeBinding(action: CameraSessionArbiter.BindingAction): Boolean {
        val provider = ensureCameraProviderAvailable()
        Log.d(TAG, "rebindUseCases: provider=${provider != null}, refCount=${sessionDemand.keepAliveRefCount}, previewRequested=${sessionDemand.previewRequested}, lifecycleOwner=${lifecycleOwner != null}")

        if (provider == null) {
            Log.w(TAG, "rebindUseCases: cameraProvider is null, cannot rebind")
            return false
        }

        return when (action) {
            CameraSessionArbiter.BindingAction.Unbind -> {
                cameraRebindListener?.invoke()
                provider.unbindAll()
                clearBoundUseCases()
                Log.d(TAG, "rebindUseCases: unbound camera because there is no active demand")
                true
            }
            CameraSessionArbiter.BindingAction.Rebind -> {
                val owner = getEffectiveLifecycleOwner()
                if (owner == null) {
                    Log.w(TAG, "rebindUseCases: no lifecycle owner available and no keep-alive, cannot rebind")
                    return false
                }
                bindUseCases(provider, owner)
            }
        }
    }

    /**
     * The applier-dispatched rebind's stale-decision guard: the arbiter
     * consult that produced [action] read [sessionDemand] on the Settings
     * Applier's Default-dispatcher collector, while every demand writer is
     * Main-confined ([updateDemand]) — so [beginExclusiveSession] can bracket
     * a recording bind in the window between the free verdict and this Main
     * hop, and the stale Rebind would tear the recording's exclusive session
     * down at [bindUseCases]' unbindAll. Run on Main immediately before
     * [executeBinding], the recheck closes that window: an exclusive session
     * started in it skips the rebind (the change lands at the next natural
     * rebind, the same defer the arbiter's Noop verdict means, and the skip
     * reads as success like [rebindUseCases]'s exclusive-session skip); with
     * none, [action] executes exactly as the arbiter returned it.
     */
    private fun executeBindingUnlessExclusiveStarted(
        action: CameraSessionArbiter.BindingAction,
    ): Boolean =
        if (demandState(CameraSessionArbiter.Trigger.RebindIfFree).exclusiveSessionActive) {
            Log.d(TAG, "executeBindingUnlessExclusiveStarted: exclusive session started since the consult — skipping")
            true
        } else {
            executeBinding(action)
        }

    /**
     * Bind a recording [VideoCapture] alongside the current use-case set,
     * trying progressively smaller combinations before falling back to the
     * VideoCapture alone. The caller brackets the recording with
     * [acquireKeepAlive]/[beginExclusiveSession]; [unbindRecording] restores
     * the standard binding.
     *
     * This is the recording seam: callers never touch the provider, the
     * getters, or the combination ladder directly. The bind itself is the
     * RECORDING [BindChoreography.sessionBindPlan] run through the one
     * [SessionBindExecutor] both producers share — detach the observations
     * riding the outgoing camera, bind with no write-back, reattach to the
     * session that just bound, schedule the deferred applies. Without that
     * settle choreography (the 5ad333c lesson) the fresh session came up at
     * platform defaults — auto AE, manual ISO/exposure silently gone for
     * the whole recording. The ladder ([BindChoreography.recordingBindAttempts],
     * largest-first with VideoCapture riding every rung) is supplied to the
     * executor through [SessionBindEffects]; this method only wires it.
     */
    fun bindRecording(videoCapture: VideoCapture<Recorder>): Boolean {
        val provider = ensureCameraProviderAvailable() ?: run {
            Log.w(TAG, "bindRecording: camera provider unavailable")
            return false
        }
        val owner = getEffectiveLifecycleOwner()
        if (owner == null) {
            Log.w(TAG, "bindRecording: no lifecycle owner available and no keep-alive")
            return false
        }

        // Captured once — the old `base` list's timing: the plan's slots
        // resolve against exactly the standard set standing at entry.
        val standardCases: Map<BindChoreography.BindSlot, UseCase> =
            listOfNotNull(
                preview?.let { BindChoreography.BindSlot.Preview to it },
                imageCapture?.let { BindChoreography.BindSlot.ImageCapture to it },
                imageAnalysis?.let { BindChoreography.BindSlot.ImageAnalysis to it },
                BindChoreography.BindSlot.VideoCapture to videoCapture,
            ).toMap()
        val effects = SessionBindEffects(provider).apply {
            recordingLadder = BindChoreography.recordingBindAttempts(
                previewBound = preview != null,
                imageCaptureBound = imageCapture != null,
                imageAnalysisBound = imageAnalysis != null,
            ).map { attempt -> attempt.map { slot -> standardCases.getValue(slot) } }
        }
        val executor = SessionBindExecutor { bindingFactory(provider) { _selectedLens.value.selector } }
        return try {
            executor.run(BindChoreography.sessionBindPlan(BindChoreography.SessionKind.RECORDING), owner, effects)
        } catch (e: Exception) {
            Log.e(TAG, "bindRecording: no compatible combination found", e)
            clearBoundUseCases()
            false
        }
    }

    /**
     * The service's [BindEffects] — every mutation a session bind performs,
     * behind the executor's sequencing. One implementation for both
     * producers: [buildSession] branches on the kind (build the standard
     * use cases fresh, or ride the standing instances plus the recording),
     * everything else is shared verbatim — which is the point: the detach,
     * the live-session write-back, and the observation attach can no longer
     * drift between the two producers.
     */
    private inner class SessionBindEffects(
        private val provider: ProcessCameraProvider,
    ) : BindEffects {

        override var sessionFps: Range<Int>? = null

        /** Set by [capabilitiesRead] when the bound camera's RAW capability changed the effective photo config. */
        var correctiveRebindOwed: Boolean = false
            private set

        /** The recording ladder's instances, resolved by `bindRecording` at entry. */
        var recordingLadder: List<List<UseCase>> = emptyList()

        private var effectivePhotoConfigAtBuild: PhotoCapturePlan.PhotoCaptureConfig? = null
        private var selectedLensAtBuild: CameraLensInfo? = null

        override fun buildSession(kind: BindChoreography.SessionKind): List<List<UseCase>> = when (kind) {
            BindChoreography.SessionKind.STANDARD -> buildStandardSession()
            BindChoreography.SessionKind.RECORDING -> recordingLadder
        }

        /**
         * Builds the standard use-case set and its combination ladder —
         * the pre-bind half of the old `bindUseCases`: photo-plan
         * translation, pre-bind support query, fps-range and
         * physical-lens extenders, the preview surface, the analysis
         * analyzer, and the read-back hook registration. The hook stays
         * here because this is the only place an analysis use case is
         * built; the recording bind re-binds the instance, and the hook
         * with it (guarded by the read-back suite's rebind test).
         */
        @androidx.camera.camera2.interop.ExperimentalCamera2Interop
        private fun buildStandardSession(): List<List<UseCase>> {
            // The photo-use-case decisions (quality clamp, capture mode, RAW
            // output format, capability fold) are the pure Photo Capture Plan's;
            // this builder only translates them onto CameraX.
            val effectivePhotoConfig = PhotoCapturePlan.effective(photoConfig, _isRawCaptureSupported.value)
            effectivePhotoConfigAtBuild = effectivePhotoConfig

            // The photo use case's resolution selector is decoupled from the video
            // stream by default (PhotoResolution.MAX → HIGHEST_AVAILABLE_STRATEGY
            // at the chosen AspectRatioStrategy) so still captures use full
            // standard sensor resolution (issue #33). PhotoResolution.MATCH_STREAM
            // keeps the legacy video-tier bound via PhotoAspectRatioPolicy.
            val resolutionPlan = PhotoCapturePlan.resolutionPlan(
                effectivePhotoConfig,
                currentResolution.width,
                currentResolution.height,
            )
            val aspectStrategy = when (resolutionPlan.aspect) {
                PhotoAspectRatio.R4_3 -> AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY
                PhotoAspectRatio.R16_9 -> AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY
            }
            val resolutionStrategy = when (resolutionPlan) {
                is PhotoCapturePlan.ResolutionPlan.HighestAvailable ->
                    ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY
                is PhotoCapturePlan.ResolutionPlan.Bounded ->
                    ResolutionStrategy(
                        Size(resolutionPlan.width, resolutionPlan.height),
                        ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER,
                    )
            }
            val captureResolutionSelector = ResolutionSelector.Builder()
                .setAspectRatioStrategy(aspectStrategy)
                .setResolutionStrategy(resolutionStrategy)
                .setAllowedResolutionMode(
                    // The plan owns the why (ResolutionPlan.highResolutionSizes):
                    // the full-sensor sizes are the HAL's high-resolution output
                    // sizes, offered to a still use case only in the
                    // higher-resolution mode — the default capture-rate mode
                    // capped MAX at 1440×1080 (issue #33). The trade is the one
                    // the capture-rate mode was chosen for: a capture on those
                    // sizes can slow the session's other use cases while it runs.
                    if (resolutionPlan.highResolutionSizes) {
                        ResolutionSelector.PREFER_HIGHER_RESOLUTION_OVER_CAPTURE_RATE
                    } else {
                        ResolutionSelector.PREFER_CAPTURE_RATE_OVER_HIGHER_RESOLUTION
                    }
                )
                .build()
            val analysisTarget = getStreamingAnalysisResolution(currentResolution)
            // CameraX sorts by aspect before size. Its default 4:3 preference
            // can select 1280x960 even when a 1920x1080 stream was requested.
            val analysisResolutionSelector = ResolutionSelector.Builder()
                .setAspectRatioStrategy(
                    if (analysisTarget.width * 9 == analysisTarget.height * 16) {
                        AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY
                    } else {
                        AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY
                    }
                )
                .setResolutionStrategy(
                    ResolutionStrategy(
                        analysisTarget,
                        ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER
                    )
                )
                .build()

            // Intentionally DO NOT bind ResolutionSelector to Preview.
            // Let CameraX decide the best display aspect ratio natively to prevent surface bind failures.
            val previewBuilder = Preview.Builder()
            val captureBuilder = ImageCapture.Builder()
                .setJpegQuality(effectivePhotoConfig.jpegQuality)
                .setTargetRotation(captureTargetRotation())
                .setCaptureMode(
                    when (PhotoCapturePlan.captureMode(effectivePhotoConfig)) {
                        PhotoCapturePlan.CaptureMode.MAXIMIZE_QUALITY ->
                            ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY
                        PhotoCapturePlan.CaptureMode.MINIMIZE_LATENCY ->
                            ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY
                    }
                )
                .setResolutionSelector(captureResolutionSelector)
            if (PhotoCapturePlan.outputFormat(effectivePhotoConfig) ==
                PhotoCapturePlan.PhotoOutputFormat.RAW_JPEG
            ) {
                captureBuilder.setOutputFormat(ImageCapture.OUTPUT_FORMAT_RAW_JPEG)
            }
            val analysisBuilder = ImageAnalysis.Builder()
                .setResolutionSelector(analysisResolutionSelector)
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            // The read-back's frame hook. Registered here because this is the
            // only place an analysis use case is built; the recording bind
            // re-binds the instance, and the hook with it.
            Camera2Interop.Extender(analysisBuilder).setSessionCaptureCallback(captureReadbackCallback)

            // If CameraX's dynamic camera presence list dropped the selected lens
            // mid-session, re-enumerate currently exposed lenses before building
            // pre-bind support and binding (issue #26 item 1).
            if (hasMissingSelectedLens()) {
                Log.w(TAG, "bindUseCases: selected lens missing from availableCameraInfos; re-enumerating")
                enumerateCameras(provider)
            }

            val selectedLens = _availableLenses.value.getOrNull(_selectedLens.value.index)
            selectedLensAtBuild = selectedLens
            val preBindSupport = queryPreBindSupport(provider, selectedLens?.physicalCameraId)
            val bindPlan = CameraControlPlan.from(
                activeSettings,
                _availableIsoRange.value,
                sensorExposureTimeRange,
                preBindSupport,
            )
            val bindFpsRange = Range(bindPlan.fpsLower, bindPlan.fpsUpper)
            sessionFps = bindFpsRange
            Camera2Interop.Extender(previewBuilder)
                .setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, bindFpsRange)
            Camera2Interop.Extender(captureBuilder)
                .setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, bindFpsRange)
            Camera2Interop.Extender(analysisBuilder)
                .setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, bindFpsRange)

            // setPhysicalCameraId is API 28+; below P the logical camera serves
            // all use cases, which is the pre-multi-lens behavior anyway.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && selectedLens?.physicalCameraId != null) {
                val physId = selectedLens.physicalCameraId
                Camera2Interop.Extender(previewBuilder).setPhysicalCameraId(physId)
                Camera2Interop.Extender(captureBuilder).setPhysicalCameraId(physId)
                Camera2Interop.Extender(analysisBuilder).setPhysicalCameraId(physId)
                Log.d(TAG, "bindUseCases: applied physicalCameraId $physId to all use cases")
            }

            val previewView = sessionDemand.currentPreviewView
            preview = if (shouldAttachPreview() && previewView != null) {
                previewBuilder.build().also {
                    Log.d(TAG, "bindUseCases: setting surfaceProvider")
                    it.surfaceProvider = previewView.surfaceProvider
                }
            } else {
                null
            }

            imageCapture = captureBuilder.build()

            imageAnalysis = analysisBuilder.build()
                .also { analysis ->
                    analysis.setAnalyzer(analysisExecutor) { imageProxy ->
                        processFrame(imageProxy)
                    }
                }

            return orderedCombinations(listOfNotNull(preview, imageCapture, imageAnalysis), extra = null)
        }

        override fun sessionDetaching() {
            // Mark the bind settle window active before unbinding: CameraX's
            // unbindAll() + fresh bind resets torchState to OFF until the
            // OPEN / post-bind controls apply re-lights it.
            synchronized(torchLock) {
                torchSettlePending = true
                pendingHardwareTorchTarget = null
                torchDriveToken++
            }
            // Detach the previous session's observations first: the old
            // camera's live data dies with the unbind that follows, and the
            // attach must follow the new bind (main-thread posts stay in order).
            cameraRebindListener?.invoke()
            stopTorchObservation()
            stopCameraOpenObservation()
            clearPreviewLifecycle()
        }

        override fun sessionUnbound() = clearBoundUseCases()

        override fun sessionBound(
            camera: Camera,
            useCases: List<UseCase>,
            writeBack: Boolean,
            appliedSessionFps: Range<Int>?,
        ) {
            // Both variants bind a live session — the writeBack=false
            // caller (bindRecording) must route its control applies and
            // observations at this instance too, not the dead predecessor.
            val analysis = useCases.filterIsInstance<ImageAnalysis>().firstOrNull()
            val size = analysis?.resolutionInfo?.resolution
            streamBinding = StreamBinding(
                appliedSessionFps?.upper,
                size?.let { "${it.width}x${it.height}" },
            )
            liveCamera = camera
            bindGeneration++
            cameraRebindListener?.invoke()

            if (writeBack) {
                preview = useCases.filterIsInstance<Preview>().firstOrNull()
                imageCapture = useCases.filterIsInstance<ImageCapture>().firstOrNull()
                imageAnalysis = useCases.filterIsInstance<ImageAnalysis>().firstOrNull()
                boundFpsRange = appliedSessionFps
            }

            Log.d(
                TAG,
                "sessionBound: bound ${useCases.joinToString { it.javaClass.simpleName }}" +
                    if (appliedSessionFps != null) " (sessionFps=$appliedSessionFps)" else "",
            )
        }

        override fun lensesEnumerated() = enumerateCameras(provider)

        override fun observationsAttached(camera: Camera) {
            // The live torch fact: observe the camera just bound. Every
            // flip (local enableTorch, a remote writer, the re-asserted
            // strength) republishes [torchState].
            observeTorchState(camera)
            // The live open fact: bind is bookkeeping, the observed
            // camera-state transitions are the readiness truth.
            observeCameraOpenState(camera)
        }

        /**
         * The post-bind capability reads, moved verbatim from the old
         * standard bind's skeleton: refresh the live RAW capability (and
         * report whether the config just built is now stale — the
         * corrective-owed verdict the executor aborts on), the zoom and
         * exposure ceilings, the sensor ISO/exposure ranges, the
         * capture-request capability lists, and the torch-strength
         * ceiling. Each query keeps its old failure semantics: a failed
         * read leaves the previous value standing.
         */
        @androidx.camera.camera2.interop.ExperimentalCamera2Interop
        override fun capabilitiesRead(camera: Camera): Boolean {
            // Refresh the live RAW capability from the camera just
            // bound; if the plan's capability fold changed what should
            // have been built (first bind starts with no camera to
            // query), one self-correcting rebind lands the right config
            // after this bind finishes its control apply.
            _isRawCaptureSupported.value = rawCaptureSupported(camera.cameraInfo) && !rawBindFallback
            boundPhotoConfig = PhotoCapturePlan.effective(photoConfig, _isRawCaptureSupported.value)
            val corrective = boundPhotoConfig != effectivePhotoConfigAtBuild
            if (corrective) {
                Log.d(TAG, "bindUseCases: RAW capability changed the effective photo config; rebinding")
            }
            correctiveRebindOwed = corrective
            camera.cameraInfo.zoomState.value?.let { zoom ->
                // One ceiling: the device max clamped to the persistence
                // bound, so pinch and settings re-apply agree.
                _availableZoomRange.value = CameraSettings.effectiveZoomRange(zoom.maxZoomRatio)
            }
            val expState = camera.cameraInfo.exposureState
            _availableExposureRange.value = expState.exposureCompensationRange.lower..
                    expState.exposureCompensationRange.upper

            // Query sensor ISO and exposure time ranges for the selected lens
            try {
                val cameraId = selectedLensAtBuild?.physicalCameraId
                    ?: Camera2CameraInfo.from(camera.cameraInfo).cameraId
                val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as android.hardware.camera2.CameraManager
                val chars = cameraManager.getCameraCharacteristics(cameraId)
                chars.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)?.let { range ->
                    _availableIsoRange.value = range.lower..range.upper
                }
                chars.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)?.let { range ->
                    sensorExposureTimeRange = range.lower..range.upper
                }
                Log.d(TAG, "Sensor ranges for camera $cameraId: ISO=${_availableIsoRange.value}, exposure=${sensorExposureTimeRange}")
            } catch (e: Exception) {
                Log.w(TAG, "Failed to query sensor ranges", e)
            }

            // The capture-request capability lists, read beside the
            // sensor ranges: the LOGICAL camera the session opened,
            // intersected with the selected physical lens when one drives
            // the use cases — a logical multi-camera can advertise what
            // only one of its physical lenses has, so the intersection is
            // what the selected lens can honour. The plan folds them
            // (CameraControlPlan's capability stage) so an unadvertised
            // value never reaches the one capture bundle. A missing list
            // stays unrestricted (CaptureSupport's null contract); a
            // failed query keeps the previous value — an unreadable
            // capability must not read as "unsupported" and neutralise a
            // control that works.
            try {
                val cameraManager =
                    context.getSystemService(Context.CAMERA_SERVICE) as android.hardware.camera2.CameraManager
                val logicalId = Camera2CameraInfo.from(camera.cameraInfo).cameraId
                val logical = captureSupportOf(cameraManager.getCameraCharacteristics(logicalId))
                val physicalId = selectedLensAtBuild?.physicalCameraId
                captureSupport = if (physicalId != null) {
                    logical.intersect(captureSupportOf(cameraManager.getCameraCharacteristics(physicalId)))
                } else {
                    logical
                }
                Log.d(TAG, "Capture support for camera $logicalId (physical=$physicalId): $captureSupport")
            } catch (e: Exception) {
                Log.w(TAG, "Failed to query capture support — keeping the previous capability lists", e)
            }

            val maxHalFps = captureSupport.targetFpsRanges?.maxOfOrNull { it.upper } ?: Int.MAX_VALUE
            if (activeSettings.frameRate > maxHalFps) {
                Log.i(
                    TAG,
                    "Requested ${activeSettings.frameRate} fps exceeds HAL max $maxHalFps fps; bound with $sessionFps",
                )
            }

            // Torch strength ceiling for the API 33+ per-level torch API.
            // Read from the BOUND camera's own characteristics — the same
            // camera whose flash unit backs enableTorch (the torch lives
            // on the logical camera, not the selected physical lens), so
            // the id is resolved the Camera2CameraInfo way rather than the
            // physical-lens fallback the sensor ranges above use. Null
            // (pre-33, no flash unit, missing key, failed query) means the
            // TorchStrengthPolicy ladder never calls the strength API and
            // plain enableTorch stays the whole story.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                camera.cameraInfo.hasFlashUnit()
            ) {
                try {
                    val cameraManager =
                        context.getSystemService(Context.CAMERA_SERVICE) as android.hardware.camera2.CameraManager
                    val torchChars =
                        cameraManager.getCameraCharacteristics(Camera2CameraInfo.from(camera.cameraInfo).cameraId)
                    _torchStrengthMaxLevel.value =
                        torchChars.get(CameraCharacteristics.FLASH_INFO_STRENGTH_MAXIMUM_LEVEL)
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to query torch strength max level", e)
                }
            } else {
                _torchStrengthMaxLevel.value = null
            }
            // The #16b triage line: a reported max of 1 means the HAL
            // drives no brightness ladder — any requested strength is a
            // plain on/off regardless of what the settings hold. One
            // INFO per bind pairs the ceiling with the persisted ask.
            Log.i(
                TAG,
                "Torch strength: device max=${_torchStrengthMaxLevel.value ?: "unsupported"}, " +
                    "requested=${activeSettings.torchStrength ?: "default"}",
            )
            return corrective
        }

        override fun postBindAppliesScheduled() = schedulePostBindControlsApply()

        override fun published(outcome: BindOutcome) {
            when (outcome) {
                // A successful bind CLAIMS camera readiness — CameraX 1.5's
                // bindToLifecycle returns before the camera opens, and a
                // while-in-use denial can still surface as an ERROR in the
                // camera state later. The service only used to post Ready
                // from initialize(), so a bind that recovered after a failure
                // left the state stuck on Error — the sticky UI rule then hid
                // a working camera behind the error screen, and the watchdog's
                // recovery verification (which reads Ready) failed even when
                // frames flowed. The claimed state stands until the observed
                // transitions correct it: [observeCameraOpenState] republishes
                // Ready on the actual open and Error on a policy denial.
                // [cameraOpenObserved] carries the difference between this
                // claim and a confirmed open.
                BindOutcome.Bound -> publishCameraState(CameraState.Ready, StateClaim.BIND_CLAIM)
                is BindOutcome.Failed ->
                    publishCameraState(CameraState.Error("Failed to start camera: ${outcome.message}"), StateClaim.BIND_CLAIM)
            }
        }
    }

    /** Drop the recording binding and restore the standard use-case combination. */
    fun unbindRecording() {
        rebindUseCases()
    }

    private fun getStreamingAnalysisResolution(captureResolution: Size): Size {
        val (width, height) = analysisSizeFor(
            captureResolution.width,
            captureResolution.height,
            streamTarget.width,
            streamTarget.height,
            streamTarget.aspect,
        )
        return Size(width, height)
    }

    /**
     * Records the preview demand and binds the standard session — through
     * the arbiter like every other entry. Under an exclusive session
     * (a recording holds the camera) the RebindCheck verdict is Noop: the
     * demand and the view above are recorded and nothing binds, so the
     * viewfinder stays dark until the recording's owed `unbindRecording()`
     * rebind attaches it. That is deliberate (and a change): the camera
     * screen's enter-effect re-runs this on every re-entry, ungated by
     * recording state, and the unconsulted bind this replaced ran a
     * standard bind whose `unbindAll` dropped the recording's
     * VideoCapture mid-clip. The on-device symptom of that old path is
     * unverified — the expectation is a CameraX source-inactive finalize
     * error on the recording — so this KDoc records the mechanism, not
     * an observed failure. Pinned by `CameraServiceLifecycleTest`.
     */
    @androidx.camera.camera2.interop.ExperimentalCamera2Interop
    fun startPreview(previewView: PreviewView) {
        val provider = ensureCameraProviderAvailable()
        if (provider == null) {
            Log.e(TAG, "startPreview: camera provider is unavailable")
            return
        }

        // One atomic demand write (the old two-statement write of the view and
        // the flag is one copy now): the view surface exists and the preview is
        // requested land together.
        val replacingReleasedView = sessionDemand.currentPreviewView == null && surfaceDetachedForStream
        updateDemand { it.copy(currentPreviewView = previewView, previewRequested = true) }
        Log.d(TAG, "startPreview: requested with selector=${_selectedLens.value.selector}, resolution=$currentResolution")

        val owner = getEffectiveLifecycleOwner()
        if (owner == null) {
            Log.e(TAG, "startPreview: no lifecycle owner available")
            return
        }

        // The demand just recorded makes the RebindCheck verdict a Rebind
        // (demand active) or the exclusive session's Noop — never Unbind.
        runVerdict(CameraSessionArbiter.Trigger.RebindCheck, "startPreview") { action ->
            when (action) {
                CameraSessionArbiter.CameraSessionAction.Noop -> {
                    Log.d(
                        TAG,
                        "startPreview: exclusive session active — preview demand and view recorded, binding deferred until the session's rebind",
                    )
                    true
                }
                is CameraSessionArbiter.BindingAction -> {
                    // Composition may supply the new view before ON_RESUME.
                    // Leave it detached until the activity is foreground again.
                    if (replacingReleasedView && canKeepStreamingPreview()) {
                        if (shouldAttachPreview()) attachStreamingSurface(previewView, "startPreview")
                        true
                    } else {
                        bindUseCases(provider, owner)
                    }
                }
                else -> true
            }
        }
    }

    fun stopPreview() {
        // One atomic demand write: preview demand AND the view reference are
        // dropped together (unlike onActivityStop, which detaches the surface
        // but keeps the view — the arbiter's ActivityStopping contract).
        updateDemand { it.copy(previewRequested = false, currentPreviewView = null) }
        preview?.surfaceProvider = null

        // One consult on the post-stop state: the old exclusive-session early
        // return is the arbiter's Noop now, and the no-demand unbind (or the
        // keep-alive rebind) is its shared ladder.
        runVerdict(CameraSessionArbiter.Trigger.RebindCheck, "stopPreview") { action ->
            when (action) {
                CameraSessionArbiter.CameraSessionAction.Noop -> {
                    Log.d(TAG, "stopPreview: preview released while exclusive session remains active")
                    true
                }
                is CameraSessionArbiter.BindingAction -> {
                    if (canKeepStreamingPreview()) {
                        // The view is gone. Dropping the bound Preview as well can
                        // renegotiate ImageAnalysis down to 1080p mid-stream.
                        surfaceDetachedForStream = true
                        Log.d(TAG, "stopPreview: kept streaming session without a view")
                        true
                    } else {
                        executeBinding(action)
                    }
                }
                else -> true
            }
        }
    }

    /**
     * The photo use case, under this photo's keep-alive ref — the one seam
     * every photo route (dashboard shutter, self-timer, Web API, automation,
     * detection auto-captures) acquires through. Whether the acquire also
     * REBUILDS the session is [PhotoCaptureSessionPolicy]'s verdict, read
     * before the ref lands: the first photo of a keep-alive span rebuilds
     * (that bind takes the session onto the keep-alive lifecycle, so its
     * capture survives the activity stopping under it); a photo joining a
     * held, live session rides it — a rebuild closes the camera under any
     * capture still in flight, which is how a background auto-photo used to
     * fail the user's shutter press. CameraX queues overlapping takePicture
     * calls on one photo use case itself.
     *
     * @return the use case to take the photo with, or null when no session
     * could provide one (the ref is released again).
     */
    fun acquirePhotoCapture(): ImageCapture? {
        val session = PhotoCaptureSessionPolicy.LiveSession(
            exclusiveSessionActive = sessionDemand.exclusiveSessionRefCount > 0,
            photoUseCaseBound = imageCapture != null,
            cameraLive = isCameraLive(liveCamera),
            keepAliveHeld = sessionDemand.keepAliveRefCount > 0,
        )
        val rebuild = PhotoCaptureSessionPolicy.acquireNeedsRebuild(session)
        // One line per photo: which verdict, and the facts a rebuild was read off.
        Log.d(
            TAG,
            if (rebuild) {
                "acquirePhotoCapture: rebuilding (exclusive=${session.exclusiveSessionActive}, " +
                    "photoBound=${session.photoUseCaseBound}, live=${session.cameraLive}, " +
                    "keepAliveHeld=${session.keepAliveHeld})"
            } else {
                "acquirePhotoCapture: riding the held live session"
            },
        )
        acquireKeepAlive()
        if (rebuild) rebindUseCases()
        return imageCapture?.also {
            outstandingPhotos++
            // A rebuilt session reads the rotation at its bind; a ridden one
            // was bound earlier, so a handheld device's turns since then
            // reach the photo here.
            it.targetRotation = captureTargetRotation()
        } ?: run {
            releaseKeepAlive()
            rebindUseCases()
            null
        }
    }

    /** The other half of the photo choreography: drop this photo's ref, and rebuild only if that ended the span. */
    fun releasePhotoCapture() {
        // Read before the release — the count with this photo's ref still in it.
        val rebuild = PhotoCaptureSessionPolicy.releaseNeedsRebuild(sessionDemand.keepAliveRefCount)
        outstandingPhotos = (outstandingPhotos - 1).coerceAtLeast(0)
        releaseKeepAlive()
        if (rebuild || (outstandingPhotos == 0 && deferredEffectBind)) {
            deferredEffectBind = false
            rebindUseCases()
        }
    }

    /**
     * The standing camera is pending, opening or open with no error — the
     * session a photo can ride. Not closing, closed or failed: those still
     * rebuild.
     */
    private fun isCameraLive(cam: Camera?): Boolean {
        val state = cam?.cameraInfo?.cameraState?.value ?: return false
        return state.error == null && state.type != CameraXCameraState.Type.CLOSING &&
            state.type != CameraXCameraState.Type.CLOSED
    }

    /**
     * The standard CameraX bind — one [SessionBindExecutor] run over the
     * STANDARD plan, with [SessionBindEffects] supplying the build, the
     * capability reads, and the publication. @return true when the bind
     * landed ([CameraState.Ready] — the same fact the camera UI reads),
     * false on either failure path (a use-case combination no combination
     * ladder can satisfy, or the OS denying the open — the locked device's
     * while-in-use policy). The state write stays the single truth; the
     * return only propagates it to programmatic callers.
     *
     * A successful bind that owes a corrective rebind (the capability read
     * changed the effective photo config — see
     * [SessionBindEffects.capabilitiesRead]) runs one more standard bind
     * through [rebindUseCases], whose own publication already carries the
     * outcome; a skipped corrective (an exclusive session started
     * meanwhile) still claims Ready, exactly as the inline code fell
     * through to its claim. An exception escaping the executor (a
     * capability read failing outside its guarded sections) publishes
     * Error and returns false, as the old outer catch did — without
     * clearing the bound session.
     */
    @androidx.camera.camera2.interop.ExperimentalCamera2Interop
    private fun bindUseCases(
        provider: ProcessCameraProvider,
        owner: LifecycleOwner,
    ): Boolean {
        Log.d(TAG, "bindUseCases: selector=${_selectedLens.value.selector}, resolution=$currentResolution, attachPreview=${shouldAttachPreview()}")

        val effects = SessionBindEffects(provider)
        val executor = SessionBindExecutor { bindingFactory(provider) { _selectedLens.value.selector } }
        val relay = if (owner !== keepAliveLifecycle && sessionDemand.previewRequested &&
            owner.lifecycle.currentState in listOf(Lifecycle.State.STARTED, Lifecycle.State.RESUMED)
        ) PreviewLifecycle(owner) else null
        val bound = try {
            val plan = BindChoreography.sessionBindPlan(BindChoreography.SessionKind.STANDARD)
            executor.run(plan, relay ?: owner, effects).also { success ->
                if (success) previewLifecycle = relay else relay?.dispose()
            }
        } catch (e: Exception) {
            relay?.dispose()
            Log.e(TAG, "bindUseCases: failed to bind camera", e)
            publishCameraState(CameraState.Error("Failed to start camera: ${e.message}"), StateClaim.BIND_CLAIM)
            return false
        }
        if (!bound && effects.correctiveRebindOwed) {
            // Deferred from the capability read: rebuild once so the
            // ImageCapture matches the effective photo config. The
            // corrective bind's verdict propagates — it already published
            // Ready or Error, and re-claiming Ready here after a failed
            // corrective would stomp that honest Error.
            val rebound = rebindUseCases()
            if (rebound) {
                publishCameraState(CameraState.Ready, StateClaim.BIND_CLAIM)
            }
            return rebound
        }
        return bound
    }

    private fun clearBoundUseCases() {
        clearPreviewLifecycle()
        stopTorchObservation()
        stopCameraOpenObservation()
        preview?.surfaceProvider = null
        preview = null
        imageCapture = null
        imageAnalysis = null
        streamBinding = null
        liveCamera = null
        boundFpsRange = null
        boundPhotoConfig = null
        // Unbound camera = torch dark: the live fact dies with the session,
        // and the driven strength / live-only override go with it (TorchState's KDoc).
        synchronized(torchLock) {
            drivenTorchStrengthLevel = null
            torchDrivenOn = false
            liveTorchOverride = null
            torchSettlePending = false
            pendingHardwareTorchTarget = null
            torchDriveToken++
        }
        _torchState.value = TorchState.Off
    }

    /**
     * The device RAW verdict: ImageCaptureCapabilities' supported output
     * formats on the bound camera. Fail-closed — a capability query error
     * means no RAW.
     */
    private fun rawCaptureSupported(info: CameraInfo): Boolean = try {
        ImageCapture.getImageCaptureCapabilities(info)
            .supportedOutputFormats
            .contains(ImageCapture.OUTPUT_FORMAT_RAW_JPEG)
    } catch (e: Exception) {
        Log.w(TAG, "RAW capability query failed", e)
        false
    }

    /**
     * Queries [CaptureSupport] before building use cases so the bind-time
     * fps range is already folded to the selected lens's capabilities; falls
     * back to the last known [captureSupport] if the provider has no infos or
     * the characteristics lookup fails.
     */
    @androidx.camera.camera2.interop.ExperimentalCamera2Interop
    private fun queryPreBindSupport(
        provider: ProcessCameraProvider,
        physicalCameraId: String?,
    ): CaptureSupport = try {
        val info = _selectedLens.value.selector.filter(provider.availableCameraInfos).firstOrNull()
            ?: return captureSupport
        val logicalId = Camera2CameraInfo.from(info).cameraId
        val cameraManager =
            context.getSystemService(Context.CAMERA_SERVICE) as android.hardware.camera2.CameraManager
        val logical = captureSupportOf(cameraManager.getCameraCharacteristics(logicalId))
        if (physicalCameraId != null) {
            logical.intersect(captureSupportOf(cameraManager.getCameraCharacteristics(physicalCameraId)))
        } else {
            logical
        }
    } catch (_: Exception) {
        captureSupport
    }

    /**
     * One camera's camera2 "available" lists as [CaptureSupport] —
     * translation only: each list read into its set, a key the device did
     * not publish left null (unknown = unrestricted, the type's contract).
     * What the lists mean for a plan is [CameraControlPlan]'s decision.
     */
    private fun captureSupportOf(chars: CameraCharacteristics): CaptureSupport = CaptureSupport(
        sceneModes = chars.get(CameraCharacteristics.CONTROL_AVAILABLE_SCENE_MODES)?.toSet(),
        aeModes = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_MODES)?.toSet(),
        awbModes = chars.get(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES)?.toSet(),
        afModes = chars.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)?.toSet(),
        opticalStabilizationModes =
            chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)?.toSet(),
        videoStabilizationModes =
            chars.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES)?.toSet(),
        manualPostProcessing = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
            ?.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_POST_PROCESSING),
        targetFpsRanges = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
            ?.map { CaptureSupport.FpsRange(it.lower, it.upper) }
            ?.toSet(),
    )

    fun switchCamera() {
        val lenses = _availableLenses.value
        if (lenses.isEmpty()) {
            // Fallback to simple front/back toggle — the pure LensInventory's.
            // One SelectedLens write; the index is meaningless while the
            // inventory is empty and is left as-is.
            val (selector, frontFacing) = LensInventory.fallbackSelector(_selectedLens.value.isFront)
            _selectedLens.value = _selectedLens.value.copy(selector = selector, isFront = frontFacing)
            val previewView = sessionDemand.currentPreviewView
            if (previewView != null) {
                startPreview(previewView)
            } else {
                // Headless switch (preview hidden): rebind to the new selector
                // only while the camera is free — one arbiter consult.
                runVerdict(CameraSessionArbiter.Trigger.RebindIfFree, "switchCamera") { action ->
                    if (action is CameraSessionArbiter.BindingAction) executeBinding(action) else true
                }
            }
            return
        }

        // Cycle to next lens
        selectLens(LensInventory.nextIndex(_selectedLens.value.index, lenses.size))
    }

    private val analysisExecutor by lazy {
        java.util.concurrent.Executors.newSingleThreadExecutor { r ->
            Thread(r, "FrameAnalysis").apply { isDaemon = true; priority = Thread.NORM_PRIORITY + 1 }
        }
    }

    private val frameConvertExecutor by lazy {
        java.util.concurrent.Executors.newSingleThreadExecutor { r ->
            Thread(r, "FrameConvert").apply { isDaemon = true; priority = Thread.NORM_PRIORITY + 1 }
        }
    }

    private class RawFrameSlot {
        var width = 0
        var height = 0
        var rotation = 0
        var timestampNs = 0L
        var yRowStride = 0
        var yPixelStride = 0
        var uRowStride = 0
        var uPixelStride = 0
        var vRowStride = 0
        var vPixelStride = 0
        var nv21Ready = false
        var yBytes = ByteArray(0)
        var uBytes = ByteArray(0)
        var vBytes = ByteArray(0)
    }

    // Triple-buffered raw plane slots: FrameAnalysis owns writeSlotIdx (copies
    // raw plane slices + closes ImageProxy immediately), FrameConvert owns
    // readSlotIdx, and pendingSlotIdx bridges them under rawSlotLock.
    private val rawSlotLock = Any()
    private val emptyPlane = ByteArray(0)
    private val rawSlots = Array(3) { RawFrameSlot() }
    private var writeSlotIdx = 0
    private var pendingSlotIdx = 1
    private var readSlotIdx = 2
    private var hasPendingRawFrame = false
    private var convertWorkerScheduled = false

    private var consecutiveFrameErrors = 0
    private var lastFrameErrorTime = 0L

    private val planeCopyTime = FrameTimingProbe("camera.copy")
    private val conversionTime = FrameTimingProbe("camera.nv21")

    private fun processFrame(imageProxy: ImageProxy) {
        try {
            val crop = imageProxy.cropRect
            val width = crop.width()
            val height = crop.height()
            val rotation = imageProxy.imageInfo.rotationDegrees
            val timestampNs = imageProxy.imageInfo.timestamp
            // The freshest sensor-to-display rotation the analysis stream saw —
            // the capture/recording target-rotation computation reads it, so a
            // locked-orientation still matches the streams even when the
            // display's own rotation is not what the mount suggests.
            lastSensorRotationDegrees = rotation

            val copyStart = FrameTimingProbe.start()
            if (width >= 2 && height >= 2 && copyPlanesIntoPendingSlot(imageProxy, crop, width, height, rotation, timestampNs)) {
                planeCopyTime.finish(copyStart)
                return
            }

            val yuvData = yuvToNv21(imageProxy)
            if (yuvData != null) {
                dispatchNv21Frame(yuvData, width, height, rotation, timestampNs)
            }
        } catch (e: Exception) {
            recordFrameError(e)
        } finally {
            imageProxy.close()
        }
    }

    private fun copyPlanesIntoPendingSlot(
        image: ImageProxy,
        crop: android.graphics.Rect,
        width: Int,
        height: Int,
        rotation: Int,
        timestampNs: Long,
    ): Boolean {
        val planes = image.planes
        if (planes.size < 3) return false
        val yPlane = planes[0]
        val uPlane = planes[1]
        val vPlane = planes[2]

        val yRowStride = yPlane.rowStride
        val yPixelStride = yPlane.pixelStride
        val uRowStride = uPlane.rowStride
        val uPixelStride = uPlane.pixelStride
        val vRowStride = vPlane.rowStride
        val vPixelStride = vPlane.pixelStride

        val yStart = crop.top * yRowStride + crop.left * yPixelStride
        val yNeeded = (height - 1) * yRowStride + (width - 1) * yPixelStride + 1
        val uvWidth = width / 2
        val uvHeight = height / 2
        val uvCropTop = crop.top / 2
        val uvCropLeft = crop.left / 2
        val uStart = uvCropTop * uRowStride + uvCropLeft * uPixelStride
        val uNeeded = (uvHeight - 1) * uRowStride + (uvWidth - 1) * uPixelStride + 1
        val vStart = uvCropTop * vRowStride + uvCropLeft * vPixelStride
        val vNeeded = (uvHeight - 1) * vRowStride + (uvWidth - 1) * vPixelStride + 1

        val yBuf = yPlane.buffer
        val uBuf = uPlane.buffer
        val vBuf = vPlane.buffer
        if (yBuf.limit() < yStart + yNeeded ||
            uBuf.limit() < uStart + uNeeded ||
            vBuf.limit() < vStart + vNeeded
        ) {
            return false
        }

        val slot = rawSlots[writeSlotIdx]
        // Fill the final NV21 luma directly. A superseded pending frame can reuse
        // its storage, but a published buffer must never return to the slot pool.
        val packedY = yPixelStride == 1 && yRowStride == width && width % 2 == 0 && height % 2 == 0
        if (packedY) {
            val frameSize = yNeeded + yNeeded / 2
            if (slot.yBytes.size != frameSize) slot.yBytes = ByteArray(frameSize)
        } else if (slot.yBytes.size < yNeeded) {
            slot.yBytes = ByteArray(yNeeded)
        }
        val yDup = yBuf.duplicate()
        yDup.position(yStart)
        yDup.get(slot.yBytes, 0, yNeeded)

        // Consume direct planes before closing the proxy. Reset on every slot reuse.
        slot.nv21Ready = packedY && uPixelStride == 2 && vPixelStride == 2 &&
            uRowStride == vRowStride && NeonRotation.tryPackChroma(
                uBuf, uStart, vBuf, vStart, slot.yBytes, width, height, uRowStride,
            )
        if (!slot.nv21Ready) {
            if (slot.uBytes.size < uNeeded) slot.uBytes = ByteArray(uNeeded)
            if (slot.vBytes.size < vNeeded) slot.vBytes = ByteArray(vNeeded)
            val uDup = uBuf.duplicate()
            uDup.position(uStart)
            uDup.get(slot.uBytes, 0, uNeeded)

            val vDup = vBuf.duplicate()
            vDup.position(vStart)
            vDup.get(slot.vBytes, 0, vNeeded)
        }

        slot.width = width
        slot.height = height
        slot.rotation = rotation
        slot.timestampNs = timestampNs
        slot.yRowStride = yRowStride
        slot.yPixelStride = yPixelStride
        slot.uRowStride = uRowStride
        slot.uPixelStride = uPixelStride
        slot.vRowStride = vRowStride
        slot.vPixelStride = vPixelStride

        val shouldSchedule: Boolean
        synchronized(rawSlotLock) {
            val prevPending = pendingSlotIdx
            pendingSlotIdx = writeSlotIdx
            writeSlotIdx = prevPending
            hasPendingRawFrame = true
            shouldSchedule = !convertWorkerScheduled
            if (shouldSchedule) convertWorkerScheduled = true
        }
        if (shouldSchedule) {
            frameConvertExecutor.execute(::drainRawFrames)
        }
        return true
    }

    private fun drainRawFrames() {
        while (true) {
            val slot: RawFrameSlot
            synchronized(rawSlotLock) {
                if (!hasPendingRawFrame) {
                    convertWorkerScheduled = false
                    return
                }
                val prevRead = readSlotIdx
                readSlotIdx = pendingSlotIdx
                pendingSlotIdx = prevRead
                hasPendingRawFrame = false
                slot = rawSlots[readSlotIdx]
            }
            try {
                val convertStart = FrameTimingProbe.start()
                val yuvData = if (slot.nv21Ready) slot.yBytes else YuvConverter.rawPlanesToNv21(
                    yBytes = slot.yBytes,
                    uBytes = slot.uBytes,
                    vBytes = slot.vBytes,
                    yRowStride = slot.yRowStride,
                    yPixelStride = slot.yPixelStride,
                    uRowStride = slot.uRowStride,
                    uPixelStride = slot.uPixelStride,
                    vRowStride = slot.vRowStride,
                    vPixelStride = slot.vPixelStride,
                    width = slot.width,
                    height = slot.height,
                    takeYBuffer = slot.width % 2 == 0 && slot.height % 2 == 0,
                )
                conversionTime.finish(convertStart)
                if (yuvData != null) {
                    if (yuvData === slot.yBytes) slot.yBytes = emptyPlane
                    dispatchNv21Frame(yuvData, slot.width, slot.height, slot.rotation, slot.timestampNs)
                }
            } catch (e: Exception) {
                recordFrameError(e)
            }
        }
    }

    /**
     * Hands one converted frame to the listeners. The array is freshly
     * allocated per frame and never written again, so a listener may keep it
     * past the callback — the streaming manager retains it as the ML gate's
     * analysis frame.
     */
    private fun dispatchNv21Frame(
        yuvData: ByteArray,
        width: Int,
        height: Int,
        rotation: Int,
        timestampNs: Long,
    ) {
        consecutiveFrameErrors = 0
        timestampedFrameListener?.invoke(yuvData, width, height, rotation, timestampNs)
        frameListener?.invoke(yuvData, width, height, rotation)
        proToolsFrameListener?.invoke(yuvData, width, height, rotation)
    }

    private fun recordFrameError(e: Exception) {
        // The window/threshold verdicts are the pure FrameErrorPolicy's;
        // this callback only keeps the counter and the last-error stamp.
        val now = System.currentTimeMillis()
        if (FrameErrorPolicy.streakExpired(now, lastFrameErrorTime)) {
            consecutiveFrameErrors = 0
        }
        consecutiveFrameErrors++
        Log.e(TAG, "Frame processing error #${consecutiveFrameErrors}", e)
        // Consulted against the PREVIOUS stamp so the policy's window
        // verdict is meaningful; the stamp advances after the verdict.
        if (FrameErrorPolicy.shouldRecover(consecutiveFrameErrors, now, lastFrameErrorTime)) {
            Log.w(TAG, "Too many frame errors, attempting recovery")
            consecutiveFrameErrors = 0
            triggerAutoRecovery()
        }
        lastFrameErrorTime = now
    }

    private fun triggerAutoRecovery() {
        try {
            runVerdict(CameraSessionArbiter.Trigger.RebindIfFree, "triggerAutoRecovery") { action ->
                if (action is CameraSessionArbiter.BindingAction) {
                    executeBinding(action).also {
                        Log.d(TAG, "Auto-recovery: rebind use cases attempted")
                    }
                } else {
                    true
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Auto-recovery: rebind failed", e)
            publishCameraState(CameraState.Error("Camera error, please restart the app"), StateClaim.RECOVERY)
        }
    }

    private fun yuvToNv21(image: ImageProxy): ByteArray? {
        val planes = image.planes
        if (planes.size < 3) return null

        val yPlane = planes[0]
        val uPlane = planes[1]
        val vPlane = planes[2]
        val crop = image.cropRect

        return YuvConverter.yuvToNv21(
            yBuffer = yPlane.buffer,
            uBuffer = uPlane.buffer,
            vBuffer = vPlane.buffer,
            yRowStride = yPlane.rowStride,
            yPixelStride = yPlane.pixelStride,
            uRowStride = uPlane.rowStride,
            uPixelStride = uPlane.pixelStride,
            vRowStride = vPlane.rowStride,
            vPixelStride = vPlane.pixelStride,
            width = crop.width(),
            height = crop.height(),
            cropLeft = crop.left,
            cropTop = crop.top,
        )
    }

    private var pendingResolution: Size? = null
    private var currentResolution: Size = Size(1920, 1080)
    // Publish one immutable snapshot from the bind thread. Status requests
    // must never query a mutable CameraX use case on the HTTP worker.
    internal data class StreamBinding(val targetMaxFps: Int?, val analysisSize: String?)

    @Volatile internal var streamBinding: StreamBinding? = null
        private set

    internal var boundFpsRange: Range<Int>? = null

    /** The analysis stream's latest sensor-to-display rotation (degrees); the default covers the pre-first-frame bind. */
    @Volatile private var lastSensorRotationDegrees = 0

    /**
     * The target rotation stills and recordings bind with so the file carries
     * exactly the effective output rotation the streams show (issue #6): the
     * pure [OutputRotationPolicy.targetRotationDegrees] inversion, fed by the
     * current settings, the freshest sensor rotation, and the display's
     * rotation. Recomputed on every bind — a locked mount keeps its constant,
     * a handheld device picks the orientation up at the next rebind.
     */
    fun captureTargetRotation(): Int {
        val settings = activeSettings
        val effective = OutputRotationPolicy.effectiveRotation(
            lastSensorRotationDegrees,
            settings.outputRotation,
            settings.orientationLocked,
        )
        val displayDegrees = OutputRotationPolicy.displayRotationDegrees(currentDisplayRotation())
        return OutputRotationPolicy.surfaceRotationFromDegrees(
            OutputRotationPolicy.targetRotationDegrees(lastSensorRotationDegrees, displayDegrees, effective)
        )
    }

    private fun currentDisplayRotation(): Int = try {
        val displayManager = context.getSystemService(Context.DISPLAY_SERVICE) as android.hardware.display.DisplayManager
        displayManager.getDisplay(android.view.Display.DEFAULT_DISPLAY)?.rotation ?: android.view.Surface.ROTATION_0
    } catch (_: Exception) {
        android.view.Surface.ROTATION_0
    }

    @androidx.annotation.OptIn(androidx.camera.camera2.interop.ExperimentalCamera2Interop::class)
    /**
     * The streaming analysis tier, applied by the Settings Applier when the
     * encode resolution moves. Mirrors the output-rotation seam: a free
     * camera rebinds now, a busy one picks the change up at the next natural
     * rebind — [getStreamingAnalysisResolution] reads the field live, so
     * nothing needs parking.
     */
    suspend fun setStreamTarget(target: StreamTarget) {
        if (target == streamTarget) return
        streamTarget = target
        runVerdictMainRechecked(CameraSessionArbiter.Trigger.RebindIfFree, "setStreamTarget") {
            Log.d(TAG, "setStreamTarget: deferring $target rebind until next active session")
        }
    }

    /**
     * Wire the torch-fact save path the untouched-write torch convergence
     * persists through. Called by the Settings Applier at start — the one
     * owner of "persisted settings → runtime" — so the converged fact
     * reaches the store as a field-level write on the disk truth, not as a
     * whole-document snapshot of this service's applied view (issue #25).
     */
    fun setTorchFactPersister(persister: suspend (Boolean) -> Unit) {
        persistTorchFact = persister
    }

    /**
     * The wholesale settings apply — and the ONE place the "did this write
     * touch torch?" verdict is computed, because this is the only seam that
     * sees both the previously applied snapshot ([activeSettings]) and the
     * new one. The torch pair ([CameraSettings.torchEnabled] +
     * [CameraSettings.torchStrength]) decides:
     *
     *  - FIRST apply (nothing committed yet — cold start): everything
     *    applies verbatim, so a restart re-lights from the stored intent.
     *  - [torchIntent] declared (the automation `torch` action, through the
     *    applier's intent-honored apply): the write IS a torch request — it
     *    applies and commits as written, LED included, even when the pair
     *    already equals the previously applied snapshot. A snapshot can
     *    carry the requested value while the LED sits opposite (a live-only
     *    flip after an earlier convergence): the pair diff then reads
     *    "untouched" and the untouched branch would converge the request
     *    away toward the live fact instead of moving the LED (the
     *    0.2.3-beta.1 on-device repro, issue #21). Only an explicit intent
     *    escapes that ambiguity — a carry whose pair happens to equal the
     *    snapshot must still converge, or an untouched save would stomp a
     *    live-only lit LED (the #16 guarantee below).
     *  - Torch pair MOVED: an explicit torch write — the in-app quick-setting
     *    toggle, a scheduler torch action, a test-restore undo — is applied
     *    and committed as written, LED included.
     *  - Torch pair UNCHANGED: this write does not touch torch, so the
     *    stored intent converges to the live LED fact ([isTorchOn]) through
     *    ONE field-level write on the wired [setTorchFactPersister] save
     *    path — and the LED-driving below runs per the CONVERGED value,
     *    because driving per the raw value would extinguish a live-only lit
     *    LED (the web torch route and the deterrence coordinator diverge
     *    from the stored pair by design).
     *
     * This replaces the per-writer convergence protocol — the since-deleted
     * `CameraSettings.convergeTorch` plus a transform-diff verdict in
     * CameraSettingsEditor, a live-fact snapshot in SettingsWebHandler's
     * camera-section rebuild, and an action-type verdict in
     * AutomationActionExecutor: three writers each re-deriving the same
     * invariant, and three consecutive fixes to it (22fe040, e84b36d,
     * 565a690; issue #16's dashboard-save-kills-the-LED repro) before the
     * verdict moved to its single owner here. A write built from a stale
     * base can still read as untouched while the LED has since been flipped
     * live-only; the convergence then restates the live fact, which is the
     * same document the next untouched write would store anyway.
     *
     * The LED-driving side is untouched: [applyCameraControls]' torch branch
     * re-asserts torch on every controls apply (what makes torch survive
     * camera rebinds) and honors [torchDrivenOn] — never extinguishing a
     * torch lit by the system flashlight tile.
     */
    suspend fun applySettings(settings: CameraSettings, torchIntent: Boolean? = null) {
        val boundSettings: CameraSettings
        val resolution: TorchConvergencePolicy.ApplyResolution
        synchronized(torchLock) {
            boundSettings = activeSettings
            resolution = TorchConvergencePolicy.resolveApply(
                settings = settings,
                boundSettings = boundSettings,
                settingsEverApplied = settingsEverApplied,
                torchIntent = torchIntent,
                hasBoundCamera = liveCamera != null,
                liveTorchOn = isTorchOn(),
                liveTorchOverride = liveTorchOverride,
                torchSettlePending = torchSettlePending,
                pendingHardwareTorchTarget = pendingHardwareTorchTarget,
            )
            if (resolution.clearLiveTorchOverride) {
                liveTorchOverride = null
            }
            settingsEverApplied = true
            activeSettings = resolution.effective
        }
        val effective = resolution.effective
        val persistFact = resolution.persistTorchFact
        if (persistFact != null) {
            val torchPersister = persistTorchFact
            if (torchPersister == null) {
                Log.w(TAG, "applySettings: no torch fact persister wired; torch convergence not persisted")
            } else {
                Log.d(
                    TAG,
                    "applySettings: torch untouched — converging stored intent to the live fact (on=$persistFact)",
                )
                // The write carries only the LED fact; the store's field
                // write folds it into the disk truth (issue #25 — the
                // old whole-snapshot write could clobber a concurrent
                // camera write).
                torchPersister(persistFact)
            }
        }
        // The three-axis rebind matrix (rotation / frame rate / resolution) is
        // the pure [CameraApplyPlanPolicy] verdict; this loop executes its
        // steps sequentially, each behind a FRESH arbiter consult (demand
        // freshness must survive each step's Main hop — no up-front verdict).
        // The ImageCapture bakes the output rotation in at bind time and
        // SessionConfig.setFrameRateRange is baked at bind time too, so those
        // axes rebind here when free and pick the change up at the next
        // natural rebind when busy (the builder reads [activeSettings] live);
        // the resolution step assigns [currentResolution] pre-consult, parks
        // on a denied consult, and on a binding verdict applies controls and
        // returns (its apply-and-return flag) instead of falling through.
        val boundFps = boundFpsRange?.let { CaptureSupport.FpsRange(it.lower, it.upper) }
        val nextFpsRange = boundFps?.let {
            val nextPlan = CameraControlPlan.from(
                effective,
                _availableIsoRange.value,
                sensorExposureTimeRange,
                captureSupport,
            )
            CaptureSupport.FpsRange(nextPlan.fpsLower, nextPlan.fpsUpper)
        }
        val plan = CameraApplyPlanPolicy.plan(
            CameraApplyPlanPolicy.Inputs(
                bound = boundSettings,
                effective = effective,
                currentResolution = CameraApplyPlanPolicy.ResSize(
                    currentResolution.width,
                    currentResolution.height,
                ),
                effectiveResolution = CameraApplyPlanPolicy.ResSize(
                    effective.resolution.size.width,
                    effective.resolution.size.height,
                ),
                boundFpsRange = boundFps,
                nextFpsRange = nextFpsRange,
            )
        )
        for (step in plan.steps) {
            val prepared = prepareApplyPlanStep(step, plan)
            if (prepared is PreparedApplyStep.Bind) {
                withContext(Dispatchers.Main) {
                    executeBindingUnlessExclusiveStarted(prepared.action)
                }
                if (step is CameraApplyPlanPolicy.Step.ParkResolution &&
                    plan.resolutionRebindAppliesControlsAndReturns
                ) {
                    applyCameraControls(effective, forceFocusReapply = false)
                    return
                }
            }
        }

        applyCameraControls(effective, forceFocusReapply = false)
    }

    /** The prepared half of one apply-plan step: bind [action] now, or nothing to bind. */
    private sealed interface PreparedApplyStep {
        data class Bind(val action: CameraSessionArbiter.BindingAction) : PreparedApplyStep
        data object Continue : PreparedApplyStep
    }

    /**
     * The one per-step consult + state transitions for both apply paths
     * ([applySettings]' plan loop and [applyPendingResolution]'s flush): a
     * FRESH [CameraSessionArbiter] verdict per step, the pre-consult
     * `currentResolution` assignment on the resolution step, the park on a
     * denied resolution consult, and the clear-then-assign on a flush the
     * arbiter allows. Only the binding *performance* differs by caller
     * threading and stays outside: the apply loop hops to Main behind the
     * exclusive-session recheck ([executeBindingUnlessExclusiveStarted]),
     * while the flush runs on its caller's (Main) thread straight through
     * [executeBinding] — the consult and the bind are then one uninterruptible
     * turn, so no recheck window opens. Denied steps log their deferral here
     * and consult nothing further; a denied step never stops later steps.
     */
    private fun prepareApplyPlanStep(
        step: CameraApplyPlanPolicy.Step,
        plan: CameraApplyPlanPolicy.Plan,
    ): PreparedApplyStep {
        if (step is CameraApplyPlanPolicy.Step.ParkResolution && plan.updateCurrentResolution) {
            currentResolution = Size(step.size.width, step.size.height)
        }
        val action = consultVerdict(
            CameraSessionArbiter.Trigger.RebindIfFree
        ) as? CameraSessionArbiter.BindingAction
        if (action == null) {
            when (step) {
                CameraApplyPlanPolicy.Step.RebindRotation ->
                    Log.d(TAG, "applySettings: deferring output-rotation rebind until next active session")
                CameraApplyPlanPolicy.Step.RebindFps ->
                    Log.d(TAG, "applySettings: deferring frame-rate rebind until next active session")
                is CameraApplyPlanPolicy.Step.ParkResolution -> {
                    pendingResolution = Size(step.size.width, step.size.height)
                    Log.d(TAG, "applySettings: deferring resolution change until next active session")
                }
                is CameraApplyPlanPolicy.Step.FlushPendingResolution ->
                    Log.d(TAG, "applyPendingResolution: camera busy; resolution ${step.size} stays parked")
            }
            return PreparedApplyStep.Continue
        }
        if (step is CameraApplyPlanPolicy.Step.FlushPendingResolution) {
            // The consult already landed BEFORE clearing (above): a denied
            // verdict keeps the change parked for a later resume's flush, and
            // [currentResolution] stays on the bound size so the settings path
            // keeps seeing the change as pending.
            pendingResolution = null
            currentResolution = Size(step.size.width, step.size.height)
        }
        return PreparedApplyStep.Bind(action)
    }

    fun applyPendingResolution() {
        val res = pendingResolution ?: return
        val plan = CameraApplyPlanPolicy.pendingResolutionPlan(
            CameraApplyPlanPolicy.ResSize(res.width, res.height),
        )
        val step = plan.steps.single()
        when (val prepared = prepareApplyPlanStep(step, plan)) {
            is PreparedApplyStep.Bind -> {
                executeBinding(prepared.action)
                Log.d(TAG, "applyPendingResolution: applied deferred resolution $res")
            }
            PreparedApplyStep.Continue -> Unit
        }
    }

    /**
     * The one post-bind controls-apply scheduler, shared by every session
     * producer ([bindUseCases] and [bindRecording]): one apply per
     * [ControlsApplyPolicy] rung, each re-asserting [activeSettings] with
     * [forceFocusReapply] so a fresh bind's metering state matches too. Each
     * rung carries the [bindGeneration] it was scheduled under, and the fire
     * time consults [BindChoreography.rungAction]: a rung landing after a
     * newer bind drops itself — the new bind schedules its own rungs, and
     * this rung's force-focus reapply would otherwise cancel a tap-to-focus
     * on the session that replaced it — while a surviving apply still
     * resolves its target at fire time through [liveCamera], so a rung
     * landing after an unbind is a caught-exception no-op.
     */
    private fun schedulePostBindControlsApply() {
        val generation = bindGeneration
        BindChoreography.postBindRungs(generation, ControlsApplyPolicy.applyDelaysMs()).forEach { rung ->
            controlsHandler.postDelayed({
                if (BindChoreography.rungAction(rung, bindGeneration) ==
                    BindChoreography.RungAction.ApplyControls
                ) {
                    applyCameraControls(activeSettings, forceFocusReapply = true)
                }
            }, rung.delayMs)
        }
    }

    @androidx.annotation.OptIn(androidx.camera.camera2.interop.ExperimentalCamera2Interop::class)
    private fun applyCameraControls(settings: CameraSettings, forceFocusReapply: Boolean) {
        // The live session is the target — during a recording bind [liveCamera]
        // carries the recording session's instance, and every settings emission
        // (dashboard PUT via the Settings Applier, on-device editor) must reach
        // the session actually running.
        val cam = liveCamera ?: return

        try {
            cam.cameraControl.setZoomRatio(clampZoom(settings.zoomRatio, cam))
        } catch (e: Exception) {
            Log.w(TAG, "Zoom failed", e)
        }

        try {
            if (cam.cameraInfo.hasFlashUnit()) {
                synchronized(torchLock) {
                    val target = TorchConvergencePolicy.resolveControlTarget(settings, liveTorchOverride)
                    if (target.enabled) {
                        // Per-level torch strength (API 33+): the strength call
                        // itself switches the flash on, so it replaces — rather
                        // than follows — enableTorch(true). Calling enableTorch
                        // first flashed the default level and then stepped it.
                        // The policy's null verdict (unsupported SDK, single-level
                        // flash, unknown max) or a failed drive falls back to the
                        // binary torch, so light always reaches the subject.
                        val levelApplied = target.strength != null &&
                            applyTorchStrength(cam, target.strength)
                        if (!levelApplied) {
                            drivenTorchStrengthLevel = null
                            val future = cam.cameraControl.enableTorch(true)
                            armPendingHardwareTorchLocked(cam, targetOn = true, future = future)
                        } else {
                            armPendingHardwareTorchLocked(cam, targetOn = true, future = null)
                        }
                        torchDrivenOn = true
                    } else if (torchDrivenOn) {
                        // Only extinguish a torch this service lit — see
                        // [torchDrivenOn]. The level this apply drove feeds
                        // [torchState] and dies with the off state.
                        drivenTorchStrengthLevel = null
                        val future = cam.cameraControl.enableTorch(false)
                        armPendingHardwareTorchLocked(cam, targetOn = false, future = future)
                        torchDrivenOn = false
                    }
                    // Only a post-bind settle apply (OPEN edge or timed post-bind
                    // rung, both of which pass forceFocusReapply = true) ends the
                    // bind settle window; a synchronous apply inside applySettings
                    // right after a rebind lands inside CameraX's bind window.
                    if (forceFocusReapply) {
                        torchSettlePending = false
                    }
                }
            } else if (forceFocusReapply) {
                synchronized(torchLock) {
                    torchSettlePending = false
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Torch failed", e)
        }

        try {
            val expState = cam.cameraInfo.exposureState
            // Clamp-and-skip is the plan's decision; null means the device
            // already sits on the requested index.
            CameraControlPlan.exposureIndex(
                settings,
                expState.exposureCompensationRange.lower,
                expState.exposureCompensationRange.upper,
                expState.exposureCompensationIndex,
            )?.let { cam.cameraControl.setExposureCompensationIndex(it) }
        } catch (e: Exception) {
            Log.w(TAG, "Exposure compensation failed", e)
        }

        // Center AF/AE metering only re-fires when the focus-relevant fields
        // moved (or after a fresh bind): a plain settings apply — every
        // slider tick reaches here twice — must not cancel a deliberate
        // tap-to-focus. The re-fire verdict lives in FocusApplyPolicy; which
        // metering fires per focus mode lives in CameraControlPlan.
        if (forceFocusReapply || FocusApplyPolicy.needsReapply(lastFocusApplied, settings)) {
            try {
                startMetering(
                    cam,
                    0.5f,
                    0.5f,
                    CameraControlPlan.meteringOnApply(settings.focusMode),
                )
                lastFocusApplied = settings
            } catch (e: Exception) {
                Log.w(TAG, "Focus failed", e)
            }
        }

        // The decisions live in the pure, tested CameraControlPlan; this is
        // translation only — ONE bundle, ONE submit. CameraX's
        // setCaptureRequestOptions REPLACES the session's whole option set
        // (it clears everything set, then applies), so a per-group split is
        // the regression this closes (issue #25): a value the device cannot
        // take is retired inside the plan instead — validate, never split.
        val plan = CameraControlPlan.from(
            settings,
            _availableIsoRange.value,
            sensorExposureTimeRange,
            captureSupport,
        )
        if (plan.unsupported.isNotEmpty()) {
            Log.i(TAG, "Capture options not supported by this camera: ${plan.unsupported.joinToString()}")
        }

        try {
            val builder = CaptureRequestOptions.Builder()
                .setCaptureRequestOption(
                    CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE,
                    Range(plan.fpsLower, plan.fpsUpper)
                )
                .setCaptureRequestOption(
                    CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                    if (plan.videoStabilizationOn) {
                        CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON
                    } else {
                        CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF
                    },
                )
                .setCaptureRequestOption(
                    CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE,
                    if (plan.opticalStabilizationOn) {
                        CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_ON
                    } else {
                        CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE_OFF
                    },
                )
                .setCaptureRequestOption(CaptureRequest.CONTROL_SCENE_MODE, plan.sceneMode)
                // The scene switch: aside from FACE_PRIORITY, a scene mode is
                // only active while the control mode itself is USE_SCENE_MODE
                // — CONTROL_SCENE_MODE with the control mode left at AUTO is
                // ignored by every device (issue #25). The plan derives the
                // switch from the scene mode, so the pair always agrees.
                .setCaptureRequestOption(CaptureRequest.CONTROL_MODE, plan.controlMode)
            // The AE mode rides the bundle only off plain automatic exposure.
            // The bundle lands on every capture of the session LAST, after
            // the capture's own parameters — so an explicit ON overrode the
            // AE mode each still capture brings for its flash mode, and the
            // flash chip did nothing. Unsaid, the session keeps CameraX's
            // own ON default (replace semantics drop a previous OFF /
            // ON_AUTO_FLASH in the very submit that returns to it).
            plan.sessionAeMode?.let {
                builder.setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, it)
            }
            plan.aeLock?.let {
                builder.setCaptureRequestOption(CaptureRequest.CONTROL_AE_LOCK, it)
            }
            // The sensor keys ride only a manual plan, and their ABSENCE is
            // what hands the sensor back to automatic exposure on the way to
            // defaults: replace semantics drop them in the very submit that
            // sets AE ON, so manual → auto is one coherent write.
            plan.sensorSensitivity?.let {
                builder.setCaptureRequestOption(CaptureRequest.SENSOR_SENSITIVITY, it)
            }
            plan.sensorExposureTimeNs?.let {
                builder.setCaptureRequestOption(CaptureRequest.SENSOR_EXPOSURE_TIME, it)
            }
            builder.setCaptureRequestOption(CaptureRequest.CONTROL_AWB_MODE, plan.awbMode)

            // Manual WB is conveyed by AWB OFF above; the Kelvin value maps to
            // sensor gains through the pure KelvinGainsPolicy (blackbody
            // approximation) applied in TRANSFORM_MATRIX mode with an identity
            // color transform, so the gains do the correction.
            plan.colorTemperatureKelvin?.let { kelvin ->
                val gains = KelvinGainsPolicy.gainsFor(kelvin)
                builder.setCaptureRequestOption(
                    CaptureRequest.COLOR_CORRECTION_MODE,
                    CaptureRequest.COLOR_CORRECTION_MODE_TRANSFORM_MATRIX,
                )
                builder.setCaptureRequestOption(
                    CaptureRequest.COLOR_CORRECTION_GAINS,
                    android.hardware.camera2.params.RggbChannelVector(gains[0], gains[1], gains[2], gains[3]),
                )
                builder.setCaptureRequestOption(
                    CaptureRequest.COLOR_CORRECTION_TRANSFORM,
                    android.hardware.camera2.params.ColorSpaceTransform(
                        arrayOf(
                            android.util.Rational(1, 1), android.util.Rational(0, 1), android.util.Rational(0, 1),
                            android.util.Rational(0, 1), android.util.Rational(1, 1), android.util.Rational(0, 1),
                            android.util.Rational(0, 1), android.util.Rational(0, 1), android.util.Rational(1, 1),
                        ),
                    ),
                )
                Log.d(TAG, "Manual white balance Kelvin: $kelvin → gains ${gains.joinToString()}")
            }

            // AF mode and focus distance ride only a manual-focus plan; a
            // plan without them leaves the session on cameraX's continuous AF.
            plan.afMode?.let {
                builder.setCaptureRequestOption(CaptureRequest.CONTROL_AF_MODE, it)
            }
            plan.lensFocusDistance?.let {
                builder.setCaptureRequestOption(CaptureRequest.LENS_FOCUS_DISTANCE, it)
            }

            // Submit and arm are one step under [captureSubmitLock]: the
            // armed expectation must always belong to the last submitted
            // bundle, never to an interleaved older apply. Armed after the
            // submit, so a submit that threw never waits for a confirmation
            // of something the device was not told.
            synchronized(captureSubmitLock) {
                submitCaptureOptions(cam, builder.build())
                if (!captureReadbackDisabled) {
                    captureReadback.arm(CaptureReadbackPolicy.expectedFrom(plan), SystemClock.elapsedRealtime())
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Capture options failed", e)
        }
    }

    /**
     * The one capture-request device write — the whole bundle through the
     * [captureOptionsSubmitter] seam — plus the failure visibility the
     * submit used to lack: the returned future was dropped on the floor, so
     * a rejected or canceled write was indistinguishable from a landed one.
     * A cancel is expected traffic (superseded by a newer submit, or the
     * session closed under it — the newer submit carries the whole option
     * set anyway) and logs at debug; anything else means the write did not
     * land, and logs at warn with the cause.
     */
    private fun submitCaptureOptions(cam: Camera, bundle: CaptureRequestOptions) {
        val future = captureOptionsSubmitter.submit(cam, bundle)
        future.addListener({
            val failure = try {
                future.get() // already complete inside the listener — never blocks
                null
            } catch (e: ExecutionException) {
                e.cause
            } catch (e: CancellationException) {
                e
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                e
            }
            when (failure) {
                null -> {}
                is CameraControl.OperationCanceledException ->
                    Log.d(TAG, "Capture options submit canceled (superseded or camera closed)")
                else -> Log.w(TAG, "Capture options submit failed", failure)
            }
        }, directExecutor)
    }

    /**
     * The frame hook's whole body, and deliberately almost nothing: it runs
     * per frame for the life of the session, so while nothing is armed it is
     * two volatile reads and a return — nothing allocated, the capture
     * result not touched. Armed, the tracker samples at most once a second
     * and hands back one line per armed apply, logged here: a confirmation
     * at info, a mismatch or an inconclusive window at warn.
     */
    private fun onCaptureResult(result: CaptureResult) {
        if (captureReadbackDisabled || !captureReadback.isArmed) return
        try {
            val aeMode = result.get(CaptureResult.CONTROL_AE_MODE)
            val sensorSensitivity = result.get(CaptureResult.SENSOR_SENSITIVITY)
            val sensorExposureTimeNs = result.get(CaptureResult.SENSOR_EXPOSURE_TIME)
            val sceneMode = result.get(CaptureResult.CONTROL_SCENE_MODE)
            val fpsRange = result.get(CaptureResult.CONTROL_AE_TARGET_FPS_RANGE)
            val line = captureReadback.onFrame(
                nowMs = SystemClock.elapsedRealtime(),
                reported = CaptureReadbackPolicy.Reported(
                    aeMode = aeMode,
                    sensorSensitivity = sensorSensitivity,
                    sensorExposureTimeNs = sensorExposureTimeNs,
                    sceneMode = sceneMode,
                    fpsLower = fpsRange?.lower,
                    fpsUpper = fpsRange?.upper,
                ),
            ) ?: return
            if (line.level == CaptureReadbackPolicy.Level.Warning) Log.w(TAG, line.message) else Log.i(TAG, line.message)
        } catch (e: Exception) {
            captureReadbackDisabled = true
            Log.w(TAG, CaptureReadbackPolicy.disabled().message, e)
        }
    }

    /**
     * The strength half of the torch apply: the API 33+
     * [android.hardware.camera2.CameraManager.turnOnTorchWithStrengthLevel]
     * path, translated by [TorchStrengthPolicy] (null verdict = skip
     * silently). Runs on the BOUND camera's camera2 id — the same camera
     * whose flash unit backs enableTorch — resolved through
     * Camera2CameraInfo. The CameraManager-level API needs no bound session.
     * Returns true only when the level reached the flash; on any skip or
     * failure the caller falls back to the binary torch, so light always
     * reaches the subject.
     */
    private fun applyTorchStrength(cam: Camera, requestedStrength: Int?): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        val level = TorchStrengthPolicy.effectiveLevel(
            requestedStrength,
            _torchStrengthMaxLevel.value,
            Build.VERSION.SDK_INT,
        ) ?: return false
        return runCatching {
            val torchCameraId = Camera2CameraInfo.from(cam.cameraInfo).cameraId
            val cameraManager =
                context.getSystemService(Context.CAMERA_SERVICE) as android.hardware.camera2.CameraManager
            cameraManager.turnOnTorchWithStrengthLevel(torchCameraId, level)
            // The level that reached the flash is the torch fact's driven
            // strength (the torchState flow's On payload); a failed drive
            // leaves the previous value in place.
            drivenTorchStrengthLevel = level
            // Read-back verification (the check CTS performs): diagnostic
            // only — a mismatch is logged, never retried or re-derived, since
            // the level re-asserts on the next settings apply anyway. HALs
            // that lag the set answer with the stale level; the log line is
            // how we find out on real devices.
            val applied = cameraManager.getTorchStrengthLevel(torchCameraId)
            if (applied != level) {
                Log.w(TAG, "Torch strength read-back mismatch (set=$level device=$applied)")
            }
            true
        }.getOrElse { e ->
            Log.w(TAG, "Torch strength failed (level=$level)", e)
            false
        }
    }

    private fun canKeepStreamingPreview(): Boolean =
        preview != null && previewLifecycle?.source === keepAliveLifecycle &&
            keepAliveRefCount > 0 && sessionDemand.exclusiveSessionRefCount == 0 && hasOpenAnalysisSession()

    private fun attachStreamingSurface(view: PreviewView, caller: String) {
        surfaceDetachedForStream = false
        checkNotNull(preview).surfaceProvider = view.surfaceProvider
        Log.d(TAG, "$caller: reattached streaming preview surface")
    }

    fun onActivityResume() {
        updateDemand { it.copy(isActivityForeground = true) }
        val recoverPolicyDenied = CameraErrorPolicy.shouldRecoverOnResume(
            (_cameraState.value as? CameraState.Error)?.recovery
        )
        if (recoverPolicyDenied) {
            errorRebindAttempts.set(0)
            Log.i(TAG, "onActivityResume: recovering from POLICY_DENIED camera error")
        }
        // One arbiter consult. Its demand input is previewRequested ALONE
        // (see the arbiter) — keep-alive-only sessions are not restored here;
        // that asymmetry is preserved, not fixed.
        runVerdict(CameraSessionArbiter.Trigger.ActivityResumed, "onActivityResume") { action ->
            when (action) {
                CameraSessionArbiter.CameraSessionAction.ApplyPendingResolution -> {
                    applyPendingResolution()
                    Log.d(TAG, "onActivityResume: restored preview")
                    true
                }
                is CameraSessionArbiter.BindingAction -> {
                    val view = sessionDemand.currentPreviewView
                    if (surfaceDetachedForStream && view != null && canKeepStreamingPreview()) {
                        attachStreamingSurface(view, "onActivityResume")
                        true
                    } else {
                        executeBinding(action)
                    }
                }
                else -> {
                    if (recoverPolicyDenied) {
                        val demand = demandState(CameraSessionArbiter.Trigger.RebindIfFree)
                        if (demand.demandActive) {
                            runVerdict(CameraSessionArbiter.Trigger.RebindIfFree, "onActivityResume") { freeAction ->
                                if (freeAction is CameraSessionArbiter.BindingAction) {
                                    executeBinding(freeAction).also {
                                        Log.d(TAG, "onActivityResume: restored keep-alive session after policy denial")
                                    }
                                } else {
                                    true
                                }
                            }
                        } else if (ensureCameraProviderAvailable() != null) {
                            publishCameraState(CameraState.Ready, StateClaim.RECOVERY)
                            Log.d(TAG, "onActivityResume: cleared POLICY_DENIED error — ready for preview")
                        }
                    }
                    true
                }
            }
        }
    }

    fun onActivityStop() {
        updateDemand { it.copy(isActivityForeground = false) }
        runVerdict(CameraSessionArbiter.Trigger.ActivityStopping, "onActivityStop") { action ->
            if (action is CameraSessionArbiter.CameraSessionAction.DetachSurface) {
                surfaceDetachedForStream = previewLifecycle?.source === keepAliveLifecycle && preview != null
                preview?.surfaceProvider = null
                Log.d(TAG, "onActivityStop: detached preview surface for background operation")
            }
            true
        }
    }

    fun release() {
        // Final teardown — device-bound bookkeeping, no gate to consult: no
        // state exempts releasing the camera.
        unregisterCameraAddedWait()
        cameraProvider?.unbindAll()
        cameraProvider = null
        clearBoundUseCases()
        publishCameraState(CameraState.Idle, StateClaim.LIFECYCLE)
        _isRawCaptureSupported.value = false
        // Demand reset. PRESERVED un-paired combo — a known, visible decision,
        // not something to "fix" here: previewRequested, exclusiveSessionRefCount
        // and currentPreviewView are cleared but keepAliveRefCount is NOT.
        // Stale keep-alive demand survives teardown (a post-release acquire
        // would inherit the old count and keep the KeepAliveLifecycle
        // considered active via getEffectiveLifecycleOwner). The behavior is
        // kept EXACTLY as the loose fields left it; pairing the reset is a
        // deliberate behavior change for whoever takes it.
        updateDemand {
            it.copy(previewRequested = false, exclusiveSessionRefCount = 0, currentPreviewView = null)
        }
        lastFocusApplied = null
        try {
            analysisExecutor.shutdown()
            frameConvertExecutor.shutdown()
        } catch (_: Exception) {
        }
    }

    companion object {
        private const val TAG = "CameraService"

        /**
         * The baseline analysis windows. A tier never drops the analysis
         * feed below these: a 480p encode rung must not degrade motion/ML
         * analysis, so the window is a floor, not a target.
         */
        internal const val WIDE_ANALYSIS_WIDTH = 1280
        internal const val WIDE_ANALYSIS_HEIGHT = 720
        internal const val FOUR_THREE_ANALYSIS_WIDTH = 960
        internal const val FOUR_THREE_ANALYSIS_HEIGHT = 720

        /**
         * Fail-safe upper bound for clearing [pendingHardwareTorchTarget] when
         * an async `enableTorch` / `turnOnTorchWithStrengthLevel` drive does not
         * emit a matching `torchState` callback (e.g. device-hal rejection).
         */
        private const val TORCH_HARDWARE_SETTLE_TIMEOUT_MS = 500L

        /** Fail-fast line for bind attempts before the CAMERA permission exists. */
        private const val CAMERA_PERMISSION_REQUIRED_MESSAGE =
            "Camera permission is not granted. Grant it, then retry."

        /**
         * The observed-camera-state line for ERROR_CAMERA_FATAL_ERROR —
         * camera2's ERROR_CAMERA_SERVICE, whose documented answer is a device
         * reboot (CameraX taxonomy, self-healing §5; blueprint P0 item 4).
         * The [CameraState.Error.recovery] verdict carries the structured
         * REBOOT_REQUIRED alongside, so consumers need not string-match; the
         * message is the human-readable form the dashboard renders today.
         */
        const val CAMERA_FATAL_MESSAGE = "Camera fatal error — reboot the device"
    }
}

/**
 * The capture-request device write — the ONE seam through which
 * [CameraService] hands a capture-request bundle to the live camera. It
 * exists so the bundle a settings apply submits is assertable on the JVM
 * (a recording submitter injected through the internal constructor) while
 * production rides CameraX.
 *
 * THE RULE — validate, never split (CONTEXT.md, "Capture Options Submit").
 * [submit] REPLACES the session's whole capture-request option set
 * (`Camera2CameraControl.setCaptureRequestOptions` clears everything set,
 * then applies what it is given), so a second submit erases the first and a
 * per-group submit here is the regression behind issue #25. Isolation
 * belongs on the values — [CameraControlPlan] retires what the camera does
 * not advertise ([CaptureSupport]) and the whole plan travels as ONE bundle.
 */
@androidx.annotation.OptIn(androidx.camera.camera2.interop.ExperimentalCamera2Interop::class)
internal fun interface CaptureOptionsSubmitter {
    /**
     * Replaces the session's whole capture-request option set with [bundle].
     * The future's element is nullable because that is what CameraX
     * returns; only its failure is ever read.
     */
    fun submit(camera: Camera, bundle: CaptureRequestOptions): ListenableFuture<Void?>
}

/**
 * The production submitter: Camera2CameraControl's replace-semantics write
 * on the camera's own control. An object rather than a top-level lambda so
 * the opt-in marker sits on a declaration lint reads for the calls inside.
 */
@androidx.annotation.OptIn(androidx.camera.camera2.interop.ExperimentalCamera2Interop::class)
private object DefaultCaptureOptionsSubmitter : CaptureOptionsSubmitter {
    override fun submit(camera: Camera, bundle: CaptureRequestOptions): ListenableFuture<Void?> =
        Camera2CameraControl.from(camera.cameraControl).setCaptureRequestOptions(bundle)
}

/**
 * The combination ladder, largest first: every subset of [base]
 * (optionally plus [extra]). Shared by preview-start and recording-start
 * so both fall back identically on constraint-limited devices. Pure list
 * math — the provider interaction stays in [CameraService]. The canonical
 * implementation lives in the pure bind choreography
 * ([BindChoreography.orderedCombinations], whose recording plan emits this
 * ladder in slot terms); this camera-package re-export keeps the service's
 * call sites and the camera-package math tests unchanged.
 */
internal fun <T> orderedCombinations(base: List<T>, extra: T?): List<List<T>> =
    BindChoreography.orderedCombinations(base, extra)

/**
 * The streaming analysis size for an encode tier: the tier's own window
 * (floored at the historical 720-line baseline so a low encode rung never
 * degrades analysis), fitted inside the capture so the use case never asks
 * the sensor for an upscale. Captures already inside the baseline window
 * pass through untouched; a larger capture is re-windowed even when it would
 * fit the tier's box, so the aspect is the tier's, not the capture's — a 4:3
 * tier analyzes 4:3 frames so the encode aspect-fills without cropping.
 * Pure ints; the `Size` wrapping stays at the call site.
 */
internal fun analysisSizeFor(
    captureWidth: Int,
    captureHeight: Int,
    tierWidth: Int,
    tierHeight: Int,
    aspect: StreamAspect = StreamAspect.WIDE_16_9,
): Pair<Int, Int> {
    val (floorWidth, floorHeight) = when (aspect) {
        StreamAspect.WIDE_16_9 -> CameraService.WIDE_ANALYSIS_WIDTH to CameraService.WIDE_ANALYSIS_HEIGHT
        StreamAspect.STANDARD_4_3 ->
            CameraService.FOUR_THREE_ANALYSIS_WIDTH to CameraService.FOUR_THREE_ANALYSIS_HEIGHT
    }
    val targetWidth = maxOf(tierWidth, floorWidth)
    val targetHeight = maxOf(tierHeight, floorHeight)

    if (captureWidth <= floorWidth && captureHeight <= floorHeight) {
        return captureWidth to captureHeight
    }

    // The largest window of the target's aspect that fits the capture.
    var width = minOf(targetWidth, captureWidth)
    var height = width * targetHeight / targetWidth
    if (height > captureHeight) {
        height = captureHeight
        width = height * targetWidth / targetHeight
    }
    return width to height
}
