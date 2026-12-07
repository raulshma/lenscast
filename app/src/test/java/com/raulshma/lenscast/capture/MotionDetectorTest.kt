package com.raulshma.lenscast.capture

import com.raulshma.lenscast.camera.model.MotionZone
import com.raulshma.lenscast.capture.motion.MotionCaptureFrame
import com.raulshma.lenscast.capture.motion.MotionDetectorPolicy
import com.raulshma.lenscast.capture.motion.MotionEpisodeFacts
import com.raulshma.lenscast.capture.motion.MotionSampleView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections

/**
 * The frame-path detector over a 64×32 sensor frame, which gets one cell per
 * pixel on this rig, so a block of pixels maps exactly onto the grid. The
 * scene is 110 luma and a hand is 50: a 60 luma step. The frame path writes
 * [MotionDetector.rotation] on every frame, so rotation and zone behaviour
 * are pinned from the outside, through `feed`.
 *
 * Every episode needs two hit samples, and a hand that stays put reports
 * slightly less than 60 on its second sample (the backgrounds are already
 * learning it) — so wherever the peak is asserted, the second hand sits on
 * fresh cells.
 */
class MotionDetectorTest {

    private companion object {
        const val WIDTH = 64
        const val HEIGHT = 32
        const val STEP_MS = 100L
        const val STILL = 110
        const val HAND = 50

        /** The rig's Y plane: [STILL] everywhere, with a [HAND]-luma block over the sensor rectangle. */
        fun frame(x: Int = 0, y: Int = 0, w: Int = 0, h: Int = 0): ByteArray {
            val plane = ByteArray(WIDTH * HEIGHT) { STILL.toByte() }
            for (row in y until y + h) {
                for (col in x until x + w) plane[row * WIDTH + col] = HAND.toByte()
            }
            return plane
        }

        /** Sensor rows 0–11, columns 0–31: the picture's top-left quadrant at rotation 0. */
        fun topLeftHand() = frame(x = 0, y = 0, w = 32, h = 12)

        /** Sensor rows 0–11, columns 32–63: the top-left hand moved to fresh cells. */
        fun topRightHand() = frame(x = 32, y = 0, w = 32, h = 12)

        /** Sensor rows 12–15, columns 0–31: fresh cells, still in the picture's top-left at rotation 0. */
        fun midLeftHand() = frame(x = 0, y = 12, w = 32, h = 4)

        /** Sensor rows 16–27, columns 0–31: the picture's top-left quadrant at rotation 90. */
        fun bottomLeftHand() = frame(x = 0, y = 16, w = 32, h = 12)

        /** Sensor rows 28–31, columns 0–31: fresh cells beside the bottom-left hand. */
        fun bottomEdgeHand() = frame(x = 0, y = 28, w = 32, h = 4)

        fun zone(label: String, x: Float = 0f, y: Float = 0f, w: Float = 0.5f, h: Float = 0.5f) =
            MotionZone(label = label, x = x, y = y, width = w, height = h, enabled = true)

        /** The operator drew one zone over the picture's top-left quadrant. */
        fun doorway() = listOf(zone("Doorway"))
    }

    /** A detector on a still scene; [events] collects each episode's peak and zones. */
    private class Rig {
        val events: MutableList<Pair<Double, List<String>>> = Collections.synchronizedList(mutableListOf())

        /** Each reported episode's facts, beside [events]: the cells it opened with, and the threshold it was judged by. */
        val facts: MutableList<MotionEpisodeFacts?> = Collections.synchronizedList(mutableListOf())

        /** Runs after [events], on the frame thread, for a test that wants to look at the detector mid-report. */
        var onReported: ((MotionDetector) -> Unit)? = null

        // The rig's clock is the detector's too: [MotionDetector.episodeActive]
        // measures the age of the last sample on it.
        var now = 100_000L
            private set
        val detector: MotionDetector

        init {
            detector = MotionDetector(
                onMotion = { delta, zones, episodeFacts ->
                    events.add(delta to zones)
                    facts.add(episodeFacts)
                    onReported?.invoke(detector)
                },
                elapsedMs = { now },
            )
        }

