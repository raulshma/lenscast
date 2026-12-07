package com.raulshma.lenscast.streaming

import com.raulshma.lenscast.streaming.rtsp.EncodedNalUnit
import com.raulshma.lenscast.streaming.rtsp.RtspVideoCodec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EncodedPreRollBufferTest {

    private fun h264Config(w: Int = 1280, h: Int = 720) = EncodedPreRollBuffer.VideoConfig(
        codec = RtspVideoCodec.H264,
        width = w,
        height = h,
        sps = byteArrayOf(0x67, 0x42, 0x00, 0x1F),
        pps = byteArrayOf(0x68, 0xCE.toByte(), 0x3C, 0x80.toByte()),
    )

    private fun h265Config(w: Int = 1280, h: Int = 720) = EncodedPreRollBuffer.VideoConfig(
        codec = RtspVideoCodec.H265,
        width = w,
        height = h,
        vps = byteArrayOf(0x40, 0x01, 0x0C),
        sps = byteArrayOf(0x42, 0x01, 0x01),
        pps = byteArrayOf(0x44, 0x01, 0xC0.toByte()),
    )

    private fun audioConfig(rate: Int = 48_000, ch: Int = 1) = EncodedPreRollBuffer.AudioConfig(
        sampleRateHz = rate,
        channelCount = ch,
        audioSpecificConfig = byteArrayOf(0x11, 0x88.toByte()),
    )

    private fun keyFrame(bytes: Int = 100) = listOf(
        EncodedNalUnit(byteArrayOf(0x67, 0x42), isKeyFrame = false),
        EncodedNalUnit(byteArrayOf(0x68, 0xCE.toByte()), isKeyFrame = false),
        EncodedNalUnit(ByteArray(bytes) { 0x65 }, isKeyFrame = true),
    )

    private fun pFrame(bytes: Int = 40) = listOf(
        EncodedNalUnit(ByteArray(bytes) { 0x41 }, isKeyFrame = false),
    )

    @Test
    fun `disarmed buffer drops incoming frames with zero retention`() {
        val buf = EncodedPreRollBuffer()
        buf.configure(retentionSeconds = 5, armed = false)
        assertFalse(buf.isArmedOrCapturing())

        buf.onVideoFrame(1_000_000L, keyFrame(), h264Config())
        buf.onAudioFrame(1_020_000L, byteArrayOf(1, 2, 3), audioConfig())

        assertEquals(0, buf.bufferedGopCount())
        assertEquals(0, buf.bufferedBytes())
    }

    @Test
    fun `non-key frames before first IDR are ignored until a GOP starts`() {
        val buf = EncodedPreRollBuffer()
        buf.configure(retentionSeconds = 5, armed = true)
        val cfg = h264Config()

        buf.onVideoFrame(100_000L, pFrame(), cfg)
        assertEquals(0, buf.bufferedGopCount())

        buf.onVideoFrame(200_000L, keyFrame(), cfg)
        buf.onVideoFrame(233_000L, pFrame(), cfg)
        assertEquals(1, buf.bufferedGopCount())
    }

    @Test
    fun `time-based eviction retains full pre-roll GOP span and drops older GOPs`() {
        val buf = EncodedPreRollBuffer()
        buf.configure(retentionSeconds = 4, armed = true)
        val cfg = h264Config()

        // GOPs at 0s, 2s, 4s, 6s
        buf.onVideoFrame(0L, keyFrame(), cfg)
        buf.onVideoFrame(1_000_000L, pFrame(), cfg)
        buf.onVideoFrame(2_000_000L, keyFrame(), cfg)
        buf.onVideoFrame(3_000_000L, pFrame(), cfg)
        buf.onVideoFrame(4_000_000L, keyFrame(), cfg)
        buf.onVideoFrame(6_000_000L, keyFrame(), cfg)

        // With newest at 6s and retention 4s, cutoff is 2s: GOP@0s is evicted, GOP@2s..6s stay.
        val snapshot = buf.startCapture({ }, maxPreRollSeconds = 4)
        assertNotNull(snapshot)
        assertEquals(2_000_000L, snapshot!!.videoFrames.first().ptsUs)
        assertEquals(6_000_000L, snapshot.videoFrames.last().ptsUs)
    }

    @Test
    fun `memory safety cap evicts oldest GOPs even inside retention window`() {
        val buf = EncodedPreRollBuffer(maxBufferBytes = 500)
        buf.configure(retentionSeconds = 15, armed = true)
        val cfg = h264Config()

        buf.onVideoFrame(0L, keyFrame(bytes = 250), cfg)
        buf.onVideoFrame(2_000_000L, keyFrame(bytes = 250), cfg)
        buf.onVideoFrame(4_000_000L, keyFrame(bytes = 250), cfg)

        assertTrue(buf.bufferedBytes() <= 500)
        assertEquals(1, buf.bufferedGopCount())
    }

    @Test
    fun `config epoch change resets incompatible older GOPs on next IDR`() {
        val buf = EncodedPreRollBuffer()
        buf.configure(retentionSeconds = 10, armed = true)

        buf.onVideoFrame(0L, keyFrame(), h264Config(1280, 720))
        buf.onVideoFrame(2_000_000L, keyFrame(), h264Config(720, 1280))

        val snapshot = buf.startCapture({ }, maxPreRollSeconds = 10)
        assertNotNull(snapshot)
        assertEquals(720, snapshot!!.videoConfig.width)
        assertEquals(1280, snapshot.videoConfig.height)
        assertEquals(1, snapshot.videoFrames.size)
    }

    @Test
    fun `startCapture atomically snapshots pre-roll and delivers subsequent live frames without gap or duplicate`() {
        val buf = EncodedPreRollBuffer()
        buf.configure(retentionSeconds = 5, armed = true)
        val cfg = h264Config()
        val acfg = audioConfig()

        buf.onVideoFrame(1_000_000L, keyFrame(), cfg)
        buf.onAudioFrame(1_020_000L, byteArrayOf(1), acfg)
        buf.onVideoFrame(1_050_000L, pFrame(), cfg)

        val live = mutableListOf<EncodedPreRollBuffer.LiveItem>()
        val sink = EncodedPreRollBuffer.LiveSink { live.add(it) }
        val snapshot = buf.startCapture(sink, maxPreRollSeconds = 5)
        assertNotNull(snapshot)
        assertEquals(2, snapshot!!.videoFrames.size)
        assertEquals(1, snapshot.audioFrames.size)
        assertTrue(live.isEmpty())

        buf.onVideoFrame(1_100_000L, pFrame(), cfg)
        buf.onAudioFrame(1_120_000L, byteArrayOf(2), acfg)
        assertEquals(2, live.size)

        buf.stopCapture(sink)
        buf.onVideoFrame(1_150_000L, pFrame(), cfg)
        assertEquals(2, live.size)
    }

    @Test
    fun `packVideoAccessUnitAnnexB strips parameter sets and keeps slice NALs with start codes`() {
        val h264Packed = EncodedPreRollBuffer.packVideoAccessUnitAnnexB(
            RtspVideoCodec.H264,
            listOf(
                EncodedNalUnit(byteArrayOf(0x67, 0x42), isKeyFrame = false),
                EncodedNalUnit(byteArrayOf(0x68, 0xCE.toByte()), isKeyFrame = false),
                EncodedNalUnit(byteArrayOf(0x65, 0x88.toByte(), 0x84.toByte()), isKeyFrame = true),
            ),
        )
        assertArrayEquals(
            byteArrayOf(0x00, 0x00, 0x00, 0x01, 0x65, 0x88.toByte(), 0x84.toByte()),
            h264Packed,
        )

        val h265Packed = EncodedPreRollBuffer.packVideoAccessUnitAnnexB(
            RtspVideoCodec.H265,
            listOf(
                EncodedNalUnit(byteArrayOf(0x40, 0x01), isKeyFrame = false),
                EncodedNalUnit(byteArrayOf(0x42, 0x01), isKeyFrame = false),
                EncodedNalUnit(byteArrayOf(0x44, 0x01), isKeyFrame = false),
                EncodedNalUnit(byteArrayOf(0x26, 0x01, 0xAF.toByte()), isKeyFrame = true),
            ),
        )
        assertArrayEquals(
            byteArrayOf(0x00, 0x00, 0x00, 0x01, 0x26, 0x01, 0xAF.toByte()),
            h265Packed,
        )

        assertNull(
            EncodedPreRollBuffer.packVideoAccessUnitAnnexB(
                RtspVideoCodec.H264,
                listOf(EncodedNalUnit(byteArrayOf(0x67, 0x42), isKeyFrame = false)),
            ),
        )
    }

    @Test
    fun `MuxerPtsTimeline drops pre-anchor audio and enforces monotonic non-negative PTS`() {
        val timeline = MuxerPtsTimeline(basePtsUs = 1_000_000L)

        assertNull(timeline.nextAudioPtsUs(999_999L))
        assertEquals(0L, timeline.nextVideoPtsUs(1_000_000L))
        assertEquals(1L, timeline.nextVideoPtsUs(1_000_000L))
        assertEquals(33_000L, timeline.nextVideoPtsUs(1_033_000L))

        assertEquals(0L, timeline.nextAudioPtsUs(1_000_000L))
        assertEquals(1L, timeline.nextAudioPtsUs(1_000_000L))
        assertEquals(21_333L, timeline.nextAudioPtsUs(1_021_333L))
    }

    @Test
    fun `CSD builders emit Annex-B buffers for H264 and combined VPS-SPS-PPS for H265`() {
        val h264 = h264Config()
        val csd0 = EncodedPreRollBuffer.buildVideoCsd0(h264)!!
        val csd1 = EncodedPreRollBuffer.buildVideoCsd1(h264)!!
        assertEquals(8, csd0.remaining())
        assertEquals(8, csd1.remaining())

        val h265 = h265Config()
        val hevcCsd0 = EncodedPreRollBuffer.buildVideoCsd0(h265)!!
        assertEquals(4 * 3 + 3 + 3 + 3, hevcCsd0.remaining())
        assertNull(EncodedPreRollBuffer.buildVideoCsd1(h265))
    }
}
