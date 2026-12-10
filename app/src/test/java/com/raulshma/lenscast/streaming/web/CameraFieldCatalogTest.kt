package com.raulshma.lenscast.streaming.web

import androidx.datastore.preferences.core.mutablePreferencesOf
import com.raulshma.lenscast.camera.model.CameraSettings
import com.raulshma.lenscast.camera.model.FocusMode
import com.raulshma.lenscast.camera.model.HdrMode
import com.raulshma.lenscast.camera.model.NightVisionMode
import com.raulshma.lenscast.camera.model.Resolution
import com.raulshma.lenscast.camera.model.TorchStrengthPolicy
import com.raulshma.lenscast.camera.model.WhiteBalance
import com.raulshma.lenscast.core.AppJson
import com.raulshma.lenscast.data.cameraSettingsPref
import com.raulshma.lenscast.streaming.model.CameraSettingsDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Modifier

/**
 * The camera catalog's completeness and convention gates (mirroring
 * [StreamingFieldCatalogTest]): the camera wire key set is DERIVED from the
 * production DTO adapter and asserted equal to the catalog's declared keys
 * — a DTO field added without a catalog entry fails here instead of
 * silently never persisting — and the domain field set is derived from
 * [CameraSettings] itself and asserted covered by the entries plus the
 * declared torch exclusion. Every field then round-trips a non-default
 * probe through rebuild → descriptor encode → catalog decode (the exact
 * loop the handler's PUT runs), and each convention keeps its pin:
 * tolerant enums fall back to the STORED value, the nullable axes fold
 * non-positives to auto at the store encode, the store clamps every
 * bounded numeric field (exposure compensation deliberately excepted —
 * its device-range writer legitimately exceeds the web bound), the web
 * boundary clamps exposure, and the torch pair carries over verbatim.
 * Pure JVM: the descriptor and the catalog need no Context or DataStore.
 */
class CameraFieldCatalogTest {

    private val probes = CameraFieldProbes

    @Test
    fun `catalog wire keys equal the DTO adapter key set`() {
        // Derived from a fully-populated DTO: the adapter's wire tree omits
        // null-valued keys, so the all-defaults DTO would hide the five
        // nullable axes from the derivation.
        val fullyPopulated = CameraSettingsDto(
            iso = 1,
            exposureTime = 1L,
            focusDistance = 0f,
            colorTemperature = 1,
            sceneMode = "X",
        )
        val dtoKeys = probes.wireTree(fullyPopulated).keys
        val catalogKeys = CameraFieldCatalog.entries.map { it.wireKey }.toSet()
        assertEquals(dtoKeys, catalogKeys)
        // No key (or domain field) declared twice — two entries owning one
        // field would double-write it in the rebuild fold.
        assertEquals(CameraFieldCatalog.entries.size, catalogKeys.size)
        assertEquals(
            CameraFieldCatalog.entries.size,
            CameraFieldCatalog.entries.map { it.domainField }.toSet().size,
        )
    }

    @Test
    fun `catalog domain fields plus the torch exclusion cover CameraSettings`() {
        val domainFields = CameraSettings::class.java.declaredFields
            .filter { !Modifier.isStatic(it.modifiers) }
            .map { it.name }
            .toSet()
        val covered = CameraFieldCatalog.entries.map { it.domainField }.toSet() +
            CameraFieldCatalog.excludedDomainFields
        assertEquals(domainFields, covered)
        // The exclusion is exactly the torch pair — the catalog's one
        // declared reason for a domain field with no wire entry.
        assertEquals(setOf("torchEnabled", "torchStrength"), CameraFieldCatalog.excludedDomainFields)
    }

    @Test
    fun `every entry decodes exactly its declared wire key`() {
        for (entry in CameraFieldCatalog.entries) {
            assertEquals(entry.wireKey, entry.decode(CameraSettings()).keys.single())
        }
    }

    @Test
    fun `every field round-trips a non-default probe through rebuild, store encode and decode`() {
        for (entry in CameraFieldCatalog.entries) {
            val probe = probes.probeValue(entry.wireKey)
            val dto = probes.probeDto(entry.wireKey)
            val rebuilt = CameraFieldCatalog.rebuild(dto, CameraSettings())
            val prefs = mutablePreferencesOf()
            cameraSettingsPref.encode(prefs, rebuilt)
            val wire = probes.wireTree(CameraFieldCatalog.decode(cameraSettingsPref.decode(prefs)))
            assertTrue(
                "round-trip mismatch for ${entry.wireKey}: expected $probe, got ${wire[entry.wireKey]}",
                probes.wireEquals(probe, wire[entry.wireKey]),
            )
        }
    }

