package com.raulshma.lenscast.streaming

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager

/**
 * The manifest-registered BOOT_COMPLETED receiver's enable switch — the one
 * writer of [BootCompletedReceiver]'s component state (issue #29). The
 * manifest declares it disabled; the Settings Applier flips it on only while
 * the resume-on-boot setting is on, so a default install never launches the
 * process (and its web interface) at boot.
 *
 * Deliberately explicit states, never
 * [PackageManager.COMPONENT_ENABLED_STATE_DEFAULT]: an earlier release
 * shipped the receiver manifest-enabled, so the gate must land DISABLED
 * outright when the setting is off rather than defer to whatever the
 * manifest says.
 *
 * [apply] is idempotent by read-back — a redundant write is a PackageManager
 * binder call plus a settings-diff broadcast, worth skipping when the state
 * already matches, but harmless to repeat.
 */
class BootReceiverGate(
    private val packageManager: PackageManager,
    private val componentName: ComponentName,
) {
    /**
     * True when the component resolves to enabled. Only the explicit state
     * is trusted: [PackageManager.COMPONENT_ENABLED_STATE_DEFAULT] defers to
     * the manifest, which declares this receiver disabled, so an untouched
     * (fresh-install) component reads off here — the applier lands the
     * explicit state the setting asks for.
     */
    fun isEnabled(): Boolean =
        packageManager.getComponentEnabledSetting(componentName) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED

    /** Lands the receiver's component state for the given setting value. */
    fun apply(enabled: Boolean) {
        val target = if (enabled) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        } else {
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        }
        if (packageManager.getComponentEnabledSetting(componentName) == target) return
        packageManager.setComponentEnabledSetting(componentName, target, PackageManager.DONT_KILL_APP)
    }

    companion object {
        /** Builds the gate for this app's own [BootCompletedReceiver]. */
        fun create(context: Context): BootReceiverGate =
            BootReceiverGate(
                context.packageManager,
                ComponentName(context, BootCompletedReceiver::class.java),
            )
    }
}
