package com.raulshma.lenscast.core

import com.raulshma.lenscast.camera.model.CameraSettings
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The clamp policy is the Settings Store's (every numeric saver coerces
 * through these bounds), so the bounds themselves are locked by test.
 */
class StreamDefaultsBoundsTest {

    @Test
    fun `web port bounds are the privileged unprivileged range`() {
        assertEquals(1024, StreamDefaults.WEB_PORT_MIN)
        assertEquals(65535, StreamDefaults.WEB_PORT_MAX)
    }

    @Test
    fun `rtsp port bounds match the handler's former inline range`() {
        assertEquals(1024, StreamDefaults.RTSP_PORT_MIN)
        assertEquals(65535, StreamDefaults.RTSP_PORT_MAX)
    }

    @Test
    fun `port bounds contain the default ports`() {
        assertEquals(true, StreamDefaults.WEB_PORT in StreamDefaults.WEB_PORT_MIN..StreamDefaults.WEB_PORT_MAX)
        assertEquals(true, StreamDefaults.RTSP_PORT in StreamDefaults.RTSP_PORT_MIN..StreamDefaults.RTSP_PORT_MAX)
    }

    @Test
    fun `jpeg quality bounds exist and contain the default`() {
        assertEquals(10, StreamDefaults.JPEG_QUALITY_MIN)
        assertEquals(100, StreamDefaults.JPEG_QUALITY_MAX)
        assertEquals(
            true,
            StreamDefaults.JPEG_QUALITY in StreamDefaults.JPEG_QUALITY_MIN..StreamDefaults.JPEG_QUALITY_MAX,
        )
    }

    @Test
    fun `clamping through the bounds mirrors the store savers`() {
        assertEquals(1024, 80.coerceIn(StreamDefaults.WEB_PORT_MIN, StreamDefaults.WEB_PORT_MAX))
        assertEquals(65535, 70000.coerceIn(StreamDefaults.RTSP_PORT_MIN, StreamDefaults.RTSP_PORT_MAX))
        assertEquals(10, 0.coerceIn(StreamDefaults.JPEG_QUALITY_MIN, StreamDefaults.JPEG_QUALITY_MAX))
        assertEquals(100, 150.coerceIn(StreamDefaults.JPEG_QUALITY_MIN, StreamDefaults.JPEG_QUALITY_MAX))
    }

    @Test
    fun `deterrence bounds exist and contain their defaults`() {
        assertEquals(5, StreamDefaults.SIREN_DURATION_MIN_SECONDS)
        assertEquals(60, StreamDefaults.SIREN_DURATION_MAX_SECONDS)
        assertEquals(
            true,
            StreamDefaults.SIREN_DURATION_SECONDS_DEFAULT in
                StreamDefaults.SIREN_DURATION_MIN_SECONDS..StreamDefaults.SIREN_DURATION_MAX_SECONDS,
        )
        assertEquals(30, StreamDefaults.AUTO_DETERRENCE_COOLDOWN_MIN_SECONDS)
        assertEquals(600, StreamDefaults.AUTO_DETERRENCE_COOLDOWN_MAX_SECONDS)
        assertEquals(
            true,
            StreamDefaults.AUTO_DETERRENCE_COOLDOWN_SECONDS_DEFAULT in
                StreamDefaults.AUTO_DETERRENCE_COOLDOWN_MIN_SECONDS..StreamDefaults.AUTO_DETERRENCE_COOLDOWN_MAX_SECONDS,
        )
    }

    @Test
    fun `retention bounds exist and the disabled sentinel sits at the floor`() {
        assertEquals(0, StreamDefaults.RETENTION_DAYS_MIN)
        assertEquals(365, StreamDefaults.RETENTION_DAYS_MAX)
        assertEquals(0, StreamDefaults.RETENTION_DAYS_DISABLED)
    }

    // Literal pins for the detection/ML/continuous/MQTT bounds the web
    // slider mirrors (web/src/api/defaults.ts, pinned in contract.test.ts)
    // and the published spec re-derives from these constants — a bumped
    // constant would otherwise self-correct the spec while the web copy
    // went stale with CI still green.
    @Test
    fun `motion sensitivity bounds are the 1 to 100 percent range`() {
        assertEquals(1, StreamDefaults.MOTION_SENSITIVITY_MIN)
        assertEquals(100, StreamDefaults.MOTION_SENSITIVITY_MAX)
    }