        /** Feeds one frame at the next 100 ms tick and returns that tick. */
        fun feed(frame: ByteArray): Long {
            now += STEP_MS
            detector.feed(frame, WIDTH, HEIGHT, now)
            return now
        }

        /** Lets time pass with no frame: a stopped camera. */
        fun stall(ms: Long) {
            now += ms
        }

        /** Seeds the backgrounds and settles on the still scene. */
        fun warm(frames: Int = 3) = repeat(frames) { feed(frame()) }

        /** Opens an episode: two hits on fresh cells. */
        fun openEpisode() {
            feed(topLeftHand())
            feed(topRightHand())
        }
    }

    @Test
    fun `two hit samples open an episode and one alone does not`() {
        val rig = Rig()
        rig.detector.enabled = true
        rig.warm()
        rig.feed(topLeftHand())
        assertTrue("a single sample is a spike", rig.events.isEmpty())
        rig.feed(frame())
        rig.feed(frame())
        rig.feed(topLeftHand())
        rig.feed(topRightHand())
        // The episode reports the strongest changed cell's distance from the scene it left.
        assertEquals(listOf(60.0 to emptyList<String>()), rig.events)
    }

    @Test
    fun `rotation 90 - the picture's top-left zone watches the sensor's bottom-left`() {
        val rig = Rig()
        rig.detector.enabled = true
        rig.detector.rotation = 90
        rig.detector.zones = doorway()
        rig.warm()

        rig.feed(bottomLeftHand())
        rig.feed(bottomEdgeHand())
        assertEquals(listOf(60.0 to listOf("Doorway")), rig.events)

        rig.detector.reset()
        rig.warm()
        rig.feed(topLeftHand())
        rig.feed(topRightHand())
        assertEquals("the hands outside the zone are ignored", 1, rig.events.size)
    }

    @Test
    fun `a rotation write re-targets the evaluation`() {
        val rig = Rig()
        rig.detector.enabled = true
        rig.detector.zones = doorway()

        // Rotation 0: the picture's top-left is the sensor's top-left.
        rig.warm()
        rig.feed(topLeftHand())
        rig.feed(midLeftHand())
        assertEquals(listOf(60.0 to listOf("Doorway")), rig.events)

        // Same zone, same hands, quarter turn: the zone moved to the sensor's bottom-left.
        rig.detector.reset()
        rig.detector.rotation = 90
        rig.warm()
        rig.feed(topLeftHand())
        rig.feed(topRightHand())
        assertEquals(1, rig.events.size)

        // ...and the bottom-left hands are inside it.
        rig.feed(bottomLeftHand())
        rig.feed(bottomEdgeHand())
        assertEquals(2, rig.events.size)
    }

    @Test
    fun `an unchanged rotation write is a no-op`() {
        val rig = Rig()
        rig.detector.enabled = true
        rig.detector.zones = doorway()
        rig.warm()

        // The frame path writes the rotation on every frame; a re-seed here would swallow the first hit.
        repeat(50) { rig.detector.rotation = 0 }
        rig.feed(topLeftHand())
        rig.feed(midLeftHand())
        assertEquals(1, rig.events.size)
    }

    @Test
    fun `a zones write re-maps immediately`() {
        val rig = Rig()
        rig.detector.enabled = true
        rig.detector.rotation = 90
        // The picture's bottom-right quadrant: at 90° that is the sensor's top-right.
        rig.detector.zones = listOf(zone("Far", x = 0.5f, y = 0.5f))
        rig.warm()
        rig.feed(topLeftHand())
        rig.feed(midLeftHand())
        assertTrue(rig.events.isEmpty())

        // The operator replaces the zones with one over the picture's top-right quadrant:
        // at 90° that is the sensor's top-left, where the hands are.
        rig.detector.zones = listOf(zone("Window", x = 0.5f))
        rig.feed(topLeftHand())
        rig.feed(midLeftHand())
        assertEquals(listOf(listOf("Window")), rig.events.map { it.second })
    }

