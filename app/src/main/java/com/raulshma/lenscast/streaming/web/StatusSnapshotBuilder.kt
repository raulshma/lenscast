package com.raulshma.lenscast.streaming.web

import com.raulshma.lenscast.streaming.PushPhase
import com.raulshma.lenscast.streaming.model.AdaptiveBitrateStatusDto
import com.raulshma.lenscast.streaming.model.BatteryStatusDto
import com.raulshma.lenscast.streaming.model.ClientConnectionDetailDto
import com.raulshma.lenscast.streaming.model.ConnectionQualityStatusDto
import com.raulshma.lenscast.streaming.model.EncodedStreamStatusDto
import com.raulshma.lenscast.streaming.model.RangeDto
import com.raulshma.lenscast.streaming.model.StatusResponseDto
import com.raulshma.lenscast.streaming.model.StreamingStatusDto
import com.raulshma.lenscast.streaming.model.WatchdogStatusDto
import com.raulshma.lenscast.streaming.model.WhepStreamStatusDto

/**
 * The pure status aggregation: typed inputs in, one [StatusResponseDto] out.
 *
 * [StatusWebHandler] only collects flows/snapshots into these inputs and
 * delegates here, so the field mapping — previously inline in the handler's
 * `get()` over live manager state — is testable without a manager.
 *
 * All inputs are stdlib/Kotlin types plus pure DTO-adjacent mirrors. Enum and
 * state objects are stringified by the caller (`.name` / `.toString()`), so
 * this module never touches Android-tainted types.
 *
 * The push outputs' [PushPhase] inputs (RTMP/WHIP/SRT): the typed
 * reconnecting-vs-refused distinction the wire's `Error` status cannot carry.
 * The wire union (`idle | connecting | connected | error`) is spec-pinned
 * ([com.raulshma.lenscast.streaming.web.OpenApiSpec] and the DTO contract), so
 * the phases never add a wire string — when supplied, the builder folds the
 * DTO's live bit from the phase (one encoding of the fact, not three), which
 * is wire-identical to the explicit bit because the phase derives from the
 * same status × active pair. A null phase (older constructions, tests) keeps
 * the explicit bit untouched.
 */
object StatusSnapshotBuilder {

    data class StreamingInputs(
        val isActive: Boolean,
        val url: String,
        val webStreamingEnabled: Boolean,
        val webStreamingActive: Boolean,
        val clientCount: Int,
        val audioEnabled: Boolean,
        val audioUrl: String,
        val rtspEnabled: Boolean,
        val rtspStreamingActive: Boolean,
        val rtspUrl: String,
        val rtspError: String? = null,
        val rtspSubState: String? = null,
        /** The RTMP push output: enabled gate, live flag, lifecycle wire name, and error text. */
        val rtmpEnabled: Boolean = false,
        val rtmpActive: Boolean = false,
        val rtmpStatus: String = "idle",
        val rtmpError: String? = null,
        /** The RTMP phase ([PushOutput.phase]); folds [rtmpActive] when supplied — see the class doc. */
        val rtmpPhase: PushPhase? = null,
        /** The WHIP push output: enabled gate, live flag, lifecycle wire name, and error text. */
        val whipEnabled: Boolean = false,
        val whipActive: Boolean = false,
        val whipStatus: String = "idle",
        val whipError: String? = null,
        /** The WHIP phase ([PushOutput.phase]); folds [whipActive] when supplied — see the class doc. */
        val whipPhase: PushPhase? = null,
        /** The SRT push output: enabled gate, live flag, lifecycle wire name, and error text. */
        val srtEnabled: Boolean = false,
        val srtActive: Boolean = false,
        val srtStatus: String = "idle",
        val srtError: String? = null,
        /** The SRT phase ([PushOutput.phase]); folds [srtActive] when supplied — see the class doc. */
        val srtPhase: PushPhase? = null,
        /** The SRT push's measured round-trip time in ms (from full ACKs); null while not connected. */
        val srtRttMs: Int? = null,
        /** The live WHEP (WebRTC viewer) session count. */
        val whepClients: Int = 0,
    )

    data class ThermalInputs(
        val cameraStateName: String,
        val thermalName: String,
    )

