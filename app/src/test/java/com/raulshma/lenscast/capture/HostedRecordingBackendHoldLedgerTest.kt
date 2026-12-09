package com.raulshma.lenscast.capture

import android.content.Context
import android.os.Looper
import com.raulshma.lenscast.camera.CameraService
import com.raulshma.lenscast.capture.model.RecordingConfig
import com.raulshma.lenscast.capture.model.RecordingFailureReason
import com.raulshma.lenscast.capture.model.RecordingQuality
import com.raulshma.lenscast.capture.model.RecordingTrigger
import com.raulshma.lenscast.data.CaptureHistoryStore
import com.raulshma.lenscast.data.SettingsDataStore
import com.raulshma.lenscast.streaming.StreamingManager
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Issue #30's regression pin: a recording start that dies partway must give
 * back **only** the holds it actually took, so a stream that was already
 * holding the camera keeps it.
 *
 * The bug this guards was a cleanup that released a camera keep-alive the
 * recording never acquired — the ref count fell to zero while the streaming
 * session stayed active, and the camera closed underneath a live stream. Here
 * the stream's ref is taken first, the recording takes its own, the camera
 * seam then refuses the bind, and the count must land back on the stream's
 * one ref rather than on zero.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HostedRecordingBackendHoldLedgerTest {

    private lateinit var context: Context
    private lateinit var scope: CoroutineScope

    private val cameraService: CameraService = mockk(relaxed = true)
    private val streamingManager: StreamingManager = mockk(relaxed = true)
    private val settingsDataStore: SettingsDataStore = mockk(relaxed = true)
    private val captureHistoryStore: CaptureHistoryStore = mockk(relaxed = true)

    private var keepAliveRefs = 0
    private var exclusiveSessions = 0
    private val failures = mutableListOf<String?>()

    private val callbacks = object : RecordingBackend.Callbacks {
        override fun onStarted(startedAtMs: Long, config: RecordingConfig) = Unit
        override fun onFinalizing() = Unit
        override fun onFailed(reason: RecordingFailureReason, detail: String?) {
            failures += detail
        }
        override fun onStopped() = Unit
    }

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        keepAliveRefs = 0
        exclusiveSessions = 0
        failures.clear()
        every { cameraService.acquireKeepAlive() } answers { keepAliveRefs++ }
        every { cameraService.releaseKeepAlive() } answers { keepAliveRefs = maxOf(0, keepAliveRefs - 1) }
        every { cameraService.beginExclusiveSession() } answers { exclusiveSessions++ }
        every { cameraService.endExclusiveSession() } answers { exclusiveSessions = maxOf(0, exclusiveSessions - 1) }
        // The camera seam refuses the recording bind, so the start dies after
        // it has taken its keeps — the shape issue #30 is about.
        every { cameraService.bindRecording(any()) } returns false
        every { settingsDataStore.mediaEncryptionEnabled } returns MutableStateFlow(false)
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    private fun backend() = HostedRecordingBackend(
        context = context,
        scope = scope,
        cameraService = cameraService,
        streamingManager = { streamingManager },
        settingsDataStore = settingsDataStore,
        captureHistoryStore = captureHistoryStore,
        mediaKeyProvider = { null },
        ensureHostMicrophoneStanding = null,
        callbacks = callbacks,
    )

    /** Idles the main looper until [condition] holds, or fails the test. */
    private fun awaitMain(description: String, condition: () -> Boolean) {
        val mainLooper = shadowOf(Looper.getMainLooper())
        val deadline = System.currentTimeMillis() + 10_000
        while (!condition() && System.currentTimeMillis() < deadline) {
            mainLooper.idle()
            Thread.sleep(5)
        }
        mainLooper.idle()
        assertTrue("timed out waiting for $description", condition())
    }

    @Test
    fun `a start that dies after taking its keeps leaves the stream's keep-alive intact`() {
        // The streaming session already holds the camera.
        cameraService.acquireKeepAlive()
        assertEquals(1, keepAliveRefs)

        backend().start(
            RecordingConfig(
                quality = RecordingQuality.MEDIUM,
                includeAudio = false,
                trigger = RecordingTrigger.MOTION,
            ),
        )

        awaitMain("the failed start to report") { failures.isNotEmpty() }

        // The recording took its own ref and gave exactly that one back.
        assertEquals("the stream's camera hold must survive the failed start", 1, keepAliveRefs)
        assertEquals("the recording's exclusive session must be given back", 0, exclusiveSessions)
    }

    @Test
    fun `repeated failed starts never release more than they took`() {
        cameraService.acquireKeepAlive()

        // Two starts land back to back and both die at the bind. Each must
        // give back only its own ref, so the ledger never over-releases the
        // stream's hold no matter how many cleanups run.
        val backend = backend()
        backend.start(RecordingConfig(includeAudio = false, trigger = RecordingTrigger.MOTION))
        backend.start(RecordingConfig(includeAudio = false, trigger = RecordingTrigger.MOTION))

        awaitMain("the starts to settle") { failures.size >= 1 }
        // Let any trailing teardown land before reading the ledger.
        awaitMain("the ledger to settle") { keepAliveRefs == 1 }

        assertEquals("no failed start may release a ref it never took", 1, keepAliveRefs)
        assertEquals(0, exclusiveSessions)
    }
}