    @Test
    fun `tolerant enums fall back to the stored value on an unknown or blank wire name`() {
        val current = CameraSettings(
            focusMode = FocusMode.MANUAL,
            whiteBalance = WhiteBalance.INDOOR,
            resolution = Resolution.HD_720P,
            hdrMode = HdrMode.AUTO,
            nightVisionMode = NightVisionMode.ON,
        )
        val bogus = CameraSettingsDto(
            focusMode = "BOGUS",
            whiteBalance = "",
            resolution = "nope",
            hdrMode = "BOGUS",
            nightVisionMode = "",
        )
        val rebuilt = CameraFieldCatalog.rebuild(bogus, current)
        assertEquals(current.focusMode, rebuilt.focusMode)
        assertEquals(current.whiteBalance, rebuilt.whiteBalance)
        assertEquals(current.resolution, rebuilt.resolution)
        assertEquals(current.hdrMode, rebuilt.hdrMode)
        assertEquals(current.nightVisionMode, rebuilt.nightVisionMode)

        // A presented valid name still applies.
        val valid = CameraFieldCatalog.rebuild(CameraSettingsDto(focusMode = "MACRO"), current)
        assertEquals(FocusMode.MACRO, valid.focusMode)
    }

    @Test
    fun `store encode clamps the composite and folds non-positive manual axes to auto`() {
        fun stored(settings: CameraSettings): CameraSettings {
            val prefs = mutablePreferencesOf()
            cameraSettingsPref.encode(prefs, settings)
            return cameraSettingsPref.decode(prefs)
        }

        val high = stored(
            CameraSettings(
                // Deliberately verbatim: exposure compensation is the one
                // field the store must NOT clamp (the in-app slider spans
                // the device's live AE range; see CameraFieldCatalog).
                exposureCompensation = 99,
                iso = 0,
                exposureTime = -5L,
                focusDistance = 99f,
                colorTemperature = 99_999,
                zoomRatio = 99f,
                frameRate = 999,
                torchStrength = 99,
                outputRotation = 45,
            ),
        )
        assertEquals(99, high.exposureCompensation)
        assertNull(high.iso)
        assertNull(high.exposureTime)
        assertEquals(CameraSettings.FOCUS_DISTANCE_MAX, high.focusDistance)
        assertEquals(CameraSettings.COLOR_TEMPERATURE_MAX, high.colorTemperature)
        assertEquals(CameraSettings.ZOOM_RATIO_MAX, high.zoomRatio)
        assertEquals(CameraSettings.FRAME_RATE_MAX, high.frameRate)
        assertEquals(TorchStrengthPolicy.MAX_REQUESTED_LEVEL, high.torchStrength)
        // The pre-existing store coercion, pinned alongside: non-cardinal
        // rotations fold to 0.
        assertEquals(0, high.outputRotation)

        val low = stored(
            CameraSettings(
                iso = -800,
                exposureTime = 0L,
                focusDistance = -1f,
                colorTemperature = 1,
                zoomRatio = 0f,
                frameRate = 0,
            ),
        )
        assertNull(low.iso)
        assertNull(low.exposureTime)
        assertEquals(0f, low.focusDistance)
        assertEquals(CameraSettings.COLOR_TEMPERATURE_MIN, low.colorTemperature)
        assertEquals(CameraSettings.ZOOM_RATIO_MIN, low.zoomRatio)
        assertEquals(CameraSettings.FRAME_RATE_MIN, low.frameRate)
    }

    @Test
    fun `the web boundary clamps exposure compensation where the store does not`() {
        val high = CameraFieldCatalog.rebuild(
            CameraSettingsDto(exposureCompensation = 99),
            CameraSettings(),
        )
        assertEquals(CameraSettings.EXPOSURE_COMPENSATION_MAX, high.exposureCompensation)
        val low = CameraFieldCatalog.rebuild(
            CameraSettingsDto(exposureCompensation = -99),
            CameraSettings(),
        )
        assertEquals(CameraSettings.EXPOSURE_COMPENSATION_MIN, low.exposureCompensation)
    }

