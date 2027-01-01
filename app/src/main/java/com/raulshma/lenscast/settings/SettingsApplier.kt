package com.raulshma.lenscast.settings

import android.util.Log
import com.raulshma.lenscast.automation.schedule.AutomationSchedulePolicy
import com.raulshma.lenscast.camera.CameraService
import com.raulshma.lenscast.camera.LightSensorMonitor
import com.raulshma.lenscast.camera.model.CameraSettings
import com.raulshma.lenscast.camera.model.MotionZone
import com.raulshma.lenscast.camera.model.OverlaySettings
import com.raulshma.lenscast.camera.model.PhotoAspectRatio
import com.raulshma.lenscast.camera.model.PhotoCapturePlan
import com.raulshma.lenscast.camera.model.PhotoResolution
import com.raulshma.lenscast.camera.model.StreamTarget
import com.raulshma.lenscast.core.FsiResumeController
import com.raulshma.lenscast.core.StreamWatchdog
import com.raulshma.lenscast.core.mqtt.MqttAlertPublisher
import com.raulshma.lenscast.core.mqtt.MqttTopics
import com.raulshma.lenscast.data.SettingsDataStore
import com.raulshma.lenscast.data.SettingsDocument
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
import com.raulshma.lenscast.data.onboardingCompletedPref
import com.raulshma.lenscast.data.onvifEnabledPref
import com.raulshma.lenscast.data.overlaySettingsPref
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
import com.raulshma.lenscast.data.rtspBindAddressPref
import com.raulshma.lenscast.data.recordingBitrateKbpsPref
import com.raulshma.lenscast.data.videoBitrateKbpsPref
import com.raulshma.lenscast.data.rtspEnabledPref
import com.raulshma.lenscast.data.rtspInputFormatPref
import com.raulshma.lenscast.data.rtspPortPref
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
import com.raulshma.lenscast.data.skinSmoothingPercentPref
import com.raulshma.lenscast.data.streamAudioBitrateKbpsPref
import com.raulshma.lenscast.data.streamAudioChannelsPref
import com.raulshma.lenscast.data.streamAudioEchoCancellationPref
import com.raulshma.lenscast.data.streamAudioGainBoostPref
import com.raulshma.lenscast.data.streamAudioEnabledPref
import com.raulshma.lenscast.data.streamingPortPref
import com.raulshma.lenscast.data.viewerModePref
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
import com.raulshma.lenscast.streaming.ServerBindPolicy
import com.raulshma.lenscast.streaming.StreamingManager
import com.raulshma.lenscast.streaming.onvif.OnvifServer
import com.raulshma.lenscast.streaming.rtsp.RtspInputFormat
import com.raulshma.lenscast.streaming.rtsp.RtspResolution
import com.raulshma.lenscast.streaming.rtsp.RtspVideoCodec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The automation side's seam into the camera-apply path: what the
 * automation executor and the automation test controller drive directly,
 * typed so they depend on a seam and not on the whole applier — whose push
 * landing ([SettingsApplier.applyPushSettingsNow]) is the resume re-arm's and
 * stays host-only. [SettingsApplier] is the only implementation; the host
 * exposes it as [com.raulshma.lenscast.AppGraph.cameraApplier].
 */
interface CameraApplier {

    /**
     * Waits until the camera snapshot the store holds RIGHT NOW — on disk —
     * has been fully applied to the [CameraService]: the happens-after edge
     * for a caller that must drive the live camera itself deterministically
     * after a persist (the Automation Test's restore). Without it, the
     * arm-side emission's apply could still be in the collector when the
     * caller's apply lands, and either could win. The join is on value
     * equality with the DISK truth ([SettingsDataStore.disk]), never with a
     * shared flow's `.value`: that can still be the placeholder on a fresh
     * process, and a join against it returns before the persisted snapshot
     * reaches the camera. A value persisted just before the flush (not yet
     * delivered to the collector) is waited for, and an apply of a newer
     * emission that lands while waiting satisfies it too. Returns
     * immediately when the applier was never started (nothing can be in
     * flight). If the collector is torn down mid-apply (scope cancellation,
     * service shutdown) the record never converges; the caller's
     * cancellation is the way out, same as joining the collector would
     * have been.
     */
    suspend fun flushCameraApply()

    /**
     * Applies one camera-settings value to the [CameraService] directly,
     * serialized with the collector so a direct apply and a store-driven
     * apply can never interleave mid-applies. This is the documented
     * idempotent-overlap seam (every persisted write is applied once through
     * this applier — the camera screens included): callers persist first,
     * then drive the live session themselves, and the collector's eventual
     * re-apply of the persisted value is a no-op restatement. The Automation
     * Test's restore uses it so the live camera rewinds in the restore call,
     * not whenever the store's next async emission reaches the collector.
     */
    suspend fun applyCameraSettingsNow(settings: CameraSettings)

