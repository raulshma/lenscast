package com.raulshma.lenscast.streaming.model

import com.raulshma.lenscast.contracttest.fixtureFile
import com.raulshma.lenscast.contracttest.stringAnyMapAdapter
import com.raulshma.lenscast.contracttest.withoutNullObjectMembers
import com.raulshma.lenscast.core.AppJson
import com.raulshma.lenscast.automation.schedule.AutomationActionSpec
import com.raulshma.lenscast.automation.schedule.AutomationConditionSpec
import com.raulshma.lenscast.automation.schedule.AutomationIconVocabulary
import com.raulshma.lenscast.automation.schedule.AutomationRule
import com.raulshma.lenscast.automation.schedule.AutomationRuleJson
import com.raulshma.lenscast.automation.schedule.AutomationSchedulePolicy
import com.raulshma.lenscast.automation.schedule.AutomationTriggerKind
import com.raulshma.lenscast.automation.schedule.ConditionMode
import com.raulshma.lenscast.automation.schedule.MissedRunPolicy
import com.raulshma.lenscast.capture.model.DetectionEventDeepLink
import com.raulshma.lenscast.core.push.PushSubscriptionPolicy
import com.raulshma.lenscast.streaming.web.AutomationWebHandler
import com.raulshma.lenscast.streaming.web.AuthWebHandler
import com.raulshma.lenscast.streaming.web.OpenApiDtoSchemaMapper
import com.raulshma.lenscast.streaming.web.WebUiLayoutPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

/**
 * The Kotlin↔web DTO lockstep, tested at the seam. Each test serializes a
 * representative production DTO through the real [AppJson] adapters and
 * asserts it equals the checked-in fixture in web/contract/. The web client's
 * src/contract.test.ts asserts the same fixtures against its types.ts mirror
 * and API_DEFAULTS, so a DTO shape or default change that is not mirrored
 * through the fixtures fails on one side or the other.
 * See CONTEXT.md "Web API Handlers".
 *
 * The settings fixture is intentionally the DTO defaults instance (with the
 * nullable camera fields populated at their UI fallback values): that is what
 * makes a StreamDefaults / DTO default change fail here first, forcing the
 * fixture — and with it the web side — to move in lockstep. The one
 * exception to the pure-defaults construction is the zone lists: each
 * carries ONE maximal zone (every field populated, one polygon ring with
 * points), because an empty list would demonstrate no zone element shape
 * at all — the masking/motion zone, polygon and point key sets are pinned
 * from these fixture elements on the web and OpenAPI surfaces.
 */
class DtoContractFixtureTest {

    private val moshi = AppJson.moshi

    /** Field-order-insensitive deep comparison of the wire JSON vs the fixture. */
    private fun assertMatchesFixture(fixtureName: String, json: String) {
        val actual = stringAnyMapAdapter.fromJson(json)
        val expected = stringAnyMapAdapter.fromJson(fixtureFile(fixtureName).readText())
        assertEquals("Serialized DTO does not match contract fixture $fixtureName", expected, actual)
    }

    @Test
    fun `settings response matches the settings fixture`() {
        val settings = SettingsResponseDto(
            camera = CameraSettingsDto().copy(
                iso = 800,
                exposureTime = 10_000_000L,
                focusDistance = 0f,
                colorTemperature = 5500,
                sceneMode = "",
            ),
            streaming = StreamingSettingsDto().copy(
                rtspInputFormat = "AUTO",
                // The documented exception to the pure-defaults construction
                // (see the class KDoc): one maximal zone per list, matching
                // web/contract/settings.json exactly, so the zone element
                // shapes (masking/motion zone, polygon, point) are pinned
                // here rather than only demonstrated by an empty list.
                // The shared maximal-zone construction (homed with the
                // schema mapper so the literal exists once in Kotlin); this
                // test pins it against settings.json.
                maskingZones = listOf(OpenApiDtoSchemaMapper.zoneSchemaExamples.maskingZone),
                motionZones = listOf(OpenApiDtoSchemaMapper.zoneSchemaExamples.motionZone),
            ),
        )
        assertMatchesFixture(
            "settings.json",
            moshi.adapter(SettingsResponseDto::class.java).toJson(settings),
        )
    }

    @Test
    fun `ui layout fixture round trips through the real DTO and pins the default response`() {
        val adapter = moshi.adapter(WebUiLayoutDto::class.java)
        val fixtureJson = fixtureFile("ui-layout.json").readText()
        val fixtureLayout = requireNotNull(adapter.fromJson(fixtureJson)) {
            "ui-layout.json did not decode through the AppJson DTO adapter"
        }
        @Suppress("UNCHECKED_CAST")
        val expectedFixture = withoutNullObjectMembers(stringAnyMapAdapter.fromJson(fixtureJson)) as Map<String, Any?>
        assertEquals(
            "Serialized DTO does not match contract fixture ui-layout.json",
            expectedFixture,
            stringAnyMapAdapter.fromJson(adapter.toJson(fixtureLayout)),
        )

        // A fresh device returns the same schema, default column and five
        // built-in placements, with a zero timestamp and no custom presets.
        val defaultLayout = WebUiLayoutPolicy.defaultLayout()
        assertEquals(WebUiLayoutDto(), defaultLayout)
        val expectedDefault = expectedFixture.toMutableMap()
        expectedDefault["updatedAtMs"] = 0.0
        expectedDefault["presets"] = emptyList<Any>()
        assertEquals(
            "Serialized default UI layout does not match the fixture's default-shaped fields",
            expectedDefault,
            stringAnyMapAdapter.fromJson(adapter.toJson(defaultLayout)),
        )
    }

