package com.raulshma.lenscast.companion.client.dto

import com.raulshma.lenscast.contracttest.fixtureFile
import com.raulshma.lenscast.contracttest.stringAnyMapAdapter
import com.raulshma.lenscast.contracttest.withoutNullObjectMembers
import com.raulshma.lenscast.core.AppJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The companion client's decode-side DTO lockstep: each test decodes the
 * checked-in web/contract JSON fixture through the real [AppJson] adapters
 * and asserts representative fields. The fixtures are the same documents the
 * web dashboard's contract.test.ts pins against types.ts (and the app-side
 * DtoContractFixtureTest pins against the server DTOs), so a type change on
 * a mirrored field fails decode here — a fixture that stops decoding is a
 * transcription bug, not a fixture bug.
 *
 * Spot checks alone cannot see a server field with no companion mirror:
 * Moshi drops unknown keys on decode, so both sides of a companion-only
 * round trip miss it alike. [DeviceStatus], [SystemInfo],
 * [RecordingStatus] and [StreamClientsInfo] are therefore pinned the
 * settings DTOs' way
 * (`SettingsDtosTest`): decode → re-encode → wire-map equality against
 * the fixture ([assertWireMapMatchesFixture]), which fails the moment a
 * fixture key has no companion field to carry it. Those DTOs mirror
 * the full server shape, so the map tests declare NO exclusions today;
 * a fixture key this client deliberately does not model must be added to
 * [declaredFixtureExclusions] with its reason, never subsetted silently
 * (the `CameraFieldCatalog.excludedDomainFields` discipline). Every DTO
 * domain that has a fixture gets a case; the auth probe responses
 * (AuthStatusInfo / AuthSessionInfo / LoginResponse) have no fixture yet
 * and ride their client.ts shapes.
 */
class CoreDtosFixtureTest {

    private val moshi = AppJson.moshi

    private inline fun <reified T> decode(name: String): T =
        moshi.adapter(T::class.java).fromJson(fixtureFile(name).readText())
            ?: error("Fixture $name decoded to null")

    /**
     * Fixture keys the companion DELIBERATELY does not model, per fixture,
     * each with its reason — the declared-exclusion discipline (mirroring
     * `CameraFieldCatalog.excludedDomainFields`): an exclusion is a named,
     * justified decision a reviewer can audit, never a silent subset.
     * Empty for all pinned fixtures today: [DeviceStatus],
     * [SystemInfo], [RecordingStatus] and [StreamClientsInfo] mirror the
     * full server shape
     * (status `encodedStream`/`whepStream`, system battery-opt/torch/
     * crash/heartbeat telemetry, recording `lastFailure`, and the
     * stream-clients roster/`rtspClients`/lane counts included), so
     * the wire-map assertions below compare against the unsubsetted
     * fixture documents.
     */
    private val declaredFixtureExclusions: Map<String, Set<String>> = mapOf(
        "status.json" to emptySet(),
        "system.json" to emptySet(),
        "recording-status.json" to emptySet(),
        "stream-clients.json" to emptySet(),
    )

    /**
     * The drift-capable half of the lockstep (mirrors
     * `SettingsDtosTest.assertWireMapMatchesFixture`): the fixture's wire
     * map (null members stripped, declared exclusions removed) vs the
     * companion DTO's re-encoded wire map. A companion field deleted —
     * or never added for a new server field — drops its key here and
     * fails; an object round trip through the same DTOs cannot see it.
     */
    private fun assertWireMapMatchesFixture(fixtureName: String, reencodedJson: String) {
        val fixtureJson = fixtureFile(fixtureName).readText()
        @Suppress("UNCHECKED_CAST")
        val expected = withoutNullObjectMembers(stringAnyMapAdapter.fromJson(fixtureJson)) as MutableMap<String, Any?>
        declaredFixtureExclusions[fixtureName].orEmpty().forEach { key -> expected.remove(key) }
        val actual = stringAnyMapAdapter.fromJson(reencodedJson)
        assertEquals(
            "Re-encoded companion DTO does not match fixture $fixtureName " +
                "(a companion field is missing, renamed, or retyped — Moshi drops " +
                "unknown keys, so mirror the server field into CoreDtos.kt, or " +
                "declare the exclusion in declaredFixtureExclusions with its reason)",
            expected,
            actual,
        )
    }

