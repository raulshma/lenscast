package com.raulshma.lenscast.onboarding

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.raulshma.lenscast.AppGraph
import com.raulshma.lenscast.ui.animation.rememberReducedMotion

/**
 * The first-run guide — what LensCast is, what it can do, and the required
 * and optional permissions asked in context and validated live. MainActivity
 * composes it in place of the app while the [OnboardingGate] says the install
 * is fresh, and Setup & permissions can also replay it via [com.raulshma.lenscast.navigation.Routes.ONBOARDING].
 * Nothing here blocks: Skip on every page except the last (whose Start
 * button already is the exit), Back on the first page leaves too, and every
 * ask has a "continue without" exit.
 */
@Composable
fun OnboardingScreen(onFinished: () -> Unit, onViewer: (() -> Unit)? = null) {
    val context = LocalContext.current
    val app = context.applicationContext as AppGraph
    // Per composition, never held by the ViewModel: a rationale query
    // needs the current Activity, and the model outlives configuration
    // changes.
    val probes = remember(context) { AndroidSetupProbes(context, app.powerManager) }
    val viewModel: OnboardingViewModel = viewModel(
        factory = OnboardingViewModel.Factory(
            cameraService = app.cameraService,
            setupStatus = app.setupStatus,
            settingsDataStore = app.settingsDataStore,
            streamingManager = app.streamingManager,
        ),
    )

    // The dialog's answer is never trusted for a verdict: callbacks
    // re-probe, which is what turns a one-time or auto-reset grant into the
    // truth the pages render.
    val cameraLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        viewModel.refresh(probes)
    }
    val localNetworkLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        viewModel.refresh(probes)
    }
    val optionalPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        viewModel.refresh(probes)
    }

    BackHandler { if (!viewModel.previousPage()) onFinished() }

    // Every resume re-probes: the grant made in system Settings after a
    // permanent denial starts the camera validation by itself, and battery
    // optimization returns update the optional step live.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) viewModel.refresh(probes)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(Unit) { viewModel.refresh(probes) }

    val page by viewModel.page.collectAsState()
    val items by viewModel.items.collectAsState()
    val cameraValidation by viewModel.cameraValidation.collectAsState()
    val cameraRetry by viewModel.cameraRetry.collectAsState()
    val canSwitchCamera by viewModel.canSwitchCamera.collectAsState()
    val dashboardUrl by viewModel.dashboardUrl.collectAsState()
    val dashboardUnprotected by viewModel.dashboardUnprotected.collectAsState()
    val resumeStreamsOnBoot by viewModel.resumeStreamsOnBoot.collectAsState()

    OnboardingContent(
        pages = viewModel.pages,
        page = page,
        items = items,
        cameraValidation = cameraValidation,
        dashboardUrl = dashboardUrl,
        dashboardUnprotected = dashboardUnprotected,
        resumeStreamsOnBoot = resumeStreamsOnBoot,
        onNext = { if (!viewModel.nextPage()) onFinished() },
        onBack = { viewModel.previousPage() },
        onSkip = onFinished,
        onViewer = onViewer,
        onAllowCamera = { viewModel.request(SetupAccess.CAMERA) { cameraLauncher.launch(it) } },
        onAllowLocalNetwork = { viewModel.request(SetupAccess.LOCAL_NETWORK) { localNetworkLauncher.launch(it) } },
        onRetryCamera = viewModel::retryCamera,
        onSwitchCamera = if (canSwitchCamera) viewModel::switchCamera else null,
        onOpenSettings = { SetupRemediation.openAppSettings(context) },
        onSetupAction = { item -> runSetupItemAction(context, item, optionalPermissionLauncher) },
        onResumeStreamsOnBootChange = viewModel::updateResumeStreamsOnBoot,
        cameraRetryKey = cameraRetry,
        // Bound here, where the ViewModel is in scope: the stateless pages
        // only re-key it on a retry.
        cameraPreview = { retryKey ->
            CameraValidationPreview(
                onReady = { previewView, lifecycleOwner -> viewModel.openCamera(previewView, lifecycleOwner) },
                onRelease = { token -> viewModel.releaseCamera(token) },
                retryKey = retryKey,
            )
        },
    )
}

/**
 * The camera page's live preview surface. The binding's lifetime is the
 * composition's — entering opens the camera, leaving releases it — and
 * [retryKey] re-runs both.
 */
