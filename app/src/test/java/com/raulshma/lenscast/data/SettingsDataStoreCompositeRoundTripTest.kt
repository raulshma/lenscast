package com.raulshma.lenscast.data

import android.app.Application
import androidx.datastore.preferences.core.stringPreferencesKey
import com.raulshma.lenscast.camera.model.CameraSettings
import com.raulshma.lenscast.camera.model.FocusMode
import com.raulshma.lenscast.camera.model.HdrMode
import com.raulshma.lenscast.camera.model.NightVisionMode
import com.raulshma.lenscast.camera.model.OverlaySettings
import com.raulshma.lenscast.camera.model.Resolution
import com.raulshma.lenscast.camera.model.WhiteBalance
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Maximal real-store round-trips for the three composite descriptors
 * ([cameraSettingsPref], [authSettingsPref], [overlaySettingsPref]): every
 * field non-default and distinct, saved through the store's own savers over
 * the real DataStore file and read back through the disk twins — so a
 * decode/encode key swap between sibling fields cannot hide behind shared
 * values. Same harness as [SettingsDataStoreDiskReadTest] (parked share-in,
 * real file); the shared flows stay at their descriptor defaults throughout.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = SettingsDataStoreCompositeRoundTripTest.PlainApplication::class)
class SettingsDataStoreCompositeRoundTripTest {

    class PlainApplication : Application()

    private lateinit var store: SettingsDataStore

    @Before
    fun setUp() {
        store = SettingsDataStore(
            RuntimeEnvironment.getApplication(),
            CoroutineScope(SupervisorJob() + parkedDispatcher()),
        )
    }

    private fun reopenedStore(): SettingsDataStore = SettingsDataStore(
        RuntimeEnvironment.getApplication(),
        CoroutineScope(SupervisorJob() + parkedDispatcher()),
    )

    // ── cameraSettingsPref: all 18 fields maximal ──

    @Test
    fun `cameraSettingsPref maximal fixture round-trips whole-object through the real store`() = runBlocking {
        // Every CameraSettings field non-default, with enum wire names all
        // distinct: focusMode MANUAL vs whiteBalance DAYLIGHT (a key swap
        // between them decodes to the AUTO/MANUAL fallbacks, never the
        // fixture), hdrMode ON vs nightVisionMode AUTO, resolution UHD_4K.
        val maximal = CameraSettings(
            exposureCompensation = 3,
            iso = 800,
            exposureTime = 20_000_000L,
            focusMode = FocusMode.MANUAL,
            focusDistance = 7.5f,
            whiteBalance = WhiteBalance.DAYLIGHT,
            colorTemperature = 6500,
            zoomRatio = 2.5f,
            frameRate = 30,
            resolution = Resolution.UHD_4K,
            sceneMode = "night",
            stabilization = false,
            hdrMode = HdrMode.ON,
            nightVisionMode = NightVisionMode.AUTO,
            torchEnabled = true,
            outputRotation = 90,
            orientationLocked = true,
            torchStrength = 5,
        )
        store.saveSettings(maximal)

        val disk = store.settingsFromDisk()
        // Whole-object equality first — any single field's key swap, clamp,
        // or dropped key breaks it.
        assertEquals(maximal, disk)
        // The swap-sensitive pair, pinned explicitly for a readable failure.
        assertEquals(FocusMode.MANUAL, disk.focusMode)
        assertEquals(WhiteBalance.DAYLIGHT, disk.whiteBalance)

        // A fresh store over the same file reads the same document: the
        // round-trip landed on disk, not in a shared flow's memory.
        assertEquals(maximal, reopenedStore().settingsFromDisk())
    }

    @Test
    fun `cameraSettingsPref all-defaults and null manual values persist as auto`() = runBlocking {
        // Seed a maximal document first so the reset below must actually
        // disarm every manual/null-flagged field, not merely decode absence.
        store.saveSettings(
            CameraSettings(
                iso = 800,
                exposureTime = 20_000_000L,
                focusDistance = 7.5f,
                colorTemperature = 6500,
                sceneMode = "night",
                torchStrength = 5,
            ),
        )
        // The field-level write path encodes through the same descriptor.
        store.updateCameraSettings { CameraSettings() }

        val defaults = store.settingsFromDisk()
        assertEquals(CameraSettings(), defaults)
        assertNull(defaults.iso)
        assertNull(defaults.exposureTime)
        assertNull(defaults.focusDistance)
        assertNull(defaults.colorTemperature)
        assertNull(defaults.sceneMode)
        assertNull(defaults.torchStrength)

        // Encode rule: a non-positive manual iso/exposureTime is auto, never
        // a stored manual 0 — it decodes back to null.
        store.saveSettings(CameraSettings(iso = 0, exposureTime = 0L))
        val auto = store.settingsFromDisk()
        assertEquals(CameraSettings(), auto)
        assertNull(auto.iso)
        assertNull(auto.exposureTime)
    }

    // ── authSettingsPref: distinct admin and viewer slots ──

