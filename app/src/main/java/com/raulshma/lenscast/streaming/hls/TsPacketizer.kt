package com.raulshma.lenscast.streaming.hls

import com.raulshma.lenscast.core.StreamDefaults
import java.io.ByteArrayOutputStream

/**
 * Minimal MPEG-TS muxer shared by the HLS ring, the live `/stream.ts` pump
 * and the SRT push: PAT + PMT + H.264/HEVC video PES + ADTS AAC
 * audio PES. Pure over ByteArrays, JVM-tested for sync byte, packet size,
 * continuity wrap, adaptation-field stuffing and ADTS framing.
 *
 * Two framing rules players enforce and a naive muxer gets wrong:
 *  - A TS packet whose payload does not fill the 184-byte body must declare an
 *    adaptation field and stuff it with 0xFF; writing the padding as payload
 *    appends garbage to the elementary stream.
 *  - AAC in TS (stream type 0x0F) is ADTS-framed. The shared encode hands raw
 *    AAC (correct for RTSP's RFC 3640 and RTMP's FLV tags), so the ADTS header
 *    is built here from the encoder's sample rate / channel count.
 */
object TsPacketizer {
    const val TS_PACKET_SIZE = 188
    const val SYNC_BYTE: Byte = 0x47
    const val PID_PAT = 0x0000
    const val PID_PMT = 0x1000
    const val PID_VIDEO = 0x0100
    const val PID_AUDIO = 0x0101
    const val STREAM_TYPE_H264 = 0x1B
    const val STREAM_TYPE_HEVC = 0x24
    const val STREAM_TYPE_AAC = 0x0F

    /** Adaptation field carrying a PCR: length byte + flags byte + 6 PCR bytes. */
    private const val PCR_FIELD_BYTES = 8

    /** Payload bytes in a packet without an adaptation field. */
    private const val MAX_PAYLOAD = TS_PACKET_SIZE - 4

    private val annexBStartCode = byteArrayOf(0, 0, 0, 1)

    /** H.264 access-unit delimiter NAL (type 9, primary_pic_type 7) — see [annexB]. */
    private val AUD_NAL = byteArrayOf(0x09, 0xF0.toByte())

    private var patCc = 0
    private var pmtCc = 0
    private var videoCc = 0
    private var audioCc = 0

    // The video stream type the PMT declares. The muxer is stateless over the
    // elementary-stream bytes (Annex-B framing is identical for both codecs),
    // so only the PMT is codec-aware. The flip is manager-owned and must ride
    // an HlsManager.reset() — segments from both codecs must never share a ring.
    @Volatile private var videoStreamType: Int = STREAM_TYPE_H264

    fun setVideoStreamType(streamType: Int) {
        videoStreamType = streamType
    }

    fun currentVideoStreamType(): Int = videoStreamType

    fun reset() {
        patCc = 0
        pmtCc = 0
        videoCc = 0
        audioCc = 0
    }

    /** One video access unit (Annex-B NALUs) → TS packets with 90kHz [pts]. */
    fun videoAuToTs(nalus: List<ByteArray>, pts90k: Long): ByteArray {
        val pes = buildPes(0xE0, annexB(nalus), pts90k, pts90k)
        return packetizePes(PID_VIDEO, pes, pts90k)
    }

    internal fun pat(): ByteArray {
        // The leading pointer_field (0) is mandatory on a payload-unit-start
        // PSI packet — demuxers skip 1 + pointer_field bytes before the section.
        return tsPacket(PID_PAT, byteArrayOf(0x00) + sectionWithCrc(patSection()), payloadStart = true, cc = patCc++ and 0x0F)
    }

    internal fun pmt(): ByteArray =
        tsPacket(
            PID_PMT,
            byteArrayOf(0x00) + sectionWithCrc(pmtSection(videoStreamType, version = 0, includeAudio = true)),
            payloadStart = true,
            cc = pmtCc++ and 0x0F,
        )

    /** PAT section body (before CRC): program 1 → PMT PID. Shared by every TS muxer that declares this program. */
    internal fun patSection(): ByteArray = byteArrayOf(
        0x00, 0xB0.toByte(), 0x0D, 0x00, 0x01, 0xC1.toByte(), 0x00, 0x00,
        0x00, 0x01, 0xF0.toByte(), 0x00.toByte(),
    )

