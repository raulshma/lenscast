package com.raulshma.lenscast.onboarding

import android.Manifest
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.raulshma.lenscast.ui.FakeActivityResultRegistry
import com.raulshma.lenscast.ui.registerHarnessActivity
import com.raulshma.lenscast.ui.theme.LensCastTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The first-run guide's pages under Robolectric. The content is stateless
 * — the page index, the probe items, the camera validation and the address
 * line are injected, and every assertion reads what a page shows or which
 * callback fired — so these pin the info → ask → validate shape itself:
 * nothing is asked before the user's tap, every ask has an exit, and each
 * verdict offers exactly the one action the platform still allows. The
 * verdict math is [SetupPolicyTest]'s; the walk's page list is
 * [CameraValidationPolicyTest]'s.
 *
 * The last two tests go through a real `rememberLauncherForActivityResult`
 * round trip over a [FakeActivityResultRegistry]: the dialog's answer
 * re-renders the page off the probes, never off the button that was tapped.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h1200dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OnboardingScreenTest {

    private val composeRule: ComposeContentTestRule = createComposeRule()

    // The registration must run before the compose rule's activity launch
    // (see [registerHarnessActivity]).
    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(registerHarnessActivity).around(composeRule)

    /** The page index, camera validation and retry key as state, so a test can move the guide the way the ViewModel does. */
    private class GuideState(page: Int) {
        var page by mutableIntStateOf(page)
        var validation by mutableStateOf<CameraValidation>(CameraValidation.Idle)
        var retryKey by mutableStateOf<Any?>(0)
    }

    /** What the guide's callbacks did — the content is stateless, so these are its only outputs. */
    private class Recorder {
        var next = 0
        var back = 0
        var skip = 0
        var viewer = 0
        var allowCamera = 0
        var allowLocalNetwork = 0
        var retryCamera = 0
        var switchCamera = 0
        var openSettings = 0
        val setupActions = mutableListOf<SetupItemState>()
        val resumeOnBoot = mutableListOf<Boolean>()

        /** The retry keys the preview slot was composed with, in order. */
        val previewKeys = mutableListOf<Any?>()
    }

    private val today = SetupEnv(sdkInt = 34, targetSdk = 36)
    private val enforced = SetupEnv(sdkInt = 37, targetSdk = 37)
    private val todayPages = CameraValidationPolicy.pages(today)
    private val enforcedPages = CameraValidationPolicy.pages(enforced)

    private val welcome = todayPages.indexOf(OnboardingPage.WELCOME)
    private val highlights = todayPages.indexOf(OnboardingPage.HIGHLIGHTS)
    private val camera = todayPages.indexOf(OnboardingPage.CAMERA)
    private val optional = todayPages.indexOf(OnboardingPage.OPTIONAL)
    private val localNetwork = enforcedPages.indexOf(OnboardingPage.LOCAL_NETWORK)
    private val allSet = todayPages.lastIndex

    private val highlightTitles = listOf("Stream to any browser", "Capture like a pro", "Keep watch", "Make it yours")

    /** The environment's items with one access pinned to a verdict; nothing else is granted. */
    private fun itemsWith(env: SetupEnv, access: SetupAccess, verdict: SetupVerdict): List<SetupItemState> =
        SetupPolicy.items(env, SetupProbeSnapshot(), SetupAskedFlags())
            .map { if (it.access == access) it.copy(verdict = verdict) else it }

    private fun showGuide(
        state: GuideState,
        recorder: Recorder = Recorder(),
        items: List<SetupItemState>? = null,
        pages: List<OnboardingPage> = todayPages,
        dashboardUrl: String? = null,
        dashboardUnprotected: Boolean = false,
        withSwitchCamera: Boolean = true,
        resumeStreamsOnBoot: Boolean = false,
    ) {
        composeRule.setContent {
            LensCastTheme {
                OnboardingContent(
                    pages = pages,
                    page = state.page,
                    items = items,
                    cameraValidation = state.validation,
                    dashboardUrl = dashboardUrl,
                    dashboardUnprotected = dashboardUnprotected,
                    resumeStreamsOnBoot = resumeStreamsOnBoot,
                    onNext = { recorder.next++ },
                    onBack = { recorder.back++ },
                    onSkip = { recorder.skip++ },
                    onViewer = { recorder.viewer++ },
                    onAllowCamera = { recorder.allowCamera++ },
                    onAllowLocalNetwork = { recorder.allowLocalNetwork++ },
                    onRetryCamera = { recorder.retryCamera++ },
                    onOpenSettings = { recorder.openSettings++ },
                    onSwitchCamera = if (withSwitchCamera) { { recorder.switchCamera++ } } else null,
                    onSetupAction = { recorder.setupActions += it },
                    onResumeStreamsOnBootChange = { recorder.resumeOnBoot += it },
                    cameraRetryKey = state.retryKey,
                    cameraPreview = { retryKey ->
                        SideEffect { recorder.previewKeys += retryKey }
                        Box(Modifier.fillMaxSize().testTag(PREVIEW_TAG))
                    },
                )
            }
        }
    }

    @Test
    fun `skip is on every page except the last, and finishes the guide`() {
        val state = GuideState(welcome)
        val recorder = Recorder()
        showGuide(state, recorder)

        todayPages.dropLast(1).forEachIndexed { page, _ ->
            state.page = page
            composeRule.waitForIdle()
            composeRule.onNodeWithText("Skip").assertIsDisplayed()
            composeRule.onNodeWithText("Skip").performClick()
        }

        // The last page's exit is its Start button — a Skip beside it would
        // offer the same action twice.
        state.page = todayPages.lastIndex
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Skip").assertDoesNotExist()

        assertEquals(todayPages.size - 1, recorder.skip)
    }

    @Test
    fun `back is absent on the first page and steps one page back from the second`() {
        val state = GuideState(welcome)
        val recorder = Recorder()
        showGuide(state, recorder)
        composeRule.onNodeWithContentDescription("Back").assertDoesNotExist()

        state.page = camera
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription("Back").performClick()

        assertEquals(1, recorder.back)
        assertEquals(0, recorder.skip)
    }

    @Test
    fun `the step counter reads the page out of the whole walk`() {
        showGuide(GuideState(camera))
        composeRule.onNodeWithText("Step 3 of 5").assertIsDisplayed()
    }

    @Test
    fun `viewer leaves the welcome page without requesting camera permission`() {
        val recorder = Recorder()
        showGuide(GuideState(welcome), recorder)
        composeRule.onNodeWithText("Use as viewer").assertIsDisplayed().performClick()
        assertEquals(1, recorder.viewer)
        assertEquals(0, recorder.allowCamera)
        assertEquals(0, recorder.next)
    }

    @Test
    fun `the welcome page states the value and starts the walk`() {
        val recorder = Recorder()
        showGuide(GuideState(welcome), recorder)

        composeRule.onNodeWithText("How will you use LensCast?").assertIsDisplayed()
        composeRule.onNodeWithText("How it works").assertExists()
        composeRule.onNodeWithText("Streams stay on your Wi-Fi unless you add an external destination.").assertExists()
        composeRule.onNodeWithText("Allow camera").assertDoesNotExist()

        composeRule.onNodeWithText("Use this phone as a camera").performClick()

        assertEquals(1, recorder.next)
    }

    @Test
    fun `the highlights page shows all four capability rows and continues`() {
        val recorder = Recorder()
        showGuide(GuideState(highlights), recorder)

        composeRule.onNodeWithText("Remote viewing, capture, and monitoring over Wi-Fi.").assertExists()
        highlightTitles.forEach { composeRule.onNodeWithText(it).assertExists() }
        composeRule.onNodeWithText("Continue").assertIsDisplayed()

        composeRule.onNodeWithText("Continue").performClick()

        assertEquals(1, recorder.next)
    }

    @Test
    fun `the camera page asks only on the tap, and shows no preview before the grant`() {
        val recorder = Recorder()
        showGuide(GuideState(camera), recorder, itemsWith(today, SetupAccess.CAMERA, SetupVerdict.NOT_ASKED))
        // Composing the page asked for nothing.
        assertEquals(0, recorder.allowCamera)

        composeRule.onNodeWithText("Allow camera access").assertExists()
        composeRule.onNodeWithText("Required").assertExists()
        composeRule.onNodeWithText("The viewfinder, photos, recordings and streams all come from this phone's camera.")
            .assertExists()
        composeRule.onNodeWithText("Continue without camera").assertIsDisplayed()
        composeRule.onNodeWithTag(PREVIEW_TAG).assertDoesNotExist()

        composeRule.onNodeWithText("Allow camera").performClick()

        assertEquals(1, recorder.allowCamera)
        assertEquals(0, recorder.openSettings)
    }

    @Test
    fun `a declined camera states the consequence and offers to try again`() {
        val recorder = Recorder()
        showGuide(GuideState(camera), recorder, itemsWith(today, SetupAccess.CAMERA, SetupVerdict.DENIED))

        composeRule.onNodeWithText("Camera access was declined. Without it, LensCast can't show a live view, take photos or stream.")
            .assertExists()
        composeRule.onNodeWithText("Allow camera").assertDoesNotExist()

        composeRule.onNodeWithText("Try again").performClick()

        assertEquals(1, recorder.allowCamera)
        composeRule.onNodeWithText("Continue without camera").assertIsDisplayed()
    }

    @Test
    fun `a blocked camera points at Settings, never at a dialog the platform will refuse`() {
        val recorder = Recorder()
        showGuide(GuideState(camera), recorder, itemsWith(today, SetupAccess.CAMERA, SetupVerdict.PERMANENTLY_DENIED))

        composeRule.onNodeWithText("Camera access is turned off for LensCast. Turn it on in system settings to use the camera.")
            .assertExists()
        composeRule.onNodeWithText("Allow camera").assertDoesNotExist()
        composeRule.onNodeWithText("Try again").assertDoesNotExist()

        composeRule.onNodeWithText("Open settings").performClick()

        assertEquals(1, recorder.openSettings)
        assertEquals(0, recorder.allowCamera)
        // A blocked permission is still not a dead end.
        composeRule.onNodeWithText("Continue without camera").assertIsDisplayed()
    }

    @Test
    fun `a validated camera shows the live view, live badge, switch camera, Continue, and drops the exit`() {
        val recorder = Recorder()
        val state = GuideState(camera).apply { validation = CameraValidation.Open }
        showGuide(state, recorder, itemsWith(today, SetupAccess.CAMERA, SetupVerdict.GRANTED))

        composeRule.onNodeWithText("Camera ready — this is the live view.").assertExists()
        composeRule.onNodeWithText("LIVE").assertIsDisplayed()
        composeRule.onNodeWithTag(PREVIEW_TAG).assertExists()

        composeRule.onNodeWithContentDescription("Switch camera").performClick()
        assertEquals(1, recorder.switchCamera)

        composeRule.onNodeWithText("Continue").performClick()

        assertEquals(1, recorder.next)
        composeRule.onNodeWithText("Continue without camera").assertDoesNotExist()
        composeRule.onNodeWithText("Allow camera").assertDoesNotExist()
    }

    @Test
    fun `the exit stays while the camera opens, and nothing claims it is ready`() {
        val state = GuideState(camera).apply { validation = CameraValidation.Opening }
        showGuide(state, items = itemsWith(today, SetupAccess.CAMERA, SetupVerdict.GRANTED))

        composeRule.onNodeWithText("Opening the camera…").assertExists()
        composeRule.onNodeWithTag(PREVIEW_TAG).assertExists()
        composeRule.onNodeWithText("Continue without camera").assertIsDisplayed()
        composeRule.onNodeWithText("Continue").assertDoesNotExist()
        composeRule.onNodeWithText("Retry").assertDoesNotExist()
        composeRule.onNodeWithText("Camera ready — this is the live view.").assertDoesNotExist()
    }

    @Test
    fun `a camera that failed or never confirmed offers Retry beside the exit`() {
        val state = GuideState(camera).apply { validation = CameraValidation.Failed }
        val recorder = Recorder()
        showGuide(
            state,
            recorder,
            itemsWith(today, SetupAccess.CAMERA, SetupVerdict.GRANTED),
        )

        mapOf(
            CameraValidation.Failed to "The camera didn't start. Retry now, or continue and fix it later from the camera screen.",
            CameraValidation.Unconfirmed to "The camera didn't open in time. You can continue and retry from the camera screen.",
        ).forEach { (validation, line) ->
            state.validation = validation
            composeRule.waitForIdle()

            composeRule.onNodeWithText(line).assertExists()
            composeRule.onNodeWithText("Continue without camera").assertIsDisplayed()

            composeRule.onNodeWithText("Retry").performClick()
        }

        assertEquals(2, recorder.retryCamera)
    }

    @Test
    fun `a retry re-keys the preview binding`() {
        val state = GuideState(camera).apply { validation = CameraValidation.Failed }
        val recorder = Recorder()
        showGuide(state, recorder, itemsWith(today, SetupAccess.CAMERA, SetupVerdict.GRANTED))
        composeRule.onNodeWithText("Retry").performClick()
        assertEquals(1, recorder.retryCamera)
        assertEquals(listOf<Any?>(0), recorder.previewKeys)

        // The ViewModel answers a retry with a new key: the slot re-composes,
        // so its open/release effect runs again.
        state.retryKey = 1
        composeRule.waitForIdle()

        assertEquals(listOf<Any?>(0, 1), recorder.previewKeys)
    }

    @Test
    fun `the local network page is not in today's walk`() {
        val state = GuideState(welcome)
        showGuide(state)

        todayPages.indices.forEach { page ->
            state.page = page
            composeRule.waitForIdle()
            composeRule.onNodeWithText("Allow local network access").assertDoesNotExist()
        }
    }

    @Test
    fun `the local network page asks on the tap, and lets the user continue without it`() {
        val state = GuideState(localNetwork)
        val recorder = Recorder()
        showGuide(state, recorder, itemsWith(enforced, SetupAccess.LOCAL_NETWORK, SetupVerdict.NOT_ASKED), pages = enforcedPages)

        composeRule.onNodeWithText("Step 4 of 6").assertIsDisplayed()
        composeRule.onNodeWithText("Allow local network access").assertExists()
        composeRule.onNodeWithText("Required").assertExists()
        composeRule.onNodeWithText("Continue without it").assertIsDisplayed()

        composeRule.onNodeWithText("Allow local network").performClick()

        assertEquals(1, recorder.allowLocalNetwork)
        assertEquals(0, recorder.allowCamera)

        composeRule.onNodeWithText("Continue without it").performClick()

        assertEquals(1, recorder.next)
    }

    @Test
    fun `a granted local network is confirmed on the page, and the exit goes`() {
        val recorder = Recorder()
        showGuide(GuideState(localNetwork), recorder, itemsWith(enforced, SetupAccess.LOCAL_NETWORK, SetupVerdict.GRANTED), pages = enforcedPages)

        composeRule.onNodeWithText("Local network access is on — browsers on this Wi-Fi can reach your dashboard.").assertExists()
        composeRule.onNodeWithText("Allow local network").assertDoesNotExist()
        composeRule.onNodeWithText("Continue without it").assertDoesNotExist()

        composeRule.onNodeWithText("Continue").performClick()

        assertEquals(1, recorder.next)
    }

    @Test
    fun `a declined local network states what breaks and offers to try again`() {
        val recorder = Recorder()
        showGuide(GuideState(localNetwork), recorder, itemsWith(enforced, SetupAccess.LOCAL_NETWORK, SetupVerdict.DENIED), pages = enforcedPages)

        composeRule.onNodeWithText("Local network access was declined. The dashboard won't load in other devices' browsers until it's allowed.")
            .assertExists()

        composeRule.onNodeWithText("Try again").performClick()

        assertEquals(1, recorder.allowLocalNetwork)
        composeRule.onNodeWithText("Continue without it").assertIsDisplayed()
    }

    @Test
    fun `a blocked local network points at Settings and keeps the exit`() {
        val recorder = Recorder()
        showGuide(
            GuideState(localNetwork),
            recorder,
            itemsWith(enforced, SetupAccess.LOCAL_NETWORK, SetupVerdict.PERMANENTLY_DENIED),
            pages = enforcedPages,
        )

        composeRule.onNodeWithText("Local network access is turned off for LensCast. Turn it on in system settings to use the dashboard.")
            .assertExists()
        composeRule.onNodeWithText("Try again").assertDoesNotExist()

        composeRule.onNodeWithText("Open settings").performClick()

        assertEquals(1, recorder.openSettings)
        assertEquals(0, recorder.allowLocalNetwork)
        composeRule.onNodeWithText("Continue without it").assertIsDisplayed()
    }

    @Test
    fun `the optional permissions page shows optional items, dispatches actions, and continues freely`() {
        val recorder = Recorder()
        showGuide(
            GuideState(optional),
            recorder,
            itemsWith(today, SetupAccess.CAMERA, SetupVerdict.GRANTED),
        )

        composeRule.onNodeWithText("Optional features").assertIsDisplayed()
        composeRule.onNodeWithText("Notifications").assertExists()
        composeRule.onNodeWithText("Microphone").assertExists()
        composeRule.onNodeWithText("Background streaming").assertExists()

        composeRule.onAllNodesWithText("Allow").onFirst().performClick()
        assertEquals(listOf(SetupAccess.NOTIFICATIONS), recorder.setupActions.map { it.access })

        composeRule.onNodeWithText("Continue").performClick()
        assertEquals(1, recorder.next)
    }

    @Test
    fun `the optional page carries the resume-on-boot switch, off by default and dispatching its change`() {
        val recorder = Recorder()
        showGuide(GuideState(optional), recorder, itemsWith(today, SetupAccess.CAMERA, SetupVerdict.GRANTED))

        composeRule.onNodeWithText("Resume Streams on Boot").assertExists()
        // Untouched optional accesses omit redundant "Not set up" chips and
        // let the Allow button speak for itself; the switch adds none either.
        composeRule.onAllNodesWithText("Not set up").assertCountEquals(0)
        composeRule.onAllNodesWithText("Allow").assertCountEquals(3)

        composeRule.onNode(isToggleable() and hasAnyAncestor(hasTestTag(RESUME_ON_BOOT_TAG)))
            .assertIsOff()
            .performClick()
        assertEquals(listOf(true), recorder.resumeOnBoot)
    }

    @Test
    fun `the optional page surfaces granted badges and inline remediation hints by verdict`() {
        val mixedItems = SetupPolicy.items(today, SetupProbeSnapshot(), SetupAskedFlags()).map { item ->
            when (item.access) {
                SetupAccess.NOTIFICATIONS -> item.copy(verdict = SetupVerdict.GRANTED)
                SetupAccess.MICROPHONE -> item.copy(verdict = SetupVerdict.DENIED)
                SetupAccess.BATTERY_OPTIMIZATION -> item.copy(verdict = SetupVerdict.NOT_ASKED)
                else -> item
            }
        }
        showGuide(GuideState(optional), items = mixedItems)

        composeRule.onAllNodesWithText("Allowed").assertCountEquals(1)
        composeRule.onNodeWithText("Declined").assertExists()
        composeRule.onNodeWithText("Try again").assertExists()
        composeRule.onAllNodesWithText("Allow").assertCountEquals(1)
    }

    @Test
    fun `the optional page reflects an enabled resume-on-boot switch`() {
        showGuide(
            GuideState(optional),
            items = itemsWith(today, SetupAccess.CAMERA, SetupVerdict.GRANTED),
            resumeStreamsOnBoot = true,
        )

        composeRule.onNode(isToggleable() and hasAnyAncestor(hasTestTag(RESUME_ON_BOOT_TAG))).assertIsOn()
    }

    @Test
    fun `the all-set page shows the address and copy button, and the security note only while unprotected`() {
        showGuide(
            GuideState(allSet),
            items = itemsWith(today, SetupAccess.CAMERA, SetupVerdict.GRANTED),
            dashboardUrl = "http://192.168.1.5:8080/",
        )

        composeRule.onNodeWithText("Your dashboard address").assertExists()
        composeRule.onNodeWithText("http://192.168.1.5:8080/").assertExists()
        composeRule.onNodeWithContentDescription("Copy address").assertExists()
        composeRule.onNodeWithText("Core camera setup is ready.").assertExists()
        composeRule.onNodeWithText("0 of 3 optional features enabled").assertExists()
        composeRule.onNodeWithText("Anyone on this network can open the dashboard. To limit access, add a password or API token under Settings › Security.")
            .assertDoesNotExist()
    }

    @Test
    fun `the all-set page warns while the dashboard answers anyone, and shows offline note without an address`() {
        showGuide(GuideState(allSet), dashboardUnprotected = true)

        composeRule.onNodeWithText("Anyone on this network can open the dashboard. To limit access, add a password or API token under Settings › Security.")
            .performScrollTo()
            .assertExists()
        composeRule.onNodeWithText("Your dashboard address").assertDoesNotExist()
        composeRule.onNodeWithText("Connect to Wi-Fi to get your local dashboard address. You can always view it under Connect in the top bar.")
            .assertExists()
    }

    @Test
    fun `the all-set page starts the app`() {
        val recorder = Recorder()
        showGuide(GuideState(allSet), recorder)

        composeRule.onNodeWithText("Tap the Wi-Fi button on the camera screen to go live, or open Connect in the top bar for a QR code.")
            .assertExists()
        composeRule.onNodeWithText("You can adjust permissions and settings anytime in Settings.")
            .performScrollTo()
            .assertExists()

        composeRule.onNodeWithText("Start using LensCast").performClick()

        assertEquals(1, recorder.next)
    }

    @Test
    fun `allow launches the camera dialog, and each answer re-renders the page off the probes`() {
        val registry = FakeActivityResultRegistry()
        val platform = FakePlatform()
        composeRule.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides registry.owner) {
                LensCastTheme { GuideHost(platform) }
            }
        }

        // Walk to the camera page: composing it launched nothing.
        composeRule.onNodeWithText("Get started").performClick()
        composeRule.onNodeWithText("Continue").performClick()
        composeRule.onNodeWithText("Allow camera").assertIsDisplayed()
        assertEquals(emptyList<String>(), registry.launched)

        composeRule.onNodeWithText("Allow camera").performClick()
        assertEquals(listOf(Manifest.permission.CAMERA), registry.launched)
        assertEquals(1, platform.asked[SetupAccess.CAMERA])

        // The dialog answers "deny" once: the dialog still shows, so a retry is offered.
        registry.answerLast(granted = false)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Camera access was declined. Without it, LensCast can't show a live view, take photos or stream.")
            .assertIsDisplayed()
        composeRule.onNodeWithText("Try again").assertIsDisplayed()
        composeRule.onNodeWithText("Allow camera").assertDoesNotExist()

        // Denied again — the platform's "don't ask again": Settings is the only way back.
        composeRule.onNodeWithText("Try again").performClick()
        assertEquals(2, registry.launched.size)
        registry.answerLast(granted = false)
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Camera access is turned off for LensCast. Turn it on in system settings to use the camera.")
            .assertIsDisplayed()
        composeRule.onNodeWithText("Open settings").assertIsDisplayed()
        composeRule.onNodeWithText("Try again").assertDoesNotExist()
        composeRule.onNodeWithText("Continue without camera").assertIsDisplayed()
    }

    @Test
    fun `a granted dialog starts the camera validation, with the exit still on screen`() {
        val registry = FakeActivityResultRegistry()
        composeRule.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides registry.owner) {
                LensCastTheme { GuideHost(FakePlatform()) }
            }
        }

        composeRule.onNodeWithText("Get started").performClick()
        composeRule.onNodeWithText("Continue").performClick()
        composeRule.onNodeWithText("Allow camera").performClick()
        registry.answerLast(granted = true)
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Opening the camera…").assertExists()
        composeRule.onNodeWithTag(PREVIEW_TAG).assertExists()
        composeRule.onNodeWithText("Continue without camera").assertIsDisplayed()
        composeRule.onNodeWithText("Allow camera").assertDoesNotExist()
        composeRule.onNodeWithText("Continue").assertDoesNotExist()
    }

    /**
     * The platform facts the guide probes, as Compose state: an answer
     * re-renders the page the way a re-probe does. A decline keeps the
     * rationale once and drops it the second time — the platform's own
     * "don't ask again" arithmetic. Mirrors [SetupStatus]'s marker rules:
     * an ask increments the count, a grant resets it.
     */
    private class FakePlatform(val env: SetupEnv = SetupEnv(sdkInt = 34, targetSdk = 36)) {
        var granted by mutableStateOf(emptySet<SetupAccess>())
        var rationaleShown by mutableStateOf(emptySet<SetupAccess>())
        var asked by mutableStateOf(SetupAskedFlags())
        private val declines = mutableMapOf<SetupAccess, Int>()

        fun markAsked(access: SetupAccess) {
            asked = when (access) {
                SetupAccess.CAMERA -> asked.copy(camera = asked.camera + 1)
                SetupAccess.MICROPHONE -> asked.copy(microphone = asked.microphone + 1)
                SetupAccess.NOTIFICATIONS -> asked.copy(notifications = asked.notifications + 1)
                SetupAccess.LOCAL_NETWORK -> asked.copy(localNetwork = asked.localNetwork + 1)
                SetupAccess.BATTERY_OPTIMIZATION -> asked
            }
        }

        fun answer(access: SetupAccess, isGranted: Boolean) {
            if (isGranted) {
                granted = granted + access
                rationaleShown = rationaleShown - access
                asked = SetupAskedFlags(
                    camera = if (access == SetupAccess.CAMERA) 0 else asked.camera,
                    microphone = if (access == SetupAccess.MICROPHONE) 0 else asked.microphone,
                    notifications = if (access == SetupAccess.NOTIFICATIONS) 0 else asked.notifications,
                    localNetwork = if (access == SetupAccess.LOCAL_NETWORK) 0 else asked.localNetwork,
                )
                return
            }
            val count = (declines[access] ?: 0) + 1
            declines[access] = count
            rationaleShown = if (count == 1) rationaleShown + access else rationaleShown - access
        }

        fun snapshot() = SetupProbeSnapshot(granted = granted, rationaleShown = rationaleShown)
    }

    /**
     * The guide's production wiring around the stateless content — the two
     * launchers, the ask-before-launch marker, the re-probe on every answer
     * — over a [FakePlatform] in place of the ViewModel's probes.
     */
    @Composable
    private fun GuideHost(platform: FakePlatform) {
        var page by remember { mutableIntStateOf(0) }
        var validation by remember { mutableStateOf<CameraValidation>(CameraValidation.Idle) }
        val cameraLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            platform.answer(SetupAccess.CAMERA, granted)
            if (granted) validation = CameraValidation.Opening
        }
        val localNetworkLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            platform.answer(SetupAccess.LOCAL_NETWORK, granted)
        }
        OnboardingContent(
            pages = CameraValidationPolicy.pages(platform.env),
            page = page,
            items = SetupPolicy.items(platform.env, platform.snapshot(), platform.asked),
            cameraValidation = validation,
            dashboardUrl = null,
            dashboardUnprotected = false,
            resumeStreamsOnBoot = false,
            onNext = { page++ },
            onBack = { page-- },
            onSkip = {},
            onAllowCamera = {
                platform.markAsked(SetupAccess.CAMERA)
                cameraLauncher.launch(Manifest.permission.CAMERA)
            },
            onAllowLocalNetwork = {
                platform.markAsked(SetupAccess.LOCAL_NETWORK)
                localNetworkLauncher.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
            },
            onRetryCamera = {},
            onOpenSettings = {},
            cameraRetryKey = 0,
            cameraPreview = { Box(Modifier.fillMaxSize().testTag(PREVIEW_TAG)) },
        )
    }

    private companion object {
        const val PREVIEW_TAG = "camera-preview"
    }
}
