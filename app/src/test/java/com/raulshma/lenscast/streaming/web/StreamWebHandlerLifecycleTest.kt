package com.raulshma.lenscast.streaming.web

import com.raulshma.lenscast.core.AppJson
import com.raulshma.lenscast.streaming.StreamingManager
import com.raulshma.lenscast.streaming.StreamingSession
import com.raulshma.lenscast.streaming.model.StreamActionResponse
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifyOrder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * `StreamWebHandler` lifecycle wiring over a mocked manager/session seam
 * (the [StreamWebHandlerDemandTest] harness, widened to every handler op):
 * each op must drive EXACTLY its own manager start/stop — never a sibling
 * transport's — and answer with the exact [StreamActionResponse] for that
 * outcome.
 *
 * Mutation design, per op:
 *  - WEB/RTSP: the two enabled gates are stubbed heterogeneously (one true,
 *    one false) in the single-output tests, so a `StreamKind.WEB`↔`RTSP`
 *    swap in the handler (or in the toggle ladder it delegates to) flips
 *    the verdict, calls the wrong start, and answers the wrong URL/error
 *    wording (`displayName`/`slug` differ: "Web"/"web" vs "RTSP"/"RTSP").
 *  - URLs: [streamUrl] is `"http://x/web"` and [rtspUrl] is
 *    `"rtsp://x/live"` everywhere, so a `streamUrl`↔`rtspUrl` value swap in
 *    `startWeb`/`startRtsp`/`startAll` changes the decoded `url`.
 *  - Push (RTMP/WHIP/SRT): each transport's enabled gate, start lambda,
 *    rollback stop lambda and error `name` are pinned separately, with the
 *    sibling gates stubbed to the opposite value — swapping any lambda or
 *    the gate/name between RTMP and WHIP (or SRT) fails that transport's
 *    exact verify and its exact error string.
 *  - `stopAll` must call `pauseStreaming()` (and nothing per-output).
 *  - `kickClient`'s `||`: http-true must short-circuit (RTSP kick never
 *    called, still success — an `&&` would call it, get false, and throw).
 */
class StreamWebHandlerLifecycleTest {

    private val manager: StreamingManager = mockk(relaxed = true)
    private val session: StreamingSession = mockk(relaxed = true)

    private val webEnabled = MutableStateFlow(true)
    private val rtspEnabled = MutableStateFlow(true)
    private val rtmpEnabled = MutableStateFlow(true)
    private val whipEnabled = MutableStateFlow(true)
    private val srtEnabled = MutableStateFlow(true)
    private val streamUrl = MutableStateFlow("http://x/web")
    private val rtspUrl = MutableStateFlow("rtsp://x/live")

    /** Stubbed `isLiveStreaming()` verdict — read live at answer time. */
    private var liveStreaming = true

    private fun handler(): StreamWebHandler {
        every { manager.isWebEnabled } returns webEnabled
        every { manager.isRtspEnabled } returns rtspEnabled
        every { manager.isWebStreamingActive } returns MutableStateFlow(false)
        every { manager.isRtspRunning } returns MutableStateFlow(false)
        every { manager.streamUrl } returns streamUrl
        every { manager.rtspUrl } returns rtspUrl
        every { manager.rtspServerError } returns MutableStateFlow(null)
        every { manager.isRtmpEnabled } returns rtmpEnabled
        every { manager.isWhipEnabled } returns whipEnabled
        every { manager.isSrtEnabled } returns srtEnabled
        every { manager.isLiveStreaming() } answers { liveStreaming }
        return StreamWebHandler(manager, session)
    }

    private fun decode(json: String): StreamActionResponse =
        AppJson.moshi.adapter(StreamActionResponse::class.java).fromJson(json)!!

    private fun verifyNoWebRtspStarts() {
        verify(exactly = 0) { manager.startWebStreaming() }
        verify(exactly = 0) { manager.startRtspStreaming() }
    }

