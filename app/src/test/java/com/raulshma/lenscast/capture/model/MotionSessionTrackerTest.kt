package com.raulshma.lenscast.capture.model

import com.raulshma.lenscast.core.EventKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A motion session's decisions, driven step by step on a hand-moved clock:
 * one alert when it opens, held by the motion the session trusts, closed by
 * the quiet time — and the clip that follows the motion in segments. The
 * coordinator's recorder, timers and dispatch are not in the picture; every
 * arrival, deadline and clip event arrives by hand.
 */
class MotionSessionTrackerTest {

    private val pendingIds = ArrayDeque(listOf("e1", "e2", "e3"))

    private val tracker = MotionSessionTracker(newEventId = { pendingIds.removeFirst() })

    /** The default settings: a 10 s quiet time, and the 5 s floor of a post-roll. */
    private val timing = MotionSessionTracker.Timing(quietMs = 10_000L, postRollMs = 5_000L)

    private val episode = MotionGateTracker.Episode(42.0, listOf("Doorway"))
    private val later = MotionGateTracker.Episode(7.0, listOf("Porch"))

    private fun opened(step: MotionSessionTracker.Step): MotionSessionTracker.Step.Opened {
        assertTrue("a session should open, got $step", step is MotionSessionTracker.Step.Opened)
        return step as MotionSessionTracker.Step.Opened
    }

    private fun held(step: MotionSessionTracker.Step): MotionSessionTracker.Step.Held {
        assertTrue("the session should hold, got $step", step is MotionSessionTracker.Step.Held)
        return step as MotionSessionTracker.Step.Held
    }

    private fun closed(step: MotionSessionTracker.Step): MotionSessionTracker.Step.Closed {
        assertTrue("the session should close, got $step", step is MotionSessionTracker.Step.Closed)
        return step as MotionSessionTracker.Step.Closed
    }

    private fun start(seconds: Int, stopAtMs: Long) = MotionSessionTracker.ClipCommand.Start(seconds, stopAtMs)

    private fun extend(stopAtMs: Long) = MotionSessionTracker.ClipCommand.Extend(stopAtMs)

    /** Opens a session at t=0 on a passed episode, and confirms the clip it asked for. */
    private fun openWithClip() {
        opened(tracker.onPassed(0L, timing, EventKind.MOTION, episode))
        tracker.onClipStarted(0L, 5_000L)
    }

    @Test
    fun `the first passed episode opens a session with a clip, and the quiet time closes it`() {
        val step = opened(tracker.onPassed(0L, timing, EventKind.MOTION, episode))

        assertEquals("e1", step.eventId)
        assertEquals(EventKind.MOTION, step.kind)
        assertEquals(episode, step.episode)
        assertEquals(start(seconds = 5, stopAtMs = 5_000), step.clip)
        assertTrue(tracker.isOpen)
        assertEquals(10_000L, tracker.closeDue?.atMs)
        assertEquals(MotionSessionTracker.ON_REFRESH_MS, tracker.refreshDue?.atMs)

        val closed = closed(tracker.onDeadline(tracker.closeDue!!, 10_000L, timing, gateOn = false))

        assertEquals("e1", closed.eventId)
        assertEquals(EventKind.MOTION, closed.kind)
        assertFalse("a clip that ran its post-roll is left to end on its own", closed.stopClip)
        assertFalse(tracker.isOpen)
        assertNull(tracker.closeDue)
        assertNull(tracker.refreshDue)
    }

    @Test
    fun `a pass inside the session holds it - never a second alert`() {
        opened(tracker.onPassed(0L, timing, EventKind.MOTION, episode))

        val held = held(tracker.onPassed(3_000L, timing, EventKind.MOTION, later))

        assertNull(held.clip)
        assertEquals("the quiet time starts over at the pass", 13_000L, tracker.closeDue?.atMs)
        assertEquals("no second event was minted", listOf("e2", "e3"), pendingIds.toList())
    }

