package com.raulshma.lenscast.companion.ui

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.raulshma.lenscast.AppGraph
import com.raulshma.lenscast.R
import com.raulshma.lenscast.companion.console.PlayerSurface
import com.raulshma.lenscast.companion.playback.ViewerPlayback
import com.raulshma.lenscast.companion.playback.ViewerStatus
import com.raulshma.lenscast.companion.playback.playLiveViewer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun LiveViewerScreen(deviceId: String, onBack: () -> Unit, onDashboard: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as AppGraph
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var name by remember(deviceId) { mutableStateOf("") }
    var playback by remember(deviceId) { mutableStateOf(ViewerPlayback()) }
    var audible by rememberSaveable(deviceId) { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    var controls by rememberSaveable { mutableStateOf(true) }

    LaunchedEffect(deviceId, lifecycle, retry) {
        // Stop as soon as navigation leaves this entry, even if the
        // transition keeps its composition alive behind the dashboard.
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val api = withContext(Dispatchers.IO) {
                app.companion.roster.find(deviceId)?.let { device ->
                    // Prime the encrypted credential cache off the main thread.
                    app.companion.credentials.get(deviceId)
                    app.companion.apiClient(device)
                }
            }
            if (api == null) {
                onBack()
                return@repeatOnLifecycle
            }
            name = api.device().name
            try {
                playLiveViewer(context.applicationContext, api, { audible }) { playback = it }
            } finally {
                playback = playback.copy(player = null)
            }
        }
    }
    val playing = playback.status == ViewerStatus.PLAYING
    val visible = controls || !playing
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
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        PlayerSurface(playback.player, Modifier.fillMaxSize())
        Box(
            Modifier.fillMaxSize().clickable(
                enabled = playing,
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
                IconButton(onClick = onDashboard) {
                    Icon(Icons.Default.Tune, stringResource(R.string.viewer_dashboard), tint = Color.White)
                }
            }
            if (!playing) {
                Column(
                    Modifier.align(Alignment.Center).safeDrawingPadding().padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    val message = when (playback.status) {
                        ViewerStatus.AUTH -> R.string.companion_live_control_auth
                        ViewerStatus.PIN_MISMATCH -> R.string.companion_pair_error_pin
                        ViewerStatus.CERTIFICATE -> R.string.companion_pair_error_tls
                        ViewerStatus.RETRYING -> R.string.companion_reconnecting
                        else -> R.string.companion_connecting
                    }
                    Text(stringResource(message), color = Color.White)
                    if (playback.status != ViewerStatus.CONNECTING) {
                        Button(onClick = { retry++ }) { Text(stringResource(R.string.onboarding_retry)) }
                    }
                }
            } else {
                Row(
                    Modifier.align(Alignment.BottomEnd).safeDrawingPadding().padding(16.dp)
                        .background(Color.Black.copy(alpha = 0.66f), CircleShape),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (!playback.hasAudio) {
                        Text(stringResource(R.string.viewer_no_audio), Modifier.padding(16.dp), color = Color.White)
                    } else {
                        IconButton(onClick = {
                            audible = !audible
                            playback.player?.volume = if (audible) 1f else 0f
                        }) {
                            Icon(
                                if (audible) Icons.AutoMirrored.Filled.VolumeUp else Icons.AutoMirrored.Filled.VolumeOff,
                                stringResource(if (audible) R.string.companion_stop_audio else R.string.companion_listen_audio),
                                tint = Color.White,
                            )
                        }
                    }
                }
            }
        }
    }
}