    @Test
    fun `status fixture decodes into DeviceStatus`() {
        val status = decode<DeviceStatus>("status.json")
        val streaming = status.streaming
        assertEquals(true, streaming.isActive)
        assertEquals("http://192.168.1.10:8080/stream", streaming.url)
        assertEquals(2, streaming.clientCount)
        assertEquals(true, streaming.webStreamingActive)
        assertEquals(true, streaming.rtspStreamingActive)
        assertEquals("rtsp://192.168.1.10:8554/live", streaming.rtspUrl)
        assertEquals(false, streaming.rtmpEnabled)
        assertEquals("idle", streaming.rtmpStatus)
        // One WHEP viewer — the session whose measured `whepStream` block the fixture carries.
        assertEquals(1, streaming.whepClients)
        assertNull(streaming.rtmpError)
        assertEquals("NORMAL", status.thermal)
        assertEquals(87, status.battery.level)
        assertEquals("Ready", status.camera)
        assertEquals(false, status.torchOn)
        assertEquals(false, status.sirenActive)
        assertEquals(false, status.cameraBlockedByLock)
        assertEquals(1.75, status.zoomRatio, 0.0)
        assertEquals("0", status.lensId)
        assertEquals("Wide", status.lensLabel)
        assertEquals(1.0, status.zoomRange?.min)
        assertEquals(8.0, status.zoomRange?.max)
        assertEquals(-12.0, status.exposureCompensationRange?.min)
        assertEquals(3200.0, status.isoRange?.max)
        assertEquals("GOOD", status.adaptiveBitrate?.qualityLevel)
        assertEquals(7, status.adaptiveBitrate?.adjustmentCount)
        val quality = status.connectionQuality
        assertEquals("GOOD", quality?.qualityLevel)
        assertEquals(104_857_600L, quality?.totalBytesSent)
        val detail = quality?.clientDetails?.get("192.168.1.50:51000")
        assertEquals(12_500L, detail?.framesSent)
        assertEquals(12L, detail?.lastSendDurationMs)
        assertEquals("MONITORING", status.watchdog?.status)
        assertEquals(3, status.watchdog?.totalRecoveries)
        assertEquals("Encoder stalled; pipeline restarted", status.watchdog?.lastFailureReason)
        assertEquals(2_000_000, status.encodedVideoBitrate)
        // The encoded lane's measured block (issue #25) — presence is its running fact.
        val encoded = status.encodedStream
        assertEquals(1890, encoded?.measuredBitrateKbps)
        assertEquals(23.5, encoded?.fps)
        assertEquals(2000, encoded?.targetBitrateKbps)
        assertEquals("h264", encoded?.codec)
        assertEquals(1280, encoded?.width)
        assertEquals(720, encoded?.height)
        // The WHEP lane's measured block, independent of the encoded lane.
        val whep = status.whepStream
        assertEquals(1700, whep?.measuredBitrateKbps)
        assertEquals(24.0, whep?.fps)
        assertEquals("vp8", whep?.codec)
        assertEquals(600, whep?.width)
        assertEquals(800, whep?.height)
        assertEquals(320, status.illuminanceLux)
        assertEquals(true, status.lightSensorAvailable)
        assertEquals(true, status.rawCaptureSupported)
    }

    @Test
    fun `status fixture re-encodes to the fixture map`() {
        // The lockstep half spot checks cannot provide: every key in
        // status.json — encodedStream/whepStream measured blocks included —
        // must survive a companion decode→encode round trip (null members
        // stripped, as Moshi omits them on encode).
        val adapter = moshi.adapter(DeviceStatus::class.java)
        val status = adapter.fromJson(fixtureFile("status.json").readText())
            ?: error("status.json decode failed")
        assertWireMapMatchesFixture("status.json", adapter.toJson(status))
    }

