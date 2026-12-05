package com.raulshma.lenscast.capture.model

import com.raulshma.lenscast.core.AppJson
import com.squareup.moshi.Types
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Threshold, allow-list, ordering, and dedupe verdicts of the ML gate's class
 * filter — the pure half of the motion-suppression decision.
 */
class DetectionClassPolicyTest {

    private fun detection(label: String, score: Float) = DetectionClassPolicy.Detection(label, score)

    @Test
    fun `allowed detection at threshold passes`() {
        // Exactly at the threshold counts (at/above, not above).
        val labels = DetectionClassPolicy.filter(
            listOf(detection("person", 0.60f)),
            minScorePercent = 60,
        )
        assertEquals(listOf("person"), labels)
    }

    @Test
    fun `detection below threshold is dropped`() {
        val labels = DetectionClassPolicy.filter(
            listOf(detection("person", 0.59f)),
            minScorePercent = 60,
        )
        assertTrue(labels.isEmpty())
    }

    @Test
    fun `disallowed coco classes never pass`() {
        val labels = DetectionClassPolicy.filter(
            listOf(
                detection("potted plant", 0.99f),
                detection("chair", 0.98f),
                detection("couch", 0.97f),
            ),
            minScorePercent = 10,
        )
        assertTrue(labels.isEmpty())
    }

    @Test
    fun `labels preserve allow-list order with person first regardless of score order`() {
        val labels = DetectionClassPolicy.filter(
            listOf(
                detection("truck", 0.90f),
                detection("dog", 0.80f),
                detection("person", 0.70f),
                detection("car", 0.60f),
            ),
            minScorePercent = 50,
        )
        assertEquals(listOf("person", "dog", "car", "truck"), labels)
    }

    @Test
    fun `duplicate detections of one class dedupe to a single label`() {
        val labels = DetectionClassPolicy.filter(
            listOf(
                detection("person", 0.90f),
                detection("person", 0.70f),
                detection("Person", 0.60f), // case-insensitive match
            ),
            minScorePercent = 50,
        )
        assertEquals(listOf("person"), labels)
    }

    @Test
    fun `empty detections filter to empty`() {
        assertTrue(DetectionClassPolicy.filter(emptyList(), minScorePercent = 10).isEmpty())
    }

    @Test
    fun `allow-list is exactly the documented person pet vehicle set`() {
        assertEquals(
            listOf(
                "person",
                "cat", "dog", "bird", "horse", "sheep", "cow",
                "bicycle", "car", "motorcycle", "bus", "truck",
            ),
            DetectionClassPolicy.ALLOWED_CLASSES,
        )
    }

    @Test
    fun `human readable capitalizes each word`() {
        assertEquals("Person", DetectionClassPolicy.humanReadable("person"))
        assertEquals("Fire Hydrant", DetectionClassPolicy.humanReadable("fire hydrant"))
    }

    @Test
    fun `allow-list with every group on is the full list`() {
        assertEquals(
            DetectionClassPolicy.ALLOWED_CLASSES,
            DetectionClassPolicy.allowList(includePerson = true, includePets = true, includeVehicles = true),
        )
    }

    @Test
    fun `allow-list keeps the canonical order for every combination`() {
        assertEquals(
            listOf("person"),
            DetectionClassPolicy.allowList(includePerson = true, includePets = false, includeVehicles = false),
        )
        assertEquals(
            listOf("cat", "dog", "bird", "horse", "sheep", "cow"),
            DetectionClassPolicy.allowList(includePerson = false, includePets = true, includeVehicles = false),
        )
        assertEquals(
            listOf("bicycle", "car", "motorcycle", "bus", "truck"),
            DetectionClassPolicy.allowList(includePerson = false, includePets = false, includeVehicles = true),
        )
        assertEquals(
            listOf("person", "cat", "dog", "bird", "horse", "sheep", "cow"),
            DetectionClassPolicy.allowList(includePerson = true, includePets = true, includeVehicles = false),
        )
    }

