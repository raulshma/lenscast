package com.raulshma.lenscast.onboarding

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.HelpOutline
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.raulshma.lenscast.AppGraph
import com.raulshma.lenscast.R

/**
 * The first-run guide — what LensCast is, what it can do, and the required
 * permissions asked in context and validated live. MainActivity composes
 * it in place of the app while the [OnboardingGate] says the install is
 * fresh. Nothing here blocks: every page carries Skip, Back on the first
 * page leaves too, and every ask has a "continue without" exit.
 */
@Composable
fun OnboardingScreen(onFinished: () -> Unit) {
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

    // The dialog's answer is never trusted for a verdict: both callbacks
    // re-probe, which is what turns a one-time or auto-reset grant into the
    // truth the pages render.
    val cameraLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        viewModel.refresh(probes)
    }
    val localNetworkLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        viewModel.refresh(probes)
    }

    BackHandler { if (!viewModel.previousPage()) onFinished() }

    // Every resume re-probes: the grant made in system Settings after a
    // permanent denial starts the camera validation by itself.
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
    val dashboardUrl by viewModel.dashboardUrl.collectAsState()
    val dashboardUnprotected by viewModel.dashboardUnprotected.collectAsState()

    OnboardingContent(
        pages = viewModel.pages,
        page = page,
        items = items,
        cameraValidation = cameraValidation,
        dashboardUrl = dashboardUrl,
        dashboardUnprotected = dashboardUnprotected,
        onNext = { if (!viewModel.nextPage()) onFinished() },
        onBack = { viewModel.previousPage() },
        onSkip = onFinished,
        onAllowCamera = { viewModel.request(SetupAccess.CAMERA) { cameraLauncher.launch(it) } },
        onAllowLocalNetwork = { viewModel.request(SetupAccess.LOCAL_NETWORK) { localNetworkLauncher.launch(it) } },
        onRetryCamera = viewModel::retryCamera,
        onOpenSettings = { SetupRemediation.openAppSettings(context) },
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

private typealias CameraPreviewSlot = @Composable (retryKey: Any?) -> Unit

/** The guide's pages, rendered from injected state so the tests compose them without a graph. */
@Composable
internal fun OnboardingContent(
    pages: List<OnboardingPage>,
    page: Int,
    items: List<SetupItemState>?,
    cameraValidation: CameraValidation,
    dashboardUrl: String?,
    dashboardUnprotected: Boolean,
    onNext: () -> Unit,
    onBack: () -> Unit,
    onSkip: () -> Unit,
    onAllowCamera: () -> Unit,
    onAllowLocalNetwork: () -> Unit,
    onRetryCamera: () -> Unit,
    onOpenSettings: () -> Unit,
    cameraRetryKey: Any?,
    cameraPreview: CameraPreviewSlot,
) {
    val index = page.coerceIn(0, pages.lastIndex)
    Column(modifier = Modifier.fillMaxSize().systemBarsPadding()) {
        OnboardingChrome(page = index, pageCount = pages.size, onBack = onBack, onSkip = onSkip)
        LinearProgressIndicator(
            progress = { (index + 1) / pages.size.toFloat() },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        )
        AnimatedContent(
            targetState = index,
            transitionSpec = {
                val forward = targetState > initialState
                (slideInHorizontally { if (forward) it / 4 else -it / 4 } + fadeIn()) togetherWith
                    (slideOutHorizontally { if (forward) -it / 4 else it / 4 } + fadeOut())
            },
            modifier = Modifier.weight(1f),
            label = "onboarding-page",
        ) { current ->
            when (pages[current]) {
                OnboardingPage.WELCOME -> WelcomePage(onNext = onNext)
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
                )
                OnboardingPage.LOCAL_NETWORK -> LocalNetworkPage(
                    items = items,
                    onAllow = onAllowLocalNetwork,
                    onOpenSettings = onOpenSettings,
                    onNext = onNext,
                )
                OnboardingPage.ALL_SET -> AllSetPage(
                    dashboardUrl = dashboardUrl,
                    dashboardUnprotected = dashboardUnprotected,
                    onStart = onNext,
                )
            }
        }
    }
}

