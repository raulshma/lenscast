package com.raulshma.lenscast.companion.ui

import android.content.ContentValues
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.raulshma.lenscast.AppGraph
import com.raulshma.lenscast.BuildConfig
import com.raulshma.lenscast.R
import com.raulshma.lenscast.capture.model.CaptureHistory
import com.raulshma.lenscast.capture.model.CaptureType
import com.raulshma.lenscast.companion.model.PlaybackMode
import com.raulshma.lenscast.companion.playback.ViewerSource
import com.raulshma.lenscast.companion.playback.ViewerStatus
import com.raulshma.lenscast.companion.playback.viewerEngine
import com.raulshma.lenscast.streaming.EncodedStreamPolicy.SubState
import kotlinx.coroutines.*
import okhttp3.Request
import java.io.OutputStream
import java.util.concurrent.TimeUnit

/** Only typed diagnostics go into the report. Never log URLs, raw exceptions or camera names. */
internal object ViewerLog {
    private val events = ArrayDeque<String>()

    enum class Stage { OPEN, STATUS, FIRST_FRAME, REBUFFER, RECOVERED, STALL, END, RELEASE }

    private val attempts = java.util.concurrent.atomic.AtomicLong()
    fun nextAttempt() = attempts.incrementAndGet()

    @Synchronized
    fun playback(id: Long, source: ViewerSource, stage: Stage, ms: Long, rendered: Int = 0, dropped: Int = 0) {
        appendEvent("attempt=$id source=${source.name} stage=$stage ms=$ms rendered=$rendered dropped=$dropped")
    }

    @Synchronized
    fun record(mode: PlaybackMode, tls: Boolean, status: ViewerStatus, code: Int? = null, rtspCode: Int? = null) {
        val response = rtspCode?.let { " rtspCode=$it" }.orEmpty()
        appendEvent("mode=$mode apiTLS=$tls status=$status error=${code ?: "-"}$response")
    }

    @Synchronized
    fun cameraSubState(id: Long, state: SubState?) {
        appendEvent("attempt=$id cameraSub=${state?.wireName ?: "unknown"}")
    }

    private fun appendEvent(event: String) {
        if (events.size == 200) events.removeFirst()
        events.addLast("${System.currentTimeMillis()} $event")
    }

    @Synchronized
    fun report(): String = buildString {
        appendLine("LensCast ${BuildConfig.VERSION_NAME} / Android ${Build.VERSION.RELEASE}")
        appendLine("${Build.MANUFACTURER} ${Build.MODEL}")
        events.forEach { appendLine(it) }
    }
}

private data class ExportFile(val name: String, val mime: String, val write: (OutputStream) -> Unit)

@Composable
private fun saveFile(): (ExportFile) -> Unit {
    val context = LocalContext.current.applicationContext
    val resolver = context.contentResolver
    var pending by remember { mutableStateOf<ExportFile?>(null) }
    var busy by remember { mutableStateOf(false) }
    fun write(file: ExportFile, chosen: Uri?) {
        busy = true
        (context as AppGraph).appScope.launch(Dispatchers.IO) {
            val result = runCatching {
                val uri = chosen ?: if (Build.VERSION.SDK_INT >= 29) {
                    checkNotNull(resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
                        put(MediaStore.MediaColumns.MIME_TYPE, file.mime)
                        put(MediaStore.MediaColumns.IS_PENDING, 1)
                    }))
                } else error("No destination")
                try {
                    checkNotNull(resolver.openOutputStream(uri)).use(file.write)
                    if (chosen == null && Build.VERSION.SDK_INT >= 29) {
                        check(resolver.update(uri, ContentValues().apply {
                            put(MediaStore.MediaColumns.IS_PENDING, 0)
                        }, null, null) == 1)
                    }
                } catch (failure: Exception) {
                    if (chosen == null) resolver.delete(uri, null, null)
                    throw failure
                }
            }
            withContext(Dispatchers.Main) {
                busy = false
                val message = if (result.isSuccess) context.getString(R.string.viewer_downloaded, file.name)
                    else context.getString(R.string.viewer_save_failed)
                Toast.makeText(context, message, Toast.LENGTH_LONG).show()
            }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri ->
        val file = pending
        pending = null
        if (uri != null && file != null) write(file, uri)
    }
    return { file ->
        if (!busy && pending == null) {
            if (Build.VERSION.SDK_INT >= 29) write(file, null)
            else {
                pending = file
                picker.launch(file.name)
            }
        }
    }
}

@Composable
internal fun DiagnosticExport() {
    val context = LocalContext.current.applicationContext
    val save = saveFile()
    TextButton(onClick = {
        save(ExportFile("LensCast-${System.currentTimeMillis()}.txt", "text/plain") {
            val manager = (context as AppGraph).streamingManager
            val snapshot = "streaming=${manager.isStreaming.value} web=${manager.isWebStreamActive()} " +
                "mjpegClients=${manager.clientCount.value} rtspHealthy=${manager.isRtspServerHealthy()} " +
                "rtspRunning=${manager.isRtspRunning.value} localSub=${manager.subStreamState()}"
            it.write((ViewerLog.report() + snapshot).toByteArray())
        })
    }) { Text(stringResource(R.string.viewer_logs)) }
}

@Composable
internal fun DownloadCapture(deviceId: String, item: CaptureHistory) {
    val app = LocalContext.current.applicationContext as AppGraph
    val save = saveFile()
    IconButton(onClick = {
        val device = app.companion.roster.find(deviceId) ?: return@IconButton
        val client = app.companion.apiClient(device)
        val mime = android.webkit.MimeTypeMap.getSingleton()
            .getMimeTypeFromExtension(item.fileName.substringAfterLast('.').lowercase())
            ?.takeIf { it.startsWith("image/") || it.startsWith("video/") }
            ?: if (item.type == CaptureType.VIDEO) "video/mp4" else "image/jpeg"
        val name = item.fileName.substringAfterLast('/').substringAfterLast('\\')
        save(ExportFile(name, mime) { output ->
            val request = Request.Builder().url(client.mediaDownloadUrl(item.id)).apply {
                client.sharedAuthHeaders().forEach { (key, value) -> header(key, value) }
            }.build()
            viewerEngine(client).newBuilder().readTimeout(30, TimeUnit.SECONDS).build()
                .newCall(request).execute().use { response ->
                    check(response.code == 200)
                    check(response.body.byteStream().copyTo(output) > 0)
                }
        })
    }) { Icon(Icons.Default.Download, stringResource(R.string.viewer_download), tint = Color.White) }
}
