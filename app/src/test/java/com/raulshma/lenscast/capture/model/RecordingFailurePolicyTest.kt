package com.raulshma.lenscast.capture.model

import androidx.camera.video.VideoRecordEvent.Finalize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Pins [RecordingFailurePolicy] against CameraX's real `VideoRecordEvent.Finalize`
 * constants and asserts every reason/detail wire token stays exact.
 */
class RecordingFailurePolicyTest {

    @Test
    fun `policy constants match CameraX Finalize error codes`() {
        assertEquals(Finalize.ERROR_NONE, RecordingFailurePolicy.ERROR_NONE)
        assertEquals(Finalize.ERROR_UNKNOWN, RecordingFailurePolicy.ERROR_UNKNOWN)
        assertEquals(Finalize.ERROR_FILE_SIZE_LIMIT_REACHED, RecordingFailurePolicy.ERROR_FILE_SIZE_LIMIT_REACHED)
        assertEquals(Finalize.ERROR_INSUFFICIENT_STORAGE, RecordingFailurePolicy.ERROR_INSUFFICIENT_STORAGE)
        assertEquals(Finalize.ERROR_SOURCE_INACTIVE, RecordingFailurePolicy.ERROR_SOURCE_INACTIVE)
        assertEquals(Finalize.ERROR_INVALID_OUTPUT_OPTIONS, RecordingFailurePolicy.ERROR_INVALID_OUTPUT_OPTIONS)
        assertEquals(Finalize.ERROR_ENCODING_FAILED, RecordingFailurePolicy.ERROR_ENCODING_FAILED)
        assertEquals(Finalize.ERROR_RECORDER_ERROR, RecordingFailurePolicy.ERROR_RECORDER_ERROR)
        assertEquals(Finalize.ERROR_NO_VALID_DATA, RecordingFailurePolicy.ERROR_NO_VALID_DATA)
        assertEquals(Finalize.ERROR_DURATION_LIMIT_REACHED, RecordingFailurePolicy.ERROR_DURATION_LIMIT_REACHED)
        assertEquals(Finalize.ERROR_RECORDING_GARBAGE_COLLECTED, RecordingFailurePolicy.ERROR_RECORDING_GARBAGE_COLLECTED)
    }

    @Test
    fun `cameraXErrorName maps every CameraX code and falls back for unknown codes`() {
        assertNull(RecordingFailurePolicy.cameraXErrorName(Finalize.ERROR_NONE))
        assertEquals("unknown", RecordingFailurePolicy.cameraXErrorName(Finalize.ERROR_UNKNOWN))
        assertEquals("file_size_limit_reached", RecordingFailurePolicy.cameraXErrorName(Finalize.ERROR_FILE_SIZE_LIMIT_REACHED))
        assertEquals("insufficient_storage", RecordingFailurePolicy.cameraXErrorName(Finalize.ERROR_INSUFFICIENT_STORAGE))
        assertEquals("source_inactive", RecordingFailurePolicy.cameraXErrorName(Finalize.ERROR_SOURCE_INACTIVE))
        assertEquals("invalid_output_options", RecordingFailurePolicy.cameraXErrorName(Finalize.ERROR_INVALID_OUTPUT_OPTIONS))
        assertEquals("encoding_failed", RecordingFailurePolicy.cameraXErrorName(Finalize.ERROR_ENCODING_FAILED))
        assertEquals("recorder_error", RecordingFailurePolicy.cameraXErrorName(Finalize.ERROR_RECORDER_ERROR))
        assertEquals("no_valid_data", RecordingFailurePolicy.cameraXErrorName(Finalize.ERROR_NO_VALID_DATA))
        assertEquals("duration_limit_reached", RecordingFailurePolicy.cameraXErrorName(Finalize.ERROR_DURATION_LIMIT_REACHED))
        assertEquals("recording_garbage_collected", RecordingFailurePolicy.cameraXErrorName(Finalize.ERROR_RECORDING_GARBAGE_COLLECTED))
        assertEquals("error_99", RecordingFailurePolicy.cameraXErrorName(99))
    }

    @Test
    fun `reason and detail wire tokens match the documented contract`() {
        assertEquals("start_failed", RecordingFailureReason.START_FAILED.wireName)
        assertEquals("recording_error", RecordingFailureReason.RECORDING_ERROR.wireName)
        assertEquals("start_dropped", RecordingFailureReason.START_DROPPED.wireName)
        assertEquals("foreground_start_refused", RecordingFailurePolicy.DETAIL_FOREGROUND_START_REFUSED)
        assertEquals("camera_bind_refused", RecordingFailurePolicy.DETAIL_CAMERA_BIND_REFUSED)
        assertEquals("launch_refused", RecordingFailurePolicy.DETAIL_LAUNCH_REFUSED)
    }
}
