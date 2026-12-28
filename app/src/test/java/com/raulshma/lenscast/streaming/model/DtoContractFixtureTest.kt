package com.raulshma.lenscast.streaming.model

import com.raulshma.lenscast.contracttest.fixtureFile
import com.raulshma.lenscast.contracttest.stringAnyMapAdapter
import com.raulshma.lenscast.contracttest.withoutNullObjectMembers
import com.raulshma.lenscast.core.AppJson
import com.raulshma.lenscast.automation.schedule.AutomationIconVocabulary
import com.raulshma.lenscast.streaming.web.AutomationWebHandler
import com.raulshma.lenscast.streaming.web.WebUiLayoutPolicy
import com.raulshma.lenscast.streaming.web.WireShape
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Kotlin↔web DTO lockstep, tested at the seam: every sample the wire
 * shape registry pins to a checked-in fixture in web/contract/ must
 * serialize — through the adapter set its handler answers with — to exactly
 * that fixture section. The samples live in [WireShape], next to the document
 * derivation that reads them: the instance a schema is derived from and the
 * instance its fixture pins are one object, never two. The web client's
 * src/contract.test.ts asserts the same fixtures against its generated types
 * and API_DEFAULTS, so a DTO shape or default change that is not mirrored
 * through the fixtures fails on one side or the other.
 *
 * The settings fixture is intentionally the DTO defaults instance (the
 * nullable camera fields at their UI fallback values): a StreamDefaults or
 * DTO default change moves it first. Its one exception is the zone lists —
 * one maximal zone each, because an empty list demonstrates no element shape.
 *
 * What stays hand-written here is what no fixture can pin: omissions (a wire
 * that must NOT carry a key), the default layout's shape, and the automation
 * catalog's editor contract.
 * See CONTEXT.md "Web API Handlers".
 */
class DtoContractFixtureTest {

    private val moshi = AppJson.moshi

    /** The fixture a sample's `file.json` or `file.json#/a/0/b` pointer names, null members stripped. */
    private fun fixtureSection(pin: String): Any? {
        val file = pin.substringBefore("#/")
        val pointer = pin.substringAfter("#/", "").ifEmpty { null }
        var node: Any? = stringAnyMapAdapter.fromJson(fixtureFile(file).readText())
        for (step in pointer?.split('/').orEmpty()) {
            node = when (node) {
                is Map<*, *> -> node[step]
                is List<*> -> node[step.toInt()]
                else -> null
            }
        }
        return withoutNullObjectMembers(node)
    }

    @Test
    fun `every fixture-pinned sample serializes to its fixture section`() {
        val pinned = WireShape.samples.filter { it.fixture != null }
        // The registry is the list: this only guards against the loop going
        // vacuous if the pins were ever dropped wholesale.
        assertTrue("only ${pinned.size} samples carry a fixture pin", pinned.size >= 60)
        for (sample in pinned) {
            val expected = fixtureSection(sample.fixture!!)
            assertNotNull("fixture pin ${sample.fixture} resolves to nothing", expected)
            assertEquals(
                "${sample.schema} does not match contract fixture ${sample.fixture}",
                expected,
                stringAnyMapAdapter.fromJson(WireShape.json(sample, sample.instance())),
            )
        }
    }

    @Test
    fun `the whepStream block is omitted while unmeasured and drops its unknown members on the wire`() {
        val adapter = moshi.adapter(StatusResponseDto::class.java)
        val unmeasured = StatusResponseDto(
            streaming = StreamingStatusDto(
                isActive = false,
                url = "",
                clientCount = 0,
                audioEnabled = false,
                audioUrl = "",
            ),
            thermal = "NORMAL",
            camera = "Ready",
            battery = BatteryStatusDto(level = 50, isCharging = false, isPowerSaveMode = false),
        )
        // No viewer session has reported: not a key on the wire, exactly like encodedStream.
        val unmeasuredWire = adapter.toJson(unmeasured)
        assertFalse(unmeasuredWire.contains("whepStream"))
        assertFalse(unmeasuredWire.contains("sessionMaxFps"))
        assertFalse(unmeasuredWire.contains("analysisSize"))
        assertFalse(unmeasuredWire.contains("illuminanceLux"))
        // No sensor answer either: the capability is null (omitted), never the false claim.
        assertFalse(unmeasuredWire.contains("lightSensorAvailable"))
        assertNull(unmeasured.lightSensorAvailable)

        // A viewer has reported but no frame was encoded yet (libwebrtc omits
        // the codec and the geometry until then, and the viewer's receiver
        // has not reported back yet): the rates ride, the nullable members —
        // the path facts included (issue #41) — are omitted rather than sent
        // as null.
        val measured = unmeasured.copy(
            whepStream = WhepStreamStatusDto(
                measuredBitrateKbps = 0,
                fps = 0.0,
                codec = null,
                width = null,
                height = null,
                roundTripTimeMs = null,
                packetLossPercent = null,
                qualityLevel = null,
            ),
        )
        val wire = requireNotNull(stringAnyMapAdapter.fromJson(adapter.toJson(measured)))
        assertEquals(mapOf("measuredBitrateKbps" to 0.0, "fps" to 0.0), wire["whepStream"])
    }

