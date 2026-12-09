package com.raulshma.lenscast.capture.motion

import com.raulshma.lenscast.camera.model.MotionZone
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * The committed fixtures, each replayed through the real detector against
 * its sidecar. A failure here is the detector's answer having changed: a
 * regression, or an improvement the sidecar has not been told about.
 */
class MotionFixtureReplayTest {

    @get:Rule
    val temporary = TemporaryFolder()

    private val committed: List<Pair<MotionCaptureSource, MotionExpectation>> by lazy { MotionFixtures.onClasspath() }

    private fun fixture(name: String): MotionCaptureSource = committed.single { it.first.name == "$name.lcmf" }.first

    @Test
    fun `every committed fixture meets its sidecar`() {
        assertTrue("no fixtures on the classpath", committed.isNotEmpty())
        assertEquals(emptyList<String>(), committed.flatMap { (capture, expectation) -> MotionFixtures.verify(capture, expectation) })
    }

    /** The recipes are documentation; the files are what the harness replays. */
    @Test
    fun `the synthetic scenes still generate the committed fixtures`() {
        val regenerated = temporary.newFolder()
        SyntheticMotionScenes.writeAll(regenerated)
        for (scene in SyntheticMotionScenes.ALL) {
            val expected = MotionFixtures.grids(fixture(scene.expectation.name))
            val actual = MotionFixtures.grids(MotionCaptureSource.of(File(regenerated, scene.expectation.name + ".lcmf")))
            assertEquals("${scene.expectation.name}: sample count", expected.size, actual.size)
            for (i in expected.indices) assertArrayEquals("${scene.expectation.name}: sample $i", expected[i], actual[i])
        }
    }

    @Test
    fun `the walk outside the zones is seen once the zones come off`() {
        assertEquals(1, MotionReplay.replay(fixture("outside-zones")).episodes.size)
    }

    /** Zones are identified on the wire by their place in the picture, so their ids are left out of the comparison. */
    @Test
    fun `a sidecar round-trips through its JSON`() {
        val original = MotionExpectation(
            name = "night-door",
            scene = "A person comes through a door.",
            light = "night, street light",
            sensitivity = 0.7f,
            zones = listOf(MotionZone(label = "door", x = 0.4f, y = 0.1f, width = 0.3f, height = 0.9f)),
            episodes = 1,
            detectWithinSec = 1.5,
            maxEpisodeSec = 4.0,
            quietFromSec = 6.0,
            rebaselinesMin = 0,
            rebaselinesMax = 0,
            neverDetectAt = listOf(0.1f, 0.3f),
            note = "recorded on a porch",
        )
        val parsed = MotionFixtures.parse(MotionFixtures.toJson(original))
        fun withoutIds(zones: List<MotionZone>) = zones.map { zone ->
            zone.copy(id = "", polygons = zone.polygons.map { it.copy(id = "") })
        }
        assertEquals(original.copy(zones = withoutIds(original.zones)), parsed.copy(zones = withoutIds(parsed.zones)))
    }

    @Test
    fun `a sidecar with an unknown key is refused`() {
        val json = MotionFixtures.toJson(MotionExpectation("night-door", "A door.", "night")).replaceFirst("{", "{\"episode\": 1,")
        val error = assertThrows(IllegalStateException::class.java) { MotionFixtures.parse(json) }
        assertTrue(error.message!!, error.message!!.contains("episode"))
    }

    @Test
    fun `a raw plane that does not match its grid fails the replay`() {
        val plane = ByteArray(16 * 8) { (it * 7).toByte() }
        val grid = LumaGridSampler.sample(plane, 16, 8, 0)
        val sound = temporary.newFile("sound.lcmo")
        MotionCaptureFile.Writer(sound.outputStream(), 0L).use { it.write(MotionCaptureSample(0, 16, 8, 0, grid, plane)) }
        assertEquals(1, MotionReplay.replay(MotionCaptureSource.of(sound)).samples)

        val tampered = LumaGrid(16, 8).also { grid.cells.copyInto(it.cells) }
        tampered.cells[0] += 30f
        val broken = temporary.newFile("broken.lcmo")
        MotionCaptureFile.Writer(broken.outputStream(), 0L).use { it.write(MotionCaptureSample(0, 16, 8, 0, tampered, plane)) }
        assertThrows(IllegalStateException::class.java) { MotionReplay.replay(MotionCaptureSource.of(broken)) }
    }
}
