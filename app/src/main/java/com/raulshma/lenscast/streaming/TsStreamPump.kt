package com.raulshma.lenscast.streaming

import android.util.Log
import com.raulshma.lenscast.core.NetworkQualityMonitor
import com.raulshma.lenscast.core.StreamDefaults
import com.raulshma.lenscast.streaming.rtsp.EncodedNalUnit
import com.raulshma.lenscast.streaming.rtsp.RtpTimestampClock
import com.raulshma.lenscast.streaming.rtsp.RtpEpoch
import java.io.IOException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

internal data class TsAudioFormat(val sampleRateHz: Int, val channelCount: Int)

/**
 * The muxed-TS live pump behind `/stream.ts`: the encoded hub's newest sink.
 * It packetizes each video AU and AAC frame once through [LiveTsMuxer] —
 * one continuity-counter sequence and one PTS timeline shared by every
 * viewer (the RTSP audio fan-out's lesson from issue #48) — and fans the
 * resulting TS chunks to per-client bounded queues, so a slow viewer drops
 * old chunks and resyncs at the next keyframe instead of stalling the hub
 * drain or the other viewers.
 *
 * Timestamps ride the RTSP lane's shared-epoch clocks: one wall-clock
 * anchor scaled to 90 kHz for video and to the AAC sample rate for audio,
 * converted back to 90 kHz at the PES boundary — the same sync basis RTSP
 * uses, so A/V skew here matches A/V skew there. Clocks advance only while
 * someone is listening; the epoch anchors lazily on the first packetized
 * AU either way.
 *
 * Client bookkeeping mirrors [MjpegStreamPump]: the enabled flag (the web
 * streaming toggle lands here through the server), the viewer cap, the
 * `ts_N` ids the clients roster kicks by, the quality-monitor registration
 * (each video AU committed to a viewer's queue counts as one sent frame;
 * audio bytes only feed its throughput), and the stale-source reap —
 * toggle-gated by the same persisted switch as the MJPEG pump's — that
 * terminates a viewer parked on a dead encoder instead of hanging forever.
 *
 * Audio is held at the pump until the first keyframe burst has declared
 * the program (the HLS ring's discipline): the shared stream never
 * packetizes audio ahead of its first PMT, and a codec flip re-arms the
 * hold so no AU of the old codec is packetized under the new PMT
 * declaration. The hold is pump-global, not per-viewer — a viewer joining
 * mid-GOP may receive shared PES up to one periodic-PSI interval (500 ms)
 * before its first PAT/PMT, which players discard.
 */
