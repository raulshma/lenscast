package com.raulshma.lenscast.camera

import com.raulshma.lenscast.camera.model.StreamKind
import com.raulshma.lenscast.camera.model.StreamStartOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The shared stream-outcome reporter's routing contract, on recording
 * fake sinks: a successful start clears the server panel's failure line,
 * a stop leaves every surface alone, a gate rejection toasts the disabled
 * wording, an output start failure toasts (and logs nothing), a
 * whole-server failure fills the line instead, and a rolled-back session
 * begin logs the shared wording with its cause before reporting through
 * the same surface. No Android: all three sinks are recording lambdas.
 */
class StreamOutcomeReporterTest {

    /** Recording sinks: every call, in order, per surface. */
    private class Recorder {
        val serverErrors = mutableListOf<String?>()
        val toasts = mutableListOf<String>()
        val logs = mutableListOf<Pair<String, Throwable>>()

        val reporter = StreamOutcomeReporter(
            setLastServerError = { serverErrors.add(it) },
            showToast = { toasts.add(it) },
            logError = { message, cause -> logs.add(message to cause) },
        )
    }

    @Test
    fun `a successful start clears the failure line and nothing else fires`() {
        val recorder = Recorder()

        recorder.reporter.handleStreamOutcome(StreamStartOutcome.Started)

        assertEquals(listOf<String?>(null), recorder.serverErrors)
        assertTrue(recorder.toasts.isEmpty())
        assertTrue(recorder.logs.isEmpty())
    }

    @Test
    fun `a stop leaves every surface alone`() {
        val recorder = Recorder()

        recorder.reporter.handleStreamOutcome(StreamStartOutcome.Stopped)

        assertTrue(recorder.serverErrors.isEmpty())
        assertTrue(recorder.toasts.isEmpty())
        assertTrue(recorder.logs.isEmpty())
    }

    @Test
    fun `a gate rejection toasts the disabled wording for its kind`() {
        val recorder = Recorder()

        recorder.reporter.handleStreamOutcome(StreamStartOutcome.Disabled(StreamKind.WEB))
        recorder.reporter.handleStreamOutcome(StreamStartOutcome.Disabled(StreamKind.RTSP))

        assertEquals(
            listOf(
                "Web streaming is disabled in settings.",
                "RTSP streaming is disabled in settings.",
            ),
            recorder.toasts,
        )
        assertTrue(recorder.serverErrors.isEmpty())
        assertTrue(recorder.logs.isEmpty())
    }

    @Test
    fun `an output start failure toasts without logging or touching the line`() {
        val recorder = Recorder()

        recorder.reporter.handleStreamOutcome(StreamStartOutcome.StartFailed(StreamKind.RTSP))

        assertEquals(listOf("Failed to start RTSP streaming."), recorder.toasts)
        assertTrue(recorder.serverErrors.isEmpty())
        assertTrue(recorder.logs.isEmpty())
    }

    @Test
    fun `a whole-server start failure fills the line without a toast`() {
        val recorder = Recorder()

        recorder.reporter.handleStreamOutcome(StreamStartOutcome.StartFailed(kind = null))

        assertEquals(listOf("Failed to start server"), recorder.serverErrors)
        assertTrue(recorder.toasts.isEmpty())
        assertTrue(recorder.logs.isEmpty())
    }

    @Test
    fun `a rolled-back output logs the stream wording with its cause`() {
        val recorder = Recorder()
        val cause = IllegalStateException("no FGS")

        recorder.reporter.handleStreamOutcome(
            StreamStartOutcome.BeginFailedRolledBack(StreamKind.WEB, cause),
        )

        assertEquals(1, recorder.logs.size)
        assertEquals(
            "Streaming session setup failed; stream rolled back",
            recorder.logs[0].first,
        )
        assertSame(cause, recorder.logs[0].second)
        assertEquals(listOf("Failed to start web streaming."), recorder.toasts)
        assertTrue(recorder.serverErrors.isEmpty())
    }

    @Test
    fun `a rolled-back server logs the server wording and fills the line`() {
        val recorder = Recorder()
        val cause = IllegalStateException("no FGS")

        recorder.reporter.handleStreamOutcome(
            StreamStartOutcome.BeginFailedRolledBack(kind = null, cause = cause),
        )

        assertEquals(1, recorder.logs.size)
        assertEquals(
            "Streaming session setup failed; server rolled back",
            recorder.logs[0].first,
        )
        assertSame(cause, recorder.logs[0].second)
        assertEquals(listOf("Failed to start server"), recorder.serverErrors)
        assertTrue(recorder.toasts.isEmpty())
    }
}
