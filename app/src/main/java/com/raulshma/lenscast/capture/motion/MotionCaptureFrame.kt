package com.raulshma.lenscast.capture.motion

import com.raulshma.lenscast.camera.model.MotionZone

/**
 * One sampled frame handed to the detector's capture sink on the frame
 * thread. Every buffer is live: the grid is reused next sample and the YUV
 * buffer belongs to the camera, so a sink copies what must outlive the call.
 */
class MotionCaptureFrame(
    val yuv: ByteArray,
    val width: Int,
    val height: Int,
    /** The clockwise degrees the sensor frame is turned by to become the upright picture. */
    val rotation: Int,
    val grid: LumaGrid,
    val sample: MotionGridPipeline.Sample,
    /** The detector's monotonic clock at the sample. */
    val timestampMs: Long,
)
