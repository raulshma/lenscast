package com.raulshma.lenscast.streaming

import com.raulshma.lenscast.streaming.web.StatusWebHandler
import io.mockk.coEvery
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.InputStream

/**
 * The producer half of the transport-switch notice: the exact bytes
 * [SseStatusStream.notifyTransportSwitch] hand-builds are what the web
 * dashboard (`createStatusFeed.ts`, reading `data.scheme`) and the companion
 * (`notice["scheme"]`) consume, so the frame is pinned here at the session
 * the server actually writes to — not via the pump's opaque broadcast
 * payload ([SseClientPumpTest] covers the transport underneath). The
 * status handler is mocked to one fixed snapshot (the `coEvery` pattern
 * from `StreamingServerEmbeddedTest`); a long interval keeps the content
 * loop to its single opening status frame for the whole test.
 */
class SseStatusStreamTest {

    // Frame reads go through the shared SseTestIo.readFully harness.

    @Test
    fun `notifyTransportSwitch queues the exact transport frame for an open session`() {
        val status = mockk<StatusWebHandler>()
        coEvery { status.get() } returns """{"ok":1}"""
        val producer = SseStatusStream(status, intervalMs = 60_000L)

        var session: InputStream? = null
        try {
            session = producer.open()
            assertNotNull("a fresh producer must hand out a session", session)
            val live = session!!

            // Drain the pump's opening retry hint and the content loop's
            // first (and, at this interval, only) status frame, so the
            // transport frames below are read off a known-empty queue.
            assertEquals("retry: 3000\n\n", SseTestIo.readFully(live, "retry: 3000\n\n".length))
            val statusFrame = "event: status\ndata: {\"ok\":1}\n\n"
            assertEquals(statusFrame, SseTestIo.readFully(live, statusFrame.length))

            // The wire vocabulary is enforced at the producer: anything but
            // http/https queues nothing (the https read below would see a
            // stray frame first if it had).
            assertFalse(producer.notifyTransportSwitch("ftp"))

            // Both switches queue before anything is read: two transport
            // frames sit in the session's queue back to back.
            assertTrue(producer.notifyTransportSwitch("https"))
            assertTrue(producer.notifyTransportSwitch("http"))

            val httpsFrame = "event: transport\ndata: {\"scheme\":\"https\"}\n\n"
            val httpFrame = "event: transport\ndata: {\"scheme\":\"http\"}\n\n"
            assertEquals(httpsFrame, SseTestIo.readFully(live, httpsFrame.length))
            assertEquals(httpFrame, SseTestIo.readFully(live, httpFrame.length))
        } finally {
            session?.close()
            producer.close()
        }
    }
}
