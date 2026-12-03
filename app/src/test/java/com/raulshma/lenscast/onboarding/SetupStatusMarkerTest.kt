package com.raulshma.lenscast.onboarding

import android.app.Application
import com.raulshma.lenscast.data.SettingsDataStore
import com.raulshma.lenscast.data.SettingPref
import com.raulshma.lenscast.data.cameraPermissionAskedPref
import com.raulshma.lenscast.data.localNetworkPermissionAskedPref
import com.raulshma.lenscast.data.microphonePermissionAskedPref
import com.raulshma.lenscast.data.notificationPermissionAskedPref
import com.raulshma.lenscast.data.parkedDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The ask-counter lifecycle behind the verdict ladder: [SetupStatus.markAsked]
 * increments and [SetupStatus.refresh]'s reset-on-grant zeroes, observed at
 * the disk seam ([SettingsDataStore.disk]) rather than through the shared
 * flows — the store's share-in scope is parked, so `.value` can never be the
 * answer, which is exactly the failure mode this pins: the old
 * read-`flow.value`-and-add-one markAsked lost one of two overlapping asks
 * (device-observed — two declines persisted one ask, and the ladder fell back
 * to NOT_ASKED). The increments now run atomically inside one `dataStore.edit`
 * pass, so back-to-back [SetupStatus.markAsked] calls must always land as
 * count 2. Real DataStore, real file; the verdicts those counts feed are pure
 * policy, already pinned in SetupPolicyTest.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = SetupStatusMarkerTest.PlainApplication::class)
class SetupStatusMarkerTest {

    class PlainApplication : Application()

    /** One fixed probe world for [SetupStatus.refresh]. */
    private class FixedProbes(
        private val granted: Set<SetupAccess>,
    ) : SetupProbes {
        override fun isGranted(access: SetupAccess) = access in granted
        override fun shouldShowRequestPermissionRationale(access: SetupAccess) = false
        override fun areNotificationsEnabled() = false
    }

    private lateinit var store: SettingsDataStore
    private lateinit var status: SetupStatus

    @Before
    fun setUp() = runBlocking {
        store = SettingsDataStore(
            RuntimeEnvironment.getApplication(),
            // Parked dispatcher (data/ParkedDispatcher.kt): the shared ask
            // flows hold their descriptor defaults for the whole test —
            // nothing under test may depend on them converging.
            CoroutineScope(SupervisorJob() + parkedDispatcher()),
        )
        // The DataStore file (a process-wide singleton under Robolectric)
        // carries whatever a sibling test wrote — every counter starts from
        // a known zero.
        store.saveCameraPermissionAsked(0)
        store.saveMicrophonePermissionAsked(0)
        store.saveNotificationPermissionAsked(0)
        store.saveLocalNetworkPermissionAsked(0)
        store.saveSetupCardDismissed(false)
        status = SetupStatus(
            store,
            SetupEnv(sdkInt = 34, targetSdk = 36),
            CoroutineScope(SupervisorJob() + Dispatchers.Default),
        )
    }

    @After
    fun tearDown() = runBlocking {
        // Same singleton, same hazard on the way out: leave no ask count
        // behind for the next test on this DataStore file to inherit.
        store.saveCameraPermissionAsked(0)
        store.saveMicrophonePermissionAsked(0)
        store.saveNotificationPermissionAsked(0)
        store.saveLocalNetworkPermissionAsked(0)
        store.saveSetupCardDismissed(false)
    }

    /** Waits for the launched marker to land in the file, then asserts it. */
    private suspend fun awaitCount(pref: SettingPref<Int>, expected: Int) {
        withTimeout(10_000) {
            while (store.disk(pref) != expected) delay(10)
        }
        assertEquals(expected, store.disk(pref))
    }

    @Test
    fun `two overlapping ask markers persist two increments`() = runBlocking {
        // No gap between the two launches — the exact interleaving that used
        // to read a stale share-in value and persist one ask for two.
        status.markAsked(SetupAccess.CAMERA)
        status.markAsked(SetupAccess.CAMERA)
        awaitCount(cameraPermissionAskedPref, 2)
        // A sibling counter the test never touched stays at its reset zero.
        assertEquals(0, store.disk(microphonePermissionAskedPref))
    }

    @Test
    fun `a probe that sees the grant zeroes the counter and an ungranted refresh leaves it`() = runBlocking {
        status.markAsked(SetupAccess.CAMERA)
        awaitCount(cameraPermissionAskedPref, 1)

        // Still ungranted: the pass records the probe world but never
        // touches the ask history.
        status.refresh(FixedProbes(granted = emptySet()))
        awaitCount(cameraPermissionAskedPref, 1)

        // The grant (a one-time grant, a Settings flip — anything a probe
        // can see) wipes the ask history, so a later expiry cannot read as
        // a double denial.
        status.refresh(FixedProbes(granted = setOf(SetupAccess.CAMERA)))
        awaitCount(cameraPermissionAskedPref, 0)
    }

    @Test
    fun `each access counts in its own slot`() = runBlocking {
        status.markAsked(SetupAccess.NOTIFICATIONS)
        status.markAsked(SetupAccess.NOTIFICATIONS)
        status.markAsked(SetupAccess.MICROPHONE)
        awaitCount(notificationPermissionAskedPref, 2)
        awaitCount(microphonePermissionAskedPref, 1)
        assertEquals(0, store.disk(cameraPermissionAskedPref))
        assertEquals(0, store.disk(localNetworkPermissionAskedPref))
    }

    @Test
    fun `cold start hydrates ask counts and card dismissal from disk while shared flows hold defaults`() = runBlocking {
        // Persist a permanent denial and a dismissed card, then build a fresh
        // SetupStatus against a store whose shared flows are parked at 0 / false.
        store.saveCameraPermissionAsked(2)
        store.saveSetupCardDismissed(true)
        awaitCount(cameraPermissionAskedPref, 2)
        withTimeout(10_000) {
            while (!store.setupStateFromDisk().cardDismissed) delay(10)
        }

        val cold = SetupStatus(
            store,
            SetupEnv(sdkInt = 34, targetSdk = 36),
            CoroutineScope(SupervisorJob() + Dispatchers.Default),
        )
        cold.refresh(FixedProbes(granted = emptySet()))

        val items = withTimeout(10_000) { cold.items.first { it != null } }!!
        assertEquals(
            SetupVerdict.PERMANENTLY_DENIED,
            items.first { it.access == SetupAccess.CAMERA }.verdict,
        )
        assertFalse(cold.cardVisible.value)
        assertEquals(true, cold.cardDismissed.value)
    }

    @Test
    fun `dismissCard hides cardVisible through disk hydration even with parked store collectors`() = runBlocking {
        status.refresh(FixedProbes(granted = emptySet()))
        withTimeout(10_000) { status.cardVisible.first { it } }

        status.dismissCard()

        withTimeout(10_000) { status.cardVisible.first { !it } }
        assertFalse(status.cardVisible.value)
    }
}
