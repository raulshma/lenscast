package com.raulshma.lenscast.onboarding

import android.Manifest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The setup checklist's pure verdicts: which items an environment owes, the
 * runtime-permission ladder over (granted, rationale, asked), the one row
 * action each verdict allows, and the Finish-setup card's predicate. The
 * probes are plain snapshots here — the Android reads live in
 * [AndroidSetupProbes] and feed the same fold.
 */
class SetupPolicyTest {

    private val today = SetupEnv(sdkInt = 34, targetSdk = 36)
    private val enforced = SetupEnv(sdkInt = 37, targetSdk = 37)
    private val preNotifications = SetupEnv(sdkInt = 32, targetSdk = 36)

    @Test
    fun `required is the camera, plus local network only where the platform enforces it`() {
        assertEquals(listOf(SetupAccess.CAMERA), SetupPolicy.required(today))
        assertEquals(
            listOf(SetupAccess.CAMERA, SetupAccess.LOCAL_NETWORK),
            SetupPolicy.required(enforced),
        )
    }

    @Test
    fun `optional carries notifications only from API 33`() {
        assertEquals(
            listOf(SetupAccess.NOTIFICATIONS, SetupAccess.MICROPHONE, SetupAccess.BATTERY_OPTIMIZATION),
            SetupPolicy.optional(today),
        )
        assertEquals(
            listOf(SetupAccess.MICROPHONE, SetupAccess.BATTERY_OPTIMIZATION),
            SetupPolicy.optional(preNotifications),
        )
    }

    @Test
    fun `each access maps to the runtime permission behind it`() {
        assertEquals(Manifest.permission.CAMERA, SetupAccess.CAMERA.runtimePermission)
        assertEquals(Manifest.permission.ACCESS_LOCAL_NETWORK, SetupAccess.LOCAL_NETWORK.runtimePermission)
        assertEquals(Manifest.permission.POST_NOTIFICATIONS, SetupAccess.NOTIFICATIONS.runtimePermission)
        assertEquals(Manifest.permission.RECORD_AUDIO, SetupAccess.MICROPHONE.runtimePermission)
        // A special access: the system's own exemption dialog, no runtime permission.
        assertNull(SetupAccess.BATTERY_OPTIMIZATION.runtimePermission)
    }

    @Test
    fun `the runtime ladder reads the grant, then the rationale, then the ask count`() {
        // A live grant outranks everything — an ask count never demotes it.
        assertEquals(SetupVerdict.GRANTED, SetupPolicy.runtimeVerdict(granted = true, rationaleShown = false, asksSinceLastGrant = 2))
        assertEquals(SetupVerdict.GRANTED, SetupPolicy.runtimeVerdict(granted = true, rationaleShown = true, asksSinceLastGrant = 2))
        assertEquals(SetupVerdict.DENIED, SetupPolicy.runtimeVerdict(granted = false, rationaleShown = true, asksSinceLastGrant = 2))
        // `rationale == false` is the same for "don't ask again", a dismissed
        // request and an expired one-time grant — only two asks without a
        // grant between them is the permanent signature; one ask still has
        // a dialog to show.
        assertEquals(SetupVerdict.PERMANENTLY_DENIED, SetupPolicy.runtimeVerdict(granted = false, rationaleShown = false, asksSinceLastGrant = 2))
        assertEquals(SetupVerdict.PERMANENTLY_DENIED, SetupPolicy.runtimeVerdict(granted = false, rationaleShown = false, asksSinceLastGrant = 5))
        assertEquals(SetupVerdict.NOT_ASKED, SetupPolicy.runtimeVerdict(granted = false, rationaleShown = false, asksSinceLastGrant = 1))
        assertEquals(SetupVerdict.NOT_ASKED, SetupPolicy.runtimeVerdict(granted = false, rationaleShown = false, asksSinceLastGrant = 0))
    }

