package com.raulshma.lenscast.streaming

import android.util.Log
import com.raulshma.lenscast.core.NetworkQualityMonitor
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/** One registry per pump. Only admissions serialize, never the media fan-out. */
internal class HttpViewerRegistry<T : HttpViewerStream>(
    private val prefix: String,
    private val monitor: NetworkQualityMonitor,
) {
    private val streams = ConcurrentHashMap<String, T>()
    private var sequence = 0

    val viewers: Collection<T> get() = streams.values
    val count: Int get() = streams.size

    fun ids(): List<String> = streams.keys().toList()

    fun addresses(): Map<String, String> =
        viewers.filter { it.remoteAddress.isNotEmpty() }.associate { it.clientId to it.remoteAddress }

    fun kick(id: String): Boolean {
        val stream = streams[id] ?: return false
        stream.terminateAbruptly()
        return true
    }

    fun closeAll() = viewers.toList().forEach { it.terminateAbruptly() }

    @Synchronized
    fun open(maxClients: Int, mimeType: String, create: (String, () -> Unit) -> T): HttpResult {
        if (count >= maxClients) return HttpResult.jsonError(503, "Too many viewers (max $maxClients)")
        val id = "${prefix}_${++sequence}"
        val stream = create(id) {
            streams.remove(id)
            monitor.unregisterClient(id)
        }
        monitor.registerClient(id)
        streams[id] = stream
        return HttpResult(
            statusCode = 200,
            mimeType = mimeType,
            body = HttpResult.ResponseBody.Stream(stream, contentLength = null),
            headers = HttpResult.NO_STORE_HEADERS + mapOf("X-Accel-Buffering" to "no", "X-Client-Id" to id),
        )
    }
}

internal abstract class HttpViewerStream(
    val clientId: String,
    val remoteAddress: String,
    private val onTerminate: () -> Unit,
    private val onClose: () -> Unit,
) : InputStream() {
    protected val closed = AtomicBoolean(false)
    protected val abruptTerminate = AtomicBoolean(false)

    // Flag reads before interrupting a blocked write. NanoHTTPD also closes
    // the body during teardown, so both hooks must be idempotent.
    fun terminateAbruptly() {
        if (abruptTerminate.compareAndSet(false, true)) {
            try {
                onTerminate()
            } catch (e: Exception) {
                Log.w("HttpViewerStream", "Socket-close hook failed for $clientId", e)
            }
        }
        close()
    }

    final override fun close() {
        if (closed.compareAndSet(false, true)) onClose()
    }

    final override fun read(): Int {
        val buf = ByteArray(1)
        return if (read(buf, 0, 1) <= 0) -1 else buf[0].toInt() and 0xFF
    }

    abstract override fun read(b: ByteArray, off: Int, len: Int): Int
}
