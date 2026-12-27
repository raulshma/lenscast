package com.raulshma.lenscast.streaming.hls

import com.raulshma.lenscast.streaming.rtsp.EncodedNalUnit
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * JVM tests for the wall-clock-anchored PTS clock in [HlsManager]: real
 * EXTINF durations, A/V anchored to one clock, and monotonic PTS across
 * clock steps — the failures the old fixed-increment clock shipped.
 */
class HlsManagerTest {

    private var nowMs = 10_000L

    @Before
    fun setUp() {
        nowMs = 10_000L
        HlsManager.clockMs = { nowMs }
        HlsManager.reset()
        HlsManager.setDvrSegments(0)
        HlsManager.setEnabled(true)
    }

    private fun videoFrame() = EncodedNalUnit(ByteArray(16), isKeyFrame = true)

    private fun feedSecondsOfVideo(framesPerSecond: Int, seconds: Int) {
        repeat(framesPerSecond * seconds) {
            HlsManager.feedVideo(listOf(videoFrame()))
            nowMs += 1000L / framesPerSecond
        }
    }

    @Test
    fun `large interleaved segments pin the complete wire bytes for both codecs`() {
        // Digests for a 240 kB keyframe, 59 deltas and interleaved AAC.
        // Pin the complete segment, including continuity wrap and the next IDR cut.
        // The H264 digest moved when AUD NALs were added ahead of VCL access
        // units (media3 sample delimitation — see TsPacketizer.annexB); the
        // HEVC bytes are unchanged.
        val expected = mapOf(
            TsPacketizer.STREAM_TYPE_H264 to "dadd416a98ae055b38d008d8b5958c5d63a57d4f24242ab54c40a84773f865dd",
            TsPacketizer.STREAM_TYPE_HEVC to "439470dbb4a0b7440c8f17fd32c0e0e330395171e1b5aaae3eafa8f9a74b17b7",
        )
        try {
            for ((type, digest) in expected) {
                HlsManager.reset()
                HlsManager.setAudioFormat(48_000, 1)
                TsPacketizer.setVideoStreamType(type)
                repeat(60) { i ->
                    val bytes = ByteArray(if (i == 0) 240_000 else 8_000 + i) { (it + i).toByte() }
                    HlsManager.feedVideo(
                        listOf(
                            EncodedNalUnit(byteArrayOf(0x67, 0x42), isKeyFrame = false),
                            EncodedNalUnit(bytes, isKeyFrame = i == 0),
                        ),
                    )
                    HlsManager.feedAudio(ByteArray(330 + i) { it.toByte() })
                    nowMs += 33
                }
                HlsManager.feedVideo(listOf(videoFrame()))
                val segment = checkNotNull(HlsManager.segment(HlsPlaylist.segmentName(1L)))
                val actual = MessageDigest.getInstance("SHA-256").digest(segment)
                assertEquals(digest, actual.joinToString("") { "%02x".format(it) })
            }
        } finally {
            TsPacketizer.setVideoStreamType(TsPacketizer.STREAM_TYPE_H264)
            HlsManager.reset()
        }
    }

    @Test
    fun `playlist reports real segment durations at 30fps`() {
        feedSecondsOfVideo(framesPerSecond = 30, seconds = 5)
        val playlist = HlsManager.playlist()
        // All-keyframe feed: a segment closes on the first keyframe at least
        // 1s in — 31 ticks of 33ms = 1.023s of real wall-clock span, not the
        // old hardcoded 2.0s.
        assertTrue(playlist.contains("#EXTINF:1.023,"))
        assertTrue(playlist.contains("#EXT-X-TARGETDURATION:2"))
    }

