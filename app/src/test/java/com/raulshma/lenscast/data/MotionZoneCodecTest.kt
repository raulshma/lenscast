package com.raulshma.lenscast.data

import com.raulshma.lenscast.camera.model.MotionZone
import com.raulshma.lenscast.camera.model.ZonePolygon
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/**
 * The motion-zone persistence codec behind AppJson's one Moshi instance:
 * the round trip, the frozen legacy rectangle shape (an absent `polygons`
 * list decodes as its one rectangle ring), the per-field fallbacks the
 * masking codec's `opt*` reads provided, and the malformed-input fallback
 * to an empty list — all pure, no Context or DataStore required. The twin
 * of [MaskingZoneCodecTest]; motion zones have no treatment fields and
 * normalize on both save and load.
 */
class MotionZoneCodecTest {

    @Test
    fun `zones round trip through the persisted json`() {
        val zones = listOf(
            MotionZone(
                id = "zone-1",
                label = "Watch",
                enabled = true,
                x = 0.1f,
                y = 0.25f,
                width = 0.5f,
                height = 0.75f,
                color = "#2563eb",
            ),
            MotionZone(
                id = "zone-2",
                label = "Guard",
                enabled = false,
                polygons = listOf(
                    ZonePolygon.rect(id = "zone-2-p0", x = 0.5f, y = 0.5f, width = 0.25f, height = 0.25f),
                    ZonePolygon.rect(id = "zone-2-p1", x = 0.1f, y = 0.1f, width = 0.2f, height = 0.2f),
                ),
                color = "#e11d48",
            ),
            MotionZone(
                id = "zone-3",
                label = "Quiet",
                enabled = false,
                x = 0f,
                y = 0f,
                width = 0.25f,
                height = 0.25f,
                color = "#16a34a",
            ),
        )
        assertEquals(zones, parseMotionZones(serializeMotionZones(zones)))
    }

    @Test
    fun `empty zones serialize to an empty array and decode back`() {
        assertEquals("[]", serializeMotionZones(emptyList()))
        assertEquals(emptyList<MotionZone>(), parseMotionZones("[]"))
    }

    @Test
    fun `null and empty strings decode to an empty list`() {
        assertEquals(emptyList<MotionZone>(), parseMotionZones(null))
        assertEquals(emptyList<MotionZone>(), parseMotionZones(""))
    }

    @Test
    fun `the legacy rectangle wire shape keeps decoding`() {
        // A payload written before sub-regions existed: rectangle fields
        // only, every float encoded as a double (full float precision
        // preserved), and an integral double without a decimal point.
        val legacy =
            """[{"id":"zone-1","label":"Watch","enabled":false,""" +
                """"x":0.5,"y":0.25,"width":0.20000000298023224,"height":0.3,"color":"#2563eb"}]"""
        val expected = MotionZone(
            id = "zone-1",
            label = "Watch",
            enabled = false,
            x = 0.5f,
            y = 0.25f,
            width = 0.2f,
            height = 0.3f,
            color = "#2563eb",
        )
        assertEquals(listOf(expected), parseMotionZones(legacy))
    }

    @Test
    fun `absent fields fold to their defaults exactly as the opt reads did`() {
        val zone = parseMotionZones("""[{"label":"Only"}]""").single()
        assertEquals("Only", zone.label)
        assertEquals(MotionZone.DEFAULT.enabled, zone.enabled)
        assertEquals(MotionZone.DEFAULT.color, zone.color)
        assertEquals(MotionZone.DEFAULT.x, zone.x)
        assertEquals(MotionZone.DEFAULT.y, zone.y)
        assertEquals(MotionZone.DEFAULT.width, zone.width)
        assertEquals(MotionZone.DEFAULT.height, zone.height)
        // An absent id still mints a fresh UUID, so the zone stays addressable.
        UUID.fromString(zone.id)
        assertNotEquals(zone.id, parseMotionZones("""[{"label":"Only"}]""").single().id)
    }

