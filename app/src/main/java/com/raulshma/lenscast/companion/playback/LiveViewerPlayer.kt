package com.raulshma.lenscast.companion.playback

import android.content.Context
import android.net.Uri
import androidx.core.net.toUri
import com.raulshma.lenscast.companion.model.CompanionDevice
import com.raulshma.lenscast.companion.model.StoredCredentials
import com.raulshma.lenscast.companion.ui.ViewerLog
import com.raulshma.lenscast.companion.ui.ViewerLog.Stage
import kotlinx.coroutines.CancellationException
import android.os.SystemClock
import androidx.media3.exoplayer.DecoderCounters
import androidx.media3.exoplayer.analytics.AnalyticsListener
import com.raulshma.lenscast.BuildConfig
import com.raulshma.lenscast.companion.model.PlaybackMode
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.raulshma.lenscast.companion.client.LenscastApiClient
import com.raulshma.lenscast.companion.client.hasPinMismatchCause
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import com.raulshma.lenscast.streaming.EncodedStreamPolicy.SubState
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException

private const val TAG = "LiveViewerPlayer"

internal enum class ViewerStatus { CONNECTING, PLAYING, RETRYING, AUTH, CERTIFICATE, PIN_MISMATCH, UNAVAILABLE, FAILED }

internal data class ViewerPlayback(
    val player: Player? = null,
    val status: ViewerStatus = ViewerStatus.CONNECTING,
    val hasAudio: Boolean = false,
    val source: String = "",
)

// Media3 may report an unknown live edge as a sentinel or its arithmetic
// derivative. Neither represents a plausible live player buffer.
internal fun viewerBufferForLog(ms: Long): String =
    if (ms in 0..TimeUnit.HOURS.toMillis(1)) ms.toString() else "unknown"

internal enum class ViewerSource { TS, HLS, RTSP }

// No retry with different credentials or a different scheme. Old cameras
// without /stream.ts can serve their muxed HLS playlist on the same origin.
internal fun viewerFailure(error: Throwable?): ViewerStatus {
    if (error is com.raulshma.lenscast.companion.client.CompanionApiException.PinMismatch) return ViewerStatus.PIN_MISMATCH
    if (error is com.raulshma.lenscast.companion.client.CompanionApiException.Auth ||
        error is com.raulshma.lenscast.companion.client.CompanionApiException.Forbidden) return ViewerStatus.AUTH
    val causes = generateSequence(error) { it.cause }
    return when {
        error?.hasPinMismatchCause() == true -> ViewerStatus.PIN_MISMATCH
        // A generic SSLException can also mean a dropped live socket.
        causes.any { it is SSLHandshakeException || it is SSLPeerUnverifiedException } -> ViewerStatus.CERTIFICATE
        causes.any { it is InvalidResponseCodeException && it.responseCode in listOf(401, 403) } -> ViewerStatus.AUTH
        // Media3 1.11.1 exposes the RTSP response as "METHOD status" in the cause.
        rtspResponseCode(error) in listOf(401, 403) -> ViewerStatus.AUTH
        else -> ViewerStatus.RETRYING
    }
}

internal fun viewerFallback(error: Throwable?): Boolean =
    generateSequence(error) { it.cause }.any {
        (it is InvalidResponseCodeException && it.responseCode in listOf(404, 405, 415, 501)) ||
            (it is PlaybackException && it.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED)
    }

internal fun viewerEngine(api: LenscastApiClient): okhttp3.OkHttpClient {
    val origin = api.tsStreamUrl().toHttpUrl()
    return api.sharedEngine().newBuilder()
        // /stream.ts is endless. Keep the LAN connect/read deadlines, drop
        // only the 12 s overall budget. Never forward pairing secrets to
        // another origin via a redirect or an absolute playlist entry.
        .callTimeout(0, TimeUnit.MILLISECONDS)
        .followRedirects(false)
        .addInterceptor { chain ->
            val url = chain.request().url
            if (url.scheme != origin.scheme || url.host != origin.host || url.port != origin.port) {
                throw IOException("Unexpected viewer media origin")
            }
            chain.proceed(chain.request())
        }.build()
}

