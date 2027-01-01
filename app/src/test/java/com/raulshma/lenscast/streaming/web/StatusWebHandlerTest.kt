package com.raulshma.lenscast.streaming.web

import androidx.camera.core.CameraSelector
import com.raulshma.lenscast.camera.CameraService
import com.raulshma.lenscast.camera.LightSensorMonitor
import com.raulshma.lenscast.camera.model.CameraLensInfo
import com.raulshma.lenscast.camera.model.CameraSettings
import com.raulshma.lenscast.camera.model.CameraState
import com.raulshma.lenscast.camera.model.LensLabelKind
import com.raulshma.lenscast.core.AppJson
import com.raulshma.lenscast.core.NetworkQualityMonitor
import com.raulshma.lenscast.core.PowerManager
import com.raulshma.lenscast.core.SirenPlayer
import com.raulshma.lenscast.core.StreamWatchdog
import com.raulshma.lenscast.core.ThermalMonitor
import com.raulshma.lenscast.core.ThermalState
import com.raulshma.lenscast.core.WatchdogPolicy
import com.raulshma.lenscast.data.SettingsDataStore
import com.raulshma.lenscast.streaming.AdaptiveBitrateController
import com.raulshma.lenscast.streaming.EncodedStreamHub
import com.raulshma.lenscast.streaming.PushPhase
import com.raulshma.lenscast.streaming.StreamingManager
import com.raulshma.lenscast.streaming.model.StatusResponseDto
import com.raulshma.lenscast.streaming.rtmp.RtmpStatus
import com.raulshma.lenscast.streaming.srt.SrtStats
import com.raulshma.lenscast.streaming.srt.SrtStatus
import com.raulshma.lenscast.streaming.whep.WhepStreamStats
import com.raulshma.lenscast.streaming.whip.WhipStatus
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/**
 * The manager→inputs assembly inside [StatusWebHandler.get]: the builder's
 * Inputs→DTO mapping is pinned by StatusSnapshotBuilderTest, but which
 * manager flow/function feeds each input was unexecuted — a lane swap
 * (rtmp fields fed from the whip getters, whepClients from clientCount,
 * the RTMP phase from SRT) compiled silently. These tests drive the real
 * handler over relaxed mocks stubbed with heterogeneous values — every
 * lane carries a distinct enabled/active/status/error/phase combination,
 * and every count/bandwidth/quality is distinct from its neighbours — and
 * assert the decoded wire DTO field by field. The second test inverts the
 * lane combinations (and zeroes the SRT RTT) so swaps masked by a coinciding
 * value in the first combination are caught by the second.
 *
 * Two coincidences are deliberately broken in both tests. (1) Phase vs the
 * explicit active bit: the builder folds a push lane's live bit from its
 * phase when one is supplied (`phase.liveOutput()` — false only for Idle/
 * Refused), so each RTMP/WHIP/SRT fixture sets the explicit active bit
 * OPPOSITE to `phase.liveOutput()` and asserts the phase-derived output:
 * dropping the handler's phase wiring (rtmpPhase/whipPhase/srtPhase) would
 * keep the explicit bit and fail on every lane. In production the phase
 * derives from the same status × active pair, so the disagreeing input is
 * a synthetic precedence pin, not a lifecycle-valid combination. (2)
 * Torch/siren: the first test stubs torch on / siren off, the second
 * inverts them, and each is asserted distinctly in both tests.
 */
class StatusWebHandlerTest {

    private val streaming = mockk<StreamingManager>(relaxed = true)
    private val thermal = mockk<ThermalMonitor>(relaxed = true)
    private val power = mockk<PowerManager>(relaxed = true)
    private val camera = mockk<CameraService>(relaxed = true)
    private val watchdog = mockk<StreamWatchdog>(relaxed = true)
    private val settings = mockk<SettingsDataStore>(relaxed = true)
    private val light = mockk<LightSensorMonitor>(relaxed = true)
    private val siren = mockk<SirenPlayer>(relaxed = true)
    private val served = AtomicInteger(0)

