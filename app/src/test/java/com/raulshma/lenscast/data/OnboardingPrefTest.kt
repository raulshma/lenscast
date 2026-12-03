package com.raulshma.lenscast.data

import android.app.Application
import androidx.datastore.preferences.core.emptyPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The onboarding prefs' conventions — absence decodes FALSE for the done/
 * dismissed pair and 0 for the ask counters (a fresh install has completed
 * nothing, dismissed nothing and been asked for nothing) — and the gate's
 * disk twin, which answers from the file while the shared flow still
 * replays that default.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = OnboardingPrefTest.PlainApplication::class)
class OnboardingPrefTest {

    class PlainApplication : Application()

    private fun <T> SettingPref<T>.encodeTo(value: T) =
        emptyPreferences().toMutablePreferences().also { encode(it, value) }

    private fun <T> SettingPref<T>.roundTrip(value: T) = decode(encodeTo(value))

    @Test
    fun `every onboarding pref decodes absence as false and round trips`() {
        val prefs = listOf(
            "onboarding_completed" to onboardingCompletedPref,
            "setup_card_dismissed" to setupCardDismissedPref,
        )
        prefs.forEach { (name, pref) ->
            assertFalse("$name defaults to done", pref.decode(emptyPreferences()))
            assertTrue("$name keeps true", pref.roundTrip(true))
            assertFalse("$name keeps false", pref.roundTrip(false))
        }
    }

    @Test
    fun `every ask counter decodes absence as zero and round trips`() {
        val prefs = listOf(
            "camera_permission_asked" to cameraPermissionAskedPref,
            "microphone_permission_asked" to microphonePermissionAskedPref,
            "notification_permission_asked" to notificationPermissionAskedPref,
            "local_network_permission_asked" to localNetworkPermissionAskedPref,
        )
        prefs.forEach { (name, pref) ->
            assertEquals("$name defaults to unasked", 0, pref.decode(emptyPreferences()))
            assertEquals("$name counts asks", 2, pref.roundTrip(2))
            assertEquals("$name keeps zero", 0, pref.roundTrip(0))
        }
    }

    @Test
    fun `the gate's disk twin reads stored truth while the shared flow still replays not-completed`() = runBlocking {
        val store = SettingsDataStore(
            RuntimeEnvironment.getApplication(),
            CoroutineScope(SupervisorJob() + parkedDispatcher()),
        )

        store.saveOnboardingCompleted(true)

        assertFalse(store.onboardingCompleted.value)
        assertTrue(store.onboardingCompletedFromDisk())
    }
}