    @Test
    fun `with the gate off every arrival restarts the quiet time and runs the clip on`() {
        openWithClip()

        assertEquals(extend(8_000L), held(tracker.onMotion(3_000L, timing, gateOn = false, later)).clip)
        assertEquals(13_000L, tracker.closeDue?.atMs)

        assertEquals(extend(17_000L), held(tracker.onMotion(12_000L, timing, gateOn = false, episode)).clip)
        assertEquals(22_000L, tracker.closeDue?.atMs)

        closed(tracker.onDeadline(tracker.closeDue!!, 22_000L, timing, gateOn = false))
    }

    @Test
    fun `with the gate on an unverified arrival moves the clip but not the deadline`() {
        openWithClip()

        assertEquals(extend(8_000L), held(tracker.onMotion(3_000L, timing, gateOn = true, later)).clip)
        assertEquals("only a pass moves the deadline", 10_000L, tracker.closeDue?.atMs)
    }

    @Test
    fun `unverified motion at the deadline gets the scene one look - a pass holds, a miss closes`() {
        openWithClip()
        tracker.onMotion(3_000L, timing, gateOn = true, later)
        val due = tracker.closeDue!!

        assertEquals("the look answers for the latest motion", MotionSessionTracker.Step.Check(later), tracker.onDeadline(due, 10_000L, timing, gateOn = true))
        assertTrue("the look decides, not the deadline: still open", tracker.isOpen)
        assertEquals("the deadline is handed over once", MotionSessionTracker.Step.None, tracker.onDeadline(due, 10_500L, timing, gateOn = true))

        held(tracker.onChecked(11_000L, timing, passed = true))
        assertEquals(21_000L, tracker.closeDue?.atMs)

        tracker.onMotion(15_000L, timing, gateOn = true, episode)
        assertEquals(MotionSessionTracker.Step.Check(episode), tracker.onDeadline(tracker.closeDue!!, 21_000L, timing, gateOn = true))
        closed(tracker.onChecked(22_000L, timing, passed = false))
        assertFalse(tracker.isOpen)
    }

    @Test
    fun `a deadline with no motion since the pass closes without a look`() {
        opened(tracker.onPassed(0L, timing, EventKind.MOTION, episode))

        val closed = closed(tracker.onDeadline(tracker.closeDue!!, 10_000L, timing, gateOn = true))

        assertFalse(closed.stopClip)
    }

    @Test
    fun `the gate switched off mid-session trusts the motion that arrived unverified`() {
        openWithClip()
        tracker.onMotion(3_000L, timing, gateOn = true, later)

        held(tracker.onDeadline(tracker.closeDue!!, 10_000L, timing, gateOn = false))

        assertEquals("a quiet time on from that motion", 13_000L, tracker.closeDue?.atMs)
        closed(tracker.onDeadline(tracker.closeDue!!, 13_000L, timing, gateOn = false))
    }

    @Test
    fun `a look that missed ends the session`() {
        opened(tracker.onPassed(0L, timing, EventKind.MOTION, episode))

        assertFalse(closed(tracker.onSuppressed()).stopClip)
        assertFalse(tracker.isOpen)
        assertNull(tracker.refreshDue)
    }

    @Test
    fun `an episode still running keeps the session and its clip alive - a long visit is one event`() {
        openWithClip()

        assertEquals(extend(6_000L), held(tracker.onOngoing(1_000L, timing, gateOn = false)).clip)
        assertEquals(11_000L, tracker.closeDue?.atMs)

        for (second in 2..120) {
            val now = second * 1_000L
            assertEquals(extend(now + 5_000L), held(tracker.onOngoing(now, timing, gateOn = false)).clip)
            assertEquals(now + 10_000L, tracker.closeDue?.atMs)
        }
        assertTrue("two minutes of motion, still the one session", tracker.isOpen)
        assertEquals(listOf("e2", "e3"), pendingIds.toList())

        // The motion ends there: the quiet time runs out from the last tick, and nothing else alerts.
        closed(tracker.onDeadline(tracker.closeDue!!, 130_000L, timing, gateOn = false))
    }