    private fun verifyNoPushStarts() {
        verify(exactly = 0) { manager.startRtmpStreaming() }
        verify(exactly = 0) { manager.startWhipStreaming() }
        verify(exactly = 0) { manager.startSrtStreaming() }
    }

    private fun verifyNoStops() {
        verify(exactly = 0) { manager.stopWebStreaming() }
        verify(exactly = 0) { manager.stopRtspStreaming() }
        verify(exactly = 0) { manager.stopRtmpStreaming() }
        verify(exactly = 0) { manager.stopWhipStreaming() }
        verify(exactly = 0) { manager.stopSrtStreaming() }
    }

    // ── startWeb ──

    @Test
    fun `startWeb starts only the web output and answers the web url`() = runBlocking {
        // Heterogeneous gates: web on, rtsp off — a WEB<->RTSP kind swap
        // would gate-refuse (rtsp off) and call startRtspStreaming instead.
        rtspEnabled.value = false
        every { manager.startWebStreaming() } returns true
        val decoded = decode(handler().startWeb())

        assertEquals(StreamActionResponse(success = true, isActive = true, url = "http://x/web"), decoded)
        assertEquals("http://x/web", decoded.url)
        verify(exactly = 1) { manager.startWebStreaming() }
        verify(exactly = 0) { manager.startRtspStreaming() }
        verifyNoPushStarts()
        verifyNoStops()
        coVerify(exactly = 1) { session.begin() }
        coVerify(exactly = 0) { session.end() }
    }

    @Test
    fun `startWeb disabled answers the Web disabled error and starts nothing`() = runBlocking {
        // Heterogeneous the other way: web off, rtsp on — a kind swap would
        // proceed down the RTSP ladder instead of refusing here.
        webEnabled.value = false
        val decoded = decode(handler().startWeb())

        assertEquals(
            StreamActionResponse(success = false, error = "Web streaming is disabled"),
            decoded,
        )
        verifyNoWebRtspStarts()
        verifyNoPushStarts()
        verifyNoStops()
        coVerify(exactly = 0) { session.begin() }
    }

    @Test
    fun `startWeb start failure answers the web slug error without a session`() = runBlocking {
        rtspEnabled.value = false
        every { manager.startWebStreaming() } returns false
        val decoded = decode(handler().startWeb())

        // slug is "web" (lowercase) — distinct from RTSP's "RTSP".
        assertEquals(
            StreamActionResponse(success = false, error = "Failed to start web streaming"),
            decoded,
        )
        verify(exactly = 1) { manager.startWebStreaming() }
        verify(exactly = 0) { manager.startRtspStreaming() }
        verifyNoStops()
        coVerify(exactly = 0) { session.begin() }
    }

    @Test
    fun `startWeb session attach failure rolls back the web output and rethrows`() {
        rtspEnabled.value = false
        every { manager.startWebStreaming() } returns true
        coEvery { session.begin() } throws IllegalStateException("web attach failed")

        val thrown = assertThrows(IllegalStateException::class.java) {
            runBlocking { handler().startWeb() }
        }
        assertEquals("web attach failed", thrown.message)
        verify(exactly = 1) { manager.startWebStreaming() }
        verify(exactly = 1) { manager.stopWebStreaming() }
        verify(exactly = 0) { manager.stopRtspStreaming() }
        verify(exactly = 0) { manager.stopRtmpStreaming() }
        verify(exactly = 0) { manager.stopWhipStreaming() }
        verify(exactly = 0) { manager.stopSrtStreaming() }
        coVerify(exactly = 1) { session.begin() }
    }

    // ── startRtsp ──

    @Test
    fun `startRtsp starts only the rtsp output and answers the rtsp url`() = runBlocking {
        // Heterogeneous gates: rtsp on, web off (mirror of startWeb).
        webEnabled.value = false
        every { manager.startRtspStreaming() } returns true
        val decoded = decode(handler().startRtsp())

        assertEquals(StreamActionResponse(success = true, isActive = true, url = "rtsp://x/live"), decoded)
        assertEquals("rtsp://x/live", decoded.url)
        verify(exactly = 1) { manager.startRtspStreaming() }
        verify(exactly = 0) { manager.startWebStreaming() }
        verifyNoPushStarts()
        verifyNoStops()
        coVerify(exactly = 1) { session.begin() }
        coVerify(exactly = 0) { session.end() }
    }

