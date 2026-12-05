package com.raulshma.lenscast.capture.motion

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.zip.GZIPOutputStream

/**
 * The motion-capture file: what a phone records is what the replay harness
 * reads, gzipped or not. Samples are built by hand over a 3×2 grid with a
 * 4×2 plane; the recorder's own round trip is `MotionCaptureRecorderTest`'s.
 */
class MotionCaptureFileTest {

    private companion object {
        const val FILE_HEADER = 4 + 1 + 8
        const val SAMPLE_HEADER = 8 + 2 + 2 + 1 + 1 + 1 + 1 + 1
        const val GRID = 3 * 2
        const val PLANE = 4 * 2
        const val STARTED_AT = 1_700_000_000_000L
    }

    /** A sample at [timestampMs]: a 3×2 grid at 100 with two cells at 60.5, and the plane 0..7 when [rawPlane]. */
    private fun sample(timestampMs: Long, rawPlane: Boolean = false, rebaselined: Boolean = false, started: Boolean = false) =
        MotionCaptureSample(
            timestampMs = timestampMs,
            sensorWidth = 4,
            sensorHeight = 2,
            rotation = 90,
            grid = gridOf(3, 2, 100f) { paint(1, 0, 1, 2, 60.5f) },
            rawPlane = if (rawPlane) byteArrayOf(0, 1, 2, 3, 250.toByte(), 251.toByte(), 252.toByte(), 253.toByte()) else null,
            rebaselined = rebaselined,
            started = started,
            peakDelta = 39.6f,
        )

    private fun encode(vararg samples: MotionCaptureSample, gzip: Boolean = false): ByteArray {
        val bytes = ByteArrayOutputStream()
        val sink: OutputStream = if (gzip) GZIPOutputStream(bytes) else bytes
        MotionCaptureFile.Writer(sink, STARTED_AT).use { writer -> samples.forEach(writer::write) }
        return bytes.toByteArray()
    }

    private fun read(bytes: ByteArray, block: (MotionCaptureFile.Reader) -> Unit) {
        MotionCaptureFile.Reader(ByteArrayInputStream(bytes)).use(block)
    }

    private fun drain(reader: MotionCaptureFile.Reader): List<MotionCaptureSample> =
        generateSequence { reader.next() }.toList()

    private fun assertSameSamples(expected: List<MotionCaptureSample>, actual: List<MotionCaptureSample>) {
        assertEquals(expected.size, actual.size)
        expected.zip(actual).forEach { (want, got) ->
            assertEquals(want.timestampMs, got.timestampMs)
            assertEquals(want.sensorWidth, got.sensorWidth)
            assertEquals(want.sensorHeight, got.sensorHeight)
            assertEquals(want.rotation, got.rotation)
            assertEquals(want.grid.cols, got.grid.cols)
            assertEquals(want.grid.rows, got.grid.rows)
            // The grid and the peak are stored rounded to whole luma.
            val rounded = want.grid.cells.map { Math.round(it).toFloat() }
            assertArrayEquals(rounded.toFloatArray(), got.grid.cells, 0f)
            assertEquals(Math.round(want.peakDelta).toFloat(), got.peakDelta, 0f)
            assertEquals(want.rebaselined, got.rebaselined)
            assertEquals(want.started, got.started)
            assertArrayEquals(want.rawPlane, got.rawPlane)
        }
    }

    @Test
    fun `a capture round-trips sample by sample`() {
        val samples = listOf(
            sample(1_000, rawPlane = true, rebaselined = true),
            sample(1_100, started = true),
            sample(1_200, rawPlane = true, started = true),
        )
        read(encode(*samples.toTypedArray())) { reader ->
            assertEquals(STARTED_AT, reader.startedAtWallMs)
            assertFalse(reader.truncated)
            assertSameSamples(samples, drain(reader))
        }
    }

    @Test
    fun `a gzipped file reads back the same`() {
        val samples = listOf(sample(1_000, rawPlane = true), sample(1_100))
        read(encode(*samples.toTypedArray(), gzip = true)) { reader ->
            assertFalse(reader.truncated)
            assertSameSamples(samples, drain(reader))
        }
    }