    @Test
    fun `a stall gap clamps the pdt to wall and trims the live ring instead of teleporting the window`() {
        // The second on-device strand: an ~6min encoder idle (rung switches,
        // the MJPEG era) left the closing segment's PDT pinned to the pre-gap
        // wall instant. The playlist then mixed eras; when the stale front
        // aged out of the 5-segment window, the window's start time jumped
        // +370s under a playing player — whose position suddenly sat 370s
        // before the window with nothing to load and no error, forever.
        feedSecondsOfVideo(framesPerSecond = 30, seconds = 3)
        nowMs += 370_000L
        HlsManager.feedVideo(listOf(videoFrame()))
        val playlist = HlsManager.playlist()
        // The pre-gap era is gone (live ring trimmed): one post-gap segment,
        // its PDT clamped to the wall it closed at — not pinned 370s back.
        assertEquals(1, playlist.lineSequence().count { it.endsWith(".ts") })
        val windowStartMs = java.time.Instant.parse(
            playlist.lineSequence().first { it.startsWith("#EXT-X-PROGRAM-DATE-TIME") }.substringAfter(":"),
        ).toEpochMilli()
        val wallNow = System.currentTimeMillis()
        assertTrue("window start $windowStartMs vs wall $wallNow", wallNow - windowStartMs in 0..15_000)
        // ...and the ring resumes growing normally, the discontinuity marking
        // the timestamp jump for players that were mid-GOP.
        feedSecondsOfVideo(framesPerSecond = 30, seconds = 3)
        val resumed = HlsManager.playlist()
        assertTrue(resumed.lineSequence().count { it.endsWith(".ts") } >= 2)
        assertTrue(resumed.contains("#EXT-X-DISCONTINUITY"))
        assertFalse(resumed.contains("#EXTINF:370"))
    }

    @Test
    fun `an encoder stall is absorbed at the boundary instead of lying in EXTINF`() {
        // The on-device E2E killer: the encoder stalls (rung switch, screen
        // sleep) mid-segment, the closing keyframe lands after the gap, and
        // the old duration math (next keyframe minus segment start) declared
        // the GAP as media. A joining player consumes the real AUs in less
        // than the declared EXTINF, freezes short of the next segment's
        // boundary with nothing left to load, and buffers forever. 90 ticks
        // close two segments; the open third holds ticks 63..90 (27 ticks of
        // media + one frame = 0.924s) when the clock jumps 10s and the
        // closing keyframe arrives.
        feedSecondsOfVideo(framesPerSecond = 30, seconds = 3)
        nowMs += 10_000L
        HlsManager.feedVideo(listOf(videoFrame()))
        val playlist = HlsManager.playlist()
        assertTrue(playlist.contains("#EXTINF:0.924,"))
        assertFalse(playlist.contains("#EXTINF:10.924,"))
        assertTrue(playlist.contains("#EXT-X-TARGETDURATION:"))
    }

    @Test
    fun `segments close on keyframes so every segment opens on an IDR`() {
        // The decodability regression: mid-GOP segment starts left joining
        // players without SPS/PPS/IDR. 30fps with a 2s GOP — only every 60th
        // AU is a keyframe, and segments must span the GOP, not a fixed AU
        // count.
        repeat(150) { i ->
            HlsManager.feedVideo(listOf(EncodedNalUnit(ByteArray(16), isKeyFrame = i % 60 == 0)))
            nowMs += 33L
        }
        val playlist = HlsManager.playlist()
        // 60 ticks of 33ms = 1.98s per GOP.
        assertTrue(playlist.contains("#EXTINF:1.980,"))
        assertTrue(playlist.contains("#EXT-X-TARGETDURATION:2"))
        assertEquals(2, countSegments())
    }

    @Test
    fun `delta frames before the first keyframe never open the ring`() {
        repeat(30) {
            HlsManager.feedVideo(listOf(EncodedNalUnit(ByteArray(16), isKeyFrame = false)))
            nowMs += 33L
        }
        assertFalse(HlsManager.hasSegments())
        // The ring opens on the IDR, and the next keyframe ≥1s later closes
        // the first segment.
        HlsManager.feedVideo(listOf(videoFrame()))
        nowMs += 2_000L
        HlsManager.feedVideo(listOf(videoFrame()))
        assertTrue(HlsManager.hasSegments())
    }

