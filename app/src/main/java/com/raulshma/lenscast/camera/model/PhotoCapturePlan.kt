package com.raulshma.lenscast.camera.model

/**
 * The pure photo-capture build decisions: the persisted quality/capture-mode/
 * RAW request plus the device's live RAW capability fold into one immutable
 * [PhotoCaptureConfig], and the plan answers what [com.raulshma.lenscast.
 * camera.CameraService]'s `ImageCapture.Builder` calls should be and whether
 * a change needs a rebind. CameraService only translates the plan into
 * CameraX — the decisions are JVM-tested.
 */
object PhotoCapturePlan {

    /** Photo JPEG quality bounds and default (the Settings Store descriptor references these). */
    const val PHOTO_JPEG_QUALITY_MIN = 60
    const val PHOTO_JPEG_QUALITY_MAX = 100
    const val PHOTO_JPEG_QUALITY_DEFAULT = 90

    /** The persisted photo-capture request. */
    data class PhotoCaptureConfig(
        val jpegQuality: Int = PHOTO_JPEG_QUALITY_DEFAULT,
        val maximizeQuality: Boolean = false,
        val rawRequested: Boolean = false,
        /**
         * The photo frame's aspect (16:9 default; 4:3 uses the native 4:3 sensor
         * aspect). Part of the config, so an aspect flip rebinds through the
         * same [needsRebind] rule.
         */
        val aspect: PhotoAspectRatio = PhotoAspectRatio.R16_9,
        /**
         * Whether stills use the full standard sensor resolution ([PhotoResolution.MAX],
         * default — issue #33) or follow the video/stream resolution tier
         * ([PhotoResolution.MATCH_STREAM]). Part of the config, so a mode flip
         * rebinds through [needsRebind].
         */
        val resolution: PhotoResolution = PhotoResolution.MAX,
    )

    /** The CameraX resolution strategy decision for `ImageCapture.Builder`. */
    sealed interface ResolutionPlan {
        val aspect: PhotoAspectRatio

        /** Highest standard sensor output size matching [aspect]. */
        data class HighestAvailable(override val aspect: PhotoAspectRatio) : ResolutionPlan

        /** Bounded to the active video/stream tier mapped to [aspect]. */
        data class Bounded(
            override val aspect: PhotoAspectRatio,
            val width: Int,
            val height: Int,
        ) : ResolutionPlan
    }

    /** The image files a shot produces. */
    enum class PhotoOutputFormat { JPEG, RAW_JPEG }

    /** Quality clamped to the persistence bounds. */
    fun clampedQuality(jpegQuality: Int): Int =
        jpegQuality.coerceIn(PHOTO_JPEG_QUALITY_MIN, PHOTO_JPEG_QUALITY_MAX)

    /**
     * The config the builder actually uses: an unsupported RAW request folds
     * back to plain JPEG, everything else passes through (quality clamped).
     */
    fun effective(config: PhotoCaptureConfig, rawCaptureSupported: Boolean): PhotoCaptureConfig =
        config.copy(
            jpegQuality = clampedQuality(config.jpegQuality),
            rawRequested = config.rawRequested && rawCaptureSupported,
        )

    /** The builder's output format for the effective config. */
    fun outputFormat(effectiveConfig: PhotoCaptureConfig): PhotoOutputFormat =
        if (effectiveConfig.rawRequested) PhotoOutputFormat.RAW_JPEG else PhotoOutputFormat.JPEG

    /** The builder's capture mode: quality over latency when maximizing. */
    fun captureMode(effectiveConfig: PhotoCaptureConfig): CaptureMode =
        if (effectiveConfig.maximizeQuality) CaptureMode.MAXIMIZE_QUALITY
        else CaptureMode.MINIMIZE_LATENCY

    /**
     * Pure resolution-selector decision for `ImageCapture.Builder`:
     * - [PhotoResolution.MAX] requests `HIGHEST_AVAILABLE_STRATEGY` at the
     *   chosen [PhotoAspectRatio], decoupling stills from video resolution.
     * - [PhotoResolution.MATCH_STREAM] bounds stills to the active video
     *   tier via [PhotoAspectRatioPolicy.captureBound].
     */
    fun resolutionPlan(
        effectiveConfig: PhotoCaptureConfig,
        videoWidth: Int,
        videoHeight: Int,
    ): ResolutionPlan = when (effectiveConfig.resolution) {
        PhotoResolution.MAX -> ResolutionPlan.HighestAvailable(effectiveConfig.aspect)
        PhotoResolution.MATCH_STREAM -> {
            val (width, height) = PhotoAspectRatioPolicy.captureBound(
                effectiveConfig.aspect,
                videoWidth,
                videoHeight,
            )
            ResolutionPlan.Bounded(effectiveConfig.aspect, width, height)
        }
    }

    /** The CameraX capture-mode names, kept as pure data for the plan's tests. */
    enum class CaptureMode { MAXIMIZE_QUALITY, MINIMIZE_LATENCY }

    /**
     * Whether applying [next] over [previous] (the last config actually
     * bound) changes what the ImageCapture builder would produce — i.e.
     * whether the apply seam must trigger a rebind. A null [previous] on an
     * unbound camera is not a rebind: the next natural bind picks the config
     * up.
     */
    fun needsRebind(previous: PhotoCaptureConfig?, next: PhotoCaptureConfig): Boolean {
        val bound = previous ?: return false
        return bound != next
    }
}
