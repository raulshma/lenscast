package com.raulshma.lenscast.streaming

import com.raulshma.lenscast.streaming.rtsp.EncodedNalUnit
import android.util.Log
import com.raulshma.lenscast.camera.model.OverlaySettings
import com.raulshma.lenscast.core.FrameTimingProbe
import com.raulshma.lenscast.core.NeonRotation
import com.raulshma.lenscast.core.StreamDefaults
import com.raulshma.lenscast.core.YuvConverter
import com.raulshma.lenscast.streaming.hls.HlsVideoSink
import com.raulshma.lenscast.streaming.rtsp.AacEncoder
import com.raulshma.lenscast.streaming.rtsp.H264Encoder
import com.raulshma.lenscast.streaming.rtsp.H265Encoder
import com.raulshma.lenscast.streaming.rtsp.RtspInputFormat
import com.raulshma.lenscast.streaming.rtsp.RtspVideoCodec
import com.raulshma.lenscast.streaming.rtsp.VideoEncoder
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * The parameter-set seam the RTSP server consumes for its SDP and PLAY
 * keyframe requests: the live encoder state of the shared encode pipeline,
 * made codec-aware — [videoCodec] names the active encoder, [sps]/[pps] are
 * that codec's SPS/PPS (both codecs carry them), and [vps] is the H.265-only
 * third parameter set (always null on H.264, so an H.264 SDP can never see a
 * stale VPS). [EncodedStreamHub] implements it in production; JVM tests
 * substitute fakes.
 */
interface EncodedSource {
    data class VideoParameters(
        val codec: RtspVideoCodec,
        val sps: ByteArray,
        val pps: ByteArray,
        val vps: ByteArray?,
    )

    fun videoParameters(sub: Boolean): VideoParameters? {
        val codec = if (sub) RtspVideoCodec.H264 else videoCodec
        return VideoParameters(
            codec,
            (if (sub) subSps else sps) ?: return null,
            (if (sub) subPps else pps) ?: return null,
            if (codec == RtspVideoCodec.H265) vps ?: return null else null,
        )
    }

    val sps: ByteArray?

    val pps: ByteArray?

    /** The active codec's H.265 VPS; always null under H.264. */
    val vps: ByteArray?

    val videoCodec: RtspVideoCodec

    val audioSpecificConfig: ByteArray?

    fun requestKeyFrame()

    /**
     * The low-res sub-stream's H.264 parameter sets (its encoder is
     * codec-fixed H.264, independent of the main codec); null while the sub
     * encode is not running. Defaults keep fakes compiling.
     */
    val subSps: ByteArray?
        get() = null

    val subPps: ByteArray?
        get() = null

    /** Forces a sync frame from the sub encoder for a mid-GOP /sub join. */
    fun requestSubKeyFrame() {}
}

/**
 * The encoded-output seam: encoded H.264 and AAC access units as fanned out
 * by [EncodedStreamHub]. The RTSP output's forwarding sink answers it with the
 * RTP distribution path; the HLS ring, the WS video path, and the RTMP push
 * output receive the same access units through their own sinks so a single
 * encode serves every consumer.
 */
internal interface EncodedSink {
    fun feedVideo(nalUnits: List<EncodedNalUnit>)

    fun feedAudio(aacData: ByteArray)

    /**
     * The hub-latched AAC format (sample rate / channels), pushed when the
     * audio encode (re)attaches — the format ADTS framing must label frames
     * with, captured once instead of re-read live per frame. Default no-op:
     * only sinks that frame audio themselves override it.
     */
    fun setAudioFormat(sampleRateHz: Int, channelCount: Int) {}
}

/**
 * The shared video/AAC encode pipeline, decoupled from the RTSP server:
 * camera YUV in, encoded access units out to every registered sink — the
 * RTSP server (RTP), the HLS ring, the WS video path, the muxed HTTP TS
 * pump, and the RTMP push output. Its start/stop decision is the pure
 * [EncodedStreamPolicy] verdict
 * over sink activity, so HLS, WS video, and the RTMP push keep a live encoded
 * source even when the RTSP output is off. The audio half taps the shared mic
 * capture through a subscriber stream and (re)attaches whenever the capture
 * or the audio config moved — the hub's version of the RTSP output's audio
 * restart ladder.
 *
 * The frame path is what [com.raulshma.lenscast.streaming.rtsp.RtspServer]
 * used to do inline: interval throttle, encoder-lag gating, NV21 rotation,
 * and the aspect-fill fit onto the configured encode size — the frames are
 * scaled (never re-scaled dimensions) to [setVideoResolution]'s retained
 * size, so the RTSP output's resolution choice is authoritative regardless
 * of the camera's analysis resolution.
 *
 * The video codec ([RtspVideoCodec], persisted through the store and applied
 * by the Settings Applier) selects which encoder is instantiated, lazily and
 * one at a time; a codec change on a running pipeline reconfigures stop →
 * (new) encoder → start + black frame. On H.265 the fan-out is codec-aware:
 * RTSP always receives, the HLS TS muxer flips its PMT stream type and the
 * WS video route sends the self-describing 'LCHC' hvcC config (legacy WS clients
 * fail cleanly), while the RTMP and SRT pushes are gated off — no usable
 * H.265 mapping on this path — and their start ladders refuse the codec.
 */