    @Test
    fun `startRtsp disabled answers the RTSP disabled error and starts nothing`() = runBlocking {
        rtspEnabled.value = false
        val decoded = decode(handler().startRtsp())

        assertEquals(
            StreamActionResponse(success = false, error = "RTSP streaming is disabled"),
            decoded,
        )
        verifyNoWebRtspStarts()
        verifyNoPushStarts()
        verifyNoStops()
        coVerify(exactly = 0) { session.begin() }
    }

    @Test
    fun `startRtsp start failure answers the RTSP slug error without a session`() = runBlocking {
        webEnabled.value = false
        every { manager.startRtspStreaming() } returns false
        val decoded = decode(handler().startRtsp())

        // slug is "RTSP" (uppercase) — distinct from web's "web".
        assertEquals(
            StreamActionResponse(success = false, error = "Failed to start RTSP streaming"),
            decoded,
        )
        verify(exactly = 1) { manager.startRtspStreaming() }
        verify(exactly = 0) { manager.startWebStreaming() }
        verifyNoStops()
        coVerify(exactly = 0) { session.begin() }
    }

    @Test
    fun `startRtsp returns the listener failure when binding the requested port fails`() = runBlocking {
        val handler = handler()
        every { manager.startRtspStreaming() } returns false
        every { manager.rtspServerError } returns MutableStateFlow("Could not bind port 8554")
        assertEquals("Could not bind port 8554", decode(handler.startRtsp()).error)
        coVerify(exactly = 0) { session.begin() }
    }

    @Test
    fun `startRtsp session attach failure rolls back the rtsp output and rethrows`() {
        webEnabled.value = false
        every { manager.startRtspStreaming() } returns true
        coEvery { session.begin() } throws IllegalStateException("rtsp attach failed")

        val thrown = assertThrows(IllegalStateException::class.java) {
            runBlocking { handler().startRtsp() }
        }
        assertEquals("rtsp attach failed", thrown.message)
        verify(exactly = 1) { manager.startRtspStreaming() }
        verify(exactly = 1) { manager.stopRtspStreaming() }
        verify(exactly = 0) { manager.stopWebStreaming() }
        verify(exactly = 0) { manager.stopRtmpStreaming() }
        verify(exactly = 0) { manager.stopWhipStreaming() }
        verify(exactly = 0) { manager.stopSrtStreaming() }
        coVerify(exactly = 1) { session.begin() }
    }

    // ── stopWeb / stopRtsp ──

    @Test
    fun `stopWeb stops only the web output and ends the session`() = runBlocking {
        // isActive=true (liveStreaming stub) proves the answer reads
        // isLiveStreaming() after the stop rather than hardcoding false.
        val decoded = decode(handler().stopWeb())

        assertEquals(StreamActionResponse(success = true, isActive = true), decoded)
        verify(exactly = 1) { manager.stopWebStreaming() }
        verify(exactly = 0) { manager.stopRtspStreaming() }
        verify(exactly = 0) { manager.stopRtmpStreaming() }
        verify(exactly = 0) { manager.stopWhipStreaming() }
        verify(exactly = 0) { manager.stopSrtStreaming() }
        verify(exactly = 0) { manager.pauseStreaming() }
        coVerify(exactly = 1) { session.end() }
        coVerify(exactly = 0) { session.begin() }
    }

    @Test
    fun `stopRtsp stops only the rtsp output and ends the session`() = runBlocking {
        val decoded = decode(handler().stopRtsp())

        assertEquals(StreamActionResponse(success = true, isActive = true), decoded)
        verify(exactly = 1) { manager.stopRtspStreaming() }
        verify(exactly = 0) { manager.stopWebStreaming() }
        verify(exactly = 0) { manager.stopRtmpStreaming() }
        verify(exactly = 0) { manager.stopWhipStreaming() }
        verify(exactly = 0) { manager.stopSrtStreaming() }
        verify(exactly = 0) { manager.pauseStreaming() }
        coVerify(exactly = 1) { session.end() }
        coVerify(exactly = 0) { session.begin() }
    }