    @Test
    fun `status response matches the status fixture`() {
        val status = StatusResponseDto(
            streaming = StreamingStatusDto(
                isActive = true,
                url = "http://192.168.1.10:8080/stream",
                webStreamingEnabled = true,
                webStreamingActive = true,
                clientCount = 2,
                audioEnabled = true,
                audioUrl = "http://192.168.1.10:8080/audio",
                rtspEnabled = true,
                rtspStreamingActive = true,
                rtspUrl = "rtsp://192.168.1.10:8554/live",
                // The one WHEP viewer whose measured block rides below.
                whepClients = 1,
                // The connected SRT push and its measured RTT (the nullable
                // field the fixture must carry so the OpenAPI parity pin
                // cannot lose it silently).
                srtEnabled = true,
                srtActive = true,
                srtStatus = "connected",
                srtRttMs = 42,
            ),
            thermal = "NORMAL",
            camera = "Ready",
            battery = BatteryStatusDto(
                level = 87,
                isCharging = false,
                isPowerSaveMode = false,
            ),
            torchOn = false,
            illuminanceLux = 320,
            lightSensorAvailable = true,
            rawCaptureSupported = true,
            zoomRatio = 1.75,
            lensId = "0",
            lensLabel = "Wide",
            zoomRange = RangeDto(min = 1.0, max = 8.0),
            exposureCompensationRange = RangeDto(min = -12.0, max = 12.0),
            isoRange = RangeDto(min = 100.0, max = 3200.0),
            adaptiveBitrate = AdaptiveBitrateStatusDto(
                enabled = true,
                qualityLevel = "GOOD",
                currentQuality = 75,
                targetQuality = 80,
                currentFps = 24,
                targetFps = 30,
                estimatedBandwidthKbps = 4200,
                minClientThroughputKbps = 3500,
                activeClients = 2,
                adjustmentCount = 7,
            ),
            connectionQuality = ConnectionQualityStatusDto(
                qualityLevel = "GOOD",
                estimatedBandwidthKbps = 4200,
                avgThroughputKbps = 3900,
                minThroughputKbps = 3500,
                worstLatencyMs = 120,
                avgFrameSizeBytes = 45000,
                totalBytesSent = 104857600,
                activeClients = 2,
                framesPerSecond = 23.5,
                clientDetails = mapOf(
                    "192.168.1.50:51000" to ClientConnectionDetailDto(
                        framesSent = 12500,
                        bytesSent = 52428800,
                        avgThroughputKbps = 3900,
                        lastFrameSizeBytes = 46000,
                        lastSendDurationMs = 12,
                    ),
                ),
            ),
            watchdog = WatchdogStatusDto(
                enabled = true,
                status = "MONITORING",
                consecutiveFailures = 0,
                totalRecoveries = 3,
                lastRecoveryTimestamp = 1_788_825_600_000,
                lastFailureReason = "Encoder stalled; pipeline restarted",
            ),
            encodedVideoBitrate = 2_000_000,
            encodedStream = EncodedStreamStatusDto(
                measuredBitrateKbps = 1890,
                fps = 23.5,
                targetBitrateKbps = 2000,
                codec = "h264",
                width = 1280,
                height = 720,
                qualityLevel = "EXCELLENT",
            ),
            whepStream = WhepStreamStatusDto(
                measuredBitrateKbps = 1700,
                fps = 24.0,
                codec = "vp8",
                width = 600,
                height = 800,
                roundTripTimeMs = 45.0,
                packetLossPercent = 0.4,
                qualityLevel = "EXCELLENT",
            ),
        )
        assertMatchesFixture(
            "status.json",
            moshi.adapter(StatusResponseDto::class.java).toJson(status),
        )
    }

    @Test
    fun `the whepStream block is omitted while unmeasured and drops its unknown members on the wire`() {
        val adapter = moshi.adapter(StatusResponseDto::class.java)
        val unmeasured = StatusResponseDto(
            streaming = StreamingStatusDto(
                isActive = false,
                url = "",
                clientCount = 0,
                audioEnabled = false,
                audioUrl = "",
            ),
            thermal = "NORMAL",
            camera = "Ready",
            battery = BatteryStatusDto(level = 50, isCharging = false, isPowerSaveMode = false),
        )
        // No viewer session has reported: not a key on the wire, exactly like encodedStream.
        val unmeasuredWire = adapter.toJson(unmeasured)
        assertFalse(unmeasuredWire.contains("whepStream"))
        assertFalse(unmeasuredWire.contains("illuminanceLux"))
        assertFalse(unmeasured.lightSensorAvailable)

        // A viewer has reported but no frame was encoded yet (libwebrtc omits
        // the codec and the geometry until then, and the viewer's receiver
        // has not reported back yet): the rates ride, the nullable members —
        // the path facts included (issue #41) — are omitted rather than sent
        // as null.
        val measured = unmeasured.copy(
            whepStream = WhepStreamStatusDto(
                measuredBitrateKbps = 0,
                fps = 0.0,
                codec = null,
                width = null,
                height = null,
                roundTripTimeMs = null,
                packetLossPercent = null,
                qualityLevel = null,
            ),
        )
        val wire = requireNotNull(stringAnyMapAdapter.fromJson(adapter.toJson(measured)))
        assertEquals(mapOf("measuredBitrateKbps" to 0.0, "fps" to 0.0), wire["whepStream"])
    }

    @Test
    fun `gallery response matches the gallery fixture`() {
        val gallery = GalleryResponseDto(
            items = listOf(
                GalleryItemDto(
                    id = "IMG_20260908_10153042.jpg",
                    type = "PHOTO",
                    fileName = "IMG_20260908_10153042.jpg",
                    timestamp = 1_788_825_600_000,
                    fileSizeBytes = 2_458_624,
                    durationMs = 0,
                    thumbnailUrl = "/api/media/IMG_20260908_10153042.jpg/thumbnail",
                    url = "/api/media/IMG_20260908_10153042.jpg",
                    downloadUrl = "/api/media/IMG_20260908_10153042.jpg?download=1",
                ),
                GalleryItemDto(
                    id = "VID_20260908_10201518.mp4",
                    type = "VIDEO",
                    fileName = "VID_20260908_10201518.mp4",
                    timestamp = 1_788_825_900_000,
                    fileSizeBytes = 52_428_800,
                    durationMs = 15_200,
                    thumbnailUrl = "/api/media/VID_20260908_10201518.mp4/thumbnail",
                    url = "/api/media/VID_20260908_10201518.mp4",
                    downloadUrl = "/api/media/VID_20260908_10201518.mp4?download=1",
                ),
            ),
            total = 42,
            page = 0,
            pageSize = 50,
            hasMore = true,
        )
        assertMatchesFixture(
            "gallery.json",
            moshi.adapter(GalleryResponseDto::class.java).toJson(gallery),
        )
    }

