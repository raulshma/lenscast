package com.raulshma.lenscast.streaming.srt

import com.raulshma.lenscast.streaming.hls.TsPacketizer

/**
 * The per-session MPEG-TS muxer behind the SRT push: encoded H.264 access
 * units (Annex-B) and AAC frames in, SRT datagram payloads out — 188-byte TS
 * packets aligned to 7-per-datagram so a TS packet never straddles a UDP
 * datagram (the SRT/TS convention).
 *
 * Unlike the HLS ring's muxer this is a per-instance state machine: its own
 * continuity counters (a push session is one continuous transport stream)
 * and a PAT/PMT cadence — always ahead of the first AU and before every
 * keyframe, so a late listener decodes from the next GOP without waiting a
 * full PSI interval. The pure TS primitives (PES building, CRC, single
 * packet frames) stay the HLS muxer's shared core — this class owns only
 * the session state and the datagram slicing.
 *
 * PTS arrives from the publisher's session clock (the encoder's AUs carry no
 * capture stamps; a live push needs monotonic 90 kHz pacing, not absolute
 * time), and because the encoder ladder is progressive the DTS is the PTS.
 */
internal class SrtTsMuxer {

    private var patCc = 0
    private var pmtCc = 0
    private var videoCc = 0
    private var audioCc = 0

    /** Whether PSI (PAT+PMT) must precede the next write: on start and before keyframes. */
    private var psiDue = true

    /** Restarts a session's stream state (continuity counters + PSI cadence). */
    fun reset() {
        patCc = 0
        pmtCc = 0
        videoCc = 0
        audioCc = 0
        psiDue = true
    }

    /**
     * One video access unit → the datagram payloads carrying its TS packets
     * (and a PAT/PMT prefix when due). Empty NAL lists yield no bytes.
     */
    fun videoAccessUnit(nalUnits: List<ByteArray>, pts90k: Long, isKeyFrame: Boolean): List<ByteArray> {
        if (nalUnits.isEmpty()) return emptyList()
        if (isKeyFrame) psiDue = true
        val prefix = if (psiDue) psi() else ByteArray(0)
        val pes = TsPacketizer.buildPes(
            streamId = 0xE0,
            payload = TsPacketizer.annexB(nalUnits),
            pts90k = pts90k,
            dts90k = pts90k,
        )
        psiDue = false
        return sliceDatagrams(prefix + TsPacketizer.packetizePayload(TsPacketizer.PID_VIDEO, pes, pcr90k = null, ::nextVideoCc))
    }

    /** One AAC raw frame → the datagram payloads carrying its TS packets. */
    fun audioFrame(aacData: ByteArray, pts90k: Long): List<ByteArray> {
        if (aacData.isEmpty()) return emptyList()
        val pes = TsPacketizer.buildPes(
            streamId = 0xC0,
            payload = aacData,
            pts90k = pts90k,
            dts90k = pts90k,
        )
        return sliceDatagrams(TsPacketizer.packetizePayload(TsPacketizer.PID_AUDIO, pes, pcr90k = null, ::nextAudioCc))
    }

    /**
     * PAT + PMT packets (the PMT declares H.264 video + AAC audio, the only
     * push codec). The PAT body is the shared [TsPacketizer.patSection]
     * builder; the per-session continuity counters stay local because each
     * push session is its own transport stream.
     */
    private fun psi(): ByteArray =
        TsPacketizer.packetizePayload(TsPacketizer.PID_PAT, TsPacketizer.sectionWithCrc(TsPacketizer.patSection()), pcr90k = null, ::nextPatCc) +
            TsPacketizer.packetizePayload(TsPacketizer.PID_PMT, TsPacketizer.sectionWithCrc(pmtSection()), pcr90k = null, ::nextPmtCc)

    /**
     * The PMT section body: video PID (H.264) + audio PID (AAC). Kept local
     * instead of [TsPacketizer.pmtSection]: it declares PCR_PID 0x1000 (the
     * PMT PID itself, via the 0xF0 0x00 bytes) but emits no PCR packets —
     * push receivers clock from arrival, and this framing is
     * device-validated as-is.
     */
    private fun pmtSection(): ByteArray = byteArrayOf(
        0x02, 0xB0.toByte(), 0x17, 0x00, 0x01, 0xC1.toByte(), 0x00, 0x00,
        0xF0.toByte(), 0x00.toByte(),
        TsPacketizer.STREAM_TYPE_H264.toByte(), 0xE1.toByte(), 0x00.toByte(), 0xF0.toByte(), 0x00.toByte(),
        TsPacketizer.STREAM_TYPE_AAC.toByte(), 0xE1.toByte(), 0x01.toByte(), 0xF0.toByte(), 0x00.toByte(),
    )

    private fun sliceDatagrams(tsBytes: ByteArray): List<ByteArray> {
        if (tsBytes.isEmpty()) return emptyList()
        // tsBytes is always a whole number of 188-byte TS packets, so every
        // datagram (and the final partial one) carries whole TS packets — no
        // TS packet ever straddles a UDP datagram boundary.
        val count = (tsBytes.size + SrtPacket.DATA_PAYLOAD_BYTES - 1) / SrtPacket.DATA_PAYLOAD_BYTES
        val out = ArrayList<ByteArray>(count)
        var offset = 0
        while (offset < tsBytes.size) {
            val end = minOf(offset + SrtPacket.DATA_PAYLOAD_BYTES, tsBytes.size)
            out.add(tsBytes.copyOfRange(offset, end))
            offset = end
        }
        return out
    }

    private fun nextPatCc(): Int = patCc++
    private fun nextPmtCc(): Int = pmtCc++
    private fun nextVideoCc(): Int = videoCc++
    private fun nextAudioCc(): Int = audioCc++
}
