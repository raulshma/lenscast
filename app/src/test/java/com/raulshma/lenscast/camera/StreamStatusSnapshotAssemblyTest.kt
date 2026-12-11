package com.raulshma.lenscast.camera

import app.cash.turbine.test
import com.raulshma.lenscast.camera.model.StreamStatus
import com.raulshma.lenscast.streaming.StreamingManager
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.time.Duration.Companion.seconds

/**
 * The CameraViewModel stream-status assembly — [StreamStatusSnapshotAssembly]
 * over a stubbed [StreamingManager] (`StreamStatusSnapshot.build` itself is
 * pinned by StreamStatusSnapshotTest; this suite pins WHICH manager flow
 * feeds which input slot).
 *
 * No swap can hide: the seven boolean slots carry pairwise-distinct truth
 * patterns across the four vectors —
 *   isStreaming 1010 · isWebActive 1100 · isServerRunning 1001 ·
 *   isAudioActive 0110 · isRtspActive 0101 · isWebEnabled 0011 ·
 *   isRtspEnabled 1110
 * — so swapping any two slots (e.g. AudioInputs.isRtspActive fed from the
 * audio-active flow, or the outer combine's enable flags exchanged) changes
 * the expected snapshot in at least one vector. The URL/clientCount slots
 * carry a distinct value per slot per vector, and the live-flip test moves
 * ONE input at a time over a single collection, so a mis-wired slot shows
 * up as the wrong field changing.
 */
class StreamStatusSnapshotAssemblyTest {

    private val isStreamingFlow = MutableStateFlow(false)
    private val isWebStreamingActiveFlow = MutableStateFlow(false)
    private val isServerRunningFlow = MutableStateFlow(false)
    private val streamUrlFlow = MutableStateFlow("")
    private val clientCountFlow = MutableStateFlow(0)
    private val isAudioStreamingFlow = MutableStateFlow(false)
    private val audioStreamUrlFlow = MutableStateFlow("")
    private val isRtspRunningFlow = MutableStateFlow(false)
    private val rtspUrlFlow = MutableStateFlow("")
    private val isWebEnabledFlow = MutableStateFlow(false)
    private val isRtspEnabledFlow = MutableStateFlow(false)

    private val manager: StreamingManager = mockk<StreamingManager>(relaxed = true).also { stub ->
        every { stub.isStreaming } returns isStreamingFlow
        every { stub.isWebStreamingActive } returns isWebStreamingActiveFlow
        every { stub.isServerRunning } returns isServerRunningFlow
        every { stub.streamUrl } returns streamUrlFlow
        every { stub.clientCount } returns clientCountFlow
        every { stub.isAudioStreaming } returns isAudioStreamingFlow
        every { stub.audioStreamUrl } returns audioStreamUrlFlow
        every { stub.isRtspRunning } returns isRtspRunningFlow
        every { stub.rtspUrl } returns rtspUrlFlow
        every { stub.isWebEnabled } returns isWebEnabledFlow
        every { stub.isRtspEnabled } returns isRtspEnabledFlow
    }

    private data class Input(
        val isStreaming: Boolean,
        val isWebStreamingActive: Boolean,
        val isServerRunning: Boolean,
        val streamUrl: String,
        val clientCount: Int,
        val isAudioStreaming: Boolean,
        val audioStreamUrl: String,
        val isRtspRunning: Boolean,
        val rtspUrl: String,
        val isWebEnabled: Boolean,
        val isRtspEnabled: Boolean,
    )

    private fun set(input: Input) {
        isStreamingFlow.value = input.isStreaming
        isWebStreamingActiveFlow.value = input.isWebStreamingActive
        isServerRunningFlow.value = input.isServerRunning
        streamUrlFlow.value = input.streamUrl
        clientCountFlow.value = input.clientCount
        isAudioStreamingFlow.value = input.isAudioStreaming
        audioStreamUrlFlow.value = input.audioStreamUrl
        isRtspRunningFlow.value = input.isRtspRunning
        rtspUrlFlow.value = input.rtspUrl
        isWebEnabledFlow.value = input.isWebEnabled
        isRtspEnabledFlow.value = input.isRtspEnabled
    }