    @Test
    fun `notifications held but switched off are DISABLED, and only Settings can fix them`() {
        val held = SetupProbeSnapshot(granted = setOf(SetupAccess.NOTIFICATIONS))
        assertEquals(
            SetupVerdict.DISABLED,
            SetupPolicy.verdict(SetupAccess.NOTIFICATIONS, today, held.copy(notificationsEnabled = false), SetupAskedFlags()),
        )
        assertEquals(SetupAction.OPEN_NOTIFICATION_SETTINGS, SetupPolicy.action(SetupVerdict.DISABLED))
        assertEquals(
            SetupVerdict.GRANTED,
            SetupPolicy.verdict(SetupAccess.NOTIFICATIONS, today, held.copy(notificationsEnabled = true), SetupAskedFlags()),
        )
    }

    @Test
    fun `notifications not held follow the runtime ladder`() {
        val asked = SetupAskedFlags(notifications = 2)
        val declinedOnce = SetupProbeSnapshot(rationaleShown = setOf(SetupAccess.NOTIFICATIONS))
        assertEquals(
            SetupVerdict.NOT_ASKED,
            SetupPolicy.verdict(SetupAccess.NOTIFICATIONS, today, SetupProbeSnapshot(), SetupAskedFlags()),
        )
        assertEquals(SetupVerdict.DENIED, SetupPolicy.verdict(SetupAccess.NOTIFICATIONS, today, declinedOnce, asked))
        assertEquals(
            SetupVerdict.PERMANENTLY_DENIED,
            SetupPolicy.verdict(SetupAccess.NOTIFICATIONS, today, SetupProbeSnapshot(), asked),
        )
        // One dismissed request (no rationale, single ask) is not permanent.
        assertEquals(
            SetupVerdict.NOT_ASKED,
            SetupPolicy.verdict(SetupAccess.NOTIFICATIONS, today, SetupProbeSnapshot(), SetupAskedFlags(notifications = 1)),
        )
    }

    @Test
    fun `the battery exemption has no denial ladder`() {
        // The system's dialog shows on every attempt: not exempt is simply
        // "not asked", whatever was asked or declined before.
        val asked = SetupAskedFlags(camera = 1, microphone = 1, notifications = 1, localNetwork = 1)
        val snapshot = SetupProbeSnapshot(rationaleShown = setOf(SetupAccess.BATTERY_OPTIMIZATION))
        assertEquals(SetupVerdict.NOT_ASKED, SetupPolicy.verdict(SetupAccess.BATTERY_OPTIMIZATION, today, snapshot, asked))
        val exempt = snapshot.copy(granted = setOf(SetupAccess.BATTERY_OPTIMIZATION))
        assertEquals(SetupVerdict.GRANTED, SetupPolicy.verdict(SetupAccess.BATTERY_OPTIMIZATION, today, exempt, asked))
    }

    @Test
    fun `items list the required accesses first, each flagged, and omit what the environment does not need`() {
        val items = SetupPolicy.items(today, SetupProbeSnapshot(), SetupAskedFlags())
        assertEquals(
            listOf(SetupAccess.CAMERA, SetupAccess.NOTIFICATIONS, SetupAccess.MICROPHONE, SetupAccess.BATTERY_OPTIMIZATION),
            items.map { it.access },
        )
        assertEquals(listOf(true, false, false, false), items.map { it.required })
        // Nothing granted: everything is pending.
        assertTrue(items.all { it.pending })

        val future = SetupPolicy.items(
            enforced,
            SetupProbeSnapshot(granted = setOf(SetupAccess.CAMERA, SetupAccess.LOCAL_NETWORK)),
            SetupAskedFlags(),
        )
        assertEquals(listOf(SetupAccess.CAMERA, SetupAccess.LOCAL_NETWORK), future.filter { it.required }.map { it.access })
        assertTrue(future.filter { it.required }.all { it.verdict == SetupVerdict.GRANTED })
        assertTrue(future.filterNot { it.required }.none { it.verdict == SetupVerdict.GRANTED })
    }

