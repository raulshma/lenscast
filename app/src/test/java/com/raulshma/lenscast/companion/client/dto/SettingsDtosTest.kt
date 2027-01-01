package com.raulshma.lenscast.companion.client.dto

import com.raulshma.lenscast.contracttest.fixtureFile
import com.raulshma.lenscast.contracttest.stringAnyMapAdapter
import com.raulshma.lenscast.contracttest.withoutNullObjectMembers
import com.raulshma.lenscast.core.AppJson
import com.raulshma.lenscast.streaming.model.CameraSettingsDto
import com.raulshma.lenscast.streaming.model.MaskingZoneDto
import com.raulshma.lenscast.streaming.model.MotionZoneDto
import com.raulshma.lenscast.streaming.model.StreamingSettingsDto
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The companion settings DTOs' wire lockstep: the checked-in
 * `settings-update-fixture.json` (a PUT body written from the web console's
 * types.ts shape — the full streaming section a GET-merge-PUT save sends,
 * zone `color`/`polygons` included) decodes, serializes with the `camera`
 * key omitted (the "leave the camera section untouched" PUT contract), and
 * — the drift-capable half — re-encodes to exactly the fixture's wire map;
 * the checked-in `web/contract/settings.json` document — the same file the
 * web dashboard's contract test and the server's `DtoContractFixtureTest`
 * pin — likewise re-encodes from [AllSettings] to its fixture map.
 *
 * Why map equality, not object round trips: Moshi silently drops unknown
 * keys, so decode→encode→decode through the companion DTOs alone
 * (companion object → companion object) can never see a server field this
 * client lacks — both sides of that comparison are missing it. Comparing
 * the re-encoded JSON, as a map, against the fixture JSON fails the moment
 * a fixture key (a server field mirrored in the contract) has no companion
 * field to carry it, which is exactly the drift this guard exists for:
 * scalars would be safe-but-invisible, but the zone lists the server
 * replaces wholesale would lose their `color` on any companion save.
 * Null-valued fixture members are stripped first ([withoutNullObjectMembers],
 * mirroring `DtoContractFixtureTest`) because Moshi omits nulls on encode.
 * The spot-check assertions below stay as readable decode checks; the map
 * assertions are the lockstep.
 */
class SettingsDtosTest {

    private val moshi = AppJson.moshi

    /**
     * Unit tests run from the app module dir; fixtures live in this test
     * package's fixtures/ dir and in web/contract. (The fixture was re-homed
     * here from the retired System tab's test dir — the DTO contract it pins
     * is the client package's.)
     */
    private fun fixtureText(name: String): String =
        listOf(
            File("src/test/java/com/raulshma/lenscast/companion/client/dto/fixtures/$name"),
            File("../app/src/test/java/com/raulshma/lenscast/companion/client/dto/fixtures/$name"),
        ).firstOrNull { it.exists() }?.readText()
            ?: error("Fixture $name not found")

    private inline fun <reified T> decode(text: String): T =
        moshi.adapter(T::class.java).fromJson(text) ?: error("Fixture decoded to null")

    /**
     * Field-order-insensitive step that makes the lockstep drift-capable:
     * the fixture's wire map (null members stripped) vs the companion DTO's
     * re-encoded wire map. A companion field deleted (or never added for a
     * new server field) drops its key here and fails — an object round trip
     * through the same DTOs could not see it.
     */
    private fun assertWireMapMatchesFixture(fixtureName: String, fixtureJson: String, reencodedJson: String) {
        @Suppress("UNCHECKED_CAST")
        val expected = withoutNullObjectMembers(stringAnyMapAdapter.fromJson(fixtureJson)) as Map<String, Any?>
        val actual = stringAnyMapAdapter.fromJson(reencodedJson)
        assertEquals(
            "Re-encoded companion settings DTO does not match fixture $fixtureName " +
                "(a companion field is missing, renamed, or retyped — Moshi drops " +
                "unknown keys, so mirror the server field into SettingsDtos.kt)",
            expected,
            actual,
        )
    }