    @Test
    fun `frames closer than 100 ms apart are not sampled`() {
        val rig = Rig()
        val sampled = mutableListOf<Long>()
        rig.detector.captureSink = { sampled.add(it.timestampMs) }
        for (offset in listOf(0L, 33L, 66L, 99L, 100L, 133L, 200L)) {
            rig.detector.feed(topLeftHand(), WIDTH, HEIGHT, 1_000L + offset)
        }
        assertEquals(listOf(1_000L, 1_100L, 1_200L), sampled)
    }

    @Test
    fun `a capture sink keeps the sampling alive while detection is off, and nothing is reported`() {
        val rig = Rig()
        val frames = mutableListOf<MotionCaptureFrame>()
        rig.detector.captureSink = { frames.add(it) }
        rig.warm()
        rig.feed(topLeftHand())
        val at = rig.feed(topRightHand())
        assertTrue("nothing reaches the listener while disabled", rig.events.isEmpty())
        assertEquals(5, frames.size)

        // The sink sees the sampled grid and the sample's verdict.
        val last = frames.last()
        assertEquals(at, last.timestampMs)
        assertEquals(WIDTH, last.width)
        assertEquals(HEIGHT, last.height)
        assertEquals(0, last.rotation)
        assertEquals(64, last.grid.cols)
        assertEquals(32, last.grid.rows)
        assertEquals(STILL.toFloat(), last.grid.cells[0], 0f)
        assertEquals(HAND.toFloat(), last.grid.cells[40], 0f)
        assertTrue(last.sample.started)
        assertEquals(60f, last.sample.peakDelta, 0f)
    }

    // ── the diagnostics reads: the latest sample, its age, the re-baseline count ──

    @Test
    fun `the latest sample is nothing until the first one, and its age is kept on the detector's clock`() {
        val rig = Rig()
        rig.detector.enabled = true
        assertNull(rig.detector.latestSample())
        assertNull(rig.detector.sampleAgeMs())

        val at = rig.feed(frame())
        val sample = rig.detector.latestSample()!!
        assertEquals(at, sample.atMs)
        assertEquals(WIDTH, sample.cols)
        assertEquals(HEIGHT, sample.rows)
        assertEquals(WIDTH * HEIGHT, sample.changed.size)
        assertEquals(0L, rig.detector.sampleAgeMs())

        // Time passing with no frame ages the sample, whatever the wall clock does.
        rig.stall(1_500)
        assertEquals(1_500L, rig.detector.sampleAgeMs())
    }

    @Test
    fun `the mask is the upright picture, and a private copy a reader may hold`() {
        val rig = Rig()
        rig.detector.enabled = true
        rig.warm()
        rig.openEpisode()

        val held = rig.detector.latestSample()!!
        // The hands sat in the picture's rows 0–11; nothing below them moved.
        for (row in 12 until HEIGHT) {
            for (col in 0 until WIDTH) assertEquals("cell ($row, $col)", 0, held.changed[row * WIDTH + col].toInt())
        }
        // The hand that opened the episode is the fresh one, top right.
        for (row in 0 until 12) {
            for (col in 32 until WIDTH) assertEquals("cell ($row, $col)", 1, held.changed[row * WIDTH + col].toInt())
        }
        // With no zone, the count is the whole grid's.
        assertEquals(held.changed.count { it.toInt() != 0 }, held.changedCells)
        assertEquals(held.changedCells, held.totalChangedCells)

        // A reader keeps its sample as long as it likes: later samples are
        // other objects, and this mask does not move under it.
        val before = held.changed.copyOf()
        repeat(5) { rig.feed(frame()) }
        assertTrue(rig.detector.latestSample() !== held)
        assertTrue(before.contentEquals(held.changed))
    }