    /**
     * PMT section body (before CRC): [videoStreamType] on PID_VIDEO, AAC on
     * PID_AUDIO when [includeAudio], PCR_PID on the video PID — the only PID
     * carrying PCR fields. [version] is the 5-bit PSI version: one-shot
     * segment writers pass 0; a continuous-stream muxer bumps it when the
     * declaration changes so receivers notice. The section_length covers
     * every following byte including the CRC, so it shrinks without audio.
     */
    internal fun pmtSection(videoStreamType: Int, version: Int, includeAudio: Boolean): ByteArray {
        val sectionLength = 23 - if (includeAudio) 0 else 5
        val head = byteArrayOf(
            0x02, 0xB0.toByte(), sectionLength.toByte(), 0x00, 0x01,
            (0xC1 or ((version and 0x1F) shl 1)).toByte(), 0x00, 0x00,
            0xE1.toByte(), 0x00.toByte(),
            0xF0.toByte(), 0x00.toByte(),
            videoStreamType.toByte(), 0xE1.toByte(), 0x00.toByte(), 0xF0.toByte(), 0x00.toByte(),
        )
        if (!includeAudio) return head
        return head + byteArrayOf(
            STREAM_TYPE_AAC.toByte(), 0xE1.toByte(), 0x01.toByte(), 0xF0.toByte(), 0x00.toByte(),
        )
    }

    /**
     * Annex-B framing: a 4-byte start code ahead of each NAL unit, concatenated.
     *
     * An access-unit delimiter (AUD, NAL type 9) leads every AU that carries a
     * VCL NAL (slice types 1–5): media3's H.264 reader only delimits samples
     * reliably with AUDs present — without them a live TS join parks in
     * BUFFERING forever with zero samples buffered (verified on device against
     * the companion viewer; ffmpeg's muxer writes AUDs the same way). Skipped
     * under the HEVC declaration, whose 2-byte NAL header would make the
     * H.264 AUD a corrupt unit.
     */
    internal fun annexB(nalUnits: List<ByteArray>): ByteArray {
        val aud = videoStreamType == STREAM_TYPE_H264 &&
            nalUnits.any { it.isNotEmpty() && (it[0].toInt() and 0x1F) in 1..5 }
        var size = if (aud) annexBStartCode.size + AUD_NAL.size else 0
        for (nal in nalUnits) size += annexBStartCode.size + nal.size
        val out = ByteArray(size)
        var offset = 0
        if (aud) {
            annexBStartCode.copyInto(out, offset)
            offset += annexBStartCode.size
            AUD_NAL.copyInto(out, offset)
            offset += AUD_NAL.size
        }
        for (nal in nalUnits) {
            annexBStartCode.copyInto(out, offset)
            nal.copyInto(out, offset + annexBStartCode.size)
            offset += annexBStartCode.size + nal.size
        }
        return out
    }

    /** One raw AAC frame → ADTS-framed TS packets with 90kHz [pts90k]. */
    fun audioFrameToTs(
        aacData: ByteArray,
        pts90k: Long,
        sampleRateHz: Int = StreamDefaults.AUDIO_SAMPLE_RATE_HZ,
        channelCount: Int = StreamDefaults.AUDIO_CHANNELS,
    ): ByteArray {
        val header = adtsHeader(aacData.size, sampleRateHz, channelCount)
        val pes = allocatePes(0xC0, header.size + aacData.size, pts90k, pts90k)
        header.copyInto(pes, PES_HEADER_SIZE)
        aacData.copyInto(pes, PES_HEADER_SIZE + header.size)
        return packetizePes(PID_AUDIO, pes, pts90k)
    }

    /**
     * One payload (section or PES) → its 188-byte TS packets, the caller's
     * [nextCc] advancing per packet. When [pcr90k] is set the first packet
     * reserves the PCR's 8 adaptation bytes, so its payload chunk shrinks by
     * the same amount. The continuous-stream muxers (live HTTP TS, SRT push)
     * share this loop; the HLS ring's [packetizePes] stays separate because
     * it writes into a preallocated segment buffer under the singleton's own
     * counters and PSI prefix.
     */
    internal fun packetizePayload(pid: Int, payload: ByteArray, pcr90k: Long?, nextCc: () -> Int): ByteArray {
        val out = ByteArrayOutputStream(payload.size + 2 * TS_PACKET_SIZE)
        var offset = 0
        var first = true
        while (offset < payload.size || first) {
            val limit = if (first && pcr90k != null) MAX_PAYLOAD - PCR_FIELD_BYTES else MAX_PAYLOAD
            val end = minOf(offset + limit, payload.size)
            val chunk = payload.copyOfRange(offset, end)
            out.write(
                tsPacket(
                    pid, chunk,
                    payloadStart = first,
                    cc = nextCc() and 0x0F,
                    pcr90k = if (first) pcr90k else null,
                )
            )
            offset += chunk.size
            first = false
        }
        return out.toByteArray()
    }

