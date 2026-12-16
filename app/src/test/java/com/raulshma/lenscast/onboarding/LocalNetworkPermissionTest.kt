package com.raulshma.lenscast.onboarding

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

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
    fun `the manifest declares the permission exactly when the target gate requires it`() {
        // Issue #39, both directions: declaring ACCESS_LOCAL_NETWORK while
        // targetSdk < 37 opts the app into Android 16+ Local Network
        // Protection enforcement with no runtime grant behind it — every LAN
        // connection silently times out while loopback keeps working. And
        // once targetSdk reaches 37 the declaration becomes mandatory in
        // the same change, or Android 17 blocks LAN traffic by default and
        // the request flow has nothing to ask for. Unit tests run from the
        // app module dir or the repo root depending on invocation (see
        // HardcodedStringGuardTest) — accept both layouts.
        val manifest = listOf(
            File("src/main/AndroidManifest.xml"),
            File("app/src/main/AndroidManifest.xml"),
        ).firstOrNull { it.isFile }
            ?: error("app manifest not found from ${File("").absolutePath}")
        val gradle = listOf(
            File("build.gradle.kts"),
            File("app/build.gradle.kts"),
        ).firstOrNull { it.isFile }
            ?: error("app build.gradle.kts not found from ${File("").absolutePath}")
        val targetSdk = Regex("""(?m)^\s*targetSdk\s*=\s*(\d+)""")
            .find(gradle.readText())?.groupValues?.get(1)?.toIntOrNull()
            ?: error("targetSdk literal not found in ${gradle.path}")
        val declared = manifest.readLines().any { line ->
            line.trimStart().startsWith("<uses-permission") &&
                line.contains("ACCESS_LOCAL_NETWORK")
        }
        val required = LocalNetworkPermission.isRequired(
            sdkInt = LocalNetworkPermission.ENFORCED_API_LEVEL,
            targetSdk = targetSdk,
        )
        assertEquals(
            "ACCESS_LOCAL_NETWORK declaration must match the targetSdk $targetSdk gate " +
                "(declared=$declared, required=$required)",
            required,
            declared,
        )
    }

    @Test
    fun `a setup environment carries the same gate`() {
        assertFalse(SetupEnv(sdkInt = 37, targetSdk = 36).localNetworkRequired)
        assertTrue(SetupEnv(sdkInt = 37, targetSdk = 37).localNetworkRequired)
        assertEquals("android.permission.ACCESS_LOCAL_NETWORK", LocalNetworkPermission.PERMISSION)
    }
}
