package com.raulshma.lenscast.streaming.web

import com.raulshma.lenscast.capture.DetectionCoordinator
import com.raulshma.lenscast.capture.SuppressedEpisode
import com.raulshma.lenscast.capture.SuppressedEpisodeStore
import com.raulshma.lenscast.capture.model.DetectionClassPolicy
import com.raulshma.lenscast.capture.motion.MotionDetectorPolicy
import com.raulshma.lenscast.capture.motion.MotionLiveView
import com.raulshma.lenscast.capture.motion.MotionSampleView
import com.raulshma.lenscast.core.AppJson
import com.raulshma.lenscast.streaming.model.MotionBoxDto
import com.raulshma.lenscast.streaming.model.MotionDetectionDto
import com.raulshma.lenscast.streaming.model.MotionLiveDto
import com.raulshma.lenscast.streaming.model.SuppressedEpisodeDto
import com.raulshma.lenscast.streaming.model.SuppressedEpisodesResponseDto
import com.raulshma.lenscast.streaming.model.SuppressedSnapshotResponseDto
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.Base64

/**
 * The tuning panel's reads, on the wire: the live overlay's sample — fresh
 * or stale, with nothing of a stale one — and the record of suppressed
 * episodes with its snapshots. The coordinator is a mock: what it reads is
 * the one method the handler asks; the record is the real store, in a
 * temporary directory.
 */
class MotionDiagnosticsWebHandlerTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val coordinator = mockk<DetectionCoordinator>()

    private fun handler(store: () -> SuppressedEpisodeStore? = { null }) =
        MotionDiagnosticsWebHandler(coordinator = { coordinator }, suppressedStore = store)

    private inline fun <reified T> decode(json: String): T =
        AppJson.moshi.adapter(T::class.java).fromJson(json) ?: error("Decoded to null: $json")

    private fun jpeg(vararg bytes: Int): String =
        Base64.getEncoder().encodeToString(bytes.map { it.toByte() }.toByteArray())

    /** The contract fixture's sample: an 8×4 grid with fourteen changed cells, in three runs. */
    private fun sample(atMs: Long = 5_000L, hit: Boolean = true, active: Boolean = true): MotionSampleView {
        val changed = ByteArray(32)
        listOf(2, 3, 4, 5, 9, 10, 11, 12, 13, 14, 18, 19, 20, 21).forEach { changed[it] = 1 }
        return MotionSampleView(
            atMs = atMs,
            cols = 8,
            rows = 4,
            changed = changed,
            changedCells = 14,
            totalChangedCells = 14,
            threshold = 13.5f,
            minAreaCells = 6,
            hit = hit,
            active = active,
            episodePeakCells = 14,
        )
    }

    private fun live(ageMs: Long?, sample: MotionSampleView? = sample()) {
        every { coordinator.motionLive() } returns MotionLiveView(sample = sample, ageMs = ageMs, detections = emptyList())
    }

    private fun episode(id: String, atMs: Long) = SuppressedEpisode(id, atMs, emptyMap(), emptyList(), null, null)

    @Test
    fun `a fresh sample is the overlay's read, its mask bit-packed`() {
        every { coordinator.motionLive() } returns MotionLiveView(
            sample = sample(),
            ageMs = 120L,
            detections = listOf(
                DetectionClassPolicy.Detection("person", 0.91f, DetectionClassPolicy.Box(0.31f, 0.22f, 0.52f, 0.88f)),
                // No box from the model: the label and its score still ride.
                DetectionClassPolicy.Detection("cat", 0.4f),
            ),
        )

        val read = decode<MotionLiveDto>(handler().live())

        assertEquals(
            MotionLiveDto(
                stale = false,
                cols = 8,
                rows = 4,
                changed = "PH48AA==",
                changedCells = 14,
                threshold = 13.5f,
                minAreaCells = 6,
                hit = true,
                active = true,
                detections = listOf(
                    MotionDetectionDto("person", 0.91f, MotionBoxDto(0.31f, 0.22f, 0.52f, 0.88f)),
                    MotionDetectionDto("cat", 0.4f),
                ),
            ),
            read,
        )
    }

    // hit and active are adjacent Booleans on both the sample and the DTO:
    // the fixture above sets both true, so a swapped copy would be invisible
    // there. Both heterogeneous orientations pin each field separately.
    @Test
    fun `a hit but inactive sample reads hit true and active false`() {
        live(ageMs = 120L, sample = sample(hit = true, active = false))

        val read = decode<MotionLiveDto>(handler().live())

        assertEquals(false, read.stale)
        assertEquals(true, read.hit)
        assertEquals(false, read.active)
    }

    @Test
    fun `an active but non-hit sample reads hit false and active true`() {
        live(ageMs = 120L, sample = sample(hit = false, active = true))

        val read = decode<MotionLiveDto>(handler().live())

        assertEquals(false, read.stale)
        assertEquals(false, read.hit)
        assertEquals(true, read.active)
    }

    @Test
    fun `no coordinator, no sample, or a sample at the re-seed gap is stale - and carries nothing of the sample`() {
        val stale = MotionLiveDto(stale = true)
        assertEquals(stale, decode<MotionLiveDto>(MotionDiagnosticsWebHandler({ null }, { null }).live()))

        live(ageMs = null, sample = null)
        assertEquals(stale, decode<MotionLiveDto>(handler().live()))

        // The detector's own gap is the line: at it, the sample is no look at the scene.
        val gap = MotionDetectorPolicy.GAP_RESEED_MS.toLong()
        live(ageMs = gap)
        assertEquals(stale, decode<MotionLiveDto>(handler().live()))
        live(ageMs = gap - 1)
        assertEquals(false, decode<MotionLiveDto>(handler().live()).stale)

        // A sample with no age on record makes no freshness claim.
        live(ageMs = null)
        assertEquals(stale, decode<MotionLiveDto>(handler().live()))
    }

    @Test
    fun `a stale read keeps the gate's last detections`() {
        every { coordinator.motionLive() } returns MotionLiveView(
            sample = sample(),
            ageMs = 60_000L,
            detections = listOf(DetectionClassPolicy.Detection("person", 0.91f)),
        )

        // The boxes are the gate's, not the sample's: they outlive it.
        assertEquals(
            MotionLiveDto(stale = true, detections = listOf(MotionDetectionDto("person", 0.91f))),
            decode<MotionLiveDto>(handler().live()),
        )
    }

    @Test
    fun `the suppressed record reads newest first, each entry naming its snapshot route`() = runBlocking {
        val store = SuppressedEpisodeStore(temp.newFolder())
        store.add(
            SuppressedEpisode("a", 1_000L, mapOf("cat" to 0.44f), listOf("Porch"), changedCells = 31, threshold = 13.5f),
            jpeg(1),
        )
        store.add(episode("b", 2_000L), null)

        val record = decode<SuppressedEpisodesResponseDto>(handler { store }.suppressed())

        assertEquals(
            SuppressedEpisodesResponseDto(
                entries = listOf(
                    SuppressedEpisodeDto("b", 2_000L, emptyMap(), emptyList(), null, null, "/api/detection/suppressed/b/snapshot"),
                    SuppressedEpisodeDto(
                        "a",
                        1_000L,
                        mapOf("cat" to 0.44f),
                        listOf("Porch"),
                        31,
                        13.5f,
                        "/api/detection/suppressed/a/snapshot",
                    ),
                ),
                cap = SuppressedEpisodeStore.MAX_ENTRIES,
            ),
            record,
        )
    }

    @Test
    fun `no record kept reads as an empty one, and a snapshot as none`() = runBlocking {
        assertEquals(SuppressedEpisodesResponseDto(emptyList(), 0), decode<SuppressedEpisodesResponseDto>(handler().suppressed()))
        // "None" is an empty object on the wire: the key never serializes as null.
        assertEquals("{}", handler().suppressedSnapshot("a"))
    }

    @Test
    fun `a snapshot reads as base64, and an id not on the record as none`() = runBlocking {
        val store = SuppressedEpisodeStore(temp.newFolder())
        val snapshot = jpeg(0xFF, 0xD8, 0xFF, 0xE0)
        store.add(episode("a", 1_000L), snapshot)

        val handler = handler { store }
        assertEquals(SuppressedSnapshotResponseDto(snapshot), decode<SuppressedSnapshotResponseDto>(handler.suppressedSnapshot("a")))
        assertEquals("{}", handler.suppressedSnapshot("not-on-the-record"))
    }

    @Test
    fun `clear empties the record, snapshots included`() = runBlocking {
        val dir = temp.newFolder()
        val store = SuppressedEpisodeStore(dir)
        store.add(episode("a", 1_000L), jpeg(1))

        val json = handler { store }.clearSuppressed()

        assertEquals("""{"success":true}""", json)
        assertTrue(store.entries().isEmpty())
        assertTrue(dir.listFiles()!!.none { it.name.endsWith(".jpg") })
    }
}
