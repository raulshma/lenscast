package com.raulshma.lenscast.camera

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import com.raulshma.lenscast.camera.model.ConsoleCapabilities
import com.raulshma.lenscast.camera.model.StreamStatus
import com.raulshma.lenscast.capture.model.FlashMode
import com.raulshma.lenscast.ui.registerHarnessActivity
import com.raulshma.lenscast.ui.theme.LensCastTheme
import kotlin.math.abs
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.rules.RuleChain
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The camera top overlay's two-row geometry, under Robolectric: the action
 * buttons fill row 1, the identity/stream/recording chips and the trailing
 * slot fill row 2 BELOW them, and the band slot flows under whatever rows
 * exist (the old band elements hardcoded a 56dp offset against the one-row
 * header — the layout contract now forbids any such literal). The content
 * composable is deliberately ViewModel-free — every callback is a no-op
 * lambda, the [DevicesContentTest] shape.
 *
 * Hosting note: the harness activity is registered at runtime by the
 * shared [registerHarnessActivity] rule (robolectric#4736 — AGP packages
 * the app manifest, not the test-scope merge, into the binary Robolectric
 * boots from). Density is 1, so bounds read as dp.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CameraTopOverlayTest {

    private val composeRule: ComposeContentTestRule = createComposeRule()

    // The registration must run before the compose rule's activity launch —
    // an explicit chain pins the order (a bare pair of @Rule fields does not).
    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(registerHarnessActivity).around(composeRule)

    /** Hosts the overlay under the theme with no-op callbacks. */
    private fun setContent(
        streamStatus: StreamStatus = StreamStatus(),
        isRecording: Boolean = false,
        recordingElapsedSeconds: Int = 0,
        deviceName: String? = null,
        capabilities: ConsoleCapabilities = ConsoleCapabilities.local(),
        statusTrailing: (@Composable () -> Unit)? = null,
        band: (@Composable RowScope.() -> Unit)? = null,
    ) {
        composeRule.setContent {
            LensCastTheme {
                // The window-sized host: the overlay (bare, no fill of its
                // own here) wraps its content, so `onRoot()` must come from
                // OUTSIDE it — against a bare host the root IS the overlay
                // and every trailing-edge assertion passes vacuously (the
                // hole the underflow drift fell through).
                Box(modifier = Modifier.fillMaxSize()) {
                    CameraTopOverlay(
                    streamStatus = streamStatus,
                    isRecording = isRecording,
                    recordingElapsedSeconds = recordingElapsedSeconds,
                    showPreview = true,
                    lastServerError = null,
                    flashMode = FlashMode.OFF,
                    capabilities = capabilities,
                    deviceName = deviceName,
                    remoteDeviceId = null,
                    listening = false,
                    talkbackActive = false,
                    talkbackNeedsLogin = false,
                    pipEnabled = false,
                    onCycleFlashMode = {},
                    onSwitchCamera = {},
                    onTogglePreview = {},
                    onTalkStart = {},
                    onTalkEnd = {},
                    talkHoldActive = false,
                    onListenToggle = {},
                    onEnterPip = {},
                    onNavigateToGallery = {},
                    onNavigateToEvents = null,
                    onNavigateToCapture = {},
                    onNavigateToSettings = {},
                    onNavigateToDevices = {},
                    onQuitApplication = {},
                    onToggleQuickSettings = {},
                    onCopyStreamUrl = {},
                    onCopyRtspUrl = {},
                    onShowConnect = {},
                    onToggleServer = {},
                    statusTrailing = statusTrailing,
                    band = band,
                    )
                }
            }
        }
    }

    private fun textNode(text: String): SemanticsNodeInteraction =
        composeRule.onAllNodesWithText(text).onFirst()

    private fun bounds(node: SemanticsNodeInteraction) = node.fetchSemanticsNode().boundsInRoot

    @Test
    fun `the status chips sit below the action row and share it with the trailing slot`() {
        setContent(
            streamStatus = StreamStatus(isActive = true, isWebActive = true, isServerRunning = true),
            isRecording = true,
            recordingElapsedSeconds = 75,
            deviceName = "POCO F1",
            statusTrailing = { Text("RUNG") },
            band = { Text("BANDCARD") },
        )

        val actions = bounds(composeRule.onNodeWithContentDescription("More options"))
        val live = bounds(textNode("LIVE"))
        val rec = bounds(textNode("1:15"))
        val name = bounds(textNode("POCO F1"))
        val rung = bounds(textNode("RUNG"))
        val bandCard = bounds(textNode("BANDCARD"))

        // Row 2 renders below row 1 (the old one-row layout put the chips in
        // the action row itself).
        assertTrue(live.top >= actions.bottom)
        assertTrue(rec.top >= actions.bottom)
        assertTrue(name.top >= actions.bottom)

        // LIVE and the recording timer share row 2 (centered on one line).
        assertTrue(abs(live.center.y - rec.center.y) < 3f)
        // The name chip leads the row; the trailing slot hugs its end.
        assertTrue(name.left < live.left)
        assertTrue(abs(rung.center.y - live.center.y) < 3f)
        assertTrue(rung.left > rec.right)

        // The band flows under whatever rows exist — no hardcoded offset.
        assertTrue(bandCard.top >= live.bottom)
    }

    @Test
    fun `an idle dashboard collapses to one action row with no status row`() {
        setContent()

        assertTrue(composeRule.onAllNodesWithText("LIVE").fetchSemanticsNodes().isEmpty())

        // The camera controls and the pinned More button share row 1's line.
        val switch = bounds(composeRule.onNodeWithContentDescription("Switch camera"))
        val more = bounds(composeRule.onNodeWithContentDescription("More options"))
        assertTrue(abs(switch.center.y - more.center.y) < 3f)
    }

    @Test
    fun `the status row still renders for the trailing slot alone`() {
        setContent(statusTrailing = { Text("RUNG") })

        // No stream, no recording, no name — but the trailing slot exists,
        // so the row shows (the policy's hasTrailing verdict).
        composeRule.onNodeWithText("RUNG").assertExists()
    }

    @Test
    fun `the more button pins to the bar's end when the actions underflow`() {
        // The viewer-role shape (no camera controls, no server panel, no
        // talk/listen/PiP): row 1 underflows its width, and SpaceBetween
        // must still pin the More button to the trailing edge — the drift
        // the old layout's SpaceBetween existed to prevent.
        setContent(capabilities = ConsoleCapabilities.remote())

        val root = bounds(composeRule.onRoot())
        val more = bounds(composeRule.onNodeWithContentDescription("More options"))
        assertTrue(abs(more.right - root.right) < 0.5f)
    }

    @Test
    fun `the local dashboard pins the more button to the bar's end too`() {
        // The local shape is where the drift actually showed: after the
        // companion audio lanes stopped rendering, its eight underflowing
        // actions left the More button mid-bar with dead space past it —
        // the row itself must fill the bar's width for SpaceBetween to have
        // anything to pin within.
        setContent()

        val root = bounds(composeRule.onRoot())
        val more = bounds(composeRule.onNodeWithContentDescription("More options"))
        val switch = bounds(composeRule.onNodeWithContentDescription("Switch camera"))
        assertTrue(abs(more.right - root.right) < 0.5f)
        assertTrue(abs(switch.left - root.left) < 0.5f)
    }

    @Test
    fun `the local dashboard renders no talk or listen button`() {
        // Both lanes are companion ones — their callbacks only reach a
        // paired device — so the local backend, which has no endpoint to
        // start, pins them off and the action row carries neither. (A true
        // local flag rendered a mic and an ear button that did nothing.)
        setContent()

        assertTrue(composeRule.onAllNodesWithContentDescription("Talk").fetchSemanticsNodes().isEmpty())
        assertTrue(composeRule.onAllNodesWithContentDescription("Listen").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun `a remote backend with the audio lanes opted in renders both buttons`() {
        setContent(capabilities = ConsoleCapabilities.remote(talkback = true, liveAudio = true))

        composeRule.onNodeWithContentDescription("Talk").assertExists()
        composeRule.onNodeWithContentDescription("Listen").assertExists()
    }

    @Test
    fun `the band pins its trailing child to the bar's end`() {
        // The ImmersiveCameraView wiring's band idiom — a filling box
        // carrying the banner, then a hugging card: the card lands on the
        // trailing edge whether it is alone (streaming over healthy wifi,
        // the common state) or sharing the row, the old layout's TopEnd
        // pinning.
        setContent(
            band = {
                Box(modifier = Modifier.weight(1f, fill = true)) { Text("BANNER") }
                Text("CARD")
            },
        )

        val root = bounds(composeRule.onRoot())
        val banner = bounds(textNode("BANNER"))
        val card = bounds(textNode("CARD"))
        assertTrue(abs(banner.left - root.left) < 0.5f)
        assertTrue(abs(card.right - root.right) < 0.5f)
        assertTrue(abs(card.center.y - banner.center.y) < 3f)
    }

    @Test
    fun `the streaming chips center within the action row's width`() {
        setContent(
            streamStatus = StreamStatus(isActive = true, isWebActive = true, isServerRunning = true),
        )

        // No trailing slot: the chip block centers in the inner width
        // (the More button pins the inner right edge, the switch button the
        // inner left edge — the overlay hosts bare in the test, so the bar
        // spans the window).
        val switch = bounds(composeRule.onNodeWithContentDescription("Switch camera"))
        val more = bounds(composeRule.onNodeWithContentDescription("More options"))
        val live = bounds(textNode("LIVE"))
        val web = bounds(textNode("WEB"))

        val innerLeft = switch.left
        val innerWidth = more.right - innerLeft
        // The chip text nodes sit inside padded pills: the LIVE text is 24px
        // inside its pill's left edge (10 padding + 8 dot + 6 spacer) and the
        // WEB text 8px inside its badge's right edge — derive the visual
        // block's edges from those insets, then assert the block centers.
        val blockCenter = (live.left - 24f + web.right + 8f) / 2f
        assertTrue(abs(blockCenter - (innerLeft + innerWidth / 2f)) < 4f)
    }
}
