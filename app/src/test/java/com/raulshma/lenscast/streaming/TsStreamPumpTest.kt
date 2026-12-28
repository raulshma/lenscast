package com.raulshma.lenscast.streaming

import com.raulshma.lenscast.core.NetworkQualityMonitor
import com.raulshma.lenscast.core.StreamDefaults
import com.raulshma.lenscast.streaming.rtsp.EncodedNalUnit
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicLong

/**
 * The muxed-TS pump behind `/stream.ts`: disabled/cap refusals, one shared
 * packetization fanned identically to every viewer, kick/stale termination,
 * and the slow-viewer resync policy that must never block the feed.
 */
class TsStreamPumpTest {

    private fun pump(
        nowMs: AtomicLong = AtomicLong(0),
        monitor: NetworkQualityMonitor = NetworkQualityMonitor(),
        audioEnabled: () -> Boolean = { true },
    ): TsStreamPump = TsStreamPump(
        audioSampleRateHz = { 48_000 },
        audioChannelCount = { 1 },
        networkQualityMonitor = monitor,
        audioEnabled = audioEnabled,
        nowMs = { nowMs.get() },
    )

    private fun pidAt(bytes: ByteArray, packetIndex: Int): Int =
        (((bytes[packetIndex * 188 + 1].toInt() and 0x1F) shl 8) or
            (bytes[packetIndex * 188 + 2].toInt() and 0xFF))

    private fun streamOf(result: HttpResult): InputStream =
        (result.body as HttpResult.ResponseBody.Stream).stream

    private fun keyFrame() = listOf(EncodedNalUnit(ByteArray(50) { 0x65 }, isKeyFrame = true))

    private fun pFrame() = listOf(EncodedNalUnit(ByteArray(50) { 0x41 }, isKeyFrame = false))

    /** Reads exactly [count] bytes from already-queued chunks (never blocks past the queue). */
    private fun readQueued(stream: InputStream, count: Int): ByteArray {
        val out = ByteArray(count)
        var read = 0
        while (read < count) {
            val n = stream.read(out, read, count - read)
            assertTrue("stream ended after $read of $count bytes", n > 0)
            read += n
        }
        return out
    }

    @Test
    fun `disabled pump refuses the stream`() {
        val pump = pump()
        pump.setEnabled(false)
        val result = pump.openStream()
        assertEquals(503, result.statusCode)
        assertEquals(0, pump.getClientCount())
    }

    @Test
    fun `opened stream carries the ts mime type and counts the client`() {
        val pump = pump()
        val result = pump.openStream()
        assertEquals(200, result.statusCode)
        assertEquals("video/mp2t", result.mimeType)
        assertEquals(1, pump.getClientCount())
        streamOf(result).close()
        assertEquals(0, pump.getClientCount())
    }

    @Test
    fun `double close counts the client once`() {
        val pump = pump()
        val stream = streamOf(pump.openStream())
        stream.close()
        stream.close()
        assertEquals(0, pump.getClientCount())
    }

    @Test
    fun `cap refuses viewers beyond maxClients`() {
        val pump = pump()
        pump.openStream(maxClients = 1)
        val refused = pump.openStream(maxClients = 1)
        assertEquals(503, refused.statusCode)
        assertEquals(1, pump.getClientCount())
    }

    @Test
    fun `fed av reaches the viewer as sync-aligned ts with both pids`() {
        val pump = pump()
        val stream = streamOf(pump.openStream())
        pump.feedVideo(keyFrame())
        pump.feedAudio(ByteArray(90) { 0x33 })
        pump.feedVideo(pFrame())

        // 4 packets: PAT, PMT, video PES, audio PES, video PES = 5 minimum;
        // read a generous window — queued bytes never block.
        val bytes = readQueued(stream, 188 * 4)
        assertEquals(0x47.toByte(), bytes[0])
        val pids = (0 until 4).map { packet -> pidAt(bytes, packet) }
        assertEquals(0x0000, pids[0])
        assertEquals(0x1000, pids[1])
        assertEquals(0x0100, pids[2])
        assertEquals(0x0101, pids[3])
    }

    @Test
    fun `two viewers receive the identical packetized stream`() {
        val pump = pump()
        val first = streamOf(pump.openStream())
        val second = streamOf(pump.openStream())
        pump.feedVideo(keyFrame())
        pump.feedAudio(ByteArray(70) { 0x44 })
        pump.feedVideo(pFrame())
        // Both queues hold the same chunks, byte for byte — one packetization.
        val a = readQueued(first, 188 * 4)
        val b = readQueued(second, 188 * 4)
        assertArrayEquals(a, b)
    }

