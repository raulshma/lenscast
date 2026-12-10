package com.raulshma.lenscast.camera

import android.util.Log
import com.raulshma.lenscast.camera.model.StreamKind
import com.raulshma.lenscast.camera.model.StreamStartOutcome

/**
 * The stream outcome mapping both console backends report through,
 * extracted from the line-for-line copies the local
 * [CameraViewModel] and the remote `DeviceConsoleViewModel` each carried,
 * so a start/stop verdict lands identically over either backend (the
 * [SelfTimerRunner] precedent: one shared holder, backend-supplied seams).
 *
 * The verdicts and their wording stay in [StreamStartOutcome]
 * ([StreamStartOutcome.disabledMessage] / [StreamStartOutcome.startFailedMessage]);
 * this reporter only routes them: a successful start clears the server
 * panel's stale failure line, a stop leaves it alone, a gate rejection
 * toasts the disabled wording, and a start failure reports through the one
 * failure surface — the outputs toast, the whole-server start (kind null)
 * fills the failure line.
 *
 * The backends differ only in their sinks, supplied as constructor
 * lambdas: [setLastServerError] writes the backend's `lastServerError`
 * flow, [showToast] shows a short toast through the backend's mechanism,
 * and [logError] logs a rolled-back session begin (its default keeps the
 * reporter's own tag; each backend passes its own so the log line keeps
 * its historical tag). Tests record the lambdas instead of touching
 * Android.
 */
class StreamOutcomeReporter(
    /** Writes the server panel's failure line (null clears it). */
    private val setLastServerError: (String?) -> Unit,
    /** Shows one short toast — the backend's toast mechanism. */
    private val showToast: (String) -> Unit,
    /** Logs a rolled-back session-begin failure (message + cause). */
    private val logError: (String, Throwable) -> Unit =
        { message, cause -> Log.e(TAG, message, cause) },
) {

    /** Routes one toggle/start/stop verdict onto the surfaces above. */
    fun handleStreamOutcome(outcome: StreamStartOutcome) {
        when (outcome) {
            // A successful start clears the panel's stale server-failure
            // line; a stop leaves it alone (the old behavior) —
            // StreamStatus itself is derived truth.
            StreamStartOutcome.Started -> setLastServerError(null)
            StreamStartOutcome.Stopped -> Unit
            is StreamStartOutcome.Disabled ->
                showToast(StreamStartOutcome.disabledMessage(outcome.kind))
            is StreamStartOutcome.StartFailed ->
                reportStartFailure(outcome.kind, cause = null)
            is StreamStartOutcome.BeginFailedRolledBack ->
                reportStartFailure(outcome.kind, outcome.cause)
        }
    }

    // One failure surface per start kind, from the one outcome mapping:
    // the outputs warn through the shared toast; the whole-server start
    // (kind null) lands its message in the server status panel's failure
    // line — no manager flow carries that failure, so it stays the
    // one-shot state the next successful start clears.
    private fun reportStartFailure(kind: StreamKind?, cause: Exception?) {
        if (cause != null) {
            val subject = if (kind == null) "server" else "stream"
            logError("Streaming session setup failed; $subject rolled back", cause)
        }
        val message = StreamStartOutcome.startFailedMessage(kind)
        if (kind == null) {
            setLastServerError(message)
        } else {
            showToast(message)
        }
    }

    private companion object {
        const val TAG = "StreamOutcomeReporter"
    }
}
