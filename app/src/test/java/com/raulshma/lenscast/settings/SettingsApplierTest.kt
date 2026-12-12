package com.raulshma.lenscast.settings

import com.raulshma.lenscast.camera.CameraService
import com.raulshma.lenscast.camera.model.CameraSettings
import com.raulshma.lenscast.camera.model.MotionZone
import com.raulshma.lenscast.camera.model.OverlaySettings
import com.raulshma.lenscast.camera.model.PhotoAspectRatio
import com.raulshma.lenscast.camera.model.PhotoCapturePlan
import com.raulshma.lenscast.camera.model.PhotoResolution
import com.raulshma.lenscast.camera.model.StreamAspect
import com.raulshma.lenscast.camera.model.StreamTarget
import com.raulshma.lenscast.core.FsiResumeController
import com.raulshma.lenscast.core.StreamWatchdog
import com.raulshma.lenscast.core.mqtt.MqttAlertPublisher
import com.raulshma.lenscast.core.mqtt.MqttTopics
import com.raulshma.lenscast.data.SettingsDataStore
import com.raulshma.lenscast.data.StreamAuthSettings
import com.raulshma.lenscast.streaming.OutputId
import com.raulshma.lenscast.streaming.StreamingManager
import com.raulshma.lenscast.streaming.onvif.OnvifServer
import com.raulshma.lenscast.streaming.rtsp.RtspInputFormat
import com.raulshma.lenscast.streaming.rtsp.RtspResolution
import com.raulshma.lenscast.streaming.rtsp.RtspVideoCodec
import io.mockk.clearMocks
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import io.mockk.verifyOrder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.newSingleThreadContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/**
 * Event-sequence pass over the [SettingsApplier] — the single owner of
 * "persisted settings → runtime" application. The store is mocked as one
 * [MutableStateFlow] per setting, every runtime collaborator is a relaxed
 * mockk, and each test settles the initial fan-out before mutating a flow,
 * then pins the exact runtime calls the change must (and must not) produce —
 * including the documented asymmetry: the camera-settings flow's
 * `distinctUntilChanged` frame-rate fan-out. Group collectors (audio, RTSP,
 * watchdog, motion, sound, discovery) re-apply their whole group per
 * emission, so a single field's change is also a whole-group re-apply —
 * the totals below pin that.
 */
class SettingsApplierTest {

    // ── store flows (one MutableStateFlow per setting the applier reads) ──

    private val cameraSettings = MutableStateFlow(CameraSettings())
    private val streamingPort = MutableStateFlow(8080)
    private val httpsEnabled = MutableStateFlow(false)
    private val streamAudioEnabled = MutableStateFlow(true)
    private val streamAudioBitrateKbps = MutableStateFlow(128)
    private val streamAudioChannels = MutableStateFlow(1)
    private val streamAudioEchoCancellation = MutableStateFlow(true)
    private val jpegQuality = MutableStateFlow(70)
    private val overlaySettings = MutableStateFlow(OverlaySettings())
private val rtspEnabled = MutableStateFlow(false)
private val rtspPort = MutableStateFlow(8554)
private val rtspInputFormat = MutableStateFlow(RtspInputFormat.AUTO)
private val rtspResolution = MutableStateFlow(RtspResolution.P720)
private val rtspVideoCodec = MutableStateFlow(RtspVideoCodec.H264)
private val rtspSubStreamEnabled = MutableStateFlow(false)
private val rtspTlsEnabled = MutableStateFlow(false)
    private val rtmpEnabled = MutableStateFlow(false)
    private val rtmpUrl = MutableStateFlow("")
    private val whipEnabled = MutableStateFlow(false)
    private val whipUrl = MutableStateFlow("")
    private val whipToken = MutableStateFlow("")
    private val whipStunServer = MutableStateFlow("")
    private val srtEnabled = MutableStateFlow(false)
    private val srtUrl = MutableStateFlow("")
    private val photoJpegQuality = MutableStateFlow(70)
    private val photoMaximizeQuality = MutableStateFlow(false)
    private val rawCaptureEnabled = MutableStateFlow(false)
    private val photoAspectRatio = MutableStateFlow(PhotoAspectRatio.R16_9)
    private val photoResolution = MutableStateFlow(PhotoResolution.MAX)
    private val webStreamingEnabled = MutableStateFlow(true)
    private val mdnsEnabled = MutableStateFlow(true)
    private val adaptiveBitrateEnabled = MutableStateFlow(false)
    private val encodedAdaptiveBitrateEnabled = MutableStateFlow(false)
    private val hlsDvrSegments = MutableStateFlow(12)
    private val authSettings = MutableStateFlow(StreamAuthSettings())
    private val motionDetectionEnabled = MutableStateFlow(false)
    private val motionSensitivity = MutableStateFlow(50)
    private val motionZones = MutableStateFlow(emptyList<MotionZone>())
    private val motionRecordingEnabled = MutableStateFlow(false)
    private val motionPreRollSeconds = MutableStateFlow(0)
    private val recordingAudioEnabled = MutableStateFlow(true)
    private val motionArmScheduleEnabled = MutableStateFlow(false)
    private val motionArmStartMinute = MutableStateFlow(0)
    private val motionArmEndMinute = MutableStateFlow(1439)
    private val motionArmDaysMask = MutableStateFlow(127)
    private val motionCooldownSeconds = MutableStateFlow(10)
    private val audioDeviceId = MutableStateFlow("")
    private val soundDetectionEnabled = MutableStateFlow(false)
    private val soundThresholdPercent = MutableStateFlow(20)
    private val soundCooldownSeconds = MutableStateFlow(60)
    private val soundAdaptiveNoiseFloor = MutableStateFlow(false)
    private val watchdogEnabled = MutableStateFlow(false)
    private val mjpegStaleReapEnabled = MutableStateFlow(true)
    private val watchdogMaxRetries = MutableStateFlow(3)
    private val watchdogCheckIntervalSeconds = MutableStateFlow(5)
    private val mqttEnabled = MutableStateFlow(false)
    private val mqttBrokerHost = MutableStateFlow("")
    private val mqttBrokerPort = MutableStateFlow(1883)
    private val mqttUsername = MutableStateFlow("")
    private val mqttPassword = MutableStateFlow("")
    private val mqttTls = MutableStateFlow(false)
    private val mqttDiscoveryPrefix = MutableStateFlow("lenscast")
    private val mqttTelemetryEnabled = MutableStateFlow(false)
    private val onvifEnabled = MutableStateFlow(false)
    private val ecoIdleFpsEnabled = MutableStateFlow(false)
    private val fsiCameraResume = MutableStateFlow(false)
    private val resumeStreamsOnBoot = MutableStateFlow(false)

