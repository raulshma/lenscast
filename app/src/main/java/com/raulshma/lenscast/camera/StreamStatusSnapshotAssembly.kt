package com.raulshma.lenscast.camera

import com.raulshma.lenscast.camera.model.StreamStatus
import com.raulshma.lenscast.camera.model.StreamStatusSnapshot
import com.raulshma.lenscast.streaming.StreamingManager
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine

/**
 * The local camera screen's stream-status assembly, extracted verbatim from
 * `CameraViewModel`'s init: the typed video/audio combines over the manager
 * flows plus the two enable flags, mapped through the shared
 * [StreamStatusSnapshot.build]. The ViewModel only collects this flow into
 * its `_streamStatus` — which manager flow feeds which input slot is decided
 * HERE, inside [flow], so a JVM test driving [flow] over a stubbed manager
 * executes the real production wiring (a slot swap at the call site is
 * impossible: the caller passes only the manager).
 */
internal object StreamStatusSnapshotAssembly {

    fun flow(streamingManager: StreamingManager): Flow<StreamStatus> {
        val videoFlow = combine(
            streamingManager.isStreaming,
            streamingManager.isWebStreamingActive,
            streamingManager.isServerRunning,
            streamingManager.streamUrl,
            streamingManager.clientCount,
        ) { isStreaming, isWebActive, isServerRunning, url, clientCount ->
            StreamStatusSnapshot.VideoInputs(
                isStreaming = isStreaming,
                isWebActive = isWebActive,
                isServerRunning = isServerRunning,
                url = url,
                clientCount = clientCount,
            )
        }

        val audioFlow = combine(
            streamingManager.isAudioStreaming,
            streamingManager.audioStreamUrl,
            streamingManager.isRtspRunning,
            streamingManager.rtspUrl,
        ) { isAudioActive, audioUrl, isRtspActive, rtspUrl ->
            StreamStatusSnapshot.AudioInputs(
                isAudioActive = isAudioActive,
                audioUrl = audioUrl,
                isRtspActive = isRtspActive,
                rtspUrl = rtspUrl,
            )
        }

        return combine(
            videoFlow,
            audioFlow,
            streamingManager.isWebEnabled,
            streamingManager.isRtspEnabled,
        ) { video, audio, isWebEnabled, isRtspEnabled ->
            StreamStatusSnapshot.build(
                video = video,
                audio = audio,
                isWebEnabled = isWebEnabled,
                isRtspEnabled = isRtspEnabled,
            )
        }
    }
}