    @Test
    fun `recording status matches the recording status fixture`() {
        val recording = RecordingStatusDto(
            isRecording = true,
            elapsedSeconds = 42,
            isScheduled = true,
            scheduledStartTimeMs = 1_788_825_600_000,
            lastFailure = RecordingFailureDto(
                reason = "start_failed",
                detail = "foreground_start_refused",
                atMs = 1_788_825_590_000,
            ),
        )
        assertMatchesFixture(
            "recording-status.json",
            moshi.adapter(RecordingStatusDto::class.java).toJson(recording),
        )
    }

    @Test
    fun `lenses response matches the lenses fixture`() {
        val lenses = LensesResponseDto(
            lenses = listOf(
                LensDto(
                    index = 0,
                    id = "0",
                    label = "Wide",
                    kind = "WIDE",
                    focalLength = 4.3,
                    isFront = false,
                    selected = true,
                ),
                LensDto(
                    index = 1,
                    id = "2",
                    label = "2x",
                    kind = "ZOOM",
                    focalLength = 8.6,
                    zoomRatio = 2.0,
                    isFront = false,
                    selected = false,
                ),
                LensDto(
                    index = 2,
                    id = "1",
                    label = "Front",
                    kind = "FRONT",
                    focalLength = 4.0,
                    isFront = true,
                    selected = false,
                ),
            ),
            selectedIndex = 0,
        )
        assertMatchesFixture(
            "lenses.json",
            moshi.adapter(LensesResponseDto::class.java).toJson(lenses),
        )
    }

    @Test
    fun `stream clients response matches the stream clients fixture`() {
        // Moshi emits every field here (the counts default to 0, maxHttp to
        // StreamDefaults.MAX_HTTP_CLIENTS), so the fixture carries the whole
        // shape — legacy roster, the viewers' addresses, the RTSP sessions,
        // and every lane count.
        val clients = StreamClientsResponseDto(
            httpClients = listOf("mjpeg_1"),
            httpCount = 1,
            rtspCount = 1,
            rtspClients = listOf(
                RtspClientDto(
                    id = "3",
                    remoteAddress = "192.168.1.50:51000",
                    connectedAtMs = 1_788_825_600_000,
                    transport = "RTP/AVP/TCP;interleaved",
                    media = listOf("video", "audio", "sub"),
                    playing = true,
                    framesSent = 1234,
                ),
            ),
            whepCount = 2,
            h264Count = 1,
            hlsCount = 3,
            rtmpCount = 1,
            whipCount = 0,
            srtCount = 1,
            httpClientAddresses = mapOf("mjpeg_1" to "192.0.2.10"),
        )
        assertMatchesFixture(
            "stream-clients.json",
            moshi.adapter(StreamClientsResponseDto::class.java).toJson(clients),
        )
    }

    @Test
    fun `interval capture status matches the interval capture fixture`() {
        val interval = IntervalCaptureStatusDto(
            isRunning = true,
            completedCaptures = 12,
        )
        assertMatchesFixture(
            "interval-capture-status.json",
            moshi.adapter(IntervalCaptureStatusDto::class.java).toJson(interval),
        )
    }

    @Test
    fun `detection events response matches the detection events fixture`() {
        val events = DetectionEventsResponseDto(
            events = listOf(
                DetectionEventDto(
                    id = "3f2b8c4e-1a5d-4e6f-9a7b-2c8d0e1f2a3b",
                    type = "motion",
                    source = "lenscast",
                    timestampMs = 1_788_825_600_000,
                    snapshotJpegBase64 = "/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDAAoHBwgHBgoICAgLCgoLDhgQDg0NDh0VFhEYIx8lJCIfIiEmKzcvJik0KSEiMEExNDk7Pj4+JS5ESUM8SDc9Pjv/2wBDAQoLCw4NDhwQEBw7KCIoOzs7Ozs7Ozs7Ozs7Ozs7Ozs7Ozs7Ozs7Ozs7Ozs7Ozs7Ozs7Ozs7Ozs7Ozs7Ozs7Ozv/wAARCADwAUADASIAAhEBAxEB/8QAHwAAAQUBAQEBAQEAAAAAAAAAAAECAwQFBgcICQoL/8QAtRAAAgEDAwIEAwUFBAQAAAF9AQIDAAQRBRIhMUEGE1FhByJxFDKBkaEII0KxwRVS0fAkM2JyggkKFhcYGRolJicoKSo0NTY3ODk6Q0RFRkdISUpTVFVWV1hZWmNkZWZnaGlqc3R1dnd4eXqDhIWGh4iJipKTlJWWl5iZmqKjpKWmp6ipqrKztLW2t7i5usLDxMXGx8jJytLT1NXW19jZ2uHi4+Tl5ufo6erx8vP09fb3+Pn6/8QAHwEAAwEBAQEBAQEBAQAAAAAAAAECAwQFBgcICQoL/8QAtREAAgECBAQDBAcFBAQAAQJ3AAECAxEEBSExBhJBUQdhcRMiMoEIFEKRobHBCSMzUvAVYnLRChYkNOEl8RcYGRomJygpKjU2Nzg5OkNERUZHSElKU1RVVldYWVpjZGVmZ2hpanN0dXZ3eHl6goOEhYaHiImKkpOUlZaXmJmaoqOkpaanqKmqsrO0tba3uLm6wsPExcbHyMnK0tPU1dbX2Nna4uPk5ebn6Onq8vP09fb3+Pn6/9oADAMBAAIRAxEAPwDzOiiiqEFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQB//Z",
                    dispatchedActions = listOf("recording", "photo", "webhook"),
                    zones = listOf("Doorway"),
                    labels = listOf("person"),
                    clipMediaId = 123_456L,
                    clipFileName = "VID_20260908_10153100.mp4",
                    clips = listOf(
                        DetectionEventClipDto(123_456L, "VID_20260908_10153100.mp4"),
                        DetectionEventClipDto(123_457L, "VID_20260908_10153800.mp4"),
                    ),
                    photoId = "9c1d6e72-3b40-4f8a-8d17-5e6f4a2b9c0d",
                    photoFileName = "IMG_20260908_10153000.jpg",
                    url = DetectionEventDeepLink.forClip(123_456L),
                    changedCells = 14,
                    threshold = 13.5f,
                    durationMs = 42_000L,
                    peakChangedCells = 63,
                    gateOutcome = "passed",
                    gateReason = "first_frame",
                    labelScores = mapOf("person" to 0.91f),
                ),
            ),
            total = 1,
        )
        assertMatchesFixture(
            "detection-events.json",
            moshi.adapter(DetectionEventsResponseDto::class.java).toJson(events),
        )
    }