    /** Every output field asserted by name — a slot swap names its field here. */
    private fun assertStatus(expected: StreamStatus, actual: StreamStatus) {
        assertEquals("isActive", expected.isActive, actual.isActive)
        assertEquals("isWebActive", expected.isWebActive, actual.isWebActive)
        assertEquals("isServerRunning", expected.isServerRunning, actual.isServerRunning)
        assertEquals("url", expected.url, actual.url)
        assertEquals("clientCount", expected.clientCount, actual.clientCount)
        assertEquals("isAudioActive", expected.isAudioActive, actual.isAudioActive)
        assertEquals("audioUrl", expected.audioUrl, actual.audioUrl)
        assertEquals("isRtspActive", expected.isRtspActive, actual.isRtspActive)
        assertEquals("rtspUrl", expected.rtspUrl, actual.rtspUrl)
        assertEquals("isWebEnabled", expected.isWebEnabled, actual.isWebEnabled)
        assertEquals("isRtspEnabled", expected.isRtspEnabled, actual.isRtspEnabled)
        assertEquals(expected, actual)
    }

    @Test
    fun `four rotating vectors land every manager flow on its own snapshot field`() = runBlocking {
        val vectors = listOf(
            Input(
                isStreaming = true, isWebStreamingActive = true, isServerRunning = true,
                streamUrl = "http://alpha-phone:8080/stream", clientCount = 3,
                isAudioStreaming = false, audioStreamUrl = "http://alpha-phone:8080/audio",
                isRtspRunning = false, rtspUrl = "rtsp://alpha-phone:8554/live",
                isWebEnabled = false, isRtspEnabled = true,
            ) to StreamStatus(
                isActive = true, isWebActive = true, isServerRunning = true,
                url = "http://alpha-phone:8080/stream", clientCount = 3,
                isAudioActive = false, audioUrl = "http://alpha-phone:8080/audio",
                isRtspActive = false, rtspUrl = "rtsp://alpha-phone:8554/live",
                isWebEnabled = false, isRtspEnabled = true,
            ),
            Input(
                isStreaming = false, isWebStreamingActive = true, isServerRunning = false,
                streamUrl = "http://bravo-phone:8081/feed", clientCount = 0,
                isAudioStreaming = true, audioStreamUrl = "http://bravo-phone:8081/mic",
                isRtspRunning = true, rtspUrl = "rtsp://bravo-phone:8555/main",
                isWebEnabled = false, isRtspEnabled = true,
            ) to StreamStatus(
                isActive = false, isWebActive = true, isServerRunning = false,
                url = "http://bravo-phone:8081/feed", clientCount = 0,
                isAudioActive = true, audioUrl = "http://bravo-phone:8081/mic",
                isRtspActive = true, rtspUrl = "rtsp://bravo-phone:8555/main",
                isWebEnabled = false, isRtspEnabled = true,
            ),
            Input(
                isStreaming = true, isWebStreamingActive = false, isServerRunning = false,
                streamUrl = "http://charlie-phone:8082/view", clientCount = 7,
                isAudioStreaming = true, audioStreamUrl = "http://charlie-phone:8082/voice",
                isRtspRunning = false, rtspUrl = "rtsp://charlie-phone:8556/alt",
                isWebEnabled = true, isRtspEnabled = true,
            ) to StreamStatus(
                isActive = true, isWebActive = false, isServerRunning = false,
                url = "http://charlie-phone:8082/view", clientCount = 7,
                isAudioActive = true, audioUrl = "http://charlie-phone:8082/voice",
                isRtspActive = false, rtspUrl = "rtsp://charlie-phone:8556/alt",
                isWebEnabled = true, isRtspEnabled = true,
            ),
            Input(
                isStreaming = false, isWebStreamingActive = false, isServerRunning = true,
                streamUrl = "http://delta-phone:8083/only", clientCount = 1,
                isAudioStreaming = false, audioStreamUrl = "http://delta-phone:8083/sound",
                isRtspRunning = true, rtspUrl = "rtsp://delta-phone:8557/extra",
                isWebEnabled = true, isRtspEnabled = false,
            ) to StreamStatus(
                isActive = false, isWebActive = false, isServerRunning = true,
                url = "http://delta-phone:8083/only", clientCount = 1,
                isAudioActive = false, audioUrl = "http://delta-phone:8083/sound",
                isRtspActive = true, rtspUrl = "rtsp://delta-phone:8557/extra",
                isWebEnabled = true, isRtspEnabled = false,
            ),
        )

        for ((input, expected) in vectors) {
            set(input)
            assertStatus(expected, StreamStatusSnapshotAssembly.flow(manager).first())
        }
    }

