package com.raulshma.lenscast.streaming

import com.raulshma.lenscast.streaming.hls.TsPacketizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The `/stream.ts` muxer: whole 188-byte packets, PAT/PMT ahead of the first
 * AU, before keyframes, and on the periodic cadence, PCR on each video AU's
 * first packet, per-PID continuity counters across interleaved A/V, and
 * ADTS-framed AAC.
 */
class LiveTsMuxerTest {

    @Test
    fun `the first access unit carries psi and lands in whole ts packets`() {
        val muxer = LiveTsMuxer()
        val ts = muxer.videoAccessUnit(listOf(nal(0x65)), pts90k = 9000, isKeyFrame = true)
        assertEquals(0, ts.size % 188)
        for (offset in ts.indices step 188) {
            assertEquals(0x47.toByte(), ts[offset])
        }
        // The first packet is the PAT (PID 0x0000), the second the PMT (PID 0x1000).
        assertEquals(0x0000, pid(ts, 0))
        assertEquals(0x1000, pid(ts, 188))
    }

    @Test
    fun `psi precedes keyframes and skips p-frames inside the cadence interval`() {
        val muxer = LiveTsMuxer()
        val first = muxer.videoAccessUnit(listOf(nal(0x65)), 9000, isKeyFrame = true)
        val pFrames = muxer.videoAccessUnit(listOf(nal(0x41)), 18000, isKeyFrame = false)
        val nextKey = muxer.videoAccessUnit(listOf(nal(0x65)), 27000, isKeyFrame = true)

        fun packets(bytes: ByteArray): Int = bytes.size / 188

        // Both keyframe AUs carry the two PSI packets ahead of their PES;
        // the P-frame AU carries PES packets only.
        assertEquals(packets(pFrames) + 2, packets(first))
        assertEquals(packets(pFrames) + 2, packets(nextKey))
    }

    @Test
    fun `parameter sets and slice survive annexb framing byte for byte`() {
        // Regression: annexB once advanced by nal.size instead of 4 + nal.size,
        // overwriting each NAL's last 4 bytes with the next start code — the
        // SPS lost its tail and the PPS vanished entirely on a real capture.
        val sps = ByteArray(17) { (0x60 + it).toByte() }.also { it[0] = 0x67 }
        val pps = byteArrayOf(0x68, 0xCE.toByte(), 0x06, 0xE2.toByte())
        val idr = ByteArray(60) { 0x5A }.also { it[0] = 0x65 }
        val muxer = LiveTsMuxer()
        val ts = muxer.videoAccessUnit(listOf(sps, pps, idr), pts90k = 9000, isKeyFrame = true)
        val pes = pesPayload(ts, TsPacketizer.PID_VIDEO)
        val expected = audFramed(sps, pps, idr)
        val body = pes.copyOfRange(19, 19 + expected.size)
        assertTrue(expected.contentEquals(body))
    }

    @Test
    fun `every vcl access unit leads with an aud nal`() {
        // Regression (on-device): without AUDs media3's H.264 reader never
        // delimits samples from this muxer's PES stream — the companion
        // viewer parked in BUFFERING forever (buffered=0) while ffmpeg-
        // muxed bytes of the same elementary stream played at once.
        val muxer = LiveTsMuxer()
        val keyPes = pesPayload(muxer.videoAccessUnit(listOf(nal(0x67), nal(0x68), nal(0x65)), 9000, true), TsPacketizer.PID_VIDEO)
        assertTrue(keyPes.copyOfRange(19, 25).contentEquals(AUD_FRAMED_PREFIX))
        val pPes = pesPayload(muxer.videoAccessUnit(listOf(nal(0x41)), 18000, false), TsPacketizer.PID_VIDEO)
        assertTrue(pPes.copyOfRange(19, 25).contentEquals(AUD_FRAMED_PREFIX))
        // An AU with no VCL NAL carries no delimiter.
        val spsPes = pesPayload(muxer.videoAccessUnit(listOf(nal(0x67)), 27000, false), TsPacketizer.PID_VIDEO)
        assertEquals(0x67, spsPes[23].toInt() and 0xFF)
    }

