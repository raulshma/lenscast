package com.raulshma.lenscast.camera.model

import kotlin.math.roundToInt

/**
 * The preview adjustment's pure rules (issue #45) — the Android twin of the
 * web's `lib/previewAdjust.ts` + `lib/previewSwipe.ts`: ranges, steps, the
 * mute memory, and the anchored swipe map, in the integer units the local
 * store persists (gamma in hundredths, volume in percent), so every value
 * on the wire is exact and every client lands on the same grid.
 *
 * Gamma's direction, pinned once (both clients): a HIGHER gamma lifts the
 * shadows. The applied curve is `out = in^(100/γ)` — γ 200 (exponent 0.5)
 * lifts most, γ 50 (exponent 2) crushes, γ 100 is the identity and the one
 * value that renders through no effect at all.
 */
object PreviewAdjustPolicy {

    /** Which adjustment a fullscreen vertical swipe drives: left half gamma, right half volume. */
    enum class Target { GAMMA, VOLUME }

    const val GAMMA_MIN_HUNDREDTHS = 50
    const val GAMMA_MAX_HUNDREDTHS = 200
    const val GAMMA_STEP_HUNDREDTHS = 5
    const val GAMMA_NEUTRAL_HUNDREDTHS = 100

    const val VOLUME_MIN_PERCENT = 0
    const val VOLUME_MAX_PERCENT = 100
    const val VOLUME_STEP_PERCENT = 5

    /** How long an adjustment pill stays on screen after the last change. */
    const val INDICATOR_HIDE_DELAY_MS = 1500L

    fun clampGamma(hundredths: Int): Int =
        hundredths.coerceIn(GAMMA_MIN_HUNDREDTHS, GAMMA_MAX_HUNDREDTHS)

    /** [steps] grid steps of travel (a held drag/key repeats into more). */
    fun stepGamma(currentHundredths: Int, steps: Int): Int =
        clampGamma(clampGamma(currentHundredths) + steps * GAMMA_STEP_HUNDREDTHS)

    fun isNeutral(hundredths: Int): Boolean = clampGamma(hundredths) == GAMMA_NEUTRAL_HUNDREDTHS

    /** The applied exponent for a gamma: `out = in^exponent`. */
    fun gammaExponent(hundredths: Int): Float =
        GAMMA_NEUTRAL_HUNDREDTHS.toFloat() / clampGamma(hundredths)

    fun clampVolume(percent: Int): Int =
        percent.coerceIn(VOLUME_MIN_PERCENT, VOLUME_MAX_PERCENT)

    fun stepVolume(currentPercent: Int, steps: Int): Int =
        clampVolume(clampVolume(currentPercent) + steps * VOLUME_STEP_PERCENT)

    /**
     * The mute toggle's memory as (volume, lastVolume): muting remembers the
     * silenced level; unmuting returns to it (full when nothing was ever
     * remembered — there is no stored 0 to restore to).
     */
    fun toggledMute(volumePercent: Int, lastVolumePercent: Int): Pair<Int, Int> {
        val current = clampVolume(volumePercent)
        val remembered = clampVolume(lastVolumePercent)
        return if (current > VOLUME_MIN_PERCENT) {
            VOLUME_MIN_PERCENT to current
        } else {
            (if (remembered > VOLUME_MIN_PERCENT) remembered else VOLUME_MAX_PERCENT) to remembered
        }
    }

    /** The screen half a touch x falls in. The midline itself belongs to the right (volume). */
    fun swipeTarget(x: Float, widthPx: Int): Target =
        if (widthPx > 0 && x < widthPx / 2f) Target.GAMMA else Target.VOLUME

    private fun roundToStep(value: Float, step: Int): Int =
        (value / step).roundToInt() * step

    /**
     * The gamma a swipe puts the picture at: the touch-down value plus the
     * dragged fraction of the stage height across the WHOLE gamma range —
     * a full-height swipe spans 0.50–2.00, up is higher gamma (brighter
     * shadows), down lower. Rounded to the grid so the store only ever
     * holds step values.
     */
    fun gammaForSwipe(startHundredths: Int, dyPx: Float, heightPx: Float): Int {
        if (heightPx <= 0f) return clampGamma(startHundredths)
        val raw = clampGamma(startHundredths) +
            (-dyPx / heightPx) * (GAMMA_MAX_HUNDREDTHS - GAMMA_MIN_HUNDREDTHS)
        return clampGamma(roundToStep(raw, GAMMA_STEP_HUNDREDTHS))
    }

    /** The volume a swipe puts the lane at: the same anchored map over 0–100%. */
    fun volumeForSwipe(startPercent: Int, dyPx: Float, heightPx: Float): Int {
        if (heightPx <= 0f) return clampVolume(startPercent)
        val raw = clampVolume(startPercent) - dyPx / heightPx * VOLUME_MAX_PERCENT
        return clampVolume(roundToStep(raw, VOLUME_STEP_PERCENT))
    }
}