    @Test
    fun `system fixture decodes into SystemInfo`() {
        val system = decode<SystemInfo>("system.json")
        assertEquals("1.9.0", system.appVersion)
        assertEquals("Pixel 8", system.deviceModel)
        assertEquals("Google", system.deviceManufacturer)
        assertEquals("15", system.androidVersion)
        assertEquals(35, system.sdkInt)
        assertEquals(86_400_000L, system.osUptimeMs)
        assertEquals(3_600_000L, system.processUptimeMs)
        assertEquals(76, system.battery.level)
        assertEquals(true, system.battery.isCharging)
        assertEquals(295, system.battery.temperatureTenthsC)
        assertEquals("good", system.battery.health)
        assertEquals(212, system.battery.batteryCycleCount)
        assertEquals(53_687_091_200L, system.storage.freeBytes)
        assertEquals(107_374_182_400L, system.storage.totalBytes)
        // The torch ceiling, the exact-alarm grant, and the battery-opt trio.
        assertEquals(3, system.torchStrengthMaxLevel)
        assertEquals(true, system.canScheduleExactAlarms)
        assertEquals(true, system.isIgnoringBatteryOptimizations)
        assertEquals(false, system.isDeviceInDozeMode)
        assertEquals("UNRESTRICTED", system.batteryOptimizationState)
        // The crash-relaunch guard and the alarm heartbeat telemetry.
        assertEquals(CrashRelaunchTelemetry(crashCount = 1, state = "ARM"), system.crashRelaunch)
        assertEquals(HeartbeatTelemetry(armed = true, misses = 0, tier = "SOFT"), system.heartbeat)
    }

    @Test
    fun `system fixture re-encodes to the fixture map`() {
        // Same fixture-map lockstep over GET /api/system: the torch ceiling,
        // the battery-optimization trio and the crash/heartbeat telemetry
        // blocks must all re-encode (no declared exclusions — see
        // declaredFixtureExclusions).
        val adapter = moshi.adapter(SystemInfo::class.java)
        val system = adapter.fromJson(fixtureFile("system.json").readText())
            ?: error("system.json decode failed")
        assertWireMapMatchesFixture("system.json", adapter.toJson(system))
    }

    @Test
    fun `lenses fixture decodes into LensesResponse`() {
        val lenses = decode<LensesResponse>("lenses.json")
        assertEquals(3, lenses.lenses.size)
        assertEquals(0, lenses.selectedIndex)
        val wide = lenses.lenses[0]
        assertEquals("Wide", wide.label)
        assertEquals("WIDE", wide.kind)
        assertEquals(4.3, wide.focalLength, 0.0)
        assertEquals(true, wide.selected)
        assertNull(wide.zoomRatio)
        val zoom = lenses.lenses[1]
        assertEquals("ZOOM", zoom.kind)
        assertEquals(2.0, zoom.zoomRatio)
        assertEquals(false, zoom.selected)
        assertEquals(true, lenses.lenses[2].isFront)
    }

    @Test
    fun `stream clients fixture decodes into StreamClientsInfo`() {
        val clients = decode<StreamClientsInfo>("stream-clients.json")
        assertEquals(listOf("mjpeg_1"), clients.httpClients)
        assertEquals(1, clients.httpCount)
        assertEquals(1, clients.rtspCount)
        assertEquals(8, clients.maxHttp)
        assertEquals(1, clients.rtspClients.size)
        val rtsp = clients.rtspClients.single()
        assertEquals("3", rtsp.id)
        assertEquals("192.168.1.50:51000", rtsp.remoteAddress)
        assertEquals(1_788_825_600_000L, rtsp.connectedAtMs)
        assertEquals("RTP/AVP/TCP;interleaved", rtsp.transport)
        assertEquals(listOf("video", "audio", "sub"), rtsp.media)
        assertEquals(true, rtsp.playing)
        assertEquals(1234L, rtsp.framesSent)
        assertEquals(2, clients.whepCount)
        assertEquals(1, clients.h264Count)
        assertEquals(3, clients.hlsCount)
        assertEquals(1, clients.rtmpCount)
        assertEquals(0, clients.whipCount)
        assertEquals(1, clients.srtCount)
    }