    private fun handler() = StatusWebHandler(
        streamingManager = streaming,
        thermalMonitor = thermal,
        powerManager = power,
        cameraService = camera,
        streamWatchdog = watchdog,
        settingsDataStore = settings,
        lightSensorMonitor = light,
        onStatusServed = { served.incrementAndGet() },
    )

    /**
     * Everything except the four transport lanes (stubbed per test).
     * [torchOn]/[sirenRunning] default to the first test's combination
     * (torch on, siren off); the second test inverts both.
     */
    private fun stubNonLaneDefaults(torchOn: Boolean = true, sirenRunning: Boolean = false) {
        every { streaming.adaptiveBitrateState } returns MutableStateFlow(
            AdaptiveBitrateController.AdaptiveState(
                enabled = true,
                qualityLevel = NetworkQualityMonitor.NetworkQualityLevel.FAIR,
                currentQuality = 61,
                targetQuality = 83,
                currentFps = 19,
                targetFps = 29,
                estimatedBandwidthKbps = 4100,
                minClientThroughputKbps = 1400,
                activeClients = 5,
                adjustmentCount = 9,
            ),
        )
        every { streaming.getNetworkStatsSnapshot() } returns NetworkQualityMonitor.NetworkStatsSnapshot(
            activeClients = 2,
            estimatedBandwidthKbps = 5200,
            totalBytesSent = 123456L,
            minThroughputKbps = 900,
            avgThroughputKbps = 2600,
            worstLatencyMs = 37L,
            qualityLevel = NetworkQualityMonitor.NetworkQualityLevel.POOR,
            clientDetails = mapOf(
                "client-h1" to NetworkQualityMonitor.ClientStatsSnapshot(
                    framesSent = 111L,
                    bytesSent = 2222L,
                    avgThroughputKbps = 1750,
                    lastFrameSizeBytes = 33,
                    lastSendDurationMs = 14L,
                ),
            ),
            avgFrameSizeBytes = 18,
        )
        every { streaming.getFramesPerSecond("client-h1") } returns 17.5
        every { streaming.isLiveStreaming() } returns true
        every { streaming.streamUrl } returns MutableStateFlow("http://handler-phone:8080/stream-main")
        every { streaming.isWebStreamActive() } returns true
        every { streaming.clientCount } returns MutableStateFlow(7)
        every { streaming.isAudioStreaming } returns MutableStateFlow(false)
        every { streaming.audioStreamUrl } returns MutableStateFlow("http://handler-phone:8080/audio-main")
        every { streaming.currentVideoBitrate() } returns 1_750_000
        every { streaming.encodedStreamStatus() } returns EncodedStreamHub.EncodedStreamStatus(
            running = true,
            measuredBitrateKbps = 1650,
            fps = 27.5,
            targetBitrateKbps = 1750,
            codec = "h264",
            width = 1920,
            height = 1080,
        )
        // GOOD: the encoded drain ladder's rung, distinct from the adaptive
        // state's FAIR and the MJPEG ladder's POOR (issue #41).
        every { streaming.encodedQualityLevel() } returns NetworkQualityMonitor.NetworkQualityLevel.GOOD
        every { streaming.whepStreamStatus() } returns WhepStreamStats.Snapshot(
            measuredBitrateKbps = 850,
            fps = 14.5,
            codec = "vp8",
            width = 640,
            height = 360,
            // The viewers' receivers' report: a round trip past every rung but
            // the last, 6.5% of the packets lost (issue #41).
            roundTripTimeMs = 812.5,
            packetLossPercent = 6.5,
            qualityLevel = NetworkQualityMonitor.NetworkQualityLevel.CRITICAL,
        )
        every { streaming.sirenController() } returns siren
        every { siren.isRunning() } returns sirenRunning
        every { streaming.isCameraBlockedByLock() } returns false

        every { thermal.thermalState } returns MutableStateFlow(ThermalState.SEVERE)

        every { power.batteryLevel } returns MutableStateFlow<Int?>(64)
        every { power.isChargingNow() } returns false
        every { power.isPowerSaveMode } returns MutableStateFlow(true)

        every { camera.streamBinding } returns CameraService.StreamBinding(30, "1920x1080")
        every { camera.cameraState } returns MutableStateFlow<CameraState>(
            CameraState.Error("handler camera boom"),
        )
        every { camera.availableLenses } returns MutableStateFlow(
            listOf(
                CameraLensInfo(
                    id = "0",
                    labelKind = LensLabelKind.WIDE,
                    lensFacing = CameraSelector.LENS_FACING_BACK,
                    focalLength = 4.5f,
                    cameraSelector = CameraSelector.DEFAULT_BACK_CAMERA,
                ),
                CameraLensInfo(
                    id = "2",
                    labelKind = LensLabelKind.ZOOM,
                    lensFacing = CameraSelector.LENS_FACING_BACK,
                    focalLength = 12.0f,
                    cameraSelector = CameraSelector.DEFAULT_BACK_CAMERA,
                    zoomRatio = 3.0f,
                ),
            ),
        )
        every { camera.selectedLensIndex } returns MutableStateFlow(1)
        every { camera.availableZoomRange } returns MutableStateFlow(0.5f..12.5f)
        every { camera.availableExposureRange } returns MutableStateFlow(-9..15)
        every { camera.availableIsoRange } returns MutableStateFlow(50..6400)
        every { camera.isTorchOn() } returns torchOn
        every { camera.liveZoomRatio() } returns 2.75f
        every { camera.isRawCaptureSupported } returns MutableStateFlow(true)

        every { watchdog.state } returns MutableStateFlow(
            StreamWatchdog.WatchdogState(
                enabled = false,
                status = WatchdogPolicy.WatchdogStatus.FAILED,
                consecutiveFailures = 4,
                totalRecoveries = 6,
                lastRecoveryTimestamp = 987654321L,
                lastFailureReason = "watchdog handler boom",
            ),
        )

        every { settings.webStreamingEnabled } returns MutableStateFlow(false)
        // Distinct from the live zoom (2.75f): the live reading must win.
        every { settings.settings } returns MutableStateFlow(CameraSettings(zoomRatio = 9.5f))

        every { light.illuminanceLux } returns MutableStateFlow<Int?>(271)
        every { light.sensorAvailable } returns true
    }

