package com.raulshma.lenscast.streaming

import android.content.ComponentName
import android.content.pm.PackageManager
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM pin over [BootReceiverGate]'s PackageManager conversation — the read-
 * back guard and the flags the Robolectric pass cannot count. The manifest
 * default and the state round trips are pinned by [BootReceiverGateTest];
 * this file owns the protocol: one read before any write, a write only when
 * the state differs, and always with DONT_KILL_APP.
 *
 * The component is matched loosely ([any]) on purpose: on a plain JVM the
 * android.jar [ComponentName] is a stub whose equality is unusable as a
 * mockk match key, so the STATE and FLAG arguments are what this file pins.
 */
class BootReceiverGateProtocolTest {

    private val packageManager: PackageManager = mockk()
    private val gateComponent = ComponentName("com.raulshma.lenscast", "BootCompletedReceiver")
    private val gate = BootReceiverGate(packageManager, gateComponent)

    private fun stubState(state: Int) {
        every { packageManager.getComponentEnabledSetting(any()) } returns state
        every { packageManager.setComponentEnabledSetting(any(), any(), any()) } just Runs
    }

    @Test
    fun `apply writes the enabled state with DONT_KILL_APP when the component differs`() {
        stubState(PackageManager.COMPONENT_ENABLED_STATE_DISABLED)

        gate.apply(enabled = true)

        verify(exactly = 1) {
            packageManager.setComponentEnabledSetting(
                any(),
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                PackageManager.DONT_KILL_APP,
            )
        }
    }

    @Test
    fun `apply writes the disabled state with DONT_KILL_APP when the component differs`() {
        stubState(PackageManager.COMPONENT_ENABLED_STATE_ENABLED)

        gate.apply(enabled = false)

        verify(exactly = 1) {
            packageManager.setComponentEnabledSetting(
                any(),
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP,
            )
        }
    }

    @Test
    fun `apply skips the write when the component state already matches`() {
        stubState(PackageManager.COMPONENT_ENABLED_STATE_ENABLED)

        gate.apply(enabled = true)

        verify(exactly = 0) { packageManager.setComponentEnabledSetting(any(), any(), any()) }
    }

    @Test
    fun `apply lands an explicit state when the component sits at the manifest default`() {
        // DEFAULT is not DISABLED: the gate never trusts what the manifest
        // happens to resolve to, so an off-apply writes the explicit state.
        stubState(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)

        gate.apply(enabled = false)

        verify(exactly = 1) {
            packageManager.setComponentEnabledSetting(
                any(),
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP,
            )
        }
    }

    @Test
    fun `the write always targets the gate's own component`() {
        stubState(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
        val written = slot<ComponentName>()

        gate.apply(enabled = true)

        verify(exactly = 1) { packageManager.setComponentEnabledSetting(capture(written), any(), any()) }
        // Identity by reference: on a plain JVM the android.jar ComponentName
        // is a stub with null fields, so the captured argument is compared
        // to the instance the gate was built with, not to its fields.
        assertSame(gateComponent, written.captured)
    }

    @Test
    fun `isEnabled reads only the explicit enabled state as on`() {
        // DEFAULT defers to the manifest, which declares the receiver
        // disabled — so an untouched fresh-install component is OFF.
        stubState(PackageManager.COMPONENT_ENABLED_STATE_DISABLED)
        assertFalse(gate.isEnabled())

        stubState(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
        assertFalse(gate.isEnabled())

        stubState(PackageManager.COMPONENT_ENABLED_STATE_ENABLED)
        assertTrue(gate.isEnabled())
    }
}