internal class TsStreamPump(
    private val audioSampleRateHz: () -> Int,
    private val audioChannelCount: () -> Int,
    private val networkQualityMonitor: NetworkQualityMonitor,
    private val audioEnabled: () -> Boolean = { true },
    private val nowMs: () -> Long = { android.os.SystemClock.elapsedRealtime() },
) : EncodedSink {

    private val registry = HttpViewerRegistry<TsClientStream>("ts", networkQualityMonitor)

    @Volatile private var enabled = true

    // One muxer + clock set per pump; the lock serializes the hub's video
    // and audio encoder threads into the clocks' single-writer discipline
    // (and keeps a slow fan-out from interleaving two AUs' packets).
    private val feedLock = Object()
    private val muxer = LiveTsMuxer(audioDeclared = audioEnabled)
    private val epoch = RtpEpoch(nowMs)
    private val videoClock = RtpTimestampClock(VIDEO_PTS_CLOCK_HZ, epoch)
    private var audioClock: RtpTimestampClock? = null
    private var audioClockRateHz = -1

    // The hub-latched AAC format; null until the hub's first latch, where
    // the provider lambdas stay the fallback (direct pump driving in tests).
    // Written/read under feedLock.
    private var audioFormat: TsAudioFormat? = null

    /**
     * Held until the next keyframe burst: starts true (no program declared
     * yet, so audio must not precede the PMT) and re-arms on a codec flip.
     * Guarded by [feedLock].
     */
    private var awaitingKeyframe = true

    /** The stale reap follows the MJPEG pump's persisted toggle, landed here by the server. */
    @Volatile private var staleReapEnabled = StreamDefaults.MJPEG_STALE_REAP_ENABLED_DEFAULT

    /** Stamp of the newest AU fanned out — the stale reap's reference. */
    @Volatile private var lastFeedMs = 0L

    fun setEnabled(enabled: Boolean) {
        this.enabled = enabled
    }

    fun setStaleReapEnabled(enabled: Boolean) {
        staleReapEnabled = enabled
    }

    /**
     * Codec-flip seam (the manager calls it beside `HlsManager.reset()`):
     * restart the muxer and hold packets until the new codec's first
     * keyframe reopens the stream with fresh PSI, so no AU of the old codec
     * is ever packetized under the new PMT declaration.
     */
    fun resetForCodecChange() {
        synchronized(feedLock) {
            muxer.reset()
            awaitingKeyframe = true
        }
    }

    override fun setAudioFormat(sampleRateHz: Int, channelCount: Int) {
        synchronized(feedLock) {
            audioFormat = TsAudioFormat(sampleRateHz, channelCount).takeIf { sampleRateHz > 0 && channelCount > 0 }
        }
    }

    fun isEnabled(): Boolean = enabled

    fun getClientCount(): Int = registry.count

    fun clientIds(): List<String> = registry.ids()

    fun clientAddresses(): Map<String, String> = registry.addresses()

    fun kickClient(clientId: String): Boolean = registry.kick(clientId)

    fun closeAll() = registry.closeAll()

    override fun feedVideo(nalUnits: List<EncodedNalUnit>) {
        if (nalUnits.isEmpty()) return
        synchronized(feedLock) {
            if (registry.count == 0) return
            val isKeyFrame = nalUnits.any { it.isKeyFrame }
            // Codec-flip / cold-start hold: nothing packetizes until a
            // keyframe burst declares the program (audio held with it below).
            if (awaitingKeyframe && !isKeyFrame) return
            val pts90k = videoClock.next()
            val chunk = muxer.videoAccessUnit(nalUnits.map { it.data }, pts90k, isKeyFrame)
            // A discarded keyframe cannot open the program for audio or dependent frames.
            awaitingKeyframe = chunk.size > QUEUE_MAX_BYTES
            if (!awaitingKeyframe) fanOut(chunk, video = true)
        }
    }

    override fun feedAudio(aacData: ByteArray) {
        if (aacData.isEmpty()) return
        synchronized(feedLock) {
            if (registry.count == 0) return
            if (awaitingKeyframe) return
            // The audio clock is built for one sample rate; a config change
            // (a NEEDS_RESTART-class setting) rebuilds it on the same epoch,
            // whose absolute elapsed math keeps the 90 kHz timeline unbroken.
            // The format itself is the hub's latch when one landed, else the
            // provider read — never a re-copied literal.
            val rate = audioFormat?.sampleRateHz
                ?: audioSampleRateHz().takeIf { it > 0 }
                ?: StreamDefaults.AUDIO_SAMPLE_RATE_HZ
            val clock = audioClock?.takeIf { audioClockRateHz == rate }
                ?: RtpTimestampClock(rate.toLong(), epoch).also {
                    audioClock = it
                    audioClockRateHz = rate
                }
            val pts90k = clock.next() * VIDEO_PTS_CLOCK_HZ / rate
            val channels = audioFormat?.channelCount ?: audioChannelCount().coerceAtLeast(StreamDefaults.AUDIO_CHANNELS_MIN)
            val chunk = muxer.audioFrame(aacData, pts90k, rate, channels)
            if (chunk.size <= QUEUE_MAX_BYTES) fanOut(chunk, video = false)
        }
    }

    /** Caller holds [feedLock]. Drop-oldest per client: live viewers resync at the next keyframe. */
    private fun fanOut(chunk: ByteArray, video: Boolean) {
        if (chunk.isEmpty()) return
        lastFeedMs = nowMs()
        val wrapped = TsChunk(chunk, video)
        for (client in registry.viewers) {
            client.enqueueLive(wrapped)
        }
    }

    /**
     * Opens one viewer's chunked TS body. [remoteAddress] is the caller's
     * address as the server reports it; empty where none is known.
     * [onTerminate] is the server's socket-close hook for this viewer: the
     * kick/stale-reap path invokes it so a viewer blocked in a socket write
     * (a reader that stopped draining) ends at once instead of whenever
     * its kernel buffer happens to drain — the read-side flag alone can
     * only fire on the writer loop's next read.
     */
    fun openStream(
        maxClients: Int = StreamDefaults.MAX_HTTP_CLIENTS,
        remoteAddress: String = "",
        onTerminate: () -> Unit = {},
    ): HttpResult {
        if (!enabled) {
            return HttpResult.streamingDisabled()
        }
        return registry.open(maxClients, "video/mp2t") { id, release ->
            TsClientStream(id, remoteAddress, onTerminate, release)
        }
    }

    private class TsChunk(val bytes: ByteArray, val video: Boolean)

    private inner class TsClientStream(
        clientId: String,
        remoteAddress: String,
        onTerminate: () -> Unit,
        onClose: () -> Unit,
    ) : HttpViewerStream(clientId, remoteAddress, onTerminate, onClose) {
        private val queue = ArrayBlockingQueue<TsChunk>(QUEUE_CHUNKS)

        // Bytes currently queued (the reader's in-hand chunk excluded); the
        // byte budget binds alongside the chunk count so a viewer parked on
        // keyframe-sized chunks cannot accumulate unboundedly. Guarded by
        // byteLock together with the drop-oldest loop; the reader's poll
        // decrement takes the same lock briefly.
        private val byteLock = Object()
        private var queuedBytes = 0
        private var current: ByteArray? = null
        private var currentOffset = 0
        private val openedAtMs = nowMs()

        /**
         * Live enqueue: when the queue is full the oldest chunk is dropped
         * (the reader resyncs at the next keyframe's PSI) rather than ever
         * blocking the hub's fan-out thread behind one slow viewer.
         */
        fun enqueueLive(chunk: TsChunk) {
            synchronized(byteLock) {
                while (queue.isNotEmpty() &&
                    (queue.size >= QUEUE_CHUNKS || queuedBytes + chunk.bytes.size > QUEUE_MAX_BYTES)
                ) {
                    queue.poll()?.let { queuedBytes -= it.bytes.size }
                }
                if (queue.offer(chunk)) queuedBytes += chunk.bytes.size
            }
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (abruptTerminate.get()) {
                throw IOException("TS stream terminated by server (kick/stale reap)")
            }
            if (closed.get()) return -1
            if (off < 0 || len < 0 || len > b.size - off) throw IndexOutOfBoundsException()
            if (len == 0) return 0

            var totalRead = 0
            while (totalRead < len) {
                if (!ensureCurrentChunk()) {
                    if (abruptTerminate.get()) {
                        throw IOException("TS stream terminated by server (kick/stale reap)")
                    }
                    return if (totalRead > 0) totalRead else -1
                }
                val chunk = current ?: continue
                val copyLength = minOf(chunk.size - currentOffset, len - totalRead)
                System.arraycopy(chunk, currentOffset, b, off + totalRead, copyLength)
                currentOffset += copyLength
                totalRead += copyLength
                if (currentOffset >= chunk.size) {
                    current = null
                    currentOffset = 0
                    // Never wait for another AU after delivering available data.
                    if (queue.isEmpty()) break
                }
            }
            return totalRead
        }

        private fun ensureCurrentChunk(): Boolean {
            val chunk = current
            if (chunk != null && currentOffset < chunk.size) return true

            while (!closed.get()) {
                val next = queue.poll(250, TimeUnit.MILLISECONDS)
                if (next != null) {
                    synchronized(byteLock) { queuedBytes -= next.bytes.size }
                    // Record on dequeue rather than enqueue so dropped chunks
                    // for a stalled viewer are never reported as sent, and so
                    // feedLock is not held across the monitor's locks. One
                    // video AU is one "frame"; audio bytes ride the throughput
                    // window only so fps stays the video AU rate. No measured
                    // drain duration exists here, so 0 keeps congestion clean.
                    if (next.video) {
                        networkQualityMonitor.recordFrameSent(clientId, next.bytes.size, 0)
                    } else {
                        networkQualityMonitor.recordBytesSent(clientId, next.bytes.size)
                    }
                    current = next.bytes
                    currentOffset = 0
                    return true
                }
                // Stale reap (the MJPEG pump's discipline, behind the same
                // persisted toggle): no new chunk within the timeout — the
                // encoder source is dead or stalled and this viewer would
                // otherwise park here forever, its disconnect unnoticeable
                // because no write is ever attempted. Floored at open time
                // so a viewer joining mid-stall gets a full timeout of grace.
                val reference = maxOf(lastFeedMs, openedAtMs)
                if (staleReapEnabled && nowMs() - reference > StreamDefaults.HTTP_STALE_CLIENT_TIMEOUT_MS) {
                    Log.w(
                        TAG,
                        "Reaping stale TS client $clientId: no new chunk within " +
                            "${StreamDefaults.HTTP_STALE_CLIENT_TIMEOUT_MS}ms",
                    )
                    terminateAbruptly()
                    return false
                }
            }
            return false
        }
    }

    companion object {
        private const val TAG = "TsStreamPump"

        /** Video PTS clock rate — the 90 kHz transport clock every TS timestamp derives from. */
        private const val VIDEO_PTS_CLOCK_HZ = 90_000L

        // Per-viewer chunk buffer: at the usual ~77 AU/s (30 fps video +
        // ~47 AAC/s) this is roughly three seconds of headroom before the
        // drop-oldest live policy engages.
        private const val QUEUE_CHUNKS = 256

        // The byte budget binds alongside the chunk count: keyframe-sized
        // chunks are far larger than audio ones, so chunks alone would let
        // a parked viewer accumulate several times more bytes.
        private const val QUEUE_MAX_BYTES = 4 * 1024 * 1024
    }
}
