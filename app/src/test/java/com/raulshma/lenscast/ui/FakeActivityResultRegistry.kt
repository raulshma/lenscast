package com.raulshma.lenscast.ui

import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.core.app.ActivityOptionsCompat

/**
 * A recording stand-in for the activity's [ActivityResultRegistry], for the
 * Compose tests that need a real `rememberLauncherForActivityResult` round
 * trip. A launch lands in [launched] instead of a system dialog, and the
 * test plays the dialog's answer back through [answerLast] — the registry's
 * own dispatch path, so the contract's parsing (`RequestPermission`'s
 * intent to Boolean) and the delivery thread stay the production ones.
 *
 * Host it inside the composition:
 * `CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner)`.
 */
class FakeActivityResultRegistry : ActivityResultRegistry() {

    /** Every permission a launcher launched, in launch order. */
    val launched = mutableListOf<String>()

    private var lastRequestCode: Int? = null

    /** What a `rememberLauncherForActivityResult` reads the registry off. */
    val owner: ActivityResultRegistryOwner = object : ActivityResultRegistryOwner {
        override val activityResultRegistry: ActivityResultRegistry
            get() = this@FakeActivityResultRegistry
    }

    @Suppress("UNCHECKED_CAST")
    override fun <I, O> onLaunch(
        requestCode: Int,
        contract: ActivityResultContract<I, O>,
        input: I,
        options: ActivityOptionsCompat?,
    ) {
        lastRequestCode = requestCode
        launched += input as String
    }

    /** The system dialog's answer to the latest launch. Fails if nothing was launched. */
    fun answerLast(granted: Boolean): Boolean =
        dispatchResult(checkNotNull(lastRequestCode) { "no launch to answer" }, granted)
}