    @Test
    fun `unknown keys are ignored and non-object elements take the empty-list fallback`() {
        // Extra keys never broke the old parser and must not break this one.
        val zones = parseMotionZones("""[{"label":"X","futureField":1}]""")
        assertEquals("X", zones.single().label)
        // A non-object element made the old getJSONObject read throw into
        // the empty-list catch — pinned, not newly tolerated.
        assertEquals(emptyList<MotionZone>(), parseMotionZones("[42]"))
    }

    @Test
    fun `malformed payloads log and fall back to an empty list`() {
        assertEquals(emptyList<MotionZone>(), parseMotionZones("not json at all"))
        assertEquals(emptyList<MotionZone>(), parseMotionZones("""[{"id":}"""))
        assertEquals(emptyList<MotionZone>(), parseMotionZones("""{"id":"not-an-array"}"""))
    }

    @Test
    fun `the editor's colour and a disabled flag round trip, and a payload without a colour decodes blank`() {
        val zones = listOf(MotionZone(id = "zone-1", enabled = false, color = "#2563eb"))
        val roundTripped = parseMotionZones(serializeMotionZones(zones)).single()
        assertEquals("#2563eb", roundTripped.color)
        assertEquals(false, roundTripped.enabled)
        // A payload saved before colours were stored keeps decoding, blank —
        // the editor then paints it from its palette by list position.
        assertEquals("", parseMotionZones("""[{"id":"zone-1"}]""").single().color)
    }

    @Test
    fun `an explicitly empty polygon list stays inert through the codec`() {
        val zones = listOf(
            MotionZone(
                id = "zone-1",
                label = "Inert",
                enabled = false,
                polygons = emptyList(),
                color = "#2563eb",
            ),
        )
        val roundTripped = parseMotionZones(serializeMotionZones(zones))
        assertEquals(zones, roundTripped)
        assertTrue(roundTripped.single().polygons.isEmpty())
    }

    @Test
    fun `unserializable coordinate values are normalized away instead of failing serialization`() {
        // Unlike the masking twin (whose serializer writes the raw fields,
        // so a NaN blur radius reaches Moshi, throws, and falls back to
        // "[]"), the motion serializer normalizes first: ZonePolygonPolicy
        // drops the non-finite points, the ring does not survive, and the
        // zone persists inert — empty polygons, rectangle fields at the
        // default rect — rather than failing the whole write.
        val zone = MotionZone(id = "zone-1", x = Float.NaN, y = 0.25f, width = 0.5f, height = 0.3f)
        val json = serializeMotionZones(listOf(zone))
        assertTrue("non-finite values must not reach the wire", !json.contains("NaN"))
        assertTrue("the dropped ring persists as an empty polygon list", json.contains("\"polygons\":[]"))
        assertEquals(
            listOf(MotionZone(id = "zone-1", polygons = emptyList())),
            parseMotionZones(json),
        )
    }

    @Test
    fun `serialized output stays inside the frozen field set`() {
        // The persisted shape is a compatibility contract: exactly the
        // documented keys, in order, with the rectangle fields mirroring
        // the first sub-region's bounds.
        val json = serializeMotionZones(listOf(MotionZone(id = "zone-1")))
        val expectedKeys = listOf(
            "id", "label", "enabled", "x", "y", "width", "height", "polygons", "color",
        )
        // Extract the top-level object keys in wire order (depth 2: the
        // root array is depth 1, the zone object depth 2; nested polygon
        // and point keys sit deeper and are skipped), then compare the
        // whole ordered list — an added, dropped, or reordered key fails.
        val actualKeys = mutableListOf<String>()
        var depth = 0
        var inString = false
        var escaped = false
        var stringStart = -1
        for (index in json.indices) {
            val ch = json[index]
            if (inString) {
                when {
                    escaped -> escaped = false
                    ch == '\\' -> escaped = true
                    ch == '"' -> {
                        inString = false
                        if (depth == 2) {
                            var next = index + 1
                            while (next < json.length && json[next].isWhitespace()) next++
                            if (next < json.length && json[next] == ':') {
                                actualKeys += json.substring(stringStart + 1, index)
                            }
                        }
                    }
                }
            } else {
                when (ch) {
                    '"' -> {
                        inString = true
                        stringStart = index
                    }
                    '{', '[' -> depth++
                    '}', ']' -> depth--
                }
            }
        }
        assertEquals(expectedKeys, actualKeys)
    }
}