    @Test
    fun `no h264 aud is injected under the hevc declaration`() {
        try {
            TsPacketizer.setVideoStreamType(TsPacketizer.STREAM_TYPE_HEVC)
            val ts = LiveTsMuxer().videoAccessUnit(listOf(nal(0x42)), 9000, isKeyFrame = true)
            val pes = pesPayload(ts, TsPacketizer.PID_VIDEO)
            // Payload starts straight with the AU's first NAL (0x42), no AUD.
            assertEquals(0x42, pes[23].toInt() and 0xFF)
        } finally {
            TsPacketizer.setVideoStreamType(TsPacketizer.STREAM_TYPE_H264)
        }
    }

    @Test
    fun `a multi packet au keeps cc contiguity across the pcr packet and reassembles byte for byte`() {
        // The PCR first-packet shrink (176-byte first chunk) only engages
        // when the PES spans packets — every other test AU fits in one.
        val sps = ByteArray(17) { (0x60 + it).toByte() }.also { it[0] = 0x67 }
        val pps = byteArrayOf(0x68, 0xCE.toByte(), 0x06, 0xE2.toByte())
        val idr = ByteArray(600) { (it % 251).toByte() }.also { it[0] = 0x65 }
        val muxer = LiveTsMuxer()
        val ts = muxer.videoAccessUnit(listOf(sps, pps, idr), pts90k = 9000, isKeyFrame = true)

        val videoOffsets = ts.indices.filter { it % 188 == 0 && pid(ts, it) == TsPacketizer.PID_VIDEO }
        // PES = 19 header + (4+2 AUD + 4+17 + 4+4 + 4+600) framed = 658 bytes → 176 + 184 + 184 + 114.
        assertEquals(4, videoOffsets.size)
        videoOffsets.forEachIndexed { index, offset ->
            assertEquals("video packet $index", index, ts[offset + 3].toInt() and 0x0F)
            assertEquals(0x47.toByte(), ts[offset])
        }
        val expectedAnnexB = audFramed(sps, pps, idr)
        val expectedPes = TsPacketizer.buildPes(0xE0, expectedAnnexB, pts90k = 9000, dts90k = 9000)
        val reassembled = pesPayload(ts, TsPacketizer.PID_VIDEO)
        assertTrue(expectedPes.contentEquals(reassembled.copyOf(expectedPes.size)))
    }

    @Test
    fun `psi repeats periodically inside a long gop`() {
        val muxer = LiveTsMuxer()
        muxer.videoAccessUnit(listOf(nal(0x65)), pts90k = 9000, isKeyFrame = true)
        // Inside the 500 ms cadence a P-frame carries no PSI prefix…
        val within = muxer.videoAccessUnit(listOf(nal(0x41)), pts90k = 9000 + 44_999, isKeyFrame = false)
        assertEquals(TsPacketizer.PID_VIDEO, pid(within, 0))
        // …and at the interval boundary the PAT leads again.
        val due = muxer.videoAccessUnit(listOf(nal(0x41)), pts90k = 9000 + 45_000, isKeyFrame = false)
        assertEquals(TsPacketizer.PID_PAT, pid(due, 0))
        assertEquals(TsPacketizer.PID_PMT, pid(due, 188))
    }

    @Test
    fun `the first video packet of each au carries a pcr at the au pts`() {
        val muxer = LiveTsMuxer()
        val ts = muxer.videoAccessUnit(listOf(nal(0x65)), pts90k = 123456, isKeyFrame = true)
        // First video packet sits behind the PAT+PMT prefix.
        val videoStart = 2 * 188
        val header = ts.copyOfRange(videoStart, videoStart + 188)
        assertTrue(payloadStart(header))
        assertEquals(0x0100, pid(header, 0))
        // Adaptation field present with the PCR flag (0x10) set.
        val afLength = header[4].toInt() and 0xFF
        assertTrue(afLength >= 7)
        assertEquals(0x10, header[5].toInt() and 0x10)
        // PCR base is the AU pts (33 bits), extension zero.
        val pcr =
            ((header[6].toLong() and 0xFF) shl 25) or
                ((header[7].toLong() and 0xFF) shl 17) or
                ((header[8].toLong() and 0xFF) shl 9) or
                ((header[9].toLong() and 0xFF) shl 1) or
                ((header[10].toLong() and 0xFF) ushr 7)
        assertEquals(123456L, pcr)
    }