    @Test
    fun `an episode reports the cells it opened with and the threshold it was judged by - the sample's own`() {
        val rig = Rig()
        rig.detector.enabled = true
        var atReport: MotionSampleView? = null
        rig.onReported = { atReport = it.latestSample() }
        rig.warm()
        rig.openEpisode()

        assertEquals(1, rig.facts.size)
        val facts = rig.facts.single()!!
        // Published before the episode is reported: a listener that asks
        // reads the very sample it was just told about.
        val sample = atReport!!
        assertEquals(rig.now, sample.atMs)
        assertEquals(facts.changedCells, sample.changedCells)
        assertEquals(facts.threshold, sample.threshold, 0f)
        assertEquals("the episode's peak opens on its own sample", facts.changedCells, sample.episodePeakCells)
        assertTrue(facts.changedCells >= sample.minAreaCells)
        assertTrue(facts.threshold > 0f)
        assertEquals(MotionDetectorPolicy.minAreaCells(rig.detector.sensitivity), sample.minAreaCells)
        assertEquals(facts.changedCells, sample.changed.count { it.toInt() != 0 })
    }

    @Test
    fun `a zone's count is the zone's own - motion outside it moves the grid, not the count`() {
        val rig = Rig()
        rig.detector.enabled = true
        rig.detector.zones = doorway()
        rig.detector.rotation = 90
        rig.warm()

        // Top-left of the sensor, which the turned picture's zone does not cover.
        rig.feed(topLeftHand())
        rig.feed(topRightHand())

        val sample = rig.detector.latestSample()!!
        assertEquals(0, sample.changedCells)
        assertTrue(sample.totalChangedCells > 0)
        assertFalse(sample.hit)
        assertFalse(sample.active)
        assertTrue(rig.facts.isEmpty())
    }

    @Test
    fun `the episode's peak runs with it, stays with it once it is over, and starts over with the next`() {
        val rig = Rig()
        rig.detector.enabled = true
        rig.warm()
        assertEquals("no episode yet, no peak", 0, rig.detector.latestSample()!!.episodePeakCells)

        rig.openEpisode()
        val sample = rig.detector.latestSample()!!
        assertEquals("the peak opens on the opening sample", sample.changedCells, sample.episodePeakCells)

        // A busier sample inside the episode raises it; a reset forgets the
        // episode, and the peak stays with it — final, not cleared.
        rig.feed(frame(x = 0, y = 0, w = WIDTH, h = 14))
        val peak = rig.detector.latestSample()!!.episodePeakCells
        assertTrue("a wider hand inside the episode raised the peak", peak > sample.changedCells)

        // A quieter sample after it does not bring the peak back down.
        rig.feed(frame())
        assertTrue(rig.detector.latestSample()!!.changedCells < peak)
        assertEquals(peak, rig.detector.latestSample()!!.episodePeakCells)

        rig.detector.reset()
        rig.warm()
        assertEquals("final once the episode is over", peak, rig.detector.latestSample()!!.episodePeakCells)

        // The next episode starts its own.
        rig.feed(midLeftHand())
        rig.feed(bottomEdgeHand())
        val next = rig.detector.latestSample()!!
        assertEquals(2, rig.events.size)
        assertEquals(next.changedCells, next.episodePeakCells)
        assertTrue("a smaller episode, a smaller peak", next.episodePeakCells < peak)
    }

