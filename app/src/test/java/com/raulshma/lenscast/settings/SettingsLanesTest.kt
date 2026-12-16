package com.raulshma.lenscast.settings

import com.raulshma.lenscast.data.authSettingsPref
import com.raulshma.lenscast.data.cameraSettingsPref
import com.raulshma.lenscast.data.dynamicThemingEnabledPref
import com.raulshma.lenscast.data.flashModePref
import com.raulshma.lenscast.data.fsiCameraResumePref
import com.raulshma.lenscast.data.geotagEnabledPref
import com.raulshma.lenscast.data.gridStylePref
import com.raulshma.lenscast.data.histogramEnabledPref
import com.raulshma.lenscast.data.peakingEnabledPref
import com.raulshma.lenscast.data.previewGammaPref
import com.raulshma.lenscast.data.previewVolumeLastPref
import com.raulshma.lenscast.data.previewVolumePref
import com.raulshma.lenscast.data.pushVapidSubjectPref
import com.raulshma.lenscast.data.resumeStreamsOnBootPref
import com.raulshma.lenscast.data.selfTimerPref
import com.raulshma.lenscast.data.showPreviewPref
import com.raulshma.lenscast.data.spiritLevelEnabledPref
import com.raulshma.lenscast.data.zebrasEnabledPref
import com.raulshma.lenscast.streaming.web.StreamingFieldCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The lane gate: every streaming catalog pref and every viewer-local pref
 * resolves to a lane — a missing lane is `error()` at first use on the
 * companion, so it must fail HERE instead (the compile error the old
 * per-field interface gave for free). Also pins the two load-bearing
 * precedence verdicts (viewer-local and phone-only beat the catalog) and
 * the no-lane failure for a pref no lane owns.
 */
class SettingsLanesTest {

    @Test
    fun `every catalog pref resolves to a lane`() {
        for (entry in StreamingFieldCatalog.entries) {
            val pref = StreamingFieldCatalog.prefOf(entry)
            // Must not throw; the exact lane is the entry's home (streaming,
            // except the two precedences pinned below).
            val lane = SettingsLanes.laneOf(pref)
            assertTrue(
                "${entry.wireKeys} resolved to $lane",
                lane == SettingsLane.Streaming ||
                    lane == SettingsLane.ViewerLocal ||
                    lane == SettingsLane.PhoneOnly,
            )
        }
    }

    @Test
    fun `viewer-local prefs resolve viewer-local even though showPreview is a catalog entry`() {
        val viewerLocal = listOf(
            showPreviewPref,
            dynamicThemingEnabledPref,
            gridStylePref,
            selfTimerPref,
            spiritLevelEnabledPref,
            histogramEnabledPref,
            zebrasEnabledPref,
            peakingEnabledPref,
            previewGammaPref,
            previewVolumePref,
            previewVolumeLastPref,
        )
        for (pref in viewerLocal) {
            assertEquals(SettingsLane.ViewerLocal, SettingsLanes.laneOf(pref))
        }
    }

    @Test
    fun `phone-only prefs resolve phone-only even though fsi resume is a catalog entry`() {
        assertEquals(SettingsLane.PhoneOnly, SettingsLanes.laneOf(geotagEnabledPref))
        assertEquals(SettingsLane.PhoneOnly, SettingsLanes.laneOf(pushVapidSubjectPref))
        assertEquals(SettingsLane.PhoneOnly, SettingsLanes.laneOf(resumeStreamsOnBootPref))
        assertEquals(SettingsLane.PhoneOnly, SettingsLanes.laneOf(fsiCameraResumePref))
    }

    @Test
    fun `the camera document and the auth document resolve to their lanes`() {
        assertEquals(SettingsLane.Camera, SettingsLanes.laneOf(cameraSettingsPref))
        assertEquals(SettingsLane.Auth, SettingsLanes.laneOf(authSettingsPref))
    }

    @Test
    fun `a pref no lane owns fails with no lane`() {
        val failure = runCatching { SettingsLanes.laneOf(flashModePref) }.exceptionOrNull()
        assertTrue(failure is IllegalStateException)
        assertTrue(failure?.message?.contains("no lane") == true)
    }
}