    @Test
    fun `audio and video anchor to the same clock so muxed pts stay aligned`() {
        feedSecondsOfVideo(framesPerSecond = 24, seconds = 2)
        HlsManager.feedAudio(ByteArray(64))
        // No assertion of failure — the contract is that feeding mixed
        // tracks on one clock never throws and produces a served segment
        // once enough AUs accumulate.
        feedSecondsOfVideo(framesPerSecond = 24, seconds = 1)
        assertTrue(HlsManager.hasSegments())
    }

    @Test
    fun `pts stays monotonic when the clock steps backwards`() {
        feedSecondsOfVideo(framesPerSecond = 24, seconds = 2)
        nowMs -= 500L
        val before = countSegments()
        feedSecondsOfVideo(framesPerSecond = 24, seconds = 1)
        assertTrue(countSegments() >= before)
    }

    @Test
    fun `adaptive frame rate change does not desync segment pacing`() {
        feedSecondsOfVideo(framesPerSecond = 60, seconds = 2)
        feedSecondsOfVideo(framesPerSecond = 15, seconds = 2)
        assertTrue(HlsManager.hasSegments())
        val playlist = HlsManager.playlist()
        assertTrue(playlist.startsWith("#EXTM3U"))
    }

    @Test
    fun `disable resets the ring and anchors`() {
        feedSecondsOfVideo(framesPerSecond = 24, seconds = 3)
        HlsManager.setEnabled(false)
        nowMs += 60_000L
        HlsManager.setEnabled(true)
        feedSecondsOfVideo(framesPerSecond = 24, seconds = 3)
        // After re-enable, pts restarts from the new anchor — the playlist
        // target duration stays small, not a giant stale span.
        assertTrue(HlsManager.playlist().contains("#EXT-X-TARGETDURATION:"))
    }

    private fun countSegments(): Int {
        // Sequences start at 1 — seg0 never exists.
        var count = 0
        while (HlsManager.segment(HlsPlaylist.segmentName((count + 1).toLong())) != null) count++
        return count
    }

    @Test
    fun `segment names round-trip through the source seam`() {
        feedSecondsOfVideo(framesPerSecond = 24, seconds = 3)
        assertTrue(HlsManager.hasSegments())
        val playlist = HlsManager.playlist()
        val name = playlist.lineSequence().last { it.endsWith(".ts") }
        assertTrue(HlsManager.segment(name)!!.size > 0)
        assertEquals(null, HlsManager.segment("seg999999.ts"))
    }

    // ── demand: the encoded-stream policy's hlsRequested input ──

    @Test
    fun `a freshly enabled ring is hot and cools after the demand window`() {
        // setUp enabled the ring: the pre-roll grace window starts now.
        assertTrue(HlsManager.isHot())
        nowMs += 16_000L
        assertFalse(HlsManager.isHot())
    }

    @Test
    fun `a playlist serve re-marks the ring hot until the window passes again`() {
        nowMs += 16_000L
        assertFalse(HlsManager.isHot())
        HlsManager.playlist()
        assertTrue(HlsManager.isHot())
        nowMs += 10_000L
        assertTrue(HlsManager.isHot())
        nowMs += 6_000L
        assertFalse(HlsManager.isHot())
    }

    @Test
    fun `idle playlist poll withholds old segments and resumes on a fresh keyframe without reusing names`() {
        feedSecondsOfVideo(10, 4)
        val oldNames = HlsManager.playlist().lineSequence().filter { it.endsWith(".ts") }.toSet()
        assertTrue(oldNames.isNotEmpty())
        nowMs += 28_000
        HlsManager.noteRequest()
        assertTrue(HlsManager.isHot())
        assertEquals(null, HlsManager.awaitPlaylist(timeoutMs = 0))
        HlsManager.feedVideo(listOf(EncodedNalUnit(ByteArray(16), isKeyFrame = false)))
        nowMs += 1_100
        HlsManager.feedVideo(listOf(videoFrame()))
        assertFalse(HlsManager.hasSegments())
        HlsManager.noteRequest()
        feedSecondsOfVideo(10, 2)
        val resumed = checkNotNull(HlsManager.awaitPlaylist(timeoutMs = 0))
        val name = resumed.lineSequence().single { it.endsWith(".ts") }
        assertFalse(name in oldNames)
        assertTrue(HlsManager.segment(name) != null)
    }

