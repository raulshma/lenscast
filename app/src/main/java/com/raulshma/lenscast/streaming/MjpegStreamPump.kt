package com.raulshma.lenscast.streaming

import android.util.Log
import com.raulshma.lenscast.core.NetworkQualityMonitor
import com.raulshma.lenscast.core.StreamDefaults
import com.raulshma.lenscast.streaming.HttpResult.ResponseBody.Stream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.TimeUnit

/**
 * The MJPEG stream pump: frame state, client bookkeeping, the enabled
 * flag, and the per-client multipart stream. Answers [openStream] as an
 * [HttpResult] — null-body disabled case included — so the
 * [StreamingServer] module only translates the value onto a response.
 */
class MjpegStreamPump(
    private val networkQualityMonitor: NetworkQualityMonitor,
    private val boundary: String,
    private val clockNanos: () -> Long = { System.nanoTime() },
) {

    private val clientCount = AtomicInteger(0)
    private val clientCounter = AtomicInteger(0)
    private val liveStreams = java.util.concurrent.ConcurrentHashMap<String, MjpegInputStream>()

    /**
     * The latest frame as one immutable holder — the jpeg bytes and the
     * version that orders them, swapped atomically by [updateFrame] (the old
     * `latestJpeg`/`latestFrameVersion` pair was two fields the writer had to
     * bump in step; a holder makes the pairing structural). Volatile: the
     * snapshot read in [latestFrame] and the wait-loop read in the client
     * streams never take the lock to look.
     */
    private class LatestFrame(val jpeg: ByteArray, val version: Long)

    private val frameLock = Object()
    @Volatile private var latest: LatestFrame? = null
    @Volatile private var enabled = true

    /**
     * Stale-client reap (issue #38): when this long passes with no new frame
     * version, parked viewer streams are terminated instead of waiting
     * forever on a dead frame source. Toggled by the persisted
     * `mjpegStaleReapEnabled` setting through the manager; disabling it
     * restores the wait-forever behavior for viewers that prefer to sit
     * through a long camera stall.
     */
    @Volatile private var staleReapEnabled = true

    /** Monotonic stamp of the newest frame's arrival — the reap's reference. */
    @Volatile private var lastFrameNanos = 0L

    fun setStaleReapEnabled(enabled: Boolean) {
        staleReapEnabled = enabled
    }

    fun isStaleReapEnabled(): Boolean = staleReapEnabled

    private val staleTimeoutNanos =
        TimeUnit.MILLISECONDS.toNanos(StreamDefaults.MJPEG_STALE_CLIENT_TIMEOUT_MS)

    fun setEnabled(enabled: Boolean) {
        this.enabled = enabled
    }

    fun isEnabled(): Boolean = enabled

    fun updateFrame(jpegData: ByteArray) {
        lastFrameNanos = clockNanos()
        synchronized(frameLock) {
            latest = LatestFrame(jpegData, (latest?.version ?: 0L) + 1L)
            frameLock.notifyAll()
        }
    }

    fun latestFrame(): ByteArray? = latest?.jpeg

    fun getClientCount(): Int = clientCount.get()

    /** Best-effort kick for the Web API: closing happens when the socket's stream closes. */
    fun clientIds(): List<String> = liveStreams.keys().toList()

    /**
     * Each live viewer's address, by client id — the Web API's clients list
     * (issue #41). A viewer opened without a known address has no entry.
     */
    fun clientAddresses(): Map<String, String> =
        liveStreams.values.filter { it.remoteAddress.isNotEmpty() }.associate { it.clientId to it.remoteAddress }

    /**
     * True kick: terminates the stream abruptly (see
     * [MjpegInputStream.terminateAbruptly]) so the client treats the drop as
     * a failed load and its retry ladder reconnects, instead of a clean
     * chunked EOF that browsers paint over with the last frame forever
     * (issue #38).
     */
    fun kickClient(clientId: String): Boolean {
        val stream = liveStreams[clientId] ?: return false
        stream.terminateAbruptly()
        return true
    }

    /** [remoteAddress] is the caller's address as the server reports it; empty where none is known. */
    fun openStream(
        maxClients: Int = StreamDefaults.MAX_HTTP_CLIENTS,
        remoteAddress: String = "",
    ): HttpResult {
        if (!enabled) {
            return HttpResult.streamingDisabled()
        }
        if (clientCount.get() >= maxClients) {
            Log.w(TAG, "Rejecting MJPEG client: at cap ($maxClients)")
            return HttpResult.jsonError(503, "Too many viewers (max $maxClients)")
        }

        val clientNum = clientCount.incrementAndGet()
        val clientId = "mjpeg_${clientCounter.incrementAndGet()}"
        Log.d(TAG, "Client connected: $clientId. Total: $clientNum")

        networkQualityMonitor.registerClient(clientId)

        val stream = MjpegInputStream(clientId, remoteAddress)
        liveStreams[clientId] = stream
        return HttpResult(
            statusCode = 200,
            mimeType = "multipart/x-mixed-replace; boundary=$boundary",
            body = Stream(stream, contentLength = null),
            headers = HttpResult.NO_STORE_HEADERS + mapOf(
                "X-Accel-Buffering" to "no",
                "X-Client-Id" to clientId,
            ),
        )
    }

        private inner class MjpegInputStream(val clientId: String, val remoteAddress: String) : InputStream() {
            private var currentFrame: ByteArray? = null
            private var currentFrameVersion = -1L
            private var frameOffset = 0
            private var headerBytes = ByteArray(0)
            private var headerOffset = 0
            private var footerOffset = 0
            private var isFirstPart = true
            // Atomic, not @Volatile: close() runs more than once per stream —
            // the kick closes it, then NanoHTTPD closes it again when the
            // write fails — and the count bookkeeping below must fire once.
            private val closed = AtomicBoolean(false)
            // Set only by the kick / stale reap — never by the server's own
            // teardown close. While set, reads throw instead of returning
            // -1: NanoHTTPD then abandons the chunked body without its
            // terminating chunk, and browsers surface that as an <img> error
            // event (the dashboard's event-driven retry reconnects) instead
            // of a clean EOF that freezes the last frame on screen (#38).
            private val abruptTerminate = AtomicBoolean(false)
            private val openedAtNanos = clockNanos()
            private var frameSendStartTime = 0L
            private var currentFrameTotalBytes = 0

            /**
             * Kick/stale-reap termination: flag first (reads throw from here
             * on), then the ordinary idempotent close (counting, monitor
             * unregister, waiters woken). Safe from any thread, any times.
             */
            fun terminateAbruptly() {
                abruptTerminate.set(true)
                close()
            }

        override fun read(): Int {
            val buf = ByteArray(1)
            val n = read(buf, 0, 1)
            return if (n <= 0) -1 else buf[0].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (abruptTerminate.get()) {
                throw IOException("MJPEG stream terminated by server (kick/stale reap)")
            }
            if (closed.get()) return -1
            if (off < 0 || len < 0 || len > b.size - off) throw IndexOutOfBoundsException()
            if (len == 0) return 0

            var totalRead = 0
            while (totalRead < len) {
                if (!ensureCurrentPart()) {
                    if (abruptTerminate.get()) {
                        throw IOException("MJPEG stream terminated by server (kick/stale reap)")
                    }
                    return if (totalRead > 0) totalRead else -1
                }

                val writtenHeader = copyChunk(
                    source = headerBytes,
                    sourceOffset = headerOffset,
                    target = b,
                    targetOffset = off + totalRead,
                    maxLength = len - totalRead,
                )
                headerOffset += writtenHeader
                totalRead += writtenHeader
                if (totalRead == len) break

                val frame = currentFrame ?: continue
                val writtenFrame = copyChunk(
                    source = frame,
                    sourceOffset = frameOffset,
                    target = b,
                    targetOffset = off + totalRead,
                    maxLength = len - totalRead,
                )
                frameOffset += writtenFrame
                totalRead += writtenFrame
                if (totalRead == len) break

                val writtenFooter = copyChunk(
                    source = MJPEG_FOOTER,
                    sourceOffset = footerOffset,
                    target = b,
                    targetOffset = off + totalRead,
                    maxLength = len - totalRead,
                )
                footerOffset += writtenFooter
                totalRead += writtenFooter

                if (headerOffset >= headerBytes.size &&
                    frameOffset >= currentFrame!!.size &&
                    footerOffset >= MJPEG_FOOTER.size
                ) {
                    val sendDuration = System.currentTimeMillis() - frameSendStartTime
                    networkQualityMonitor.recordFrameSent(
                        clientId = clientId,
                        frameSizeBytes = currentFrameTotalBytes,
                        sendDurationMs = sendDuration,
                    )
                    currentFrame = null
                }
            }

            return totalRead
        }

        private fun ensureCurrentPart(): Boolean {
            if (closed.get()) return false
            val frame = currentFrame
            if (frame != null && (
                headerOffset < headerBytes.size ||
                    frameOffset < frame.size ||
                    footerOffset < MJPEG_FOOTER.size
                )
            ) {
                return true
            }

            synchronized(frameLock) {
                while (!closed.get()) {
                    val snapshot = latest
                    if (snapshot != null && snapshot.version != currentFrameVersion) {
                        currentFrame = snapshot.jpeg
                        currentFrameVersion = snapshot.version
                        frameOffset = 0
                        footerOffset = 0
                        headerOffset = 0
                        headerBytes = buildPartHeader(boundary, isFirstPart, snapshot.jpeg.size)
                        isFirstPart = false
                        currentFrameTotalBytes = snapshot.jpeg.size + headerBytes.size + MJPEG_FOOTER.size
                        frameSendStartTime = System.currentTimeMillis()
                        return true
                    }
                    // Stale reap (issue #38): no new frame version within the
                    // timeout — the source is dead or stalled and this viewer
                    // would otherwise park here forever, its disconnect
                    // unnoticeable because no write is ever attempted. The
                    // reference is the newest frame's arrival, floored at
                    // this stream's open time so a viewer joining mid-stall
                    // gets a full timeout of grace instead of an instant reap.
                    if (staleReapEnabled) {
                        val reference = maxOf(lastFrameNanos, openedAtNanos)
                        if (clockNanos() - reference > staleTimeoutNanos) {
                            Log.w(
                                TAG,
                                "Reaping stale MJPEG client $clientId: no new frame within " +
                                    "${StreamDefaults.MJPEG_STALE_CLIENT_TIMEOUT_MS}ms",
                            )
                            terminateAbruptly()
                            return false
                        }
                    }
                    frameLock.wait(250)
                }
            }

            return false
        }

        override fun close() {
            // Idempotent: the kick closes the stream, then the server's failed
            // write closes it again — the guard keeps the client count and the
            // monitor unregister to exactly one decrement per connection.
            if (!closed.compareAndSet(false, true)) return
            synchronized(frameLock) { frameLock.notifyAll() }
            liveStreams.remove(clientId)
            networkQualityMonitor.unregisterClient(clientId)
            val num = clientCount.decrementAndGet().coerceAtLeast(0)
            Log.d(TAG, "Client disconnected: $clientId. Total: $num")
        }
    }

    companion object {
        private const val TAG = "MjpegStreamPump"
        private val MJPEG_FOOTER = "\r\n".toByteArray()

        /**
         * One multipart part header: first-part vs subsequent prefix, the
         * decimal frame size, and the blank-line suffix.
         */
        internal fun buildPartHeader(
            boundary: String,
            isFirstPart: Boolean,
            frameSize: Int,
        ): ByteArray {
            val prefix = if (isFirstPart) {
                "--$boundary\r\nContent-Type: image/jpeg\r\nContent-Length: "
            } else {
                "\r\n--$boundary\r\nContent-Type: image/jpeg\r\nContent-Length: "
            }
            return (prefix + frameSize.toString() + "\r\n\r\n").toByteArray()
        }

        internal fun copyChunk(
            source: ByteArray,
            sourceOffset: Int,
            target: ByteArray,
            targetOffset: Int,
            maxLength: Int,
        ): Int {
            if (sourceOffset >= source.size || maxLength <= 0) return 0
            val copyLength = minOf(source.size - sourceOffset, maxLength)
            System.arraycopy(source, sourceOffset, target, targetOffset, copyLength)
            return copyLength
        }
    }
}
