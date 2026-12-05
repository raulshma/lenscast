package com.raulshma.lenscast.capture

import com.raulshma.lenscast.camera.model.MotionZone
import com.raulshma.lenscast.capture.motion.MotionCaptureFrame
import com.raulshma.lenscast.capture.motion.MotionDetectorPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

        /** Runs after [events], on the frame thread, for a test that wants to look at the detector mid-report. */
        var onReported: ((MotionDetector) -> Unit)? = null

        // The rig's clock is the detector's too: [MotionDetector.episodeActive]
        // measures the age of the last sample on it.
        var now = 100_000L
            private set
        val detector: MotionDetector

        init {
            detector = MotionDetector(
                onMotion = { delta, zones ->
                    events.add(delta to zones)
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
}