    // ── startRtmp ──

    @Test
    fun `startRtmp starts only rtmp when its own gate is on`() = runBlocking {
        // Heterogeneous push gates: rtmp on, whip/srt off.
        whipEnabled.value = false
        srtEnabled.value = false
        every { manager.startRtmpStreaming() } returns true
        val decoded = decode(handler().startRtmp())

        // Push answers carry no URL (the target embeds the stream key).
        assertEquals(StreamActionResponse(success = true, isActive = true), decoded)
        verify(exactly = 1) { manager.startRtmpStreaming() }
        verify(exactly = 0) { manager.startWhipStreaming() }
        verify(exactly = 0) { manager.startSrtStreaming() }
        verifyNoWebRtspStarts()
        verifyNoStops()
        coVerify(exactly = 1) { session.begin() }
    }

    @Test
    fun `startRtmp disabled refuses on the rtmp gate even when whip and srt are on`() = runBlocking {
        // Heterogeneous the other way: rtmp off, whip/srt on — an enabled-
        // lambda swap to whip/srt would proceed and call the wrong start.
        rtmpEnabled.value = false
        val decoded = decode(handler().startRtmp())

        assertEquals(
            StreamActionResponse(success = false, error = "RTMP push is disabled"),
            decoded,
        )
        verifyNoPushStarts()
        verifyNoWebRtspStarts()
        verifyNoStops()
        coVerify(exactly = 0) { session.begin() }
    }

    @Test
    fun `startRtmp refusal answers the RTMP failure naming RTMP`() = runBlocking {
        whipEnabled.value = false
        srtEnabled.value = false
        every { manager.startRtmpStreaming() } returns false
        val decoded = decode(handler().startRtmp())

        assertEquals(
            StreamActionResponse(
                success = false,
                error = "Failed to start RTMP push — see the RTMP status for the reason",
            ),
            decoded,
        )
        verify(exactly = 1) { manager.startRtmpStreaming() }
        verify(exactly = 0) { manager.startWhipStreaming() }
        verify(exactly = 0) { manager.startSrtStreaming() }
        verifyNoStops()
        coVerify(exactly = 0) { session.begin() }
    }

    @Test
    fun `startRtmp session attach failure rolls back rtmp only and rethrows`() {
        whipEnabled.value = false
        srtEnabled.value = false
        every { manager.startRtmpStreaming() } returns true
        coEvery { session.begin() } throws IllegalStateException("rtmp attach failed")

        val thrown = assertThrows(IllegalStateException::class.java) {
            runBlocking { handler().startRtmp() }
        }
        assertEquals("rtmp attach failed", thrown.message)
        verify(exactly = 1) { manager.startRtmpStreaming() }
        verify(exactly = 1) { manager.stopRtmpStreaming() }
        verify(exactly = 0) { manager.stopWhipStreaming() }
        verify(exactly = 0) { manager.stopSrtStreaming() }
        verify(exactly = 0) { manager.stopWebStreaming() }
        verify(exactly = 0) { manager.stopRtspStreaming() }
    }

    // ── startWhip ──

    @Test
    fun `startWhip starts only whip when its own gate is on`() = runBlocking {
        // Heterogeneous push gates: whip on, rtmp/srt off.
        rtmpEnabled.value = false
        srtEnabled.value = false
        every { manager.startWhipStreaming() } returns true
        val decoded = decode(handler().startWhip())

        assertEquals(StreamActionResponse(success = true, isActive = true), decoded)
        verify(exactly = 1) { manager.startWhipStreaming() }
        verify(exactly = 0) { manager.startRtmpStreaming() }
        verify(exactly = 0) { manager.startSrtStreaming() }
        verifyNoWebRtspStarts()
        verifyNoStops()
        coVerify(exactly = 1) { session.begin() }
    }