    @Test
    fun `a running episode the gate already passed holds a gated session too`() {
        openWithClip()

        assertEquals(extend(6_000L), held(tracker.onOngoing(1_000L, timing, gateOn = true)).clip)
        assertEquals(11_000L, tracker.closeDue?.atMs)

        // Motion that came in unverified (the passed episode ended, a new one
        // started): its running on moves the clip alone.
        tracker.onMotion(2_000L, timing, gateOn = true, later)
        assertEquals(extend(8_000L), held(tracker.onOngoing(3_000L, timing, gateOn = true)).clip)
        assertEquals("the deadline stays with the last pass", 11_000L, tracker.closeDue?.atMs)

        // A look that passes it makes it trusted again.
        assertEquals(MotionSessionTracker.Step.Check(later), tracker.onDeadline(tracker.closeDue!!, 11_000L, timing, gateOn = true))
        held(tracker.onChecked(12_000L, timing, passed = true))
        assertEquals(extend(18_000L), held(tracker.onOngoing(13_000L, timing, gateOn = true)).clip)
        assertEquals(23_000L, tracker.closeDue?.atMs)
    }

    @Test
    fun `the sensor state refreshes every 20 seconds while the session is open, and stops at the close`() {
        opened(tracker.onPassed(0L, timing, EventKind.MOTION, episode))
        val first = tracker.refreshDue!!

        assertEquals(MotionSessionTracker.Step.Refresh(EventKind.MOTION), tracker.onRefreshDue(first, 20_000L))
        assertEquals(40_000L, tracker.refreshDue?.atMs)
        assertEquals("a refresh that was superseded does nothing", MotionSessionTracker.Step.None, tracker.onRefreshDue(first, 25_000L))

        closed(tracker.onSuppressed())

        assertNull(tracker.refreshDue)
        assertEquals(MotionSessionTracker.Step.None, tracker.onRefreshDue(first, 40_000L))
    }

    @Test
    fun `a superseded deadline is recognised and does nothing`() {
        opened(tracker.onPassed(0L, timing, EventKind.MOTION, episode))
        val stale = tracker.closeDue!!
        tracker.onMotion(3_000L, timing, gateOn = false, later)

        assertEquals(MotionSessionTracker.Step.None, tracker.onDeadline(stale, 10_000L, timing, gateOn = false))
        assertTrue(tracker.isOpen)

        closed(tracker.onDeadline(tracker.closeDue!!, 13_000L, timing, gateOn = false))
    }

    @Test
    fun `the clip runs to the post-roll after the last motion, and never past a segment's cap`() {
        openWithClip()
        val cap = MotionSessionTracker.CLIP_SEGMENT_MAX_MS

        assertEquals(extend(cap - 1_000L), held(tracker.onOngoing(cap - 6_000L, timing, gateOn = false)).clip)
        assertEquals(extend(cap), held(tracker.onOngoing(cap - 4_000L, timing, gateOn = false)).clip)
        assertNull("at the cap the segment is left to end", held(tracker.onOngoing(cap - 3_000L, timing, gateOn = false)).clip)
    }

    @Test
    fun `a segment that ended on time rolls over while motion is still being seen`() {
        openWithClip()
        val cap = MotionSessionTracker.CLIP_SEGMENT_MAX_MS
        tracker.onOngoing(cap - 1_000L, timing, gateOn = false)

        val rolled = held(tracker.onClipEnded(cap, timing))

        assertEquals("the new segment runs to the post-roll after the last motion", start(seconds = 4, stopAtMs = cap + 4_000L), rolled.clip)

        // The motion ended with the segment: no new one.
        tracker.onClipStarted(cap, cap + 4_000L)
        assertEquals(MotionSessionTracker.Step.None, tracker.onClipEnded(cap + 4_000L, timing))
        assertTrue("the session itself outlives its last clip", tracker.isOpen)
    }

