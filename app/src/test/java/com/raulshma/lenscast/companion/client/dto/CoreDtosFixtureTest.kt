package com.raulshma.lenscast.companion.client.dto

import com.raulshma.lenscast.automation.schedule.AutomationActionSpec
import com.raulshma.lenscast.automation.schedule.AutomationConditionSpec
import com.raulshma.lenscast.automation.schedule.AutomationRule
import com.raulshma.lenscast.automation.schedule.AutomationRuleJson
import com.raulshma.lenscast.automation.schedule.AutomationTriggerKind
import com.raulshma.lenscast.capture.model.FlashMode
import com.raulshma.lenscast.capture.model.IntervalCaptureConfig
import com.raulshma.lenscast.capture.model.RecordingConfig
import com.raulshma.lenscast.capture.model.RecordingQuality
import com.raulshma.lenscast.contracttest.fixtureFile
import com.raulshma.lenscast.contracttest.stringAnyMapAdapter
import com.raulshma.lenscast.contracttest.withoutNullObjectMembers
import com.raulshma.lenscast.core.AppJson
import com.raulshma.lenscast.streaming.HttpAuthFilter
import com.raulshma.lenscast.streaming.model.AutomationTestArmRequestDto
import com.raulshma.lenscast.streaming.model.AutomationUpdateRequestDto
import com.raulshma.lenscast.streaming.model.BatchDeleteRequest as ServerBatchDeleteRequest
import com.raulshma.lenscast.streaming.model.LensSelectRequest as ServerLensSelectRequest
import com.raulshma.lenscast.streaming.model.TapFocusRequest as ServerTapFocusRequest
import com.raulshma.lenscast.streaming.model.TorchRequest as ServerTorchRequest
import com.raulshma.lenscast.streaming.model.ZoomRequest as ServerZoomRequest
import com.raulshma.lenscast.streaming.web.AuthWebHandler.AuthConfigDto as ServerAuthConfigDto
import com.raulshma.lenscast.streaming.web.DeterrenceWebHandler.DeterrenceRequest as ServerDeterrenceRequest
import com.squareup.moshi.Moshi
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
 * [RecordingStatus], [StreamClientsInfo] and the auth wire family
 * ([AuthStatusInfo], [AuthSessionInfo], [LoginResponse],
 * [AuthConfigInfo], [AuthSessionsResponse]) are therefore pinned the
 * settings DTOs' way
 * (`SettingsDtosTest`): decode → re-encode → wire-map equality against
 * the fixture ([assertWireMapMatchesFixture]), which fails the moment a
 * fixture key has no companion field to carry it. Those DTOs mirror
 * the full server shape, so the map tests declare NO exclusions today;
 * a fixture key this client deliberately does not model must be added to
 * [declaredFixtureExclusions] with its reason, never subsetted silently
 * (the `CameraFieldCatalog.excludedDomainFields` discipline). Every DTO
 * domain that has a fixture gets a case — the auth probes included,
 * pinned against the byte-exact `auth-status.json` / `auth-session.json`
 * / `auth-login.json` captures (the filter's hand-built strings), the
 * roster against `auth-sessions.json`, and the config against the
 * long-standing `auth-config.json`. The ApiWrappers response family
 * ([CommandResponse], [DetectionTestResponse], [BatchDeleteResponse],
 * [IntervalCaptureStatus]) and the AutomationDtos top level
 * ([RemoteAutomationState], [RemoteAutomationTestResponse]) joined them
 * the same way — the automation document through [AutomationRuleJson]'s
 * Moshi (the only instance that speaks the rule enums' wire ids), with
 * its read-only `catalog`/`triggers`/`conditions`/`limits` blocks as the
 * one declared exclusion (see [declaredFixtureExclusions]). The lens,
 * detection-event/stats, gallery, recording-session and audit-log
 * response mirrors ([LensesResponse], [DetectionEventsResponse],
 * [DetectionStats], [GalleryResponse], [RecordingsResponse],
 * [AuditResponse]) joined them the same way — nested clips/labels,
 * gallery items and audit entries included — each with empty declared
 * exclusions. The five command-envelope fixtures (camera-reset-response,
 * system-restart-response, recording-start-response, stream-action-response,
 * capture-response) decode through the same [CommandResponse] superset
 * minus its declared drops (see [declaredFixtureExclusions]):
 * `verdict`/`mode`/`step` are deliberately not modelled companion-side,
 * while the consumed `reason`/`hint`/`url`/`isActive`/`fileName` fields
 * round-trip.
 *
 * Request bodies have no served fixtures anywhere, so they are pinned
 * the other way round below: a populated SERVER DTO instance encodes,
 * the companion DTO decodes it, and object + wire-map equality (minus
 * the server-only keys each body deliberately subsets) must hold —
 * importing the server DTOs here is test-only lockstep, never a
 * production dependency of the companion client.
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
     * Empty for every pinned fixture except `automation.json` and the
     * command-envelope fixtures:
     * [DeviceStatus], [SystemInfo], [RecordingStatus], [StreamClientsInfo],
     * the auth DTOs, the ApiWrappers/AutomationDtos response mirrors
     * ([CommandResponse], [DetectionTestResponse], [BatchDeleteResponse],
     * [IntervalCaptureStatus], [RemoteAutomationTestResponse]) and the
     * lens/detection/gallery/recording-session/audit mirrors
     * ([LensesResponse], [DetectionEventsResponse], [DetectionStats],
     * [GalleryResponse], [RecordingsResponse], [AuditResponse]) mirror the
     * full server shape
     * (status `encodedStream`/`whepStream`, system battery-opt/torch/
     * crash/heartbeat telemetry, recording `lastFailure`, the
     * stream-clients roster/`rtspClients`/lane counts, the auth
     * probe/config/roster fields, lens `kind`/`zoomRatio`, detection
     * event `clips`/`labelScores` and the `motion` counters, gallery
     * item thumbnail/download URLs, recording-session `mediaId`, and
     * audit `detail`/`outcome` included), so
     * the wire-map assertions below compare against the unsubsetted
     * fixture documents. `automation.json`'s `catalog`/`triggers`/
     * `conditions`/`limits` blocks are the deliberate exclusion:
     * [RemoteAutomationState] does not mirror the device-published
     * read-only catalogs/limits (AutomationDtos KDoc — the companion
     * editor renders from the app's own catalogs and never sends them
     * back), so Moshi ignores those four members on decode. The envelope
     * drops are [CommandResponse]'s deliberate subset: `camera-reset-
     * response.json`'s `verdict` and `system-restart-response.json`'s
     * `mode`/`step` are not modelled companion-side (the companion
     * consumes only `success`/`error`/`reason`/`hint`/`url`/`isActive`/
     * `fileName` — the restart fixture's refusal variant carries neither
     * `mode` nor `step`, but both are declared here so a serving variant
     * that carries them is a named drop, never a silent subset).
     */
    private val declaredFixtureExclusions: Map<String, Set<String>> = mapOf(
        "status.json" to emptySet(),
        "system.json" to emptySet(),
        "lenses.json" to emptySet(),
        "recording-status.json" to emptySet(),
        "stream-clients.json" to emptySet(),
        "detection-events.json" to emptySet(),
        "detection-stats.json" to emptySet(),
        "gallery.json" to emptySet(),
        "recording-sessions.json" to emptySet(),
        "audit-log.json" to emptySet(),
        "auth-status.json" to emptySet(),
        "auth-session.json" to emptySet(),
        "auth-login.json" to emptySet(),
        "auth-config.json" to emptySet(),
        "auth-sessions.json" to emptySet(),
        "interval-capture-status.json" to emptySet(),
        "detection-test.json" to emptySet(),
        "command-response.json" to emptySet(),
        "camera-reset-response.json" to setOf("verdict"),
        "system-restart-response.json" to setOf("mode", "step"),
        "recording-start-response.json" to emptySet(),
        "stream-action-response.json" to emptySet(),
        "capture-response.json" to emptySet(),
        "batch-delete-response.json" to emptySet(),
        "automation-test.json" to emptySet(),
        "automation.json" to setOf("catalog", "triggers", "conditions", "limits"),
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

    /**
     * The request-body twin of [assertWireMapMatchesFixture]: a populated
     * SERVER DTO's wire map (declared server-only [excludedKeys] removed —
     * the fields a companion body deliberately subsets, named per test)
     * vs the companion DTO's re-encoded wire map, after the server JSON
     * decoded to exactly [expected]. Requests ride no served fixture, so
     * the server instance IS the fixture source here.
     */
    private fun <T> assertCompanionDecodesServerRequest(
        serverJson: String,
        companionClass: Class<T>,
        expected: T,
        excludedKeys: Set<String> = emptySet(),
        moshiInstance: Moshi = moshi,
    ) {
        val adapter = moshiInstance.adapter(companionClass)
        val decoded = adapter.fromJson(serverJson)
            ?: error("Server request JSON decoded to null through the companion DTO")
        assertEquals("Companion request DTO does not decode the server body field-by-field", expected, decoded)
        @Suppress("UNCHECKED_CAST")
        val expectedMap = stringAnyMapAdapter.fromJson(serverJson) as MutableMap<String, Any?>
        excludedKeys.forEach { key -> expectedMap.remove(key) }
        assertEquals(
            "Re-encoded companion request DTO does not match the server body " +
                "(a companion field is missing, renamed, or retyped — or a server-only " +
                "key needs declaring in this test's excludedKeys with its reason)",
            expectedMap,
            stringAnyMapAdapter.fromJson(adapter.toJson(decoded)),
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
    fun `lenses fixture re-encodes to the fixture map`() {
        // Same fixture-map lockstep over GET /api/camera/lenses: every
        // LensInfo key (`kind`/`zoomRatio` included; lenses without a
        // zoom ratio omit the null member) must survive a companion
        // decode→encode round trip (no declared exclusions).
        val adapter = moshi.adapter(LensesResponse::class.java)
        val lenses = adapter.fromJson(fixtureFile("lenses.json").readText())
            ?: error("lenses.json decode failed")
        assertWireMapMatchesFixture("lenses.json", adapter.toJson(lenses))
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
        // Each viewer's address by its id (issue #41) — no port on this lane.
        assertEquals(mapOf("mjpeg_1" to "192.0.2.10"), clients.httpClientAddresses)
    }

    @Test
    fun `stream clients fixture re-encodes to the fixture map`() {
        // Same fixture-map lockstep over GET /api/stream/clients: the
        // `rtspClients` entries, every lane count, and the viewers'
        // addresses must survive a companion decode→encode round trip (no
        // declared exclusions).
        val adapter = moshi.adapter(StreamClientsInfo::class.java)
        val clients = adapter.fromJson(fixtureFile("stream-clients.json").readText())
            ?: error("stream-clients.json decode failed")
        assertWireMapMatchesFixture("stream-clients.json", adapter.toJson(clients))
    }

    @Test
    fun `detection events fixture decodes into DetectionEventsResponse`() {
        val response = decode<DetectionEventsResponse>("detection-events.json")
        // The fixture page is one loaded event of a two-event filtered log:
        // one unread retained, and the cursor anchor names the loaded row.
        assertEquals(2, response.total)
        assertEquals(1, response.unread)
        assertEquals("3f2b8c4e-1a5d-4e6f-9a7b-2c8d0e1f2a3b", response.nextBeforeId)
        val event = response.events.single()
        assertEquals("3f2b8c4e-1a5d-4e6f-9a7b-2c8d0e1f2a3b", event.id)
        assertEquals("motion", event.type)
        assertEquals("lenscast", event.source)
        assertEquals(1_788_825_600_000L, event.timestampMs)
        assertEquals("/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDAAoHBwgHBgoICAgLCgoLDhgQDg0NDh0VFhEYIx8lJCIfIiEmKzcvJik0KSEiMEExNDk7Pj4+JS5ESUM8SDc9Pjv/2wBDAQoLCw4NDhwQEBw7KCIoOzs7Ozs7Ozs7Ozs7Ozs7Ozs7Ozs7Ozs7Ozs7Ozs7Ozs7Ozs7Ozs7Ozs7Ozs7Ozs7Ozv/wAARCADwAUADASIAAhEBAxEB/8QAHwAAAQUBAQEBAQEAAAAAAAAAAAECAwQFBgcICQoL/8QAtRAAAgEDAwIEAwUFBAQAAAF9AQIDAAQRBRIhMUEGE1FhByJxFDKBkaEII0KxwRVS0fAkM2JyggkKFhcYGRolJicoKSo0NTY3ODk6Q0RFRkdISUpTVFVWV1hZWmNkZWZnaGlqc3R1dnd4eXqDhIWGh4iJipKTlJWWl5iZmqKjpKWmp6ipqrKztLW2t7i5usLDxMXGx8jJytLT1NXW19jZ2uHi4+Tl5ufo6erx8vP09fb3+Pn6/8QAHwEAAwEBAQEBAQEBAQAAAAAAAAECAwQFBgcICQoL/8QAtREAAgECBAQDBAcFBAQAAQJ3AAECAxEEBSExBhJBUQdhcRMiMoEIFEKRobHBCSMzUvAVYnLRChYkNOEl8RcYGRomJygpKjU2Nzg5OkNERUZHSElKU1RVVldYWVpjZGVmZ2hpanN0dXZ3eHl6goOEhYaHiImKkpOUlZaXmJmaoqOkpaanqKmqsrO0tba3uLm6wsPExcbHyMnK0tPU1dbX2Nna4uPk5ebn6Onq8vP09fb3+Pn6/9oADAMBAAIRAxEAPwDzOiiiqEFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQAUUUUAFFFFABRRRQB//Z", event.snapshotJpegBase64)
        assertEquals(listOf("recording", "photo", "webhook"), event.dispatchedActions)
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
        // The photo the event took: its gallery entry id (not a MediaStore number) and its name.
        assertEquals("9c1d6e72-3b40-4f8a-8d17-5e6f4a2b9c0d", event.photoId)
        assertEquals("IMG_20260908_10153000.jpg", event.photoFileName)
        assertEquals("#/gallery/123456", event.url)
        // The detector's verdict at the trigger, the session's whole run, and the gate's ruling.
        assertEquals(14, event.changedCells)
        assertEquals(13.5f, event.threshold ?: 0f, 0.0f)
        assertEquals(42_000L, event.durationMs)
        assertEquals(63, event.peakChangedCells)
        assertEquals("passed", event.gateOutcome)
        assertEquals("first_frame", event.gateReason)
        assertEquals(0.91f, event.labelScores?.get("person") ?: 0f, 0.0f)
        // The detector's metric and the triage stamp ride the same row.
        assertEquals(42.5, event.value ?: 0.0, 0.0)
        assertEquals(1_788_825_660_000L, event.acknowledgedAtMs)
    }

    @Test
    fun `detection events fixture re-encodes to the fixture map`() {
        // Same fixture-map lockstep over GET /api/detection/events: the
        // nested `clips` entries and `labelScores` map included, every
        // event key must survive a companion decode→encode round trip
        // (no declared exclusions).
        val adapter = moshi.adapter(DetectionEventsResponse::class.java)
        val response = adapter.fromJson(fixtureFile("detection-events.json").readText())
            ?: error("detection-events.json decode failed")
        assertWireMapMatchesFixture("detection-events.json", adapter.toJson(response))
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
    fun `detection stats fixture re-encodes to the fixture map`() {
        // Same fixture-map lockstep over GET /api/detection/stats: the
        // per-day/top-zone/top-label rows and the nested `motion`
        // counters block included (no declared exclusions).
        val adapter = moshi.adapter(DetectionStats::class.java)
        val stats = adapter.fromJson(fixtureFile("detection-stats.json").readText())
            ?: error("detection-stats.json decode failed")
        assertWireMapMatchesFixture("detection-stats.json", adapter.toJson(stats))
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
    fun `gallery fixture re-encodes to the fixture map`() {
        // Same fixture-map lockstep over GET /api/gallery: every item
        // key (thumbnail/download URLs included) must survive a
        // companion decode→encode round trip (no declared exclusions).
        val adapter = moshi.adapter(GalleryResponse::class.java)
        val gallery = adapter.fromJson(fixtureFile("gallery.json").readText())
            ?: error("gallery.json decode failed")
        assertWireMapMatchesFixture("gallery.json", adapter.toJson(gallery))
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
    fun `recording sessions fixture re-encodes to the fixture map`() {
        // Same fixture-map lockstep over GET /api/recordings/sessions:
        // every session key (`mediaId` included) must survive a
        // companion decode→encode round trip (no declared exclusions).
        val adapter = moshi.adapter(RecordingsResponse::class.java)
        val recordings = adapter.fromJson(fixtureFile("recording-sessions.json").readText())
            ?: error("recording-sessions.json decode failed")
        assertWireMapMatchesFixture("recording-sessions.json", adapter.toJson(recordings))
    }

    @Test
    fun `audit log fixture decodes into AuditResponse`() {
        val audit = decode<AuditResponse>("audit-log.json")
        // Two loaded entries of a three-entry filtered trail, cursor open.
        assertEquals(3, audit.total)
        assertEquals("9b2f8c1d-3a4e-4f5a-8b9c-0d1e2f3a4b5c", audit.nextBeforeId)
        assertEquals(2, audit.entries.size)
        val ok = audit.entries[0]
        assertEquals("PUT /api/settings", ok.action)
        assertEquals("", ok.detail)
        assertEquals("ok", ok.outcome)
        assertEquals("192.0.2.10", ok.remoteIp)
        assertEquals("7c9e6679-7425-40de-944b-e07fc1f90ae7", ok.id)
        assertEquals("session", ok.actorKind)
        assertEquals("admin", ok.role)
        assertEquals("3f9a1c2e5b7d", ok.sessionPrefix)
        val failed = audit.entries[1]
        assertEquals("login.failed", failed.action)
        assertEquals("", failed.detail)
        assertEquals("error", failed.outcome)
        assertEquals("198.51.100.25", failed.remoteIp)
        assertEquals(1_788_825_540_000L, failed.timestampMs)
    }

    @Test
    fun `audit log fixture re-encodes to the fixture map`() {
        // Same fixture-map lockstep over GET /api/audit: every entry key
        // (the empty-string `detail` included) must survive a companion
        // decode→encode round trip (no declared exclusions).
        val adapter = moshi.adapter(AuditResponse::class.java)
        val audit = adapter.fromJson(fixtureFile("audit-log.json").readText())
            ?: error("audit-log.json decode failed")
        assertWireMapMatchesFixture("audit-log.json", adapter.toJson(audit))
    }

    // ── the auth wire family ──
    // The three probe fixtures are byte-exact captures of the server
    // filter's hand-built strings (HttpAuthFilterTest pins them there);
    // these cases pin the companion mirrors against the same documents.

    @Test
    fun `auth status fixture decodes into AuthStatusInfo`() {
        val status = decode<AuthStatusInfo>("auth-status.json")
        assertEquals(true, status.required)
        // The disabled variant rides the same single key.
        val disabled = moshi.adapter(AuthStatusInfo::class.java).fromJson("""{"required":false}""")!!
        assertEquals(false, disabled.required)
    }

    @Test
    fun `auth status fixture re-encodes to the fixture map`() {
        val adapter = moshi.adapter(AuthStatusInfo::class.java)
        val status = adapter.fromJson(fixtureFile("auth-status.json").readText())
            ?: error("auth-status.json decode failed")
        assertWireMapMatchesFixture("auth-status.json", adapter.toJson(status))
    }

    @Test
    fun `auth session fixture decodes into AuthSessionInfo`() {
        val session = decode<AuthSessionInfo>("auth-session.json")
        assertEquals(true, session.authenticated)
        assertEquals("admin", session.role)
        // The unauthenticated variant carries no role.
        val anonymous = moshi.adapter(AuthSessionInfo::class.java).fromJson("""{"authenticated":false}""")!!
        assertEquals(false, anonymous.authenticated)
        assertNull(anonymous.role)
    }

    @Test
    fun `auth session fixture re-encodes to the fixture map`() {
        val adapter = moshi.adapter(AuthSessionInfo::class.java)
        val session = adapter.fromJson(fixtureFile("auth-session.json").readText())
            ?: error("auth-session.json decode failed")
        assertWireMapMatchesFixture("auth-session.json", adapter.toJson(session))
    }

    @Test
    fun `auth login fixture decodes into LoginResponse`() {
        val login = decode<LoginResponse>("auth-login.json")
        assertEquals(true, login.success)
        assertEquals("admin", login.role)
        // The auth-off answer carries required instead of a role (and no
        // success — the DTO's false default folds it).
        assertNull(login.required)
        val notRequired = moshi.adapter(LoginResponse::class.java).fromJson("""{"required":false}""")!!
        assertEquals(false, notRequired.required)
        assertEquals(false, notRequired.success)
    }

    @Test
    fun `auth login fixture re-encodes to the fixture map`() {
        val adapter = moshi.adapter(LoginResponse::class.java)
        val login = adapter.fromJson(fixtureFile("auth-login.json").readText())
            ?: error("auth-login.json decode failed")
        assertWireMapMatchesFixture("auth-login.json", adapter.toJson(login))
    }

    @Test
    fun `auth config fixture decodes into AuthConfigInfo`() {
        val config = decode<AuthConfigInfo>("auth-config.json")
        assertEquals(true, config.enabled)
        assertEquals("dash", config.username)
        assertEquals("", config.password)
        assertEquals(true, config.viewerEnabled)
        assertEquals("viewer", config.viewerUsername)
        assertEquals("", config.viewerPassword)
        assertEquals(true, config.viewerConfigured)
        assertEquals(true, config.sessionsExpire)
        assertEquals(false, config.viewerSessionsExpire)
        assertEquals(true, config.trustForwardedClientIp)
    }

    @Test
    fun `auth config fixture re-encodes to the fixture map`() {
        val adapter = moshi.adapter(AuthConfigInfo::class.java)
        val config = adapter.fromJson(fixtureFile("auth-config.json").readText())
            ?: error("auth-config.json decode failed")
        assertWireMapMatchesFixture("auth-config.json", adapter.toJson(config))
    }

    @Test
    fun `auth sessions fixture decodes into AuthSessionsResponse`() {
        val sessions = decode<AuthSessionsResponse>("auth-sessions.json")
        assertEquals(2, sessions.count)
        assertEquals(2, sessions.sessions.size)
        val admin = sessions.sessions[0]
        assertEquals("3f9a1c2e5b7d", admin.tokenPrefix)
        assertEquals(1_788_825_600_000L, admin.expiresAtMs)
        assertEquals("admin", admin.role)
        assertEquals("192.0.2.10", admin.remoteIp)
        val viewer = sessions.sessions[1]
        assertEquals("7b4d8e019a6c", viewer.tokenPrefix)
        // Minted for an account whose sessions never run out (issue #41).
        assertNull(viewer.expiresAtMs)
        assertEquals("viewer", viewer.role)
        assertEquals("198.51.100.25", viewer.remoteIp)
    }

    @Test
    fun `auth sessions fixture re-encodes to the fixture map`() {
        val adapter = moshi.adapter(AuthSessionsResponse::class.java)
        val sessions = adapter.fromJson(fixtureFile("auth-sessions.json").readText())
            ?: error("auth-sessions.json decode failed")
        assertWireMapMatchesFixture("auth-sessions.json", adapter.toJson(sessions))
    }

    // ── the ApiWrappers / AutomationDtos response family ──
    // Each case decodes its web/contract fixture through the companion
    // mirror and re-encodes it to the fixture map (declared exclusions
    // applied), so a server rename/retype that the all-defaults fields
    // would otherwise fold silently fails here instead.

    @Test
    fun `interval capture status fixture decodes and re-encodes to the fixture map`() {
        val adapter = moshi.adapter(IntervalCaptureStatus::class.java)
        val status = adapter.fromJson(fixtureFile("interval-capture-status.json").readText())
            ?: error("interval-capture-status.json decode failed")
        assertTrue(status.isRunning)
        assertEquals(12, status.completedCaptures)
        assertWireMapMatchesFixture("interval-capture-status.json", adapter.toJson(status))
    }

    @Test
    fun `detection test fixture decodes and re-encodes to the fixture map`() {
        val adapter = moshi.adapter(DetectionTestResponse::class.java)
        val test = adapter.fromJson(fixtureFile("detection-test.json").readText())
            ?: error("detection-test.json decode failed")
        assertTrue(test.success)
        assertEquals(listOf("webhook", "mqtt", "notify"), test.dispatchedActions)
        assertWireMapMatchesFixture("detection-test.json", adapter.toJson(test))
    }

    @Test
    fun `command response fixture decodes and re-encodes to the fixture map`() {
        // command-response.json is the server SuccessResponse refusal
        // instance (success:false + error) — the union shape CommandResponse
        // supersets; the bare `{"success":true}` answer rides along below.
        val adapter = moshi.adapter(CommandResponse::class.java)
        val refused = adapter.fromJson(fixtureFile("command-response.json").readText())
            ?: error("command-response.json decode failed")
        assertEquals(false, refused.success)
        assertEquals("Invalid auth config", refused.error)
        assertNull(refused.reason)
        assertNull(refused.hint)
        assertNull(refused.url)
        assertNull(refused.isActive)
        assertNull(refused.fileName)
        assertWireMapMatchesFixture("command-response.json", adapter.toJson(refused))

        val bare = adapter.fromJson("""{"success":true}""")!!
        assertTrue(bare.success)
        assertNull(bare.error)
    }

    @Test
    fun `command envelope fixtures decode and re-encode to the fixture maps minus the declared drops`() {
        // The five command envelopes all ride the CommandResponse superset:
        // the consumed fields (reason/hint/url/isActive/fileName) must
        // round-trip, while verdict (camera-reset) and mode/step
        // (system-restart) are the declared drops in
        // declaredFixtureExclusions — deliberately not modelled
        // companion-side, so Moshi ignores them on decode.
        val adapter = moshi.adapter(CommandResponse::class.java)

        val reset = adapter.fromJson(fixtureFile("camera-reset-response.json").readText())
            ?: error("camera-reset-response.json decode failed")
        assertEquals(false, reset.success)
        assertEquals("reboot_required", reset.reason)
        assertEquals("Restart the phone to recover the camera", reset.hint)
        assertWireMapMatchesFixture("camera-reset-response.json", adapter.toJson(reset))

        val restart = adapter.fromJson(fixtureFile("system-restart-response.json").readText())
            ?: error("system-restart-response.json decode failed")
        assertEquals(false, restart.success)
        assertEquals("exact_alarm_not_granted", restart.reason)
        assertEquals(
            "Grant LensCast the Alarms & reminders permission in the device settings, then retry the restart.",
            restart.hint,
        )
        assertWireMapMatchesFixture("system-restart-response.json", adapter.toJson(restart))

        val recordingStart = adapter.fromJson(fixtureFile("recording-start-response.json").readText())
            ?: error("recording-start-response.json decode failed")
        assertEquals(false, recordingStart.success)
        assertEquals("recording_active", recordingStart.reason)
        assertEquals("A recording is already running", recordingStart.hint)
        assertWireMapMatchesFixture("recording-start-response.json", adapter.toJson(recordingStart))

        val streamAction = adapter.fromJson(fixtureFile("stream-action-response.json").readText())
            ?: error("stream-action-response.json decode failed")
        assertTrue(streamAction.success)
        assertEquals(true, streamAction.isActive)
        assertEquals("http://192.168.1.10:8080/stream", streamAction.url)
        assertWireMapMatchesFixture("stream-action-response.json", adapter.toJson(streamAction))

        val capture = adapter.fromJson(fixtureFile("capture-response.json").readText())
            ?: error("capture-response.json decode failed")
        assertTrue(capture.success)
        assertEquals("IMG_20260908_10153042.jpg", capture.fileName)
        assertWireMapMatchesFixture("capture-response.json", adapter.toJson(capture))
    }

    @Test
    fun `batch delete fixture decodes and re-encodes to the fixture map`() {
        val adapter = moshi.adapter(BatchDeleteResponse::class.java)
        val response = adapter.fromJson(fixtureFile("batch-delete-response.json").readText())
            ?: error("batch-delete-response.json decode failed")
        assertTrue(response.success)
        assertEquals(
            listOf("IMG_20260908_10153042.jpg", "VID_20260908_10201518.mp4"),
            response.deleted,
        )
        assertWireMapMatchesFixture("batch-delete-response.json", adapter.toJson(response))
    }

    @Test
    fun `automation test fixture decodes and re-encodes to the fixture map`() {
        val adapter = moshi.adapter(RemoteAutomationTestResponse::class.java)
        val test = adapter.fromJson(fixtureFile("automation-test.json").readText())
            ?: error("automation-test.json decode failed")
        assertTrue(test.success)
        assertEquals("0b1e2d3c-4a5b-6c7d-8e9f-0a1b2c3d4e5f", test.armedRuleId)
        assertNull(test.error)
        assertWireMapMatchesFixture("automation-test.json", adapter.toJson(test))

        // The failed-arm variant carries error instead of an armed id.
        val failed = adapter.fromJson("""{"success":false,"error":"unknown rule"}""")!!
        assertEquals(false, failed.success)
        assertEquals("unknown rule", failed.error)
        assertNull(failed.armedRuleId)
    }

    @Test
    fun `automation fixture decodes and re-encodes to the fixture map minus the declared catalog exclusions`() {
        // automation.json is the full GET document; RemoteAutomationState
        // deliberately does not mirror catalog/triggers/conditions/limits
        // (declaredFixtureExclusions), so the wire-map compares against
        // the fixture minus exactly those four blocks. The rule graph
        // rides AutomationRuleJson — plain AppJson would emit enum NAMES.
        val adapter = AutomationRuleJson.moshi.adapter(RemoteAutomationState::class.java)
        val state = adapter.fromJson(fixtureFile("automation.json").readText())
            ?: error("automation.json decode failed")
        assertTrue(state.enabled)
        assertEquals(2, state.rules.size)
        val sunrise = state.rules[0]
        assertEquals("1f0a9c2e-4b7d-4e8a-9c3f-6d5b8a7e2c41", sunrise.id)
        assertEquals("Weekday sunrise", sunrise.name)
        assertEquals(AutomationTriggerKind.TIME_OF_DAY, sunrise.triggerType)
        assertEquals(1_793_862_000_000L, sunrise.lastFiredAt)
        assertEquals("Night motion deterrent", state.rules[1].name)
        assertEquals(AutomationTriggerKind.MOTION_DETECTED, state.rules[1].triggerType)
        assertNull(state.rules[1].lastFiredAt)
        // The fixture carries no armed test (the key is omitted = null).
        assertNull(state.testArmedRuleId)
        assertWireMapMatchesFixture("automation.json", adapter.toJson(state))

        // The armed variant rides the same document with the id present.
        val armed = adapter.fromJson("""{"enabled":true,"rules":[],"testArmedRuleId":"rule-1"}""")!!
        assertEquals("rule-1", armed.testArmedRuleId)
    }

    // ── request bodies: server instance encodes, companion decodes ──
    // No served fixture exists for a request shape, so each body below
    // encodes a populated server DTO instance and asserts the companion
    // DTO decodes it field-by-field (object + wire-map equality, minus
    // the server-only keys that body deliberately subsets).

    @Test
    fun `login request encodes to the server login reader's flat pair`() {
        // The server has no Moshi login DTO (HttpAuthFilter's hand reader
        // parses the flat pair), so the direction flips: the companion
        // body must parse back through the real reader.
        val json = moshi.adapter(LoginRequest::class.java)
            .toJson(LoginRequest(username = "dash", password = "secret"))
        assertEquals(
            HttpAuthFilter.LoginCredentials(username = "dash", password = "secret"),
            HttpAuthFilter.parseLoginCredentials(json.toByteArray()),
        )
    }

    @Test
    fun `torch request body decodes field-by-field`() {
        // Server TorchRequest.enabled is nullable (absent = the handler's
        // 400); the companion always sends it.
        val serverJson = moshi.adapter(ServerTorchRequest::class.java)
            .toJson(ServerTorchRequest(enabled = true))
        assertCompanionDecodesServerRequest(serverJson, TorchRequest::class.java, TorchRequest(enabled = true))
    }

    @Test
    fun `zoom request body decodes field-by-field`() {
        // The server's legacy `ratio` alias stays server-only: the
        // companion sends the canonical `zoomRatio` the handler prefers.
        val serverJson = moshi.adapter(ServerZoomRequest::class.java)
            .toJson(ServerZoomRequest(zoomRatio = 2.5))
        assertCompanionDecodesServerRequest(serverJson, ZoomRequest::class.java, ZoomRequest(zoomRatio = 2.5))
    }

    @Test
    fun `focus request body decodes field-by-field`() {
        val serverJson = moshi.adapter(ServerTapFocusRequest::class.java)
            .toJson(ServerTapFocusRequest(x = 0.25, y = 0.75))
        assertCompanionDecodesServerRequest(serverJson, FocusRequest::class.java, FocusRequest(x = 0.25, y = 0.75))
    }

    @Test
    fun `lens select request body decodes field-by-field`() {
        val serverJson = moshi.adapter(ServerLensSelectRequest::class.java)
            .toJson(ServerLensSelectRequest(index = 2))
        assertCompanionDecodesServerRequest(serverJson, LensSelectRequest::class.java, LensSelectRequest(index = 2))
    }

    @Test
    fun `siren request body decodes field-by-field`() {
        // The wire field is `siren` on both sides (never `on`).
        val serverJson = moshi.adapter(ServerDeterrenceRequest::class.java)
            .toJson(ServerDeterrenceRequest(siren = true))
        assertCompanionDecodesServerRequest(serverJson, SirenRequest::class.java, SirenRequest(siren = true))
    }

    @Test
    fun `batch delete request body decodes field-by-field`() {
        val serverJson = moshi.adapter(ServerBatchDeleteRequest::class.java)
            .toJson(ServerBatchDeleteRequest(ids = listOf("a", "b")))
        assertCompanionDecodesServerRequest(
            serverJson,
            BatchDeleteRequest::class.java,
            BatchDeleteRequest(ids = listOf("a", "b")),
        )
    }

    @Test
    fun `recording start request body decodes field-by-field and omissions take the server defaults`() {
        // Server RecordingConfig also carries trigger/preRollSeconds/
        // usePreRollMuxer — provenance/buffer internals the companion never
        // sends (declared exclusions); quality rides its enum NAME, which
        // is the companion String's spelling.
        val serverJson = moshi.adapter(RecordingConfig::class.java).toJson(
            RecordingConfig(
                durationSeconds = 600,
                repeatIntervalSeconds = 30,
                quality = RecordingQuality.MEDIUM,
                includeAudio = false,
                startTimeMs = 1_788_825_600_000L,
            ),
        )
        assertCompanionDecodesServerRequest(
            serverJson,
            RecordingStartRequest::class.java,
            RecordingStartRequest(
                durationSeconds = 600,
                repeatIntervalSeconds = 30,
                quality = "MEDIUM",
                includeAudio = false,
                startTimeMs = 1_788_825_600_000L,
            ),
            excludedKeys = setOf("trigger", "preRollSeconds", "usePreRollMuxer"),
        )

        // All-null companion body omits every key: the server defaults apply.
        val omitted = moshi.adapter(RecordingStartRequest::class.java).toJson(RecordingStartRequest())
        val serverDefaults = moshi.adapter(RecordingConfig::class.java).fromJson(omitted)!!
        assertEquals("{}", omitted)
        assertEquals(0L, serverDefaults.durationSeconds)
        assertEquals(RecordingQuality.HIGH, serverDefaults.quality)
        assertEquals(true, serverDefaults.includeAudio)
        assertNull(serverDefaults.startTimeMs)
    }

    @Test
    fun `interval capture start request body decodes field-by-field and omissions take the server defaults`() {
        // intervalSeconds is Long server-side and Int companion-side — the
        // same JSON number either way; flashMode rides the enum name.
        val serverJson = moshi.adapter(IntervalCaptureConfig::class.java).toJson(
            IntervalCaptureConfig(intervalSeconds = 30L, totalCaptures = 50, flashMode = FlashMode.AUTO),
        )
        assertCompanionDecodesServerRequest(
            serverJson,
            IntervalCaptureStartRequest::class.java,
            IntervalCaptureStartRequest(intervalSeconds = 30, totalCaptures = 50, flashMode = "AUTO"),
        )

        val omitted = moshi.adapter(IntervalCaptureStartRequest::class.java)
            .toJson(IntervalCaptureStartRequest(intervalSeconds = 30))
        val serverDefaults = moshi.adapter(IntervalCaptureConfig::class.java).fromJson(omitted)!!
        assertEquals(30L, serverDefaults.intervalSeconds)
        assertEquals(100, serverDefaults.totalCaptures)
        assertEquals(FlashMode.OFF, serverDefaults.flashMode)
    }

    @Test
    fun `auth config put request body decodes field-by-field and omitted passwords read as empty`() {
        // Server AuthConfigDto also carries viewerConfigured (response-only
        // derived flag, never read on PUT — declared exclusion), the two
        // expiry flags (issue #41) and the forwarded-address trust (issue
        // #41 follow-up). The companion's PUT deliberately never
        // sets those: left out, the device keeps the stored value, so an
        // echo of a GET that has since gone stale cannot undo a dashboard's
        // change. A null companion password is omitted and decodes
        // server-side as "" (keep the stored hash), the write-only-secret
        // contract.
        val serverJson = moshi.adapter(ServerAuthConfigDto::class.java).toJson(
            ServerAuthConfigDto(
                enabled = true,
                username = "dash",
                password = "secret",
                viewerEnabled = true,
                viewerUsername = "viewer",
                viewerPassword = "viewsecret",
                viewerConfigured = true,
                sessionsExpire = false,
                viewerSessionsExpire = false,
                trustForwardedClientIp = true,
            ),
        )
        assertCompanionDecodesServerRequest(
            serverJson,
            AuthConfigPutRequest::class.java,
            AuthConfigPutRequest(
                enabled = true,
                username = "dash",
                password = "secret",
                viewerEnabled = true,
                viewerUsername = "viewer",
                viewerPassword = "viewsecret",
            ),
            excludedKeys = setOf(
                "viewerConfigured",
                "sessionsExpire",
                "viewerSessionsExpire",
                "trustForwardedClientIp",
            ),
        )

        val omitted = moshi.adapter(AuthConfigPutRequest::class.java).toJson(
            AuthConfigPutRequest(
                enabled = true,
                username = "dash",
                password = null,
                viewerEnabled = true,
                viewerUsername = "viewer",
                viewerPassword = null,
            ),
        )
        val serverRead = moshi.adapter(ServerAuthConfigDto::class.java).fromJson(omitted)!!
        assertEquals("", serverRead.password)
        assertEquals("", serverRead.viewerPassword)
        assertEquals(false, serverRead.viewerConfigured)
        // No expiry flag rides a companion write: the device keeps its own.
        assertNull(serverRead.sessionsExpire)
        assertNull(serverRead.viewerSessionsExpire)
    }

    @Test
    fun `automation update request body decodes field-by-field through the rule-graph Moshi`() {
        val rule = AutomationRule(
            id = "rule-1",
            name = "Morning torch",
            enabled = true,
            triggerType = AutomationTriggerKind.TIME_OF_DAY,
            minuteOfDay = 420,
            daysMask = 31,
            conditions = listOf(AutomationConditionSpec(type = "charging", params = mapOf("charging" to "true"))),
            actions = listOf(AutomationActionSpec(type = "torch", params = mapOf("enabled" to "true"))),
        )
        val serverJson = AutomationRuleJson.moshi.adapter(AutomationUpdateRequestDto::class.java)
            .toJson(AutomationUpdateRequestDto(enabled = true, rules = listOf(rule)))
        assertCompanionDecodesServerRequest(
            serverJson,
            RemoteAutomationUpdateRequest::class.java,
            RemoteAutomationUpdateRequest(enabled = true, rules = listOf(rule)),
            moshiInstance = AutomationRuleJson.moshi,
        )
    }

    @Test
    fun `automation test request body decodes field-by-field`() {
        // The server's ruleId is nullable (absent = arm nothing usable);
        // the companion always names the rule.
        val serverJson = moshi.adapter(AutomationTestArmRequestDto::class.java)
            .toJson(AutomationTestArmRequestDto(ruleId = "rule-1"))
        assertCompanionDecodesServerRequest(
            serverJson,
            RemoteAutomationTestRequest::class.java,
            RemoteAutomationTestRequest(ruleId = "rule-1"),
        )
    }

    @Test
    fun `a status payload missing the additive fields decodes against older devices`() {
        // The wire-tolerance half of the lockstep: older devices omit the
        // optional blocks/fields (rtmp/whip/srt trio, whepClients, ranges,
        // watchdog), and the client must not crash on them. The status
        // twins are aliases of the server DTOs, so an omitted field folds
        // to the ONE shared reading: the server default where the DTO
        // declares one (the push trio, whepClients), null where the key is
        // nullable-with-null-default.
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
        assertEquals(0, status.streaming.whepClients)
        assertEquals(false, status.streaming.srtEnabled)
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
        // The alias's one reading: the server DTO defaults the flag false.
        assertEquals(false, recording.isScheduled)
    }
}