// Allow two nominal segments plus playlist refresh jitter. The camera
// publishes whole segments, so a single one can drain before the next poll.
internal fun viewerHlsConfig() = HlsRungConfig.live().copy(
    targetOffsetMs = 5_000,
    minOffsetMs = 4_000,
    bufferForPlaybackMs = 3_000,
    bufferForPlaybackAfterRebufferMs = 3_000,
)

// Extract only a validated response code. Exception text may contain the paired URL.
private val rtspResponse = Regex("(?:OPTIONS|DESCRIBE|SETUP|PLAY|GET_PARAMETER) ([1-5][0-9]{2})")

internal fun rtspResponseCode(error: Throwable?): Int? =
    generateSequence(error) { it.cause }.take(16).filterIsInstance<IOException>().firstNotNullOfOrNull {
        rtspResponse.matchEntire(it.message.orEmpty())?.groupValues?.get(1)?.toInt()
    }

internal class VideoProgress(private var lastMs: Long) {
    private var previous = 0
    fun stalled(nowMs: Long, rendered: Int): Boolean {
        if (rendered > previous) lastMs = nowMs
        previous = rendered
        return nowMs - lastMs >= 15_000
    }
}

// A TS client joining while CameraX owns the microphone can prepare a
// video-only program. Once live audio returns, give Media3 one fresh join
// per outage. A permanently absent track must not cause a reconnect loop.
internal class TsAudioRecovery {
    private var attempted = false
    private var missingSamples = 0

    fun shouldRejoin(cameraAudio: Boolean?, hasTrack: Boolean): Boolean {
        if (cameraAudio != true || hasTrack) {
            if (cameraAudio == false || hasTrack) attempted = false
            missingSamples = 0
            return false
        }
        if (attempted || ++missingSamples < 3) return false
        attempted = true
        return true
    }
}

internal class RtspUnavailable : IOException()

// Only the port comes from status. The host always belongs to the pairing.
internal fun viewerRtspUri(
    device: CompanionDevice,
    active: Boolean,
    advertised: String,
    secret: StoredCredentials?,
): Uri? {
    if (!active || advertised.isBlank()) return null
    val endpoint = advertised.toUri()
    if (endpoint.scheme != "rtsp" || endpoint.port !in 1..65535) throw RtspUnavailable()
    val user = secret?.username?.takeIf { it.isNotEmpty() }
    val login = if (user == null) "" else Uri.encode(user) + ":" + Uri.encode(secret.password) + "@"
    val host = device.host.removeSurrounding("[", "]").let { if (':' in it) "[$it]" else it }
    return Uri.Builder().scheme("rtsp").encodedAuthority(login + host + ":" + endpoint.port)
        .appendPath(if (device.playbackMode == PlaybackMode.SUB) "sub" else "stream").build()
}

internal suspend fun resolveRtsp(read: suspend () -> Uri?): Uri {
    // A resolution restart briefly publishes inactive and clears the URL.
    repeat(5) { attempt ->
        read()?.let { return it }
        if (attempt < 4) delay(250L shl attempt)
    }
    throw RtspUnavailable()
}