    @Test
    fun `continuity counters stay contiguous per pid across interleaved av`() {
        val muxer = LiveTsMuxer()
        val stream = muxer.videoAccessUnit(listOf(nal(0x65)), 9000, true) +
            muxer.audioFrame(ByteArray(80) { 0x11 }, 9100, 48_000, 1) +
            muxer.videoAccessUnit(listOf(nal(0x41)), 18000, false) +
            muxer.audioFrame(ByteArray(80) { 0x22 }, 18100, 48_000, 1) +
            muxer.videoAccessUnit(listOf(nal(0x65)), 27000, true)
        val byPid = mutableMapOf<Int, MutableList<Int>>()
        for (offset in stream.indices step 188) {
            val cc = stream[offset + 3].toInt() and 0x0F
            byPid.getOrPut(pid(stream, offset)) { mutableListOf() }.add(cc)
        }
        assertTrue(byPid.keys.containsAll(setOf(0x0000, 0x1000, 0x0100, 0x0101)))
        for ((pidValue, counters) in byPid) {
            counters.forEachIndexed { index, cc ->
                assertEquals("PID $pidValue packet $index", index % 16, cc)
            }
        }
    }

    @Test
    fun `audio frames are adts framed on the audio pid`() {
        val muxer = LiveTsMuxer()
        val aac = ByteArray(100) { 0x5A }
        val ts = muxer.audioFrame(aac, pts90k = 9000, sampleRateHz = 48_000, channelCount = 1)
        val pes = pesPayload(ts, TsPacketizer.PID_AUDIO)
        // PES: 00 00 01 C0 .. then the ADTS header at offset PES_HEADER_SIZE.
        assertEquals(0xC0, pes[3].toInt() and 0xFF)
        val adts = pes.copyOfRange(19, 26)
        assertEquals(0xFF, adts[0].toInt() and 0xFF)
        assertEquals(0xF1, adts[1].toInt() and 0xFF)
        val frameLength =
            (((adts[3].toInt() and 0x03) shl 11) or
                ((adts[4].toInt() and 0xFF) shl 3) or
                ((adts[5].toInt() and 0xFF) ushr 5))
        assertEquals(100 + 7, frameLength)
        // The raw AU follows the header unchanged.
        assertTrue(pes.copyOfRange(26, 126).contentEquals(aac))
    }

    @Test
    fun `pmt declares the video stream type the manager selected`() {
        val muxer = LiveTsMuxer()
        try {
            TsPacketizer.setVideoStreamType(TsPacketizer.STREAM_TYPE_H264)
            val h264 = muxer.videoAccessUnit(listOf(nal(0x65)), 9000, isKeyFrame = true)
            assertEquals(0x1B, pmtStreamType(h264))
            // A codec flip lands at the next keyframe's PSI.
            TsPacketizer.setVideoStreamType(TsPacketizer.STREAM_TYPE_HEVC)
            val hevc = muxer.videoAccessUnit(listOf(nal(0x42)), 18000, isKeyFrame = true)
            assertEquals(0x24, pmtStreamType(hevc))
        } finally {
            TsPacketizer.setVideoStreamType(TsPacketizer.STREAM_TYPE_H264)
        }
    }

