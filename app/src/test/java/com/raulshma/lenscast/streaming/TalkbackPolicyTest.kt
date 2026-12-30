package com.raulshma.lenscast.streaming

import org.junit.Assert.*
import org.junit.Test

class TalkbackPolicyTest {
    @Test fun `a silent payload refreshes the same hold for thirty seconds`() {
        var phase: TalkbackPhase = TalkbackPhase.Idle
        assertFalse(TalkbackPolicy.shouldDropMic(phase, 0))
        for (time in 0L..30_000L step 30) {
            phase = requireNotNull(TalkbackPolicy.receive(phase, 1L, time))
            assertTrue(TalkbackPolicy.shouldDropMic(phase, time + 29))
        }
        assertTrue(TalkbackPolicy.shouldDropMic(phase, 32_999))
        assertFalse(TalkbackPolicy.shouldDropMic(phase, 33_000))
        assertTrue(TalkbackPolicy.receive(phase, null, 33_000) is TalkbackPhase.Clip)
        assertTrue(TalkbackPolicy.receive(phase, 2L, 33_000) is TalkbackPhase.Held)
    }

    @Test fun `competing socket and HTTP clip cannot renew or interrupt an owned hold`() {
        val held = TalkbackPhase.Held(1, 3000)
        assertNull(TalkbackPolicy.receive(held, 2, 100))
        assertNull(TalkbackPolicy.receive(held, null, 100))
        assertSame(held, TalkbackPolicy.release(held, 2, 200))
        val tail = TalkbackPolicy.release(held, 1, 300)
        assertSame(tail, TalkbackPolicy.release(tail, 1, 310))
        assertSame(tail, TalkbackPolicy.release(tail, 2, 320))
        assertTrue(TalkbackPolicy.shouldDropMic(tail, 449))
        assertFalse(TalkbackPolicy.shouldDropMic(tail, 450))
    }

    @Test fun `clip survives stale socket close and can be replaced by a new hold`() {
        val clip = requireNotNull(TalkbackPolicy.receive(TalkbackPhase.Idle, null, 200))
        assertSame(clip, TalkbackPolicy.release(clip, 1, 500))
        assertTrue(TalkbackPolicy.shouldDropMic(clip, 999))
        assertFalse(TalkbackPolicy.shouldDropMic(clip, 1000))
        val held = requireNotNull(TalkbackPolicy.receive(clip, 2, 750))
        assertTrue(TalkbackPolicy.shouldDropMic(held, 1001))
    }
}
