package com.raulshma.lenscast.capture.model

/**
 * Why a recording failed after [com.raulshma.lenscast.capture.RecordingController.start]
 * accepted the intent, or during the recording itself. Surfaced on
 * `GET /api/recording/status` as [RecordingFailure] because the start route
 * already answered `{"success":true}` when the intent was queued (or an
 * async schedule/repeat fired without an HTTP caller).
 */
enum class RecordingFailureReason(val wireName: String) {
    /** The service received the start (or the schedule/repeat launch failed) before recording went live. */
    START_FAILED("start_failed"),

    /** CameraX finalized the recording with an error or wrote no output. */
    RECORDING_ERROR("recording_error"),

    /** The service was busy and dropped the incoming start intent. */
    START_DROPPED("start_dropped"),
}

/**
 * Latest post-accept recording failure reported by the service or an async
 * controller launch. Kept on `RecordingController.lastFailure` indefinitely —
 * never cleared — so clients detect new failures by comparing [atMs].
 */
data class RecordingFailure(
    val reason: RecordingFailureReason,
    val detail: String? = null,
    val atMs: Long,
)

/**
 * Pure failure-detail vocabulary and CameraX `VideoRecordEvent.Finalize` error
 * code mapping (no Android/CameraX imports so the table stays plain JVM;
 * `RecordingFailurePolicyTest` pins every code constant against CameraX).
 */
object RecordingFailurePolicy {

    /** Android refused foreground service promotion (typically a background start). */
    const val DETAIL_FOREGROUND_START_REFUSED = "foreground_start_refused"

    /** CameraService.bindRecording returned false for the recording session. */
    const val DETAIL_CAMERA_BIND_REFUSED = "camera_bind_refused"

    /** Android refused to launch RecordingService for a scheduled or repeat start. */
    const val DETAIL_LAUNCH_REFUSED = "launch_refused"

    // CameraX VideoRecordEvent.Finalize error codes (values pinned by test to
    // androidx.camera.video.VideoRecordEvent.Finalize).
    const val ERROR_NONE = 0
    const val ERROR_UNKNOWN = 1
    const val ERROR_FILE_SIZE_LIMIT_REACHED = 2
    const val ERROR_INSUFFICIENT_STORAGE = 3
    const val ERROR_SOURCE_INACTIVE = 4
    const val ERROR_INVALID_OUTPUT_OPTIONS = 5
    const val ERROR_ENCODING_FAILED = 6
    const val ERROR_RECORDER_ERROR = 7
    const val ERROR_NO_VALID_DATA = 8
    const val ERROR_DURATION_LIMIT_REACHED = 9
    const val ERROR_RECORDING_GARBAGE_COLLECTED = 10

    /**
     * Maps a CameraX `VideoRecordEvent.Finalize` error code to a stable lowercase
     * wire token, or null for [ERROR_NONE] (e.g. a silent empty-output failure).
     */
    fun cameraXErrorName(errorCode: Int): String? = when (errorCode) {
        ERROR_NONE -> null
        ERROR_UNKNOWN -> "unknown"
        ERROR_FILE_SIZE_LIMIT_REACHED -> "file_size_limit_reached"
        ERROR_INSUFFICIENT_STORAGE -> "insufficient_storage"
        ERROR_SOURCE_INACTIVE -> "source_inactive"
        ERROR_INVALID_OUTPUT_OPTIONS -> "invalid_output_options"
        ERROR_ENCODING_FAILED -> "encoding_failed"
        ERROR_RECORDER_ERROR -> "recorder_error"
        ERROR_NO_VALID_DATA -> "no_valid_data"
        ERROR_DURATION_LIMIT_REACHED -> "duration_limit_reached"
        ERROR_RECORDING_GARBAGE_COLLECTED -> "recording_garbage_collected"
        else -> "error_$errorCode"
    }
}