    @Test
    fun `nothing is packetized without viewers and clocks stay sane for the first viewer`() {
        val now = AtomicLong(0)
        val pump = pump(now)
        // Feeds with nobody listening must not crash or wedge the clocks.
        pump.feedVideo(keyFrame())
        now.addAndGet(10_000)
        pump.feedAudio(ByteArray(70) { 0x44 })
        val stream = streamOf(pump.openStream())
        pump.feedVideo(keyFrame())
        val bytes = readQueued(stream, 188 * 3)
        assertEquals(0x47.toByte(), bytes[0])
        assertEquals(0x0000, ((bytes[1].toInt() and 0x1F) shl 8) or (bytes[2].toInt() and 0xFF))
    }

    @Test
    fun `kick fires the socket-close hook exactly once`() {
        // The hook closes the viewer's socket so a writer blocked in a
        // socket write wakes at once; the read-side flag alone only fires
        // on its next read (a non-draining viewer delayed its kick by 26 s
        // on device). A second termination (kick vs stale-reap race) must
        // not re-fire it, and a throwing hook must not break the close.
        val pump = pump()
        var hookCalls = 0
        val stream = streamOf(pump.openStream(onTerminate = {
            hookCalls++
            throw RuntimeException("close blew up")
        }))
        val clientId = pump.clientIds().single()
        assertTrue(pump.kickClient(clientId))
        assertEquals(1, hookCalls)
        assertEquals(0, pump.getClientCount())
        assertThrows(IOException::class.java) { stream.read(ByteArray(16)) }
        assertEquals(1, hookCalls)
    }

    @Test
    fun `kick terminates the viewer stream with an io exception`() {
        val pump = pump()
        val stream = streamOf(pump.openStream())
        val clientId = pump.clientIds().single()
        assertTrue(clientId.startsWith("ts_"))
        assertTrue(pump.kickClient(clientId))
        assertEquals(0, pump.getClientCount())
        assertThrows(IOException::class.java) { stream.read(ByteArray(16)) }
        assertTrue(!pump.kickClient(clientId))
    }

    @Test
    fun `close all ends every viewer and fires each socket-close hook once`() {
        // The server-stop teardown: a viewer parked on an empty queue never
        // attempts a write, so the socket release alone cannot end it —
        // with the stale reap off it would park forever.
        val pump = pump()
        val hookCalls = java.util.concurrent.atomic.AtomicInteger()
        val first = streamOf(pump.openStream(onTerminate = { hookCalls.incrementAndGet() }))
        val second = streamOf(pump.openStream(onTerminate = { hookCalls.incrementAndGet() }))
        pump.closeAll()
        assertEquals(0, pump.getClientCount())
        assertTrue(pump.clientIds().isEmpty())
        assertEquals(2, hookCalls.get())
        assertThrows(IOException::class.java) { first.read(ByteArray(16)) }
        assertThrows(IOException::class.java) { second.read(ByteArray(16)) }
        // The handler's own teardown close after the failed write is a no-op.
        first.close()
        second.close()
        assertEquals(0, pump.getClientCount())
        assertEquals(2, hookCalls.get())
    }

    @Test
    fun `a stalled source reaps the parked viewer`() {
        val now = AtomicLong(0)
        val pump = pump(now)
        val stream = streamOf(pump.openStream())
        // No feed ever arrives; jump the clock past the stale timeout. The
        // read polls in real time (250 ms) and reaps on its next pass.
        now.addAndGet(StreamDefaults.HTTP_STALE_CLIENT_TIMEOUT_MS + 1)
        assertThrows(IOException::class.java) { stream.read(ByteArray(16)) }
        assertEquals(0, pump.getClientCount())
    }

    @Test(timeout = 5_000)
    fun `dependent frames cannot keep a viewer without a keyframe alive`() {
        val now = AtomicLong()
        val pump = pump(now)
        pump.openStream()
        pump.feedVideo(keyFrame())
        val waiting = streamOf(pump.openStream())
        now.addAndGet(StreamDefaults.HTTP_STALE_CLIENT_TIMEOUT_MS + 1)
        pump.feedVideo(pFrame())
        assertThrows(IOException::class.java) { waiting.read() }
        assertEquals(1, pump.getClientCount())
    }

    @Test(timeout = 5_000)
    fun `byte overflow preserves the partial chunk and only resets the slow viewer`() {
        val pump = pump()
        val slow = streamOf(pump.openStream())
        val fast = streamOf(pump.openStream())
        pump.feedVideo(keyFrame())
        val burst = readQueued(fast, 3 * 188)
        assertEquals(burst.first().toInt(), slow.read())
        val large = listOf(EncodedNalUnit(ByteArray(2 * 1024 * 1024), isKeyFrame = false))
        val buffer = ByteArray(3 * 1024 * 1024)
        repeat(2) {
            pump.feedVideo(large)
            assertTrue(fast.read(buffer) > large.single().data.size)
        }
        pump.feedAudio(ByteArray(50))
        pump.feedVideo(pFrame())
        assertEquals(2 * 188, fast.read(buffer))
        assertArrayEquals(burst.copyOfRange(1, burst.size), readQueued(slow, burst.size - 1))
        pump.feedVideo(keyFrame())
        assertArrayEquals(readQueued(fast, burst.size), readQueued(slow, burst.size))
    }

