package com.raulshma.lenscast.streaming.rtsp

import com.raulshma.lenscast.core.Base64Codec

/**
 * Pure SDP generation for the RTSP DESCRIBE response — the buildSdp body,
 * byte-identical. The server supplies the live encoder state (the active
 * codec's parameter sets, AAC AudioSpecificConfig) plus the connection
 * details; everything else — the fmtp line, the AAC config hex with its
 * [AacFormat] fallback, the line order — is owned here so it is JVM-tested.
 *
 * [RtspUriPolicy.DEFAULT_STREAM_PATH] is never used as a media-section
 * control target: a relative control resolves against the DESCRIBE response's
 * Content-Base (`rtsp://host:port/stream/`), so `a=control:stream` resolved
 * to `/stream/stream` — a URL the SETUP grammar rejects with 404, which
 * every RFC 2326 §C.1.1 client (VLC/live555, FFmpeg) hit before any media
 * flowed. Both streams' video track therefore advertises the track-level
 * `trackID=0` (the audio's `trackID=1` twin), and the stream distinction
 * lives entirely in the Content-Base the server attaches. [addressType]
 * (`IP4`/`IP6`) selects the origin/connection address family for the
 * advertised host.
 */
object SdpBuilder {

    fun build(
        sessionId: String,
        ip: String,
        videoBitrate: Int,
        audioEnabled: Boolean,
        audioSampleRateHz: Int,
        audioChannelCount: Int,
        sps: ByteArray?,
        pps: ByteArray?,
        audioSpecificConfig: ByteArray?,
        codec: RtspVideoCodec = RtspVideoCodec.H264,
        vps: ByteArray? = null,
        addressType: String = "IP4",
    ): String {
        val spsBase64 = sps?.let { Base64Codec.encode(it) }
        val ppsBase64 = pps?.let { Base64Codec.encode(it) }
        val videoLines = when (codec) {
            RtspVideoCodec.H264 -> listOf(
                "a=rtpmap:96 H264/90000",
                "a=fmtp:96 " + H264NalParser.buildFmtp(
                    H264NalParser.profileLevelId(sps),
                    spsBase64,
                    ppsBase64
                ),
            )
            // RFC 7798 §7.1: the fmtp carries the base64 sprop triple. When
            // the parameter sets are not learned yet the whole line is
            // omitted — there is no other H.265 fmtp attribute to carry
            // (H.264 keeps its line and drops only its sprop).
            RtspVideoCodec.H265 -> buildList {
                add("a=rtpmap:96 H265/90000")
                H265NalParser.buildFmtp(
                    vps?.let { Base64Codec.encode(it) },
                    spsBase64,
                    ppsBase64,
                )?.let { add("a=fmtp:96 $it") }
            }
        }
        val connectionAddress = RtspAddressing.connectionAddress(addressType)

        // RFC 4566 §5 requires CRLF line endings; tinyCam splits strictly on
        // \r\n and finds no media track when fed bare LF lines.
        return buildString {
            fun line(value: String) = append(value).append("\r\n")

            line("v=0")
            line("o=- $sessionId 1 IN $addressType $ip")
            line("s=LensCast Camera Stream")
            line("t=0 0")
            line("a=tool:LensCast")
            line("a=type:broadcast")
            line("a=control:*")
            line("a=range:npt=0-")
            line("m=video 0 RTP/AVP 96")
            line("c=IN $addressType $connectionAddress")
            line("b=AS:${videoBitrate / 1000}")
            for (videoLine in videoLines) {
                line(videoLine)
            }
            line("a=control:trackID=${RtspUriPolicy.VIDEO_TRACK_ID}")

            if (audioEnabled) {
                // No live ASC yet (DESCRIBE raced the encoder start): derive the
                // fallback from the actual rate/channel count so a mono default
                // never advertises the old hardcoded stereo bytes.
                val configHex = if (audioSpecificConfig != null && audioSpecificConfig.size >= 2) {
                    AacFormat.bytesToHex(audioSpecificConfig.copyOfRange(0, 2))
                } else {
                    AacFormat.fallbackAscHex(audioSampleRateHz, audioChannelCount)
                }

                line("m=audio 0 RTP/AVP 97")
                line("c=IN $addressType $connectionAddress")
                line("a=rtpmap:97 mpeg4-generic/$audioSampleRateHz/$audioChannelCount")
                line("a=fmtp:97 streamtype=5;profile-level-id=1;mode=AAC-hbr;sizelength=13;indexlength=3;indexdeltalength=3;config=$configHex")
                line("a=control:trackID=${RtspUriPolicy.AUDIO_TRACK_ID}")
            }
        }
    }
}
