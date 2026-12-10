package com.raulshma.lenscast.capture

import android.app.Application
import android.app.ForegroundServiceStartNotAllowedException
import android.content.Intent
import android.net.Uri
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
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.math.max

/**
 * The recording host stand-in: [RecordingHost] is narrow enough for a test
 * application to implement, so the real service runs against it. Every
 * collaborator the service reads is a mock the tests verify against, and the
 * camera mock keeps the same ref-count arithmetic the real CameraService
 * does — "what is still held" reads off the very numbers issue #30
 * corrupted.
 */
class RecordingServiceTestApplication : Application(), RecordingHost {
    var keepAliveRefs = 0
        private set
    var exclusiveSessionRefs = 0
        private set

    val camera = mockk<CameraService>(relaxed = true)
    val streaming = mockk<StreamingManager>(relaxed = true)
    val controller = mockk<RecordingController>(relaxed = true)
    private val settings = mockk<SettingsDataStore>(relaxed = true)

    init {
        every { camera.acquireKeepAlive() } answers { keepAliveRefs++ }
        every { camera.releaseKeepAlive() } answers { keepAliveRefs = max(0, keepAliveRefs - 1) }
        every { camera.beginExclusiveSession() } answers { exclusiveSessionRefs++ }
        every { camera.endExclusiveSession() } answers { exclusiveSessionRefs = max(0, exclusiveSessionRefs - 1) }
        // Plaintext clips: the encrypted write path is not what these tests are about.
        every { settings.mediaEncryptionEnabled } returns MutableStateFlow(false)
    }

    override val cameraService: CameraService get() = camera
    override val streamingManager: StreamingManager get() = streaming
    override val settingsDataStore: SettingsDataStore get() = settings
    override val mediaKeyProvider: MediaCrypto.KeyProvider =
        MediaCrypto.KeyProvider { throw IllegalStateException("this harness has no key material") }
    override val captureHistoryStore: CaptureHistoryStore = mockk(relaxed = true)
    override val recordingController: RecordingController get() = controller
}

/**
 * The service adapter's own pins (issue #30): the take lifecycle it drives —
 * ledger, ordered give-back, teardown ladders — is [RecordingTakeSession]'s
 * and is pinned once in `RecordingTakeSessionTest`. What remains here is
 * what only the service does: its typed foreground promotion and refusal
 * mapping, the `stopForeground` + `stopSelf` epilogue, and the
 * destroy/retire guard over late Finalize events.
 *
 * Issue #30 ("camera closes when LensCast goes to the background"): a start
 * whose foreground promotion Android refused ran the whole teardown ladder
 * over holds it never took — it dropped the live stream's keep-alive, ended
 * an exclusive session it never began, and rebound the stream's camera. The
 * session now keeps a ledger and gives back exactly what it took.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = RecordingServiceTestApplication::class)
class RecordingServiceTest {

    private lateinit var app: RecordingServiceTestApplication
    private lateinit var service: RecordingService

    @Before
    fun createService() {
        app = RuntimeEnvironment.getApplication() as RecordingServiceTestApplication
        service = Robolectric.buildService(RecordingService::class.java).create().get()
    }

    private fun startIntent(includeAudio: Boolean = true) = Intent(service, RecordingService::class.java).apply {
        action = RecordingService.ACTION_START
        putExtra(
            RecordingService.EXTRA_CONFIG,
            RecordingConfigJson.encode(RecordingConfig(includeAudio = includeAudio)),
        )
    }

    /** The platform's refusal of the promotion — what a background start throws on Android 12+. */
    private fun refusePromotion() {
        shadowOf(service).setThrowInStartForeground(
            ForegroundServiceStartNotAllowedException("startForegroundService not allowed from background"),
        )
    }

    /** The start never came live: stopped was reported once, started never, and the service retired. */
    private fun assertFailedStartRetired() {
        verify(exactly = 1) { app.controller.onServiceStopped() }
        verify(exactly = 0) { app.controller.onServiceStarted(any(), any()) }
        assertTrue("the service retires itself", shadowOf(service).isStoppedBySelf)
    }

    @Test
    fun `a start Android refuses while a stream holds the camera leaves the stream's keep-alive standing`() {
        // The stream is live: StreamingSession is holding the camera's keep-alive.
        app.camera.acquireKeepAlive()
        refusePromotion()

        service.onStartCommand(startIntent(includeAudio = false), 0, 1)

        assertEquals("the stream still holds its keep-alive", 1, app.keepAliveRefs)
        assertEquals("no exclusive session was begun or ended", 0, app.exclusiveSessionRefs)
        verify(exactly = 0) { app.camera.bindRecording(any()) }
        verify(exactly = 0) { app.camera.unbindRecording() }
        assertFailedStartRetired()
        verify(exactly = 1) {
            app.controller.onServiceFailed(
                RecordingFailureReason.START_FAILED,
                RecordingFailurePolicy.DETAIL_FOREGROUND_START_REFUSED,
            )
        }

        // The retired service's destroy adds nothing.
        service.onDestroy()
        assertEquals(1, app.keepAliveRefs)
        verify(exactly = 1) { app.controller.onServiceStopped() }
    }

    @Test
    fun `a late Finalize after destroy, success or error, changes nothing`() {
        val recording = mockk<Recording>(relaxed = true)
        plantPhase("Finalizing", recording)
        val tempFile = java.io.File.createTempFile("lenscast_late_", ".mp4", app.cacheDir)
        val session = service.takeSession
        val pendingOutputClass = Class.forName("${RecordingTakeSession::class.java.name}\$PendingOutput")
        val ctor = pendingOutputClass.getDeclaredConstructor(
            java.io.File::class.java,
            android.content.ContentValues::class.java,
            String::class.java,
        ).apply { isAccessible = true }
        RecordingTakeSession::class.java.getDeclaredField("pendingOutput").apply { isAccessible = true }
            .set(session, ctor.newInstance(tempFile, android.content.ContentValues(), "late.mp4"))

        service.onDestroy()

        // Pre-condition: onDestroy cleaned the temp, released every hold, and reported once.
        assertTrue(!tempFile.exists())
        verify(exactly = 1) { app.controller.onServiceStopped() }

        // A late Finalize (success and error) must neither re-report Stopped,
        // report a failure, re-release holds, touch history, nor delete a URI.
        val uri = Uri.parse("content://media/external/video/media/1")
        service.onFinalized(VideoRecordEvent.Finalize.ERROR_NONE, uri)
        service.onFinalized(VideoRecordEvent.Finalize.ERROR_ENCODING_FAILED, uri)

        verify(exactly = 1) { app.streaming.setRecordingAudioCaptureActive(false) }
        assertEquals(0, app.keepAliveRefs)
        assertEquals(0, app.exclusiveSessionRefs)
        verify(exactly = 1) { app.camera.unbindRecording() }
        verify(exactly = 1) { app.controller.onServiceStopped() }
        verify(exactly = 0) { app.controller.onServiceFailed(any(), any()) }
        verify(exactly = 0) { app.captureHistoryStore.createVideoEntry(any(), any(), any(), any(), any()) }
        verify(exactly = 0) { app.captureHistoryStore.add(any()) }
    }

    private fun plantPhase(phaseName: String, recording: Recording) {
        val session = service.takeSession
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
        app.camera.acquireKeepAlive()
        app.camera.beginExclusiveSession()

        field("activeRecording").set(session, recording)
    }
}
