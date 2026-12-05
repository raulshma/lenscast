package com.raulshma.lenscast.streaming.web

import com.raulshma.lenscast.capture.motion.LumaGridSampler
import com.raulshma.lenscast.capture.motion.MotionCaptureFile
import com.raulshma.lenscast.capture.motion.MotionCaptureFrame
import com.raulshma.lenscast.capture.motion.MotionCaptureRecorder
import com.raulshma.lenscast.capture.motion.MotionGridPipeline
import com.raulshma.lenscast.core.AppJson
import com.raulshma.lenscast.streaming.model.MotionCaptureResponseDto
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * The capture routes over a real recorder in a temporary cache and a 16×8
 * rig sampled as the detector samples it (one cell per pixel at this size),
 * so a capture runs in milliseconds. The sink is captured, not mocked: the
 * tests feed it the way the detector would.
 */
class MotionCaptureWebHandlerTest {

    private companion object {
        const val WIDTH = 16
        const val HEIGHT = 8
        val adapter = AppJson.moshi.adapter(MotionCaptureResponseDto::class.java)
    }

    @get:Rule
    val temporary = TemporaryFolder()

    /** The detector's sink, as the handler last left it. */
    private var sink: ((MotionCaptureFrame) -> Unit)? = null

    private val handlers = mutableListOf<MotionCaptureWebHandler>()
    private val pipeline = MotionGridPipeline()

    @After
    fun tearDown() {
        handlers.forEach { handler -> runBlocking { handler.stop() } }
    }

    private fun newHandler(cacheDirectory: File = temporary.newFolder()): MotionCaptureWebHandler =
        MotionCaptureWebHandler(setSink = { sink = it }, cacheDirectory = cacheDirectory).also(handlers::add)

    private fun start(handler: MotionCaptureWebHandler, seconds: Int? = null, rawPlanes: Boolean? = null): MotionCaptureResponseDto =
        adapter.fromJson(runBlocking { handler.start(seconds, rawPlanes) })!!

    private fun stop(handler: MotionCaptureWebHandler): MotionCaptureResponseDto =
        adapter.fromJson(runBlocking { handler.stop() })!!

    /** A still frame of the rig at [timestampMs], through the detector's own sampling. */
    private fun frame(timestampMs: Long): MotionCaptureFrame {
        val yuv = ByteArray(WIDTH * HEIGHT) { 100 }
        val grid = LumaGridSampler.sample(yuv, WIDTH, HEIGHT, 0)
        return MotionCaptureFrame(yuv, WIDTH, HEIGHT, 0, grid, pipeline.process(grid, timestampMs), timestampMs)
    }

    private fun captures(cache: File): List<File> =
        File(cache, MotionCaptureWebHandler.CAPTURE_DIRECTORY).listFiles().orEmpty().sortedBy { it.name }

    private fun timestamps(file: File): List<Long> =
        MotionCaptureFile.Reader(file.inputStream()).use { reader -> generateSequence { reader.next() }.map { it.timestampMs }.toList() }

    /** Waits for [condition], five seconds at most. */
    private fun await(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!condition() && System.nanoTime() < deadline) Thread.sleep(5)
        assertTrue(what, condition())
    }

    @Test
    fun `a start answers at once with its limit and installs the sink`() {
        val handler = newHandler()
        assertNull(sink)
        val started = runBlocking { handler.start(seconds = 5, rawPlanes = false) }
        assertEquals("""{"success":true,"state":"started","seconds":5,"rawPlanes":false}""", started)
        sink!!(frame(1_000))
        assertEquals("the detector's frames now reach the recorder", 1, stop(handler).samples)
    }

    @Test
    fun `the length defaults to ten seconds, raw planes to on, and the length is bounded`() {
        val handler = newHandler()
        val defaults = start(handler)
        assertEquals(10, defaults.seconds)
        assertTrue(defaults.rawPlanes)
        assertEquals(1, start(handler, seconds = 0).seconds)
        assertEquals(30, start(handler, seconds = 99).seconds)
        assertFalse(start(handler, rawPlanes = false).rawPlanes)
    }

    @Test
    fun `a stop answers with the file that landed and takes the sink off`() {
        val cache = temporary.newFolder()
        val handler = newHandler(cache)
        start(handler)
        (1_000L..1_200L step 100L).forEach { sink!!(frame(it)) }

        val stopped = stop(handler)
        assertNull(sink)
        assertTrue(stopped.success)
        assertEquals("stopped", stopped.state)
        assertEquals(3, stopped.samples)
        assertEquals(0, stopped.droppedSamples)
        assertEquals(WIDTH, stopped.cols)
        assertEquals(HEIGHT, stopped.rows)
        assertEquals(0, stopped.rotation)
        assertTrue(stopped.rawPlanes)
        assertNull(stopped.error)

        val file = captures(cache).single()
        assertEquals(stopped.fileName, file.name)
        assertEquals(stopped.bytes, file.length())
        assertEquals(listOf(1_000L, 1_100L, 1_200L), timestamps(file))
    }

    @Test
    fun `a stop with nothing running reports the last capture`() {
        val handler = newHandler()
        start(handler)
        sink!!(frame(1_000))
        val first = stop(handler)
        assertTrue(first.success)
        assertEquals(1, first.samples)
        assertEquals(first, stop(handler))
    }

    @Test
    fun `a stop before any capture reports that none has run`() {
        val stopped = stop(newHandler())
        assertFalse(stopped.success)
        assertEquals("stopped", stopped.state)
        assertEquals(MotionCaptureWebHandler.NO_CAPTURE, stopped.error)
    }

    @Test
    fun `a capture with no frame reports why there is no file`() {
        val cache = temporary.newFolder()
        val stopped = stop(newHandler(cache).also { start(it) })
        assertFalse(stopped.success)
        assertEquals(MotionCaptureRecorder.NO_FRAMES, stopped.error)
        assertEquals(0, stopped.droppedSamples)
        assertTrue(captures(cache).isEmpty())
    }

    @Test
    fun `a capture that ends by itself takes the sink off`() {
        val handler = newHandler()
        start(handler, seconds = 1)
        // 0 … 1000 ms: the frame on the limit is the last recorded, and one
        // past it — still handed over while the file lands — is not. Held as
        // the detector holds it for the frame in hand: the writer thread
        // takes the sink off the moment the closing frame is written, and
        // under load it can get there before this hand-off.
        val handOff = sink!!
        for (i in 0..11) handOff(frame(1_000L + i * 100L))
        await("the sink comes off once the file lands") { sink == null }

        val stopped = stop(handler)
        assertTrue(stopped.success)
        assertEquals(11, stopped.samples)
        assertEquals(0, stopped.droppedSamples)
    }

    @Test
    fun `a start replaces the running capture`() {
        val cache = temporary.newFolder()
        val handler = newHandler(cache)
        start(handler)
        sink!!(frame(1_000))
        sink!!(frame(1_100))

        val again = start(handler, seconds = 5)
        assertEquals("started", again.state)
        assertEquals(5, again.seconds)

        // The replaced capture landed whole; the new one, fed nothing, leaves no file.
        assertEquals(MotionCaptureRecorder.NO_FRAMES, stop(handler).error)
        assertEquals(listOf(1_000L, 1_100L), timestamps(captures(cache).single()))
    }

    @Test
    fun `a cache that cannot be written fails the start and installs no sink`() {
        val handler = newHandler(temporary.newFile("not-a-directory"))
        val failed = start(handler)
        assertFalse(failed.success)
        assertEquals("stopped", failed.state)
        assertTrue(failed.error!!.startsWith("the capture could not start: "))
        assertNull(sink)
    }
}