    @Test
    fun `pmt version bumps when the declared stream type flips`() {
        val muxer = LiveTsMuxer()
        try {
            TsPacketizer.setVideoStreamType(TsPacketizer.STREAM_TYPE_H264)
            val h264 = muxer.videoAccessUnit(listOf(nal(0x65)), 9000, isKeyFrame = true)
            assertEquals(0xC1, pmtPayload(h264)[6].toInt() and 0xFF)
            TsPacketizer.setVideoStreamType(TsPacketizer.STREAM_TYPE_HEVC)
            val hevc = muxer.videoAccessUnit(listOf(nal(0x42)), 18000, isKeyFrame = true)
            assertEquals(0xC3, pmtPayload(hevc)[6].toInt() and 0xFF)
            // No flip at the next keyframe → no further bump.
            val again = muxer.videoAccessUnit(listOf(nal(0x42)), 27000, isKeyFrame = true)
            assertEquals(0xC3, pmtPayload(again)[6].toInt() and 0xFF)
        } finally {
            TsPacketizer.setVideoStreamType(TsPacketizer.STREAM_TYPE_H264)
        }
    }

    @Test
    fun `pmt omits the aac entry while audio is not declared`() {
        val withAudio = LiveTsMuxer().videoAccessUnit(listOf(nal(0x65)), 9000, isKeyFrame = true)
        val withoutAudio = LiveTsMuxer(audioDeclared = { false })
            .videoAccessUnit(listOf(nal(0x65)), 9000, isKeyFrame = true)
        // section_length counts every byte after the length field incl. CRC:
        // 23 with the 5-byte AAC entry, 18 without it.
        assertEquals(0x17, pmtPayload(withAudio)[3].toInt() and 0xFF)
        assertEquals(0x12, pmtPayload(withoutAudio)[3].toInt() and 0xFF)
        assertEquals(0x1B, pmtPayload(withoutAudio)[13].toInt() and 0xFF)
    }

    @Test
    fun `pmt version bumps when the aac declaration toggles mid-stream`() {
        var audioDeclared = true
        val muxer = LiveTsMuxer(audioDeclared = { audioDeclared })
        try {
            TsPacketizer.setVideoStreamType(TsPacketizer.STREAM_TYPE_H264)
            val withAudio = muxer.videoAccessUnit(listOf(nal(0x65)), 9000, isKeyFrame = true)
            assertEquals(0xC1, pmtPayload(withAudio)[6].toInt() and 0xFF)
            assertEquals(0x17, pmtPayload(withAudio)[3].toInt() and 0xFF)
            // The AAC entry disappears mid-stream: the section shrinks AND
            // the version bumps, or demuxers caching by version miss it.
            audioDeclared = false
            val withoutAudio = muxer.videoAccessUnit(listOf(nal(0x65)), 18000, isKeyFrame = true)
            assertEquals(0xC3, pmtPayload(withoutAudio)[6].toInt() and 0xFF)
            assertEquals(0x12, pmtPayload(withoutAudio)[3].toInt() and 0xFF)
            // No further toggle → no further bump.
            val again = muxer.videoAccessUnit(listOf(nal(0x65)), 27000, isKeyFrame = true)
            assertEquals(0xC3, pmtPayload(again)[6].toInt() and 0xFF)
            audioDeclared = true
            val backAgain = muxer.videoAccessUnit(listOf(nal(0x65)), 36000, isKeyFrame = true)
            assertEquals(0xC5, pmtPayload(backAgain)[6].toInt() and 0xFF)
            assertEquals(0x17, pmtPayload(backAgain)[3].toInt() and 0xFF)
            // The version (and the last-declared state it compares against)
            // deliberately survives reset(): a codec-flip reset with no
            // declaration change reopens at the same version, not C1.
            muxer.reset()
            val afterReset = muxer.videoAccessUnit(listOf(nal(0x65)), 45000, isKeyFrame = true)
            assertEquals(0xC5, pmtPayload(afterReset)[6].toInt() and 0xFF)
        } finally {
            TsPacketizer.setVideoStreamType(TsPacketizer.STREAM_TYPE_H264)
        }
    }

