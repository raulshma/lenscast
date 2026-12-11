package com.raulshma.lenscast.streaming.web

import com.raulshma.lenscast.core.AppJson
import android.content.Context
import android.util.Log
import com.raulshma.lenscast.capture.IntervalCapturePolicy
import com.raulshma.lenscast.capture.IntervalCaptureScheduler
import com.raulshma.lenscast.capture.model.IntervalCaptureConfig
import com.raulshma.lenscast.streaming.model.IntervalCaptureStatusDto
import com.raulshma.lenscast.streaming.model.SuccessResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** /api/capture/interval/... — WorkManager-driven interval capture control. */
class IntervalCaptureWebHandler(
    private val context: Context,
    /**
     * The scheduler start seam: the former IntervalCaptureScheduler.start
     * call verbatim (completedCaptures=0 — each start is a fresh series).
     * The flash name rides as the scheduler's String, not the config enum.
     */
    private val startScheduler: (intervalSeconds: Long, totalCaptures: Int, flashMode: String) -> Unit =
        { intervalSeconds, totalCaptures, flashMode ->
            IntervalCaptureScheduler.start(
                context = context,
                intervalSeconds = intervalSeconds,
                totalCaptures = totalCaptures,
                flashMode = flashMode,
                completedCaptures = 0,
            )
        },
    /** The scheduler stop seam: the former IntervalCaptureScheduler.stop call verbatim. */
    private val stopScheduler: () -> Unit = { IntervalCaptureScheduler.stop(context) },
    /**
     * The status snapshot source: the former IntervalCaptureScheduler.getStatus
     * read verbatim. [status] still invokes it on Dispatchers.IO, where the
     * blocking WorkManager query belongs.
     */
    private val statusProvider: () -> IntervalCapturePolicy.StatusSnapshot =
        { IntervalCaptureScheduler.getStatus(context) },
) {

    private val statusAdapter by lazy { AppJson.moshi.adapter(IntervalCaptureStatusDto::class.java) }
    private val configAdapter by lazy { AppJson.moshi.adapter(IntervalCaptureConfig::class.java) }
    private val successAdapter by lazy { AppJson.moshi.adapter(SuccessResponse::class.java) }

    suspend fun status(): String {
        // WorkManager's status query blocks; keep it off the caller's thread.
        val snapshot = withContext(Dispatchers.IO) { statusProvider() }
        return statusAdapter.toJson(
            IntervalCaptureStatusDto(
                isRunning = snapshot.isRunning,
                completedCaptures = snapshot.completedCaptures,
            )
        )
    }

    suspend fun start(body: String): String {
        val config = configAdapter.fromJson(if (body.isNotEmpty()) body else "{}")
            ?: IntervalCaptureConfig()

        // Bounds live in the policy — the scheduler clamps through it, so
        // the handler passes the request through untouched.
        // Positional: named arguments are prohibited for function types.
        startScheduler(config.intervalSeconds, config.totalCaptures, config.flashMode.name)

        Log.d(TAG, "Interval capture started: every ${config.intervalSeconds}s, total=${config.totalCaptures}, flash=${config.flashMode}")
        return successAdapter.toJson(SuccessResponse())
    }

    suspend fun stop(): String {
        stopScheduler()
        Log.d(TAG, "Interval capture stopped")
        return successAdapter.toJson(SuccessResponse())
    }

    companion object {
        private const val TAG = "IntervalCaptureWebHandler"
    }
}