    @Test
    fun `the settings update fixture decodes with camera absent and the detection fields intact`() {
        val update = decode<SettingsUpdate>(fixtureText("settings-update-fixture.json"))

        // The PUT body carries the streaming section only: camera absent
        // means "leave the camera section untouched" server-side.
        assertNull(update.camera)
        val streaming = requireNotNull(update.streaming)

        // The detection/motion group — the fields the editor owns and the
        // save merge carries onto a freshly fetched document.
        assertTrue(streaming.motionDetectionEnabled)
        assertEquals(72, streaming.motionSensitivityPercent)
        assertTrue(streaming.motionRecordingEnabled)
        assertEquals(5, streaming.motionPreRollSeconds)
        assertEquals(20, streaming.motionPostRollSeconds)
        assertEquals(30, streaming.motionCooldownSeconds)
        assertTrue(streaming.motionArmScheduleEnabled)
        assertEquals(1320, streaming.motionArmStartMinute)
        assertEquals(420, streaming.motionArmEndMinute)
        assertEquals(125, streaming.motionArmDaysMask)

        // The RTSP group: the legacy-compat knob is the additive field the
        // older-device decode test below covers as its absent-field case
        // (it decodes to the server default, true, as the fixture carries it).
        assertTrue(streaming.rtspBasicAuthCompat)
        // The RTSP listener's own TLS gate, NON-default here.
        assertTrue(streaming.rtspTlsEnabled)
        assertTrue(streaming.showIlluminance)
        assertTrue(streaming.mjpegStaleReapEnabled)
        assertTrue(streaming.fsiCameraResumeEnabled)

        assertTrue(streaming.soundDetectionEnabled)
        assertEquals(45, streaming.soundThresholdPercent)
        assertTrue(streaming.soundAdaptiveNoiseFloor)
        assertTrue(streaming.soundRecordingEnabled)
        assertEquals(15, streaming.soundCooldownSeconds)
        assertEquals(listOf("Speech", "Dog"), streaming.soundClassificationAllowedClasses)

        assertTrue(streaming.mlDetectionEnabled)
        assertEquals(55, streaming.mlMinScorePercent)
        assertTrue(streaming.mlIncludePerson)
        assertFalse(streaming.mlIncludePets)
        assertTrue(streaming.mlIncludeVehicles)
        assertEquals("ready", streaming.mlModelState)
        assertEquals(-1.0, streaming.mlModelProgress, 0.0)

        assertTrue(streaming.tamperDetectionEnabled)

        // The capture/storage group.
        assertEquals("MAX", streaming.photoResolution)
        assertEquals("R16_9", streaming.photoAspectRatio)
        assertEquals(90, streaming.photoJpegQuality)
        assertFalse(streaming.photoMaximizeQuality)
        assertFalse(streaming.rawCaptureEnabled)
        assertEquals(30, streaming.captureRetentionDays)
        assertEquals(14, streaming.eventRetentionDays)
        assertEquals(21, streaming.statsRetentionDays)
        assertEquals(0, streaming.auditRetentionDays)
        assertEquals(3_500, streaming.videoBitrateKbps)
        assertEquals(12_000, streaming.recordingBitrateKbps)
        assertEquals(8_192, streaming.storageQuotaMb)

        // Zones decode whole (they are echoed back untouched on PUT) —
        // colour and sub-region rings included: the server replaces these
        // lists wholesale on a streaming save, so a dropped `color` here
        // would wipe every zone's paint on the next companion save.
        val maskingZone = streaming.maskingZones.single()
        assertEquals("Doorway", maskingZone.label)
        assertEquals("PIXELATE", maskingZone.type)
        assertEquals(0.3, maskingZone.width, 0.0)
        assertEquals(12.5, maskingZone.blurRadius, 0.0)
        assertEquals("#e11d48", maskingZone.color)
        assertEquals("zone-1#0", maskingZone.polygons.single().id)
        assertEquals(4, maskingZone.polygons.single().points.size)
        val motionZone = streaming.motionZones.single()
        assertEquals("Driveway", motionZone.label)
        assertEquals(0.5, motionZone.height, 0.0)
        assertEquals("#2563eb", motionZone.color)
        assertEquals("mz-1#0", motionZone.polygons.single().id)

        // Secrets ride blank (the write-only contract): the PUT never
        // carries a stored credential because GET never returned one.
        assertEquals("", streaming.rtmpUrl)
        assertEquals("", streaming.whipToken)
        assertEquals("", streaming.srtUrl)
        assertEquals("", streaming.backupWebdavPassword)
        assertEquals("", streaming.telegramBotToken)
        assertEquals("", streaming.mqttPassword)
        assertEquals("", streaming.apiToken)
        assertTrue(streaming.apiTokenEnabled)
        assertTrue(streaming.apiTokenConfigured)
    }