    @Test(timeout = 5_000)
    fun `a slow viewer drops old chunks instead of blocking the feed`() {
        val pump = pump()
        val stream = streamOf(pump.openStream())
        pump.feedVideo(keyFrame())
        readQueued(stream, 188 * 3)
        // Far more AUs than the queue holds (256 chunks): the feed must
        // complete without a reader draining the queue.
        repeat(400) { pump.feedVideo(pFrame()) }
        pump.feedVideo(keyFrame())
        val queued = ByteArray(188 * 260)
        assertEquals(3 * 188, stream.read(queued))
        assertEquals(0x0000, pidAt(queued, 0))
        assertEquals(0x1000, pidAt(queued, 1))
        assertEquals(0x0100, pidAt(queued, 2))
    }

    @Test(timeout = 5_000)
    fun `mid GOP join starts with fresh PSI and keyframe without interrupting existing viewer`() {
        val pump = pump()
        val first = streamOf(pump.openStream())
        pump.feedVideo(keyFrame())
        readQueued(first, 188 * 3)
        val second = streamOf(pump.openStream())
        pump.feedAudio(ByteArray(50))
        pump.feedVideo(pFrame())
        pump.feedVideo(keyFrame())
        val all = readQueued(first, 188 * 5)
        val joined = ByteArray(188 * 5)
        assertEquals(188 * 3, second.read(joined))
        assertEquals(0, pidAt(joined, 0))
        assertArrayEquals(all.copyOfRange(376, all.size), joined.copyOf(188 * 3))
    }

    @Test
    fun `only admitted viewers request a keyframe and simultaneous joins share one request`() {
        var requests = 0
        val now = AtomicLong()
        val pump = TsStreamPump(
            { 48_000 }, { 1 }, NetworkQualityMonitor(),
            requestKeyFrame = { requests++ }, nowMs = now::get,
        )
        pump.openStream()
        pump.openStream()
        assertEquals(1, requests)
        pump.feedVideo(keyFrame())
        assertEquals(503, pump.openStream(maxClients = 2).statusCode)
        assertEquals(1, requests)
        pump.openStream()
        assertEquals(2, requests)
        now.addAndGet(501)
        pump.openStream()
        assertEquals(3, requests)
    }

    @Test(timeout = 5_000)
    fun `a keyframe larger than the queue budget cannot release audio or evict the next burst`() {
        val pump = pump()
        val stream = streamOf(pump.openStream())
        pump.feedVideo(listOf(EncodedNalUnit(ByteArray(4 * 1024 * 1024), isKeyFrame = true)))
        pump.feedAudio(ByteArray(64))
        pump.feedVideo(pFrame())
        pump.feedVideo(keyFrame())
        val bytes = ByteArray(16_384)
        assertEquals(3 * 188, stream.read(bytes))
        assertEquals(0x0000, pidAt(bytes, 0))
        assertEquals(0x1000, pidAt(bytes, 1))
        assertEquals(0x0100, pidAt(bytes, 2))
        stream.close()
    }

    @Test
    fun `audio fed before the first keyframe never reaches the viewer`() {
        val pump = pump()
        val stream = streamOf(pump.openStream())
        pump.feedAudio(ByteArray(90) { 0x33 })
        pump.feedAudio(ByteArray(90) { 0x44 })
        pump.feedVideo(keyFrame())
        // Had the pre-keyframe audio packetized, an audio-PID packet would
        // lead the stream; the hold drops it, so the PAT leads instead.
        val head = readQueued(stream, 188 * 3)
        assertEquals(0x0000, pidAt(head, 0))
        assertEquals(0x1000, pidAt(head, 1))
        assertEquals(0x0100, pidAt(head, 2))
    }

    @Test
    fun `codec flip reset holds packets until the next keyframe`() {
        val pump = pump()
        val stream = streamOf(pump.openStream())
        pump.feedVideo(keyFrame())
        readQueued(stream, 188 * 3)
        pump.resetForCodecChange()
        pump.feedVideo(pFrame())
        pump.feedAudio(ByteArray(90) { 0x33 })
        pump.feedVideo(keyFrame())
        // Without the reset hold the P-frame (and audio) would precede this
        // burst; with it, the new codec's keyframe reopens with fresh PSI.
        val reopened = readQueued(stream, 188 * 3)
        assertEquals(0x0000, pidAt(reopened, 0))
        assertEquals(0x1000, pidAt(reopened, 1))
        assertEquals(0x0100, pidAt(reopened, 2))
    }