    // Manager-side flow the MQTT stream-state publisher reads: the
    // OutputSet's per-output liveness inventory. A push output is live
    // exactly while its entry is true — a refused start (Error published
    // after stopQuietly flips active off) never enters it, so it reads OFF.
    private val outputActiveStates =
        MutableStateFlow<Map<OutputId, Boolean>>(OutputId.entries.associateWith { false })
    private val clientCount = MutableStateFlow(0)

    /** Flip one output in the liveness inventory the applier diffs. */
    private fun setOutputActive(id: OutputId, on: Boolean) {
        outputActiveStates.value = outputActiveStates.value + (id to on)
    }

    private val settingsDataStore: SettingsDataStore = mockk()
    private val cameraService: CameraService = mockk(relaxed = true)
    private val streamingManager: StreamingManager = mockk(relaxed = true)
    private val streamWatchdog: StreamWatchdog = mockk(relaxed = true)
    private val mqttAlertPublisher: MqttAlertPublisher = mockk(relaxed = true)
    private val onvifServer: OnvifServer = mockk(relaxed = true)
    private val fsiResumeController: FsiResumeController = mockk(relaxed = true)
    private val bootReceiverGate: com.raulshma.lenscast.streaming.BootReceiverGate = mockk(relaxed = true)

    // One dedicated thread: the applier's collectors serialize on it
    // deterministically, so the flush/apply tests answer on the applier's
    // own lane instead of racing the shared Default pool.
    private val applierThread = newSingleThreadContext("SettingsApplierTest-applier")
    private val scope = CoroutineScope(SupervisorJob() + applierThread)

    private lateinit var applier: SettingsApplier

    @Before
    fun setUp() {
        // The photo-config rule hops to Main before a rebind (CameraX binds
        // are main-thread-only). Point Main at the applier's own lane so the
        // JVM test sees the same synchronous call order as the device.
        Dispatchers.setMain(applierThread)
        coEvery { cameraService.applySettings(any()) } returns Unit

        every { streamingManager.outputActiveStates } returns outputActiveStates
        every { streamingManager.clientCount } returns clientCount
        every { streamingManager.getRtspClients() } returns emptyList()

        every { settingsDataStore.settings } returns cameraSettings
        every { settingsDataStore.streamingPort } returns streamingPort
        every { settingsDataStore.httpsEnabled } returns httpsEnabled
        every { settingsDataStore.streamAudioEnabled } returns streamAudioEnabled
        every { settingsDataStore.streamAudioBitrateKbps } returns streamAudioBitrateKbps
        every { settingsDataStore.streamAudioChannels } returns streamAudioChannels
        every { settingsDataStore.streamAudioEchoCancellation } returns streamAudioEchoCancellation
        every { settingsDataStore.jpegQuality } returns jpegQuality
        every { settingsDataStore.overlaySettings } returns overlaySettings
        every { settingsDataStore.rtspEnabled } returns rtspEnabled
        every { settingsDataStore.rtspPort } returns rtspPort
        every { settingsDataStore.rtspInputFormat } returns rtspInputFormat
        every { settingsDataStore.rtspResolution } returns rtspResolution
        every { settingsDataStore.rtspVideoCodec } returns rtspVideoCodec
        every { settingsDataStore.rtspSubStreamEnabled } returns rtspSubStreamEnabled
        every { settingsDataStore.rtspTlsEnabled } returns rtspTlsEnabled
        every { settingsDataStore.rtmpEnabled } returns rtmpEnabled
        every { settingsDataStore.rtmpUrl } returns rtmpUrl
        every { settingsDataStore.whipEnabled } returns whipEnabled
        every { settingsDataStore.whipUrl } returns whipUrl
        every { settingsDataStore.whipToken } returns whipToken
        every { settingsDataStore.whipStunServer } returns whipStunServer
        every { settingsDataStore.srtEnabled } returns srtEnabled
        every { settingsDataStore.srtUrl } returns srtUrl
        every { settingsDataStore.photoJpegQuality } returns photoJpegQuality
        every { settingsDataStore.photoMaximizeQuality } returns photoMaximizeQuality
        every { settingsDataStore.rawCaptureEnabled } returns rawCaptureEnabled
        every { settingsDataStore.photoAspectRatio } returns photoAspectRatio
        every { settingsDataStore.photoResolution } returns photoResolution
        every { settingsDataStore.webStreamingEnabled } returns webStreamingEnabled
        every { settingsDataStore.mdnsEnabled } returns mdnsEnabled
        every { settingsDataStore.adaptiveBitrateEnabled } returns adaptiveBitrateEnabled
        every { settingsDataStore.encodedAdaptiveBitrateEnabled } returns encodedAdaptiveBitrateEnabled
        every { settingsDataStore.hlsDvrSegments } returns hlsDvrSegments
        every { settingsDataStore.authSettings } returns authSettings
        every { settingsDataStore.motionDetectionEnabled } returns motionDetectionEnabled
        every { settingsDataStore.motionSensitivity } returns motionSensitivity
        every { settingsDataStore.motionZones } returns motionZones
        every { settingsDataStore.motionRecordingEnabled } returns motionRecordingEnabled
        every { settingsDataStore.motionPreRollSeconds } returns motionPreRollSeconds
        every { settingsDataStore.recordingAudioEnabled } returns recordingAudioEnabled
        every { settingsDataStore.motionArmScheduleEnabled } returns motionArmScheduleEnabled
        every { settingsDataStore.motionArmStartMinute } returns motionArmStartMinute
        every { settingsDataStore.motionArmEndMinute } returns motionArmEndMinute
        every { settingsDataStore.motionArmDaysMask } returns motionArmDaysMask
        every { settingsDataStore.motionCooldownSeconds } returns motionCooldownSeconds
        every { settingsDataStore.audioDeviceId } returns audioDeviceId
        every { settingsDataStore.soundDetectionEnabled } returns soundDetectionEnabled
        every { settingsDataStore.soundThresholdPercent } returns soundThresholdPercent
        every { settingsDataStore.soundCooldownSeconds } returns soundCooldownSeconds
        every { settingsDataStore.soundAdaptiveNoiseFloor } returns soundAdaptiveNoiseFloor
        every { settingsDataStore.watchdogEnabled } returns watchdogEnabled
        every { settingsDataStore.mjpegStaleReapEnabled } returns mjpegStaleReapEnabled
        every { settingsDataStore.watchdogMaxRetries } returns watchdogMaxRetries
        every { settingsDataStore.watchdogCheckIntervalSeconds } returns watchdogCheckIntervalSeconds
        every { settingsDataStore.mqttEnabled } returns mqttEnabled
        every { settingsDataStore.mqttBrokerHost } returns mqttBrokerHost
        every { settingsDataStore.mqttBrokerPort } returns mqttBrokerPort
        every { settingsDataStore.mqttUsername } returns mqttUsername
        every { settingsDataStore.mqttPassword } returns mqttPassword
        every { settingsDataStore.mqttTls } returns mqttTls
        every { settingsDataStore.mqttDiscoveryPrefix } returns mqttDiscoveryPrefix
        every { settingsDataStore.mqttTelemetryEnabled } returns mqttTelemetryEnabled
        every { settingsDataStore.onvifEnabled } returns onvifEnabled
        every { settingsDataStore.ecoIdleFpsEnabled } returns ecoIdleFpsEnabled
        every { settingsDataStore.fsiCameraResume } returns fsiCameraResume
        every { settingsDataStore.resumeStreamsOnBoot } returns resumeStreamsOnBoot
        // The suspend disk twin the boot-gate rule seeds from. Answers
        // lazily from the flow: the real store's disk read and shared flow
        // agree once hydrated, so the default models that agreement and a
        // test that needs them to disagree overrides the stub explicitly.
        coEvery { settingsDataStore.resumeStreamsOnBootNow() } coAnswers { resumeStreamsOnBoot.value }

        applier = SettingsApplier(
            settingsDataStore = settingsDataStore,
            cameraService = cameraService,
            streamingManager = streamingManager,
            streamWatchdog = streamWatchdog,
            mqttAlertPublisher = mqttAlertPublisher,
            onvifServer = onvifServer,
            fsiResumeController = fsiResumeController,
            bootReceiverGate = bootReceiverGate,
            serverApplyDebounceMs = 0,
        )
        applier.start(scope)
    }

