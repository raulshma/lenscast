package com.raulshma.lenscast.streaming

import com.raulshma.lenscast.core.NetworkQualityMonitor
import com.raulshma.lenscast.streaming.rtsp.EncodedNalUnit
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class TsStreamPumpFuzzTest {
    @Test(timeout = 10_000)
    fun `random partial reads preserve the same TS bytes and respect buffer boundaries`() {
        val random = Random(42)
        val pump = TsStreamPump({ 48_000 }, { 1 }, NetworkQualityMonitor(), nowMs = { 0L })
        repeat(100) {
            val a = pump.openStream()
            val b = pump.openStream()
            val first = (a.body as HttpResult.ResponseBody.Stream).stream
            val second = (b.body as HttpResult.ResponseBody.Stream).stream
            pump.feedVideo(listOf(EncodedNalUnit(random.nextBytes(random.nextInt(1, 4096)), isKeyFrame = true)))
            pump.feedAudio(random.nextBytes(random.nextInt(1, 512)))
            // The response must return available data even with space left in the buffer.
            val expected = ByteArray(16_384)
            val size = first.read(expected)
            assertTrue(size in 752 until expected.size && size % 188 == 0)
            val actual = ByteArray(size)
            var copied = 0
            while (copied < size) {
                val offset = random.nextInt(16)
                val length = random.nextInt(1, 512)
                val buffer = ByteArray(offset + length + 16) { 42 }
                val n = second.read(buffer, offset, length)
                assertTrue(n in 1..length)
                assertTrue((0 until offset).all { buffer[it] == 42.toByte() })
                assertTrue((offset + n until buffer.size).all { buffer[it] == 42.toByte() })
                buffer.copyInto(actual, copied, offset, offset + n)
                copied += n
            }
            assertArrayEquals(expected.copyOf(size), actual)
            if (random.nextBoolean()) assertTrue(pump.kickClient(a.headers.getValue("X-Client-Id")))
            first.close()
            second.close()
            assertEquals(0, pump.getClientCount())
        }
    }
}
