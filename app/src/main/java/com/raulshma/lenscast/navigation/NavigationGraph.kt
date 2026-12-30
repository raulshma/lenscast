package com.raulshma.lenscast.navigation

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.raulshma.lenscast.AppGraph
import com.raulshma.lenscast.MainActivity
import com.raulshma.lenscast.automation.AutomationScreen
import com.raulshma.lenscast.camera.CameraScreen
import com.raulshma.lenscast.companion.ui.DevicesScreen
import com.raulshma.lenscast.capture.CaptureScreen
import com.raulshma.lenscast.capture.DetectionEventDetailScreen
import com.raulshma.lenscast.capture.DetectionEventsScreen
import com.raulshma.lenscast.companion.ui.LiveViewerScreen
import com.raulshma.lenscast.gallery.GalleryScreen
import com.raulshma.lenscast.gallery.GalleryViewModel
import com.raulshma.lenscast.gallery.MediaViewerScreen
import com.raulshma.lenscast.gallery.ViewerSync
import com.raulshma.lenscast.gallery.ViewerSyncEffect
import com.raulshma.lenscast.gallery.initialIndexFor
import com.raulshma.lenscast.settings.CameraSettingsScreen
import com.raulshma.lenscast.settings.AppSettingsScreen
import com.raulshma.lenscast.onboarding.OnboardingScreen
import com.raulshma.lenscast.onboarding.SetupChecklistScreen
import com.raulshma.lenscast.ui.animation.LocalAnimatedVisibilityScope
import com.raulshma.lenscast.ui.animation.LocalSharedTransitionScope
import com.raulshma.lenscast.update.UpdateNotifier
import androidx.compose.foundation.pager.rememberPagerState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val ENTER_DURATION = 300
private const val EXIT_DURATION = 200

/**
 * The optional-`device` query argument every companion-parameterized
 * destination declares, single-sourced: null (the route without the query
 * arg) selects this phone's local backend, an id the paired device's remote
 * one. The destination reads `backStackEntry.arguments?.getString("device")`,
 * so each route pattern's placeholder must be named `device` too —
 * Navigation binds the query value under the placeholder's name, and the
 * route tests navigate the registered destinations to pin the binding.
 */
internal val deviceNavArgument = navArgument("device") {
    type = NavType.StringType
    nullable = true
    defaultValue = null
}

/**
 * The detection-events destination's optional `unread` query argument: the
 * value `"true"` presets the read-state filter on Unread (the detection
 * notification's deep link); anything else (or absent) opens on All.
 */
internal val detectionUnreadNavArgument = navArgument("unread") {
    type = NavType.StringType
    nullable = true
    defaultValue = null
}

/**
 * The media viewer's issue-#50 review arguments (built with
 * [Routes.viewer]): all string-typed like [deviceNavArgument] so a plain
 * gallery open (absent args) reads null/false and plays from the top.
 */
internal val viewerReviewNavArguments = listOf(
    navArgument("seek") { type = NavType.StringType; nullable = true; defaultValue = null },
    navArgument("origin") { type = NavType.StringType; nullable = true; defaultValue = null },
    navArgument("zone") { type = NavType.StringType; nullable = true; defaultValue = null },
    navArgument("verified") { type = NavType.StringType; nullable = true; defaultValue = null },
    navArgument("audio") { type = NavType.StringType; nullable = true; defaultValue = null },
)

/**
 * The app-settings destination's optional `section` query argument (built
 * with [Routes.appSettings]): null (the route without the query arg) opens
 * the list at its top, a [Routes.APP_SETTINGS] section name lands it on that
 * section. Declared beside [deviceNavArgument] for the same reason.
 */
internal val appSettingsSectionNavArgument = navArgument("section") {
    type = NavType.StringType
    nullable = true
    defaultValue = null
}

private val EmphasizedEasing = CubicBezierEasing(0.2f, 0f, 0f, 1f)
private val DecelerateEasing = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)

