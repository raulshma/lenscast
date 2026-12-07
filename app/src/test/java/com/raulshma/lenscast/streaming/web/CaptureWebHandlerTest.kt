package com.raulshma.lenscast.streaming.web

import com.raulshma.lenscast.capture.PhotoCaptureManager
import com.raulshma.lenscast.core.AppJson
import com.raulshma.lenscast.streaming.model.CaptureResponse
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `/api/capture` wire contract: `CaptureResponse(success = true, fileName)`
 * only when [PhotoCaptureManager.captureToGalleryAwait] lands a file, and
 * `success = false` with the failure message whenever the camera is
 * unavailable or `takePicture` fails mid-transition (e.g. `Camera is closed`).
 */
class CaptureWebHandlerTest {

    private val photoCaptureManager: PhotoCaptureManager = mockk()
    private val handler = CaptureWebHandler(photoCaptureManager)
    private val adapter = AppJson.moshi.adapter(CaptureResponse::class.java)

    @Test
    fun `capturePhoto returns success with fileName when capture lands`() = runBlocking {
        coEvery { photoCaptureManager.captureToGalleryAwait() } returns
            PhotoCaptureManager.GalleryCaptureResult.Success("IMG_20261207_201931.jpg")

        val response = adapter.fromJson(handler.capturePhoto())!!

        assertTrue(response.success)
        assertEquals("IMG_20261207_201931.jpg", response.fileName)
        assertNull(response.error)
        coVerify(exactly = 1) { photoCaptureManager.captureToGalleryAwait() }
    }

    @Test
    fun `capturePhoto returns failure when takePicture fails during rebind`() = runBlocking {
        coEvery { photoCaptureManager.captureToGalleryAwait() } returns
            PhotoCaptureManager.GalleryCaptureResult.Error("Capture failed: Camera is closed")

        val response = adapter.fromJson(handler.capturePhoto())!!

        assertFalse(response.success)
        assertNull(response.fileName)
        assertEquals("Capture failed: Camera is closed", response.error)
    }

    @Test
    fun `capturePhoto returns failure when camera is unavailable`() = runBlocking {
        coEvery { photoCaptureManager.captureToGalleryAwait() } returns
            PhotoCaptureManager.GalleryCaptureResult.Error("Camera not available")

        val response = adapter.fromJson(handler.capturePhoto())!!

        assertFalse(response.success)
        assertNull(response.fileName)
        assertEquals("Camera not available", response.error)
    }

    @Test
    fun `highResSnapshot delegates to PhotoCaptureManager`() = runBlocking {
        val expected = PhotoCaptureManager.SnapshotResult.Success(byteArrayOf(1, 2, 3), "path.jpg")
        coEvery { photoCaptureManager.captureSnapshot(true) } returns expected

        val actual = handler.highResSnapshot(saveToDisk = true)

        assertEquals(expected, actual)
        coVerify(exactly = 1) { photoCaptureManager.captureSnapshot(true) }
    }
}