    @Test
    fun `reset restarts the psi cadence and continuity counters`() {
        val muxer = LiveTsMuxer()
        muxer.videoAccessUnit(listOf(nal(0x65)), 9000, isKeyFrame = true)
        val plain = muxer.videoAccessUnit(listOf(nal(0x41)), 18000, isKeyFrame = false)
        muxer.reset()
        val afterReset = muxer.videoAccessUnit(listOf(nal(0x41)), 27000, isKeyFrame = false)
        // After a reset PSI is due again even for a non-keyframe AU.
        assertEquals(plain.size + 2 * 188, afterReset.size)
        assertEquals(0, pid(afterReset, 0))
        assertEquals(0, afterReset[3].toInt() and 0x0F)
    }

    @Test
    fun `empty inputs yield no bytes`() {
        val muxer = LiveTsMuxer()
        assertEquals(0, muxer.videoAccessUnit(emptyList(), 9000, isKeyFrame = true).size)
        assertEquals(0, muxer.audioFrame(ByteArray(0), 9000, 48_000, 1).size)
    }

    // ── TS packet readers ──

    private fun pid(stream: ByteArray, packetOffset: Int): Int =
        (((stream[packetOffset + 1].toInt() and 0x1F) shl 8) or (stream[packetOffset + 2].toInt() and 0xFF))

    private fun payloadStart(packet: ByteArray): Boolean = packet[1].toInt() and 0x40 != 0

    /** Payload bytes of one packet (adaptation field skipped). */
    private fun payloadOf(stream: ByteArray, packetOffset: Int): ByteArray {
        val afc = (stream[packetOffset + 3].toInt() shr 4) and 0x03
        val start = if (afc == 2 || afc == 3) {
            packetOffset + 5 + (stream[packetOffset + 4].toInt() and 0xFF)
        } else {
            packetOffset + 4
        }
        val end = packetOffset + 188
        return if (start >= end) ByteArray(0) else stream.copyOfRange(start, end)
    }

    /** The reassembled PES payload bytes carried on [pid] (first PES in the stream). */
    private fun pesPayload(stream: ByteArray, pid: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        var started = false
        for (offset in stream.indices step 188) {
            if (pid(stream, offset) != pid) continue
            val packet = stream.copyOfRange(offset, offset + 188)
            if (payloadStart(packet)) {
                if (started) break
                started = true
            }
            if (started) out.write(payloadOf(stream, offset))
        }
        val pes = out.toByteArray()
        // Trim adaptation stuffing padding is impossible at this layer; the
        // PES header's declared size bounds the meaningful bytes, but the
        // assertions only read the head, so the padded tail is harmless.
        return pes
    }

    /** The PMT's first stream_type byte (video), per the section layout. */
    private fun pmtStreamType(stream: ByteArray): Int =
        // pointer_field(1) + table_id(1) + section_length(2) + program_number(2)
        // + version(1) + section_number(1) + last_section_number(1)
        // + PCR_PID(2) + program_info_length(2) = stream_type at 13.
        pmtPayload(stream)[13].toInt() and 0xFF

    /** The payload of the first PMT packet in [stream]. */
    private fun pmtPayload(stream: ByteArray): ByteArray {
        for (offset in stream.indices step 188) {
            if (pid(stream, offset) == TsPacketizer.PID_PMT) return payloadOf(stream, offset)
        }
        throw AssertionError("no PMT packet in stream")
    }

    private fun nal(header: Byte, size: Int = 40): ByteArray =
        ByteArray(size) { index -> if (index == 0) header else 0xAB.toByte() }

    /** Start code + AUD NAL (09 F0) + each NAL start-code framed, as [TsPacketizer.annexB] emits. */
    private fun audFramed(vararg nals: ByteArray): ByteArray =
        AUD_FRAMED_PREFIX + nals.fold(ByteArray(0)) { acc, nal ->
            acc + byteArrayOf(0, 0, 0, 1) + nal
        }

    private companion object {
        val AUD_FRAMED_PREFIX = byteArrayOf(0, 0, 0, 1, 0x09, 0xF0.toByte())
    }
}
