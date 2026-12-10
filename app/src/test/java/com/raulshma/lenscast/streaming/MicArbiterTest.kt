package com.raulshma.lenscast.streaming

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The mic application protocol the arbiter now owns: before/after snapshots
 * around a flag mutation, the direction-dependent refresh/hub ordering, the
 * WHIP re-arm on verdict flips only, the recording claim stopping a
 * detection-only capture, and the eco-idle drop — all against a fake shared
 * capture recording every ordered effect.
 */
class MicArbiterTest {

    private class FakeCapture : SharedMicCapture {
        val events = mutableListOf<String>()
        var running = false
        var startResult = true

        override fun start(): Boolean {
            events += "capture.start"
            running = true
            return startResult
        }

        override fun stop() {
            events += "capture.stop"
            running = false
        }

        override fun isRunning(): Boolean = running
    }

    private class Harness {
        val capture = FakeCapture()
        var webActive = false
        var webEnabled = true
        var ecoActive = false
        var soundDetectionEnabled = false
        var preRollBaseWanted = false
        var sharedProvider = false
        var rtspProvider = false
        var rtmpProvider = false
        var whipProvider = false
        var whipRearms = 0
        var config = AudioStreamingManager.Config(bitrateKbps = 128, channelCount = 1, echoCancellation = true)

        val arbiter = MicArbiter(
            capture = capture,
            audioConfig = { config },
            buildAudioUrl = { "bs://audio" },
            hubRefresh = { capture.events += "hub.refresh" },
            whipRearm = {
                whipRearms++
                capture.events += "whip.rearm"
            },
            webStreamingActive = { webActive },
            webStreamingEnabled = { webEnabled },
            ecoIdleActive = { ecoActive },
            soundDetectionEnabled = { soundDetectionEnabled },
            preRollBaseWanted = { preRollBaseWanted },
            sharedMicCapturing = { sharedProvider },
            rtspAudioActive = { rtspProvider },
            rtmpAudioActive = { rtmpProvider },
            whipAudioActive = { whipProvider },
        )
    }

    // ── refresh verdicts → flows ──

    @Test
    fun `web audio wanted starts the capture and publishes the audio flow`() {
        val h = Harness()
        h.webActive = true

        h.arbiter.refresh()

        assertEquals(listOf("capture.stop", "capture.start"), h.capture.events)
        assertTrue(h.capture.running)
        assertTrue(h.arbiter.isAudioStreaming.value)
        assertEquals("bs://audio", h.arbiter.audioStreamUrl.value)
        assertFalse(h.arbiter.isDetectionMicActive.value)
    }

    @Test
    fun `detection-only hold starts the capture with no audio url but the detection flow up`() {
        val h = Harness()
        h.soundDetectionEnabled = true

        h.arbiter.refresh()

        assertTrue(h.capture.running)
        assertFalse(h.arbiter.isAudioStreaming.value)
        assertEquals("", h.arbiter.audioStreamUrl.value)
        assertTrue(h.arbiter.isDetectionMicActive.value)
    }

    @Test
    fun `nothing wanted stops the capture and clears every flow`() {
        val h = Harness()
        h.webActive = true
        h.arbiter.refresh()

        h.webActive = false
        h.arbiter.refresh()

        assertFalse(h.capture.running)
        assertFalse(h.arbiter.isAudioStreaming.value)
        assertEquals("", h.arbiter.audioStreamUrl.value)
        assertFalse(h.arbiter.isDetectionMicActive.value)
    }

    @Test
    fun `a refused capture start publishes no streaming or detection flow`() {
        val h = Harness()
        h.webActive = true
        h.soundDetectionEnabled = true
        h.capture.startResult = false

        h.arbiter.refresh()

        assertFalse(h.arbiter.isAudioStreaming.value)
        assertEquals("", h.arbiter.audioStreamUrl.value)
        assertFalse(h.arbiter.isDetectionMicActive.value)
    }

    // ── update: rise/fall ordering ──

    @Test
    fun `detection rise refreshes the capture before the hub`() {
        val h = Harness()

        h.arbiter.update { h.soundDetectionEnabled = true }

        assertEquals(listOf("capture.stop", "capture.start", "hub.refresh"), h.capture.events)
        assertTrue(h.arbiter.isDetectionMicActive.value)
    }

    @Test
    fun `detection fall refreshes the hub before the capture stops`() {
        val h = Harness()
        h.soundDetectionEnabled = true
        h.arbiter.refresh()
        h.capture.events.clear()

        h.arbiter.update { h.soundDetectionEnabled = false }

        assertEquals(listOf("hub.refresh", "capture.stop"), h.capture.events)
        assertFalse(h.capture.running)
        assertFalse(h.arbiter.isDetectionMicActive.value)
    }

    @Test
    fun `no detection flip settles only the hub and leaves the capture alone`() {
        val h = Harness()
        h.soundDetectionEnabled = true
        h.arbiter.refresh()
        h.capture.events.clear()

        // A mutate that does not move the detection verdict (the threshold-only
        // sound write): no capture restart, just the hub settle.
        h.arbiter.update { }

        assertEquals(listOf("hub.refresh"), h.capture.events)
        assertTrue(h.capture.running)
    }

