package com.raulshma.lenscast.data

import androidx.datastore.preferences.core.emptyPreferences
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The preview adjustment's viewer-local descriptors (issue #45): gamma in
 * hundredths (100 = neutral), volume in percent, and the mute memory — all
 * bounded at the descriptor, so a saver can never persist an out-of-range
 * value and absence decodes to the untouched defaults.
 */
class PreviewAdjustPrefsTest {

    private fun <T> SettingPref<T>.encodeTo(value: T) =
        emptyPreferences().toMutablePreferences().also { encode(it, value) }

    private fun <T> SettingPref<T>.roundTrip(value: T) = decode(encodeTo(value))

    @Test
    fun `absence decodes to the untouched defaults`() {
        assertEquals(100, previewGammaPref.decode(emptyPreferences()))
        assertEquals(100, previewVolumePref.decode(emptyPreferences()))
        assertEquals(100, previewVolumeLastPref.decode(emptyPreferences()))
    }

    @Test
    fun `gamma saver clamps to 50-200 hundredths`() {
        assertEquals(50, previewGammaPref.roundTrip(1))
        assertEquals(50, previewGammaPref.roundTrip(50))
        assertEquals(115, previewGammaPref.roundTrip(115))
        assertEquals(200, previewGammaPref.roundTrip(200))
        assertEquals(200, previewGammaPref.roundTrip(999))
    }

    @Test
    fun `volume savers clamp to 0-100 percent`() {
        assertEquals(0, previewVolumePref.roundTrip(-5))
        assertEquals(0, previewVolumePref.roundTrip(0))
        assertEquals(40, previewVolumePref.roundTrip(40))
        assertEquals(100, previewVolumePref.roundTrip(150))
        assertEquals(0, previewVolumeLastPref.roundTrip(-1))
        assertEquals(100, previewVolumeLastPref.roundTrip(101))
    }
}
