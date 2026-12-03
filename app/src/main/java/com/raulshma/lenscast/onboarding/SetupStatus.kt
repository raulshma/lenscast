package com.raulshma.lenscast.onboarding

import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.app.ActivityCompat
import com.raulshma.lenscast.camera.findActivity
import com.raulshma.lenscast.core.PowerManager
import com.raulshma.lenscast.data.SettingsDataStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * The live probe surface behind [SetupStatus]: what the platform says RIGHT
 * NOW about each access. An interface so the policy stays pure and the
 * Compose tests inject their own facts; the app binds [AndroidSetupProbes].
 */
interface SetupProbes {
    fun isGranted(access: SetupAccess): Boolean
    fun shouldShowRequestPermissionRationale(access: SetupAccess): Boolean
    fun areNotificationsEnabled(): Boolean
}

/**
 * The Android probes. The grant checks need only a context; the rationale
 * query needs the hosting Activity (resolved from that context unless
 * given, and reported as false without one — no host, no dialog to
 * explain). Every read is a fresh platform call: nothing is cached here,
 * because a grant can expire between two frames.
 */
class AndroidSetupProbes(
    private val context: Context,
    private val powerManager: PowerManager,
    private val activity: Activity? = context.findActivity(),
) : SetupProbes {

    override fun isGranted(access: SetupAccess): Boolean = when (access) {
        SetupAccess.BATTERY_OPTIMIZATION -> powerManager.isIgnoringBatteryOptimizations()
        else -> ContextCompat.checkSelfPermission(
            context,
            requireNotNull(access.runtimePermission),
        ) == PackageManager.PERMISSION_GRANTED
    }

    override fun shouldShowRequestPermissionRationale(access: SetupAccess): Boolean {
        val permission = access.runtimePermission ?: return false
        val activity = activity ?: return false
        return ActivityCompat.shouldShowRequestPermissionRationale(activity, permission)
    }

    override fun areNotificationsEnabled(): Boolean =
        NotificationManagerCompat.from(context).areNotificationsEnabled()
}

/**
 * The one live status behind every setup surface — the first-run guide, the
 * Setup & permissions screen, the Finish-setup card, the camera screen's
 * permission request. It is the checklist's single source of truth:
 * [items] is the pure [SetupPolicy] fold over the persisted ask counts
 * crossed with the latest [SetupProbeSnapshot], re-emitted whenever either
 * side moves.
 *
 * The snapshot is never seeded: [items] is null until the first
 * [refresh], so no surface can read a half-probed world (a rationale-less
 * snapshot would misread a one-time decline as a permanent denial).
 * MainActivity runs that first pass in onCreate, before any composition,
 * and again on every resume — the one refresh point that covers returns
 * from system Settings, one-time grants expiring and auto-reset.
 */
