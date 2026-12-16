package com.raulshma.lenscast.camera.model

/**
 * The adjustment pills' two-phase machine (issue #45) — the
 * [ZoomIndicatorState] shape with one lane per pill: the gamma pill and the
 * volume pill show and retire independently (a gamma swipe never extends
 * the volume pill's life, and vice versa). The gesture layer writes
 * [onGamma]/[onVolume] per change, and the screen's retire deadlines write
 * [onRetireGamma]/[onRetireVolume] ([PreviewAdjustPolicy.INDICATOR_HIDE_DELAY_MS]
 * after the last change on that lane — the whole state is the retire
 * effect's key, so every write re-arms its lane).
 */
data class PreviewAdjustIndicatorState(
    val gammaVisible: Boolean,
    val gammaHundredths: Int,
    val volumeVisible: Boolean,
    val volumePercent: Int,
) {
    /** A gamma change: show the gamma pill at [hundredths]. */
    fun onGamma(hundredths: Int): PreviewAdjustIndicatorState =
        copy(gammaVisible = true, gammaHundredths = hundredths)

    /** A volume change: show the volume pill at [percent]. */
    fun onVolume(percent: Int): PreviewAdjustIndicatorState =
        copy(volumeVisible = true, volumePercent = percent)

    /** The gamma pill's retire deadline fired: hide it (the value is kept, unread while hidden). */
    fun onRetireGamma(): PreviewAdjustIndicatorState = copy(gammaVisible = false)

    /** The volume pill's retire deadline fired: hide it. */
    fun onRetireVolume(): PreviewAdjustIndicatorState = copy(volumeVisible = false)

    companion object {
        /** The screen's initial state: no adjustment yet this visit. */
        val Hidden = PreviewAdjustIndicatorState(
            gammaVisible = false,
            gammaHundredths = PreviewAdjustPolicy.GAMMA_NEUTRAL_HUNDREDTHS,
            volumeVisible = false,
            volumePercent = PreviewAdjustPolicy.VOLUME_MAX_PERCENT,
        )
    }
}
