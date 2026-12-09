package com.raulshma.lenscast.streaming

import android.content.Intent
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The process-level mirror of the runtime host's typed promotion.
 *
 * [RuntimeForegroundStanding] exists because the recording path cannot hold a
 * reference to an OS-instantiated service: the app-scoped backend has to know
 * whether a while-in-use CAMERA grant is already live before it decides whether
 * a recording may promote a service of its own. These pins drive the REAL
 * [StreamingService] through its real intent surface and read the holder, so a
 * promotion path that lands without recording — or a teardown that leaves a
 * stale grant published — fails here.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RuntimeForegroundStandingTest {

    @Before
    fun setUp() {
        // The holder is process state, not instance state: a previous test's
        // service left it wherever it ended.
        RuntimeForegroundStanding.record(ForegroundStanding.None)
    }

    @After
    fun tearDown() {
        RuntimeForegroundStanding.record(ForegroundStanding.None)
    }

    @Test
    fun `nothing holds camera standing before the host ever promotes`() {
        assertEquals(ForegroundStanding.None, RuntimeForegroundStanding.standing.value)
        assertFalse(RuntimeForegroundStanding.holdsCameraTypedForeground)
    }

    @Test
    fun `a streaming promotion publishes camera standing`() {
        val service = Robolectric.buildService(StreamingService::class.java).create().get()

        service.onStartCommand(
            Intent(service, StreamingService::class.java).apply {
                action = StreamingService.ACTION_START
                putExtra(StreamingService.EXTRA_URL, "http://192.168.1.10:8080/stream")
            },
            0,
            1,
        )

        assertEquals(ForegroundMode.Streaming, RuntimeForegroundStanding.standing.value.mode)
        assertTrue(RuntimeForegroundStanding.holdsCameraTypedForeground)
    }

    @Test
    fun `a surveillance promotion publishes camera standing`() {
        val service = Robolectric.buildService(StreamingService::class.java).create().get()

        service.onStartCommand(
            Intent(service, StreamingService::class.java).apply {
                action = StreamingService.ACTION_SURVEILLANCE
            },
            0,
            1,
        )

        assertEquals(ForegroundMode.Surveillance, RuntimeForegroundStanding.standing.value.mode)
        assertTrue(RuntimeForegroundStanding.holdsCameraTypedForeground)
    }

    @Test
    fun `a server-only promotion holds no camera standing`() {
        val service = Robolectric.buildService(StreamingService::class.java).create().get()

        service.onStartCommand(
            Intent(service, StreamingService::class.java).apply {
                action = StreamingService.ACTION_SERVER
            },
            0,
            1,
        )

        // CONNECTED_DEVICE carries no while-in-use grant: the server-only mode
        // is the one promotion a recording must NOT be routed through.
        assertEquals(ForegroundMode.ServerOnly, RuntimeForegroundStanding.standing.value.mode)
        assertFalse(RuntimeForegroundStanding.holdsCameraTypedForeground)
    }

    @Test
    fun `service death retires the published standing`() {
        val service = Robolectric.buildService(StreamingService::class.java).create().get()
        service.onStartCommand(
            Intent(service, StreamingService::class.java).apply {
                action = StreamingService.ACTION_SURVEILLANCE
            },
            0,
            1,
        )
        assertTrue(RuntimeForegroundStanding.holdsCameraTypedForeground)

        service.onDestroy()

        // A stale grant would send the next recording down a path whose
        // promotion no longer exists — and lose the clip.
        assertEquals(ForegroundStanding.None, RuntimeForegroundStanding.standing.value)
        assertFalse(RuntimeForegroundStanding.holdsCameraTypedForeground)
    }

    @Test
    fun `the standing mirrors the platform grant, not the request`() {
        // The MICROPHONE type is gated on RECORD_AUDIO at the startForeground
        // call, so a stale `includeAudio` must never publish audio standing —
        // the recording path would then open the mic with no grant and throw.
        val service = Robolectric.buildService(StreamingService::class.java).create().get()

        service.onStartCommand(
            Intent(service, StreamingService::class.java).apply {
                action = StreamingService.ACTION_START
                putExtra(StreamingService.EXTRA_URL, "http://192.168.1.10:8080/stream")
            },
            0,
            1,
        )

        assertEquals(
            com.raulshma.lenscast.core.MicAccess.isGranted(service),
            RuntimeForegroundStanding.standing.value.includeAudio,
        )
    }
}
