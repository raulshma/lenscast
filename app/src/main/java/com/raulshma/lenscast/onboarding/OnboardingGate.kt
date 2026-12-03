package com.raulshma.lenscast.onboarding

import com.raulshma.lenscast.data.SettingsDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * The first-run gate: does this launch owe the user the onboarding guide?
 * [pending] is null while the decision is in flight (the UI holds its
 * frame), true while the guide should show, false once the app is the
 * surface. Exactly one decision per process, made off the DISK twin
 * [SettingsDataStore.onboardingCompletedFromDisk] — never the shared
 * flow, whose default-first replay would show the guide to every upgrade
 * for the length of the race (CONTEXT "Store Hydration").
 *
 * New installs only: an install that has been updated since first install
 * is an upgrade, owes nothing, and is marked complete on the spot so the
 * decision never runs for it again. The fresh-install reading fails OPEN
 * (the guide is skippable; a wrongly-skipped guide is not).
 */
class OnboardingGate(
    private val settingsDataStore: SettingsDataStore,
    private val isNewInstall: () -> Boolean,
    private val scope: CoroutineScope,
) {
    private val _pending = MutableStateFlow<Boolean?>(null)

    /** null = deciding, true = the guide is due, false = the app is the surface. */
    val pending: StateFlow<Boolean?> = _pending.asStateFlow()

    init {
        scope.launch {
            if (settingsDataStore.onboardingCompletedFromDisk()) {
                _pending.value = false
                return@launch
            }
            if (isNewInstall()) {
                _pending.value = true
            } else {
                // An upgrade owes nothing — and never will.
                settingsDataStore.saveOnboardingCompleted(true)
                _pending.value = false
            }
        }
    }

    /** The guide finished or was skipped: the app is the surface from now on, across processes. */
    fun complete() {
        _pending.value = false
        scope.launch { settingsDataStore.saveOnboardingCompleted(true) }
    }

    companion object {
        /**
         * How close an update may follow the first install and still count
         * as the same install session: a store build's auto-update can land
         * minutes into a fresh install, and that user is still new.
         */
        const val FRESH_INSTALL_WINDOW_MS = 10L * 60 * 1000

        /** The first-run decision: the guide is due exactly when it was never completed and the install is fresh. */
        fun decide(completed: Boolean, freshInstall: Boolean): Boolean = !completed && freshInstall

        /**
         * The fresh-install reading: PackageInfo stamps firstInstallTime at
         * the original install and lastUpdateTime at the most recent one. A
         * fresh install carries the two within [FRESH_INSTALL_WINDOW_MS] of
         * each other; an update pushes lastUpdateTime away from it.
         */
        fun isFreshInstall(firstInstallTime: Long, lastUpdateTime: Long): Boolean =
            lastUpdateTime - firstInstallTime <= FRESH_INSTALL_WINDOW_MS
    }
}
