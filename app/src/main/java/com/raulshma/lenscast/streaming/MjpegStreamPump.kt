package com.raulshma.lenscast.streaming

import android.util.Log
import com.raulshma.lenscast.core.NetworkQualityMonitor
import com.raulshma.lenscast.core.StreamDefaults
import java.io.IOException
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

    private val registry = HttpViewerRegistry<MjpegInputStream>("mjpeg", networkQualityMonitor)

    /**
     * The latest frame as one immutable holder — the jpeg bytes and the
     * version that orders them, swapped atomically by [updateFrame] (the old
     * `latestJpeg`/`latestFrameVersion` pair was two fields the writer had to
     * bump in step; a holder makes the pairing structural). Volatile: the
     * snapshot read in [latestFrame] and the wait-loop read in the client
     * streams never take the lock to look.
     */
    private class LatestFrame(val jpeg: ByteArray, val version: Long, val receivedNanos: Long)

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
    @Volatile private var staleReapEnabled = StreamDefaults.MJPEG_STALE_REAP_ENABLED_DEFAULT

    private val snapshotMaxAgeNanos = TimeUnit.SECONDS.toNanos(1)

    fun setStaleReapEnabled(enabled: Boolean) {
        staleReapEnabled = enabled
    }

    fun isStaleReapEnabled(): Boolean = staleReapEnabled

    private val staleTimeoutNanos =
        TimeUnit.MILLISECONDS.toNanos(StreamDefaults.HTTP_STALE_CLIENT_TIMEOUT_MS)

    fun setEnabled(enabled: Boolean) {
        this.enabled = enabled
    }

    fun isEnabled(): Boolean = enabled

    fun updateFrame(jpegData: ByteArray) {
        synchronized(frameLock) {
            latest = LatestFrame(jpegData, (latest?.version ?: 0L) + 1L, clockNanos())
            frameLock.notifyAll()
        }
    }

    // Encoding stops when the last MJPEG viewer leaves. Let the snapshot
    // responder take a live photo instead of replaying that viewer's last JPEG.
    fun latestFrame(): ByteArray? = latest?.takeIf {
        clockNanos() - it.receivedNanos < snapshotMaxAgeNanos
    }?.jpeg

    fun getClientCount(): Int = registry.count

    fun clientIds(): List<String> = registry.ids()

    fun clientAddresses(): Map<String, String> = registry.addresses()

    fun kickClient(clientId: String): Boolean = registry.kick(clientId)

    fun closeAll() = registry.closeAll()

    /**
     * [remoteAddress] is the caller's address as the server reports it;
     * empty where none is known. [onTerminate] is the server's
     * socket-close hook for this viewer (see [TsStreamPump.openStream]):
     * the kick/stale-reap path invokes it so a non-draining viewer ends
     * at once instead of whenever its kernel buffer drains.
     */
    fun openStream(
        maxClients: Int = StreamDefaults.MAX_HTTP_CLIENTS,
        remoteAddress: String = "",
        onTerminate: () -> Unit = {},
    ): HttpResult {
        if (!enabled) {
            return HttpResult.streamingDisabled()
        }
        return registry.open(maxClients, "multipart/x-mixed-replace; boundary=$boundary") { id, release ->
            MjpegInputStream(id, remoteAddress, onTerminate) {
                synchronized(frameLock) { frameLock.notifyAll() }
                release()
            }
        }
    }

    private inner class MjpegInputStream(
        clientId: String,
        remoteAddress: String,
        onTerminate: () -> Unit,
        onClose: () -> Unit,
    ) : HttpViewerStream(clientId, remoteAddress, onTerminate, onClose) {
        private var currentFrame: ByteArray? = null
        private var currentFrameVersion = -1L
        private var frameOffset = 0
        private var headerBytes = ByteArray(0)
        private var headerOffset = 0
        private var footerOffset = 0
        private var isFirstPart = true
        private val openedAtNanos = clockNanos()
        private var frameSendStartTime = 0L
        private var currentFrameTotalBytes = 0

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
                        val reference = maxOf(snapshot?.receivedNanos ?: openedAtNanos, openedAtNanos)
                        if (clockNanos() - reference > staleTimeoutNanos) {
                            Log.w(
                                TAG,
                                "Reaping stale MJPEG client $clientId: no new frame within " +
                                    "${StreamDefaults.HTTP_STALE_CLIENT_TIMEOUT_MS}ms",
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
