package com.raulshma.lenscast.streaming

import com.raulshma.lenscast.core.NetworkQualityMonitor
import com.raulshma.lenscast.core.StreamDefaults
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

class MjpegStreamPumpTest {

    @Test
    fun `first part header matches the wire format`() {
        val header = MjpegStreamPump.buildPartHeader("LensCastBoundary", true, 4823)
        assertEquals(
            "--LensCastBoundary\r\nContent-Type: image/jpeg\r\nContent-Length: 4823\r\n\r\n",
            String(header, Charsets.US_ASCII),
        )
    }

    @Test
    fun `subsequent part header carries the leading CRLF`() {
        val header = MjpegStreamPump.buildPartHeader("LensCastBoundary", false, 7)
        assertEquals(
            "\r\n--LensCastBoundary\r\nContent-Type: image/jpeg\r\nContent-Length: 7\r\n\r\n",
            String(header, Charsets.US_ASCII),
        )
    }

    @Test
    fun `chunk copy respects bounds`() {
        val source = byteArrayOf(1, 2, 3, 4)
        val target = ByteArray(4)
        assertEquals(2, MjpegStreamPump.copyChunk(source, 1, target, 0, 2))
        assertArrayEquals(byteArrayOf(2, 3, 0, 0), target)
        assertEquals(0, MjpegStreamPump.copyChunk(source, 9, target, 0, 2))
        assertEquals(0, MjpegStreamPump.copyChunk(source, 0, target, 0, 0))
        assertEquals(1, MjpegStreamPump.copyChunk(source, 3, target, 0, 99))
    }

    @Test
    fun `disabled pump refuses the stream`() {
        val pump = MjpegStreamPump(NetworkQualityMonitor(), "LensCastBoundary")
        pump.setEnabled(false)
        val result = pump.openStream()
        assertEquals(503, result.statusCode)
        assertEquals(0, pump.getClientCount())
    }

    @Test
    fun `opened stream carries the multipart mime type`() {
        val pump = MjpegStreamPump(NetworkQualityMonitor(), "LensCastBoundary")
        val result = pump.openStream()
        assertEquals(200, result.statusCode)
        assertEquals(
            "multipart/x-mixed-replace; boundary=LensCastBoundary",
            result.mimeType,
        )
        assertEquals(1, pump.getClientCount())
        (result.body as HttpResult.ResponseBody.Stream).stream.close()
        assertEquals(0, pump.getClientCount())
    }

    @Test
    fun `double close counts the client once - kick then server teardown`() {
        // The kick closes the stream, then the HTTP server's failed write
        // closes it again: the client count must take exactly one decrement
        // per connection, not go negative (the -2 viewers bug).
        val pump = MjpegStreamPump(NetworkQualityMonitor(), "LensCastBoundary")
        val result = pump.openStream()
        assertEquals(1, pump.getClientCount())
        val stream = (result.body as HttpResult.ResponseBody.Stream).stream
        stream.close()
        stream.close()
        stream.close()
        assertEquals(0, pump.getClientCount())
    }

    @Test
    fun `pump holds the latest frame for snapshots`() {
        val pump = MjpegStreamPump(NetworkQualityMonitor(), "LensCastBoundary")
        assertNull(pump.latestFrame())
        val frame = byteArrayOf(1, 2, 3)
        pump.updateFrame(frame)
        assertTrue(pump.latestFrame() === frame)
    }

    @Test
    fun `a stale snapshot falls back to live capture after the MJPEG encoder goes idle`() {
        val clock = AtomicLong(0)
        val pump = MjpegStreamPump(NetworkQualityMonitor(), "LensCastBoundary", clock::get)
        pump.updateFrame(byteArrayOf(1))
        clock.set(TimeUnit.SECONDS.toNanos(1))
        assertNull(pump.latestFrame())
        pump.updateFrame(byteArrayOf(2))
        assertArrayEquals(byteArrayOf(2), pump.latestFrame())
    }

    @Test
    fun `a viewer keeps the address it opened with beside its id`() {
        // Issue #41: the clients list spells each viewer's address by id.
        val pump = MjpegStreamPump(NetworkQualityMonitor(), "LensCastBoundary")
        val first = pump.openStream(remoteAddress = "192.0.2.10")
        val second = pump.openStream(remoteAddress = "198.51.100.25")

        assertEquals(listOf("mjpeg_1", "mjpeg_2"), pump.clientIds())
        assertEquals(mapOf("mjpeg_1" to "192.0.2.10", "mjpeg_2" to "198.51.100.25"), pump.clientAddresses())

        // A viewer that goes away takes its address with it.
        (first.body as HttpResult.ResponseBody.Stream).stream.close()
        assertEquals(mapOf("mjpeg_2" to "198.51.100.25"), pump.clientAddresses())
        (second.body as HttpResult.ResponseBody.Stream).stream.close()
        assertTrue(pump.clientAddresses().isEmpty())
    }

    @Test
    fun `a viewer opened with no known address has no entry`() {
        val pump = MjpegStreamPump(NetworkQualityMonitor(), "LensCastBoundary")
        pump.openStream()
        pump.openStream(remoteAddress = "")

        assertEquals(2, pump.clientIds().size)
        assertTrue(pump.clientAddresses().isEmpty())
    }