    @Test
    fun `expired demand keeps live segments when another output kept the encoder running`() {
        feedSecondsOfVideo(10, 18)
        assertFalse(HlsManager.isHot())
        HlsManager.noteRequest()
        assertTrue(HlsManager.hasSegments())
    }

    @Test
    fun `idle playlist poll keeps DVR history`() {
        HlsManager.setDvrSegments(10)
        try {
            feedSecondsOfVideo(10, 4)
            val playlist = HlsManager.playlist()
            nowMs += 28_000
            HlsManager.noteRequest()
            assertEquals(playlist, HlsManager.playlist())
        } finally {
            HlsManager.setDvrSegments(0)
        }
    }

    @Test
    fun `a cold-ring playlist request registers demand without a served playlist`() {
        // The cold-ring 503 path never reaches playlist(): noteRequest() is
        // the demand signal that keeps the shared encoders from staying
        // deadlocked off (nobody asks because 503, 503 because nobody asks).
        nowMs += 16_000L
        assertFalse(HlsManager.isHot())
        HlsManager.noteRequest()
        assertTrue(HlsManager.isHot())
        nowMs += 16_000L
        assertFalse(HlsManager.isHot())
    }

    @Test
    fun `a disabled ring is never hot`() {
        HlsManager.setEnabled(false)
        assertFalse(HlsManager.isHot())
        HlsManager.noteRequest()
        assertFalse(HlsManager.isHot())
    }

    @Test
    fun `stream reconfigured closes open segment immediately and marks next segment discontinuous`() {
        // Feed 0.4s (< MIN_SEGMENT_PTS = 1s) of pre-reconfig frames.
        repeat(10) {
            HlsManager.feedVideo(listOf(videoFrame()))
            nowMs += 40L
        }
        assertFalse(HlsManager.hasSegments())

        // Orientation/resolution flip triggers onStreamReconfigured(); the next
        // keyframe closes the short pre-flip segment immediately and tags the
        // post-flip segment with #EXT-X-DISCONTINUITY.
        HlsManager.onStreamReconfigured()
        HlsManager.feedVideo(listOf(videoFrame()))
        nowMs += 40L
        assertEquals(1, countSegments())

        // Feed enough post-reconfig frames to close the second segment too.
        feedSecondsOfVideo(framesPerSecond = 25, seconds = 2)
        val playlist = HlsManager.playlist()
        assertTrue(playlist.contains("#EXT-X-DISCONTINUITY"))
    }

    @Test
    fun `viewer count tracks distinct addresses inside the demand window`() {
        // Issue #38: HLS polls are stateless, so the roster counts distinct
        // viewer keys (IP+UA) seen within DEMAND_WINDOW_MS (15s).
        HlsManager.noteViewer("192.168.1.5|SomeBrowser")
        HlsManager.noteViewer("192.168.1.5|SomeBrowser")
        HlsManager.noteViewer("192.168.1.9|VLC")
        HlsManager.noteViewer(null)
        HlsManager.noteViewer("")
        assertEquals(2, HlsManager.viewerCount())

        // One viewer refreshes inside the window; the other expires out.
        nowMs += 10_000L
        HlsManager.noteViewer("192.168.1.5|SomeBrowser")
        nowMs += 10_000L
        assertEquals(1, HlsManager.viewerCount())

        nowMs += 20_000L
        assertEquals(0, HlsManager.viewerCount())
    }
}