    @Test
    fun `a motion event without diagnostics keeps the historical payload shape`() {
        // Diagnostics are additive: an event from before they existed, or one
        // the detector reported no facts for, serializes without the keys.
        val event = DetectionEventDto(
            id = "3f2b8c4e-1a5d-4e6f-9a7b-2c8d0e1f2a3b",
            type = "motion",
            source = "lenscast",
            timestampMs = 1L,
            labels = emptyList(),
        )
        val json = moshi.adapter(DetectionEventDto::class.java).toJson(event)

        assertFalse(json.contains("changedCells"))
        assertFalse(json.contains("threshold"))
        assertFalse(json.contains("durationMs"))
        assertFalse(json.contains("peakChangedCells"))
        assertFalse(json.contains("gateOutcome"))
        assertFalse(json.contains("gateReason"))
        assertFalse(json.contains("labelScores"))
    }

    @Test
    fun `an event without a photo serializes without the photo link`() {
        // The link is additive too: an event that took no photo, or one from
        // before the link existed, carries neither key.
        val event = DetectionEventDto(
            id = "3f2b8c4e-1a5d-4e6f-9a7b-2c8d0e1f2a3b",
            type = "sound",
            source = "lenscast",
            timestampMs = 1L,
        )
        val json = moshi.adapter(DetectionEventDto::class.java).toJson(event)

        assertFalse(json.contains("photoId"))
        assertFalse(json.contains("photoFileName"))
    }

    @Test
    fun `motion live response matches the motion live fixture`() {
        val live = MotionLiveDto(
            stale = false,
            cols = 8,
            rows = 4,
            changed = "PH48AA==",
            changedCells = 14,
            threshold = 13.5f,
            minAreaCells = 6,
            hit = true,
            active = true,
            detections = listOf(
                MotionDetectionDto("person", 0.91f, MotionBoxDto(0.31f, 0.22f, 0.52f, 0.88f)),
            ),
        )
        assertMatchesFixture(
            "motion-live.json",
            moshi.adapter(MotionLiveDto::class.java).toJson(live),
        )
    }

    @Test
    fun `suppressed episodes response matches the suppressed episodes fixture`() {
        val record = SuppressedEpisodesResponseDto(
            entries = listOf(
                SuppressedEpisodeDto(
                    id = "9d4c1b7a-2e3f-4a5b-8c6d-7e8f9a0b1c2d",
                    timestampMs = 1_788_825_600_000,
                    labels = mapOf("cat" to 0.44f),
                    zones = listOf("Porch"),
                    changedCells = 31,
                    threshold = 13.5f,
                    snapshotUrl = "/api/detection/suppressed/9d4c1b7a-2e3f-4a5b-8c6d-7e8f9a0b1c2d/snapshot",
                ),
                SuppressedEpisodeDto(
                    id = "5b0e7f21-9c4d-4e8a-a1b2-c3d4e5f60718",
                    timestampMs = 1_788_825_540_000,
                    labels = emptyMap(),
                    zones = emptyList(),
                    snapshotUrl = "/api/detection/suppressed/5b0e7f21-9c4d-4e8a-a1b2-c3d4e5f60718/snapshot",
                ),
            ),
            cap = 50,
        )
        assertMatchesFixture(
            "suppressed-episodes.json",
            moshi.adapter(SuppressedEpisodesResponseDto::class.java).toJson(record),
        )
    }

    @Test
    fun `vapid public key response matches the vapid public fixture`() {
        val vapid = VapidPublicKeyDto(
            publicKey = "BAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8gISIjJCUmJygpKissLS4vMDEyMzQ1Njc4OTo7PD0-P0A",
        )
        assertMatchesFixture(
            "vapid-public.json",
            moshi.adapter(VapidPublicKeyDto::class.java).toJson(vapid),
        )
    }

    @Test
    fun `push subscriptions response matches the push subscriptions fixture`() {
        val subscriptions = PushSubscriptionsResponseDto(
            subscriptions = listOf(
                PushSubscriptionDto(
                    endpoint = "https://push.example.com/send/a1b2c3d4",
                    createdAtMs = 1_788_825_600_000,
                ),
                PushSubscriptionDto(
                    endpoint = "https://fcm.googleapis.com/fcm/send/exampleEndpoint42",
                    createdAtMs = 1_788_825_540_000,
                ),
            ),
            count = 2,
        )
        assertMatchesFixture(
            "push-subscriptions.json",
            moshi.adapter(PushSubscriptionsResponseDto::class.java).toJson(subscriptions),
        )
    }

