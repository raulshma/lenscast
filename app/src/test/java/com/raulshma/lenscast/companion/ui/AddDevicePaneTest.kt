package com.raulshma.lenscast.companion.ui

import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.raulshma.lenscast.companion.ui.pairing.PairingForm
import com.raulshma.lenscast.ui.registerHarnessActivity
import com.raulshma.lenscast.ui.theme.LensCastTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.rules.RuleChain
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The add-device pane's stateless render half, under Robolectric: the mode
 * selector reads Discover → Add manually with the QR scan parked behind the
 * icon-only toggle at the end (its label lives on the content description,
 * not a text node), the default draft selects Discover, and the toggle's
 * tap reports SCAN. The content composable is deliberately ViewModel-free —
 * the mode change is a recorded lambda, the same shape as [DevicesContentTest].
 *
 * Hosting note: the harness activity is registered at runtime by the shared
 * [registerHarnessActivity] rule (robolectric#4736 — AGP packages the app
 * manifest, not the test-scope merge, into the binary Robolectric boots
 * from).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AddDevicePaneTest {

    private val composeRule: ComposeContentTestRule = createComposeRule()

    // The registration must run before the compose rule's activity launch —
    // an explicit chain pins the order (a bare pair of @Rule fields does not).
    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(registerHarnessActivity).around(composeRule)

    /** Hosts the pane under the theme, recording every mode change into [modes]. */
    private fun setContent(
        editing: AddDeviceUiState.Editing,
        modes: MutableList<AddDeviceMode>,
    ) {
        composeRule.setContent {
            LensCastTheme {
                AddDevicePane(
                    editing = editing,
                    testing = null,
                    tested = null,
                    failure = null,
                    hasCameraPermission = false,
                    onRequestCamera = {},
                    onModeChange = { modes.add(it) },
                    onQrDecoded = {},
                    onDiscoveredTap = {},
                    onNameChange = {},
                    onHostChange = {},
                    onPortChange = {},
                    onUseTlsChange = {},
                    onFingerprintChange = {},
                    onAuthKindChange = {},
                    onTokenChange = {},
                    onUsernameChange = {},
                    onPasswordChange = {},
                    onTest = {},
                    onSave = {},
                )
            }
        }
    }

    /** The merged-tree left edge of the first node carrying [text]. */
    private fun leftEdge(composeRule: ComposeContentTestRule, text: String): Float =
        composeRule.onAllNodesWithText(text).onFirst().fetchSemanticsNode().boundsInRoot.left

    private fun qrToggle(composeRule: ComposeContentTestRule): SemanticsNodeInteraction =
        composeRule.onAllNodesWithContentDescription("Scan QR code").onFirst()

    @Test
    fun `the selector reads discover, manual, then the icon-only qr toggle`() {
        val modes = mutableListOf<AddDeviceMode>()
        setContent(AddDeviceUiState.Editing(mode = AddDeviceMode.DISCOVER, form = PairingForm()), modes)

        val discover = leftEdge(composeRule, "Discover on network")
        val manual = leftEdge(composeRule, "Add manually")
        val qr = qrToggle(composeRule).fetchSemanticsNode().boundsInRoot.left
        assertTrue(discover < manual)
        assertTrue(manual < qr)

        // The QR mode's label is the toggle's content description — no text
        // node anywhere (the least-used path gets the least chrome).
        assertTrue(composeRule.onAllNodesWithText("Scan QR code").fetchSemanticsNodes().isEmpty())
        qrToggle(composeRule).assertExists()
    }

    @Test
    fun `the default draft selects the discover segment and leaves the qr toggle unchecked`() {
        val modes = mutableListOf<AddDeviceMode>()
        setContent(AddDeviceUiState.Editing(mode = AddDeviceViewModel.DEFAULT_MODE, form = PairingForm()), modes)

        composeRule.onNodeWithText("Discover on network").assertIsSelected()
        // The icon toggle publishes ToggleableState (not Selected): unchecked
        // while the segments carry the mode.
        qrToggle(composeRule).assertIsOff()
    }

    @Test
    fun `tapping the qr toggle reports the scan mode`() {
        val modes = mutableListOf<AddDeviceMode>()
        setContent(AddDeviceUiState.Editing(mode = AddDeviceMode.DISCOVER, form = PairingForm()), modes)

        qrToggle(composeRule).performClick()
        assertEquals(listOf(AddDeviceMode.SCAN), modes)
    }
}
