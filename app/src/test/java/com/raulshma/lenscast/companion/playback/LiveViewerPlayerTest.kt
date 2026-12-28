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