/** Skip on every page; Back appears from the second (the first page's Back is the system's, and it leaves). */
@Composable
private fun OnboardingChrome(page: Int, pageCount: Int, onBack: () -> Unit, onSkip: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (page > 0) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.nav_back))
            }
        } else {
            Spacer(modifier = Modifier.width(48.dp))
        }
        Text(
            text = stringResource(R.string.onboarding_step_counter, page + 1, pageCount),
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        TextButton(onClick = onSkip) { Text(stringResource(R.string.onboarding_skip)) }
    }
}

/**
 * One page: the heading and its content scroll; the actions stay pinned
 * under them, so an exit is on screen whatever the font scale.
 */
@Composable
private fun OnboardingPageScaffold(
    title: String,
    primaryButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    badge: (@Composable () -> Unit)? = null,
    hero: (@Composable () -> Unit)? = null,
    secondaryButton: @Composable () -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier = modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            hero?.invoke()
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // A polite live region: a page change composes a new heading,
                // and TalkBack reads it without a focus grab.
                Text(
                    text = title,
                    style = MaterialTheme.typography.headlineMedium,
                    modifier = Modifier.semantics {
                        heading()
                        liveRegion = LiveRegionMode.Polite
                    },
                )
                badge?.invoke()
            }
            content()
        }
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            primaryButton()
            secondaryButton()
        }
    }
}

@Composable
private fun WideButton(label: String, onClick: () -> Unit) {
    Button(onClick = onClick, modifier = Modifier.fillMaxWidth()) { Text(label) }
}

@Composable
private fun WideOutlinedButton(label: String, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, modifier = Modifier.fillMaxWidth()) { Text(label) }
}

/** The ask page's one primary action, by verdict: the dialog while it still shows, Settings once it never will. */
@Composable
private fun AskButton(verdict: SetupVerdict, allowLabel: String, onAllow: () -> Unit, onOpenSettings: () -> Unit) {
    when (SetupPolicy.action(verdict)) {
        SetupAction.TRY_AGAIN -> WideButton(stringResource(R.string.setup_action_try_again), onAllow)
        SetupAction.OPEN_APP_SETTINGS -> WideButton(stringResource(R.string.setup_action_open_settings), onOpenSettings)
        else -> WideButton(allowLabel, onAllow)
    }
}

@Composable
private fun RequiredBadge() {
    Surface(
        color = MaterialTheme.colorScheme.tertiaryContainer,
        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
        shape = RoundedCornerShape(8.dp),
    ) {
        Text(
            text = stringResource(R.string.onboarding_required),
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            style = MaterialTheme.typography.labelMedium,
        )
    }
}

@Composable
private fun HeroIcon(icon: ImageVector, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier.size(72.dp),
        color = MaterialTheme.colorScheme.primaryContainer,
        shape = RoundedCornerShape(20.dp),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(36.dp),
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
    }
}