    @Test
    fun `stream clients fixture re-encodes to the fixture map`() {
        // Same fixture-map lockstep over GET /api/stream/clients: the
        // `rtspClients` entries and every lane count must survive a
        // companion decode→encode round trip (no declared exclusions).
        val adapter = moshi.adapter(StreamClientsInfo::class.java)
        val clients = adapter.fromJson(fixtureFile("stream-clients.json").readText())
            ?: error("stream-clients.json decode failed")
        assertWireMapMatchesFixture("stream-clients.json", adapter.toJson(clients))
    }

    @Test
    fun `detection events fixture decodes into DetectionEventsResponse`() {
        val response = decode<DetectionEventsResponse>("detection-events.json")
        assertEquals(1, response.total)
        val event = response.events.single()
        assertEquals("3f2b8c4e-1a5d-4e6f-9a7b-2c8d0e1f2a3b", event.id)
        assertEquals("motion", event.type)
        assertEquals("lenscast", event.source)
        assertEquals(1_788_825_600_000L, event.timestampMs)
        assertEquals("/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDAAoHBwgHBgoICAgLCgoLDhgQDg0NDh0VFhEYIx8lJCIfIiEmKzcvJik0KSEiMEExNDk7Pj4+JS5ESUM8SDc9Pjv/2wBDAQoLCw4NDhwQEBw7KCIoOzs7Ozs7Ozs7Ozs7Ozs7Ozs7Ozs7Ozs7Ozs7Ozs7Ozs7Ozs7Ozs7Ozs7Ozs7Ozs7Ozv/wAARCADwAUADASIAAhEBAxEB/8QAHwAAAQUBAQEBAQEAAAAAAAAAAAECAwQFBgcICQoL/8QAtRAAAgEDAwIEAwUFBAQAAAF9AQIDAAQRBRIhMUEGE1FhByJxFDKBkaEII0KxwRVS0fAkM2JyggkKFhcYGRolJicoKSo0NTY3ODk6Q0RFRkdISUpTVFVWV1hZWmNkZWZnaGlqc3R1dnd4eXqDhIWGh4iJipKTlJWWl5iZmqKjpKWmp6ipqrKztLW2t7i5usLDxMXGx8jJytLT1NXW19jZ2uHi4+Tl5ufo6erx8vP09fb3+Pn6/8QAHwEAAwEBAQEBAQEBAQAAAAAAAAECAwQFBgcICQoL/8QAtREAAgECBAQDBAcFBAQAAQJ3AAECAxEEBSExBhJBUQdhcRMiMoEIFEKRobHBCSMzUvAVYnLRChYkNOEl8RcYGRomJygpKjU2Nzg5OkNERUZHSElKU1RVVldYWVpjZGVmZ2hpanN0dXZ3eHl6goOEhYaHiImKkpOUlZaXmJmaoqOkpaanqKmqsrO0tba3uLm6wsPExcbHyMnK0tPU1dbX2Nna4uPk5ebn6Onq8vP09fb3+Pn6/9oADAMBAAIRAxEAPwDzOiiiqEFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQB//Z", event.snapshotJpegBase64)
        assertEquals(listOf("recording", "webhook"), event.dispatchedActions)
        assertEquals(listOf("Doorway"), event.zones)
        assertEquals(listOf("person"), event.labels)
        assertEquals(123_456L, event.clipMediaId)
        assertEquals("VID_20260908_10153100.mp4", event.clipFileName)
        // Every clip of the session's recording, the one the pair above names first.
        assertEquals(
            listOf(
                RemoteDetectionEventClip(123_456L, "VID_20260908_10153100.mp4"),
                RemoteDetectionEventClip(123_457L, "VID_20260908_10153800.mp4"),
            ),
            event.clips,
        )
        assertEquals("#/gallery/123456", event.url)
        // The detector's verdict at the trigger, the session's whole run, and the gate's ruling.
        assertEquals(14, event.changedCells)
        assertEquals(13.5f, event.threshold ?: 0f, 0.0f)
        assertEquals(42_000L, event.durationMs)
        assertEquals(63, event.peakChangedCells)
        assertEquals("passed", event.gateOutcome)
        assertEquals("first_frame", event.gateReason)
        assertEquals(0.91f, event.labelScores?.get("person") ?: 0f, 0.0f)
    }

