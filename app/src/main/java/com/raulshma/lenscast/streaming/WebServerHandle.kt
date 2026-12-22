package com.raulshma.lenscast.streaming

import com.raulshma.lenscast.streaming.rtsp.EncodedNalUnit

/**
 * The live web transport as [WebTransport] drives it. [StreamingServer]
 * implements it — the interface adds no members the server does not already
 * expose, so the transport's swap seam costs the real server nothing — and
 * JVM tests substitute a fake that records the calls
 * ([com.raulshma.lenscast.streaming.WebTransportTest]).
 *
 * The media/client members carry no-op defaults so a fake only needs what
 * its test exercises (the [RtspServerHandle] pattern): the replace-cycle
 * tests drive [startServer]/[stopServer]/[notifyTransportSwitch] alone.
 */
internal interface WebServerHandle {
    /**
     * Binds and serves. False when the start failed — the port may still be
     * held (NanoHTTPD binds on its server thread before the call reports the
     * failure), so [stopServer] must run for a failed attempt too.
     */
    fun startServer(): Boolean

    /**
     * Releases the socket. Safe on an instance whose start was attempted but
     * failed (the "stop before the next bind" recovery), and a no-op on a
     * cleanly-stopped one.
     */
    fun stopServer()

    /**
     * Tells every open dashboard that the listener about to replace this one
     * speaks [scheme] (http/https), so the page can reload onto it instead of
     * sitting on a dead socket after a TLS toggle. True when the notice was
     * queued for at least one dashboard.
     */
    fun notifyTransportSwitch(scheme: String): Boolean

    /** One rendered M-JPEG frame in (no-op while no viewer is pulling). */
    fun updateFrame(jpeg: ByteArray) {}

    /** The connected MJPEG client count (0 on a fake that does not track viewers). */
    fun getClientCount(): Int = 0

    /**
     * The connected HTTP viewer ids (MJPEG `/stream` plus muxed-TS
     * `/stream.ts`), for the Web API's clients list. Note the deliberate
     * asymmetry with [getClientCount], which stays the MJPEG count the
     * frame path budgets by.
     */
    fun httpClientIds(): List<String> = emptyList()

    /** The connected HTTP viewers' addresses by id (issue #41); a fake that tracks none answers empty. */
    fun httpClientAddresses(): Map<String, String> = emptyMap()

    /** True kick: close one HTTP viewer by id (`ts_N` routes to the TS pump); false when no such client. */
    fun kickHttpClient(clientId: String): Boolean = false

    /** The web-stream toggle lands on the MJPEG and TS pumps (a stopped pump serves 404s). */
    fun setWebStreamingEnabled(enabled: Boolean) {}

    /** The stale-client reap toggle lands on both live HTTP pumps (issue #38). */
    fun setHttpStaleReapEnabled(enabled: Boolean) {}

    /** The encoded hub's WS video fan-out (same-port `/ws/video` clients); no-op while stopped. */
    fun feedVideo(nalUnits: List<EncodedNalUnit>) {}

    /** Live `/ws/video` client count — the encoded-stream policy's WS input. */
    fun videoClientCount(): Int = 0

    /** The encoded hub's muxed-TS fan-out (`/stream.ts` viewers); no-op while stopped. */
    fun feedTsVideo(nalUnits: List<EncodedNalUnit>) {}

    /** The encoded hub's muxed-TS audio fan-out; no-op while stopped. */
    fun feedTsAudio(aacData: ByteArray) {}

    /** Live `/stream.ts` viewer count — the encoded-stream policy's TS input. */
    fun tsStreamClientCount(): Int = 0

    /** Codec flip: restart the muxed-TS stream state (the HLS ring reset's TS twin); no-op on a fake. */
    fun resetTsStream() {}

    /**
     * The hub-latched AAC format for the muxed-TS pump's ADTS framing,
     * pushed when the audio encode (re)attaches; no-op on a fake.
     */
    fun setTsAudioFormat(sampleRateHz: Int, channelCount: Int) {}
}