    @Test
    fun `the settings update fixture re-encodes to the fixture map`() {
        // The drift-capable replacement for the old object round trip
        // (companion object → companion object, which Moshi's unknown-key
        // dropping made blind to a missing field): decode the zone-bearing
        // PUT fixture, re-encode, and compare WIRE MAPS — zone `color` and
        // `polygons` included, so deleting `color` from a zone DTO fails
        // here instead of silently wiping colours on the next save.
        val fixture = fixtureText("settings-update-fixture.json")
        val adapter = moshi.adapter(SettingsUpdate::class.java)
        val update = adapter.fromJson(fixture) ?: error("fixture decode failed")
        assertWireMapMatchesFixture(
            "settings-update-fixture.json",
            fixture,
            adapter.toJson(update),
        )
    }

    @Test
    fun `an encoded settings update omits the null camera section from the wire`() {
        // Moshi's serializeNulls-off default is load-bearing for the PUT:
        // a null section must be ABSENT from the body, not `null` on the
        // wire (the server decodes absent = untouched).
        val streaming = StreamingSettings(motionDetectionEnabled = true)
        val json = moshi.adapter(SettingsUpdate::class.java)
            .toJson(SettingsUpdate(camera = null, streaming = streaming))
        assertFalse(json.contains("\"camera\""))
        assertTrue(json.contains("\"streaming\""))
        assertTrue(json.contains("\"motionDetectionEnabled\":true"))
    }

    @Test
    fun `the web contract settings document decodes into AllSettings`() {
        val document = decode<AllSettings>(fixtureFile("settings.json").readText())

        // Camera spot checks (decode-only for the companion — it never PUTs
        // the camera section).
        assertEquals(800, document.camera.iso)
        assertEquals(10_000_000L, document.camera.exposureTime)
        assertEquals("FHD_1080P", document.camera.resolution)
        assertEquals(24, document.camera.frameRate)
        assertEquals(0, document.camera.outputRotation)

        // Streaming spot checks across the editor's groups and beyond.
        val streaming = document.streaming
        assertEquals(8080, streaming.port)
        assertEquals("720p", streaming.rtspResolution)
        assertEquals("h264", streaming.rtspVideoCodec)
        assertFalse(streaming.motionDetectionEnabled)
        assertEquals(50, streaming.motionSensitivityPercent)
        assertEquals(0, streaming.motionPreRollSeconds)
        assertEquals(10, streaming.motionPostRollSeconds)
        assertEquals(127, streaming.motionArmDaysMask)
        assertEquals(30, streaming.soundThresholdPercent)
        assertEquals(60, streaming.mlMinScorePercent)
        assertTrue(streaming.mlIncludePerson)
        assertFalse(streaming.tamperDetectionEnabled)
        assertEquals(0, streaming.captureRetentionDays)
        assertEquals(0, streaming.videoBitrateKbps)
        assertEquals(0, streaming.recordingBitrateKbps)
        assertEquals(2_048, streaming.storageQuotaMb)
        assertEquals("not_downloaded", streaming.mlModelState)
        assertEquals("TOP_LEFT", streaming.overlayPosition)
        assertFalse(streaming.showIlluminance)
        assertEquals("homeassistant", streaming.mqttDiscoveryPrefix)
        assertEquals(1439, streaming.motionArmEndMinute)
    }

    @Test
    fun `the web contract settings document re-encodes to the fixture map`() {
        // Same fixture-map discipline over the full GET document (camera
        // included — 16 fields, pinned here alongside the streaming
        // section's 129): decode web/contract/settings.json into
        // [AllSettings], re-encode, and assert wire-map equality modulo
        // null omission. Any server field added to the fixture without a
        // companion mirror drops its key and fails here.
        val fixture = fixtureFile("settings.json").readText()
        val adapter = moshi.adapter(AllSettings::class.java)
        val document = adapter.fromJson(fixture) ?: error("contract decode failed")
        assertWireMapMatchesFixture("settings.json", fixture, adapter.toJson(document))
    }

    /** The wire map a value serializes to under the production Moshi. */
    private fun wireMap(value: Any): Map<String, Any?> {
        val json = moshi.adapter(value.javaClass).toJson(value)
        @Suppress("UNCHECKED_CAST")
        return stringAnyMapAdapter.fromJson(json) as Map<String, Any?>
    }

