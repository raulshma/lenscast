package com.raulshma.lenscast.streaming

import com.raulshma.lenscast.streaming.rtmp.RtmpOutput
import com.raulshma.lenscast.streaming.rtmp.RtmpPublisherHandle
import com.raulshma.lenscast.streaming.rtmp.RtmpStatus
import com.raulshma.lenscast.streaming.rtsp.EncodedNalUnit
import com.raulshma.lenscast.streaming.rtsp.RtspVideoCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The one push [LiveOutput] adapter over a real [RtmpOutput] with a fake
 * publisher handle: the enabled gate (a disabled start answers false and
 * leaves the status line `Idle`, never `Error`), the Started mapping, the
 * dark-stop no-op, the phase-driven roster count, and the flow mirrors —
 * including the enabled mirror landing after the disable-stop, as the
 * manager's adapter used to write it.
 */
class PushLiveOutputTest {

    private class FakeSource : EncodedSource {
        override val videoCodec: RtspVideoCodec = RtspVideoCodec.H264
        override val sps: ByteArray = byteArrayOf(0x67, 0x64, 0x00, 0x1F)
        override val pps: ByteArray = byteArrayOf(0x68.toByte(), 0xEB.toByte(), 0xEC.toByte())
        override val vps: ByteArray? = null
        override val audioSpecificConfig: ByteArray = byteArrayOf(0x12, 0x10)

        override fun requestKeyFrame() = Unit
    }

    private class FakePublisher(private val onStatus: (RtmpStatus) -> Unit) : RtmpPublisherHandle {
        var startCalls = 0
        var stopCalls = 0

        override fun start() {
            startCalls++
        }

        override fun stop() {
            stopCalls++
        }

        override fun feedVideo(nalUnits: List<EncodedNalUnit>) = Unit

        override fun feedAudio(aacData: ByteArray) = Unit

        override fun status(): RtmpStatus = RtmpStatus.Idle

        fun fire(status: RtmpStatus) = onStatus(status)
    }

    private class Harness {
        val publishers = mutableListOf<FakePublisher>()
        var settles = 0

        /** (active flip, enabled flow value observed at that flip) — pins the enabled-after-disable-stop ordering. */
        val flips = mutableListOf<Pair<Boolean, Boolean>>()

        lateinit var live: PushLiveOutput

        /** Assigned in [init] after construction; the active-flip hook reads the enabled mirror through it. */
        lateinit var outputRef: RtmpOutput

        val output = RtmpOutput(
            source = FakeSource(),
            onStatusChanged = {},
            onActiveChanged = { active -> flips += active to outputRef.enabledState.value },
            publisherFactory = { _, onStatus -> FakePublisher(onStatus).also { publishers += it } },
            settle = { settles++ },
        )

        init {
            outputRef = output
            live = PushLiveOutput(OutputId.RTMP, output.core)
        }

        fun armAndStart(): Boolean {
            live.setEnabled(true)
            output.setUrl("rtmp://example.com/live/key")
            return live.start()
        }
    }

    @Test
    fun `a disabled start answers false and leaves the status idle`() {
        val h = Harness()

        assertFalse(h.live.start())

        assertEquals(RtmpStatus.Idle, h.output.status())
        assertEquals(RtmpStatus.Idle, h.output.statusState.value)
        assertFalse(h.live.isActive())
        assertEquals(0, h.publishers.size)
        // The gate refuses before the deep start: no settle epilogue either.
        assertEquals(0, h.settles)
    }

    @Test
    fun `a started push maps to true and a repeat start stays a no-op true`() {
        val h = Harness()

        assertTrue(h.armAndStart())
        assertTrue(h.live.isActive())
        assertEquals(1, h.publishers.size)
        assertEquals(1, h.settles)

        // Already live: still true, and no second publisher is built.
        assertTrue(h.live.start())
        assertEquals(1, h.publishers.size)
    }

    @Test
    fun `stop is a no-op while dark and stops a live push once`() {
        val h = Harness()

        h.live.stop()
        assertEquals(0, h.settles)

        h.armAndStart()
        h.live.stop()
        assertFalse(h.live.isActive())
        assertEquals(RtmpStatus.Idle, h.output.status())
        assertEquals(1, h.publishers.single().stopCalls)
        val settlesAfterStop = h.settles

        h.live.stop()
        assertEquals(1, h.publishers.single().stopCalls)
        assertEquals(settlesAfterStop, h.settles)
    }

    @Test
    fun `the count follows the phase`() {
        val h = Harness()
        assertEquals(0, h.live.connectedCount())

        h.armAndStart()
        // Live but not yet connected (connecting): no roster count.
        assertEquals(0, h.live.connectedCount())

        h.publishers.single().fire(RtmpStatus.Connected)
        assertEquals(1, h.live.connectedCount())

        // Error while still active is reconnecting, not connected.
        h.publishers.single().fire(RtmpStatus.Error("lost"))
        assertEquals(0, h.live.connectedCount())

        h.live.stop()
        assertEquals(0, h.live.connectedCount())
    }

    @Test
    fun `flows move at the transition and enabled lands after the disable-stop`() {
        val h = Harness()

        // The adapter's active mirror is the deep module's own instance.
        assertSame(h.output.core.activeState, h.live.activeState)
        assertSame(h.output.core.statusState, h.output.statusState)
        assertSame(h.output.core.enabledState, h.output.enabledState)
        assertEquals(RtmpStatus.Idle, h.output.statusState.value)
        assertFalse(h.live.activeState.value)
        assertFalse(h.output.enabledState.value)

        h.armAndStart()
        assertTrue(h.live.activeState.value)
        assertTrue(h.output.enabledState.value)
        assertEquals(h.output.status(), h.output.statusState.value)

        h.publishers.single().fire(RtmpStatus.Connected)
        assertEquals(RtmpStatus.Connected, h.output.statusState.value)

        // Disable: the disable-stop flips active (and publishes Idle) while
        // the enabled mirror still reads true; the enabled bit lands after.
        h.live.setEnabled(false)
        assertEquals(listOf(true to true, false to true), h.flips)
        assertFalse(h.output.enabledState.value)
        assertFalse(h.live.activeState.value)
        assertEquals(RtmpStatus.Idle, h.output.statusState.value)
    }
}
