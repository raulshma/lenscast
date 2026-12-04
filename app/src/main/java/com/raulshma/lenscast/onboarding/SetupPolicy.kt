package com.raulshma.lenscast.onboarding

import android.Manifest
import com.raulshma.lenscast.camera.model.NotificationPermissionPolicy
import com.raulshma.lenscast.core.MicAccess

/** One line of the setup checklist: a runtime permission or a special access. */
enum class SetupAccess {
    CAMERA, LOCAL_NETWORK, NOTIFICATIONS, MICROPHONE, BATTERY_OPTIMIZATION;

    /** The runtime permission behind the access — null for a special access (the battery exemption). */
    val runtimePermission: String?
        get() = when (this) {
            CAMERA -> Manifest.permission.CAMERA
            LOCAL_NETWORK -> LocalNetworkPermission.PERMISSION
            NOTIFICATIONS -> NotificationPermissionPolicy.PERMISSION
            MICROPHONE -> MicAccess.PERMISSION
            BATTERY_OPTIMIZATION -> null
        }
}

/**
 * Where an item stands. Every value is re-derived on each probe pass — a
 * grant expires, Settings revokes, the notification toggle flips — so none
 * of them is ever stored.
 */
enum class SetupVerdict {
    /** The probe holds. */
    GRANTED,
    /** Not granted and never asked: the system dialog still shows. */
    NOT_ASKED,
    /** Asked once and declined; the dialog still shows on a retry. */
    DENIED,
    /** Asked and declined for good — the platform won't show the dialog; only Settings can grant. */
    PERMANENTLY_DENIED,
    /** The runtime permission is held but the feature is switched off in the system (notifications). */
    DISABLED,
}

/** What a row's single action does. */
enum class SetupAction { NONE, ALLOW, TRY_AGAIN, OPEN_APP_SETTINGS, OPEN_NOTIFICATION_SETTINGS }

data class SetupItemState(
    val access: SetupAccess,
    val required: Boolean,
    val verdict: SetupVerdict,
) {
    val action: SetupAction get() = SetupPolicy.action(verdict)
    val pending: Boolean get() = SetupPolicy.isPending(verdict)
}

/** Aggregated readiness counts derived from the current [SetupItemState] list. */
data class SetupReadiness(
    val total: Int,
    val granted: Int,
    val requiredTotal: Int,
    val requiredGranted: Int,
    val optionalTotal: Int,
    val optionalGranted: Int,
) {
    val pending: Int get() = total - granted
    val requiredPending: Int get() = requiredTotal - requiredGranted
    val optionalPending: Int get() = optionalTotal - optionalGranted
    val allRequiredGranted: Boolean get() = requiredPending == 0
    val allGranted: Boolean get() = pending == 0
    val progress: Float get() = if (total == 0) 1f else granted.toFloat() / total.toFloat()
}

/** The platform facts the item lists depend on. */
data class SetupEnv(val sdkInt: Int, val targetSdk: Int) {
    val localNetworkRequired: Boolean
        get() = LocalNetworkPermission.isRequired(sdkInt, targetSdk)
}

/**
 * One probe pass — everything the platform can change under the app, read
 * fresh on every resume. An access in [granted] holds; nothing stored takes
 * part in a verdict.
 */
data class SetupProbeSnapshot(
    val granted: Set<SetupAccess> = emptySet(),
    val rationaleShown: Set<SetupAccess> = emptySet(),
    val notificationsEnabled: Boolean = true,
)

/**
 * The asks-since-the-last-grant markers — the one fact the platform cannot
 * answer for us. A count, not a flag, because "not granted, no rationale"
 * has three causes: a real permanent denial (the user declined every ask
 * the platform granted) and two states where the dialog still shows — a
 * one-time grant that expired and a request dismissed without choosing.
 * Only a count of two or more tells the first from the others; the count
 * resets whenever a probe sees a grant, so a grant — "while using the app"
 * or a one-time one — clears the history it left behind.
 */
data class SetupAskedFlags(
    val camera: Int = 0,
    val microphone: Int = 0,
    val notifications: Int = 0,
    val localNetwork: Int = 0,
) {
    operator fun get(access: SetupAccess): Int = when (access) {
        SetupAccess.CAMERA -> camera
        SetupAccess.MICROPHONE -> microphone
        SetupAccess.NOTIFICATIONS -> notifications
        SetupAccess.LOCAL_NETWORK -> localNetwork
        SetupAccess.BATTERY_OPTIMIZATION -> 0
    }
}

/**
 * The pure setup-checklist verdicts: which items exist for an environment,
 * the runtime-permission ladder over (granted, rationale, asked), the row
 * action each verdict maps to, and the Finish-setup card's predicate. No
 * Android calls — the probes feed [SetupProbeSnapshot] in, and every branch
 * is JVM-testable. User-facing prose lives in the screens' string resources.
 */
