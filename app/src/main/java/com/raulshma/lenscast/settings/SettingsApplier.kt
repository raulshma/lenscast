package com.raulshma.lenscast.settings

import android.util.Log
import com.raulshma.lenscast.camera.CameraService
import com.raulshma.lenscast.camera.model.PhotoCapturePlan
import com.raulshma.lenscast.camera.model.StreamTarget
import com.raulshma.lenscast.core.StreamWatchdog
import com.raulshma.lenscast.core.mqtt.MqttAlertPublisher
import com.raulshma.lenscast.core.mqtt.MqttTopics
import com.raulshma.lenscast.camera.model.CameraSettings
import com.raulshma.lenscast.data.SettingsDataStore
import com.raulshma.lenscast.streaming.OutputId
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
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Single owner of "persisted settings -> runtime" application.
 *
 * Every settings change goes through SettingsDataStore; this module watches the
 * store and applies new values to the StreamingManager, CameraService, and
 * StreamWatchdog. ViewModels and Web API handlers write settings — nobody else
 * applies them, so each persisted change is applied exactly once regardless of
 * how many screens or clients are alive.
 */
class SettingsApplier(
    private val settingsDataStore: SettingsDataStore,
    private val cameraService: CameraService,
    private val streamingManager: StreamingManager,
    private val streamWatchdog: StreamWatchdog,
    private val mqttAlertPublisher: MqttAlertPublisher,
    private val onvifServer: OnvifServer,
    private val fsiResumeController: com.raulshma.lenscast.core.FsiResumeController,
    private val bootReceiverGate: com.raulshma.lenscast.streaming.BootReceiverGate,
    // Trailing-edge settle window for the port/TLS restart cycle (issue #14):
    // a slider emits one value per frame, and every emission restarts the
    // transport — dozens of stop/start cycles per drag whose service teardown
    // can interleave with the next start's foreground obligation and kill the
    // process. The window applies the last value once, after the stream
    // settles. 0 applies immediately (tests).
    private val serverApplyDebounceMs: Long = SERVER_APPLY_DEBOUNCE_MS,
) {

    /** Serializes the camera-settings apply against [applyCameraSettingsNow]. */
    private val cameraApplyMutex = Mutex()

    // Flush seam. The collector records the snapshot its apply COMPLETED
    // under (inside the mutex, so the record always implies a finished
    // apply), and [flushCameraApply] joins on VALUE equality with the
    // store's current snapshot — "the latest value on the store reached the
    // camera". Deliberately not a Job: since kotlinx-coroutines 1.11 a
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
        // Camera settings. Plain collect (not collectLatest): applies run
        // serialized under the mutex in delivery order — idempotent by
        // contract — while StateFlow conflation already collapses a rapid
        // drag into the latest value.
        scope.launch {
            settingsDataStore.settings.collect { saved ->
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

        // Port + TLS mode + startup: one ordered sequence per emission. Both
        // settings drive the same stop → recreate → start transport cycle, so
        // two concurrent collectors could interleave a plain-HTTP start with
        // the TLS replacement and leave the socket bound to an instance the
        // manager no longer tracks (the EADDRINUSE desync). TLS lands first so
        // the recreated server is already secure when the port apply runs.
        scope.launch {
            combine(
                settingsDataStore.streamingPort,
                settingsDataStore.httpsEnabled,
            ) { port, https ->
                ServerSettings(port, https)
            }.collectLatest { server ->
                // One transport restart per settled value, not one per frame:
                // collectLatest cancels this settle on the next emission, so a
                // slider drag lands a single stop → recreate → start cycle.
                if (serverApplyDebounceMs > 0) delay(serverApplyDebounceMs)
                streamingManager.setTlsEnabled(server.https)
                streamingManager.setPort(server.port)
                streamingManager.ensureServerRunning()
            }
        }

        // All audio-related settings in one coroutine
        scope.launch {
            combine(
                settingsDataStore.streamAudioEnabled,
                settingsDataStore.streamAudioBitrateKbps,
                settingsDataStore.streamAudioChannels,
                settingsDataStore.streamAudioEchoCancellation,
            ) { enabled, bitrate, channels, echoCancellation ->
                AudioSettings(enabled, bitrate, channels, echoCancellation)
            }.collectLatest { audio ->
                // One coalesced write: a single web-capture refresh and a
                // single RTSP restart decision per emission, and a no-op when
                // nothing moved — the old four-setter sequence restarted a
                // live RTSP output up to four times per emission.
                streamingManager.setAudioConfig(audio.enabled, audio.bitrateKbps, audio.channels, audio.echoCancellation)
            }
        }

        // JPEG quality + overlay settings
        scope.launch {
            combine(
                settingsDataStore.jpegQuality,
                settingsDataStore.overlaySettings,
            ) { quality, overlay ->
                QualityOverlaySettings(quality, overlay)
            }.collectLatest { config ->
                streamingManager.setJpegQuality(config.quality)
                streamingManager.setOverlaySettings(config.overlay)
            }
        }

        // Frame rate (M-JPEG streaming + RTSP + adaptive bitrate fan out
        // inside the Streaming Manager). Derived from the camera-settings
        // flow — the frame rate persists only through that descriptor. The
        // distinctUntilChanged keeps unrelated camera-settings changes from
        // re-firing the runtime apply, matching the old dedicated flow's
        // conflation; the initial emission is identical too (the flow's
        // default and CameraSettings' default are both StreamDefaults.STREAM_FPS).
        scope.launch {
            settingsDataStore.settings.map { it.frameRate }.distinctUntilChanged()
                .collectLatest { fps ->
                    streamingManager.setFrameRate(fps)
                }
        }

        // Output rotation (issue #6): the mounted-phone correction lands on
        // the manager's volatile pair — frames pick it up per fan-out, no
        // consumer reconfiguration. Stills/recordings ride the camera
        // service's rebind (the settings flow above re-applies the camera).
        scope.launch {
            settingsDataStore.settings
                .map { RotationSetting(it.outputRotation, it.orientationLocked) }
                .distinctUntilChanged()
                .collectLatest { rotation ->
                    streamingManager.setOutputRotation(rotation.degrees, rotation.locked)
                }
        }

        // RTSP settings
        scope.launch {
            combine(
                settingsDataStore.rtspEnabled,
                settingsDataStore.rtspPort,
                settingsDataStore.rtspInputFormat,
                settingsDataStore.rtspResolution,
                settingsDataStore.rtspVideoCodec,
            ) { enabled, port, format, resolution, codec ->
                RtspSettings(enabled, port, format, resolution, codec)
            }.collectLatest { rtsp ->
                streamingManager.setRtspEnabled(rtsp.enabled)
                streamingManager.setRtspPort(rtsp.port)
                streamingManager.setRtspInputFormat(rtsp.format)
                streamingManager.setRtspResolution(rtsp.resolution)
                streamingManager.setRtspVideoCodec(rtsp.codec)
            }
        }

        // RTSP TLS (issue #18: the RTSP scheme's own setting, no longer
        // riding the HTTPS toggle): a dedicated single-flow rule like the
        // sub-stream's — the RTSP group above is already at the five-flow
        // combine limit, and the manager's setter no-ops on an unchanged
        // value, so re-fires are harmless.
        scope.launch {
            settingsDataStore.rtspTlsEnabled.collectLatest { tls ->
                streamingManager.setRtspTlsEnabled(tls)
            }
        }

        // The encode resolution steers the camera's streaming analysis
        // window (issue #17, raised to the full tier by issue #23): the
        // window follows the tier's size and aspect, floored at the 720-line
        // baseline and capped by the capture, so a 1080p encode setting
        // raises MJPEG/WHEP instead of leaving them at the 720p window. A
        // dedicated single-flow rule like the sub-stream's — the RTSP group
        // above fires on any of five settings, and the camera seam only
        // cares when the tier moves.
        scope.launch {
            settingsDataStore.rtspResolution.collectLatest { resolution ->
                cameraService.setStreamTarget(
                    StreamTarget(resolution.width, resolution.height, resolution.aspect)
                )
            }
        }

        // The RTSP low-res sub-stream: a single-flow rule like ONVIF's — the
        // toggle lands on the hub (a refresh starts/stops its second encoder)
        // and /sub serves or 404s on the next request.
        scope.launch {
            settingsDataStore.rtspSubStreamEnabled.collectLatest { enabled ->
                streamingManager.setRtspSubStreamEnabled(enabled)
            }
        }

        // RTMP push: the enable gate and the target URL run the output's own
        // lifecycle rule — off stops a live push, a URL change restarts it
        // through the output's URL-change path, and on simply arms it (the
        // actual start is a user/API action, exactly like the RTSP gate).
        scope.launch {
            combine(
                settingsDataStore.rtmpEnabled,
                settingsDataStore.rtmpUrl,
            ) { enabled, url ->
                RtmpSettings(enabled, url)
            }.collectLatest { rtmp ->
                applyRtmp(rtmp)
            }
        }

        // WHIP push: the same lifecycle rule as the RTMP push — the enable
        // gate arms it, and any endpoint/token/STUN change restarts a live
        // output through its own config-change paths (the publisher's
        // connect parameters are per-attempt, so nothing can hot-swap).
        scope.launch {
            combine(
                settingsDataStore.whipEnabled,
                settingsDataStore.whipUrl,
                settingsDataStore.whipToken,
                settingsDataStore.whipStunServer,
            ) { enabled, url, token, stunServer ->
                WhipSettings(enabled, url, token, stunServer)
            }.collectLatest { whip ->
                applyWhip(whip)
            }
        }

        // SRT push: the same lifecycle rule as the RTMP/WHIP pushes — the
        // enable gate arms it, and a URL change restarts a live output
        // through the output's own URL-change path (the handshake parameters
        // are per-attempt, so nothing can hot-swap).
        scope.launch {
            combine(
                settingsDataStore.srtEnabled,
                settingsDataStore.srtUrl,
            ) { enabled, url ->
                SrtSettings(enabled, url)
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
            combine(
                settingsDataStore.photoJpegQuality,
                settingsDataStore.photoMaximizeQuality,
                settingsDataStore.rawCaptureEnabled,
                settingsDataStore.photoAspectRatio,
                settingsDataStore.photoResolution,
            ) { jpegQuality, maximizeQuality, rawRequested, aspect, resolution ->
                PhotoCapturePlan.PhotoCaptureConfig(
                    jpegQuality,
                    maximizeQuality,
                    rawRequested,
                    aspect,
                    resolution,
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
            combine(
                settingsDataStore.webStreamingEnabled,
                settingsDataStore.mdnsEnabled,
                settingsDataStore.adaptiveBitrateEnabled,
                settingsDataStore.encodedAdaptiveBitrateEnabled,
                settingsDataStore.hlsDvrSegments,
            ) { webEnabled, mdns, adaptive, encodedAdaptive, hlsDvr ->
                DiscoverySettings(webEnabled, mdns, adaptive, encodedAdaptive, hlsDvr)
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
            settingsDataStore.authSettings.collectLatest { auth ->
                streamingManager.updateAuthSettings(auth)
            }
        }

        // The RTSP Basic-compat toggle swaps the 401 challenge scheme without
        // touching credentials, so it needs its own refresh — the auth flow
        // above only re-fires on an auth save.
        scope.launch {
            settingsDataStore.rtspBasicAuthCompat.collectLatest {
                streamingManager.refreshRtspAuth()
            }
        }

        // Motion detection: persisted toggle → runtime detector. The settings
        // screen writes the store; the Applier applies exactly once. Sensitivity
        // arrives as a percent and scales to the detector's 0..1 ladder; zones
        // narrow detection to their enabled rectangles. The cooldown is not
        // applied here: the coordinator reads it off the store per motion event.
        scope.launch {
            combine(
                settingsDataStore.motionDetectionEnabled,
                settingsDataStore.motionSensitivity,
                settingsDataStore.motionZones,
            ) { enabled, sensitivityPercent, zones ->
                MotionSettings(enabled, sensitivityPercent, zones)
            }.collectLatest { motion ->
                streamingManager.setMotionDetectionEnabled(motion.enabled)
                streamingManager.setMotionSensitivity(motion.sensitivityPercent / 100f)
                streamingManager.setMotionZones(motion.zones)
            }
        }

        // Pre-event recording arming: pushes motion-recording + pre-roll +
        // schedule + recording-audio inputs onto StreamingManager so
        // EncodedStreamHub and the mic capture spin up/down with them.
        scope.launch {
            val motionPreRollFlow = combine(
                settingsDataStore.motionDetectionEnabled,
                settingsDataStore.motionRecordingEnabled,
                settingsDataStore.motionPreRollSeconds,
                settingsDataStore.recordingAudioEnabled,
            ) { motionEnabled, recordingEnabled, preRollSeconds, recordingAudioEnabled ->
                PreRollArmingCore(motionEnabled, recordingEnabled, preRollSeconds, recordingAudioEnabled)
            }
            val scheduleFlow = combine(
                settingsDataStore.motionArmScheduleEnabled,
                settingsDataStore.motionArmStartMinute,
                settingsDataStore.motionArmEndMinute,
                settingsDataStore.motionArmDaysMask,
            ) { scheduleEnabled, startMinute, endMinute, daysMask ->
                PreRollSchedule(scheduleEnabled, startMinute, endMinute, daysMask)
            }
            combine(motionPreRollFlow, scheduleFlow) { core, schedule ->
                PreRecordingConfig(
                    motionEnabled = core.motionEnabled,
                    motionRecordingEnabled = core.motionRecordingEnabled,
                    preRollSeconds = core.preRollSeconds,
                    recordingAudioEnabled = core.recordingAudioEnabled,
                    armScheduleEnabled = schedule.scheduleEnabled,
                    armStartMinute = schedule.startMinute,
                    armEndMinute = schedule.endMinute,
                    armDaysMask = schedule.daysMask,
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
            settingsDataStore.audioDeviceId.collectLatest { id ->
                streamingManager.setAudioDeviceId(id)
            }
        }

        // Sound detection: threshold percent and toggle onto the audio-path
        // detector; the events route back through the manager's listener seam.
        scope.launch {
            combine(
                settingsDataStore.soundDetectionEnabled,
                settingsDataStore.soundThresholdPercent,
                settingsDataStore.soundCooldownSeconds,
                settingsDataStore.soundAdaptiveNoiseFloor,
            ) { enabled, threshold, cooldownSeconds, adaptiveFloor ->
                SoundSettings(enabled, threshold, cooldownSeconds, adaptiveFloor)
            }.collectLatest { sound ->
                streamingManager.setSoundDetection(sound.enabled, sound.thresholdPercent, sound.adaptiveFloor)
                streamingManager.setSoundCooldownSeconds(sound.cooldownSeconds)
            }
        }

        // Watchdog settings
        scope.launch {
            combine(
                settingsDataStore.watchdogEnabled,
                settingsDataStore.watchdogMaxRetries,
                settingsDataStore.watchdogCheckIntervalSeconds,
            ) { enabled, maxRetries, checkInterval ->
                WatchdogSettings(enabled, maxRetries, checkInterval)
            }.collectLatest { watchdog ->
                streamWatchdog.setEnabled(watchdog.enabled)
                streamWatchdog.setMaxRetries(watchdog.maxRetries)
                streamWatchdog.setCheckIntervalSeconds(watchdog.checkInterval)
            }
        }

        // MJPEG stale-client reap (issue #38): its own single-flow collector
        // (the discovery combine above is already at the typed flow limit);
        // the pump setter is a plain flag write, safe to re-apply.
        scope.launch {
            settingsDataStore.mjpegStaleReapEnabled.collectLatest { enabled ->
                streamingManager.setMjpegStaleReapEnabled(enabled)
            }
        }

        // MQTT alerting: any MQTT setting change runs the connection
        // lifecycle rule — enabled and hosted connects and announces
        // (idempotent under an unchanged config; a changed one reconnects
        // under it), disabled closes (a retained `offline` plus discovery
        // clears, so the HA entities never outlive the setting). The
        // per-dispatch config read stays the publisher's own live-read.
        // The eight flows fold through combines (not a merge) so their
        // StateFlow subscription replay is ONE lifecycle run: a merge
        // would replay each flow's current value as its own emission and
        // re-run the rule once per flow when the collector attaches late.
        scope.launch {
            combine(
                combine(
                    settingsDataStore.mqttEnabled,
                    settingsDataStore.mqttBrokerHost,
                    settingsDataStore.mqttBrokerPort,
                    settingsDataStore.mqttUsername,
                ) { enabled, brokerHost, brokerPort, username ->
                    MqttConnection(enabled, brokerHost, brokerPort, username)
                },
                combine(
                    settingsDataStore.mqttPassword,
                    settingsDataStore.mqttTls,
                    settingsDataStore.mqttDiscoveryPrefix,
                    settingsDataStore.mqttTelemetryEnabled,
                ) { password, tls, discoveryPrefix, telemetryEnabled ->
                    MqttDelivery(password, tls, discoveryPrefix, telemetryEnabled)
                },
            ) { connection, delivery ->
                connection to delivery
            }.collect { (connection, _) ->
                // Gate on the emission's enabled flag, not a live
                // mqttEnabled.value read: the emission already carries the
                // config that triggered this run, so a mutation landing
                // between emission and collect can't double-run start (the
                // old live read turned one close + one start into two
                // starts on loaded CI runners).
                if (connection.enabled) {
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
            settingsDataStore.mqttEnabled.collectLatest { enabled ->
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
        scope.launch {
            settingsDataStore.onvifEnabled.collectLatest { enabled ->
                if (enabled) {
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
            settingsDataStore.ecoIdleFpsEnabled.collectLatest { enabled ->
                streamingManager.setEcoIdleFpsEnabled(enabled)
            }
        }

        // Boot receiver gate (issue #29): the resume-on-boot setting owns the
        // BOOT_COMPLETED receiver's component state — off means Android must
        // not launch this process at boot at all. A dedicated single-flow
        // rule like the FSI-resume one below.
        //
        // The disk read first, and it is the hydration signal (the Store
        // Hydration rule): the shared StateFlow's first value is the
        // descriptor default (off), so applying THAT outright would flip an
        // opted-in user's receiver off and on again on every cold start.
        // `resumeStreamsOnBootNow()` suspends until DataStore's first read
        // lands — the same read that populates the shared flow — so once it
        // returns, the flow's value is disk truth too and its replay can be
        // collected plainly, with NOTHING skipped. Neither a positional skip
        // (`drop(1)`) nor a value skip (`dropWhile`) is correct here: the
        // first discards a toggle landing between the disk read and the
        // subscription, the second re-applies the placeholder when the two
        // reads interleave the other way. Emission position and value are
        // never hydration signals; the disk read is.
        scope.launch {
            val persisted = settingsDataStore.resumeStreamsOnBootNow()
            bootReceiverGate.apply(persisted)
            settingsDataStore.resumeStreamsOnBoot.collectLatest { enabled ->
                bootReceiverGate.apply(enabled)
            }
        }

        // FSI camera resume (blueprint P1 item 11): a dedicated single-flow
        // rule like the RTSP-TLS one. The prompt controller reads the applied
        // value at each evaluation instead of the store's flow, so the
        // service's fresh-process landings (the relaunch is the main trigger)
        // never race DataStore's first read — the same applied-value
        // discipline as every runtime flag above.
        scope.launch {
            settingsDataStore.fsiCameraResume.collectLatest { enabled ->
                fsiResumeController.onSettingApplied(enabled)
            }
        }

        Log.d(TAG, "Settings applier started")
    }

    /**
     * Waits until the camera snapshot the store holds RIGHT NOW has been
     * fully applied to the [CameraService] — the happens-after edge for a
     * caller that must drive the live camera itself deterministically after
     * a persist (the Automation Test's restore): without it, the arm-side
     * emission's apply could still be in the collector when the caller's
     * apply lands, and either could win. The join is on value equality, so
     * a value persisted just before the flush (not yet delivered to the
     * collector) is still waited for, and an apply of a newer emission that
     * lands while waiting satisfies it too. Returns immediately when this
     * applier was never started (nothing can be in flight). If the
     * collector is torn down mid-apply (scope cancellation, service
     * shutdown) the record never converges; the caller's cancellation is
     * the way out, same as joining the collector would have been.
     */
    suspend fun flushCameraApply() {
        if (!cameraCollectorStarted) return
        val converged = withTimeoutOrNull(CAMERA_APPLY_FLUSH_TIMEOUT_MS) {
            lastAppliedCameraSettings.first { it == settingsDataStore.settings.value }
        }
        if (converged == null) {
            Log.w(TAG, "flushCameraApply: timed out waiting for the latest camera snapshot")
        }
    }

    /**
     * Applies one camera-settings value to the [CameraService] directly,
     * serialized with the collector through [cameraApplyMutex] so a direct
     * apply and a store-driven apply can never interleave mid-applies. This
     * is the documented idempotent-overlap seam (every persisted write is
     * applied once through this applier — the camera screens included):
     * callers persist first, then drive
     * the live session themselves, and the collector's eventual re-apply of
     * the persisted value is a no-op restatement. The Automation Test's
     * restore uses it so the live camera rewinds in the restore call, not
     * whenever the store's next async emission reaches the collector.
     */
    suspend fun applyCameraSettingsNow(settings: CameraSettings) {
        cameraApplyMutex.withLock {
            cameraService.applySettings(settings)
        }
    }

    /**
     * Lands one push output's persisted settings NOW — the resume re-arm's
     * push landing (issue #41), and the same idempotent-overlap seam as
     * [applyCameraSettingsNow]: a push output's start is refused unless its
     * enable AND its target are already on the manager, and in a fresh
     * process the collectors above land those asynchronously — a re-arm that
     * raced them would leave the output dark. Reads each value from disk
     * (suspending past the store's first read) and runs the very apply the
     * collector runs, so the collector's own later application of the same
     * values is a no-op restatement — which is also what keeps RTMP's
     * resume-on-enable from starting a stopped push behind the re-arm's
     * back. Web and RTSP are no push output: nothing lands for them.
     */
    suspend fun applyPushSettingsNow(id: OutputId) {
        when (id) {
            OutputId.RTMP -> applyRtmp(
                RtmpSettings(
                    enabled = settingsDataStore.rtmpEnabledFromDisk(),
                    url = settingsDataStore.rtmpUrlFromDisk(),
                ),
            )
            OutputId.WHIP -> applyWhip(
                WhipSettings(
                    enabled = settingsDataStore.whipEnabledFromDisk(),
                    url = settingsDataStore.whipUrlFromDisk(),
                    token = settingsDataStore.whipTokenFromDisk(),
                    stunServer = settingsDataStore.whipStunServerFromDisk(),
                ),
            )
            OutputId.SRT -> applySrt(
                SrtSettings(
                    enabled = settingsDataStore.srtEnabledFromDisk(),
                    url = settingsDataStore.srtUrlFromDisk(),
                ),
            )
            OutputId.WEB, OutputId.RTSP -> Unit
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

    /**
     * The automation camera action's seam: apply one camera document with an
     * explicit torch intent, then persist it — both under ONE
     * [cameraApplyMutex] hold, so the store-driven collector cannot run an
     * apply between them. The intent is what makes the requested LED land:
     * without it, an action whose requested pair already equals the
     * previously applied snapshot reads as untouched and the verdict
     * converges the request away toward the live LED fact (the
     * 0.2.3-beta.1 on-device repro, issue #21), and persisting alone cannot
     * help because the collector's own apply would run the same verdict and
     * rewrite the store back.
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
    suspend fun applyCameraAction(settings: CameraSettings, torchIntent: Boolean?) {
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
    )

    private data class RotationSetting(val degrees: Int, val locked: Boolean)

    private data class ServerSettings(val port: Int, val https: Boolean)

    private data class QualityOverlaySettings(
        val quality: Int,
        val overlay: com.raulshma.lenscast.camera.model.OverlaySettings,
    )

    private data class RtspSettings(
        val enabled: Boolean,
        val port: Int,
        val format: RtspInputFormat,
        val resolution: RtspResolution,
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

    private data class MqttConnection(
        val enabled: Boolean,
        val brokerHost: String,
        val brokerPort: Int,
        val username: String,
    )

    private data class MqttDelivery(
        val password: String,
        val tls: Boolean,
        val discoveryPrefix: String,
        val telemetryEnabled: Boolean,
    )

    private data class MotionSettings(
        val enabled: Boolean,
        val sensitivityPercent: Int,
        val zones: List<com.raulshma.lenscast.camera.model.MotionZone>,
    )

    private data class PreRollArmingCore(
        val motionEnabled: Boolean,
        val motionRecordingEnabled: Boolean,
        val preRollSeconds: Int,
        val recordingAudioEnabled: Boolean,
    )

    private data class PreRollSchedule(
        val scheduleEnabled: Boolean,
        val startMinute: Int,
        val endMinute: Int,
        val daysMask: Int,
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