    @Test
    fun `a long post-roll rolls over into a segment that runs to the motion's end`() {
        val longPostRoll = MotionSessionTracker.Timing(quietMs = 300_000L, postRollMs = 120_000L)
        val cap = MotionSessionTracker.CLIP_SEGMENT_MAX_MS

        assertEquals(start(seconds = 120, stopAtMs = 120_000L), opened(tracker.onPassed(0L, longPostRoll, EventKind.MOTION, episode)).clip)
        tracker.onClipStarted(0L, 120_000L)
        assertEquals(extend(cap), held(tracker.onOngoing(100_000L, longPostRoll, gateOn = false)).clip)

        val rolled = held(tracker.onClipEnded(cap, longPostRoll))

        assertEquals(start(seconds = 40, stopAtMs = 220_000L), rolled.clip)
    }

    @Test
    fun `a clip cut short is the session's last one until motion starts another`() {
        openWithClip()

        assertEquals(MotionSessionTracker.Step.None, tracker.onClipEnded(2_000L, timing))
        assertTrue(tracker.isOpen)
        assertTrue(tracker.clipEventIds().isEmpty())

        assertEquals(start(seconds = 5, stopAtMs = 8_000L), held(tracker.onMotion(3_000L, timing, gateOn = false, later)).clip)
    }

    @Test
    fun `a clip that ran out is not restarted by motion that is already over`() {
        openWithClip()

        assertEquals(MotionSessionTracker.Step.None, tracker.onClipEnded(5_000L, timing))
    }

    @Test
    fun `the post-roll has a floor of five seconds`() {
        val none = MotionSessionTracker.Timing(quietMs = 10_000L, postRollMs = 0L)

        assertEquals(start(seconds = 5, stopAtMs = 5_000L), opened(tracker.onPassed(0L, none, EventKind.MOTION, episode)).clip)
        assertEquals(5_000L, MotionSessionTracker.postRollMs(0L))
        assertEquals(12_000L, MotionSessionTracker.postRollMs(12_000L))
    }

    @Test
    fun `a new session adopts a clip still running, and the clip is listed on both events`() {
        opened(tracker.onPassed(0L, timing, EventKind.MOTION, episode))
        tracker.onClipStarted(0L, 5_000L)
        tracker.onMotion(3_000L, timing, gateOn = false, later)
        closed(tracker.onDeadline(tracker.closeDue!!, 13_000L, timing, gateOn = false))
        assertEquals("the clip outlives the session that started it", listOf("e1"), tracker.clipEventIds())

        val second = opened(tracker.onPassed(15_000L, timing, EventKind.MOTION, episode))

        assertEquals("e2", second.eventId)
        assertEquals("adopted, not restarted", extend(20_000L), second.clip)
        assertEquals(listOf("e1", "e2"), tracker.clipEventIds())
        assertTrue(tracker.hasClip("e1"))
        assertTrue(tracker.hasClip("e2"))
    }

    @Test
    fun `a forced close ends the clip with the session, and the next session starts a fresh one`() {
        openWithClip()

        val closed = closed(tracker.closeNow())

        assertTrue("nothing is left recording for a session that was disarmed", closed.stopClip)
        assertTrue(tracker.clipEventIds().isEmpty())
        assertNull(tracker.refreshDue)

        assertEquals(start(seconds = 5, stopAtMs = 6_000L), opened(tracker.onPassed(1_000L, timing, EventKind.MOTION, episode)).clip)
        tracker.onClipStarted(1_000L, 6_000L)
        assertEquals(listOf("e2"), tracker.clipEventIds())
    }

    @Test
    fun `with no session open nothing happens`() {
        assertEquals(MotionSessionTracker.Step.None, tracker.onMotion(0L, timing, gateOn = false, episode))
        assertEquals(MotionSessionTracker.Step.None, tracker.onOngoing(0L, timing, gateOn = false))
        assertEquals(MotionSessionTracker.Step.None, tracker.onChecked(0L, timing, passed = true))
        assertEquals(MotionSessionTracker.Step.None, tracker.onSuppressed())
        assertEquals(MotionSessionTracker.Step.None, tracker.closeNow())
        assertEquals(MotionSessionTracker.Step.None, tracker.onClipEnded(0L, timing))

        // A start confirmed after its session closed is nobody's clip.
        tracker.onClipStarted(0L, 5_000L)
        assertTrue(tracker.clipEventIds().isEmpty())
    }
}
