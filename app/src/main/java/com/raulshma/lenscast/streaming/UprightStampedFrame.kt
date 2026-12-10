package com.raulshma.lenscast.streaming

import com.raulshma.lenscast.core.YuvConverter

/**
 * The shared upright-rotate + overlay-stamp frame prep for the outputs that
 * feed on raw NV21 analysis frames instead of the encoded hub: the WHEP tap,
 * the WHIP publisher, and the detection snapshot fallback
 * ([SnapshotFrameStore]). One home so the three cannot drift — the way
 * `WebRtcPlumbing` already keeps WHEP/WHIP signaling from drifting.
 *
 * [prepare] rotates to upright with [YuvConverter.rotateNv21] (90°/270° swap
 * the dimensions; 180° and every other rotation keep them), then stamps the
 * caller's [EncodedOverlayCompositor] into the result. The returned [nv21]
 * never aliases the caller's array: a 90°/180°/270° rotation allocates, and
 * any other rotation makes `rotateNv21` return its input unchanged, so that
 * aliased case is copied here exactly when it aliases. That private ownership
 * is what makes the stamp's `frameShared = false` sound — the compositor
 * blends in place instead of copying into its per-size scratch, and the
 * caller's shared analysis (or retained snapshot) array stays clean for the
 * other taps and for later encodes.
 *
 * [nowMs] is caller-supplied (the wall clock at all three call sites, for the
 * burned-in timestamp text) — this module reads no clock of its own.
 */
internal class UprightStampedFrame(
    val nv21: ByteArray,
    val width: Int,
    val height: Int,
) {

    companion object {

        fun prepare(
            nv21: ByteArray,
            width: Int,
            height: Int,
            rotation: Int,
            compositor: EncodedOverlayCompositor?,
            nowMs: Long,
        ): UprightStampedFrame {
            val rotated = YuvConverter.rotateNv21(nv21, width, height, rotation)
            val swapped = rotation == 90 || rotation == 270
            val upWidth = if (swapped) height else width
            val upHeight = if (swapped) width else height
            // `rotateNv21` returns its input for every rotation but
            // 90/180/270; copy exactly that aliased case so the stamp never
            // touches the caller's array.
            val owned = if (rotated === nv21) rotated.copyOf() else rotated
            val stamped = compositor?.applyTo(
                owned,
                upWidth,
                upHeight,
                nowMs,
                frameShared = false,
            ) ?: owned
            return UprightStampedFrame(stamped, upWidth, upHeight)
        }
    }
}