    @Test
    fun `unifiedpush targets response matches the unifiedpush targets fixture`() {
        val targets = UnifiedPushTargetsResponseDto(
            targets = listOf(
                UnifiedPushTargetDto(
                    endpoint = "https://up.example.com/send/a",
                    instance = "default",
                    label = "Phone",
                    distributor = "org.unifiedpush.distributor.nextpush",
                    createdAtMs = 1_788_825_600_000,
                ),
                // No label/distributor registered: the nulls are omitted on
                // the wire, so the second entry carries three keys only.
                UnifiedPushTargetDto(
                    endpoint = "https://up.example.com/send/b",
                    instance = "default",
                    createdAtMs = 1_788_825_540_000,
                ),
            ),
            count = 2,
            maxTargets = PushSubscriptionPolicy.MAX_UNIFIEDPUSH_TARGETS,
            vapidPublicKey = "BAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8gISIjJCUmJygpKissLS4vMDEyMzQ1Njc4OTo7PD0-P0A",
        )
        assertMatchesFixture(
            "unifiedpush-targets.json",
            moshi.adapter(UnifiedPushTargetsResponseDto::class.java).toJson(targets),
        )
    }

    @Test
    fun `unifiedpush remove response matches the unifiedpush remove fixture`() {
        val remove = UnifiedPushRemoveResponseDto(success = true, removed = true)
        assertMatchesFixture(
            "unifiedpush-remove.json",
            moshi.adapter(UnifiedPushRemoveResponseDto::class.java).toJson(remove),
        )
        // The idempotent retry keeps the same two keys, with removed false.
        val retry = stringAnyMapAdapter.fromJson(
            moshi.adapter(UnifiedPushRemoveResponseDto::class.java)
                .toJson(UnifiedPushRemoveResponseDto(success = true, removed = false)),
        )
        assertEquals(mapOf("success" to true, "removed" to false), retry)
    }

    @Test
    fun `suppressed snapshot response matches the suppressed snapshot fixture`() {
        val snapshot = SuppressedSnapshotResponseDto(
            snapshotJpegBase64 = "/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDAAgGBgcGBQgHBwcJCQgKDBQNDAsLDBkSEw8UHRofHh0aHBwgJC4nICIsIxwcKDcpLDAxNDQ0Hyc5PTgyPC4zNDL/2wBDAQkJCQwLDBgNDRgyIRwhMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjL/wAARCAABAAEDASIAAhEBAxEB/8QAHwAAAQUBAQEBAQEAAAAAAAAAAAECAwQFBgcICQoL/8QAtRAAAgEDAwIEAwUFBAQAAAF9AQIDAAQRBRIhMUEGE1FhByJxFDKBkaEII0KxwRVS0fAkM2JyggkKFhcYGRolJicoKSo0NTY3ODk6Q0RFRkdISUpTVFVWV1hZWmNkZWZnaGlqc3R1dnd4eXqDhIWGh4iJipKTlJWWl5iZmqKjpKWmp6ipqrKztLW2t7i5usLDxMXGx8jJytLT1NXW19jZ2uHi4+Tl5ufo6erx8vP09fb3+Pn6/8QAHwEAAwEBAQEBAQEBAQAAAAAAAAECAwQFBgcICQoL/8QAtREAAgECBAQDBAcFBAQAAQJ3AAECAxEEBSExBhJBUQdhcRMiMoEIFEKRobHBCSMzUvAVYnLRChYkNOEl8RcYGRomJygpKjU2Nzg5OkNERUZHSElKU1RVVldYWVpjZGVmZ2hpanN0dXZ3eHl6goOEhYaHiImKkpOUlZaXmJmaoqOkpaanqKmqsrO0tba3uLm6wsPExcbHyMnK0tPU1dbX2Nna4uPk5ebn6Onq8vP09fb3+Pn6/9oADAMBAAIRAxEAPwCwooor+VT+tz//2Q==",
        )
        assertMatchesFixture(
            "suppressed-snapshot.json",
            moshi.adapter(SuppressedSnapshotResponseDto::class.java).toJson(snapshot),
        )
        // The none snapshot is an empty object on the wire: Moshi omits the
        // null rather than sending it.
        assertEquals(
            "{}",
            moshi.adapter(SuppressedSnapshotResponseDto::class.java).toJson(SuppressedSnapshotResponseDto()),
        )
    }

    @Test
    fun `settings export matches the settings export fixture`() {
        val export = SettingsExportDto(
            exportedAtMs = 1_788_825_600_000,
            settings = SettingsResponseDto(
                camera = CameraSettingsDto().copy(
                    iso = 800,
                    exposureTime = 10_000_000L,
                    focusDistance = 0f,
                    colorTemperature = 5500,
                    sceneMode = "",
                ),
                streaming = StreamingSettingsDto().copy(
                    rtspInputFormat = "AUTO",
                ),
            ),
        )
        assertMatchesFixture(
            "settings-export.json",
            moshi.adapter(SettingsExportDto::class.java).toJson(export),
        )
    }

    @Test
    fun `auth config response matches the auth config fixture`() {
        val config = AuthWebHandler.AuthConfigDto(
            enabled = true,
            username = "dash",
            password = "",
            viewerEnabled = true,
            viewerUsername = "viewer",
            viewerPassword = "",
            viewerConfigured = true,
            sessionsExpire = true,
            viewerSessionsExpire = false,
            trustForwardedClientIp = true,
        )
        assertMatchesFixture(
            "auth-config.json",
            moshi.adapter(AuthWebHandler.AuthConfigDto::class.java).toJson(config),
        )
    }

    @Test
    fun `audit log response matches the audit log fixture`() {
        val audit = AuditLogResponseDto(
            entries = listOf(
                AuditEntryDto(
                    timestampMs = 1_788_825_600_000,
                    action = "PUT /api/settings",
                    detail = "",
                    outcome = "ok",
                    remoteIp = "192.0.2.10",
                ),
                AuditEntryDto(
                    timestampMs = 1_788_825_540_000,
                    action = "login.failed",
                    detail = "192.168.1.20",
                    outcome = "error",
                    remoteIp = "198.51.100.25",
                ),
            ),
            total = 2,
        )
        assertMatchesFixture(
            "audit-log.json",
            moshi.adapter(AuditLogResponseDto::class.java).toJson(audit),
        )
    }

    @Test
    fun `detection test response matches the detection test fixture`() {
        val test = DetectionTestResponseDto(
            dispatchedActions = listOf("webhook", "mqtt", "notify"),
        )
        assertMatchesFixture(
            "detection-test.json",
            moshi.adapter(DetectionTestResponseDto::class.java).toJson(test),
        )
    }