/** One clock and one audio sink for the whole view. Never open the separate PCM feed. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal suspend fun playLiveViewer(
    context: Context,
    api: LenscastApiClient,
    audible: () -> Boolean,
    credentials: () -> StoredCredentials?,
    cameraAudio: () -> Boolean?,
    publish: (ViewerPlayback) -> Unit,
) {
    val dataSource = OkHttpDataSource.Factory(viewerEngine(api))
        .setDefaultRequestProperties(api.sharedAuthHeaders())
    val hls = viewerHlsConfig()
    fun createPlayer(source: ViewerSource): ExoPlayer {
        val buffers = DefaultLoadControl.Builder()
        when (source) {
            // Three frames at 24 fps. Keep the larger cushion after a stall.
            ViewerSource.TS -> buffers.setBufferDurationsMs(1_000, 4_000, 125, 500)
            ViewerSource.RTSP -> buffers.setBufferDurationsMs(1_000, 4_000, 250, 500)
            ViewerSource.HLS -> buffers.setBufferDurationsMs(
                hls.minBufferMs.toInt(), hls.maxBufferMs.toInt(),
                hls.bufferForPlaybackMs.toInt(), hls.bufferForPlaybackAfterRebufferMs.toInt(),
            )
        }
        return ExoPlayer.Builder(context, DefaultMediaSourceFactory(dataSource))
            .setLoadControl(buffers.build()).build().also { player ->
                if (BuildConfig.DEBUG) player.addAnalyticsListener(object : AnalyticsListener {
                    override fun onVideoDisabled(eventTime: AnalyticsListener.EventTime, decoderCounters: DecoderCounters) {
                        decoderCounters.ensureUpdated()
                        Log.d(TAG, "$source rendered=${decoderCounters.renderedOutputBufferCount} " +
                            "dropped=${decoderCounters.droppedBufferCount} skipped=${decoderCounters.skippedOutputBufferCount}")
                    }
                })
            }
    }
    val device = api.device()
    var source = when (device.playbackMode) {
        PlaybackMode.RTSP, PlaybackMode.SUB -> ViewerSource.RTSP
        PlaybackMode.HLS -> ViewerSource.HLS
        else -> ViewerSource.TS
    }
    val audioRecovery = TsAudioRecovery()
    var retryMs = 1_000L
    while (currentCoroutineContext().isActive) {
        val startedMs = SystemClock.elapsedRealtime()
        val id = ViewerLog.nextAttempt()
        ViewerLog.record(device.playbackMode, device.useTls, ViewerStatus.CONNECTING)
        fun trace(stage: Stage, ms: Long = SystemClock.elapsedRealtime() - startedMs) =
            ViewerLog.playback(id, source, stage, ms)
        trace(Stage.OPEN)
        val failure = try {
            val rtspUri = if (source == ViewerSource.RTSP) {
                trace(Stage.STATUS)
                resolveRtsp {
                    val streaming = api.getStatus().streaming
                    ViewerLog.cameraSubState(id, SubState.fromWire(streaming.rtspSubState))
                    viewerRtspUri(device, streaming.rtspStreamingActive, streaming.rtspUrl, credentials())
                }
            } else null
            val player = createPlayer(source)
            val ended = CompletableDeferred<Throwable?>()
            val listener = object : Player.Listener {
                private var firstFrame = false
                private var bufferingSinceMs: Long? = null

                override fun onRenderedFirstFrame() {
                    if (firstFrame) return
                    firstFrame = true
                    trace(Stage.FIRST_FRAME)
                    if (BuildConfig.DEBUG) Log.d(TAG, "$source firstFrameMs=${SystemClock.elapsedRealtime() - startedMs}")
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (!firstFrame) return
                    val now = SystemClock.elapsedRealtime()
                    when (playbackState) {
                        Player.STATE_BUFFERING -> {
                            bufferingSinceMs = now
                            trace(Stage.REBUFFER)
                            if (BuildConfig.DEBUG) Log.d(TAG, "$source rebufferMsSinceStart=${now - startedMs} bufferedMs=${viewerBufferForLog(player.totalBufferedDuration)}")
                        }
                        Player.STATE_READY -> bufferingSinceMs?.let { start ->
                            trace(Stage.RECOVERED, now - start)
                            if (BuildConfig.DEBUG) Log.d(TAG, "$source recoveredMs=${now - start} bufferedMs=${viewerBufferForLog(player.totalBufferedDuration)}")
                            bufferingSinceMs = null
                        }
                    }
                }

                override fun onPlayerError(error: PlaybackException) {
                    Log.w(TAG, "Live viewer playback error (${error.errorCodeName})")
                    ended.complete(error)
                }

                override fun onEvents(player: Player, events: Player.Events) {
                    if (player.playbackState == Player.STATE_ENDED) ended.complete(null)
                    if (ended.isCompleted) return
                    val playing = player.isPlaying
                    publish(
                        ViewerPlayback(
                            player,
                            if (playing) ViewerStatus.PLAYING else ViewerStatus.CONNECTING,
                            player.currentTracks.isTypeSelected(C.TRACK_TYPE_AUDIO),
                            source.name,
                        ),
                    )
                }
            }
            try {
                val item = when (source) {
                    ViewerSource.RTSP -> MediaItem.Builder().setUri(checkNotNull(rtspUri))
                    ViewerSource.TS -> MediaItem.Builder()
                        .setUri(api.tsStreamUrl())
                        .setMimeType(MimeTypes.VIDEO_MP2T)
                    ViewerSource.HLS -> MediaItem.Builder()
                        .setUri(api.hlsPlaylistUrl())
                        .setMimeType(MimeTypes.APPLICATION_M3U8)
                        .setLiveConfiguration(
                            MediaItem.LiveConfiguration.Builder()
                                .setTargetOffsetMs(hls.targetOffsetMs)
                                .setMinOffsetMs(hls.minOffsetMs)
                                .setMaxOffsetMs(hls.maxOffsetMs).build(),
                        )
                }
                player.volume = if (audible()) 1f else 0f
                player.addListener(listener)
                publish(ViewerPlayback(player))
                if (source == ViewerSource.RTSP) {
                    player.setMediaSource(RtspMediaSource.Factory().setForceUseRtpTcp(true).createMediaSource(item.build()))
                } else {
                    player.setMediaItem(item.build())
                }
                player.prepare()
                player.play()
                // Audio can keep the timeline moving while the video decoder has frozen.
                val progress = VideoProgress(SystemClock.elapsedRealtime())
                var movingSamples = 0
                var lastRendered = 0
                while (!ended.isCompleted) {
                    withTimeoutOrNull(1_000) { ended.await() }
                    if (ended.isCompleted) break
                    val counters = player.videoDecoderCounters
                    counters?.ensureUpdated()
                    val rendered = counters?.renderedOutputBufferCount ?: 0
                    movingSamples = if (rendered > lastRendered) movingSamples + 1 else 0
                    if (movingSamples >= 3) retryMs = 1_000
                    lastRendered = rendered
                    if (source == ViewerSource.TS && player.isPlaying &&
                        audioRecovery.shouldRejoin(cameraAudio(), player.currentTracks.containsType(C.TRACK_TYPE_AUDIO))
                    ) {
                        Log.d(TAG, "Rejoining video-only TS after camera audio became available")
                        ended.complete(null)
                    }
                    if (progress.stalled(SystemClock.elapsedRealtime(), rendered)) {
                        trace(Stage.STALL)
                        ended.complete(null)
                    }
                }
                trace(Stage.END)
                ended.await()
            } finally {
                player.removeListener(listener)
                val counters = player.videoDecoderCounters
                counters?.ensureUpdated()
                player.release()
                ViewerLog.playback(id, source, Stage.RELEASE, SystemClock.elapsedRealtime() - startedMs,
                    counters?.renderedOutputBufferCount ?: 0, counters?.droppedBufferCount ?: 0)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            e
        }
        val status = if (failure is RtspUnavailable) ViewerStatus.UNAVAILABLE else viewerFailure(failure)
        ViewerLog.record(
            device.playbackMode, device.useTls, status, (failure as? PlaybackException)?.errorCode,
            rtspCode = if (source == ViewerSource.RTSP) rtspResponseCode(failure) else null,
        )
        publish(ViewerPlayback(status = status))
        if (status != ViewerStatus.RETRYING) return
        if (device.playbackMode == PlaybackMode.AUTO && source == ViewerSource.TS && viewerFallback(failure)) {
            source = ViewerSource.HLS
            continue
        }
        delay(retryMs)
        retryMs = (retryMs * 2).coerceAtMost(15_000)
    }
}
