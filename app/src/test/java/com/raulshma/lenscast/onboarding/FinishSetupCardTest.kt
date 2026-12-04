package com.raulshma.lenscast.onboarding

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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
 * The camera screen's "Finish setup" reminder under Robolectric: the count
 * reads as a sentence in both numbers, Review is the way in, and the
 * dismissal is a labelled control of its own — never a bare icon a TalkBack
 * user cannot name.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FinishSetupCardTest {

    private val composeRule: ComposeContentTestRule = createComposeRule()

    // The registration must run before the compose rule's activity launch
    // (see [registerHarnessActivity]).
    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(registerHarnessActivity).around(composeRule)

    private class Recorder {
        var review = 0
        var dismiss = 0
    }

    private fun show(pendingCount: Int, recorder: Recorder) {
        composeRule.setContent {
            LensCastTheme {
                FinishSetupCard(
                    pendingCount = pendingCount,
                    onReview = { recorder.review++ },
                    onDismiss = { recorder.dismiss++ },
                )
            }
        }
    }

    @Test
    fun `one pending step reads in the singular, and Review is the way in`() {
        val recorder = Recorder()
        show(pendingCount = 1, recorder = recorder)

        composeRule.onNodeWithText("Finish setup").assertIsDisplayed()
        composeRule.onNodeWithText("1 step left").assertIsDisplayed()

        composeRule.onNodeWithText("Review").performClick()

        assertEquals(1, recorder.review)
        assertEquals(0, recorder.dismiss)
    }

    @Test
    fun `several pending steps read in the plural`() {
        show(pendingCount = 3, recorder = Recorder())

        composeRule.onNodeWithText("3 steps left").assertIsDisplayed()
        composeRule.onNodeWithText("1 step left").assertDoesNotExist()
    }

    @Test
    fun `dismiss is a labelled escape that reports once`() {
        val recorder = Recorder()
        show(pendingCount = 2, recorder = recorder)

        composeRule.onNodeWithContentDescription("Dismiss — don't show this reminder again").performClick()

        assertEquals(1, recorder.dismiss)
        assertEquals(0, recorder.review)
    }

    @Test
    fun `required pending variant still renders count and review control`() {
        val recorder = Recorder()
        composeRule.setContent {
            LensCastTheme {
                FinishSetupCard(
                    pendingCount = 1,
                    onReview = { recorder.review++ },
                    onDismiss = { recorder.dismiss++ },
                    hasRequiredPending = true,
                )
            }
        }

        composeRule.onNodeWithText("Finish setup").assertIsDisplayed()
        composeRule.onNodeWithText("1 step left").assertIsDisplayed()
        composeRule.onNodeWithText("Review").performClick()
        assertEquals(1, recorder.review)
    }
}
