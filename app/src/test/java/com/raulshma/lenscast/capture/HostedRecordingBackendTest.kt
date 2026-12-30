package com.raulshma.lenscast.capture

import android.Manifest
import android.app.Application
import android.content.Context
import android.os.Looper
import com.raulshma.lenscast.camera.CameraService
import com.raulshma.lenscast.capture.model.RecordingConfig
import com.raulshma.lenscast.capture.model.RecordingFailurePolicy
import com.raulshma.lenscast.capture.model.RecordingFailureReason
import com.raulshma.lenscast.data.CaptureHistoryStore
import com.raulshma.lenscast.data.SettingsDataStore
import com.raulshma.lenscast.streaming.StreamingManager
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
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
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The hosted adapter's own pins. The take lifecycle it drives — ledger,
 * ordered give-back, teardown — is [RecordingTakeSession]'s and is pinned
 * once in `RecordingTakeSessionTest` (the bind-refusal and repeated-start
 * cases that used to live here as a second ledger pin moved there). What
 * remains is what only this backend does: the two-hop start (phase guard on
 * Main, microphone claim off-main, session back on Main), the
 * claim-precedes-ask ordering the host's MICROPHONE verdict depends on, and
 * the stop-before-start window across that hop.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HostedRecordingBackendTest {

    private lateinit var context: Context
    private lateinit var scope: CoroutineScope

    private val cameraService: CameraService = mockk(relaxed = true)
    private val streamingManager: StreamingManager = mockk(relaxed = true)
    private val settingsDataStore: SettingsDataStore = mockk(relaxed = true)
    private val captureHistoryStore: CaptureHistoryStore = mockk(relaxed = true)

    private var keepAliveRefs = 0
    private var exclusiveSessions = 0
    private val failures = mutableListOf<Pair<RecordingFailureReason, String?>>()
    private var stoppedCount = 0
    private var startedCount = 0

    private val callbacks = object : RecordingBackend.Callbacks {
        override fun onStarted(startedAtMs: Long, config: RecordingConfig?) {
            startedCount++
        }

        override fun onFinalizing() = Unit

        override fun onFailed(reason: RecordingFailureReason, detail: String?) {
            failures += reason to detail
        }

        override fun onStopped() {
            stoppedCount++
        }
    }

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        keepAliveRefs = 0
        exclusiveSessions = 0
        failures.clear()
        stoppedCount = 0
        startedCount = 0
        every { cameraService.acquireKeepAlive() } answers { keepAliveRefs++ }
        every { cameraService.releaseKeepAlive() } answers { keepAliveRefs = maxOf(0, keepAliveRefs - 1) }
        every { cameraService.beginExclusiveSession() } answers { exclusiveSessions++ }
        every { cameraService.endExclusiveSession() } answers { exclusiveSessions = maxOf(0, exclusiveSessions - 1) }
        // The camera seam refuses the recording bind, so a start that comes
        // live dies after it has taken its keeps — the shape issue #30 is about.
        every { cameraService.bindRecording(any()) } returns false
        every { settingsDataStore.mediaEncryptionEnabled } returns MutableStateFlow(false)
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    private fun backend(ensureHostMicrophoneStanding: (suspend () -> Boolean)?) =
        HostedRecordingBackend(
            context = context,
            scope = scope,
            cameraService = cameraService,
            streamingManager = { streamingManager },
            settingsDataStore = settingsDataStore,
            captureHistoryStore = captureHistoryStore,
            mediaKeyProvider = { null },
            ensureHostMicrophoneStanding = ensureHostMicrophoneStanding,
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
    fun `the microphone claim precedes the ask and is released when the host cannot honour it`() {
        // The claim has to land before the host is asked for MICROPHONE
        // standing: the host's `microphoneTypeNeeded()` verdict is what
        // decides whether its next typed promotion carries MICROPHONE, so a
        // claim taken after the ask leaves the host camera-only and every
        // hosted clip silent. A claim the host refuses is handed straight
        // back, and the take runs video-only into the failing bind.
        shadowOf(context as Application).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val events = Collections.synchronizedList(mutableListOf<String>())
        every { streamingManager.setRecordingAudioCaptureActive(any()) } answers {
            events += "claim:${firstArg<Boolean>()}"
        }

        // The streaming session already holds the camera.
        cameraService.acquireKeepAlive()
        assertEquals(1, keepAliveRefs)

        backend(ensureHostMicrophoneStanding = {
            events += "ask"
            false
        }).start(RecordingConfig(includeAudio = true))

        awaitMain("the failed start to report") { failures.isNotEmpty() }

        assertEquals(listOf("claim:true", "ask", "claim:false"), events.toList())
        assertEquals(
            listOf(RecordingFailureReason.START_FAILED to RecordingFailurePolicy.DETAIL_CAMERA_BIND_REFUSED),
            failures,
        )
        // The recording took its own ref and gave exactly that one back; the
        // refused claim was released exactly once (by the claim, not again by
        // the teardown, which never held the audio hold).
        assertEquals("the stream's camera hold must survive the failed start", 1, keepAliveRefs)
        assertEquals(0, exclusiveSessions)
    }

    @Test
    fun `a refused foreground microphone request still reaches the video bind and releases the mic`() {
        shadowOf(context as Application).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val claims = Collections.synchronizedList(mutableListOf<Boolean>())
        every { streamingManager.setRecordingAudioCaptureActive(any()) } answers {
            claims += firstArg<Boolean>()
        }
        backend { throw SecurityException("microphone denied") }.start(RecordingConfig(includeAudio = true))
        awaitMain("the video-only bind to report") { failures.isNotEmpty() }
        assertEquals(listOf(true, false), claims.toList())
        assertEquals(RecordingFailurePolicy.DETAIL_CAMERA_BIND_REFUSED, failures.single().second)
    }

    @Test
    fun `a stop landing while the mic standing resolves keeps the take from ever coming live`() {
        // The two-hop window: beginStart has claimed the mic off-main and is
        // waiting on the host's standing when the stop lands. The stop has
        // already reported onStopped, so when the standing resolves the take
        // must drop itself — never bind, never start — and hand the claim back.
        shadowOf(context as Application).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val standingEntered = CountDownLatch(1)
        val releaseStanding = CountDownLatch(1)

        val backend = backend(ensureHostMicrophoneStanding = {
            standingEntered.countDown()
            releaseStanding.await(10, TimeUnit.SECONDS)
            true
        })
        backend.start(RecordingConfig(includeAudio = true))

        awaitMain("the mic standing to be asked") { standingEntered.count == 0L }

        backend.stop()

        awaitMain("the stop to report") { stoppedCount == 1 }

        releaseStanding.countDown()

        awaitMain("the dropped start to report") {
            failures.any { it.first == RecordingFailureReason.START_DROPPED }
        }

        verify(exactly = 0) { cameraService.bindRecording(any()) }
        verify(exactly = 1) { streamingManager.setRecordingAudioCaptureActive(true) }
        verify(exactly = 1) { streamingManager.setRecordingAudioCaptureActive(false) }
        assertEquals(0, startedCount)
        assertEquals("the stop reported once; the drop does not re-report", 1, stoppedCount)
        assertEquals(0, keepAliveRefs)
        assertEquals(0, exclusiveSessions)
    }
}
