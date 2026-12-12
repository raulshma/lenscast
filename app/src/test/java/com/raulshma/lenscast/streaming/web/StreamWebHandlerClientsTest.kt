package com.raulshma.lenscast.streaming.web

import com.raulshma.lenscast.core.AppJson
import com.raulshma.lenscast.core.StreamDefaults
import com.raulshma.lenscast.streaming.RtspClientDescriptor
import com.raulshma.lenscast.streaming.StreamingManager
import com.raulshma.lenscast.streaming.StreamingSession
import com.raulshma.lenscast.streaming.model.RtspClientDto
import com.raulshma.lenscast.streaming.model.StreamClientsResponseDto
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `StreamWebHandler.listClients` over a mocked manager seam: one
 * connect-info snapshot carries every lane's count, so the fixture gives
 * each lane a distinct count within 1..8 — any lane swap (including
 * `h264Count`, whose source is the non-obvious `wsVideoClients`) changes
 * the decoded payload. Neither client list has size 1 or 3/4, so deriving
 * `httpCount`/`rtspCount` from a list size also fails. The two RTSP
 * descriptors differ in every field, with `playing` true/false across the
 * pair and non-zero `framesSent` on both, so dropping either field to its
 * DTO default (`false`/`0`) fails. `maxHttp` is not part of
 * [StreamingManager.ConnectInfo] — the handler publishes
 * [StreamDefaults.MAX_HTTP_CLIENTS] directly, pinned here at 8.
 */
class StreamWebHandlerClientsTest {

    private val manager: StreamingManager = mockk(relaxed = true)
    private val session: StreamingSession = mockk(relaxed = true)

    @Test
    fun `listClients maps every lane count and every rtsp client field from the snapshot`() {
        every { manager.getConnectInfo() } returns StreamingManager.ConnectInfo(
            httpUrl = "http://192.0.2.1:8911/",
            audioUrl = "http://192.0.2.1:8911/audio",
            hlsUrl = "http://192.0.2.1:8911/hls/playlist.m3u8",
            rtspUrl = "rtsp://192.0.2.1:8554/stream",
            httpClients = 3,
            rtspClients = 4,
            whepClients = 5,
            wsVideoClients = 6,
            hlsClients = 7,
            rtmpClients = 8,
            whipClients = 1,
            srtClients = 2,
        )
        every { manager.getHttpClientIds() } returns listOf("mjpeg_alpha", "mjpeg_beta")
        every { manager.getHttpClientAddresses() } returns mapOf("mjpeg_alpha" to "192.0.2.10", "mjpeg_beta" to "198.51.100.25")
        every { manager.getRtspClients() } returns listOf(
            RtspClientDescriptor(
                id = "rtsp-session-alpha",
                remoteAddress = "192.0.2.10:51111",
                connectedAtMs = 1_700_000_000_111,
                transport = "RTP/AVP/TCP;interleaved",
                media = listOf("video", "audio"),
                playing = true,
                framesSent = 123_456,
            ),
            RtspClientDescriptor(
                id = "rtsp-session-beta",
                remoteAddress = "192.0.2.20:52222",
                connectedAtMs = 1_700_000_999_222,
                transport = "RTP/AVP/UDP;unicast",
                media = listOf("video", "audio", "sub"),
                playing = false,
                framesSent = 7,
            ),
        )

        val decoded = AppJson.moshi.adapter(StreamClientsResponseDto::class.java)
            .fromJson(StreamWebHandler(manager, session).listClients())!!

        // Whole-object equality first…
        assertEquals(
            StreamClientsResponseDto(
                httpClients = listOf("mjpeg_alpha", "mjpeg_beta"),
                httpCount = 3,
                rtspCount = 4,
                maxHttp = StreamDefaults.MAX_HTTP_CLIENTS,
                rtspClients = listOf(
                    RtspClientDto(
                        id = "rtsp-session-alpha",
                        remoteAddress = "192.0.2.10:51111",
                        connectedAtMs = 1_700_000_000_111,
                        transport = "RTP/AVP/TCP;interleaved",
                        media = listOf("video", "audio"),
                        playing = true,
                        framesSent = 123_456,
                    ),
                    RtspClientDto(
                        id = "rtsp-session-beta",
                        remoteAddress = "192.0.2.20:52222",
                        connectedAtMs = 1_700_000_999_222,
                        transport = "RTP/AVP/UDP;unicast",
                        media = listOf("video", "audio", "sub"),
                        playing = false,
                        framesSent = 7,
                    ),
                ),
                whepCount = 5,
                h264Count = 6,
                hlsCount = 7,
                rtmpCount = 8,
                whipCount = 1,
                srtCount = 2,
                httpClientAddresses = mapOf("mjpeg_alpha" to "192.0.2.10", "mjpeg_beta" to "198.51.100.25"),
            ),
            decoded,
        )

        // …then per-field, so a failure names the exact swapped source.
        assertEquals(listOf("mjpeg_alpha", "mjpeg_beta"), decoded.httpClients)
        // Each viewer's address, keyed by the id it is listed under (issue #41).
        assertEquals(mapOf("mjpeg_alpha" to "192.0.2.10", "mjpeg_beta" to "198.51.100.25"), decoded.httpClientAddresses)
        assertEquals(3, decoded.httpCount)
        assertEquals(4, decoded.rtspCount)
        assertEquals(StreamDefaults.MAX_HTTP_CLIENTS, decoded.maxHttp)
        assertEquals(8, decoded.maxHttp)
        assertEquals(5, decoded.whepCount)
        // h264Count reads wsVideoClients — not hlsClients or any other lane.
        assertEquals(6, decoded.h264Count)
        assertEquals(7, decoded.hlsCount)
        assertEquals(8, decoded.rtmpCount)
        assertEquals(1, decoded.whipCount)
        assertEquals(2, decoded.srtCount)

        assertEquals(2, decoded.rtspClients.size)

        val alpha = decoded.rtspClients[0]
        assertEquals("rtsp-session-alpha", alpha.id)
        assertEquals("192.0.2.10:51111", alpha.remoteAddress)
        assertEquals(1_700_000_000_111, alpha.connectedAtMs)
        assertEquals("RTP/AVP/TCP;interleaved", alpha.transport)
        assertEquals(listOf("video", "audio"), alpha.media)
        assertTrue(alpha.playing)
        assertEquals(123_456, alpha.framesSent)

        val beta = decoded.rtspClients[1]
        assertEquals("rtsp-session-beta", beta.id)
        assertEquals("192.0.2.20:52222", beta.remoteAddress)
        assertEquals(1_700_000_999_222, beta.connectedAtMs)
        assertEquals("RTP/AVP/UDP;unicast", beta.transport)
        assertEquals(listOf("video", "audio", "sub"), beta.media)
        assertFalse(beta.playing)
        assertEquals(7, beta.framesSent)

        // One snapshot read answers the whole roster.
        verify(exactly = 1) { manager.getConnectInfo() }
        verify(exactly = 1) { manager.getHttpClientIds() }
        verify(exactly = 1) { manager.getHttpClientAddresses() }
        verify(exactly = 1) { manager.getRtspClients() }
    }
}
