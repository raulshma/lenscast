package com.raulshma.lenscast.streaming

import android.app.Application
import android.content.ComponentName
import android.content.pm.PackageManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Robolectric pass over [BootReceiverGate] — the one writer of the
 * manifest-registered BOOT_COMPLETED receiver's component state (issue #29).
 *
 * Runs against the REAL merged manifest and a REAL [PackageManager] state
 * machine, which is the half of the fix no mock can prove: a manifest-enabled
 * receiver makes BOOT_COMPLETED launch the process, whose `Application.onCreate`
 * brings the web interface up with no opt-in. The manifest default (disabled)
 * is therefore pinned here as metadata, and the gate's two transitions are
 * pinned as round trips through the framework's own component-state store —
 * the same store Android consults before delivering BOOT_COMPLETED.
 *
 * **Not coverable here (device-only):** the OS-level effect — that a disabled
 * component really is skipped when the system resolves BOOT_COMPLETED
 * receivers (asserted here only as the component state Android reads, not as
 * a boot round trip).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class BootReceiverGateTest {

    private lateinit var context: android.content.Context
    private lateinit var packageManager: PackageManager
    private lateinit var gate: BootReceiverGate
    private lateinit var component: ComponentName

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        packageManager = context.packageManager
        gate = BootReceiverGate.create(context)
        component = ComponentName(context, BootCompletedReceiver::class.java)
    }

    // ── the manifest default: the fresh-install half of the fix ──

    @Test
    fun `manifest declares the boot receiver disabled so a fresh install never launches at boot`() {
        // DEFAULT resolves to whatever the manifest says; the manifest must
        // say disabled, or BOOT_COMPLETED launches this process on every
        // reboot and its onCreate brings the web interface up uninvited.
        // Pinned through the framework's own resolution: Android does not
        // resolve a disabled component at all, and Robolectric models that
        // as NameNotFoundException — so the lookup FAILING is the proof. A
        // metadata flag or a package listing would only describe it.
        assertEquals(
            PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
            packageManager.getComponentEnabledSetting(component),
        )
        assertTrue(
            "BootCompletedReceiver must be manifest-disabled (issue #29)",
            receiverUnresolvable(),
        )
        assertFalse(gate.isEnabled())
    }

    @Test
    fun `applying the setting on enables the receiver without killing the app`() {
        gate.apply(enabled = true)

        assertTrue(gate.isEnabled())
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_ENABLED, packageManager.getComponentEnabledSetting(component))
        // Deliberately NOT asserted here: that the component resolves again
        // once enabled. Robolectric's shadow tracks the override state but
        // does not fold an explicit ENABLED back over a manifest-disabled
        // component when resolving, so getReceiverInfo would still report
        // disabled — a shadow limitation, not the gate's behaviour.
    }

    // ── idempotence: repeated applies keep the state correct ──

    @Test
    fun `repeated applies leave the component in the setting's state`() {
        gate.apply(enabled = true)
        gate.apply(enabled = true)
        assertTrue(gate.isEnabled())

        gate.apply(enabled = false)
        gate.apply(enabled = false)
        assertFalse(gate.isEnabled())
    }

    @Test
    fun `off lands an explicit DISABLED state, never the manifest default`() {
        // An earlier release shipped this receiver manifest-enabled, so an
        // upgraded user with the setting off must land DISABLED outright —
        // DEFAULT would defer to that stale enabled state.
        gate.apply(enabled = false)

        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_DISABLED, packageManager.getComponentEnabledSetting(component))
    }

    // ── upgrade path: an enabled component left by an earlier release ──

    @Test
    fun `setting off retires a receiver an earlier release left enabled`() {
        packageManager.setComponentEnabledSetting(
            component,
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
            PackageManager.DONT_KILL_APP,
        )

        gate.apply(enabled = false)

        assertFalse(gate.isEnabled())
    }

    @Test
    fun `applying the setting off makes the receiver unresolvable again`() {
        gate.apply(enabled = true)

        gate.apply(enabled = false)

        assertFalse(gate.isEnabled())
        assertTrue(receiverUnresolvable())
    }

    // ── helpers ──

    /**
     * The framework's own view of "disabled": Android does not resolve a
     * disabled component, and Robolectric models that as
     * NameNotFoundException — so the lookup FAILING is the proof.
     */
    private fun receiverUnresolvable() = runCatching { packageManager.getReceiverInfo(component, 0) }
        .exceptionOrNull() is PackageManager.NameNotFoundException
}
