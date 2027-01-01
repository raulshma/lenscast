package com.raulshma.lenscast.settings

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.raulshma.lenscast.automation.schedule.AutomationRule
import com.raulshma.lenscast.automation.schedule.AutomationSchedulePolicy
import com.raulshma.lenscast.automation.schedule.AutomationTriggerKind
import com.raulshma.lenscast.camera.CameraService
import com.raulshma.lenscast.camera.LightSensorMonitor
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
import com.raulshma.lenscast.data.SettingEntry
import com.raulshma.lenscast.data.SettingPref
import com.raulshma.lenscast.data.SettingsDataStore
import com.raulshma.lenscast.data.StreamAuthSettings
import com.raulshma.lenscast.data.adaptiveBitrateEnabledPref
import com.raulshma.lenscast.data.audioDeviceIdPref
import com.raulshma.lenscast.data.authSettingsPref
import com.raulshma.lenscast.data.automationEnabledPref
import com.raulshma.lenscast.data.automationRulesPref
import com.raulshma.lenscast.data.cameraSettingsPref
import com.raulshma.lenscast.data.ecoIdleFpsEnabledPref
import com.raulshma.lenscast.data.encodedAdaptiveBitrateEnabledPref
import com.raulshma.lenscast.data.fsiCameraResumePref
import com.raulshma.lenscast.data.hlsDvrSegmentsPref
import com.raulshma.lenscast.data.httpsEnabledPref
import com.raulshma.lenscast.data.jpegQualityPref
import com.raulshma.lenscast.data.mdnsEnabledPref
import com.raulshma.lenscast.data.mjpegStaleReapEnabledPref
import com.raulshma.lenscast.data.motionArmDaysMaskPref
import com.raulshma.lenscast.data.motionArmEndMinutePref
import com.raulshma.lenscast.data.motionArmScheduleEnabledPref
import com.raulshma.lenscast.data.motionArmStartMinutePref
import com.raulshma.lenscast.data.motionDetectionEnabledPref
import com.raulshma.lenscast.data.motionPreRollSecondsPref
import com.raulshma.lenscast.data.motionRecordingEnabledPref
import com.raulshma.lenscast.data.motionSensitivityPref
import com.raulshma.lenscast.data.motionZonesPref
import com.raulshma.lenscast.data.mqttBrokerHostPref
import com.raulshma.lenscast.data.mqttBrokerPortPref
import com.raulshma.lenscast.data.mqttDiscoveryPrefixPref
import com.raulshma.lenscast.data.mqttEnabledPref
import com.raulshma.lenscast.data.mqttPasswordPref
import com.raulshma.lenscast.data.mqttTelemetryEnabledPref
import com.raulshma.lenscast.data.mqttTlsPref
import com.raulshma.lenscast.data.mqttUsernamePref
import com.raulshma.lenscast.data.onvifEnabledPref
import com.raulshma.lenscast.data.overlaySettingsPref
import com.raulshma.lenscast.data.parkedDispatcher
import com.raulshma.lenscast.data.photoAspectRatioPref
import com.raulshma.lenscast.data.photoJpegQualityPref
import com.raulshma.lenscast.data.photoMaximizeQualityPref
import com.raulshma.lenscast.data.photoResolutionPref
import com.raulshma.lenscast.data.rawCaptureEnabledPref
import com.raulshma.lenscast.data.recordingAudioEnabledPref
import com.raulshma.lenscast.data.resumeStreamsOnBootPref
import com.raulshma.lenscast.data.rtmpEnabledPref
import com.raulshma.lenscast.data.rtmpUrlPref
import com.raulshma.lenscast.data.rtspBasicAuthCompatPref
import com.raulshma.lenscast.data.rtspEnabledPref
import com.raulshma.lenscast.data.rtspInputFormatPref
import com.raulshma.lenscast.data.rtspBindAddressPref
import com.raulshma.lenscast.data.rtspPortPref
import com.raulshma.lenscast.data.recordingBitrateKbpsPref
import com.raulshma.lenscast.data.videoBitrateKbpsPref
import com.raulshma.lenscast.data.rtspResolutionPref
import com.raulshma.lenscast.data.rtspSubStreamEnabledPref
import com.raulshma.lenscast.data.rtspTlsEnabledPref
import com.raulshma.lenscast.data.rtspVideoCodecPref
import com.raulshma.lenscast.data.soundAdaptiveNoiseFloorPref
import com.raulshma.lenscast.data.soundCooldownSecondsPref
import com.raulshma.lenscast.data.soundDetectionEnabledPref
import com.raulshma.lenscast.data.soundThresholdPercentPref
import com.raulshma.lenscast.data.srtEnabledPref
import com.raulshma.lenscast.data.srtUrlPref
import com.raulshma.lenscast.data.streamAudioBitrateKbpsPref
import com.raulshma.lenscast.data.streamAudioChannelsPref
import com.raulshma.lenscast.data.streamAudioEchoCancellationPref
import com.raulshma.lenscast.data.streamAudioEnabledPref
import com.raulshma.lenscast.data.streamingPortPref
import com.raulshma.lenscast.data.webBindAddressPref
import com.raulshma.lenscast.data.watchdogCheckIntervalSecondsPref
import com.raulshma.lenscast.data.watchdogEnabledPref
import com.raulshma.lenscast.data.watchdogMaxRetriesPref
import com.raulshma.lenscast.data.webStreamingEnabledPref
import com.raulshma.lenscast.data.whipEnabledPref
import com.raulshma.lenscast.data.whipStunServerPref
import com.raulshma.lenscast.data.whipTokenPref
import com.raulshma.lenscast.data.whipUrlPref
import com.raulshma.lenscast.streaming.BootReceiverGate
import com.raulshma.lenscast.streaming.OutputId
import com.raulshma.lenscast.streaming.StreamingManager
import com.raulshma.lenscast.streaming.onvif.OnvifServer
import com.raulshma.lenscast.streaming.rtsp.RtspInputFormat
import com.raulshma.lenscast.streaming.rtsp.RtspResolution
import com.raulshma.lenscast.streaming.rtsp.RtspVideoCodec
import io.mockk.Called
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import io.mockk.verifyOrder
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Event-sequence pass over the [SettingsApplier] — the single owner of
 * "persisted settings -> runtime" application — over the REAL settings store:
 * a real DataStore on a private file (the store takes the DataStore in its
 * constructor, so no test shares the process-wide one), and every runtime
 * collaborator a relaxed mockk.
 *
 * The store's shared StateFlows are parked at their descriptor defaults for
 * the whole test (ParkedDispatcher.kt on the share-in scope): that is exactly
 * what a fresh process serves before the disk read lands. Every test starts
 * from a persisted document in which no setting the applier reads still
 * holds its default ([Seed]), so a runtime call carrying a default value can
 * only have come from a placeholder — and the "day one" tests below pin each
 * rule group to exactly one first act, carrying the persisted value.
 *
 * Everything runs on the test scheduler: the store's lane, the applier's
 * collectors and the test body. A save is answered once its edit has returned
 * and [Rig.drain] has run every reaction it queued; nothing on a timer runs
 * unless a test moves the clock. So every assertion is an exact count — no
 * sleeps, no polling.
 */
class SettingsApplierTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val cameraService: CameraService = mockk(relaxed = true)
    private val streamingManager: StreamingManager = mockk(relaxed = true)
    private val streamWatchdog: StreamWatchdog = mockk(relaxed = true)
    private val mqttAlertPublisher: MqttAlertPublisher = mockk(relaxed = true)
    private val onvifServer: OnvifServer = mockk(relaxed = true)
    private val fsiResumeController: FsiResumeController = mockk(relaxed = true)
    private val bootReceiverGate: BootReceiverGate = mockk(relaxed = true)
    private val lightSensorMonitor: LightSensorMonitor = mockk(relaxed = true)

    // Runtime flows the applier reads off the manager. Real StateFlows, not
    // relaxed answers: a relaxed getter hands back a mock that never emits.
    // The liveness inventory is the OutputSet's per-output truth — a push
    // output is live exactly while its entry is true.
    private val outputActiveStates =
        MutableStateFlow<Map<OutputId, Boolean>>(OutputId.entries.associateWith { false })
    private val clientCount = MutableStateFlow(0)
    private val isStreaming = MutableStateFlow(false)

    private val seed = Seed()

    /** One seeded setting: it must differ from its descriptor default and survive the file. */
    private class Seeded<T>(val pref: SettingPref<T>, val value: T) {
        init {
            check(value != pref.default) { "a seed equals its descriptor default: $value" }
        }

        fun entry() = SettingEntry(pref, value)

        suspend fun survivesTheFile(store: SettingsDataStore): Boolean = store.disk(pref) == value
    }

    /**
     * The persisted document every test starts from: for each setting the
     * applier reads, a value that differs from its descriptor default.
     * Booleans are the flipped default; the numbers sit inside their
     * descriptor bounds; the composite values are in their persisted
     * (sanitized) shape, so each one survives its codec unchanged.
     */
    private class Seed {
        val camera = CameraSettings(
            zoomRatio = 2.5f,
            iso = 800,
            frameRate = 30,
            torchEnabled = true,
            outputRotation = 90,
            orientationLocked = true,
        )
        val port = 9123
        val bindAddress = "loopback"
        val tls = !httpsEnabledPref.default
        val audioEnabled = !streamAudioEnabledPref.default
        val audioBitrate = 96
        val audioChannels = 2
        val audioEcho = !streamAudioEchoCancellationPref.default
        val jpegQuality = 85
        val overlay = OverlaySettings.normalized(
            OverlaySettings(enabled = true, showIlluminance = true, brandingText = "seeded"),
        )
        val rtspEnabled = !rtspEnabledPref.default
        val rtspPort = 9555
        val rtspBindAddress = "127.0.0.1"
        val rtspFormat = RtspInputFormat.NV12
        val rtspResolution = RtspResolution.P720_43
        val videoRate = 3500
        val recordingRate = 12000
        val rtspCodec = RtspVideoCodec.H265
        val rtspTls = !rtspTlsEnabledPref.default
        val rtspSubStream = !rtspSubStreamEnabledPref.default
        val rtspBasicCompat = !rtspBasicAuthCompatPref.default
        val rtmpEnabled = !rtmpEnabledPref.default
        val rtmpUrl = "rtmp://broker/live/key"
        val whipEnabled = !whipEnabledPref.default
        val whipUrl = "https://whip.example/live"
        val whipToken = "token-1"
        val whipStun = "stun:stun.example:3478"
        val srtEnabled = !srtEnabledPref.default
        val srtUrl = "srt://host:9000"
        val photoJpeg = 85
        val photoMaximize = !photoMaximizeQualityPref.default
        val raw = !rawCaptureEnabledPref.default
        val photoAspect = PhotoAspectRatio.R4_3
        val photoResolution = PhotoResolution.MATCH_STREAM
        val web = !webStreamingEnabledPref.default
        val mdns = !mdnsEnabledPref.default
        val adaptive = !adaptiveBitrateEnabledPref.default
        val encodedAdaptive = !encodedAdaptiveBitrateEnabledPref.default
        val hlsDvr = 24
        val auth = StreamAuthSettings(enabled = true, username = "admin", passwordHash = "hash")
        val motionEnabled = !motionDetectionEnabledPref.default
        val motionSensitivity = 60
        val zones = listOf(MotionZone.normalized(MotionZone(id = "z1")))
        val motionRecording = !motionRecordingEnabledPref.default
        val preRoll = 5
        val recordingAudio = !recordingAudioEnabledPref.default
        val armSchedule = !motionArmScheduleEnabledPref.default
        val armStart = 480
        val armEnd = 1200
        val armDays = 42
        val mic = "mic-2"
        val soundEnabled = !soundDetectionEnabledPref.default
        val soundThreshold = 45
        val soundCooldown = 25
        val soundFloor = !soundAdaptiveNoiseFloorPref.default
        val watchdogEnabled = !watchdogEnabledPref.default
        val watchdogRetries = 7
        val watchdogInterval = 9
        val reap = !mjpegStaleReapEnabledPref.default
        val mqttEnabled = !mqttEnabledPref.default
        val mqttHost = "broker.local"
        val mqttPort = 8884
        val mqttUser = "user"
        val mqttPassword = "pw"
        val mqttTls = !mqttTlsPref.default
        val mqttPrefix = "lcseed"
        val mqttTelemetry = !mqttTelemetryEnabledPref.default
        val onvif = !onvifEnabledPref.default
        val eco = !ecoIdleFpsEnabledPref.default
        val fsi = !fsiCameraResumePref.default
        val boot = !resumeStreamsOnBootPref.default
        // The engine on, with one rule that reads ambient light: the only
        // shape whose light-sensor verdict is on.
        val automation = true
        val rules = listOf(
            AutomationSchedulePolicy.sanitizeRule(
                AutomationRule(id = "r1", name = "Night light", triggerType = AutomationTriggerKind.ILLUMINANCE),
            ),
        )

        val values = listOf(
            Seeded(cameraSettingsPref, camera),
            Seeded(streamingPortPref, port),
            Seeded(webBindAddressPref, bindAddress),
            Seeded(httpsEnabledPref, tls),
            Seeded(streamAudioEnabledPref, audioEnabled),
            Seeded(streamAudioBitrateKbpsPref, audioBitrate),
            Seeded(streamAudioChannelsPref, audioChannels),
            Seeded(streamAudioEchoCancellationPref, audioEcho),
            Seeded(jpegQualityPref, jpegQuality),
            Seeded(overlaySettingsPref, overlay),
            Seeded(rtspEnabledPref, rtspEnabled),
            Seeded(rtspPortPref, rtspPort),
            Seeded(rtspBindAddressPref, rtspBindAddress),
            Seeded(rtspInputFormatPref, rtspFormat),
            Seeded(rtspResolutionPref, rtspResolution),
            Seeded(videoBitrateKbpsPref, videoRate),
            Seeded(recordingBitrateKbpsPref, recordingRate),
            Seeded(rtspVideoCodecPref, rtspCodec),
            Seeded(rtspTlsEnabledPref, rtspTls),
            Seeded(rtspSubStreamEnabledPref, rtspSubStream),
            Seeded(rtspBasicAuthCompatPref, rtspBasicCompat),
            Seeded(rtmpEnabledPref, rtmpEnabled),
            Seeded(rtmpUrlPref, rtmpUrl),
            Seeded(whipEnabledPref, whipEnabled),
            Seeded(whipUrlPref, whipUrl),
            Seeded(whipTokenPref, whipToken),
            Seeded(whipStunServerPref, whipStun),
            Seeded(srtEnabledPref, srtEnabled),
            Seeded(srtUrlPref, srtUrl),
            Seeded(photoJpegQualityPref, photoJpeg),
            Seeded(photoMaximizeQualityPref, photoMaximize),
            Seeded(rawCaptureEnabledPref, raw),
            Seeded(photoAspectRatioPref, photoAspect),
            Seeded(photoResolutionPref, photoResolution),
            Seeded(webStreamingEnabledPref, web),
            Seeded(mdnsEnabledPref, mdns),
            Seeded(adaptiveBitrateEnabledPref, adaptive),
            Seeded(encodedAdaptiveBitrateEnabledPref, encodedAdaptive),
            Seeded(hlsDvrSegmentsPref, hlsDvr),
            Seeded(authSettingsPref, auth),
            Seeded(motionDetectionEnabledPref, motionEnabled),
            Seeded(motionSensitivityPref, motionSensitivity),
            Seeded(motionZonesPref, zones),
            Seeded(motionRecordingEnabledPref, motionRecording),
            Seeded(motionPreRollSecondsPref, preRoll),
            Seeded(recordingAudioEnabledPref, recordingAudio),
            Seeded(motionArmScheduleEnabledPref, armSchedule),
            Seeded(motionArmStartMinutePref, armStart),
            Seeded(motionArmEndMinutePref, armEnd),
            Seeded(motionArmDaysMaskPref, armDays),
            Seeded(audioDeviceIdPref, mic),
            Seeded(soundDetectionEnabledPref, soundEnabled),
            Seeded(soundThresholdPercentPref, soundThreshold),
            Seeded(soundCooldownSecondsPref, soundCooldown),
            Seeded(soundAdaptiveNoiseFloorPref, soundFloor),
            Seeded(watchdogEnabledPref, watchdogEnabled),
            Seeded(watchdogMaxRetriesPref, watchdogRetries),
            Seeded(watchdogCheckIntervalSecondsPref, watchdogInterval),
            Seeded(mjpegStaleReapEnabledPref, reap),
            Seeded(mqttEnabledPref, mqttEnabled),
            Seeded(mqttBrokerHostPref, mqttHost),
            Seeded(mqttBrokerPortPref, mqttPort),
            Seeded(mqttUsernamePref, mqttUser),
            Seeded(mqttPasswordPref, mqttPassword),
            Seeded(mqttTlsPref, mqttTls),
            Seeded(mqttDiscoveryPrefixPref, mqttPrefix),
            Seeded(mqttTelemetryEnabledPref, mqttTelemetry),
            Seeded(onvifEnabledPref, onvif),
            Seeded(ecoIdleFpsEnabledPref, eco),
            Seeded(fsiCameraResumePref, fsi),
            Seeded(resumeStreamsOnBootPref, boot),
            Seeded(automationEnabledPref, automation),
            Seeded(automationRulesPref, rules),
        )
    }

    /**
     * One applier over one private store. [set] is the way a test persists a
     * change: it returns once the file holds the value AND every rule has
     * reacted to it.
     */
    private class Rig(
        val store: SettingsDataStore,
        val applier: SettingsApplier,
        private val rules: CoroutineScope,
        private val scheduler: TestCoroutineScheduler,
    ) {
        fun start() = applier.start(rules)

        /** Runs every task queued on the test lane — and nothing on a timer. */
        fun drain() = scheduler.runCurrent()

        suspend fun <T> set(pref: SettingPref<T>, value: T) {
            store.set(pref, value)
            drain()
        }

        /** One transaction for several settings: the rules see ONE new document. */
        suspend fun save(vararg entries: SettingEntry<*>) {
            store.saveEntries(entries.toList())
            drain()
        }

        fun stopRules() = rules.cancel()
    }

    /**
     * [seeded] = false is the fresh install: nothing has ever been persisted,
     * so the file is empty and every setting decodes to its default.
     * [started] = false hands the rig over before any rule exists.
     */
    private fun applierTest(
        debounceMs: Long = 0,
        seeded: Boolean = true,
        started: Boolean = true,
        freshInstall: Boolean = false,
        body: suspend TestScope.(Rig) -> Unit,
    ) = runTest {
        val storeLane = CoroutineScope(coroutineContext + SupervisorJob(coroutineContext.job))
        val store = SettingsDataStore(
            context = mockk<Context>(),
            shareInScope = CoroutineScope(SupervisorJob() + parkedDispatcher()),
            dataStore = PreferenceDataStoreFactory.create(
                scope = storeLane,
                produceFile = { File(temporaryFolder.newFolder(), "applier.preferences_pb") },
            ),
        )
        every { streamingManager.outputActiveStates } returns outputActiveStates
        every { streamingManager.clientCount } returns clientCount
        every { streamingManager.isStreaming } returns isStreaming
        every { streamingManager.getRtspClients() } returns emptyList()
        // The photo rule hops to Main before a CameraX rebind; on the test
        // lane that hop stays inside the same drain.
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val rules = CoroutineScope(coroutineContext + SupervisorJob(coroutineContext.job))
        val rig = Rig(
            store = store,
            applier = SettingsApplier(
                store, cameraService, streamingManager, streamWatchdog,
                mqttAlertPublisher, onvifServer, fsiResumeController,
                bootReceiverGate, lightSensorMonitor,
                serverApplyDebounceMs = debounceMs,
                deferServerUntilOnboarded = freshInstall,
            ),
            rules = rules,
            scheduler = testScheduler,
        )
        try {
            if (seeded) {
                store.saveEntries(seed.values.map { it.entry() })
                for (setting in seed.values) {
                    check(setting.survivesTheFile(store)) { "a seed did not survive the file: ${setting.value}" }
                }
            }
            if (started) {
                rig.start()
                rig.drain()
            }
            body(rig)
        } finally {
            rig.stopRules()
            storeLane.cancel()
            Dispatchers.resetMain()
        }
    }

    /** Flip one output in the liveness inventory the MQTT stream-state rule diffs. */
    private fun setOutputActive(rig: Rig, id: OutputId, on: Boolean) {
        outputActiveStates.value = outputActiveStates.value + (id to on)
        rig.drain()
    }

    // ── day one: no rule acts on a placeholder ──
    //
    // The shared flows still replay the descriptor defaults (the share-in
    // scope is parked), so the one act each rule made came from the file: it
    // carries the persisted value, and the default-valued call never happened.

    @Test
    fun `a new viewer never publishes a camera server and switching back starts it`() =
        applierTest(seeded = false, freshInstall = true) { rig ->
            verify(exactly = 0) { streamingManager.ensureServerRunning() }
            rig.store.saveViewerMode(true)
            rig.drain()
            assertEquals(true, rig.store.viewerModeFromDisk())
            assertEquals(true, rig.store.onboardingCompletedFromDisk())
            assertEquals(null, rig.store.viewerDeviceFromDisk())
            rig.store.saveViewerDevice("cam-2")
            rig.drain()
            assertEquals("cam-2", rig.store.viewerDeviceFromDisk())
            verify(exactly = 0) { streamingManager.ensureServerRunning() }
            rig.store.saveViewerMode(false)
            rig.drain()
            verify(exactly = 1) { streamingManager.ensureServerRunning() }
            assertEquals(false, rig.store.viewerModeFromDisk())
            rig.store.saveViewerMode(true)
            rig.drain()
            verify(exactly = 2) { streamingManager.stopIdleViewerServer() }
        }

    @Test
    fun `persisted viewer mode suppresses server start before any UI attaches`() =
        applierTest(started = false) { rig ->
            rig.store.saveViewerMode(true)
            rig.start()
            rig.drain()
            verify(exactly = 0) { streamingManager.ensureServerRunning() }
            verify(exactly = 0) { onvifServer.start() }
        }

    @Test
    fun `the web server starts on the persisted port and TLS mode, never on the default port`() = applierTest { rig ->
        assertEquals(streamingPortPref.default, rig.store.streamingPort.value)

        verify(exactly = 1) { streamingManager.setPort(seed.port) }
        verify(exactly = 0) { streamingManager.setPort(streamingPortPref.default) }
        verify(exactly = 1) { streamingManager.setBindAddress(seed.bindAddress) }
        verify(exactly = 0) { streamingManager.setBindAddress(webBindAddressPref.default) }
        verify(exactly = 1) { streamingManager.setTlsEnabled(seed.tls) }
        verify(exactly = 0) { streamingManager.setTlsEnabled(httpsEnabledPref.default) }
        // One ordered transport cycle: TLS lands before the port and bind.
        verifyOrder {
            streamingManager.setTlsEnabled(seed.tls)
            streamingManager.setPort(seed.port)
            streamingManager.setBindAddress(seed.bindAddress)
            streamingManager.ensureServerRunning()
        }
        verify(exactly = 1) { streamingManager.ensureServerRunning() }
    }

    @Test
    fun `the camera's first snapshot is the persisted one`() = applierTest { rig ->
        assertEquals(cameraSettingsPref.default, rig.store.settings.value)

        coVerify(exactly = 1) { cameraService.applySettings(seed.camera) }
        coVerify(exactly = 0) { cameraService.applySettings(cameraSettingsPref.default) }
    }

    @Test
    fun `frame rate, output rotation and the encode tier start from the persisted document`() = applierTest { rig ->
        verify(exactly = 1) { streamingManager.setFrameRate(seed.camera.frameRate) }
        verify(exactly = 0) { streamingManager.setFrameRate(cameraSettingsPref.default.frameRate) }
        verify(exactly = 1) {
            streamingManager.setOutputRotation(seed.camera.outputRotation, seed.camera.orientationLocked)
        }
        verify(exactly = 0) {
            streamingManager.setOutputRotation(cameraSettingsPref.default.outputRotation, cameraSettingsPref.default.orientationLocked)
        }
        coVerify(exactly = 1) {
            cameraService.setStreamTarget(StreamTarget(960, 720, StreamAspect.STANDARD_4_3))
        }
        coVerify(exactly = 1) { cameraService.setStreamTarget(any()) }
    }

    @Test
    fun `the photo capture config starts from the persisted knobs`() = applierTest { rig ->
        verify(exactly = 1) {
            cameraService.applyPhotoCaptureConfig(
                PhotoCapturePlan.PhotoCaptureConfig(85, seed.photoMaximize, seed.raw, PhotoAspectRatio.R4_3, PhotoResolution.MATCH_STREAM)
            )
        }
        verify(exactly = 1) { cameraService.applyPhotoCaptureConfig(any()) }
    }

    @Test
    fun `audio, jpeg quality, overlay and discovery start from the persisted settings`() = applierTest { rig ->
        verify(exactly = 1) {
            streamingManager.setAudioConfig(seed.audioEnabled, seed.audioBitrate, seed.audioChannels, seed.audioEcho)
        }
        verify(exactly = 0) {
            streamingManager.setAudioConfig(
                streamAudioEnabledPref.default,
                streamAudioBitrateKbpsPref.default,
                streamAudioChannelsPref.default,
                streamAudioEchoCancellationPref.default,
            )
        }
        verify(exactly = 1) { streamingManager.setJpegQuality(seed.jpegQuality) }
        verify(exactly = 0) { streamingManager.setJpegQuality(jpegQualityPref.default) }
        verify(exactly = 1) { streamingManager.setOverlaySettings(seed.overlay) }
        verify(exactly = 0) { streamingManager.setOverlaySettings(overlaySettingsPref.default) }
        verify(exactly = 1) { streamingManager.setWebStreamingEnabled(seed.web) }
        verify(exactly = 0) { streamingManager.setWebStreamingEnabled(webStreamingEnabledPref.default) }
        verify(exactly = 1) { streamingManager.setMdnsEnabled(seed.mdns) }
        verify(exactly = 1) { streamingManager.setAdaptiveBitrateEnabled(seed.adaptive) }
        verify(exactly = 0) { streamingManager.setAdaptiveBitrateEnabled(adaptiveBitrateEnabledPref.default) }
        verify(exactly = 1) { streamingManager.setEncodedAdaptiveBitrateEnabled(seed.encodedAdaptive) }
        verify(exactly = 1) { streamingManager.setHlsDvrSegments(seed.hlsDvr) }
    }

    @Test
    fun `the rtsp group, its own flags and the auth settings start persisted`() = applierTest { rig ->
        verify(exactly = 1) { streamingManager.setRtspEnabled(seed.rtspEnabled) }
        verify(exactly = 0) { streamingManager.setRtspEnabled(rtspEnabledPref.default) }
        verify(exactly = 1) { streamingManager.setRtspPort(seed.rtspPort) }
        verify(exactly = 1) { streamingManager.setRtspBindAddress(seed.rtspBindAddress) }
        verify(exactly = 0) { streamingManager.setRtspBindAddress(rtspBindAddressPref.default) }
        verify(exactly = 1) { streamingManager.setRtspInputFormat(seed.rtspFormat) }
        verify(exactly = 1) { streamingManager.setRtspResolution(seed.rtspResolution, seed.videoRate) }
        verify(exactly = 1) { streamingManager.recordingBitrateKbps = seed.recordingRate }
        verify(exactly = 0) { streamingManager.recordingBitrateKbps = 0 }
        verify(exactly = 1) { streamingManager.setRtspVideoCodec(seed.rtspCodec) }
        verify(exactly = 1) { streamingManager.setRtspTlsEnabled(seed.rtspTls) }
        verify(exactly = 1) { streamingManager.setRtspSubStreamEnabled(seed.rtspSubStream) }
        verify(exactly = 1) { streamingManager.refreshRtspAuth() }
        verify(exactly = 1) { streamingManager.updateAuthSettings(seed.auth) }
        verify(exactly = 0) { streamingManager.updateAuthSettings(authSettingsPref.default) }
    }

    @Test
    fun `motion, pre-recording, microphone, sound, stale-reap and eco idle start from the persisted settings`() = applierTest { rig ->
        verify(exactly = 1) { streamingManager.setMotionDetectionEnabled(seed.motionEnabled) }
        verify(exactly = 0) { streamingManager.setMotionDetectionEnabled(motionDetectionEnabledPref.default) }
        verify(exactly = 1) { streamingManager.setMotionSensitivity(seed.motionSensitivity / 100f) }
        verify(exactly = 1) { streamingManager.setMotionZones(seed.zones) }
        verify(exactly = 1) { streamingManager.setAudioDeviceId(seed.mic) }
        verify(exactly = 1) { streamingManager.setSoundDetection(seed.soundEnabled, seed.soundThreshold, seed.soundFloor) }
        verify(exactly = 1) { streamingManager.setSoundCooldownSeconds(seed.soundCooldown) }
        verify(exactly = 1) { streamingManager.setHttpStaleReapEnabled(seed.reap) }
        verify(exactly = 0) { streamingManager.setHttpStaleReapEnabled(mjpegStaleReapEnabledPref.default) }
        verify(exactly = 1) { streamingManager.setEcoIdleFpsEnabled(seed.eco) }
        // The eight pre-recording inputs arrive as ONE snapshot.
        verify(exactly = 1) {
            streamingManager.setPreRecordingConfig(
                motionEnabled = seed.motionEnabled,
                motionRecordingEnabled = seed.motionRecording,
                preRollSeconds = seed.preRoll,
                recordingAudioEnabled = seed.recordingAudio,
                armScheduleEnabled = seed.armSchedule,
                armStartMinute = seed.armStart,
                armEndMinute = seed.armEnd,
                armDaysMask = seed.armDays,
            )
        }
        verify(exactly = 0) {
            streamingManager.setPreRecordingConfig(
                motionEnabled = motionDetectionEnabledPref.default,
                motionRecordingEnabled = motionRecordingEnabledPref.default,
                preRollSeconds = motionPreRollSecondsPref.default,
                recordingAudioEnabled = recordingAudioEnabledPref.default,
                armScheduleEnabled = motionArmScheduleEnabledPref.default,
                armStartMinute = motionArmStartMinutePref.default,
                armEndMinute = motionArmEndMinutePref.default,
                armDaysMask = motionArmDaysMaskPref.default,
            )
        }
    }

    @Test
    fun `the push outputs start armed with their persisted targets, target before gate`() = applierTest { rig ->
        verifyOrder {
            streamingManager.setRtmpUrl(seed.rtmpUrl)
            streamingManager.setRtmpEnabled(seed.rtmpEnabled)
        }
        verifyOrder {
            streamingManager.setWhipUrl(seed.whipUrl)
            streamingManager.setWhipToken(seed.whipToken)
            streamingManager.setWhipStunServer(seed.whipStun)
            streamingManager.setWhipEnabled(seed.whipEnabled)
        }
        verifyOrder {
            streamingManager.setSrtUrl(seed.srtUrl)
            streamingManager.setSrtEnabled(seed.srtEnabled)
        }
        verify(exactly = 0) { streamingManager.setRtmpEnabled(rtmpEnabledPref.default) }
        verify(exactly = 0) { streamingManager.setWhipEnabled(whipEnabledPref.default) }
        verify(exactly = 0) { streamingManager.setSrtEnabled(srtEnabledPref.default) }
    }

    @Test
    fun `the watchdog, the mqtt connection and the onvif endpoint start from the persisted flags`() = applierTest { rig ->
        verify(exactly = 1) { streamWatchdog.setEnabled(seed.watchdogEnabled) }
        verify(exactly = 1) { streamWatchdog.setMaxRetries(seed.watchdogRetries) }
        verify(exactly = 1) { streamWatchdog.setCheckIntervalSeconds(seed.watchdogInterval) }
        verify(exactly = 0) { streamWatchdog.setEnabled(watchdogEnabledPref.default) }
        // Enabled on disk: the connection rule's first run is connect/announce
        // — the disabled default never closed it first.
        verify(exactly = 1) { mqttAlertPublisher.start() }
        verify(exactly = 0) { mqttAlertPublisher.close() }
        // ONVIF is seeded on, but the seeded web bind is loopback: the
        // LAN discovery gate (issue #44) keeps the responder down.
        verify(exactly = 0) { onvifServer.start() }
        verify(exactly = 1) { onvifServer.stop() }
    }

    @Test
    fun `the boot receiver gate and the fsi prompt start from the persisted state`() = applierTest { rig ->
        verify(exactly = 1) { bootReceiverGate.apply(seed.boot) }
        verify(exactly = 0) { bootReceiverGate.apply(!seed.boot) }
        verify(exactly = 1) { fsiResumeController.onSettingApplied(seed.fsi) }
        verify(exactly = 0) { fsiResumeController.onSettingApplied(!seed.fsi) }
    }

    @Test
    fun `the light sensor's two settings inputs start from the persisted verdicts`() = applierTest { rig ->
        verify(exactly = 1) { lightSensorMonitor.setAutomationDemand(true) }
        verify(exactly = 0) { lightSensorMonitor.setAutomationDemand(false) }
        verify(exactly = 1) { lightSensorMonitor.setOverlayEnabled(true) }
        verify(exactly = 1) { lightSensorMonitor.setStreamingActive(false) }
    }

    @Test
    fun `a fresh install applies each default once - the gate lands its state and mqtt never connects`() =
        applierTest(seeded = false) { rig ->
            coVerify(exactly = 1) { cameraService.applySettings(cameraSettingsPref.default) }
            coVerify(exactly = 1) { cameraService.applySettings(any()) }
            verify(exactly = 1) { bootReceiverGate.apply(resumeStreamsOnBootPref.default) }
            verify(exactly = 1) { bootReceiverGate.apply(any()) }
            verify(exactly = 1) { mqttAlertPublisher.close() }
            verify(exactly = 0) { mqttAlertPublisher.start() }
        }

    // ── flush + direct apply: the restore's serialized camera-apply seam ──

    @Test
    fun `flush returns only once the snapshot on disk has completed its apply`() = applierTest { rig ->
        // The service parks inside the apply: the call is made, the apply is
        // not finished.
        val parked = CompletableDeferred<Unit>()
        coEvery { cameraService.applySettings(any()) } coAnswers { parked.await() }
        val next = seed.camera.copy(iso = 400)
        rig.set(cameraSettingsPref, next)
        coVerify(exactly = 1) { cameraService.applySettings(next) }

        val flush = async { rig.applier.flushCameraApply() }
        rig.drain()
        assertFalse(flush.isCompleted)

        parked.complete(Unit)
        rig.drain()
        assertTrue(flush.isCompleted)
        // It returned on convergence, not by sitting out the timeout.
        assertEquals(0L, testScheduler.currentTime)
    }

    @Test
    fun `flush waits for the last snapshot of a burst, and the snapshots behind it are never applied`() =
        applierTest(started = false) { rig ->
            // The seed's own apply is parked inside the service, so everything
            // saved while it is in flight piles up behind it.
            val parked = CompletableDeferred<Unit>()
            coEvery { cameraService.applySettings(any()) } coAnswers { parked.await() }
            rig.start()
            rig.drain()
            coVerify(exactly = 1) { cameraService.applySettings(seed.camera) }

            rig.set(cameraSettingsPref, seed.camera.copy(iso = 400))
            // Ends on 500, not back on the seed's own 800: a burst returning
            // to the seed value re-applies it (conflation drops the 400, and
            // the collector cannot know the last snapshot equals the one it
            // already applied — idempotent, but a second apply).
            rig.set(cameraSettingsPref, seed.camera.copy(iso = 500))
            val flush = async { rig.applier.flushCameraApply() }
            rig.drain()
            assertFalse(flush.isCompleted)

            parked.complete(Unit)
            rig.drain()
            assertTrue(flush.isCompleted)
            coVerify(exactly = 1) { cameraService.applySettings(seed.camera.copy(iso = 500)) }
            coVerify(exactly = 1) { cameraService.applySettings(seed.camera) }
            coVerify(exactly = 0) { cameraService.applySettings(seed.camera.copy(iso = 400)) }
            coVerify(exactly = 2) { cameraService.applySettings(any()) }
        }

    @Test
    fun `flush joins on the file, not on a shared flow's value`() = applierTest { rig ->
        // The shared flow still replays the default — the placeholder a
        // value-based join would wait for in vain, since the camera holds
        // the persisted snapshot, not that one.
        assertEquals(cameraSettingsPref.default, rig.store.settings.value)

        rig.applier.flushCameraApply()

        assertEquals(0L, testScheduler.currentTime)
    }

    @Test
    fun `flush gives up at its timeout when no rule can converge it`() = applierTest { rig ->
        rig.stopRules()
        rig.set(cameraSettingsPref, seed.camera.copy(iso = 400))

        val flush = async { rig.applier.flushCameraApply() }
        rig.drain()
        advanceTimeBy(4_999)
        assertFalse(flush.isCompleted)
        advanceTimeBy(1)
        rig.drain()
        assertTrue(flush.isCompleted)
    }

    @Test
    fun `flush on an applier that was never started returns without touching anything`() =
        applierTest(started = false) { rig ->
            rig.applier.flushCameraApply()

            coVerify(exactly = 0) { cameraService.applySettings(any()) }
            verify { cameraService wasNot Called }
            assertEquals(0L, testScheduler.currentTime)
        }

    @Test
    fun `a direct apply waits for a store-driven apply in flight`() = applierTest { rig ->
        val parked = CompletableDeferred<Unit>()
        coEvery { cameraService.applySettings(any()) } coAnswers { parked.await() }
        val driven = seed.camera.copy(iso = 400)
        rig.set(cameraSettingsPref, driven)
        val live = seed.camera.copy(zoomRatio = 4f)

        val direct = async { rig.applier.applyCameraSettingsNow(live) }
        rig.drain()
        assertFalse(direct.isCompleted)
        coVerify(exactly = 0) { cameraService.applySettings(live) }

        parked.complete(Unit)
        rig.drain()
        assertTrue(direct.isCompleted)
        coVerifyOrder {
            cameraService.applySettings(driven)
            cameraService.applySettings(live)
        }
    }

    @Test
    fun `a direct apply lands at once when nothing is in flight, and later snapshots still land`() =
        applierTest { rig ->
            val live = seed.camera.copy(zoomRatio = 4f)
            rig.applier.applyCameraSettingsNow(live)
            coVerify(exactly = 1) { cameraService.applySettings(live) }

            val next = live.copy(iso = 200)
            rig.set(cameraSettingsPref, next)
            rig.applier.flushCameraApply()
            coVerify(exactly = 1) { cameraService.applySettings(next) }
        }

    @Test
    fun `a camera action applies the intent first and persists second, under one lock`() = applierTest { rig ->
        val doc = seed.camera.copy(torchStrength = 3)
        var onDiskWhenApplied: CameraSettings? = null
        coEvery { cameraService.applySettings(doc, true) } coAnswers {
            onDiskWhenApplied = rig.store.disk(cameraSettingsPref)
        }

        rig.applier.applyCameraAction(doc, true)
        rig.drain()

        // The intent apply ran while the file still held the previous snapshot...
        assertEquals(seed.camera, onDiskWhenApplied)
        // ...and the persist followed it.
        assertEquals(doc, rig.store.disk(cameraSettingsPref))
        coVerify(exactly = 1) { cameraService.applySettings(doc, true) }
        // The collector's restatement of the persisted snapshot is the plain apply.
        coVerify(exactly = 1) { cameraService.applySettings(doc, null) }
    }

    @Test
    fun `the torch fact persister folds the LED fact into the file and the camera follows`() = applierTest { rig ->
        val persister = slot<suspend (Boolean) -> Unit>()
        verify { cameraService.setTorchFactPersister(capture(persister)) }

        persister.captured(false)
        rig.drain()

        // One field moved inside the file's own snapshot — never a whole
        // document written over it.
        assertEquals(seed.camera.copy(torchEnabled = false), rig.store.disk(cameraSettingsPref))
        coVerify(exactly = 1) { cameraService.applySettings(seed.camera.copy(torchEnabled = false)) }
    }

    // ── camera settings: whole-snapshot re-apply + frame-rate asymmetry ──

    @Test
    fun `a camera change re-applies the whole snapshot to the camera service`() = applierTest { rig ->
        val next = seed.camera.copy(zoomRatio = 3f)
        rig.set(cameraSettingsPref, next)
        coVerify(exactly = 1) { cameraService.applySettings(next) }
        coVerify(exactly = 2) { cameraService.applySettings(any()) }
    }

    @Test
    fun `a frame rate change fans out once, and an unrelated camera change does not re-fire it`() =
        applierTest { rig ->
            rig.set(cameraSettingsPref, seed.camera.copy(frameRate = 15))
            verify(exactly = 1) { streamingManager.setFrameRate(15) }
            verify(exactly = 2) { streamingManager.setFrameRate(any()) }

            // Same frame rate, different camera field: the snapshot is
            // re-applied (idempotent by contract), the runtime frame rate is not.
            rig.set(cameraSettingsPref, seed.camera.copy(frameRate = 15, zoomRatio = 3f))
            coVerify(exactly = 3) { cameraService.applySettings(any()) }
            verify(exactly = 1) { streamingManager.setFrameRate(15) }
            verify(exactly = 2) { streamingManager.setFrameRate(any()) }
        }

    @Test
    fun `an output rotation change lands with its lock flag`() = applierTest { rig ->
        rig.set(cameraSettingsPref, seed.camera.copy(outputRotation = 180))
        verify(exactly = 1) { streamingManager.setOutputRotation(180, true) }
        verify(exactly = 2) { streamingManager.setOutputRotation(any(), any()) }
    }

    // ── web server port + TLS ──

    @Test
    fun `a port change applies once and re-runs ensureServerRunning, and an identical save re-applies nothing`() =
        applierTest { rig ->
            rig.set(streamingPortPref, 9231)
            verify(exactly = 1) { streamingManager.setPort(9231) }
            verify(exactly = 2) { streamingManager.setTlsEnabled(seed.tls) }
            verify(exactly = 2) { streamingManager.ensureServerRunning() }

            rig.set(streamingPortPref, 9231)
            verify(exactly = 2) { streamingManager.setPort(any()) }
            verify(exactly = 2) { streamingManager.setTlsEnabled(any()) }
            verify(exactly = 2) { streamingManager.ensureServerRunning() }
        }

    @Test
    fun `a tls toggle rides the same ordered transport cycle`() = applierTest { rig ->
        rig.set(httpsEnabledPref, !seed.tls)
        verify(exactly = 1) { streamingManager.setTlsEnabled(!seed.tls) }
        verify(exactly = 2) { streamingManager.setTlsEnabled(any()) }
        verify(exactly = 2) { streamingManager.setPort(seed.port) }
        verify(exactly = 2) { streamingManager.ensureServerRunning() }
        // One rule, TLS first: this order is what keeps the port and TLS
        // restart cycles from interleaving (the EADDRINUSE desync).
        verifyOrder {
            streamingManager.setTlsEnabled(!seed.tls)
            streamingManager.setPort(seed.port)
            streamingManager.ensureServerRunning()
        }
    }

    @Test
    fun `a slider burst of port values lands as one debounced restart`() = applierTest(debounceMs = 400) { rig ->
        // Even the first value waits out the window.
        verify(exactly = 0) { streamingManager.setPort(any()) }
        advanceTimeBy(399)
        rig.drain()
        verify(exactly = 0) { streamingManager.setPort(any()) }
        advanceTimeBy(1)
        rig.drain()
        verify(exactly = 1) { streamingManager.setPort(seed.port) }
        verify(exactly = 1) { streamingManager.ensureServerRunning() }

        // A drag: one value per frame, each inside the previous one's window.
        rig.set(streamingPortPref, 9000)
        advanceTimeBy(30)
        rig.set(streamingPortPref, 11000)
        advanceTimeBy(30)
        rig.set(streamingPortPref, 13000)
        advanceTimeBy(150)
        rig.drain()
        verify(exactly = 1) { streamingManager.setPort(any()) }

        advanceTimeBy(250)
        rig.drain()
        verify(exactly = 1) { streamingManager.setPort(13000) }
        verify(exactly = 2) { streamingManager.ensureServerRunning() }

        // Outliving the window: no trailing applies behind the last value.
        advanceTimeBy(1_000)
        rig.drain()
        verify(exactly = 0) { streamingManager.setPort(9000) }
        verify(exactly = 0) { streamingManager.setPort(11000) }
        verify(exactly = 2) { streamingManager.setPort(any()) }
        verify(exactly = 2) { streamingManager.ensureServerRunning() }
    }

    // ── stream outputs ──

    @Test
    fun `one audio field change lands as a single coalesced setAudioConfig`() = applierTest { rig ->
        rig.set(streamAudioBitrateKbpsPref, 128)
        verify(exactly = 1) {
            streamingManager.setAudioConfig(seed.audioEnabled, 128, seed.audioChannels, seed.audioEcho)
        }
        verify(exactly = 2) { streamingManager.setAudioConfig(any(), any(), any(), any()) }
    }

    @Test
    fun `a jpeg change re-applies the quality and the overlay as one group`() = applierTest { rig ->
        rig.set(jpegQualityPref, 90)
        verify(exactly = 1) { streamingManager.setJpegQuality(90) }
        verify(exactly = 2) { streamingManager.setJpegQuality(any()) }
        verify(exactly = 2) { streamingManager.setOverlaySettings(seed.overlay) }

        // ...and the other way round: the group is one rule either direction.
        val overlay = seed.overlay.copy(showTimestamp = false)
        rig.set(overlaySettingsPref, overlay)
        verify(exactly = 1) { streamingManager.setOverlaySettings(overlay) }
        verify(exactly = 3) { streamingManager.setOverlaySettings(any()) }
        verify(exactly = 3) { streamingManager.setJpegQuality(any()) }
    }

    @Test
    fun `stream and next recording bitrate writes are independent`() = applierTest { rig ->
        rig.set(videoBitrateKbpsPref, 0)
        verify(exactly = 1) { streamingManager.setRtspResolution(seed.rtspResolution, 0) }
        rig.set(recordingBitrateKbpsPref, 6000)
        verify(exactly = 1) { streamingManager.recordingBitrateKbps = 6000 }
        verify(exactly = 2) { streamingManager.setRtspResolution(any(), any()) }
    }

    @Test
    fun `one rtsp field change re-applies the whole rtsp group in one pass`() = applierTest { rig ->
        rig.set(rtspPortPref, 9655)
        verify(exactly = 1) { streamingManager.setRtspPort(9655) }
        verify(exactly = 2) { streamingManager.setRtspPort(any()) }
        verify(exactly = 2) { streamingManager.setRtspEnabled(seed.rtspEnabled) }
        verify(exactly = 2) { streamingManager.setRtspInputFormat(seed.rtspFormat) }
        verify(exactly = 2) { streamingManager.setRtspResolution(seed.rtspResolution, seed.videoRate) }
        verify(exactly = 2) { streamingManager.setRtspVideoCodec(seed.rtspCodec) }
    }

    @Test
    fun `the rtsp tls, sub-stream and basic-compat toggles each follow their own flag`() = applierTest { rig ->
        rig.set(rtspTlsEnabledPref, !seed.rtspTls)
        verify(exactly = 1) { streamingManager.setRtspTlsEnabled(!seed.rtspTls) }
        rig.set(rtspSubStreamEnabledPref, !seed.rtspSubStream)
        verify(exactly = 1) { streamingManager.setRtspSubStreamEnabled(!seed.rtspSubStream) }
        rig.set(rtspBasicAuthCompatPref, !seed.rtspBasicCompat)
        verify(exactly = 2) { streamingManager.refreshRtspAuth() }
        // None of the three re-fires the RTSP group...
        verify(exactly = 1) { streamingManager.setRtspEnabled(seed.rtspEnabled) }
        verify(exactly = 1) { streamingManager.setRtspEnabled(any()) }
        // ...and a group change re-fires none of them.
        rig.set(rtspPortPref, 9655)
        verify(exactly = 1) { streamingManager.setRtspPort(9655) }
        verify(exactly = 2) { streamingManager.setRtspTlsEnabled(any()) }
        verify(exactly = 2) { streamingManager.setRtspSubStreamEnabled(any()) }
        verify(exactly = 2) { streamingManager.refreshRtspAuth() }
    }

    @Test
    fun `the encode resolution's tier lands on the camera analysis seam, alone`() = applierTest { rig ->
        rig.set(rtspResolutionPref, RtspResolution.P1080_43)
        coVerify(exactly = 1) {
            cameraService.setStreamTarget(StreamTarget(1440, 1080, StreamAspect.STANDARD_4_3))
        }
        // An unrelated RTSP field change does not re-fire the camera tier.
        rig.set(rtspPortPref, 9655)
        verify(exactly = 1) { streamingManager.setRtspPort(9655) }
        coVerify(exactly = 2) { cameraService.setStreamTarget(any()) }
    }

    @Test
    fun `the auth settings hand the whole value type to the manager`() = applierTest { rig ->
        val auth = seed.auth.copy(username = "root")
        rig.set(authSettingsPref, auth)
        verify(exactly = 1) { streamingManager.updateAuthSettings(auth) }
        verify(exactly = 2) { streamingManager.updateAuthSettings(any()) }
        // The Basic-compat refresh is its own rule.
        verify(exactly = 1) { streamingManager.refreshRtspAuth() }
    }

    @Test
    fun `the photo capture config follows any of its knobs`() = applierTest { rig ->
        rig.set(photoJpegQualityPref, 95)
        verify(exactly = 1) {
            cameraService.applyPhotoCaptureConfig(
                PhotoCapturePlan.PhotoCaptureConfig(95, seed.photoMaximize, seed.raw, PhotoAspectRatio.R4_3, PhotoResolution.MATCH_STREAM)
            )
        }
        verify(exactly = 2) { cameraService.applyPhotoCaptureConfig(any()) }
    }

    @Test
    fun `one discovery field change re-applies the whole group`() = applierTest { rig ->
        rig.set(adaptiveBitrateEnabledPref, !seed.adaptive)
        verify(exactly = 1) { streamingManager.setAdaptiveBitrateEnabled(!seed.adaptive) }
        verify(exactly = 2) { streamingManager.setWebStreamingEnabled(seed.web) }
        verify(exactly = 2) { streamingManager.setMdnsEnabled(seed.mdns) }
        verify(exactly = 2) { streamingManager.setEncodedAdaptiveBitrateEnabled(seed.encodedAdaptive) }
        verify(exactly = 2) { streamingManager.setHlsDvrSegments(seed.hlsDvr) }
    }

    @Test
    fun `motion sensitivity scales percent to the zero-to-one ladder and zones pass through`() =
        applierTest { rig ->
            rig.set(motionSensitivityPref, 55)
            verify(exactly = 1) { streamingManager.setMotionSensitivity(55 / 100f) }
            verify(exactly = 2) { streamingManager.setMotionDetectionEnabled(seed.motionEnabled) }
            verify(exactly = 2) { streamingManager.setMotionZones(seed.zones) }

            val zone = MotionZone.normalized(MotionZone(id = "z2"))
            rig.set(motionZonesPref, listOf(zone))
            verify(exactly = 1) { streamingManager.setMotionZones(listOf(zone)) }
            verify(exactly = 3) { streamingManager.setMotionZones(any()) }
            verify(exactly = 2) { streamingManager.setMotionSensitivity(55 / 100f) }
        }

    @Test
    fun `the eight pre-recording inputs arrive as one snapshot per save`() = applierTest { rig ->
        rig.save(SettingEntry(motionArmStartMinutePref, 600), SettingEntry(motionArmEndMinutePref, 900))
        verify(exactly = 1) {
            streamingManager.setPreRecordingConfig(
                motionEnabled = seed.motionEnabled,
                motionRecordingEnabled = seed.motionRecording,
                preRollSeconds = seed.preRoll,
                recordingAudioEnabled = seed.recordingAudio,
                armScheduleEnabled = seed.armSchedule,
                armStartMinute = 600,
                armEndMinute = 900,
                armDaysMask = seed.armDays,
            )
        }
        verify(exactly = 2) { streamingManager.setPreRecordingConfig(any(), any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `the preferred microphone, the sound detector, stale-reap and eco idle follow their persisted values`() =
        applierTest { rig ->
            rig.set(audioDeviceIdPref, "mic-3")
            verify(exactly = 1) { streamingManager.setAudioDeviceId("mic-3") }

            rig.set(soundThresholdPercentPref, 55)
            verify(exactly = 1) { streamingManager.setSoundDetection(seed.soundEnabled, 55, seed.soundFloor) }
            verify(exactly = 2) { streamingManager.setSoundCooldownSeconds(seed.soundCooldown) }
            rig.set(soundAdaptiveNoiseFloorPref, !seed.soundFloor)
            verify(exactly = 1) { streamingManager.setSoundDetection(seed.soundEnabled, 55, !seed.soundFloor) }
            verify(exactly = 3) { streamingManager.setSoundCooldownSeconds(seed.soundCooldown) }

            rig.set(mjpegStaleReapEnabledPref, !seed.reap)
            verify(exactly = 1) { streamingManager.setHttpStaleReapEnabled(!seed.reap) }
            verify(exactly = 2) { streamingManager.setHttpStaleReapEnabled(any()) }

            rig.set(ecoIdleFpsEnabledPref, !seed.eco)
            verify(exactly = 1) { streamingManager.setEcoIdleFpsEnabled(!seed.eco) }
            verify(exactly = 2) { streamingManager.setEcoIdleFpsEnabled(any()) }
        }

    @Test
    fun `one watchdog field change re-applies the whole watchdog group`() = applierTest { rig ->
        rig.set(watchdogMaxRetriesPref, 3)
        verify(exactly = 1) { streamWatchdog.setMaxRetries(3) }
        verify(exactly = 2) { streamWatchdog.setEnabled(seed.watchdogEnabled) }
        verify(exactly = 2) { streamWatchdog.setCheckIntervalSeconds(seed.watchdogInterval) }
        verify(exactly = 2) { streamWatchdog.setMaxRetries(any()) }
    }

    // ── push outputs: RTMP / WHIP / SRT lifecycle rule ──

    @Test
    fun `an rtmp url change routes the target first and re-runs the enable gate`() = applierTest { rig ->
        rig.set(rtmpUrlPref, "rtmp://other/live/key")
        verify(exactly = 1) { streamingManager.setRtmpUrl("rtmp://other/live/key") }
        verify(exactly = 2) { streamingManager.setRtmpEnabled(seed.rtmpEnabled) }
        verifyOrder {
            streamingManager.setRtmpUrl("rtmp://other/live/key")
            streamingManager.setRtmpEnabled(seed.rtmpEnabled)
        }
    }

    @Test
    fun `a whip endpoint change re-lands endpoint token and stun, then the enable gate`() = applierTest { rig ->
        rig.set(whipTokenPref, "token-2")
        verify(exactly = 2) { streamingManager.setWhipUrl(seed.whipUrl) }
        verify(exactly = 1) { streamingManager.setWhipToken("token-2") }
        verify(exactly = 2) { streamingManager.setWhipToken(any()) }
        verify(exactly = 2) { streamingManager.setWhipStunServer(seed.whipStun) }
        verify(exactly = 2) { streamingManager.setWhipEnabled(seed.whipEnabled) }
        verifyOrder {
            streamingManager.setWhipUrl(seed.whipUrl)
            streamingManager.setWhipToken("token-2")
            streamingManager.setWhipStunServer(seed.whipStun)
            streamingManager.setWhipEnabled(seed.whipEnabled)
        }
    }

    @Test
    fun `an srt url change routes the target first and re-runs the enable gate`() = applierTest { rig ->
        rig.set(srtUrlPref, "srt://other:9000")
        verify(exactly = 1) { streamingManager.setSrtUrl("srt://other:9000") }
        verify(exactly = 2) { streamingManager.setSrtEnabled(seed.srtEnabled) }
        verifyOrder {
            streamingManager.setSrtUrl("srt://other:9000")
            streamingManager.setSrtEnabled(seed.srtEnabled)
        }
    }

    // ── the resume re-arm's push landing ──

    @Test
    fun `push settings applied now land each output's target first and then its gate, straight from the file`() =
        applierTest(started = false) { rig ->
            // No collector exists — the applier was never started — so every
            // call below is the landing's own, read from the file.
            rig.applier.applyPushSettingsNow(OutputId.RTMP)
            rig.applier.applyPushSettingsNow(OutputId.WHIP)
            rig.applier.applyPushSettingsNow(OutputId.SRT)

            verifyOrder {
                streamingManager.setRtmpUrl(seed.rtmpUrl)
                streamingManager.setRtmpEnabled(seed.rtmpEnabled)
                streamingManager.setWhipUrl(seed.whipUrl)
                streamingManager.setWhipToken(seed.whipToken)
                streamingManager.setWhipStunServer(seed.whipStun)
                streamingManager.setWhipEnabled(seed.whipEnabled)
                streamingManager.setSrtUrl(seed.srtUrl)
                streamingManager.setSrtEnabled(seed.srtEnabled)
            }
        }

    @Test
    fun `push settings applied now land nothing for a toggle output`() = applierTest(started = false) { rig ->
        rig.applier.applyPushSettingsNow(OutputId.WEB)
        rig.applier.applyPushSettingsNow(OutputId.RTSP)

        verify { streamingManager wasNot Called }
    }

    // ── MQTT connection lifecycle ──

    @Test
    fun `mqtt closes on disable, connects on enable, and reconnects on any setting change while enabled`() =
        applierTest { rig ->
            rig.set(mqttEnabledPref, false)
            verify(exactly = 1) { mqttAlertPublisher.close() }
            verify(exactly = 1) { mqttAlertPublisher.start() }

            rig.set(mqttEnabledPref, true)
            verify(exactly = 2) { mqttAlertPublisher.start() }
            verify(exactly = 1) { mqttAlertPublisher.close() }

            // A non-gate MQTT setting change re-runs the rule; the emission
            // already says enabled, so it is connect/announce — never close.
            rig.set(mqttBrokerHostPref, "broker2.local")
            verify(exactly = 3) { mqttAlertPublisher.start() }
            verify(exactly = 1) { mqttAlertPublisher.close() }
        }

    // ── MQTT stream states ──

    @Test
    fun `mqtt stream states replay current truth once then publish only outputs that moved`() = applierTest { rig ->
        // The first delivery replays the manager's current truth: all five
        // outputs off, so a just-connected broker learns the state at once.
        for (output in MqttTopics.StreamOutput.entries) {
            verify(exactly = 1) { mqttAlertPublisher.notifyStreamState(output, false) }
        }
        setOutputActive(rig, OutputId.WEB, true)
        verify(exactly = 1) { mqttAlertPublisher.notifyStreamState(MqttTopics.StreamOutput.WEB, true) }
        verify(exactly = 1) { mqttAlertPublisher.notifyStreamState(MqttTopics.StreamOutput.RTSP, false) }
        // A push output is live from a passing start until its stop — its
        // liveness entry being true (connecting/reconnecting included)
        // already publishes ON.
        setOutputActive(rig, OutputId.RTMP, true)
        verify(exactly = 1) { mqttAlertPublisher.notifyStreamState(MqttTopics.StreamOutput.RTMP, true) }
        // A refused push start publishes OFF: liveness, never the transport's
        // Error status (the old status-derived rule published it retained ON).
        setOutputActive(rig, OutputId.SRT, true)
        setOutputActive(rig, OutputId.SRT, false)
        verify(exactly = 2) { mqttAlertPublisher.notifyStreamState(MqttTopics.StreamOutput.SRT, false) }
        verify(exactly = 1) { mqttAlertPublisher.notifyStreamState(MqttTopics.StreamOutput.SRT, true) }
        verify(exactly = 1) { mqttAlertPublisher.notifyStreamState(MqttTopics.StreamOutput.WHIP, false) }
    }

    // ── MQTT client events ──

    @Test
    fun `mjpeg client events publish on change only, never on the initial count`() = applierTest { rig ->
        verify(exactly = 0) { mqttAlertPublisher.notifyClientEvent(any(), any(), any()) }

        clientCount.value = 1
        rig.drain()
        verify(exactly = 1) {
            mqttAlertPublisher.notifyClientEvent(MqttTopics.ClientKind.MJPEG, connected = true, activeCount = 1)
        }

        clientCount.value = 1
        rig.drain()
        verify(exactly = 1) { mqttAlertPublisher.notifyClientEvent(any(), any(), any()) }

        clientCount.value = 0
        rig.drain()
        verify(exactly = 1) {
            mqttAlertPublisher.notifyClientEvent(MqttTopics.ClientKind.MJPEG, connected = false, activeCount = 0)
        }
    }

    // ── endpoint + gates ──

    @Test
    fun `onvif runs the endpoint lifecycle on both edges`() = applierTest { rig ->
        // Seeded on + loopback bind: discovery starts suppressed (stop #1).
        rig.set(onvifEnabledPref, !seed.onvif)
        verify(exactly = 2) { onvifServer.stop() }
        verify(exactly = 0) { onvifServer.start() }

        rig.set(onvifEnabledPref, seed.onvif)
        // Back on, but the loopback bind still gates discovery off.
        verify(exactly = 3) { onvifServer.stop() }
        verify(exactly = 0) { onvifServer.start() }

        // Widening the web bind to all interfaces opens the gate.
        rig.set(webBindAddressPref, "all")
        verify(exactly = 1) { onvifServer.start() }
        verify(exactly = 3) { onvifServer.stop() }

        rig.set(webBindAddressPref, seed.bindAddress)
        verify(exactly = 1) { onvifServer.start() }
        verify(exactly = 4) { onvifServer.stop() }
    }

    @Test
    fun `the boot receiver gate follows the setting, one apply per value`() = applierTest { rig ->
        rig.set(resumeStreamsOnBootPref, !seed.boot)
        verify(exactly = 1) { bootReceiverGate.apply(!seed.boot) }
        verify(exactly = 2) { bootReceiverGate.apply(any()) }

        rig.set(resumeStreamsOnBootPref, seed.boot)
        verify(exactly = 2) { bootReceiverGate.apply(seed.boot) }
        verify(exactly = 3) { bootReceiverGate.apply(any()) }
    }

    @Test
    fun `the light sensor's automation demand follows the persisted rules`() = applierTest { rig ->
        // An edit that leaves the verdict alone — the rule still reads light —
        // is not a change.
        rig.set(automationRulesPref, seed.rules.map { it.copy(name = "Hall light") })
        verify(exactly = 1) { lightSensorMonitor.setAutomationDemand(any()) }

        // Replacing the rules with ones that never read light drops the demand.
        val clockRule = AutomationSchedulePolicy.sanitizeRule(
            AutomationRule(id = "r2", name = "Evening", triggerType = AutomationTriggerKind.TIME_OF_DAY),
        )
        rig.set(automationRulesPref, listOf(clockRule))
        verify(exactly = 1) { lightSensorMonitor.setAutomationDemand(false) }
        verify(exactly = 2) { lightSensorMonitor.setAutomationDemand(any()) }

        // With the verdict already off, disabling the engine changes nothing...
        rig.set(automationEnabledPref, false)
        verify(exactly = 2) { lightSensorMonitor.setAutomationDemand(any()) }
        // ...nor does restoring the light-reading rule while it stays off.
        rig.set(automationRulesPref, seed.rules)
        verify(exactly = 2) { lightSensorMonitor.setAutomationDemand(any()) }

        // Re-enabling the engine raises the demand again.
        rig.set(automationEnabledPref, true)
        verify(exactly = 2) { lightSensorMonitor.setAutomationDemand(true) }
        verify(exactly = 3) { lightSensorMonitor.setAutomationDemand(any()) }
    }

    @Test
    fun `the overlay's illuminance readout needs the overlay showing it and a live stream`() = applierTest { rig ->
        // Runtime truth re-fires the pair: the stream is on, and the overlay
        // flag is re-stated beside it.
        isStreaming.value = true
        rig.drain()
        verify(exactly = 1) { lightSensorMonitor.setStreamingActive(true) }
        verify(exactly = 2) { lightSensorMonitor.setOverlayEnabled(true) }

        // An overlay edit that leaves the illuminance readout on is not a change.
        rig.set(overlaySettingsPref, seed.overlay.copy(showTimestamp = false))
        verify(exactly = 2) { lightSensorMonitor.setOverlayEnabled(any()) }

        // Hiding the readout drops it — with the stream state re-stated beside it.
        rig.set(overlaySettingsPref, seed.overlay.copy(showIlluminance = false))
        verify(exactly = 1) { lightSensorMonitor.setOverlayEnabled(false) }
        verify(exactly = 2) { lightSensorMonitor.setStreamingActive(true) }
    }

    // ── no cross-application ──

    @Test
    fun `watchdog, mqtt and onvif changes never cross-apply onto the streaming or camera runtime`() =
        applierTest { rig ->
            rig.set(watchdogMaxRetriesPref, 9)
            rig.set(mqttEnabledPref, false)
            rig.set(onvifEnabledPref, !seed.onvif)
            verify(exactly = 1) { streamWatchdog.setMaxRetries(9) }
            verify(exactly = 1) { mqttAlertPublisher.close() }
            // The day-one suppressed stop plus this edge's stop.
            verify(exactly = 2) { onvifServer.stop() }

            // The web port and the camera snapshot each applied exactly once —
            // their own first act — untouched by the three changes.
            verify(exactly = 1) { streamingManager.setPort(seed.port) }
            verify(exactly = 1) { streamingManager.setTlsEnabled(seed.tls) }
            verify(exactly = 1) { streamingManager.setFrameRate(any()) }
            coVerify(exactly = 1) { cameraService.applySettings(any()) }
        }
}