    @Test
    fun `motion pre-roll bounds are 0 to 15 seconds`() {
        assertEquals(0, StreamDefaults.MOTION_PRE_ROLL_MIN_SECONDS)
        assertEquals(15, StreamDefaults.MOTION_PRE_ROLL_MAX_SECONDS)
    }

    @Test
    fun `motion post-roll bounds are 0 to 120 seconds`() {
        assertEquals(0, StreamDefaults.MOTION_POST_ROLL_MIN_SECONDS)
        assertEquals(120, StreamDefaults.MOTION_POST_ROLL_MAX_SECONDS)
    }

    @Test
    fun `sound threshold bounds are the 1 to 100 percent range`() {
        assertEquals(1, StreamDefaults.SOUND_THRESHOLD_MIN)
        assertEquals(100, StreamDefaults.SOUND_THRESHOLD_MAX)
    }

    @Test
    fun `motion cooldown bounds are 1 to 300 seconds`() {
        assertEquals(1, StreamDefaults.MOTION_COOLDOWN_MIN_SECONDS)
        assertEquals(300, StreamDefaults.MOTION_COOLDOWN_MAX_SECONDS)
    }

    @Test
    fun `sound cooldown bounds are 1 to 300 seconds`() {
        assertEquals(1, StreamDefaults.SOUND_COOLDOWN_MIN_SECONDS)
        assertEquals(300, StreamDefaults.SOUND_COOLDOWN_MAX_SECONDS)
    }

    @Test
    fun `ml score bounds are the 10 to 95 percent range`() {
        assertEquals(10, StreamDefaults.ML_SCORE_MIN_PERCENT)
        assertEquals(95, StreamDefaults.ML_SCORE_MAX_PERCENT)
    }

    @Test
    fun `sound classification bounds are the 10 to 95 percent range`() {
        assertEquals(10, StreamDefaults.SOUND_CLASSIFICATION_MIN_PERCENT)
        assertEquals(95, StreamDefaults.SOUND_CLASSIFICATION_MAX_PERCENT)
    }

    @Test
    fun `continuous segment bounds are 5 to 60 minutes`() {
        assertEquals(5, StreamDefaults.CONTINUOUS_SEGMENT_MIN_MINUTES)
        assertEquals(60, StreamDefaults.CONTINUOUS_SEGMENT_MAX_MINUTES)
    }

    @Test
    fun `mqtt port bounds are the full 1 to 65535 range`() {
        assertEquals(1, StreamDefaults.MQTT_PORT_MIN)
        assertEquals(65535, StreamDefaults.MQTT_PORT_MAX)
    }

    // Literal pins for the CameraSettings bounds the web mirrors
    // (web/src/api/defaults.ts cameraIsoMin/cameraZoomMaxRatio and
    // cameraControlsPolicy.ts DEFAULT_EV_RANGE, pinned in
    // contract.test.ts) — the Kotlin side was the blind side: existing
    // tests only referenced the constants identity-style. No general
    // CameraSettings bounds test home exists (CameraSettingsZoomRangeTest
    // is zoom-scoped), so they live here with the other bound pins.
    @Test
    fun `iso range min is 100`() {
        assertEquals(100, CameraSettings.ISO_RANGE_MIN)
    }

    @Test
    fun `zoom ratio max is 10`() {
        assertEquals(10f, CameraSettings.ZOOM_RATIO_MAX)
    }

    @Test
    fun `focus distance max is 20`() {
        assertEquals(20f, CameraSettings.FOCUS_DISTANCE_MAX)
    }

    @Test
    fun `color temperature bounds are 1000 to 15000 kelvin`() {
        assertEquals(1000, CameraSettings.COLOR_TEMPERATURE_MIN)
        assertEquals(15000, CameraSettings.COLOR_TEMPERATURE_MAX)
    }

    @Test
    fun `exposure compensation bounds are -12 to 12`() {
        assertEquals(-12, CameraSettings.EXPOSURE_COMPENSATION_MIN)
        assertEquals(12, CameraSettings.EXPOSURE_COMPENSATION_MAX)
    }
}