    /**
     * Live camera-control truth: what the device is actually doing (torch,
     * zoom, selected lens) and the device's real control ranges, so the web
     * sliders render reachable bounds instead of hardcoded ones. Null lens
     * fields fold to the DTO's nulls; ranges arrive pre-clamped non-null.
     */
    data class CameraInputs(
        val torchOn: Boolean,
        val zoomRatio: Double,
        val lensId: String?,
        val lensLabel: String?,
        val zoomMin: Double?,
        val zoomMax: Double?,
        val exposureCompensationMin: Int?,
        val exposureCompensationMax: Int?,
        val isoMin: Int?,
        val isoMax: Int?,
        val rawCaptureSupported: Boolean = false,
    )

    data class BatteryInputs(
        val level: Int,
        val isCharging: Boolean,
        val isPowerSaveMode: Boolean,
    )

    data class WatchdogInputs(
        val enabled: Boolean,
        val statusName: String,
        val consecutiveFailures: Int,
        val totalRecoveries: Int,
        val lastRecoveryTimestamp: Long,
        val lastFailureReason: String?,
    )

    /** The encoded pipeline's effective target bitrate in bps (0 while idle). */
    data class EncodedVideoInputs(
        val bitrateBps: Int,
    )

    /**
     * The encoded lane's MEASURED stream status (issue #25): the encoder
     * output's real bitrate/fps from its sliding window, next to the
     * configured target and encode geometry — what the wire's `encodedStream`
     * block carries. Null (absent on the wire) while the encoder is not
     * running, mirroring adaptiveBitrate's null-when-disabled.
     */
    data class EncodedStreamInputs(
        val running: Boolean,
        val measuredBitrateKbps: Int,
        val fps: Double,
        val targetBitrateKbps: Int,
        val codec: String,
        val width: Int,
        val height: Int,
        /**
         * The lane's quality level (issue #41) — the adaptation ladder's name
         * (`NetworkQualityLevel`). Read only while [running]: the wire block
         * is absent otherwise.
         */
        val qualityLevelName: String,
    )

    /**
     * The WHEP (WebRTC preview) lane's MEASURED stream status (issue #25):
     * what libwebrtc actually sent to the viewers, summed over the live
     * viewer sessions — what the wire's `whepStream` block carries. The lane
     * is independent of `encodedStream` (WHEP never crosses the shared
     * encoder, so both blocks may be present at once) and has no configured
     * target or geometry to ride along: codec and frame size are whatever
     * the negotiation produced, null until a report resolved them. The path
     * facts (issue #41) are the describing viewer's: its last reported round
     * trip, its loss over the window, and the level they grade to — each
     * null until a report established it.
     */
    data class WhepStreamInputs(
        val measuredBitrateKbps: Int,
        val fps: Double,
        val codec: String?,
        val width: Int?,
        val height: Int?,
        val roundTripTimeMs: Double? = null,
        val packetLossPercent: Double? = null,
        val qualityLevelName: String? = null,
    )

    data class AdaptiveInputs(
        val enabled: Boolean,
        val qualityLevelName: String,
        val currentQuality: Int,
        val targetQuality: Int,
        val currentFps: Int,
        val targetFps: Int,
        val estimatedBandwidthKbps: Int,
        val minClientThroughputKbps: Int,
        val activeClients: Int,
        val adjustmentCount: Int,
    )

    data class ClientDetailInputs(
        val framesSent: Long,
        val bytesSent: Long,
        val avgThroughputKbps: Int,
        val lastFrameSizeBytes: Int,
        val lastSendDurationMs: Long,
    )

    data class NetworkInputs(
        val qualityLevelName: String,
        val estimatedBandwidthKbps: Int,
        val avgThroughputKbps: Int,
        val minThroughputKbps: Int,
        val worstLatencyMs: Long,
        val avgFrameSizeBytes: Int,
        val totalBytesSent: Long,
        val activeClients: Int,
        /** Pre-resolved fps for the first client; gated below per the first-client hack. */
        val firstClientFps: Double,
        val clientDetails: Map<String, ClientDetailInputs>,
    )