    @Test
    fun `each single manager flip moves only its own snapshot field live`() = runBlocking {
        set(
            Input(
                isStreaming = true, isWebStreamingActive = false, isServerRunning = true,
                streamUrl = "http://live-phone:8080/main", clientCount = 4,
                isAudioStreaming = false, audioStreamUrl = "http://live-phone:8080/voice",
                isRtspRunning = true, rtspUrl = "rtsp://live-phone:8554/main",
                isWebEnabled = false, isRtspEnabled = true,
            ),
        )
        var expected = StreamStatus(
            isActive = true, isWebActive = false, isServerRunning = true,
            url = "http://live-phone:8080/main", clientCount = 4,
            isAudioActive = false, audioUrl = "http://live-phone:8080/voice",
            isRtspActive = true, rtspUrl = "rtsp://live-phone:8554/main",
            isWebEnabled = false, isRtspEnabled = true,
        )

        StreamStatusSnapshotAssembly.flow(manager).test(10.seconds) {
            assertStatus(expected, awaitItem())

            // Audio combine slots, one at a time (the isRtspActive=isAudioActive
            // swap dies on the first two flips).
            isRtspRunningFlow.value = false
            expected = expected.copy(isRtspActive = false)
            assertStatus(expected, awaitItem())

            isAudioStreamingFlow.value = true
            expected = expected.copy(isAudioActive = true)
            assertStatus(expected, awaitItem())

            audioStreamUrlFlow.value = "http://live-phone:9999/voice2"
            expected = expected.copy(audioUrl = "http://live-phone:9999/voice2")
            assertStatus(expected, awaitItem())

            rtspUrlFlow.value = "rtsp://live-phone:9999/changed"
            expected = expected.copy(rtspUrl = "rtsp://live-phone:9999/changed")
            assertStatus(expected, awaitItem())

            // Video combine slots.
            isStreamingFlow.value = false
            expected = expected.copy(isActive = false)
            assertStatus(expected, awaitItem())

            isWebStreamingActiveFlow.value = true
            expected = expected.copy(isWebActive = true)
            assertStatus(expected, awaitItem())

            isServerRunningFlow.value = false
            expected = expected.copy(isServerRunning = false)
            assertStatus(expected, awaitItem())

            streamUrlFlow.value = "http://live-phone:9999/changed"
            expected = expected.copy(url = "http://live-phone:9999/changed")
            assertStatus(expected, awaitItem())

            clientCountFlow.value = 9
            expected = expected.copy(clientCount = 9)
            assertStatus(expected, awaitItem())

            // The outer combine's enable flags.
            isWebEnabledFlow.value = true
            expected = expected.copy(isWebEnabled = true)
            assertStatus(expected, awaitItem())

            isRtspEnabledFlow.value = false
            expected = expected.copy(isRtspEnabled = false)
            assertStatus(expected, awaitItem())

            cancelAndIgnoreRemainingEvents()
        }
    }
}
