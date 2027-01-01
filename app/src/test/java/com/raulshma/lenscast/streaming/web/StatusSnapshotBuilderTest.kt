package com.raulshma.lenscast.streaming.web

import com.raulshma.lenscast.streaming.PushPhase
import com.raulshma.lenscast.streaming.model.StatusResponseDto
import com.raulshma.lenscast.streaming.web.StatusSnapshotBuilder.AdaptiveInputs
import com.raulshma.lenscast.streaming.web.StatusSnapshotBuilder.BatteryInputs
import com.raulshma.lenscast.streaming.web.StatusSnapshotBuilder.CameraInputs
import com.raulshma.lenscast.streaming.web.StatusSnapshotBuilder.ClientDetailInputs
import com.raulshma.lenscast.streaming.web.StatusSnapshotBuilder.EncodedVideoInputs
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

    // Every numeric (and level) value below is distinct — within each block
    // and across the adaptive/connection blocks — so a swapped source field
    // (current↔target, estimated↔min-client, avg↔min throughput,
    // lastFrameSize↔lastSendDuration, adaptive↔network estimates/levels)
    // reads as a wrong value instead of coinciding with the right one.
    private fun adaptive(enabled: Boolean = true) = AdaptiveInputs(
        enabled = enabled,
        qualityLevelName = "GOOD",
        currentQuality = 55,
        targetQuality = 83,
        currentFps = 19,
        targetFps = 29,
        estimatedBandwidthKbps = 3400,
        minClientThroughputKbps = 1400,
        activeClients = 4,
        adjustmentCount = 3,
    )

    private fun network(
        activeClients: Int = 2,
        firstClientFps: Double = 23.5,
        clientDetails: Map<String, ClientDetailInputs> = mapOf(
            "client-a" to ClientDetailInputs(
                framesSent = 111,
                bytesSent = 2222,
                avgThroughputKbps = 1750,
                lastFrameSizeBytes = 33,
                lastSendDurationMs = 14,
            ),
            "client-b" to ClientDetailInputs(
                framesSent = 62,
                bytesSent = 1350,
                avgThroughputKbps = 1250,
                lastFrameSizeBytes = 21,
                lastSendDurationMs = 9,
            ),
        ),
    ) = NetworkInputs(
        qualityLevelName = "FAIR",
        estimatedBandwidthKbps = 5200,
        avgThroughputKbps = 2600,
        minThroughputKbps = 900,
        worstLatencyMs = 37,
        avgFrameSizeBytes = 18,
        totalBytesSent = 123456,
        activeClients = activeClients,
        firstClientFps = firstClientFps,
        clientDetails = clientDetails,
    )

    /**
     * The shared adaptive/connection assertions for the [adaptive]/[network]
     * fixtures: both blocks field by field, every fixture value distinct
     * (see the fixture comment above), so a swapped source cannot coincide.
     */
    private fun assertAdaptiveAndConnection(dto: StatusResponseDto) {
        val adaptiveDto = dto.adaptiveBitrate
        assertNotNull(adaptiveDto)
        assertEquals(true, adaptiveDto!!.enabled)
        assertEquals("GOOD", adaptiveDto.qualityLevel)
        assertEquals(55, adaptiveDto.currentQuality)
        assertEquals(83, adaptiveDto.targetQuality)
        assertEquals(19, adaptiveDto.currentFps)
        assertEquals(29, adaptiveDto.targetFps)
        assertEquals(3400, adaptiveDto.estimatedBandwidthKbps)
        assertEquals(1400, adaptiveDto.minClientThroughputKbps)
        assertEquals(4, adaptiveDto.activeClients)
        assertEquals(3, adaptiveDto.adjustmentCount)

        val quality = dto.connectionQuality
        assertNotNull(quality)
        assertEquals("FAIR", quality!!.qualityLevel)
        assertEquals(5200, quality.estimatedBandwidthKbps)
        assertEquals(2600, quality.avgThroughputKbps)
        assertEquals(900, quality.minThroughputKbps)
        assertEquals(37L, quality.worstLatencyMs)
        assertEquals(18, quality.avgFrameSizeBytes)
        assertEquals(123456L, quality.totalBytesSent)
        assertEquals(2, quality.activeClients)
        assertEquals(23.5, quality.framesPerSecond, 0.0)
        assertEquals(2, quality.clientDetails.size)
        val clientA = quality.clientDetails.getValue("client-a")
        assertEquals(111L, clientA.framesSent)
        assertEquals(2222L, clientA.bytesSent)
        assertEquals(1750, clientA.avgThroughputKbps)
        assertEquals(33, clientA.lastFrameSizeBytes)
        assertEquals(14L, clientA.lastSendDurationMs)
        val clientB = quality.clientDetails.getValue("client-b")
        assertEquals(62L, clientB.framesSent)
        assertEquals(1350L, clientB.bytesSent)
        assertEquals(1250, clientB.avgThroughputKbps)
        assertEquals(21, clientB.lastFrameSizeBytes)
        assertEquals(9L, clientB.lastSendDurationMs)
    }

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

        assertAdaptiveAndConnection(response)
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
        assertTrue(response.lightSensorAvailable == true)
    }

    @Test
    fun `gallery freshness pair passes through and defaults to zero`() {
        val response = StatusSnapshotBuilder.build(
            streaming = streaming(active = false),
            thermal = thermal(),
            battery = battery(),
            watchdog = watchdog(),
            adaptive = adaptive(enabled = false),
            network = network(),
            mediaCount = 19,
            latestMediaTimestamp = 1788826333333L,
        )
        assertEquals(19, response.mediaCount)
        assertEquals(1788826333333L, response.latestMediaTimestamp)

        // Unwired builders (older call sites, handler tests) answer zeros —
        // the gallery reads that as "no signal yet", never as new captures.
        val bare = StatusSnapshotBuilder.build(
            streaming = streaming(active = false),
            thermal = thermal(),
            battery = battery(),
            watchdog = watchdog(),
            adaptive = adaptive(enabled = false),
            network = network(),
        )
        assertEquals(0, bare.mediaCount)
        assertEquals(0L, bare.latestMediaTimestamp)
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
        assertTrue(zero.lightSensorAvailable == true)
        assertNull(unknown.illuminanceLux)
        assertEquals(false, unknown.lightSensorAvailable)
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
    fun `RTSP bind failures appear only for an enabled stopped listener`() {
        fun error(enabled: Boolean, running: Boolean) = StatusSnapshotBuilder.build(
            streaming = streaming().copy(
                rtspEnabled = enabled, rtspStreamingActive = running, rtspError = "bind failed",
            ),
            thermal = thermal(), battery = battery(), watchdog = watchdog(),
            adaptive = adaptive(enabled = true), network = network(),
        ).streaming.rtspError

        assertEquals("bind failed", error(true, false))
        assertNull(error(true, true))
        assertNull(error(false, false))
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
                qualityLevelName = "GOOD",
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
        // The lane's own rung on the quality ladder (issue #41) — always
        // present with the block, the dashboard shows it beside the rates.
        assertEquals("GOOD", encoded.qualityLevel)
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
                qualityLevelName = "GOOD",
            ),
        )
        assertNull(stopped.encodedStream)
    }

    // ── the WHEP lane's measured block (issue #25): its own lane, independent of encodedStream ──

    private fun whepStream(
        codec: String? = "vp8",
        width: Int? = 600,
        height: Int? = 800,
        roundTripTimeMs: Double? = 45.0,
        packetLossPercent: Double? = 0.4,
        qualityLevelName: String? = "EXCELLENT",
    ) = StatusSnapshotBuilder.WhepStreamInputs(
        measuredBitrateKbps = 1700,
        fps = 24.0,
        codec = codec,
        width = width,
        height = height,
        roundTripTimeMs = roundTripTimeMs,
        packetLossPercent = packetLossPercent,
        qualityLevelName = qualityLevelName,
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
        // What the viewer's receiver reported back (issue #41).
        assertEquals(45.0, whep.roundTripTimeMs!!, 0.0)
        assertEquals(0.4, whep.packetLossPercent!!, 0.0)
        assertEquals("EXCELLENT", whep.qualityLevel)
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
    fun `a WHEP block with no path facts reported yet keeps them null`() {
        // Until the viewer's receiver reports back there is no round trip, no
        // loss and so no verdict (issue #41): each stays null, and the wire
        // omits it — the dashboard shows a dash, never an assumed level.
        val response = StatusSnapshotBuilder.build(
            streaming = streaming(active = true),
            thermal = thermal(),
            battery = battery(),
            watchdog = watchdog(),
            adaptive = adaptive(enabled = true),
            network = network(),
            whepStream = whepStream(roundTripTimeMs = null, packetLossPercent = null, qualityLevelName = null),
        )

        val whep = response.whepStream!!
        assertNull(whep.roundTripTimeMs)
        assertNull(whep.packetLossPercent)
        assertNull(whep.qualityLevel)
        // The measured rates ride regardless.
        assertEquals(1700, whep.measuredBitrateKbps)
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
                qualityLevelName = "FAIR",
            ),
            whepStream = whepStream(),
        )
        assertNotNull(both.encodedStream)
        assertNotNull(both.whepStream)
        // Each lane carries its own rung: the encoded lane's (from the drain
        // ladder) is not the WHEP viewers' (from the path).
        assertEquals("FAIR", both.encodedStream!!.qualityLevel)
        assertEquals("EXCELLENT", both.whepStream!!.qualityLevel)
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
        assertEquals(false, unsupported.rawCaptureSupported)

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
        assertTrue(supported.rawCaptureSupported == true)
    }

    @Test
    fun `maximal inputs pass through every streaming and top-level status field`() {
        val response = StatusSnapshotBuilder.build(
            streaming = streaming(active = true).copy(
                clientCount = 5,
                // Audio off while the web lane is live, so the audio gate is
                // not indistinguishable from the other streaming booleans.
                audioEnabled = false,
                // Each transport lane carries a distinct enabled/active
                // combination (rtsp on+live, rtmp on+not-live, whip
                // off+idle, srt off+live) plus a distinct status/error, so
                // swapping any lane's pass-through with another lane's
                // reads as the wrong lane below — this maximal pin asserts
                // the builder's field mapping, not lifecycle validity.
                rtspEnabled = true,
                rtspStreamingActive = true,
                rtspUrl = "rtsp://phone:8554/stream",
                rtmpEnabled = true,
                rtmpActive = false,
                rtmpStatus = "error",
                rtmpError = "rtmp maximal error",
                whipEnabled = false,
                whipActive = false,
                whipStatus = "idle",
                whipError = "whip maximal error",
                srtEnabled = false,
                srtActive = true,
                srtStatus = "connected",
                srtError = "srt maximal error",
                srtRttMs = 42,
                whepClients = 3,
            ),
            thermal = thermal(),
            battery = battery(),
            camera = CameraInputs(
                torchOn = true,
                zoomRatio = 2.5,
                lensId = "2",
                lensLabel = "Telephoto maximal lens",
                zoomMin = 1.0,
                zoomMax = 8.0,
                exposureCompensationMin = -12,
                exposureCompensationMax = 12,
                isoMin = 100,
                isoMax = 3200,
                rawCaptureSupported = true,
            ),
            watchdog = watchdog(),
            adaptive = adaptive(enabled = true),
            network = network(),
            encodedVideo = EncodedVideoInputs(bitrateBps = 2_000_000),
            sirenActive = true,
            cameraBlockedByLock = true,
            illuminanceLux = 321,
            lightSensorAvailable = true,
        )

        // The streaming section, asserted field by field: every transport
        // lane carries a distinct enabled/active/status/error combination
        // (see the inputs above), so a swapped or dropped pass-through
        // reads as the wrong lane's value, not as a plausible default.
        val streamingDto = response.streaming
        assertEquals(true, streamingDto.isActive)
        assertEquals("http://phone:8080/stream", streamingDto.url)
        assertEquals(true, streamingDto.webStreamingEnabled)
        assertEquals(true, streamingDto.webStreamingActive)
        assertEquals(5, streamingDto.clientCount)
        assertEquals(false, streamingDto.audioEnabled)
        assertEquals("http://phone:8080/audio", streamingDto.audioUrl)
        assertEquals(true, streamingDto.rtspEnabled)
        assertEquals(true, streamingDto.rtspStreamingActive)
        assertEquals("rtsp://phone:8554/stream", streamingDto.rtspUrl)
        assertEquals(true, streamingDto.rtmpEnabled)
        assertEquals(false, streamingDto.rtmpActive)
        assertEquals("error", streamingDto.rtmpStatus)
        assertEquals("rtmp maximal error", streamingDto.rtmpError)
        assertEquals(false, streamingDto.whipEnabled)
        assertEquals(false, streamingDto.whipActive)
        assertEquals("idle", streamingDto.whipStatus)
        assertEquals("whip maximal error", streamingDto.whipError)
        assertEquals(false, streamingDto.srtEnabled)
        assertEquals(true, streamingDto.srtActive)
        assertEquals("connected", streamingDto.srtStatus)
        assertEquals("srt maximal error", streamingDto.srtError)
        assertEquals(42, streamingDto.srtRttMs)
        assertEquals(3, streamingDto.whepClients)

        // The camera/device pass-throughs above the streaming section.
        assertTrue(response.torchOn)
        assertTrue(response.sirenActive)
        assertEquals(true, response.cameraBlockedByLock)
        assertEquals(2.5, response.zoomRatio, 0.0)
        assertEquals("2", response.lensId)
        assertEquals("Telephoto maximal lens", response.lensLabel)
        val zoomRange = response.zoomRange
        assertNotNull(zoomRange)
        assertEquals(1.0, zoomRange!!.min, 0.0)
        assertEquals(8.0, zoomRange.max, 0.0)
        val exposureRange = response.exposureCompensationRange
        assertNotNull(exposureRange)
        assertEquals(-12.0, exposureRange!!.min, 0.0)
        assertEquals(12.0, exposureRange.max, 0.0)
        val isoRange = response.isoRange
        assertNotNull(isoRange)
        assertEquals(100.0, isoRange!!.min, 0.0)
        assertEquals(3200.0, isoRange.max, 0.0)
        assertEquals(2_000_000, response.encodedVideoBitrate)
        assertTrue(response.rawCaptureSupported == true)
        assertEquals(321, response.illuminanceLux)
        assertTrue(response.lightSensorAvailable == true)

        // The remaining top-level fields ride along unchanged.
        assertEquals("NORMAL", response.thermal)
        assertEquals("Ready", response.camera)
        assertEquals(80, response.battery.level)
        assertEquals(true, response.battery.isCharging)
        assertEquals(false, response.battery.isPowerSaveMode)
        assertNotNull(response.watchdog)
        assertEquals(true, response.watchdog!!.enabled)
        assertEquals("MONITORING", response.watchdog!!.status)
        assertEquals(1, response.watchdog!!.consecutiveFailures)
        assertEquals(2, response.watchdog!!.totalRecoveries)
        assertEquals(12345L, response.watchdog!!.lastRecoveryTimestamp)
        assertEquals("boom", response.watchdog!!.lastFailureReason)

        // The adaptive/connection sub-blocks ride along unchanged from the
        // shared fixtures (see assertAdaptiveAndConnection).
        assertAdaptiveAndConnection(response)

        assertNull(response.encodedStream)
        assertNull(response.whepStream)
    }
}
