package com.raulshma.lenscast.capture

import com.raulshma.lenscast.capture.model.RecordingConfig
import kotlinx.coroutines.flow.StateFlow

/**
 * The slice of [RecordingController] that runs a bounded clip: start one,
 * move its end, watch its state. [RecordingController] is the one
 * implementation; the detection coordinator is typed against this so its
 * session tests can drive a fake instead of a service.
 */
interface ClipRecorder {
    val state: StateFlow<RecordingState>
    val isRecording: StateFlow<Boolean>

    /**
     * Starts a clip and says what became of the request. A refused start
     * (anything but [RecordingStart.Accepted]) leaves no clip of this
     * caller's — the recorder is taken, draining, or could not be launched —
     * so the caller claims none and has nothing to re-aim.
     */
    fun start(config: RecordingConfig, startAtMs: Long? = null): RecordingStart

    /**
     * Re-aims the end of the bounded recording — the one running, or the one
     * still starting — to [stopAtMs]. False when there is none to re-aim,
     * or its stop is already on its way; the caller then takes its clip as
     * over.
     */
    fun extendTo(stopAtMs: Long): Boolean
}