    @After
    fun tearDown() {
        scope.cancel()
        Dispatchers.resetMain()
        applierThread.close()
    }

    // ── helpers ──

    /** Polls [block] until it passes (mockk verifies included) or times out. */
    private fun eventually(timeoutMs: Long = 5_000, block: () -> Unit) {
        val deadline = System.currentTimeMillis() + timeoutMs
        var last: Throwable? = null
        while (System.currentTimeMillis() < deadline) {
            try {
                block()
                return
            } catch (t: Throwable) {
                last = t
                Thread.sleep(20)
            }
        }
        throw AssertionError("Condition not reached within ${timeoutMs}ms", last)
    }

    /** Lets every collector drain the current emissions before a negative assertion. */
    private fun settle() {
        Thread.sleep(200)
    }

    // ── camera settings: whole-snapshot re-apply + frame-rate asymmetry ──

    @Test
    fun `camera settings change re-applies the whole snapshot to the camera service`() {
        eventually {
            coVerify(exactly = 1) { cameraService.applySettings(CameraSettings()) }
        }
        cameraSettings.value = CameraSettings(zoomRatio = 2.5f)
        eventually {
            coVerify(exactly = 1) { cameraService.applySettings(CameraSettings(zoomRatio = 2.5f)) }
            coVerify(exactly = 2) { cameraService.applySettings(any()) }
        }
    }

    @Test
    fun `frame rate change fans out once and an unrelated camera change does not re-fire it`() {
        eventually {
            verify(exactly = 1) { streamingManager.setFrameRate(24) }
            coVerify(exactly = 1) { cameraService.applySettings(any()) }
        }
        cameraSettings.value = CameraSettings(frameRate = 30)
        eventually {
            verify(exactly = 1) { streamingManager.setFrameRate(30) }
            coVerify(exactly = 2) { cameraService.applySettings(any()) }
        }
        // Same frame rate, different camera field: the composite descriptor
        // re-emits and applySettings re-applies (idempotent by contract), but
        // the distinctUntilChanged keeps the runtime frame-rate apply
        // single-shot per rate.
        cameraSettings.value = CameraSettings(frameRate = 30, torchEnabled = true)
        eventually {
            coVerify(exactly = 3) { cameraService.applySettings(any()) }
            coVerify(exactly = 1) { cameraService.applySettings(CameraSettings(frameRate = 30, torchEnabled = true)) }
        }
        settle()
        verify(exactly = 1) { streamingManager.setFrameRate(30) }
    }

    // ── flush + direct apply: the restore's serialized camera-apply seam ──

    @Test
    fun `flush camera apply returns only after the latest emission reached the camera`() {
        kotlinx.coroutines.runBlocking {
            eventually { coVerify(exactly = 1) { cameraService.applySettings(CameraSettings()) } }
            val manual = CameraSettings(iso = 800, torchEnabled = true)
            cameraSettings.value = manual
            applier.flushCameraApply()
            // flushCameraApply returned: the manual emission's apply has
            // COMPLETED — not merely started.
            coVerify(atLeast = 1) { cameraService.applySettings(manual) }
        }
    }

    @Test
    fun `flush after a quick burst leaves the latest value applied and none pending`() {
        kotlinx.coroutines.runBlocking {
            eventually { coVerify(exactly = 1) { cameraService.applySettings(CameraSettings()) } }
            cameraSettings.value = CameraSettings(iso = 400)
            cameraSettings.value = CameraSettings(iso = 800)
            applier.flushCameraApply()
            // StateFlow conflation may skip the middle emission entirely;
            // the join guarantee is the LATEST delivered value's apply.
            coVerify(atLeast = 1) { cameraService.applySettings(CameraSettings(iso = 800)) }
        }
    }

    @Test
    fun `apply camera settings now drives the camera directly and later emissions still land`() {
        kotlinx.coroutines.runBlocking {
            val live = CameraSettings(iso = null, torchEnabled = false, zoomRatio = 2.5f)
            applier.applyCameraSettingsNow(live)
            coVerify(exactly = 1) { cameraService.applySettings(live) }
            // A store emission after the direct apply lands through the
            // collector on top — the documented idempotent overlap.
            val next = live.copy(frameRate = 30)
            cameraSettings.value = next
            applier.flushCameraApply()
            coVerify(exactly = 1) { cameraService.applySettings(next) }
        }
    }

