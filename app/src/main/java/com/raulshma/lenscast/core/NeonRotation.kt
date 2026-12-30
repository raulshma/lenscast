package com.raulshma.lenscast.core

import java.nio.ByteBuffer

/** Optional arm64 camera chroma packing and NV21 quarter-turns with NV12 output. */
internal object NeonRotation {
    private val loaded = try {
        System.loadLibrary("lenscast_rotation")
        true
    } catch (_: UnsatisfiedLinkError) {
        false
    }

    fun trySmooth(
        frame: ByteArray, scratch: ByteArray, width: Int, height: Int, radius: Int, percent: Int,
    ): Boolean = loaded && smoothNv21(frame, scratch, width, height, radius, percent)

    private external fun smoothNv21(
        frame: ByteArray, scratch: ByteArray, width: Int, height: Int, radius: Int, percent: Int,
    ): Boolean

    fun tryRotate(src: ByteArray, dst: ByteArray, width: Int, height: Int, clockwise: Boolean): Boolean =
        loaded && width % 8 == 0 && height % 8 == 0 && rotate(src, dst, width, height, clockwise, false)

    fun tryRotateAndExpand(
        src: ByteArray, width: Int, height: Int, clockwise: Boolean,
        outWidth: Int, outHeight: Int, scratch: ByteArray?,
    ): ByteArray? {
        if (!loaded || width % 24 != 0 || height % 24 != 0 ||
            outWidth != height / 3 * 4 || outHeight != width / 3 * 4
        ) return null
        val size = outWidth * outHeight * 3 / 2
        val dst = scratch?.takeIf { it.size == size } ?: ByteArray(size)
        return dst.takeIf { rotate(src, dst, width, height, clockwise, true) }
    }

    // Slices bound JNI access to the cropped planes without changing CameraX positions.
    fun tryPackChroma(
        u: ByteBuffer, uStart: Int, v: ByteBuffer, vStart: Int,
        target: ByteArray, width: Int, height: Int, stride: Int,
    ): Boolean = loaded && u.isDirect && v.isDirect && packChroma(
        u.duplicate().apply { position(uStart) }.slice(),
        v.duplicate().apply { position(vStart) }.slice(),
        target, width, height, stride,
    )

    private external fun packChroma(
        u: ByteBuffer, v: ByteBuffer, target: ByteArray, width: Int, height: Int, stride: Int,
    ): Boolean

    private external fun rotate(
        src: ByteArray, dst: ByteArray, width: Int, height: Int, clockwise: Boolean, expand: Boolean,
    ): Boolean
}