    @Test
    fun `kick fires the socket-close hook exactly once`() {
        // Same contract as the TS pump: the hook closes the viewer's
        // socket so a writer blocked in a socket write wakes at once,
        // and a throwing hook must not break the close bookkeeping.
        val pump = MjpegStreamPump(NetworkQualityMonitor(), "LensCastBoundary")
        var hookCalls = 0
        val result = pump.openStream(onTerminate = {
            hookCalls++
            throw RuntimeException("close blew up")
        })
        val stream = (result.body as HttpResult.ResponseBody.Stream).stream
        val clientId = pump.clientIds().single()
        assertTrue(pump.kickClient(clientId))
        assertEquals(1, hookCalls)
        assertEquals(0, pump.getClientCount())
        assertThrows(IOException::class.java) { stream.read(ByteArray(16), 0, 16) }
        assertEquals(1, hookCalls)
    }

    @Test
    fun `kick terminates abruptly - reads throw instead of a clean EOF`() {
        // Issue #38: a clean EOF freezes the browser's last frame with no
        // error event; the abrupt throw abandons the chunked body so the
        // client's event-driven retry reconnects.
        val pump = MjpegStreamPump(NetworkQualityMonitor(), "LensCastBoundary")
        val result = pump.openStream()
        val stream = (result.body as HttpResult.ResponseBody.Stream).stream
        val clientId = pump.clientIds().single()
        assertTrue(pump.kickClient(clientId))
        assertEquals(0, pump.getClientCount())
        assertThrows(IOException::class.java) { stream.read(ByteArray(16), 0, 16) }
    }

    @Test
    fun `close all ends every viewer and fires each socket-close hook once`() {
        // The server-stop teardown: a viewer parked on an empty frame slot
        // never attempts a write, so the socket release alone cannot end it
        // — with the stale reap off it would park forever.
        val pump = MjpegStreamPump(NetworkQualityMonitor(), "LensCastBoundary")
        val hookCalls = java.util.concurrent.atomic.AtomicInteger()
        val first = (pump.openStream(onTerminate = { hookCalls.incrementAndGet() })
            .body as HttpResult.ResponseBody.Stream).stream
        val second = (pump.openStream(onTerminate = { hookCalls.incrementAndGet() })
            .body as HttpResult.ResponseBody.Stream).stream
        pump.closeAll()
        assertEquals(0, pump.getClientCount())
        assertTrue(pump.clientIds().isEmpty())
        assertEquals(2, hookCalls.get())
        assertThrows(IOException::class.java) { first.read(ByteArray(16), 0, 16) }
        assertThrows(IOException::class.java) { second.read(ByteArray(16), 0, 16) }
        // The handler's own teardown close after the failed write is a no-op.
        first.close()
        second.close()
        assertEquals(0, pump.getClientCount())
        assertEquals(2, hookCalls.get())
    }

    @Test
    fun `stale client with no frames is reaped once the timeout passes`() {
        val now = AtomicLong(0)
        val pump = MjpegStreamPump(NetworkQualityMonitor(), "LensCastBoundary") { now.get() }
        val result = pump.openStream()
        val stream = (result.body as HttpResult.ResponseBody.Stream).stream
        assertEquals(1, pump.getClientCount())
        now.set(TimeUnit.MILLISECONDS.toNanos(StreamDefaults.HTTP_STALE_CLIENT_TIMEOUT_MS) + 1)
        assertThrows(IOException::class.java) { stream.read(ByteArray(16), 0, 16) }
        assertEquals(0, pump.getClientCount())
    }

    @Test
    fun `a fresh frame inside the timeout is delivered not reaped`() {
        val now = AtomicLong(0)
        val pump = MjpegStreamPump(NetworkQualityMonitor(), "LensCastBoundary") { now.get() }
        val result = pump.openStream()
        val stream = (result.body as HttpResult.ResponseBody.Stream).stream
        pump.updateFrame(byteArrayOf(1, 2, 3))
        now.set(TimeUnit.MILLISECONDS.toNanos(StreamDefaults.HTTP_STALE_CLIENT_TIMEOUT_MS) - 1)
        // A read larger than one frame parks waiting for the next version;
        // inside the timeout it must park, not reap. Close releases it with
        // the partial frame already delivered.
        val readResult = AtomicLong(-2)
        val reader = Thread {
            readResult.set(stream.read(ByteArray(1024), 0, 1024).toLong())
        }
        reader.start()
        Thread.sleep(300)
        assertTrue("reader parked for the next frame, not reaped", reader.isAlive)
        assertEquals(1, pump.getClientCount())
        stream.close()
        reader.join(2_000)
        assertEquals(false, reader.isAlive)
        assertTrue("the fresh frame was delivered", readResult.get() > 0)
    }

    @Test
    fun `reap disabled parks the stream until it is closed`() {
        val now = AtomicLong(0)
        val pump = MjpegStreamPump(NetworkQualityMonitor(), "LensCastBoundary") { now.get() }
        pump.setStaleReapEnabled(false)
        val result = pump.openStream()
        val stream = (result.body as HttpResult.ResponseBody.Stream).stream
        now.set(TimeUnit.MILLISECONDS.toNanos(StreamDefaults.HTTP_STALE_CLIENT_TIMEOUT_MS) + 1)
        val readResult = AtomicLong(-2)
        val reader = Thread {
            readResult.set(stream.read(ByteArray(16), 0, 16).toLong())
        }
        reader.start()
        Thread.sleep(300)
        assertTrue("reader still parked with the reap disabled", reader.isAlive)
        stream.close()
        reader.join(2_000)
        assertEquals(false, reader.isAlive)
        assertEquals(-1L, readResult.get())
        assertEquals(0, pump.getClientCount())
    }
}
