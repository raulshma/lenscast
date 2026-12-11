package com.raulshma.lenscast.streaming.web

import com.raulshma.lenscast.automation.AutomationTestController
import com.raulshma.lenscast.core.AppJson
import com.raulshma.lenscast.streaming.model.AutomationTestResponseDto
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The wire half of the Automation Test, producer-pinned through the REAL
 * [AutomationTestWebHandler] against a mocked [AutomationTestController]
 * (the controller's own arm/restore mechanics are pinned in
 * `AutomationTestControllerTest`; here only the handler's mapping of the
 * controller's verdict onto [AutomationTestResponseDto] is under test):
 *
 * - an armed verdict answers `success=true` carrying the exact armed
 *   `ruleId` (and no error) — inverting either the `success = armed`
 *   assignment or the `if (armed) ruleId else null` branch breaks this;
 * - an unarmed verdict answers `success=false`, a null `armedRuleId`, and
 *   the unknown-rule error naming the requested id — the same inversions
 *   the other way round;
 * - `restore()` drives the controller's `restore()` exactly once and
 *   answers success — deleting that call leaves the armed test's fired
 *   state standing while the dashboard is told the rewind happened.
 *
 * Consumers downstream are blunter pins (the companion refetches the state
 * document, the web UI reloads its GET), so this producer contract is
 * pinned directly where it is manufactured.
 */
class AutomationTestWebHandlerTest {

    private fun decode(json: String): AutomationTestResponseDto =
        AppJson.moshi.adapter(AutomationTestResponseDto::class.java).fromJson(json)
            ?: error("Decoded to null: $json")

    @Test
    fun `arm answers success with the exact armed rule id when the controller arms`() = runBlocking {
        val controller = mockk<AutomationTestController>()
        coEvery { controller.arm("rule-armed-xyz") } returns true
        val handler = AutomationTestWebHandler { controller }

        val response = decode(handler.arm("""{"ruleId":"rule-armed-xyz"}"""))

        assertTrue(response.success)
        assertEquals("rule-armed-xyz", response.armedRuleId)
        assertNull(response.error)
        coVerify(exactly = 1) { controller.arm("rule-armed-xyz") }
    }

    @Test
    fun `arm answers failure with a null armed id and the unknown-rule error when the controller refuses`() = runBlocking {
        val controller = mockk<AutomationTestController>()
        coEvery { controller.arm("rule-unknown-xyz") } returns false
        val handler = AutomationTestWebHandler { controller }

        val response = decode(handler.arm("""{"ruleId":"rule-unknown-xyz"}"""))

        assertFalse(response.success)
        assertNull(response.armedRuleId)
        assertEquals("Unknown rule id: rule-unknown-xyz", response.error)
        coVerify(exactly = 1) { controller.arm("rule-unknown-xyz") }
    }

    @Test
    fun `restore invokes the controller restore exactly once and answers success`() = runBlocking {
        val controller = mockk<AutomationTestController>()
        coEvery { controller.restore() } returns Unit
        val handler = AutomationTestWebHandler { controller }

        val response = decode(handler.restore())

        assertTrue(response.success)
        assertNull(response.armedRuleId)
        assertNull(response.error)
        coVerify(exactly = 1) { controller.restore() }
    }
}