    /**
     * The automation camera action's seam: apply one camera document with an
     * explicit torch intent, then persist it — both under ONE mutex hold, so
     * the store-driven collector cannot run an apply between them. The
     * intent is what makes the requested LED land: without it, an action
     * whose requested pair already equals the previously applied snapshot
     * reads as untouched and the verdict converges the request away toward
     * the live LED fact (the 0.2.3-beta.1 on-device repro, issue #21), and
     * persisting alone cannot help because the collector's own apply would
     * run the same verdict and rewrite the store back.
     *
     * Ordering converges in both directions: intent apply FIRST (the
     * collector's in-flight apply of an older document completes or waits,
     * then the requested pair lands and [CameraService.activeSettings] holds
     * it), persist SECOND — the collector's eventual apply of the persisted
     * value sees a pair equal to the applied snapshot, converges to a live
     * fact that already matches, and is the documented no-op restatement. A
     * `null` [torchIntent] degrades to the plain persist path's semantics
     * (the executor only declares an intent for the `torch` action).
     */
    suspend fun applyCameraAction(settings: CameraSettings, torchIntent: Boolean?)
}

/**
 * Single owner of "persisted settings -> runtime" application.
 *
 * Every settings change goes through SettingsDataStore; this module watches the
 * store and applies new values to the StreamingManager, CameraService, and
 * StreamWatchdog. ViewModels and Web API handlers write settings — nobody else
 * applies them, so each persisted change is applied exactly once regardless of
 * how many screens or clients are alive.
 *
 * Every rule below reads its settings through the store's placeholder-free
 * [SettingsDataStore.live] flow, which makes each a day-one rule: the flow's
 * first value is what the file holds (it suspends until the store's disk read
 * lands), so a rule's first act is the truth and every later act is a real
 * change. No rule reads a shared StateFlow's `.value`, and none seeds or
 * confirms against a disk read of its own — nothing here can act on a
 * descriptor default that was never persisted. The two whole-document reads,
 * [flushCameraApply]'s join and [applyPushSettingsNow], anchor on that same
 * read through [SettingsDataStore.disk] and [SettingsDataStore.read].
 *
 * The light sensor's two settings-reading inputs are rules here. Its third
 * input, the dashboard pulse, is runtime state and stays with the host.
 */
