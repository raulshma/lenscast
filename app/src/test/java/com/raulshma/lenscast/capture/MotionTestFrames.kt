package com.raulshma.lenscast.capture

/**
 * A W×H NV21 frame in near-black with one bright, axis-aligned block on the
 * Y plane — the hand the motion tests move around in front of the lens.
 * Chroma is neutral: only luma is sampled. A zero-size block is the still
 * frame every moving one is compared against.
 */
internal fun frameWithBlock(width: Int, height: Int, x: Int = 0, y: Int = 0, w: Int = 0, h: Int = 0): ByteArray {
    val ySize = width * height
    val frame = ByteArray(ySize * 3 / 2)
    java.util.Arrays.fill(frame, ySize, frame.size, 128.toByte())
    for (i in 0 until ySize) frame[i] = 16.toByte()
    for (row in y until y + h) {
        for (col in x until x + w) frame[row * width + col] = 235.toByte()
    }
    return frame
}