    @Test
    fun `a header alone is an empty capture`() {
        read(encode()) { reader ->
            assertNull(reader.next())
            assertNull("asking again stays at the end", reader.next())
            assertFalse(reader.truncated)
        }
    }

    @Test
    fun `a file cut short ends with the truncation flag`() {
        val whole = encode(sample(1_000), sample(1_100, rawPlane = true))
        val second = FILE_HEADER + SAMPLE_HEADER + GRID
        // Inside the second sample's header, its grid, and its plane.
        for (cut in listOf(second + 4, second + SAMPLE_HEADER + 3, second + SAMPLE_HEADER + GRID + PLANE - 1)) {
            read(whole.copyOf(cut)) { reader ->
                assertEquals(1_000L, reader.next()?.timestampMs)
                assertNull("the partial sample is dropped", reader.next())
                assertTrue(reader.truncated)
            }
        }
    }

    @Test
    fun `a sample that declares no grid is refused`() {
        val bytes = encode(sample(1_000))
        bytes[FILE_HEADER + 13] = 0 // cols
        val error = assertThrows(IOException::class.java) { read(bytes) { it.next() } }
        assertEquals("A sample declares a 0×2 grid", error.message)
    }

    @Test
    fun `another signature, a newer version, or a file too short is refused`() {
        val notOurs = "NOPE".toByteArray() + encode()
        assertEquals(
            "Not a motion capture file: it starts with \"NOPE\"",
            assertThrows(IOException::class.java) { read(notOurs) {} }.message,
        )
        val newer = encode().also { it[4] = 2 }
        assertEquals(
            "Unsupported motion capture version 2 (this build reads 1)",
            assertThrows(IOException::class.java) { read(newer) {} }.message,
        )
        val short = ByteArray(5) { 'L'.code.toByte() }
        assertEquals(
            "Not a motion capture file: it is too short",
            assertThrows(IOException::class.java) { read(short) {} }.message,
        )
    }

    @Test
    fun `a raw plane shorter than the frame is refused`() {
        val short = MotionCaptureSample(1_000, sensorWidth = 4, sensorHeight = 2, rotation = 0, grid = gridOf(3, 2, 100f), rawPlane = ByteArray(7))
        assertThrows(IllegalArgumentException::class.java) { encode(short) }
    }

    @Test
    fun `the size of a file is the sum of its samples`() {
        val bare = sample(1_000)
        val raw = sample(1_000, rawPlane = true)
        assertEquals(encode(bare, bare).size.toLong(), MotionCaptureFile.sizeOf(bare, 2))
        assertEquals(encode(raw).size.toLong(), MotionCaptureFile.sizeOf(raw, 1))
    }

    @Test
    fun `a sample copies the frame's buffers and keeps the verdict`() {
        val pipeline = MotionGridPipeline()
        val yuv = ByteArray(16 * 8) { 100.toByte() }
        val grid = LumaGridSampler.sample(yuv, 16, 8, 90)
        val frame = MotionCaptureFrame(yuv, 16, 8, 90, grid, pipeline.process(grid, 5_000L), 5_000L)
        val sample = MotionCaptureSample.from(frame, rawPlane = true)

        assertEquals(5_000L, sample.timestampMs)
        assertEquals(16, sample.sensorWidth)
        assertEquals(8, sample.sensorHeight)
        assertEquals(90, sample.rotation)
        assertTrue("the first sample seeds the backgrounds", sample.rebaselined)
        assertEquals(frame.sample.peakDelta, sample.peakDelta, 0f)
        assertEquals(128L, sample.planeBytes)

        // The camera's buffer and the detector's grid move on.
        yuv.fill(0)
        grid.cells.fill(0f)
        assertEquals(100f, sample.rawPlane!!.average().toFloat(), 0f)
        assertEquals(100f, sample.grid.cells.average().toFloat(), 0f)

        val gridOnly = MotionCaptureSample.from(frame, rawPlane = false)
        assertNull(gridOnly.rawPlane)
        assertEquals(0L, gridOnly.planeBytes)
    }
}