    @Test
    fun `apply camera action drives the intent-honored apply then persists under one lock`() {
        kotlinx.coroutines.runBlocking {
            // The automation torch action's seam (issue #21): the intent
            // apply lands the requested pair first, the persist rides the
            // same mutex hold, so the collector's eventual apply of the
            // persisted value converges against a snapshot that already
            // matches the live fact — the no-op restatement.
            val doc = CameraSettings(torchEnabled = true, torchStrength = 3)
            coEvery { settingsDataStore.saveSettings(any()) } returns Unit

            applier.applyCameraAction(doc, true)

            coVerifyOrder {
                cameraService.applySettings(doc, true)
                settingsDataStore.saveSettings(doc)
            }
        }
    }

    @Test
    fun `the wired torch fact persister persists one field-level camera write`() {
        kotlinx.coroutines.runBlocking {
            // Issue #25: the camera service's convergence hands over the
            // LED fact only, and the wiring folds it into the store's
            // field-level write — never the old whole-document save of the
            // collector's snapshot.
            val factSlot = slot<suspend (Boolean) -> Unit>()
            verify { cameraService.setTorchFactPersister(capture(factSlot)) }
            val transformSlot = slot<(CameraSettings) -> CameraSettings>()
            coEvery { settingsDataStore.updateCameraSettings(capture(transformSlot)) } returns Unit

            factSlot.captured(true)

            coVerify(exactly = 1) { settingsDataStore.updateCameraSettings(any()) }
            // The captured fact is true, so the transform moves ONLY
            // torchEnabled; every other field comes from the disk truth the
            // store hands the transform.
            assertEquals(
                CameraSettings(iso = 800, zoomRatio = 2.5f, torchEnabled = true),
                transformSlot.captured(CameraSettings(iso = 800, zoomRatio = 2.5f, torchEnabled = false)),
            )
        }
    }

    @Test
    fun `flush on an applier that was never started returns immediately`() {
        kotlinx.coroutines.runBlocking {
            SettingsApplier(
                settingsDataStore = settingsDataStore,
                cameraService = cameraService,
                streamingManager = streamingManager,
                streamWatchdog = streamWatchdog,
                mqttAlertPublisher = mqttAlertPublisher,
                onvifServer = onvifServer,
                fsiResumeController = fsiResumeController,
                bootReceiverGate = bootReceiverGate,
                serverApplyDebounceMs = 0,
            ).flushCameraApply()
        }
    }

    // ── web server port + TLS ──

    @Test
    fun `port change applies once and re-runs ensureServerRunning and an identical value does not re-apply`() {
        eventually {
            verify(exactly = 1) { streamingManager.setPort(8080) }
            verify(exactly = 1) { streamingManager.setTlsEnabled(false) }
            verify(exactly = 1) { streamingManager.ensureServerRunning() }
        }
        streamingPort.value = 9123
        eventually {
            verify(exactly = 1) { streamingManager.setPort(9123) }
            verify(exactly = 2) { streamingManager.setTlsEnabled(false) }
            verify(exactly = 2) { streamingManager.ensureServerRunning() }
        }
        // StateFlow conflation: re-writing the same persisted value emits
        // nothing, so the runtime sees no second apply.
        streamingPort.value = 9123
        settle()
        verify(exactly = 1) { streamingManager.setPort(9123) }
        verify(exactly = 2) { streamingManager.setPort(any()) }
        verify(exactly = 2) { streamingManager.setTlsEnabled(false) }
    }

    @Test
    fun `tls toggle rides the manager's stop-recreate-start seam`() {
        eventually {
            verify(exactly = 1) { streamingManager.setTlsEnabled(false) }
            verify(exactly = 1) { streamingManager.setPort(8080) }
        }
        httpsEnabled.value = true
        eventually {
            verify(exactly = 1) { streamingManager.setTlsEnabled(true) }
            verify(exactly = 2) { streamingManager.setTlsEnabled(any()) }
            // Port and TLS share one collector: every emission re-runs the
            // ordered transport apply, which is idempotent for unchanged port.
            verify(exactly = 2) { streamingManager.setPort(8080) }
            verify(exactly = 2) { streamingManager.ensureServerRunning() }
        }
        // One collector, TLS first: this order is what keeps the port and TLS
        // restart cycles from interleaving (the EADDRINUSE desync).
        verifyOrder {
            streamingManager.setTlsEnabled(true)
            streamingManager.setPort(8080)
            streamingManager.ensureServerRunning()
        }
    }