    @Test
    fun `authSettingsPref distinct admin and viewer round-trip and land in their raw keys`() = runBlocking {
        // Every slot carries a different value, so a key swap in either
        // direction (admin↔viewer, username↔hash) decodes a wrong value
        // into at least one slot.
        val maximal = StreamAuthSettings(
            enabled = true,
            username = "admin-user",
            passwordHash = "admin-hash-111",
            rtspDigestHa1 = "rtsp-ha1-admin",
            viewerUsername = "viewer-user",
            viewerPasswordHash = "viewer-hash-222",
            // Different from each other, so swapping the two keys shows.
            sessionsExpire = false,
            viewerSessionsExpire = true,
            trustForwardedClientIp = true,
        )
        store.editAuthSettings { maximal }

        val disk = store.disk(authSettingsPref)
        assertEquals(maximal, disk)
        assertEquals("admin-user", disk.username)
        assertEquals("admin-hash-111", disk.passwordHash)
        assertEquals("viewer-user", disk.viewerUsername)
        assertEquals("viewer-hash-222", disk.viewerPasswordHash)
        assertEquals(false, disk.sessionsExpire)
        assertEquals(true, disk.viewerSessionsExpire)
        assertEquals(true, disk.trustForwardedClientIp)

        // The raw DataStore keys hold each slot's own value (same literal-key
        // read pattern as SettingsDataStoreDiskReadTest).
        store.readFresh { prefs ->
            assertEquals("true", prefs[stringPreferencesKey("auth_enabled")])
            assertEquals("admin-user", prefs[stringPreferencesKey("auth_username")])
            assertEquals("admin-hash-111", prefs[stringPreferencesKey("auth_password_hash")])
            assertEquals("rtsp-ha1-admin", prefs[stringPreferencesKey("auth_rtsp_digest_ha1")])
            assertEquals("viewer-user", prefs[stringPreferencesKey("auth_viewer_username")])
            assertEquals("viewer-hash-222", prefs[stringPreferencesKey("auth_viewer_password_hash")])
            assertEquals("false", prefs[stringPreferencesKey("auth_sessions_expire")])
            assertEquals("true", prefs[stringPreferencesKey("auth_viewer_sessions_expire")])
            assertEquals("true", prefs[stringPreferencesKey("auth_trust_forwarded_client_ip")])
        }

        // A fresh store over the same file reads the same record.
        assertEquals(maximal, reopenedStore().disk(authSettingsPref))
    }

    // ── overlaySettingsPref: the false-default boolean group ──

    @Test
    fun `overlaySettingsPref false-default booleans round-trip all-true and one at a time`() = runBlocking {
        // The false-default group (OverlaySettings' enabled, showBranding,
        // showStatus, showIlluminance, showCustomText, maskingEnabled):
        // all-true maximal first — a key swap between any two of them is
        // invisible here only if the values matched, and they do not match
        // the defaults.
        val allTrue = OverlaySettings.DEFAULT.copy(
            enabled = true,
            showBranding = true,
            showStatus = true,
            showIlluminance = true,
            showCustomText = true,
            maskingEnabled = true,
        )
        store.saveOverlaySettings(allTrue)
        val disk = store.disk(overlaySettingsPref)
        assertEquals(allTrue, disk)
        assertEquals(true, disk.enabled)
        assertEquals(true, disk.showBranding)
        assertEquals(true, disk.showStatus)
        assertEquals(true, disk.showIlluminance)
        assertEquals(true, disk.showCustomText)
        assertEquals(true, disk.maskingEnabled)

        // maskingEnabled flipped on its own from the all-false default: the
        // whole-object read-back pins true here while every other
        // false-default flag stays false (see the per-flag cases below).
        store.saveOverlaySettings(OverlaySettings.DEFAULT.copy(maskingEnabled = true))
        val maskingOnly = store.disk(overlaySettingsPref)
        assertEquals(true, maskingOnly.maskingEnabled)
        assertEquals(OverlaySettings.DEFAULT.copy(maskingEnabled = true), maskingOnly)

        // Each flag flipped individually from the all-false default: the
        // whole-object read-back pins the other five still false, so a key
        // swap between two flags fails exactly its own case.
        val cases = listOf(
            "enabled" to OverlaySettings.DEFAULT.copy(enabled = true),
            "showBranding" to OverlaySettings.DEFAULT.copy(showBranding = true),
            "showStatus" to OverlaySettings.DEFAULT.copy(showStatus = true),
            "showIlluminance" to OverlaySettings.DEFAULT.copy(showIlluminance = true),
            "showCustomText" to OverlaySettings.DEFAULT.copy(showCustomText = true),
            "maskingEnabled" to OverlaySettings.DEFAULT.copy(maskingEnabled = true),
        )
        for ((name, input) in cases) {
            store.saveOverlaySettings(input)
            assertEquals("overlay case flipped: $name", input, store.disk(overlaySettingsPref))
        }
    }
}