@Composable
private fun CameraValidationPreview(
    onReady: (PreviewView, LifecycleOwner) -> Any,
    onRelease: (Any) -> Unit,
    retryKey: Any?,
) {
    val context = LocalContext.current
    val previewView = remember {
        PreviewView(context).apply { scaleType = PreviewView.ScaleType.FILL_CENTER }
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(previewView, lifecycleOwner, retryKey) {
        val token = onReady(previewView, lifecycleOwner)
        onDispose { onRelease(token) }
    }
    AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())
}

/** The guide's pages, rendered from injected state so the tests compose them without a graph. */
@Composable
internal fun OnboardingContent(
    pages: List<OnboardingPage>,
    page: Int,
    items: List<SetupItemState>?,
    cameraValidation: CameraValidation,
    dashboardUrl: String?,
    dashboardUnprotected: Boolean,
    resumeStreamsOnBoot: Boolean,
    onNext: () -> Unit,
    onBack: () -> Unit,
    onSkip: () -> Unit,
    onAllowCamera: () -> Unit,
    onAllowLocalNetwork: () -> Unit,
    onRetryCamera: () -> Unit,
    onOpenSettings: () -> Unit,
    cameraRetryKey: Any?,
    cameraPreview: CameraPreviewSlot,
    onSwitchCamera: (() -> Unit)? = null,
    onSetupAction: (SetupItemState) -> Unit = {},
    onResumeStreamsOnBootChange: (Boolean) -> Unit = {},
    onViewer: (() -> Unit)? = null,
) {
    val index = page.coerceIn(0, pages.lastIndex)
    val reducedMotion = rememberReducedMotion()
    // safeDrawingPadding (not systemBarsPadding): in landscape the cutout is
    // not a system bar, and the guide's chrome must not sit in the notch.
    Box(modifier = Modifier.fillMaxSize().safeDrawingPadding()) {
        // widthIn BEFORE fillMaxSize — fillMaxSize pins min to max first, so
        // widthIn(max) after it can never narrow (device-observed: the cap
        // silently never bound anything until this order was fixed).
        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .widthIn(max = 560.dp)
                .fillMaxSize(),
        ) {
            OnboardingChrome(
                page = index,
                pageCount = pages.size,
                onBack = onBack,
                onSkip = onSkip,
                showSkip = index < pages.lastIndex,
            )
            AnimatedContent(
                targetState = index,
                transitionSpec = {
                    if (reducedMotion) {
                        EnterTransition.None togetherWith ExitTransition.None
                    } else {
                        val forward = targetState > initialState
                        (slideInHorizontally { if (forward) it / 4 else -it / 4 } + fadeIn()) togetherWith
                            (slideOutHorizontally { if (forward) -it / 4 else it / 4 } + fadeOut())
                    }
                },
                modifier = Modifier.weight(1f),
                label = "onboarding-page",
            ) { current ->
                when (pages[current]) {
                    OnboardingPage.WELCOME -> WelcomePage(onNext = onNext, onViewer = onViewer)
                    OnboardingPage.HIGHLIGHTS -> HighlightsPage(onNext = onNext)
                    OnboardingPage.CAMERA -> CameraPage(
                        items = items,
                        validation = cameraValidation,
                        onAllow = onAllowCamera,
                        onRetry = onRetryCamera,
                        onOpenSettings = onOpenSettings,
                        onNext = onNext,
                        cameraRetryKey = cameraRetryKey,
                        cameraPreview = cameraPreview,
                        onSwitchCamera = onSwitchCamera,
                    )
                    OnboardingPage.LOCAL_NETWORK -> LocalNetworkPage(
                        items = items,
                        onAllow = onAllowLocalNetwork,
                        onOpenSettings = onOpenSettings,
                        onNext = onNext,
                    )
                    OnboardingPage.OPTIONAL -> OptionalPermissionsPage(
                        items = items,
                        onSetupAction = onSetupAction,
                        resumeStreamsOnBoot = resumeStreamsOnBoot,
                        onResumeStreamsOnBootChange = onResumeStreamsOnBootChange,
                        onNext = onNext,
                    )
                    OnboardingPage.ALL_SET -> AllSetPage(
                        dashboardUrl = dashboardUrl,
                        dashboardUnprotected = dashboardUnprotected,
                        items = items,
                        onStart = onNext,
                    )
                }
            }
        }
    }
}
