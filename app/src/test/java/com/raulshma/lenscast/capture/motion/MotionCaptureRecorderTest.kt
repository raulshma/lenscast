package com.raulshma.lenscast.capture.motion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * The capture recorder over a 16×8 rig sampled as the detector samples it
 * (a 16×8 grid — one cell per pixel at this size — and a 128-byte plane), so
 * a capture runs in milliseconds. The grace is 40 ms and every wait is bounded.
 */
class MotionCaptureRecorderTest {

    private companion object {
        const val WIDTH = 16
        const val HEIGHT = 8

        /** The file header, then one grid-only sample of this rig on disk: sample header and grid. */
        const val FILE_HEADER_BYTES = 4 + 1 + 8
        const val SAMPLE_BYTES = (8 + 2 + 2 + 1 + 1 + 1 + 1 + 1) + WIDTH * HEIGHT
        const val GRACE_MS = 40L
    }

    @get:Rule
    val temporary = TemporaryFolder()

    private val autoStops = AtomicInteger()
    private var wallMs = 1_700_000_000_000L

    /** A recorder on [directory] with a 40 ms grace and a byte [budget]. */
    private fun newRecorder(directory: File, budget: Long = MotionCaptureRecorder.MAX_TOTAL_BYTES) =
        MotionCaptureRecorder(
            directory = { directory },
            wallClockMs = { wallMs },
            autoStopGraceMs = GRACE_MS,
            maxTotalBytes = budget,
            onAutoStopped = { autoStops.incrementAndGet() },
        )

    /** A flat [luma] frame of the rig at [timestampMs], sampled as the detector would. */
    private fun frame(luma: Int, timestampMs: Long, pipeline: MotionGridPipeline): MotionCaptureFrame {
        val yuv = ByteArray(WIDTH * HEIGHT) { luma.toByte() }
        val grid = LumaGridSampler.sample(yuv, WIDTH, HEIGHT, 0)
        return MotionCaptureFrame(yuv, WIDTH, HEIGHT, 0, grid, pipeline.process(grid, timestampMs), timestampMs)
    }

    /** One whole capture of [luma] frames 100 ms apart from 1 s, stopped by hand. */
    private fun capture(recorder: MotionCaptureRecorder, vararg luma: Int): MotionCaptureRecorder.Summary {
        recorder.start(10_000, rawPlanes = false)
        val pipeline = MotionGridPipeline()
        luma.forEachIndexed { i, value -> assertTrue(recorder.offer(frame(value, 1_000L + i * 100L, pipeline))) }
        return recorder.stop()!!
    }

    private fun files(directory: File): List<String> = directory.listFiles()!!.map { it.name }.sorted()