    /**
     * Splits one PES into TS packets: the first carries the payload-unit-start
     * indicator (and, on video's first packet, a PCR), the last stuffs its unused body through
     * an adaptation field instead of leaking padding into the stream.
     */
    private fun packetizePes(pid: Int, pes: ByteArray, pts90k: Long): ByteArray {
        // Video starts with PAT + PMT and reserves eight bytes in the first
        // payload packet for the PCR. Write directly into the final AU.
        val video = pid == PID_VIDEO
        val prefixPackets = if (video) 2 else 0
        val bodyBytes = pes.size + if (video) PCR_FIELD_BYTES else 0
        val packetCount = (bodyBytes + MAX_PAYLOAD - 1) / MAX_PAYLOAD
        val out = ByteArray((prefixPackets + packetCount) * TS_PACKET_SIZE)
        if (video) {
            pat().copyInto(out)
            pmt().copyInto(out, TS_PACKET_SIZE)
        }
        var offset = 0
        repeat(packetCount) { index ->
            val pcr = if (video && index == 0) pts90k else null
            val limit = if (pcr != null) MAX_PAYLOAD - PCR_FIELD_BYTES else MAX_PAYLOAD
            val size = minOf(limit, pes.size - offset)
            writePacket(out, (prefixPackets + index) * TS_PACKET_SIZE, pid, pes, offset, size,
                payloadStart = index == 0, cc = nextCc(pid), pcr90k = pcr)
            offset += size
        }
        return out
    }

    private fun nextCc(pid: Int): Int = when (pid) {
        PID_VIDEO -> videoCc++ and 0x0F
        PID_AUDIO -> audioCc++ and 0x0F
        else -> 0
    }

    internal fun buildPes(streamId: Int, payload: ByteArray, pts90k: Long, dts90k: Long): ByteArray {
        val pes = allocatePes(streamId, payload.size, pts90k, dts90k)
        payload.copyInto(pes, PES_HEADER_SIZE)
        return pes
    }

    private const val PES_HEADER_SIZE = 19

    private fun allocatePes(streamId: Int, payloadSize: Int, pts90k: Long, dts90k: Long): ByteArray {
        val pes = ByteArray(PES_HEADER_SIZE + payloadSize)
        pes[2] = 1
        pes[3] = streamId.toByte()
        // Unbounded length is legal only for video. Audio counts all bytes
        // following the length field, including the 13 remaining header bytes.
        val length = if (streamId == 0xE0) 0 else payloadSize + 13
        pes[4] = (length shr 8).toByte()
        pes[5] = length.toByte()
        pes[6] = 0x80.toByte()
        pes[7] = 0xC0.toByte()
        pes[8] = 10
        ptsBytes(pts90k, 0x30).copyInto(pes, 9)
        ptsBytes(dts90k, 0x10).copyInto(pes, 14)
        return pes
    }

    internal fun ptsBytes(value: Long, prefix: Int): ByteArray {
        val v = value and 0x1FFFFFFFFL
        return byteArrayOf(
            ((prefix or ((v shr 29) and 0x0E).toInt() or 0x01)).toByte(),
            ((v shr 22) and 0xFF).toByte(),
            ((((v shr 14) and 0xFE).toInt() or 0x01)).toByte(),
            ((v shr 7) and 0xFF).toByte(),
            ((((v shl 1) and 0xFE).toInt() or 0x01)).toByte(),
        )
    }

    /** The 6-byte PCR field: 33-bit 90kHz base + 9-bit 27MHz extension (0). */
    internal fun pcrBytes(pts90k: Long): ByteArray {
        val base = pts90k and 0x1FFFFFFFFL
        return byteArrayOf(
            ((base shr 25) and 0xFF).toByte(),
            ((base shr 17) and 0xFF).toByte(),
            ((base shr 9) and 0xFF).toByte(),
            ((base shr 1) and 0xFF).toByte(),
            (((base and 1) shl 7) or 0x7E).toByte(),
            0x00.toByte(),
        )
    }