    @Test
    fun `command response matches the command response fixture`() {
        // The generic write answer every handler rides (SuccessResponse):
        // the refusal instance pins both keys — a bare success omits `error`.
        val refused = SuccessResponse(success = false, error = "Invalid auth config")
        assertMatchesFixture(
            "command-response.json",
            moshi.adapter(SuccessResponse::class.java).toJson(refused),
        )
        assertEquals(
            """{"success":true}""",
            moshi.adapter(SuccessResponse::class.java).toJson(SuccessResponse()),
        )
    }

    @Test
    fun `system restart response matches the system restart fixture`() {
        // The maximal WIRE-POSSIBLE device instance: the deep restart's
        // typed refusal (SystemWebHandler's exact-alarm branch). No device
        // answer carries `mode`+`reason` together (the soft ack is always
        // success+mode), and `step` is never device-sent (the dashboard
        // synthesizes it locally) — those branches are pinned below / stay
        // schema-only nullable properties, not fixture keys.
        val refused = SystemRestartResponse(
            success = false,
            reason = "exact_alarm_not_granted",
            hint = "Grant LensCast the Alarms & reminders permission in the device settings, then retry the restart.",
        )
        assertMatchesFixture(
            "system-restart-response.json",
            moshi.adapter(SystemRestartResponse::class.java).toJson(refused),
        )
        val adapter = moshi.adapter(SystemRestartResponse::class.java)
        assertEquals("""{"success":true}""", adapter.toJson(SystemRestartResponse()))
        assertEquals(mapOf("success" to true, "mode" to "soft"), stringAnyMapAdapter.fromJson(adapter.toJson(SystemRestartResponse(mode = "soft"))))
    }

    @Test
    fun `camera reset response matches the camera reset fixture`() {
        val refused = CameraResetResponse(
            success = false,
            verdict = "REBOOT_REQUIRED",
            reason = "reboot_required",
            hint = "Restart the phone to recover the camera",
        )
        assertMatchesFixture(
            "camera-reset-response.json",
            moshi.adapter(CameraResetResponse::class.java).toJson(refused),
        )
        val adapter = moshi.adapter(CameraResetResponse::class.java)
        assertEquals(
            mapOf("success" to true, "verdict" to "REBIND"),
            stringAnyMapAdapter.fromJson(adapter.toJson(CameraResetResponse(verdict = "REBIND"))),
        )
    }

    @Test
    fun `recording start response matches the recording start fixture`() {
        val refused = RecordingStartResponse(
            success = false,
            reason = "recording_active",
            hint = "A recording is already running",
        )
        assertMatchesFixture(
            "recording-start-response.json",
            moshi.adapter(RecordingStartResponse::class.java).toJson(refused),
        )
        assertEquals(
            """{"success":true}""",
            moshi.adapter(RecordingStartResponse::class.java).toJson(RecordingStartResponse()),
        )
    }

    @Test
    fun `stream action response matches the stream action fixture`() {
        // The success variant is the maximal wire-possible instance
        // (StreamWebHandler's started branch): `error` never rides a
        // success, so it stays a schema-only nullable — its failure
        // variant is asserted below.
        val started = StreamActionResponse(
            success = true,
            isActive = true,
            url = "http://192.168.1.10:8080/stream",
        )
        assertMatchesFixture(
            "stream-action-response.json",
            moshi.adapter(StreamActionResponse::class.java).toJson(started),
        )
        assertEquals(
            mapOf("success" to true, "isActive" to false),
            stringAnyMapAdapter.fromJson(moshi.adapter(StreamActionResponse::class.java).toJson(StreamActionResponse())),
        )
        assertEquals(
            mapOf("success" to false, "isActive" to false, "error" to "Failed to start streaming server"),
            stringAnyMapAdapter.fromJson(
                moshi.adapter(StreamActionResponse::class.java)
                    .toJson(StreamActionResponse(success = false, error = "Failed to start streaming server")),
            ),
        )
    }

    @Test
    fun `capture response matches the capture fixture`() {
        // The success variant (CaptureWebHandler's success branch) is the
        // maximal wire-possible instance: `error` never rides it, so it
        // stays a schema-only nullable — its failure variant is asserted
        // below.
        assertMatchesFixture(
            "capture-response.json",
            moshi.adapter(CaptureResponse::class.java)
                .toJson(CaptureResponse(fileName = "IMG_20260908_10153042.jpg")),
        )
        assertEquals(
            mapOf("success" to false, "error" to "capture failed"),
            stringAnyMapAdapter.fromJson(
                moshi.adapter(CaptureResponse::class.java)
                    .toJson(CaptureResponse(success = false, error = "capture failed")),
            ),
        )
    }

    @Test
    fun `batch delete response matches the batch delete fixture`() {
        val deleted = BatchDeleteResponse(
            deleted = listOf("IMG_20260908_10153042.jpg", "VID_20260908_10201518.mp4"),
        )
        assertMatchesFixture(
            "batch-delete-response.json",
            moshi.adapter(BatchDeleteResponse::class.java).toJson(deleted),
        )
    }

    @Test
    fun `motion capture response matches the motion capture fixture`() {
        // A ten-second raw capture at 720p: 100 samples of a 160×90 grid over a 1280×720 plane.
        val stopped = MotionCaptureResponseDto(
            state = "stopped",
            rawPlanes = true,
            cols = 160,
            rows = 90,
            rotation = 90,
            fileName = "motion-capture-20261204-101500.lcmo",
            samples = 100,
            bytes = 93_601_713L,
            droppedSamples = 0,
        )
        assertMatchesFixture(
            "motion-capture.json",
            moshi.adapter(MotionCaptureResponseDto::class.java).toJson(stopped),
        )
    }

    @Test
    fun `automation test response matches the automation test fixture`() {
        val test = AutomationTestResponseDto(
            armedRuleId = "0b1e2d3c-4a5b-6c7d-8e9f-0a1b2c3d4e5f",
        )
        assertMatchesFixture(
            "automation-test.json",
            moshi.adapter(AutomationTestResponseDto::class.java).toJson(test),
        )
    }

