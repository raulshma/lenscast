package com.raulshma.lenscast.camera.model

import android.Manifest
import android.os.Build

/**
 * The POST_NOTIFICATIONS facts the setup checklist rides: the permission's
 * name and the API level it exists from. Below [REQUIRED_API_LEVEL]
 * notifications are implicitly granted and no ask exists, so onboarding's
 * SetupPolicy omits the item; from it on, the item's verdict (not set up /
 * declined / blocked / switched off) is a live probe there. No ask-once
 * budget lives here any more — the checklist asks on the user's tap.
 */
object NotificationPermissionPolicy {

    /** The permission the checklist's notifications item asks for. */
    const val PERMISSION = Manifest.permission.POST_NOTIFICATIONS

    /** First API level with a runtime POST_NOTIFICATIONS permission (Android 13). */
    const val REQUIRED_API_LEVEL = Build.VERSION_CODES.TIRAMISU

    /**
     * Whether [PERMISSION] is a runtime permission at [apiLevel]: below
     * [REQUIRED_API_LEVEL] notifications are implicitly granted and no ask
     * exists.
     */
    fun isRequired(apiLevel: Int): Boolean = apiLevel >= REQUIRED_API_LEVEL
}
