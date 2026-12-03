package com.raulshma.lenscast.onboarding

import android.app.Application
import com.raulshma.lenscast.data.SettingsDataStore
import com.raulshma.lenscast.data.parkedDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The first-run decision, against a real DataStore whose shared flows are
 * parked at their defaults (the default-first race, held open the way
 * [com.raulshma.lenscast.data.SettingsDataStoreDiskReadTest] holds it): the
 * gate must answer off the DISK twin, so an install that completed the guide
 * in an earlier process skips it even while the flow still replays "not
 * completed".
 *
 * Seeded, never a fresh file: the `preferencesDataStore` delegate keeps ONE
 * DataStore in a static, and a Robolectric sandbox keeps its statics across
 * test methods — a second `SettingsDataStore` built in this sandbox is the
 * first one's memory, not a new install. So every test writes its starting
 * point through the store's own saver ([setUp] pins "not completed");
 * absence is the descriptor's to pin, in [OnboardingPrefTest].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = OnboardingGateTest.PlainApplication::class)
class OnboardingGateTest {

    class PlainApplication : Application()

    private lateinit var store: SettingsDataStore

    /** A scope whose launched blocks run: the gate's decision must land in the test's time. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @Before
    fun setUp() {
        store = SettingsDataStore(
            RuntimeEnvironment.getApplication(),
            CoroutineScope(SupervisorJob() + parkedDispatcher()),
        )
        runBlocking { store.saveOnboardingCompleted(false) }
    }

    private suspend fun OnboardingGate.awaitDecision(): Boolean =
        withTimeout(10_000) { requireNotNull(pending.first { it != null }) }

    /** The savers edit the file off the test thread: wait for the disk, never assume. */
    private suspend fun awaitDisk(read: suspend () -> Boolean) {
        withTimeout(10_000) { while (!read()) delay(20) }
    }

    @Test
    fun `a fresh install that never completed is owed the guide`() = runBlocking {
        val gate = OnboardingGate(store, isNewInstall = { true }, scope = scope)

        assertTrue(gate.awaitDecision())
        // Owed is not done: the gate persisted nothing.
        assertFalse(store.onboardingCompletedFromDisk())
    }

    @Test
    fun `a completed install skips the guide off the disk, while the shared flow still replays its default`() = runBlocking {
        store.saveOnboardingCompleted(true)
        awaitDisk { store.onboardingCompletedFromDisk() }
        assertFalse(store.onboardingCompleted.value) // the parked collectors never converge

        var consultedInstallAge = false
        val gate = OnboardingGate(store, isNewInstall = { consultedInstallAge = true; true }, scope = scope)

        assertFalse(gate.awaitDecision())
        assertFalse(consultedInstallAge)
    }

    @Test
    fun `an upgrade owes nothing and is marked complete on the spot`() = runBlocking {
        val gate = OnboardingGate(store, isNewInstall = { false }, scope = scope)

        assertFalse(gate.awaitDecision())
        awaitDisk { store.onboardingCompletedFromDisk() }
    }

    @Test
    fun `the decision is null until the disk read lands`() {
        // The gate's own coroutine parked: the read never lands, and the
        // surface stays undecided — the UI holds its frame rather than
        // flashing either the guide or the app.
        val parked = OnboardingGate(
            store,
            isNewInstall = { true },
            scope = CoroutineScope(SupervisorJob() + parkedDispatcher()),
        )

        assertNull(parked.pending.value)
    }

    @Test
    fun `complete flips the surface at once and persists across processes`() = runBlocking {
        val gate = OnboardingGate(store, isNewInstall = { true }, scope = scope)
        assertTrue(gate.awaitDecision())

        gate.complete()

        // False, not null: the surface must not fall back to "still deciding".
        assertEquals(false, gate.pending.value)
        awaitDisk { store.onboardingCompletedFromDisk() }
    }

    @Test
    fun `the guide is due exactly when it was never completed and the install is fresh`() {
        assertTrue(OnboardingGate.decide(completed = false, freshInstall = true))
        assertFalse(OnboardingGate.decide(completed = true, freshInstall = true))
        assertFalse(OnboardingGate.decide(completed = false, freshInstall = false))
        assertFalse(OnboardingGate.decide(completed = true, freshInstall = false))
    }

    @Test
    fun `a fresh install is one not updated beyond the window after its first install`() {
        val installed = 1_700_000_000_000L
        assertTrue(OnboardingGate.isFreshInstall(installed, installed))
        // A same-session auto-update still counts as the fresh install it landed on.
        assertTrue(OnboardingGate.isFreshInstall(installed, installed + OnboardingGate.FRESH_INSTALL_WINDOW_MS))
        assertFalse(OnboardingGate.isFreshInstall(installed, installed + OnboardingGate.FRESH_INSTALL_WINDOW_MS + 1))
    }
}
