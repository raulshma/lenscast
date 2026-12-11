package com.raulshma.lenscast.capture

import com.raulshma.lenscast.capture.model.DetectionEventDeepLink
import com.raulshma.lenscast.core.DetectionAlert
import com.raulshma.lenscast.core.EventKind
import com.raulshma.lenscast.core.push.WebPushSender
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Web Push sink adapter's call into [WebPushSender.notifyEvent], pinned.
 *
 * Both `eventId` and `deepLink` are plain [String]s (the sender's `eventId`
 * is also nullable, so a swap compiles silently): the event id rides the
 * encrypted payload (the service worker dedupes/acks on it) while the deep
 * link is the notification click target. Swapping them would put
 * `"#/events"` in the payload's `eventId` and the event's UUID in its click
 * `url`. The distinct sentinels below (`evt-123` vs `#/events`) make such a
 * swap fail here.
 */
class WebPushDetectionSinkTest {

    @Test
    fun `web push sink forwards eventId clipAvailable and deepLink to notifyEvent without swapping eventId and deepLink`() = runBlocking {
        val sender = mockk<WebPushSender>(relaxed = true)
        val alertSlot = slot<DetectionAlert>()
        val eventIdSlot = slot<String>()
        val clipAvailableSlot = slot<Boolean>()
        val deepLinkSlot = slot<String>()
        every {
            sender.notifyEvent(capture(alertSlot), capture(eventIdSlot), capture(clipAvailableSlot), capture(deepLinkSlot))
        } returns true

        val sink = WebPushDetectionSink { sender }
        val alert = DetectionAlert(
            kind = EventKind.MOTION,
            value = 42.0,
            zones = listOf("Doorway"),
            labels = listOf("person"),
            timestampMs = 1_700_000_000_000L,
        )

        val claimed = sink.dispatch(alert, eventId = "evt-123", clipAvailable = true)

        assertTrue(claimed)
        assertSame(alert, alertSlot.captured)
        assertEquals("evt-123", eventIdSlot.captured)
        assertEquals(true, clipAvailableSlot.captured)
        assertEquals("#/events", deepLinkSlot.captured)
        assertEquals(DetectionEventDeepLink.EVENTS, deepLinkSlot.captured)
        // The exact-value pin, and its swapped twin must never have been called.
        verify(exactly = 1) {
            sender.notifyEvent(alert, eventId = "evt-123", clipAvailable = true, deepLink = "#/events")
        }
        verify(exactly = 0) {
            sender.notifyEvent(alert, eventId = "#/events", clipAvailable = true, deepLink = "evt-123")
        }
    }

    @Test
    fun `web push sink claims nothing when the sender has no dispatch`() = runBlocking {
        val sender = mockk<WebPushSender>(relaxed = true)
        every { sender.notifyEvent(any(), any(), any(), any()) } returns false

        val sink = WebPushDetectionSink { sender }
        val alert = DetectionAlert(kind = EventKind.MOTION, value = 1.0, timestampMs = 1L)

        assertFalse(sink.dispatch(alert, eventId = "evt-123", clipAvailable = false))
        // A missing sender is a quiet no-op too.
        assertFalse(WebPushDetectionSink { null }.dispatch(alert, eventId = "evt-123", clipAvailable = false))
    }
}
