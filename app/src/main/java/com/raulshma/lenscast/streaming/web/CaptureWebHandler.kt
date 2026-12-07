package com.raulshma.lenscast.streaming.web

import com.raulshma.lenscast.core.AppJson
import android.util.Log
import com.raulshma.lenscast.capture.PhotoCaptureManager
import com.raulshma.lenscast.streaming.model.CaptureResponse

/** /api/capture — photo capture over the Web API, choreographed by PhotoCaptureManager. */
class CaptureWebHandler(private val photoCaptureManager: PhotoCaptureManager) {

    private val responseAdapter by lazy { AppJson.moshi.adapter(CaptureResponse::class.java) }

    suspend fun capturePhoto(): String {
        val response = when (val result = photoCaptureManager.captureToGalleryAwait()) {
            is PhotoCaptureManager.GalleryCaptureResult.Success -> {
                Log.d(TAG, "Photo captured via web: ${result.fileName}")
                CaptureResponse(success = true, fileName = result.fileName)
            }
            is PhotoCaptureManager.GalleryCaptureResult.Error -> {
                Log.w(TAG, "Web capture failed: ${result.message}")
                CaptureResponse(success = false, error = result.message)
            }
        }
        return responseAdapter.toJson(response)
    }

    suspend fun highResSnapshot(saveToDisk: Boolean): PhotoCaptureManager.SnapshotResult =
        photoCaptureManager.captureSnapshot(saveToDisk)

    private companion object {
        const val TAG = "CaptureWebHandler"
    }
}
