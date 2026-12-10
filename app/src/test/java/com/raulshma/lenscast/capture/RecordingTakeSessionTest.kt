package com.raulshma.lenscast.capture

import android.app.Notification
import android.content.Context
import androidx.camera.video.Recording
import androidx.camera.video.VideoRecordEvent
import com.raulshma.lenscast.camera.CameraService
import com.raulshma.lenscast.capture.model.RecordingConfig
import com.raulshma.lenscast.capture.model.RecordingFailurePolicy
import com.raulshma.lenscast.capture.model.RecordingFailureReason
import com.raulshma.lenscast.core.MediaCrypto
import com.raulshma.lenscast.data.CaptureHistoryStore
import com.raulshma.lenscast.data.SettingsDataStore
import com.raulshma.lenscast.streaming.StreamingManager
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.mockk.verifySequence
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
import org.robolectric.annotation.Config
import kotlin.math.max

/**
 * The shared take lifecycle's pins (issue #30): the hold ledger, the ordered
 * give-back, the teardown ladders, and the wedge-avoidance stop report —
 * formerly pinned twice, once per adapter, in `RecordingServiceTest` and
 * `HostedRecordingBackendHoldLedgerTest`. The adapters keep only their own
 * differences: the service's promotion refusal and retired guard
 * (`RecordingServiceTest`), the hosted two-hop start and mic-claim ordering
 * (`HostedRecordingBackendTest`).
 *
 * The camera mock keeps the same ref-count arithmetic the real CameraService
 * does — "what is still held" reads off the very numbers issue #30 corrupted.
 * The hooks fake stands in for both transports at once: its promotion can be
 * made to refuse, and its epilogue is counted instead of actually retiring a
 * service or cancelling a notification.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RecordingTakeSessionTest {

    private lateinit var context: Context
    private lateinit var scope: CoroutineScope

    private val cameraService: CameraService = mockk(relaxed = true)
    private val streamingManager: StreamingManager = mockk(relaxed = true)
    private val settingsDataStore: SettingsDataStore = mockk(relaxed = true)
    private val captureHistoryStore: CaptureHistoryStore = mockk(relaxed = true)

    private var keepAliveRefs = 0
    private var exclusiveSessionRefs = 0

    /** A callbacks fake that records every report the session makes. */
    private class FakeCallbacks : RecordingBackend.Callbacks {
        val started = mutableListOf<Pair<Long, RecordingConfig?>>()
        var finalizingCount = 0
        val failures = mutableListOf<Pair<RecordingFailureReason, String?>>()
        var stoppedCount = 0

        override fun onStarted(startedAtMs: Long, config: RecordingConfig?) {
            started += startedAtMs to config
        }

        override fun onFinalizing() {
            finalizingCount++
        }

        override fun onFailed(reason: RecordingFailureReason, detail: String?) {
            failures += reason to detail
        }

        override fun onStopped() {
            stoppedCount++
        }
    }

    /**
     * A hooks fake: promotion succeeds (recording itself in [promoteEvents],
     * unless [promoteError] is set to make it throw), the epilogue and the
     * stop-while-idle hook are counted, and failure causes map to the simple
     * name — the hostile-transport shape. The service's foreground-refusal
     * token is its adapter's own mapping, pinned in `RecordingServiceTest`.
     */
    private class FakeHooks(
        val promoteEvents: MutableList<String> = mutableListOf(),
    ) : RecordingTakeSession.Hooks {
        var promoteError: Throwable? = null
        var epilogueCount = 0
        var stopWhileIdleCount = 0

        override val logTag: String = "RecordingTakeSessionTest"

        override fun buildNotification(audioEnabled: Boolean): Notification =
            mockk(relaxed = true)

        override fun promote(notification: Notification, audioEnabled: Boolean) {
            promoteEvents += "promote"
            promoteError?.let { throw it }
        }

        override fun teardownEpilogue() {
            epilogueCount++
        }

        override fun mapStartFailureCause(error: Exception): String? =
            error.javaClass.simpleName.takeIf { it.isNotBlank() }

        override fun onStopWhileIdle() {
            stopWhileIdleCount++
        }
    }

    private lateinit var callbacks: FakeCallbacks
    private lateinit var hooks: FakeHooks

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        keepAliveRefs = 0
        exclusiveSessionRefs = 0
        callbacks = FakeCallbacks()
        hooks = FakeHooks()
        every { cameraService.acquireKeepAlive() } answers { keepAliveRefs++ }
        every { cameraService.releaseKeepAlive() } answers { keepAliveRefs = max(0, keepAliveRefs - 1) }
        every { cameraService.beginExclusiveSession() } answers { exclusiveSessionRefs++ }
        every { cameraService.endExclusiveSession() } answers { exclusiveSessionRefs = max(0, exclusiveSessionRefs - 1) }
        // Plaintext clips: the encrypted write path is not what these tests are about.
        every { settingsDataStore.mediaEncryptionEnabled } returns MutableStateFlow(false)
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    private fun session() = RecordingTakeSession(
        context = context,
        scope = scope,
        cameraService = cameraService,
        streamingManager = { streamingManager },
        settingsDataStore = settingsDataStore,
        captureHistoryStore = captureHistoryStore,
        mediaKeyProvider = { null },
        callbacks = callbacks,
        hooks = hooks,
    )

    @Test
    fun `a promotion the transport refuses gives back the mic claimed before it`() {
        // Audio is claimed before the promotion and the hold goes on the
        // ledger between them, so a refusal owes the stream its mic back —
        // once, not twice — and never touches the camera at all.
        val events = mutableListOf<String>()
        every { streamingManager.setRecordingAudioCaptureActive(any()) } answers {
            events += "claim:${firstArg<Boolean>()}"
        }
        hooks = FakeHooks(events)
        hooks.promoteError = IllegalStateException("promotion refused")

        session().startOnMain(RecordingConfig(includeAudio = true), audioEnabled = true, audioPreclaimed = false)

        assertEquals(listOf("claim:true", "promote", "claim:false"), events)
        verify(exactly = 0) { cameraService.bindRecording(any()) }
        verify(exactly = 0) { cameraService.unbindRecording() }
        assertEquals(0, keepAliveRefs)
        assertEquals(0, exclusiveSessionRefs)
        assertEquals(1, callbacks.stoppedCount)
        assertTrue("started is never reported", callbacks.started.isEmpty())
        assertEquals(
            listOf(RecordingFailureReason.START_FAILED to "IllegalStateException"),
            callbacks.failures,
        )
        assertEquals("the teardown epilogue ran once", 1, hooks.epilogueCount)
    }

    @Test
    fun `a pre-claimed mic is not re-claimed, and a refused promotion still gives it back`() {
        // The hosted shape: the claim was taken off-main before the session
        // began (claim precedes ask), so the ladder records the hold without
        // claiming again — and a refusal inside the ladder still owes it back.
        hooks.promoteError = IllegalStateException("promotion refused")

        session().startOnMain(RecordingConfig(includeAudio = true), audioEnabled = true, audioPreclaimed = true)

        verify(exactly = 0) { streamingManager.setRecordingAudioCaptureActive(true) }
        verify(exactly = 1) { streamingManager.setRecordingAudioCaptureActive(false) }
        assertEquals(1, callbacks.stoppedCount)
        assertTrue(callbacks.started.isEmpty())
    }

    @Test
    fun `a refused video-only start never touches the mic`() {
        hooks.promoteError = IllegalStateException("promotion refused")

        session().startOnMain(RecordingConfig(includeAudio = false), audioEnabled = false, audioPreclaimed = false)

        verify(exactly = 0) { streamingManager.setRecordingAudioCaptureActive(any()) }
        assertEquals(0, keepAliveRefs)
        assertEquals(1, callbacks.stoppedCount)
        assertTrue(callbacks.started.isEmpty())
    }

    @Test
    fun `a bind the camera refuses gives back every hold the start took, the session before the binding`() {
        // The whole camera conversation of that start, and nothing else: the
        // seam's bind ladder unbinds the standard session before each
        // attempt, so the refused bind owes a rebind — after the exclusive
        // session ends, because the seam skips a rebind while one is active.
        every { cameraService.bindRecording(any()) } returns false

        session().startOnMain(RecordingConfig(includeAudio = false), audioEnabled = false, audioPreclaimed = false)

        verifySequence {
            cameraService.acquireKeepAlive()
            cameraService.beginExclusiveSession()
            cameraService.captureTargetRotation()
            cameraService.bindRecording(any())
            cameraService.endExclusiveSession()
            cameraService.releaseKeepAlive()
            cameraService.unbindRecording()
        }
        assertEquals(0, keepAliveRefs)
        assertEquals(0, exclusiveSessionRefs)
        assertEquals(1, callbacks.stoppedCount)
        assertTrue(callbacks.started.isEmpty())
        assertEquals(
            listOf(RecordingFailureReason.START_FAILED to RecordingFailurePolicy.DETAIL_CAMERA_BIND_REFUSED),
            callbacks.failures,
        )
    }

    @Test
    fun `a release that throws neither keeps the later holds nor swallows the stop report`() {
        every { cameraService.bindRecording(any()) } returns false
        every { cameraService.unbindRecording() } throws IllegalStateException("camera provider gone")

        session().startOnMain(RecordingConfig(includeAudio = false), audioEnabled = false, audioPreclaimed = false)

        verify(exactly = 1) { cameraService.endExclusiveSession() }
        verify(exactly = 1) { cameraService.releaseKeepAlive() }
        assertEquals(0, keepAliveRefs)
        assertEquals(1, callbacks.stoppedCount)
    }

    @Test
    fun `repeated failed starts never release more than they took`() {
        // The stream is live: it holds its own keep-alive ref first. Each
        // failed start takes its own ref and gives exactly that one back, so
        // the ledger never over-releases the stream's hold no matter how
        // many cleanups run.
        every { cameraService.bindRecording(any()) } returns false
        cameraService.acquireKeepAlive()
        assertEquals(1, keepAliveRefs)

        val session = session()
        repeat(2) {
            session.startOnMain(
                RecordingConfig(includeAudio = false),
                audioEnabled = false,
                audioPreclaimed = false,
            )
            assertEquals("the stream's camera hold must survive each failed start", 1, keepAliveRefs)
            assertEquals(0, exclusiveSessionRefs)
        }
        assertEquals(2, callbacks.failures.size)
        assertEquals(2, callbacks.stoppedCount)
    }

    @Test
    fun `retire mid-recording stops the recorder, gives back every hold once, and reports stopped`() {
        // The live path needs a camera, so this plants the end state a start
        // that went live leaves behind — the reflective seam the CameraService
        // suites use — and drives the real retire ladder.
        val recording = mockk<Recording>(relaxed = true)
        val session = session()
        plantPhase(session, "Recording", recording)

        session.retire()

        verify(exactly = 1) { recording.stop() }
        verify(exactly = 1) { streamingManager.setRecordingAudioCaptureActive(false) }
        assertEquals(0, keepAliveRefs)
        assertEquals(0, exclusiveSessionRefs)
        verify(exactly = 1) { cameraService.unbindRecording() }
        assertEquals(1, callbacks.stoppedCount)
        assertEquals("destroy does not run the teardown epilogue", 0, hooks.epilogueCount)
    }

    @Test
    fun `retire mid-drain gives back every hold once and reports stopped without re-stopping the recorder`() {
        val recording = mockk<Recording>(relaxed = true)
        val session = session()
        plantPhase(session, "Finalizing", recording)

        session.retire()

        verify(exactly = 0) { recording.stop() }
        verify(exactly = 1) { streamingManager.setRecordingAudioCaptureActive(false) }
        assertEquals(0, keepAliveRefs)
        assertEquals(0, exclusiveSessionRefs)
        verify(exactly = 1) { cameraService.unbindRecording() }
        assertEquals(1, callbacks.stoppedCount)
        assertEquals(0, hooks.epilogueCount)
    }

    @Test
    fun `an errored Finalize reports recording_error with the CameraX error token`() {
        val recording = mockk<Recording>(relaxed = true)
        val session = session()
        plantPhase(session, "Finalizing", recording)

        session.onFinalized(VideoRecordEvent.Finalize.ERROR_INSUFFICIENT_STORAGE, null)

        assertEquals(1, callbacks.stoppedCount)
        assertEquals(
            listOf(RecordingFailureReason.RECORDING_ERROR to "insufficient_storage"),
            callbacks.failures,
        )
        assertEquals("the teardown epilogue ran once", 1, hooks.epilogueCount)
        assertEquals(0, keepAliveRefs)
        assertEquals(0, exclusiveSessionRefs)
    }

    @Test
    fun `a start arriving while the session is busy drops it and reports start_dropped`() {
        val recording = mockk<Recording>(relaxed = true)
        val session = session()
        plantPhase(session, "Recording", recording)

        session.startOnMain(RecordingConfig(includeAudio = false), audioEnabled = false, audioPreclaimed = false)

        assertEquals(listOf(RecordingFailureReason.START_DROPPED to null), callbacks.failures)
        assertEquals(0, callbacks.stoppedCount)
        verify(exactly = 0) { cameraService.bindRecording(any()) }
    }

    @Test
    fun `a stop while idle reports stopped anyway so the controller can never wedge`() {
        session().stopOnMain()

        assertEquals(1, callbacks.stoppedCount)
        assertEquals(0, callbacks.finalizingCount)
        assertEquals(1, hooks.stopWhileIdleCount)
        assertEquals("no teardown epilogue runs for an idle stop", 0, hooks.epilogueCount)
    }

    @Test
    fun `a stop while finalizing re-reports stopped without re-stopping the recorder`() {
        // The drain is already running; the re-report is the same idempotent
        // no-op, and the recorder is not stopped twice.
        val recording = mockk<Recording>(relaxed = true)
        val session = session()
        plantPhase(session, "Finalizing", recording)

        session.stopOnMain()

        assertEquals(1, callbacks.stoppedCount)
        assertEquals(0, callbacks.finalizingCount)
        verify(exactly = 0) { recording.stop() }
    }

    private fun plantPhase(session: RecordingTakeSession, phaseName: String, recording: Recording) {
        fun field(name: String) = RecordingTakeSession::class.java.getDeclaredField(name).apply { isAccessible = true }

        val phase = field("phase")
        phase.set(
            session,
            requireNotNull(phase.type.enumConstants).single { (it as Enum<*>).name == phaseName },
        )

        val holdClass = Class.forName("${RecordingTakeSession::class.java.name}\$Hold")
        @Suppress("UNCHECKED_CAST")
        val holds = field("holds").get(session) as MutableSet<Any>
        holds.addAll(requireNotNull(holdClass.enumConstants).toList())
        cameraService.acquireKeepAlive()
        cameraService.beginExclusiveSession()

        field("activeRecording").set(session, recording)
    }
}
