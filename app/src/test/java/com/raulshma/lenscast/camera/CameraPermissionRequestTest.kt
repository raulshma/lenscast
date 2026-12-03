package com.raulshma.lenscast.camera

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.raulshma.lenscast.onboarding.SetupVerdict
import com.raulshma.lenscast.ui.registerHarnessActivity
import com.raulshma.lenscast.ui.theme.LensCastTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.rules.RuleChain
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The camera screen's permission surface, one verdict at a time. The ask
 * was once a single "Grant permission" button that stayed dead after a
 * permanent denial; the surface now offers exactly the one action the
 * verdict still allows.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CameraPermissionRequestTest {

    private val composeRule: ComposeContentTestRule = createComposeRule()

    // The registration must run before the compose rule's activity launch
    // (see [registerHarnessActivity]).
    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(registerHarnessActivity).around(composeRule)

    private class Recorder {
        var request = 0
        var settings = 0
    }

    private fun show(verdict: SetupVerdict, recorder: Recorder) {
        composeRule.setContent {
            LensCastTheme {
                Box(modifier = Modifier.fillMaxSize()) {
                    CameraPermissionRequest(
                        verdict = verdict,
                        onRequestPermission = { recorder.request++ },
                        onOpenSettings = { recorder.settings++ },
                    )
                }
            }
        }
    }

    @Test
    fun `never asked explains the need and asks for the camera`() {
        val recorder = Recorder()
        show(SetupVerdict.NOT_ASKED, recorder)

        composeRule.onNodeWithText("LensCast needs camera access for the live preview, photos, recordings and streams.")
            .assertIsDisplayed()

        composeRule.onNodeWithText("Grant permission").performClick()

        assertEquals(1, recorder.request)
        assertEquals(0, recorder.settings)
    }

    @Test
    fun `a decline explains the consequence and offers to try again`() {
        val recorder = Recorder()
        show(SetupVerdict.DENIED, recorder)

        composeRule.onNodeWithText("Camera access was declined. Without it, LensCast can't show a live view, take photos or stream.")
            .assertIsDisplayed()

        composeRule.onNodeWithText("Try again").performClick()

        assertEquals(1, recorder.request)
        assertEquals(0, recorder.settings)
    }

    @Test
    fun `a permanent denial points at Settings and never launches a dialog the platform refuses`() {
        val recorder = Recorder()
        show(SetupVerdict.PERMANENTLY_DENIED, recorder)

        composeRule.onNodeWithText("Camera access is turned off for LensCast. Turn it on in system settings to use the camera.")
            .assertIsDisplayed()
        composeRule.onNodeWithText("Grant permission").assertDoesNotExist()
        composeRule.onNodeWithText("Try again").assertDoesNotExist()

        composeRule.onNodeWithText("Open settings").performClick()

        assertEquals(1, recorder.settings)
        assertEquals(0, recorder.request)
    }
}