    // ── per-lane fixtures ──
    // Defaults are the first test's combination. Each push lane's explicit
    // `active` deliberately disagrees with `phase.liveOutput()` (see the
    // class doc): RTMP explicit-off/Reconnecting and SRT explicit-off/
    // Connected fold live, WHIP explicit-on/Refused folds stopped.

    private data class RtspLane(
        val enabled: Boolean = true,
        val active: Boolean = true,
        val url: String = "rtsp://handler-phone:8554/live",
    )

    private data class RtmpLane(
        val enabled: Boolean = true,
        val active: Boolean = false,
        val status: RtmpStatus = RtmpStatus.Error("rtmp handler boom"),
        val phase: PushPhase = PushPhase.Reconnecting,
    )

    private data class WhipLane(
        val enabled: Boolean = false,
        val active: Boolean = true,
        val status: WhipStatus = WhipStatus.Connected,
        val phase: PushPhase = PushPhase.Refused,
    )

    private data class SrtLane(
        val enabled: Boolean = true,
        val active: Boolean = false,
        val status: SrtStatus = SrtStatus.Error("srt handler boom"),
        val phase: PushPhase = PushPhase.Connected,
        val rttMs: Double = 42.0,
    )

    /** Every transport lane bundled; the default instance is the first test's combination. */
    private data class LaneFixture(
        val rtsp: RtspLane = RtspLane(),
        val rtmp: RtmpLane = RtmpLane(),
        val whip: WhipLane = WhipLane(),
        val srt: SrtLane = SrtLane(),
        val whepClients: Int = 3,
    )