    @Test
    fun `filter honors the restricted allow-list`() {
        val detections = listOf(
            DetectionClassPolicy.Detection("person", 0.9f),
            DetectionClassPolicy.Detection("dog", 0.9f),
        )
        // Person-only: the dog never passes even at full confidence.
        assertEquals(
            listOf("person"),
            DetectionClassPolicy.filter(
                detections,
                minScorePercent = 50,
                allowedClasses = DetectionClassPolicy.allowList(true, false, false),
            ),
        )
        // Pets-only: the person is filtered out instead.
        assertEquals(
            listOf("dog"),
            DetectionClassPolicy.filter(
                detections,
                minScorePercent = 50,
                allowedClasses = DetectionClassPolicy.allowList(false, true, false),
            ),
        )
    }

    @Test
    fun `accepted keeps each class's best detection, with its box`() {
        val near = DetectionClassPolicy.Box(0.1f, 0.2f, 0.3f, 0.9f)
        val far = DetectionClassPolicy.Box(0.6f, 0.2f, 0.8f, 0.9f)
        val detections = listOf(
            DetectionClassPolicy.Detection("car", 0.7f, far),
            DetectionClassPolicy.Detection("person", 0.6f, far),
            DetectionClassPolicy.Detection("person", 0.9f, near),
            DetectionClassPolicy.Detection("Person", 0.8f, far), // case-insensitive, still not the best
            DetectionClassPolicy.Detection("person", 0.3f, far), // below the floor
            DetectionClassPolicy.Detection("dog", 0.95f, far), // pets are off
        )

        val accepted = DetectionClassPolicy.accepted(
            detections,
            minScorePercent = 60,
            allowedClasses = DetectionClassPolicy.allowList(includePerson = true, includePets = false, includeVehicles = true),
        )

        assertEquals(
            listOf(
                DetectionClassPolicy.Detection("person", 0.9f, near),
                DetectionClassPolicy.Detection("car", 0.7f, far),
            ),
            accepted,
        )
        // The labels are the same verdict, one step on.
        assertEquals(
            accepted.map { it.label },
            DetectionClassPolicy.filter(
                detections,
                minScorePercent = 60,
                allowedClasses = DetectionClassPolicy.allowList(includePerson = true, includePets = false, includeVehicles = true),
            ),
        )
    }

    @Test
    fun `class groups match the contract fixture the dashboard reads`() {
        // The dashboard reads a recorded suppression back against these groups
        // ("cat at 44% — a class that is switched off"): it takes them from
        // web/contract/ml-classes.json, so a label moved between groups here
        // fails this test until the file moves with it.
        val stringList = Types.newParameterizedType(List::class.java, String::class.java)
        val adapter = AppJson.moshi.adapter<Map<String, List<String>>>(
            Types.newParameterizedType(Map::class.java, String::class.java, stringList),
        )
        val fixture = listOf(File("../web/contract/ml-classes.json"), File("web/contract/ml-classes.json"))
            .firstOrNull { it.exists() }
            ?: error("Contract fixture ml-classes.json not found; tried ../web/contract and web/contract")
        val groups = requireNotNull(adapter.fromJson(fixture.readText()))

        assertEquals(groups["person"], DetectionClassPolicy.allowList(includePerson = true, includePets = false, includeVehicles = false))
        assertEquals(groups["pets"], DetectionClassPolicy.allowList(includePerson = false, includePets = true, includeVehicles = false))
        assertEquals(groups["vehicles"], DetectionClassPolicy.allowList(includePerson = false, includePets = false, includeVehicles = true))
        // The groups, in the file's order, are the whole allow-list.
        assertEquals(groups.values.flatten(), DetectionClassPolicy.ALLOWED_CLASSES)
    }

    @Test
    fun `a box is normalized to picture fractions and clamped to the picture`() {
        assertEquals(
            DetectionClassPolicy.Box(0.25f, 0.125f, 0.5f, 0.875f),
            DetectionClassPolicy.Box.normalized(left = 160f, top = 40f, right = 320f, bottom = 280f, width = 640, height = 320),
        )
        // A detector's box may overshoot the picture; the fractions stay inside it.
        assertEquals(
            DetectionClassPolicy.Box(0f, 0f, 1f, 1f),
            DetectionClassPolicy.Box.normalized(left = -20f, top = -40f, right = 700f, bottom = 400f, width = 640, height = 320),
        )
    }
}
