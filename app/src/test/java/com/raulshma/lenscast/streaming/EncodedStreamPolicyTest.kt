package com.raulshma.lenscast.streaming

import com.raulshma.lenscast.streaming.EncodedStreamPolicy.SubState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EncodedStreamPolicyTest {

    @Test
    fun `sub readiness reports the first missing prerequisite and rejects unknown wire text`() {
        assertEquals(SubState.DISABLED, EncodedStreamPolicy.subState(false, true, true, true))
        assertEquals(SubState.IDLE, EncodedStreamPolicy.subState(true, false, true, true))
        assertEquals(SubState.UNAVAILABLE, EncodedStreamPolicy.subState(true, true, false, true))
        assertEquals(SubState.WAITING, EncodedStreamPolicy.subState(true, true, true, false))
        assertEquals(SubState.READY, EncodedStreamPolicy.subState(true, true, true, true))
        SubState.entries.forEach { assertEquals(it, SubState.fromWire(it.wireName)) }
        assertNull(SubState.fromWire(null))
        assertNull(SubState.fromWire("rtsp://private/"))
    }

    // ── shouldRun: the encode pipeline's start/stop verdict over sink activity ──

    @Test
    fun `an active rtsp output alone runs the pipeline`() {
        assertTrue(
            EncodedStreamPolicy.shouldRun(
                EncodedStreamPolicy.Inputs(
                    webActive = false,
                    rtspActive = true,
                    hlsRequested = false,
                    wsVideoClients = 0,
                    rtmpActive = false,
                )
            )
        )
    }

    @Test
    fun `a requested hls ring alone runs the pipeline`() {
        assertTrue(
            EncodedStreamPolicy.shouldRun(
                EncodedStreamPolicy.Inputs(
                    webActive = false,
                    rtspActive = false,
                    hlsRequested = true,
                    wsVideoClients = 0,
                    rtmpActive = false,
                )
            )
        )
    }

    @Test
    fun `a muxed ts viewer alone runs the pipeline`() {
        assertTrue(
            EncodedStreamPolicy.shouldRun(
                EncodedStreamPolicy.Inputs(
                    webActive = true,
                    rtspActive = false,
                    hlsRequested = false,
                    wsVideoClients = 0,
                    rtmpActive = false,
                    tsStreamClients = 1,
                )
            )
        )
    }

    @Test
    fun `a muxed ts viewer without an active web output does not run it`() {
        // A stopped web output starves the TS lane like the WS lane: a still
        // connected viewer must not keep the encoders (and the mic) running
        // under a "web streaming off" the user asked for.
        assertFalse(
            EncodedStreamPolicy.shouldRun(
                EncodedStreamPolicy.Inputs(
                    webActive = false,
                    rtspActive = false,
                    hlsRequested = false,
                    wsVideoClients = 0,
                    rtmpActive = false,
                    tsStreamClients = 2,
                )
            )
        )
    }

    @Test
    fun `ws video clients on an active web output run the pipeline`() {
        assertTrue(
            EncodedStreamPolicy.shouldRun(
                EncodedStreamPolicy.Inputs(
                    webActive = true,
                    rtspActive = false,
                    hlsRequested = false,
                    wsVideoClients = 1,
                    rtmpActive = false,
                )
            )
        )
    }

    @Test
    fun `ws video clients without an active web output do not run it`() {
        assertFalse(
            EncodedStreamPolicy.shouldRun(
                EncodedStreamPolicy.Inputs(
                    webActive = false,
                    rtspActive = false,
                    hlsRequested = false,
                    wsVideoClients = 3,
                    rtmpActive = false,
                )
            )
        )
    }

    @Test
    fun `an active web output with zero ws video clients does not run it on that account`() {
        assertFalse(
            EncodedStreamPolicy.shouldRun(
                EncodedStreamPolicy.Inputs(
                    webActive = true,
                    rtspActive = false,
                    hlsRequested = false,
                    wsVideoClients = 0,
                    rtmpActive = false,
                )
            )
        )
    }

    @Test
    fun `no sink activity means the pipeline stays stopped`() {
        assertFalse(
            EncodedStreamPolicy.shouldRun(
                EncodedStreamPolicy.Inputs(
                    webActive = false,
                    rtspActive = false,
                    hlsRequested = false,
                    wsVideoClients = 0,
                    rtmpActive = false,
                )
            )
        )
    }

    @Test
    fun `armed pre-recording alone runs the pipeline`() {
        assertTrue(
            EncodedStreamPolicy.shouldRun(
                EncodedStreamPolicy.Inputs(
                    webActive = false,
                    rtspActive = false,
                    hlsRequested = false,
                    wsVideoClients = 0,
                    rtmpActive = false,
                    preRecordingArmed = true,
                )
            )
        )
    }

    // ── shouldAttachAudio: the hub's AAC (re)attach ladder ──

    @Test
    fun `audio attaches when the capture runs and no healthy encoder exists`() {
        assertTrue(
            EncodedStreamPolicy.shouldAttachAudio(
                aacRunning = false,
                captureRunning = true,
                formatMatches = false,
            )
        )
    }

    @Test
    fun `a healthy format-matched encoder stays attached`() {
        assertFalse(
            EncodedStreamPolicy.shouldAttachAudio(
                aacRunning = true,
                captureRunning = true,
                formatMatches = true,
            )
        )
    }

    @Test
    fun `a running encoder with drifted audio config reattaches`() {
        assertTrue(
            EncodedStreamPolicy.shouldAttachAudio(
                aacRunning = true,
                captureRunning = true,
                formatMatches = false,
            )
        )
    }

    @Test
    fun `a stopped capture never attaches`() {
        assertFalse(
            EncodedStreamPolicy.shouldAttachAudio(
                aacRunning = false,
                captureRunning = false,
                formatMatches = false,
            )
        )
    }

    // ── needsEncoderBuild: the reconfigure-wedge verdict ──

    @Test
    fun `a healthy running pipeline needs no rebuild`() {
        assertFalse(EncodedStreamPolicy.needsEncoderBuild(running = true, encoderLive = true))
    }

    @Test
    fun `a stopped pipeline always builds`() {
        assertTrue(EncodedStreamPolicy.needsEncoderBuild(running = false, encoderLive = true))
        assertTrue(EncodedStreamPolicy.needsEncoderBuild(running = false, encoderLive = false))
    }

    @Test
    fun `a running pipeline without a live encoder rebuilds - the reconfigure wedge`() {
        // The wedge this pins: a permanent reconfigure failure used to leave
        // running=true with the STOPPED encoder in the slot, so a bare
        // `!running` guard never rebuilt and every encoded sink stayed black
        // while the hub answered live.
        assertTrue(EncodedStreamPolicy.needsEncoderBuild(running = true, encoderLive = false))
    }
}