    private fun stubLanes(fixture: LaneFixture = LaneFixture()) {
        every { streaming.isRtspEnabled } returns MutableStateFlow(fixture.rtsp.enabled)
        every { streaming.isRtspRunning } returns MutableStateFlow(fixture.rtsp.active)
        every { streaming.rtspUrl } returns MutableStateFlow(fixture.rtsp.url)
        every { streaming.rtspServerError } returns MutableStateFlow(null)
        every { streaming.subStreamState() } returns "ready"
        every { streaming.isRtmpEnabled } returns MutableStateFlow(fixture.rtmp.enabled)
        every { streaming.isRtmpActive() } returns fixture.rtmp.active
        every { streaming.rtmpStatus } returns MutableStateFlow(fixture.rtmp.status)
        every { streaming.rtmpPhase() } returns fixture.rtmp.phase
        every { streaming.isWhipEnabled } returns MutableStateFlow(fixture.whip.enabled)
        every { streaming.isWhipActive() } returns fixture.whip.active
        every { streaming.whipStatus } returns MutableStateFlow(fixture.whip.status)
        every { streaming.whipPhase() } returns fixture.whip.phase
        every { streaming.isSrtEnabled } returns MutableStateFlow(fixture.srt.enabled)
        every { streaming.isSrtActive() } returns fixture.srt.active
        every { streaming.srtStatus } returns MutableStateFlow(fixture.srt.status)
        every { streaming.srtPhase() } returns fixture.srt.phase
        every { streaming.srtStats() } returns SrtStats(rttMs = fixture.srt.rttMs)
        every { streaming.whepClientCount() } returns fixture.whepClients
    }

    private fun decoded(): StatusResponseDto =
        AppJson.moshi.adapter(StatusResponseDto::class.java).fromJson(runBlocking { handler().get() })!!