internal class EncodedStreamHub(
    private val policyInputs: () -> EncodedStreamPolicy.Inputs,
    private val audio: RtspAudioSource,
    private val audioConfig: () -> AudioStreamingManager.Config,
    private val audioWanted: () -> Boolean,
    private val audioBitrateKbps: () -> Int,
    private val rtspSink: EncodedSink,
    private val hlsSink: HlsVideoSink,
    private val wsVideoSink: (List<EncodedNalUnit>) -> Unit,
    private val rtmpSink: EncodedSink,
    /** The SRT push output's sink (MPEG-TS over SRT); unused while the push is stopped. */
    private val srtSink: EncodedSink = NoopSink,
    /** The muxed HTTP TS sink (`/stream.ts` viewers); feeds only while a viewer is connected. */
    private val tsSink: EncodedSink = NoopSink,
    /** The low-res sub-stream's video sink (the RTSP server's /sub fan-out); unused while the sub is disabled. */
    private val subVideoSink: (List<EncodedNalUnit>) -> Unit = {},
    /** The video encoder factory — the production MediaCodec pair, faked in JVM tests. */
    private val encoderFactory: (RtspVideoCodec) -> VideoEncoder = DEFAULT_ENCODER_FACTORY,
    /**
     * The burned-in text overlay ([EncodedOverlayCompositor], issue #15):
     * stamps the configured overlay lines onto every frame just before
     * encode, so RTSP and every output riding this shared encode shows the
     * same overlay the MJPEG stream does. Faked in JVM tests.
     */
    private val overlayCompositor: EncodedOverlayCompositor = EncodedOverlayCompositor(),
    /** Injected clock — the measured-output window reads time only through it. */
    private val nowMs: () -> Long = System::currentTimeMillis,
    /** Whether live viewer-facing audio sinks (RTSP/HLS/RTMP/SRT) want AAC fan-out right now. */
    private val streamAudioWanted: () -> Boolean = { true },
    /** Whether pre-roll ring buffer / active muxer clips want AAC audio right now. */
    private val preRollAudioWanted: () -> Boolean = { true },
    /** Monotonic microsecond clock shared across A/V tracks in [preRollBuffer]. */
    private val nowUs: () -> Long = { android.os.SystemClock.elapsedRealtimeNanos() / 1_000L },
    /** Shared GOP-aligned ring buffer for pre-event motion recording. */
    internal val preRollBuffer: EncodedPreRollBuffer = EncodedPreRollBuffer(),
) : EncodedSource {

    /** The fan-out's no-op sink — the default keeps every existing construction site compiling. */
    private object NoopSink : EncodedSink {
        override fun feedVideo(nalUnits: List<EncodedNalUnit>) = Unit
        override fun feedAudio(aacData: ByteArray) = Unit
    }

    private val aacEncoder = AacEncoder()

    // The video encoders, one per codec, created lazily and only for the
    // active codec — an H.264-only deployment never constructs an H265Encoder
    // (and vice versa). [activeEncoder] is whichever instance the current
    // [videoCodec] selected; both holders survive so a codec flip back does
    // not rebuild what it already built.
    private var h264Encoder: VideoEncoder? = null
    private var h265Encoder: VideoEncoder? = null

    // The sub-stream's own H.264 encoder, independent of the main codec —
    // NVR detect roles want a small, always-H.264 stream even when the main
    // output runs H.265. Runs only while [subEnabled] and the pipeline runs.
    // Volatile like [activeEncoder]: written under the state lock on the
    // applier thread, read unsynchronized on the camera frame thread.
    @Volatile
    private var subEncoder: VideoEncoder? = null

    @Volatile
    private var activeEncoder: VideoEncoder? = null

    private val running = AtomicBoolean(false)
    private val stateLock = Any()

    // Frame-path policy evaluations are rate-limited: the verdict reads
    // settings flows and sink activity under the state lock, which a
    // per-frame evaluation would hammer at full camera fps. Lifecycle
    // callers use the unthrottled [refresh].
    @Volatile private var lastFramePathRefreshMs = 0L

    private val acceptedFrames = AtomicLong(0)
    private val droppedFrames = AtomicLong(0)

    // The encoded lane's MEASURED display window (issue #25): every fan-out
    // records (timestamp, total AU bytes) here, and /api/status reads the
    // encoder output's real bitrate and frame rate from it — measured from
    // the encoder's production cadence, decaying to 0 when it stops. The
    // adaptation ladder's drain-rate signal in NetworkQualityMonitor is a
    // different measurement and stays untouched.
    private val encodedRateWindow = SlidingRateWindow(nowMs = nowMs)

    // Retained landscape tier from [setVideoResolution] and the active
    // orientation-adjusted encode dimensions derived from it. When frames
    // arrive upright in portrait (90°/270°), [videoWidth] and [videoHeight]
    // swap to match so the encode preserves the full field of view instead of
    // aspect-fill center-cropping portrait into landscape.
    @Volatile private var tierWidth = StreamDefaults.RTSP_VIDEO_WIDTH
    @Volatile private var tierHeight = StreamDefaults.RTSP_VIDEO_HEIGHT
    @Volatile private var videoWidth = StreamDefaults.RTSP_VIDEO_WIDTH
    @Volatile private var videoHeight = StreamDefaults.RTSP_VIDEO_HEIGHT
    @Volatile private var subVideoWidth = StreamDefaults.RTSP_SUB_VIDEO_WIDTH
    @Volatile private var subVideoHeight = StreamDefaults.RTSP_SUB_VIDEO_HEIGHT
    @Volatile private var portraitOrientation = false
    @Volatile private var videoBitrate = StreamDefaults.RTSP_VIDEO_BITRATE
    @Volatile private var frameRate = StreamDefaults.STREAM_FPS
    @Volatile private var inputFormat = RtspInputFormat.AUTO
    @Volatile private var activeVideoCodec = RtspVideoCodec.H264

    // The sub-stream: opt-in (settings land via [setSubStreamEnabled] + a
    // [refresh]), fixed VGA (640×480) H.264 at a low bitrate cap. Off by default.
    @Volatile private var subEnabled = false

    @Volatile private var audioStream: InputStream? = null
    @Volatile private var configuredSampleRateHz = -1
    @Volatile private var configuredChannelCount = -1
    @Volatile private var configuredAudioBitrateKbps = -1

    // Only the serial encoded frame lane writes pixels. Stop may release the reference.
    @Volatile private var rotationScratch: ByteArray? = null

    private val framePacer = FramePacer(
        intervalNs = { FrameTiming.frameIntervalNs(frameRate) },
    )

    init {
        aacEncoder.onEncodedFrame = { aacData, _ -> fanOutAudio(aacData) }
    }

    /**
     * The active codec's encoder, created on first use and cached — the only
     * place either MediaCodec video encoder is constructed. Must be called
     * under [stateLock] (creation and wiring race with start/stop otherwise).
     */
    private fun encoderForLocked(codec: RtspVideoCodec): VideoEncoder = when (codec) {
        RtspVideoCodec.H264 -> h264Encoder ?: encoderFactory(codec).also {
            it.onEncodedFrame = { units -> fanOutVideo(RtspVideoCodec.H264, units) }
            h264Encoder = it
        }
        RtspVideoCodec.H265 -> h265Encoder ?: encoderFactory(codec).also {
            it.onEncodedFrame = { units -> fanOutVideo(RtspVideoCodec.H265, units) }
            h265Encoder = it
        }
    } // [codec] is always the retained [activeVideoCodec]; the parameter keeps the helper honest.

    // ── lifecycle: the policy verdict, evaluated on demand ──

    /**
     * One policy evaluation: start the pipeline when any encoded sink is
     * active, stop it when none is. Idempotent both ways; called from the
     * frame path and from the owner's lifecycle transitions.
     */
    fun refresh() {
        synchronized(stateLock) {
            if (EncodedStreamPolicy.shouldRun(policyInputs())) {
                startLocked()
            } else {
                stopLocked()
            }
        }
    }

    fun isRunning(): Boolean = running.get()

    /** Forced teardown for owner release paths; normal stops ride [refresh]. */
    fun stop() {
        synchronized(stateLock) { stopLocked() }
    }

    private fun startLocked() {
        // The verdict is wider than a bare `running` check on purpose: a
        // pipeline running WITHOUT a live encoder (a permanent reconfigure
        // failure nulled [activeEncoder]) must rebuild here too, so the
        // ≤500ms frame-path refresh self-heals instead of wedging black
        // forever while isRunning() answers live. A failed rebuild leaves
        // running=true with activeEncoder=null deliberately — sinks are
        // still active (else stopLocked would have landed), so the next
        // refresh simply retries the build.
        if (EncodedStreamPolicy.needsEncoderBuild(running.get(), activeEncoder != null)) {
            val (targetW, targetH) = EncodedOrientationPolicy.orientedDimensions(
                tierWidth,
                tierHeight,
                portraitOrientation,
            )
            videoWidth = targetW
            videoHeight = targetH
            val encoder = encoderForLocked(activeVideoCodec)
            encoder.configure(targetW, targetH, videoBitrate, frameRate)
            encoder.setInputFormat(inputFormat)
            outputTime.resetOutput()
            if (!encoder.start()) {
                Log.e(TAG, "${activeVideoCodec.wireName.uppercase()} encoder failed to start; encoded sinks stay idle")
                return
            }
            activeEncoder = encoder
            // Force CSD emission so a freshly started pipeline advertises
            // real parameter sets (SPS/PPS, or VPS/SPS/PPS on H.265) to
            // DESCRIBE and mid-join WS clients immediately.
            encoder.submitBlackFrame()
            running.set(true)
            acceptedFrames.set(0)
            droppedFrames.set(0)
            Log.d(TAG, "Encoded stream started (${activeVideoCodec.wireName} ${targetW}x${targetH}; rtsp/hls/ws sinks attached)")
        }
        ensureSubEncoderLocked()
        ensureAudioLocked()
    }

    private fun stopLocked() {
        if (running.getAndSet(false)) {
            rotationScratch = null
            activeEncoder?.stop()
            // The stopped encoder must not keep serving sps/pps/vps (an SDP
            // for a dead stream) or gate the next build: null it, so before
            // the first start AND after a stop the EncodedSource answers
            // null exactly as its doc promises.
            activeEncoder = null
            Log.d(TAG, "Encoded stream stopped")
        }
        stopSubEncoderLocked()
        stopAudioLocked()
    }

    // ── sub-stream: the optional VGA (640×480) detect-role second encode ──

    /** The opt-in toggle; a [refresh] lands the start/stop while the pipeline runs. */
    fun setSubStreamEnabled(enabled: Boolean) {
        subEnabled = enabled
    }

    fun isSubStreamEnabled(): Boolean = subEnabled

    fun isSubEncoderRunning(): Boolean = subEncoder != null

    fun subStreamState() = synchronized(stateLock) {
        EncodedStreamPolicy.subState(
            enabled = subEnabled,
            running = running.get(),
            encoder = isSubEncoderRunning(),
            parameters = subSps != null && subPps != null,
        )
    }

    private fun ensureSubEncoderLocked() {
        if (!subEnabled || !running.get()) {
            stopSubEncoderLocked()
            return
        }
        if (subEncoder != null) return
        val (subW, subH) = EncodedOrientationPolicy.orientedDimensions(
            StreamDefaults.RTSP_SUB_VIDEO_WIDTH,
            StreamDefaults.RTSP_SUB_VIDEO_HEIGHT,
            portraitOrientation,
        )
        subVideoWidth = subW
        subVideoHeight = subH
        val encoder = encoderFactory(RtspVideoCodec.H264)
        encoder.onEncodedFrame = { units -> subVideoSink(units) }
        encoder.configure(
            subW,
            subH,
            subBitrate(),
            frameRate,
        )
        encoder.setInputFormat(inputFormat)
        if (!encoder.start()) {
            Log.e(TAG, "Sub-stream encoder failed to start; /sub stays idle")
            return
        }
        subEncoder = encoder
        encoder.submitBlackFrame()
        Log.d(TAG, "Sub-stream encoder started (${subW}x${subH} H.264)")
    }

    private fun stopSubEncoderLocked() {
        val encoder = subEncoder ?: return
        subEncoder = null
        encoder.stop()
        Log.d(TAG, "Sub-stream encoder stopped")
    }

    /** The sub bitrate cap, clamped to the encoder's valid range like every other bitrate write. */
    private fun subBitrate(): Int = StreamDefaults.RTSP_SUB_VIDEO_BITRATE
        .coerceIn(StreamDefaults.VIDEO_BITRATE_MIN, StreamDefaults.VIDEO_BITRATE_MAX)

    // ── audio: the (re)attach ladder ──

    /**
     * Keeps the AAC half matched to the shared capture: starts the capture
     * when it is wanted but down, and (re)attaches a subscriber pipe +
     * reconfigured encoder whenever the capture restarted or the audio
     * config drifted — the [EncodedStreamPolicy.shouldAttachAudio] verdict.
     */
    private fun ensureAudioLocked() {
        if (!audioWanted()) {
            stopAudioLocked()
            return
        }
        if (!audio.isRunning()) {
            audio.start(audioConfig())
        }
        val formatMatches = configuredSampleRateHz == audio.getSampleRateHz() &&
            configuredChannelCount == audio.getChannelCount() &&
            configuredAudioBitrateKbps == audioBitrateKbps()
        if (!EncodedStreamPolicy.shouldAttachAudio(
                aacRunning = aacEncoder.isRunning(),
                captureRunning = audio.isRunning(),
                formatMatches = formatMatches,
            )
        ) {
            return
        }
        stopAudioLocked()
        val stream = audio.openStream() ?: return
        audioStream = stream
        aacEncoder.setAudioStream(stream)
        configuredSampleRateHz = audio.getSampleRateHz()
        configuredChannelCount = audio.getChannelCount()
        configuredAudioBitrateKbps = audioBitrateKbps()
        aacEncoder.configure(configuredSampleRateHz, configuredChannelCount, configuredAudioBitrateKbps)
        // The TS muxer needs the format to build ADTS headers around the raw
        // AAC frames this encode produces.
        hlsSink.setAudioFormat(configuredSampleRateHz, configuredChannelCount)
        tsSink.setAudioFormat(configuredSampleRateHz, configuredChannelCount)
        if (!aacEncoder.start()) {
            Log.w(TAG, "AAC encoder failed to start; encoded audio stays idle")
            stopAudioLocked()
            return
        }
        Log.d(TAG, "AAC encoder attached: ${configuredSampleRateHz}Hz, ${configuredChannelCount}ch")
    }

    private fun stopAudioLocked() {
        aacEncoder.stop()
        audioStream?.close()
        audioStream = null
    }

    // ── frames: the encode path ──

    /**
     * Seeds the hub's orientation hint before frames arrive (e.g. when
     * `orientationLocked` updates). Frame-level rotations still win per frame.
     */
    fun setOrientationHint(rotation: Int) {
        portraitOrientation = EncodedOrientationPolicy.isPortraitRotation(rotation)
    }

    private val outputTime = FrameTimingProbe("encoded.output")
    private val transformTime = FrameTimingProbe("encoded.transform")
    private val overlayTime = FrameTimingProbe("encoded.overlay")
    private val submitTime = FrameTimingProbe("encoded.submit")

    /**
     * One camera frame into the pipeline. Re-evaluates the policy at a
     * bounded rate, so a sink becoming active (a WS video client joining,
     * an output starting) spins the encoders up within
     * [FRAME_PATH_REFRESH_INTERVAL_MS] — and lets them wind down when the
     * last sink goes away.
     */
    fun pushFrame(yuvData: ByteArray, width: Int, height: Int, rotation: Int, timestampNs: Long = 0L) {
        val portrait = EncodedOrientationPolicy.isPortraitRotation(rotation)
        portraitOrientation = portrait
        val now = System.currentTimeMillis()
        if (now - lastFramePathRefreshMs >= FRAME_PATH_REFRESH_INTERVAL_MS) {
            lastFramePathRefreshMs = now
            refresh()
        }
        if (!running.get()) return

        val sampleNs = if (timestampNs > 0L) timestampNs else System.nanoTime()
        if (!framePacer.accept(sampleNs)) {
            droppedFrames.incrementAndGet()
            return
        }

        val (desiredW, desiredH) = EncodedOrientationPolicy.orientedDimensions(tierWidth, tierHeight, portrait)
        val (desiredSubW, desiredSubH) = EncodedOrientationPolicy.orientedDimensions(
            StreamDefaults.RTSP_SUB_VIDEO_WIDTH,
            StreamDefaults.RTSP_SUB_VIDEO_HEIGHT,
            portrait,
        )
        if (desiredW != videoWidth || desiredH != videoHeight ||
            (subEncoder != null && (desiredSubW != subVideoWidth || desiredSubH != subVideoHeight))
        ) {
            synchronized(stateLock) {
                if (!running.get()) return
                val (lockedW, lockedH) = EncodedOrientationPolicy.orientedDimensions(
                    tierWidth,
                    tierHeight,
                    portraitOrientation,
                )
                if (lockedW != videoWidth || lockedH != videoHeight) {
                    reconfigureEncoderLocked(lockedW, lockedH)
                }
                val (lockedSubW, lockedSubH) = EncodedOrientationPolicy.orientedDimensions(
                    StreamDefaults.RTSP_SUB_VIDEO_WIDTH,
                    StreamDefaults.RTSP_SUB_VIDEO_HEIGHT,
                    portraitOrientation,
                )
                if (subEncoder != null && (lockedSubW != subVideoWidth || lockedSubH != subVideoHeight)) {
                    reconfigureSubEncoderLocked()
                }
            }
        }

        val encoder = activeEncoder ?: return
        if (encoder.isEncoderLagged()) {
            droppedFrames.incrementAndGet()
            return
        }

        val encodeW = videoWidth
        val encodeH = videoHeight
        val sub = subEncoder
        val subEncodeW = subVideoWidth
        val subEncodeH = subVideoHeight

        val effectiveWidth = if (rotation == 90 || rotation == 270) height else width
        val effectiveHeight = if (rotation == 90 || rotation == 270) width else height
        val overlayActive = overlayCompositor.overlayEnabled()
        val needsScale = effectiveWidth != encodeW || effectiveHeight != encodeH

        // Masks, text and the sub-stream all consume NV21.
        val codecInput = if (sub == null && !overlayActive && (rotation == 90 || rotation == 270)) {
            encoder.nv12Input
        } else {
            null
        }
        val transformStart = FrameTimingProbe.start()
        val expanded = if (needsScale && codecInput != null) {
            NeonRotation.tryRotateAndExpand(yuvData, width, height, rotation == 90, encodeW, encodeH, rotationScratch)
        } else null
        val nv12Input = if (!needsScale || expanded != null) codecInput else null
        var frameData: ByteArray
        val rotated: ByteArray
        if (sub == null && rotation != 0 && needsScale && expanded == null) {
            // Unsupported native layouts still use the single-pass NV21 transform.
            frameData = YuvConverter.rotateAndScaleNv21(yuvData, width, height, rotation, encodeW, encodeH)
            rotated = frameData
        } else {
            rotated = if (rotation == 90 || rotation == 180 || rotation == 270) {
                val buffer = when {
                    expanded != null -> expanded
                    nv12Input != null -> YuvConverter.rotateNv21ToNv12(yuvData, width, height, rotation, rotationScratch)
                    else -> YuvConverter.rotateNv21(yuvData, width, height, rotation, rotationScratch)
                }
                synchronized(stateLock) {
                    if (running.get()) rotationScratch = buffer
                }
                buffer
            } else {
                yuvData
            }
            frameData = if (needsScale && expanded == null) {
                // The hub encodes the CONFIGURED size in the frame's orientation,
                // whatever the camera's analysis resolution is: when the camera
                // aspect differs, the frame is aspect-filled onto encodeW x encodeH.
                YuvConverter.scaleNv21(rotated, effectiveWidth, effectiveHeight, encodeW, encodeH)
            } else {
                rotated
            }
        }

        transformTime.finish(transformStart)
        acceptedFrames.incrementAndGet()
        if (overlayActive) {
            val overlayStart = FrameTimingProbe.start()
            frameData = overlayCompositor.applyTo(frameData, encodeW, encodeH, now, frameData === yuvData)
            overlayTime.finish(overlayStart)
        }
        val submitStart = FrameTimingProbe.start()
        if (nv12Input != null) {
            nv12Input.encodeNv12(frameData, timestampNs)
        } else {
            encoder.encodeFrame(frameData, timestampNs)
        }
        submitTime.finish(submitStart)

        // The sub-stream's feed: the rotated frame aspect-filled onto the
        // orientation-matched VGA (640×480 or 480×640) size, encoded by its own
        // H.264 instance — one extra small-scale + small encode, only while
        // opted in and running. Scaled from [rotated], NOT from the possibly
        // re-scaled main frame.
        if (sub != null && !sub.isEncoderLagged()) {
            var subFrame = if (effectiveWidth != subEncodeW || effectiveHeight != subEncodeH) {
                YuvConverter.scaleNv21(
                    rotated,
                    effectiveWidth,
                    effectiveHeight,
                    subEncodeW,
                    subEncodeH,
                )
            } else {
                rotated
            }
            if (overlayActive) {
                subFrame = overlayCompositor.applyTo(
                    subFrame,
                    subEncodeW,
                    subEncodeH,
                    now,
                    subFrame === yuvData,
                )
            }
            sub.encodeFrame(subFrame, timestampNs)
        }
    }

    /** Live frame-rate change: updates pacer immediately and reconfigures live encoders' KEY_FRAME_RATE. */
    fun setFrameRate(fps: Int) {
        val effective = FrameTiming.effectiveFps(fps)
        if (effective == frameRate) return
        synchronized(stateLock) {
            if (effective == frameRate) return
            frameRate = effective
            if (running.get()) {
                reconfigureEncoderLocked(videoWidth, videoHeight)
                reconfigureSubEncoderLocked()
            }
        }
    }

    /**
     * The overlay settings land on the compositor — the next pushed frame
     * re-renders its cached strip (only when the rendered content actually
     * changed). Volatile retained-setter, like [setFrameRate].
     */
    fun setOverlaySettings(settings: OverlaySettings) {
        overlayCompositor.setOverlaySettings(settings)
    }

    /** Live bitrate change: MediaCodec `setParameters` now, retained for the next (re)configure. */
    fun setVideoBitrate(bitrate: Int) {
        videoBitrate = bitrate.coerceIn(StreamDefaults.VIDEO_BITRATE_MIN, StreamDefaults.VIDEO_BITRATE_MAX)
        if (running.get()) {
            activeEncoder?.setBitrate(videoBitrate)
        }
    }

    /** The live encoder target bitrate — the adaptive controller's current value, for surfaces that advertise it (ONVIF profiles). */
    fun currentVideoBitrate(): Int = videoBitrate

    /** The active oriented encode width (e.g. 720 in portrait 720p, 1280 in landscape). */
    fun currentVideoWidth(): Int = videoWidth

    /** The active oriented encode height (e.g. 1280 in portrait 720p, 720 in landscape). */
    fun currentVideoHeight(): Int = videoHeight

    /**
     * The encoded lane's measured-stream status (issue #25): the encoder
     * output's real bitrate and frame rate from the sliding window, next to
     * the configured target and the encode geometry. [running] is the
     * encoder-active truth ([running] flag AND a live encoder in the slot —
     * the self-heal window deliberately answers false), so /api/status folds
     * the whole block to null when nothing encodes.
     */
    fun encodedStreamStatus(): EncodedStreamStatus = EncodedStreamStatus(
        running = running.get() && activeEncoder != null,
        measuredBitrateKbps = encodedRateWindow.measuredBitrateKbps().toInt(),
        fps = encodedRateWindow.measuredFps(),
        targetBitrateKbps = videoBitrate / 1000,
        codec = activeVideoCodec.wireName,
        width = videoWidth,
        height = videoHeight,
    )

    /** The encoded lane's display status as /api/status publishes it. */
    data class EncodedStreamStatus(
        val running: Boolean,
        val measuredBitrateKbps: Int,
        val fps: Double,
        val targetBitrateKbps: Int,
        val codec: String,
        val width: Int,
        val height: Int,
    )

    /**
     * The persisted RTSP resolution lands on the hub's retained dimensions —
     * the size every incoming frame is aspect-filled onto ([YuvConverter.scaleNv21])
     * AND the encoder is configured at, independent of the camera's analysis
     * resolution. While stopped this is simply the next `configure`. While
     * running, a size change reconfigures the live encoder (stop → configure →
     * start, the hot-swap [setInputFormat] and [setVideoCodec] ride): MediaCodec
     * has no live `setParameters` for dimensions, and the frame path scales to
     * the new size on the very next frame, so an encoder left at the old
     * dimensions would fail every NV21→NV12 conversion. This is independent of
     * the RTSP output's NEEDS_RESTART, which rebuilds only the network/SDP side
     * and never touches this encoder. A same-size call is a no-op, so a settings
     * re-emission never churns a live pipeline; the fixed-VGA sub-encoder is
     * unaffected.
     */
    fun setVideoResolution(width: Int, height: Int) {
        if (width == tierWidth && height == tierHeight) return
        synchronized(stateLock) {
            if (width == tierWidth && height == tierHeight) return
            tierWidth = width
            tierHeight = height
            val (targetW, targetH) = EncodedOrientationPolicy.orientedDimensions(
                tierWidth,
                tierHeight,
                portraitOrientation,
            )
            if (running.get()) {
                reconfigureEncoderLocked(targetW, targetH)
            } else {
                videoWidth = targetW
                videoHeight = targetH
            }
        }
    }

    /** A new input format reconfigures the running encoder — hot-swap with reconfigure. */
    fun setInputFormat(format: RtspInputFormat) {
        if (format == inputFormat) return
        inputFormat = format
        synchronized(stateLock) {
            if (running.get()) {
                reconfigureEncoderLocked(videoWidth, videoHeight)
                reconfigureSubEncoderLocked()
            }
        }
    }

    /**
     * A codec change on a live pipeline reconfigures it: stop the current
     * encoder, select (lazily creating) the new codec's encoder, configure,
     * start, and kick it with a black frame for fresh CSD — the full
     * [RtspVideoCodec] swap, since nothing about the encode or wire path
     * hot-swaps across codecs. While stopped the value is simply retained
     * for the next start. A same-codec call is a no-op, so a settings
     * re-emission never churns a live pipeline.
     */
    fun setVideoCodec(codec: RtspVideoCodec) {
        if (codec == activeVideoCodec) return
        // The flip lands under the same lock as the reconfigure, so the old
        // encoder's stop and the field other readers see are ordered. An AU
        // drained mid-swap still carries its PRODUCING codec (the tagged
        // fan-out in [encoderForLocked]), never the live field's.
        synchronized(stateLock) {
            activeVideoCodec = codec
            if (running.get()) {
                reconfigureEncoderLocked(videoWidth, videoHeight)
            }
        }
    }

    /**
     * The dimension/input-format/codec reconfigure, ported from the RTSP
     * server's frame path: stop → configure → start, one retry, black frame
     * for CSD. Selects the encoder for the CURRENT codec, so a codec change
     * lands here too. A permanent failure stops the encoder AND nulls
     * [activeEncoder] — the stopped instance must not serve sps/pps/vps or
     * gate the retry — so a later refresh rebuilds through
     * [EncodedStreamPolicy.needsEncoderBuild] and the pipeline self-heals.
     */
    private fun reconfigureEncoderLocked(width: Int, height: Int) {
        videoWidth = width
        videoHeight = height
        activeEncoder?.stop()
        val encoder = encoderForLocked(activeVideoCodec)
        encoder.configure(width, height, videoBitrate, frameRate)
        encoder.setInputFormat(inputFormat)
        if (!encoder.start()) {
            Log.e(TAG, "Encoder restart at ${width}x${height} failed; retrying once")
            try {
                Thread.sleep(100)
            } catch (_: InterruptedException) {
            }
            if (!encoder.start()) {
                // running stays true (the sinks are still active), but the
                // dead encoder leaves the slot: the next refresh rebuilds.
                activeEncoder = null
                Log.e(TAG, "Encoder restart at ${width}x${height} failed permanently; frames skipped until next reconfigure")
                return
            }
        }
        activeEncoder = encoder
        encoder.submitBlackFrame()
        hlsSink.onStreamReconfigured()
        Log.d(TAG, "Encoder reconfigured to ${width}x${height} (${activeVideoCodec.wireName})")
    }

    /** Stop → configure → start on the live sub encoder (input-format / orientation changes); no-op while it is down. */
    private fun reconfigureSubEncoderLocked() {
        val encoder = subEncoder ?: return
        val (subW, subH) = EncodedOrientationPolicy.orientedDimensions(
            StreamDefaults.RTSP_SUB_VIDEO_WIDTH,
            StreamDefaults.RTSP_SUB_VIDEO_HEIGHT,
            portraitOrientation,
        )
        subVideoWidth = subW
        subVideoHeight = subH
        encoder.stop()
        encoder.configure(
            subW,
            subH,
            subBitrate(),
            frameRate,
        )
        encoder.setInputFormat(inputFormat)
        if (!encoder.start()) {
            subEncoder = null
            Log.e(TAG, "Sub-stream encoder restart failed; /sub stays idle until the next lifecycle change")
            return
        }
        encoder.submitBlackFrame()
    }

    // ── fan-out ──

    /**
     * The video fan-out. [producingCodec] is the codec that ENCODED these AUs,
     * not the live configured codec — during a codec swap an in-flight drain
     * must take the route of the encoder that produced it, or HEVC AUs would
     * land in the H.264-only RTMP path. HLS, WS and the HTTP TS muxer are codec-aware since
     * the HEVC muxer/config work: the TS muxers' PMT stream type flips with the
     * codec (manager-owned, alongside a ring/muxer reset), and the WS video route sends
     * an hvcC-style config message ('LCHC') — browser support for HEVC HLS is
     * effectively Safari-only, and the WS WebCodecs player must learn to
     * parse the hvcC record before HEVC frames decodable in Chrome land.
     */
    private fun fanOutVideo(producingCodec: RtspVideoCodec, nalUnits: List<EncodedNalUnit>) {
        if (nalUnits.isEmpty()) return
        outputTime.markOutput()
        // The measured-output sample lands BEFORE the fan-out: the AUs exist
        // and are about to be delivered — their bytes and cadence are the
        // encoder's output rate whatever the per-sink outcomes are.
        encodedRateWindow.record(nowMs(), nalUnits.sumOf { it.data.size }.toLong())
        fanOut("RTSP video") { rtspSink.feedVideo(nalUnits) }
        fanOut("HLS video") { hlsSink.feedVideo(nalUnits) }
        fanOut("WS video") { wsVideoSink(nalUnits) }
        // The HTTP TS muxer declares the producing codec in its PMT (H.264
        // or H.265), so — like HLS — it takes AUs of either codec.
        fanOut("TS video") { tsSink.feedVideo(nalUnits) }
        // RTMP and SRT have no usable H.265 mapping on this path (the
        // outputs refuse to start under H.265) — HEVC AUs would corrupt
        // their streams.
        if (producingCodec != RtspVideoCodec.H265) {
            fanOut("RTMP video") { rtmpSink.feedVideo(nalUnits) }
            fanOut("SRT video") { srtSink.feedVideo(nalUnits) }
        }
        if (preRollBuffer.isArmedOrCapturing()) {
            val producingEncoder = when (producingCodec) {
                RtspVideoCodec.H264 -> h264Encoder
                RtspVideoCodec.H265 -> h265Encoder
            }
            val cfg = EncodedPreRollBuffer.VideoConfig(
                codec = producingCodec,
                width = videoWidth,
                height = videoHeight,
                sps = producingEncoder?.sps,
                pps = producingEncoder?.pps,
                vps = producingEncoder?.vps,
            )
            preRollBuffer.onVideoFrame(nowUs(), nalUnits, cfg)
        }
    }

    private fun fanOutAudio(aacData: ByteArray) {
        if (aacData.isEmpty()) return
        if (preRollBuffer.isArmedOrCapturing() && preRollAudioWanted()) {
            val acfg = EncodedPreRollBuffer.AudioConfig(
                sampleRateHz = configuredSampleRateHz,
                channelCount = configuredChannelCount,
                audioSpecificConfig = aacEncoder.audioSpecificConfig,
            )
            preRollBuffer.onAudioFrame(nowUs(), aacData, acfg)
        }
        if (!streamAudioWanted()) return
        fanOut("RTSP audio") { rtspSink.feedAudio(aacData) }
        fanOut("HLS audio") { hlsSink.feedAudio(aacData) }
        fanOut("TS audio") { tsSink.feedAudio(aacData) }
        fanOut("RTMP audio") { rtmpSink.feedAudio(aacData) }
        fanOut("SRT audio") { srtSink.feedAudio(aacData) }
    }

    /** One isolated sink delivery: a broken consumer must never starve the others. */
    private inline fun fanOut(label: String, block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            Log.w(TAG, "$label fan-out failed", e)
        }
    }

    // ── EncodedSource: the RTSP server's SDP/keyframe seam ──
    //
    // sps/pps are the ACTIVE codec's SPS/PPS; vps is non-null only under
    // H.265, so the H.264 SDP path can never observe a stale VPS. Before the
    // first start and after a stop (no active encoder — [activeEncoder] is
    // null) everything answers null and requestKeyFrame no-ops — the same
    // shape as a started-but-CSD-less encoder.

    // Serialize the whole snapshot against main and sub encoder replacement.
    override fun videoParameters(sub: Boolean) = synchronized(stateLock) {
        super<EncodedSource>.videoParameters(sub)
    }

    override val sps: ByteArray?
        get() = activeEncoder?.sps

    override val pps: ByteArray?
        get() = activeEncoder?.pps

    override val vps: ByteArray?
        get() = activeEncoder?.vps

    override val videoCodec: RtspVideoCodec
        get() = activeVideoCodec

    override val audioSpecificConfig: ByteArray?
        get() = aacEncoder.audioSpecificConfig

    override fun requestKeyFrame() {
        activeEncoder?.requestKeyFrame()
    }

    // The sub-stream's EncodedSource answers: its own H.264 encoder's CSD and
    // keyframe requests, independent of the main codec's encoder.

    override val subSps: ByteArray?
        get() = subEncoder?.sps

    override val subPps: ByteArray?
        get() = subEncoder?.pps

    override fun requestSubKeyFrame() {
        subEncoder?.requestKeyFrame()
    }

    companion object {
        private const val TAG = "EncodedStreamHub"

        /** Minimum spacing between frame-path policy evaluations. */
        private const val FRAME_PATH_REFRESH_INTERVAL_MS = 500L

        /** The production MediaCodec encoders — the seam JVM tests substitute fakes for. */
        private val DEFAULT_ENCODER_FACTORY: (RtspVideoCodec) -> VideoEncoder = { codec ->
            when (codec) {
                RtspVideoCodec.H264 -> H264Encoder()
                RtspVideoCodec.H265 -> H265Encoder()
            }
        }
    }
}
