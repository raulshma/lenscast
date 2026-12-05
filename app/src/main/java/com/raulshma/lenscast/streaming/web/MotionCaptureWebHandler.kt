package com.raulshma.lenscast.streaming.web

import com.raulshma.lenscast.capture.motion.MotionCaptureFrame
import com.raulshma.lenscast.capture.motion.MotionCaptureRecorder
import com.raulshma.lenscast.core.AppJson
import com.raulshma.lenscast.streaming.model.MotionCaptureResponseDto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * POST /api/detection/capture and /capture/stop — record what the motion
 * detector sees, so a scene can be replayed through the detector off the
 * phone (CONTEXT.md "Motion Detection"). The capture takes the detector's
 * own samples off its [sink][setSink] and writes them under the cache
 * directory; it changes no setting, fires no alert, and works with motion
 * detection off — the camera only has to be running.
 *
 * A start replaces whatever capture is running and answers at once: the
 * capture then ends by its own length limit, when its frames stop coming, or
 * by a stop, which answers how it landed. One capture at a time — the two
 * routes take the same lock, so a capture's start, end, and sink each belong
 * to one call.
 */
class MotionCaptureWebHandler(
    /** Installs the detector's capture sink, or takes it off for null. */
    private val setSink: (((MotionCaptureFrame) -> Unit)?) -> Unit,
    cacheDirectory: File,
) {
    private val adapter by lazy { AppJson.moshi.adapter(MotionCaptureResponseDto::class.java) }

    /** A capture that ended by itself hands its sink back in its finish. */
    private val recorder = MotionCaptureRecorder(
        directory = { File(cacheDirectory, CAPTURE_DIRECTORY) },
        onAutoStopped = { setSink(null) },
    )

    private val mutex = Mutex()

    /**
     * Opens a capture of at most [seconds] (1–[MAX_SECONDS], [DEFAULT_SECONDS]
     * when null or unparsable), with the raw Y plane under every grid when
     * [rawPlanes] (true when null).
     */
    suspend fun start(seconds: Int?, rawPlanes: Boolean?): String = mutex.withLock {
        val limitSeconds = (seconds ?: DEFAULT_SECONDS).coerceIn(MIN_SECONDS, MAX_SECONDS)
        val planes = rawPlanes ?: DEFAULT_RAW_PLANES
        val response = withContext(Dispatchers.IO) {
            setSink(null)
            val failure = runCatching {
                recorder.stop()
                recorder.start(limitSeconds * 1_000L, planes)
            }.exceptionOrNull()
            if (failure != null) {
                MotionCaptureResponseDto(
                    success = false,
                    state = STATE_STOPPED,
                    rawPlanes = planes,
                    error = "the capture could not start: ${failure.message ?: failure}",
                )
            } else {
                setSink { recorder.offer(it) }
                MotionCaptureResponseDto(state = STATE_STARTED, seconds = limitSeconds, rawPlanes = planes)
            }
        }
        adapter.toJson(response)
    }

    /**
     * Ends the running capture, or reports the last one when none is, with
     * how it landed on disk.
     */
    suspend fun stop(): String = mutex.withLock {
        val response = withContext(Dispatchers.IO) {
            setSink(null)
            (recorder.stop() ?: recorder.lastSummary)?.toDto()
                ?: MotionCaptureResponseDto(
                    success = false,
                    state = STATE_STOPPED,
                    error = NO_CAPTURE,
                )
        }
        adapter.toJson(response)
    }

    /** A stopped capture as the wire carries it: the file when one landed, the reason when none did. */
    private fun MotionCaptureRecorder.Summary.toDto() = if (recorded) {
        MotionCaptureResponseDto(
            state = STATE_STOPPED,
            rawPlanes = rawPlanes,
            cols = cols,
            rows = rows,
            rotation = rotation,
            fileName = file!!.name,
            samples = samples,
            bytes = bytes,
            droppedSamples = dropped,
        )
    } else {
        MotionCaptureResponseDto(
            success = false,
            state = STATE_STOPPED,
            rawPlanes = rawPlanes,
            droppedSamples = dropped,
            error = failure,
        )
    }

    companion object {
        const val MIN_SECONDS = 1
        const val MAX_SECONDS = 30
        const val DEFAULT_SECONDS = 10
        const val DEFAULT_RAW_PLANES = true
        const val STATE_STARTED = "started"
        const val STATE_STOPPED = "stopped"
        /** Where the capture files land, under the cache directory. */
        const val CAPTURE_DIRECTORY = "motion-capture"
        const val NO_CAPTURE = "no capture has run yet"
    }
}
