package com.raulshma.lenscast.streaming

import org.junit.Assert.assertEquals
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/**
 * Shared SSE test harness for [SseClientPumpTest] and [SseStatusStreamTest]:
 * both suites read exact frame bytes off never-ending session streams, so
 * the capped read lives here once instead of being copied per suite.
 */
internal object SseTestIo {

    /**
     * Reads exactly [count] bytes off the stream on a worker thread with a
     * wall-clock cap, so a framing regression fails the test instead of
     * hanging the suite on the blocking read.
     */
    fun readFully(stream: InputStream, count: Int, timeoutSeconds: Long = 5): String {
        val task = FutureTask {
            val out = ByteArrayOutputStream()
            while (out.size() < count) {
                val b = stream.read()
                if (b == -1) break
                out.write(b)
            }
            out.toByteArray()
        }
        Thread(task).apply { isDaemon = true }.start()
        val bytes = task.get(timeoutSeconds, TimeUnit.SECONDS)
        assertEquals("timed out after $timeoutSeconds s with ${bytes.size} of $count bytes", count, bytes.size)
        return String(bytes, Charsets.UTF_8)
    }
}
