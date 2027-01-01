package com.raulshma.lenscast.streaming.web

import com.raulshma.lenscast.automation.schedule.AutomationActionSpec
import com.raulshma.lenscast.automation.schedule.AutomationConditionSpec
import com.raulshma.lenscast.automation.schedule.AutomationIconVocabulary
import com.raulshma.lenscast.automation.schedule.AutomationRule
import com.raulshma.lenscast.automation.schedule.AutomationRuleJson
import com.raulshma.lenscast.automation.schedule.AutomationSchedulePolicy
import com.raulshma.lenscast.automation.schedule.AutomationTriggerKind
import com.raulshma.lenscast.automation.schedule.CatchUpClass
import com.raulshma.lenscast.automation.schedule.ConditionMode
import com.raulshma.lenscast.automation.schedule.MissedRunPolicy
import com.raulshma.lenscast.automation.schedule.ParamKind
import com.raulshma.lenscast.camera.model.MaskingType
import com.raulshma.lenscast.camera.model.MaskingZone
import com.raulshma.lenscast.camera.model.CameraSettings
import com.raulshma.lenscast.camera.model.FocusMode
import com.raulshma.lenscast.camera.model.HdrMode
import com.raulshma.lenscast.camera.model.LensLabelKind
import com.raulshma.lenscast.camera.model.MotionZone
import com.raulshma.lenscast.camera.model.OverlayPosition
import com.raulshma.lenscast.camera.model.OverlaySettings
import com.raulshma.lenscast.camera.model.NightVisionMode
import com.raulshma.lenscast.camera.model.PhotoAspectRatio
import com.raulshma.lenscast.camera.model.PhotoCapturePlan
import com.raulshma.lenscast.camera.model.OutputRotationPolicy
import com.raulshma.lenscast.camera.model.PhotoResolution
import com.raulshma.lenscast.camera.model.Resolution
import com.raulshma.lenscast.camera.model.WhiteBalance
import com.raulshma.lenscast.capture.ml.DownloadedModelStore
import com.raulshma.lenscast.capture.IntervalCapturePolicy
import com.raulshma.lenscast.capture.model.CaptureType
import com.raulshma.lenscast.capture.model.DetectionEventDeepLink
import com.raulshma.lenscast.capture.model.FlashMode
import com.raulshma.lenscast.capture.model.MotionGateTracker
import com.raulshma.lenscast.capture.model.IntervalCaptureConfig
import com.raulshma.lenscast.capture.model.RecordingConfig
import com.raulshma.lenscast.capture.model.RecordingQuality
import com.raulshma.lenscast.capture.model.RecordingMarkerResolver
import com.raulshma.lenscast.capture.model.RecordingPlaybackTiming
import com.raulshma.lenscast.capture.model.RecordingTrigger
import com.raulshma.lenscast.core.AppJson
import com.raulshma.lenscast.core.BackupTarget
import com.raulshma.lenscast.core.EventKind
import com.raulshma.lenscast.core.StreamDefaults
import com.raulshma.lenscast.core.ThermalState
import com.raulshma.lenscast.core.push.PushSubscriptionPolicy
import com.raulshma.lenscast.streaming.model.AckEventsRequestDto
import com.raulshma.lenscast.streaming.model.AdaptiveBitrateStatusDto
import com.raulshma.lenscast.streaming.model.AuditEntryDto
import com.raulshma.lenscast.streaming.model.AuditLogResponseDto
import com.raulshma.lenscast.streaming.model.AutomationCatalogActionDto
import com.raulshma.lenscast.streaming.model.AutomationCatalogConditionDto
import com.raulshma.lenscast.streaming.model.AutomationCatalogParamDto
import com.raulshma.lenscast.streaming.model.AutomationCatalogTriggerDto
import com.raulshma.lenscast.streaming.model.AutomationLimitsDto
import com.raulshma.lenscast.streaming.model.AutomationStateDto
import com.raulshma.lenscast.streaming.model.AutomationTestArmRequestDto
import com.raulshma.lenscast.streaming.model.AutomationTestResponseDto
import com.raulshma.lenscast.streaming.model.AutomationUpdateRequestDto
import com.raulshma.lenscast.streaming.model.BatchDeleteRequest
import com.raulshma.lenscast.streaming.model.BatchDeleteResponse
import com.raulshma.lenscast.streaming.model.BatchFavoriteRequest
import com.raulshma.lenscast.streaming.model.BatchFavoriteResponse
import com.raulshma.lenscast.streaming.model.BatteryDetailDto
import com.raulshma.lenscast.streaming.model.BatteryStatusDto
import com.raulshma.lenscast.streaming.model.CameraResetResponse
import com.raulshma.lenscast.streaming.model.CameraSettingsDto
import com.raulshma.lenscast.streaming.model.CaptureResponse
import com.raulshma.lenscast.streaming.model.ClientConnectionDetailDto
import com.raulshma.lenscast.streaming.model.ConnectionQualityStatusDto
import com.raulshma.lenscast.streaming.model.CrashRelaunchTelemetryDto
import com.raulshma.lenscast.streaming.model.DailyCountDto
import com.raulshma.lenscast.streaming.model.DetectionEventClipDto
import com.raulshma.lenscast.streaming.model.DetectionEventDto
import com.raulshma.lenscast.streaming.model.DetectionEventFilterDto
import com.raulshma.lenscast.streaming.model.DetectionEventMutationResponseDto
import com.raulshma.lenscast.streaming.model.DetectionEventsResponseDto
import com.raulshma.lenscast.streaming.model.DetectionStatsResponseDto
import com.raulshma.lenscast.streaming.model.DetectionTestResponseDto
import com.raulshma.lenscast.streaming.model.EncodedStreamStatusDto
import com.raulshma.lenscast.streaming.model.ErrorResponse
import com.raulshma.lenscast.streaming.model.GalleryItemDto
import com.raulshma.lenscast.streaming.model.GalleryResponseDto
import com.raulshma.lenscast.streaming.model.HeartbeatTelemetryDto
import com.raulshma.lenscast.streaming.model.IntervalCaptureStatusDto
import com.raulshma.lenscast.streaming.model.LabeledCountDto
import com.raulshma.lenscast.streaming.model.LensDto
import com.raulshma.lenscast.streaming.model.LensSelectRequest
import com.raulshma.lenscast.streaming.model.LensesResponseDto
import com.raulshma.lenscast.streaming.model.MaskingZoneDto
import com.raulshma.lenscast.streaming.model.MotionBoxDto
import com.raulshma.lenscast.streaming.model.MotionCaptureResponseDto
import com.raulshma.lenscast.streaming.model.MotionCountersDto
import com.raulshma.lenscast.streaming.model.MotionDetectionDto
import com.raulshma.lenscast.streaming.model.MotionLiveDto
import com.raulshma.lenscast.streaming.model.MotionZoneDto
import com.raulshma.lenscast.streaming.model.PushSubscriptionDto
import com.raulshma.lenscast.streaming.model.PushSubscriptionsResponseDto
import com.raulshma.lenscast.streaming.model.RangeDto
import com.raulshma.lenscast.streaming.model.RecordingFailureDto
import com.raulshma.lenscast.streaming.model.RecordingMarkerDto
import com.raulshma.lenscast.streaming.model.RecordingSessionDto
import com.raulshma.lenscast.streaming.model.RecordingSessionsResponseDto
import com.raulshma.lenscast.streaming.model.RecordingStartResponse
import com.raulshma.lenscast.streaming.model.RecordingStatusDto
import com.raulshma.lenscast.streaming.model.RtspClientDto
import com.raulshma.lenscast.streaming.model.SettingsExportDto
import com.raulshma.lenscast.streaming.model.SettingsResponseDto
import com.raulshma.lenscast.streaming.model.SettingsUpdateRequestDto
import com.raulshma.lenscast.streaming.model.StorageInfoDto
import com.raulshma.lenscast.streaming.model.StreamActionResponse
import com.raulshma.lenscast.streaming.model.StatusResponseDto
import com.raulshma.lenscast.streaming.model.StreamClientsResponseDto
import com.raulshma.lenscast.streaming.model.StreamingSettingsDto
import com.raulshma.lenscast.streaming.model.StreamingStatusDto
import com.raulshma.lenscast.streaming.model.SuccessResponse
import com.raulshma.lenscast.streaming.model.SuppressedEpisodeDto
import com.raulshma.lenscast.streaming.model.SuppressedEpisodesResponseDto
import com.raulshma.lenscast.streaming.model.SuppressedSnapshotResponseDto
import com.raulshma.lenscast.streaming.model.SystemInfoResponseDto
import com.raulshma.lenscast.streaming.model.SystemRestartResponse
import com.raulshma.lenscast.streaming.model.TapFocusRequest
import com.raulshma.lenscast.streaming.model.TorchRequest
import com.raulshma.lenscast.streaming.model.UnifiedPushRegisterResponseDto
import com.raulshma.lenscast.streaming.model.UnifiedPushRemoveResponseDto
import com.raulshma.lenscast.streaming.model.UnifiedPushTargetDto
import com.raulshma.lenscast.streaming.model.UnifiedPushTargetsResponseDto
import com.raulshma.lenscast.streaming.model.VapidPublicKeyDto
import com.raulshma.lenscast.streaming.model.WebUiColumnDto
import com.raulshma.lenscast.streaming.model.WebUiLayoutDto
import com.raulshma.lenscast.streaming.model.WebUiLayoutPresetDto
import com.raulshma.lenscast.streaming.model.WebUiSectionPlacementDto
import com.raulshma.lenscast.streaming.model.WatchdogStatusDto
import com.raulshma.lenscast.streaming.model.WhepStreamStatusDto
import com.raulshma.lenscast.streaming.model.ZonePointDto
import com.raulshma.lenscast.streaming.model.ZonePolygonDto
import com.raulshma.lenscast.streaming.model.ZoomRequest
import com.raulshma.lenscast.streaming.SessionRole
import com.raulshma.lenscast.streaming.rtmp.RtmpStatus
import com.raulshma.lenscast.streaming.rtsp.RtspInputFormat
import com.raulshma.lenscast.streaming.rtsp.RtspResolution
import com.raulshma.lenscast.streaming.rtsp.RtspVideoCodec
import com.squareup.moshi.JsonAdapter
import com.squareup.moshi.JsonDataException
import com.squareup.moshi.JsonReader
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import java.util.TimeZone
import okio.Buffer

/**
 * The wire shape registry: one [Sample] per named schema, and the derivation
 * that turns samples into the OpenAPI schemas [OpenApiSpec] publishes.
 * Nothing about a DTO's shape is hand-listed any more — the document is
 * DERIVED from demonstrated answers:
 *
 *  - the property set is the union of the wire keys the demonstrated
 *    instances serialize (the fixture-pinned answer plus [Sample.variants]),
 *    in wire (constructor) order;
 *  - the wire TYPE of each property comes from its demonstrated value — an
 *    integral JSON literal is an `integer`, a decimal one a `number`, a list
 *    takes its item schema from a demonstrated element, a map its value
 *    schema from a demonstrated entry, a nested DTO its named schema;
 *  - `required` is decode truth: decode `{}` through the production adapter
 *    and supply each key Moshi's refusal names — the keys that had to be
 *    supplied are the required set. (The hand lists the document used to
 *    carry also named always-emitted defaulted keys and handler-validated
 *    request fields; a client that wants "always present" reads `nullable`.)
 *  - `default` is the no-arg instance's wire value for every non-required
 *    property — the decode above answers with every defaulted property at its
 *    own default. A documented default MUST equal the store default: PUT
 *    writes only the keys it carries, so the DTO default is only ever what
 *    GET answers and what the document publishes;
 *  - `nullable` marks a key the no-arg wire omits (a null the wire never
 *    carries, Moshi dropping it), or a required key the decoder accepts an
 *    explicit JSON null for;
 *  - `minimum`/`maximum`/`maxLength`/`maxItems` come only from [numericBounds]
 *    and `enum` only from [vocabularies] — a vocabulary is published once as
 *    a named schema its properties reference — and every entry cites the
 *    constant that owns the clamp or the spelling, never a re-typed literal;
 *  - `x-fixture` names the web/contract fixture that pins the sample.
 *
 * Everything runs on the wire bytes alone — no reflection — so it behaves
 * identically in a minified build, where DTO field names are renamed.
 * `WireDocumentTest` holds the other half of the contract on the unobfuscated
 * test JVM: every declared DTO property is documented, and every pinned
 * sample serializes to its fixture.
 *
 * Hand-written inputs: the samples, the prose in [descriptions] and the two
 * constant tables. A prose key or table entry naming a property no sample
 * carries fails document construction (a ghost documents nothing).
 * See CONTEXT.md "Wire Shape".
 */
internal object WireShape {

    /**
     * One named schema and the instances that demonstrate it. [instance] is
     * the fixture-pinned answer (or, unpinned, a maximal instance);
     * [variants] are further real answer shapes whose keys no single answer
     * carries together (a started ack vs a refusal, a lens with a zoom ratio
     * vs one without) — the documented property set is the union of their
     * wire keys. [neverSent] names declared properties the device never puts
     * on the wire; the document omits them. [fixture] is `file.json` (the
     * document root) or `file.json#/pointer` (a nested section).
     * [moshi] is the adapter set its handler serializes through.
     */
    class Sample(
        val schema: String,
        val instance: () -> Any,
        val fixture: String? = null,
        val moshi: Moshi = AppJson.moshi,
        val variants: List<() -> Any> = emptyList(),
        val neverSent: Set<String> = emptySet(),
    )