    /** Waits for [condition], five seconds at most. */
    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!condition() && System.nanoTime() < deadline) Thread.sleep(5)
        assertTrue("timed out waiting", condition())
    }

    @Test
    fun `the frames offered are recorded and read back as they were`() {
        val dir = temporary.newFolder()
        val recorder = newRecorder(dir)
        recorder.start(10_000, rawPlanes = true)
        val pipeline = MotionGridPipeline()
        val frames = listOf(100, 160, 160).mapIndexed { i, luma -> frame(luma, 1_000L + i * 100L, pipeline) }
        assertTrue(frames.all(recorder::offer))
        val summary = recorder.stop()!!

        assertTrue(summary.recorded)
        assertEquals(3, summary.samples)
        assertNull(summary.failure)
        assertEquals(0, summary.dropped)
        assertEquals(WIDTH, summary.cols)
        assertEquals(HEIGHT, summary.rows)
        assertEquals(WIDTH, summary.sensorWidth)
        assertEquals(HEIGHT, summary.sensorHeight)
        assertEquals(0, summary.rotation)
        assertTrue(summary.rawPlanes)
        assertEquals(MotionCaptureFile.sizeOf(MotionCaptureSample.from(frames[0], rawPlane = true), 3), summary.bytes)
        assertEquals(summary.bytes, summary.file!!.length())
        assertEquals(listOf(summary.file!!.name), files(dir))
        assertEquals(summary, recorder.lastSummary)
        assertFalse(recorder.active)

        MotionCaptureFile.Reader(summary.file!!.inputStream()).use { reader ->
            val samples = generateSequence { reader.next() }.toList()
            assertEquals(listOf(1_000L, 1_100L, 1_200L), samples.map { it.timestampMs })
            assertTrue("the seed sample's verdict is recorded", samples[0].rebaselined)
            assertEquals(100f, samples[0].grid.cells.average().toFloat(), 0f)
            assertEquals(160f, samples[2].grid.cells.average().toFloat(), 0f)
            assertEquals(100, samples[0].rawPlane!![127].toInt() and 0xFF)
        }
    }

    @Test
    fun `without raw planes the file holds only the grids`() {
        val recorder = newRecorder(temporary.newFolder())
        val summary = capture(recorder, 100, 160)
        assertFalse(summary.rawPlanes)
        assertEquals(FILE_HEADER_BYTES + SAMPLE_BYTES * 2L, summary.bytes)
        MotionCaptureFile.Reader(summary.file!!.inputStream()).use { reader ->
            assertNull(reader.next()!!.rawPlane)
        }
    }

    @Test
    fun `a capture ends by itself at its length limit`() {
        val recorder = newRecorder(temporary.newFolder())
        recorder.start(1_000, rawPlanes = false)
        val pipeline = MotionGridPipeline()
        // 0 … 1000 ms: the eleventh frame sits exactly on the limit and closes the capture.
        for (i in 0..10) assertTrue(recorder.offer(frame(100, 1_000L + i * 100L, pipeline)))
        await { autoStops.get() == 1 }
        assertFalse(recorder.active)
        assertEquals(11, recorder.lastSummary!!.samples)
        assertTrue(recorder.lastSummary!!.recorded)
        assertFalse("nothing past the limit is taken", recorder.offer(frame(100, 2_100L, pipeline)))
        assertNull("it already ended", recorder.stop())
    }

    @Test
    fun `a capture whose frames never come ends after the limit plus the grace and leaves no file`() {
        val dir = temporary.newFolder()
        val recorder = newRecorder(dir)
        val started = System.nanoTime()
        recorder.start(100, rawPlanes = false)
        await { autoStops.get() == 1 }
        val elapsed = System.nanoTime() - started
        assertTrue("the limit is waited out first", elapsed >= TimeUnit.MILLISECONDS.toNanos(100))
        val summary = recorder.lastSummary!!
        assertFalse(summary.recorded)
        assertEquals(MotionCaptureRecorder.NO_FRAMES, summary.failure)
        assertFalse(summary.rawPlanes)
        assertTrue(files(dir).isEmpty())
    }

    @Test
    fun `a capture whose frames stop coming ends after the grace`() {
        val recorder = newRecorder(temporary.newFolder())
        recorder.start(10_000, rawPlanes = false)
        val pipeline = MotionGridPipeline()
        assertTrue(recorder.offer(frame(100, 1_000L, pipeline)))
        assertTrue(recorder.offer(frame(160, 1_100L, pipeline)))
        await { autoStops.get() == 1 }
        val summary = recorder.lastSummary!!
        assertTrue(summary.recorded)
        assertEquals(2, summary.samples)
        assertEquals(FILE_HEADER_BYTES + SAMPLE_BYTES * 2L, summary.bytes)
    }

    @Test
    fun `a stop before any frame leaves no file`() {
        val recorder = newRecorder(temporary.newFolder())
        recorder.start(10_000, rawPlanes = false)
        val summary = recorder.stop()!!
        assertFalse(summary.recorded)
        assertEquals(MotionCaptureRecorder.NO_FRAMES, summary.failure)
        assertEquals(summary, recorder.lastSummary)
        assertEquals("a stop is not an auto-stop", 0, autoStops.get())
        assertFalse(recorder.active)
    }

    @Test
    fun `a second start while one runs is refused`() {
        val dir = temporary.newFolder()
        val recorder = newRecorder(dir)
        recorder.start(10_000, rawPlanes = false)
        assertThrows(IllegalStateException::class.java) { recorder.start(10_000, rawPlanes = false) }
        assertEquals("the refused start leaves no file behind", 1, files(dir).size)
        assertTrue("the first capture still runs", recorder.active)
        assertTrue(recorder.offer(frame(100, 1_000L, MotionGridPipeline())))
        assertEquals(1, recorder.stop()!!.samples)
    }

    @Test
    fun `frames offered while nothing runs are refused`() {
        val recorder = newRecorder(temporary.newFolder())
        assertFalse(recorder.offer(frame(100, 1_000L, MotionGridPipeline())))
        assertNull(recorder.stop())
        assertNull(recorder.lastSummary)
    }

    @Test
    fun `a frame's buffers can change after the offer`() {
        val recorder = newRecorder(temporary.newFolder())
        recorder.start(10_000, rawPlanes = true)
        val frame = frame(100, 1_000L, MotionGridPipeline())
        assertTrue(recorder.offer(frame))
        // The camera's buffer and the detector's grid move on before the write lands.
        frame.yuv.fill(0)
        frame.grid.cells.fill(0f)
        val summary = recorder.stop()!!
        MotionCaptureFile.Reader(summary.file!!.inputStream()).use { reader ->
            val sample = reader.next()!!
            assertEquals(100f, sample.grid.cells.average().toFloat(), 0f)
            assertEquals(100, sample.rawPlane!!.first().toInt() and 0xFF)
        }
    }

    @Test
    fun `the newest five captures are kept`() {
        val dir = temporary.newFolder()
        val recorder = newRecorder(dir)
        val written = (1..7).map {
            wallMs += 1_000
            capture(recorder, 100).file!!
        }
        assertEquals(written.takeLast(5).map { it.name }, files(dir))
    }

    @Test
    fun `captures past the byte budget go oldest first`() {
        val dir = temporary.newFolder()
        val recorder = newRecorder(dir, budget = FILE_HEADER_BYTES + SAMPLE_BYTES * 5L / 2)
        val written = (1..4).map {
            wallMs += 1_000
            capture(recorder, 100).file!!
        }
        assertEquals(written.takeLast(2).map { it.name }, files(dir))
    }

    @Test
    fun `the newest capture is kept whatever its size`() {
        val dir = temporary.newFolder()
        val recorder = newRecorder(dir, budget = 1L)
        val first = capture(recorder, 100).file!!
        wallMs += 1_000
        val second = capture(recorder, 100).file!!
        // Each outgrew the budget as it landed; only the older one goes.
        assertEquals(listOf(second.name), files(dir))
        assertFalse(first.exists())
        assertTrue(second.exists())
    }

    @Test
    fun `a directory that cannot be written fails the start`() {
        val blocked = temporary.newFile("not-a-directory")
        val recorder = newRecorder(blocked)
        assertThrows(IOException::class.java) { recorder.start(1_000, rawPlanes = false) }
        assertFalse(recorder.active)
    }
}
