package com.raulshma.lenscast.companion.ui

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.core.net.toUri
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.*
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.media3.exoplayer.ExoPlayer
import com.raulshma.lenscast.AppGraph
import com.raulshma.lenscast.R
import com.raulshma.lenscast.companion.console.*
import com.raulshma.lenscast.companion.model.*
import com.raulshma.lenscast.companion.playback.*
import kotlinx.coroutines.*

@Composable
internal fun PlaybackPicker(mode: PlaybackMode, select: (PlaybackMode) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val labels = stringResource(R.string.viewer_modes).split('|')
    Box {
        OutlinedButton(onClick = { expanded = true }) {
            Text(stringResource(R.string.viewer_playback, labels[mode.ordinal]))
        }
        DropdownMenu(expanded, { expanded = false }) {
            PlaybackMode.entries.forEach { option ->
                DropdownMenuItem(text = { Text(labels[option.ordinal]) }, onClick = {
                    select(option)
                    expanded = false
                })
            }
        }
    }
    Text(stringResource(R.string.viewer_mode_note), style = MaterialTheme.typography.bodySmall)
}

// Scope each console to its visible tile, including when paging inside one navigation entry.
@Composable
internal fun rememberViewerConsole(device: CompanionDevice): DeviceConsoleViewModel {
    val context = LocalContext.current.applicationContext
    val app = context as AppGraph
    val owner = remember(device.id) {
        object : ViewModelStoreOwner { override val viewModelStore = ViewModelStore() }
    }
    DisposableEffect(owner) { onDispose { owner.viewModelStore.clear() } }
    val factory = remember(owner) { app.companion.consoleFactory(device.id, context) }
    return viewModel(owner, factory = factory)
}

