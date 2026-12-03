package com.raulshma.lenscast.onboarding

import android.Manifest

/**
 * Android 17's local-network gate (ACCESS_LOCAL_NETWORK, API 37): every LAN
 * connection — the web dashboard's incoming TCP included — needs the runtime
 * permission once an app targets API 37. Enforcement sits deep in the
 * networking stack, so a denial surfaces as a TCP timeout rather than an
 * error. A legacy target (below 37) gets an implicit grant and must not
 * request it; [isRequired] is that gate, read off BOTH the device's API
 * level and this app's target. The manifest declares the permission today
 * so the targetSdk bump cannot silently strand the LAN dashboard — until
 * then every checklist item keyed on it is omitted.
 */
object LocalNetworkPermission {

    // A String constant, inlined at compile time: naming it is safe on every
    // API level, and [isRequired] is what keeps it from ever being requested
    // below the enforced one.
    @Suppress("InlinedApi")
    const val PERMISSION = Manifest.permission.ACCESS_LOCAL_NETWORK

    /** First API level where the platform enforces the permission. */
    const val ENFORCED_API_LEVEL = 37

    fun isRequired(sdkInt: Int, targetSdk: Int): Boolean =
        sdkInt >= ENFORCED_API_LEVEL && targetSdk >= ENFORCED_API_LEVEL
}