    @Test
    fun `startWhip disabled refuses on the whip gate even when rtmp and srt are on`() = runBlocking {
        // Heterogeneous the other way: whip off, rtmp/srt on.
        whipEnabled.value = false
        val decoded = decode(handler().startWhip())

        assertEquals(
            StreamActionResponse(success = false, error = "WHIP push is disabled"),
            decoded,
        )
        verifyNoPushStarts()
        verifyNoWebRtspStarts()
        verifyNoStops()
        coVerify(exactly = 0) { session.begin() }
    }

    @Test
    fun `startWhip refusal answers the WHIP failure naming WHIP`() = runBlocking {
        rtmpEnabled.value = false
        srtEnabled.value = false
        every { manager.startWhipStreaming() } returns false
        val decoded = decode(handler().startWhip())

        assertEquals(
            StreamActionResponse(
                success = false,
                error = "Failed to start WHIP push — see the WHIP status for the reason",
            ),
            decoded,
        )
        verify(exactly = 1) { manager.startWhipStreaming() }
        verify(exactly = 0) { manager.startRtmpStreaming() }
        verify(exactly = 0) { manager.startSrtStreaming() }
        verifyNoStops()
        coVerify(exactly = 0) { session.begin() }
    }

    @Test
    fun `startWhip session attach failure rolls back whip only and rethrows`() {
        rtmpEnabled.value = false
        srtEnabled.value = false
        every { manager.startWhipStreaming() } returns true
        coEvery { session.begin() } throws IllegalStateException("whip attach failed")

        val thrown = assertThrows(IllegalStateException::class.java) {
            runBlocking { handler().startWhip() }
        }
        assertEquals("whip attach failed", thrown.message)
        verify(exactly = 1) { manager.startWhipStreaming() }
        verify(exactly = 1) { manager.stopWhipStreaming() }
        verify(exactly = 0) { manager.stopRtmpStreaming() }
        verify(exactly = 0) { manager.stopSrtStreaming() }
        verify(exactly = 0) { manager.stopWebStreaming() }
        verify(exactly = 0) { manager.stopRtspStreaming() }
    }

    // ── startSrt ──

    @Test
    fun `startSrt starts only srt when its own gate is on`() = runBlocking {
        // Heterogeneous push gates: srt on, rtmp/whip off.
        rtmpEnabled.value = false
        whipEnabled.value = false
        every { manager.startSrtStreaming() } returns true
        val decoded = decode(handler().startSrt())

        assertEquals(StreamActionResponse(success = true, isActive = true), decoded)
        verify(exactly = 1) { manager.startSrtStreaming() }
        verify(exactly = 0) { manager.startRtmpStreaming() }
        verify(exactly = 0) { manager.startWhipStreaming() }
        verifyNoWebRtspStarts()
        verifyNoStops()
        coVerify(exactly = 1) { session.begin() }
    }

    @Test
    fun `startSrt disabled refuses on the srt gate even when rtmp and whip are on`() = runBlocking {
        // Heterogeneous the other way: srt off, rtmp/whip on.
        srtEnabled.value = false
        val decoded = decode(handler().startSrt())

        assertEquals(
            StreamActionResponse(success = false, error = "SRT push is disabled"),
            decoded,
        )
        verifyNoPushStarts()
        verifyNoWebRtspStarts()
        verifyNoStops()
        coVerify(exactly = 0) { session.begin() }
    }

    @Test
    fun `startSrt refusal answers the SRT failure naming SRT`() = runBlocking {
        rtmpEnabled.value = false
        whipEnabled.value = false
        every { manager.startSrtStreaming() } returns false
        val decoded = decode(handler().startSrt())

        assertEquals(
            StreamActionResponse(
                success = false,
                error = "Failed to start SRT push — see the SRT status for the reason",
            ),
            decoded,
        )
        verify(exactly = 1) { manager.startSrtStreaming() }
        verify(exactly = 0) { manager.startRtmpStreaming() }
        verify(exactly = 0) { manager.startWhipStreaming() }
        verifyNoStops()
        coVerify(exactly = 0) { session.begin() }
    }