    fun build(
        streaming: StreamingInputs,
        thermal: ThermalInputs,
        battery: BatteryInputs,
        camera: CameraInputs? = null,
        watchdog: WatchdogInputs,
        adaptive: AdaptiveInputs,
        network: NetworkInputs,
        encodedVideo: EncodedVideoInputs = EncodedVideoInputs(bitrateBps = 0),
        encodedStream: EncodedStreamInputs = EncodedStreamInputs(
            running = false,
            measuredBitrateKbps = 0,
            fps = 0.0,
            targetBitrateKbps = 0,
            codec = "",
            width = 0,
            height = 0,
            // Never read: the wire block is absent while the lane is stopped.
            qualityLevelName = "",
        ),
        // Null (absent on the wire) while no viewer session has reported —
        // the lane's presence IS its running fact, like encodedStream's.
        whepStream: WhepStreamInputs? = null,
        sirenActive: Boolean = false,
        cameraBlockedByLock: Boolean = false,
        sessionMaxFps: Int? = null,
        analysisSize: String? = null,
        illuminanceLux: Int? = null,
        lightSensorAvailable: Boolean = false,
        mediaCount: Int = 0,
        latestMediaTimestamp: Long = 0,
    ): StatusResponseDto {
        val adaptiveBitrateDto = if (adaptive.enabled) {
            AdaptiveBitrateStatusDto(
                enabled = adaptive.enabled,
                qualityLevel = adaptive.qualityLevelName,
                currentQuality = adaptive.currentQuality,
                targetQuality = adaptive.targetQuality,
                currentFps = adaptive.currentFps,
                targetFps = adaptive.targetFps,
                estimatedBandwidthKbps = adaptive.estimatedBandwidthKbps,
                minClientThroughputKbps = adaptive.minClientThroughputKbps,
                activeClients = adaptive.activeClients,
                adjustmentCount = adaptive.adjustmentCount,
            )
        } else {
            null
        }

        val connectionQualityDto = if (streaming.isActive) {
            ConnectionQualityStatusDto(
                qualityLevel = network.qualityLevelName,
                estimatedBandwidthKbps = network.estimatedBandwidthKbps,
                avgThroughputKbps = network.avgThroughputKbps,
                minThroughputKbps = network.minThroughputKbps,
                worstLatencyMs = network.worstLatencyMs,
                avgFrameSizeBytes = network.avgFrameSizeBytes,
                totalBytesSent = network.totalBytesSent,
                activeClients = network.activeClients,
                framesPerSecond = if (network.activeClients > 0 && network.clientDetails.isNotEmpty()) {
                    network.firstClientFps
                } else {
                    0.0
                },
                clientDetails = network.clientDetails.mapValues { (_, detail) ->
                    ClientConnectionDetailDto(
                        framesSent = detail.framesSent,
                        bytesSent = detail.bytesSent,
                        avgThroughputKbps = detail.avgThroughputKbps,
                        lastFrameSizeBytes = detail.lastFrameSizeBytes,
                        lastSendDurationMs = detail.lastSendDurationMs,
                    )
                },
            )
        } else {
            null
        }

        return StatusResponseDto(
            streaming = StreamingStatusDto(
                isActive = streaming.isActive,
                url = streaming.url,
                webStreamingEnabled = streaming.webStreamingEnabled,
                webStreamingActive = streaming.webStreamingActive,
                clientCount = streaming.clientCount,
                audioEnabled = streaming.audioEnabled,
                audioUrl = streaming.audioUrl,
                rtspEnabled = streaming.rtspEnabled,
                rtspStreamingActive = streaming.rtspStreamingActive,
                rtspUrl = streaming.rtspUrl,
                rtspSubState = streaming.rtspSubState,
                rtspError = streaming.rtspError?.takeIf { streaming.rtspEnabled && !streaming.rtspStreamingActive },
                rtmpEnabled = streaming.rtmpEnabled,
                rtmpActive = streaming.rtmpPhase?.liveOutput() ?: streaming.rtmpActive,
                rtmpStatus = streaming.rtmpStatus,
                rtmpError = streaming.rtmpError,
                whipEnabled = streaming.whipEnabled,
                whipActive = streaming.whipPhase?.liveOutput() ?: streaming.whipActive,
                whipStatus = streaming.whipStatus,
                whipError = streaming.whipError,
                srtEnabled = streaming.srtEnabled,
                srtActive = streaming.srtPhase?.liveOutput() ?: streaming.srtActive,
                srtStatus = streaming.srtStatus,
                srtError = streaming.srtError,
                srtRttMs = streaming.srtRttMs,
                whepClients = streaming.whepClients,
            ),
            thermal = thermal.thermalName,
            camera = thermal.cameraStateName,
            battery = BatteryStatusDto(
                level = battery.level,
                isCharging = battery.isCharging,
                isPowerSaveMode = battery.isPowerSaveMode,
            ),
            torchOn = camera?.torchOn ?: false,
            sirenActive = sirenActive,
            cameraBlockedByLock = cameraBlockedByLock,
            sessionMaxFps = sessionMaxFps,
            analysisSize = analysisSize,
            illuminanceLux = illuminanceLux,
            lightSensorAvailable = lightSensorAvailable,
            rawCaptureSupported = camera?.rawCaptureSupported ?: false,
            mediaCount = mediaCount,
            latestMediaTimestamp = latestMediaTimestamp,
            zoomRatio = camera?.zoomRatio ?: 1.0,
            lensId = camera?.lensId,
            lensLabel = camera?.lensLabel,
            zoomRange = camera?.let { range(it.zoomMin, it.zoomMax) },
            exposureCompensationRange = camera?.let { range(it.exposureCompensationMin, it.exposureCompensationMax) },
            isoRange = camera?.let { range(it.isoMin, it.isoMax) },
            adaptiveBitrate = adaptiveBitrateDto,
            connectionQuality = connectionQualityDto,
            watchdog = WatchdogStatusDto(
                enabled = watchdog.enabled,
                status = watchdog.statusName,
                consecutiveFailures = watchdog.consecutiveFailures,
                totalRecoveries = watchdog.totalRecoveries,
                lastRecoveryTimestamp = watchdog.lastRecoveryTimestamp,
                lastFailureReason = watchdog.lastFailureReason,
            ),
            encodedVideoBitrate = encodedVideo.bitrateBps,
            // Present only while the encoder is actually running — the same
            // null-when-idle shape adaptiveBitrate has when disabled. The
            // gate is the running fact; the wire block carries no redundant
            // flag (Speculative Generality cleanup, issue #25).
            encodedStream = if (encodedStream.running) {
                EncodedStreamStatusDto(
                    measuredBitrateKbps = encodedStream.measuredBitrateKbps,
                    fps = encodedStream.fps,
                    targetBitrateKbps = encodedStream.targetBitrateKbps,
                    codec = encodedStream.codec,
                    width = encodedStream.width,
                    height = encodedStream.height,
                    qualityLevel = encodedStream.qualityLevelName,
                )
            } else {
                null
            },
            // Emitted only when a measurement exists. Its nullable members
            // (codec, width, height, and the path facts) are omitted on the
            // wire while unknown — the same serializeNulls-off rule as every
            // other nullable here.
            whepStream = whepStream?.let {
                WhepStreamStatusDto(
                    measuredBitrateKbps = it.measuredBitrateKbps,
                    fps = it.fps,
                    codec = it.codec,
                    width = it.width,
                    height = it.height,
                    roundTripTimeMs = it.roundTripTimeMs,
                    packetLossPercent = it.packetLossPercent,
                    qualityLevel = it.qualityLevelName,
                )
            },
        )
    }

    /** The inclusive min/max pair as the wire range; null when either bound is unknown. */
    private fun range(min: Number?, max: Number?): RangeDto? =
        if (min != null && max != null) RangeDto(min = min.toDouble(), max = max.toDouble()) else null

    /**
     * The phase's reading of the output's live flag — the inverse face of the
     * status × active → phase mapping ([PushOutput.phase]): only [PushPhase.Idle]
     * and [PushPhase.Refused] are not live. This is the builder's one internal
     * use of the phase (the reconnecting-vs-refused split of the wire's
     * `Error`), and it is wire-identical to the explicit bit by construction.
     */
    private fun PushPhase.liveOutput(): Boolean =
        this != PushPhase.Idle && this != PushPhase.Refused
}