    @Test
    fun `the re-baseline count is the samples that re-seeded both backgrounds`() {
        val rig = Rig()
        val frames = mutableListOf<MotionCaptureFrame>()
        rig.detector.captureSink = { frames.add(it) }
        rig.warm()
        assertEquals("the first sample seeds the backgrounds", 1L, rig.detector.rebaseCount())

        // A hand is a quarter of the grid: the scene it left is still the scene.
        rig.feed(topLeftHand())
        rig.feed(topRightHand())
        assertEquals(1L, rig.detector.rebaseCount())

        // Most of the grid changes at once: a new scene. It takes more than
        // one luma step — the whole frame moving together is an exposure
        // change, which the detector absorbs — so three bands, the outer two
        // out-weighing the middle one, and each a good step from it: a wide
        // split lifts the noise floor to its cap (40), which a small step
        // would fall under.
        val scene = ByteArray(WIDTH * HEIGHT) { STILL.toByte() }
        for (row in 0 until HEIGHT) {
            val luma = when (row) {
                in 0..9 -> 0
                in 10..21 -> 50
                else -> 170
            }
            for (col in 0 until WIDTH) scene[row * WIDTH + col] = luma.toByte()
        }
        rig.feed(scene)
        assertTrue(frames.last().sample.rebaselined)
        assertEquals(2L, rig.detector.rebaseCount())

        rig.detector.reset()
        rig.feed(frame())
        assertTrue(frames.last().sample.rebaselined)
        assertEquals(3L, rig.detector.rebaseCount())
        // The count is what the samples themselves say, sample for sample.
        assertEquals(frames.count { it.sample.rebaselined }.toLong(), rig.detector.rebaseCount())
    }

    @Test
    fun `with detection off and no sink the feed does nothing`() {
        val rig = Rig()
        repeat(5) { rig.feed(topLeftHand()) }
        rig.detector.enabled = true
        val frames = mutableListOf<MotionCaptureFrame>()
        rig.detector.captureSink = { frames.add(it) }
        rig.feed(topLeftHand())
        assertTrue("the scene was never sampled before", frames.last().sample.rebaselined)
        rig.feed(topRightHand())
        assertTrue(rig.events.isEmpty())
        rig.feed(midLeftHand())
        assertEquals(1, rig.events.size)
    }

    @Test
    fun `reset re-seeds on the next sample and forgets an open episode`() {
        val rig = Rig()
        rig.detector.enabled = true
        rig.warm()
        rig.feed(topLeftHand())
        rig.feed(topRightHand())
        assertEquals(1, rig.events.size)

        // Whatever is in front of the lens at the re-seed becomes part of the new scene.
        rig.detector.reset()
        rig.feed(topLeftHand())
        rig.feed(topRightHand())
        assertEquals("one hit since the re-seed", 1, rig.events.size)
        rig.feed(midLeftHand())
        assertEquals(2, rig.events.size)
    }

    @Test
    fun `the way in re-seeds, and a re-applied true disturbs nothing`() {
        val rig = Rig()
        val frames = mutableListOf<MotionCaptureFrame>()
        rig.detector.captureSink = { frames.add(it) }
        rig.warm()
        // The sink kept the sampling alive while detection was off: motion is
        // already under way, an episode deep that was never reported.
        rig.feed(topLeftHand())
        rig.feed(topRightHand())
        assertTrue(rig.events.isEmpty())

        rig.detector.enabled = true
        rig.feed(frame())
        assertTrue("the frame under the lens becomes the new scene", frames.last().sample.rebaselined)
        rig.feed(topLeftHand())
        assertTrue("one hit since the re-seed", rig.events.isEmpty())
        rig.feed(topRightHand())
        assertEquals(1, rig.events.size)

        // The Settings Applier re-applies `true` for a sensitivity or zones
        // write: no re-seed, and the open episode is still the detector's to close.
        rig.detector.enabled = true
        rig.feed(frame())
        assertFalse("a re-applied true re-seeds nothing", frames.last().sample.rebaselined)
        rig.feed(frame())
        assertFalse(frames.last().sample.ended)
        rig.feed(frame())
        assertTrue(frames.last().sample.ended)
    }

    @Test
    fun `a truncated frame is sampled, not thrown onto the frame path`() {
        val rig = Rig()
        val frames = mutableListOf<MotionCaptureFrame>()
        rig.detector.captureSink = { frames.add(it) }
        rig.detector.feed(ByteArray(4), WIDTH, HEIGHT, 5_000L)
        assertEquals(1, frames.size)
        assertEquals(0f, frames.last().grid.cells[0], 0f)
        assertEquals(0f, frames.last().grid.cells[WIDTH * HEIGHT - 1], 0f)
    }

    // ── the published episode state — the ML gate's "motion continues" ──

