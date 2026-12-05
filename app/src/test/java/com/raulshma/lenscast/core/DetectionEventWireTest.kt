package com.raulshma.lenscast.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Wire-pinning tests for the shared detection-event payload — the one JSON
 * body both remote sinks (webhook and the MQTT event topic) publish, per
 * docs/nvr-integration.md's "Payload shape": exact field names, zones
 * attribution, and the null-omission rule for unknown battery level and
 * missing snapshot.
 */
class DetectionEventWireTest {

    private fun encodeToJson(alert: DetectionAlert): String =
        DetectionEventWire.encode(alert).toString(Charsets.UTF_8)

    @Test
    fun `full motion event carries zone labels, ml labels, battery and snapshot`() {
        val alert = DetectionAlert(
            kind = EventKind.MOTION,
            value = 12.34,
            zones = listOf("Doorway", "Porch"),
            labels = listOf("person", "dog"),
            batteryPercent = 87,
            snapshotJpegBase64 = "aGVsbG8=",
            timestampMs = 1_725_800_000_000,
        )
        val json = encodeToJson(alert)
        assertTrue(json.contains("\"type\":\"motion\""))
        assertTrue(json.contains("\"value\":12.34"))
        assertTrue(json.contains("\"timestampMs\":1725800000000"))
        assertTrue(json.contains("\"source\":\"lenscast\""))
        assertTrue(json.contains("\"zones\":[\"Doorway\",\"Porch\"]"))
        assertTrue(json.contains("\"labels\":[\"person\",\"dog\"]"))
        assertTrue(json.contains("\"batteryPercent\":87"))
        assertTrue(json.contains("\"snapshotJpeg\":\"aGVsbG8=\""))
    }

    @Test
    fun `non-motion event ships empty zones and labels, not missing fields`() {
        val alert = DetectionAlert(
            kind = EventKind.TAMPER,
            value = 87.0,
            timestampMs = 1_725_800_000_000,
        )
        val json = encodeToJson(alert)
        assertTrue(json.contains("\"type\":\"tamper\""))
        // The doc promises `[]` for whole-frame or non-motion events, so
        // automations can key on the field's presence unconditionally. The
        // ML labels field behaves the same way: `[]` when the gate is off.
        assertTrue(json.contains("\"zones\":[]"))
        assertTrue(json.contains("\"labels\":[]"))
    }

    @Test
    fun `unknown battery level and missing snapshot are omitted, not null`() {
        val alert = DetectionAlert(
            kind = EventKind.SOUND,
            value = 41.5,
            timestampMs = 1_725_800_000_000,
        )
        val json = encodeToJson(alert)
        // "omitted when unknown" — a JSON null would break that contract.
        assertFalse(json.contains("\"batteryPercent\""))
        assertFalse(json.contains("\"snapshotJpeg\""))
        assertTrue(json.contains("\"type\":\"sound\""))
    }

    @Test
    fun `payload field set is exactly the documented one`() {
        val alert = DetectionAlert(
            kind = EventKind.MOTION,
            value = 1.0,
            zones = listOf("Doorway"),
            labels = listOf("person"),
            batteryPercent = 50,
            snapshotJpegBase64 = "dg==",
            timestampMs = 0,
        )
        val adapter = AppJson.moshi.adapter(Map::class.java)
        val fields = adapter.fromJson(encodeToJson(alert))!!.keys
        assertEquals(
            setOf("type", "value", "timestampMs", "source", "zones", "labels", "batteryPercent", "snapshotJpeg"),
            fields,
        )
    }

    @Test
    fun `deep link rides the url field and a missing one stays omitted`() {
        val alert = DetectionAlert(
            kind = EventKind.MOTION,
            value = 1.0,
            timestampMs = 0,
        )
        // No deep link: the field is absent, keeping the historical payload
        // shape byte-identical for callers that do not pass one.
        assertFalse(encodeToJson(alert).contains("\"url\""))
        val withLink = DetectionEventWire.encode(alert, "#/events").toString(Charsets.UTF_8)
        assertTrue(withLink.contains("\"url\":\"#/events\""))
    }

    @Test
    fun `motion diagnostics ride the payload, and their absence keeps the documented field set`() {
        val alert = DetectionAlert(
            kind = EventKind.MOTION,
            value = 1.0,
            timestampMs = 0,
            changedCells = 14,
            threshold = 13.5f,
            gateOutcome = "passed",
            gateReason = "second_frame",
            labelScores = mapOf("person" to 0.91f),
        )
        val json = encodeToJson(alert)
        assertTrue(json.contains("\"changedCells\":14"))
        assertTrue(json.contains("\"threshold\":13.5"))
        assertTrue(json.contains("\"gateOutcome\":\"passed\""))
        assertTrue(json.contains("\"gateReason\":\"second_frame\""))
        assertTrue(json.contains("\"labelScores\":{\"person\":0.91}"))
        assertEquals(
            setOf(
                "type", "value", "timestampMs", "source", "zones", "labels",
                "changedCells", "threshold", "gateOutcome", "gateReason", "labelScores",
            ),
            AppJson.moshi.adapter(Map::class.java).fromJson(json)!!.keys,
        )

        // A pass with no verdict has no labels to score: the empty map is
        // omitted like any null, never an empty object on the wire.
        val unlabelled = encodeToJson(alert.copy(labelScores = emptyMap()))
        assertFalse(unlabelled.contains("\"labelScores\""))
        assertTrue(unlabelled.contains("\"gateOutcome\":\"passed\""))
    }

    @Test
    fun `wire names decode to their kinds and unknown blank or cased names yield null`() {
        // The event feed's ?type= filter decodes through this mapper — an
        // unknown name must read as unknown (handler error), never silently
        // as an empty feed.
        assertEquals(EventKind.MOTION, EventKind.fromWireNameOrNull("motion"))
        assertEquals(EventKind.SOUND, EventKind.fromWireNameOrNull("sound"))
        assertEquals(EventKind.TAMPER, EventKind.fromWireNameOrNull("tamper"))
        assertEquals(EventKind.TEST, EventKind.fromWireNameOrNull("test"))
        assertNull(EventKind.fromWireNameOrNull("MOTION"))
        assertNull(EventKind.fromWireNameOrNull("explosion"))
        assertNull(EventKind.fromWireNameOrNull(" "))
        assertNull(EventKind.fromWireNameOrNull(null))
    }
}