    @Test
    fun `startSrt session attach failure rolls back srt only and rethrows`() {
        rtmpEnabled.value = false
        whipEnabled.value = false
        every { manager.startSrtStreaming() } returns true
        coEvery { session.begin() } throws IllegalStateException("srt attach failed")

        val thrown = assertThrows(IllegalStateException::class.java) {
            runBlocking { handler().startSrt() }
        }
        assertEquals("srt attach failed", thrown.message)
        verify(exactly = 1) { manager.startSrtStreaming() }
        verify(exactly = 1) { manager.stopSrtStreaming() }
        verify(exactly = 0) { manager.stopRtmpStreaming() }
        verify(exactly = 0) { manager.stopWhipStreaming() }
        verify(exactly = 0) { manager.stopWebStreaming() }
        verify(exactly = 0) { manager.stopRtspStreaming() }
    }

    // ── stopRtmp / stopWhip / stopSrt ──

    @Test
    fun `stopRtmp stops only rtmp and ends the session`() = runBlocking {
        val decoded = decode(handler().stopRtmp())

        assertEquals(StreamActionResponse(success = true, isActive = true), decoded)
        verify(exactly = 1) { manager.stopRtmpStreaming() }
        verify(exactly = 0) { manager.stopWhipStreaming() }
        verify(exactly = 0) { manager.stopSrtStreaming() }
        verify(exactly = 0) { manager.stopWebStreaming() }
        verify(exactly = 0) { manager.stopRtspStreaming() }
        verify(exactly = 0) { manager.pauseStreaming() }
        coVerify(exactly = 1) { session.end() }
        coVerify(exactly = 0) { session.begin() }
    }

    @Test
    fun `stopWhip stops only whip and ends the session`() = runBlocking {
        val decoded = decode(handler().stopWhip())

        assertEquals(StreamActionResponse(success = true, isActive = true), decoded)
        verify(exactly = 1) { manager.stopWhipStreaming() }
        verify(exactly = 0) { manager.stopRtmpStreaming() }
        verify(exactly = 0) { manager.stopSrtStreaming() }
        verify(exactly = 0) { manager.stopWebStreaming() }
        verify(exactly = 0) { manager.stopRtspStreaming() }
        verify(exactly = 0) { manager.pauseStreaming() }
        coVerify(exactly = 1) { session.end() }
        coVerify(exactly = 0) { session.begin() }
    }

    @Test
    fun `stopSrt stops only srt and ends the session`() = runBlocking {
        val decoded = decode(handler().stopSrt())

        assertEquals(StreamActionResponse(success = true, isActive = true), decoded)
        verify(exactly = 1) { manager.stopSrtStreaming() }
        verify(exactly = 0) { manager.stopRtmpStreaming() }
        verify(exactly = 0) { manager.stopWhipStreaming() }
        verify(exactly = 0) { manager.stopWebStreaming() }
        verify(exactly = 0) { manager.stopRtspStreaming() }
        verify(exactly = 0) { manager.pauseStreaming() }
        coVerify(exactly = 1) { session.end() }
        coVerify(exactly = 0) { session.begin() }
    }

    // ── startAll ──

    @Test
    fun `startAll starts web then rtsp and answers success with the web url`() = runBlocking {
        every { manager.startWebStreaming() } returns true
        every { manager.startRtspStreaming() } returns true
        val decoded = decode(handler().startAll())

        assertEquals(StreamActionResponse(success = true, isActive = true, url = "http://x/web"), decoded)
        verify(exactly = 1) { manager.startWebStreaming() }
        verify(exactly = 1) { manager.startRtspStreaming() }
        verifyNoPushStarts()
        verifyNoStops()
        // One session begin per output (web begin, then rtsp begin).
        coVerify(exactly = 2) { session.begin() }
        coVerify(exactly = 0) { session.end() }
    }