    @Test
    fun `no flip with a stale stopped capture still refreshes it up`() {
        // The permission-grant pickup shape: the toggle was already true, so
        // nothing flips — but the capture a refused start left stopped must
        // come up (the inline sites' unconditional refresh covered this).
        val h = Harness()
        h.webActive = true
        assertFalse(h.capture.running)

        h.arbiter.update { h.arbiter.streamAudioEnabled = true }

        // The healed capture now serves web audio, so the WHIP verdict flips
        // to blocked and re-arms last.
        assertEquals(
            listOf("capture.stop", "capture.start", "hub.refresh", "whip.rearm"),
            h.capture.events,
        )
        assertTrue(h.capture.running)
        assertTrue(h.arbiter.isAudioStreaming.value)
    }

    @Test
    fun `same-value write restarts a wedged-but-running capture only when forced`() {
        // The unconditional-refresh sites' shape (stream-audio toggle,
        // sound detection): the verdicts do not move and the capture already
        // runs and is wanted, so the unforced protocol settles the hub
        // only — but the forced one stop+starts the capture, reviving a
        // wedged-but-running recorder (and picking the mic up on a
        // permission grant landing on an already-true toggle).
        val h = Harness()
        h.webActive = true
        h.arbiter.refresh()
        h.capture.events.clear()

        h.arbiter.update { h.arbiter.streamAudioEnabled = true }
        assertEquals(listOf("hub.refresh"), h.capture.events)
        assertTrue(h.capture.running)

        h.capture.events.clear()
        h.arbiter.update(forceRefresh = true) { h.arbiter.streamAudioEnabled = true }
        assertEquals(listOf("capture.stop", "capture.start", "hub.refresh"), h.capture.events)
        assertTrue(h.capture.running)
        assertTrue(h.arbiter.isAudioStreaming.value)
    }

    @Test
    fun `update returns the mutate result`() {
        val h = Harness()

        assertEquals(42, h.arbiter.update { 42 })
    }

    @Test
    fun `audio config change with no verdict flip still refreshes the capture first`() {
        val h = Harness()
        h.webActive = true
        h.arbiter.refresh()
        h.capture.events.clear()

        h.arbiter.update {
            h.config = AudioStreamingManager.Config(bitrateKbps = 96, channelCount = 1, echoCancellation = true)
        }

        assertEquals(listOf("capture.stop", "capture.start", "hub.refresh"), h.capture.events)
        assertTrue(h.arbiter.isAudioStreaming.value)
    }

    @Test
    fun `web audio fall without a detection flip still refreshes after the hub`() {
        // The recording-claim shape with sound detection off: detection never
        // flips, but viewer web audio falls — the capture must still settle.
        val h = Harness()
        h.webActive = true
        h.arbiter.refresh()
        h.capture.events.clear()

        h.arbiter.update { h.arbiter.recordingAudioCaptureActive = true }

        assertEquals(listOf("hub.refresh", "capture.stop"), h.capture.events)
        assertFalse(h.capture.running)
    }

    // ── WHIP re-arm only on flip ──

    @Test
    fun `whip verdict flip rearms exactly once and a repeat write does not`() {
        val h = Harness()
        assertTrue(h.arbiter.whipAudioAllowed())

        h.arbiter.update { h.arbiter.streamAudioEnabled = false }
        assertEquals(1, h.whipRearms)
        assertFalse(h.arbiter.whipAudioAllowed())

        h.arbiter.update { h.arbiter.streamAudioEnabled = false }
        assertEquals(1, h.whipRearms)

        h.arbiter.update { h.arbiter.streamAudioEnabled = true }
        assertEquals(2, h.whipRearms)
    }

    @Test
    fun `whip stays allowed while the capture runs purely for detection`() {
        val h = Harness()
        h.soundDetectionEnabled = true
        h.arbiter.refresh()

        assertTrue(h.capture.running)
        assertTrue(h.arbiter.whipAudioAllowed())
    }

    @Test
    fun `whip blocked while the shared capture serves web audio`() {
        val h = Harness()
        h.webActive = true
        h.arbiter.refresh()

        assertFalse(h.arbiter.whipAudioAllowed())
    }

    // ── recording claim / release ──

    @Test
    fun `recording claim stops a detection-only capture and clears the detection flow`() {
        val h = Harness()
        h.soundDetectionEnabled = true
        h.arbiter.refresh()
        assertTrue(h.arbiter.isDetectionMicActive.value)
        h.capture.events.clear()

        h.arbiter.update { h.arbiter.recordingAudioCaptureActive = true }

        // Fall direction: hub settles first, then the refresh stops the
        // capture recording now owns; the WHIP verdict flips to blocked and
        // re-arms last.
        assertEquals(listOf("hub.refresh", "capture.stop", "whip.rearm"), h.capture.events)
        assertFalse(h.capture.running)
        assertFalse(h.arbiter.isDetectionMicActive.value)
        assertTrue(h.arbiter.recordingAudioCaptureActive)
    }