    /** The 7-byte ADTS header (no CRC) for one raw AAC-LC frame. */
    internal fun adtsHeader(frameBytes: Int, sampleRateHz: Int, channelCount: Int): ByteArray {
        val len = frameBytes + 7
        val freqIdx = adtsSampleRateIndex(sampleRateHz)
        val profile = 1 // AAC-LC (object type 2 minus 1)
        val chan = channelCount.coerceIn(1, 7)
        return byteArrayOf(
            0xFF.toByte(),
            0xF1.toByte(),
            ((profile shl 6) or (freqIdx shl 2) or (chan shr 2)).toByte(),
            (((chan and 3) shl 6) or ((len shr 11) and 3)).toByte(),
            ((len shr 3) and 0xFF).toByte(),
            (((len and 7) shl 5) or 0x1F).toByte(),
            0xFC.toByte(),
        )
    }

    internal fun adtsSampleRateIndex(hz: Int): Int = when (hz) {
        96_000 -> 0; 88_200 -> 1; 64_000 -> 2; 48_000 -> 3; 44_100 -> 4
        32_000 -> 5; 24_000 -> 6; 22_050 -> 7; 16_000 -> 8; 12_000 -> 9
        11_025 -> 10; 8_000 -> 11; 7_350 -> 12
        else -> 3
    }

    internal fun sectionWithCrc(section: ByteArray): ByteArray {
        // The PSI CRC is part of the section's validity: strict demuxers
        // (media3's SectionReader) drop a section whose CRC doesn't verify.
        return section + crc32(section)
    }

    /**
     * The MPEG-2 PSI CRC (ISO 13818-1 annex A): poly 0x04C11DB7, MSB-first,
     * init 0xFFFFFFFF, NO final inversion, transmitted big-endian. A
     * zip-flavored implementation (LSB-first 0xEDB88320 + final xor — the
     * java.util.zip.CRC32 algorithm, and the reflected-register bit-reverse
     * shortcut produces it too) computes a DIFFERENT checksum. The old
     * zip-flavored bytes sailed through the zip-based decodability test and
     * hls.js (which never verifies PSI CRCs) while media3's SectionReader
     * silently dropped every PAT/PMT: no tracks, no samples, and the
     * companion's HLS rung stalled in BUFFERING forever (found on the
     * on-device E2E). Check value: crc32("123456789") = 03 76 E6 E7.
     */
    internal fun crc32(data: ByteArray): ByteArray {
        var crc = 0xFFFFFFFF.toInt()
        for (b in data) {
            crc = crc xor ((b.toInt() and 0xFF) shl 24)
            repeat(8) {
                crc = if (crc < 0) (crc shl 1) xor 0x04C11DB7 else crc shl 1
            }
        }
        return byteArrayOf(
            ((crc ushr 24) and 0xFF).toByte(),
            ((crc ushr 16) and 0xFF).toByte(),
            ((crc ushr 8) and 0xFF).toByte(),
            (crc and 0xFF).toByte(),
        )
    }

    internal fun tsPacket(
        pid: Int,
        payload: ByteArray,
        payloadStart: Boolean,
        cc: Int,
        pcr90k: Long? = null,
    ): ByteArray {
        val pkt = ByteArray(TS_PACKET_SIZE)
        writePacket(pkt, 0, pid, payload, 0, payload.size, payloadStart, cc, pcr90k)
        return pkt
    }

    private fun writePacket(
        pkt: ByteArray,
        start: Int,
        pid: Int,
        payload: ByteArray,
        offset: Int,
        size: Int,
        payloadStart: Boolean,
        cc: Int,
        pcr90k: Long?,
    ) {
        pkt[start] = SYNC_BYTE
        pkt[start + 1] = (((if (payloadStart) 0x40 else 0x00) or ((pid shr 8) and 0x1F))).toByte()
        pkt[start + 2] = (pid and 0xFF).toByte()
        val spare = MAX_PAYLOAD - size
        val hasAdaptation = spare > 0 || pcr90k != null
        val afc = when {
            hasAdaptation && size > 0 -> 0x30
            hasAdaptation -> 0x20
            else -> 0x10
        }
        pkt[start + 3] = (afc or (cc and 0x0F)).toByte()
        var pos = start + 4
        if (hasAdaptation) {
            val fieldLen = spare - 1
            pkt[pos++] = fieldLen.toByte()
            if (fieldLen > 0) {
                pkt[pos++] = (if (pcr90k != null) 0x10 else 0x00).toByte()
                var used = 1
                if (pcr90k != null) {
                    val pcr = pcrBytes(pcr90k)
                    System.arraycopy(pcr, 0, pkt, pos, pcr.size)
                    pos += pcr.size
                    used += pcr.size
                }
                while (used < fieldLen) {
                    pkt[pos++] = 0xFF.toByte()
                    used++
                }
            }
        }
        payload.copyInto(pkt, pos, offset, offset + size)
    }
}