    @Test
    fun `startAll with rtsp gated still answers success for the started web`() = runBlocking {
        rtspEnabled.value = false
        every { manager.startWebStreaming() } returns true
        val decoded = decode(handler().startAll())

        // Disabled is a gate rejection, not a start failure — web stays up.
        assertEquals(StreamActionResponse(success = true, isActive = true, url = "http://x/web"), decoded)
        verify(exactly = 1) { manager.startWebStreaming() }
        verify(exactly = 0) { manager.startRtspStreaming() }
        verifyNoStops()
        coVerify(exactly = 1) { session.begin() }
    }

    @Test
    fun `startAll with web gated still answers success for the started rtsp`() = runBlocking {
        webEnabled.value = false
        every { manager.startRtspStreaming() } returns true
        val decoded = decode(handler().startAll())

        // Oracle, not endorsement: startAll's success url is always
        // streamingManager.streamUrl (the web/preview URL — StreamWebHandler
        // line 63) regardless of which outputs actually started, so this
        // rtsp-only start still answers the web URL. Pinning the handler's
        // actual behavior as it stands.
        assertEquals(StreamActionResponse(success = true, isActive = true, url = "http://x/web"), decoded)
        verify(exactly = 0) { manager.startWebStreaming() }
        verify(exactly = 1) { manager.startRtspStreaming() }
        verifyNoStops()
        coVerify(exactly = 1) { session.begin() }
    }

    @Test
    fun `startAll with a failed rtsp start rolls the started web back and answers failure`() = runBlocking {
        every { manager.startWebStreaming() } returns true
        every { manager.startRtspStreaming() } returns false
        val decoded = decode(handler().startAll())

        // The stale web Started must not answer success: startBoth stopped
        // the web output, and the handler answers the failure payload.
        assertEquals(
            StreamActionResponse(success = false, error = "Failed to start streaming server"),
            decoded,
        )
        verify(exactly = 1) { manager.startWebStreaming() }
        verify(exactly = 1) { manager.startRtspStreaming() }
        verify(exactly = 1) { manager.stopWebStreaming() }
        verify(exactly = 0) { manager.stopRtspStreaming() }
        coVerify(exactly = 1) { session.begin() }
        coVerify(exactly = 1) { session.end() }
    }

    @Test
    fun `startAll with a failed web start never attempts rtsp and answers failure`() = runBlocking {
        every { manager.startWebStreaming() } returns false
        val decoded = decode(handler().startAll())

        assertEquals(
            StreamActionResponse(success = false, error = "Failed to start streaming server"),
            decoded,
        )
        verify(exactly = 1) { manager.startWebStreaming() }
        verify(exactly = 0) { manager.startRtspStreaming() }
        verifyNoStops()
        coVerify(exactly = 0) { session.begin() }
    }

    @Test
    fun `startAll with both outputs gated answers failure and starts nothing`() = runBlocking {
        webEnabled.value = false
        rtspEnabled.value = false
        val decoded = decode(handler().startAll())

        assertEquals(
            StreamActionResponse(success = false, error = "Failed to start streaming server"),
            decoded,
        )
        verifyNoWebRtspStarts()
        verifyNoStops()
        coVerify(exactly = 0) { session.begin() }
    }

    @Test
    fun `startAll web attach failure rolls back web, skips rtsp and rethrows`() {
        every { manager.startWebStreaming() } returns true
        coEvery { session.begin() } throws IllegalStateException("web attach failed")

        val thrown = assertThrows(IllegalStateException::class.java) {
            runBlocking { handler().startAll() }
        }
        assertEquals("web attach failed", thrown.message)
        verify(exactly = 1) { manager.startWebStreaming() }
        verify(exactly = 1) { manager.stopWebStreaming() }
        verify(exactly = 0) { manager.startRtspStreaming() }
        verify(exactly = 0) { manager.stopRtspStreaming() }
        coVerify(exactly = 1) { session.begin() }
        coVerify(exactly = 0) { session.end() }
    }

