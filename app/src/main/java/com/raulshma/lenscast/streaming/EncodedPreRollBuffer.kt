package com.raulshma.lenscast.streaming

import com.raulshma.lenscast.streaming.rtsp.EncodedNalUnit
import com.raulshma.lenscast.streaming.rtsp.H264NalParser
import com.raulshma.lenscast.streaming.rtsp.H265NalParser
import com.raulshma.lenscast.streaming.rtsp.RtspVideoCodec
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.ArrayDeque

/**
 * In-memory GOP-aligned ring buffer over [EncodedStreamHub]'s encoded video and
 * AAC audio outputs, plus the atomic snapshot-and-tap handoff to a live
 * `MediaMuxer` recording.
 *
 * Pure Kotlin (no Android framework types), single-lock around pointer
 * queue operations with zero disk I/O and zero byte copying on the steady-state
 * encoder drain threads: immutable NAL/AAC arrays produced by the encoders are
 * retained by reference and packed into Annex-B only when drained to a muxer.
 */
internal class EncodedPreRollBuffer(
    private val maxBufferBytes: Int = DEFAULT_MAX_BUFFER_BYTES,
) {

    data class VideoConfig(
        val codec: RtspVideoCodec,
        val width: Int,
        val height: Int,
        val sps: ByteArray?,
        val pps: ByteArray?,
        val vps: ByteArray? = null,
    ) {
        fun hasValidCsd(): Boolean =
            sps != null && pps != null && (codec == RtspVideoCodec.H264 || vps != null)

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is VideoConfig) return false
            return codec == other.codec &&
                width == other.width &&
                height == other.height &&
                sps.contentEqualsNullable(other.sps) &&
                pps.contentEqualsNullable(other.pps) &&
                vps.contentEqualsNullable(other.vps)
        }

        override fun hashCode(): Int {
            var result = codec.hashCode()
            result = 31 * result + width
            result = 31 * result + height
            result = 31 * result + (sps?.contentHashCode() ?: 0)
            result = 31 * result + (pps?.contentHashCode() ?: 0)
            result = 31 * result + (vps?.contentHashCode() ?: 0)
            return result
        }
    }

    data class AudioConfig(
        val sampleRateHz: Int,
        val channelCount: Int,
        val audioSpecificConfig: ByteArray?,
    ) {
        fun hasValidCsd(): Boolean = audioSpecificConfig != null && audioSpecificConfig.isNotEmpty()

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is AudioConfig) return false
            return sampleRateHz == other.sampleRateHz &&
                channelCount == other.channelCount &&
                audioSpecificConfig.contentEqualsNullable(other.audioSpecificConfig)
        }

        override fun hashCode(): Int {
            var result = sampleRateHz
            result = 31 * result + channelCount
            result = 31 * result + (audioSpecificConfig?.contentHashCode() ?: 0)
            return result
        }
    }

    data class VideoFrame(
        val ptsUs: Long,
        val nalUnits: List<EncodedNalUnit>,
        val isKeyFrame: Boolean,
        val byteSize: Int,
    )

    data class AudioFrame(
        val ptsUs: Long,
        val data: ByteArray,
    )

    sealed interface LiveItem {
        data class Video(
            val ptsUs: Long,
            val nalUnits: List<EncodedNalUnit>,
            val isKeyFrame: Boolean,
            val config: VideoConfig,
        ) : LiveItem

        data class Audio(
            val ptsUs: Long,
            val data: ByteArray,
            val config: AudioConfig,
        ) : LiveItem
    }

    fun interface LiveSink {
        fun offer(item: LiveItem)
    }

    data class Snapshot(
        val videoConfig: VideoConfig,
        val audioConfig: AudioConfig?,
        val videoFrames: List<VideoFrame>,
        val audioFrames: List<AudioFrame>,
    )

    private class Gop(
        val startPtsUs: Long,
        val videoConfig: VideoConfig,
        var audioConfig: AudioConfig?,
        val videoFrames: MutableList<VideoFrame> = mutableListOf(),
        val audioFrames: MutableList<AudioFrame> = mutableListOf(),
        var totalBytes: Int = 0,
    )

    private val lock = Any()
    private val gops = ArrayDeque<Gop>()
    private var totalBytes = 0
    private var retentionUs = 0L
    private var latestAudioConfig: AudioConfig? = null

    @Volatile private var armedFlag = false
    @Volatile private var activeSink: LiveSink? = null

    fun isArmedOrCapturing(): Boolean = armedFlag || activeSink != null

    fun configure(retentionSeconds: Int, armed: Boolean) {
        val clampedSec = retentionSeconds.coerceAtLeast(0)
        val shouldArm = armed && clampedSec > 0
        synchronized(lock) {
            retentionUs = clampedSec * 1_000_000L
            armedFlag = shouldArm
            if (!shouldArm && activeSink == null) {
                clearBufferLocked()
            }
        }
    }

    fun clear() {
        synchronized(lock) {
            clearBufferLocked()
        }
    }

    fun bufferedBytes(): Int = synchronized(lock) { totalBytes }

    fun bufferedGopCount(): Int = synchronized(lock) { gops.size }

    fun latestAudioConfig(): AudioConfig? = synchronized(lock) { latestAudioConfig }

    fun onVideoFrame(ptsUs: Long, nalUnits: List<EncodedNalUnit>, config: VideoConfig) {
        if (!isArmedOrCapturing() || nalUnits.isEmpty() || !config.hasValidCsd()) return
        val isKeyFrame = nalUnits.any { it.isKeyFrame }
        val frameBytes = nalUnits.sumOf { it.data.size }

        synchronized(lock) {
            activeSink?.offer(LiveItem.Video(ptsUs, nalUnits, isKeyFrame, config))
            if (!armedFlag) return

            if (isKeyFrame) {
                val tail = gops.peekLast()
                if (tail != null && tail.videoConfig != config) {
                    // Encoder resolution/orientation/codec changed: start a clean compatible ring.
                    clearBufferLocked()
                }
                gops.addLast(
                    Gop(
                        startPtsUs = ptsUs,
                        videoConfig = config,
                        audioConfig = latestAudioConfig,
                    )
                )
            } else {
                val tail = gops.peekLast() ?: return
                if (tail.videoConfig != config) return
            }

            val currentGop = gops.peekLast() ?: return
            currentGop.videoFrames.add(VideoFrame(ptsUs, nalUnits, isKeyFrame, frameBytes))
            currentGop.totalBytes += frameBytes
            totalBytes += frameBytes

            evictOldestGopsLocked(ptsUs)
        }
    }

    fun onAudioFrame(ptsUs: Long, data: ByteArray, config: AudioConfig) {
        if (!isArmedOrCapturing() || data.isEmpty() || !config.hasValidCsd()) return

        synchronized(lock) {
            latestAudioConfig = config
            activeSink?.offer(LiveItem.Audio(ptsUs, data, config))
            if (!armedFlag) return

            val currentGop = gops.peekLast() ?: return
            if (currentGop.audioConfig == null && currentGop.audioFrames.isEmpty()) {
                currentGop.audioConfig = config
            }
            if (currentGop.audioConfig != config) return
            currentGop.audioFrames.add(AudioFrame(ptsUs, data))
            currentGop.totalBytes += data.size
            totalBytes += data.size

            evictOldestGopsLocked(ptsUs)
        }
    }

    /**
     * Atomically captures the buffered pre-roll GOPs and registers [sink] for
     * subsequent live frames under the same lock so zero frames are dropped or
     * duplicated at the pre-roll → live handoff.
     */
    fun startCapture(sink: LiveSink, maxPreRollSeconds: Int): Snapshot? {
        synchronized(lock) {
            activeSink = sink
            val latest = gops.peekLast() ?: return null
            val targetConfig = latest.videoConfig
            val targetAudioConfig = latest.audioConfig
            val newestPtsUs = latest.videoFrames.lastOrNull()?.ptsUs ?: latest.startPtsUs
            val cutoffUs = newestPtsUs - maxPreRollSeconds.coerceAtLeast(0) * 1_000_000L

            // Walk newest-to-oldest to find the compatible suffix covering the pre-roll window.
            val selected = ArrayList<Gop>(gops.size)
            val all = gops.toList()
            for (i in all.lastIndex downTo 0) {
                val gop = all[i]
                if (gop.videoConfig != targetConfig) break
                if (targetAudioConfig != null && gop.audioConfig != null && gop.audioConfig != targetAudioConfig) break
                selected.add(gop)
                if (gop.startPtsUs <= cutoffUs) break
            }
            if (selected.isEmpty()) return null
            selected.reverse()

            val videoFrames = ArrayList<VideoFrame>()
            val audioFrames = ArrayList<AudioFrame>()
            for (gop in selected) {
                videoFrames.addAll(gop.videoFrames)
                if (targetAudioConfig != null && gop.audioConfig == targetAudioConfig) {
                    audioFrames.addAll(gop.audioFrames)
                }
            }
            if (videoFrames.isEmpty()) return null
            return Snapshot(
                videoConfig = targetConfig,
                audioConfig = targetAudioConfig,
                videoFrames = videoFrames,
                audioFrames = audioFrames,
            )
        }
    }

    fun stopCapture(sink: LiveSink) {
        synchronized(lock) {
            if (activeSink === sink) {
                activeSink = null
            }
            if (!armedFlag) {
                clearBufferLocked()
            }
        }
    }

    private fun clearBufferLocked() {
        gops.clear()
        totalBytes = 0
    }

    private fun evictOldestGopsLocked(newestPtsUs: Long) {
        val cutoffUs = newestPtsUs - retentionUs
        while (gops.size > 1) {
            val iterator = gops.iterator()
            val oldest = iterator.next()
            val second = iterator.next()
            val overMemoryCap = totalBytes > maxBufferBytes
            val coveredBySecond = second.startPtsUs <= cutoffUs
            if (!overMemoryCap && !coveredBySecond) break
            gops.removeFirst()
            totalBytes -= oldest.totalBytes
        }
    }

    companion object {
        const val DEFAULT_MAX_BUFFER_BYTES = 32 * 1024 * 1024

        private val ANNEX_B_START_CODE = byteArrayOf(0x00, 0x00, 0x00, 0x01)

        /**
         * Packs one video access unit's NAL units into Annex-B (`00 00 00 01 + nal`)
         * for `MediaMuxer.writeSampleData`, stripping inline parameter-set NALs
         * (SPS/PPS/VPS) that already ride `MediaFormat` CSDs. Returns null when
         * no slice/VCL NAL remains.
         */
        fun packVideoAccessUnitAnnexB(
            codec: RtspVideoCodec,
            nalUnits: List<EncodedNalUnit>,
        ): ByteArray? {
            var hasPayload = false
            val out = ByteArrayOutputStream()
            for (unit in nalUnits) {
                val nal = unit.data
                if (nal.isEmpty() || isParameterSetNal(codec, nal)) continue
                out.write(ANNEX_B_START_CODE)
                out.write(nal)
                hasPayload = true
            }
            return if (hasPayload) out.toByteArray() else null
        }

        fun isParameterSetNal(codec: RtspVideoCodec, nal: ByteArray): Boolean = when (codec) {
            RtspVideoCodec.H264 -> {
                val type = H264NalParser.nalType(nal)
                type == H264_NAL_SPS || type == H264_NAL_PPS
            }
            RtspVideoCodec.H265 -> {
                val type = H265NalParser.nalType(nal)
                type == H265_NAL_VPS || type == H265_NAL_SPS || type == H265_NAL_PPS
            }
        }

        /** Annex-B `csd-0` buffer for H.264 (`00 00 00 01 + sps`) or H.265 (`vps + sps + pps`). */
        fun buildVideoCsd0(config: VideoConfig): ByteBuffer? = when (config.codec) {
            RtspVideoCodec.H264 -> config.sps?.let { sps ->
                ByteBuffer.allocate(ANNEX_B_START_CODE.size + sps.size).apply {
                    put(ANNEX_B_START_CODE)
                    put(sps)
                    flip()
                }
            }
            RtspVideoCodec.H265 -> {
                val vps = config.vps ?: return null
                val sps = config.sps ?: return null
                val pps = config.pps ?: return null
                val size = ANNEX_B_START_CODE.size * 3 + vps.size + sps.size + pps.size
                ByteBuffer.allocate(size).apply {
                    put(ANNEX_B_START_CODE); put(vps)
                    put(ANNEX_B_START_CODE); put(sps)
                    put(ANNEX_B_START_CODE); put(pps)
                    flip()
                }
            }
        }

        /** Annex-B `csd-1` buffer for H.264 (`00 00 00 01 + pps`); null for H.265. */
        fun buildVideoCsd1(config: VideoConfig): ByteBuffer? = when (config.codec) {
            RtspVideoCodec.H264 -> config.pps?.let { pps ->
                ByteBuffer.allocate(ANNEX_B_START_CODE.size + pps.size).apply {
                    put(ANNEX_B_START_CODE)
                    put(pps)
                    flip()
                }
            }
            RtspVideoCodec.H265 -> null
        }

        private const val H264_NAL_SPS = 7
        private const val H264_NAL_PPS = 8
        private const val H265_NAL_VPS = 32
        private const val H265_NAL_SPS = 33
        private const val H265_NAL_PPS = 34
    }
}

