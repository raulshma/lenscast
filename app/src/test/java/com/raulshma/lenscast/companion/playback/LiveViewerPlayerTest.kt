package com.raulshma.lenscast.companion.playback

import android.app.Application
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException
import com.raulshma.lenscast.companion.client.CompanionApiException
import com.raulshma.lenscast.companion.client.LenscastApiClient
import com.raulshma.lenscast.companion.client.PinVerificationException
import com.raulshma.lenscast.companion.model.CompanionAuthKind
import com.raulshma.lenscast.companion.model.CompanionDevice
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import javax.net.ssl.SSLHandshakeException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LiveViewerPlayerTest {
    @Test
    fun `video only TS rejoins once when the camera resumes audio`() {
        val recovery = TsAudioRecovery()
        repeat(5) { assertFalse(recovery.shouldRejoin(false, false)) }
        repeat(2) { assertFalse(recovery.shouldRejoin(true, false)) }
        assertTrue(recovery.shouldRejoin(true, false))
        repeat(10) { assertFalse(recovery.shouldRejoin(true, false)) }
        assertFalse(recovery.shouldRejoin(null, false))
        assertFalse(recovery.shouldRejoin(true, true))
        repeat(2) { assertFalse(recovery.shouldRejoin(true, false)) }
        assertTrue(recovery.shouldRejoin(true, false))
    }

    @Test
    fun `unknown live buffer durations are not logged as measurements`() {
        assertEquals("unknown", viewerBufferForLog(Long.MAX_VALUE - 100))
        assertEquals("unknown", viewerBufferForLog(Long.MIN_VALUE + 1))
        assertEquals("250", viewerBufferForLog(250))
    }

    @Test
    fun `only a typed RTSP response reaches viewer diagnostics`() {
        assertEquals(503, rtspResponseCode(IOException("outer", IOException("DESCRIBE 503"))))
        assertEquals(404, rtspResponseCode(IOException("SETUP 404")))
        assertEquals(null, rtspResponseCode(IOException("rtsp://private/ 404")))
        assertEquals(null, rtspResponseCode(IOException("PLAY 503 extra")))
    }

    @Test
    fun `temporary inactivity refreshes the port and preserves paired host and sub path`() = kotlinx.coroutines.test.runTest {
        val device = CompanionDevice("cam", "Door", "127.0.0.1", 8080, auth = CompanionAuthKind.BASIC,
            addedAtMs = 0, playbackMode = com.raulshma.lenscast.companion.model.PlaybackMode.SUB)
        var requests = 0
        val uri = resolveRtsp {
            requests++
            viewerRtspUri(device, requests >= 3, "rtsp://untrusted.example:9554/stream", null)
        }
        assertEquals(3, requests)
        assertEquals("rtsp://127.0.0.1:9554/sub", uri.toString())
        assertThrows(RtspUnavailable::class.java) { viewerRtspUri(device, true, "rtsps://host:8554", null) }
        assertThrows(RtspUnavailable::class.java) { viewerRtspUri(device, true, "rtsp://host:99999", null) }
    }

    @Test
    fun `inactive status has bounded retries`() = kotlinx.coroutines.test.runTest {
        var reads = 0
        val failure = runCatching { resolveRtsp { reads++; null } }.exceptionOrNull()
        assertTrue(failure is RtspUnavailable)
        assertEquals(5, reads)
    }

    @Test
    fun `only rendered video extends the stall deadline`() {
        val progress = VideoProgress(0)
        assertFalse(progress.stalled(10_000, 10))
        assertFalse(progress.stalled(24_999, 10))
        assertTrue(progress.stalled(25_000, 10))
        assertTrue(VideoProgress(0).stalled(15_000, 0))
    }

    @Test
    fun `RTSP authentication refusals stop retries but a transient SDP failure retries`() {
        assertEquals(ViewerStatus.AUTH, viewerFailure(IOException("DESCRIBE 401")))
        assertEquals(ViewerStatus.AUTH, viewerFailure(IOException("SETUP 403")))
        assertEquals(ViewerStatus.RETRYING, viewerFailure(IOException("DESCRIBE 503")))
    }

    private fun refusal(code: Int) = IOException(
        InvalidResponseCodeException(
            code, null, null, emptyMap(), DataSpec.Builder().setUri("https://camera/stream.ts").build(), byteArrayOf(),
        ),
    )

    @Test
    fun `missing TS falls back but a dropped stream retries the live edge`() {
        assertTrue(viewerFallback(refusal(404)))
        assertFalse(viewerFallback(refusal(503)))
        assertFalse(viewerFallback(null))
        assertEquals(ViewerStatus.RETRYING, viewerFailure(null))
        assertEquals(ViewerStatus.RETRYING, viewerFailure(IOException()))
    }

    @Test
    fun `identity and credential failures stop without automatic fallback`() {
        for (code in listOf(401, 403)) {
            assertEquals(ViewerStatus.AUTH, viewerFailure(refusal(code)))
            assertFalse(viewerFallback(refusal(code)))
        }
        assertEquals(ViewerStatus.AUTH, viewerFailure(CompanionApiException.Auth()))
        assertEquals(ViewerStatus.AUTH, viewerFailure(CompanionApiException.Forbidden("viewer")))
        assertEquals(ViewerStatus.PIN_MISMATCH, viewerFailure(CompanionApiException.PinMismatch("test")))
        val tls = SSLHandshakeException("handshake")
        assertEquals(ViewerStatus.CERTIFICATE, viewerFailure(tls))
        tls.initCause(PinVerificationException("a", "b"))
        assertEquals(ViewerStatus.PIN_MISMATCH, viewerFailure(IOException(tls)))
    }

    @Test
    fun `a live request keeps read deadlines and cannot follow a camera to another origin`() {
        MockWebServer().use { server ->
            server.start()
            val device = CompanionDevice("cam", "Door", "127.0.0.1", server.port, auth = CompanionAuthKind.BASIC, addedAtMs = 0)
            val api = LenscastApiClient(device) { null }
            val engine = viewerEngine(api)
            assertEquals(0, engine.callTimeoutMillis)
            assertTrue(engine.readTimeoutMillis > 0)
            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "http://localhost:${server.port}/other"))
            engine.newCall(Request.Builder().url(api.tsStreamUrl()).build()).execute().use {
                assertEquals(302, it.code)
            }
            assertThrows(IOException::class.java) {
                engine.newCall(Request.Builder().url("http://localhost:${server.port}/segment.ts").build()).execute()
            }
            assertEquals(1, server.requestCount)
        }
    }
}
