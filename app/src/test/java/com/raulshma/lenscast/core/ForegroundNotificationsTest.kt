package com.raulshma.lenscast.core

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ForegroundNotificationsTest {

    private val context: Context = RuntimeEnvironment.getApplication()

    // ── the registry: one distinct slot per foreground producer ──

    @Test
    fun `registry ids are all distinct`() {
        val ids = listOf(
            ForegroundNotifications.RECORDING_NOTIFICATION_ID,
            ForegroundNotifications.RUNTIME_NOTIFICATION_ID,
            ForegroundNotifications.UPDATE_NOTIFICATION_ID,
            ForegroundNotifications.INTERVAL_CAPTURE_NOTIFICATION_ID,
        )
        assertEquals(ids.size, ids.toSet().size)
    }

    @Test
    fun `registry ids keep their pinned slots`() {
        assertEquals(1001, ForegroundNotifications.RECORDING_NOTIFICATION_ID)
        assertEquals(1002, ForegroundNotifications.RUNTIME_NOTIFICATION_ID)
        assertEquals(1003, ForegroundNotifications.UPDATE_NOTIFICATION_ID)
        // Interval capture previously collided with streaming on 1002.
        assertEquals(1004, ForegroundNotifications.INTERVAL_CAPTURE_NOTIFICATION_ID)
    }

    // ── streaming message: url present names it, audio adds its clause ──

    @Test
    fun `streaming message names the target url`() {
        assertEquals(
            "Streaming to rtsp://192.168.1.10:8554/live",
            ForegroundNotifications.streamingMessage(context, "rtsp://192.168.1.10:8554/live", includeAudio = false)
        )
    }

    @Test
    fun `streaming message with audio names video and audio`() {
        assertEquals(
            "Streaming video and audio to rtsp://host:8554/live",
            ForegroundNotifications.streamingMessage(context, "rtsp://host:8554/live", includeAudio = true)
        )
    }

    @Test
    fun `streaming message without url falls back to the generic feed line`() {
        assertEquals(
            "Streaming camera feed",
            ForegroundNotifications.streamingMessage(context, null, includeAudio = false)
        )
        assertEquals(
            "Streaming camera feed with audio",
            ForegroundNotifications.streamingMessage(context, null, includeAudio = true)
        )
    }

    @Test
    fun `empty url counts as missing for the streaming message`() {
        // isNullOrEmpty, not just null: a blank extra must not render
        // "Streaming to ".
        assertEquals(
            "Streaming camera feed",
            ForegroundNotifications.streamingMessage(context, "", includeAudio = false)
        )
        assertEquals(
            "Streaming camera feed with audio",
            ForegroundNotifications.streamingMessage(context, "", includeAudio = true)
        )
    }

    // ── interval-capture message: the in-flight photo of the series ──

    // server message: names the server URL when known

    @Test
    fun `server message names the stream url`() {
        assertEquals(
            "Camera server active at http://192.168.1.10:8080/stream",
            ForegroundNotifications.serverMessage(context, "http://192.168.1.10:8080/stream")
        )
    }

    @Test
    fun `server message without a url stays generic`() {
        assertEquals("Camera server active", ForegroundNotifications.serverMessage(context, null))
        assertEquals("Camera server active", ForegroundNotifications.serverMessage(context, ""))
    }

    @Test
    fun `interval message shows the first photo as photo one`() {
        assertEquals(
            "Capturing photo 1 of 4",
            ForegroundNotifications.intervalCaptureMessage(context, completedCaptures = 0, totalCaptures = 4)
        )
    }

    @Test
    fun `interval message mid-series counts from the completed captures`() {
        assertEquals(
            "Capturing photo 3 of 5",
            ForegroundNotifications.intervalCaptureMessage(context, completedCaptures = 2, totalCaptures = 5)
        )
    }

    @Test
    fun `interval message final tick shows the last photo not a done state`() {
        // The next tick after the final capture is never enqueued; the last
        // foreground notification is the one taking the final photo.
        assertEquals(
            "Capturing photo 4 of 4",
            ForegroundNotifications.intervalCaptureMessage(context, completedCaptures = 3, totalCaptures = 4)
        )
    }

    @Test
    fun `interval message with a single capture is photo one of one`() {
        assertEquals(
            "Capturing photo 1 of 1",
            ForegroundNotifications.intervalCaptureMessage(context, completedCaptures = 0, totalCaptures = 1)
        )
    }

    @Test
    fun `interval message without a total stays generic`() {
        // totalCaptures of 0 means the series never declared a size; the
        // in-flight count alone would read "photo 1 of 0", so the line
        // stays generic instead.
        assertEquals(
            "Capturing interval photo",
            ForegroundNotifications.intervalCaptureMessage(context, completedCaptures = 0, totalCaptures = 0)
        )
        assertEquals(
            "Capturing interval photo",
            ForegroundNotifications.intervalCaptureMessage(context, completedCaptures = 2, totalCaptures = 0)
        )
    }

    // ── surveillance message: same url/audio matrix as streaming ──

    @Test
    fun `surveillance message names the target url`() {
        assertEquals(
            "Monitoring at http://192.168.1.10:8080/stream",
            ForegroundNotifications.surveillanceMessage(context, "http://192.168.1.10:8080/stream", includeAudio = false)
        )
        assertEquals(
            "Monitoring with audio at http://192.168.1.10:8080/stream",
            ForegroundNotifications.surveillanceMessage(context, "http://192.168.1.10:8080/stream", includeAudio = true)
        )
    }

    @Test
    fun `surveillance message without url stays generic`() {
        assertEquals(
            "Monitoring camera",
            ForegroundNotifications.surveillanceMessage(context, null, includeAudio = false)
        )
        assertEquals(
            "Monitoring camera with audio",
            ForegroundNotifications.surveillanceMessage(context, "", includeAudio = true)
        )
    }
}

/**
 * The de resources resolve through the same calls: the notification lines
 * are resource-backed, so a German device never sees the English copy.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "de")
class ForegroundNotificationsGermanTest {

    private val context: Context = RuntimeEnvironment.getApplication()

    @Test
    fun `streaming message resolves to german`() {
        assertEquals(
            "Streaming an rtsp://host:8554/live",
            ForegroundNotifications.streamingMessage(context, "rtsp://host:8554/live", includeAudio = false)
        )
    }

    @Test
    fun `interval message resolves to german`() {
        assertEquals(
            "Foto 3 von 5 wird aufgenommen",
            ForegroundNotifications.intervalCaptureMessage(context, completedCaptures = 2, totalCaptures = 5)
        )
    }
}
