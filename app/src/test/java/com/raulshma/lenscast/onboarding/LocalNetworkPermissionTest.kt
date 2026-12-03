package com.raulshma.lenscast.onboarding

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Android 17's local-network gate: enforced only once BOTH the device and
 * the app's target sit at API 37 — a legacy target gets an implicit grant
 * and must never request it.
 */
class LocalNetworkPermissionTest {

    @Test
    fun `the permission is required only when device and target are both at the enforced level`() {
        assertFalse(LocalNetworkPermission.isRequired(sdkInt = 36, targetSdk = 36))
        assertFalse(LocalNetworkPermission.isRequired(sdkInt = 37, targetSdk = 36))
        assertFalse(LocalNetworkPermission.isRequired(sdkInt = 36, targetSdk = 37))
        assertTrue(LocalNetworkPermission.isRequired(sdkInt = 37, targetSdk = 37))
        assertTrue(LocalNetworkPermission.isRequired(sdkInt = 38, targetSdk = 37))
    }

    @Test
    fun `a setup environment carries the same gate`() {
        assertFalse(SetupEnv(sdkInt = 37, targetSdk = 36).localNetworkRequired)
        assertTrue(SetupEnv(sdkInt = 37, targetSdk = 37).localNetworkRequired)
        assertEquals("android.permission.ACCESS_LOCAL_NETWORK", LocalNetworkPermission.PERMISSION)
    }
}
