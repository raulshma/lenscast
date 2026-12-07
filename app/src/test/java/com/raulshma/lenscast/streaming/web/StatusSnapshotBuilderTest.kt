package com.raulshma.lenscast.streaming.web

import com.raulshma.lenscast.streaming.PushPhase
import com.raulshma.lenscast.streaming.web.StatusSnapshotBuilder.AdaptiveInputs
import com.raulshma.lenscast.streaming.web.StatusSnapshotBuilder.BatteryInputs
import com.raulshma.lenscast.streaming.web.StatusSnapshotBuilder.ClientDetailInputs
import com.raulshma.lenscast.streaming.web.StatusSnapshotBuilder.NetworkInputs
import com.raulshma.lenscast.streaming.web.StatusSnapshotBuilder.StreamingInputs
import com.raulshma.lenscast.streaming.web.StatusSnapshotBuilder.ThermalInputs
import com.raulshma.lenscast.streaming.web.StatusSnapshotBuilder.WatchdogInputs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StatusSnapshotBuilderTest {

    private fun streaming(active: Boolean = true) = StreamingInputs(
        isActive = active,
        url = "http://phone:8080/stream",
        webStreamingEnabled = true,
        webStreamingActive = active,
        clientCount = if (active) 2 else 0,
        audioEnabled = true,
        audioUrl = "http://phone:8080/audio",
        rtspEnabled = false,
        rtspStreamingActive = false,
        rtspUrl = "",
    )

    private fun thermal() = ThermalInputs(
        cameraStateName = "Ready",
        thermalName = "NORMAL",
    )

    private fun battery() = BatteryInputs(
        level = 80,
        isCharging = true,
        isPowerSaveMode = false,
    )

    private fun watchdog() = WatchdogInputs(
        enabled = true,
        statusName = "MONITORING",
        consecutiveFailures = 1,
        totalRecoveries = 2,
        lastRecoveryTimestamp = 12345L,
        lastFailureReason = "boom",
    )

    private fun adaptive(enabled: Boolean = true) = AdaptiveInputs(
        enabled = enabled,
        qualityLevelName = "GOOD",
        currentQuality = 70,
        targetQuality = 70,
        currentFps = 24,
        targetFps = 24,
        estimatedBandwidthKbps = 3000,
        minClientThroughputKbps = 2500,
        activeClients = 2,
        adjustmentCount = 3,
    )

    private fun network(
        activeClients: Int = 2,
        firstClientFps: Double = 23.5,
        clientDetails: Map<String, ClientDetailInputs> = mapOf(
            "client-a" to ClientDetailInputs(
                framesSent = 100,
                bytesSent = 2000,
                avgThroughputKbps = 2500,
                lastFrameSizeBytes = 20,
                lastSendDurationMs = 5,
            ),
            "client-b" to ClientDetailInputs(
                framesSent = 50,
                bytesSent = 1000,
                avgThroughputKbps = 1500,
                lastFrameSizeBytes = 10,
                lastSendDurationMs = 7,
            ),
        ),
    ) = NetworkInputs(
        qualityLevelName = "GOOD",
        estimatedBandwidthKbps = 3000,
        avgThroughputKbps = 2000,
        minThroughputKbps = 1500,
        worstLatencyMs = 7,
        avgFrameSizeBytes = 15,
        totalBytesSent = 3000,
        activeClients = activeClients,
        firstClientFps = firstClientFps,
        clientDetails = clientDetails,
    )

    @Test
    fun `live with adaptive on maps fps from first client`() {
        val response = StatusSnapshotBuilder.build(
            streaming = streaming(active = true),
            thermal = thermal(),
            battery = battery(),
            watchdog = watchdog(),
            adaptive = adaptive(enabled = true),
            network = network(firstClientFps = 23.5),
        )

        val adaptiveDto = response.adaptiveBitrate
        assertNotNull(adaptiveDto)
        assertEquals(true, adaptiveDto!!.enabled)
        assertEquals("GOOD", adaptiveDto.qualityLevel)
        assertEquals(70, adaptiveDto.currentQuality)
        assertEquals(24, adaptiveDto.currentFps)
        assertEquals(3, adaptiveDto.adjustmentCount)

        val quality = response.connectionQuality
        assertNotNull(quality)
        assertEquals(23.5, quality!!.framesPerSecond, 0.0)
        assertEquals(2, quality.clientDetails.size)
        assertEquals(100L, quality.clientDetails.getValue("client-a").framesSent)
        assertEquals(2000L, quality.clientDetails.getValue("client-a").bytesSent)
        assertEquals(2500, quality.clientDetails.getValue("client-a").avgThroughputKbps)
        assertEquals(50L, quality.clientDetails.getValue("client-b").framesSent)
    }

    @Test
    fun `idle maps connectionQuality and adaptive null when disabled`() {
        val response = StatusSnapshotBuilder.build(
            streaming = streaming(active = false),
            thermal = thermal(),
            battery = battery(),
            watchdog = watchdog(),
            adaptive = adaptive(enabled = false),
            network = network(),
        )

        assertNull(response.adaptiveBitrate)
        assertNull(response.connectionQuality)
        assertEquals(false, response.streaming.isActive)
        assertEquals("http://phone:8080/stream", response.streaming.url)
    }

    @Test
    fun `ambient light reading and availability pass through`() {
        val response = StatusSnapshotBuilder.build(
            streaming = streaming(active = false),
            thermal = thermal(),
            battery = battery(),
            watchdog = watchdog(),
            adaptive = adaptive(enabled = false),
            network = network(),
            illuminanceLux = 320,
            lightSensorAvailable = true,
        )

        assertEquals(320, response.illuminanceLux)
        assertTrue(response.lightSensorAvailable)
    }

    @Test
    fun `ambient light preserves zero and unknown readings`() {
        val zero = StatusSnapshotBuilder.build(
            streaming = streaming(active = false),
            thermal = thermal(),
            battery = battery(),
            watchdog = watchdog(),
            adaptive = adaptive(enabled = false),
            network = network(),
            illuminanceLux = 0,
            lightSensorAvailable = true,
        )
        val unknown = zero.copy(illuminanceLux = null, lightSensorAvailable = false)

        assertEquals(0, zero.illuminanceLux)
        assertTrue(zero.lightSensorAvailable)
        assertNull(unknown.illuminanceLux)
        assertFalse(unknown.lightSensorAvailable)
    }

    @Test
    fun `empty clientDetails maps fps zero`() {
        val response = StatusSnapshotBuilder.build(
            streaming = streaming(active = true),
            thermal = thermal(),
            battery = battery(),
            watchdog = watchdog(),
            adaptive = adaptive(enabled = true),
            network = network(
                activeClients = 0,
                firstClientFps = 99.0,
                clientDetails = emptyMap(),
            ),
        )

        val quality = response.connectionQuality
        assertNotNull(quality)
        assertEquals(0.0, quality!!.framesPerSecond, 0.0)
        assertEquals(true, quality.clientDetails.isEmpty())
    }

    @Test
    fun `watchdog thermal camera and battery pass through`() {
        val response = StatusSnapshotBuilder.build(
            streaming = streaming(active = true),
            thermal = ThermalInputs(cameraStateName = "Error(message=oops)", thermalName = "SEVERE"),
            battery = BatteryInputs(level = 15, isCharging = false, isPowerSaveMode = true),
            watchdog = WatchdogInputs(
                enabled = false,
                statusName = "IDLE",
                consecutiveFailures = 0,
                totalRecoveries = 5,
                lastRecoveryTimestamp = 999L,
                lastFailureReason = null,
            ),
            adaptive = adaptive(enabled = true),
            network = network(),
        )

        assertEquals("SEVERE", response.thermal)
        assertEquals("Error(message=oops)", response.camera)
        assertEquals(15, response.battery.level)
        assertEquals(false, response.battery.isCharging)
        assertEquals(true, response.battery.isPowerSaveMode)
        val wd = response.watchdog
        assertNotNull(wd)
        assertEquals(false, wd!!.enabled)
        assertEquals("IDLE", wd.status)
        assertEquals(0, wd.consecutiveFailures)
        assertEquals(5, wd.totalRecoveries)
        assertEquals(999L, wd.lastRecoveryTimestamp)
        assertNull(wd.lastFailureReason)
    }

    @Test
    fun `rtmp defaults fold to disabled idle with no error`() {
        val response = StatusSnapshotBuilder.build(
            streaming = streaming(active = true),
            thermal = thermal(),
            battery = battery(),
            watchdog = watchdog(),
            adaptive = adaptive(enabled = true),
            network = network(),
        )

        assertEquals(false, response.streaming.rtmpEnabled)
        assertEquals(false, response.streaming.rtmpActive)
        assertEquals("idle", response.streaming.rtmpStatus)
        assertNull(response.streaming.rtmpError)
    }

    @Test
    fun `rtmp live state and error text pass through`() {
        val response = StatusSnapshotBuilder.build(
            streaming = streaming(
                active = true,
            ).copy(
                rtmpEnabled = true,
                rtmpActive = true,
                rtmpStatus = "error",
                rtmpError = "RTMP connect rejected: NetStream.Connect.Rejected — bad app",
            ),
            thermal = thermal(),
            battery = battery(),
            watchdog = watchdog(),
            adaptive = adaptive(enabled = true),
            network = network(),
        )

        assertEquals(true, response.streaming.rtmpEnabled)
        assertEquals(true, response.streaming.rtmpActive)
        assertEquals("error", response.streaming.rtmpStatus)
        assertEquals(
            "RTMP connect rejected: NetStream.Connect.Rejected — bad app",
            response.streaming.rtmpError,
        )
    }

    @Test
    fun `whip defaults fold to disabled idle with no error`() {
        val response = StatusSnapshotBuilder.build(
            streaming = streaming(active = true),
            thermal = thermal(),
            battery = battery(),
            watchdog = watchdog(),
            adaptive = adaptive(enabled = true),
            network = network(),
        )

        assertEquals(false, response.streaming.whipEnabled)
        assertEquals(false, response.streaming.whipActive)
        assertEquals("idle", response.streaming.whipStatus)
        assertNull(response.streaming.whipError)
    }

    @Test
    fun `whip live state and error text pass through`() {
        val response = StatusSnapshotBuilder.build(
            streaming = streaming(
                active = true,
            ).copy(
                whipEnabled = true,
                whipActive = true,
                whipStatus = "error",
                whipError = "WHIP server answered 401 to the offer",
            ),
            thermal = thermal(),
            battery = battery(),
            watchdog = watchdog(),
            adaptive = adaptive(enabled = true),
            network = network(),
        )

        assertEquals(true, response.streaming.whipEnabled)
        assertEquals(true, response.streaming.whipActive)
        assertEquals("error", response.streaming.whipStatus)
        assertEquals("WHIP server answered 401 to the offer", response.streaming.whipError)
    }

    @Test
    fun `a running encoded stream maps the measured encodedStream block`() {
        val response = StatusSnapshotBuilder.build(
            streaming = streaming(active = true),
            thermal = thermal(),
            battery = battery(),
            watchdog = watchdog(),
            adaptive = adaptive(enabled = true),
            network = network(),
            encodedStream = StatusSnapshotBuilder.EncodedStreamInputs(
                running = true,
                measuredBitrateKbps = 1890,
                fps = 23.5,
                targetBitrateKbps = 2000,
                codec = "h264",
                width = 1280,
                height = 720,
            ),
        )

        val encoded = response.encodedStream
        assertNotNull(encoded)
        // Presence IS the running fact: the input gate emitted the block, the
        // wire block itself carries no redundant running flag.
        assertEquals(1890, encoded!!.measuredBitrateKbps)
        assertEquals(23.5, encoded.fps, 0.0)
        assertEquals(2000, encoded.targetBitrateKbps)
        assertEquals("h264", encoded.codec)
        assertEquals(1280, encoded.width)
        assertEquals(720, encoded.height)
    }

    @Test
    fun `an idle encoded stream maps encodedStream null`() {
        // Default inputs (encoder not running) — the block is absent on the
        // wire, the same null-when-idle shape adaptiveBitrate has disabled.
        val default = StatusSnapshotBuilder.build(
            streaming = streaming(active = true),
            thermal = thermal(),
            battery = battery(),
            watchdog = watchdog(),
            adaptive = adaptive(enabled = true),
            network = network(),
        )
        assertNull(default.encodedStream)

        val stopped = StatusSnapshotBuilder.build(
            streaming = streaming(active = true),
            thermal = thermal(),
            battery = battery(),
            watchdog = watchdog(),
            adaptive = adaptive(enabled = true),
            network = network(),
            encodedStream = StatusSnapshotBuilder.EncodedStreamInputs(
                running = false,
                measuredBitrateKbps = 0,
                fps = 0.0,
                targetBitrateKbps = 2000,
                codec = "h264",
                width = 1280,
                height = 720,
            ),
        )
        assertNull(stopped.encodedStream)
    }

    // ── the WHEP lane's measured block (issue #25): its own lane, independent of encodedStream ──

    private fun whepStream(
        codec: String? = "vp8",
        width: Int? = 600,
        height: Int? = 800,
    ) = StatusSnapshotBuilder.WhepStreamInputs(
        measuredBitrateKbps = 1700,
        fps = 24.0,
        codec = codec,
        width = width,
        height = height,
    )

    @Test
    fun `a measured WHEP stream maps the whepStream block`() {
        val response = StatusSnapshotBuilder.build(
            streaming = streaming(active = true),
            thermal = thermal(),
            battery = battery(),
            watchdog = watchdog(),
            adaptive = adaptive(enabled = true),
            network = network(),
            whepStream = whepStream(),
        )

        val whep = response.whepStream
        assertNotNull(whep)
        assertEquals(1700, whep!!.measuredBitrateKbps)
        assertEquals(24.0, whep.fps, 0.0)
        assertEquals("vp8", whep.codec)
        assertEquals(600, whep.width)
        assertEquals(800, whep.height)
    }

    @Test
    fun `no WHEP measurement maps whepStream null`() {
        // Default inputs (no viewer session has reported): the block is
        // absent, the same null-when-idle shape encodedStream has.
        val default = StatusSnapshotBuilder.build(
            streaming = streaming(active = true),
            thermal = thermal(),
            battery = battery(),
            watchdog = watchdog(),
            adaptive = adaptive(enabled = true),
            network = network(),
        )
        assertNull(default.whepStream)
    }

    @Test
    fun `a WHEP block with unknown codec and size keeps those members null`() {
        // libwebrtc omits the geometry until frames were encoded: the block
        // still carries the rates, and the nullable members stay null (the
        // wire omits them — DtoContractFixtureTest pins that half).
        val response = StatusSnapshotBuilder.build(
            streaming = streaming(active = true),
            thermal = thermal(),
            battery = battery(),
            watchdog = watchdog(),
            adaptive = adaptive(enabled = true),
            network = network(),
            whepStream = whepStream(codec = null, width = null, height = null),
        )

        val whep = response.whepStream!!
        assertEquals(1700, whep.measuredBitrateKbps)
        assertNull(whep.codec)
        assertNull(whep.width)
        assertNull(whep.height)
    }

    @Test
    fun `neither measured lane gates the other`() {
        // WHEP never crosses the shared encoder: a WHEP preview alone must
        // publish its block while encodedStream is absent, and an encoded
        // stream beside WHEP viewers publishes both.
        val whepOnly = StatusSnapshotBuilder.build(
            streaming = streaming(active = true),
            thermal = thermal(),
            battery = battery(),
            watchdog = watchdog(),
            adaptive = adaptive(enabled = true),
            network = network(),
            whepStream = whepStream(),
        )
        assertNull(whepOnly.encodedStream)
        assertNotNull(whepOnly.whepStream)

        val both = StatusSnapshotBuilder.build(
            streaming = streaming(active = true),
            thermal = thermal(),
            battery = battery(),
            watchdog = watchdog(),
            adaptive = adaptive(enabled = true),
            network = network(),
            encodedStream = StatusSnapshotBuilder.EncodedStreamInputs(
                running = true,
                measuredBitrateKbps = 1890,
                fps = 23.5,
                targetBitrateKbps = 2000,
                codec = "h264",
                width = 1280,
                height = 720,
            ),
            whepStream = whepStream(),
        )
        assertNotNull(both.encodedStream)
        assertNotNull(both.whepStream)
    }

    @Test
    fun `blocked-by-lock defaults false and passes through when supplied`() {
        val default = StatusSnapshotBuilder.build(
            streaming = streaming(active = true),
            thermal = thermal(),
            battery = battery(),
            watchdog = watchdog(),
            adaptive = adaptive(enabled = true),
            network = network(),
        )
        assertEquals(false, default.cameraBlockedByLock)

        val blocked = StatusSnapshotBuilder.build(
            streaming = streaming(active = true),
            thermal = thermal(),
            battery = battery(),
            watchdog = watchdog(),
            adaptive = adaptive(enabled = true),
            network = network(),
            cameraBlockedByLock = true,
        )
        assertEquals(true, blocked.cameraBlockedByLock)
    }

    @Test
    fun `a supplied phase folds the live bit and the wire strings stay untouched`() {
        // Reconnecting (Error + live) and Refused (Error + stopped) both ride
        // the wire's plain "error" string; the phase only re-derives the live
        // bit — identically to the explicit input, by construction.
        val reconnecting = StatusSnapshotBuilder.build(
            streaming = streaming().copy(
                rtmpEnabled = true,
                rtmpActive = true,
                rtmpStatus = "error",
                rtmpError = "connect rejected",
                rtmpPhase = PushPhase.Reconnecting,
            ),
            thermal = thermal(),
            battery = battery(),
            watchdog = watchdog(),
            adaptive = adaptive(),
            network = network(),
        )
        assertEquals(true, reconnecting.streaming.rtmpActive)
        assertEquals("error", reconnecting.streaming.rtmpStatus)
        assertEquals("connect rejected", reconnecting.streaming.rtmpError)

        val refused = StatusSnapshotBuilder.build(
            streaming = streaming().copy(
                rtmpEnabled = true,
                rtmpActive = false,
                rtmpStatus = "error",
                rtmpError = "invalid RTMP URL",
                rtmpPhase = PushPhase.Refused,
            ),
            thermal = thermal(),
            battery = battery(),
            watchdog = watchdog(),
            adaptive = adaptive(),
            network = network(),
        )
        assertEquals(false, refused.streaming.rtmpActive)
        assertEquals("error", refused.streaming.rtmpStatus)
        assertEquals("invalid RTMP URL", refused.streaming.rtmpError)

        // Connected and Connecting fold live; Idle folds stopped.
        assertEquals(
            true,
            StatusSnapshotBuilder.build(
                streaming = streaming().copy(rtmpPhase = PushPhase.Connected),
                thermal = thermal(),
                battery = battery(),
                watchdog = watchdog(),
                adaptive = adaptive(),
                network = network(),
            ).streaming.rtmpActive,
        )
        assertEquals(
            false,
            StatusSnapshotBuilder.build(
                streaming = streaming().copy(rtmpPhase = PushPhase.Idle),
                thermal = thermal(),
                battery = battery(),
                watchdog = watchdog(),
                adaptive = adaptive(),
                network = network(),
            ).streaming.rtmpActive,
        )
    }

    @Test
    fun `rawCaptureSupported maps from camera inputs and defaults to false`() {
        val unsupported = StatusSnapshotBuilder.build(
            streaming = streaming(),
            thermal = thermal(),
            battery = battery(),
            watchdog = watchdog(),
            adaptive = adaptive(),
            network = network(),
        )
        assertFalse(unsupported.rawCaptureSupported)

        val supported = StatusSnapshotBuilder.build(
            streaming = streaming(),
            thermal = thermal(),
            battery = battery(),
            camera = StatusSnapshotBuilder.CameraInputs(
                torchOn = false,
                zoomRatio = 1.0,
                lensId = "0",
                lensLabel = "Main",
                zoomMin = 1.0,
                zoomMax = 8.0,
                exposureCompensationMin = -12,
                exposureCompensationMax = 12,
                isoMin = 100,
                isoMax = 3200,
                rawCaptureSupported = true,
            ),
            watchdog = watchdog(),
            adaptive = adaptive(),
            network = network(),
        )
        assertTrue(supported.rawCaptureSupported)
    }
}
