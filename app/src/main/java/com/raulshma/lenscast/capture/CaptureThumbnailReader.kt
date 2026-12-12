package com.raulshma.lenscast.capture

import android.util.Log
import com.raulshma.lenscast.core.JpegDownscaler

/**
 * A saved capture, read back and downscaled — the one ladder behind the
 * gallery's photo thumbnails (`GalleryWebHandler.resolvePhotoThumbnail`) and
 * the snapshot an event's auto-photo stands in as
 * ([PhotoCaptureManager.readEventSnapshot]). Reads through the
 * transparent-decrypt [mediaResolver], so an encrypted-at-rest photo yields
 * the same plaintext JPEG any other does. Null when the capture cannot be
 * opened, read, or decoded. Blocking: callers read off their own thread.
 */
internal fun readDownscaledCapture(
    mediaResolver: CaptureMediaResolver,
    filePath: String,
    recordedSizeBytes: Long,
    targetMaxPx: Int,
    quality: Int,
    accepts: (ByteArray) -> Boolean = { true },
): ByteArray? {
    val opened = mediaResolver.openMedia(filePath, recordedSizeBytes) ?: return null
    val bytes = try {
        opened.stream.use { it.readBytes() }
    } catch (e: Exception) {
        Log.e(TAG, "Failed to read capture for a thumbnail: $filePath", e)
        return null
    }
    return JpegDownscaler.downscale(jpeg = bytes, targetMaxPx = targetMaxPx, quality = quality, accepts = accepts)
}

private const val TAG = "CaptureThumbnailReader"