    /** The samples in document order: one per schema the document names. */
    val samples: List<Sample> = listOf(
        // ── command answers ──
        Sample("SuccessResponse", { SuccessResponse(success = false, error = "Invalid auth config") }, "command-response.json"),
        Sample(
            "SystemRestartResponse",
            {
                // The deep restart's typed refusal. The soft answer carries the
                // mode the deep one never names (the variant below); `step` is
                // the dashboard's own synthesized field and never rides a
                // device answer.
                SystemRestartResponse(
                    success = false,
                    reason = "exact_alarm_not_granted",
                    hint = "Grant LensCast the Alarms & reminders permission in the device settings, then retry the restart.",
                )
            },
            "system-restart-response.json",
            variants = listOf({ SystemRestartResponse(mode = "soft") }),
            neverSent = setOf("step"),
        ),
        Sample(
            "CameraResetResponse",
            {
                CameraResetResponse(
                    success = false,
                    verdict = "REBOOT_REQUIRED",
                    reason = "reboot_required",
                    hint = "Restart the phone to recover the camera",
                )
            },
            "camera-reset-response.json",
            // The lever fired: success names the verdict, never a reason.
            variants = listOf({ CameraResetResponse(verdict = "REBIND") }),
        ),
        Sample(
            "RecordingStartResponse",
            { RecordingStartResponse(success = false, reason = "recording_active", hint = "A recording is already running") },
            "recording-start-response.json",
        ),
        // The orphan schema: it backs every handler's exception answer and no
        // route's 200 answer names it.
        Sample("ErrorResponse", { ErrorResponse(success = false, error = "Internal error") }),
        Sample(
            "StreamActionResponse",
            { StreamActionResponse(success = true, isActive = true, url = "http://192.168.1.10:8080/stream") },
            "stream-action-response.json",
            // `error` never rides a success; the refusal below carries it.
            variants = listOf({ StreamActionResponse(success = false, error = "Failed to start streaming server") }),
        ),
        Sample(
            "CaptureResponse",
            { CaptureResponse(fileName = "IMG_20260908_10153042.jpg") },
            "capture-response.json",
            variants = listOf({ CaptureResponse(success = false, error = "capture failed") }),
        ),
        Sample(
            "DetectionTestResponseDto",
            { DetectionTestResponseDto(dispatchedActions = listOf("webhook", "mqtt", "notify")) },
            "detection-test.json",
        ),
        Sample(
            "MotionCaptureResponseDto",
            {
                // A ten-second raw capture at 720p: 100 samples of a 160x90 grid
                // over a 1280x720 plane.
                MotionCaptureResponseDto(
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
            },
            "motion-capture.json",
            // The started ack carries the length limit; a refused start, the error.
            variants = listOf(
                { MotionCaptureResponseDto(state = "started", seconds = 10, rawPlanes = true) },
                { MotionCaptureResponseDto(success = false, state = "stopped", error = "the capture could not start") },
            ),
        ),
        Sample(
            "AutomationTestResponseDto",
            { AutomationTestResponseDto(armedRuleId = "0b1e2d3c-4a5b-6c7d-8e9f-0a1b2c3d4e5f") },
            "automation-test.json",
            variants = listOf({ AutomationTestResponseDto(success = false, error = "ruleId required") }),
        ),
        Sample("AutomationTestArmRequestDto", { AutomationTestArmRequestDto(ruleId = "rule-1") }),

        // ── settings ──
        // The settings fixture is intentionally the DTO defaults instance (the
        // nullable camera fields populated at their UI fallback values): a
        // StreamDefaults / DTO default change moves it first. The one
        // exception to the pure-defaults construction is the zone lists —
        // each carries ONE maximal zone, because an empty list demonstrates
        // no zone element shape at all.
        Sample("SettingsResponseDto", ::settingsSample, "settings.json"),
        Sample(
            "SettingsUpdateRequestDto",
            { SettingsUpdateRequestDto(camera = cameraSample(), streaming = streamingSample()) },
        ),
        Sample(
            "SettingsExportDto",
            {
                // The export's streaming half is the pure DTO defaults: no zone
                // rides it, unlike the settings fixture's documented exception.
                SettingsExportDto(
                    exportedAtMs = 1_788_825_600_000L,
                    settings = SettingsResponseDto(camera = cameraSample(), streaming = StreamingSettingsDto()),
                )
            },
            "settings-export.json",
        ),

        // ── automation ──
        // Built by the REAL GET mapping, so the fixture describes the wire by
        // construction, not by a parallel hand mapping; serialized through
        // AutomationRuleJson — the vocabulary enums' wire-id adapters — exactly
        // like the handler's own response adapter.
        Sample(
            "AutomationStateDto",
            ::automationStateSample,
            "automation.json",
            AutomationRuleJson.moshi,
            // The armed Automation Test answer names its rule; the fixture's
            // disarmed state omits the key.
            variants = listOf({
                automationStateSample().copy(testArmedRuleId = automationStateSample().rules[0].id)
            }),
        ),
        Sample(
            "AutomationUpdateRequestDto",
            { AutomationUpdateRequestDto(enabled = true, rules = listOf(automationStateSample().rules[0])) },
            moshi = AutomationRuleJson.moshi,
        ),
        Sample(
            "AutomationRule",
            { automationStateSample().rules[0] },
            "automation.json#/rules/0",
            AutomationRuleJson.moshi,
            // A parameterized trigger's rule: the params map a time rule leaves empty.
            variants = listOf({
                automationStateSample().rules[0].copy(
                    triggerType = AutomationTriggerKind.ILLUMINANCE,
                    triggerParams = mapOf("lux" to "100", "when_below" to "true"),
                )
            }),
        ),
        Sample(
            "AutomationConditionSpec",
            { automationStateSample().rules[0].conditions[0] },
            "automation.json#/rules/0/conditions/0",
            AutomationRuleJson.moshi,
        ),
        Sample(
            "AutomationActionSpec",
            { automationStateSample().rules[0].actions[0] },
            "automation.json#/rules/0/actions/0",
            AutomationRuleJson.moshi,
        ),
        Sample(
            "AutomationCatalogTriggerDto",
            ::parameterizedTriggerSample,
            // The fixture's first trigger that carries params.
            "automation.json#/triggers/4",
        ),
        Sample(
            "AutomationCatalogConditionDto",
            { automationStateSample().conditions[0] },
            "automation.json#/conditions/0",
        ),
        Sample(
            "AutomationCatalogActionDto",
            { automationStateSample().catalog[0] },
            "automation.json#/catalog/0",
        ),
        Sample("AutomationLimitsDto", { automationStateSample().limits }, "automation.json#/limits"),
        Sample(
            "AutomationCatalogParamDto",
            { automationStateSample().catalog[0].params[0] },
            "automation.json#/catalog/0/params/0",
            // A STRING param carries its closed `values` set; the fixture's
            // first param is a BOOL and omits it.
            variants = listOf({
                automationStateSample().catalog.flatMap { it.params }.first { it.values != null }
            }),
        ),

        // ── web UI layout ──
        Sample("WebUiLayoutDto", ::uiLayoutSample, "ui-layout.json"),
        Sample("WebUiColumnDto", { uiLayoutSample().column }, "ui-layout.json#/column"),
        Sample(
            "WebUiSectionPlacementDto",
            { uiLayoutSample().sections[0] },
            "ui-layout.json#/sections/0",
            // The custom section carries the title a built-in never has; the
            // third answer carries a hidden item, which the fixture's
            // placements all leave empty.
            variants = listOf(
                { uiLayoutSample().presets[0].sections.last() },
                { uiLayoutSample().sections[0].copy(hiddenItems = listOf("exposure.iso")) },
            ),
        ),
        Sample("WebUiLayoutPresetDto", { uiLayoutSample().presets[0] }, "ui-layout.json#/presets/0"),

        // ── camera settings / zones ──
        Sample("CameraSettingsDto", ::cameraSample, "settings.json#/camera"),
        Sample("MaskingZoneDto", ::maskingZoneSample, "settings.json#/streaming/maskingZones/0"),
        Sample("MotionZoneDto", ::motionZoneSample, "settings.json#/streaming/motionZones/0"),
        Sample("ZonePolygonDto", ::maskingPolygonSample, "settings.json#/streaming/maskingZones/0/polygons/0"),
        Sample(
            "ZonePointDto",
            { maskingPolygonSample().points.first() },
            "settings.json#/streaming/maskingZones/0/polygons/0/points/0",
        ),
        Sample(
            "StreamingSettingsDto",
            ::streamingSample,
            "settings.json#/streaming",
            // The class lists, empty in every persisted answer; one populated
            // element demonstrates their item type.
            variants = listOf({
                StreamingSettingsDto().copy(
                    soundClassificationAllowedClasses = listOf("speech"),
                    soundTriggerClasses = listOf("glass_break"),
                )
            }),
        ),

        // ── status ──
        Sample("StatusResponseDto", ::statusSample, "status.json"),
        Sample("AdaptiveBitrateStatusDto", { statusSample().adaptiveBitrate!! }, "status.json#/adaptiveBitrate"),
        Sample("ConnectionQualityStatusDto", { statusSample().connectionQuality!! }, "status.json#/connectionQuality"),
        Sample(
            "ClientConnectionDetailDto",
            { statusSample().connectionQuality!!.clientDetails.values.first() },
            "status.json#/connectionQuality/clientDetails/192.168.1.50:51000",
        ),
        Sample("WatchdogStatusDto", { statusSample().watchdog!! }, "status.json#/watchdog"),
        Sample("EncodedStreamStatusDto", { statusSample().encodedStream!! }, "status.json#/encodedStream"),
        Sample("WhepStreamStatusDto", { statusSample().whepStream!! }, "status.json#/whepStream"),
        Sample("RangeDto", { statusSample().zoomRange!! }, "status.json#/zoomRange"),
        Sample(
            "StreamingStatusDto",
            { statusSample().streaming },
            "status.json#/streaming",
            // All three pushes in their error phase: the only answer carrying
            // every `*Error` key.
            variants = listOf(::streamingStatusErrorsSample),
        ),
        Sample("BatteryStatusDto", { statusSample().battery }, "status.json#/battery"),

        // ── camera / stream ──
        Sample("LensesResponseDto", ::lensesSample, "lenses.json"),
        Sample(
            "LensDto",
            { lensesSample().lenses[0] },
            "lenses.json#/lenses/0",
            // The ZOOM lens is the one carrying a zoom ratio.
            variants = listOf({ lensesSample().lenses[1] }),
        ),
        Sample("StreamClientsResponseDto", ::clientsSample, "stream-clients.json"),
        Sample("RtspClientDto", { clientsSample().rtspClients[0] }, "stream-clients.json#/rtspClients/0"),
        Sample("LensSelectRequest", { LensSelectRequest(index = 0) }),
        Sample("TapFocusRequest", { TapFocusRequest(x = 0.25, y = 0.75) }),
        Sample("ZoomRequest", { ZoomRequest(zoomRatio = 2.0, ratio = 2.0) }),
        Sample("TorchRequest", { TorchRequest(enabled = true) }),
        Sample("SirenRequest", { DeterrenceWebHandler.DeterrenceRequest(siren = true) }),

        // ── capture / recording ──
        Sample("IntervalCaptureStatusDto", ::intervalCaptureStatusSample, "interval-capture-status.json"),
        Sample(
            "IntervalCaptureConfig",
            { IntervalCaptureConfig(intervalSeconds = 30L, totalCaptures = 50, flashMode = FlashMode.AUTO) },
        ),
        Sample("RecordingFailureDto", { recordingStatusSample().lastFailure!! }, "recording-status.json#/lastFailure"),
        Sample("RecordingStatusDto", ::recordingStatusSample, "recording-status.json"),
        Sample(
            "RecordingConfig",
            {
                RecordingConfig(
                    durationSeconds = 600L,
                    repeatIntervalSeconds = 30L,
                    quality = RecordingQuality.MEDIUM,
                    includeAudio = false,
                    startTimeMs = 1_788_825_600_000L,
                    trigger = RecordingTrigger.MANUAL,
                    preRollSeconds = 5,
                    usePreRollMuxer = true,
                )
            },
            neverSent = setOf("detectionClipId"),
        ),
        Sample("RecordingSessionsResponseDto", ::recordingSessionsSample, "recording-sessions.json"),
        Sample(
            "RecordingSessionDto",
            { recordingSessionsSample().sessions[3] },
            "recording-sessions.json#/sessions/3",
        ),
        Sample(
            "RecordingMarkerDto",
            { recordingSessionsSample().markers[0] },
            "recording-sessions.json#/markers/0",
        ),

        // ── gallery ──
        Sample("GalleryResponseDto", ::gallerySample, "gallery.json"),
        Sample("GalleryItemDto", { gallerySample().items[0] }, "gallery.json#/items/0"),
        Sample("BatchDeleteRequest", { BatchDeleteRequest(ids = listOf("a", "b")) }),
        Sample(
            "BatchDeleteResponse",
            { BatchDeleteResponse(deleted = listOf("IMG_20260908_10153042.jpg", "VID_20260908_10201518.mp4")) },
            "batch-delete-response.json",
        ),
        Sample("BatchFavoriteRequest", { BatchFavoriteRequest(ids = listOf("a", "b"), favorite = true) }),
        Sample(
            "BatchFavoriteResponse",
            { BatchFavoriteResponse(favorited = listOf("IMG_20260908_10153042.jpg", "VID_20260908_10201518.mp4")) },
            "batch-favorite-response.json",
        ),

        // ── detection ──
        Sample("DetectionEventsResponseDto", ::detectionEventsSample, "detection-events.json"),
        Sample("DetectionEventDto", { detectionEventsSample().events[0] }, "detection-events.json#/events/0"),
        Sample(
            "DetectionEventClipDto",
            { detectionEventsSample().events[0].clips[0] },
            "detection-events.json#/events/0/clips/0",
        ),
        Sample(
            "DetectionEventFilterDto",
            {
                DetectionEventFilterDto(
                    type = "motion",
                    zones = listOf("Doorway"),
                    labels = listOf("person"),
                    actions = listOf("recording"),
                    gateOutcome = "passed",
                    hasClip = true,
                    hasPhoto = false,
                    acknowledged = false,
                    q = "VID",
                    fromMs = 1_788_825_600_000,
                    toMs = 1_788_834_240_000,
                )
            },
        ),
        Sample(
            "AckEventsRequestDto",
            {
                AckEventsRequestDto(
                    ids = listOf("3f2b8c4e-1a5d-4e6f-9a7b-2c8d0e1f2a3b"),
                    acknowledged = true,
                    filter = DetectionEventFilterDto(type = "motion", acknowledged = false),
                )
            },
        ),
        Sample(
            "DetectionEventMutationResponseDto",
            {
                DetectionEventMutationResponseDto(
                    deletedIds = listOf("3f2b8c4e-1a5d-4e6f-9a7b-2c8d0e1f2a3b"),
                    updatedCount = 1,
                )
            },
        ),
        Sample("DetectionStatsResponseDto", ::detectionStatsSample, "detection-stats.json"),
        Sample("MotionCountersDto", { detectionStatsSample().motion!! }, "detection-stats.json#/motion"),
        Sample("MotionLiveDto", ::motionLiveSample, "motion-live.json"),
        Sample("MotionDetectionDto", { motionLiveSample().detections[0] }, "motion-live.json#/detections/0"),
        Sample("MotionBoxDto", { motionLiveSample().detections[0].box!! }, "motion-live.json#/detections/0/box"),
        Sample("SuppressedEpisodesResponseDto", ::suppressedSample, "suppressed-episodes.json"),
        Sample("SuppressedEpisodeDto", { suppressedSample().entries[0] }, "suppressed-episodes.json#/entries/0"),
        Sample("SuppressedSnapshotResponseDto", ::suppressedSnapshotSample, "suppressed-snapshot.json"),
        Sample("DailyCountDto", { detectionStatsSample().perDay[0] }, "detection-stats.json#/perDay/0"),
        Sample("LabeledCountDto", { detectionStatsSample().topZones[0] }, "detection-stats.json#/topZones/0"),

        // ── system ──
        Sample("SystemInfoResponseDto", ::systemSample, "system.json"),
        Sample("BatteryDetailDto", { systemSample().battery }, "system.json#/battery"),
        Sample("StorageInfoDto", { systemSample().storage }, "system.json#/storage"),
        Sample("CrashRelaunchTelemetryDto", { systemSample().crashRelaunch!! }, "system.json#/crashRelaunch"),
        Sample("HeartbeatTelemetryDto", { systemSample().heartbeat!! }, "system.json#/heartbeat"),

        // ── audit ──
        Sample("AuditLogResponseDto", ::auditSample, "audit-log.json"),
        Sample("AuditEntryDto", { auditSample().entries[0] }, "audit-log.json#/entries/0"),

        // ── auth ──
        Sample(
            "AuthConfigDto",
            {
                AuthWebHandler.AuthConfigDto(
                    enabled = true,
                    username = "dash",
                    viewerEnabled = true,
                    viewerUsername = "viewer",
                    viewerConfigured = true,
                    sessionsExpire = true,
                    viewerSessionsExpire = false,
                    trustForwardedClientIp = true,
                )
            },
            "auth-config.json",
        ),
        Sample("SessionListResponse", ::sessionListSample, "auth-sessions.json"),
        Sample("SessionDto", { sessionListSample().sessions[0] }, "auth-sessions.json#/sessions/0"),

        // ── push ──
        Sample("VapidPublicKeyDto", ::vapidSample, "vapid-public.json"),
        Sample("PushSubscriptionsResponseDto", ::pushSubscriptionsSample, "push-subscriptions.json"),
        Sample(
            "PushSubscriptionDto",
            { pushSubscriptionsSample().subscriptions[0] },
            "push-subscriptions.json#/subscriptions/0",
        ),
        Sample(
            "PushSubscribeRequest",
            {
                PushWebHandler.SubscribeRequest(
                    endpoint = "https://push.example.com/send/a",
                    p256dh = "p256dh-key",
                    auth = "auth-secret",
                    labels = listOf("browser"),
                )
            },
        ),
        Sample("UnifiedPushTargetsResponseDto", ::unifiedPushTargetsSample, "unifiedpush-targets.json"),
        Sample(
            "UnifiedPushTargetDto",
            { unifiedPushTargetsSample().targets[0] },
            "unifiedpush-targets.json#/targets/0",
        ),
        Sample(
            "UnifiedPushRegisterRequest",
            {
                UnifiedPushWebHandler.RegisterRequest(
                    endpoint = "https://up.example.com/send/a",
                    p256dh = "p256dh-key",
                    auth = "auth-secret",
                    instance = "default",
                    label = "Phone",
                    distributor = "org.unifiedpush.distributor.nextpush",
                    replacedEndpoint = "https://up.example.com/send/old",
                )
            },
        ),
        Sample(
            "UnifiedPushRegisterResponseDto",
            { UnifiedPushRegisterResponseDto(success = false, count = 0, error = "endpoint_rejected") },
        ),
        Sample(
            "UnifiedPushRemoveRequest",
            { UnifiedPushWebHandler.RemoveRequest(endpoint = "https://up.example.com/send/a") },
        ),
        Sample(
            "UnifiedPushRemoveResponseDto",
            { UnifiedPushRemoveResponseDto(success = true, removed = true) },
            "unifiedpush-remove.json",
            // The idempotent retry: well-formed, nothing was there.
            variants = listOf({ UnifiedPushRemoveResponseDto(removed = false) }),
        ),
    )

    /**
     * Prose, keyed `Schema.property`: a bare schema name keys the schema's own
     * description, a `[]` / `{}` suffix a list's item or a map's value schema.
     * Hand text is laid over the derived entry, and a key naming a property no
     * sample carries fails document construction.
     */
    val descriptions: Map<String, String> = mapOf(
        // ── the vocabularies (the named schemas the properties below reference) ──
        "CameraResetVerdict" to "The camera-recovery verdict the reset-camera route reports "
                                + "(SystemWebHandler's wire names for the CameraErrorPolicy verdicts)",
        "MotionCaptureState" to "Whether a motion-capture answer acknowledges a start or reports a stop",
        "AutomationIconVocabulary" to "The closed set of icon kinds the automation catalogs publish; "
                                      + "each client maps the kind to its own glyph",
        "AutomationParamKind" to "How a catalog parameter's string value is interpreted (ParamKind)",
        "AutomationCatchUp" to "What happens to an action whose rule fires late: STATEFUL actions "
                               + "converge on a setting and always ride the catch-up; ONESHOT actions "
                               + "have a moment effect and only fire inside the grace window",
        "AutomationMissedRunPolicy" to "What a time-of-day rule does when its scheduled moment "
                                       + "passes without a firing (MissedRunPolicy wire ids)",
        "AutomationConditionMode" to "How a rule's conditions combine: every one must hold, or any "
                                     + "one (ConditionMode wire ids)",
        "FocusMode" to "The camera's focus mode (FocusMode)",
        "WhiteBalance" to "The camera's white-balance preset (WhiteBalance)",
        "Resolution" to "The capture resolution ladder, by name (Resolution)",
        "HdrMode" to "The camera's HDR mode (HdrMode)",
        "NightVisionMode" to "The night-vision mode (NightVisionMode)",
        "OutputRotation" to "The clockwise degrees every output is rotated by — the ladder "
                            + "OutputRotationPolicy offers; anything else coerces to 0",
        "MaskingType" to "How a masking zone hides its region (MaskingType)",
        "RtspInputFormat" to "The encoder input format (RtspInputFormat)",
        "RtspResolution" to "The RTSP output resolution wire names (RtspResolution)",
        "RtspVideoCodec" to "The RTSP output codec wire names (RtspVideoCodec)",
        "BackupTarget" to "The backup destinations, by wire name (BackupTarget)",
        "OverlayPosition" to "The picture corner the overlay sits in (OverlayPosition)",
        "PhotoResolution" to "Still photo capture resolution mode (PhotoResolution)",
        "PhotoAspectRatio" to "Still photo frame aspect ratio (PhotoAspectRatio)",
        "MlModelState" to "The on-demand detection model's download state "
                          + "(DownloadedModelStore wire names)",
        "ThermalState" to "The device's thermal state (ThermalState)",
        "PushStatus" to "A push output's live phase; the RTMP, WHIP and SRT outputs "
                        + "speak the same four words",
        "LensKind" to "A lens's display role (LensLabelKind); clients build the localized "
                      + "chip label from it",
        "FlashMode" to "The interval capture's flash mode (FlashMode)",
        "RecordingQuality" to "A recording's quality tier (RecordingQuality)",
        "RecordingTrigger" to "What started a recording session, by wire name (RecordingTrigger)",
        "CaptureType" to "A gallery entry's media kind (CaptureType)",
        "DetectionEventType" to "The detection event kinds the event log records "
                                 + "(EventKind wire names; the dashboard's test alert never reaches the log)",
        "GateOutcome" to "How the object-detection gate ruled on a motion episode "
                         + "(MotionGateTracker.Outcome wire names)",
        "BatteryOptimizationState" to "The Settings > Battery per-app state",
        "CrashRelaunchState" to "The crash-relaunch loop guard's live state",
        "AuditOutcome" to "Whether an audited request succeeded",
        "SessionRole" to "The role a web session was minted with (SessionRole wire names)",

        // SuccessResponse
        "SuccessResponse.error" to "The readable failure reason; omitted on success",

        // SystemRestartResponse
        "SystemRestartResponse.success" to "False only on the deep restart's typed refusal "
                                           + "(exact-alarm ungranted — the device did NOT quit); the "
                                           + "soft answer always acknowledges",
        "SystemRestartResponse.mode" to "The mode actually run: `soft` on the soft ladder's answers; "
                                        + "absent for the deep restart",
        "SystemRestartResponse.reason" to "Machine-readable refusal reason "
                                          + "(`exact_alarm_not_granted`); absent on success. "
                                          + "`soft_restart_failed` is the dashboard's locally "
                                          + "synthesized poll-window answer, never sent by the device",
        "SystemRestartResponse.hint" to "Device-side fallback text for the refusal; the dashboard maps "
                                        + "reason to its localized message",

        // CameraResetResponse
        "CameraResetResponse.success" to "True only when the rebind lever fired and bound",
        "CameraResetResponse.verdict" to "The CameraErrorPolicy verdict that drove the answer: "
                                         + "`REBIND` | `CAMERAX_HANDLES` | `REBOOT_REQUIRED` | "
                                         + "`WAIT_CAMERA_ADDED`",
        "CameraResetResponse.reason" to "Machine-readable failure reason (`rebind_denied`, "
                                        + "`rebind_budget_spent`, `reboot_required`, `camera_removed`); "
                                        + "absent on success",
        "CameraResetResponse.hint" to "Device-side fallback text for the failure; the dashboard maps "
                                      + "reason to its localized message",

        // RecordingStartResponse
        "RecordingStartResponse.success" to "False only on a refused start — nothing was launched, and "
                                            + "the live recording is untouched",
        "RecordingStartResponse.reason" to "Machine-readable refusal reason (`recording_active`, "
                                           + "`recording_finalizing`, `start_denied`); absent on success",
        "RecordingStartResponse.hint" to "Device-side fallback text for the refusal; the dashboard "
                                         + "maps reason to its localized message",

        // ErrorResponse
        "ErrorResponse.success" to "Always false",
        "ErrorResponse.error" to "The readable failure reason",

        // StreamActionResponse
        "StreamActionResponse.url" to "The web stream URL where one applies",
        "StreamActionResponse.error" to "Set when success is false",

        // CaptureResponse
        "CaptureResponse.fileName" to "The stored capture's file name",

        // MotionCaptureResponseDto
        "MotionCaptureResponseDto.success" to "False when no file landed; `error` says why",
        "MotionCaptureResponseDto.state" to "`started` (the capture is recording) or `stopped`",
        "MotionCaptureResponseDto.seconds" to "The capture's length limit in seconds",
        "MotionCaptureResponseDto.rawPlanes" to "Whether the file carries the raw Y plane under every "
                                                + "grid",
        "MotionCaptureResponseDto.cols" to "The upright grid's columns",
        "MotionCaptureResponseDto.rows" to "The upright grid's rows",
        "MotionCaptureResponseDto.rotation" to "The clockwise degrees the sensor frame is turned by to "
                                               + "become upright",
        "MotionCaptureResponseDto.fileName" to "The file's name under the app's cache/motion-capture/",
        "MotionCaptureResponseDto.samples" to "The samples the file holds",
        "MotionCaptureResponseDto.bytes" to "The file's size",
        "MotionCaptureResponseDto.droppedSamples" to "Frames that arrived faster than the writer took "
                                                     + "them; the file has a gap",
        "MotionCaptureResponseDto.error" to "Why there is no file",

        // AutomationTestResponseDto
        "AutomationTestResponseDto.armedRuleId" to "The rule now armed (null after a restore or a "
                                                   + "failed arm)",
        "AutomationTestResponseDto.error" to "The failure reason; omitted on success",

        // AutomationTestArmRequestDto
        "AutomationTestArmRequestDto.ruleId" to "The rule to fire once",

        // SettingsUpdateRequestDto
        "SettingsUpdateRequestDto" to "Both sections optional. A present section merges field by "
                                      + "field: the fields it carries apply (an explicit null resets an "
                                      + "optional field), the ones it omits keep their stored values.",

        // SettingsExportDto
        "SettingsExportDto.schemaVersion" to "Bumped only on a breaking settings shape change",

        // AutomationStateDto
        "AutomationStateDto.enabled" to "The master automation toggle",
        "AutomationStateDto.testArmedRuleId" to "The armed Automation Test's rule id (omitted when "
                                                + "nothing is armed)",

        // AutomationUpdateRequestDto
        "AutomationUpdateRequestDto" to "The PUT body: the toggle and the full rule list persist "
                                        + "wholesale. The catalogs and limits are read-only on the wire "
                                        + "and never accepted here.",

        // WebUiLayoutDto
        "WebUiLayoutDto.schemaVersion" to "The persisted layout schema version",
        "WebUiLayoutDto.updatedAtMs" to "The device timestamp of the last successful save or reset",
        "WebUiLayoutDto.activePresetId" to "The active built-in or custom preset id",

        // WebUiColumnDto
        "WebUiColumnDto.widthPx" to "The inspector column width in pixels",
        "WebUiColumnDto.widthPreset" to "The named width preset: `compact` | `default` | `wide` | "
                                      + "`custom`",
        "WebUiColumnDto.collapsed" to "Whether the inspector column is collapsed",

        // WebUiSectionPlacementDto
        "WebUiSectionPlacementDto.id" to "The stable placement id",
        "WebUiSectionPlacementDto.kind" to "`builtin` | `custom`: a built-in or a user-authored "
                                           + "custom section",
        "WebUiSectionPlacementDto.sectionId" to "The built-in section id, or the custom section's "
                                                + "derived id",
        "WebUiSectionPlacementDto.visible" to "Whether the placement is shown",
        "WebUiSectionPlacementDto.collapsed" to "Whether the placement starts collapsed",
        "WebUiSectionPlacementDto.hiddenItems[]" to "A hidden built-in item id",
        "WebUiSectionPlacementDto.customTitle" to "The user-authored custom section title; null for "
                                                  + "built-ins",
        "WebUiSectionPlacementDto.items[]" to "An item id in a custom section",

        // WebUiLayoutPresetDto
        "WebUiLayoutPresetDto.id" to "The stable custom preset id",
        "WebUiLayoutPresetDto.name" to "The user-authored preset name",

        // AutomationRule
        "AutomationRule" to "The ONE automation rule declaration: the domain shape IS the wire and "
                            + "persistence shape (no separate DTO clone). Every field is sanitized "
                            + "through the schedule policy on save.",
        "AutomationRule.id" to "Stable identity (the fire-journal key); blank/absent lets the device "
                               + "mint a UUID. Every persisted rule carries a minted, non-blank id, so "
                               + "GET responses always emit one",
        "AutomationRule.name" to "Free-form display label; trimmed on save",
        "AutomationRule.enabled" to "Per-rule kill switch, independent of the master toggle",
        "AutomationRule.triggerType" to "A trigger catalog id (time_of_day, motion_detected, "
                                        + "sound_detected, tamper_detected, charging_changed, "
                                        + "battery_level, illuminance, streaming_changed, "
                                        + "viewers_changed, app_started); an unknown id folds to "
                                        + "time_of_day on save",
        "AutomationRule.minuteOfDay" to "The time_of_day fire minute, local wall-clock 0..1439; "
                                        + "clamped on save",
        "AutomationRule.daysMask" to "The time_of_day day mask: one bit per ISO day index, bit 0 = "
                                     + "Monday … bit 6 = Sunday; clamped to 1..127 on save",
        "AutomationRule.triggerParams{}" to "Parameters for non-time triggers (e.g. battery_level's "
                                            + "level); string values, parsed and clamped to the trigger "
                                            + "catalog bounds on save",
        "AutomationRule.conditionMode" to "How multiple conditions combine: `all` | `any`; anything "
                                          + "else folds to `all` on save",
        "AutomationRule.cooldownSeconds" to "Minimum seconds between two firings of an event-triggered "
                                            + "rule; clamped to 0..86400 on save",
        "AutomationRule.missedRunPolicy" to "What a time_of_day rule does when its scheduled moment "
                                            + "passes without a firing (device off, or ONLY WHEN "
                                            + "conditions met later the same day): `catch_up` (fire "
                                            + "however late — stateful actions always, one-shots within "
                                            + "the global grace) | `skip` (at the scheduled time or not "
                                            + "at all) | `window` (fire within missedWindowMinutes; "
                                            + "every action rides). Anything else folds to catch_up on "
                                            + "save. Meaningless for event triggers",
        "AutomationRule.missedWindowMinutes" to "The window missed-run-policy catch-up span in "
                                                + "minutes; clamped to 1..1440 on save. Meaningless in "
                                                + "the other modes",
        "AutomationRule.lastFiredAt" to "Epoch milliseconds (UTC) of the rule's last actual firing, "
                                        + "decoded from the device's fire journal; null/absent = never "
                                        + "fired. Read-only — a client echoing it back in a PUT body has "
                                        + "it reset by the sanitizer; it never persists",

        // AutomationConditionSpec
        "AutomationConditionSpec.type" to "Condition catalog id, e.g. `time_window`; an id outside the "
                                          + "catalog is dropped on save",
        "AutomationConditionSpec.params{}" to "All values serialized as strings; parsed and clamped to "
                                              + "the catalog bounds on save",

        // AutomationActionSpec
        "AutomationActionSpec.type" to "Catalog id, e.g. `torch`; an id outside the catalog is dropped "
                                       + "on save",
        "AutomationActionSpec.params{}" to "All values serialized as strings; parsed and clamped to "
                                           + "the catalog bounds on save",

        // AutomationCatalogTriggerDto
        "AutomationCatalogTriggerDto.id" to "The trigger id an AutomationRule.triggerType must name",
        "AutomationCatalogTriggerDto.group" to "The picker group this entry lists under: `schedule` | "
                                               + "`device_events` | `power` | `stream_app` — device "
                                               + "truth, so both editors group identically",
        "AutomationCatalogTriggerDto.icon" to "The icon kind (AutomationIconVocabulary's closed set — "
                                              + "e.g. `schedule`, `sensor`, `shield`); clients map kind "
                                              + "→ glyph",

        // AutomationCatalogConditionDto
        "AutomationCatalogConditionDto.id" to "The condition id an AutomationRule.conditions[].type "
                                              + "must name",
        "AutomationCatalogConditionDto.group" to "The picker group this entry lists under: `time` | "
                                                 + "`power` | `connectivity` | `device_state`",
        "AutomationCatalogConditionDto.icon" to "The icon kind (AutomationIconVocabulary's closed set)",

        // AutomationCatalogActionDto
        "AutomationCatalogActionDto.id" to "The action id an AutomationRule.actions[].type must name",
        "AutomationCatalogActionDto.catchUp" to "What happens when the rule fires late: `STATEFUL` "
                                                + "(always rides catch-up) | `ONESHOT` (grace window only)",
        "AutomationCatalogActionDto.interruptsStream" to "UI warning flag; the executor does not force "
                                                         + "a teardown — the lens switch rebinds when "
                                                         + "the camera is free (brief interruption) and "
                                                         + "defers to the next natural rebind while a "
                                                         + "recording is active",
        "AutomationCatalogActionDto.group" to "The picker group this entry lists under: `camera` | "
                                              + "`light_sound` | `stream_capture` | `detection`",
        "AutomationCatalogActionDto.icon" to "The icon kind (AutomationIconVocabulary's closed set)",

        // AutomationLimitsDto
        "AutomationLimitsDto" to "The editor contract's published bounds, defaults and preset chips — "
                                 + "ONE Kotlin source (StreamDefaults' automation constants), read-only "
                                 + "on the wire; clients pin their pre-fetch fallbacks to this block "
                                 + "through the contract fixtures.",
        "AutomationLimitsDto.maxRules" to "The persisted rule list's cap "
                                          + "(StreamDefaults.AUTOMATION_MAX_RULES)",
        "AutomationLimitsDto.maxActionsPerRule" to "Each rule's action list cap "
                                                   + "(StreamDefaults.AUTOMATION_MAX_ACTIONS_PER_RULE)",
        "AutomationLimitsDto.maxConditionsPerRule" to "Each rule's ONLY WHEN condition list cap "
                                                      + "(StreamDefaults.AUTOMATION_MAX_CONDITIONS_PER_RULE)",
        "AutomationLimitsDto.cooldownMinSeconds" to "The event-rule cooldown clamp floor, seconds",
        "AutomationLimitsDto.cooldownMaxSeconds" to "The event-rule cooldown clamp ceiling, seconds",
        "AutomationLimitsDto.cooldownDefaultSeconds" to "The cooldown a fresh rule starts at",
        "AutomationLimitsDto.cooldownPresetSeconds[]" to "A cooldown preset chip, seconds, in display "
                                                         + "order",
        "AutomationLimitsDto.missedWindowMinMinutes" to "The missed-run window clamp floor, minutes",
        "AutomationLimitsDto.missedWindowMaxMinutes" to "The missed-run window clamp ceiling, minutes",
        "AutomationLimitsDto.missedWindowDefaultMinutes" to "The window a fresh rule starts at",
        "AutomationLimitsDto.missedWindowPresetMinutes[]" to "A missed-window preset chip, minutes, in "
                                                             + "display order",

        // AutomationCatalogParamDto
        "AutomationCatalogParamDto.name" to "The exact wire key inside a rule spec's params",
        "AutomationCatalogParamDto.kind" to "How the string value is interpreted: `BOOL` | `INT` | "
                                            + "`FLOAT` | `STRING`",
        "AutomationCatalogParamDto.min" to "Lower bound; null when unbounded",
        "AutomationCatalogParamDto.max" to "Upper bound; null when unbounded",
        "AutomationCatalogParamDto.optional" to "When true, an absent parameter means leave the "
                                                + "current setting unchanged",
        "AutomationCatalogParamDto.defaultValue" to "The value an absent required or invalid value "
                                                    + "folds to; empty for optional params with no "
                                                    + "persisted default",
        "AutomationCatalogParamDto.autoAtZero" to "'0' is the auto/unlimited sentinel — clients may "
                                                  + "render an Auto toggle; false = ordinary value",
        "AutomationCatalogParamDto.values" to "The closed value set of a STRING param; omitted for "
                                              + "BOOL/INT/FLOAT params",
        "AutomationCatalogParamDto.values[]" to "One closed value of a STRING param, canonical lowercase",

        // MaskingZoneDto
        "MaskingZoneDto" to "One privacy-masking main zone (StreamingSettingsDto.maskingZones items): "
                            + "one treatment over disconnected sub-region polygons.",

        // MotionZoneDto
        "MotionZoneDto" to "One motion-analysis main zone (StreamingSettingsDto.motionZones items): a "
                           + "label and an enabled flag over one or more disconnected sub-region "
                           + "polygons.",

        // ZonePolygonDto
        "ZonePolygonDto" to "One disconnected sub-region ring of a main zone, as an ordered polygon of "
                            + "normalized picture points.",

        // ZonePointDto
        "ZonePointDto" to "One vertex of a sub-region ring, normalized 0..1 from the picture's "
                          + "top-left corner.",

        // StreamingSettingsDto
        "StreamingSettingsDto" to "The settings document's streaming half, shared by the GET answer "
                                  + "and the PUT body: a PUT may omit any key (an omitted key keeps its "
                                  + "stored value; an explicit null resets an optional field).",
        "StreamingSettingsDto.rtspTlsEnabled" to "The RTSP listener's own TLS setting (rtsps://), "
                                                 + "independent of httpsEnabled",
        "StreamingSettingsDto.videoBitrateKbps" to "Main encoder target and adaptive ceiling in kbps. Zero uses the resolution default.",
        "StreamingSettingsDto.recordingBitrateKbps" to "CameraX video target in kbps for the next recording. Zero uses automatic quality.",
        "StreamingSettingsDto.rtspResolution" to "`480p` | `720p` | `720p43` | `1080p` | `1080p43` | `1440p` | `2160p`",
        "StreamingSettingsDto.rtspVideoCodec" to "`h264` | `h265`",
        "StreamingSettingsDto.rtmpUrl" to "Write-only: responses are blank",
        "StreamingSettingsDto.whipToken" to "Write-only: responses are blank",
        "StreamingSettingsDto.srtUrl" to "Write-only: responses are blank",
        "StreamingSettingsDto.fsiCameraResumeEnabled" to "Opt-in, default off: after a process death "
                                                         + "or reboot lands the app back in the "
                                                         + "server-only state, post a full-screen-intent "
                                                         + "prompt (content-tap heads-up when the FSI "
                                                         + "permission is revoked) that restarts the "
                                                         + "journal-recorded outputs while visible — the "
                                                         + "only unattended camera restore; lights the "
                                                         + "screen by design",
        "StreamingSettingsDto.motionZones" to "Detection areas as main zones of disconnected "
                                              + "sub-region polygons in normalized picture space (0..1, "
                                              + "top-left origin); empty = the whole frame detects",
        "StreamingSettingsDto.motionPreRollSeconds" to "Seconds buffered in memory before a "
                                                       + "motion/sound event triggers (0 = off, uses the "
                                                       + "stream encoder)",
        "StreamingSettingsDto.keepAwakeEnabled" to "Keep the CPU awake for the process's whole life "
                                                   + "(the security-phone posture); released on quit",
        "StreamingSettingsDto.mqttPassword" to "Write-only: responses are blank",
        "StreamingSettingsDto.photoResolution" to "`MAX` (full standard sensor resolution) | "
                                                  + "`MATCH_STREAM` (bounded to the video resolution tier)",
        "StreamingSettingsDto.photoAspectRatio" to "`R16_9` | `R4_3`",
        "StreamingSettingsDto.photoJpegQuality" to "Still photo JPEG encoder quality (60–100)",
        "StreamingSettingsDto.photoMaximizeQuality" to "Prioritize still image quality over capture "
                                                       + "latency",
        "StreamingSettingsDto.rawCaptureEnabled" to "Capture DNG RAW alongside JPEG when supported by "
                                                    + "the bound camera",

        // StatusResponseDto
        "StatusResponseDto.thermal" to "`NORMAL` | `LIGHT` | `MODERATE` | `SEVERE` | `CRITICAL`",
        "StatusResponseDto.sessionMaxFps" to "Upper end of the bound camera session target range in fps",
        "StatusResponseDto.analysisSize" to "Bound CameraX analysis dimensions before rotation and scaling",
        "StatusResponseDto.illuminanceLux" to "Smoothed ambient illuminance in lux; null while unsampled",
        "StatusResponseDto.lightSensorAvailable" to "Whether the device exposes an ambient-light sensor",
        "StatusResponseDto.rawCaptureSupported" to "Whether the bound camera supports RAW+JPEG still "
                                                   + "capture",
        "StatusResponseDto.cameraBlockedByLock" to "A live stream's camera bind is being denied "
                                                   + "because the device is locked — outputs run, no "
                                                   + "frames flow",
        "StatusResponseDto.adaptiveBitrate" to "Present while the MJPEG adaptive bitrate is enabled",
        "StatusResponseDto.connectionQuality" to "Present while any stream is live",
        "StatusResponseDto.encodedVideoBitrate" to "The encoded pipeline's live target bitrate in bps",

        // EncodedStreamStatusDto
        "EncodedStreamStatusDto" to "The encoded lane's measured stream status — the encoder output's "
                                    + "real bitrate/fps over a sliding window, plus the configured "
                                    + "target, the encode geometry and the lane's quality level; present "
                                    + "while the encoded pipeline runs",
        "EncodedStreamStatusDto.qualityLevel" to "Where the encoded lane sits on the quality ladder "
                                                 + "(issue #41): the level the adaptive ladder adapts "
                                                 + "through, graded over the drain rate the encoded "
                                                 + "sinks report — `EXCELLENT` | `GOOD` | `FAIR` | "
                                                 + "`POOR` | `CRITICAL`. Absent on pre-issue-41 firmware",

        // WhepStreamStatusDto
        "WhepStreamStatusDto" to "The WHEP (WebRTC preview) lane's measured stream status — what "
                                 + "libwebrtc actually sent to the viewers, summed over the live viewer "
                                 + "sessions: measuredBitrateKbps and fps over the same sliding window, "
                                 + "plus the negotiated codec (lowercase, e.g. `vp8`/`h264`) and the "
                                 + "encoded frame size; those three are omitted until a report resolved "
                                 + "them, as are the path facts until the viewer's receiver reported "
                                 + "them. Independent of encodedStream (WHEP never crosses the shared "
                                 + "encoder, so both may be present). Present while at least one viewer "
                                 + "session has reported stats; absent on pre-issue-25 firmware",
        "WhepStreamStatusDto.roundTripTimeMs" to "What the viewer's receiver reported back about the "
                                                 + "path (issue #41): the describing viewer session's "
                                                 + "last round trip in milliseconds; omitted until a "
                                                 + "report carried one, and on pre-issue-41 firmware",
        "WhepStreamStatusDto.packetLossPercent" to "The share of the describing viewer's packets it "
                                                   + "never got, over the last 10 s of accounted send; "
                                                   + "omitted with no sample inside that window, and on "
                                                   + "pre-issue-41 firmware",
        "WhepStreamStatusDto.qualityLevel" to "Where the WHEP lane sits on the quality ladder (issue "
                                              + "#41): the worse of the round trip's rung and the loss's "
                                              + "— `EXCELLENT` | `GOOD` | `FAIR` | `POOR` | `CRITICAL`. "
                                              + "Omitted while neither fact was ever reported, and on "
                                              + "pre-issue-41 firmware",

        // StreamingStatusDto
        "StreamingStatusDto.rtspSubState" to "Sub-stream encoder readiness on this camera.",
        "StreamingStatusDto.rtspError" to "Last RTSP listener start failure while enabled and stopped. Cleared on successful start.",
        "StreamingStatusDto.rtmpStatus" to "`idle` | `connecting` | `connected` | `error`",
        "StreamingStatusDto.rtmpError" to "The readable reason while `rtmpStatus` is `error`; omitted "
                                          + "otherwise",
        "StreamingStatusDto.whipStatus" to "`idle` | `connecting` | `connected` | `error`",
        "StreamingStatusDto.whipError" to "The readable reason while `whipStatus` is `error`; omitted "
                                          + "otherwise",
        "StreamingStatusDto.srtStatus" to "`idle` | `connecting` | `connected` | `error`",
        "StreamingStatusDto.srtError" to "The readable reason while `srtStatus` is `error`; omitted "
                                         + "otherwise",
        "StreamingStatusDto.srtRttMs" to "The SRT push's measured round-trip time in ms (from full "
                                         + "ACKs); omitted while not connected",
        "StreamingStatusDto.whepClients" to "The live WHEP (WebRTC viewer) session count",

        // LensDto
        "LensDto.kind" to "Display role for localized chip labels: FRONT, BACK, ULTRAWIDE, WIDE, ZOOM, "
                          + "FOCAL_MM or CAMERA_ID (absent on pre-kind firmware, where clients fall back "
                          + "to label)",
        "LensDto.zoomRatio" to "Relative magnification for ZOOM lenses; null/absent otherwise",

        // StreamClientsResponseDto
        "StreamClientsResponseDto.httpClients[]" to "Connected HTTP viewer ids (`mjpeg_*` MJPEG, "
                                                           + "`ts_*` muxed-TS)",
        "StreamClientsResponseDto.maxHttp" to "The per-pump HTTP viewer cap (StreamDefaults.MAX_HTTP_CLIENTS, enforced independently by the MJPEG and muxed-TS pumps)",
        "StreamClientsResponseDto.whepCount" to "Live WHEP viewer sessions",
        "StreamClientsResponseDto.h264Count" to "`/ws/video` (WebCodecs preview) sockets",
        "StreamClientsResponseDto.hlsCount" to "Distinct HLS viewer addresses inside the demand window",
        "StreamClientsResponseDto.rtmpCount" to "1 while an RTMP push holds a connected publisher "
                                                + "session, else 0",
        "StreamClientsResponseDto.whipCount" to "1 while a WHIP push holds a connected publisher "
                                                + "session, else 0",
        "StreamClientsResponseDto.srtCount" to "1 while an SRT push holds a connected publisher "
                                               + "session, else 0",
        "StreamClientsResponseDto.httpClientAddresses" to "Each HTTP viewer's address, keyed by its "
                                                          + "id in `httpClients` (issue #41); a viewer "
                                                          + "whose address is unknown has no entry",
        "StreamClientsResponseDto.httpClientAddresses{}" to "The address the viewer connected from, "
                                                            + "without a port",

        // RtspClientDto
        "RtspClientDto.id" to "The RTSP session id — the kick target for DELETE "
                              + "/api/stream/clients/{clientId}",
        "RtspClientDto.connectedAtMs" to "Connect time, epoch milliseconds",
        "RtspClientDto.transport" to "The negotiated transport (`RTP/AVP/TCP;interleaved`, …)",
        "RtspClientDto.media[]" to "`video` | `audio` | `sub`",
        "RtspClientDto.playing" to "Whether any PLAY landed",
        "RtspClientDto.framesSent" to "Delivered video AUs",

        // TorchRequest
        "TorchRequest.enabled" to "The torch state",

        // SirenRequest
        "SirenRequest.siren" to "Siren state (omitted means off)",

        // IntervalCaptureConfig
        "IntervalCaptureConfig.intervalSeconds" to "1..3600",
        "IntervalCaptureConfig.flashMode" to "`ON` | `OFF` | `AUTO`",

        // RecordingFailureDto
        "RecordingFailureDto.reason" to "`start_failed` | `recording_error` | `start_dropped`",
        "RecordingFailureDto.detail" to "Optional diagnostic detail (`foreground_start_refused`, "
                                        + "`camera_bind_refused`, `launch_refused`, or a CameraX error "
                                        + "name)",
        "RecordingFailureDto.atMs" to "Monotonic wall-clock failure timestamp in ms",

        // RecordingStatusDto
        "RecordingStatusDto.lastFailure" to "Latest post-accept failure; absent until one occurs",

        // RecordingConfig
        "RecordingConfig.quality" to "`HIGH` | `MEDIUM` | `LOW`",
        "RecordingConfig.startTimeMs" to "Schedule: start at this wall-clock moment",
        "RecordingConfig.trigger" to "Provenance stamp carried onto the finalized capture's history "
                                     + "entry: `MANUAL` | `MOTION` | `SOUND` | `SCHEDULED` | "
                                     + "`CONTINUOUS_LOOP` | `INTERVAL`",
        "RecordingConfig.preRollSeconds" to "Pre-event buffer seconds to prepend (0 for rollover or "
                                            + "non-buffered takes)",
        "RecordingConfig.usePreRollMuxer" to "Whether to route this take through the EncodedStreamHub "
                                             + "+ MediaMuxer backend",

        // RecordingSessionDto
        "RecordingSessionDto.trigger" to "`manual` | `motion` | `sound` | `continuous` | `scheduled` | "
                                         + "`interval`",
        "RecordingSessionDto.mediaId" to "The capture-history id; omitted when nothing is linked",
        "RecordingSessionDto.playbackStartMs" to "Wall-clock origin of the file's first frame; when " +
                                                 "present, `startMs` is this origin. Omitted on rows " +
                                                 "with no origin (legacy/adopted captures)",
        "RecordingSessionDto.hasAudio" to "Whether the file carries an audio track; omitted when unknown",
        "RecordingSessionDto.timingQuality" to "`verified` | `approx`: how far the playback origin " +
                                               "+ duration can be trusted as a file-position mapping; " +
                                               "omitted when there is no origin",

        // RecordingMarkerDto
        "RecordingMarkerDto.type" to "`motion` | `sound` | `tamper`",
        "RecordingMarkerDto.labels[]" to "ML/YAMNet class labels the event carried",
        "RecordingMarkerDto.durationMs" to "The event's own span when it has closed; omitted while " +
                                             "open or on kinds without one",
        "RecordingMarkerDto.status" to "`ready` (inside exactly one verified span; `mediaId` + " +
                                       "`offsetMs` name the jump) | `unresolved` (no verified span: " +
                                       "a gap, an approximate span, or deleted media) | `ambiguous` " +
                                       "(overlapping verified spans)",
        "RecordingMarkerDto.mediaId" to "The capture-history id to jump into; present only when " +
                                          "`status` is `ready`",
        "RecordingMarkerDto.offsetMs" to "Milliseconds from the file's first frame to the marker; " +
                                           "present only when `status` is `ready`",

        // RecordingSessionsResponseDto additions (issue #50)
        "RecordingSessionsResponseDto.dayStartMs" to "The requested day's start, epoch milliseconds, " +
                                                       "in `zoneId`; omitted by older servers",
        "RecordingSessionsResponseDto.dayEndMs" to "The requested day's exclusive end (23/25 h across " +
                                                     "a DST change); omitted by older servers",
        "RecordingSessionsResponseDto.zoneId" to "The camera's zone id the day bounds were computed " +
                                                   "in; omitted by older servers",
        "RecordingSessionsResponseDto.markers[]" to "The day's resolved detection markers, oldest first",
        "RecordingSessionsResponseDto.markersTruncated" to "True when the retained marker history is " +
                                                             "at its bound and older markers may have " +
                                                             "been evicted",

        // GalleryItemDto
        "GalleryItemDto.type" to "`PHOTO` | `VIDEO`",

        // DetectionEventDto
        "DetectionEventDto.type" to "`motion` | `sound` | `tamper`",
        "DetectionEventDto.snapshotJpegBase64" to "Downscaled trigger frame; omitted on the export routes",
        "DetectionEventDto.labels[]" to "ML/YAMNet class labels",
        "DetectionEventDto.clipMediaId" to "MediaStore id once the bounded recording finalized; the "
                                           + "first clip on an event with several",
        "DetectionEventDto.photoId" to "Id of the photo the event's auto-capture saved — its gallery "
                                       + "entry id, which `/api/media/<id>` and the gallery page resolve "
                                       + "directly (unlike `clipMediaId`); absent until it saved and on "
                                       + "events that took no photo",
        "DetectionEventDto.photoFileName" to "File name of the event's photo, linked together with "
                                             + "`photoId`",
        "DetectionEventDto.url" to "Dashboard deep link: `#/gallery/<clipMediaId>` or `#/events`",
        "DetectionEventDto.changedCells" to "Motion only: the cells that changed inside the zones in "
                                            + "the sample that triggered the event",
        "DetectionEventDto.threshold" to "Motion only: the luma distance a cell had to move to count "
                                         + "as changed, at the trigger",
        "DetectionEventDto.durationMs" to "Motion only: the session's span, first motion to last; "
                                          + "written when the session closes",
        "DetectionEventDto.peakChangedCells" to "Motion only: the most changed cells any of the "
                                                + "session's episodes showed at once",
        "DetectionEventDto.gateOutcome" to "Motion only: `passed` | `no_verdict` | `off`",
        "DetectionEventDto.gateReason" to "Which frame passed (`first_frame`, `second_frame`, "
                                          + "`recheck`), or why there was no verdict "
                                          + "(`model_unavailable`, `inference_failed`, `no_frame`, `busy`)",
        "DetectionEventDto.labelScores" to "Motion only: the score each label was seen at, by label",
        "DetectionEventDto.value" to "The detector's metric: motion peak luma distance, sound RMS "
                                     + "percent, or tamper battery percent; absent on events recorded "
                                     + "before the log persisted it",
        "DetectionEventDto.acknowledgedAtMs" to "When the event was triaged read; absent while unread",

        // DetectionEventClipDto
        "DetectionEventClipDto.clipMediaId" to "MediaStore id of the clip",

        // DetectionStatsResponseDto
        "DetectionStatsResponseDto.motion" to "The motion pipeline's own counters, since the app "
                                              + "process started; absent on a device without them",

        // MotionCountersDto
        "MotionCountersDto.sinceMs" to "When the counting started (the app process's start), "
                                       + "wall-clock ms",
        "MotionCountersDto.episodes" to "Motion episodes the detector reported",
        "MotionCountersDto.gatePassed" to "Episodes the gate let through on a class at or above the floor",
        "MotionCountersDto.gateSuppressed" to "Episodes the gate suppressed: two frames with nothing "
                                              + "allowed",
        "MotionCountersDto.gateNoVerdict" to "Episodes that passed with no verdict: no model, a failed "
                                             + "inference, or no frame",
        "MotionCountersDto.sessions" to "Motion sessions that opened — one event each",
        "MotionCountersDto.rebaselines" to "Samples that re-seeded both backgrounds because most of "
                                           + "the grid changed at once",

        // MotionLiveDto
        "MotionLiveDto.stale" to "No sample in the last two seconds (camera off, detection idle): "
                                 + "nothing below is current",
        "MotionLiveDto.cols" to "The upright grid's columns",
        "MotionLiveDto.rows" to "The upright grid's rows",
        "MotionLiveDto.changed" to "The changed cells, bit-packed row-major from the upright picture's "
                                   + "top-left (MSB first), base64",
        "MotionLiveDto.changedCells" to "Changed cells inside the zones: the count an episode is "
                                        + "judged by",
        "MotionLiveDto.threshold" to "The luma distance a cell had to move to count as changed",
        "MotionLiveDto.minAreaCells" to "Changed cells an episode needs at the current sensitivity",
        "MotionLiveDto.hit" to "Whether this sample alone cleared the minimum area",
        "MotionLiveDto.active" to "Whether a motion episode is open",

        // MotionBoxDto
        "MotionBoxDto.bottom" to "Each edge a 0..1 fraction of the upright picture, from its top-left",

        // SuppressedEpisodesResponseDto
        "SuppressedEpisodesResponseDto.cap" to "How many entries the record keeps at most",

        // SuppressedEpisodeDto
        "SuppressedEpisodeDto.labels" to "Every label the gate's last frame found, with its score — "
                                         + "whatever the confidence floor",
        "SuppressedEpisodeDto.changedCells" to "Changed cells inside the zones when the episode opened",
        "SuppressedEpisodeDto.threshold" to "The luma threshold the episode was judged by",
        "SuppressedEpisodeDto.snapshotUrl" to "GET route of the snapshot: "
                                              + "`/api/detection/suppressed/{id}/snapshot`",

        // SuppressedSnapshotResponseDto
        "SuppressedSnapshotResponseDto.snapshotJpegBase64" to "Downscaled frame at the time of the "
                                                              + "suppression",

        // DailyCountDto
        "DailyCountDto.day" to "`YYYY-MM-DD`, UTC",

        // SystemInfoResponseDto
        "SystemInfoResponseDto.canScheduleExactAlarms" to "AlarmManager.canScheduleExactAlarms(); "
                                                          + "absent below API 31",
        "SystemInfoResponseDto.isIgnoringBatteryOptimizations" to "The app is on the "
                                                                  + "battery-optimization allowlist (the "
                                                                  + "Unrestricted state)",
        "SystemInfoResponseDto.isDeviceInDozeMode" to "The device is in doze (device-idle) mode at "
                                                      + "snapshot time",
        "SystemInfoResponseDto.batteryOptimizationState" to "`UNRESTRICTED` | `OPTIMIZED` | "
                                                            + "`RESTRICTED` — the Settings > Battery "
                                                            + "per-app state",
        "SystemInfoResponseDto.crashRelaunch" to "The crash-relaunch loop guard: crashCount + state "
                                                 + "(`ARM` | `BACKOFF` | `GIVE_UP`)",
        "SystemInfoResponseDto.heartbeat" to "The alarm heartbeat: armed, misses, and the last "
                                             + "escalation tier",

        // BatteryDetailDto
        "BatteryDetailDto.temperatureTenthsC" to "Tenths of a degree Celsius, as the platform reports "
                                                 + "it; omitted when absent",
        "BatteryDetailDto.voltageMillivolts" to "Millivolts; omitted when absent",
        "BatteryDetailDto.health" to "The platform's health constant name (`good`, `overheat`, …); "
                                     + "omitted when unknown",
        "BatteryDetailDto.batteryChargeCounterMah" to "The battery charge counter in mAh; omitted when "
                                                      + "the device does not report it",
        "BatteryDetailDto.batteryCurrentMicroAmps" to "The instant battery current in microamperes, "
                                                      + "signed as the platform reports it; omitted when "
                                                      + "unsupported",
        "BatteryDetailDto.batteryCycleCount" to "The charge-cycle count (API 34+); omitted below "
                                                + "Android 14 or when untracked",

        // CrashRelaunchTelemetryDto
        "CrashRelaunchTelemetryDto.state" to "`ARM` | `BACKOFF` | `GIVE_UP`",

        // HeartbeatTelemetryDto
        "HeartbeatTelemetryDto.tier" to "The last escalation tier (`SOFT` | `MEDIUM` | `SOFT_RESTART` "
                                        + "| `RELAUNCH`); omitted until a verdict exists",

        // AuditEntryDto
        "AuditEntryDto.action" to "`\"POST /api/settings\"`, `login.failed`, …",
        "AuditEntryDto.outcome" to "`ok` | `error`",
        "AuditEntryDto.remoteIp" to "The address the request came from; empty where none is known and "
                                    + "on entries recorded before the field existed",
        "AuditEntryDto.id" to "The entry's own id — the cursor paging anchor; empty only on "
                              + "entries recorded before ids existed",
        "AuditEntryDto.actorKind" to "The credential lane that acted: `session` | `basic` | `token` "
                                     + "| `local`; empty on pre-lane entries",
        "AuditEntryDto.role" to "The caller's role (`admin` | `viewer`); empty on pre-lane entries",
        "AuditEntryDto.sessionPrefix" to "The session token's public prefix (session lane only); "
                                         + "empty otherwise",

        // AuthConfigDto
        "AuthConfigDto.username" to "Admin sessions only on GET; viewer sessions get the redacted view",
        "AuthConfigDto.password" to "Write-only on PUT; always blank on GET",
        "AuthConfigDto.viewerPassword" to "Write-only on PUT; always blank on GET",
        "AuthConfigDto.sessionsExpire" to "Whether admin sign-ins run out after 24 hours (issue #41); "
                                          + "always sent on GET, and left out on a write it keeps the "
                                          + "stored value",
        "AuthConfigDto.viewerSessionsExpire" to "Whether viewer sign-ins run out after 24 hours (issue "
                                                + "#41); always sent on GET, and left out on a write it "
                                                + "keeps the stored value",
        "AuthConfigDto.trustForwardedClientIp" to "Whether a reverse proxy's X-Forwarded-For / "
                                                  + "X-Real-IP headers may name the caller in the "
                                                  + "recorded addresses (issue #41); always sent on GET, "
                                                  + "and left out on a write it keeps the stored value",

        // SessionListResponse
        "SessionListResponse" to "The live session list (admin sessions only).",
        "SessionDto.tokenPrefix" to "The first 12 hex characters of the session token — the revocation "
                                    + "id for DELETE /api/auth/sessions/{sessionId}, which revokes every "
                                    + "session sharing it",
        "SessionDto.expiresAtMs" to "Session expiry, epoch milliseconds; absent when the session never "
                                    + "runs out (issue #41)",
        "SessionDto.role" to "`admin` | `viewer`",
        "SessionDto.remoteIp" to "The address the session was signed in from; empty where none was "
                                 + "kept and for sessions that predate the field",
        "SessionListResponse.count" to "The number of live sessions",

        // VapidPublicKeyDto
        "VapidPublicKeyDto.publicKey" to "base64url, 65-byte uncompressed P-256 point",

        // PushSubscriptionDto
        "PushSubscriptionDto.endpoint" to "The push-service endpoint URL",

        // PushSubscribeRequest
        "PushSubscribeRequest.endpoint" to "The push-service endpoint URL",
        "PushSubscribeRequest.p256dh" to "base64url, 65-byte uncompressed P-256 point — never echoed "
                                         + "back by any response",
        "PushSubscribeRequest.auth" to "base64url, 16-byte auth secret — never echoed back by any "
                                       + "response",
        "PushSubscribeRequest.labels[]" to "Optional free-form browser label, for forward compatibility",

        // UnifiedPushTargetsResponseDto
        "UnifiedPushTargetsResponseDto.maxTargets" to "The receiver population cap",
        "UnifiedPushTargetsResponseDto.vapidPublicKey" to "base64url, 65-byte uncompressed P-256 point",

        // UnifiedPushTargetDto
        "UnifiedPushTargetDto.endpoint" to "The distributor capability URL (sensitive)",
        "UnifiedPushTargetDto.instance" to "The distributor instance the receiver registered on",
        "UnifiedPushTargetDto.label" to "A human-readable target name",
        "UnifiedPushTargetDto.distributor" to "The distributor package, informational",

        // UnifiedPushRegisterRequest
        "UnifiedPushRegisterRequest.endpoint" to "The RFC 8030 endpoint from the distributor",
        "UnifiedPushRegisterRequest.p256dh" to "base64url, 65-byte uncompressed P-256 point",
        "UnifiedPushRegisterRequest.auth" to "base64url, 16-byte auth secret",
        "UnifiedPushRegisterRequest.instance" to "Distributor instance; blank folds to `default`",
        "UnifiedPushRegisterRequest.label" to "Optional human-readable target name",
        "UnifiedPushRegisterRequest.distributor" to "Optional distributor package name",
        "UnifiedPushRegisterRequest.replacedEndpoint" to "The rotated-away endpoint to retire atomically",

        // UnifiedPushRegisterResponseDto
        "UnifiedPushRegisterResponseDto.count" to "The receiver count after the attempt",
        "UnifiedPushRegisterResponseDto.error" to "The readable rejection reason when success is false",

        // UnifiedPushRemoveRequest
        "UnifiedPushRemoveRequest.endpoint" to "The target endpoint to remove",

        // UnifiedPushRemoveResponseDto
        "UnifiedPushRemoveResponseDto.success" to "The request was well-formed; removal is idempotent",
        "UnifiedPushRemoveResponseDto.removed" to "A target was actually present",
    )

    /**
     * The clamp one property is held to — a numeric span, a text length or a
     * list size — each declared end cited from the constant that owns it.
     */
    class Bounds(
        val min: Number? = null,
        val max: Number? = null,
        val maxLength: Int? = null,
        val maxItems: Int? = null,
    )

    /**
     * The clamps, keyed `Schema.property`. Every end cites the constant the
     * store, a sanitizer or a policy clamps through (never a re-copied
     * literal; a bare `0` is a floor with no separate constant). A span whose
     * real bound is a device capability (the camera's live ranges, which
     * /api/status publishes) or a sentinel (mlModelProgress's -1 = none)
     * stays out — where a bound is not derivable it is omitted, not invented.
     */
    val numericBounds: Map<String, Bounds> = mapOf(
        // ── StreamingSettingsDto: the persisted streaming clamps (StreamDefaults) ──
        "StreamingSettingsDto.port" to Bounds(
            StreamDefaults.WEB_PORT_MIN,
            StreamDefaults.WEB_PORT_MAX,
        ),
        "StreamingSettingsDto.jpegQuality" to Bounds(
            StreamDefaults.JPEG_QUALITY_MIN,
            StreamDefaults.JPEG_QUALITY_MAX,
        ),
        "StreamingSettingsDto.streamAudioBitrateKbps" to Bounds(
            StreamDefaults.AUDIO_BITRATE_MIN_KBPS,
            StreamDefaults.AUDIO_BITRATE_MAX_KBPS,
        ),
        "StreamingSettingsDto.streamAudioChannels" to Bounds(
            StreamDefaults.AUDIO_CHANNELS_MIN,
            StreamDefaults.AUDIO_CHANNELS_MAX,
        ),
        "StreamingSettingsDto.rtspPort" to Bounds(
            StreamDefaults.RTSP_PORT_MIN,
            StreamDefaults.RTSP_PORT_MAX,
        ),
        "StreamingSettingsDto.hlsDvrSegments" to Bounds(
            0,
            StreamDefaults.HLS_DVR_SEGMENTS_MAX,
        ),
        "StreamingSettingsDto.watchdogMaxRetries" to Bounds(
            StreamDefaults.WATCHDOG_MAX_RETRIES_MIN,
            StreamDefaults.WATCHDOG_MAX_RETRIES_MAX,
        ),
        "StreamingSettingsDto.watchdogCheckIntervalSeconds" to Bounds(
            StreamDefaults.WATCHDOG_CHECK_INTERVAL_MIN_SECONDS,
            StreamDefaults.WATCHDOG_CHECK_INTERVAL_MAX_SECONDS,
        ),
        "StreamingSettingsDto.motionSensitivityPercent" to Bounds(
            StreamDefaults.MOTION_SENSITIVITY_MIN,
            StreamDefaults.MOTION_SENSITIVITY_MAX,
        ),
        "StreamingSettingsDto.motionPreRollSeconds" to Bounds(
            StreamDefaults.MOTION_PRE_ROLL_MIN_SECONDS,
            StreamDefaults.MOTION_PRE_ROLL_MAX_SECONDS,
        ),
        "StreamingSettingsDto.motionPostRollSeconds" to Bounds(
            StreamDefaults.MOTION_POST_ROLL_MIN_SECONDS,
            StreamDefaults.MOTION_POST_ROLL_MAX_SECONDS,
        ),
        "StreamingSettingsDto.motionArmStartMinute" to Bounds(
            0,
            StreamDefaults.MINUTES_PER_DAY - 1,
        ),
        "StreamingSettingsDto.motionArmEndMinute" to Bounds(
            0,
            StreamDefaults.MINUTES_PER_DAY - 1,
        ),
        "StreamingSettingsDto.motionArmDaysMask" to Bounds(
            StreamDefaults.MOTION_ARM_DAYS_MASK_MIN,
            StreamDefaults.MOTION_ARM_DAYS_MASK_MAX,
        ),
        "StreamingSettingsDto.soundThresholdPercent" to Bounds(
            StreamDefaults.SOUND_THRESHOLD_MIN,
            StreamDefaults.SOUND_THRESHOLD_MAX,
        ),
        "StreamingSettingsDto.alertQuietHoursStartMinute" to Bounds(
            0,
            StreamDefaults.MINUTES_PER_DAY - 1,
        ),
        "StreamingSettingsDto.alertQuietHoursEndMinute" to Bounds(
            0,
            StreamDefaults.MINUTES_PER_DAY - 1,
        ),
        "StreamingSettingsDto.motionCooldownSeconds" to Bounds(
            StreamDefaults.MOTION_COOLDOWN_MIN_SECONDS,
            StreamDefaults.MOTION_COOLDOWN_MAX_SECONDS,
        ),
        "StreamingSettingsDto.soundCooldownSeconds" to Bounds(
            StreamDefaults.SOUND_COOLDOWN_MIN_SECONDS,
            StreamDefaults.SOUND_COOLDOWN_MAX_SECONDS,
        ),
        "StreamingSettingsDto.soundClassificationConfidencePercent" to Bounds(
            StreamDefaults.SOUND_CLASSIFICATION_MIN_PERCENT,
            StreamDefaults.SOUND_CLASSIFICATION_MAX_PERCENT,
        ),
        "StreamingSettingsDto.mlMinScorePercent" to Bounds(
            StreamDefaults.ML_SCORE_MIN_PERCENT,
            StreamDefaults.ML_SCORE_MAX_PERCENT,
        ),
        "StreamingSettingsDto.continuousSegmentMinutes" to Bounds(
            StreamDefaults.CONTINUOUS_SEGMENT_MIN_MINUTES,
            StreamDefaults.CONTINUOUS_SEGMENT_MAX_MINUTES,
        ),
        "StreamingSettingsDto.sirenDurationSeconds" to Bounds(
            StreamDefaults.SIREN_DURATION_MIN_SECONDS,
            StreamDefaults.SIREN_DURATION_MAX_SECONDS,
        ),
        "StreamingSettingsDto.autoDeterrenceCooldownSeconds" to Bounds(
            StreamDefaults.AUTO_DETERRENCE_COOLDOWN_MIN_SECONDS,
            StreamDefaults.AUTO_DETERRENCE_COOLDOWN_MAX_SECONDS,
        ),
        "StreamingSettingsDto.mqttBrokerPort" to Bounds(
            StreamDefaults.MQTT_PORT_MIN,
            StreamDefaults.MQTT_PORT_MAX,
        ),
        "StreamingSettingsDto.captureRetentionDays" to Bounds(
            StreamDefaults.RETENTION_DAYS_MIN,
            StreamDefaults.RETENTION_DAYS_MAX,
        ),
        "StreamingSettingsDto.eventRetentionDays" to Bounds(
            StreamDefaults.RETENTION_DAYS_MIN,
            StreamDefaults.RETENTION_DAYS_MAX,
        ),
        "StreamingSettingsDto.statsRetentionDays" to Bounds(
            StreamDefaults.RETENTION_DAYS_MIN,
            StreamDefaults.RETENTION_DAYS_MAX,
        ),
        "StreamingSettingsDto.auditRetentionDays" to Bounds(
            StreamDefaults.RETENTION_DAYS_MIN,
            StreamDefaults.RETENTION_DAYS_MAX,
        ),
        "StreamingSettingsDto.skinSmoothingPercent" to Bounds(
            StreamDefaults.SMOOTHING_MIN_PERCENT, StreamDefaults.SMOOTHING_MAX_PERCENT,
        ),
        "StreamingSettingsDto.videoBitrateKbps" to Bounds(StreamDefaults.BITRATE_AUTO_KBPS, StreamDefaults.VIDEO_BITRATE_MAX_KBPS),
        "StreamingSettingsDto.recordingBitrateKbps" to Bounds(StreamDefaults.BITRATE_AUTO_KBPS, StreamDefaults.RECORDING_BITRATE_MAX_KBPS),
        "StreamingSettingsDto.storageQuotaMb" to Bounds(
            StreamDefaults.STORAGE_QUOTA_MB_MIN,
            StreamDefaults.STORAGE_QUOTA_MB_MAX,
        ),
        "StreamingSettingsDto.photoJpegQuality" to Bounds(
            PhotoCapturePlan.PHOTO_JPEG_QUALITY_MIN,
            PhotoCapturePlan.PHOTO_JPEG_QUALITY_MAX,
        ),
        // The overlay block's wire clamps (OverlaySettings.normalized).
        "StreamingSettingsDto.overlayFontSize" to Bounds(
            OverlaySettings.FONT_SIZE_MIN,
            OverlaySettings.FONT_SIZE_MAX,
        ),
        "StreamingSettingsDto.overlayPadding" to Bounds(
            OverlaySettings.PADDING_MIN,
            OverlaySettings.PADDING_MAX,
        ),
        "StreamingSettingsDto.overlayLineHeight" to Bounds(
            OverlaySettings.LINE_HEIGHT_MIN,
            OverlaySettings.LINE_HEIGHT_MAX,
        ),
        // ── the zones' rectangles (MaskingZone.normalized / MotionZone.normalized) ──
        "MaskingZoneDto.x" to Bounds(
            MotionZone.COORD_MIN.toDouble(),
            MotionZone.COORD_MAX.toDouble(),
        ),
        "MaskingZoneDto.y" to Bounds(
            MotionZone.COORD_MIN.toDouble(),
            MotionZone.COORD_MAX.toDouble(),
        ),
        "MaskingZoneDto.width" to Bounds(
            MotionZone.SIZE_MIN.toDouble(),
            MotionZone.SIZE_MAX.toDouble(),
        ),
        "MaskingZoneDto.height" to Bounds(
            MotionZone.SIZE_MIN.toDouble(),
            MotionZone.SIZE_MAX.toDouble(),
        ),
        "MaskingZoneDto.pixelateSize" to Bounds(
            MaskingZone.PIXELATE_SIZE_MIN,
            MaskingZone.PIXELATE_SIZE_MAX,
        ),
        "MaskingZoneDto.blurRadius" to Bounds(
            MaskingZone.BLUR_RADIUS_MIN.toDouble(),
            MaskingZone.BLUR_RADIUS_MAX.toDouble(),
        ),
        "MotionZoneDto.x" to Bounds(
            MotionZone.COORD_MIN.toDouble(),
            MotionZone.COORD_MAX.toDouble(),
        ),
        "MotionZoneDto.y" to Bounds(
            MotionZone.COORD_MIN.toDouble(),
            MotionZone.COORD_MAX.toDouble(),
        ),
        "MotionZoneDto.width" to Bounds(
            MotionZone.SIZE_MIN.toDouble(),
            MotionZone.SIZE_MAX.toDouble(),
        ),
        "MotionZoneDto.height" to Bounds(
            MotionZone.SIZE_MIN.toDouble(),
            MotionZone.SIZE_MAX.toDouble(),
        ),
        "ZonePointDto.x" to Bounds(
            MotionZone.COORD_MIN.toDouble(),
            MotionZone.COORD_MAX.toDouble(),
        ),
        "ZonePointDto.y" to Bounds(
            MotionZone.COORD_MIN.toDouble(),
            MotionZone.COORD_MAX.toDouble(),
        ),
        // ── the status read-out ──
        "StatusResponseDto.illuminanceLux" to Bounds(
            StreamDefaults.LIGHT_SENSOR_MIN_LUX,
            StreamDefaults.LIGHT_SENSOR_MAX_LUX,
        ),
        // ── CameraSettingsDto: the persistence clamps (CameraSettings). The
        // device's live ranges win at apply time; these are the spans a stored
        // or PUT value is coerced into, and the ones a client drives inside
        // before /api/status publishes the ranges. ──
        "CameraSettingsDto.exposureCompensation" to Bounds(
            CameraSettings.EXPOSURE_COMPENSATION_MIN,
            CameraSettings.EXPOSURE_COMPENSATION_MAX,
        ),
        "CameraSettingsDto.iso" to Bounds(
            CameraSettings.ISO_RANGE_MIN,
            CameraSettings.ISO_RANGE_MAX,
        ),
        "CameraSettingsDto.focusDistance" to Bounds(
            0,
            CameraSettings.FOCUS_DISTANCE_MAX,
        ),
        "CameraSettingsDto.colorTemperature" to Bounds(
            CameraSettings.COLOR_TEMPERATURE_MIN,
            CameraSettings.COLOR_TEMPERATURE_MAX,
        ),
        "CameraSettingsDto.zoomRatio" to Bounds(
            CameraSettings.ZOOM_RATIO_MIN,
            CameraSettings.ZOOM_RATIO_MAX,
        ),
        "CameraSettingsDto.frameRate" to Bounds(
            CameraSettings.FRAME_RATE_MIN,
            CameraSettings.FRAME_RATE_MAX,
        ),
        // ── the capture request bodies: the ceilings their policies clamp to
        // (the floors are the sentinels 0 = unbounded / no repeat, and a
        // capture count of at least one, which no constant declares) ──
        "IntervalCaptureConfig.intervalSeconds" to Bounds(
            IntervalCapturePolicy.MIN_INTERVAL_SECONDS,
            IntervalCapturePolicy.MAX_INTERVAL_SECONDS,
        ),
        "IntervalCaptureConfig.totalCaptures" to Bounds(
            max = IntervalCapturePolicy.TOTAL_CAPTURES_MAX,
        ),
        "RecordingConfig.durationSeconds" to Bounds(
            max = RecordingConfig.MAX_DURATION_SECONDS,
        ),
        "RecordingConfig.repeatIntervalSeconds" to Bounds(
            max = RecordingConfig.MAX_REPEAT_SECONDS,
        ),
        // ── AutomationRule: the clamp spans the schedule policy sanitizes into ──
        "AutomationRule.minuteOfDay" to Bounds(
            0,
            StreamDefaults.MINUTES_PER_DAY - 1,
        ),
        "AutomationRule.daysMask" to Bounds(
            StreamDefaults.MOTION_ARM_DAYS_MASK_MIN,
            StreamDefaults.MOTION_ARM_DAYS_MASK_MAX,
        ),
        "AutomationRule.cooldownSeconds" to Bounds(
            StreamDefaults.AUTOMATION_COOLDOWN_MIN_SECONDS,
            StreamDefaults.AUTOMATION_COOLDOWN_MAX_SECONDS,
        ),
        "AutomationRule.missedWindowMinutes" to Bounds(
            StreamDefaults.AUTOMATION_MISSED_WINDOW_MIN_MINUTES,
            StreamDefaults.AUTOMATION_MISSED_WINDOW_MAX_MINUTES,
        ),
        // ── the web UI layout: the clamps its sanitizer stores a layout within ──
        "WebUiColumnDto.widthPx" to Bounds(
            StreamDefaults.COLUMN_WIDTH_MIN_PX,
            StreamDefaults.COLUMN_WIDTH_MAX_PX,
        ),
        "WebUiLayoutDto.sections" to Bounds(
            maxItems = StreamDefaults.MAX_SECTIONS,
        ),
        "WebUiLayoutDto.presets" to Bounds(
            maxItems = StreamDefaults.MAX_CUSTOM_PRESETS,
        ),
        "WebUiSectionPlacementDto.hiddenItems" to Bounds(
            maxItems = StreamDefaults.MAX_CUSTOM_ITEMS_PER_SECTION,
        ),
        "WebUiSectionPlacementDto.items" to Bounds(
            maxItems = StreamDefaults.MAX_CUSTOM_ITEMS_PER_SECTION,
        ),
        "WebUiSectionPlacementDto.customTitle" to Bounds(
            maxLength = StreamDefaults.MAX_TITLE_LENGTH,
        ),
        "WebUiLayoutPresetDto.name" to Bounds(
            maxLength = StreamDefaults.MAX_PRESET_NAME_LENGTH,
        ),
    )

    /**
     * One closed wire vocabulary: published as the schema [name] and
     * referenced (`$ref`) from each property in [properties] (`Schema.key`).
     * [cited] are taken from the enum, the sealed hierarchy or the constant
     * set that owns the spelling — never re-typed. An integral value is held
     * as a Long, the form [parse] reads a wire number in, so the two compare.
     */
    class Vocabulary(val name: String, cited: List<Any>, vararg val properties: String) {
        val values: List<Any> = cited.map { if (it is Number) it.toLong() else it }
    }

    /**
     * The closed wire vocabularies, in order of first use: the values a
     * client branches on, each published once as a named schema and spoken
     * by every property that cites it. A field a client treats as an opaque
     * string (`qualityLevel`, `sceneMode`, a refusal `reason`) stays out; so
     * does one whose spelling has no public owner to cite — the layout's
     * `widthPreset` and `kind`, whose constants are WebUiLayoutPolicy's own
     * (their values are prose on the property).
     */
    val vocabularies: List<Vocabulary> = listOf(
        // The handler's wire names for the CameraErrorPolicy verdicts it reports.
        Vocabulary(
            "CameraResetVerdict",
            listOf(
                SystemWebHandler.VERDICT_REBIND,
                SystemWebHandler.VERDICT_CAMERAX_HANDLES,
                SystemWebHandler.VERDICT_REBOOT_REQUIRED,
                SystemWebHandler.VERDICT_WAIT_CAMERA_ADDED,
            ),
            "CameraResetResponse.verdict",
        ),
        Vocabulary(
            "MotionCaptureState",
            listOf(MotionCaptureWebHandler.STATE_STARTED, MotionCaptureWebHandler.STATE_STOPPED),
            "MotionCaptureResponseDto.state",
        ),
        Vocabulary(
            "AutomationIconVocabulary",
            AutomationIconVocabulary.ALL.toList(),
            "AutomationCatalogTriggerDto.icon",
            "AutomationCatalogConditionDto.icon",
            "AutomationCatalogActionDto.icon",
        ),
        Vocabulary("AutomationParamKind", ParamKind.entries.map { it.name }, "AutomationCatalogParamDto.kind"),
        Vocabulary("AutomationCatchUp", CatchUpClass.entries.map { it.name }, "AutomationCatalogActionDto.catchUp"),
        Vocabulary("AutomationMissedRunPolicy", MissedRunPolicy.entries.map { it.id }, "AutomationRule.missedRunPolicy"),
        Vocabulary("AutomationConditionMode", ConditionMode.entries.map { it.id }, "AutomationRule.conditionMode"),
        Vocabulary("FocusMode", FocusMode.entries.map { it.name }, "CameraSettingsDto.focusMode"),
        Vocabulary("WhiteBalance", WhiteBalance.entries.map { it.name }, "CameraSettingsDto.whiteBalance"),
        Vocabulary("Resolution", Resolution.entries.map { it.name }, "CameraSettingsDto.resolution"),
        Vocabulary("HdrMode", HdrMode.entries.map { it.name }, "CameraSettingsDto.hdrMode"),
        Vocabulary("NightVisionMode", NightVisionMode.entries.map { it.name }, "CameraSettingsDto.nightVisionMode"),
        Vocabulary("OutputRotation", OutputRotationPolicy.VALID_DEGREES.toList(), "CameraSettingsDto.outputRotation"),
        Vocabulary("MaskingType", MaskingType.entries.map { it.name }, "MaskingZoneDto.type"),
        Vocabulary("RtspInputFormat", RtspInputFormat.entries.map { it.name }, "StreamingSettingsDto.rtspInputFormat"),
        Vocabulary("RtspResolution", RtspResolution.entries.map { it.wireName }, "StreamingSettingsDto.rtspResolution"),
        Vocabulary("RtspVideoCodec", RtspVideoCodec.entries.map { it.wireName }, "StreamingSettingsDto.rtspVideoCodec"),
        Vocabulary("BackupTarget", BackupTarget.entries.map { it.wireName }, "StreamingSettingsDto.backupTarget"),
        Vocabulary("OverlayPosition", OverlayPosition.entries.map { it.name }, "StreamingSettingsDto.overlayPosition"),
        Vocabulary("PhotoResolution", PhotoResolution.entries.map { it.name }, "StreamingSettingsDto.photoResolution"),
        Vocabulary("PhotoAspectRatio", PhotoAspectRatio.entries.map { it.name }, "StreamingSettingsDto.photoAspectRatio"),
        Vocabulary(
            "MlModelState",
            listOf(
                DownloadedModelStore.STATE_NOT_DOWNLOADED,
                DownloadedModelStore.STATE_DOWNLOADING,
                DownloadedModelStore.STATE_READY,
                DownloadedModelStore.STATE_FAILED,
            ),
            "StreamingSettingsDto.mlModelState",
        ),
        Vocabulary("ThermalState", ThermalState.entries.map { it.name }, "StatusResponseDto.thermal"),
        // The three sealed status hierarchies (RtmpStatus, WhipStatus, SrtStatus)
        // each pin the same four words; the first stands for all of them.
        Vocabulary(
            "PushStatus",
            listOf(RtmpStatus.Idle, RtmpStatus.Connecting, RtmpStatus.Connected, RtmpStatus.Error("")).map { it.wireName },
            "StreamingStatusDto.rtmpStatus",
            "StreamingStatusDto.whipStatus",
            "StreamingStatusDto.srtStatus",
        ),
        Vocabulary("LensKind", LensLabelKind.entries.map { it.name }, "LensDto.kind"),
        Vocabulary("FlashMode", FlashMode.entries.map { it.name }, "IntervalCaptureConfig.flashMode"),
        Vocabulary("RecordingQuality", RecordingQuality.entries.map { it.name }, "RecordingConfig.quality"),
        Vocabulary("RecordingTrigger", RecordingTrigger.entries.map { it.wireName }, "RecordingSessionDto.trigger"),
        Vocabulary(
            "RecordingTimingQuality",
            listOf(RecordingPlaybackTiming.VERIFIED, RecordingPlaybackTiming.APPROX),
            "RecordingSessionDto.timingQuality",
        ),
        Vocabulary(
            "RecordingMarkerStatus",
            listOf(
                RecordingMarkerResolver.STATUS_READY,
                RecordingMarkerResolver.STATUS_UNRESOLVED,
                RecordingMarkerResolver.STATUS_AMBIGUOUS,
            ),
            "RecordingMarkerDto.status",
        ),
        Vocabulary("CaptureType", CaptureType.entries.map { it.name }, "GalleryItemDto.type"),
        // The event log never records the dashboard's test alert, so the wire
        // never carries its kind.
        Vocabulary(
            "DetectionEventType",
            EventKind.entries.filter { it != EventKind.TEST }.map { it.wireName },
            "DetectionEventDto.type",
            "RecordingMarkerDto.type",
        ),
        Vocabulary("GateOutcome", MotionGateTracker.Outcome.entries.map { it.wireName }, "DetectionEventDto.gateOutcome"),
        Vocabulary(
            "BatteryOptimizationState",
            listOf(
                SystemWebHandler.BATTERY_STATE_UNRESTRICTED,
                SystemWebHandler.BATTERY_STATE_OPTIMIZED,
                SystemWebHandler.BATTERY_STATE_RESTRICTED,
            ),
            "SystemInfoResponseDto.batteryOptimizationState",
        ),
        Vocabulary(
            "CrashRelaunchState",
            listOf(
                SystemWebHandler.CRASH_STATE_ARM,
                SystemWebHandler.CRASH_STATE_BACKOFF,
                SystemWebHandler.CRASH_STATE_GIVE_UP,
            ),
            "CrashRelaunchTelemetryDto.state",
        ),
        Vocabulary(
            "AuditOutcome",
            listOf(AuditEntry.OUTCOME_OK, AuditEntry.OUTCOME_ERROR),
            "AuditEntryDto.outcome",
        ),
        Vocabulary(
            "SessionRole",
            SessionRole.entries.map { it.wireName },
            "SessionDto.role",
            "AuditEntryDto.role",
        ),
        Vocabulary(
            "AuditActorKind",
            listOf(
                AuditEntry.ACTOR_SESSION,
                AuditEntry.ACTOR_BASIC,
                AuditEntry.ACTOR_TOKEN,
                AuditEntry.ACTOR_LOCAL,
            ),
            "AuditEntryDto.actorKind",
        ),
    )

    /** [vocabularies] by the property that speaks one. */
    private val vocabularyByProperty: Map<String, Vocabulary> = buildMap {
        for (vocabulary in vocabularies) {
            for (property in vocabulary.properties) {
                check(put(property, vocabulary) == null) { "WireShape: $property is listed in two vocabularies" }
            }
        }
    }

    // ── derivation ──

    private const val REF_PREFIX = "#/components/schemas/"

    /** The tree writer the decode probe re-encodes partial documents with. */
    private val mapAdapter: JsonAdapter<Map<String, Any?>> = AppJson.moshi.adapter(
        Types.newParameterizedType(Map::class.java, String::class.java, Any::class.java),
    )

    /** Moshi's refusal for an absent key, in either spelling the codegen adapters use. */
    private val REQUIRED_KEY = Regex("Required (?:property|value) '([A-Za-z0-9_]+)' missing")

    /** Which named schema documents each DTO class — the samples' own classes, by identity. */
    private val schemaByClass: Map<Class<*>, String> by lazy {
        buildMap {
            for (sample in samples) {
                val type = sample.instance().javaClass
                check(type !in this) { "WireShape: two samples document ${type.simpleName}" }
                put(type, sample.schema)
            }
        }
    }

    /** The decode probe's result: the keys the decoder insisted on, and the wire it answered. */
    class Defaults(val required: List<String>, val wire: Map<String, Any?>)

    /**
     * Decode truth for one sample: decode `{}` through the production
     * adapter, supply each key the refusal names from the maximal wire, and
     * repeat until it decodes. The supplied keys are `required`; the answer
     * is every defaulted property at its own default.
     */
    fun defaults(sample: Sample): Defaults {
        val instance = sample.instance()
        return defaults(sample, sample.moshi.adapter<Any>(instance.javaClass), wire(sample, instance))
    }

    private fun defaults(sample: Sample, adapter: JsonAdapter<Any>, maximal: Map<String, Any?>): Defaults {
        val supplied = LinkedHashMap<String, Any?>()
        while (true) {
            try {
                val decoded = requireNotNull(adapter.fromJson(mapAdapter.toJson(supplied))) {
                    "WireShape: ${sample.schema} decoded a null document"
                }
                return Defaults(supplied.keys.toList(), parse(adapter.toJson(decoded)))
            } catch (e: JsonDataException) {
                val missing = REQUIRED_KEY.find(e.message.orEmpty())?.groupValues?.get(1)
                    ?: throw IllegalStateException("WireShape: ${sample.schema} does not decode ${supplied.keys}: ${e.message}", e)
                check(missing !in supplied) {
                    "WireShape: ${sample.schema}: $missing is still reported missing after it was supplied"
                }
                supplied[missing] = maximal[missing]
                    ?: throw IllegalStateException("WireShape: ${sample.schema}.$missing is required but no sample carries it")
            }
        }
    }

    /**
     * Whether the decoder takes an explicit JSON null for [key] — the null
     * evidence the JVM keeps. Only asked of required keys: every other key
     * the no-arg wire omits is null already.
     */
    private fun acceptsNull(adapter: JsonAdapter<Any>, wire: Map<String, Any?>, key: String): Boolean {
        val json = mapAdapter.toJson(wire)
        val nulled = if (json == "{}") "{\"$key\":null}" else "{\"$key\":null," + json.substring(1)
        return try {
            adapter.fromJson(nulled)
            true
        } catch (e: JsonDataException) {
            false
        }
    }

    /** [value]'s wire bytes, through the adapter set its handler answers with. */
    fun json(sample: Sample, value: Any): String = sample.moshi.adapter<Any>(value.javaClass).toJson(value)

    /** [value]'s wire form — the bytes its handler answers, parsed back to a value tree. */
    fun wire(sample: Sample, value: Any): Map<String, Any?> = parse(json(sample, value))

    /**
     * A JSON document as an order-preserving value tree. An integral number
     * literal reads as a Long and a decimal one as a Double, so an `Int` field
     * documents as `integer` (Moshi's own `Any` adapter folds both to Double).
     */
    fun parse(json: String): Map<String, Any?> {
        @Suppress("UNCHECKED_CAST")
        return readValue(JsonReader.of(Buffer().writeUtf8(json))) as Map<String, Any?>
    }

    private fun readValue(reader: JsonReader): Any? = when (reader.peek()) {
        JsonReader.Token.BEGIN_OBJECT -> {
            reader.beginObject()
            val members = LinkedHashMap<String, Any?>()
            while (reader.hasNext()) members[reader.nextName()] = readValue(reader)
            reader.endObject()
            members
        }
        JsonReader.Token.BEGIN_ARRAY -> {
            reader.beginArray()
            val elements = ArrayList<Any?>()
            while (reader.hasNext()) elements += readValue(reader)
            reader.endArray()
            elements
        }
        JsonReader.Token.STRING -> reader.nextString()
        JsonReader.Token.NUMBER -> {
            val literal = reader.nextString()
            val number: Any = literal.toLongOrNull()?.toLong() ?: literal.toDouble()
            number
        }
        JsonReader.Token.BOOLEAN -> reader.nextBoolean()
        JsonReader.Token.NULL -> {
            reader.nextNull<Unit>()
            null
        }
        else -> error("WireShape: unexpected JSON token ${reader.peek()}")
    }

    /** Every demonstrated key in wire (constructor) order: a variant's new key lands right after the key it follows on the wire. */
    private fun orderedKeys(wires: List<Map<String, Any?>>): List<String> {
        val keys = ArrayList(wires.first().keys)
        for (wire in wires.drop(1)) {
            var anchor = -1
            for (key in wire.keys) {
                val known = keys.indexOf(key)
                if (known >= 0) anchor = known else keys.add(++anchor, key)
            }
        }
        return keys
    }

    /** The most informative demonstrated value for [key]: a populated collection or map over an empty one. */
    private fun richest(wires: List<Map<String, Any?>>, key: String): Any? =
        wires.firstNotNullOfOrNull { wire ->
            wire[key]?.takeIf { value ->
                when (value) {
                    is Collection<*> -> value.isNotEmpty()
                    is Map<*, *> -> value.isNotEmpty()
                    else -> true
                }
            }
        } ?: wires.firstNotNullOfOrNull { it[key] }
            ?: error("WireShape: no demonstrated wire carries $key")

    /**
     * Each sample's demonstrated wire shape: its schema name to its richest
     * demonstrated value per property. Parsed wires carry no class identity,
     * so this is how a nested map finds the schema that documents it — by
     * the keys it speaks and the value kinds under them, never by reflection
     * (field names are renamed in the minified build this document also
     * serves). A nested occurrence is always a subset of its own sample's
     * maximal wire, because the parent samples are built from the very
     * instances the nested samples demonstrate.
     */
    private val dtoSignatures: Map<String, Map<String, Any?>> by lazy {
        samples.associate { sample ->
            val wires = listOf(wire(sample, sample.instance())) + sample.variants.map { wire(sample, it()) }
            sample.schema to orderedKeys(wires).associateWith { richest(wires, it) }
        }
    }

    /** Whether [value] could be the wire under [signature]'s property: same value kind at every shared node. */
    private fun categoryMatches(value: Any?, signature: Any?): Boolean = when {
        value == null || signature == null -> true
        value is Number && signature is Number -> true
        value is String && signature is String -> true
        value is Boolean && signature is Boolean -> true
        value is Map<*, *> && signature is Map<*, *> ->
            value.keys.map { it.toString() }.all { key ->
                @Suppress("UNCHECKED_CAST")
                key in signature && categoryMatches(value[key], (signature as Map<String, Any?>)[key])
            }
        value is Collection<*> && signature is Collection<*> ->
            value.isEmpty() || signature.isEmpty() ||
                categoryMatches(value.firstOrNull(), signature.firstOrNull())
        else -> false
    }

    /**
     * The schema documenting the nested DTO instance [value] parses to, or
     * null when no sample's shape contains it (a true string-keyed map).
     * The smallest containing signature wins. Two signatures can contain an
     * occurrence identically in shape — the trigger and condition catalogs
     * carry the same keys, as do a response envelope and its update-request
     * twin ({camera, streaming} on both). The tie then breaks by value
     * evidence (the occurrence is usually the very instance the winning
     * sample demonstrates, so its leaves match), then by wire key order,
     * then by sample declaration order (responses are declared before the
     * requests that mirror them). The choice is deterministic.
     */
    private fun resolveDtoRef(value: Map<*, *>, owner: String): String? {
        val keys = value.keys.map { it.toString() }
        val matches = dtoSignatures.entries.filter { (_, signature) ->
            keys.all { key -> key in signature && categoryMatches(value[key], signature.getValue(key)) }
        }
        if (matches.isEmpty()) return null
        val smallest = matches.minOf { it.value.size }
        val winners = matches.filter { it.value.size == smallest }
        if (winners.size == 1) return winners.single().key
        val bestScore = winners.maxOf { valueScore(value, it.value) }
        val scored = winners.filter { valueScore(value, it.value) == bestScore }
        val ordered = scored.filter { it.value.keys.toList() == keys }
        return (ordered.firstOrNull() ?: scored.first()).key
    }

    /** Leaf-level agreement between an occurrence and a signature: equal leaves score +1, differing ones -1. */
    private fun valueScore(value: Any?, signature: Any?): Int = when {
        value == null || signature == null -> 0
        value is Map<*, *> && signature is Map<*, *> -> value.keys.sumOf { key ->
            @Suppress("UNCHECKED_CAST")
            if (key.toString() in signature) valueScore(value[key], (signature as Map<String, Any?>)[key.toString()]) else -1
        }
        value is Collection<*> && signature is Collection<*> ->
            if (value.isEmpty() || signature.isEmpty()) 0 else valueScore(value.firstOrNull(), signature.firstOrNull())
        value is Number && signature is Number ->
            if (value.toDouble() == signature.toDouble()) 1 else -1
        else -> if (value == signature) 1 else -1
    }

    /**
     * One wire value's schema, keyed by [owner] (the `Schema.key` prose
     * address, `[]` / `{}` one level in). A nested DTO resolves to its named
     * schema; a list or map with nothing demonstrated fails loudly — its
     * item shape is not derivable, and guessing it is how documents lie.
     */
    private fun valueSchema(value: Any?, owner: String): Map<String, Any?> {
        val entry = LinkedHashMap<String, Any?>()
        when (value) {
            is Boolean -> entry["type"] = "boolean"
            is Long -> entry["type"] = "integer"
            is Double -> entry["type"] = "number"
            is String -> entry["type"] = "string"
            is Collection<*> -> {
                entry["type"] = "array"
                entry["items"] = valueSchema(
                    value.firstOrNull()
                        ?: error("WireShape: $owner is empty in every demonstrated wire — populate a variant so its item shape is derivable"),
                    "$owner[]",
                )
            }
            is Map<*, *> -> {
                val ref = resolveDtoRef(value, owner)
                if (ref != null) {
                    entry["\$ref"] = REF_PREFIX + ref
                } else {
                    entry["type"] = "object"
                    entry["additionalProperties"] = valueSchema(
                        value.values.firstOrNull()
                            ?: error("WireShape: $owner is empty in every demonstrated wire — populate a variant so its value shape is derivable"),
                        "$owner{}",
                    )
                }
            }
            else -> {
                val type = value?.javaClass
                entry["\$ref"] = REF_PREFIX + (type?.let { schemaByClass[it] }
                    ?: error("WireShape: $owner carries ${type?.simpleName}, which no Sample names — add a Sample for it"))
            }
        }
        descriptions[owner]?.let { entry["description"] = it }
        return entry
    }

    /** The schema for one sample, derived per the object KDoc. */
    fun schema(sample: Sample): Map<String, Any?> {
        val instance = sample.instance()
        val adapter = sample.moshi.adapter<Any>(instance.javaClass)
        val wires = listOf(wire(sample, instance)) + sample.variants.map { wire(sample, it()) }
        val noArg = defaults(sample, adapter, wires.first())
        val properties = LinkedHashMap<String, Map<String, Any?>>()
        for (key in orderedKeys(wires)) {
            val qualified = "${sample.schema}.$key"
            val derived = valueSchema(richest(wires, key), qualified)
            val vocabulary = vocabularyByProperty[qualified]
            val nullable = key !in noArg.wire || (key in noArg.required && acceptsNull(adapter, noArg.wire, key))
            val entry = LinkedHashMap<String, Any?>()
            if (vocabulary != null) {
                // A demonstrated value outside the cited vocabulary is a
                // mis-cited owner, not a client's problem. The no-arg
                // placeholder defaults catalog DTOs carry (`icon = ""`) are
                // decode conveniences no real answer speaks, so they are
                // neither checked nor documented: the enum is the contract.
                for (spoken in wires.mapNotNull { it[key] }) {
                    require(spoken in vocabulary.values) {
                        "WireShape: $qualified speaks $spoken, which ${vocabulary.name} does not list: ${vocabulary.values}"
                    }
                }
                entry["\$ref"] = REF_PREFIX + vocabulary.name
            } else {
                derived["\$ref"]?.let { entry["\$ref"] = it }
                derived["type"]?.let { entry["type"] = it }
            }
            derived["description"]?.let { entry["description"] = it }
            if (nullable) entry["nullable"] = true
            // A vocabulary property documents its no-arg default only when
            // that default is itself a vocabulary member (see above).
            if (key in noArg.wire && key !in noArg.required &&
                (vocabulary == null || noArg.wire[key] in vocabulary.values)
            ) {
                entry["default"] = noArg.wire[key]
            }
            numericBounds[qualified]?.let { bounds ->
                val low = bounds.min
                val high = bounds.max
                if (low != null && high != null) {
                    (noArg.wire[key] as? Number)?.let { default ->
                        require(default.toDouble() in low.toDouble()..high.toDouble()) {
                            "WireShape: the $qualified default $default sits outside its bounds $low..$high"
                        }
                    }
                }
                low?.let { entry["minimum"] = it }
                high?.let { entry["maximum"] = it }
                bounds.maxLength?.let { entry["maxLength"] = it }
                bounds.maxItems?.let { entry["maxItems"] = it }
            }
            derived["items"]?.let { entry["items"] = it }
            derived["additionalProperties"]?.let { entry["additionalProperties"] = it }
            properties[key] = entry
        }
        return buildMap {
            descriptions[sample.schema]?.let { put("description", it) }
            put("type", "object")
            put("properties", properties)
            if (noArg.required.isNotEmpty()) put("required", noArg.required)
            sample.fixture?.let { put("x-fixture", it) }
        }
    }

    /**
     * Every named schema — the vocabularies, then the samples in order.
     * Fails loudly on a duplicate name, a hand table or prose key naming an
     * undocumented property, and a `$ref` no schema resolves.
     */
    fun schemas(): Map<String, Map<String, Any?>> {
        val built = LinkedHashMap<String, Map<String, Any?>>()
        for (vocabulary in vocabularies) {
            built[vocabulary.name] = buildMap {
                descriptions[vocabulary.name]?.let { put("description", it) }
                put("type", if (vocabulary.values.first() is Number) "integer" else "string")
                put("enum", vocabulary.values)
            }
        }
        for (sample in samples) {
            check(sample.schema !in built) { "WireShape: two declarations name the schema ${sample.schema}" }
            built[sample.schema] = schema(sample)
        }
        val documented = built.keys + samples.flatMap { sample ->
            @Suppress("UNCHECKED_CAST")
            (built.getValue(sample.schema)["properties"] as Map<String, Any?>).keys.map { "${sample.schema}.$it" }
        }
        val ghosts = (
            descriptions.keys.map { it.substringBefore("[]").substringBefore("{}") } +
                numericBounds.keys +
                vocabularyByProperty.keys
            ).filterNot { it in documented }
        check(ghosts.isEmpty()) { "WireShape: hand tables name properties the samples do not put on the wire: $ghosts" }
        val unresolved = built.values.flatMap(::references).filterNot { it.removePrefix(REF_PREFIX) in built }
        check(unresolved.isEmpty()) { "WireShape: unresolved schema references: $unresolved" }
        return built
    }

    private fun references(node: Any?): List<String> {
        @Suppress("UNCHECKED_CAST")
        val members = node as? Map<String, Any?>
            ?: return (node as? List<*>)?.flatMap(::references).orEmpty()
        val own = (members["\$ref"] as? String)?.let(::listOf).orEmpty()
        return own + members.values.flatMap(::references)
    }

    // ── the samples ──

    private fun cameraSample(): CameraSettingsDto = CameraSettingsDto().copy(
        iso = 800,
        exposureTime = 10_000_000L,
        focusDistance = 0f,
        colorTemperature = 5500,
        sceneMode = "",
    )

    /** The one maximal masking ring: the `ZonePolygonDto` instance and, by its first vertex, the `ZonePointDto` one. */
    private fun maskingPolygonSample(): ZonePolygonDto = ZonePolygonDto(
        id = "zone-1#0",
        points = listOf(
            ZonePointDto(x = 0.1, y = 0.2),
            ZonePointDto(x = 0.4, y = 0.2),
            ZonePointDto(x = 0.4, y = 0.6),
            ZonePointDto(x = 0.1, y = 0.6),
        ),
    )

    private fun motionPolygonSample(): ZonePolygonDto = ZonePolygonDto(
        id = "mz-1#0",
        points = listOf(
            ZonePointDto(x = 0.0, y = 0.5),
            ZonePointDto(x = 0.5, y = 0.5),
            ZonePointDto(x = 0.5, y = 1.0),
            ZonePointDto(x = 0.0, y = 1.0),
        ),
    )

    private fun maskingZoneSample(): MaskingZoneDto = MaskingZoneDto(
        id = "zone-1",
        label = "Doorway",
        enabled = true,
        type = "PIXELATE",
        x = 0.1,
        y = 0.2,
        width = 0.3,
        height = 0.4,
        pixelateSize = 24,
        blurRadius = 12.5,
        polygons = listOf(maskingPolygonSample()),
        color = "#e11d48",
    )

    private fun motionZoneSample(): MotionZoneDto = MotionZoneDto(
        id = "mz-1",
        label = "Driveway",
        enabled = true,
        x = 0.0,
        y = 0.5,
        width = 0.5,
        height = 0.5,
        polygons = listOf(motionPolygonSample()),
        color = "#2563eb",
    )

    /** The DTO defaults plus one maximal zone per list — the fixture's documented exception to pure defaults. */
    private fun streamingSample(): StreamingSettingsDto = StreamingSettingsDto().copy(
        maskingZones = listOf(maskingZoneSample()),
        motionZones = listOf(motionZoneSample()),
    )

    private fun settingsSample(): SettingsResponseDto =
        SettingsResponseDto(camera = cameraSample(), streaming = streamingSample())

    /** The saved layout the fixture pins: a widened column and one custom preset over the five built-ins. */
    private fun uiLayoutSample(): WebUiLayoutDto {
        val builtIns = WebUiLayoutDto().sections
        return WebUiLayoutDto(
            updatedAtMs = 1_763_961_600_000L,
            column = WebUiColumnDto(widthPx = 320),
            presets = listOf(
                WebUiLayoutPresetDto(
                    id = "preset_night_watch",
                    name = "Night Watch",
                    column = WebUiColumnDto(widthPx = 380, widthPreset = "custom"),
                    sections = listOf(
                        builtIns[0].copy(hiddenItems = listOf("channels.status")),
                        builtIns[1],
                        builtIns[2].copy(collapsed = true),
                        builtIns[3],
                        builtIns[4].copy(visible = false),
                        WebUiSectionPlacementDto(
                            id = "custom_night_controls",
                            kind = "custom",
                            sectionId = "custom-custom_night_controls",
                            customTitle = "Night Controls",
                            items = listOf("exposure.iso", "exposure.time", "streaming.audioEnabled"),
                        ),
                    ),
                ),
            ),
        )
    }

    /**
     * The automation GET answer: two representative rules (one time, one
     * event-with-conditions — the first fired once, the journal stamp riding
     * as its lastFiredAt; the second never fired, so no such key rides), the
     * real catalog and limits.
     */
    private fun automationStateSample(): AutomationStateDto = AutomationWebHandler.buildState(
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
                ),
            ),
        ),
        journal = mapOf("1f0a9c2e-4b7d-4e8a-9c3f-6d5b8a7e2c41" to 1_793_862_000_000L),
        zone = TimeZone.getTimeZone("UTC"),
    )

    /** The first catalog trigger that carries params — the one that demonstrates a trigger's param list. */
    private fun parameterizedTriggerSample(): AutomationCatalogTriggerDto =
        automationStateSample().triggers.first { it.params.isNotEmpty() }

    /** The status fixture's streaming block: the connected SRT push and its measured RTT. */
    private fun streamingStatusSample(): StreamingStatusDto = StreamingStatusDto(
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
        // The one WHEP viewer whose measured block rides in the status sample.
        whepClients = 1,
        srtEnabled = true,
        srtActive = true,
        srtStatus = "connected",
        srtRttMs = 42,
    )

    /** The same block with all three pushes in their error phase. */
    private fun streamingStatusErrorsSample(): StreamingStatusDto = streamingStatusSample().copy(
        rtspStreamingActive = false,
        rtspUrl = "",
        rtspSubState = "idle",
        rtspError = "RTSP server failed to start on [::]:8554",
        rtmpEnabled = true,
        rtmpActive = true,
        rtmpStatus = "error",
        rtmpError = "Connection refused by the ingest",
        whipEnabled = true,
        whipActive = true,
        whipStatus = "error",
        whipError = "WHIP endpoint answered 503",
        srtStatus = "error",
        srtError = "SRT connect timed out",
    )

    private fun statusSample(): StatusResponseDto = StatusResponseDto(
        streaming = streamingStatusSample(),
        thermal = "NORMAL",
        camera = "Ready",
        battery = BatteryStatusDto(
            level = 87,
            isCharging = false,
            isPowerSaveMode = false,
        ),
        torchOn = false,
        mediaCount = 19,
        latestMediaTimestamp = 1788826333333L,
        sessionMaxFps = 30,
        analysisSize = "1920x1080",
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

    private fun lensesSample(): LensesResponseDto = LensesResponseDto(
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

    private fun clientsSample(): StreamClientsResponseDto = StreamClientsResponseDto(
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

    private fun intervalCaptureStatusSample(): IntervalCaptureStatusDto = IntervalCaptureStatusDto(
        isRunning = true,
        completedCaptures = 12,
    )

    private fun recordingStatusSample(): RecordingStatusDto = RecordingStatusDto(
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

    private fun recordingSessionsSample(): RecordingSessionsResponseDto = RecordingSessionsResponseDto(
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
            // a continuous-loop segment (carrying its verified playback
            // origin from issue #50) and an assembled timelapse.
            RecordingSessionDto(
                id = "4c4d4e4f-5a5b-4c5d-8e5f-1a2b3c4d5e6f",
                startMs = 1_788_862_200_000,
                endMs = 1_788_865_800_000,
                trigger = "continuous",
                mediaId = "4c4d4e4f-5a5b-4c5d-8e5f-1a2b3c4d5e6f",
                playbackStartMs = 1_788_862_200_000,
                hasAudio = true,
                timingQuality = RecordingPlaybackTiming.VERIFIED,
            ),
            RecordingSessionDto(
                id = "6f7a8b9c-0d1e-4f2a-b3c4-d5e6f7a8b9c0",
                startMs = 1_788_868_800_000,
                endMs = 1_788_869_100_000,
                trigger = "interval",
                mediaId = "6f7a8b9c-0d1e-4f2a-b3c4-d5e6f7a8b9c0",
            ),
        ),
        // Issue #50: the day bounds in the camera's zone, and its markers —
        // one resolved ready two minutes into the continuous segment, one
        // unresolved in a gap with no jump target.
        dayStartMs = 1_788_796_800_000,
        dayEndMs = 1_788_883_200_000,
        zoneId = "UTC",
        markers = listOf(
            RecordingMarkerDto(
                id = "b1c2d3e4-5f6a-4b5c-8d9e-0f1a2b3c4d5e",
                type = "motion",
                timestampMs = 1_788_862_320_000,
                labels = listOf("person"),
                durationMs = 45_000,
                status = RecordingMarkerResolver.STATUS_READY,
                mediaId = "4c4d4e4f-5a5b-4c5d-8e5f-1a2b3c4d5e6f",
                offsetMs = 120_000,
            ),
            RecordingMarkerDto(
                id = "c2d3e4f5-6a7b-4c5d-9e0f-1a2b3c4d5e6f7",
                type = "sound",
                timestampMs = 1_788_866_100_000,
                labels = listOf("speech"),
                status = RecordingMarkerResolver.STATUS_UNRESOLVED,
            ),
        ),
        markersTruncated = false,
    )

    private fun gallerySample(): GalleryResponseDto = GalleryResponseDto(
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

    private fun detectionEventsSample(): DetectionEventsResponseDto = DetectionEventsResponseDto(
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
                value = 42.5,
                acknowledgedAtMs = 1_788_825_660_000,
            ),
        ),
        // A maximal page: one older unread event stands behind this page, so
        // the cursor and the unread count both have values to declare.
        total = 2,
        unread = 1,
        nextBeforeId = "3f2b8c4e-1a5d-4e6f-9a7b-2c8d0e1f2a3b",
    )

    private fun detectionStatsSample(): DetectionStatsResponseDto = DetectionStatsResponseDto(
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

    private fun motionLiveSample(): MotionLiveDto = MotionLiveDto(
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

    private fun suppressedSample(): SuppressedEpisodesResponseDto = SuppressedEpisodesResponseDto(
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

    private fun suppressedSnapshotSample(): SuppressedSnapshotResponseDto =
        SuppressedSnapshotResponseDto(snapshotJpegBase64 = "/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDAAgGBgcGBQgHBwcJCQgKDBQNDAsLDBkSEw8UHRofHh0aHBwgJC4nICIsIxwcKDcpLDAxNDQ0Hyc5PTgyPC4zNDL/2wBDAQkJCQwLDBgNDRgyIRwhMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjL/wAARCAABAAEDASIAAhEBAxEB/8QAHwAAAQUBAQEBAQEAAAAAAAAAAAECAwQFBgcICQoL/8QAtRAAAgEDAwIEAwUFBAQAAAF9AQIDAAQRBRIhMUEGE1FhByJxFDKBkaEII0KxwRVS0fAkM2JyggkKFhcYGRolJicoKSo0NTY3ODk6Q0RFRkdISUpTVFVWV1hZWmNkZWZnaGlqc3R1dnd4eXqDhIWGh4iJipKTlJWWl5iZmqKjpKWmp6ipqrKztLW2t7i5usLDxMXGx8jJytLT1NXW19jZ2uHi4+Tl5ufo6erx8vP09fb3+Pn6/8QAHwEAAwEBAQEBAQEBAQAAAAAAAAECAwQFBgcICQoL/8QAtREAAgECBAQDBAcFBAQAAQJ3AAECAxEEBSExBhJBUQdhcRMiMoEIFEKRobHBCSMzUvAVYnLRChYkNOEl8RcYGRomJygpKjU2Nzg5OkNERUZHSElKU1RVVldYWVpjZGVmZ2hpanN0dXZ3eHl6goOEhYaHiImKkpOUlZaXmJmaoqOkpaanqKmqsrO0tba3uLm6wsPExcbHyMnK0tPU1dbX2Nna4uPk5ebn6Onq8vP09fb3+Pn6/9oADAMBAAIRAxEAPwCwooor+VT+tz//2Q==")

    private fun systemSample(): SystemInfoResponseDto = SystemInfoResponseDto(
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
        // API 35 in the fixture => the exact-alarm grant model exists; the
        // allowlisted app reads canScheduleExactAlarms=true and UNRESTRICTED
        // (the allowlist folds into both answers).
        canScheduleExactAlarms = true,
        isIgnoringBatteryOptimizations = true,
        isDeviceInDozeMode = false,
        batteryOptimizationState = "UNRESTRICTED",
        // One crash recorded and cleared into ARM, the heartbeat armed with a
        // live verdict.
        crashRelaunch = CrashRelaunchTelemetryDto(crashCount = 1, state = SystemWebHandler.crashRelaunchStateName(1)),
        heartbeat = HeartbeatTelemetryDto(armed = true, misses = 0, tier = "SOFT"),
    )

    private fun auditSample(): AuditLogResponseDto = AuditLogResponseDto(
        entries = listOf(
            AuditEntryDto(
                timestampMs = 1_788_825_600_000,
                action = "PUT /api/settings",
                detail = "",
                outcome = "ok",
                remoteIp = "192.0.2.10",
                id = "7c9e6679-7425-40de-944b-e07fc1f90ae7",
                actorKind = "session",
                role = "admin",
                sessionPrefix = "3f9a1c2e5b7d",
            ),
            AuditEntryDto(
                timestampMs = 1_788_825_540_000,
                action = "login.failed",
                detail = "",
                outcome = "error",
                remoteIp = "198.51.100.25",
                id = "9b2f8c1d-3a4e-4f5a-8b9c-0d1e2f3a4b5c",
                actorKind = "session",
                role = "",
                sessionPrefix = "",
            ),
        ),
        // A maximal page: one older entry stands behind this page.
        total = 3,
        nextBeforeId = "9b2f8c1d-3a4e-4f5a-8b9c-0d1e2f3a4b5c",
    )

    private fun sessionListSample(): AuthWebHandler.SessionsResponseDto = AuthWebHandler.SessionsResponseDto(
        sessions = listOf(
            AuthWebHandler.SessionDto(
                tokenPrefix = "3f9a1c2e5b7d",
                expiresAtMs = 1_788_825_600_000L,
                role = "admin",
                remoteIp = "192.0.2.10",
            ),
            // A viewer session that never runs out: no expiry on the wire.
            AuthWebHandler.SessionDto(tokenPrefix = "7b4d8e019a6c", expiresAtMs = null, role = "viewer", remoteIp = "198.51.100.25"),
        ),
        count = 2,
    )

    private fun vapidSample(): VapidPublicKeyDto = VapidPublicKeyDto(
        publicKey = "BAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8gISIjJCUmJygpKissLS4vMDEyMzQ1Njc4OTo7PD0-P0A",
    )

    private fun pushSubscriptionsSample(): PushSubscriptionsResponseDto = PushSubscriptionsResponseDto(
        subscriptions = listOf(
            PushSubscriptionDto(endpoint = "https://push.example.com/send/a1b2c3d4", createdAtMs = 1_788_825_600_000),
            PushSubscriptionDto(endpoint = "https://fcm.googleapis.com/fcm/send/exampleEndpoint42", createdAtMs = 1_788_825_540_000),
        ),
        count = 2,
    )

    private fun unifiedPushTargetsSample(): UnifiedPushTargetsResponseDto = UnifiedPushTargetsResponseDto(
        targets = listOf(
            UnifiedPushTargetDto(
                endpoint = "https://up.example.com/send/a",
                instance = "default",
                label = "Phone",
                distributor = "org.unifiedpush.distributor.nextpush",
                createdAtMs = 1_788_825_600_000,
            ),
            // No label/distributor registered: the nulls are omitted on the
            // wire, so the second entry carries three keys only.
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
}