    @Test
    fun `a motion event without diagnostics keeps the historical payload shape`() {
        // Diagnostics are additive: an event from before they existed, or one
        // the detector reported no facts for, serializes without the keys.
        val event = DetectionEventDto(
            id = "3f2b8c4e-1a5d-4e6f-9a7b-2c8d0e1f2a3b",
            type = "motion",
            source = "lenscast",
            timestampMs = 1L,
            labels = emptyList(),
        )
        val json = moshi.adapter(DetectionEventDto::class.java).toJson(event)

        assertFalse(json.contains("changedCells"))
        assertFalse(json.contains("threshold"))
        assertFalse(json.contains("durationMs"))
        assertFalse(json.contains("peakChangedCells"))
        assertFalse(json.contains("gateOutcome"))
        assertFalse(json.contains("gateReason"))
        assertFalse(json.contains("labelScores"))
    }

    @Test
    fun `an event without a photo serializes without the photo link`() {
        // The link is additive too: an event that took no photo, or one from
        // before the link existed, carries neither key.
        val event = DetectionEventDto(
            id = "3f2b8c4e-1a5d-4e6f-9a7b-2c8d0e1f2a3b",
            type = "sound",
            source = "lenscast",
            timestampMs = 1L,
        )
        val json = moshi.adapter(DetectionEventDto::class.java).toJson(event)

        assertFalse(json.contains("photoId"))
        assertFalse(json.contains("photoFileName"))
    }

    @Test
    fun `detection stats without motion counters keep the historical payload shape`() {
        // The block is optional: absent, the payload is exactly what an app
        // without the counters always answered — and the per-window `motion`
        // count key is no substitute for it.
        val stats = DetectionStatsResponseDto(
            last24h = mapOf("motion" to 1),
            last7d = emptyMap(),
            allTime = emptyMap(),
            perDay = emptyList(),
            totalEvents = 1,
            topZones = emptyList(),
            topLabels = emptyList(),
        )
        val json = moshi.adapter(DetectionStatsResponseDto::class.java).toJson(stats)

        val shape = stringAnyMapAdapter.fromJson(json)?.keys
        assertEquals(setOf("last24h", "last7d", "allTime", "perDay", "totalEvents", "topZones", "topLabels"), shape)
    }

    @Test
    fun `ui layout fixture round trips through the real DTO and pins the default response`() {
        val adapter = moshi.adapter(WebUiLayoutDto::class.java)
        val fixtureJson = fixtureFile("ui-layout.json").readText()
        val fixtureLayout = requireNotNull(adapter.fromJson(fixtureJson)) {
            "ui-layout.json did not decode through the AppJson DTO adapter"
        }
        @Suppress("UNCHECKED_CAST")
        val expectedFixture = withoutNullObjectMembers(stringAnyMapAdapter.fromJson(fixtureJson)) as Map<String, Any?>
        assertEquals(
            "Serialized DTO does not match contract fixture ui-layout.json",
            expectedFixture,
            stringAnyMapAdapter.fromJson(adapter.toJson(fixtureLayout)),
        )

        // A fresh device returns the same schema, default column and five
        // built-in placements, with a zero timestamp and no custom presets.
        val defaultLayout = WebUiLayoutPolicy.defaultLayout()
        assertEquals(WebUiLayoutDto(), defaultLayout)
        val expectedDefault = expectedFixture.toMutableMap()
        expectedDefault["updatedAtMs"] = 0.0
        expectedDefault["presets"] = emptyList<Any>()
        assertEquals(
            "Serialized default UI layout does not match the fixture's default-shaped fields",
            expectedDefault,
            stringAnyMapAdapter.fromJson(adapter.toJson(defaultLayout)),
        )
    }

    @Test
    fun `the published limits groups and icons cover every catalog entry`() {
        // The editor contract the web consumes: every catalog entry ships a
        // picker group and an icon kind (no entry renders ungrouped or
        // badge-less on either client), the icon kind is inside the closed
        // vocabulary both renderers translate, and the limits block carries
        // every enforced bound plus non-empty preset chips inside it.
        val state = AutomationWebHandler.buildState(enabled = false, rules = emptyList(), journal = emptyMap())

        val limits = state.limits
        assertTrue(limits.maxRules > 0)
        assertTrue(limits.maxActionsPerRule > 0)
        assertTrue(limits.maxConditionsPerRule > 0)
        assertTrue(limits.cooldownMinSeconds <= limits.cooldownDefaultSeconds)
        assertTrue(limits.cooldownDefaultSeconds <= limits.cooldownMaxSeconds)
        assertTrue(limits.missedWindowMinMinutes <= limits.missedWindowDefaultMinutes)
        assertTrue(limits.missedWindowDefaultMinutes <= limits.missedWindowMaxMinutes)
        assertTrue(limits.cooldownPresetSeconds.isNotEmpty())
        assertTrue(limits.missedWindowPresetMinutes.isNotEmpty())
        for (preset in limits.cooldownPresetSeconds) {
            assertTrue("cooldown preset out of the clamp span: $preset", preset in limits.cooldownMinSeconds..limits.cooldownMaxSeconds)
        }
        for (preset in limits.missedWindowPresetMinutes) {
            assertTrue("missed-window preset out of the clamp span: $preset", preset in limits.missedWindowMinMinutes..limits.missedWindowMaxMinutes)
        }

        val catalogChecks = buildList {
            state.catalog.forEach { add("action" to Triple(it.id, it.group, it.icon)) }
            state.triggers.forEach { add("trigger" to Triple(it.id, it.group, it.icon)) }
            state.conditions.forEach { add("condition" to Triple(it.id, it.group, it.icon)) }
        }
        for ((surface, ids) in catalogChecks) {
            val (entryId, entryGroup, entryIcon) = ids
            assertTrue(
                "$surface $entryId published without a group",
                entryGroup.isNotBlank(),
            )
            assertTrue(
                "$surface $entryId published an icon kind outside the closed vocabulary: $entryIcon",
                entryIcon in AutomationIconVocabulary.ALL,
            )
        }
    }
}