    @Test
    fun `stale reap honors its toggle`() {
        val now = AtomicLong(0)
        val pump = pump(now)
        pump.setStaleReapEnabled(false)
        val stream = streamOf(pump.openStream())
        now.addAndGet(StreamDefaults.HTTP_STALE_CLIENT_TIMEOUT_MS + 1)
        // With the reap off the parked read stays parked well past the
        // timeout (the MJPEG pump's persisted-toggle semantics).
        val reader = Thread { runCatching { stream.read(ByteArray(16)) } }
        reader.start()
        reader.join(700)
        assertTrue(reader.isAlive)
        stream.close()
        reader.join(2_000)
        assertTrue(!reader.isAlive)
    }

    @Test
    fun `the hub audio latch wins over the provider fallback for adts framing`() {
        // The provider says 48 kHz; the hub latch (the encoder's actual
        // config) says 44.1 kHz. ADTS must label frames with the latch —
        // this is the seam production wiring once dropped (manager sink →
        // transport → server pump), which no test exercised.
        val pump = TsStreamPump(
            audioSampleRateHz = { 48_000 },
            audioChannelCount = { 1 },
            networkQualityMonitor = NetworkQualityMonitor(),
            nowMs = { 0L },
        )
        val stream = streamOf(pump.openStream())
        pump.feedVideo(keyFrame())
        pump.setAudioFormat(44_100, 1)
        pump.feedAudio(ByteArray(90) { 0x33 })
        val bytes = readQueued(stream, 188 * 4)
        // The audio PES is the 4th packet (PAT, PMT, video, audio): locate
        // the ADTS syncframe (0xFFF...) inside it alone (PSI CRCs elsewhere
        // in the stream could contain the same byte pair by chance).
        val audioPacket = bytes.copyOfRange(3 * 188, 4 * 188)
        assertEquals(0x0101, pidAt(bytes, 3))
        val adts = (0 until audioPacket.size - 1).first {
            audioPacket[it] == 0xFF.toByte() && audioPacket[it + 1] == 0xF1.toByte()
        }
        val samplingIndex = (audioPacket[adts + 2].toInt() shr 2) and 0x0F
        assertEquals("44100 Hz is ADTS sampling index 4 (48000 would be 3)", 4, samplingIndex)
    }

    @Test
    fun `viewers register with the quality monitor`() {
        val monitor = NetworkQualityMonitor()
        val pump = pump(monitor = monitor)
        val stream = streamOf(pump.openStream())
        assertEquals(1, monitor.activeClients)
        stream.close()
        assertEquals(0, monitor.activeClients)
    }

    @Test
    fun `video chunks count as frames while audio bytes ride the throughput only`() {
        // The dashboard's per-client fps must read the video AU rate: a TS
        // viewer fed 30 AUs + ~47 AAC frames a second must not read ~77.
        val videoOnlyMonitor = NetworkQualityMonitor(nowMs = { 0L })
        val withAudioMonitor = NetworkQualityMonitor(nowMs = { 0L })
        val videoOnly = pump(monitor = videoOnlyMonitor)
        val withAudio = pump(monitor = withAudioMonitor)
        val videoStream = streamOf(videoOnly.openStream())
        val audioStream = streamOf(withAudio.openStream())
        for (fed in listOf(videoOnly, withAudio)) {
            fed.feedVideo(keyFrame())
            repeat(30) { fed.feedVideo(pFrame()) }
        }
        repeat(47) { withAudio.feedAudio(ByteArray(200)) }

        // Metrics record on dequeue, not enqueue: nothing is counted until
        // the viewer actually drains the queued chunks (so dropped chunks
        // for a stalled viewer never inflate FPS or throughput).
        assertEquals(0L, videoOnlyMonitor.getStatsSnapshot().clientDetails.values.single().framesSent)
        assertEquals(0L, withAudioMonitor.getStatsSnapshot().clientDetails.values.single().framesSent)

        // Drain every queued chunk: keyframe burst (PAT + PMT + IDR) + 30 P-frames
        // (188 B each), plus 47 audio PES packets (2 TS packets each).
        readQueued(videoStream, 188 * (3 + 30))
        readQueued(audioStream, 188 * (3 + 30 + 47 * 2))

        val videoOnlyDetail = videoOnlyMonitor.getStatsSnapshot().clientDetails.values.single()
        val withAudioDetail = withAudioMonitor.getStatsSnapshot().clientDetails.values.single()
        assertEquals(31L, videoOnlyDetail.framesSent)
        assertEquals("audio must not count as frames", 31L, withAudioDetail.framesSent)
        assertTrue(
            "audio bytes still ride the throughput",
            withAudioDetail.bytesSent > videoOnlyDetail.bytesSent,
        )
    }
}
