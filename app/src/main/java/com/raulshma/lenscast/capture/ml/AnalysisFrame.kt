package com.raulshma.lenscast.capture.ml

/**
 * One camera frame retained for object-detection analysis: the NV21 bytes as
 * delivered by the camera frame listener, their sensor dimensions, and
 * [rotation] — the clockwise degrees (0/90/180/270) the sensor frame is
 * turned by on its way to the upright picture the stream shows. The engine
 * turns its input by the same degrees, so the model sees the scene the way a
 * viewer does and reports boxes in upright picture space.
 *
 * Producers keep only the live buffer reference; the ML gate copies
 * defensively before handing the bytes to its inference executor. The frame
 * path allocates a fresh array per frame and never writes it again, so the
 * retained frame is as good on the gate's own threads as on the frame path.
 */
class AnalysisFrame(
    val nv21: ByteArray,
    val width: Int,
    val height: Int,
    val rotation: Int = 0,
)