class SettingsApplier(
    private val settingsDataStore: SettingsDataStore,
    private val cameraService: CameraService,
    private val streamingManager: StreamingManager,
    private val streamWatchdog: StreamWatchdog,
    private val mqttAlertPublisher: MqttAlertPublisher,
    private val onvifServer: OnvifServer,
    private val fsiResumeController: FsiResumeController,
    private val bootReceiverGate: BootReceiverGate,
    private val lightSensorMonitor: LightSensorMonitor,
    // Trailing-edge settle window for the port/TLS restart cycle (issue #14):
    // a slider emits one value per frame, and every emission restarts the
    // transport — dozens of stop/start cycles per drag whose service teardown
    // can interleave with the next start's foreground obligation and kill the
    // process. The window applies the last value once, after the stream
    // settles. 0 applies immediately (tests).
    private val serverApplyDebounceMs: Long = SERVER_APPLY_DEBOUNCE_MS,
    private val deferServerUntilOnboarded: Boolean = false,
) : CameraApplier {

    /** Serializes the camera-settings apply against [applyCameraSettingsNow]. */
    private val cameraApplyMutex = Mutex()

    // Flush seam. The collector records the snapshot its apply COMPLETED
    // under (inside the mutex, so the record always implies a finished
    // apply), and [flushCameraApply] joins on VALUE equality with the
    // store's snapshot on disk — "the latest value the store holds reached
    // the camera". Deliberately not a Job: since kotlinx-coroutines 1.11 a
    // collect block runs inline on the collector coroutine — no per-emission
    // child exists, so a coroutineContext[Job] captured inside the block IS
    // the collector, and joining it waits forever. The started flag guards
    // the never-started case only: a delivery counter cannot, because a
    // direct apply can win the mutex before the collector's first emission,
    // leaving 0 deliveries while an emission is still pending.
    @Volatile private var cameraCollectorStarted = false
    private val lastAppliedCameraSettings = MutableStateFlow<CameraSettings?>(null)

    fun start(scope: CoroutineScope) {
        cameraCollectorStarted = true
        // The untouched-write torch convergence persists through this store's
        // field-level write — the camera service never sees DataStore, it
        // calls back through this lambda inside applySettings with the one
        // LED fact it converged on, and the store folds it into the DISK
        // truth inside one edit. The old whole-document save of the
        // collector's snapshot could overwrite a second camera write landing
        // milliseconds later (issue #25's applies-then-reverts history).
        cameraService.setTorchFactPersister { fact ->
            settingsDataStore.updateCameraSettings { it.copy(torchEnabled = fact) }
        }

        // Camera settings. Each snapshot is applied whole under the mutex, in
        // delivery order — idempotent by contract — and conflation keeps a
        // rapid drag to the latest value: the collector skips the snapshots
        // that pile up behind an apply in flight, never the last one.
        scope.launch {
            settingsDataStore.live { it[cameraSettingsPref] }.conflate().collect { saved ->
                cameraApplyMutex.withLock {
                    try {
                        cameraService.applySettings(saved)
                    } catch (e: Exception) {
                        // One failed apply must not tear down the collector —
                        // every later persisted change would stop reaching the
                        // camera. Record the snapshot as delivered so a flush
                        // does not wait forever on an apply that threw.
                        Log.w(TAG, "Camera settings apply failed", e)
                    }
                    lastAppliedCameraSettings.value = saved
                }
            }
        }

        // Port + bind + TLS mode + startup: one ordered sequence per
        // emission. All three settings drive the same stop → recreate →
        // start transport cycle, so concurrent applies could interleave a
        // plain-HTTP start with the TLS replacement and leave the socket
        // bound to an instance the manager no longer tracks (the
        // EADDRINUSE desync). TLS lands first so the recreated server is
        // already secure when the port apply runs; the bind lands with the
        // port (both are restart-address facts the manager may defer while
        // streaming, issue #44).
        // The rule's first emission is the persisted triple, so the server is
        // never started on the default port only to be restarted on the real
        // one when a slow disk read lands.
        scope.launch {
            settingsDataStore.live {
                ServerSettings(
                    port = it[streamingPortPref],
                    bindAddress = it[webBindAddressPref],
                    https = it[httpsEnabledPref],
                    startServer = it.shouldHostCamera(),
                )
            }.collectLatest { server ->
                // One transport restart per settled value, not one per frame:
                // collectLatest cancels this settle on the next emission, so a
                // slider drag lands a single stop → recreate → start cycle.
                if (serverApplyDebounceMs > 0) delay(serverApplyDebounceMs)
                streamingManager.setTlsEnabled(server.https)
                streamingManager.setPort(server.port)
                streamingManager.setBindAddress(server.bindAddress)
                if (server.startServer) {
                    streamingManager.ensureServerRunning()
                } else {
                    // Switching the UI must not interrupt a running broadcast.
                    streamingManager.stopIdleViewerServer()
                }
            }
        }

        // All audio-related settings in one rule.
        scope.launch {
            settingsDataStore.live {
                AudioSettings(
                    enabled = it[streamAudioEnabledPref],
                    bitrateKbps = it[streamAudioBitrateKbpsPref],
                    channels = it[streamAudioChannelsPref],
                    echoCancellation = it[streamAudioEchoCancellationPref],
                    gainBoost = it[streamAudioGainBoostPref],
                )
            }.collectLatest { audio ->
                // One coalesced write: a single web-capture refresh and a
                // single RTSP restart decision per emission, and a no-op when
                // nothing moved — four setters would restart a live RTSP
                // output up to four times per emission.
                streamingManager.setAudioConfig(audio.enabled, audio.bitrateKbps, audio.channels, audio.echoCancellation)
                // The gain switch is a live PCM leg, not a capture config:
                // it rides the same emission without restarting anything.
                streamingManager.setAudioGainBoost(audio.gainBoost)
            }
        }

        // Skin smoothing (issue #49): one shared strength for the live
        // lane (streaming manager) and the recording bind effect (camera
        // service). The first emission is the disk truth, so a stored
        // strength is live before the first frame/photo.
        scope.launch {
            settingsDataStore.live { it[skinSmoothingPercentPref] }.collectLatest { percent ->
                streamingManager.setSkinSmoothingStrength(percent)
                cameraService.setSkinSmoothingStrength(percent)
            }
        }

        // JPEG quality + overlay settings
        scope.launch {
            settingsDataStore.live {
                QualityOverlaySettings(quality = it[jpegQualityPref], overlay = it[overlaySettingsPref])
            }.collectLatest { config ->
                streamingManager.setJpegQuality(config.quality)
                streamingManager.setOverlaySettings(config.overlay)
            }
        }

        // Frame rate (M-JPEG streaming + RTSP + adaptive bitrate fan out
        // inside the Streaming Manager). Derived from the camera-settings
        // document — the frame rate persists only through that descriptor.
        // The projection carries the de-duplication: an unrelated
        // camera-settings change leaves the frame rate equal, so it does not
        // re-fire the runtime apply.
        scope.launch {
            settingsDataStore.live { it[cameraSettingsPref].frameRate }.collectLatest { fps ->
                streamingManager.setFrameRate(fps)
            }
        }

        // Output rotation (issue #6): the mounted-phone correction lands on
        // the manager's volatile pair — frames pick it up per fan-out, no
        // consumer reconfiguration. Stills/recordings ride the camera
        // service's rebind (the camera-settings rule above re-applies the
        // camera).
        scope.launch {
            settingsDataStore.live {
                RotationSetting(
                    degrees = it[cameraSettingsPref].outputRotation,
                    locked = it[cameraSettingsPref].orientationLocked,
                )
            }.collectLatest { rotation ->
                streamingManager.setOutputRotation(rotation.degrees, rotation.locked)
            }
        }

        scope.launch {
            settingsDataStore.live { it[recordingBitrateKbpsPref] }.collectLatest {
                streamingManager.recordingBitrateKbps = it
            }
        }

        // RTSP settings
        scope.launch {
            settingsDataStore.live {
                RtspSettings(
                    enabled = it[rtspEnabledPref],
                    port = it[rtspPortPref],
                    bindAddress = it[rtspBindAddressPref],
                    format = it[rtspInputFormatPref],
                    resolution = it[rtspResolutionPref],
                    bitrateKbps = it[videoBitrateKbpsPref],
                    codec = it[rtspVideoCodecPref],
                )
            }.collectLatest { rtsp ->
                streamingManager.setRtspEnabled(rtsp.enabled)
                streamingManager.setRtspPort(rtsp.port)
                streamingManager.setRtspBindAddress(rtsp.bindAddress)
                streamingManager.setRtspInputFormat(rtsp.format)
                streamingManager.setRtspResolution(rtsp.resolution, rtsp.bitrateKbps)
                streamingManager.setRtspVideoCodec(rtsp.codec)
            }
        }

        // RTSP TLS (issue #18: the RTSP scheme's own setting, no longer
        // riding the HTTPS toggle): its own rule, so a credentials or port
        // change never re-fires it. The manager's setter no-ops on an
        // unchanged value.
        scope.launch {
            settingsDataStore.live { it[rtspTlsEnabledPref] }.collectLatest { tls ->
                streamingManager.setRtspTlsEnabled(tls)
            }
        }

        // The encode resolution steers the camera's streaming analysis
        // window (issue #17, raised to the full tier by issue #23): the
        // window follows the tier's size and aspect, floored at the 720-line
        // baseline and capped by the capture, so a 1080p encode setting
        // raises MJPEG/WHEP instead of leaving them at the 720p window. Its
        // own rule: the RTSP group above fires on any of its five settings,
        // and the camera seam only cares when the tier moves.
        scope.launch {
            settingsDataStore.live { it[rtspResolutionPref] }.collectLatest { resolution ->
                cameraService.setStreamTarget(
                    StreamTarget(resolution.width, resolution.height, resolution.aspect)
                )
            }
        }

        // The RTSP low-res sub-stream: the toggle lands on the hub (a
        // refresh starts/stops its second encoder) and /sub serves or 404s
        // on the next request.
        scope.launch {
            settingsDataStore.live { it[rtspSubStreamEnabledPref] }.collectLatest { enabled ->
                streamingManager.setRtspSubStreamEnabled(enabled)
            }
        }

        // RTMP push: the enable gate and the target URL run the output's own
        // lifecycle rule — off stops a live push, a URL change restarts it
        // through the output's URL-change path, and on simply arms it (the
        // actual start is a user/API action, exactly like the RTSP gate).
        scope.launch {
            settingsDataStore.live {
                RtmpSettings(enabled = it[rtmpEnabledPref], url = it[rtmpUrlPref])
            }.collectLatest { rtmp ->
                applyRtmp(rtmp)
            }
        }

        // WHIP push: the same lifecycle rule as the RTMP push — the enable
        // gate arms it, and any endpoint/token/STUN change restarts a live
        // output through its own config-change paths (the publisher's
        // connect parameters are per-attempt, so nothing can hot-swap).
        scope.launch {
            settingsDataStore.live {
                WhipSettings(
                    enabled = it[whipEnabledPref],
                    url = it[whipUrlPref],
                    token = it[whipTokenPref],
                    stunServer = it[whipStunServerPref],
                )
            }.collectLatest { whip ->
                applyWhip(whip)
            }
        }

        // SRT push: the same lifecycle rule as the RTMP/WHIP pushes — the
        // enable gate arms it, and a URL change restarts a live output
        // through the output's own URL-change path (the handshake parameters
        // are per-attempt, so nothing can hot-swap).
        scope.launch {
            settingsDataStore.live {
                SrtSettings(enabled = it[srtEnabledPref], url = it[srtUrlPref])
            }.collectLatest { srt ->
                applySrt(srt)
            }
        }

        // Photo capture quality/aspect/resolution/RAW: the five persisted knobs
        // fold into the one immutable PhotoCaptureConfig the CameraService's
        // ImageCapture builder consumes — the plan (not this applier) owns the
        // quality clamp, the capture-mode choice, the resolution/aspect strategy
        // mapping, and the device RAW capability fold; a change that alters
        // the bound builder triggers the service's own RebindIfFree rebind.
        scope.launch {
            settingsDataStore.live {
                PhotoCapturePlan.PhotoCaptureConfig(
                    it[photoJpegQualityPref],
                    it[photoMaximizeQualityPref],
                    it[rawCaptureEnabledPref],
                    it[photoAspectRatioPref],
                    it[photoResolutionPref],
                )
            }.collectLatest { config ->
                // CameraX binds (and PreviewView.getSurfaceProvider) are
                // main-thread-only: this collector runs on Default, so hop
                // before the apply can reach executeBinding's rebind.
                withContext(Dispatchers.Main) {
                    cameraService.applyPhotoCaptureConfig(config)
                }
            }
        }

        // Discovery + web streaming + adaptive bitrate
        scope.launch {
            settingsDataStore.live {
                DiscoverySettings(
                    webEnabled = it[webStreamingEnabledPref],
                    mdns = it[mdnsEnabledPref],
                    adaptive = it[adaptiveBitrateEnabledPref],
                    encodedAdaptive = it[encodedAdaptiveBitrateEnabledPref],
                    hlsDvr = it[hlsDvrSegmentsPref],
                )
            }.collectLatest { discovery ->
                streamingManager.setWebStreamingEnabled(discovery.webEnabled)
                streamingManager.setMdnsEnabled(discovery.mdns)
                streamingManager.setAdaptiveBitrateEnabled(discovery.adaptive)
                streamingManager.setEncodedAdaptiveBitrateEnabled(discovery.encodedAdaptive)
                streamingManager.setHlsDvrSegments(discovery.hlsDvr)
            }
        }

        // Auth settings
        scope.launch {
            settingsDataStore.live { it[authSettingsPref] }.collectLatest { auth ->
                streamingManager.updateAuthSettings(auth)
            }
        }

        // The RTSP Basic-compat toggle swaps the 401 challenge scheme without
        // touching credentials, so it needs its own refresh — the auth rule
        // above only re-fires on an auth save.
        scope.launch {
            settingsDataStore.live { it[rtspBasicAuthCompatPref] }.collectLatest {
                streamingManager.refreshRtspAuth()
            }
        }

        // Motion detection: persisted toggle → runtime detector. The settings
        // screen writes the store; the Applier applies exactly once. Sensitivity
        // arrives as a percent and scales to the detector's 0..1 ladder; zones
        // narrow detection to their enabled rectangles. The cooldown is not
        // applied here: the coordinator reads it off the store per motion event.
        scope.launch {
            settingsDataStore.live {
                MotionSettings(
                    enabled = it[motionDetectionEnabledPref],
                    sensitivityPercent = it[motionSensitivityPref],
                    zones = it[motionZonesPref],
                )
            }.collectLatest { motion ->
                streamingManager.setMotionDetectionEnabled(motion.enabled)
                streamingManager.setMotionSensitivity(motion.sensitivityPercent / 100f)
                streamingManager.setMotionZones(motion.zones)
            }
        }

        // Pre-event recording arming: pushes motion-recording + pre-roll +
        // schedule + recording-audio inputs onto StreamingManager so
        // EncodedStreamHub and the mic capture spin up/down with them. All
        // eight come off one snapshot, so the manager never sees a schedule
        // from one save beside a pre-roll from another.
        scope.launch {
            settingsDataStore.live {
                PreRecordingConfig(
                    motionEnabled = it[motionDetectionEnabledPref],
                    motionRecordingEnabled = it[motionRecordingEnabledPref],
                    preRollSeconds = it[motionPreRollSecondsPref],
                    recordingAudioEnabled = it[recordingAudioEnabledPref],
                    armScheduleEnabled = it[motionArmScheduleEnabledPref],
                    armStartMinute = it[motionArmStartMinutePref],
                    armEndMinute = it[motionArmEndMinutePref],
                    armDaysMask = it[motionArmDaysMaskPref],
                )
            }.collectLatest { preRec ->
                streamingManager.setPreRecordingConfig(
                    motionEnabled = preRec.motionEnabled,
                    motionRecordingEnabled = preRec.motionRecordingEnabled,
                    preRollSeconds = preRec.preRollSeconds,
                    recordingAudioEnabled = preRec.recordingAudioEnabled,
                    armScheduleEnabled = preRec.armScheduleEnabled,
                    armStartMinute = preRec.armStartMinute,
                    armEndMinute = preRec.armEndMinute,
                    armDaysMask = preRec.armDaysMask,
                )
            }
        }

        // Preferred microphone: applied live to the capture record.
        scope.launch {
            settingsDataStore.live { it[audioDeviceIdPref] }.collectLatest { id ->
                streamingManager.setAudioDeviceId(id)
            }
        }

        // Sound detection: threshold percent and toggle onto the audio-path
        // detector; the events route back through the manager's listener seam.
        scope.launch {
            settingsDataStore.live {
                SoundSettings(
                    enabled = it[soundDetectionEnabledPref],
                    thresholdPercent = it[soundThresholdPercentPref],
                    cooldownSeconds = it[soundCooldownSecondsPref],
                    adaptiveFloor = it[soundAdaptiveNoiseFloorPref],
                )
            }.collectLatest { sound ->
                streamingManager.setSoundDetection(sound.enabled, sound.thresholdPercent, sound.adaptiveFloor)
                streamingManager.setSoundCooldownSeconds(sound.cooldownSeconds)
            }
        }

        // Watchdog settings
        scope.launch {
            settingsDataStore.live {
                WatchdogSettings(
                    enabled = it[watchdogEnabledPref],
                    maxRetries = it[watchdogMaxRetriesPref],
                    checkInterval = it[watchdogCheckIntervalSecondsPref],
                )
            }.collectLatest { watchdog ->
                streamWatchdog.setEnabled(watchdog.enabled)
                streamWatchdog.setMaxRetries(watchdog.maxRetries)
                streamWatchdog.setCheckIntervalSeconds(watchdog.checkInterval)
            }
        }

        // MJPEG stale-client reap (issue #38): its own rule; the pump setter
        // is a plain flag write, safe to re-apply.
        scope.launch {
            settingsDataStore.live { it[mjpegStaleReapEnabledPref] }.collectLatest { enabled ->
                streamingManager.setHttpStaleReapEnabled(enabled)
            }
        }

        // MQTT alerting: any MQTT setting change runs the connection
        // lifecycle rule — enabled and hosted connects and announces
        // (idempotent under an unchanged config; a changed one reconnects
        // under it), disabled closes (a retained `offline` plus discovery
        // clears, so the HA entities never outlive the setting). The
        // per-dispatch config read stays the publisher's own live-read.
        // The eight settings are one projection, so their first delivery is
        // ONE lifecycle run, straight off the persisted document — the
        // disabled default never closes a connection the saved config is
        // about to open.
        scope.launch {
            settingsDataStore.live {
                MqttSettings(
                    enabled = it[mqttEnabledPref],
                    brokerHost = it[mqttBrokerHostPref],
                    brokerPort = it[mqttBrokerPortPref],
                    username = it[mqttUsernamePref],
                    password = it[mqttPasswordPref],
                    tls = it[mqttTlsPref],
                    discoveryPrefix = it[mqttDiscoveryPrefixPref],
                    telemetryEnabled = it[mqttTelemetryEnabledPref],
                )
            }.collect { mqtt ->
                // Gate on the emission's enabled flag, not a live
                // mqttEnabled.value read: the emission already carries the
                // config that triggered this run, so a mutation landing
                // between emission and collect can't double-run start (the
                // old live read turned one close + one start into two
                // starts on loaded CI runners).
                if (mqtt.enabled) {
                    mqttAlertPublisher.start()
                } else {
                    mqttAlertPublisher.close()
                }
            }
        }

        // MQTT stream states: every output's live flag lands as a retained
        // ON/OFF on the broker. The first emission replays the current truth
        // (so a just-connected broker learns the state at once), later
        // emissions publish only the outputs that moved. Liveness is the
        // OutputSet's one inventory ([StreamingManager.outputActiveStates],
        // the outputs' isActive mirrors) — never a transport status: a push
        // `Error` while inactive is a refused start (the push phase's
        // Refused, published after the output stopped), which reads OFF
        // here, while the same `Error` while active is reconnecting, ON.
        scope.launch {
            var lastStates: Map<MqttTopics.StreamOutput, Boolean> = emptyMap()
            streamingManager.outputActiveStates.collect { active ->
                val states = mapOf(
                    MqttTopics.StreamOutput.WEB to (active[OutputId.WEB] ?: false),
                    MqttTopics.StreamOutput.RTSP to (active[OutputId.RTSP] ?: false),
                    MqttTopics.StreamOutput.RTMP to (active[OutputId.RTMP] ?: false),
                    MqttTopics.StreamOutput.WHIP to (active[OutputId.WHIP] ?: false),
                    MqttTopics.StreamOutput.SRT to (active[OutputId.SRT] ?: false),
                )
                for ((output, on) in states) {
                    if (lastStates[output] != on) {
                        mqttAlertPublisher.notifyStreamState(output, on)
                    }
                }
                lastStates = states
            }
        }

        // MQTT client events: MJPEG viewers ride the manager's client-count
        // flow (change-driven), RTSP sessions are sampled on a short poll
        // (the RTSP server exposes no change flow) and diffed by session id.
        // Both throttle and gate inside the publisher.
        scope.launch {
            var previous = -1
            streamingManager.clientCount.collect { count ->
                if (previous >= 0 && count != previous) {
                    mqttAlertPublisher.notifyClientEvent(
                        MqttTopics.ClientKind.MJPEG,
                        connected = count > previous,
                        activeCount = count,
                    )
                }
                previous = count
            }
        }
        // The RTSP poll runs only while MQTT alerts are enabled — with the
        // toggle off the publisher would no-op every sample anyway. A toggle
        // change cancels the previous poll (collectLatest) or starts a fresh
        // one, so no disabled loop keeps waking every 2 s.
        scope.launch {
            settingsDataStore.live { it[mqttEnabledPref] }.collectLatest { enabled ->
                if (!enabled) return@collectLatest
                var previousIds = emptySet<String>()
                while (true) {
                    delay(RTSP_CLIENT_POLL_MS)
                    val clients = runCatching { streamingManager.getRtspClients() }.getOrDefault(emptyList())
                    val ids = clients.map { it.id }.toSet()
                    for (id in ids - previousIds) {
                        mqttAlertPublisher.notifyClientEvent(MqttTopics.ClientKind.RTSP, connected = true, activeCount = ids.size)
                    }
                    for (id in previousIds - ids) {
                        mqttAlertPublisher.notifyClientEvent(MqttTopics.ClientKind.RTSP, connected = false, activeCount = ids.size)
                    }
                    previousIds = ids
                }
            }
        }

        // ONVIF: the enable flag runs the endpoint lifecycle rule — enabled
        // starts the WS-Discovery responder (idempotent), disabled stops it.
        // Everything else the endpoint advertises (URIs, ports, resolution,
        // audio) is read live per request through the server's providers, so
        // unlike MQTT no config change needs to re-run this rule.
        // Issue #44 adds the web bind to the gate: WS-Discovery is a LAN
        // multicast surface, so when the web listener is bound away from
        // every interface (loopback/custom) the responder stays down — it
        // would advertise a device-service URL no LAN client can reach and
        // announce the device on a network the user just opted out of. The
        // HTTP device service itself keeps answering on the bound address.
        scope.launch {
            settingsDataStore.live {
                OnvifGate(
                    enabled = it[onvifEnabledPref] && it.shouldHostCamera(),
                    webBindAddress = it[webBindAddressPref],
                )
            }.collectLatest { gate ->
                val discoveryAllowed = gate.enabled && ServerBindPolicy.isAllSetting(gate.webBindAddress)
                if (gate.enabled && !discoveryAllowed) {
                    Log.d(TAG, "ONVIF WS-Discovery suppressed: web server bound to '${gate.webBindAddress}'")
                }
                if (discoveryAllowed) {
                    onvifServer.start()
                } else {
                    onvifServer.stop()
                }
            }
        }

        // Eco idle-fps mode: the persisted toggle lands on the manager, whose
        // evaluation loop owns the client/charging/thermal verdicts (the pure
        // EcoIdlePolicy) and the drop/restore application.
        scope.launch {
            settingsDataStore.live { it[ecoIdleFpsEnabledPref] }.collectLatest { enabled ->
                streamingManager.setEcoIdleFpsEnabled(enabled)
            }
        }

        // Boot receiver gate (issue #29): the resume-on-boot setting owns the
        // BOOT_COMPLETED receiver's component state — off means Android must
        // not launch this process at boot at all. One apply per value, and
        // the first one is the persisted state: the live flow's first value
        // is disk truth, so an opted-in user's receiver is never flipped off
        // and on again by a default on every cold start — and an upgrade
        // lands the explicit state once (the receiver shipped manifest-enabled
        // before the gate, and a user with the setting off must have the
        // DISABLED state written).
        scope.launch {
            settingsDataStore.live { it[resumeStreamsOnBootPref] }.collectLatest { enabled ->
                bootReceiverGate.apply(enabled)
            }
        }

        // FSI camera resume (blueprint P1 item 11). The prompt controller
        // reads the applied value at each evaluation instead of the store's
        // flow, so the service's fresh-process landings (the relaunch is the
        // main trigger) never race DataStore's first read — the same
        // applied-value discipline as every runtime flag above.
        scope.launch {
            settingsDataStore.live { it[fsiCameraResumePref] }.collectLatest { enabled ->
                fsiResumeController.onSettingApplied(enabled)
            }
        }

        // Light-sensor demand, the automation input: the monitor registers
        // the sensor only while the engine is enabled AND a rule reads light
        // (the pure AutomationSchedulePolicy verdict). The whole rule list is
        // the projection, so an edit that changes the verdict re-fires this
        // and any other edit does not.
        scope.launch {
            settingsDataStore.live {
                AutomationSchedulePolicy.lightSensorDemand(it[automationEnabledPref], it[automationRulesPref])
            }.collectLatest { demanded ->
                lightSensorMonitor.setAutomationDemand(demanded)
            }
        }

        // Light-sensor demand, the overlay input: the illuminance readout
        // shows only while the overlay is on AND set to show it, and only
        // while a stream is running (runtime truth, not a setting). The flag
        // is the settings side of the projection; the stream state arrives
        // from the manager.
        scope.launch {
            combine(
                settingsDataStore.live { doc ->
                    doc[overlaySettingsPref].let { it.enabled && it.showIlluminance }
                },
                streamingManager.isStreaming,
            ) { overlayShowsIlluminance, streaming ->
                overlayShowsIlluminance to streaming
            }.collectLatest { (overlayShowsIlluminance, streaming) ->
                lightSensorMonitor.setOverlayEnabled(overlayShowsIlluminance)
                lightSensorMonitor.setStreamingActive(streaming)
            }
        }

        Log.d(TAG, "Settings applier started")
    }

    override suspend fun flushCameraApply() {
        if (!cameraCollectorStarted) return
        val converged = withTimeoutOrNull(CAMERA_APPLY_FLUSH_TIMEOUT_MS) {
            lastAppliedCameraSettings.first { it == settingsDataStore.disk(cameraSettingsPref) }
        }
        if (converged == null) {
            Log.w(TAG, "flushCameraApply: timed out waiting for the latest camera snapshot")
        }
    }

    override suspend fun applyCameraSettingsNow(settings: CameraSettings) {
        cameraApplyMutex.withLock {
            cameraService.applySettings(settings)
        }
    }

    /**
     * Lands one push output's persisted settings NOW — the resume re-arm's
     * push landing (issue #41), and the same idempotent-overlap seam as
     * [applyCameraSettingsNow]: a push output's start is refused unless its
     * enable AND its target are already on the manager, and the collector
     * may not have delivered them yet — a re-arm that raced it would leave
     * the output dark. Reads the values from the file ([SettingsDataStore.read],
     * suspending past the store's first read — one pass whatever is asked
     * for) and runs the very apply the collector runs, so the collector's
     * own later application of the same values is a no-op restatement —
     * which is also what keeps RTMP's resume-on-enable from starting a
     * stopped push behind the re-arm's back. Web and RTSP are no push
     * output: nothing lands for them. Host-only: the resume controller is
     * its one caller.
     */
    suspend fun applyPushSettingsNow(id: OutputId) {
        when (id) {
            OutputId.RTMP, OutputId.WHIP, OutputId.SRT -> Unit
            OutputId.WEB, OutputId.RTSP -> return
        }
        settingsDataStore.read { doc ->
            when (id) {
                OutputId.RTMP -> applyRtmp(RtmpSettings(enabled = doc[rtmpEnabledPref], url = doc[rtmpUrlPref]))
                OutputId.WHIP -> applyWhip(
                    WhipSettings(
                        enabled = doc[whipEnabledPref],
                        url = doc[whipUrlPref],
                        token = doc[whipTokenPref],
                        stunServer = doc[whipStunServerPref],
                    ),
                )
                OutputId.SRT -> applySrt(SrtSettings(enabled = doc[srtEnabledPref], url = doc[srtUrlPref]))
                OutputId.WEB, OutputId.RTSP -> Unit
            }
        }
    }

    // The push outputs' one application each — the collector's body and
    // [applyPushSettingsNow] both run these, so the two can never drift.
    // The target lands before the gate in all three: enabling RTMP can
    // start the output at once (its resume-on-enable), and a start against
    // a stale target would connect toward the wrong endpoint.
    private fun applyRtmp(rtmp: RtmpSettings) {
        streamingManager.setRtmpUrl(rtmp.url)
        streamingManager.setRtmpEnabled(rtmp.enabled)
    }

    private fun applyWhip(whip: WhipSettings) {
        streamingManager.setWhipUrl(whip.url)
        streamingManager.setWhipToken(whip.token)
        streamingManager.setWhipStunServer(whip.stunServer)
        streamingManager.setWhipEnabled(whip.enabled)
    }

    private fun applySrt(srt: SrtSettings) {
        streamingManager.setSrtUrl(srt.url)
        streamingManager.setSrtEnabled(srt.enabled)
    }

    override suspend fun applyCameraAction(settings: CameraSettings, torchIntent: Boolean?) {
        cameraApplyMutex.withLock {
            cameraService.applySettings(settings, torchIntent)
            settingsDataStore.saveSettings(settings)
        }
    }

    private data class AudioSettings(
        val enabled: Boolean,
        val bitrateKbps: Int,
        val channels: Int,
        val echoCancellation: Boolean,
        val gainBoost: Boolean,
    )

    private data class RotationSetting(val degrees: Int, val locked: Boolean)

    // Mode and completion come from the same disk-backed document. Wait
    // for the first-run choice before advertising this phone on the LAN.
    private fun SettingsDocument.shouldHostCamera(): Boolean =
        !this[viewerModePref] && (!deferServerUntilOnboarded || this[onboardingCompletedPref])

    private data class ServerSettings(
        val port: Int,
        val bindAddress: String,
        val https: Boolean,
        val startServer: Boolean,
    )

    private data class OnvifGate(val enabled: Boolean, val webBindAddress: String)

    private data class QualityOverlaySettings(
        val quality: Int,
        val overlay: OverlaySettings,
    )

    private data class RtspSettings(
        val enabled: Boolean,
        val port: Int,
        val bindAddress: String,
        val format: RtspInputFormat,
        val resolution: RtspResolution,
        val bitrateKbps: Int,
        val codec: RtspVideoCodec,
    )

    private data class RtmpSettings(
        val enabled: Boolean,
        val url: String,
    )

    private data class WhipSettings(
        val enabled: Boolean,
        val url: String,
        val token: String,
        val stunServer: String,
    )

    private data class SrtSettings(
        val enabled: Boolean,
        val url: String,
    )

    private data class DiscoverySettings(
        val webEnabled: Boolean,
        val mdns: Boolean,
        val adaptive: Boolean,
        val encodedAdaptive: Boolean,
        val hlsDvr: Int,
    )

    private data class WatchdogSettings(
        val enabled: Boolean,
        val maxRetries: Int,
        val checkInterval: Int,
    )

    private data class MqttSettings(
        val enabled: Boolean,
        val brokerHost: String,
        val brokerPort: Int,
        val username: String,
        val password: String,
        val tls: Boolean,
        val discoveryPrefix: String,
        val telemetryEnabled: Boolean,
    )

    private data class MotionSettings(
        val enabled: Boolean,
        val sensitivityPercent: Int,
        val zones: List<MotionZone>,
    )

    private data class PreRecordingConfig(
        val motionEnabled: Boolean,
        val motionRecordingEnabled: Boolean,
        val preRollSeconds: Int,
        val recordingAudioEnabled: Boolean,
        val armScheduleEnabled: Boolean,
        val armStartMinute: Int,
        val armEndMinute: Int,
        val armDaysMask: Int,
    )

    private data class SoundSettings(
        val enabled: Boolean,
        val thresholdPercent: Int,
        val cooldownSeconds: Int,
        val adaptiveFloor: Boolean,
    )

    companion object {
        private const val TAG = "SettingsApplier"

        /** The RTSP session sampler's cadence: prompt enough for a client event, cheap enough to idle on. */
        private const val RTSP_CLIENT_POLL_MS = 2_000L

        /**
         * The port/TLS settle window: comfortably under a second so a manual
         * port entry lands promptly, long enough that one slider drag's
         * per-frame emissions collapse into a single restart.
         */
        private const val SERVER_APPLY_DEBOUNCE_MS = 300L
        private const val CAMERA_APPLY_FLUSH_TIMEOUT_MS = 5_000L
    }
}
