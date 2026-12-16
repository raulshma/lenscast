package com.raulshma.lenscast.settings

import com.raulshma.lenscast.data.SettingPref
import com.raulshma.lenscast.data.authSettingsPref
import com.raulshma.lenscast.data.cameraSettingsPref
import com.raulshma.lenscast.data.dynamicThemingEnabledPref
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

/**
 * Where one persisted setting lives for a [SettingsSource] adapter — the
 * lane partition the remote adapter dispatches on (the local adapter needs
 * no partition: every pref is its own store's):
 *
 * - [ViewerLocal] — this phone's viewing/theming prefs: they bind the local
 *   store even in remote mode (the device document never carries them) and
 *   watch the viewfinder of the phone in hand, not the paired device.
 * - [Streaming] — fields of the device's settings document, carried by one
 *   [StreamingFieldCatalog] entry each.
 * - [Camera] — the camera document (`cameraSettingsPref`), whose writes ride
 *   the camera section's mapper/chain discipline on each adapter.
 * - [PhoneOnly] — prefs meaningful only against this phone (the local GPS
 *   geotag gate, the VAPID subject, the phone-local resume levers): the
 *   remote adapter pins their descriptor defaults on read and no-ops their
 *   writes, exactly as the old pinned members did; the capability table
 *   hides their rows against a paired device.
 * - [Auth] — the web-auth credential document, which rides its own
 *   `/api/auth/config` route on the remote adapter and its ordered chain
 *   locally; the named auth updates own its writes.
 */
enum class SettingsLane {
    ViewerLocal, Streaming, Camera, PhoneOnly, Auth,
}

/**
 * The lane of one setting pref, checked in load-bearing order:
 *
 * 1. viewer-local first — `showPreviewPref` is ALSO a streaming catalog
 *    entry server-side, but on this phone it renders this app's preview,
 *    so the local binding must win on the companion;
 * 2. phone-only next — `fsiCameraResumePref` is likewise a catalog entry,
 *    but the remote backend has always pinned it (a phone-local
 *    full-screen-intent lever with no remote affordance; its row is
 *    capability-hidden), and `laneOf` keeps that pin;
 * 3. streaming — the pref owns a catalog entry;
 * 4. the camera document, then the auth document;
 * 5. otherwise there is no lane: [error] at first use on the companion,
 *    which `SettingsLanesTest` gates for every catalog and viewer-local
 *    pref so a missing lane fails a JVM test instead of a paired screen.
 */
internal object SettingsLanes {

    /** This phone's viewer-local prefs (bound locally even when remote). */
    private val viewerLocalPrefs: Set<SettingPref<*>> = setOf(
        showPreviewPref,
        dynamicThemingEnabledPref,
        gridStylePref,
        selfTimerPref,
        spiritLevelEnabledPref,
        histogramEnabledPref,
        zebrasEnabledPref,
        peakingEnabledPref,
        // The preview adjustment (issue #45): this screen's gamma/volume —
        // a view preference with no device carrier, like the grid above.
        previewGammaPref,
        previewVolumePref,
        previewVolumeLastPref,
    )

    /** Prefs meaningful only against this phone (pinned/no-op remotely). */
    private val phoneOnlyPrefs: Set<SettingPref<*>> = setOf(
        geotagEnabledPref,
        pushVapidSubjectPref,
        resumeStreamsOnBootPref,
        fsiCameraResumePref,
    )

    fun laneOf(pref: SettingPref<*>): SettingsLane = when {
        pref in viewerLocalPrefs -> SettingsLane.ViewerLocal
        pref in phoneOnlyPrefs -> SettingsLane.PhoneOnly
        StreamingFieldCatalog.entryFor(pref) != null -> SettingsLane.Streaming
        pref === cameraSettingsPref -> SettingsLane.Camera
        pref === authSettingsPref -> SettingsLane.Auth
        else -> error("no lane for setting pref $pref")
    }
}
