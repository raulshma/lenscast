package com.raulshma.lenscast.capture

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.util.Log
import com.raulshma.lenscast.camera.CameraService
import com.raulshma.lenscast.capture.model.RecordingConfig
import com.raulshma.lenscast.capture.model.RecordingFailureReason
import com.raulshma.lenscast.core.MediaCrypto
import com.raulshma.lenscast.data.CaptureHistoryStore
import com.raulshma.lenscast.data.SettingsDataStore
import com.raulshma.lenscast.streaming.EncodedPreRollBuffer
import com.raulshma.lenscast.streaming.MuxerPtsTimeline
import com.raulshma.lenscast.streaming.StreamingManager
import com.raulshma.lenscast.streaming.rtsp.EncodedNalUnit
import com.raulshma.lenscast.streaming.rtsp.RtspVideoCodec
import java.io.File
import java.nio.ByteBuffer
import java.util.Date
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * In-process pre-event + post-event clip recorder backed by [EncodedStreamHub]'s
 * [EncodedPreRollBuffer] and [MediaMuxer].
 *
 * Implements [RecordingBackend] so [RecordingController] arbitrates it through
 * the exact same lock, [RecordingState], `extendTo()`, `stop()`, and failure
 * paths as [RecordingService]. Disk I/O runs exclusively on a dedicated writer
 * thread so encoder drain threads never stall on storage writes.
 */