object SetupPolicy {

    /** The items the app cannot do its job without. */
    fun required(env: SetupEnv): List<SetupAccess> = buildList {
        add(SetupAccess.CAMERA)
        if (env.localNetworkRequired) add(SetupAccess.LOCAL_NETWORK)
    }

    /** The items that unlock features the user can live without. */
    fun optional(env: SetupEnv): List<SetupAccess> = buildList {
        if (NotificationPermissionPolicy.isRequired(env.sdkInt)) add(SetupAccess.NOTIFICATIONS)
        add(SetupAccess.MICROPHONE)
        add(SetupAccess.BATTERY_OPTIMIZATION)
    }

    /**
     * The runtime-permission ladder. The platform reports the same
     * `shouldShowRequestPermissionRationale == false` for "never asked",
     * "don't ask again", an expired one-time grant and a dismissed request —
     * the ask count is what tells them apart: a permanent denial is two
     * asks without a grant between them (the user declined everything the
     * platform offered), while anything less still has a dialog to show.
     */
    fun runtimeVerdict(granted: Boolean, rationaleShown: Boolean, asksSinceLastGrant: Int): SetupVerdict = when {
        granted -> SetupVerdict.GRANTED
        rationaleShown -> SetupVerdict.DENIED
        asksSinceLastGrant >= 2 -> SetupVerdict.PERMANENTLY_DENIED
        else -> SetupVerdict.NOT_ASKED
    }

    fun verdict(
        access: SetupAccess,
        env: SetupEnv,
        snapshot: SetupProbeSnapshot,
        asked: SetupAskedFlags,
    ): SetupVerdict = when (access) {
        SetupAccess.NOTIFICATIONS -> {
            if (access !in snapshot.granted) {
                runtimeVerdict(false, access in snapshot.rationaleShown, asked[access])
            } else if (snapshot.notificationsEnabled) {
                SetupVerdict.GRANTED
            } else {
                // Permission held, notifications switched off for the app:
                // the runtime dialog can't fix that — only Settings can.
                SetupVerdict.DISABLED
            }
        }
        SetupAccess.BATTERY_OPTIMIZATION ->
            // A special access, not a runtime permission: the system's
            // exemption dialog shows on every attempt — no permanent denial.
            if (access in snapshot.granted) SetupVerdict.GRANTED else SetupVerdict.NOT_ASKED
        else -> runtimeVerdict(access in snapshot.granted, access in snapshot.rationaleShown, asked[access])
    }

    /**
     * The checklist for [env] in list order: the required items, then the
     * optional ones. An item the environment doesn't need (notifications
     * below API 33, local network below the enforcement gate) is omitted,
     * not carried as a dead row.
     */
    fun items(env: SetupEnv, snapshot: SetupProbeSnapshot, asked: SetupAskedFlags): List<SetupItemState> =
        required(env).map { SetupItemState(it, required = true, verdict = verdict(it, env, snapshot, asked)) } +
            optional(env).map { SetupItemState(it, required = false, verdict = verdict(it, env, snapshot, asked)) }

    fun action(verdict: SetupVerdict): SetupAction = when (verdict) {
        SetupVerdict.GRANTED -> SetupAction.NONE
        SetupVerdict.NOT_ASKED -> SetupAction.ALLOW
        SetupVerdict.DENIED -> SetupAction.TRY_AGAIN
        SetupVerdict.PERMANENTLY_DENIED -> SetupAction.OPEN_APP_SETTINGS
        SetupVerdict.DISABLED -> SetupAction.OPEN_NOTIFICATION_SETTINGS
    }

    /** Pending = needs the user: anything short of a live grant. */
    fun isPending(verdict: SetupVerdict): Boolean = verdict != SetupVerdict.GRANTED

    fun pending(items: List<SetupItemState>): List<SetupItemState> = items.filter { it.pending }

    /** Summarizes overall, required, and optional completion across [items]. */
    fun readiness(items: List<SetupItemState>): SetupReadiness {
        val required = items.filter { it.required }
        val optional = items.filterNot { it.required }
        val requiredGranted = required.count { !it.pending }
        val optionalGranted = optional.count { !it.pending }
        return SetupReadiness(
            total = items.size,
            granted = requiredGranted + optionalGranted,
            requiredTotal = required.size,
            requiredGranted = requiredGranted,
            optionalTotal = optional.size,
            optionalGranted = optionalGranted,
        )
    }

    /** The card shows while something is pending and the user hasn't dismissed it — dismissal is final. */
    fun shouldShowCard(items: List<SetupItemState>, dismissed: Boolean): Boolean =
        !dismissed && items.any { it.pending }
}
