package com.raulshma.lenscast.streaming

import com.raulshma.lenscast.streaming.hls.TsPacketizer

/**
 * The per-pump MPEG-TS muxer behind the muxed HTTP live stream
 * (`/stream.ts`): encoded access units in, a continuous TS byte stream out —
 * PAT/PMT PSI, Annex-B video PES with PCR, and ADTS AAC PES.
 *
 * Modeled on [com.raulshma.lenscast.streaming.srt.SrtTsMuxer]: per-instance
 * continuity counters (one continuous transport stream per pump, fanned to
 * every viewer unchanged) and a PSI cadence — PAT+PMT ahead of the first AU,
 * before every keyframe, and periodically in between ([PSI_INTERVAL_90K]),
 * so a viewer joining mid-GOP learns the program layout within one interval
 * instead of waiting out the GOP. The pure TS primitives (PES building,
 * ADTS header, PSI sections, Annex-B framing, PSI CRC) stay the HLS muxer's
 * shared core in [TsPacketizer]; this class owns only session state.
 *
 * Two differences from the SRT muxer, both owed to plain-HTTP players
 * (VLC, ffmpeg, tinyCam): AAC is ADTS-framed (stream type 0x0F), and the
 * first video packet of each AU carries a PCR on the video PID the PMT
 * names as PCR_PID, so receivers clock their decoders from the stream
 * itself instead of arrival times.
 */
internal class LiveTsMuxer(
    /** Whether the PMT declares the AAC track — read at every PSI emission, so a mid-stream audio toggle lands at the next one. */
    private val audioDeclared: () -> Boolean = { true },
) {

    private var patCc = 0
    private var pmtCc = 0
    private var videoCc = 0
    private var audioCc = 0

    /** PTS of the newest PSI emission — the periodic cadence's reference; null on start/reset, which forces PSI. */
    private var lastPsiPts90k: Long? = null

    /** 5-bit PSI version; bumped when the declared video stream type or AAC declaration changes. */
    private var pmtVersion = 0
    private var lastPmtStreamType: Int? = null
    private var lastPmtAudioDeclared: Boolean? = null

    /**
     * Restarts the stream state (continuity counters + PSI cadence) after a
     * codec flip: the next keyframe reopens with fresh PSI. The PMT version
     * deliberately survives the reset so the flip's PSI still bumps it.
     */
    fun reset() {
        patCc = 0
        pmtCc = 0
        videoCc = 0
        audioCc = 0
        lastPsiPts90k = null
    }

    /**
     * One video access unit → its TS packets (PAT/PMT prefix when due).
     * Empty NAL lists yield no bytes.
     */
    fun videoAccessUnit(nalUnits: List<ByteArray>, pts90k: Long, isKeyFrame: Boolean): ByteArray {
        if (nalUnits.isEmpty()) return ByteArray(0)
        val lastPsi = lastPsiPts90k
        val prefix = if (isKeyFrame || lastPsi == null || pts90k - lastPsi >= PSI_INTERVAL_90K) {
            lastPsiPts90k = pts90k
            psi()
        } else {
            ByteArray(0)
        }
        val pes = TsPacketizer.buildPes(
            streamId = 0xE0,
            payload = TsPacketizer.annexB(nalUnits),
            pts90k = pts90k,
            dts90k = pts90k,
        )
        return prefix + TsPacketizer.packetizePayload(TsPacketizer.PID_VIDEO, pes, pts90k) { videoCc++ }
    }

    /**
     * One raw AAC frame → ADTS-framed TS packets. The ADTS header is built
     * from the encoder's sample rate / channel count, exactly as the HLS
     * muxer frames the same frames.
     */
    fun audioFrame(
        aacData: ByteArray,
        pts90k: Long,
        sampleRateHz: Int,
        channelCount: Int,
    ): ByteArray {
        if (aacData.isEmpty()) return ByteArray(0)
        val header = TsPacketizer.adtsHeader(aacData.size, sampleRateHz, channelCount)
        val pes = TsPacketizer.buildPes(
            streamId = 0xC0,
            payload = header + aacData,
            pts90k = pts90k,
            dts90k = pts90k,
        )
        return TsPacketizer.packetizePayload(TsPacketizer.PID_AUDIO, pes, pcr90k = null) { audioCc++ }
    }

    /**
     * PAT + PMT packets, the pair every AU burst may be prefixed with. Each
     * payload opens with the mandatory PSI pointer_field (0), which demuxers
     * skip before the section — the HLS muxer's [TsPacketizer.pat] framing.
     */
    private fun psi(): ByteArray =
        TsPacketizer.packetizePayload(TsPacketizer.PID_PAT, byteArrayOf(0x00) + TsPacketizer.sectionWithCrc(TsPacketizer.patSection()), null) { patCc++ } +
            TsPacketizer.packetizePayload(TsPacketizer.PID_PMT, byteArrayOf(0x00) + TsPacketizer.sectionWithCrc(pmtSection()), null) { pmtCc++ }

    /**
     * The PMT section body via the shared builder: the video stream type
     * follows the manager-owned codec state
     * ([TsPacketizer.currentVideoStreamType]), the AAC entry follows
     * [audioDeclared], and a change to either bumps the PSI version so
     * receivers re-read the declaration instead of trusting the old one
     * (an AAC entry appearing/disappearing at an unchanged version is
     * invisible to demuxers that cache the PMT by version).
     */
    private fun pmtSection(): ByteArray {
        val streamType = TsPacketizer.currentVideoStreamType()
        val declaredAudio = audioDeclared()
        val declarationChanged =
            (lastPmtStreamType != null && lastPmtStreamType != streamType) ||
                (lastPmtAudioDeclared != null && lastPmtAudioDeclared != declaredAudio)
        if (declarationChanged) {
            pmtVersion = (pmtVersion + 1) and 0x1F
        }
        lastPmtStreamType = streamType
        lastPmtAudioDeclared = declaredAudio
        return TsPacketizer.pmtSection(streamType, pmtVersion, declaredAudio)
    }

    private companion object {
        /** Periodic PSI cadence in 90 kHz ticks: 500 ms — a fraction of the 2 s GOP, a few packets per second. */
        const val PSI_INTERVAL_90K = 45_000L
    }
}
