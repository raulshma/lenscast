package com.raulshma.lenscast.streaming

/**
 * The pure start/stop verdict for the shared H.264/AAC encode pipeline
 * ([EncodedStreamHub]): the pipeline runs whenever ANY encoded sink is
 * active — the RTSP output, the RTMP push output, a requested HLS ring, or
 * WS video and muxed-TS viewers on a live web output. This is the decision that used to
 * live implicitly in "pushFrameToRtsp no-ops unless the RTSP output is
 * active", which left HLS and WS video without a source whenever RTSP was off.
 */
object EncodedStreamPolicy {

    enum class SubState(val wireName: String) {
        DISABLED("disabled"), IDLE("idle"), UNAVAILABLE("encoderUnavailable"),
        WAITING("awaitingParameters"), READY("ready");

        companion object {
            fun fromWire(value: String?): SubState? = entries.firstOrNull { it.wireName == value }
        }
    }

    fun subState(enabled: Boolean, running: Boolean, encoder: Boolean, parameters: Boolean): SubState = when {
        !enabled -> SubState.DISABLED
        !running -> SubState.IDLE
        !encoder -> SubState.UNAVAILABLE
        !parameters -> SubState.WAITING
        else -> SubState.READY
    }

    /** The sink-activity snapshot the verdict reads. */
    data class Inputs(
        val webActive: Boolean,
        val rtspActive: Boolean,
        val hlsRequested: Boolean,
        val wsVideoClients: Int,
        /** The RTMP push output is live (connecting or connected) — its own encode trigger. */
        val rtmpActive: Boolean,
        /** The SRT push output is live — the RTMP push's twin encode trigger. */
        val srtActive: Boolean = false,
        /** Motion pre-event ring buffering is armed — keeps the shared encode running with no viewer. */
        val preRecordingArmed: Boolean = false,
        /**
         * Live `/stream.ts` muxed-TS viewers on a live web output — the WS
         * term's twin: a connected viewer is its own encode trigger, and a
         * stopped web output starves both lanes alike (the viewers still
         * connected then end through the pumps' stale reap).
         */
        val tsStreamClients: Int = 0,
    )

    fun shouldRun(inputs: Inputs): Boolean =
        inputs.rtspActive || inputs.rtmpActive || inputs.srtActive || inputs.hlsRequested ||
            (inputs.webActive && (inputs.wsVideoClients > 0 || inputs.tsStreamClients > 0)) ||
            inputs.preRecordingArmed

    /**
     * The hub's audio (re)attach verdict: a capture that is running wins a
     * fresh subscriber pipe + encoder start unless a healthy encoder is
     * already attached to the same capture format. A running encoder whose
     * format drifted (bitrate/channels/sample rate changed) reattaches — the
     * hub's version of the RTSP output's audio restart ladder.
     */
    fun shouldAttachAudio(
        aacRunning: Boolean,
        captureRunning: Boolean,
        formatMatches: Boolean,
    ): Boolean = captureRunning && !(aacRunning && formatMatches)

    /**
     * The hub's (re)build verdict: the start path must build (or rebuild) the
     * video encoder whenever the pipeline is not running, AND whenever it
     * runs without a live encoder. The second half is the reconfigure wedge:
     * a permanent reconfigure failure used to return with `running` still
     * true and [activeEncoder] pointing at the STOPPED encoder, so the
     * frame-path refresh (≤500ms) saw "running" and never rebuilt — every
     * encoded sink stayed black while the hub answered live. A nulled
     * encoder (permanent failure, or stop) with sinks still active must
     * rebuild on the next refresh.
     */
    fun needsEncoderBuild(running: Boolean, encoderLive: Boolean): Boolean = !running || !encoderLive
}
