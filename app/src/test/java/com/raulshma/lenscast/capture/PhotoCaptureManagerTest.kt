package com.raulshma.lenscast.capture

import android.app.Application
import android.net.Uri
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import com.raulshma.lenscast.camera.CameraService
import com.raulshma.lenscast.capture.model.CaptureHistory
import com.raulshma.lenscast.capture.model.CaptureType
import com.raulshma.lenscast.data.CaptureHistoryStore
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.Executor

/**
 * Verifies [PhotoCaptureManager.captureToGalleryAwait]: it awaits CameraX's
 * `onImageSaved` / `onError` instead of returning success as soon as a name
 * is allocated, handles empty saved URIs and timeouts, keeps history best-effort,
 * and unconditionally releases the camera photo slot.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = PhotoCaptureManagerTest.PlainApplication::class)
class PhotoCaptureManagerTest {

    class PlainApplication : Application()

    private val cameraService: CameraService = mockk(relaxed = true)
    private val captureHistoryStore: CaptureHistoryStore = mockk(relaxed = true)
    private val imageCapture: ImageCapture = mockk(relaxed = true)
    private lateinit var manager: PhotoCaptureManager

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        every { captureHistoryStore.createPhotoEntry(any(), any(), any()) } answers {
            CaptureHistory(
                id = "id-1",
                type = CaptureType.PHOTO,
                fileName = firstArg(),
                filePath = secondArg(),
                timestamp = 1L,
                fileSizeBytes = thirdArg(),
            )
        }
        manager = PhotoCaptureManager(
            context = RuntimeEnvironment.getApplication(),
            cameraService = cameraService,
            captureHistoryStore = captureHistoryStore,
        )
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `captureToGalleryAwait returns unavailable error without releasing when acquire returns null`() = runBlocking {
        every { cameraService.acquirePhotoCapture() } returns null

        val result = manager.captureToGalleryAwait()

        assertEquals(PhotoCaptureManager.GalleryCaptureResult.Error("Camera not available"), result)
        verify(exactly = 0) { cameraService.releasePhotoCapture() }
        verify(exactly = 0) { captureHistoryStore.add(any()) }
    }

    @Test
    fun `captureToGalleryAwait fails when takePicture reports Camera is closed and releases use case`() = runBlocking {
        every { cameraService.acquirePhotoCapture() } returns imageCapture
        val callbackSlot = slot<ImageCapture.OnImageSavedCallback>()
        every {
            imageCapture.takePicture(
                any<ImageCapture.OutputFileOptions>(),
                any<Executor>(),
                capture(callbackSlot),
            )
        } answers {
            callbackSlot.captured.onError(
                ImageCaptureException(ImageCapture.ERROR_CAMERA_CLOSED, "Camera is closed", null),
            )
        }

        val result = manager.captureToGalleryAwait()

        assertEquals(
            PhotoCaptureManager.GalleryCaptureResult.Error("Capture failed: Camera is closed"),
            result,
        )
        verify(exactly = 0) { captureHistoryStore.add(any()) }
        verify(exactly = 1) { cameraService.releasePhotoCapture() }
    }

    @Test
    fun `captureToGalleryAwait succeeds and records history only after onImageSaved`() = runBlocking {
        every { cameraService.acquirePhotoCapture() } returns imageCapture
        val callbackSlot = slot<ImageCapture.OnImageSavedCallback>()
        val outputResults = mockk<ImageCapture.OutputFileResults> {
            every { imageFormat } returns android.graphics.ImageFormat.JPEG
            every { savedUri } returns Uri.parse("content://media/external/images/media/42")
        }
        every {
            imageCapture.takePicture(
                any<ImageCapture.OutputFileOptions>(),
                any<Executor>(),
                capture(callbackSlot),
            )
        } answers {
            callbackSlot.captured.onImageSaved(outputResults)
        }

        val result = manager.captureToGalleryAwait()

        assertTrue(result is PhotoCaptureManager.GalleryCaptureResult.Success)
        val fileName = (result as PhotoCaptureManager.GalleryCaptureResult.Success).fileName
        assertTrue(fileName.endsWith(".jpg"))
        verify(exactly = 1) {
            captureHistoryStore.createPhotoEntry(
                fileName,
                "content://media/external/images/media/42",
                any(),
            )
        }
        verify(exactly = 1) { captureHistoryStore.add(any()) }
        verify(exactly = 1) { cameraService.releasePhotoCapture() }
    }

    @Test
    fun `captureToGalleryAwait fails when saved output has no path and releases use case`() = runBlocking {
        every { cameraService.acquirePhotoCapture() } returns imageCapture
        val callbackSlot = slot<ImageCapture.OnImageSavedCallback>()
        val outputResults = mockk<ImageCapture.OutputFileResults> {
            every { imageFormat } returns android.graphics.ImageFormat.JPEG
            every { savedUri } returns null
        }
        every {
            imageCapture.takePicture(
                any<ImageCapture.OutputFileOptions>(),
                any<Executor>(),
                capture(callbackSlot),
            )
        } answers {
            callbackSlot.captured.onImageSaved(outputResults)
        }

        val result = manager.captureToGalleryAwait()

        assertEquals(
            PhotoCaptureManager.GalleryCaptureResult.Error("Photo could not be saved"),
            result,
        )
        verify(exactly = 0) { captureHistoryStore.add(any()) }
        verify(exactly = 1) { cameraService.releasePhotoCapture() }
    }

    @Test
    fun `captureToGalleryAwait times out when callback never fires and releases use case`() = runBlocking {
        every { cameraService.acquirePhotoCapture() } returns imageCapture
        every {
            imageCapture.takePicture(
                any<ImageCapture.OutputFileOptions>(),
                any<Executor>(),
                any(),
            )
        } returns Unit

        val result = manager.captureToGalleryAwait(
            flashMode = ImageCapture.FLASH_MODE_OFF,
            timeoutMs = 30L,
        )

        assertEquals(PhotoCaptureManager.GalleryCaptureResult.Error("Capture timed out"), result)
        verify(exactly = 0) { captureHistoryStore.add(any()) }
        verify(exactly = 1) { cameraService.releasePhotoCapture() }
    }

    @Test
    fun `captureToGalleryAwait succeeds when history recording throws and still releases use case`() = runBlocking {
        every { cameraService.acquirePhotoCapture() } returns imageCapture
        every { captureHistoryStore.add(any()) } throws RuntimeException("disk full")
        val callbackSlot = slot<ImageCapture.OnImageSavedCallback>()
        val outputResults = mockk<ImageCapture.OutputFileResults> {
            every { imageFormat } returns android.graphics.ImageFormat.JPEG
            every { savedUri } returns Uri.parse("content://media/external/images/media/99")
        }
        every {
            imageCapture.takePicture(
                any<ImageCapture.OutputFileOptions>(),
                any<Executor>(),
                capture(callbackSlot),
            )
        } answers {
            callbackSlot.captured.onImageSaved(outputResults)
        }

        val result = manager.captureToGalleryAwait()

        assertTrue(result is PhotoCaptureManager.GalleryCaptureResult.Success)
        verify(exactly = 1) { cameraService.releasePhotoCapture() }
    }

    @Test
    fun `captureToGalleryAwait with RAW+JPEG passes rawOutputFileOptions first and jpegOutputFileOptions second`() = runBlocking {
        val rawManager = PhotoCaptureManager(
            context = RuntimeEnvironment.getApplication(),
            cameraService = cameraService,
            captureHistoryStore = captureHistoryStore,
            rawRequested = { true },
        )
        every { cameraService.acquirePhotoCapture() } returns imageCapture
        val firstOptions = slot<ImageCapture.OutputFileOptions>()
        val secondOptions = slot<ImageCapture.OutputFileOptions>()
        val callbackSlot = slot<ImageCapture.OnImageSavedCallback>()
        val outputResults = mockk<ImageCapture.OutputFileResults> {
            every { imageFormat } returns android.graphics.ImageFormat.JPEG
            every { savedUri } returns Uri.parse("content://media/external/images/media/77")
        }
        every {
            imageCapture.takePicture(
                capture(firstOptions),
                capture(secondOptions),
                any<Executor>(),
                capture(callbackSlot),
            )
        } answers {
            callbackSlot.captured.onImageSaved(mockk<ImageCapture.OutputFileResults> {
                every { imageFormat } returns android.graphics.ImageFormat.RAW_SENSOR
            })
            callbackSlot.captured.onImageSaved(outputResults)
        }

        val result = rawManager.captureToGalleryAwait()

        assertTrue(result is PhotoCaptureManager.GalleryCaptureResult.Success)
        assertEquals(
            "image/x-adobe-dng",
            firstOptions.captured.contentValues?.getAsString(android.provider.MediaStore.MediaColumns.MIME_TYPE),
        )
        assertEquals(
            "image/jpeg",
            secondOptions.captured.contentValues?.getAsString(android.provider.MediaStore.MediaColumns.MIME_TYPE),
        )
        verify(exactly = 1) { cameraService.releasePhotoCapture() }
    }
}
