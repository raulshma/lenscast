package com.raulshma.lenscast.streaming

import com.raulshma.lenscast.streaming.rtsp.EncodedNalUnit
import android.content.Context
import android.util.Log
import com.raulshma.lenscast.camera.model.CameraState
import com.raulshma.lenscast.camera.model.OutputRotationPolicy
import com.raulshma.lenscast.camera.model.OverlaySettings
import com.raulshma.lenscast.capture.MotionArmingPolicy
import com.raulshma.lenscast.capture.motion.MotionEpisodeFacts
import com.raulshma.lenscast.capture.motion.MotionSampleView
import com.raulshma.lenscast.core.FrameTimingProbe
import com.raulshma.lenscast.core.NetworkQualityMonitor
import com.raulshma.lenscast.core.NetworkUtils
import com.raulshma.lenscast.core.EcoIdlePolicy
import com.raulshma.lenscast.core.StreamDefaults
import com.raulshma.lenscast.core.StreamFacts
import com.raulshma.lenscast.core.ThermalMonitor
import com.raulshma.lenscast.core.LocalWallClock
import com.raulshma.lenscast.core.SirenPlayer
import com.raulshma.lenscast.core.ThermalState
import com.raulshma.lenscast.data.SettingsDataStore
import com.raulshma.lenscast.data.StreamAuthSettings
import com.raulshma.lenscast.streaming.hls.HlsManager
import com.raulshma.lenscast.streaming.hls.TsPacketizer
import com.raulshma.lenscast.streaming.rtmp.RtmpOutput
import com.raulshma.lenscast.streaming.rtmp.RtmpPublisher
import com.raulshma.lenscast.streaming.rtmp.RtmpStatus
import com.raulshma.lenscast.streaming.srt.SrtStats
import com.raulshma.lenscast.streaming.srt.SrtOutput
import com.raulshma.lenscast.streaming.srt.SrtPublisher
import com.raulshma.lenscast.streaming.srt.SrtStatus
import com.raulshma.lenscast.streaming.whip.WhipOutput
import com.raulshma.lenscast.streaming.whip.WhipPublisher
import com.raulshma.lenscast.streaming.whip.WhipStatus
import com.raulshma.lenscast.streaming.whep.WhepServer
import com.raulshma.lenscast.streaming.whep.WhepStreamStats
import com.raulshma.lenscast.streaming.rtsp.RtspAuthSpec
import com.raulshma.lenscast.streaming.rtsp.RtspInputFormat
import com.raulshma.lenscast.streaming.rtsp.RtspResolution
import com.raulshma.lenscast.streaming.rtsp.RtspServer
import com.raulshma.lenscast.streaming.rtsp.RtspUriPolicy
import com.raulshma.lenscast.streaming.rtsp.RtspVideoCodec
import com.raulshma.lenscast.streaming.rtsp.rtspAuthSpecFromPrefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class StreamingManager internal constructor(
    private val context: Context,
    private val thermalMonitor: ThermalMonitor,
    // The Web API stack builder, composed in the app tier (the graph's host
    // package): injected instead of built here so the streaming class is not
    // a second composition root reaching into the composition-root class for
    // its app-tier collaborators. Required, with no default — a default would
    // re-create that coupling inside this file. Receives the manager as an
    // argument because the stack is first requested mid-construction (the
    // transport's eager initial server build), when no graph property can be
    // read without re-entering its lazy — the manager hands itself over,
    // exactly the `this` capture the builder always relied on.
    private val webApiStackFactory: (StreamingManager) -> WebApiStack,
    private val illuminance: () -> Int? = { null },
    // The app-graph facts (settings store, camera state, charging, TLS
    // identity, continuous recording) behind one seam — defaulted to the
    // app-graph adapter so the composition root passes nothing and this
    // class never names AppGraph (see StreamingGraph).
    private val graph: StreamingGraph = AppGraphStreamingGraph(context),
) : StreamFacts {

    // The production shape — the graph fact rides the app-graph adapter.
    // This constructor is public (the primary is internal because the
    // [StreamingGraph] seam type is), so every existing call site keeps the
    // exact pre-seam signature unchanged.
    constructor(
        context: Context,
        thermalMonitor: ThermalMonitor,
        webApiStackFactory: (StreamingManager) -> WebApiStack,
        illuminance: () -> Int? = { null },
    ) : this(context, thermalMonitor, webApiStackFactory, illuminance, AppGraphStreamingGraph(context))

    private val audioStreamingManager = AudioStreamingManager(context)

    // The mic application protocol as one deep module: the arbiter owns the
    // stream-audio/recording flags, the shared capture (behind its seam), and
    // the audio flows; this manager supplies the facts it still owns — eco
    // state, the sound detector, the pre-roll arm verdict, and the
    // output-active providers — as provider lambdas evaluated live. The
    // output-active facts read through the [OutputSet] inventory (declared
    // below, after the active mirrors it combines; these lambdas only run
    // post-construction, like the encodedHub/whipOutput captures they sit
    // beside). The setters below are one-line `update {}` delegations onto it.
    private val micArbiter = MicArbiter(
        capture = AudioStreamingManagerSharedMicCapture(audioStreamingManager, ::audioConfig),
        audioConfig = ::audioConfig,
        buildAudioUrl = ::buildAudioUrl,
        hubRefresh = { encodedHub.refresh() },
        whipRearm = { whipOutput.onMicVerdictChanged() },
        webStreamingActive = { outputSet.isActive(OutputId.WEB) },
        webStreamingEnabled = { outputSet.isEnabled(OutputId.WEB) },
        ecoIdleActive = { ecoIdleActive },
        soundDetectionEnabled = { soundDetector.enabled },
        preRollBaseWanted = { preRecAudioEnabled && (isPreRecordingArmedNow() || preRollRecordingActive) },
        sharedMicCapturing = { isSharedMicCapturing() },
        rtspAudioActive = ::isRtspAudioActive,
        rtmpAudioActive = ::isRtmpAudioActive,
        whipAudioActive = ::isWhipAudioActive,
    )

    // The store-backed auth settings the RTSP spec provider reads live: the
    // Settings Applier saves there and applies through [updateAuthSettings],
    // so no manager-side mirror is retained. Lazy like the injected Web API
    // stack factory — the graph fact resolves at first use.
    private val authSettingsStore: SettingsDataStore by lazy {
        graph.settingsDataStore
    }

    // WebSocket video + PTT talkback ride the main server as same-origin
    // /ws/* routes (see WsMediaRoutes); the closure reads the transport's
    // intended instance so a port/TLS recreation carries the sockets with it.
    private val wsVideoSink: (List<EncodedNalUnit>) -> Unit = { nalUnits ->
        webTransport.feedVideo(nalUnits)
    }

    // The shared H.264/AAC encode pipeline: started whenever any encoded sink
    // is active (RTSP output, RTMP push output, HLS ring, WS video clients —
    // the [EncodedStreamPolicy] verdict), and fanning its encoded access units
    // out to every sink. Its rtsp sink forwards to whatever server instance
    // Pre-recording arming state pushed by SettingsApplier; evaluated live
    // against wall-clock schedule so arm-window boundaries flip the encoder
    // automatically without requiring a settings write.
    @Volatile private var preRecMotionEnabled = false
    @Volatile private var preRecMotionRecordingEnabled = false
    @Volatile private var preRecSeconds = 0
    @Volatile private var preRecAudioEnabled = true
    @Volatile private var preRecScheduleEnabled = false
    @Volatile private var preRecStartMinute = StreamDefaults.MOTION_ARM_START_MINUTE_DEFAULT
    @Volatile private var preRecEndMinute = StreamDefaults.MOTION_ARM_END_MINUTE_DEFAULT
    @Volatile private var preRecDaysMask = StreamDefaults.MOTION_ARM_DAYS_MASK_DEFAULT
    @Volatile private var preRollRecordingActive = false

    private fun isPreRecordingArmedNow(): Boolean {
        if (!preRecMotionRecordingEnabled || preRecSeconds <= 0) return false
        val cal = java.util.Calendar.getInstance()
        return MotionArmingPolicy.isArmed(
            detectionEnabled = preRecMotionEnabled,
            scheduleEnabled = preRecScheduleEnabled,
            startMinute = preRecStartMinute,
            endMinute = preRecEndMinute,
            minuteOfDay = LocalWallClock.minuteOfDay(cal),
            daysMask = preRecDaysMask,
            isoDayIndex = LocalWallClock.isoDayIndex(cal),
        )
    }

    // the RTSP output currently holds, so the output stays a sink consumer —
    // never the only encode trigger.
    private val encodedHub: EncodedStreamHub = EncodedStreamHub(
        policyInputs = ::encodedStreamInputs,
        audio = audioStreamingManager,
        audioConfig = ::audioConfig,
        // Encodes AAC when either viewer-facing streams or armed pre-recording
        // needs it; live stream sinks stay gated by the arbiter's
        // streamAudioWantedNow so pre-roll audio never leaks onto
        // RTSP/HLS/RTMP/SRT when stream audio is off.
        audioWanted = { micArbiter.streamAudioWantedNow() || micArbiter.preRollAudioWantedNow() },
        streamAudioWanted = micArbiter::streamAudioWantedNow,
        preRollAudioWanted = micArbiter::preRollAudioWantedNow,
        audioBitrateKbps = { streamAudioBitrateKbps.get() },
        rtspSink = object : EncodedSink {
            override fun feedVideo(nalUnits: List<EncodedNalUnit>) {
                rtspOutput.feedEncodedVideo(nalUnits)
            }

            override fun feedAudio(aacData: ByteArray) {
                rtspOutput.feedEncodedAudio(aacData)
            }
        },
        hlsSink = HlsManager,
        wsVideoSink = wsVideoSink,
        rtmpSink = object : EncodedSink {
            override fun feedVideo(nalUnits: List<EncodedNalUnit>) {
                rtmpOutput.feedEncodedVideo(nalUnits)
            }

            override fun feedAudio(aacData: ByteArray) {
                rtmpOutput.feedEncodedAudio(aacData)
            }
        },
        // The SRT push output rides the same encoded-AU tap as the RTMP
        // push (H.264 AUs + AAC, gated off under H.265 at the fan-out).
        srtSink = object : EncodedSink {
            override fun feedVideo(nalUnits: List<EncodedNalUnit>) {
                srtOutput.feedEncodedVideo(nalUnits)
            }

            override fun feedAudio(aacData: ByteArray) {
                srtOutput.feedEncodedAudio(aacData)
            }
        },
        // The muxed HTTP TS viewers (`/stream.ts`): packetized once in the
        // web transport's pump and fanned to its per-client queues.
        tsSink = object : EncodedSink {
            override fun feedVideo(nalUnits: List<EncodedNalUnit>) {
                webTransport.feedTsVideo(nalUnits)
            }

            override fun feedAudio(aacData: ByteArray) {
                webTransport.feedTsAudio(aacData)
            }

            override fun setAudioFormat(sampleRateHz: Int, channelCount: Int) {
                webTransport.setTsAudioFormat(sampleRateHz, channelCount)
            }
        },
        // The low-res sub-stream's fan-out onto the RTSP server's /sub URL.
        subVideoSink = { nalUnits -> rtspOutput.feedEncodedSubVideo(nalUnits) },
        overlayCompositor = EncodedOverlayCompositor(illuminanceProvider = illuminance),
    )

    /**
     * The sink-activity snapshot the hub's policy verdicts read. The
     * output-active terms read through the [OutputSet] inventory; the
     * non-output terms (HLS demand, WS clients, pre-recording) stay local
     * reads — they are hub inputs, not outputs.
     */
    private fun encodedStreamInputs(): EncodedStreamPolicy.Inputs = EncodedStreamPolicy.Inputs(
        webActive = outputSet.isActive(OutputId.WEB),
        rtspActive = outputSet.isActive(OutputId.RTSP),
        hlsRequested = HlsManager.isHot(),
        wsVideoClients = webTransport.videoClientCount(),
        tsStreamClients = webTransport.tsStreamClientCount(),
        rtmpActive = outputSet.isActive(OutputId.RTMP),
        srtActive = outputSet.isActive(OutputId.SRT),
        preRecordingArmed = isPreRecordingArmedNow() || preRollRecordingActive,
    )

    internal fun preRollBuffer(): EncodedPreRollBuffer = encodedHub.preRollBuffer

    internal fun setPreRollRecordingActive(active: Boolean) {
        if (preRollRecordingActive == active) return
        micArbiter.update { preRollRecordingActive = active }
        evaluateEcoIdle(System.currentTimeMillis())
    }

    /**
     * The active-client count the MQTT telemetry sensor publishes — the same
     * consumer list the eco verdict reads (MJPEG/TS/WS/RTSP clients, HLS
     * fetches, RTMP/WHIP/SRT pushes), so the broker can never see a number
     * that disagrees with the device's own adaptation inputs.
     */
    fun telemetryActiveClientCount(): Int = try {
        liveConsumerCount()
    } catch (_: Exception) {
        0
    }

    // The RTSP output behind this manager's public surface: retained config,
    // server lifecycle, the restart-vs-apply choice, the audio-stream handle,
    // the URL, and the audio-wanted/mic-arbitration decision all live in the
    // deep module; this class keeps the fan-out and the web/mDNS concerns.
    // The RTSP listener's TLS intent — its own setting, not the web transport's
    // (issue #18). The Settings Applier lands it through [setRtspTlsEnabled];
    // the `secure`/factory/advertised-scheme reads below follow it live.
    @Volatile
    private var rtspTlsActive = false

    private val rtspOutput: RtspOutput = RtspOutput(
        audio = audioStreamingManager,
        audioConfig = ::audioConfig,
        authSpec = { rtspAuthSpecFromDisk() },
        releaseAudio = ::releaseRtspOwnedAudio,
        onVideoBitrateChanged = encodedHub::setVideoBitrate,
        onResolutionChanged = encodedHub::setVideoResolution,
        onStateChanged = { running, url ->
            _isRtspRunning.value = running
            _rtspUrl.value = url
            if (running) _rtspServerError.value = null
        },
        onStartFailed = { host, port ->
            _rtspServerError.value = "RTSP server failed to start on $host:$port"
        },
        // The active mirror feeding the derived isStreaming flow — isActive
        // is what isLiveStreaming() probes, and a failed bind keeps the two
        // answers different (live, but no serving socket).
        onActiveChanged = { active -> _isRtspActive.value = active },
        // rtsps when the independent RTSP-TLS setting is on (issue #18: no
        // longer coupled to the web HTTPS toggle) — the listener and every
        // advertised URL follow.
        secure = { rtspTlsActive },
        serverFactory = { port, bindHost ->
            RtspServer(
                port = port,
                bindHost = bindHost,
                encodedSource = encodedHub,
                // TLS on/off follows the independent RTSP-TLS setting: the
                // same self-signed identity, the same 8554 port, clients use
                // rtsps://.
                sslServerSocketFactory = rtspTlsFactory(),
                subStreamActive = { encodedHub.isSubStreamEnabled() },
                encodedSendTap = ::onEncodedSinkSend,
            )
        },
    )

    // The two hub-consuming push outputs share one settle epilogue — the
    // transition hook the start/stop scaffolding below used to run by hand
    // after every manager-driven start or stop: the outputs run it themselves
    // now (restarts and disable-stops settle quietly — see PushOutput). The
    // old streaming-state mirror is gone from it: isStreaming derives from
    // the outputs' active mirrors, so a push transition lands there without
    // any settle-time hand write.
    private val hubPushSettle: () -> Unit = { encodedHub.refresh() }

    // The RTMP push output behind this manager's public surface: the retained
    // URL, the enabled gate, the H.264-only validation ladder, and the
    // publisher lifecycle all live in the deep module (the RtspOutput
    // pattern); this class keeps the fan-out, and the status/active/enabled
    // flows are the deep module's own mirrors (delegated to below). Its sink
    // receives the hub's H.264/AAC access units exactly like RTSP/HLS/WS —
    // gated off under H.265 at the hub's fan-out.
    private val rtmpOutput: RtmpOutput = RtmpOutput(
        source = encodedHub,
        onStatusChanged = {},
        publisherFactory = { url, onStatus -> RtmpPublisher(url, encodedHub, onStatus) },
        settle = hubPushSettle,
    )

    // The SRT push output behind this manager's public surface: the RTMP
    // output's twin — retained URL, enabled gate, the H.264-only validation
    // ladder, and the publisher lifecycle all live in the deep module; this
    // class keeps the fan-out, and the flows delegate likewise. Its sink
    // receives the hub's H.264/AAC access units exactly like RTSP/HLS/WS/RTMP.
    // Same settle epilogue as RTMP (both consume the encoded hub).
    private val srtOutput: SrtOutput = SrtOutput(
        source = encodedHub,
        onStatusChanged = {},
        publisherFactory = { url, onStatus -> SrtPublisher(url, encodedHub, onStatus) },
        settle = hubPushSettle,
    )

    // The WHIP push output behind this manager's public surface: the retained
    // endpoint/token/STUN, the enabled gate, and the publisher lifecycle live
    // in the deep module (the PushOutput pattern). Unlike RTMP it does not
    // consume the encoded hub — libwebrtc encodes its own H.264 from the same
    // NV21 analysis tap the manager fans out in [pushFrame] — so its only
    // runtime couplings here are the frame feed, the fps fan-out, the status
    // flow delegate, and the mic-arbitration verdict evaluated at publisher
    // construction (audio on only when the shared capture is free). Its
    // settle epilogue is the streaming-state mirror only — no hub refresh,
    // exactly what the WHIP scaffolding ran before the collapse.
    private val whipOverlayCompositor = EncodedOverlayCompositor(illuminanceProvider = illuminance)
    private val whipOutput: WhipOutput = WhipOutput(
        audioAllowed = micArbiter::whipAudioAllowed,
        onStatusChanged = {},
        publisherFactory = { url, token, stunServer, audioAllowed, onStatus ->
            WhipPublisher(context, url, token, stunServer, audioAllowed, onStatus, whipOverlayCompositor)
        },
        // No settle epilogue: WHIP consumes no encoded hub (no refresh owed)
        // and the streaming-state mirror is derived from the active mirrors —
        // nothing to hand-write on its transitions any more.
    )

    // The WHEP viewer endpoint (streaming/whep/): the WebRTC egress twin of
    // the WHIP push — browsers POST /whep on the web transport and watch the
    // camera sub-second. Like WHIP it does not consume the encoded hub
    // (libwebrtc encodes its own H.264 from the NV21 analysis tap); its
    // runtime couplings here are the frame feed, the fps fan-out, the
    // transport lifecycle (sessions die with the web server, like the WS
    // sidecar), the WHIP STUN setting reused for ICE, WHIP's exact
    // mic-arbitration verdict re-evaluated per session at offer time, and
    // the lane's own measured stats on their way to /api/status.
    private val whepServer: WhepServer =
        WhepServer(
            context = context,
            stunServer = { whipStunSetting },
            audioAllowed = micArbiter::whipAudioAllowed,
            illuminance = illuminance,
        )

    private val serviceDiscoveryManager = ServiceDiscoveryManager(context)
    // internal, not private: the app-tier Web API stack builder (the
    // Deterrence handler) shares the manager's one siren player.
    internal val sirenPlayer = SirenPlayer()

    private val webStreamingEnabled = AtomicBoolean(true)
    // The persisted HTTP stale-client reap toggle, retained like
    // webStreamingEnabled so every server the factory builds (each
    // port/bind/TLS replace) inherits it instead of silently reverting
    // to the default-on pump state. Defaults on, matching the pump's.
    private val httpStaleReapEnabled = AtomicBoolean(StreamDefaults.MJPEG_STALE_REAP_ENABLED_DEFAULT)
    private val mdnsEnabled = AtomicBoolean(true)
    // The forwarded-client-IP trust (issue #41 follow-up): read live by every
    // StreamingServer the factory builds, hot-swapped by updateAuthSettings.
    // Off until the saved setting says otherwise — the auth flow's
    // placeholder before disk reads is this same off, so no tightening of a
    // live server is owed at start.
    private val trustForwardedClientIp = AtomicBoolean(false)
    @Volatile
    private var currentOverlaySettings = OverlaySettings()
    private val networkQualityMonitor = NetworkQualityMonitor()

    /**
     * Every camera frame that reached the fan-out, counted regardless of
     * viewers — motion detection and the snapshot store run on all of them.
     * The watchdog's headless stall signal: [processedFrames] only moves for
     * real M-JPEG viewers, so a locked mount streaming to zero clients was
     * invisible to the old client-gated stall check.
     */
    private val cameraFrameCount = AtomicLong(0L)

    /** The monotonic camera-frame count the watchdog's stall watch compares across ticks. */
    override fun cameraFrameCount(): Long = cameraFrameCount.get()

    /**
     * [StreamFacts.cameraState]: the camera HAL's published state — the
     * watchdog's CAMERA_ERROR gate and its HARD-verification camera-Ready
     * read. The manager holds no camera reference by design; the graph's
     * service resolves lazily at first read, the same way [authSettingsStore]
     * does, so no construction order constrains this.
     */
    override val cameraState: StateFlow<CameraState>
        get() = graph.cameraState

    private val adaptiveBitrateController = AdaptiveBitrateController(networkQualityMonitor)
    private val qualityPolicy = StreamQualityPolicy(thermalMonitor, adaptiveBitrateController)
    private val framePipeline = FramePipeline(qualityPolicy, illuminance)

    private class TapFrame(
        val yuvData: ByteArray,
        val width: Int,
        val height: Int,
        val rotation: Int,
        val timestampNs: Long,
        val offeredNs: Long,
    )

    /**
     * Conflated single-lane worker so CPU-heavy YUV rotation, scaling, overlay,
     * and encoding never stall CameraService's single FrameAnalysis thread and
     * drop incoming ImageProxies under STRATEGY_KEEP_ONLY_LATEST.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private inner class ConflatedFrameLane(
        private val name: String,
        private val consumer: (TapFrame) -> Unit,
    ) {
        private val waitTime = FrameTimingProbe("$name.wait")
        private val queue = Channel<TapFrame>(capacity = Channel.CONFLATED)

        init {
            monitorScope.launch(Dispatchers.Default.limitedParallelism(1)) {
                for (frame in queue) {
                    try {
                        waitTime.finish(frame.offeredNs)
                        consumer(frame)
                    } catch (e: Exception) {
                        Log.w(TAG, "$name frame lane error", e)
                    }
                }
            }
        }

        fun offer(yuvData: ByteArray, width: Int, height: Int, rotation: Int, timestampNs: Long) {
            queue.trySend(TapFrame(yuvData, width, height, rotation, timestampNs, FrameTimingProbe.start()))
        }

        fun close() {
            queue.close()
        }
    }

    private val encodedFrameLane by lazy {
        ConflatedFrameLane("encoded") { frame ->
            encodedHub.pushFrame(frame.yuvData, frame.width, frame.height, frame.rotation, frame.timestampNs)
        }
    }
    private val whipFrameLane by lazy {
        ConflatedFrameLane("whip") { frame ->
            whipOutput.feedVideoFrame(frame.yuvData, frame.width, frame.height, frame.rotation, frame.timestampNs)
        }
    }
    private val whepFrameLane by lazy {
        ConflatedFrameLane("whep") { frame ->
            whepServer.feedVideoFrame(frame.yuvData, frame.width, frame.height, frame.rotation, frame.timestampNs)
        }
    }

    // ── skin smoothing (issue #49): one conflated lane between analysis
    // and every output consumer. Frames arrive here as private copies;
    // the lane smooths on its own worker (bounded: conflated, so a slow
    // device drops smoothing work, never a growing backlog) and fans out
    // to web/encoded/WHIP/WHEP — before privacy masks and overlays, which
    // those consumers apply downstream. The encoded lane carries the
    // smoothed frames into RTSP/HLS/pre-roll exactly once (the pre-roll
    // buffer stores encoder output, never re-filtered). Motion, ML, and
    // event snapshots above keep the original frame. Zero = true bypass:
    // pushFrame fans the original straight through, no copy made.
    @Volatile private var skinSmoothingPercent: Int = 0
    private val smoothingEngine = com.raulshma.lenscast.camera.SkinSmoothingEngine()
    private val smoothingFrameLane by lazy {
        ConflatedFrameLane("smooth") { frame ->
            val percent = skinSmoothingPercent
            if (percent > 0) {
                smoothingEngine.smoothNv21InPlace(
                    frame.yuvData, frame.width, frame.height, percent / 100f,
                )
            }
            fanOutOutputFrames(frame.yuvData, frame.width, frame.height, frame.rotation, frame.timestampNs)
        }
    }

    /** The skin-smoothing strength 0..100 (issue #49); 0 is the true bypass. */
    fun setSkinSmoothingStrength(percent: Int) {
        skinSmoothingPercent = percent.coerceIn(StreamDefaults.SMOOTHING_MIN_PERCENT, StreamDefaults.SMOOTHING_MAX_PERCENT)
    }

    /** Sampled only when constructing the next CameraX recorder. */
    @Volatile internal var recordingBitrateKbps = StreamDefaults.BITRATE_AUTO_KBPS

    fun skinSmoothingStrengthPercent(): Int = skinSmoothingPercent

    /** The camera-mic +6 dB gain switch (issue #48); live, no restart. */
    fun setAudioGainBoost(enabled: Boolean) = audioStreamingManager.setGainBoostEnabled(enabled)
    // The manager's Web API stack, assembled by the injected app-tier
    // builder ([webApiStackFactory]) — built once, at the first request
    // (today the transport's eager initial server build), with the manager
    // passed as the stack's self-reference.
    private val webApiStack: WebApiStack by lazy { webApiStackFactory(this) }

    // One gate for the app's web server: owned here so sessions survive a
    // server recreation (e.g. a port change) — and, via the file store, an
    // app restart. Declared before the first server — every StreamingServer
    // receives this one shared instance at construction.
    // internal, not private: the app-tier Web API stack builder (the auth
    // handler and the StreamingServer) share the manager's one gate.
    internal val webAuthGate = WebAuthGate(sessionPersistence = AuthSessionStore(context))

    // The web transport behind this manager's public surface: the retained
    // (port, TLS) config, the stop → swap → start replace cycle (with the
    // EADDRINUSE stop-before-bind recovery), the scheme derivation, and the
    // running-state mirror all live in the deep module (the RtspOutput /
    // PushOutput pattern); this class keeps the advertised-URL builders, the
    // mDNS advert, the frame/client fan-ins, and the TLS identity resolution
    // (it needs the app's TlsCertManager — resolved per application and
    // handed to the module). The WHEP endpoint rides the module's lifecycle:
    // its sessions die with the server on every stop.
    private val webTransport: WebTransport = WebTransport(
        initialPort = StreamDefaults.WEB_PORT,
        webActive = { webStreamingActive.get() },
        onRunningChanged = { running ->
            _isServerRunning.value = running
            if (!running) unregisterMdnsService()
        },
        onReady = {
            _webServerError.value = null
            _streamUrl.value = buildVideoUrl()
            syncMdnsRegistration()
            Log.d(TAG, "Streaming server ready at ${_streamUrl.value}")
        },
        startWhepSessions = { whepServer.start() },
        stopWhepSessions = { whepServer.stop() },
        serverFactory = { port, bindHost, sslFactory -> createServer(port, bindHost, sslFactory) },
    )

    private val webStreamingActive = AtomicBoolean(false)
    // The disable-suspend ledger the web/RTSP/RTMP setters used to carry as
    // three AtomicBooleans now lives in the OutputSet (below, with the gate
    // matrix that reads it).

    /**
     * The user's persisted JPEG quality — the frame path's base. The battery
     * and thermal ladders clamp it per frame; neither may replace it, or a
     * periodic poll would silently rewind every setting above the ladder's
     * tier (issue #23: a 30s battery poll reset a requested 100 back to 70).
     */
    @Volatile
    private var userJpegQuality = StreamDefaults.JPEG_QUALITY

    /** The battery ladder's ceiling; [StreamDefaults.JPEG_QUALITY_MAX] means no reduction. */
    @Volatile
    private var batteryJpegCeiling = StreamDefaults.JPEG_QUALITY_MAX
    // The stream-audio/recording flags themselves live in the mic arbiter
    // (streamAudioEnabled / recordingAudioCaptureActive there); the config
    // atomics below stay here and ride into the capture through audioConfig().
    private val streamAudioBitrateKbps = AtomicInteger(StreamDefaults.AUDIO_BITRATE_KBPS)
    private val streamAudioChannels = AtomicInteger(StreamDefaults.AUDIO_CHANNELS)
    private val streamAudioEchoCancellation = AtomicBoolean(true)

    // The TLS identity's fingerprint as of the last successful resolution
    // ([webTlsFactory]) — the settings/camera-screen read seam. A failed
    // resolution leaves the previous value in place, matching the old
    // createServer behavior.
    @Volatile private var tlsFingerprint = ""

    private var lastReportedClientCount = -1

    // Latest rendered M-JPEG frame for consumers that explicitly want the web
    // output; detection snapshots use the retained raw frame below so current
    // privacy settings are applied at encode time.
    @Volatile private var latestWebJpeg: ByteArray? = null

    // The no-viewer fallback for the same snapshot source: a retained camera
    // frame copied at ~1 Hz, encoded on demand when no M-JPEG frame exists.
    private val snapshotFrameStore = SnapshotFrameStore()
    private val snapshotOverlayCompositor = EncodedOverlayCompositor(illuminanceProvider = illuminance)

    // ── Eco idle-fps mode (battery-powered idle sessions) ──
    // The persisted toggle arrives through [setEcoIdleFpsEnabled] (the
    // Settings Applier); the verdicts are the pure
    // [com.raulshma.lenscast.core.EcoIdlePolicy] over charging
    // (PowerManager), consumer counts (MJPEG/TS/RTSP/WS clients, HLS fetches,
    // RTMP push), and thermal — evaluated on a short poll plus an immediate
    // re-check whenever the toggle or the user frame rate moves. Eco only
    // applies while thermal is NORMAL: thermal escalation always restores,
    // so the two ladders never stack.

    private val ecoIdleEnabled = AtomicBoolean(false)

    /**
     * The eco verdict's applied flag, read lock-free on the per-frame hot
     * paths (the encoded hub's `audioWanted` verdict reads it for every
     * frame, as do the mic-arbitration snapshot and the effective-frame-rate
     * fan-out) — the volatile exists so those reads never contend on
     * [ecoIdleLock], under which the policy state actually lives. Paired
     * with [ecoIdleState] (the same fact, as the policy's carried state):
     * [applyEcoIdleState] is the ONLY writer of either, so the lock-free
     * mirror can never drift from the verdict ladder's truth.
     */
    @Volatile private var ecoIdleActive = false
    @Volatile private var userFrameRate = StreamDefaults.STREAM_FPS

    /** The policy-carried eco bookkeeping between evaluations ([EcoIdlePolicy.State]); guarded by [ecoIdleLock]. */
    private var ecoIdleState = EcoIdlePolicy.State()
    private val ecoIdleLock = Any()

    /**
     * The single writer of the eco-idle pairing: lands the verdict ladder's
     * next [EcoIdlePolicy.State] and mirrors its `active` bit into the
     * lock-free [ecoIdleActive] volatile. Must be called under [ecoIdleLock]
     * (the state's guard); the volatile write is the publish step that makes
     * the new verdict visible to the per-frame readers. Every
     * [EcoIdlePolicy.evaluate] application goes through here — the Drop and
     * Restore branches only decide the side effects around it.
     */
    private fun applyEcoIdleState(next: EcoIdlePolicy.State) {
        ecoIdleState = next
        ecoIdleActive = next.active
    }

    // Both periodic monitors (eco idle-fps, encoded adaptive bitrate) share
    // one scope; each poll loop lives only while its toggle is on, so a
    // disabled mode costs no wakeups and no loop outlives its job.
    private val monitorScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var ecoIdleMonitorJob: Job? = null

    /**
     * The persisted eco toggle. Arms the poll loop once and re-evaluates
     * immediately, so a disable lands on the next tick at the latest.
     */
    fun setEcoIdleFpsEnabled(enabled: Boolean) {
        val changed = ecoIdleEnabled.getAndSet(enabled) != enabled
        if (changed) {
            Log.d(TAG, "Eco idle-fps mode ${if (enabled) "enabled" else "disabled"}")
        }
        if (enabled) {
            startEcoIdleMonitor()
        } else {
            ecoIdleMonitorJob?.cancel()
        }
        evaluateEcoIdle(System.currentTimeMillis())
    }

    private fun startEcoIdleMonitor() {
        if (ecoIdleMonitorJob?.isActive == true) return
        ecoIdleMonitorJob = monitorScope.launch {
            while (isActive) {
                delay(EcoIdlePolicy.EVALUATION_INTERVAL_MS)
                evaluateEcoIdle(System.currentTimeMillis())
            }
        }
    }

    /** One evaluation: policy verdict in, applied side effects out. */
    private fun evaluateEcoIdle(nowMs: Long) {
        synchronized(ecoIdleLock) {
            val decision = EcoIdlePolicy.evaluate(
                enabled = ecoIdleEnabled.get(),
                charging = graph.isChargingNow(),
                hasConsumers = liveConsumerCount() > 0,
                thermalNormal = thermalMonitor.thermalState.value == ThermalState.NORMAL,
                nowMs = nowMs,
                state = ecoIdleState,
            )
            // The applied-side-effects gate reads the applied flag BEFORE the
            // pairing write publishes the new state over it (a Restore only
            // restores when eco actually was applied).
            val wasEcoActive = ecoIdleActive
            applyEcoIdleState(decision.nextState)
            when (decision.verdict) {
                EcoIdlePolicy.Verdict.Drop -> {
                    applyEffectiveFrameRate()
                    // No stream consumers by definition: the viewer-facing
                    // audio state drops (the arbiter's eco-drop half), but an
                    // armed sound detector keeps the raw capture up —
                    // surveillance survives eco idle exactly like motion does.
                    // The hub's audioWanted verdict still stops the AAC encoder.
                    micArbiter.dropWebAudioForEcoIdle()
                    encodedHub.refresh()
                    Log.d(TAG, "Eco idle: dropped to ${EcoIdlePolicy.floorFps(userFrameRate)} fps (audio paused)")
                }
                EcoIdlePolicy.Verdict.Restore -> {
                    if (wasEcoActive) {
                        applyEffectiveFrameRate()
                        micArbiter.refresh()
                        encodedHub.refresh()
                        Log.d(TAG, "Eco idle: restored ${userFrameRate} fps")
                    }
                }
                EcoIdlePolicy.Verdict.Hold -> Unit
            }
        }
    }

    /**
     * Every live stream consumer the eco verdict must respect: MJPEG, WS and
     * muxed-TS clients, RTSP playing clients, HLS fetches (a hot ring means a
     * player is pulling), and the RTMP and WHIP pushes (their remote servers
     * are consumers even though they never appear as local clients).
     */
    private fun liveConsumerCount(): Int {
        val http = try {
            webTransport.clientCount()
        } catch (_: Exception) {
            0
        }
        val rtsp = try {
            getRtspClientCount()
        } catch (_: Exception) {
            0
        }
        val ws = webTransport.videoClientCount()
        val ts = webTransport.tsStreamClientCount()
        val hls = if (HlsManager.isHot()) 1 else 0
        val rtmp = if (rtmpOutput.isActive()) 1 else 0
        val whip = if (whipOutput.isActive()) 1 else 0
        val preRollClip = if (preRollRecordingActive) 1 else 0
        return http + rtsp + ws + ts + hls + rtmp + whip + preRollClip
    }

    init {
        framePipeline.setListener { jpeg ->
            latestWebJpeg = jpeg
            webTransport.updateFrame(jpeg)
        }
        // The encoded sinks' aggregate send tap: RTSP RTP fan-out, WS video
        // fan-out (per server) and the HLS segment writer all report
        // bytes/time here, feeding the adaptive encoded-bitrate lane.
        HlsManager.encodedSendTap = ::onEncodedSinkSend
        // The gate reads the API-token settings live through this provider —
        // no snapshot and no re-apply: a token (or the enable toggle) saved
        // over /api/settings authorizes on the very next request. Installed
        // at the composition root, which owns both the gate and the store.
        webAuthGate.setApiTokenProvider {
            WebAuthGate.ApiTokenConfig(
                enabled = authSettingsStore.apiTokenEnabled.value,
                hash = authSettingsStore.apiTokenHash.value,
            )
        }
    }

    /**
     * The one encoded-sink send seam: bytes actually handed to consumers over
     * the measured wall time, aggregated into the monitor's encoded lane.
     * 0-byte/0-time samples are dropped at the monitor.
     */
    private fun onEncodedSinkSend(bytes: Int, durationMs: Long) {
        networkQualityMonitor.recordEncodedSend(bytes, durationMs)
    }

    private val _isWebStreamingActive = MutableStateFlow(false)
    val isWebStreamingActive: StateFlow<Boolean> = _isWebStreamingActive

    private val _isWebEnabled = MutableStateFlow(true)
    val isWebEnabled: StateFlow<Boolean> = _isWebEnabled

    private val _isRtspEnabled = MutableStateFlow(false)
    val isRtspEnabled: StateFlow<Boolean> = _isRtspEnabled

    private val _streamUrl = MutableStateFlow("")
    val streamUrl: StateFlow<String> = _streamUrl

    private val _clientCount = MutableStateFlow(0)
    override val clientCount: StateFlow<Int> = _clientCount

    private val _isServerRunning = MutableStateFlow(false)
    override val isServerRunning: StateFlow<Boolean> = _isServerRunning

    /**
     * Why the web listener is not serving — a bind/start failure's plain
     * detail (the bound host/port, or the bind setting that no interface
     * holds), null while the transport serves. The in-app settings surface
     * shows it beside the bind row: when the listener is down the
     * dashboard cannot report its own outage, so the phone's own UI is the
     * recovery surface (issue #44's "clear error" requirement). Cleared by
     * every successful start; written by the replace cycle's START_FAILED
     * outcomes and the bind policy's unavailable/invalid verdicts.
     */
    private val _webServerError = MutableStateFlow<String?>(null)
    val webServerError: StateFlow<String?> = _webServerError

    /** The RTSP listener twin of [webServerError] (its dashboard stays reachable, so the web UI shows it in the RTSP card too). */
    private val _rtspServerError = MutableStateFlow<String?>(null)
    val rtspServerError: StateFlow<String?> = _rtspServerError

    // The audio flows are the mic arbiter's; these delegates keep the public
    // surface (and every internal read below) on the same StateFlow instances.
    val audioStreamUrl: StateFlow<String> = micArbiter.audioStreamUrl

    val isAudioStreaming: StateFlow<Boolean> = micArbiter.isAudioStreaming

    /** True while the shared mic capture runs purely for sound detection (see [MicArbiter.isDetectionMicActive]). */
    val isDetectionMicActive: StateFlow<Boolean> = micArbiter.isDetectionMicActive

    /**
     * True while the motion detector is armed. The app runtime watches it to
     * give detection a camera hold of its own: the detector samples analysis
     * frames, so without a keep-alive and a camera-typed foreground promotion
     * of its own it would go blind the moment no stream, recording or visible
     * activity keeps the camera open.
     */
    private val _motionDetectionArmed = MutableStateFlow(false)
    val motionDetectionArmed: StateFlow<Boolean> = _motionDetectionArmed

    /**
     * True while a live stream's camera bind is being denied because the
     * device is locked — Android's while-in-use policy only grants a fresh
     * camera open to a visible app, so a locked-mount start runs its outputs
     * (encoder, HLS, the WHEP handshake) with no camera behind them: the
     * black-screen-behind-an-"ON AIR"-badge state. The streaming session is
     * the writer: it sets the flag when the keep-alive attach's rebind fails
     * under lock and clears it on the first bind that lands (or on teardown).
     * The status wire publishes it, so the dashboard can say "blocked —
     * device locked" instead of staging a black screen that no error can
     * explain.
     */
    private val _cameraBlockedByLock = MutableStateFlow(false)
    val cameraBlockedByLock: StateFlow<Boolean> = _cameraBlockedByLock

    /** The synchronous read seam for the status handler / MQTT telemetry. */
    fun isCameraBlockedByLock(): Boolean = _cameraBlockedByLock.value

    /** The session's single write seam for the blocked truth. */
    fun setCameraBlockedByLock(blocked: Boolean) {
        if (_cameraBlockedByLock.value != blocked) {
            _cameraBlockedByLock.value = blocked
            Log.d(TAG, "Camera blocked-by-lock flag → $blocked")
        }
    }

    /** True while the shared mic capture runs for any reason. */
    fun isSharedMicCapturing(): Boolean = audioStreamingManager.isRunning()

    private val _rtspUrl = MutableStateFlow("")
    val rtspUrl: StateFlow<String> = _rtspUrl

    private val _isRtspRunning = MutableStateFlow(false)
    override val isRtspRunning: StateFlow<Boolean> = _isRtspRunning

    /**
     * The RTSP output's active mirror — written by the output's
     * [RtspOutput.onActiveChanged] at each [RtspOutput.isActive] flip. Distinct
     * from [isRtspRunning] (which mirrors a serving `server != null`): the
     * derived [isStreaming] reads `isActive`, the exact bit [isLiveStreaming]
     * probes. A bind failure clears the output's active bit in the same
     * failed start, so both mirrors drop together — a dead RTSP output is
     * never advertised as streaming.
     */
    private val _isRtspActive = MutableStateFlow(false)

    // The push outputs' flow mirrors are the deep PushOutput modules' own
    // (statusState/activeState/enabledState, exposed through the thin
    // transports); these delegates keep the manager's public names and types
    // on the very same StateFlow instances — the MicArbiter precedent above.
    // The active mirrors retire with the old adapter: PushLiveOutput's
    // activeState is the deep module's, one of the five inputs the derived
    // [isStreaming] combines.
    val isRtmpEnabled: StateFlow<Boolean> get() = rtmpOutput.enabledState

    /** The RTMP push output's lifecycle state — idle/connecting/connected/error(+message). */
    val rtmpStatus: StateFlow<RtmpStatus> get() = rtmpOutput.statusState

    val isWhipEnabled: StateFlow<Boolean> get() = whipOutput.enabledState

    /** The WHIP push output's lifecycle state — idle/connecting/connected/error(+message). */
    val whipStatus: StateFlow<WhipStatus> get() = whipOutput.statusState

    val isSrtEnabled: StateFlow<Boolean> get() = srtOutput.enabledState

    /** The SRT push output's lifecycle state — idle/connecting/connected/error(+message). */
    val srtStatus: StateFlow<SrtStatus> get() = srtOutput.statusState

    // ── The output set: the five outputs as one inventory ──
    // Thin LiveOutput adapters over the existing lifecycle methods — the web
    // adapter over start/stopWebStreaming (server coupling inside), the RTSP
    // adapter over start/stopRtspStreaming (its hub.refresh ordering inside),
    // and one [PushLiveOutput] per push output over its deep module.
    // Declared here, after every active
    // mirror the set combines, so the eager any-live flow reads initialized
    // flows; the adapters themselves only run post-construction.

    /** The web output: the enabled atomic + transport forward, the active atomic, and the server-backed start/stop. */
    private inner class WebLiveOutput : LiveOutput {
        override val id: OutputId = OutputId.WEB
        override val activeState: StateFlow<Boolean> = _isWebStreamingActive

        override fun isEnabled(): Boolean = webStreamingEnabled.get()

        override fun setEnabled(on: Boolean): Boolean {
            val changed = webStreamingEnabled.getAndSet(on) != on
            if (!changed) return false
            _isWebEnabled.value = on
            webTransport.setWebStreamingEnabled(on)
            return true
        }

        override fun isActive(): Boolean = webStreamingActive.get()

        override fun start(): Boolean = startWebStreaming()

        override fun stop() = stopWebStreaming()

        override fun connectedCount(): Int = try {
            // The serving instance owns the clients: the started one when
            // live, else the intended one (the module's serving pair).
            webTransport.liveClientCount()
        } catch (_: Exception) {
            _clientCount.value
        }
    }

    /** The RTSP output: the deep module's flags, the manager's hub-refreshing start/stop around it. */
    private inner class RtspLiveOutput : LiveOutput {
        override val id: OutputId = OutputId.RTSP
        override val activeState: StateFlow<Boolean> = _isRtspActive

        override fun isEnabled(): Boolean = rtspOutput.isEnabled()

        override fun setEnabled(on: Boolean): Boolean {
            val changed = rtspOutput.setEnabled(on)
            if (changed) _isRtspEnabled.value = on
            return changed
        }

        override fun isActive(): Boolean = rtspOutput.isActive()

        override fun start(): Boolean = startRtspStreaming()

        override fun stop() = stopRtspStreaming()

        override fun connectedCount(): Int = getRtspClientCount()
    }

    private val webLiveOutput = WebLiveOutput()
    private val rtspLiveOutput = RtspLiveOutput()
    private val rtmpLiveOutput = PushLiveOutput(OutputId.RTMP, rtmpOutput.core)
    private val whipLiveOutput = PushLiveOutput(OutputId.WHIP, whipOutput.core)
    private val srtLiveOutput = PushLiveOutput(OutputId.SRT, srtOutput.core)

    /**
     * The five-output inventory and its lifecycle fan-outs — see [OutputSet]
     * for the gate matrix. Registration: WEB is decisive (its failure has
     * always answered a fresh start `false` before any other output ran);
     * WEB/RTSP/RTMP resume on enable, SRT/WHIP deliberately do not (their
     * setters only ever stopped — preserved asymmetry, see CONTEXT.md);
     * RTMP's any-live resume additionally requires its configured URL,
     * supplied as a provider lambda since the set does not own the retained
     * push config. List order is the historical start/stop order (WHIP
     * before SRT, as the hand-rolled fan-outs ran them).
     */
    private val outputSet: OutputSet = OutputSet(
        outputs = listOf(webLiveOutput, rtspLiveOutput, rtmpLiveOutput, whipLiveOutput, srtLiveOutput),
        decisive = setOf(OutputId.WEB),
        resumeOnEnable = setOf(OutputId.WEB, OutputId.RTSP, OutputId.RTMP),
        resumeGateExtra = mapOf(OutputId.RTMP to { rtmpOutput.configuredUrl().isNotBlank() }),
        scope = monitorScope,
    )

    /**
     * The derived any-output-live state — the exact predicate
     * [isLiveStreaming] computes synchronously, as a flow, combined by the
     * [OutputSet] from the same active mirrors this class exposes. See
     * [OutputSet.anyLive].
     */
    val isStreaming: StateFlow<Boolean> = outputSet.anyLive

    /**
     * The OutputSet's per-output liveness inventory (see
     * [OutputSet.activeStates]) — the one flow callers read for *which*
     * outputs are live. A push output's transport status alone cannot name
     * this (see [PushOutput.phase]): refused starts publish `Error` while
     * inactive, reconnecting ones while active.
     */
    val outputActiveStates: StateFlow<Map<OutputId, Boolean>> = outputSet.activeStates

    init {
        // The deferred-port landing is owned by this observation, not by stop-path
        // call sites: every running→stopped transition (including quiet disable-stops
        // that early-return past the manager's stop methods) lands the port by
        // construction. Runs on monitorScope, outside every output lock; the
        // fire-time isLiveStreaming() re-check inside maybeApplyDeferredPort guards
        // restart gaps, and update() on a stopped transport only retains the port.
        monitorScope.launch {
            isStreaming.collect { live -> if (!live) maybeApplyDeferredPort() }
        }
    }

    val droppedFrames: StateFlow<Int> = framePipeline.droppedFrames

    override val processedFrames: StateFlow<Int> = framePipeline.processedFrames

    val adaptiveBitrateState: StateFlow<AdaptiveBitrateController.AdaptiveState> = adaptiveBitrateController.state

    fun getNetworkStatsSnapshot(): NetworkQualityMonitor.NetworkStatsSnapshot = networkQualityMonitor.getStatsSnapshot()

    /**
     * True while the RTSP output is live with its audio track wanted (toggle
     * on, mic not claimed by recording) — the RTSP half of the
     * foreground-service microphone verdict. The web half is
     * [isAudioStreaming]; either one capturing means the service must carry
     * the MICROPHONE type.
     */
    fun isRtspAudioActive(): Boolean = outputSet.isActive(OutputId.RTSP) && rtspOutput.isAudioWanted()

    /** RTSP health for the watchdog — playing clients + encoder counters. */
    override fun getRtspHealth(): RtspHealth = rtspOutput.healthSnapshot()

    fun getRtspClientCount(): Int = getRtspHealth().playingClients

    internal fun subStreamState(): String = encodedHub.subStreamState().wireName

    fun isRtspServerHealthy(): Boolean = if (rtspOutput.isActive()) getRtspHealth().healthy else true

    /** Connect bundle for the native sheet + Web API: every URL a viewer can type or scan. */
    fun getConnectInfo(): ConnectInfo {
        // The five output lanes' roster counts read by id from the OutputSet;
        // the WHEP/WS/HLS adjuncts are not outputs and stay local.
        return ConnectInfo(
            httpUrl = buildVideoUrl(),
            audioUrl = micArbiter.audioStreamUrl.value.ifBlank { buildAudioUrl() },
            hlsUrl = "${webTransport.scheme()}://${NetworkUtils.formatHostForUrl(webAdvertisedHost())}:${webTransport.port()}/hls/playlist.m3u8",
            tsUrl = "${webTransport.scheme()}://${NetworkUtils.formatHostForUrl(webAdvertisedHost())}:${webTransport.port()}/stream.ts",
            rtspUrl = rtspOutput.url().ifBlank {
                val host = NetworkUtils.formatHostForUrl(rtspOutput.advertisedHost())
                // The web identity and the RTSP identity share TlsCertManager,
                // but a factory failure at RTSP start keeps the listener plain:
                // advertise rtsps only when that factory can actually be built.
                val scheme = if (rtspTlsActive && rtspTlsFactory() != null) "rtsps" else "rtsp"
                "$scheme://$host:${rtspOutput.port()}/${RtspUriPolicy.DEFAULT_STREAM_PATH}"
            },
            httpClients = outputSet.connectedCount(OutputId.WEB),
            rtspClients = outputSet.connectedCount(OutputId.RTSP),
            whepClients = whepClientCount(),
            wsVideoClients = wsVideoClientCount(),
            hlsClients = hlsClientCount(),
            tsClients = webTransport.tsStreamClientCount(),
            mjpegClients = webTransport.clientCount(),
            rtmpClients = outputSet.connectedCount(OutputId.RTMP),
            whipClients = outputSet.connectedCount(OutputId.WHIP),
            srtClients = outputSet.connectedCount(OutputId.SRT),
        )
    }

    fun getHttpClientIds(): List<String> = try {
        webTransport.liveHttpClientIds()
    } catch (_: Exception) {
        emptyList()
    }

    /** The merged HTTP viewers' addresses by id (MJPEG + muxed-TS; issue #41); empty while the server cannot answer. */
    fun getHttpClientAddresses(): Map<String, String> = try {
        webTransport.liveHttpClientAddresses()
    } catch (_: Exception) {
        emptyMap()
    }

    // ── Detection events: each detector hands its event to its typed listener ──
    private val motionDetector = com.raulshma.lenscast.capture.MotionDetector(
        onMotion = { delta, zones, facts -> motionListener?.invoke(delta, zones, facts) },
    )
    private val soundDetector = com.raulshma.lenscast.capture.SoundDetector(
        listener = { rms -> soundListener?.invoke(rms) },
    )
    @Volatile private var motionListener: ((delta: Double, zones: List<String>, facts: MotionEpisodeFacts) -> Unit)? = null
    @Volatile private var soundListener: ((rmsPercent: Double) -> Unit)? = null

    /**
     * The newest camera frame, retained as the ML object-detection gate's
     * analysis input. No copy is made here: the frame path allocates a fresh
     * NV21 array per frame and never writes it again, so the retained
     * reference is as good on the gate's own threads as on the frame path.
     * The gate copies it before the inference executor — on the
     * motion-verdict call stack for an episode's first frame
     * ([pushFrame] → detector → listener → coordinator), from the gate's
     * timer threads for its second frame and its re-check, where it is at
     * most one frame old while the camera runs.
     */
    @Volatile private var latestAnalysisFrame: com.raulshma.lenscast.capture.ml.AnalysisFrame? = null

    /** The frame the ML gate classifies. */
    fun latestAnalysisFrame(): com.raulshma.lenscast.capture.ml.AnalysisFrame? = latestAnalysisFrame

    /** Whether a motion episode is open and still being sampled — the ML gate's condition for a re-check. */
    fun motionEpisodeActive(): Boolean = motionDetector.episodeActive

    /** The detector's latest sample — what the live overlay draws; null until the camera has fed one frame. */
    fun latestMotionSample(): MotionSampleView? = motionDetector.latestSample()

    /** How long ago the detector's latest sample landed; null until the first one. */
    fun motionSampleAgeMs(): Long? = motionDetector.sampleAgeMs()

    /** Samples so far that re-seeded the detector's backgrounds: the detection stats read it. */
    fun motionRebaseCount(): Long = motionDetector.rebaseCount()

    /** Application context for app-scoped collaborators resolved through the manager. */
    fun appContext(): android.content.Context = context.applicationContext

    // Continuous NVR-style loop recording: supplied by the graph (constructed
    // lazily there, over the store plus the RecordingController) and started
    // at manager construction — the app-lifetime composition point — because
    // the composition root's wiring is fixed; everything the loop decides
    // lives in [com.raulshma.lenscast.capture.model.ContinuousRecordingPolicy].
    init {
        audioStreamingManager.setChunkListener { pcm16 -> soundDetector.feed(pcm16) }
        // WebRTC echo suppression (issue #48): the shared capture's
        // talkback gate propagates to the independent WHIP/WHEP mic
        // captures for exactly the hold's lifetime (plus the release
        // tail), and restores when the gate opens. Newly created WebRTC
        // environments read the retained verdict at build time.
        audioStreamingManager.talkbackMuteListener = { muted ->
            whipOutput.setMicrophoneMuted(muted)
            whepServer.setMicrophoneMuted(muted)
        }
        graph.continuousRecording.start()
    }

    fun setMotionDetectionEnabled(on: Boolean) {
        motionDetector.enabled = on
        _motionDetectionArmed.value = on
    }

    /** Updates pre-event ring-buffer arming state and refreshes the encode/mic pipelines. */
    fun setPreRecordingConfig(
        motionEnabled: Boolean,
        motionRecordingEnabled: Boolean,
        preRollSeconds: Int,
        recordingAudioEnabled: Boolean,
        armScheduleEnabled: Boolean,
        armStartMinute: Int,
        armEndMinute: Int,
        armDaysMask: Int,
    ) {
        micArbiter.update {
            preRecMotionEnabled = motionEnabled
            preRecMotionRecordingEnabled = motionRecordingEnabled
            preRecSeconds = preRollSeconds.coerceIn(
                StreamDefaults.MOTION_PRE_ROLL_MIN_SECONDS,
                StreamDefaults.MOTION_PRE_ROLL_MAX_SECONDS,
            )
            preRecAudioEnabled = recordingAudioEnabled
            preRecScheduleEnabled = armScheduleEnabled
            preRecStartMinute = armStartMinute
            preRecEndMinute = armEndMinute
            preRecDaysMask = armDaysMask
            encodedHub.preRollBuffer.configure(preRecSeconds, isPreRecordingArmedNow())
        }
    }

    /** Notifies the motion detector that the underlying Camera2 session was unbound/rebound. */
    fun onCameraRebind() {
        motionDetector.onCameraRebind()
    }

    fun setMotionSensitivity(sensitivity01: Float) {
        motionDetector.sensitivity = sensitivity01
    }

    fun setMotionZones(zones: List<com.raulshma.lenscast.camera.model.MotionZone>) {
        motionDetector.zones = zones.filter { it.enabled }.map {
            com.raulshma.lenscast.camera.model.MotionZone.normalized(it)
        }
    }

    /**
     * Installs the motion capture route's tap on the detector's sampled
     * frames (composition-root wiring, like the listener seams); null removes
     * it. The sink runs on the frame thread over live buffers.
     */
    fun setMotionCaptureSink(sink: ((com.raulshma.lenscast.capture.motion.MotionCaptureFrame) -> Unit)?) {
        motionDetector.captureSink = sink
    }

    fun setAudioDeviceId(id: String) {
        audioStreamingManager.setPreferredDeviceId(id)
    }

    fun audioInputDevices(): List<Pair<Int, String>> = audioStreamingManager.inputDevices()

    fun setSoundDetection(
        enabled: Boolean,
        thresholdPercent: Int,
        adaptiveNoiseFloor: Boolean = soundDetector.adaptiveNoiseFloor,
    ) {
        // An armed detector is itself a mic consumer: the arbiter's
        // before/after direction protocol starts (or stops) the headless
        // capture it needs — the rise refreshes the capture before the hub,
        // the fall refreshes the hub before the capture stops. Forced: this
        // site refreshed unconditionally pre-extraction, so even a
        // threshold-only write restarts a wedged capture.
        micArbiter.update(forceRefresh = true) {
            soundDetector.enabled = enabled
            soundDetector.thresholdPercent = thresholdPercent
            soundDetector.adaptiveNoiseFloor = adaptiveNoiseFloor
        }
    }

    /** The persisted sound-event cooldown, in seconds (the store clamps). */
    fun setSoundCooldownSeconds(seconds: Int) {
        soundDetector.cooldownMs = seconds * 1_000L
    }

    /**
     * Installs the YAMNet classifier's tap on the sound detector's PCM feed
     * (composition-root wiring, like the listener seams below); the detector
     * owns the fail-open contract — the tap sees the same chunks, before the
     * RMS gate, and can never affect or throw onto the audio path.
     */
    fun setSoundClassificationTap(tap: ((pcm16: ByteArray) -> Unit)?) {
        soundDetector.audioTap = tap
    }

    /** The live mic-capture rate the PCM chunks carry (the classifier resamples from it). */
    fun audioCaptureSampleRateHz(): Int = try {
        audioStreamingManager.getSampleRateHz()
    } catch (_: Exception) {
        com.raulshma.lenscast.core.StreamDefaults.AUDIO_SAMPLE_RATE_HZ
    }

    /** The live mic-capture channel count the PCM chunks carry. */
    fun audioCaptureChannelCount(): Int = try {
        audioStreamingManager.getChannelCount()
    } catch (_: Exception) {
        1
    }

    /** The detector seams; wired once at the composition root. */
    fun setMotionListener(listener: ((delta: Double, zones: List<String>, facts: MotionEpisodeFacts) -> Unit)?) {
        motionListener = listener
    }

    fun setSoundListener(listener: ((rmsPercent: Double) -> Unit)?) {
        soundListener = listener
    }

    /** The shared siren for the web toggle and detection automation — one audio owner. */
    fun sirenController(): SirenPlayer = sirenPlayer

    /**
     * The detection-event snapshot source: the retained camera frame,
     * privacy-stamped with the current settings and encoded on demand. Null
     * before the first camera frame.
     */
    fun latestSnapshotJpeg(): ByteArray? =
        snapshotFrameStore.encodeJpeg(
            com.raulshma.lenscast.core.StreamDefaults.SNAPSHOT_JPEG_QUALITY,
            snapshotOverlayCompositor,
            System.currentTimeMillis(),
        )

    /** Latest rendered M-JPEG frame for detection-event snapshots; null before the first frame. */
    fun latestWebFrame(): ByteArray? = latestWebJpeg

    /** True kick: closes the MJPEG stream so the socket drops. */
    fun kickHttpClient(clientId: String): Boolean = try {
        webTransport.kickHttpClient(clientId)
    } catch (_: Exception) {
        false
    }

    data class ConnectInfo(
        val httpUrl: String,
        val audioUrl: String,
        val hlsUrl: String,
        val rtspUrl: String,
        val httpClients: Int,
        val rtspClients: Int,
        /** Preview/push lane counts for the native sheets (issue #38); 0 defaults keep fakes terse. */
        val whepClients: Int = 0,
        val wsVideoClients: Int = 0,
        val hlsClients: Int = 0,
        val rtmpClients: Int = 0,
        val whipClients: Int = 0,
        val srtClients: Int = 0,
        /** Live `/stream.ts` viewers (the sheet's TS row count); 0 on fakes. */
        val tsClients: Int = 0,
        /**
         * Live MJPEG (`/stream`) viewers for the sheet's MJPEG row. The
         * [httpClients] WEB-lane count above stays the merged HTTP count
         * the roster/status surfaces report, so the sheet reads its two
         * HTTP rows from their own pumps instead.
         */
        val mjpegClients: Int = 0,
        /** Muxed MPEG-TS live URL (`/stream.ts`): video+AAC in one HTTP stream; empty on fakes. */
        val tsUrl: String = "",
    )

    /** True when thermal CRITICAL asks the frame path to pause encoding. */
    fun isThermallyPaused(): Boolean = thermalMonitor.throttlingResult.value.shouldPause

    /** Per-client measured throughput/fps read seam for Web API handlers. */
    fun getFramesPerSecond(clientId: String): Double = networkQualityMonitor.getFramesPerSecond(clientId)

    override fun isLiveStreaming(): Boolean = outputSet.isAnyLive()

    /** True while a Stream Toggle kind (web or RTSP) is live — the QS tile's toggle truth (a push-only session is not toggle-live). */
    fun isToggleStreaming(): Boolean = outputSet.isToggleLive()

    fun isWebStreamActive(): Boolean = outputSet.isActive(OutputId.WEB)

    /**
     * The one writer of the web-active mirror: folds [webStreamingActive] —
     * the hot-path truth the frame fan-out reads lock-free — into
     * [_isWebStreamingActive], the observable side of the same fact. Called
     * exactly where the atomic actually moves (a web start's success or
     * failure, a web stop); the other former call sites of the old
     * hand-written mirror (RTSP and push transitions) never changed the web
     * value, so the StateFlow's conflation made their writes no-ops and they
     * are simply gone. The any-output-live flow needs no hand write at all —
     * [isStreaming] derives from the mirrors in the [OutputSet].
     */
    private fun publishWebActiveMirror() {
        _isWebStreamingActive.value = webStreamingActive.get()
    }

    /**
     * The persisted web port. Refused while any output is live-streaming —
     * the request then defers into [deferredPort] and lands through
     * [applyPort] the moment the last output goes dark: the aggregate-live
     * observation beside [isStreaming] owns the landing
     * ([maybeApplyDeferredPort]), not the stop-path call sites, so a port
     * typed mid-stream no longer dies with the refusal while the disk
     * already holds it (issue #20's sharp edge).
     * Otherwise lands through [WebTransport.update]'s replace cycle — the
     * transport swaps listeners even while it is merely serving (not
     * streaming). The advertised stream/audio URLs are rebuilt from the new
     * scheme either way, exactly where the old recreate lambda ran them.
     */
    fun setPort(port: Int) {
        if (isLiveStreaming()) {
            deferredPort = port
            Log.w(TAG, "Cannot change port while streaming — deferred until streams stop")
            return
        }
        deferredPort = null
        applyPort(port)
    }

    /** A [setPort] refusal parked until the stop paths get a clean window. */
    @Volatile private var deferredPort: Int? = null

    /** The port apply [setPort] refuses while streaming — the transport swap itself. */
    private fun applyPort(port: Int) {
        val outcome = webTransport.update(port = port, resolveTls = ::webTlsFactory)
        if (outcome == ReplaceOutcome.UNCHANGED) return
        _streamUrl.value = buildVideoUrl()
        micArbiter.refreshAudioStreamUrl()
        if (outcome == ReplaceOutcome.START_FAILED) {
            noteWebServerStartFailed(webTransport.bindHost(), port)
            Log.e(TAG, "Failed to restart streaming server on new port $port")
        }
        Log.d(TAG, "Streaming port set to $port")
    }

    /**
     * The persisted web bind address (issue #44), resolved through
     * [ServerBindPolicy] against the addresses interfaces currently hold.
     * Like [setPort] it is refused while any output is live-streaming and
     * defers into [deferredBindAddress], landing through [applyBindAddress]
     * the moment the last output goes dark — a bind change rebuilds the
     * listener exactly like a port change, SSE dashboards included. Unlike
     * a port, an unavailable custom address is knowable *before* the swap:
     * the resolution verdict is recorded in [webServerError] either way,
     * but the swap still runs (the disk truth lands in the transport's
     * retained config and the bind fails closed, mirroring the port's
     * START_FAILED semantics) — an address that comes up later (Tailscale
     * connecting after boot) then serves on the next start with no
     * settings round-trip, instead of the runtime silently diverging
     * from the persisted setting.
     */
    fun setBindAddress(address: String) {
        if (isLiveStreaming()) {
            deferredBindAddress = address
            Log.w(TAG, "Cannot change bind address while streaming — deferred until streams stop")
            return
        }
        deferredBindAddress = null
        applyBindAddress(address)
    }

    /** A [setBindAddress] refusal parked until the stop paths get a clean window. */
    @Volatile private var deferredBindAddress: String? = null

    /** The bind apply [setBindAddress] refuses while streaming — resolution plus the transport swap. */
    private fun applyBindAddress(address: String) {
        val resolution = resolveBindSetting(address)
        when (resolution) {
            is ServerBindPolicy.Resolution.Ready -> _webServerError.value = null
            is ServerBindPolicy.Resolution.Unavailable -> {
                _webServerError.value =
                    "Bind address ${resolution.requested} is not assigned to any interface on this device"
                Log.e(TAG, "Web bind address ${resolution.requested} is not assigned to any interface; server will fail to start")
            }
            is ServerBindPolicy.Resolution.Invalid -> {
                _webServerError.value = "Bind address '${resolution.raw}' is not a valid IP address"
                Log.e(TAG, "Web bind address '${resolution.raw}' is not a valid IP address; server will fail to start")
            }
        }
        val outcome = webTransport.update(bindHost = resolution.bindHost, resolveTls = ::webTlsFactory)
        if (outcome == ReplaceOutcome.UNCHANGED) return
        _streamUrl.value = buildVideoUrl()
        micArbiter.refreshAudioStreamUrl()
        syncMdnsRegistration()
        if (outcome == ReplaceOutcome.START_FAILED) {
            noteWebServerStartFailed(resolution.bindHost, webTransport.port())
            Log.e(TAG, "Failed to restart streaming server on bind ${resolution.bindHost}")
        }
        Log.d(TAG, "Web bind address set to ${resolution.bindHost} (setting '$address'); restart=${outcome.restartLabel()}")
    }

    /**
     * The one bind-resolution read: the setting against every address an up
     * interface holds (loopback included — the policy's assignment set).
     */
    private fun resolveBindSetting(setting: String): ServerBindPolicy.Resolution =
        ServerBindPolicy.resolve(setting, assignedBindAddresses())

    private fun assignedBindAddresses(): Set<String> =
        runCatching { NetworkUtils.getAllLocalIpAddressesIncludingLoopback() }
            .getOrDefault(emptyList())
            .toSet()

    /** Records a web transport start failure on the settings-visible error surface. */
    private fun noteWebServerStartFailed(host: String, port: Int) {
        _webServerError.value = "Web server failed to start on $host:$port"
    }

    /**
     * Fired by the aggregate-live observation on every running→stopped
     * transition: when the last live output is gone, a port deferred by a
     * mid-stream [setPort] lands here, and a bind deferred by a mid-stream
     * [setBindAddress] right behind it. The fire-time [isLiveStreaming]
     * re-check skips a landing that raced a restart. Latest request wins —
     * the deferral always holds what the disk already saved.
     */
    private fun maybeApplyDeferredPort() {
        if (isLiveStreaming()) return
        val port = deferredPort
        deferredPort = null
        if (port != null) applyPort(port)
        val bind = deferredBindAddress
        deferredBindAddress = null
        if (bind != null) applyBindAddress(bind)
    }

    fun setAdaptiveBitrateEnabled(enabled: Boolean) {
        adaptiveBitrateController.setEnabled(enabled)
        Log.d(TAG, "Adaptive bitrate ${if (enabled) "enabled" else "disabled"}")
    }

    // ── Adaptive encoded-video bitrate ──
    // The MJPEG adaptive ladder's twin for the encoded sinks: measured
    // encoded-sink throughput (the monitor's encoded lane) + thermal scale
    // the CONFIGURED bitrate down and back up, through the pure
    // [EncodedBitratePolicy], applied live via the hub's setVideoBitrate
    // hot-swap. Opt-in (default off, matching the MJPEG adaptive toggle);
    // a short poll re-evaluates while the encoded pipeline runs.

    private val encodedAdaptiveEnabled = AtomicBoolean(false)
    private var encodedAdaptiveMonitorJob: Job? = null

    // Adapt and restore against the same retained tier advertised by RTSP,
    // including when only HTTP viewers are using the encoder.
    private val configuredVideoBitrate: Int get() = rtspOutput.configuredVideoBitrate

    /** The persisted encoded-adaptive toggle (Settings Applier). */
    fun setEncodedAdaptiveBitrateEnabled(enabled: Boolean) {
        val changed = encodedAdaptiveEnabled.getAndSet(enabled) != enabled
        if (changed) {
            Log.d(TAG, "Encoded adaptive bitrate ${if (enabled) "enabled" else "disabled"}")
        }
        if (enabled) {
            startEncodedAdaptiveMonitor()
        } else {
            encodedAdaptiveMonitorJob?.cancel()
        }
        if (!enabled) {
            restoreConfiguredVideoBitrate()
        } else {
            evaluateEncodedBitrate()
        }
    }

    fun isEncodedAdaptiveBitrateEnabled(): Boolean = encodedAdaptiveEnabled.get()

    private fun startEncodedAdaptiveMonitor() {
        if (encodedAdaptiveMonitorJob?.isActive == true) return
        encodedAdaptiveMonitorJob = monitorScope.launch {
            while (isActive) {
                delay(ENCODED_ADAPTIVE_INTERVAL_MS)
                evaluateEncodedBitrate()
            }
        }
    }

    /** One evaluation: policy verdict in, live encoder hot-swap out. */
    private fun evaluateEncodedBitrate() {
        if (!encodedHub.isRunning()) return
        val target = EncodedBitratePolicy.targetBitrate(
            enabled = encodedAdaptiveEnabled.get(),
            level = networkQualityMonitor.getEncodedQualityLevel(),
            thermal = thermalMonitor.thermalState.value,
            configuredBitrate = configuredVideoBitrate,
            currentBitrate = encodedHub.currentVideoBitrate(),
        )
        if (target != null) {
            encodedHub.setVideoBitrate(target)
            Log.d(
                TAG,
                "Encoded adaptive bitrate → $target bps " +
                    "(level=${networkQualityMonitor.getEncodedQualityLevel()}, " +
                    "thermal=${thermalMonitor.thermalState.value})",
            )
        }
    }

    private fun restoreConfiguredVideoBitrate() {
        if (encodedHub.currentVideoBitrate() != configuredVideoBitrate) {
            encodedHub.setVideoBitrate(configuredVideoBitrate)
            Log.d(TAG, "Encoded bitrate restored to configured $configuredVideoBitrate bps")
        }
    }

    // ── RTSP sub-stream (NVR detect role) ──

    /**
     * The opt-in low-res sub-stream: lands the toggle on the hub (a refresh
     * starts/stops its H.264 encoder) and — while the RTSP output is live —
     * /sub immediately serves or answers 404.
     */
    fun setRtspSubStreamEnabled(enabled: Boolean) {
        if (encodedHub.isSubStreamEnabled() == enabled) return
        encodedHub.setSubStreamEnabled(enabled)
        encodedHub.refresh()
        Log.d(TAG, "RTSP sub-stream ${if (enabled) "enabled" else "disabled"}")
    }

    /** The connected RTSP sessions for the clients list. */
    fun getRtspClients(): List<RtspClientDescriptor> = rtspOutput.clientSnapshot()

    /** True kick of one RTSP session by id (the MJPEG kick's RTSP twin). */
    fun kickRtspClient(clientId: String): Boolean = rtspOutput.kickClient(clientId)

    /** The HLS DVR window, in segments (0 = sliding live window). */
    fun setHlsDvrSegments(segments: Int) {
        HlsManager.setDvrSegments(segments)
    }

    /**
     * True when the web transport ends up serving — starts it when stopped,
     * a no-op true when already running (the module serializes with the
     * replace cycle under its own lock). A blank advertised stream URL is
     * rebuilt on the true answer, so late callers see the current scheme.
     */
    fun ensureServerRunning(): Boolean {
        val running = webTransport.ensureRunning()
        if (running) {
            // A no-op true on an already-serving transport reaches no
            // onReady, so the error surface clears here too.
            _webServerError.value = null
            if (_streamUrl.value.isBlank()) {
                _streamUrl.value = buildVideoUrl()
            }
        } else {
            noteWebServerStartFailed(webTransport.bindHost(), webTransport.port())
        }
        return running
    }

    /**
     * Every LAN address, best effort — the TLS identity covers all of them,
     * falling back to the single local one. Loopback always rides along
     * (issue #44): under a loopback bind the serving address is
     * 127.0.0.1/::1, and a certificate without those SANs mismatches even
     * the on-device proxy hop.
     */
    private fun localIpsSafe(): List<String> {
        val locals = runCatching { NetworkUtils.getAllLocalIpAddresses() }
            .getOrDefault(listOfNotNull(NetworkUtils.getLocalIpAddress()))
        return (listOf("127.0.0.1", "::1") + locals).distinct()
    }

    /**
     * Starts every enabled output through the [OutputSet] ladder — web first
     * and decisive: a web failure answers `false` before any other output
     * starts, while every other output's failure is absorbed exactly as the
     * hand-rolled ladder absorbed it.
     */
    fun startStreaming(): Boolean {
        if (!outputSet.anyEnabled()) {
            Log.w(TAG, "Cannot start streaming: every output is disabled")
            return false
        }
        val started = outputSet.startAllEnabled()
        if (started) {
            Log.d(TAG, "Streaming started at ${_streamUrl.value}")
        }
        return started
    }

    /** Stops every output, then the transport itself (and its mDNS advert) — the pause/stop distinction lives here. */
    fun stopStreaming() {
        outputSet.stopAll()
        webTransport.stop()
        unregisterMdnsService()
        Log.d(TAG, "Streaming stopped")
    }

    /** Viewer mode has no need for an idle camera listener. Leave live outputs alone. */
    internal fun stopIdleViewerServer() {
        if (isLiveStreaming() || !webTransport.isRunning()) return
        webTransport.stop()
        unregisterMdnsService()
    }

    /** Stops every output but keeps the server running (recovery's pause leg). */
    fun pauseStreaming() {
        outputSet.pauseAll()
        Log.d(TAG, "Live streaming paused (server still running)")
    }

    /**
     * The recovery snapshot: the exact live bits [isLiveStreaming] probes
     * (isActive, never the serving-socket mirror or stored intent), taken
     * before a recovery tier stops the outputs. Opaque to the session —
     * symmetric with what pause/stopStreaming stop.
     */
    fun snapshotLiveOutputs(): LiveOutputSnapshot = outputSet.snapshot()

    /**
     * Restart exactly the outputs [snapshotLiveOutputs] saw live that are
     * dark now, through the same gated starts [startStreaming] uses: an
     * output disabled during the disturbance stays disabled (each start
     * gates on enabled) and one already back up is a no-op, so this composes
     * with HARD's startStreaming without double-starts.
     */
    fun restoreLiveOutputs(snapshot: LiveOutputSnapshot) = outputSet.restore(snapshot)

    // ── the push outputs by id: the resume paths' seams ──

    /**
     * Starts one push output (RTMP, WHIP, SRT) by id through its own start —
     * the seam the resume paths' push ladder runs, so a caller that names
     * outputs by [OutputId] never re-assembles the three by hand. False for
     * any other id: web and RTSP start through their own ladders.
     */
    fun startPushOutput(id: OutputId): Boolean =
        id in OutputId.PUSH && outputSet.start(id)

    /** Stops one push output by id — the same seam's rollback half; a no-op for any other id. */
    fun stopPushOutput(id: OutputId) {
        if (id in OutputId.PUSH) outputSet.stop(id)
    }

    /**
     * The push outputs live right now, in [OutputId.PUSH] order — the
     * soft-restart ladder's re-arm record (issue #41): taken before the
     * ladder's stop step darkens them, because an enabled push is only armed
     * and nothing else in-process says one was live.
     */
    fun livePushOutputs(): Set<OutputId> = OutputId.PUSH.filter { outputSet.isActive(it) }.toSet()

    fun startWebStreaming(): Boolean {
        if (!webStreamingEnabled.get()) {
            Log.w(TAG, "Cannot start web streaming: web streaming is disabled")
            return false
        }
        // The suspend ledger is the OutputSet's now: a suspended output is a
        // disabled one, so this gated start (enabled already checked above)
        // never has an entry to retire — the enable that let us in consumed it.
        if (webStreamingActive.getAndSet(true)) return true

        if (!ensureServerRunning()) {
            webStreamingActive.set(false)
            publishWebActiveMirror()
            return false
        }

        HlsManager.setEnabled(true)

        micArbiter.refresh()
        // The capture settle lands first, then the hub taps it for the AAC
        // track — the hub's start runs the policy verdict immediately, so
        // HLS/WS video have an encoded source before the first client asks.
        encodedHub.refresh()

        publishWebActiveMirror()
        Log.d(TAG, "Web streaming started at ${_streamUrl.value}")
        return true
    }

    fun stopWebStreaming() {
        if (!webStreamingActive.getAndSet(false)) return
        HlsManager.setEnabled(false)
        encodedHub.refresh()
        // Sound detection keeps the capture up after the stream stops; the
        // refresh drops it only when nothing needs the mic any more.
        micArbiter.refresh()
        _streamUrl.value = ""
        _clientCount.value = 0
        lastReportedClientCount = -1
        publishWebActiveMirror()
        Log.d(TAG, "Web streaming stopped")
    }

    /**
     * True only when the RTSP output is actually serving after the call — a
     * refused bind (occupied port) is a false start the Stream Toggle turns
     * into the typed start failure, never a success nothing backs.
     */
    fun startRtspStreaming(): Boolean {
        if (!rtspOutput.isEnabled()) {
            Log.w(TAG, "Cannot start RTSP streaming: RTSP is disabled")
            return false
        }
        // The OutputSet owns the suspend ledger (see startWebStreaming).
        if (rtspOutput.isActive()) return true
        val started = rtspOutput.start()
        encodedHub.refresh()
        if (started) {
            Log.d(TAG, "RTSP streaming started")
        } else {
            Log.w(TAG, "RTSP streaming failed to start: the server did not bind port ${rtspOutput.port()}")
        }
        return started
    }

    fun stopRtspStreaming() {
        if (!rtspOutput.isActive()) return
        rtspOutput.stop()
        encodedHub.refresh()
        Log.d(TAG, "RTSP streaming stopped")
    }

    // ── RTMP push output: the RtspOutput twins with an async connect ──

    /**
     * Starts the RTMP push output. The validation ladder (enabled gate, URL
     * parse, H.264 codec) runs synchronously in the output and a refusal
     * lands on [rtmpStatus] as an Error with the readable message; the
     * connect itself is asynchronous (Connecting → Connected, auto-reconnect
     * with capped backoff while active). False means refused — read
     * [rtmpStatus] for the reason. Either verdict settles the epilogue
     * ([encodedHub.refresh]) inside the output's own start — the ordering the
     * pre-collapse scaffolding ran by hand.
     */
    fun startRtmpStreaming(): Boolean = outputSet.start(OutputId.RTMP)

    fun stopRtmpStreaming() = outputSet.stop(OutputId.RTMP)

    /** True while the RTMP output is live with the stream-audio toggle on — the mic verdict's RTMP half. */
    fun isRtmpAudioActive(): Boolean =
        outputSet.isActive(OutputId.RTMP) && micArbiter.streamAudioEnabled &&
            !micArbiter.recordingAudioCaptureActive

    /** The RTMP enable gate — the [OutputSet] matrix (suspend-resume, plus the any-live + configured-URL branch). */
    fun setRtmpEnabled(enabled: Boolean) = outputSet.setEnabled(OutputId.RTMP, enabled)

    /**
     * The push URL from settings: lands in the output's retained value (so
     * the next start picks them up), and a live output restarts on it through
     * the output's own URL-change path.
     */
    fun setRtmpUrl(url: String) {
        rtmpOutput.setUrl(url)
    }

    /**
     * True while the RTMP push output is live — from a passing start until
     * stop, including connecting/reconnecting gaps (the [rtmpStatus] carries
     * which of the two is happening). The status snapshot's RTMP activity bit.
     */
    fun isRtmpActive(): Boolean = outputSet.isActive(OutputId.RTMP)

    /**
     * The RTMP push output's derived [PushPhase] — the status × active pair
     * named, so the status snapshot's inputs can carry the reconnecting
     * (error while live) vs refused (error while stopped) distinction the
     * wire strings cannot.
     */
    fun rtmpPhase(): PushPhase = rtmpOutput.phase()

    // ── SRT push output: the RTMP twins, MPEG-TS over UDP ──

    /**
     * Starts the SRT push output. The validation ladder (enabled gate, URL
     * parse, H.264 codec) runs synchronously in the output and a refusal
     * lands on [srtStatus] as an Error with the readable message; the
     * handshake itself is asynchronous (Connecting → Connected,
     * auto-reconnect with capped backoff while active). False means refused
     * — read [srtStatus] for the reason. Either verdict settles the epilogue
     * ([encodedHub.refresh]) inside the output's own start — the ordering the
     * pre-collapse scaffolding ran by hand.
     */
    fun startSrtStreaming(): Boolean = outputSet.start(OutputId.SRT)

    fun stopSrtStreaming() = outputSet.stop(OutputId.SRT)

    /**
     * The SRT enable gate — the [OutputSet] matrix. SRT is registered outside
     * resume-on-enable: disabling stops it, enabling never resumes it (the
     * preserved asymmetry).
     */
    fun setSrtEnabled(enabled: Boolean) = outputSet.setEnabled(OutputId.SRT, enabled)

    /**
     * The push URL from settings: lands in the output's retained value (so
     * the next start picks it up), and a live output restarts on it through
     * the output's own URL-change path.
     */
    fun setSrtUrl(url: String) {
        srtOutput.setUrl(url)
    }

    /**
     * True while the SRT push output is live — from a passing start until
     * stop, including connecting/reconnecting gaps (the [srtStatus] carries
     * which of the two is happening). The status snapshot's SRT activity bit.
     */
    fun isSrtActive(): Boolean = outputSet.isActive(OutputId.SRT)

    /** The SRT push output's derived [PushPhase] — the [rtmpPhase] twin. */
    fun srtPhase(): PushPhase = srtOutput.phase()

    /** The SRT output's live wire stats (RTT, loss counts) for the status surfaces. */
    fun srtStats(): SrtStats = srtOutput.stats()

    // ── WHIP push output: the RTMP twins, on the NV21 analysis tap ──

    /**
     * Starts the WHIP push output. The validation ladder (enabled gate, URL
     * parse — no codec gate, libwebrtc encodes its own H.264) runs
     * synchronously in the output and a refusal lands on [whipStatus] as an
     * Error with the readable message; the session itself is asynchronous
     * (Connecting → Connected, auto-reconnect with capped backoff while
     * active). False means refused — read [whipStatus] for the reason.
     * Either verdict settles the streaming-state mirror inside the output's
     * own start (no hub refresh — WHIP does not consume the encoded hub),
     * the ordering the pre-collapse scaffolding ran by hand.
     */
    fun startWhipStreaming(): Boolean = outputSet.start(OutputId.WHIP)

    fun stopWhipStreaming() = outputSet.stop(OutputId.WHIP)

    /**
     * True while the WHIP push output is live — from a passing start until
     * stop, including connecting/reconnecting gaps (the [whipStatus] carries
     * which of the two is happening). The status snapshot's WHIP activity bit.
     */
    fun isWhipActive(): Boolean = outputSet.isActive(OutputId.WHIP)

    /** The WHIP push output's derived [PushPhase] — the [rtmpPhase] twin. */
    fun whipPhase(): PushPhase = whipOutput.phase()

    /** True while the WHIP output is live with the stream-audio toggle on — the mic verdict's WHIP half. */
    fun isWhipAudioActive(): Boolean = outputSet.isActive(OutputId.WHIP) && micArbiter.whipAudioAllowed()

    /**
     * The WHIP enable gate — the [OutputSet] matrix. WHIP, like SRT, is
     * registered outside resume-on-enable (preserved asymmetry).
     */
    fun setWhipEnabled(enabled: Boolean) = outputSet.setEnabled(OutputId.WHIP, enabled)

    /**
     * The endpoint/token/STUN from settings: land in the output's retained
     * values (so the next start picks them up), and a live output restarts
     * through its own config-change path — the publisher's connect parameters
     * are per-attempt, so nothing can hot-swap.
     */
    fun setWhipUrl(url: String) {
        whipOutput.setUrl(url)
    }

    fun setWhipToken(token: String) {
        whipOutput.setToken(token)
    }

    /**
     * The retained WHIP STUN setting, so it can be handed to the WHEP
     * endpoint's ICE configuration too (one STUN setting serves both
     * WebRTC ends; blank = host candidates only).
     */
    @Volatile private var whipStunSetting: String = StreamDefaults.WHIP_STUN_SERVER

    fun setWhipStunServer(server: String) {
        whipStunSetting = server
        whipOutput.setStunServer(server)
    }

    /** The live WHEP viewer count — the status snapshot's `whepClients` value. */
    fun whepClientCount(): Int = try {
        whepServer.sessionCount()
    } catch (_: Exception) {
        0
    }

    /** Live `/ws/video` (H264 preview) client count — the clients roster's H264 lane. */
    fun wsVideoClientCount(): Int = try {
        webTransport.videoClientCount()
    } catch (_: Exception) {
        0
    }

    /** Distinct HLS viewer addresses seen inside the demand window (issue #38). */
    fun hlsClientCount(): Int = HlsManager.viewerCount()

    /** The persisted HTTP stale-reap toggle's runtime landing (issue #38): retained for replace cycles, forwarded to both live pumps. */
    fun setHttpStaleReapEnabled(enabled: Boolean) {
        httpStaleReapEnabled.set(enabled)
        webTransport.setHttpStaleReapEnabled(enabled)
    }

    /**
     * The one MICROPHONE foreground-type verdict — the mic arbiter's, over
     * the output-active providers wired at its construction (the SRT-indirect
     * chain and the hosted-recording claim are documented at that one site).
     */
    fun microphoneTypeNeeded(): Boolean = micArbiter.microphoneTypeNeeded()

    /**
     * One camera frame fans out to every consumer — the M-JPEG web pipeline,
     * the shared encoded-stream hub (RTSP RTP, HLS, WS video), and the WHIP
     * push's libwebrtc video source. The web pipeline no-ops while inactive;
     * the hub runs its policy verdict per frame and encodes only while some
     * encoded sink is active; the WHIP publisher no-ops while stopped.
     *
     * The output-rotation correction (issue #6) is applied once here, at the
     * single fan-out: every *output* consumer receives the effective rotation
     * (setting applied on top of the sensor's). Detection reads the same raw
     * sensor frame, but samples it into a grid that is already upright — the
     * detector is handed the same effective rotation and rotates while it
     * samples (CONTEXT.md "Motion Zone Space") — so the picture-space zones
     * address that grid directly and mean what the picture shows, whatever
     * the mount.
     */
    fun pushFrame(yuvData: ByteArray, width: Int, height: Int, rotation: Int = 0, timestampNs: Long = 0L) {
        // The viewer-independent camera-frame counter — the watchdog's
        // headless stall signal. Counted at entry, before the thermal
        // early-return: a thermally-paused stream is a controlled state, not
        // a camera failure, and the counter must not read one as the other.
        cameraFrameCount.incrementAndGet()
        // Thermal CRITICAL pauses encoding on both outputs — the pipeline's
        // Long.MAX_VALUE delay alone would stall MJPEG while the encoded
        // sinks kept burning CPU.
        if (isThermallyPaused()) return
        val outputRotation = OutputRotationPolicy.effectiveRotation(
            rotation, outputRotationDegrees, orientationLocked,
        )
        // Motion runs on sampled luma even with zero viewers (surveillance).
        // The frame reference is freshened first so the ML gate (reached
        // synchronously inside the detector's fire callback) reads exactly
        // the frame that fired the verdict. It carries the effective
        // rotation, so the gate's model is shown the upright picture.
        latestAnalysisFrame = com.raulshma.lenscast.capture.ml.AnalysisFrame(yuvData, width, height, outputRotation)
        // The event-snapshot fallback retains its own cheap copy: the M-JPEG
        // pipeline below no-ops with no viewer, and a detection event fired
        // with none still deserves a snapshot.
        snapshotFrameStore.maybeRetain(yuvData, width, height, outputRotation, System.currentTimeMillis())
        try {
            // The grid is sampled upright by the rotation the picture carries:
            // zones are drawn on what the viewer sees.
            motionDetector.rotation = outputRotation
            motionDetector.feed(yuvData, width, height)
        } catch (_: Exception) {
        }
        if (skinSmoothingPercent <= 0) {
            fanOutOutputFrames(yuvData, width, height, outputRotation, timestampNs)
        } else {
            // A private copy travels the smoothing lane; the analysis
            // thread only pays the memcpy, never the blur.
            smoothingFrameLane.offer(yuvData.copyOf(), width, height, outputRotation, timestampNs)
        }
    }

    /** Every output consumer's fan-out: web MJPEG, the encoded hub (RTSP/
     * HLS/TS + pre-roll), and the WHIP/WHEP taps on their own lanes. */
    private fun fanOutOutputFrames(yuvData: ByteArray, width: Int, height: Int, rotation: Int, timestampNs: Long) {
        pushFrameToWeb(yuvData, width, height, rotation, timestampNs)
        encodedFrameLane.offer(yuvData, width, height, rotation, timestampNs)
        // The WHIP/WHEP taps run off FrameAnalysis on their own conflated lanes
        // and only enqueue while active/viewed.
        if (whipOutput.isActive()) {
            whipFrameLane.offer(yuvData, width, height, rotation, timestampNs)
        }
        if (whepServer.sessionCount() > 0) {
            whepFrameLane.offer(yuvData, width, height, rotation, timestampNs)
        }
    }

    /**
     * The output-rotation correction (degrees + the lock flag) — persisted
     * settings reach the frame path through the Settings Applier, the
     * [setFrameRate] route. Volatile: frames read it per fan-out, no
     * reconfiguration of any consumer is needed (each already honors a
     * rotation parameter).
     */
    fun setOutputRotation(degrees: Int, locked: Boolean) {
        val coerced = OutputRotationPolicy.coerce(degrees)
        outputRotationDegrees = coerced
        orientationLocked = locked
        if (locked) {
            encodedHub.setOrientationHint(coerced)
        }
    }

    @Volatile private var outputRotationDegrees = 0
    @Volatile private var orientationLocked = false

    private fun pushFrameToWeb(
        yuvData: ByteArray,
        width: Int,
        height: Int,
        rotation: Int,
        timestampNs: Long,
    ) {
        if (!webStreamingActive.get()) return

        val clientCount = webTransport.clientCount()
        // Report before gating so the count falls back to 0 when the last
        // client disconnects mid-stream.
        if (clientCount != lastReportedClientCount) {
            lastReportedClientCount = clientCount
            _clientCount.value = clientCount
            // An MJPEG viewer arriving (or the last one leaving) is an eco
            // verdict input — re-check now instead of waiting out the poll.
            if (ecoIdleEnabled.get()) {
                evaluateEcoIdle(System.currentTimeMillis())
            }
        }
        if (clientCount == 0) return

        framePipeline.push(yuvData, width, height, rotation, currentOverlaySettings, clientCount, timestampNs)
    }

    fun setJpegQuality(quality: Int) {
        userJpegQuality = quality.coerceIn(StreamDefaults.JPEG_QUALITY_MIN, StreamDefaults.JPEG_QUALITY_MAX)
        applyEffectiveJpegQuality()
    }

    /**
     * The effective base quality: the user's value clamped by the battery
     * ceiling. Thermal (per tier) and network (per level) still resolve on
     * top of this base inside the Frame Pipeline's quality policy.
     */
    private fun applyEffectiveJpegQuality() {
        framePipeline.setJpegQuality(minOf(userJpegQuality, batteryJpegCeiling))
    }

    /**
     * One user-facing frame rate fans out to every subsystem that throttles
     * or encodes by it: the M-JPEG frame interval, the adaptive-bitrate
     * default, and the encoded-stream hub (RTP increment follows via the
     * RTSP output's own retained config). The value is remembered as the
     * user's rate — the eco idle mode overrides the *effective* rate
     * ([applyEffectiveFrameRate]) without losing this one.
     */
    fun setFrameRate(fps: Int) {
        userFrameRate = fps
        applyEffectiveFrameRate()
    }

    /** The effective fan-out: the eco floor while eco idle is dropped in, else the user's rate. */
    private fun applyEffectiveFrameRate() {
        val fps = if (ecoIdleActive) EcoIdlePolicy.floorFps(userFrameRate) else userFrameRate
        setStreamFrameRate(fps)
        setAdaptiveDefaultFrameRate(fps)
        rtspOutput.setFrameRate(fps)
        encodedHub.setFrameRate(fps)
        whipOutput.setFrameRate(fps)
        whepServer.setFrameRate(fps)
    }

    private fun setStreamFrameRate(fps: Int) {
        framePipeline.setFrameRate(fps)
    }

    private fun setAdaptiveDefaultFrameRate(fps: Int) {
        adaptiveBitrateController.setDefaultFrameRate(fps)
    }

    /**
     * Last audio config applied through [setAudioConfig] — the change
     * detector that keeps a persisted-settings re-emission from churning the
     * capture and restarting the RTSP output when nothing actually moved.
     * Mirrors the arbiter's stream-audio flag and the
     * bitrate/channels/echoCancellation atomics above, which stay the live
     * source for [audioConfig].
     */
    private data class AppliedAudioConfig(
        val enabled: Boolean,
        val bitrateKbps: Int,
        val channels: Int,
        val echoCancellation: Boolean,
    )

    @Volatile
    private var appliedAudioConfig = AppliedAudioConfig(
        enabled = true,
        bitrateKbps = StreamDefaults.AUDIO_BITRATE_KBPS,
        channels = StreamDefaults.AUDIO_CHANNELS,
        echoCancellation = true,
    )

    /**
     * The coalesced stream-audio entry: one call lands
     * enabled/bitrate/channels/echo, refreshes the web capture once, and
     * routes a single restart decision through the RTSP output. No-op when
     * nothing moved — the old four-setter sequence restarted a live output
     * up to four times per settings emission and could wedge the native
     * capture mid-storm (RTSP audio wedged silent with no error logged).
     *
     * Load-bearing order: `rtspOutput.setAudioConfig` runs AFTER
     * `micArbiter.update` returns — the arbiter's capture refresh settles
     * first, and the RTSP restart decision rides the settled capture.
     */
    fun setAudioConfig(enabled: Boolean, bitrateKbps: Int, channels: Int, echoCancellation: Boolean) {
        // The dedupe stays here, wrapped by the arbiter's update: the bare
        // return inside the mutate block leaves this setter at once and skips
        // the arbiter's post-pass (capture refresh, hub settle, WHIP re-arm)
        // and the RTSP routing below exactly as the inline early return did —
        // a re-emission that moved nothing must not churn the capture, the
        // RTSP output, or the hub.
        val coercedBitrate = bitrateKbps.coerceIn(StreamDefaults.AUDIO_BITRATE_MIN_KBPS, StreamDefaults.AUDIO_BITRATE_MAX_KBPS)
        micArbiter.update {
            micArbiter.streamAudioEnabled = enabled
            streamAudioBitrateKbps.set(coercedBitrate)
            val coercedChannels = channels.coerceIn(StreamDefaults.AUDIO_CHANNELS_MIN, StreamDefaults.AUDIO_CHANNELS_MAX)
            streamAudioChannels.set(coercedChannels)
            streamAudioEchoCancellation.set(echoCancellation)
            val next = AppliedAudioConfig(enabled, coercedBitrate, coercedChannels, echoCancellation)
            val prev = appliedAudioConfig
            appliedAudioConfig = next
            if (next == prev) return
        }
        // The RTSP routing rides AFTER the arbiter's capture refresh, as it
        // did inline (a wanted flip restarts whenever live, otherwise the
        // audio restart ladder decides — see [RtspOutput.setAudioConfig]);
        // the WHIP re-arm the arbiter ran in its post-pass is independent of
        // this output's restart.
        rtspOutput.setAudioConfig(enabled, coercedBitrate)
    }

    fun setStreamAudioEnabled(enabled: Boolean) {
        // Forced: this site refreshed unconditionally pre-extraction — a
        // same-value write (the mic-permission-grant pickup) must still
        // restart the capture, wedged-but-running included.
        micArbiter.update(forceRefresh = true) {
            micArbiter.streamAudioEnabled = enabled
            appliedAudioConfig = appliedAudioConfig.copy(enabled = enabled)
        }
        // After the arbiter's refresh settles the capture, as inline: the one
        // audio change that restarts even when turning the track off (a toggle
        // changes the RTSP audio track either way). Kept forceful (no change
        // detection): the mic-permission-grant path calls this with an
        // already-true value to pick the microphone back up.
        rtspOutput.setAudioWanted(enabled)
    }

    /** The web enable gate — the [OutputSet] matrix (the adapter owns the flag, mirror, and transport forward). */
    fun setWebStreamingEnabled(enabled: Boolean) = outputSet.setEnabled(OutputId.WEB, enabled)

    // ── Stream-audio change policy: one decision point for every audio setting ──

    private fun audioConfig(): AudioStreamingManager.Config {
        return AudioStreamingManager.Config(
            bitrateKbps = streamAudioBitrateKbps.get(),
            channelCount = streamAudioChannels.get(),
            echoCancellation = streamAudioEchoCancellation.get(),
        )
    }

    fun setRecordingAudioCaptureActive(active: Boolean) {
        val wasActive = micArbiter.recordingAudioCaptureActive
        // The claim lands synchronously inside the mutate — before any caller
        // asks [microphoneTypeNeeded] (the hosted backend's claim precedes
        // its ask) — and the arbiter's post-pass settles the capture: a claim
        // refreshes the now-unwanted capture down (recording wins the mic
        // outright, a detection-only hold pauses too), a release refreshes
        // it back up. The RTSP twin rides the mutate, as it did inline.
        micArbiter.update {
            micArbiter.recordingAudioCaptureActive = active
            // The RTSP output's mic-arbitration input: while recording captures,
            // its next start opens no audio track.
            rtspOutput.setRecordingCaptureActive(active)
            if (active && !wasActive && audioStreamingManager.isRunning()) {
                Log.d(TAG, "Paused live audio streaming so recording can capture the microphone")
            }
        }
        if (!active && wasActive) {
            Log.d(TAG, "Recording microphone capture finished; refreshed live audio streaming state")
        }
    }

    /**
     * Lands the web auth settings live (the gate swap shared by every
     * server) and the RTSP auth hot-swap.
     *
     * Load-bearing order: [syncMdnsRegistration] runs last, after the auth
     * settings land — the mDNS advert must never name stale auth/port facts.
     */
    fun updateAuthSettings(settings: StreamAuthSettings) {
        // The gate is the one live holder of the web credentials and is
        // shared by every StreamingServer — there is nothing to re-apply on
        // recreation. The viewer pair rides the same live swap.
        webAuthGate.setCredentials(
            if (settings.enabled) settings.username else null,
            if (settings.enabled) settings.passwordHash else null,
        )
        webAuthGate.setViewerCredentials(settings.viewerUsername, settings.viewerPasswordHash)
        // The per-account expiry flags ride the same live swap (issue #41).
        webAuthGate.setSessionExpiryPolicy(settings.sessionsExpire, settings.viewerSessionsExpire)
        // The forwarded-address trust hot-swaps onto the live servers read
        // through the provider createServer hands them (issue #41 follow-up).
        trustForwardedClientIp.set(settings.trustForwardedClientIp)
        // The RTSP authorizer reads the (possibly restarted) auth spec live —
        // a hot-swap through the output, no restart owed.
        rtspOutput.setAuth()
        syncMdnsRegistration()
    }

    /**
     * Re-applies the RTSP auth spec after the Basic-compat toggle moves: the
     * challenge scheme lives in the spec, and the auth-settings flow only
     * re-fires on credential changes, so the switch would otherwise wait for
     * an auth save or an RTSP restart.
     */
    fun refreshRtspAuth() {
        rtspOutput.setAuth()
    }

    fun setOverlaySettings(settings: OverlaySettings) {
        currentOverlaySettings = settings
        // Every output reads this same immutable snapshot: the shared encode
        // (RTSP/HLS/WS/RTMP/SRT/muxed-TS), MJPEG per frame, separate WHIP/WHEP taps,
        // and retained detection-snapshot fallback.
        encodedHub.setOverlaySettings(settings)
        whepServer.setOverlaySettings(settings)
        whipOverlayCompositor.setOverlaySettings(settings)
        snapshotOverlayCompositor.setOverlaySettings(settings)
        Log.d(TAG, "Overlay settings updated: enabled=${settings.enabled}, position=${settings.position}")
    }

    /** The RTSP enable gate — the [OutputSet] matrix. */
    fun setRtspEnabled(enabled: Boolean) = outputSet.setEnabled(OutputId.RTSP, enabled)

    /**
     * Lands the RTSP listener port in the output's retained config.
     *
     * Load-bearing order: [syncMdnsRegistration] runs after the port lands —
     * the mDNS advert reads the output's port, so it must never announce
     * the old one.
     */
    fun setRtspPort(port: Int) {
        rtspOutput.setPort(port)
        syncMdnsRegistration()
    }

    /**
     * Lands the RTSP listener's bind setting (issue #44) in the output's
     * retained config — resolved through [ServerBindPolicy] exactly like
     * the web bind, with the same fail-closed start: an unavailable custom
     * address records [rtspServerError] and the restart attempt fails
     * rather than widening to every interface. The mDNS sync runs after
     * the landing (the RTSP advert follows this bind), like [setRtspPort].
     */
    fun setRtspBindAddress(address: String) {
        val resolution = resolveBindSetting(address)
        when (resolution) {
            is ServerBindPolicy.Resolution.Ready -> Unit
            is ServerBindPolicy.Resolution.Unavailable -> {
                _rtspServerError.value =
                    "Bind address ${resolution.requested} is not assigned to any interface on this device"
                Log.e(TAG, "RTSP bind address ${resolution.requested} is not assigned to any interface; server will fail to start")
            }
            is ServerBindPolicy.Resolution.Invalid -> {
                _rtspServerError.value = "Bind address '${resolution.raw}' is not a valid IP address"
                Log.e(TAG, "RTSP bind address '${resolution.raw}' is not a valid IP address; server will fail to start")
            }
        }
        rtspOutput.setBindHost(resolution.bindHost)
        syncMdnsRegistration()
    }

    fun setRtspInputFormat(format: RtspInputFormat) {
        rtspOutput.setInputFormat(format)
        encodedHub.setInputFormat(format)
    }

    /**
     * The persisted RTSP resolution fans out to both sides of the encoded
     * path: the output's retained [com.raulshma.lenscast.streaming.rtsp.RtspConfig]
     * (whose diff restarts a live server — a dimension change cannot hot-swap)
     * and the hub's retained encoder dimensions for its next configure. The
     * resolution's aspect also steers the camera's streaming analysis window,
     * applied by the Settings Applier's dedicated camera seam.
     */
    fun setRtspResolution(resolution: RtspResolution, bitrateKbps: Int = StreamDefaults.BITRATE_AUTO_KBPS) {
        rtspOutput.setResolution(resolution, bitrateKbps)
    }

    /**
     * Fans the RTSP video codec (H264/H265, persisted as `rtsp_video_codec`
     * in [com.raulshma.lenscast.data.SettingsDataStore] and applied by the
     * settings applier) out to the same two seams [setRtspResolution] fans
     * resolution out to. Both sinks dedupe on their own live value, so a
     * repeat apply with the same codec is a no-op. The output's retained
     * [com.raulshma.lenscast.streaming.rtsp.RtspConfig] carries it (its diff
     * classifies the swap NEEDS_RESTART, and a live output restarts via the
     * WHILE_ACTIVE ladder — new SDP + packetizer); the encoded-stream hub
     * reconfigures stop → (new codec's) encoder → start + black frame. On
     * H265 the hub's fan-out feeds the RTSP sink only (HLS/WS stay
     * H.264-only). The hub-fed push twins are then told the codec changed
     * and gate themselves — a live RTMP/SRT push stops under H.265 with the
     * readable reason (the deep module owns that stop and its ordering).
     *
     * Load-bearing order: `rtspOutput.setVideoCodec` →
     * `encodedHub.setVideoCodec` → `TsPacketizer` → `HlsManager.reset()` →
     * `webTransport.resetTsStream()` → `onCodecChanged` on RTMP and SRT. An earlier codec notification reads
     * the old codec from the hub seam and gates on the wrong value.
     */
    fun setRtspVideoCodec(codec: RtspVideoCodec) {
        rtspOutput.setVideoCodec(codec)
        val codecChanged = encodedHub.videoCodec != codec
        encodedHub.setVideoCodec(codec)
        // The HLS TS muxer's PMT must declare the elementary stream actually
        // in the segments: flip the stream type with the codec and drop the
        // ring so segments of both codecs never mix (an H.265 HLS is
        // Safari-grade; the WS path answers with an hvcC config message).
        TsPacketizer.setVideoStreamType(
            if (codec == RtspVideoCodec.H265) TsPacketizer.STREAM_TYPE_HEVC else TsPacketizer.STREAM_TYPE_H264,
        )
        HlsManager.reset()
        // The muxed-TS pump's twin reset: restart its muxer and hold packets
        // until the new codec's first keyframe, whose PSI declares the new
        // stream type (with a bumped PMT version) — no AU of the old codec
        // packetizes under the new declaration.
        if (codecChanged) webTransport.resetTsStream()
        // After the hub flip: the outputs' codec seams read the hub's live
        // value, so the notification must land behind setVideoCodec.
        rtmpOutput.onCodecChanged()
        srtOutput.onCodecChanged()
    }

    /** The encoded pipeline's live target bitrate — the adaptive controller's current value, not the static default. */
    fun currentVideoBitrate(): Int = encodedHub.currentVideoBitrate()

    /** The active oriented encode width (swapped in portrait, matching the upright frame). */
    fun currentVideoWidth(): Int = encodedHub.currentVideoWidth()

    /** The active oriented encode height (swapped in portrait, matching the upright frame). */
    fun currentVideoHeight(): Int = encodedHub.currentVideoHeight()

    /** The encoded lane's measured-stream status — StatusWebHandler projects it onto its /api/status inputs (issue #25). */
    internal fun encodedStreamStatus(): EncodedStreamHub.EncodedStreamStatus = encodedHub.encodedStreamStatus()

    /**
     * The encoded lane's quality level (issue #41) — the rung the encoded
     * adaptive ladder adapts through, graded over the drain rate the encoded
     * sinks report. Default-aware exactly as the ladder reads it: with no
     * sample yet the answer is EXCELLENT, the level the target bitrate holds.
     */
    internal fun encodedQualityLevel(): NetworkQualityMonitor.NetworkQualityLevel =
        networkQualityMonitor.getEncodedQualityLevel()

    /**
     * The WHEP lane's measured-stream status — the same pass-through for the
     * endpoint the hub never sees (libwebrtc encodes each viewer's stream
     * itself). Null until a viewer has reported, exactly while nothing is
     * measured.
     */
    internal fun whepStreamStatus(): WhepStreamStats.Snapshot? = whepServer.whepStreamStatus()

    fun setMdnsEnabled(enabled: Boolean) {
        val changed = mdnsEnabled.getAndSet(enabled) != enabled
        if (!changed) return

        syncMdnsRegistration()
        Log.d(TAG, "mDNS service discovery ${if (enabled) "enabled" else "disabled"}")
    }

    private fun syncMdnsRegistration() {
        if (!mdnsEnabled.get() || !_isServerRunning.value) {
            unregisterMdnsService()
            return
        }
        // mDNS is a LAN discovery surface: a listener bound away from every
        // interface (loopback, a custom address) is not LAN-reachable, and
        // advertising its port would send LAN clients to a dead endpoint —
        // and leak the device's presence there besides. Each advert follows
        // its own listener's bind (issue #44).
        val webAll = webTransport.bindHost() == ServerBindPolicy.ALL_HOST
        val rtspAll = rtspOutput.bindHost() == ServerBindPolicy.ALL_HOST
        if (!webAll && !rtspAll) {
            unregisterMdnsService()
            return
        }
        registerMdnsService(webTransport.port(), registerHttp = webAll, registerRtsp = rtspAll)
    }

    private fun registerMdnsService(port: Int, registerHttp: Boolean, registerRtsp: Boolean) {
        serviceDiscoveryManager.registerService(
            port = port,
            registerHttp = registerHttp,
            rtsp = if (registerRtsp) {
                ServiceDiscoveryManager.RtspAdvert(
                    port = rtspOutput.port(),
                    path = RtspUriPolicy.DEFAULT_STREAM_PATH,
                    authRequired = webAuthGate.isEnabled,
                )
            } else {
                null
            },
        )
    }

    private fun unregisterMdnsService() {
        serviceDiscoveryManager.unregisterService()
    }

    /**
     * The real server behind the [WebTransport]'s factory seam. The TLS
     * identity arrives resolved ([webTlsFactory]) — the identity build needs
     * the app's TlsCertManager and stays manager-side; everything else the
     * construction needs is this manager's own collaborators.
     */
    private fun createServer(
        port: Int,
        bindHost: String,
        sslFactory: javax.net.ssl.SSLServerSocketFactory?,
    ): WebServerHandle {
        // Auth needs no re-application here: the filter reads the shared,
        // manager-owned gate live, and the RTSP spec comes from a provider.
        return StreamingServer(
            port, context, audioStreamingManager, webApiStack, networkQualityMonitor, webAuthGate,
            encodedStreamActive = { encodedHub.isRunning() },
            requestTsKeyFrame = encodedHub::requestKeyFrame,
            hlsRingEnabled = { HlsManager.isEnabled() },
            streamAudioWanted = micArbiter::streamAudioWantedNow,
            trustForwardedClientIp = { trustForwardedClientIp.get() },
            tlsServerSocketFactory = sslFactory,
            bindHost = bindHost,
            whepServer = whepServer,
        ).also {
            it.setWebStreamingEnabled(webStreamingEnabled.get())
            it.setHttpStaleReapEnabled(httpStaleReapEnabled.get())
        }
    }

    /**
     * The web listener's TLS identity while HTTPS mode is requested — the
     * self-signed cert owned by the app's TlsCertManager, its fingerprint
     * remembered for [tlsCertificateFingerprint]. Null when the identity
     * cannot be built: the transport then falls back to plain HTTP (the
     * fallback log lives here, where the failure is seen, and the retained
     * TLS flag is cleared by the module — scheme and advertised URLs follow
     * the real listener). Invoked by [WebTransport.update] only when a
     * TLS-speaking replacement is actually being built, under the module's
     * lifecycle lock.
     */
    private fun webTlsFactory(): javax.net.ssl.SSLServerSocketFactory? =
        runCatching {
            graph.tlsIdentity(localIpsSafe())
                .also { tlsFingerprint = it.fingerprint }.serverSocketFactory
        }.onFailure { Log.w(TAG, "TLS identity unavailable; serving plain HTTP", it) }
            .getOrNull()

    /**
     * Switch the server between plain HTTP and HTTPS (self-signed). Like a
     * port change, this is a stop → recreate → start cycle through the
     * [WebTransport] replace entry; the shared auth gate survives, so
     * dashboards stay logged in. This is the WEB transport's toggle only —
     * the RTSP scheme follows its own independent setting
     * ([setRtspTlsEnabled], issue #18), so an HTTPS dashboard no longer
     * forces rtsps:// on the RTSP listener.
     *
     * The web half of the toggle (identity resolve → replacement build →
     * announce-on-scheme-change → stop → swap → start) runs under the
     * module's lifecycle lock, so it can never interleave with a concurrent
     * port apply (the two share the same replace cycle). Advertised
     * URLs are rebuilt from the new scheme, so clients are never handed an
     * https URL for a plain server (or the reverse). A TLS identity that
     * cannot be built falls back to plain inside the module — the scheme is
     * unchanged, so no reload is announced and the log still reads
     * "enabled".
     */
    fun setTlsEnabled(enabled: Boolean) {
        val outcome = webTransport.update(tlsRequested = enabled, resolveTls = ::webTlsFactory)
        if (outcome != ReplaceOutcome.UNCHANGED) {
            if (outcome == ReplaceOutcome.START_FAILED) {
                noteWebServerStartFailed(webTransport.bindHost(), webTransport.port())
                Log.e(
                    TAG,
                    "Failed to restart streaming server for TLS ${if (webTransport.tlsEnabled()) "on" else "off"}",
                )
            }
            if (_streamUrl.value.isNotBlank()) {
                _streamUrl.value = buildVideoUrl()
            }
            micArbiter.refreshAudioStreamUrl()
            Log.d(TAG, "TLS ${if (webTransport.tlsEnabled()) "enabled" else "disabled"}; restart=${outcome.restartLabel()}")
        }
    }

    /**
     * Switch the RTSP listener between plain RTSP and RTSPS (self-signed) —
     * the RTSP scheme's own setting, independent of the web HTTPS toggle
     * (issue #18). Like the web toggle this is a restart-time property: a
     * live output bounces (stop → start) so the next accept is TLS (clients
     * use rtsps:// on the same port) or plain rtsp again. The bounce is
     * guarded by [rtspOutput]'s own lifecycle atomics, so an audio bind
     * cannot stall it.
     */
    fun setRtspTlsEnabled(enabled: Boolean) {
        if (rtspTlsActive == enabled) return
        rtspTlsActive = enabled
        if (rtspOutput.isActive()) {
            rtspOutput.stop()
            rtspOutput.start()
        }
        Log.d(TAG, "RTSP TLS ${if (enabled) "enabled" else "disabled"}")
    }

    /**
     * The old `restarted: Boolean?` rendering for the TLS log line —
     * [ReplaceOutcome.NOT_RUNNING] was `null` there.
     */
    private fun ReplaceOutcome.restartLabel(): String = when (this) {
        ReplaceOutcome.NOT_RUNNING -> "null"
        ReplaceOutcome.STARTED -> "true"
        ReplaceOutcome.START_FAILED -> "false"
        ReplaceOutcome.UNCHANGED -> "false"
    }

    /** The RTSP listener's TLS factory while the RTSP-TLS setting is on; null keeps it plain. */
    private fun rtspTlsFactory(): javax.net.ssl.SSLServerSocketFactory? {
        if (!rtspTlsActive) return null
        return runCatching {
            graph.tlsIdentity(localIpsSafe()).serverSocketFactory
        }.onFailure { Log.w(TAG, "TLS identity unavailable; serving plain RTSP", it) }
            .getOrNull()
    }

    fun tlsCertificateFingerprint(): String = tlsFingerprint


    /**
     * The RTSP auth spec, assembled from DISK truth: both inputs — the auth
     * settings and the Basic-compat flag — decode from ONE `readFresh` file
     * pass ([rtspAuthSpecFromPrefs]), never from the shared flows' lagging
     * `.value`. Two `.value` reads could pair NEW credentials with the OLD
     * compat flag or vice versa: the flows start at descriptor defaults and
     * settle on the share-in collector's own beat, so a fresh process
     * serving RTSP before share-in completes challenged with defaults
     * against real disk credentials, and a section PUT's atomic save landed
     * both keys while the auth and compat collectors fired separately (the
     * same bug family commit 368515b fixed for automation actions with its
     * disk-truth merge base — see the domain glossary). One snapshot, one
     * coherent spec: the challenge scheme can never ride with a credential
     * set from a different instant.
     *
     * The blocking read is rare and bounded: the provider runs when
     * [RtspOutput] builds a config — at server start and on an auth /
     * compat hot-swap — never per request (the server's authorizer reads
     * its volatile [RtspConfig.auth] copy per request, so the request path
     * pays nothing). DataStore serves the pass from its in-memory cache
     * after the first read; the caller contexts (settings apply, server
     * lifecycle) are background threads where a short block is harmless.
     * Null when auth is off or incomplete — the server treats null as
     * "auth off".
     */
    private fun rtspAuthSpecFromDisk(): RtspAuthSpec? = runBlocking {
        authSettingsStore.readFresh(::rtspAuthSpecFromPrefs)
    }

    fun applyBatteryOptimization(result: com.raulshma.lenscast.core.BatteryOptimizationResult?) {
        if (result == null) return
        // The battery ladder is a CEILING on the user's quality, never a
        // replacement: the poll re-applies it every 30s, so writing it
        // straight onto the base erased every setting above it (issue #23).
        batteryJpegCeiling = result.suggestedJpegQuality
            .coerceIn(StreamDefaults.JPEG_QUALITY_MIN, StreamDefaults.JPEG_QUALITY_MAX)
        applyEffectiveJpegQuality()
        Log.d(TAG, "Battery optimization applied: ceiling=${result.suggestedJpegQuality} (${result.message})")
    }

    fun release() {
        framePipeline.release()
        smoothingFrameLane.close()
        encodedFrameLane.close()
        whipFrameLane.close()
        whepFrameLane.close()
        encodedHub.stop()
        audioStreamingManager.release()
        stopStreaming()
        // The periodic monitors die with the manager, not just with their
        // toggles — a released manager keeps no polling loop alive.
        ecoIdleMonitorJob?.cancel()
        encodedAdaptiveMonitorJob?.cancel()
        monitorScope.cancel()
    }
    // The advertised URLs read the transport's retained scheme/port — one
    // derivation, so a TLS fallback-to-plain (which clears the module's
    // retained flag) can never leave an https URL behind.

    /**
     * The host advertised URLs carry for the web listener (issue #44): the
     * bound address itself under a narrow bind (loopback/custom), the
     * usual first-LAN-address pick under "all" — so a Tailscale-bound
     * server hands out its tailnet URL, never a LAN address no client
     * should use any more.
     */
    private fun webAdvertisedHost(): String {
        val host = webTransport.bindHost()
        return if (host == ServerBindPolicy.ALL_HOST) {
            NetworkUtils.getLocalIpAddress() ?: "localhost"
        } else {
            host
        }
    }

    private fun buildVideoUrl(): String =
        "${webTransport.scheme()}://${NetworkUtils.formatHostForUrl(webAdvertisedHost())}:${webTransport.port()}/stream"

    private fun buildAudioUrl(): String =
        "${webTransport.scheme()}://${NetworkUtils.formatHostForUrl(webAdvertisedHost())}:${webTransport.port()}/audio"

    /**
     * The `/api/system` URL the watchdog's liveness probe GETs (blueprint
     * P0 item 5): derived from the transport's retained scheme/port/bind
     * so a port, TLS, or bind change moves the probe with the listener it
     * probes. Under "all" (and an IPv4-loopback bind) the probe stays on
     * loopback; under a custom bind it asks the bound address itself — a
     * probe to 127.0.0.1 against a Tailscale-only listener would report a
     * healthy server dead forever.
     */
    fun serverProbeUrl(): String {
        val host = webTransport.bindHost()
        val probeHost = if (host == ServerBindPolicy.ALL_HOST || host == ServerBindPolicy.LOOPBACK_HOST) {
            "127.0.0.1"
        } else {
            NetworkUtils.formatHostForUrl(host)
        }
        return "${webTransport.scheme()}://$probeHost:${webTransport.port()}/api/system"
    }

    /**
     * Invoked by [RtspOutput] when a stop releases the audio stream it
     * opened: if the web output is not streaming, nobody needs the capture —
     * stop it and clear the web audio state.
     */
    private fun releaseRtspOwnedAudio() {
        if (!webStreamingActive.get()) {
            // The refresh keeps the capture up when sound detection still
            // wants it, drops it otherwise.
            micArbiter.refresh()
        }
    }

    companion object {
        private const val TAG = "StreamingManager"

        /** Poll cadence of the adaptive encoded-bitrate evaluation loop. */
        private const val ENCODED_ADAPTIVE_INTERVAL_MS = 2_000L
    }
}