/**
 * Rebases both tracks onto a zero-based timeline anchored at the first flushed
 * video IDR timestamp and enforces strictly increasing PTS per track so
 * `MediaMuxer.writeSampleData` never rejects duplicate or negative timestamps.
 */
internal class MuxerPtsTimeline(private val basePtsUs: Long) {
    private var lastVideoPtsUs = -1L
    private var lastAudioPtsUs = -1L

    fun nextVideoPtsUs(rawPtsUs: Long): Long {
        val rebased = (rawPtsUs - basePtsUs).coerceAtLeast(0L)
        val monotonic = if (rebased > lastVideoPtsUs) rebased else lastVideoPtsUs + 1L
        lastVideoPtsUs = monotonic
        return monotonic
    }

    /** Returns null for pre-IDR audio frames before the anchor so tracks start aligned at t >= 0. */
    fun nextAudioPtsUs(rawPtsUs: Long): Long? {
        if (rawPtsUs < basePtsUs) return null
        val rebased = rawPtsUs - basePtsUs
        val monotonic = if (rebased > lastAudioPtsUs) rebased else lastAudioPtsUs + 1L
        lastAudioPtsUs = monotonic
        return monotonic
    }
}

private fun ByteArray?.contentEqualsNullable(other: ByteArray?): Boolean = when {
    this == null && other == null -> true
    this != null && other != null -> this.contentEquals(other)
    else -> false
}