    @Test
    fun `detection stats fixture decodes into DetectionStats`() {
        val stats = decode<DetectionStats>("detection-stats.json")
        assertEquals(6, stats.last24h["motion"])
        assertEquals(2, stats.last24h["sound"])
        assertEquals(1, stats.last7d["tamper"])
        assertEquals(90, stats.allTime["motion"])
        assertEquals(listOf("2026-09-09", "2026-09-10"), stats.perDay.map { it.day })
        assertEquals(5, stats.perDay[0].count)
        assertEquals(123, stats.totalEvents)
        assertEquals("Driveway", stats.topZones.single().label)
        assertEquals(12, stats.topZones.single().count)
        assertEquals(listOf("person", "car"), stats.topLabels.map { it.label })
        // The motion pipeline's own counters, beside the log's.
        assertEquals(MotionCounters(1_788_825_600_000L, 14, 6, 5, 1, 4, 2), stats.motion)
    }

    @Test
    fun `gallery fixture decodes into GalleryResponse`() {
        val gallery = decode<GalleryResponse>("gallery.json")
        assertEquals(42, gallery.total)
        assertEquals(0, gallery.page)
        assertEquals(50, gallery.pageSize)
        assertEquals(true, gallery.hasMore)
        assertEquals(2, gallery.items.size)
        val photo = gallery.items[0]
        assertEquals("PHOTO", photo.type)
        assertEquals("IMG_20260908_10153042.jpg", photo.fileName)
        assertEquals(2_458_624L, photo.fileSizeBytes)
        assertEquals(0L, photo.durationMs)
        assertEquals(false, photo.favorite)
        assertEquals("/api/media/IMG_20260908_10153042.jpg", photo.url)
        assertEquals("/api/media/IMG_20260908_10153042.jpg?download=1", photo.downloadUrl)
        val video = gallery.items[1]
        assertEquals("VIDEO", video.type)
        assertEquals(15_200L, video.durationMs)
    }

    @Test
    fun `recording status fixture decodes into RecordingStatus`() {
        val recording = decode<RecordingStatus>("recording-status.json")
        assertEquals(true, recording.isRecording)
        assertEquals(42, recording.elapsedSeconds)
        assertEquals(true, recording.isScheduled)
        assertEquals(1_788_825_600_000L, recording.scheduledStartTimeMs)
        // The latest post-accept failure rides along the live state.
        assertEquals(
            RemoteRecordingFailure(
                reason = "start_failed",
                detail = "foreground_start_refused",
                atMs = 1_788_825_590_000L,
            ),
            recording.lastFailure,
        )
    }

    @Test
    fun `recording status fixture re-encodes to the fixture map`() {
        // Same fixture-map lockstep over GET /api/recording/status —
        // lastFailure (and its nested reason/detail/atMs) included.
        val adapter = moshi.adapter(RecordingStatus::class.java)
        val recording = adapter.fromJson(fixtureFile("recording-status.json").readText())
            ?: error("recording-status.json decode failed")
        assertWireMapMatchesFixture("recording-status.json", adapter.toJson(recording))
    }

    @Test
    fun `recording sessions fixture decodes into RecordingsResponse`() {
        val recordings = decode<RecordingsResponse>("recording-sessions.json")
        assertEquals(5, recordings.sessions.size)
        assertEquals(
            listOf("manual", "motion", "sound", "continuous", "interval"),
            recordings.sessions.map { it.trigger },
        )
        val session = recordings.sessions[1]
        assertEquals(1_788_825_600_000L, session.startMs)
        assertEquals(1_788_826_500_000L, session.endMs)
        assertEquals("2f8a1c3d-5b6e-4a7c-9d0e-1f2a3b4c5d6e", session.mediaId)
        assertEquals(1_788_850_060_000L, recordings.sessions[2].endMs)
    }