internal class PreRollMuxerRecorder(
    private val context: Context,
    private val cameraService: () -> CameraService?,
    private val streamingManager: () -> StreamingManager?,
    private val settingsDataStore: SettingsDataStore,
    private val captureHistoryStore: CaptureHistoryStore,
    private val mediaKeyProvider: () -> MediaCrypto.KeyProvider?,
    private val callbacks: RecordingBackend.Callbacks,
) : RecordingBackend {

    private sealed interface QueueItem {
        data class Live(val item: EncodedPreRollBuffer.LiveItem) : QueueItem
        data object Stop : QueueItem
    }

    private class ActiveSession(
        val config: RecordingConfig,
        val startedWallMs: Long,
        val queue: LinkedBlockingQueue<QueueItem> = LinkedBlockingQueue(LIVE_QUEUE_CAPACITY),
        @Volatile var stopRequested: Boolean = false,
    )

    private val lock = Any()
    private var activeSession: ActiveSession? = null

    override fun start(config: RecordingConfig): Boolean {
        val manager = streamingManager() ?: return false
        val session = synchronized(lock) {
            if (activeSession != null) return false
            ActiveSession(config = config, startedWallMs = System.currentTimeMillis()).also {
                activeSession = it
            }
        }
        val cam = cameraService()
        cam?.acquireKeepAlive()
        manager.setPreRollRecordingActive(true)
        Thread(
            { runSession(session, manager, cam) },
            "PreRollMuxer-${session.startedWallMs}",
        ).apply {
            isDaemon = true
            start()
        }
        return true
    }

    override fun stop() {
        val session = synchronized(lock) { activeSession } ?: return
        session.stopRequested = true
        session.queue.offer(QueueItem.Stop)
    }

    private fun runSession(
        session: ActiveSession,
        manager: StreamingManager,
        cam: CameraService?,
    ) {
        val preRollBuffer = manager.preRollBuffer()
        val liveSink = EncodedPreRollBuffer.LiveSink { item ->
            if (!session.stopRequested) {
                session.queue.offer(QueueItem.Live(item))
            }
        }
        var tempFile: File? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        var videoTrack = -1
        var audioTrack = -1
        var samplesWritten = 0
        var lastWrittenPtsUs = 0L
        var activeVideoConfig: EncodedPreRollBuffer.VideoConfig? = null
        var activeAudioConfig: EncodedPreRollBuffer.AudioConfig? = null
        var timeline: MuxerPtsTimeline? = null
        var directBuffer = ByteBuffer.allocateDirect(INITIAL_SAMPLE_BUFFER_BYTES)
        val bufferInfo = MediaCodec.BufferInfo()
        var failureReason: RecordingFailureReason? = null
        var failureDetail: String? = null
        var captureRegistered = false

        fun ensureDirectCapacity(size: Int): ByteBuffer {
            if (directBuffer.capacity() < size) {
                directBuffer = ByteBuffer.allocateDirect(maxOf(size, directBuffer.capacity() * 2))
            }
            directBuffer.clear()
            return directBuffer
        }

        fun openMuxer(
            output: File,
            videoCfg: EncodedPreRollBuffer.VideoConfig,
            audioCfg: EncodedPreRollBuffer.AudioConfig?,
            anchorPtsUs: Long,
        ): Boolean {
            if (!videoCfg.hasValidCsd()) return false
            val csd0 = EncodedPreRollBuffer.buildVideoCsd0(videoCfg) ?: return false
            val mime = when (videoCfg.codec) {
                RtspVideoCodec.H264 -> MediaFormat.MIMETYPE_VIDEO_AVC
                RtspVideoCodec.H265 -> MediaFormat.MIMETYPE_VIDEO_HEVC
            }
            val videoFormat = MediaFormat.createVideoFormat(mime, videoCfg.width, videoCfg.height).apply {
                setByteBuffer("csd-0", csd0)
                EncodedPreRollBuffer.buildVideoCsd1(videoCfg)?.let { setByteBuffer("csd-1", it) }
            }
            val createdMuxer = MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            videoTrack = createdMuxer.addTrack(videoFormat)
            val useAudio = session.config.includeAudio && audioCfg != null && audioCfg.hasValidCsd()
            if (useAudio) {
                val acfg = audioCfg!!
                val audioFormat = MediaFormat.createAudioFormat(
                    MediaFormat.MIMETYPE_AUDIO_AAC,
                    acfg.sampleRateHz,
                    acfg.channelCount,
                ).apply {
                    setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                    setByteBuffer("csd-0", ByteBuffer.wrap(acfg.audioSpecificConfig!!))
                }
                audioTrack = createdMuxer.addTrack(audioFormat)
                activeAudioConfig = acfg
            }
            createdMuxer.start()
            muxer = createdMuxer
            muxerStarted = true
            activeVideoConfig = videoCfg
            timeline = MuxerPtsTimeline(anchorPtsUs)
            return true
        }

        fun writeVideo(
            ptsUs: Long,
            nalUnits: List<EncodedNalUnit>,
            isKeyFrame: Boolean,
            videoCfg: EncodedPreRollBuffer.VideoConfig,
        ): Boolean {
            val t = timeline ?: return false
            val m = muxer ?: return false
            val packed = EncodedPreRollBuffer.packVideoAccessUnitAnnexB(videoCfg.codec, nalUnits) ?: return true
            val rebasedPtsUs = t.nextVideoPtsUs(ptsUs)
            val buf = ensureDirectCapacity(packed.size)
            buf.put(packed)
            buf.flip()
            bufferInfo.set(
                0,
                packed.size,
                rebasedPtsUs,
                if (isKeyFrame) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0,
            )
            m.writeSampleData(videoTrack, buf, bufferInfo)
            samplesWritten++
            if (rebasedPtsUs > lastWrittenPtsUs) lastWrittenPtsUs = rebasedPtsUs
            return true
        }

        fun writeAudio(ptsUs: Long, data: ByteArray, audioCfg: EncodedPreRollBuffer.AudioConfig) {
            if (!session.config.includeAudio || !muxerStarted || audioTrack < 0) return
            if (audioCfg != activeAudioConfig) return
            val t = timeline ?: return
            val m = muxer ?: return
            val rebasedPtsUs = t.nextAudioPtsUs(ptsUs) ?: return
            val buf = ensureDirectCapacity(data.size)
            buf.put(data)
            buf.flip()
            bufferInfo.set(0, data.size, rebasedPtsUs, 0)
            m.writeSampleData(audioTrack, buf, bufferInfo)
            samplesWritten++
            if (rebasedPtsUs > lastWrittenPtsUs) lastWrittenPtsUs = rebasedPtsUs
        }

        try {
            callbacks.onStarted(session.startedWallMs, session.config)
            tempFile = File.createTempFile("lenscast_preroll_", ".mp4", context.cacheDir)
            val snapshot = preRollBuffer.startCapture(liveSink, session.config.preRollSeconds)
            captureRegistered = true

            if (snapshot != null && snapshot.videoFrames.isNotEmpty()) {
                val opened = openMuxer(
                    output = tempFile,
                    videoCfg = snapshot.videoConfig,
                    audioCfg = snapshot.audioConfig ?: preRollBuffer.latestAudioConfig(),
                    anchorPtsUs = snapshot.videoFrames.first().ptsUs,
                )
                if (opened) {
                    for (vf in snapshot.videoFrames) {
                        writeVideo(vf.ptsUs, vf.nalUnits, vf.isKeyFrame, snapshot.videoConfig)
                    }
                    val audioCfg = snapshot.audioConfig
                    if (audioCfg != null) {
                        for (af in snapshot.audioFrames) {
                            writeAudio(af.ptsUs, af.data, audioCfg)
                        }
                    }
                }
            }

            while (!session.stopRequested) {
                val next = session.queue.poll(POLL_TIMEOUT_MS, TimeUnit.MILLISECONDS) ?: continue
                when (next) {
                    QueueItem.Stop -> break
                    is QueueItem.Live -> when (val item = next.item) {
                        is EncodedPreRollBuffer.LiveItem.Video -> {
                            if (!muxerStarted) {
                                if (!item.isKeyFrame || !item.config.hasValidCsd()) continue
                                val opened = openMuxer(
                                    output = tempFile,
                                    videoCfg = item.config,
                                    audioCfg = preRollBuffer.latestAudioConfig(),
                                    anchorPtsUs = item.ptsUs,
                                )
                                if (!opened) continue
                            } else if (item.config != activeVideoConfig) {
                                // Orientation/resolution/codec flipped mid-clip: close this segment
                                // cleanly so MotionSessionTracker rolls into a compatible new segment.
                                Log.i(TAG, "Encoder config changed mid-clip; finalizing segment")
                                break
                            }
                            writeVideo(item.ptsUs, item.nalUnits, item.isKeyFrame, item.config)
                        }
                        is EncodedPreRollBuffer.LiveItem.Audio -> {
                            writeAudio(item.ptsUs, item.data, item.config)
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Pre-roll muxing failed", e)
            failureReason = RecordingFailureReason.RECORDING_ERROR
            failureDetail = e.javaClass.simpleName
        } finally {
            if (captureRegistered) {
                runCatching { preRollBuffer.stopCapture(liveSink) }
            }
            runCatching { manager.setPreRollRecordingActive(false) }
            if (muxer != null) {
                if (muxerStarted && samplesWritten > 0) {
                    runCatching { muxer?.stop() }.onFailure {
                        Log.w(TAG, "MediaMuxer stop failed", it)
                    }
                }
                runCatching { muxer?.release() }
            }

            val file = tempFile
            if (failureReason == null && samplesWritten > 0 && file != null && file.length() > 0L) {
                callbacks.onFinalizing()
                val fileName = MediaFileNaming.videoName(Date(session.startedWallMs))
                val published = runCatching {
                    CaptureVideoPublisher.publish(
                        context = context,
                        fileName = fileName,
                        sourceFile = file,
                        encrypt = settingsDataStore.mediaEncryptionEnabled.value,
                        mediaKeyProvider = mediaKeyProvider(),
                    )
                }.getOrNull()

                if (published != null) {
                    val durationMs = maxOf(1_000L, lastWrittenPtsUs / 1_000L)
                    val entry = captureHistoryStore.createVideoEntry(
                        fileName = fileName,
                        filePath = published.uriString,
                        fileSizeBytes = published.sizeBytes,
                        durationMs = durationMs,
                        trigger = session.config.trigger,
                        detectionClipId = session.config.detectionClipId,
                    )
                    captureHistoryStore.add(entry)
                    BackupWorker.enqueue(context, published.uriString)
                    Log.d(TAG, "Pre-roll recording saved: $fileName (${published.sizeBytes} bytes, ${durationMs}ms)")
                } else {
                    failureReason = RecordingFailureReason.RECORDING_ERROR
                    failureDetail = "publish_failed"
                }
            } else if (failureReason == null && samplesWritten == 0) {
                failureReason = RecordingFailureReason.START_FAILED
                failureDetail = "no_frames_muxed"
            }

            runCatching { file?.delete() }
            synchronized(lock) {
                if (activeSession === session) {
                    activeSession = null
                }
            }
            runCatching { cam?.releaseKeepAlive() }
            if (failureReason != null) {
                callbacks.onFailed(failureReason, failureDetail)
            }
            callbacks.onStopped()
        }
    }

    companion object {
        private const val TAG = "PreRollMuxerRecorder"
        private const val LIVE_QUEUE_CAPACITY = 512
        private const val INITIAL_SAMPLE_BUFFER_BYTES = 256 * 1024
        private const val POLL_TIMEOUT_MS = 50L
    }
}