class SetupStatus(
    private val settingsDataStore: SettingsDataStore,
    val env: SetupEnv,
    private val scope: CoroutineScope,
) {
    private val snapshot = MutableStateFlow<SetupProbeSnapshot?>(null)

    // Hydrated from disk via [SettingsDataStore.setupStateFromDisk] — null
    // until DataStore's first disk read lands, so neither [items] nor
    // [cardVisible] ever exposes the shared flows' placeholder defaults
    // (0 asks / not dismissed).
    private val persisted = MutableStateFlow<SettingsDataStore.SetupPersistedState?>(null)

    private val hydrateWake = MutableSharedFlow<Unit>(
        replay = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    ).apply { tryEmit(Unit) }

    init {
        scope.launch {
            combine(
                settingsDataStore.cameraPermissionAsked,
                settingsDataStore.microphonePermissionAsked,
                settingsDataStore.notificationPermissionAsked,
                settingsDataStore.localNetworkPermissionAsked,
                settingsDataStore.setupCardDismissed,
            ) { _, _, _, _, _ -> }
                .collect { hydrateWake.tryEmit(Unit) }
        }
        scope.launch {
            hydrateWake.collectLatest { consultAndPublish() }
        }
    }

    /** The checklist in list order — null until both the first probe pass and disk hydration land. */
    val items: StateFlow<List<SetupItemState>?> = combine(
        snapshot,
        persisted,
    ) { probed, state ->
        if (probed == null || state == null) return@combine null
        SetupPolicy.items(
            env,
            probed,
            SetupAskedFlags(
                camera = state.cameraAsked,
                microphone = state.microphoneAsked,
                notifications = state.notificationsAsked,
                localNetwork = state.localNetworkAsked,
            ),
        )
    }.stateIn(scope, SharingStarted.Eagerly, null)

    val cardDismissed: StateFlow<Boolean> = persisted
        .map { it?.cardDismissed ?: false }
        .stateIn(scope, SharingStarted.Eagerly, false)

    /** The Finish-setup card's visibility: hydrated, something pending, and not dismissed. */
    val cardVisible: StateFlow<Boolean> = combine(items, persisted) { items, state ->
        items != null && state != null && SetupPolicy.shouldShowCard(items, state.cardDismissed)
    }.stateIn(scope, SharingStarted.Eagerly, false)

    /**
     * One probe pass; safe from any thread and idempotent to repeat. A probe
     * that finds a grant also clears that access's ask history (see
     * [markAsked]): a one-time grant expiring later, or a permission the
     * platform auto-resets, must not read as a double denial.
     *
     * The reset guard reads disk truth ([SettingsDataStore.cameraPermissionAskedNow]
     * and siblings) inside the launched coroutine — the shared flows can
     * still hold the default or a not-yet-propagated write when a resume
     * lands, and a guard on `.value` would silently skip resets (the same
     * stale-read race the atomic [markAsked] increment removed).
     */
    fun refresh(probes: SetupProbes) {
        val probed = probe(probes)
        snapshot.value = probed
        val granted = SetupAccess.entries.filter { it in probed.granted }
        if (granted.isNotEmpty()) {
            scope.launch {
                var cleared = false
                for (access in granted) {
                    if (askedCountNow(access) > 0) {
                        saveAskCount(access, 0)
                        cleared = true
                    }
                }
                if (cleared) hydrateWake.tryEmit(Unit)
            }
        }
    }

    /**
     * Records that the app asked for [access] — incremented when a request
     * is launched, never at a grant; [refresh] zeroes it whenever a probe
     * sees the grant. The count is what the verdict ladder reads: two asks
     * without a grant between them is the permanent-denial signature, one
     * dismissed request or an expired one-time grant is not. Callers follow
     * a request's result with [refresh].
     *
     * The increment is atomic in the store ([SettingsDataStore.incrementCameraPermissionAsked]
     * and siblings) — a read-modify-write over the shared flow's `.value`
     * would lose one of two overlapping asks and read as NOT_ASKED.
     */
    fun markAsked(access: SetupAccess) {
        scope.launch {
            incrementAskCount(access)
            hydrateWake.tryEmit(Unit)
        }
    }

    /** The Finish-setup card's "stop reminding me" — persisted, so the card never returns. */
    fun dismissCard() {
        scope.launch {
            settingsDataStore.saveSetupCardDismissed(true)
            hydrateWake.tryEmit(Unit)
        }
    }

    private suspend fun consultAndPublish() {
        while (true) {
            val state = try {
                settingsDataStore.setupStateFromDisk()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                delay(HYDRATION_RETRY_MILLIS)
                continue
            }
            persisted.value = state
            return
        }
    }

    private companion object {
        const val HYDRATION_RETRY_MILLIS = 100L
    }

    private fun probe(probes: SetupProbes): SetupProbeSnapshot = SetupProbeSnapshot(
        granted = SetupAccess.entries.filter { probes.isGranted(it) }.toSet(),
        rationaleShown = SetupAccess.entries.filter { probes.shouldShowRequestPermissionRationale(it) }.toSet(),
        notificationsEnabled = probes.areNotificationsEnabled(),
    )

    /** The persisted ask count for [access], read as disk truth; the battery exemption keeps none. */
    private suspend fun askedCountNow(access: SetupAccess): Int = when (access) {
        SetupAccess.CAMERA -> settingsDataStore.cameraPermissionAskedNow()
        SetupAccess.MICROPHONE -> settingsDataStore.microphonePermissionAskedNow()
        SetupAccess.NOTIFICATIONS -> settingsDataStore.notificationPermissionAskedNow()
        SetupAccess.LOCAL_NETWORK -> settingsDataStore.localNetworkPermissionAskedNow()
        SetupAccess.BATTERY_OPTIMIZATION -> 0
    }

    private suspend fun incrementAskCount(access: SetupAccess) {
        when (access) {
            SetupAccess.CAMERA -> settingsDataStore.incrementCameraPermissionAsked()
            SetupAccess.MICROPHONE -> settingsDataStore.incrementMicrophonePermissionAsked()
            SetupAccess.NOTIFICATIONS -> settingsDataStore.incrementNotificationPermissionAsked()
            SetupAccess.LOCAL_NETWORK -> settingsDataStore.incrementLocalNetworkPermissionAsked()
            SetupAccess.BATTERY_OPTIMIZATION -> Unit
        }
    }

    private suspend fun saveAskCount(access: SetupAccess, count: Int) {
        when (access) {
            SetupAccess.CAMERA -> settingsDataStore.saveCameraPermissionAsked(count)
            SetupAccess.MICROPHONE -> settingsDataStore.saveMicrophonePermissionAsked(count)
            SetupAccess.NOTIFICATIONS -> settingsDataStore.saveNotificationPermissionAsked(count)
            SetupAccess.LOCAL_NETWORK -> settingsDataStore.saveLocalNetworkPermissionAsked(count)
            SetupAccess.BATTERY_OPTIMIZATION -> Unit
        }
    }
}