    @Test
    fun `system info response matches the system fixture`() {
        val system = SystemInfoResponseDto(
            appVersion = "1.9.0",
            deviceModel = "Pixel 8",
            deviceManufacturer = "Google",
            androidVersion = "15",
            sdkInt = 35,
            osUptimeMs = 86_400_000,
            processUptimeMs = 3_600_000,
            battery = BatteryDetailDto(
                level = 76,
                isCharging = true,
                temperatureTenthsC = 295,
                voltageMillivolts = 4350,
                health = "good",
                batteryChargeCounterMah = 4_480,
                batteryCurrentMicroAmps = -312_000,
                batteryCycleCount = 212,
            ),
            storage = StorageInfoDto(
                usedBytes = 1_073_741_824,
                quotaBytes = 2_147_483_648,
                freeBytes = 53_687_091_200,
                totalBytes = 107_374_182_400,
            ),
            torchStrengthMaxLevel = 3,
            // API 35 in the fixture ⇒ the exact-alarm grant model exists; the
            // allowlisted app reads canScheduleExactAlarms=true and
            // UNRESTRICTED (the allowlist folds into both answers).
            canScheduleExactAlarms = true,
            isIgnoringBatteryOptimizations = true,
            isDeviceInDozeMode = false,
            batteryOptimizationState = "UNRESTRICTED",
            // The deferred item-7 telemetry (wave 4): one crash recorded and
            // cleared into ARM, the heartbeat armed with a live verdict.
            crashRelaunch = CrashRelaunchTelemetryDto(
                crashCount = 1,
                state = com.raulshma.lenscast.streaming.web.SystemWebHandler.crashRelaunchStateName(1),
            ),
            heartbeat = HeartbeatTelemetryDto(armed = true, misses = 0, tier = "SOFT"),
        )
        assertMatchesFixture(
            "system.json",
            moshi.adapter(SystemInfoResponseDto::class.java).toJson(system),
        )
    }

    @Test
    fun `recording sessions response matches the recording sessions fixture`() {
        val sessions = RecordingSessionsResponseDto(
            sessions = listOf(
                RecordingSessionDto(
                    id = "7c9e6679-7425-40de-944b-e07fc1f90ae7",
                    startMs = 1_788_796_800_000,
                    endMs = 1_788_800_400_000,
                    trigger = "manual",
                    mediaId = "7c9e6679-7425-40de-944b-e07fc1f90ae7",
                ),
                RecordingSessionDto(
                    id = "2f8a1c3d-5b6e-4a7c-9d0e-1f2a3b4c5d6e",
                    startMs = 1_788_825_600_000,
                    endMs = 1_788_826_500_000,
                    trigger = "motion",
                    mediaId = "2f8a1c3d-5b6e-4a7c-9d0e-1f2a3b4c5d6e",
                ),
                RecordingSessionDto(
                    id = "9a8b7c6d-5e4f-4a3b-2c1d-0e9f8a7b6c5d",
                    startMs = 1_788_850_000_000,
                    endMs = 1_788_850_060_000,
                    trigger = "sound",
                    mediaId = "9a8b7c6d-5e4f-4a3b-2c1d-0e9f8a7b6c5d",
                ),
                // The provenance stamp's own wire names beyond reconstruction:
                // a continuous-loop segment and an assembled timelapse.
                RecordingSessionDto(
                    id = "4c4d4e4f-5a5b-4c5d-8e5f-1a2b3c4d5e6f",
                    startMs = 1_788_862_200_000,
                    endMs = 1_788_865_800_000,
                    trigger = "continuous",
                    mediaId = "4c4d4e4f-5a5b-4c5d-8e5f-1a2b3c4d5e6f",
                ),
                RecordingSessionDto(
                    id = "6f7a8b9c-0d1e-4f2a-b3c4-d5e6f7a8b9c0",
                    startMs = 1_788_868_800_000,
                    endMs = 1_788_869_100_000,
                    trigger = "interval",
                    mediaId = "6f7a8b9c-0d1e-4f2a-b3c4-d5e6f7a8b9c0",
                ),
            ),
        )
        assertMatchesFixture(
            "recording-sessions.json",
            moshi.adapter(RecordingSessionsResponseDto::class.java).toJson(sessions),
        )
    }

    @Test
    fun `detection stats response matches the detection stats fixture`() {
        val stats = DetectionStatsResponseDto(
            last24h = mapOf("motion" to 6, "sound" to 2),
            last7d = mapOf("motion" to 21, "sound" to 8, "tamper" to 1),
            allTime = mapOf("motion" to 90, "sound" to 30, "tamper" to 3),
            perDay = listOf(
                DailyCountDto("2026-09-09", 5),
                DailyCountDto("2026-09-10", 3),
            ),
            totalEvents = 123,
            topZones = listOf(LabeledCountDto("Driveway", 12)),
            topLabels = listOf(
                LabeledCountDto("person", 9),
                LabeledCountDto("car", 4),
            ),
            motion = MotionCountersDto(
                sinceMs = 1_788_825_600_000,
                episodes = 14,
                gatePassed = 6,
                gateSuppressed = 5,
                gateNoVerdict = 1,
                sessions = 4,
                rebaselines = 2,
            ),
        )
        assertMatchesFixture(
            "detection-stats.json",
            moshi.adapter(DetectionStatsResponseDto::class.java).toJson(stats),
        )
    }

    @Test
    fun `detection stats without motion counters keep the historical payload shape`() {
        // The block is optional: absent, the payload is exactly what an app
        // without the counters always answered — and the per-window `motion`
        // count key is no substitute for it.
        val stats = DetectionStatsResponseDto(
            last24h = mapOf("motion" to 1),
            last7d = emptyMap(),
            allTime = emptyMap(),
            perDay = emptyList(),
            totalEvents = 1,
            topZones = emptyList(),
            topLabels = emptyList(),
        )
        val json = moshi.adapter(DetectionStatsResponseDto::class.java).toJson(stats)

        val shape = stringAnyMapAdapter.fromJson(json)?.keys
        assertEquals(setOf("last24h", "last7d", "allTime", "perDay", "totalEvents", "topZones", "topLabels"), shape)
    }