@Composable
internal fun ViewerFeed(
    device: CompanionDevice,
    console: DeviceConsoleViewModel,
    audible: Boolean,
    retry: Int,
    publish: (ViewerPlayback) -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val app = context as AppGraph
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val mode = device.playbackMode
    val sound by rememberUpdatedState(audible)
    val update by rememberUpdatedState(publish)
    val remote = mode == PlaybackMode.MJPEG || mode == PlaybackMode.WHEP
    var media by remember { mutableStateOf(ViewerPlayback()) }
    LaunchedEffect(media.status) { ViewerLog.record(mode, device.useTls, media.status) }
    val whep by console.whepViewer.collectAsState()
    LaunchedEffect(audible, whep, media.player) {
        media.player?.volume = if (audible) 1f else 0f
        whep?.setAudible(audible)
        if (mode == PlaybackMode.MJPEG && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            if (audible) console.startListen() else console.stopListen()
        }
    }
    LaunchedEffect(device.id, retry, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            update(ViewerPlayback())
            console.activateViewer(mode)
            if (mode == PlaybackMode.MJPEG && sound) console.startListen()
            try {
                if (remote) {
                    console.playback.collect {
                        val status = when (it.phase) {
                            RungPhase.LIVE -> ViewerStatus.PLAYING
                            RungPhase.CONNECTING -> ViewerStatus.CONNECTING
                            RungPhase.FAILED -> ViewerStatus.RETRYING
                        }
                        media = ViewerPlayback(status = status, hasAudio = true, source = it.rung.name)
                        update(media)
                    }
                } else {
                    val api = app.companion.apiClient(device)
                    val rtsp = mode == PlaybackMode.RTSP || mode == PlaybackMode.SUB
                    val uri = if (rtsp) {
                        val streaming = api.getStatus().streaming
                        val endpoint = streaming.rtspUrl.toUri()
                        // Only take the port from status. Never follow an advertised host or downgrade TLS.
                        if (!streaming.rtspStreamingActive || endpoint.scheme != "rtsp" || endpoint.port !in 1..65535) {
                            update(ViewerPlayback(status = ViewerStatus.UNAVAILABLE))
                            return@repeatOnLifecycle
                        }
                        val secret = app.companion.credentials.get(device.id)
                        val user = secret?.username?.takeIf { it.isNotEmpty() }
                        val login = if (user == null) "" else Uri.encode(user) + ":" + Uri.encode(secret.password) + "@"
                        val host = device.host.removeSurrounding("[", "]").let { if (':' in it) "[$it]" else it }
                        Uri.Builder().scheme("rtsp").encodedAuthority(login + host + ":" + endpoint.port)
                            .appendPath(if (mode == PlaybackMode.SUB) "sub" else "stream").build()
                    } else null
                    playLiveViewer(context, api, { sound }, uri) {
                        media = it
                        update(it)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val status = viewerFailure(e)
                ViewerLog.record(mode, device.useTls, status)
                update(ViewerPlayback(status = status))
            } finally {
                console.setActive(false)
                console.dispose()
                media = ViewerPlayback()
            }
        }
    }
    if (remote) RemotePreviewStage(console, Modifier.fillMaxSize(), showOverlays = false)
    else PlayerSurface(media.player, Modifier.fillMaxSize())
}

@Composable
internal fun ViewerActions(console: DeviceConsoleViewModel, onGallery: () -> Unit) {
    val context = LocalContext.current
    val capabilities by console.capabilities.collectAsState()
    val settings by console.settings.collectAsState()
    val recording by console.isRecording.collectAsState()
    val seconds by console.recordingElapsedSeconds.collectAsState()
    val talking by console.talkbackActive.collectAsState()
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    Box(Modifier.size(48.dp).pointerInput(console) {
        detectTapGestures(onPress = {
            if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                permission.launch(Manifest.permission.RECORD_AUDIO)
            } else {
                console.startTalkback()
                try { tryAwaitRelease() } finally { console.stopTalkback() }
            }
        })
    }, contentAlignment = Alignment.Center) {
        Icon(Icons.Default.Mic, stringResource(R.string.viewer_talk), tint = if (talking) Color.Green else Color.White)
    }
    if (capabilities.canControl) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { console.updateZoom(settings.zoomRatio / 1.2f) }) {
                Icon(Icons.Default.ZoomOut, "−", tint = Color.White)
            }
            Text(stringResource(R.string.viewer_zoom_format, settings.zoomRatio), color = Color.White)
            IconButton(onClick = { console.updateZoom(settings.zoomRatio * 1.2f) }) {
                Icon(Icons.Default.ZoomIn, "+", tint = Color.White)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = console::toggleRecording) {
                Icon(if (recording) Icons.Default.Stop else Icons.Default.FiberManualRecord,
                    stringResource(R.string.viewer_record), tint = Color.Red)
            }
            if (recording) Text(stringResource(R.string.viewer_time_format, seconds / 60, seconds % 60), color = Color.White)
        }
        IconButton(onClick = console::onShutterPress) {
            Icon(Icons.Default.PhotoCamera, stringResource(R.string.viewer_photo), tint = Color.White)
        }
        IconButton(onClick = { console.toggleTorch(!settings.torchEnabled) }) {
            Icon(Icons.Default.FlashOn, stringResource(R.string.viewer_led),
                tint = if (settings.torchEnabled) Color.Yellow else Color.White)
        }
    }
    IconButton(onClick = onGallery) {
        Icon(Icons.Default.PhotoLibrary, stringResource(R.string.viewer_browse), tint = Color.White)
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
internal fun StreamDetails(
    device: CompanionDevice, playback: ViewerPlayback, console: DeviceConsoleViewModel, modifier: Modifier,
) {
    val resources = LocalResources.current
    val player = playback.player as? ExoPlayer
    var details by remember(player) { mutableStateOf("") }
    val protocol = when {
        playback.source == "RTSP" -> "RTSP"
        playback.source == "WHEP" -> "WebRTC"
        device.useTls -> "HTTPS"
        else -> "HTTP"
    }
    val secure = protocol == "HTTPS" || protocol == "WebRTC"
    LaunchedEffect(player, playback.source, resources) {
        var lastInput = 0
        var lastRendered = 0
        var previous = 0L
        while (true) {
            val video = player?.videoFormat
            val audio = player?.audioFormat
            val counters = player?.videoDecoderCounters
            counters?.ensureUpdated()
            val frame = console.playback.value.mjpegFrame
            val peer = console.whepViewer.value
            val rtc = if (peer == null) null else withTimeoutOrNull(500) {
                val result = CompletableDeferred<Map<String, Any>>()
                peer.requestVideoStats { result.complete(it) }
                result.await()
            }
            fun metric(key: String) = (rtc?.get(key) as? Number)?.toInt()
            val input = counters?.queuedInputBufferCount ?: frame?.let { it.sequence.toInt() + 1 }
                ?: metric("framesReceived") ?: 0
            val rendered = counters?.renderedOutputBufferCount ?: frame?.decodedCount?.toInt()
                ?: metric("displayedFrames") ?: 0
            val drops = counters?.droppedBufferCount ?: metric("framesDropped") ?: (input - rendered).coerceAtLeast(0)
            val now = android.os.SystemClock.elapsedRealtime()
            val elapsed = (now - previous).coerceAtLeast(1)
            fun rate(delta: Int) = (delta.coerceAtLeast(0) * 1000L / elapsed).toInt()
            details = buildString {
                if (video != null) {
                    val codec = when (video.sampleMimeType) {
                        "video/avc" -> "H.264"
                        "video/hevc" -> "H.265"
                        else -> video.sampleMimeType.orEmpty()
                    }
                    appendLine("$codec · ${video.width}×${video.height}")
                    if (video.bitrate > 0) appendLine("${video.bitrate / 1000} kbps")
                }
                if (audio != null) appendLine("${audio.sampleMimeType} · ${audio.sampleRate} Hz")
                if (frame != null) appendLine("${frame.bitmap.width}×${frame.bitmap.height}")
                if (rtc != null) appendLine("${rtc["codec"]} · ${metric("frameWidth")}×${metric("frameHeight")}")
                val camera = console.viewerCameraStatus
                camera?.analysisSize?.let { appendLine(resources.getString(R.string.viewer_analysis_size, it)) }
                val requested = console.viewerRequestedFps
                val limit = camera?.sessionMaxFps
                if (requested != null && limit != null) {
                    appendLine(resources.getString(R.string.viewer_camera_rates, requested, limit))
                }
                if (input > 0 && previous != 0L) append(resources.getString(R.string.viewer_stats, rate(input - lastInput),
                    rate(rendered - lastRendered), input, drops))
            }
            previous = now
            lastInput = input
            lastRendered = rendered
            delay(1000)
        }
    }
    val security = stringResource(if (secure) R.string.viewer_secure else R.string.viewer_clear)
    val description = listOf(protocol, playback.source, security).distinct().filter(String::isNotBlank).joinToString(" · ")
    Text(description + "\n" + details, modifier.background(Color.Black.copy(alpha = .75f)).padding(12.dp), color = Color.White)
}

@Composable
internal fun CameraGrid(devices: List<CompanionDevice>, back: () -> Unit, open: (String) -> Unit) {
    BackHandler(onBack = back)
    var anchor by rememberSaveable { mutableIntStateOf(0) }
    var speaker by rememberSaveable { mutableStateOf<String?>(null) }
    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()) {
        val columns = if (maxWidth > maxHeight) 2 else 1
        val count = if (columns == 2) 4 else 3
        val pages = devices.chunked(count)
        val page = (anchor / count).coerceAtMost(pages.lastIndex)
        Column(Modifier.pointerInput(page, count, pages.size) {
            var drag = 0f
            detectHorizontalDragGestures(
                onDragStart = { drag = 0f },
                onDragEnd = {
                    val threshold = 56.dp.toPx()
                    if (kotlin.math.abs(drag) > threshold) {
                        anchor = (page + if (drag < 0) 1 else -1).coerceIn(pages.indices) * count
                    }
                },
            ) { _, dx -> drag += dx }
        }) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = back) { Text(stringResource(R.string.companion_title)) }
                Spacer(Modifier.weight(1f))
                TextButton(enabled = page > 0, onClick = { anchor = (page - 1) * count }) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, stringResource(R.string.gallery_previous_item_cd)) }
                Text(stringResource(R.string.gallery_viewer_position, page + 1, pages.size), color = Color.White)
                TextButton(enabled = page < pages.lastIndex, onClick = { anchor = (page + 1) * count }) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, stringResource(R.string.gallery_next_item_cd)) }
            }
            val tiles = pages[page]
            repeat(count / columns) { row ->
                Row(Modifier.weight(1f)) {
                    repeat(columns) { column ->
                        val device = tiles.getOrNull(row * columns + column)
                        Box(Modifier.weight(1f).fillMaxHeight().padding(2.dp)) {
                            if (device != null) key(device.id) {
                                var state by remember { mutableStateOf(ViewerPlayback()) }
                                ViewerFeed(device, rememberViewerConsole(device), device.id == speaker, 0) { state = it }
                                Box(Modifier.fillMaxSize().clickable { open(device.id) })
                                Text(device.name, Modifier.background(Color.Black.copy(alpha = .65f)).padding(6.dp),
                                    color = Color.White, maxLines = 1)
                                if (state.status != ViewerStatus.PLAYING) {
                                    Text(stringResource(if (state.status == ViewerStatus.CONNECTING) R.string.companion_connecting
                                        else R.string.companion_reconnecting), Modifier.align(Alignment.Center), color = Color.White)
                                }
                                if (state.hasAudio) IconButton(onClick = {
                                    speaker = if (speaker == device.id) null else device.id
                                }, modifier = Modifier.align(Alignment.BottomEnd)) {
                                    Icon(Icons.AutoMirrored.Filled.VolumeUp, stringResource(R.string.companion_listen_audio),
                                        tint = if (speaker == device.id) Color.Green else Color.White)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