    @Test
    fun `episodeActive follows the episode - closed until it opens, closed three quiet samples later`() {
        val rig = Rig()
        rig.detector.enabled = true
        assertFalse("nothing sampled yet", rig.detector.episodeActive)
        rig.warm()
        assertFalse(rig.detector.episodeActive)

        rig.feed(topLeftHand())
        assertFalse("one hit does not open an episode", rig.detector.episodeActive)
        rig.feed(topRightHand())
        assertTrue(rig.detector.episodeActive)

        rig.feed(frame())
        rig.feed(frame())
        assertTrue("two quiet samples keep it open", rig.detector.episodeActive)
        rig.feed(frame())
        assertFalse(rig.detector.episodeActive)
    }

    @Test
    fun `an episode is already published as open when it is reported`() {
        val rig = Rig()
        rig.detector.enabled = true
        var activeWhenReported: Boolean? = null
        rig.onReported = { activeWhenReported = it.episodeActive }
        rig.warm()
        rig.openEpisode()

        assertEquals(1, rig.events.size)
        assertEquals(true, activeWhenReported)
    }

    @Test
    fun `episodeActive reads closed once the sampling stops for longer than the re-seed gap`() {
        val rig = Rig()
        rig.detector.enabled = true
        rig.warm()
        rig.openEpisode()
        assertTrue(rig.detector.episodeActive)

        rig.stall(MotionDetectorPolicy.GAP_RESEED_MS.toLong() - 1)
        assertTrue(rig.detector.episodeActive)
        rig.stall(1)
        assertFalse("a stopped camera leaves no motion under way", rig.detector.episodeActive)
    }

    @Test
    fun `switching detection off, or a reset, closes the published episode at once`() {
        val rig = Rig()
        rig.detector.enabled = true
        rig.warm()
        rig.openEpisode()
        rig.detector.enabled = false
        assertFalse(rig.detector.episodeActive)

        rig.detector.enabled = true
        rig.warm()
        rig.openEpisode()
        assertTrue(rig.detector.episodeActive)
        rig.detector.reset()
        assertFalse(rig.detector.episodeActive)
    }

    @Test
    fun `a capture with detection off tracks episodes but publishes none`() {
        val rig = Rig()
        val frames = mutableListOf<MotionCaptureFrame>()
        rig.detector.captureSink = { frames.add(it) }
        rig.warm()
        rig.openEpisode()
        assertTrue("an episode is open in the capture", frames.last().sample.started)
        assertTrue(rig.events.isEmpty())
        assertFalse(rig.detector.episodeActive)
    }

    @Test
    fun `camera rebind clears open episode, settles AE changes, and fires no spike at settle end`() {
        val rig = Rig()
        rig.detector.enabled = true
        rig.warm()
        rig.openEpisode()
        assertEquals(1, rig.events.size)
        assertTrue(rig.detector.episodeActive)

        // Recording unbind/rebind clears the episode immediately and absorbs
        // AE/exposure shifts across the full REBIND_SETTLE_MS window.
        val rebaselinesBefore = rig.detector.rebaseCount()
        rig.detector.onCameraRebind()
        assertFalse(rig.detector.episodeActive)

        val settleTicks = (MotionDetectorPolicy.REBIND_SETTLE_MS / STEP_MS).toInt()
        // First half of settle shows old brightness; second half shifts to a new AE brightness.
        repeat(settleTicks / 2) { rig.feed(topLeftHand()) }
        val bright = ByteArray(WIDTH * HEIGHT) { 180.toByte() }
        repeat(settleTicks - settleTicks / 2) { rig.feed(bright) }
        // Even immediately after settle ends, the settled bright frame is the baseline.
        rig.feed(bright)
        rig.feed(bright)
        assertEquals("settle ramp must not trigger a post-rebind episode", 1, rig.events.size)
        assertEquals(rebaselinesBefore, rig.detector.rebaseCount())

        // Real motion after settle opens normally against the new baseline.
        rig.feed(topLeftHand())
        rig.feed(topRightHand())
        assertEquals(2, rig.events.size)
    }
}
