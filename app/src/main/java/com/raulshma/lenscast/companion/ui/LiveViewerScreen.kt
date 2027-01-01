package com.raulshma.lenscast.companion.ui

import androidx.activity.compose.LocalActivity
import androidx.compose.material.icons.filled.Info
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.raulshma.lenscast.AppGraph
import com.raulshma.lenscast.R
import com.raulshma.lenscast.companion.model.PlaybackMode
import com.raulshma.lenscast.companion.playback.ViewerPlayback
import com.raulshma.lenscast.companion.playback.ViewerStatus
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun LiveViewerScreen(deviceId: String, onBack: () -> Unit, onDashboard: () -> Unit, onGallery: () -> Unit, onGrid: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as AppGraph
    val saved = remember(deviceId) { app.companion.roster.find(deviceId) }
    var useMain by remember(deviceId) { mutableStateOf(false) }
    val device = if (useMain) saved?.copy(playbackMode = PlaybackMode.RTSP) else saved
    if (device == null) {
        LaunchedEffect(Unit) { onBack() }
        return
    }
    val name = device.name
    val console = rememberViewerConsole(device)
    var playback by remember(deviceId) { mutableStateOf(ViewerPlayback()) }
    var audible by rememberSaveable(deviceId) { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    var controls by rememberSaveable { mutableStateOf(true) }
    var info by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(console) {
        kotlinx.coroutines.coroutineScope {
            launch {
                console.consoleEvents.collect { event ->
                    if (event is com.raulshma.lenscast.companion.console.ConsoleEvent.Notice) {
                        android.widget.Toast.makeText(context, event.resId, android.widget.Toast.LENGTH_SHORT).show()
                    }
                }
            }
            launch {
                console.captureFlashEvents.collect {
                    android.widget.Toast.makeText(context, R.string.viewer_saved_remote, android.widget.Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
    val showControls = showPlaybackControls(playback)
    val visible = controls || !showControls
    val talking by console.talkbackActive.collectAsState()
    // A hold never outlives its screen or its foreground residency
    // (issue #48): pause/stop and exit both end the transmission; a new
    // hold always starts from a fresh press.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, console) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) {
                console.stopTalkback()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            console.stopTalkback()
        }
    }
    val view = LocalView.current
    val window = LocalActivity.current?.window
    DisposableEffect(view, window, visible) {
        val bars = window?.let { WindowCompat.getInsetsController(it, view) }
        val behavior = bars?.systemBarsBehavior
        if (!visible && bars != null) {
            bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            bars.hide(WindowInsetsCompat.Type.systemBars())
        }
        onDispose {
            if (!visible && bars != null && behavior != null) {
                bars.show(WindowInsetsCompat.Type.systemBars())
                bars.systemBarsBehavior = behavior
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black)) {
        val portrait = maxWidth < maxHeight
        ViewerFeed(device, console, audible, retry) { playback = it }
        if (info) StreamDetails(device, playback, console, Modifier.align(Alignment.CenterStart))
        Box(
            Modifier.fillMaxSize().pointerInput(console) {
                detectTransformGestures { _, _, factor, _ ->
                    if (factor != 1f && console.capabilities.value.canControl) {
                        console.updateZoom(console.settings.value.zoomRatio * factor)
                    }
                }
            }.clickable(
                enabled = showControls,
                onClickLabel = stringResource(if (visible) R.string.viewer_hide_controls else R.string.viewer_show_controls),
            ) { controls = !controls },
        )
        if (visible) {
            Row(
                Modifier.fillMaxWidth().background(Color.Black.copy(alpha = 0.66f)).safeDrawingPadding(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.companion_title), tint = Color.White)
                }
                Text(
                    name, Modifier.weight(1f), color = Color.White, style = MaterialTheme.typography.titleMedium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                IconButton(onClick = { info = !info }) {
                    Icon(Icons.Default.Info, stringResource(R.string.viewer_details), tint = Color.White)
                }
                IconButton(onClick = onGrid) {
                    Icon(Icons.Default.GridView, stringResource(R.string.viewer_grid), tint = Color.White)
                }
                IconButton(onClick = onDashboard) {
                    Icon(Icons.Default.Tune, stringResource(R.string.viewer_dashboard), tint = Color.White)
                }
            }
            if (!showControls) {
                Column(
                    Modifier.align(Alignment.Center).safeDrawingPadding().padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    val message = when (playback.status) {
                        ViewerStatus.AUTH -> R.string.companion_live_control_auth
                        ViewerStatus.PIN_MISMATCH -> R.string.companion_pair_error_pin
                        ViewerStatus.CERTIFICATE -> R.string.companion_pair_error_tls
                        ViewerStatus.UNAVAILABLE -> R.string.viewer_rtsp_unavailable
                        ViewerStatus.FAILED -> R.string.companion_rung_failed
                        ViewerStatus.RETRYING -> R.string.companion_reconnecting
                        else -> R.string.companion_connecting
                    }
                    if (device.playbackMode == PlaybackMode.SUB && playback.status == ViewerStatus.RETRYING) {
                        // Main can require much more bandwidth. Only switch at the viewer's request,
                        // leave the saved mode intact, and keep retrying Sub until they choose.
                        Text(stringResource(R.string.viewer_sub_unavailable), color = Color.White)
                        Button(onClick = { useMain = true }) {
                            Text(stringResource(R.string.viewer_try_main))
                        }
                    } else {
                        Text(stringResource(message), color = Color.White)
                    }
                    if (playback.status != ViewerStatus.CONNECTING && playback.status != ViewerStatus.RETRYING) {
                        Button(onClick = { retry++ }) { Text(stringResource(R.string.onboarding_retry)) }
                    }
                }
            } else {
                FlowRow(
                    Modifier.align(Alignment.BottomCenter).safeDrawingPadding().padding(8.dp)
                        .background(Color.Black.copy(alpha = 0.66f), RoundedCornerShape(24.dp)),
                    horizontalArrangement = Arrangement.Center,
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    if (!playback.hasAudio) {
                        Text(stringResource(R.string.viewer_no_audio), Modifier.padding(16.dp), color = Color.White)
                    } else {
                        IconButton(onClick = {
                            audible = !audible
                            playback.player?.volume = if (audible && !talking) 1f else 0f
                        }) {
                            Icon(
                                if (audible) Icons.AutoMirrored.Filled.VolumeUp else Icons.AutoMirrored.Filled.VolumeOff,
                                stringResource(if (audible) R.string.companion_stop_audio else R.string.companion_listen_audio),
                                tint = Color.White,
                            )
                        }
                    }
                    ViewerActions(console, onGallery)
                }
            }
        }
        // The hold target (issue #48): ONE instance, mounted OUTSIDE the
        // controls conditional at a stable bottom-center anchor — large
        // (72 dp) in portrait, compact (48 dp) in landscape, always just
        // above where the action row sits. Visible while playing and kept
        // mounted for the whole hold whenever [talking] (across buffering
        // and control reflow), so a sustained press is never cut by a
        // UI-state change in either orientation.
        if ((visible && showControls) || talking) {
            PushToTalkButton(
                console,
                large = portrait,
                modifier = Modifier.align(Alignment.BottomCenter).safeDrawingPadding()
                    .padding(bottom = if (portrait) 88.dp else 72.dp),
            )
        }
    }
}

@Composable
internal fun showPlaybackControls(playback: ViewerPlayback): Boolean {
    // A short buffer underrun should not reveal the system bars and resize the video.
    val playing = playback.status == ViewerStatus.PLAYING
    if (playback.player == null) return playing
    var keepControls by remember(playback.player) { mutableStateOf(false) }
    LaunchedEffect(playback.player, playback.status) {
        if (keepControls && playback.status == ViewerStatus.CONNECTING) delay(650)
        keepControls = playing
    }
    return playing || (keepControls && playback.status == ViewerStatus.CONNECTING)
}
