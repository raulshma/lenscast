package com.raulshma.lenscast.camera.model

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamToggleTest {

    /** Scriptable fake: records every call so the ladder order is assertable. */
    private class FakeTransports(
        override var webEnabled: Boolean = true,
        override var rtspEnabled: Boolean = true,
        override var webActive: Boolean = false,
        override var rtspActive: Boolean = false,
        /** Whether the server would come up when asked (false = start failure). */
        var ensureServerResult: Boolean = true,
        /** Whether the server is already up — [ensureServerRunning] then starts nothing. */
        var serverRunning: Boolean = false,
        var startWebResult: Boolean = true,
        var startRtspResult: Boolean = true,
        var beginSessionError: Exception? = null,
        /** How many of the first begin calls succeed when [beginSessionError] is set (default: none). */
        var beginSuccessesBeforeError: Int = 0,
    ) : StreamToggle.Transports {
        val calls = mutableListOf<String>()
        private var beginCalls = 0

        /** How many actual server starts [ensureServerRunning] performed (0 when already up). */
        var serverStarts = 0
            private set

        override fun ensureServerRunning(): Boolean {
            calls.add("ensureServer")
            if (serverRunning) return true
            if (!ensureServerResult) return false
            serverRunning = true
            serverStarts++
            return true
        }

        override fun startWeb(): Boolean {
            calls.add("startWeb")
            webActive = startWebResult
            return startWebResult
        }

        override fun stopWeb() {
            calls.add("stopWeb")
            webActive = false
        }

        override fun startRtsp(): Boolean {
            calls.add("startRtsp")
            rtspActive = startRtspResult
            return startRtspResult
        }

        override fun stopRtsp() {
            calls.add("stopRtsp")
            rtspActive = false
        }

        override fun stopServer() {
            calls.add("stopServer")
            webActive = false
            rtspActive = false
            serverRunning = false
        }

        override suspend fun beginSession() {
            calls.add("beginSession")
            beginCalls++
            if (beginCalls > beginSuccessesBeforeError) {
                beginSessionError?.let { throw it }
            }
        }

        override suspend fun endSession() {
            calls.add("endSession")
        }
    }

    // ── the four start outcomes ──

    @Test
    fun `a gated output reports Disabled without touching the transports`() = runBlocking {
        val transports = FakeTransports(webEnabled = false)
        val outcome = StreamToggle(transports).startWeb()

        assertEquals(StreamKind.WEB, (outcome as StreamStartOutcome.Disabled).kind)
        assertTrue(transports.calls.isEmpty())
    }

    @Test
    fun `a failed start reports StartFailed without a session begin`() = runBlocking {
        val transports = FakeTransports(startWebResult = false)
        val outcome = StreamToggle(transports).startWeb()

        assertEquals(StreamKind.WEB, (outcome as StreamStartOutcome.StartFailed).kind)
        assertEquals(listOf("startWeb"), transports.calls)
    }

    @Test
    fun `a successful start begins the session`() = runBlocking {
        val transports = FakeTransports()
        val outcome = StreamToggle(transports).startRtsp()

        assertEquals(StreamStartOutcome.Started, outcome)
        assertEquals(listOf("startRtsp", "beginSession"), transports.calls)
        assertTrue(transports.rtspActive)
    }

    @Test
    fun `a failed session begin rolls back the just-started stream`() = runBlocking {
        val failure = IllegalStateException("foreground service denied")
        val transports = FakeTransports(beginSessionError = failure)
        val outcome = StreamToggle(transports).startWeb()

        assertEquals(StreamKind.WEB, (outcome as StreamStartOutcome.BeginFailedRolledBack).kind)
        assertEquals(failure, outcome.cause)
        // The rollback ladder: start → begin throws → stop the stream; no
        // orphaned live stream and no end (nothing to tear down).
        assertEquals(listOf("startWeb", "beginSession", "stopWeb"), transports.calls)
        assertEquals(false, transports.webActive)
    }

    // ── the push ladder (issue #41: a resume restores the push outputs) ──

    @Test
    fun `the push ladder attaches the session and reads no toggle gate`() = runBlocking {
        // A push output carries no StreamKind and no toggle gate of its own
        // (its enabled flag is its gate, and the caller checked it): the
        // ladder goes straight from the start to the session attach.
        val transports = FakeTransports(webEnabled = false, rtspEnabled = false)
        val calls = mutableListOf<String>()
        val outcome = StreamToggle(transports).startPush(
            start = {
                calls += "startRTMP"
                true
            },
            stop = { calls += "stopRTMP" },
        )

        assertEquals(StreamStartOutcome.Started, outcome)
        assertEquals(listOf("startRTMP"), calls)
        assertEquals(listOf("beginSession"), transports.calls)
    }

    @Test
    fun `a refused push start reports StartFailed with no session and no rollback`() = runBlocking {
        val transports = FakeTransports()
        val calls = mutableListOf<String>()
        val outcome = StreamToggle(transports).startPush(
            start = {
                calls += "startWHIP"
                false
            },
            stop = { calls += "stopWHIP" },
        )

        // The null kind: no StreamKind names a push — its own status does.
        assertEquals(null, (outcome as StreamStartOutcome.StartFailed).kind)
        // Nothing was started, so nothing is stopped.
        assertEquals(listOf("startWHIP"), calls)
        assertTrue(transports.calls.isEmpty())
    }

    @Test
    fun `a push whose session attach fails rolls back alone`() = runBlocking {
        val failure = IllegalStateException("foreground service denied")
        val transports = FakeTransports(beginSessionError = failure)
        val calls = mutableListOf<String>()
        val outcome = StreamToggle(transports).startPush(
            start = {
                calls += "startSRT"
                true
            },
            stop = { calls += "stopSRT" },
        )

        assertEquals(null, (outcome as StreamStartOutcome.BeginFailedRolledBack).kind)
        assertEquals(failure, outcome.cause)
        // The rollback ladder: start → begin throws → stop the push alone; no
        // end (the ladder attached nothing it could tear down).
        assertEquals(listOf("startSRT", "stopSRT"), calls)
        assertEquals(listOf("beginSession"), transports.calls)
    }

    // ── toggle and stop paths ──

    @Test
    fun `toggle starts when inactive and stops with session end when active`() = runBlocking {
        val starting = FakeTransports()
        val toggle = StreamToggle(starting)
        assertEquals(StreamStartOutcome.Started, toggle.toggleWeb())

        starting.webActive = true
        assertEquals(StreamStartOutcome.Stopped, toggle.toggleWeb())
        assertEquals(listOf("startWeb", "beginSession", "stopWeb", "endSession"), starting.calls)
    }

    @Test
    fun `toggle rtsp consults the rtsp gate`() = runBlocking {
        val transports = FakeTransports(rtspEnabled = false)
        val outcome = StreamToggle(transports).toggleRtsp()

        assertEquals(StreamKind.RTSP, (outcome as StreamStartOutcome.Disabled).kind)
        assertTrue(transports.calls.isEmpty())
    }

    @Test
    fun `stopServer stops both outputs and ends the session`() = runBlocking {
        val transports = FakeTransports(webActive = true, rtspActive = true)
        val outcome = StreamToggle(transports).stopServer()

        assertEquals(StreamStartOutcome.Stopped, outcome)
        assertEquals(listOf("stopServer", "endSession"), transports.calls)
        assertEquals(false, transports.webActive)
        assertEquals(false, transports.rtspActive)
    }

    // ── pre-start hook ──

    @Test
    fun `the pre-start hook runs after the gate and before the start`() = runBlocking {
        val hookCalls = mutableListOf<StreamKind>()
        val transports = FakeTransports(webEnabled = false)
        StreamToggle(
            transports,
            onBeforeStart = { hookCalls.add(it) },
        ).startWeb()

        // Gated: the hook never ran.
        assertTrue(hookCalls.isEmpty())

        transports.webEnabled = true
        StreamToggle(
            transports,
            onBeforeStart = { hookCalls.add(it) },
        ).startWeb()

        assertEquals(listOf(StreamKind.WEB), hookCalls)
    }

    // ── the whole-server start ladder (startBoth) ──

    @Test
    fun `startBoth starts web then rtsp through the full ladder`() = runBlocking {
        val transports = FakeTransports()
        val (web, rtsp) = StreamToggle(transports).startBoth()

        assertEquals(StreamStartOutcome.Started, web)
        assertEquals(StreamStartOutcome.Started, rtsp)
        assertEquals(
            listOf("startWeb", "beginSession", "startRtsp", "beginSession"),
            transports.calls,
        )
        assertTrue(transports.webActive)
        assertTrue(transports.rtspActive)
    }

    @Test
    fun `a failed rtsp start rolls the started web back per-output`() = runBlocking {
        val transports = FakeTransports(startRtspResult = false)
        val (web, rtsp) = StreamToggle(transports).startBoth()

        assertEquals(StreamStartOutcome.Started, web)
        assertEquals(StreamKind.RTSP, (rtsp as StreamStartOutcome.StartFailed).kind)
        // The per-output rollback — web stop with session end, no server teardown.
        assertEquals(
            listOf("startWeb", "beginSession", "startRtsp", "stopWeb", "endSession"),
            transports.calls,
        )
        assertEquals(false, transports.webActive)
    }

    @Test
    fun `a gated rtsp does not roll the started web back`() = runBlocking {
        val transports = FakeTransports(rtspEnabled = false)
        val (web, rtsp) = StreamToggle(transports).startBoth()

        assertEquals(StreamStartOutcome.Started, web)
        assertEquals(StreamKind.RTSP, (rtsp as StreamStartOutcome.Disabled).kind)
        // Disabled is a gate rejection, not a failure — the web stays up.
        assertEquals(listOf("startWeb", "beginSession"), transports.calls)
        assertTrue(transports.webActive)
    }

    @Test
    fun `a failed web start skips rtsp and reports the failure`() = runBlocking {
        val transports = FakeTransports(startWebResult = false)
        val (web, rtsp) = StreamToggle(transports).startBoth()

        assertEquals(StreamKind.WEB, (web as StreamStartOutcome.StartFailed).kind)
        // The web start itself failed — rtsp is never attempted (same
        // short-circuit as the failed session begin).
        assertEquals(null, rtsp)
        assertEquals(listOf("startWeb"), transports.calls)
        assertEquals(false, transports.webActive)
        assertEquals(false, transports.rtspActive)
    }

    @Test
    fun `a failed web session begin skips rtsp and reports the rollback`() = runBlocking {
        val failure = IllegalStateException("foreground service denied")
        val transports = FakeTransports(beginSessionError = failure)
        val (web, rtsp) = StreamToggle(transports).startBoth()

        assertEquals(
            StreamStartOutcome.BeginFailedRolledBack(StreamKind.WEB, failure),
            web,
        )
        // The session is already known-broken — rtsp is never attempted.
        assertEquals(null, rtsp)
        assertEquals(listOf("startWeb", "beginSession", "stopWeb"), transports.calls)
        assertEquals(false, transports.webActive)
        assertEquals(false, transports.rtspActive)
    }

    @Test
    fun `a failed rtsp session begin rolls both outputs back`() = runBlocking {
        val failure = IllegalStateException("foreground service denied")
        val transports = FakeTransports(
            beginSessionError = failure,
            beginSuccessesBeforeError = 1, // the web's begin succeeds; rtsp's throws
        )
        val (web, rtsp) = StreamToggle(transports).startBoth()

        assertEquals(StreamStartOutcome.Started, web)
        assertEquals(
            StreamStartOutcome.BeginFailedRolledBack(StreamKind.RTSP, failure),
            rtsp,
        )
        // rtsp is stopped by start()'s own rollback; the started web follows
        // through the same per-output discipline — the server stays up.
        assertEquals(
            listOf(
                "startWeb", "beginSession", "startRtsp", "beginSession",
                "stopRtsp", "stopWeb", "endSession",
            ),
            transports.calls,
        )
        assertEquals(false, transports.webActive)
        assertEquals(false, transports.rtspActive)
    }

    // ── the whole-server start ladder (startServer) ──

    @Test
    fun `startServer ensures the server and begins the session`() = runBlocking {
        val transports = FakeTransports()
        val outcome = StreamToggle(transports).startServer()

        assertEquals(StreamStartOutcome.Started, outcome)
        assertEquals(listOf("ensureServer", "beginSession"), transports.calls)
        assertEquals(1, transports.serverStarts)
    }

    @Test
    fun `startServer on an already-running server starts nothing and still begins the session`() = runBlocking {
        val transports = FakeTransports(serverRunning = true)
        val outcome = StreamToggle(transports).startServer()

        assertEquals(StreamStartOutcome.Started, outcome)
        // No output start rides the server start, and the running server is
        // not restarted.
        assertEquals(listOf("ensureServer", "beginSession"), transports.calls)
        assertEquals(0, transports.serverStarts)
        assertEquals(false, transports.webActive)
        assertEquals(false, transports.rtspActive)
    }

    @Test
    fun `a failed server start reports StartFailed without a session begin`() = runBlocking {
        val transports = FakeTransports(ensureServerResult = false)
        val outcome = StreamToggle(transports).startServer()

        assertEquals(StreamStartOutcome.StartFailed(kind = null), outcome)
        assertEquals(listOf("ensureServer"), transports.calls)
        assertEquals(false, transports.serverRunning)
    }

    @Test
    fun `a failed server session begin rolls the whole server back`() = runBlocking {
        val failure = IllegalStateException("foreground service denied")
        val transports = FakeTransports(beginSessionError = failure)
        val outcome = StreamToggle(transports).startServer()

        assertEquals(StreamStartOutcome.BeginFailedRolledBack(kind = null, cause = failure), outcome)
        // The rollback ladder: ensure → begin throws → stop the server; no
        // live server survives without its session.
        assertEquals(listOf("ensureServer", "beginSession", "stopServer"), transports.calls)
        assertEquals(false, transports.serverRunning)
        assertEquals(false, transports.webActive)
        assertEquals(false, transports.rtspActive)
    }

    // ── the soft-restart re-arm ladder (startServerWithOutputs) ──

    @Test
    fun `startServerWithOutputs with both gates off is exactly startServer`() = runBlocking {
        val transports = FakeTransports(webEnabled = false, rtspEnabled = false)
        val outcome = StreamToggle(transports).startServerWithOutputs()

        // The server-only shape: no output start rides the re-arm.
        assertEquals(StreamStartOutcome.Started, outcome)
        assertEquals(listOf("ensureServer", "beginSession"), transports.calls)
        assertEquals(false, transports.webActive)
        assertEquals(false, transports.rtspActive)
    }

    @Test
    fun `startServerWithOutputs re-arms both enabled outputs through the full ladder`() = runBlocking {
        val transports = FakeTransports()
        val outcome = StreamToggle(transports).startServerWithOutputs()

        // startBoth's discipline: web (gate → start → begin), then rtsp; the
        // server itself comes up inside the web start (the manager's
        // startWebStreaming → ensureServerRunning), which the fake models as
        // its own startWeb call.
        assertEquals(
            listOf("startWeb", "beginSession", "startRtsp", "beginSession"),
            transports.calls,
        )
        assertEquals(StreamStartOutcome.Started, outcome)
        assertEquals(true, transports.webActive)
        assertEquals(true, transports.rtspActive)
    }

    @Test
    fun `a gated web does not fail the rtsp-only re-arm`() = runBlocking {
        val transports = FakeTransports(webEnabled = false)
        val outcome = StreamToggle(transports).startServerWithOutputs()

        // Disabled is a gate rejection, not a start failure — the re-arm lands.
        assertEquals(StreamStartOutcome.Started, outcome)
        assertEquals(true, transports.rtspActive)
        assertEquals(false, transports.webActive)
    }

    @Test
    fun `a failed rtsp start folds into the whole-server failure`() = runBlocking {
        val transports = FakeTransports(startRtspResult = false)
        val outcome = StreamToggle(transports).startServerWithOutputs()

        // The soft ladder reports the re-arm step as `startServer` (kind null),
        // whatever output refused.
        assertEquals(StreamStartOutcome.StartFailed(kind = null), outcome)
        // startBoth's per-output rollback: the web start did not survive alone.
        assertEquals(false, transports.webActive)
        assertEquals(false, transports.rtspActive)
    }

    // ── start-failure verdict ──

    @Test
    fun `isStartFailure holds exactly for the failed-start outcomes`() {
        assertTrue(StreamStartOutcome.StartFailed(StreamKind.WEB).isStartFailure)
        assertTrue(
            StreamStartOutcome.BeginFailedRolledBack(StreamKind.WEB, IllegalStateException()).isStartFailure
        )
        assertTrue(!StreamStartOutcome.Started.isStartFailure)
        assertTrue(!StreamStartOutcome.Stopped.isStartFailure)
        assertTrue(!StreamStartOutcome.Disabled(StreamKind.WEB).isStartFailure)
    }

    // ── outcome messages ──

    @Test
    fun `outcome messages keep the camera-screen wording`() {
        assertEquals("Web streaming is disabled in settings.", StreamStartOutcome.disabledMessage(StreamKind.WEB))
        assertEquals("RTSP streaming is disabled in settings.", StreamStartOutcome.disabledMessage(StreamKind.RTSP))
        assertEquals("Failed to start web streaming.", StreamStartOutcome.startFailedMessage(StreamKind.WEB))
        assertEquals("Failed to start RTSP streaming.", StreamStartOutcome.startFailedMessage(StreamKind.RTSP))
        // The whole-server start (kind null) keeps its own wording.
        assertEquals("Failed to start server", StreamStartOutcome.startFailedMessage(null))
    }
}