    @Test
    fun `automation state response matches the automation fixture`() {
        // The settings fixture procedure, automation-shaped — but built by
        // the REAL GET mapping (AutomationWebHandler.buildState), so the
        // fixture describes the wire by construction, not by a parallel hand
        // mapping. Two representative rules (one time, one
        // event-with-conditions — the second carrying a client-smuggled
        // lastFiredAt the sanitizer must have stripped) and the real catalog
        // + limits content: exactly what GET /api/automation publishes. A
        // catalog, limits or rule-shape change fails here until the fixture —
        // and with it the web side — moves in lockstep.
        val state = AutomationWebHandler.buildState(
            enabled = true,
            rules = AutomationSchedulePolicy.sanitizeRules(
                listOf(
                    AutomationRule(
                        id = "1f0a9c2e-4b7d-4e8a-9c3f-6d5b8a7e2c41",
                        name = "Weekday sunrise",
                        enabled = true,
                        triggerType = AutomationTriggerKind.TIME_OF_DAY,
                        minuteOfDay = 420,
                        daysMask = 31,
                        conditions = listOf(
                            AutomationConditionSpec(type = "charging", params = mapOf("charging" to "true")),
                        ),
                        conditionMode = ConditionMode.ALL,
                        cooldownSeconds = 60,
                        missedRunPolicy = MissedRunPolicy.WINDOW,
                        missedWindowMinutes = 30,
                        actions = listOf(
                            AutomationActionSpec(type = "torch", params = mapOf("enabled" to "true")),
                            AutomationActionSpec(type = "stream", params = mapOf("enabled" to "true")),
                        ),
                    ),
                    AutomationRule(
                        id = "8c3d1f6a-2e94-4b05-a7c8-5d1e9f3b7a02",
                        name = "Night motion deterrent",
                        enabled = true,
                        triggerType = AutomationTriggerKind.MOTION_DETECTED,
                        cooldownSeconds = 120,
                        conditions = listOf(
                            AutomationConditionSpec(
                                type = "time_window",
                                params = mapOf("start_minute" to "1320", "end_minute" to "360", "days_mask" to "127"),
                            ),
                            AutomationConditionSpec(type = "streaming", params = mapOf("active" to "true")),
                        ),
                        actions = listOf(
                            AutomationActionSpec(type = "siren", params = mapOf("enabled" to "true", "duration_seconds" to "10")),
                            AutomationActionSpec(type = "capture_photo"),
                        ),
                        // Never fired: lastFiredAt stays null, and AppJson
                        // omits the null on the wire — the fixture pins both
                        // shapes (and the GET decoration below is what puts
                        // the stamp on the first rule).
                    ),
                ),
            ),
            journal = mapOf("1f0a9c2e-4b7d-4e8a-9c3f-6d5b8a7e2c41" to 1_793_862_000_000L),
            zone = TimeZone.getTimeZone("UTC"),
        )
        assertEquals(1_793_862_000_000L, state.rules[0].lastFiredAt)
        assertNull(state.rules[1].lastFiredAt)
        // The automation graph serializes through AutomationRuleJson — the
        // vocabulary enums' wire-id adapters — exactly like the handler's own
        // response adapter, so the fixture pins the same bytes GET publishes.
        assertMatchesFixture(
            "automation.json",
            AutomationRuleJson.moshi.adapter(AutomationStateDto::class.java).toJson(state),
        )
    }

    @Test
    fun `the published limits groups and icons cover every catalog entry`() {
        // The editor contract the web consumes: every catalog entry ships a
        // picker group and an icon kind (no entry renders ungrouped or
        // badge-less on either client), the icon kind is inside the closed
        // vocabulary both renderers translate, and the limits block carries
        // every enforced bound plus non-empty preset chips inside it.
        val state = AutomationWebHandler.buildState(enabled = false, rules = emptyList(), journal = emptyMap())

        val limits = state.limits
        assertTrue(limits.maxRules > 0)
        assertTrue(limits.maxActionsPerRule > 0)
        assertTrue(limits.maxConditionsPerRule > 0)
        assertTrue(limits.cooldownMinSeconds <= limits.cooldownDefaultSeconds)
        assertTrue(limits.cooldownDefaultSeconds <= limits.cooldownMaxSeconds)
        assertTrue(limits.missedWindowMinMinutes <= limits.missedWindowDefaultMinutes)
        assertTrue(limits.missedWindowDefaultMinutes <= limits.missedWindowMaxMinutes)
        assertTrue(limits.cooldownPresetSeconds.isNotEmpty())
        assertTrue(limits.missedWindowPresetMinutes.isNotEmpty())
        for (preset in limits.cooldownPresetSeconds) {
            assertTrue("cooldown preset out of the clamp span: $preset", preset in limits.cooldownMinSeconds..limits.cooldownMaxSeconds)
        }
        for (preset in limits.missedWindowPresetMinutes) {
            assertTrue("missed-window preset out of the clamp span: $preset", preset in limits.missedWindowMinMinutes..limits.missedWindowMaxMinutes)
        }

        val catalogChecks = buildList {
            state.catalog.forEach { add("action" to Triple(it.id, it.group, it.icon)) }
            state.triggers.forEach { add("trigger" to Triple(it.id, it.group, it.icon)) }
            state.conditions.forEach { add("condition" to Triple(it.id, it.group, it.icon)) }
        }
        for ((surface, ids) in catalogChecks) {
            val (entryId, entryGroup, entryIcon) = ids
            assertTrue(
                "$surface $entryId published without a group",
                entryGroup.isNotBlank(),
            )
            assertTrue(
                "$surface $entryId published an icon kind outside the closed vocabulary: $entryIcon",
                entryIcon in AutomationIconVocabulary.ALL,
            )
        }
    }
}
