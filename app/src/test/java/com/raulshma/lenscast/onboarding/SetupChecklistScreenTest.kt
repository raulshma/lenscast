package com.raulshma.lenscast.onboarding

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.raulshma.lenscast.navigation.AppSettingsSection
import com.raulshma.lenscast.ui.registerHarnessActivity
import com.raulshma.lenscast.ui.theme.LensCastTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.rules.RuleChain
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Setup & permissions under Robolectric — the persistent checklist the
 * guide leaves behind. The items are injected, so these pin what a user
 * reads off each verdict (the chip and the one action it still allows),
 * the required rows' place above the optional ones, and the configuration
 * rows' routing.
 *
 * Hosted on a tall screen so every row composes at once: the concern is
 * the checklist's content and order, not its scrolling.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h1600dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SetupChecklistScreenTest {

    private val composeRule: ComposeContentTestRule = createComposeRule()

    // The registration must run before the compose rule's activity launch
    // (see [registerHarnessActivity]).
    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(registerHarnessActivity).around(composeRule)

    private class Recorder {
        val actions = mutableListOf<SetupItemState>()
        val configured = mutableListOf<SetupConfigRow>()
        val resumeOnBoot = mutableListOf<Boolean>()
        var back = 0
    }

    private val today = SetupEnv(sdkInt = 34, targetSdk = 36)
    private val enforced = SetupEnv(sdkInt = 37, targetSdk = 37)

    /** [SetupPolicy]'s items for the environment, each listed access pinned to a verdict; the rest stay unasked. */
    private fun items(env: SetupEnv = today, vararg verdicts: Pair<SetupAccess, SetupVerdict>): List<SetupItemState> {
        val pinned = verdicts.toMap()
        return SetupPolicy.items(env, SetupProbeSnapshot(), SetupAskedFlags())
            .map { pinned[it.access]?.let { verdict -> it.copy(verdict = verdict) } ?: it }
    }

    private fun show(
        items: List<SetupItemState>?,
        recorder: Recorder = Recorder(),
        onOpenWelcomeGuide: (() -> Unit)? = null,
        resumeStreamsOnBoot: Boolean = false,
    ) {
        composeRule.setContent {
            LensCastTheme {
                SetupChecklistContent(
                    items = items,
                    onNavigateBack = { recorder.back++ },
                    onAction = { recorder.actions += it },
                    onConfigure = { recorder.configured += it },
                    resumeStreamsOnBoot = resumeStreamsOnBoot,
                    onResumeStreamsOnBootChange = { recorder.resumeOnBoot += it },
                    onOpenWelcomeGuide = onOpenWelcomeGuide,
                )
            }
        }
    }

    /**
     * The label of every node matching [matcher], top to bottom on screen — in a lazy list the order
     * is geometry. One label per node: a clickable row merges its title and body into one node, and
     * an ordering probe wants the title alone.
     */
    private fun textsTopToBottom(matcher: SemanticsMatcher): List<String> =
        composeRule.onAllNodes(matcher).fetchSemanticsNodes()
            .sortedBy { it.boundsInRoot.top }
            .mapNotNull { node ->
                if (node.config.contains(SemanticsProperties.Text)) {
                    node.config[SemanticsProperties.Text].firstOrNull()?.text
                } else {
                    null
                }
            }

    @Test
    fun `before the first probe pass there is a progress line and no guessed verdict`() {
        show(items = null)

        composeRule.onNodeWithText("Setup & permissions").assertIsDisplayed()
        composeRule.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)).assertExists()
        listOf("Camera", "Not set up", "Allow", "Required", "Everything is set up.").forEach { label ->
            composeRule.onNodeWithText(label).assertDoesNotExist()
        }
    }

    @Test
    fun `every verdict reads on its row, offering exactly the one action it still allows`() {
        val recorder = Recorder()
        show(
            items(
                enforced,
                SetupAccess.CAMERA to SetupVerdict.GRANTED,
                SetupAccess.LOCAL_NETWORK to SetupVerdict.PERMANENTLY_DENIED,
                SetupAccess.NOTIFICATIONS to SetupVerdict.DISABLED,
                SetupAccess.MICROPHONE to SetupVerdict.DENIED,
                SetupAccess.BATTERY_OPTIMIZATION to SetupVerdict.NOT_ASKED,
            ),
            recorder,
        )

        // One chip vocabulary, one label per verdict.
        composeRule.onAllNodesWithText("Allowed").assertCountEquals(1)
        composeRule.onAllNodesWithText("Turned off").assertCountEquals(1)
        composeRule.onAllNodesWithText("Switched off").assertCountEquals(1)
        composeRule.onAllNodesWithText("Declined").assertCountEquals(1)
        composeRule.onAllNodesWithText("Not set up").assertCountEquals(1)
        // A granted row carries no button at all; two verdicts lead to Settings.
        composeRule.onAllNodesWithText("Allow").assertCountEquals(1)
        composeRule.onAllNodesWithText("Try again").assertCountEquals(1)
        composeRule.onAllNodesWithText("Open settings").assertCountEquals(2)
        composeRule.onNodeWithText("Everything is set up.").assertDoesNotExist()

        composeRule.onNodeWithText("Allow").performClick()
        composeRule.onNodeWithText("Try again").performClick()
        composeRule.onAllNodesWithText("Open settings").onFirst().performClick()
        composeRule.onAllNodesWithText("Open settings").onLast().performClick()

        assertEquals(
            listOf(SetupAccess.BATTERY_OPTIMIZATION, SetupAccess.MICROPHONE),
            recorder.actions.take(2).map { it.access },
        )
        assertEquals(
            setOf(SetupAccess.LOCAL_NETWORK, SetupAccess.NOTIFICATIONS),
            recorder.actions.drop(2).map { it.access }.toSet(),
        )
        assertFalse(recorder.actions.any { it.access == SetupAccess.CAMERA })
    }

    @Test
    fun `required rows sit under their header, the optional ones under theirs, and the configuration last`() {
        show(items(today, SetupAccess.CAMERA to SetupVerdict.NOT_ASKED), onOpenWelcomeGuide = {})

        val order = textsTopToBottom(
            hasText("Replay setup guide") or hasText("Required") or hasText("Camera") or hasText("Optional") or
                hasText("Notifications") or hasText("Microphone") or hasText("Background streaming") or
                hasText("Resume Streams on Boot") or hasText("Make it yours"),
        )

        // The guide's replay leads the list, where it is seen without
        // scrolling; the resume-on-boot switch closes the optional group —
        // the guide's optional page carries it in the same place.
        assertEquals(
            listOf(
                "Replay setup guide",
                "Required", "Camera", "Optional", "Notifications", "Microphone", "Background streaming",
                "Resume Streams on Boot", "Make it yours",
            ),
            order,
        )
        // Nothing the platform does not enforce today.
        composeRule.onNodeWithText("Local network").assertDoesNotExist()
    }

    @Test
    fun `the resume-on-boot switch is off unless the store says otherwise, and dispatches its change`() {
        val recorder = Recorder()
        show(items(today, SetupAccess.CAMERA to SetupVerdict.GRANTED), recorder)

        // A plain preference, not a setup access: the chips and buttons are
        // the accesses' alone.
        composeRule.onAllNodesWithText("Allowed").assertCountEquals(1)
        composeRule.onAllNodesWithText("Allow").assertCountEquals(3)

        composeRule.onNode(isToggleable() and hasAnyAncestor(hasTestTag(RESUME_ON_BOOT_TAG)))
            .assertIsOff()
            .performClick()
        assertEquals(listOf(true), recorder.resumeOnBoot)
        assertEquals(emptyList<SetupItemState>(), recorder.actions)
    }

    @Test
    fun `the resume-on-boot switch reflects the store's value`() {
        show(items(today, SetupAccess.CAMERA to SetupVerdict.GRANTED), resumeStreamsOnBoot = true)

        composeRule.onNode(isToggleable() and hasAnyAncestor(hasTestTag(RESUME_ON_BOOT_TAG))).assertIsOn()
    }

    @Test
    fun `the local network row is a required row only where the platform enforces the permission`() {
        show(items(enforced, SetupAccess.LOCAL_NETWORK to SetupVerdict.NOT_ASKED))

        assertEquals(
            listOf("Required", "Camera", "Local network", "Optional"),
            textsTopToBottom(hasText("Required") or hasText("Camera") or hasText("Local network") or hasText("Optional")),
        )
        composeRule.onNodeWithText("Browsers on your Wi-Fi reach the dashboard through it.").assertExists()
    }

    @Test
    fun `everything granted says so, and offers nothing to tap`() {
        show(
            items(
                today,
                SetupAccess.CAMERA to SetupVerdict.GRANTED,
                SetupAccess.NOTIFICATIONS to SetupVerdict.GRANTED,
                SetupAccess.MICROPHONE to SetupVerdict.GRANTED,
                SetupAccess.BATTERY_OPTIMIZATION to SetupVerdict.GRANTED,
            ),
        )

        composeRule.onNodeWithText("Everything is set up.").assertIsDisplayed()
        composeRule.onAllNodesWithText("Allowed").assertCountEquals(4)
        listOf("Allow", "Try again", "Open settings").forEach { label ->
            composeRule.onNodeWithText(label).assertDoesNotExist()
        }
        // The configuration stays listed whatever the accesses.
        composeRule.onNodeWithText("Make it yours").assertExists()
    }

    @Test
    fun `an empty group prints no header`() {
        show(items(today, SetupAccess.CAMERA to SetupVerdict.NOT_ASKED).filter { it.required })

        composeRule.onNodeWithText("Required").assertExists()
        composeRule.onNodeWithText("Optional").assertDoesNotExist()
        composeRule.onNodeWithText("Make it yours").assertExists()
    }

    @Test
    fun `the configuration rows open the screen that holds their setting`() {
        val recorder = Recorder()
        show(items(today, SetupAccess.CAMERA to SetupVerdict.GRANTED), recorder)

        composeRule.onNodeWithText("Stream destinations").performClick()
        composeRule.onNodeWithText("Dashboard protection").performClick()
        composeRule.onNodeWithText("Background & display").performClick()
        composeRule.onNodeWithText("Photo location tags").performClick()

        assertEquals(SetupConfigRow.entries.toList(), recorder.configured)
        // Each app-settings row names the section its setting lives in; only
        // the geotag setting lives on the camera screen.
        assertEquals(
            listOf(AppSettingsSection.STREAMING, AppSettingsSection.SECURITY, AppSettingsSection.BACKGROUND, null),
            SetupConfigRow.entries.map { it.section },
        )
        assertEquals(setOf(SetupConfigRow.GEOTAG), SetupConfigRow.entries.filter { it.opensCameraSettings }.toSet())
    }

    @Test
    fun `the top bar leaves the screen`() {
        val recorder = Recorder()
        show(items(today), recorder)

        composeRule.onNodeWithContentDescription("Back").performClick()

        assertEquals(1, recorder.back)
    }

    @Test
    fun `readiness card shows required-pending and optional-pending summaries`() {
        val state = androidx.compose.runtime.mutableStateOf(items(today, SetupAccess.CAMERA to SetupVerdict.NOT_ASKED))
        composeRule.setContent {
            LensCastTheme {
                SetupChecklistContent(
                    items = state.value,
                    onNavigateBack = {},
                    onAction = {},
                    onConfigure = {},
                    resumeStreamsOnBoot = false,
                )
            }
        }
        composeRule.onNodeWithText("Required access needed to stream").assertIsDisplayed()
        composeRule.onNodeWithText("0 of 4 permissions ready").assertIsDisplayed()

        state.value = items(today, SetupAccess.CAMERA to SetupVerdict.GRANTED)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Ready to stream — optional features available").assertIsDisplayed()
        composeRule.onNodeWithText("1 of 4 permissions ready").assertIsDisplayed()
    }

    @Test
    fun `the replay card restarts the guide, and is absent without the route`() {
        var opened = 0
        // Null-gated like the nav graph's entry: a paired device's settings
        // pass no route, and the card must not render a dead row.
        var replayRoute by mutableStateOf<(() -> Unit)?>(null)
        composeRule.setContent {
            LensCastTheme {
                SetupChecklistContent(
                    items = items(today, SetupAccess.CAMERA to SetupVerdict.GRANTED),
                    onNavigateBack = {},
                    onAction = {},
                    onConfigure = {},
                    resumeStreamsOnBoot = false,
                    onOpenWelcomeGuide = replayRoute,
                )
            }
        }
        composeRule.onNodeWithText("Replay setup guide").assertDoesNotExist()

        replayRoute = { opened++ }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Replay setup guide").assertIsDisplayed()
        composeRule.onNodeWithText("Walk the welcome tour and live camera check again from the start. Nothing you've set up changes.")
            .assertExists()
        composeRule.onNodeWithText("Replay setup guide").performClick()

        assertEquals(1, opened)
    }
}
