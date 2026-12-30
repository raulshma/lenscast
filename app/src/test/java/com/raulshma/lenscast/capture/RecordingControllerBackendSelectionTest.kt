package com.raulshma.lenscast.capture

import android.app.Application
import android.content.Context
import android.content.Intent
import com.raulshma.lenscast.capture.model.RecordingConfig
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.TestScope
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowApplication

/**
 * Which [RecordingBackend] a start is routed to — the decision issue #30 turns
 * on. A motion-triggered recording starts while the app is in the background,
 * where stock Android refuses a while-in-use `startForeground` for a *newly
 * started* service, so the take must run inside the runtime host's promotion
 * whenever one is live. Measured on Android 17 / SDK 37: a new service's
 * CAMERA and CAMERA|MICROPHONE promotions were both refused from the
 * background while an already-foreground host re-typed freely.
 *
 * These pins construct the REAL [RecordingController] with recording fake
 * backends at the factory seams production wires, and read the selection off
 * what each fake was actually asked to do — the service backend is observable
 * through Robolectric's shadow intent queue, the in-process ones through their
 * own call logs.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RecordingControllerBackendSelectionTest {

    private lateinit var context: Context
    private lateinit var appShadow: ShadowApplication
    private lateinit var testScope: TestScope

    private val hostedStarts = mutableListOf<RecordingConfig>()
    private val preRollStarts = mutableListOf<RecordingConfig>()
    private val hostedStops = mutableListOf<Unit>()
    private val preRollStops = mutableListOf<Unit>()

    /** Every intent the controller queued for [RecordingService], oldest first, across drains. */
    private val queued = mutableListOf<Intent>()

    private var hostStanding = false
    private var releases = 0

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        appShadow = Shadows.shadowOf(context as Application)
        testScope = TestScope()
        hostedStarts.clear()
        preRollStarts.clear()
        hostedStops.clear()
        preRollStops.clear()
        queued.clear()
        hostStanding = false
    }

    @After
    fun tearDown() {
        testScope.cancel()
    }

    private fun controller(): RecordingController = RecordingController(
        context = context,
        scope = testScope,
        preRollBackendFactory = { RecordingFake(preRollStarts, preRollStops) },
        hostedBackendFactory = { RecordingFake(hostedStarts, hostedStops) },
        tryHoldRecordingForeground = { hostStanding },
        releaseRecordingForeground = { releases++ },
    )

    /** The service backend's queue — the path a recording must NOT take without host standing. */
    private fun serviceStarts(): List<Intent> {
        while (true) {
            val intent = appShadow.nextStartedService ?: break
            queued += intent
        }
        return queued.filter { it.action == RecordingService.ACTION_START }
    }

    @Test
    fun `a background start with no host standing promotes the service`() {
        val controller = controller()

        assertEquals(RecordingStart.Accepted, controller.start(RecordingConfig()))

        assertEquals(1, serviceStarts().size)
        assertTrue("the hosted backend must not run without host standing", hostedStarts.isEmpty())
    }

    @Test
    fun `a start inside the host's camera standing never promotes a service`() {
        hostStanding = true
        val controller = controller()

        assertEquals(RecordingStart.Accepted, controller.start(RecordingConfig()))

        assertEquals(1, hostedStarts.size)
        assertTrue(
            "no RecordingService start intent may be queued — its while-in-use promotion would be refused from the background",
            serviceStarts().isEmpty(),
        )
    }

    @Test
    fun `the host's standing is read per start, not latched`() {
        val controller = controller()

        controller.start(RecordingConfig())
        assertEquals(1, serviceStarts().size)
        controller.onServiceStarted(System.currentTimeMillis(), RecordingConfig())
        controller.onServiceStopped()

        // The host promotes mid-session (an armed detector taking its camera
        // standing): the very next start must already route through it.
        hostStanding = true
        controller.start(RecordingConfig())

        assertEquals(1, hostedStarts.size)
        assertEquals(1, serviceStarts().size)
    }

    @Test
    fun `the pre-roll muxer wins over the hosted backend`() {
        hostStanding = true
        val controller = controller()

        controller.start(RecordingConfig(preRollSeconds = 5))

        assertEquals(1, preRollStarts.size)
        assertTrue(hostedStarts.isEmpty())
    }

    @Test
    fun `a stop goes back through the backend that took the start`() {
        hostStanding = true
        val controller = controller()
        controller.start(RecordingConfig())

        controller.stop()

        assertEquals(1, hostedStops.size)
        assertTrue(
            "the stop must not be sent to a service that was never started",
            appShadow.nextStartedService == null,
        )
    }

    @Test
    fun `a hosted backend's reports drive the same state as the service's`() {
        hostStanding = true
        val controller = controller()
        val config = RecordingConfig(durationSeconds = 0)

        controller.start(config)

        // Nothing is written optimistically: the backend's confirmation is the
        // only writer, exactly as the service's report is.
        assertEquals(RecordingState.Idle, controller.state.value)
        controller.onServiceStarted(1_700_000_000_000L, config)
        assertEquals(
            RecordingState.Recording(startedAtMs = 1_700_000_000_000L, config = config),
            controller.state.value,
        )
        controller.onServiceFinalizing()
        assertEquals(0, releases)
        controller.onServiceStopped()
        assertEquals(1, releases)
        assertEquals(RecordingState.Idle, controller.state.value)
    }

    /** A backend that logs what it was asked to do and reports nothing on its own. */
    private class RecordingFake(
        private val starts: MutableList<RecordingConfig>,
        private val stops: MutableList<Unit>,
    ) : RecordingBackend {
        override fun start(config: RecordingConfig): Boolean {
            starts += config
            return true
        }

        override fun stop() {
            stops += Unit
        }
    }
}
