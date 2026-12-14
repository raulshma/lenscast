package com.raulshma.lenscast.streaming

import com.raulshma.lenscast.capture.DetectionEvent
import com.raulshma.lenscast.capture.DetectionEventMutation
import com.raulshma.lenscast.streaming.web.DetectionEventsWebHandler
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.InputStream

/**
 * The producer half of the detection-event SSE channel: the exact bytes
 * [SseDetectionEventStream] hand-builds — data frames terminated by a blank
 * line (`data: {...}\n\n`, the framing the web `EventSource` dispatches
 * `onmessage` on; a single `\n` would never dispatch and the polling
 * fallback would mask it) and the `: ping` keep-alive comment — are read off
 * the session the pump actually writes to, following [SseStatusStreamTest]'s
 * pattern over the shared [SseTestIo.readFully] harness. The events handler
 * is mocked: its per-event JSON and backlog/flow are stubbed to fixed
 * values, so what is pinned here is only this stream's framing around them.
 */
class SseDetectionEventStreamTest {

    private fun event(id: String) = DetectionEvent(id = id, type = "motion", source = "test", timestampMs = 1_000L)

    /** Waits until the producer's live subscription is collecting, so a replay-0 emission cannot fall in the gap. */
    private fun awaitSubscription(flow: MutableSharedFlow<DetectionEventMutation>) {
        val deadline = System.currentTimeMillis() + 5_000
        while (flow.subscriptionCount.value == 0) {
            if (System.currentTimeMillis() >= deadline) fail("the live subscription never landed")
            Thread.sleep(10)
        }
    }

    @Test
    fun `backlog and live events are framed as blank-line-terminated data frames`() {
        val backlog = event("backlog-1")
        val live = event("live-1")
        // Buffered like the real store's flow: a replay-0, zero-buffer flow
        // rejects tryEmit until the collector is parked on receive.
        val flow = MutableSharedFlow<DetectionEventMutation>(extraBufferCapacity = 16)
        val events = mockk<DetectionEventsWebHandler>()
        every { events.mutationFlow() } returns flow
        every { events.replayBacklog(SseDetectionEventStream.REPLAY_EVENTS) } returns listOf(backlog)
        every { events.eventJson(backlog) } returns """{"id":"backlog-1"}"""
        every { events.eventJson(live) } returns """{"id":"live-1"}"""
        // A long interval: no ping may interleave with the two data frames.
        val producer = SseDetectionEventStream(events, pingIntervalMs = 60_000L)

        var session: InputStream? = null
        try {
            session = producer.open()
            assertNotNull("a fresh producer must hand out a session", session)
            val stream = session!!

            // The pump's opening retry hint precedes the content loop.
            assertEquals("retry: 3000\n\n", SseTestIo.readFully(stream, "retry: 3000\n\n".length))

            val backlogFrame = "data: {\"id\":\"backlog-1\"}\n\n"
            assertEquals(backlogFrame, SseTestIo.readFully(stream, backlogFrame.length))

            awaitSubscription(flow)
            assertTrue(flow.tryEmit(DetectionEventMutation.Upsert(live)))

            val liveFrame = "data: {\"id\":\"live-1\"}\n\n"
            assertEquals(liveFrame, SseTestIo.readFully(stream, liveFrame.length))
        } finally {
            session?.close()
        }
    }

    @Test
    fun `a quiet interval produces the ping comment frame`() {
        val backlog = event("backlog-1")
        val events = mockk<DetectionEventsWebHandler>()
        every { events.mutationFlow() } returns MutableSharedFlow<DetectionEventMutation>()
        every { events.replayBacklog(SseDetectionEventStream.REPLAY_EVENTS) } returns listOf(backlog)
        every { events.eventJson(backlog) } returns """{"id":"backlog-1"}"""
        val producer = SseDetectionEventStream(events, pingIntervalMs = 150L)

        var session: InputStream? = null
        try {
            session = producer.open()
            assertNotNull("a fresh producer must hand out a session", session)
            val stream = session!!

            assertEquals("retry: 3000\n\n", SseTestIo.readFully(stream, "retry: 3000\n\n".length))
            val backlogFrame = "data: {\"id\":\"backlog-1\"}\n\n"
            assertEquals(backlogFrame, SseTestIo.readFully(stream, backlogFrame.length))

            val pingFrame = ": ping\n\n"
            assertEquals(pingFrame, SseTestIo.readFully(stream, pingFrame.length))
        } finally {
            session?.close()
        }
    }

    @Test
    fun `deleted and cleared mutations frame as named events`() {
        val flow = MutableSharedFlow<DetectionEventMutation>(extraBufferCapacity = 16)
        val events = mockk<DetectionEventsWebHandler>()
        every { events.mutationFlow() } returns flow
        every { events.replayBacklog(SseDetectionEventStream.REPLAY_EVENTS) } returns emptyList()
        val producer = SseDetectionEventStream(events, pingIntervalMs = 60_000L)

        var session: InputStream? = null
        try {
            session = producer.open()
            assertNotNull(session)
            val stream = session!!
            assertEquals("retry: 3000\n\n", SseTestIo.readFully(stream, "retry: 3000\n\n".length))

            awaitSubscription(flow)
            assertTrue(flow.tryEmit(DetectionEventMutation.Deleted(listOf("gone-1", "gone-2"))))
            val deletedFrame = "event: deleted\ndata: {\"ids\":[\"gone-1\",\"gone-2\"]}\n\n"
            assertEquals(deletedFrame, SseTestIo.readFully(stream, deletedFrame.length))

            assertTrue(flow.tryEmit(DetectionEventMutation.Cleared))
            val clearedFrame = "event: cleared\ndata: {}\n\n"
            assertEquals(clearedFrame, SseTestIo.readFully(stream, clearedFrame.length))
        } finally {
            session?.close()
        }
    }
}