    @Test
    fun `get assembles every lane and pass-through from its own manager source`() {
        stubNonLaneDefaults()
        // The default LaneFixture: see the fixture comment for the
        // phase-vs-explicit-active combinations it carries.
        stubLanes()

        val response = decoded()

        assertEquals(1, served.get())

        // ── streaming top level ──
        val streamingDto = response.streaming
        assertEquals(true, streamingDto.isActive)
        assertEquals("http://handler-phone:8080/stream-main", streamingDto.url)
        assertEquals(false, streamingDto.webStreamingEnabled)
        assertEquals(true, streamingDto.webStreamingActive)
        assertEquals(7, streamingDto.clientCount)
        assertEquals(false, streamingDto.audioEnabled)
        assertEquals("http://handler-phone:8080/audio-main", streamingDto.audioUrl)

        // ── lanes: rtsp on+live / rtmp on+error / whip off+connected /
        //    srt on+error, each with its own error text. The push lanes'
        //    live bits are the PHASE-derived folds, not the explicit inputs
        //    (fixtures set them in opposition — see the class doc): RTMP
        //    explicit-off + Reconnecting reads live, WHIP explicit-on +
        //    Refused reads stopped, SRT explicit-off + Connected reads live.
        assertEquals(true, streamingDto.rtspEnabled)
        assertEquals(true, streamingDto.rtspStreamingActive)
        assertEquals("rtsp://handler-phone:8554/live", streamingDto.rtspUrl)
        assertEquals("ready", streamingDto.rtspSubState)
        assertEquals(true, streamingDto.rtmpEnabled)
        assertEquals(true, streamingDto.rtmpActive)
        assertEquals("error", streamingDto.rtmpStatus)
        assertEquals("rtmp handler boom", streamingDto.rtmpError)
        assertEquals(false, streamingDto.whipEnabled)
        assertEquals(false, streamingDto.whipActive)
        assertEquals("connected", streamingDto.whipStatus)
        assertNull(streamingDto.whipError)
        assertEquals(true, streamingDto.srtEnabled)
        assertEquals(true, streamingDto.srtActive)
        assertEquals("error", streamingDto.srtStatus)
        assertEquals("srt handler boom", streamingDto.srtError)
        assertEquals(42, streamingDto.srtRttMs)
        assertEquals(3, streamingDto.whepClients)

        // ── thermal / camera / battery ──
        assertEquals(30, response.sessionMaxFps)
        assertEquals("1920x1080", response.analysisSize)
        assertEquals("SEVERE", response.thermal)
        assertEquals("Error(message=handler camera boom)", response.camera)
        assertEquals(64, response.battery.level)
        assertEquals(false, response.battery.isCharging)
        assertEquals(true, response.battery.isPowerSaveMode)

        // ── camera-control pass-throughs ──
        // Torch on / siren off here; the second test inverts both, so a
        // torch↔siren source swap cannot pass on coinciding trues.
        assertEquals(true, response.torchOn)
        assertEquals(false, response.sirenActive)
        assertEquals(false, response.cameraBlockedByLock)
        assertEquals(2.75, response.zoomRatio, 0.0)
        assertEquals("2", response.lensId)
        assertEquals("3x", response.lensLabel)
        val zoomRange = response.zoomRange
        assertNotNull(zoomRange)
        assertEquals(0.5, zoomRange!!.min, 0.0)
        assertEquals(12.5, zoomRange.max, 0.0)
        val exposureRange = response.exposureCompensationRange
        assertNotNull(exposureRange)
        assertEquals(-9.0, exposureRange!!.min, 0.0)
        assertEquals(15.0, exposureRange.max, 0.0)
        val isoRange = response.isoRange
        assertNotNull(isoRange)
        assertEquals(50.0, isoRange!!.min, 0.0)
        assertEquals(6400.0, isoRange.max, 0.0)
        assertTrue(response.rawCaptureSupported == true)
        assertEquals(271, response.illuminanceLux)
        assertTrue(response.lightSensorAvailable == true)

        // ── watchdog ──
        val wd = response.watchdog
        assertNotNull(wd)
        assertEquals(false, wd!!.enabled)
        assertEquals("FAILED", wd.status)
        assertEquals(4, wd.consecutiveFailures)
        assertEquals(6, wd.totalRecoveries)
        assertEquals(987654321L, wd.lastRecoveryTimestamp)
        assertEquals("watchdog handler boom", wd.lastFailureReason)

        // ── adaptive (FAIR/4100) vs network (POOR/5200): crossed sources read wrong ──
        val adaptiveDto = response.adaptiveBitrate
        assertNotNull(adaptiveDto)
        assertEquals(true, adaptiveDto!!.enabled)
        assertEquals("FAIR", adaptiveDto.qualityLevel)
        assertEquals(61, adaptiveDto.currentQuality)
        assertEquals(83, adaptiveDto.targetQuality)
        assertEquals(19, adaptiveDto.currentFps)
        assertEquals(29, adaptiveDto.targetFps)
        assertEquals(4100, adaptiveDto.estimatedBandwidthKbps)
        assertEquals(1400, adaptiveDto.minClientThroughputKbps)
        assertEquals(5, adaptiveDto.activeClients)
        assertEquals(9, adaptiveDto.adjustmentCount)

        val quality = response.connectionQuality
        assertNotNull(quality)
        assertEquals("POOR", quality!!.qualityLevel)
        assertEquals(5200, quality.estimatedBandwidthKbps)
        assertEquals(2600, quality.avgThroughputKbps)
        assertEquals(900, quality.minThroughputKbps)
        assertEquals(37L, quality.worstLatencyMs)
        assertEquals(18, quality.avgFrameSizeBytes)
        assertEquals(123456L, quality.totalBytesSent)
        assertEquals(2, quality.activeClients)
        assertEquals(17.5, quality.framesPerSecond, 0.0)
        assertEquals(1, quality.clientDetails.size)
        val client = quality.clientDetails.getValue("client-h1")
        assertEquals(111L, client.framesSent)
        assertEquals(2222L, client.bytesSent)
        assertEquals(1750, client.avgThroughputKbps)
        assertEquals(33, client.lastFrameSizeBytes)
        assertEquals(14L, client.lastSendDurationMs)

        // ── encoded lanes ──
        assertEquals(1_750_000, response.encodedVideoBitrate)
        val encoded = response.encodedStream
        assertNotNull(encoded)
        assertEquals(1650, encoded!!.measuredBitrateKbps)
        assertEquals(27.5, encoded.fps, 0.0)
        assertEquals(1750, encoded.targetBitrateKbps)
        assertEquals("h264", encoded.codec)
        assertEquals(1920, encoded.width)
        assertEquals(1080, encoded.height)
        // The lane's own rung on the quality ladder (issue #41) — read off
        // the encoded drain ladder, not the adaptive state's FAIR nor the
        // MJPEG ladder's POOR.
        assertEquals("GOOD", encoded.qualityLevel)
        val whep = response.whepStream
        assertNotNull(whep)
        assertEquals(850, whep!!.measuredBitrateKbps)
        assertEquals(14.5, whep.fps, 0.0)
        assertEquals("vp8", whep.codec)
        assertEquals(640, whep.width)
        assertEquals(360, whep.height)
        // What the viewers' receivers reported back (issue #41).
        assertEquals(812.5, whep.roundTripTimeMs!!, 0.0)
        assertEquals(6.5, whep.packetLossPercent!!, 0.0)
        assertEquals("CRITICAL", whep.qualityLevel)
    }

