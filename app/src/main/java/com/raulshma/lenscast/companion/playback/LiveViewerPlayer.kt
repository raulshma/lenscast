package com.raulshma.lenscast.companion.playback

import android.content.Context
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
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException

private const val TAG = "LiveViewerPlayer"

internal enum class ViewerStatus { CONNECTING, PLAYING, RETRYING, AUTH, CERTIFICATE, PIN_MISMATCH, UNAVAILABLE }

internal data class ViewerPlayback(
    val player: Player? = null,
    val status: ViewerStatus = ViewerStatus.CONNECTING,
    val hasAudio: Boolean = false,
    val source: String = "",
)

private enum class ViewerSource { TS, HLS, RTSP }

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

/** One clock and one audio sink for the whole view. Never open the separate PCM feed. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal suspend fun playLiveViewer(
    context: Context,
    api: LenscastApiClient,
    audible: () -> Boolean,
    rtspUri: android.net.Uri? = null,
    publish: (ViewerPlayback) -> Unit,
) {
    val dataSource = OkHttpDataSource.Factory(viewerEngine(api))
        .setDefaultRequestProperties(api.sharedAuthHeaders())
    val player = ExoPlayer.Builder(context, DefaultMediaSourceFactory(dataSource))
        .setLoadControl(
            DefaultLoadControl.Builder()
                .setBufferDurationsMs(1_000, 4_000, 250, 500)
                .build(),
        ).build()
    var source = when {
        rtspUri != null -> ViewerSource.RTSP
        api.device().playbackMode == PlaybackMode.HLS -> ViewerSource.HLS
        else -> ViewerSource.TS
    }
    var retryMs = 1_000L
    try {
        while (currentCoroutineContext().isActive) {
            val ended = CompletableDeferred<Throwable?>()
            val listener = object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    com.raulshma.lenscast.companion.ui.ViewerLog.record(
                        api.device().playbackMode, api.device().useTls, ViewerStatus.RETRYING, error.errorCode,
                    )
                    Log.w(TAG, "Live viewer playback error (${error.errorCodeName})")
                    ended.complete(error)
                }

                override fun onEvents(player: Player, events: Player.Events) {
                    if (player.playbackState == Player.STATE_ENDED) ended.complete(null)
                    if (ended.isCompleted) return
                    val playing = player.isPlaying
                    if (playing) retryMs = 1_000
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
                            .setTargetOffsetMs(HlsRungConfig.live().targetOffsetMs).build(),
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
            // A silent BUFFERING stall need not produce a player error.
            // Check progress even when the connection still accepts bytes.
            var previous = player.currentPosition
            while (!ended.isCompleted) {
                withTimeoutOrNull(15_000) { ended.await() }
                val position = player.currentPosition
                if (position == previous) ended.complete(null)
                previous = position
            }
            val failure = ended.await()
            player.removeListener(listener)
            player.stop()
            val status = viewerFailure(failure)
            publish(ViewerPlayback(status = status))
            if (status != ViewerStatus.RETRYING) return
            if (api.device().playbackMode == PlaybackMode.AUTO && source == ViewerSource.TS && viewerFallback(failure)) {
                source = ViewerSource.HLS
                continue
            }
            delay(retryMs)
            retryMs = (retryMs * 2).coerceAtMost(15_000)
        }
    } finally {
        player.release()
    }
}
