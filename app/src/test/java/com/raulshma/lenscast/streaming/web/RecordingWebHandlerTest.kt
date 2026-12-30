package com.raulshma.lenscast.streaming.web

import com.raulshma.lenscast.capture.RecordingController
import com.raulshma.lenscast.capture.RecordingStart
import com.raulshma.lenscast.capture.RecordingState
import com.raulshma.lenscast.capture.model.RecordingConfig
import com.raulshma.lenscast.capture.model.RecordingFailure
import com.raulshma.lenscast.capture.model.RecordingFailurePolicy
import com.raulshma.lenscast.capture.model.RecordingFailureReason
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * POST /api/recording/start answers with the controller's verdict (issue
 * #31). A taken start is the byte-identical legacy `{"success":true}`, and
 * every refusal is typed: `success:false`, a machine-readable `reason` the
 * dashboard maps to a localized message, and the English `hint` for API
 * consumers without the dashboard's catalogs. The route used to answer
 * success for every start, including the ones the service dropped on
 * arrival.
 */
class RecordingWebHandlerTest {

    private val controller: RecordingController = mockk()

    @Test
    fun `a taken start answers the legacy success byte for byte, with the body's config`() = runBlocking {
        val sent = slot<RecordingConfig>()
        every { controller.start(capture(sent)) } returns RecordingStart.Accepted

        val body = RecordingWebHandler(controller).start("""{"durationSeconds":10,"detectionClipId":"external"}""")

        assertEquals("""{"success":true}""", body)
        assertEquals(10L, sent.captured.durationSeconds)
        assertEquals(null, sent.captured.detectionClipId)
    }

    @Test
    fun `a start over a live recording is the typed refusal, never a success that described no recording`() = runBlocking {
        every { controller.start(RecordingConfig()) } returns RecordingStart.AlreadyActive

        assertEquals(
            """{"success":false,"reason":"recording_active","hint":"${RecordingWebHandler.HINT_RECORDING_ACTIVE}"}""",
            RecordingWebHandler(controller).start("{}"),
        )
    }

    @Test
    fun `a start over a draining recording names the finalizing reason`() = runBlocking {
        every { controller.start(RecordingConfig()) } returns RecordingStart.StillFinalizing

        assertEquals(
            """{"success":false,"reason":"recording_finalizing","hint":"${RecordingWebHandler.HINT_RECORDING_FINALIZING}"}""",
            RecordingWebHandler(controller).start("{}"),
        )
    }

    @Test
    fun `a start the system refused to launch names the denied reason`() = runBlocking {
        every { controller.start(RecordingConfig()) } returns RecordingStart.StartDenied

        assertEquals(
            """{"success":false,"reason":"start_denied","hint":"${RecordingWebHandler.HINT_START_DENIED}"}""",
            RecordingWebHandler(controller).start("{}"),
        )
    }

    @Test
    fun `the refusal vocabulary is the one the dashboard pins`() {
        // web/src/contract.test.ts asserts the same spellings against its
        // own constants: the two sides fail together if either drifts.
        assertEquals("recording_active", RecordingWebHandler.REASON_RECORDING_ACTIVE)
        assertEquals("recording_finalizing", RecordingWebHandler.REASON_RECORDING_FINALIZING)
        assertEquals("start_denied", RecordingWebHandler.REASON_START_DENIED)
    }

    // ── stop / cancelSchedule: each route drives only its own call ──
    // Both controller calls are stubbed in both tests, so swapping the two
    // delegations fails the verify counts (not merely an unstubbed mock).

    @Test
    fun `stop drives only the controller stop and answers success`() = runBlocking {
        every { controller.stop() } returns Unit
        every { controller.cancelSchedule() } returns Unit

        val body = RecordingWebHandler(controller).stop()

        assertEquals("""{"success":true}""", body)
        verify(exactly = 1) { controller.stop() }
        verify(exactly = 0) { controller.cancelSchedule() }
    }

    @Test
    fun `cancelSchedule drives only the controller cancel and answers success`() = runBlocking {
        every { controller.stop() } returns Unit
        every { controller.cancelSchedule() } returns Unit

        val body = RecordingWebHandler(controller).cancelSchedule()

        assertEquals("""{"success":true}""", body)
        verify(exactly = 1) { controller.cancelSchedule() }
        verify(exactly = 0) { controller.stop() }
    }

    @Test
    fun `status omits lastFailure when null and serializes it across all three state branches`() {
        val state = MutableStateFlow<RecordingState>(RecordingState.Idle)
        val failure = MutableStateFlow<RecordingFailure?>(null)
        every { controller.state } returns state
        every { controller.lastFailure } returns failure
        val handler = RecordingWebHandler(controller)

        assertEquals(
            """{"isRecording":false,"elapsedSeconds":0,"isScheduled":false}""",
            handler.status(),
        )

        val recordedFailure = RecordingFailure(
            reason = RecordingFailureReason.START_FAILED,
            detail = RecordingFailurePolicy.DETAIL_FOREGROUND_START_REFUSED,
            atMs = 1_788_825_590_000L,
        )
        failure.value = recordedFailure
        val expectedFailureJson = """{"reason":"start_failed","detail":"foreground_start_refused","atMs":1788825590000}"""

        assertEquals(
            """{"isRecording":false,"elapsedSeconds":0,"isScheduled":false,"lastFailure":$expectedFailureJson}""",
            handler.status(),
        )

        state.value = RecordingState.Scheduled(startAtMs = 1_788_825_600_000L, config = RecordingConfig())
        assertEquals(
            """{"isRecording":false,"elapsedSeconds":0,"isScheduled":true,"scheduledStartTimeMs":1788825600000,"lastFailure":$expectedFailureJson}""",
            handler.status(),
        )

        state.value = RecordingState.Recording(startedAtMs = System.currentTimeMillis(), config = RecordingConfig())
        assertEquals(
            """{"isRecording":true,"elapsedSeconds":0,"isScheduled":false,"lastFailure":$expectedFailureJson}""",
            handler.status(),
        )
    }
}