    @Test
    fun `scene mode rebuild runs the shared vocabulary parser`() {
        fun sceneMode(wire: String?) = CameraFieldCatalog.rebuild(
            CameraSettingsDto(sceneMode = wire),
            CameraSettings(),
        ).sceneMode

        assertEquals("NIGHT", sceneMode(" night "))
        assertEquals("FACE_PRIORITY", sceneMode("FACE_DETECTION"))
        assertNull(sceneMode("off"))
        assertNull(sceneMode(""))
        assertNull(sceneMode(null))
    }

    @Test
    fun `torch pair carries over a rebuild verbatim and never rides the wire`() {
        val current = CameraSettings(torchEnabled = true, torchStrength = 5)
        val rebuilt = CameraFieldCatalog.rebuild(probes.probeDto("iso"), current)
        assertEquals(true, rebuilt.torchEnabled)
        assertEquals(5, rebuilt.torchStrength)

        val wireKeys = probes.wireTree(CameraFieldCatalog.decode(current)).keys
        assertTrue("torchEnabled must not ride the wire", "torchEnabled" !in wireKeys)
        assertTrue("torchStrength must not ride the wire", "torchStrength" !in wireKeys)
    }

    @Test
    fun `explicit nulls reset the nullable axes while siblings ride the merged document`() {
        // The handler's mergeSection overlays explicit JSON nulls onto the
        // stored DTO, so the rebuild sees null for a reset axis; this pins
        // that the catalog copies it through (the store then persists the
        // auto sentinel) instead of resurrecting the stored manual value.
        val current = CameraSettings(iso = 800, exposureTime = 250_000_000L, focusDistance = 3f)
        val rebuilt = CameraFieldCatalog.rebuild(
            CameraSettingsDto(iso = null, exposureTime = null, focusDistance = null),
            current,
        )
        assertNull(rebuilt.iso)
        assertNull(rebuilt.exposureTime)
        assertNull(rebuilt.focusDistance)
    }
}

/**
 * The probe machinery the camera catalog gates share: one non-default,
 * in-bounds value per wire key, built off the DTO adapter's own defaults
 * tree so a probe can never drift from the wire shape.
 */
internal object CameraFieldProbes {

    val dtoAdapter = AppJson.moshi.adapter(CameraSettingsDto::class.java)

    fun defaultsTree(): Map<String, Any?> = wireTree(CameraSettingsDto())

    /** The DTO's JSON-ready wire tree. */
    fun wireTree(dto: CameraSettingsDto): Map<String, Any?> {
        @Suppress("UNCHECKED_CAST")
        return dtoAdapter.toJsonValue(dto)!! as Map<String, Any?>
    }

    fun probeValue(key: String): Any? = when (key) {
        "exposureCompensation" -> 3
        "iso" -> 800
        "exposureTime" -> 33_333_333L
        "focusMode" -> "MANUAL"
        "focusDistance" -> 2.5
        "whiteBalance" -> "MANUAL"
        "colorTemperature" -> 3200
        "zoomRatio" -> 2.5
        "frameRate" -> 30
        "resolution" -> "HD_720P"
        "stabilization" -> false
        "hdrMode" -> "ON"
        "sceneMode" -> "NIGHT"
        "nightVisionMode" -> "AUTO"
        "outputRotation" -> 90
        "orientationLocked" -> true
        else -> error("no probe for $key")
    }

    fun probeDto(key: String): CameraSettingsDto =
        requireNotNull(dtoAdapter.fromJsonValue(defaultsTree() + (key to probeValue(key))))

    /** Wire-tree equality: Moshi renders numbers as Integer/Long/Double interchangeably. */
    fun wireEquals(expected: Any?, actual: Any?): Boolean = when {
        expected is Map<*, *> && actual is Map<*, *> ->
            expected.keys == actual.keys && expected.all { (k, v) -> wireEquals(v, actual[k]) }
        expected is List<*> && actual is List<*> ->
            expected.size == actual.size && expected.zip(actual).all { (e, a) -> wireEquals(e, a) }
        expected is Number && actual is Number ->
            kotlin.math.abs(expected.toDouble() - actual.toDouble()) <= 1e-6
        else -> expected == actual
    }
}