    @Test
    fun `audit log fixture decodes into AuditResponse`() {
        val audit = decode<AuditResponse>("audit-log.json")
        assertEquals(2, audit.total)
        val ok = audit.entries[0]
        assertEquals("PUT /api/settings", ok.action)
        assertEquals("", ok.detail)
        assertEquals("ok", ok.outcome)
        val failed = audit.entries[1]
        assertEquals("login.failed", failed.action)
        assertEquals("192.168.1.20", failed.detail)
        assertEquals("error", failed.outcome)
        assertEquals(1_788_825_540_000L, failed.timestampMs)
    }

    @Test
    fun `a status payload missing the additive fields decodes against older devices`() {
        // The wire-tolerance half of the lockstep: older devices omit the
        // optional blocks/fields (rtmp/whip/srt trio, whepClients, ranges,
        // watchdog), and the client must not crash on them — every optional
        // field folds to its null default.
        val older = """
            {
              "streaming": {
                "isActive": true,
                "url": "http://192.168.1.10:8080/stream",
                "webStreamingEnabled": true,
                "webStreamingActive": true,
                "clientCount": 1,
                "audioEnabled": false,
                "audioUrl": "",
                "rtspEnabled": false,
                "rtspStreamingActive": false,
                "rtspUrl": ""
              },
              "thermal": "NORMAL",
              "camera": "Ready",
              "battery": {"level": 50, "isCharging": false, "isPowerSaveMode": false},
              "torchOn": false,
              "sirenActive": false,
              "zoomRatio": 1.0
            }
        """.trimIndent()
        val status = moshi.adapter(DeviceStatus::class.java).fromJson(older) ?: error("decode failed")
        assertEquals(false, status.torchOn)
        assertEquals(false, status.sirenActive)
        assertNull(status.streaming.whepClients)
        assertNull(status.streaming.srtEnabled)
        assertNull(status.watchdog)
        // The measured lane blocks fold to null too (no encoded stream
        // measured — never a fabricated running verdict).
        assertNull(status.encodedStream)
        assertNull(status.whepStream)
        // The lux pair folds to null too — null sensor verdict reads "no
        // answer", never "no sensor", on a device that predates the fields.
        assertNull(status.illuminanceLux)
        assertNull(status.lightSensorAvailable)
    }

    @Test
    fun `a system payload missing the additive fields decodes against older devices`() {
        // Same wire tolerance on GET /api/system: a device predating the
        // torch ceiling, the battery-optimization trio and the
        // crash/heartbeat telemetry omits them all, and every one folds
        // to null ("no answer") rather than a fabricated verdict.
        val older = """
            {
              "appVersion": "1.0.0",
              "deviceModel": "OldPhone",
              "deviceManufacturer": "Acme",
              "androidVersion": "11",
              "sdkInt": 30,
              "osUptimeMs": 1000,
              "processUptimeMs": 900,
              "battery": {"level": 40, "isCharging": false},
              "storage": {"usedBytes": 1, "quotaBytes": 2, "freeBytes": 3, "totalBytes": 4}
            }
        """.trimIndent()
        val system = moshi.adapter(SystemInfo::class.java).fromJson(older) ?: error("decode failed")
        assertNull(system.torchStrengthMaxLevel)
        assertNull(system.canScheduleExactAlarms)
        assertNull(system.isIgnoringBatteryOptimizations)
        assertNull(system.isDeviceInDozeMode)
        assertNull(system.batteryOptimizationState)
        assertNull(system.crashRelaunch)
        assertNull(system.heartbeat)
    }

    @Test
    fun `a recording status without lastFailure decodes against older devices`() {
        val older = """{"isRecording":false,"elapsedSeconds":0}"""
        val recording = moshi.adapter(RecordingStatus::class.java).fromJson(older)
            ?: error("decode failed")
        assertNull(recording.lastFailure)
        assertNull(recording.isScheduled)
    }
}
