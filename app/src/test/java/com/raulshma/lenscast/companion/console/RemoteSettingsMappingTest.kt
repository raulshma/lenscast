package com.raulshma.lenscast.companion.console

import com.raulshma.lenscast.capture.ml.DownloadedModelStore
import com.raulshma.lenscast.capture.motion.MotionCounters
import com.raulshma.lenscast.companion.client.dto.AuthConfigInfo
import com.raulshma.lenscast.companion.client.dto.MotionCounters as MotionCountersDto
import com.raulshma.lenscast.data.StreamAuthSettings
import com.raulshma.lenscast.settings.SettingsCapabilities
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The settings wave's pure mapping and verdict pins — the pieces that need
 * no client, no scope, no server:
 *
 * - the document's response-only model-lifecycle fields decode onto the
 *   screen's [DownloadedModelStore.State] echo (all four wire verdicts);
 * - the redacted auth-config read maps onto [StreamAuthSettings] with the
 *   password NEVER crossing (empty hash, empty RTSP HA1 — the honest
 *   unknown), while the enabled state and username render;
 * - the capability tables: `local()` is what the local screens render today
 *   (all-true — the behavior-neutral invariant), and `remote()` hides exactly
 *   the wire-lacks-a-carrier / phone-only lanes while pinning the write gate
 *   to the roster role;
 * - the diagnostics page size stays the System tab's own constant's value
 *   (the tab's paging rule, single-homed).
 */
class RemoteSettingsMappingTest {

    // ── the model lifecycle decode ──

    @Test
    fun `the wire's model states decode onto the screen's state echo`() {
        assertEquals(
            DownloadedModelStore.State.NotDownloaded,
            RemoteSettingsMap.toDetectionModelState("not_downloaded", -1.0, ""),
        )
        val downloading = RemoteSettingsMap.toDetectionModelState("downloading", 0.42, "")
        assertTrue(downloading is DownloadedModelStore.State.Downloading)
        assertEquals(0.42f, (downloading as DownloadedModelStore.State.Downloading).progress)
        // An in-flight download without progress rides the indeterminate -1.
        assertEquals(
            -1f,
            (RemoteSettingsMap.toDetectionModelState("downloading", -1.0, "") as DownloadedModelStore.State.Downloading).progress,
        )
        val ready = RemoteSettingsMap.toDetectionModelState("ready", -1.0, "")
        assertTrue(ready is DownloadedModelStore.State.Ready)
        val failed = RemoteSettingsMap.toDetectionModelState("failed", -1.0, "network down")
        assertEquals("network down", (failed as DownloadedModelStore.State.Failed).reason)
        // An unknown future verdict decodes to the safe baseline, like every
        // other enum-by-name decode at this seam.
        assertEquals(
            DownloadedModelStore.State.NotDownloaded,
            RemoteSettingsMap.toDetectionModelState("archived_on_the_moon", -1.0, ""),
        )
    }

    // ── the motion counters decode ──

    @Test
    fun `the stats wire's motion block maps onto the counters, field for field`() {
        assertEquals(
            MotionCounters(
                sinceMs = 1788825600000L,
                episodes = 14L,
                gatePassed = 6L,
                gateSuppressed = 5L,
                gateNoVerdict = 1L,
                sessions = 4L,
                rebaselines = 2L,
            ),
            RemoteSettingsMap.toMotionCounters(
                MotionCountersDto(
                    sinceMs = 1788825600000L,
                    episodes = 14L,
                    gatePassed = 6L,
                    gateSuppressed = 5L,
                    gateNoVerdict = 1L,
                    sessions = 4L,
                    rebaselines = 2L,
                ),
            ),
        )
        // Absent on a device that predates the counters: nothing to say.
        assertNull(RemoteSettingsMap.toMotionCounters(null))
    }

    // ── the redacted auth mapping ──

    @Test
    fun `the redacted auth config maps with the password never crossing`() {
        val mapped = RemoteSettingsSource.toAuthSettings(
            AuthConfigInfo(
                enabled = true,
                username = "admin",
                password = "", // the server's write-only blank
                viewerEnabled = true,
                viewerUsername = "guest",
                sessionsExpire = false,
                viewerSessionsExpire = true,
                trustForwardedClientIp = true,
            ),
        )
        assertTrue(mapped.enabled)
        assertEquals("admin", mapped.username)
        assertEquals("guest", mapped.viewerUsername)
        // The hash NEVER round-trips: the mapped settings carry the honest
        // unknown, not a fake credential.
        assertEquals("", mapped.passwordHash)
        assertEquals("", mapped.rtspDigestHa1)
        assertNull(mapped.viewerPasswordHash)
        // Each account's expiry flag maps on its own (issue #41).
        assertEquals(false, mapped.sessionsExpire)
        assertEquals(true, mapped.viewerSessionsExpire)
        // The forwarding trust maps too (issue #41 follow-up).
        assertTrue(mapped.trustForwardedClientIp)
    }

    @Test
    fun `a config from a device that predates the expiry flags reads as expiring`() {
        val mapped = RemoteSettingsSource.toAuthSettings(AuthConfigInfo(enabled = true, username = "admin"))

        // What that device does — and what its screens then show.
        assertTrue(mapped.sessionsExpire)
        assertTrue(mapped.viewerSessionsExpire)
        // And it trusts no forwarding header either.
        assertFalse(mapped.trustForwardedClientIp)
    }

    @Test
    fun `an empty (auth-off or viewer-denied) config maps to the disabled default`() {
        val mapped = RemoteSettingsSource.toAuthSettings(AuthConfigInfo())
        assertFalse(mapped.enabled)
        assertEquals("", mapped.username)
    }

    // ── the capability tables ──

    @Test
    fun `the local capability set is what the screens render today`() {
        val local = SettingsCapabilities.local()
        assertTrue(local.canEdit)
        assertTrue(local.photoCaptureSection)
        assertTrue(local.geotagRow)
        assertTrue(local.selfUpdate)
        assertTrue(local.batteryOptimizationRow)
        assertTrue(local.resumeOnBootRow)
        assertTrue(local.fsiResumeRow)
        assertTrue(local.microphonePicker)
        assertTrue(local.livePublisherStatus)
        assertTrue(local.pushVapidSubjectField)
        assertTrue(local.securitySection)
    }

    @Test
    fun `the remote capability set hides exactly the phone-only lanes and gates writes by role`() {
        // An admin pairing: the wire-carried sections render…
        val admin = SettingsCapabilities.remote(canEdit = true)
        assertTrue(admin.canEdit)
        assertTrue(admin.photoCaptureSection)
        assertTrue(admin.securitySection) // /api/auth/config is an admin-only read
        // …and every phone-only / wire-lacks-a-carrier lane hides.
        assertFalse(admin.geotagRow)
        assertFalse(admin.selfUpdate)
        assertFalse(admin.batteryOptimizationRow)
        assertFalse(admin.resumeOnBootRow)
        assertFalse(admin.fsiResumeRow)
        assertFalse(admin.microphonePicker)
        assertFalse(admin.livePublisherStatus)
        assertFalse(admin.pushVapidSubjectField)

        // A viewer pairing: same hides, plus the write gate and the admin-only
        // credential section fold shut.
        val viewer = SettingsCapabilities.remote(canEdit = false)
        assertFalse(viewer.canEdit)
        assertFalse(viewer.securitySection)
        assertTrue(viewer.photoCaptureSection)
        assertFalse(viewer.geotagRow)
    }

    // ── the diagnostics page rule ──

    @Test
    fun `the diagnostics audit page keeps the four-step page size`() {
        // Four 50-entry steps cover the device server's 200-entry audit cap
        // on its single-threaded lane — the companion System tab's page size,
        // pinned here now that the tab's own constant is gone.
        assertEquals(50, RemoteDiagnosticsSource.SYSTEM_AUDIT_PAGE_LIMIT)
    }

    @Test
    fun `the soft restart mode keeps its wire spelling`() {
        assertEquals("soft", RemoteDiagnosticsSource.RESTART_MODE_SOFT)
    }
}
