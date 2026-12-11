package com.raulshma.lenscast.streaming.web

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.BatteryManager
import com.raulshma.lenscast.camera.model.CameraErrorPolicy
import com.raulshma.lenscast.camera.model.CameraResetResult
import com.raulshma.lenscast.core.AppJson
import com.raulshma.lenscast.core.SoftRestartLadder
import com.raulshma.lenscast.data.CaptureHistoryStore
import com.raulshma.lenscast.streaming.model.CrashRelaunchTelemetryDto
import com.raulshma.lenscast.streaming.model.HeartbeatTelemetryDto
import com.raulshma.lenscast.streaming.model.SystemInfoResponseDto
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config

/**
 * Wave 4's GET /api/system extensions and the new write:
 *
 *  - the deferred item-7 telemetry (blueprint P0 item 7's crash/heartbeat
 *    half): `crashRelaunch` and `heartbeat` ride the snapshot when wired and
 *    stay OFF the wire when the seams are unwired (the torchStrengthMaxLevel
 *    precedent) — nulls are omitted, so the legacy consumers see no change;
 *  - the GET snapshot's battery/storage/exact-alarm/torch fields, decoded
 *    field by field with mutually distinct seam values so a source swap or
 *    a deleted field cannot pass on shadow-degraded zeros/nulls;
 *  - POST /api/system/reset-camera (P1 item 10): the bounded camera rebind
 *    lever, fully typed — REBIND on a landed rebind, and every
 *    policy-driven non-rebind answer (REBOOT_REQUIRED, WAIT_CAMERA_ADDED,
 *    CAMERAX_HANDLES, a denied bind) surfaced with its machine-readable
 *    reason instead of a bare 200.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = SystemWebHandlerSystemTelemetryTest.PlainApplication::class)
class SystemWebHandlerSystemTelemetryTest {

    class PlainApplication : Application()

    private val systemAdapter = AppJson.moshi.adapter(SystemInfoResponseDto::class.java)

    /** The PowerManager facts get() reads, stubbed concretely (the battery flow must carry real Ints). */
    private val powerManager: com.raulshma.lenscast.core.PowerManager =
        mockk<com.raulshma.lenscast.core.PowerManager>().also { pm ->
            every { pm.batteryLevel } returns MutableStateFlow(50)
            every { pm.isChargingNow() } returns false
            every { pm.isIgnoringBatteryOptimizations() } returns true
            every { pm.isDeviceInDozeMode() } returns false
        }

    /** The capture-history facts storageInfo() reads — distinct from the volume stats, so a field swap cannot hide. */
    private val captureHistoryStore: CaptureHistoryStore = mockk<CaptureHistoryStore> {
        every { totalBytes() } returns 111_000L
        every { quotaBytes() } returns 777_000_000L
    }

    private fun handler(
        crashRelaunch: () -> CrashRelaunchTelemetryDto? = { null },
        heartbeat: () -> HeartbeatTelemetryDto? = { null },
        resetLever: suspend () -> CameraResetResult = {
            CameraResetResult(CameraErrorPolicy.Verdict.REBIND, bound = true)
        },
        canScheduleExactAlarms: () -> Boolean? = { false },
        torchStrengthMaxLevel: () -> Int? = { 3 },
        batteryIntentProvider: () -> Intent? = { null },
        batteryPropertyProvider: (Int) -> Int? = { null },
        statFsProvider: (String) -> SystemWebHandler.VolumeStats = {
            SystemWebHandler.VolumeStats(availableBytes = 0L, totalBytes = 0L)
        },
    ) = SystemWebHandler(
        // The plain Robolectric application: the hardware reads get() still
        // does through the context (filesDir, package info) degrade through
        // runCatching as before, while the battery/storage facts ride the
        // seams above so the snapshot values are pinned, not shadow-degraded.
        // The battery flow is stubbed concretely — a relaxed StateFlow's
        // value would not be an Int.
        context = RuntimeEnvironment.getApplication(),
        powerManager = powerManager,
        captureHistoryStore = captureHistoryStore,
        canScheduleExactAlarms = canScheduleExactAlarms,
        torchStrengthMaxLevel = torchStrengthMaxLevel,
        batteryIntentProvider = batteryIntentProvider,
        batteryPropertyProvider = batteryPropertyProvider,
        statFsProvider = statFsProvider,
        crashRelaunchTelemetry = crashRelaunch,
        heartbeatTelemetry = heartbeat,
        resetCameraLever = resetLever,
    )

    private fun decode(body: String): SystemInfoResponseDto {
        val dto = systemAdapter.fromJson(body)
        assertNotNull(dto)
        return dto!!
    }

    /** A real sticky battery intent (Robolectric android-all) carrying every extra batteryDetail() reads. */
    private fun stickyBatteryIntent(): Intent = Intent(Intent.ACTION_BATTERY_CHANGED)
        .putExtra(BatteryManager.EXTRA_TEMPERATURE, 331)
        .putExtra(BatteryManager.EXTRA_VOLTAGE, 4123)
        .putExtra(BatteryManager.EXTRA_HEALTH, BatteryManager.BATTERY_HEALTH_GOOD)

    // ── the deferred item-7 telemetry ──

    @Test
    fun `unwired telemetry seams keep the fields off the wire`() {
        // The torchStrengthMaxLevel precedent: an absent fact is omitted, so
        // legacy consumers and the contract fixture see no new keys.
        val body = handler().get()
        assertEquals(false, body.contains("crashRelaunch"))
        assertEquals(false, body.contains("heartbeat"))
    }

    @Test
    fun `wired telemetry seams carry the crash guard and heartbeat state`() {
        val body = handler(
            crashRelaunch = { CrashRelaunchTelemetryDto(crashCount = 2, state = "BACKOFF") },
            heartbeat = { HeartbeatTelemetryDto(armed = true, misses = 1, tier = "SOFT") },
        ).get()
        assertEquals(true, body.contains(""""crashRelaunch":{"crashCount":2,"state":"BACKOFF"}"""))
        assertEquals(true, body.contains(""""heartbeat":{"armed":true,"misses":1,"tier":"SOFT"}"""))
    }

    @Test
    fun `a heartbeat without a verdict omits the tier`() {
        val body = handler(heartbeat = { HeartbeatTelemetryDto(armed = true, misses = 0) }).get()
        assertEquals(true, body.contains(""""heartbeat":{"armed":true,"misses":0}"""))
    }

    @Test
    fun `the crash state wire name follows the policy ladder`() {
        assertEquals("ARM", SystemWebHandler.crashRelaunchStateName(0))
        assertEquals("ARM", SystemWebHandler.crashRelaunchStateName(1))
        assertEquals("BACKOFF", SystemWebHandler.crashRelaunchStateName(2))
        assertEquals("BACKOFF", SystemWebHandler.crashRelaunchStateName(3))
        assertEquals("GIVE_UP", SystemWebHandler.crashRelaunchStateName(4))
    }

    // ── GET /api/system snapshot pins ──

    @Test
    fun `snapshot carries every battery and storage field with distinct values`() {
        val dto = decode(
            handler(
                batteryIntentProvider = { stickyBatteryIntent() },
                batteryPropertyProvider = { property ->
                    when (property) {
                        // 2_501_781 µAh reads back as 2_501 mAh: pins the /1_000 conversion.
                        BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER -> 2_501_781
                        BatteryManager.BATTERY_PROPERTY_CURRENT_NOW -> -123_456
                        // The cycle-count property id is hidden from the public SDK jar (API 34+).
                        5 -> 187
                        else -> null
                    }
                },
                statFsProvider = {
                    SystemWebHandler.VolumeStats(availableBytes = 250_000L, totalBytes = 1_000_000L)
                },
            ).get(),
        )

        // Every batteryDetail field, field by field: temp (331) and voltage
        // (4123) are far apart, so a source swap cannot pass; the health name
        // proves the GOOD extra (not a temp/voltage value) drove the mapping.
        assertEquals(50, dto.battery.level)
        assertEquals(false, dto.battery.isCharging)
        assertEquals(331, dto.battery.temperatureTenthsC)
        assertEquals(4123, dto.battery.voltageMillivolts)
        assertEquals("good", dto.battery.health)
        assertEquals(2501, dto.battery.batteryChargeCounterMah)
        assertEquals(-123_456, dto.battery.batteryCurrentMicroAmps)
        assertEquals(187, dto.battery.batteryCycleCount)

        // Every storageInfo field, all four values mutually distinct (free != total).
        assertEquals(111_000L, dto.storage.usedBytes)
        assertEquals(777_000_000L, dto.storage.quotaBytes)
        assertEquals(250_000L, dto.storage.freeBytes)
        assertEquals(1_000_000L, dto.storage.totalBytes)

        // The existing seams ride the snapshot present and non-null: the
        // helper's exact-alarm refusal (false — not the DTO's default-null
        // omission) and the distinct torch ceiling of 3.
        assertNotNull(dto.canScheduleExactAlarms)
        assertEquals(false, dto.canScheduleExactAlarms)
        assertEquals(3, dto.torchStrengthMaxLevel)

        // The battery-policy facts ride the same PowerManager stubs with
        // mutually distinct values (ignoring=true above, doze=false), so a
        // producer swap between them — or a wrong battery-state fold —
        // cannot pass: allowlist-true is the UNRESTRICTED state by the
        // handler's allowlist-first reading.
        assertEquals(true, dto.isIgnoringBatteryOptimizations)
        assertEquals(false, dto.isDeviceInDozeMode)
        assertEquals("UNRESTRICTED", dto.batteryOptimizationState)
    }

    @Test
    fun `snapshot reports OPTIMIZED when the app is not on the battery allowlist`() {
        // Re-stub the one seam the fold reads first: not ignoring battery
        // optimizations, and the ActivityManager shadow answers
        // not-background-restricted (set explicitly, not inherited), so the
        // fold's else arm (OPTIMIZED, the platform default) is the verdict.
        // The RESTRICTED middle arm is reachable through the same shadow —
        // pinned by the sibling test below.
        every { powerManager.isIgnoringBatteryOptimizations() } returns false
        val activityManager = RuntimeEnvironment.getApplication()
            .getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        Shadows.shadowOf(activityManager).setBackgroundRestricted(false)

        val dto = decode(handler().get())

        assertEquals(false, dto.isIgnoringBatteryOptimizations)
        assertEquals("OPTIMIZED", dto.batteryOptimizationState)
    }

    @Test
    fun `snapshot reports RESTRICTED when background is restricted and not on the battery allowlist`() {
        // The fold's middle arm reads ActivityManager.isBackgroundRestricted
        // through the application context (SystemWebHandler.kt:394-396) —
        // the same ActivityManager instance this test fetches from the
        // Robolectric application, so Robolectric 4.18's
        // ShadowActivityManager.setBackgroundRestricted(true) drives the
        // real read. Not allowlisted first (ignoring=false), restricted
        // second: a swapped or dropped middle arm folds to OPTIMIZED here.
        every { powerManager.isIgnoringBatteryOptimizations() } returns false
        val activityManager = RuntimeEnvironment.getApplication()
            .getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        Shadows.shadowOf(activityManager).setBackgroundRestricted(true)
        try {
            val dto = decode(handler().get())

            assertEquals(false, dto.isIgnoringBatteryOptimizations)
            assertEquals("RESTRICTED", dto.batteryOptimizationState)
        } finally {
            Shadows.shadowOf(activityManager).setBackgroundRestricted(false)
        }
    }

    @Test
    fun `snapshot carries a granted exact-alarm answer when the seam grants it`() {
        val dto = decode(handler(canScheduleExactAlarms = { true }).get())
        assertNotNull(dto.canScheduleExactAlarms)
        assertEquals(true, dto.canScheduleExactAlarms)
        assertEquals(3, dto.torchStrengthMaxLevel)
    }

    @Test
    fun `snapshot carries a zero torch ceiling when the seam reports zero`() {
        // The pass-through is pinned at a second, distinct value: a zero
        // ceiling must ride the wire as 0, not fold to the field's null
        // (absent) form or to the default fixture's 3.
        val dto = decode(handler(torchStrengthMaxLevel = { 0 }).get())
        assertNotNull(dto.torchStrengthMaxLevel)
        assertEquals(0, dto.torchStrengthMaxLevel)
    }

    // ── POST /api/system/reset-camera ──

    @Test
    fun `a landed rebind answers success with the REBIND verdict`() = runBlocking {
        val body = handler().resetCamera()
        assertEquals("""{"success":true,"verdict":"REBIND"}""", body)
    }

    @Test
    fun `a denied bind answers typed failure without pretending success`() = runBlocking {
        val body = handler(
            resetLever = { CameraResetResult(CameraErrorPolicy.Verdict.REBIND, bound = false) },
        ).resetCamera()
        assertEquals(true, body.contains(""""success":false"""))
        assertEquals(true, body.contains(""""verdict":"REBIND""""))
        assertEquals(true, body.contains(""""reason":"rebind_denied""""))
    }

    @Test
    fun `REBOOT_REQUIRED surfaces verbatim when the taxonomy says so`() = runBlocking {
        val body = handler(
            resetLever = { CameraResetResult(CameraErrorPolicy.Verdict.REBOOT_REQUIRED) },
        ).resetCamera()
        assertEquals(true, body.contains(""""success":false"""))
        assertEquals(true, body.contains(""""verdict":"REBOOT_REQUIRED""""))
        assertEquals(true, body.contains(""""reason":"reboot_required""""))
    }

    @Test
    fun `WAIT_CAMERA_ADDED surfaces the removed-camera verdict`() = runBlocking {
        val body = handler(
            resetLever = { CameraResetResult(CameraErrorPolicy.Verdict.WAIT_CAMERA_ADDED) },
        ).resetCamera()
        assertEquals(true, body.contains(""""verdict":"WAIT_CAMERA_ADDED""""))
        assertEquals(true, body.contains(""""reason":"camera_removed""""))
    }

    @Test
    fun `a spent budget answers CAMERAX_HANDLES instead of looping`() = runBlocking {
        val body = handler(
            resetLever = { CameraResetResult(CameraErrorPolicy.Verdict.CAMERAX_HANDLES) },
        ).resetCamera()
        assertEquals(true, body.contains(""""success":false"""))
        assertEquals(true, body.contains(""""verdict":"CAMERAX_HANDLES""""))
        assertEquals(true, body.contains(""""reason":"rebind_budget_spent""""))
    }

    // ── the ladder step names the wire carries (shared with ?mode=soft) ──

    @Test
    fun `the soft ladder step names stay stable for the wire`() {
        assertEquals("rebindCamera", SoftRestartLadder.Step.REBIND_CAMERA)
        assertEquals("startServer", SoftRestartLadder.Step.START_SERVER)
    }
}