/** One numbered step of the welcome page's "how it works". */
@Composable
private fun HowStep(number: Int, text: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Surface(
            modifier = Modifier.size(24.dp),
            color = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            shape = CircleShape,
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(text = number.toString(), style = MaterialTheme.typography.labelSmall)
            }
        }
        Text(text = text, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun WelcomePage(onNext: () -> Unit) {
    OnboardingPageScaffold(
        title = stringResource(R.string.onboarding_welcome_title),
        hero = { HeroIcon(Icons.Default.PhotoCamera) },
        primaryButton = {
            WideButton(stringResource(R.string.onboarding_get_started), onNext)
        },
    ) {
        Text(
            text = stringResource(R.string.onboarding_welcome_body),
            style = MaterialTheme.typography.bodyLarge,
        )
        Text(
            text = stringResource(R.string.onboarding_how_title),
            style = MaterialTheme.typography.titleMedium,
        )
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            HowStep(1, stringResource(R.string.onboarding_how_server))
            HowStep(2, stringResource(R.string.onboarding_how_browser))
            HowStep(3, stringResource(R.string.onboarding_how_control))
        }
        Text(
            text = stringResource(R.string.onboarding_privacy_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private enum class HighlightCard(val titleRes: Int, val bodyRes: Int, val icon: ImageVector) {
    STREAM(R.string.onboarding_feature_stream_title, R.string.onboarding_feature_stream_body, Icons.Default.Videocam),
    CAPTURE(R.string.onboarding_feature_capture_title, R.string.onboarding_feature_capture_body, Icons.Default.PhotoCamera),
    MONITOR(R.string.onboarding_feature_monitor_title, R.string.onboarding_feature_monitor_body, Icons.Default.Visibility),
    CONFIGURE(R.string.onboarding_feature_configure_title, R.string.onboarding_feature_configure_body, Icons.Default.Tune),
}

@Composable
private fun HighlightsPage(onNext: () -> Unit) {
    val pagerState = rememberPagerState(pageCount = { HighlightCard.entries.size })
    val count = HighlightCard.entries.size
    OnboardingPageScaffold(
        title = stringResource(R.string.onboarding_highlights_title),
        primaryButton = {
            val label = if (pagerState.currentPage == count - 1) R.string.onboarding_continue else R.string.onboarding_next
            WideButton(stringResource(label), onNext)
        },
    ) {
        HorizontalPager(
            state = pagerState,
            modifier = Modifier.fillMaxWidth(),
            // Every card composed at once, so the pager's height is the
            // tallest card and the dots never jump between swipes.
            beyondViewportPageCount = count,
        ) { card ->
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                HeroIcon(HighlightCard.entries[card].icon)
                Text(
                    text = stringResource(HighlightCard.entries[card].titleRes),
                    style = MaterialTheme.typography.titleLarge,
                )
                Text(
                    text = stringResource(HighlightCard.entries[card].bodyRes),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        HighlightDots(count = count, current = pagerState.currentPage)
    }
}

/** The pager's position: dots for the eye, "Highlight x of y" for TalkBack and anyone who wants the count. */
@Composable
private fun HighlightDots(count: Int, current: Int) {
    val position = stringResource(R.string.onboarding_highlights_position, current + 1, count)
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.clearAndSetSemantics { contentDescription = position },
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            repeat(count) { index ->
                val active = index == current
                Box(
                    modifier = Modifier
                        .size(if (active) 8.dp else 6.dp)
                        .clip(CircleShape)
                        .background(
                            if (active) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.outlineVariant,
                        ),
                )
            }
        }
        Text(
            text = position,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun CameraPage(
    items: List<SetupItemState>?,
    validation: CameraValidation,
    onAllow: () -> Unit,
    onRetry: () -> Unit,
    onOpenSettings: () -> Unit,
    onNext: () -> Unit,
    cameraRetryKey: Any?,
    cameraPreview: CameraPreviewSlot,
) {
    val verdict = items?.firstOrNull { it.access == SetupAccess.CAMERA }?.verdict ?: SetupVerdict.NOT_ASKED
    val deniedText = when (verdict) {
        SetupVerdict.DENIED -> stringResource(R.string.onboarding_camera_denied)
        SetupVerdict.PERMANENTLY_DENIED -> stringResource(R.string.camera_permission_blocked)
        else -> null
    }
    OnboardingPageScaffold(
        title = stringResource(R.string.onboarding_camera_title),
        badge = { RequiredBadge() },
        primaryButton = {
            when (validation) {
                CameraValidation.Idle -> AskButton(verdict, stringResource(R.string.onboarding_allow_camera), onAllow, onOpenSettings)
                CameraValidation.Opening -> Unit
                CameraValidation.Open -> WideButton(stringResource(R.string.onboarding_continue), onNext)
                CameraValidation.Failed, CameraValidation.Unconfirmed ->
                    WideButton(stringResource(R.string.onboarding_retry), onRetry)
            }
        },
        secondaryButton = {
            // The exit stays on screen while the camera opens too: the page
            // never holds the user hostage to a device.
            if (validation != CameraValidation.Open) {
                WideOutlinedButton(stringResource(R.string.onboarding_continue_without_camera), onNext)
            }
        },
    ) {
        if (validation != CameraValidation.Idle) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color.Black),
            ) {
                cameraPreview(cameraRetryKey)
            }
            CameraValidationLine(validation)
        }
        Text(
            text = stringResource(R.string.onboarding_camera_body),
            style = MaterialTheme.typography.bodyLarge,
        )
        deniedText?.let {
            SetupStatusLine(text = it, icon = Icons.Default.ErrorOutline, tint = MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
private fun CameraValidationLine(validation: CameraValidation) {
    val scheme = MaterialTheme.colorScheme
    when (validation) {
        CameraValidation.Open ->
            SetupStatusLine(stringResource(R.string.onboarding_camera_ready), Icons.Default.CheckCircle, scheme.primary)
        CameraValidation.Failed ->
            SetupStatusLine(stringResource(R.string.onboarding_camera_failed), Icons.Default.ErrorOutline, scheme.error)
        CameraValidation.Unconfirmed ->
            SetupStatusLine(stringResource(R.string.onboarding_camera_unconfirmed), Icons.Default.HelpOutline, scheme.onSurfaceVariant)
        CameraValidation.Opening -> SetupStatusLine(
            text = stringResource(R.string.onboarding_camera_opening),
            icon = null,
            tint = scheme.primary,
        )
        CameraValidation.Idle -> Unit
    }
}

@Composable
private fun LocalNetworkPage(
    items: List<SetupItemState>?,
    onAllow: () -> Unit,
    onOpenSettings: () -> Unit,
    onNext: () -> Unit,
) {
    val verdict = items?.firstOrNull { it.access == SetupAccess.LOCAL_NETWORK }?.verdict ?: SetupVerdict.NOT_ASKED
    val granted = verdict == SetupVerdict.GRANTED
    val scheme = MaterialTheme.colorScheme
    OnboardingPageScaffold(
        title = stringResource(R.string.onboarding_local_network_title),
        badge = { RequiredBadge() },
        primaryButton = {
            if (granted) {
                WideButton(stringResource(R.string.onboarding_continue), onNext)
            } else {
                AskButton(verdict, stringResource(R.string.onboarding_allow_local_network), onAllow, onOpenSettings)
            }
        },
        secondaryButton = {
            if (!granted) {
                WideOutlinedButton(stringResource(R.string.onboarding_continue_without_local_network), onNext)
            }
        },
    ) {
        Text(
            text = stringResource(R.string.onboarding_local_network_body),
            style = MaterialTheme.typography.bodyLarge,
        )
        when (verdict) {
            SetupVerdict.GRANTED ->
                SetupStatusLine(stringResource(R.string.onboarding_local_network_ready), Icons.Default.CheckCircle, scheme.primary)
            SetupVerdict.DENIED ->
                SetupStatusLine(stringResource(R.string.onboarding_local_network_denied), Icons.Default.ErrorOutline, scheme.error)
            SetupVerdict.PERMANENTLY_DENIED ->
                SetupStatusLine(stringResource(R.string.onboarding_local_network_blocked), Icons.Default.ErrorOutline, scheme.error)
            else -> Unit
        }
    }
}

@Composable
private fun AllSetPage(dashboardUrl: String?, dashboardUnprotected: Boolean, onStart: () -> Unit) {
    OnboardingPageScaffold(
        title = stringResource(R.string.onboarding_all_set_title),
        hero = { HeroIcon(Icons.Default.CheckCircle) },
        primaryButton = {
            WideButton(stringResource(R.string.onboarding_start), onStart)
        },
    ) {
        Text(
            text = stringResource(R.string.onboarding_all_set_body),
            style = MaterialTheme.typography.bodyLarge,
        )
        dashboardUrl?.let { url ->
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                shape = RoundedCornerShape(16.dp),
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = stringResource(R.string.onboarding_dashboard_address_label),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    SelectionContainer {
                        Text(text = url, style = MaterialTheme.typography.bodyLarge, fontFamily = FontFamily.Monospace)
                    }
                }
            }
        }
        if (dashboardUnprotected) {
            Text(
                text = stringResource(R.string.onboarding_dashboard_security_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            text = stringResource(R.string.onboarding_optional_later),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