    @Test
    fun `startAll rtsp attach failure rolls back rtsp and the started web and rethrows`() {
        every { manager.startWebStreaming() } returns true
        every { manager.startRtspStreaming() } returns true
        // First begin (web) succeeds; the second (rtsp) throws.
        var begins = 0
        coEvery { session.begin() } coAnswers {
            begins++
            if (begins == 2) throw IllegalStateException("rtsp attach failed")
        }

        val thrown = assertThrows(IllegalStateException::class.java) {
            runBlocking { handler().startAll() }
        }
        assertEquals("rtsp attach failed", thrown.message)
        verify(exactly = 1) { manager.startWebStreaming() }
        verify(exactly = 1) { manager.startRtspStreaming() }
        // rtsp rolled back by its own start ladder; web rolled back by
        // startBoth's per-output discipline.
        verify(exactly = 1) { manager.stopRtspStreaming() }
        verify(exactly = 1) { manager.stopWebStreaming() }
        coVerify(exactly = 2) { session.begin() }
        coVerify(exactly = 1) { session.end() }
    }

    // ── stopAll ──

    @Test
    fun `stopAll pauses streaming and ends the session without per-output stops`() = runBlocking {
        // liveStreaming stub is true: the hardcoded isActive=false proves
        // stopAll does not read isLiveStreaming().
        val decoded = decode(handler().stopAll())

        assertEquals(StreamActionResponse(success = true, isActive = false), decoded)
        verify(exactly = 1) { manager.pauseStreaming() }
        verify(exactly = 0) { manager.stopStreaming() }
        verifyNoStops()
        coVerify(exactly = 1) { session.end() }
        coVerify(exactly = 0) { session.begin() }
    }

    // ── kickClient ──

    @Test
    fun `kickClient http-only success short-circuits the rtsp kick`() {
        every { manager.kickHttpClient("mjpeg_alpha") } returns true
        every { manager.kickRtspClient("mjpeg_alpha") } returns false
        val decoded = decode(handler().kickClient("mjpeg_alpha"))

        assertEquals(StreamActionResponse(success = true, isActive = true), decoded)
        verify(exactly = 1) { manager.kickHttpClient("mjpeg_alpha") }
        // `||` short-circuit: with `&&` this would be called (and fail).
        verify(exactly = 0) { manager.kickRtspClient("mjpeg_alpha") }
    }

    @Test
    fun `kickClient rtsp-only success tries http first then rtsp`() {
        every { manager.kickHttpClient("rtsp-session-alpha") } returns false
        every { manager.kickRtspClient("rtsp-session-alpha") } returns true
        val decoded = decode(handler().kickClient("rtsp-session-alpha"))

        assertEquals(StreamActionResponse(success = true, isActive = true), decoded)
        verifyOrder {
            manager.kickHttpClient("rtsp-session-alpha")
            manager.kickRtspClient("rtsp-session-alpha")
        }
    }

    @Test
    fun `kickClient both true still short-circuits after the http kick`() {
        every { manager.kickHttpClient("mjpeg_beta") } returns true
        every { manager.kickRtspClient("mjpeg_beta") } returns true
        val decoded = decode(handler().kickClient("mjpeg_beta"))

        assertEquals(StreamActionResponse(success = true, isActive = true), decoded)
        verify(exactly = 1) { manager.kickHttpClient("mjpeg_beta") }
        verify(exactly = 0) { manager.kickRtspClient("mjpeg_beta") }
    }

    @Test
    fun `kickClient both false throws Client not found`() {
        every { manager.kickHttpClient("mjpeg_missing") } returns false
        every { manager.kickRtspClient("mjpeg_missing") } returns false

        val thrown = assertThrows(IllegalArgumentException::class.java) {
            handler().kickClient("mjpeg_missing")
        }
        assertEquals("Client not found: mjpeg_missing", thrown.message)
        verifyOrder {
            manager.kickHttpClient("mjpeg_missing")
            manager.kickRtspClient("mjpeg_missing")
        }
    }
}
