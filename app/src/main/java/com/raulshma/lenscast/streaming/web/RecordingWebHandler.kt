package com.raulshma.lenscast.streaming.web

import com.raulshma.lenscast.core.AppJson
import com.raulshma.lenscast.capture.RecordingClock
import com.raulshma.lenscast.capture.RecordingController
import com.raulshma.lenscast.capture.RecordingStart
import com.raulshma.lenscast.capture.RecordingState
import com.raulshma.lenscast.capture.model.RecordingConfig
import com.raulshma.lenscast.streaming.model.RecordingFailureDto
import com.raulshma.lenscast.streaming.model.RecordingStartResponse
import com.raulshma.lenscast.streaming.model.RecordingStatusDto
import com.raulshma.lenscast.streaming.model.SuccessResponse

/**
 * /api/recording/... — observes the Recording Controller's state; the service's
 * truth (recording / scheduled / idle) is all this handler reports.
 */
class RecordingWebHandler(private val recordingController: RecordingController) {

    private val statusAdapter by lazy { AppJson.moshi.adapter(RecordingStatusDto::class.java) }
    private val configAdapter by lazy { AppJson.moshi.adapter(RecordingConfig::class.java) }
    private val startAdapter by lazy { AppJson.moshi.adapter(RecordingStartResponse::class.java) }
    private val successAdapter by lazy { AppJson.moshi.adapter(SuccessResponse::class.java) }

    fun status(): String {
        val state = recordingController.state.value
        val failure = recordingController.lastFailure.value?.let {
            RecordingFailureDto(
                reason = it.reason.wireName,
                detail = it.detail,
                atMs = it.atMs,
            )
        }
        val dto = when (state) {
            is RecordingState.Recording -> RecordingStatusDto(
                isRecording = true,
                elapsedSeconds = (RecordingClock.elapsedMsSince(state.startedAtMs) / 1000).toInt(),
                isScheduled = false,
                scheduledStartTimeMs = null,
                lastFailure = failure,
            )
            is RecordingState.Scheduled -> RecordingStatusDto(
                isRecording = false,
                elapsedSeconds = 0,
                isScheduled = true,
                scheduledStartTimeMs = state.startAtMs,
                lastFailure = failure,
            )
            RecordingState.Idle -> RecordingStatusDto(
                isRecording = false,
                elapsedSeconds = 0,
                isScheduled = false,
                scheduledStartTimeMs = null,
                lastFailure = failure,
            )
        }
        return statusAdapter.toJson(dto)
    }

    /**
     * The controller's verdict is the answer. A start it refused would have
     * been dropped by the service on arrival, and answering success for it
     * described a recording that never existed (issue #31).
     */
    suspend fun start(body: String): String {
        val config = configAdapter.fromJson(if (body.isNotEmpty()) body else "{}")
            ?: RecordingConfig()
        // Only the local detector can associate a recording with an event.
        val response = when (recordingController.start(config.copy(detectionClipId = null))) {
            RecordingStart.Accepted -> RecordingStartResponse()
            RecordingStart.AlreadyActive -> refused(REASON_RECORDING_ACTIVE, HINT_RECORDING_ACTIVE)
            RecordingStart.StillFinalizing -> refused(REASON_RECORDING_FINALIZING, HINT_RECORDING_FINALIZING)
            RecordingStart.StartDenied -> refused(REASON_START_DENIED, HINT_START_DENIED)
        }
        return startAdapter.toJson(response)
    }

    private fun refused(reason: String, hint: String) =
        RecordingStartResponse(success = false, reason = reason, hint = hint)

    suspend fun stop(): String {
        recordingController.stop()
        return successAdapter.toJson(SuccessResponse())
    }

    /**
     * POST /api/recording/cancel-schedule — the schedule-only cancel: drops
     * a pending scheduled start without touching a live recording. The
     * controller's own lock makes the state check atomic — a schedule that
     * became due before this call lands no-ops here (the fired job is no
     * longer cancellable and the state left Scheduled), so a stale client
     * snapshot can never stop a recording that already started.
     */
    suspend fun cancelSchedule(): String {
        recordingController.cancelSchedule()
        return successAdapter.toJson(SuccessResponse())
    }

    companion object {
        /**
         * The machine-readable start refusals of POST /api/recording/start
         * (issue #31); the dashboard maps each to a localized message, and
         * web/src/contract.test.ts pins the spellings.
         */
        const val REASON_RECORDING_ACTIVE = "recording_active"
        const val REASON_RECORDING_FINALIZING = "recording_finalizing"
        const val REASON_START_DENIED = "start_denied"

        /**
         * The device-side fallback text riding each reason: a courtesy for
         * API consumers without the dashboard's catalogs, not the UI string.
         */
        const val HINT_RECORDING_ACTIVE =
            "A recording is already in progress. Stop it before starting another."
        const val HINT_RECORDING_FINALIZING =
            "The previous recording is still being saved. Try again in a moment."
        const val HINT_START_DENIED =
            "The device did not allow the recording service to start. Open LensCast and try again."
    }
}
