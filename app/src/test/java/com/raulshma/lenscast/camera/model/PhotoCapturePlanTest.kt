package com.raulshma.lenscast.camera.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoCapturePlanTest {

    private fun config(
        jpegQuality: Int = PhotoCapturePlan.PHOTO_JPEG_QUALITY_DEFAULT,
        maximizeQuality: Boolean = false,
        rawRequested: Boolean = false,
        aspect: PhotoAspectRatio = PhotoAspectRatio.R16_9,
        resolution: PhotoResolution = PhotoResolution.MAX,
    ) = PhotoCapturePlan.PhotoCaptureConfig(
        jpegQuality = jpegQuality,
        maximizeQuality = maximizeQuality,
        rawRequested = rawRequested,
        aspect = aspect,
        resolution = resolution,
    )

    // ── the quality clamp ──

    @Test
    fun `the quality clamps into the persistence bounds`() {
        assertEquals(60, PhotoCapturePlan.clampedQuality(59))
        assertEquals(60, PhotoCapturePlan.clampedQuality(60))
        assertEquals(90, PhotoCapturePlan.clampedQuality(90))
        assertEquals(100, PhotoCapturePlan.clampedQuality(100))
        assertEquals(100, PhotoCapturePlan.clampedQuality(101))
    }

    @Test
    fun `the bounds and default are the spec's`() {
        assertEquals(60, PhotoCapturePlan.PHOTO_JPEG_QUALITY_MIN)
        assertEquals(100, PhotoCapturePlan.PHOTO_JPEG_QUALITY_MAX)
        assertEquals(90, PhotoCapturePlan.PHOTO_JPEG_QUALITY_DEFAULT)
    }

    // ── the capability fold ──

    @Test
    fun `a raw request on a capable camera passes through`() {
        val effective = PhotoCapturePlan.effective(config(rawRequested = true), rawCaptureSupported = true)

        assertTrue(effective.rawRequested)
    }

    @Test
    fun `a raw request folds back to jpeg on an incapable camera`() {
        val effective = PhotoCapturePlan.effective(config(rawRequested = true), rawCaptureSupported = false)

        assertFalse(effective.rawRequested)
    }

    @Test
    fun `the fold clamps the quality too`() {
        val effective = PhotoCapturePlan.effective(config(jpegQuality = 500), rawCaptureSupported = false)

        assertEquals(100, effective.jpegQuality)
    }

    // ── the builder translations ──

    @Test
    fun `the output format follows the effective raw request`() {
        assertEquals(
            PhotoCapturePlan.PhotoOutputFormat.JPEG,
            PhotoCapturePlan.outputFormat(PhotoCapturePlan.effective(config(), rawCaptureSupported = true)),
        )
        assertEquals(
            PhotoCapturePlan.PhotoOutputFormat.RAW_JPEG,
            PhotoCapturePlan.outputFormat(
                PhotoCapturePlan.effective(config(rawRequested = true), rawCaptureSupported = true)
            ),
        )
    }

    @Test
    fun `maximize quality buys a quality capture mode at the cost of latency`() {
        assertEquals(
            PhotoCapturePlan.CaptureMode.MINIMIZE_LATENCY,
            PhotoCapturePlan.captureMode(config(maximizeQuality = false)),
        )
        assertEquals(
            PhotoCapturePlan.CaptureMode.MAXIMIZE_QUALITY,
            PhotoCapturePlan.captureMode(config(maximizeQuality = true)),
        )
    }

    // ── the rebind verdict ──

    @Test
    fun `no bound config is not a rebind - the next natural bind picks the config up`() {
        assertFalse(PhotoCapturePlan.needsRebind(previous = null, next = config(rawRequested = true)))
    }

    @Test
    fun `an unchanged config is not a rebind`() {
        assertFalse(PhotoCapturePlan.needsRebind(previous = config(), next = config()))
    }

    @Test
    fun `any builder-visible change rebinds`() {
        assertTrue(PhotoCapturePlan.needsRebind(previous = config(jpegQuality = 90), next = config(jpegQuality = 95)))
        assertTrue(PhotoCapturePlan.needsRebind(previous = config(), next = config(maximizeQuality = true)))
        assertTrue(PhotoCapturePlan.needsRebind(previous = config(), next = config(rawRequested = true)))
        assertTrue(PhotoCapturePlan.needsRebind(previous = config(), next = config(aspect = PhotoAspectRatio.R4_3)))
        assertTrue(PhotoCapturePlan.needsRebind(previous = config(), next = config(resolution = PhotoResolution.MATCH_STREAM)))
    }

    // ── the RAW re-arm edge ──

    @Test
    fun `raw turning back on re-arms it`() {
        assertTrue(
            PhotoCapturePlan.rearmsRaw(previous = config(rawRequested = false), next = config(rawRequested = true))
        )
    }

    @Test
    fun `raw staying on or turning off does not re-arm it`() {
        assertFalse(
            PhotoCapturePlan.rearmsRaw(previous = config(rawRequested = true), next = config(rawRequested = true))
        )
        assertFalse(
            PhotoCapturePlan.rearmsRaw(previous = config(rawRequested = true), next = config(rawRequested = false))
        )
        // A sibling knob moving under a standing RAW request is not a re-arm.
        assertFalse(
            PhotoCapturePlan.rearmsRaw(
                previous = config(rawRequested = true),
                next = config(rawRequested = true, jpegQuality = 95),
            )
        )
    }

    // ── the resolution selector plan ──

    @Test
    fun `default config uses highest available at 16x9`() {
        val defaultConfig = PhotoCapturePlan.PhotoCaptureConfig()
        assertEquals(PhotoResolution.MAX, defaultConfig.resolution)
        assertEquals(PhotoAspectRatio.R16_9, defaultConfig.aspect)
        assertEquals(
            PhotoCapturePlan.ResolutionPlan.HighestAvailable(PhotoAspectRatio.R16_9),
            PhotoCapturePlan.resolutionPlan(defaultConfig, videoWidth = 1920, videoHeight = 1080),
        )
    }

    @Test
    fun `max resolution ignores the video tier for both aspects`() {
        assertEquals(
            PhotoCapturePlan.ResolutionPlan.HighestAvailable(PhotoAspectRatio.R4_3),
            PhotoCapturePlan.resolutionPlan(
                config(aspect = PhotoAspectRatio.R4_3, resolution = PhotoResolution.MAX),
                videoWidth = 1280,
                videoHeight = 720,
            ),
        )
    }

    @Test
    fun `match stream delegates to the aspect-ratio bound at the active video tier`() {
        assertEquals(
            PhotoCapturePlan.ResolutionPlan.Bounded(PhotoAspectRatio.R4_3, 1440, 1080),
            PhotoCapturePlan.resolutionPlan(
                config(aspect = PhotoAspectRatio.R4_3, resolution = PhotoResolution.MATCH_STREAM),
                videoWidth = 1920,
                videoHeight = 1080,
            ),
        )
        assertEquals(
            PhotoCapturePlan.ResolutionPlan.Bounded(PhotoAspectRatio.R16_9, 3840, 2160),
            PhotoCapturePlan.resolutionPlan(
                config(aspect = PhotoAspectRatio.R16_9, resolution = PhotoResolution.MATCH_STREAM),
                videoWidth = 3840,
                videoHeight = 2160,
            ),
        )
    }

    // The full-sensor sizes are high-resolution output sizes on many cameras,
    // and CameraX offers them to a still use case only when the plan asks —
    // without this the highest-available strategy stays at 1440×1080 (issue #33).

    @Test
    fun `max resolution admits the high resolution sizes for both aspects`() {
        assertTrue(
            PhotoCapturePlan.resolutionPlan(config(resolution = PhotoResolution.MAX), 1920, 1080)
                .highResolutionSizes
        )
        assertTrue(
            PhotoCapturePlan.resolutionPlan(
                config(aspect = PhotoAspectRatio.R4_3, resolution = PhotoResolution.MAX),
                videoWidth = 3840,
                videoHeight = 2160,
            ).highResolutionSizes
        )
    }

    @Test
    fun `match stream keeps the selector's default resolution mode`() {
        assertFalse(
            PhotoCapturePlan.resolutionPlan(config(resolution = PhotoResolution.MATCH_STREAM), 1920, 1080)
                .highResolutionSizes
        )
        assertFalse(
            PhotoCapturePlan.resolutionPlan(
                config(aspect = PhotoAspectRatio.R4_3, resolution = PhotoResolution.MATCH_STREAM),
                videoWidth = 3840,
                videoHeight = 2160,
            ).highResolutionSizes
        )
    }
}