    @Test
    fun `an inverted lane combination assembles from the same distinct sources`() {
        // Inverted torch/siren vs the first test (off/on).
        stubNonLaneDefaults(torchOn = false, sirenRunning = true)
        stubLanes(
            LaneFixture(
                rtsp = RtspLane(enabled = false, active = false, url = "rtsp://handler-phone:8554/idle"),
                // Explicit-on + Idle folds stopped; explicit-off + Connected
                // folds live; explicit-on + Refused folds stopped — the
                // phase-derived outputs asserted below, in opposition to
                // every explicit bit (see the class doc).
                rtmp = RtmpLane(
                    enabled = false,
                    active = true,
                    status = RtmpStatus.Connected,
                    phase = PushPhase.Idle,
                ),
                whip = WhipLane(
                    enabled = true,
                    active = false,
                    status = WhipStatus.Error("whip handler boom"),
                    phase = PushPhase.Connected,
                ),
                srt = SrtLane(
                    enabled = false,
                    active = true,
                    status = SrtStatus.Idle,
                    phase = PushPhase.Refused,
                    rttMs = 0.0,
                ),
                whepClients = 1,
            ),
        )

        val response = decoded()
        val streamingDto = response.streaming

        assertEquals(false, streamingDto.rtspEnabled)
        assertEquals(false, streamingDto.rtspStreamingActive)
        assertEquals("rtsp://handler-phone:8554/idle", streamingDto.rtspUrl)
        assertEquals(false, streamingDto.rtmpEnabled)
        // Phase-derived (Idle), opposite the explicit active=true input.
        assertEquals(false, streamingDto.rtmpActive)
        assertEquals("connected", streamingDto.rtmpStatus)
        assertNull(streamingDto.rtmpError)
        assertEquals(true, streamingDto.whipEnabled)
        // Phase-derived (Connected), opposite the explicit active=false input.
        assertEquals(true, streamingDto.whipActive)
        assertEquals("error", streamingDto.whipStatus)
        assertEquals("whip handler boom", streamingDto.whipError)
        assertEquals(false, streamingDto.srtEnabled)
        // Phase-derived (Refused), opposite the explicit active=true input.
        assertEquals(false, streamingDto.srtActive)
        assertEquals("idle", streamingDto.srtStatus)
        assertNull(streamingDto.srtError)
        // A zero RTT is "not connected" — the handler folds it to null.
        assertNull(streamingDto.srtRttMs)
        assertEquals(1, streamingDto.whepClients)

        // Inverted vs the first test: torch off / siren on, each distinct.
        assertEquals(false, response.torchOn)
        assertEquals(true, response.sirenActive)
    }
}