    @Test
    fun `recording release brings the detection capture back`() {
        val h = Harness()
        h.soundDetectionEnabled = true
        h.arbiter.update { h.arbiter.recordingAudioCaptureActive = true }
        assertFalse(h.capture.running)
        h.capture.events.clear()

        h.arbiter.update { h.arbiter.recordingAudioCaptureActive = false }

        // Rise direction: refresh (restart) before the hub settle.
        assertEquals(
            listOf("capture.stop", "capture.start", "hub.refresh", "whip.rearm"),
            h.capture.events,
        )
        assertTrue(h.capture.running)
        assertTrue(h.arbiter.isDetectionMicActive.value)
    }

    @Test
    fun `recording claim wins over web audio too`() {
        val h = Harness()
        h.webActive = true
        h.arbiter.refresh()
        assertTrue(h.arbiter.isAudioStreaming.value)

        h.arbiter.update { h.arbiter.recordingAudioCaptureActive = true }

        assertFalse(h.capture.running)
        assertFalse(h.arbiter.isAudioStreaming.value)
        assertEquals("", h.arbiter.audioStreamUrl.value)
        assertFalse(h.arbiter.whipAudioAllowed())
    }

    // ── eco drop ──

    @Test
    fun `eco drop stops a web-only capture and clears the web audio state`() {
        val h = Harness()
        h.webActive = true
        h.arbiter.refresh()
        h.ecoActive = true
        h.capture.events.clear()

        h.arbiter.dropWebAudioForEcoIdle()

        assertEquals(listOf("capture.stop"), h.capture.events)
        assertFalse(h.capture.running)
        assertFalse(h.arbiter.isAudioStreaming.value)
        assertEquals("", h.arbiter.audioStreamUrl.value)
    }

    @Test
    fun `eco drop keeps a detection-held capture running`() {
        val h = Harness()
        h.soundDetectionEnabled = true
        h.arbiter.refresh()
        h.ecoActive = true
        h.capture.events.clear()

        h.arbiter.dropWebAudioForEcoIdle()

        assertEquals(emptyList<String>(), h.capture.events)
        assertTrue(h.capture.running)
        assertTrue(h.arbiter.isDetectionMicActive.value)
    }

    @Test
    fun `eco drop with nothing running touches nothing`() {
        val h = Harness()
        h.ecoActive = true

        h.arbiter.dropWebAudioForEcoIdle()

        assertEquals(emptyList<String>(), h.capture.events)
    }

    // ── wantedNow terms (the hub lambdas' reads) ──

    @Test
    fun `streamAudioWantedNow is toggle and no recording claim and no eco`() {
        val h = Harness()

        assertTrue(h.arbiter.streamAudioWantedNow())
        h.ecoActive = true
        assertFalse(h.arbiter.streamAudioWantedNow())
        h.ecoActive = false
        h.arbiter.update { h.arbiter.recordingAudioCaptureActive = true }
        assertFalse(h.arbiter.streamAudioWantedNow())
        h.arbiter.update { h.arbiter.recordingAudioCaptureActive = false }
        h.arbiter.update { h.arbiter.streamAudioEnabled = false }
        assertFalse(h.arbiter.streamAudioWantedNow())
    }

    @Test
    fun `preRollAudioWantedNow follows the base arm and the recording claim`() {
        val h = Harness()

        assertFalse(h.arbiter.preRollAudioWantedNow())
        h.preRollBaseWanted = true
        assertTrue(h.arbiter.preRollAudioWantedNow())
        h.arbiter.update { h.arbiter.recordingAudioCaptureActive = true }
        assertFalse(h.arbiter.preRollAudioWantedNow())
    }

    // ── microphoneTypeNeeded over the providers ──

    @Test
    fun `microphoneTypeNeeded is the five-way provider OR plus the recording claim`() {
        val h = Harness()
        assertFalse(h.arbiter.microphoneTypeNeeded())

        h.sharedProvider = true
        assertTrue(h.arbiter.microphoneTypeNeeded())
        h.sharedProvider = false
        h.rtspProvider = true
        assertTrue(h.arbiter.microphoneTypeNeeded())
        h.rtspProvider = false
        h.rtmpProvider = true
        assertTrue(h.arbiter.microphoneTypeNeeded())
        h.rtmpProvider = false
        h.whipProvider = true
        assertTrue(h.arbiter.microphoneTypeNeeded())
        h.whipProvider = false

        h.arbiter.update { h.arbiter.recordingAudioCaptureActive = true }
        assertTrue(h.arbiter.microphoneTypeNeeded())
    }

    // ── audio URL rebind on transport change ──

    @Test
    fun `refreshAudioStreamUrl rebuilds only while web audio is live`() {
        val h = Harness()

        h.arbiter.refreshAudioStreamUrl()
        assertEquals("", h.arbiter.audioStreamUrl.value)

        h.webActive = true
        h.arbiter.refresh()
        assertEquals("bs://audio", h.arbiter.audioStreamUrl.value)
    }
}
