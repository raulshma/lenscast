package com.raulshma.lenscast.camera.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PreviewAdjustPolicyTest {

    @Test
    fun `gamma clamps to 50-200 hundredths in 5 steps`() {
        assertEquals(100, PreviewAdjustPolicy.clampGamma(100))
        assertEquals(50, PreviewAdjustPolicy.clampGamma(0))
        assertEquals(200, PreviewAdjustPolicy.clampGamma(999))
        assertEquals(105, PreviewAdjustPolicy.stepGamma(100, 1))
        assertEquals(95, PreviewAdjustPolicy.stepGamma(100, -1))
        assertEquals(200, PreviewAdjustPolicy.stepGamma(100, 100))
        assertEquals(50, PreviewAdjustPolicy.stepGamma(50, -1))
    }

    @Test
    fun `higher gamma is the shadow-lifting exponent`() {
        assertEquals(1f, PreviewAdjustPolicy.gammaExponent(100), 1e-6f)
        assertEquals(0.5f, PreviewAdjustPolicy.gammaExponent(200), 1e-6f)
        assertEquals(2f, PreviewAdjustPolicy.gammaExponent(50), 1e-6f)
        assertTrue(PreviewAdjustPolicy.isNeutral(100))
        assertFalse(PreviewAdjustPolicy.isNeutral(105))
    }

    @Test
    fun `volume clamps to 0-100 in 5 percent steps`() {
        assertEquals(0, PreviewAdjustPolicy.clampVolume(-1))
        assertEquals(100, PreviewAdjustPolicy.clampVolume(250))
        assertEquals(5, PreviewAdjustPolicy.stepVolume(0, 1))
        assertEquals(0, PreviewAdjustPolicy.stepVolume(5, -1))
        assertEquals(100, PreviewAdjustPolicy.stepVolume(100, 1))
    }

    @Test
    fun `mute remembers the silenced level and unmute returns to it`() {
        assertEquals(0 to 60, PreviewAdjustPolicy.toggledMute(60, 100))
        assertEquals(60 to 60, PreviewAdjustPolicy.toggledMute(0, 60))
        assertEquals(100 to 0, PreviewAdjustPolicy.toggledMute(0, 0))
    }

    @Test
    fun `the left half is gamma, the right half volume, the midline volume`() {
        assertEquals(PreviewAdjustPolicy.Target.GAMMA, PreviewAdjustPolicy.swipeTarget(0f, 200))
        assertEquals(PreviewAdjustPolicy.Target.GAMMA, PreviewAdjustPolicy.swipeTarget(99f, 200))
        assertEquals(PreviewAdjustPolicy.Target.VOLUME, PreviewAdjustPolicy.swipeTarget(100f, 200))
        assertEquals(PreviewAdjustPolicy.Target.VOLUME, PreviewAdjustPolicy.swipeTarget(199f, 200))
    }

    @Test
    fun `a full-height swipe spans the whole range from the anchored start`() {
        assertEquals(200, PreviewAdjustPolicy.gammaForSwipe(100, -400f, 400f))
        assertEquals(50, PreviewAdjustPolicy.gammaForSwipe(100, 400f, 400f))
        assertEquals(175, PreviewAdjustPolicy.gammaForSwipe(100, -200f, 400f))
        assertEquals(140, PreviewAdjustPolicy.gammaForSwipe(100, -100f, 400f)) // 100 + 37.5, rounded to grid
        assertEquals(100, PreviewAdjustPolicy.volumeForSwipe(50, -400f, 400f))
        assertEquals(0, PreviewAdjustPolicy.volumeForSwipe(50, 400f, 400f))
        assertEquals(75, PreviewAdjustPolicy.volumeForSwipe(50, -100f, 400f))
    }

    @Test
    fun `up is up for both - gamma rises and volume rises`() {
        assertTrue(PreviewAdjustPolicy.gammaForSwipe(100, -40f, 400f) > 100)
        assertTrue(PreviewAdjustPolicy.volumeForSwipe(50, -40f, 400f) > 50)
    }

    @Test
    fun `a boxless stage holds the anchored value`() {
        assertEquals(130, PreviewAdjustPolicy.gammaForSwipe(130, -100f, 0f))
        assertEquals(50, PreviewAdjustPolicy.volumeForSwipe(50, -100f, 0f))
    }

    @Test
    fun `indicator lanes retire independently`() {
        val shown = PreviewAdjustIndicatorState.Hidden.onGamma(140).onVolume(60)
        assertTrue(shown.gammaVisible)
        assertTrue(shown.volumeVisible)
        val gammaRetired = shown.onRetireGamma()
        assertFalse(gammaRetired.gammaVisible)
        assertTrue(gammaRetired.volumeVisible)
        assertEquals(140, gammaRetired.gammaHundredths)
    }

    @Test
    fun `constants keep their contract values`() {
        assertEquals(50, PreviewAdjustPolicy.GAMMA_MIN_HUNDREDTHS)
        assertEquals(200, PreviewAdjustPolicy.GAMMA_MAX_HUNDREDTHS)
        assertEquals(5, PreviewAdjustPolicy.GAMMA_STEP_HUNDREDTHS)
        assertEquals(5, PreviewAdjustPolicy.VOLUME_STEP_PERCENT)
        assertEquals(1500L, PreviewAdjustPolicy.INDICATOR_HIDE_DELAY_MS)
    }
}
