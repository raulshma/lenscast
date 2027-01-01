package com.raulshma.lenscast.streaming.web

import com.raulshma.lenscast.core.AppJson
import com.raulshma.lenscast.camera.CameraService
import com.raulshma.lenscast.camera.LensInventory
import com.raulshma.lenscast.camera.LightSensorMonitor
import com.raulshma.lenscast.core.PowerManager
import com.raulshma.lenscast.core.StreamWatchdog
import com.raulshma.lenscast.core.ThermalMonitor
import com.raulshma.lenscast.data.SettingsDataStore
import com.raulshma.lenscast.streaming.StreamingManager
import com.raulshma.lenscast.streaming.model.StatusResponseDto
import com.raulshma.lenscast.streaming.rtmp.RtmpStatus
import com.raulshma.lenscast.streaming.srt.SrtStatus
import com.raulshma.lenscast.streaming.whip.WhipStatus

/** /api/status — aggregates live state from every runtime module into one DTO. */
class StatusWebHandler(
    private val streamingManager: StreamingManager,
    private val thermalMonitor: ThermalMonitor,
    private val powerManager: PowerManager,
    private val cameraService: CameraService,
    private val streamWatchdog: StreamWatchdog,
    private val settingsDataStore: SettingsDataStore,
    private val lightSensorMonitor: LightSensorMonitor,
    /** Invoked per served status — the light-sensor demand pulse for plain pollers. */
    private val onStatusServed: () -> Unit = {},
    /**
     * The gallery freshness pair (capture count, newest capture timestamp)
     * read off the capture-history snapshot — a lambda so the handler test's
     * construction keeps answering zeros without a store fixture, while the
     * stack passes the real store read.
     */
    private val mediaSignal: () -> Pair<Int, Long> = { 0 to 0L },
) {

    private val responseAdapter by lazy { AppJson.moshi.adapter(StatusResponseDto::class.java) }

    suspend fun get(): String {
        // A plain GET /api/status holds no SSE session, so the dashboard
        // client count never rises for a poller. Arm one demand pulse
        // before reading: the first poll after an idle period wakes the
        // sensor (its own answer is still null — registration is
        // asynchronous and the first reading is debounced), and every poll
        // inside the pulse TTL then reads the live sample instead of a
        // permanently-unsampled null (the SSE ticks that share this builder
        // re-arm it harmlessly — their clients hold the gate open anyway).
        onStatusServed()
        val adaptiveState = streamingManager.adaptiveBitrateState.value
        val networkStats = streamingManager.getNetworkStatsSnapshot()
        val firstClientKey = networkStats.clientDetails.keys.firstOrNull()
        val firstClientFps = if (networkStats.activeClients > 0 && firstClientKey != null) {
            streamingManager.getFramesPerSecond(firstClientKey)
        } else {
            0.0
        }
        val wdState = streamWatchdog.state.value
        // One read: the pair is a freshness signal, and a capture landing
        // between the two halves would report a count from one snapshot
        // against a timestamp from the next.
        val media = mediaSignal()
        val binding = cameraService.streamBinding
        val response = StatusSnapshotBuilder.build(
            streaming = StatusSnapshotBuilder.StreamingInputs(
                isActive = streamingManager.isLiveStreaming(),
                url = streamingManager.streamUrl.value,
                webStreamingEnabled = settingsDataStore.webStreamingEnabled.value,
                webStreamingActive = streamingManager.isWebStreamActive(),
                clientCount = streamingManager.clientCount.value,
                audioEnabled = streamingManager.isAudioStreaming.value,
                audioUrl = streamingManager.audioStreamUrl.value,
                rtspEnabled = streamingManager.isRtspEnabled.value,
                rtspStreamingActive = streamingManager.isRtspRunning.value,
                rtspUrl = streamingManager.rtspUrl.value,
                rtspSubState = streamingManager.subStreamState(),
                rtspError = streamingManager.rtspServerError.value,
                rtmpEnabled = streamingManager.isRtmpEnabled.value,
                rtmpActive = streamingManager.isRtmpActive(),
                rtmpStatus = streamingManager.rtmpStatus.value.wireName,
                rtmpError = (streamingManager.rtmpStatus.value as? RtmpStatus.Error)?.message,
                rtmpPhase = streamingManager.rtmpPhase(),
                whipEnabled = streamingManager.isWhipEnabled.value,
                whipActive = streamingManager.isWhipActive(),
                whipStatus = streamingManager.whipStatus.value.wireName,
                whipError = (streamingManager.whipStatus.value as? WhipStatus.Error)?.message,
                whipPhase = streamingManager.whipPhase(),
                srtEnabled = streamingManager.isSrtEnabled.value,
                srtActive = streamingManager.isSrtActive(),
                srtStatus = streamingManager.srtStatus.value.wireName,
                srtError = (streamingManager.srtStatus.value as? SrtStatus.Error)?.message,
                srtPhase = streamingManager.srtPhase(),
                srtRttMs = streamingManager.srtStats().rttMs.takeIf { it > 0.0 }?.toInt(),
                whepClients = streamingManager.whepClientCount(),
            ),
            thermal = StatusSnapshotBuilder.ThermalInputs(
                cameraStateName = cameraService.cameraState.value.toString(),
                thermalName = thermalMonitor.thermalState.value.name,
            ),
            battery = StatusSnapshotBuilder.BatteryInputs(
                // Unknown level (first read pending) keeps the status DTO's
                // non-null contract; only the event payload omits the field.
                level = powerManager.batteryLevel.value ?: PowerManager.UNKNOWN_BATTERY_FALLBACK_PERCENT,
                isCharging = powerManager.isChargingNow(),
                isPowerSaveMode = powerManager.isPowerSaveMode.value,
            ),
            camera = cameraInputs(),
            watchdog = StatusSnapshotBuilder.WatchdogInputs(
                enabled = wdState.enabled,
                statusName = wdState.status.name,
                consecutiveFailures = wdState.consecutiveFailures,
                totalRecoveries = wdState.totalRecoveries,
                lastRecoveryTimestamp = wdState.lastRecoveryTimestamp,
                lastFailureReason = wdState.lastFailureReason,
            ),
            adaptive = StatusSnapshotBuilder.AdaptiveInputs(
                enabled = adaptiveState.enabled,
                qualityLevelName = adaptiveState.qualityLevel.name,
                currentQuality = adaptiveState.currentQuality,
                targetQuality = adaptiveState.targetQuality,
                currentFps = adaptiveState.currentFps,
                targetFps = adaptiveState.targetFps,
                estimatedBandwidthKbps = adaptiveState.estimatedBandwidthKbps,
                minClientThroughputKbps = adaptiveState.minClientThroughputKbps,
                activeClients = adaptiveState.activeClients,
                adjustmentCount = adaptiveState.adjustmentCount,
            ),
            network = StatusSnapshotBuilder.NetworkInputs(
                qualityLevelName = networkStats.qualityLevel.name,
                estimatedBandwidthKbps = networkStats.estimatedBandwidthKbps,
                avgThroughputKbps = networkStats.avgThroughputKbps,
                minThroughputKbps = networkStats.minThroughputKbps,
                worstLatencyMs = networkStats.worstLatencyMs,
                avgFrameSizeBytes = networkStats.avgFrameSizeBytes,
                totalBytesSent = networkStats.totalBytesSent,
                activeClients = networkStats.activeClients,
                firstClientFps = firstClientFps,
                clientDetails = networkStats.clientDetails.mapValues { (_, detail) ->
                    StatusSnapshotBuilder.ClientDetailInputs(
                        framesSent = detail.framesSent,
                        bytesSent = detail.bytesSent,
                        avgThroughputKbps = detail.avgThroughputKbps,
                        lastFrameSizeBytes = detail.lastFrameSizeBytes,
                        lastSendDurationMs = detail.lastSendDurationMs,
                    )
                },
            ),
            encodedVideo = StatusSnapshotBuilder.EncodedVideoInputs(
                bitrateBps = streamingManager.currentVideoBitrate(),
            ),
            encodedStream = streamingManager.encodedStreamStatus().let {
                StatusSnapshotBuilder.EncodedStreamInputs(
                    running = it.running,
                    measuredBitrateKbps = it.measuredBitrateKbps,
                    fps = it.fps,
                    targetBitrateKbps = it.targetBitrateKbps,
                    codec = it.codec,
                    width = it.width,
                    height = it.height,
                    qualityLevelName = streamingManager.encodedQualityLevel().name,
                )
            },
            // Null until a WHEP viewer has reported — the builder then omits the wire block.
            whepStream = streamingManager.whepStreamStatus()?.let {
                StatusSnapshotBuilder.WhepStreamInputs(
                    measuredBitrateKbps = it.measuredBitrateKbps,
                    fps = it.fps,
                    codec = it.codec,
                    width = it.width,
                    height = it.height,
                    roundTripTimeMs = it.roundTripTimeMs,
                    packetLossPercent = it.packetLossPercent,
                    qualityLevelName = it.qualityLevel?.name,
                )
            },
            sirenActive = streamingManager.sirenController().isRunning(),
            cameraBlockedByLock = streamingManager.isCameraBlockedByLock(),
            sessionMaxFps = binding?.targetMaxFps,
            analysisSize = binding?.analysisSize,
            illuminanceLux = lightSensorMonitor.illuminanceLux.value,
            lightSensorAvailable = lightSensorMonitor.sensorAvailable,
            mediaCount = media.first,
            latestMediaTimestamp = media.second,
        )
        return responseAdapter.toJson(response)
    }

    /**
     * The live camera-control truth: the torch's real state (read off the
     * active camera, not the persisted setting), the persisted zoom, the
     * selected lens, and the device's live control ranges. Every read is
     * defensive — before the first camera bind the lens list is empty and the
     * ranges are at their defaults, and the status must still answer.
     */
    private fun cameraInputs(): StatusSnapshotBuilder.CameraInputs {
        val lens = runCatching {
            cameraService.availableLenses.value.getOrNull(cameraService.selectedLensIndex.value)
        }.getOrNull()
        val zoomRange = runCatching { cameraService.availableZoomRange.value }.getOrNull()
        val exposureRange = runCatching { cameraService.availableExposureRange.value }.getOrNull()
        val isoRange = runCatching { cameraService.availableIsoRange.value }.getOrNull()
        return StatusSnapshotBuilder.CameraInputs(
            torchOn = runCatching { cameraService.isTorchOn() }.getOrDefault(false),
            // Live zoomState first (a remote zoom is not a settings write);
            // the persisted setting covers the pre-bind window so the status
            // still answers.
            zoomRatio = (
                runCatching { cameraService.liveZoomRatio() }.getOrNull()
                    ?: settingsDataStore.settings.value.zoomRatio
                ).toDouble(),
            lensId = lens?.id,
            lensLabel = lens?.let { LensInventory.baseLabel(it) },
            zoomMin = zoomRange?.start?.toDouble(),
            zoomMax = zoomRange?.endInclusive?.toDouble(),
            exposureCompensationMin = exposureRange?.start,
            exposureCompensationMax = exposureRange?.endInclusive,
            isoMin = isoRange?.start,
            isoMax = isoRange?.endInclusive,
            rawCaptureSupported = runCatching { cameraService.isRawCaptureSupported.value }.getOrDefault(false),
        )
    }
}