// The viewer sync's placed flag stays saveable, as it was when it lived in
// the viewer route as a bare flag.
private val ViewerSyncSaver: Saver<ViewerSync, Boolean> = Saver(
    save = { it.placed },
    restore = { ViewerSync(it) },
)

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun NavigationGraph(viewerMode: Boolean, onSelectMode: (Boolean) -> Unit) {
    val navController = rememberNavController()
    val context = LocalContext.current
    val app = context.applicationContext as AppGraph

    // Only a fresh task auto-opens a camera. Returning to the roster or
    // restoring the navigation stack must never push another player.
    var resumeViewer by rememberSaveable { mutableStateOf(viewerMode) }
    LaunchedEffect(Unit) {
        if (resumeViewer) {
            val id = app.settingsDataStore.viewerDeviceFromDisk()
            if (id != null && withContext(Dispatchers.IO) { app.companion.roster.find(id) != null } &&
                navController.currentDestination?.route == Routes.DEVICES
            ) {
                navController.navigate(Routes.liveViewer(id))
            }
            resumeViewer = false
        }
    }

    // Handle notification deep links
    val activity = context as? MainActivity
    LaunchedEffect(Unit) {
        activity?.navigationEvents?.collect { destination ->
            navController.navigate(destination)
        }
    }

    SharedTransitionLayout {
        CompositionLocalProvider(LocalSharedTransitionScope provides this@SharedTransitionLayout) {
            NavHost(
                navController = navController,
                startDestination = if (viewerMode) Routes.DEVICES else Routes.CAMERA_LOCAL,
                enterTransition = {
                    fadeIn(tween(ENTER_DURATION, easing = DecelerateEasing)) +
                        slideInHorizontally(tween(ENTER_DURATION, easing = DecelerateEasing)) { it }
                },
                exitTransition = {
                    fadeOut(tween(EXIT_DURATION, easing = EmphasizedEasing)) +
                        slideOutHorizontally(tween(EXIT_DURATION, easing = EmphasizedEasing)) { -it / 3 }
                },
                popEnterTransition = {
                    fadeIn(tween(ENTER_DURATION, easing = DecelerateEasing)) +
                        slideInHorizontally(tween(ENTER_DURATION, easing = DecelerateEasing)) { -it / 3 }
                },
                popExitTransition = {
                    fadeOut(tween(EXIT_DURATION, easing = EmphasizedEasing)) +
                        slideOutHorizontally(tween(EXIT_DURATION, easing = EmphasizedEasing)) { it }
                },
            ) {
                composable(
                    Routes.CAMERA,
                    arguments = listOf(deviceNavArgument),
                ) { backStackEntry ->
                    // Null device = the local dashboard (the start-destination
                    // form); an id opens the same dashboard against the paired
                    // device's remote console.
                    val remoteDeviceId = backStackEntry.arguments?.getString("device")
                    CompositionLocalProvider(LocalAnimatedVisibilityScope provides this@composable) {
                        CameraScreen(
                            remoteDeviceId = remoteDeviceId,
                            // The per-camera settings ride the same device
                            // argument: the local dashboard opens this
                            // phone's settings, the console opens the
                            // device's settings document (P6 restored).
                            onNavigateToSettings = { navController.navigate(Routes.settings(remoteDeviceId)) },
                            // The capture tools ride the same device argument:
                            // the local dashboard opens this phone's pipeline,
                            // the console opens the device's capture routes.
                            onNavigateToCapture = { navController.navigate(Routes.capture(remoteDeviceId)) },
                            // The gallery rides the same device argument: the
                            // local dashboard opens the local library, the
                            // console opens the device's remote gallery.
                            onNavigateToGallery = { navController.navigate(Routes.gallery(remoteDeviceId)) },
                            // Remote-only (null on the local dashboard, whose
                            // chrome never offers it): the device's event log.
                            onNavigateToEvents = remoteDeviceId?.let { id ->
                                { navController.navigate(Routes.detectionEvents(id)) }
                            },
                            onUseViewer = { onSelectMode(true) },
                            onNavigateToDevices = {
                                // Remote: the roster is the screen this route
                                // came from — pop back to it (no duplicate
                                // roster push); a deep link with no roster
                                // beneath falls back to pushing it.
                                if (remoteDeviceId == null) {
                                    navController.navigate(Routes.DEVICES)
                                } else if (!navController.popBackStack(Routes.DEVICES, false)) {
                                    navController.navigate(Routes.DEVICES)
                                }
                            },
                            // The Finish-setup card's way in (the card never
                            // shows on a paired device's console).
                            onNavigateToSetup = { navController.navigate(Routes.SETUP) },
                        )
                    }
                }

                composable(Routes.SETUP) {
                    CompositionLocalProvider(LocalAnimatedVisibilityScope provides this@composable) {
                        SetupChecklistScreen(
                            onNavigateBack = { navController.popBackStack() },
                            // The configuration rows open THIS phone's
                            // settings screens, always local — each on the
                            // section its setting lives in.
                            onOpenAppSettings = { section ->
                                navController.navigate(Routes.appSettings(section = section))
                            },
                            onOpenCameraSettings = { navController.navigate(Routes.settings()) },
                            onOpenWelcomeGuide = { navController.navigate(Routes.ONBOARDING) },
                        )
                    }
                }

                composable(Routes.ONBOARDING) {
                    OnboardingScreen(onFinished = { navController.popBackStack() })
                }

                composable(Routes.LIVE_VIEWER) { entry ->
                    val id = requireNotNull(entry.arguments?.getString("device"))
                    LiveViewerScreen(
                        deviceId = id,
                        onBack = { navController.popBackStack() },
                        onDashboard = { navController.navigate(Routes.camera(id)) },
                        onGallery = { navController.navigate(Routes.gallery(id)) },
                        onGrid = {
                            // Return to the grid (issue #48): signal the
                            // Devices entry beneath (its grid state — mode,
                            // anchor, speaker — is the originating one) and
                            // pop; a deep-linked single view with no Devices
                            // beneath pushes it instead.
                            val previous = navController.previousBackStackEntry
                            if (previous?.destination?.route == Routes.DEVICES) {
                                val handle = previous.savedStateHandle
                                handle["openGridSignal"] = (handle.get<Int>("openGridSignal") ?: 0) + 1
                                navController.popBackStack()
                            } else {
                                navController.navigate(Routes.DEVICES) {
                                    launchSingleTop = true
                                }
                                navController.currentBackStackEntry?.savedStateHandle?.set("openGridSignal", 1)
                            }
                        },
                    )
                }

                composable(Routes.DEVICES) { devicesEntry ->
                    CompositionLocalProvider(LocalAnimatedVisibilityScope provides this@composable) {
                        val openGridSignal by devicesEntry.savedStateHandle
                            .getStateFlow("openGridSignal", 0).collectAsStateWithLifecycle()
                        DevicesScreen(
                            onBack = { navController.popBackStack() },
                            viewerMode = viewerMode,
                            onSwitchMode = { onSelectMode(!viewerMode) },
                            openGridSignal = openGridSignal,
                            onOpenDevice = { deviceId ->
                                if (viewerMode) {
                                    app.appScope.launch { app.settingsDataStore.saveViewerDevice(deviceId) }
                                    navController.navigate(Routes.liveViewer(deviceId)) { launchSingleTop = true }
                                } else {
                                    navController.navigate(Routes.camera(deviceId))
                                }
                            },
                        )
                    }
                }

                composable(
                    Routes.SETTINGS,
                    arguments = listOf(deviceNavArgument),
                ) { backStackEntry ->
                    // Null device = this phone's camera settings (the local
                    // store passthrough); an id opens the same screen against
                    // the paired device's settings document.
                    val remoteDeviceId = backStackEntry.arguments?.getString("device")
                    CompositionLocalProvider(LocalAnimatedVisibilityScope provides this@composable) {
                        CameraSettingsScreen(
                            onNavigateBack = { navController.popBackStack() },
                            onNavigateToAppSettings = {
                                navController.navigate(Routes.appSettings(remoteDeviceId))
                            },
                            source = if (remoteDeviceId == null) {
                                app.localSettingsSource
                            } else {
                                app.companion.settingsSource(remoteDeviceId, context.applicationContext)
                            },
                        )
                    }
                }

                composable(
                    Routes.APP_SETTINGS,
                    arguments = listOf(deviceNavArgument, appSettingsSectionNavArgument),
                ) { backStackEntry ->
                    // Null device = this phone's app settings; an id opens the
                    // same screen against the paired device's settings
                    // document, plus its folded diagnostics section.
                    val remoteDeviceId = backStackEntry.arguments?.getString("device")
                    // A named section opens the list on it; none (or a name
                    // the screen doesn't know) opens it at the top.
                    val section = AppSettingsSection.fromRoute(backStackEntry.arguments?.getString("section"))
                    CompositionLocalProvider(LocalAnimatedVisibilityScope provides this@composable) {
                        AppSettingsScreen(
                            onNavigateBack = { navController.popBackStack() },
                            initialSection = section,
                            // The entry rows ride the same device argument:
                            // the local screen opens this phone's log/rules,
                            // the remote screen the device's.
                            onOpenEventLog = { navController.navigate(Routes.detectionEvents(remoteDeviceId)) },
                            onOpenAutomation = { navController.navigate(Routes.automation(remoteDeviceId)) },
                            // The checklist is a local-only route: no entry
                            // row on a paired device's settings.
                            onOpenSetup = if (remoteDeviceId == null) {
                                { navController.navigate(Routes.SETUP) }
                            } else {
                                null
                            },
                            source = if (remoteDeviceId == null) {
                                app.localSettingsSource
                            } else {
                                app.companion.settingsSource(remoteDeviceId, context.applicationContext)
                            },
                            diagnostics = remoteDeviceId?.let {
                                app.companion.settingsDiagnostics(it)
                            },
                            // The local audit section: this phone's own trail,
                            // only on the local backend.
                            audit = if (remoteDeviceId == null) app.localAuditSource else null,
                            // The detection entry's unread badge rides the same
                            // device argument as the log route itself.
                            eventUnreadCount = if (remoteDeviceId == null) {
                                app.localEventsSource.unreadCount
                            } else {
                                app.companion.eventsSource(remoteDeviceId).unreadCount
                            },
                        )
                    }
                }

                composable(
                    Routes.AUTOMATION,
                    arguments = listOf(deviceNavArgument),
                ) { backStackEntry ->
                    // Null device = this phone's rules; an id opens the same
                    // editor against the paired device's automation document.
                    val remoteDeviceId = backStackEntry.arguments?.getString("device")
                    CompositionLocalProvider(LocalAnimatedVisibilityScope provides this@composable) {
                        AutomationScreen(
                            source = if (remoteDeviceId == null) {
                                app.localAutomationSource
                            } else {
                                app.companion.automationSource(remoteDeviceId)
                            },
                            onNavigateBack = { navController.popBackStack() },
                        )
                    }
                }

                composable(
                    Routes.CAPTURE,
                    arguments = listOf(deviceNavArgument),
                ) { backStackEntry ->
                    // Null device = this phone's pipeline; an id drives the
                    // same screen against the paired device's capture routes.
                    val remoteDeviceId = backStackEntry.arguments?.getString("device")
                    CompositionLocalProvider(LocalAnimatedVisibilityScope provides this@composable) {
                        CaptureScreen(
                            source = if (remoteDeviceId == null) {
                                app.localCaptureSource
                            } else {
                                app.companion.captureSource(remoteDeviceId)
                            },
                            onNavigateBack = { navController.popBackStack() },
                        )
                    }
                }

                composable(
                    Routes.DETECTION_EVENTS,
                    arguments = listOf(deviceNavArgument, detectionUnreadNavArgument),
                ) { backStackEntry ->
                    val remoteDeviceId = backStackEntry.arguments?.getString("device")
                    // The notification deep link presets the Unread facet.
                    val presetUnread = backStackEntry.arguments?.getString("unread") == "true"
                    CompositionLocalProvider(LocalAnimatedVisibilityScope provides this@composable) {
                        DetectionEventsScreen(
                            source = if (remoteDeviceId == null) {
                                app.localEventsSource
                            } else {
                                app.companion.eventsSource(remoteDeviceId)
                            },
                            suppressedSource = if (remoteDeviceId == null) {
                                app.localSuppressedSource
                            } else {
                                app.companion.suppressedSource(remoteDeviceId)
                            },
                            presetUnread = presetUnread,
                            onNavigateBack = { navController.popBackStack() },
                            onOpenEvent = { eventId ->
                                navController.navigate(Routes.detectionEventDetail(eventId, remoteDeviceId))
                            },
                            onOpenMedia = { mediaId ->
                                navController.navigate(
                                    Routes.viewer(resolveViewerMediaId(app, remoteDeviceId, mediaId), remoteDeviceId),
                                )
                            },
                        )
                    }
                }

                composable(
                    Routes.DETECTION_EVENT_DETAIL,
                    arguments = listOf(deviceNavArgument),
                ) { backStackEntry ->
                    val eventId = backStackEntry.arguments?.getString("eventId") ?: ""
                    val remoteDeviceId = backStackEntry.arguments?.getString("device")
                    CompositionLocalProvider(LocalAnimatedVisibilityScope provides this@composable) {
                        DetectionEventDetailScreen(
                            source = if (remoteDeviceId == null) {
                                app.localEventsSource
                            } else {
                                app.companion.eventsSource(remoteDeviceId)
                            },
                            eventId = eventId,
                            onNavigateBack = { navController.popBackStack() },
                            onOpenMedia = { mediaId ->
                                navController.navigate(
                                    Routes.viewer(resolveViewerMediaId(app, remoteDeviceId, mediaId), remoteDeviceId),
                                )
                            },
                        )
                    }
                }

                composable(
                    Routes.GALLERY,
                    arguments = listOf(deviceNavArgument),
                    enterTransition = {
                        fadeIn(tween(ENTER_DURATION, easing = DecelerateEasing)) +
                            slideInHorizontally(tween(ENTER_DURATION, easing = DecelerateEasing)) { it }
                    },
                    exitTransition = {
                        fadeOut(tween(EXIT_DURATION, easing = EmphasizedEasing)) +
                            slideOutHorizontally(tween(EXIT_DURATION, easing = EmphasizedEasing)) { -it / 3 }
                    },
                ) { backStackEntry ->
                    val remoteDeviceId = backStackEntry.arguments?.getString("device")
                    CompositionLocalProvider(LocalAnimatedVisibilityScope provides this@composable) {
                        GalleryScreen(
                            source = if (remoteDeviceId == null) {
                                app.localGallerySource
                            } else {
                                app.companion.gallerySource(remoteDeviceId)
                            },
                            onNavigateBack = { navController.popBackStack() },
                            // The viewer carries the device argument along so
                            // a remote gallery's tap-through pages the same
                            // remote items.
                            onViewMedia = { mediaId ->
                                navController.navigate(Routes.viewer(mediaId, remoteDeviceId))
                            },
                            onNavigateToTimeline = {
                                navController.navigate(Routes.timeline(remoteDeviceId))
                            },
                        )
                    }
                }

                composable(
                    Routes.TIMELINE,
                    arguments = listOf(deviceNavArgument),
                ) { backStackEntry ->
                    val remoteDeviceId = backStackEntry.arguments?.getString("device")
                    CompositionLocalProvider(LocalAnimatedVisibilityScope provides this@composable) {
                        com.raulshma.lenscast.gallery.RecordingTimelineScreen(
                            source = if (remoteDeviceId == null) {
                                app.localGallerySource
                            } else {
                                app.companion.gallerySource(remoteDeviceId)
                            },
                            onNavigateBack = { navController.popBackStack() },
                            onOpenMedia = { request ->
                                navController.navigate(
                                    Routes.viewer(
                                        mediaId = request.mediaId,
                                        deviceId = remoteDeviceId,
                                        seekOffsetMs = request.seekOffsetMs,
                                        playbackOriginMs = request.playbackOriginMs,
                                        verified = request.verified,
                                        hasAudio = request.hasAudio,
                                        zoneId = request.zoneId,
                                    ),
                                )
                            },
                        )
                    }
                }

                composable(
                    Routes.VIEWER,
                    arguments = listOf(deviceNavArgument) + viewerReviewNavArguments,
                    enterTransition = { fadeIn(tween(ENTER_DURATION, easing = DecelerateEasing)) },
                    exitTransition = { fadeOut(tween(EXIT_DURATION, easing = EmphasizedEasing)) },
                    popEnterTransition = { fadeIn(tween(ENTER_DURATION, easing = DecelerateEasing)) },
                    popExitTransition = { fadeOut(tween(EXIT_DURATION, easing = EmphasizedEasing)) },
                ) { backStackEntry ->
                    val mediaId = backStackEntry.arguments?.getString("mediaId") ?: ""
                    val remoteDeviceId = backStackEntry.arguments?.getString("device")
                    // One source for this viewer route: the remote one is
                    // cached per device, so the viewer's ViewModel pages the
                    // same list the gallery grid had — the pager index
                    // carries over.
                    val gallerySource = if (remoteDeviceId == null) {
                        app.localGallerySource
                    } else {
                        app.companion.gallerySource(remoteDeviceId)
                    }
                    val galleryViewModel: GalleryViewModel = viewModel(
                        // The viewer's instance never flushes on clear (the
                        // grid's undo window must survive this route's pop).
                        factory = GalleryViewModel.Factory(gallerySource, flushOnCleared = false)
                    )
                    // The viewer route owns its loading: no grid composes
                    // beneath it to drive refreshOnEntry or the scroll-end
                    // trigger, and a process-death restore hands it a fresh
                    // source holding only page 0 — this pages until the routed
                    // id is loaded (loadMore only; never a reset that would
                    // wipe the accumulated pages under the pager).
                    LaunchedEffect(mediaId) {
                        galleryViewModel.pageUntilFound(mediaId)
                    }
                    // The viewer's list excludes staged (pending-undo) deletes,
                    // so a staged delete advances the pager like a real one.
                    val allItems by galleryViewModel.viewerItems.collectAsState()

                    val initialIndex = initialIndexFor(allItems, mediaId)
                    val pagerState = rememberPagerState(
                        initialPage = initialIndex,
                        pageCount = { allItems.size },
                    )

                    // The resync choreography is ViewerSync's: it owns the
                    // placed one-shot (first placement jumps, later resyncs
                    // animate) and the delete-time pop verdict; this route
                    // only executes the effects it returns.
                    val viewerSync = rememberSaveable(saver = ViewerSyncSaver) { ViewerSync() }
                    LaunchedEffect(allItems) {
                        viewerSync.reduce(allItems, mediaId, pagerState.currentPage)?.let { effect ->
                            when (effect) {
                                is ViewerSyncEffect.JumpTo -> pagerState.scrollToPage(effect.index)
                                is ViewerSyncEffect.AnimateTo -> pagerState.animateScrollToPage(effect.index)
                                is ViewerSyncEffect.Pop -> navController.popBackStack()
                            }
                        }
                    }

                    // The timeline review jump, when this open came from
                    // the timeline screen: exact seek offset, clock origin,
                    // verified verdict and audio presence. Absent on every
                    // plain gallery/event open (plays from the top).
                    val seekOffsetMs = backStackEntry.arguments?.getString("seek")?.toLongOrNull()
                    val playbackOriginMs = backStackEntry.arguments?.getString("origin")?.toLongOrNull()
                    val playbackVerified = backStackEntry.arguments?.getString("verified") == "true"
                    val reviewHasAudio = when (backStackEntry.arguments?.getString("audio")) {
                        "true" -> true
                        "false" -> false
                        else -> null
                    }

                    CompositionLocalProvider(LocalAnimatedVisibilityScope provides this@composable) {
                        MediaViewerScreen(
                            allItems = allItems,
                            initialMediaId = mediaId,
                            pagerState = pagerState,
                            seekOffsetMs = seekOffsetMs,
                            playbackOriginMs = playbackOriginMs,
                            playbackVerified = playbackVerified,
                            hasAudio = reviewHasAudio,
                            cameraZoneId = backStackEntry.arguments?.getString("zone"),
                            source = gallerySource,
                            remoteDeviceId = remoteDeviceId,
                            onNavigateBack = { navController.popBackStack() },
                            onDelete = { id ->
                                // The dialog confirmed against its snapshotted
                                // id — the item the user saw, even if the list
                                // moved under the open dialog.
                                val currentIdx = pagerState.currentPage
                                galleryViewModel.deleteItem(id)
                                // The pager lands on the delete-fallback neighbor
                                // through the resync effect; pop only when the
                                // gallery is now empty.
                                if (viewerSync.onDelete(currentIdx, allItems.size) == ViewerSyncEffect.Pop) {
                                    navController.popBackStack()
                                }
                            },
                            onToggleFavorite = { id -> galleryViewModel.toggleFavorite(id) },
                        )
                    }
                }
            }
        }
    }
}

/**
 * The viewer resolves media by capture-history id on this phone, while a
 * detection event's clip names its MediaStore number — the same dual
 * id-space the web media route resolves server-side. Locally, map the
 * numeric clip id back to its history entry here; a photo id (already a
 * history id) and any remote-device id pass through untouched (the
 * remote media route resolves both spaces itself).
 */
private fun resolveViewerMediaId(
    app: com.raulshma.lenscast.AppGraph,
    remoteDeviceId: String?,
    mediaId: String,
): String {
    if (remoteDeviceId != null) return mediaId
    val numeric = mediaId.toLongOrNull() ?: return mediaId
    return app.captureHistoryStore.history.value.firstOrNull { entry ->
        com.raulshma.lenscast.capture.DetectionEvent.clipMediaIdFromContentUri(entry.filePath) == numeric
    }?.id ?: mediaId
}