    @Test
    fun `an item derives its action and pending flag from its verdict`() {
        fun item(verdict: SetupVerdict) = SetupItemState(SetupAccess.CAMERA, required = true, verdict = verdict)

        val granted = item(SetupVerdict.GRANTED)
        assertEquals(SetupAction.NONE, granted.action)
        assertFalse(granted.pending)

        val declined = item(SetupVerdict.DENIED)
        assertEquals(SetupAction.TRY_AGAIN, declined.action)
        assertTrue(declined.pending)
    }

    @Test
    fun `every verdict maps to its one action`() {
        val expected = mapOf(
            SetupVerdict.GRANTED to SetupAction.NONE,
            SetupVerdict.NOT_ASKED to SetupAction.ALLOW,
            SetupVerdict.DENIED to SetupAction.TRY_AGAIN,
            SetupVerdict.PERMANENTLY_DENIED to SetupAction.OPEN_APP_SETTINGS,
            SetupVerdict.DISABLED to SetupAction.OPEN_NOTIFICATION_SETTINGS,
        )
        expected.forEach { (verdict, action) -> assertEquals(action, SetupPolicy.action(verdict)) }
    }

    @Test
    fun `the card shows while anything is pending and stays down once dismissed`() {
        val nothingGranted = SetupPolicy.items(today, SetupProbeSnapshot(), SetupAskedFlags())
        assertTrue(SetupPolicy.shouldShowCard(nothingGranted, dismissed = false))
        assertFalse(SetupPolicy.shouldShowCard(nothingGranted, dismissed = true))

        val allDone = nothingGranted.map { it.copy(verdict = SetupVerdict.GRANTED) }
        assertFalse(SetupPolicy.shouldShowCard(allDone, dismissed = false))

        // One declined optional step is enough to keep it up.
        val oneLeft = allDone.map {
            if (it.access == SetupAccess.MICROPHONE) it.copy(verdict = SetupVerdict.DENIED) else it
        }
        assertTrue(SetupPolicy.shouldShowCard(oneLeft, dismissed = false))
        assertEquals(listOf(SetupAccess.MICROPHONE), SetupPolicy.pending(oneLeft).map { it.access })
    }

    @Test
    fun `asked markers are per access and never set for the battery exemption`() {
        val asked = SetupAskedFlags(camera = 1, notifications = 2)
        assertEquals(1, asked[SetupAccess.CAMERA])
        assertEquals(0, asked[SetupAccess.MICROPHONE])
        assertEquals(2, asked[SetupAccess.NOTIFICATIONS])
        assertEquals(0, asked[SetupAccess.LOCAL_NETWORK])
        assertEquals(0, asked[SetupAccess.BATTERY_OPTIMIZATION])
    }

    @Test
    fun `readiness summarizes required, optional, and total completion`() {
        val noneGranted = SetupPolicy.items(today, SetupProbeSnapshot(), SetupAskedFlags())
        val initial = SetupPolicy.readiness(noneGranted)
        assertEquals(4, initial.total)
        assertEquals(0, initial.granted)
        assertEquals(1, initial.requiredPending)
        assertEquals(3, initial.optionalPending)
        assertFalse(initial.allRequiredGranted)
        assertFalse(initial.allGranted)
        assertEquals(0f, initial.progress, 0.001f)

        val cameraOnly = SetupPolicy.items(
            today,
            SetupProbeSnapshot(granted = setOf(SetupAccess.CAMERA)),
            SetupAskedFlags(),
        )
        val coreReady = SetupPolicy.readiness(cameraOnly)
        assertEquals(1, coreReady.granted)
        assertEquals(0, coreReady.requiredPending)
        assertEquals(3, coreReady.optionalPending)
        assertTrue(coreReady.allRequiredGranted)
        assertFalse(coreReady.allGranted)
        assertEquals(0.25f, coreReady.progress, 0.001f)

        val allGranted = noneGranted.map { it.copy(verdict = SetupVerdict.GRANTED) }
        val complete = SetupPolicy.readiness(allGranted)
        assertTrue(complete.allRequiredGranted)
        assertTrue(complete.allGranted)
        assertEquals(1f, complete.progress, 0.001f)
        assertEquals(1f, SetupPolicy.readiness(emptyList()).progress, 0.001f)
    }
}