    @Test
    fun `the companion settings mirror defaults to the server wire`() {
        // Derived lockstep for the settings mirror that cannot alias (the
        // companion reads secrets as String and focusDistance as Double?
        // where the server declares Secret/Float?): the no-arg wire of each
        // companion type must equal the server DTO's — every omission
        // default a PUT echo could resurrect is pinned here, not just the
        // fields a fixture happens to carry. Zones are gated with identical
        // explicit values instead: their no-arg defaults are construction
        // defaults on both sides (the server's are the domain zone's), and
        // the one declared representation exception is `polygons` (server
        // null-omitted vs companion empty list), stripped below.
        assertEquals(wireMap(StreamingSettingsDto()), wireMap(StreamingSettings()))
        assertEquals(wireMap(CameraSettingsDto()), wireMap(RemoteCameraSettings()))
        assertEquals(
            wireMap(
                MaskingZoneDto(
                    id = "z", label = "Doorway", enabled = true, type = "PIXELATE",
                    x = 0.1, y = 0.2, width = 0.3, height = 0.4,
                    pixelateSize = 12, blurRadius = 5.0, color = "#e11d48",
                ),
            ) - "polygons",
            wireMap(
                RemoteMaskingZone(
                    id = "z", label = "Doorway", enabled = true, type = "PIXELATE",
                    x = 0.1, y = 0.2, width = 0.3, height = 0.4,
                    pixelateSize = 12, blurRadius = 5.0, color = "#e11d48",
                ),
            ) - "polygons",
        )
        assertEquals(
            wireMap(
                MotionZoneDto(
                    id = "z", label = "Driveway", enabled = true,
                    x = 0.1, y = 0.2, width = 0.3, height = 0.4, color = "#2563eb",
                ),
            ) - "polygons",
            wireMap(
                RemoteMotionZone(
                    id = "z", label = "Driveway", enabled = true,
                    x = 0.1, y = 0.2, width = 0.3, height = 0.4, color = "#2563eb",
                ),
            ) - "polygons",
        )
    }

    @Test
    fun `an older device omitting the additive streaming fields decodes cleanly`() {
        // Wire tolerance: every StreamingSettings field carries a default, so
        // a device whose settings document predates a given field still
        // decodes — the missing fields fold to their defaults.
        val older = """
            {
              "camera": {"exposureCompensation": 0, "zoomRatio": 1.0, "frameRate": 30},
              "streaming": {"port": 8080, "webStreamingEnabled": true, "jpegQuality": 70,
                            "showPreview": true, "streamAudioEnabled": true,
                            "streamAudioBitrateKbps": 128, "streamAudioChannels": 1,
                            "streamAudioEchoCancellation": true, "recordingAudioEnabled": true,
                            "rtspEnabled": false, "rtspPort": 8554}
            }
        """.trimIndent()
        val document = decode<AllSettings>(older)
        assertEquals(30, document.camera.frameRate)
        assertNull(document.camera.iso)
        val streaming = document.streaming
        assertEquals(8080, streaming.port)
        assertEquals("AUTO", streaming.rtspInputFormat)
        assertEquals("720p", streaming.rtspResolution)
        // The compat knob is this test's own absent-field case: omitted →
        // the server's default true (the checked-in fixture carries the
        // same side, as a fresh device answers it).
        assertEquals(true, streaming.rtspBasicAuthCompat)
        assertEquals(true, streaming.watchdogEnabled)
        assertEquals(true, streaming.mjpegStaleReapEnabled)
        assertEquals(false, streaming.rtspTlsEnabled)
        assertEquals(false, streaming.fsiCameraResumeEnabled)
        // Zone colour's server default: blank (zones saved before colours
        // were stored), never a palette guess.
        assertEquals("", RemoteMaskingZone().color)
        assertEquals("", RemoteMotionZone().color)
        assertEquals(127, streaming.motionArmDaysMask)
        assertEquals(false, streaming.mlDetectionEnabled)
        assertEquals("not_downloaded", streaming.mlModelState)
        assertEquals(-1.0, streaming.mlModelProgress, 0.0)
        assertEquals(false, streaming.ecoIdleFpsEnabled)
        assertEquals(0, streaming.videoBitrateKbps)
        assertEquals(0, streaming.recordingBitrateKbps)
        assertEquals(2_048, streaming.storageQuotaMb)
        assertTrue(streaming.maskingZones.isEmpty())
        assertTrue(streaming.motionZones.isEmpty())
    }
}