    @Test
    fun `a slider burst of port values lands as one debounced restart`() {
        // Issue #14: the Streaming Port slider emits one value per frame, and
        // the old per-emission apply restarted the transport dozens of times
        // per drag — the churn whose service teardown raced the next start's
        // foreground obligation and crashed the app. The settle window must
        // collapse the whole drag into the final value's single restart.
        scope.cancel() // silence the immediate-apply applier from setup
        val burstPort = MutableStateFlow(8080)
        val burstHttps = MutableStateFlow(false)
        every { settingsDataStore.streamingPort } returns burstPort
        every { settingsDataStore.httpsEnabled } returns burstHttps
        clearMocks(streamingManager)
        val burstScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            SettingsApplier(
                settingsDataStore = settingsDataStore,
                cameraService = cameraService,
                streamingManager = streamingManager,
                streamWatchdog = streamWatchdog,
                mqttAlertPublisher = mqttAlertPublisher,
                onvifServer = onvifServer,
                fsiResumeController = fsiResumeController,
                bootReceiverGate = bootReceiverGate,
                serverApplyDebounceMs = 400,
            ).start(burstScope)
            eventually {
                verify(exactly = 1) { streamingManager.setPort(8080) }
                verify(exactly = 1) { streamingManager.ensureServerRunning() }
            }
            // A drag: one emission per frame, each inside the previous one's
            // settle window.
            burstPort.value = 9000
            Thread.sleep(30)
            burstPort.value = 11000
            Thread.sleep(30)
            burstPort.value = 13000
            Thread.sleep(150) // still inside the settle window
            verify(exactly = 1) { streamingManager.setPort(any()) }
            verify(exactly = 1) { streamingManager.ensureServerRunning() }
            eventually {
                verify(exactly = 1) { streamingManager.setPort(13000) }
                verify(exactly = 2) { streamingManager.ensureServerRunning() }
            }
            Thread.sleep(200) // outlive the settle: no trailing applies behind the last one
            verify(exactly = 0) { streamingManager.setPort(9000) }
            verify(exactly = 0) { streamingManager.setPort(11000) }
            verify(exactly = 1) { streamingManager.setPort(13000) }
            verify(exactly = 2) { streamingManager.ensureServerRunning() }
        } finally {
            burstScope.cancel()
        }
    }

    // ── audio coalescing ──

    @Test
    fun `one audio field change lands as a single coalesced setAudioConfig`() {
        eventually {
            verify(exactly = 1) { streamingManager.setAudioConfig(true, 128, 1, true) }
        }
        streamAudioBitrateKbps.value = 96
        eventually {
            verify(exactly = 1) { streamingManager.setAudioConfig(enabled = true, bitrateKbps = 96, channels = 1, echoCancellation = true) }
            verify(exactly = 2) { streamingManager.setAudioConfig(any(), any(), any(), any()) }
        }
    }

    // ── RTSP settings group ──

    @Test
    fun `one rtsp field change re-applies the whole rtsp group in one pass`() {
        eventually {
            verify(exactly = 1) { streamingManager.setRtspEnabled(false) }
            verify(exactly = 1) { streamingManager.setRtspPort(8554) }
            verify(exactly = 1) { streamingManager.setRtspInputFormat(RtspInputFormat.AUTO) }
            verify(exactly = 1) { streamingManager.setRtspResolution(RtspResolution.P720) }
            verify(exactly = 1) { streamingManager.setRtspVideoCodec(RtspVideoCodec.H264) }
        }
        rtspPort.value = 9555
        eventually {
            verify(exactly = 1) { streamingManager.setRtspPort(9555) }
            verify(exactly = 2) { streamingManager.setRtspEnabled(false) }
            verify(exactly = 2) { streamingManager.setRtspInputFormat(RtspInputFormat.AUTO) }
            verify(exactly = 2) { streamingManager.setRtspResolution(RtspResolution.P720) }
            verify(exactly = 2) { streamingManager.setRtspVideoCodec(RtspVideoCodec.H264) }
            verify(exactly = 2) { streamingManager.setRtspPort(any()) }
        }
    }

    @Test
    fun `rtsp sub-stream toggle lands on the hub`() {
        eventually {
            verify(exactly = 1) { streamingManager.setRtspSubStreamEnabled(false) }
        }
        rtspSubStreamEnabled.value = true
        eventually {
            verify(exactly = 1) { streamingManager.setRtspSubStreamEnabled(true) }
            verify(exactly = 2) { streamingManager.setRtspSubStreamEnabled(any()) }
        }
    }

    @Test
    fun `rtsp tls toggle lands on the manager independently of the rtsp group`() {
        eventually {
            verify(exactly = 1) { streamingManager.setRtspTlsEnabled(false) }
        }
        rtspTlsEnabled.value = true
        eventually {
            verify(exactly = 1) { streamingManager.setRtspTlsEnabled(true) }
            verify(exactly = 2) { streamingManager.setRtspTlsEnabled(any()) }
        }
        // The dedicated single-flow rule means an unrelated RTSP group change
        // (the five-flow combine) does not re-fire the TLS setter.
        rtspPort.value = 9555
        eventually {
            verify(exactly = 1) { streamingManager.setRtspPort(9555) }
        }
        verify(exactly = 2) { streamingManager.setRtspTlsEnabled(any()) }
    }

    // ── encode resolution → camera analysis seam ──

    @Test
    fun `the encode resolution's tier lands on the camera analysis seam`() {
        eventually {
            coVerify(exactly = 1) {
                cameraService.setStreamTarget(StreamTarget(1280, 720, StreamAspect.WIDE_16_9))
            }
        }
        rtspResolution.value = RtspResolution.P720_43
        eventually {
            coVerify(exactly = 1) {
                cameraService.setStreamTarget(StreamTarget(960, 720, StreamAspect.STANDARD_4_3))
            }
        }
        // A same-aspect tier change still emits — the seam itself dedupes.
        rtspResolution.value = RtspResolution.P1080_43
        eventually {
            verify(exactly = 1) { streamingManager.setRtspResolution(RtspResolution.P1080_43) }
            coVerify(exactly = 1) {
                cameraService.setStreamTarget(StreamTarget(1440, 1080, StreamAspect.STANDARD_4_3))
            }
        }
    }

    @Test
    fun `an unrelated rtsp field change does not re-fire the camera tier`() {
        eventually {
            coVerify(exactly = 1) {
                cameraService.setStreamTarget(StreamTarget(1280, 720, StreamAspect.WIDE_16_9))
            }
        }
        rtspPort.value = 9555
        eventually {
            verify(exactly = 1) { streamingManager.setRtspPort(9555) }
        }
        coVerify(exactly = 1) { cameraService.setStreamTarget(any()) }
    }

    // ── push outputs: RTMP / WHIP / SRT lifecycle rule ──

    @Test
    fun `rtmp url change routes url first and re-runs the enable gate`() {
        eventually {
            verify(exactly = 1) { streamingManager.setRtmpUrl("") }
            verify(exactly = 1) { streamingManager.setRtmpEnabled(false) }
        }
        rtmpUrl.value = "rtmp://broker/live/key"
        eventually {
            verify(exactly = 1) { streamingManager.setRtmpUrl("rtmp://broker/live/key") }
            verify(exactly = 2) { streamingManager.setRtmpEnabled(false) }
        }
    }

    @Test
    fun `whip group applies endpoint token stun then the enable gate`() {
        eventually {
            verify(exactly = 1) { streamingManager.setWhipUrl("") }
            verify(exactly = 1) { streamingManager.setWhipToken("") }
            verify(exactly = 1) { streamingManager.setWhipStunServer("") }
            verify(exactly = 1) { streamingManager.setWhipEnabled(false) }
        }
        whipEnabled.value = true
        eventually {
            verify(exactly = 2) { streamingManager.setWhipUrl("") }
            verify(exactly = 2) { streamingManager.setWhipToken("") }
            verify(exactly = 2) { streamingManager.setWhipStunServer("") }
            verify(exactly = 1) { streamingManager.setWhipEnabled(true) }
            verify(exactly = 2) { streamingManager.setWhipEnabled(any()) }
        }
    }

    @Test
    fun `srt url change routes url first and re-runs the enable gate`() {
        eventually {
            verify(exactly = 1) { streamingManager.setSrtUrl("") }
            verify(exactly = 1) { streamingManager.setSrtEnabled(false) }
        }
        srtUrl.value = "srt://host:9000"
        eventually {
            verify(exactly = 1) { streamingManager.setSrtUrl("srt://host:9000") }
            verify(exactly = 2) { streamingManager.setSrtEnabled(false) }
        }
    }

    @Test
    fun `push settings applied now land each output's target first and then its gate`() {
        // Disk truth the collectors have NOT seen — their flows still hold
        // the descriptor defaults (disabled, blank target) — so every call
        // verified below is this landing's own. The resume re-arm depends on
        // both halves being on the manager before a push start (issue #41).
        coEvery { settingsDataStore.rtmpEnabledFromDisk() } returns true
        coEvery { settingsDataStore.rtmpUrlFromDisk() } returns "rtmp://broker/live/key"
        coEvery { settingsDataStore.whipEnabledFromDisk() } returns true
        coEvery { settingsDataStore.whipUrlFromDisk() } returns "https://whip.example/live"
        coEvery { settingsDataStore.whipTokenFromDisk() } returns "token-1"
        coEvery { settingsDataStore.whipStunServerFromDisk() } returns "stun:stun.example:3478"
        coEvery { settingsDataStore.srtEnabledFromDisk() } returns true
        coEvery { settingsDataStore.srtUrlFromDisk() } returns "srt://host:9000"

        kotlinx.coroutines.runBlocking {
            applier.applyPushSettingsNow(OutputId.RTMP)
            applier.applyPushSettingsNow(OutputId.WHIP)
            applier.applyPushSettingsNow(OutputId.SRT)
        }

        verifyOrder {
            streamingManager.setRtmpUrl("rtmp://broker/live/key")
            streamingManager.setRtmpEnabled(true)
            streamingManager.setWhipUrl("https://whip.example/live")
            streamingManager.setWhipToken("token-1")
            streamingManager.setWhipStunServer("stun:stun.example:3478")
            streamingManager.setWhipEnabled(true)
            streamingManager.setSrtUrl("srt://host:9000")
            streamingManager.setSrtEnabled(true)
        }
    }

    @Test
    fun `push settings applied now land nothing for a toggle kind`() {
        // The store mock is not relaxed: had this call read any push twin,
        // the unstubbed suspend would throw before an assertion ran.
        kotlinx.coroutines.runBlocking {
            applier.applyPushSettingsNow(OutputId.WEB)
            applier.applyPushSettingsNow(OutputId.RTSP)
        }
        verify(exactly = 0) { streamingManager.setRtmpEnabled(true) }
        verify(exactly = 0) { streamingManager.setWhipEnabled(true) }
        verify(exactly = 0) { streamingManager.setSrtEnabled(true) }
    }

    // ── photo capture config ──

    @Test
    fun `photo knobs fold into one immutable PhotoCaptureConfig per emission`() {
        eventually {
            verify(exactly = 1) {
                cameraService.applyPhotoCaptureConfig(
                    PhotoCapturePlan.PhotoCaptureConfig(70, false, false, PhotoAspectRatio.R16_9, PhotoResolution.MAX)
                )
            }
        }
        photoJpegQuality.value = 85
        eventually {
            verify(exactly = 1) {
                cameraService.applyPhotoCaptureConfig(
                    PhotoCapturePlan.PhotoCaptureConfig(85, false, false, PhotoAspectRatio.R16_9, PhotoResolution.MAX)
                )
            }
            verify(exactly = 2) { cameraService.applyPhotoCaptureConfig(any()) }
        }
        photoResolution.value = PhotoResolution.MATCH_STREAM
        eventually {
            verify(exactly = 1) {
                cameraService.applyPhotoCaptureConfig(
                    PhotoCapturePlan.PhotoCaptureConfig(85, false, false, PhotoAspectRatio.R16_9, PhotoResolution.MATCH_STREAM)
                )
            }
            verify(exactly = 3) { cameraService.applyPhotoCaptureConfig(any()) }
        }
    }

    // ── discovery + adaptive + HLS DVR ──

    @Test
    fun `discovery group applies web mdns adaptive encoded-adaptive and dvr together`() {
        eventually {
            verify(exactly = 1) { streamingManager.setWebStreamingEnabled(true) }
            verify(exactly = 1) { streamingManager.setMdnsEnabled(true) }
            verify(exactly = 1) { streamingManager.setAdaptiveBitrateEnabled(false) }
            verify(exactly = 1) { streamingManager.setEncodedAdaptiveBitrateEnabled(false) }
            verify(exactly = 1) { streamingManager.setHlsDvrSegments(12) }
        }
        adaptiveBitrateEnabled.value = true
        eventually {
            verify(exactly = 1) { streamingManager.setAdaptiveBitrateEnabled(true) }
            verify(exactly = 2) { streamingManager.setWebStreamingEnabled(true) }
            verify(exactly = 2) { streamingManager.setMdnsEnabled(true) }
            verify(exactly = 2) { streamingManager.setEncodedAdaptiveBitrateEnabled(false) }
            verify(exactly = 2) { streamingManager.setHlsDvrSegments(12) }
        }
    }

    // ── auth settings ──

    @Test
    fun `auth settings hand the whole value type to the manager`() {
        eventually {
            verify(exactly = 1) { streamingManager.updateAuthSettings(StreamAuthSettings()) }
        }
        val auth = StreamAuthSettings(enabled = true, username = "admin", passwordHash = "hash")
        authSettings.value = auth
        eventually {
            verify(exactly = 1) { streamingManager.updateAuthSettings(auth) }
            verify(exactly = 2) { streamingManager.updateAuthSettings(any()) }
        }
    }

    // ── motion detection ──

    @Test
    fun `motion sensitivity scales percent to the zero-to-one ladder and zones pass through`() {
        eventually {
            verify(exactly = 1) { streamingManager.setMotionSensitivity(0.5f) }
            verify(exactly = 1) { streamingManager.setMotionZones(emptyList()) }
            verify(exactly = 1) { streamingManager.setMotionDetectionEnabled(false) }
        }
        motionSensitivity.value = 60
        eventually {
            verify(exactly = 1) { streamingManager.setMotionSensitivity(0.6f) }
            verify(exactly = 2) { streamingManager.setMotionDetectionEnabled(false) }
        }
        val zone = MotionZone(id = "z1")
        motionZones.value = listOf(zone)
        eventually {
            verify(exactly = 1) { streamingManager.setMotionZones(listOf(zone)) }
            verify(exactly = 2) { streamingManager.setMotionSensitivity(0.6f) }
            verify(exactly = 3) { streamingManager.setMotionDetectionEnabled(false) }
        }
    }

    // ── sound detection ──

    @Test
    fun `sound threshold rides setSoundDetection and the cooldown is its own call`() {
        eventually {
            verify(exactly = 1) { streamingManager.setSoundDetection(false, 20, false) }
            verify(exactly = 1) { streamingManager.setSoundCooldownSeconds(60) }
        }
        soundThresholdPercent.value = 30
        eventually {
            verify(exactly = 1) { streamingManager.setSoundDetection(false, 30, false) }
            verify(exactly = 2) { streamingManager.setSoundCooldownSeconds(60) }
        }
        soundAdaptiveNoiseFloor.value = true
        eventually {
            verify(exactly = 1) { streamingManager.setSoundDetection(false, 30, true) }
            verify(exactly = 3) { streamingManager.setSoundCooldownSeconds(60) }
        }
    }

    // ── preferred microphone ──

    @Test
    fun `preferred microphone applies live to the capture record`() {
        eventually {
            verify(exactly = 1) { streamingManager.setAudioDeviceId("") }
        }
        audioDeviceId.value = "mic-2"
        eventually {
            verify(exactly = 1) { streamingManager.setAudioDeviceId("mic-2") }
            verify(exactly = 2) { streamingManager.setAudioDeviceId(any()) }
        }
    }

    // ── watchdog ──

    @Test
    fun `one watchdog field change re-applies the whole watchdog group`() {
        eventually {
            verify(exactly = 1) { streamWatchdog.setEnabled(false) }
            verify(exactly = 1) { streamWatchdog.setMaxRetries(3) }
            verify(exactly = 1) { streamWatchdog.setCheckIntervalSeconds(5) }
        }
        watchdogMaxRetries.value = 7
        eventually {
            verify(exactly = 1) { streamWatchdog.setMaxRetries(7) }
            verify(exactly = 2) { streamWatchdog.setEnabled(false) }
            verify(exactly = 2) { streamWatchdog.setCheckIntervalSeconds(5) }
            verify(exactly = 2) { streamWatchdog.setMaxRetries(any()) }
        }
    }

    @Test
    fun `mjpeg stale reap toggle lands on the streaming manager`() {
        eventually {
            verify(exactly = 1) { streamingManager.setMjpegStaleReapEnabled(true) }
        }
        mjpegStaleReapEnabled.value = false
        eventually {
            verify(exactly = 1) { streamingManager.setMjpegStaleReapEnabled(false) }
        }
    }

    // ── MQTT connection lifecycle ──

    @Test
    fun `mqtt lifecycle rule closes while disabled and reconnects on any setting emission while enabled`() {
        // The eight combined flows initialize as ONE emission, answered with
        // the disabled branch: close, never start.
        eventually {
            verify(exactly = 1) { mqttAlertPublisher.close() }
            verify(exactly = 0) { mqttAlertPublisher.start() }
        }
        mqttEnabled.value = true
        eventually {
            verify(exactly = 1) { mqttAlertPublisher.start() }
        }
        // A non-gate MQTT setting emission re-runs the rule; the live gate read
        // says enabled → connect/announce, never close.
        mqttBrokerHost.value = "broker.local"
        eventually {
            verify(exactly = 2) { mqttAlertPublisher.start() }
            verify(exactly = 1) { mqttAlertPublisher.close() }
        }
    }

    // ── MQTT stream states ──

    @Test
    fun `mqtt stream states replay current truth once then publish only outputs that moved`() {
        eventually {
            verify(exactly = 1) { mqttAlertPublisher.notifyStreamState(MqttTopics.StreamOutput.WEB, false) }
            verify(exactly = 1) { mqttAlertPublisher.notifyStreamState(MqttTopics.StreamOutput.RTSP, false) }
            verify(exactly = 1) { mqttAlertPublisher.notifyStreamState(MqttTopics.StreamOutput.RTMP, false) }
            verify(exactly = 1) { mqttAlertPublisher.notifyStreamState(MqttTopics.StreamOutput.WHIP, false) }
            verify(exactly = 1) { mqttAlertPublisher.notifyStreamState(MqttTopics.StreamOutput.SRT, false) }
        }
        setOutputActive(OutputId.WEB, true)
        eventually {
            verify(exactly = 1) { mqttAlertPublisher.notifyStreamState(MqttTopics.StreamOutput.WEB, true) }
        }
        verify(exactly = 1) { mqttAlertPublisher.notifyStreamState(MqttTopics.StreamOutput.RTSP, false) }
        // A push output is live from a passing start until its stop — its
        // liveness entry being true (connecting/reconnecting included)
        // already publishes ON.
        setOutputActive(OutputId.RTMP, true)
        eventually {
            verify(exactly = 1) { mqttAlertPublisher.notifyStreamState(MqttTopics.StreamOutput.RTMP, true) }
        }
        // Live-and-reconnecting SRT publishes ON; the same errored output
        // once inactive is Refused (its Error lands after stopQuietly flips
        // active off) and must publish OFF — the old status-derived rule
        // (`status != Idle`) published that Refused as retained ON.
        setOutputActive(OutputId.SRT, true)
        eventually {
            verify(exactly = 1) { mqttAlertPublisher.notifyStreamState(MqttTopics.StreamOutput.SRT, true) }
        }
        setOutputActive(OutputId.SRT, false)
        eventually {
            // Exactly one more OFF: the refused transition, never a second ON.
            verify(exactly = 2) { mqttAlertPublisher.notifyStreamState(MqttTopics.StreamOutput.SRT, false) }
            verify(exactly = 1) { mqttAlertPublisher.notifyStreamState(MqttTopics.StreamOutput.SRT, true) }
        }
        verify(exactly = 1) { mqttAlertPublisher.notifyStreamState(MqttTopics.StreamOutput.WHIP, false) }
    }

    // ── MQTT client events ──

    @Test
    fun `mjpeg client events publish on change only, never on the initial count`() {
        settle()
        verify(exactly = 0) {
            mqttAlertPublisher.notifyClientEvent(MqttTopics.ClientKind.MJPEG, any(), any())
        }
        clientCount.value = 1
        eventually {
            verify(exactly = 1) {
                mqttAlertPublisher.notifyClientEvent(MqttTopics.ClientKind.MJPEG, connected = true, activeCount = 1)
            }
        }
        clientCount.value = 1
        settle()
        verify(exactly = 1) {
            mqttAlertPublisher.notifyClientEvent(MqttTopics.ClientKind.MJPEG, any(), any())
        }
        clientCount.value = 0
        eventually {
            verify(exactly = 1) {
                mqttAlertPublisher.notifyClientEvent(MqttTopics.ClientKind.MJPEG, connected = false, activeCount = 0)
            }
        }
    }

    // ── ONVIF ──

    @Test
    fun `onvif toggle runs the endpoint lifecycle rule`() {
        eventually {
            verify(exactly = 1) { onvifServer.stop() }
            verify(exactly = 0) { onvifServer.start() }
        }
        onvifEnabled.value = true
        eventually {
            verify(exactly = 1) { onvifServer.start() }
            verify(exactly = 1) { onvifServer.stop() }
        }
    }

    // ── eco idle ──

    @Test
    fun `eco idle toggle lands on the manager`() {
        eventually {
            verify(exactly = 1) { streamingManager.setEcoIdleFpsEnabled(false) }
        }
        ecoIdleFpsEnabled.value = true
        eventually {
            verify(exactly = 1) { streamingManager.setEcoIdleFpsEnabled(true) }
            verify(exactly = 2) { streamingManager.setEcoIdleFpsEnabled(any()) }
        }
    }

    // ── FSI camera resume (blueprint P1 item 11) ──

    @Test
    fun `fsi camera resume toggle lands on the prompt controller`() {
        // The dedicated single-flow rule: the initial emission applies the
        // descriptor default (off), a flip applies the new value — the
        // prompt controller reads the applied flag at each evaluation, so
        // the applier is its only push source.
        eventually {
            verify(exactly = 1) { fsiResumeController.onSettingApplied(false) }
        }
        fsiCameraResume.value = true
        eventually {
            verify(exactly = 1) { fsiResumeController.onSettingApplied(true) }
            verify(exactly = 2) { fsiResumeController.onSettingApplied(any()) }
        }
    }

    // ── boot receiver gate (issue #29) ──

    @Test
    fun `boot gate seeds from the disk truth before the shared flow is collected`() {
        // An opted-in user: disk says ON. The disk read is the hydration
        // signal (the Store Hydration rule) — it suspends until the same
        // DataStore read that populates the shared flow has landed, so the
        // gate's FIRST apply must be the disk value, and nothing may apply
        // the descriptor default before it.
        coEvery { settingsDataStore.resumeStreamsOnBootNow() } returns true
        resumeStreamsOnBoot.value = true

        eventually {
            // Exactly two applies, both ON: the disk seed, then the flow's
            // replay of the same hydrated value — never the default's OFF.
            verify(exactly = 2) { bootReceiverGate.apply(true) }
        }
        verify(exactly = 0) { bootReceiverGate.apply(false) }
    }

    @Test
    fun `boot gate lands an explicit disabled state for a default install`() {
        eventually {
            // Two applies, both OFF — the disk seed, then the flow's replay
            // of the same default (the agreeing-ON case above counts the
            // same pair); the gate never lands on ON.
            verify(exactly = 2) { bootReceiverGate.apply(false) }
        }
        verify(exactly = 0) { bootReceiverGate.apply(true) }
    }

    @Test
    fun `boot gate follows live toggles of the resume-on-boot setting`() {
        eventually {
            verify(atLeast = 1) { bootReceiverGate.apply(false) }
        }
        clearMocks(bootReceiverGate)
        resumeStreamsOnBoot.value = true
        eventually {
            verify(exactly = 1) { bootReceiverGate.apply(true) }
        }
        resumeStreamsOnBoot.value = false
        eventually {
            verify(exactly = 1) { bootReceiverGate.apply(false) }
            verify(exactly = 2) { bootReceiverGate.apply(any()) }
        }
    }

    @Test
    fun `boot gate honors a toggle that lands between the disk read and the subscription`() {
        // Disk says ON, then the user flips OFF before the collector
        // subscribes: the StateFlow replays that fresh OFF intent, and the
        // gate must follow it. A positional skip (drop(1)) discards exactly
        // this replay and leaves the receiver ENABLED after the user turned
        // it off.
        coEvery { settingsDataStore.resumeStreamsOnBootNow() } returns true
        resumeStreamsOnBoot.value = false

        eventually {
            verify(exactly = 1) { bootReceiverGate.apply(true) }
            verify(exactly = 1) { bootReceiverGate.apply(false) }
        }
        verifyOrder {
            bootReceiverGate.apply(true)
            bootReceiverGate.apply(false)
        }
    }

    // ── no cross-application ──

    @Test
    fun `watchdog mqtt and onvif changes never cross-apply onto the streaming or camera runtime`() {
        eventually {
            verify(exactly = 1) { streamingManager.setPort(8080) }
            coVerify(exactly = 1) { cameraService.applySettings(any()) }
            // Settle the three collectors under test before mutating:
            // otherwise a mutation landing between their subscription and
            // their first emission re-runs the rule and breaks the
            // exactly-once pinning on loaded runners.
            verify(exactly = 1) { streamWatchdog.setMaxRetries(3) }
            verify(exactly = 1) { mqttAlertPublisher.close() }
            verify(exactly = 1) { onvifServer.stop() }
        }
        watchdogMaxRetries.value = 9
        mqttEnabled.value = true
        onvifEnabled.value = true
        eventually {
            verify(exactly = 1) { streamWatchdog.setMaxRetries(9) }
            verify(exactly = 1) { mqttAlertPublisher.start() }
            verify(exactly = 1) { onvifServer.start() }
        }
        // A non-gate MQTT setting emission with the gate live re-runs start.
        mqttBrokerHost.value = "broker2.local"
        eventually {
            verify(exactly = 2) { mqttAlertPublisher.start() }
        }
        settle()
        // The web port and the camera snapshot each applied exactly once —
        // their own flows' initial emission — untouched by the three changes.
        verify(exactly = 1) { streamingManager.setPort(8080) }
        verify(exactly = 1) { streamingManager.setTlsEnabled(false) }
        verify(exactly = 1) { streamingManager.setFrameRate(any()) }
        coVerify(exactly = 1) { cameraService.applySettings(any()) }
    }
}
