package com.raulshma.lenscast.capture.model

import com.raulshma.lenscast.capture.motion.MotionEpisodeFacts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The ML motion gate's decisions, one episode at a time, driven step by step:
 * a look is two frames, two misses suppress, no verdict passes, a re-check
 * follows the cooldown while motion lasts, and the newest episode takes a
 * shared look over. The coordinator's classifier and timers are not in the
 * picture — every frame result and every "due" arrives by hand.
 */
class MotionGateTrackerTest {

    private val gate = MotionGateTracker()

    /** The episode every look answers for unless a test says otherwise. */
    private val episode = MotionGateTracker.Episode(42.0, listOf("Doorway"))

    private val miss = MotionGateTracker.FrameResult.Miss
    private val noVerdict = MotionGateTracker.FrameResult.NoVerdict

    private fun hit(vararg labels: String) = MotionGateTracker.FrameResult.Hit(labels.toList())

    /** An episode the cooldown admitted: it books a look. Anything else fails the test. */
    private fun admitted(delta: Double = 42.0): MotionGateTracker.Step.Classify {
        val step = gate.onEpisode(MotionGateTracker.Episode(delta, listOf("Doorway")))
        assertTrue("a fresh episode books a look, got $step", step is MotionGateTracker.Step.Classify)
        return step as MotionGateTracker.Step.Classify
    }

    /** The look's first frame missed: the second is booked, and due. */
    private fun firstMiss(delta: Double = 42.0): Long {
        val look = admitted(delta)
        assertEquals(MotionGateTracker.Step.SubmitLater(look.token), gate.onFrame(look.token, miss))
        return look.token
    }

    private fun secondFrameDue(token: Long) {
        assertEquals(MotionGateTracker.Step.Classify(token), gate.onSubmitDue(token))
    }

    /** Both of an episode's frames missed; returns the re-check token the suppression armed. */
    private fun suppressed(delta: Double = 42.0): Long {
        val token = firstMiss(delta)
        secondFrameDue(token)
        val step = gate.onFrame(token, miss)
        assertTrue("two misses suppress, got $step", step is MotionGateTracker.Step.Suppressed)
        return (step as MotionGateTracker.Step.Suppressed).token
    }

    private fun passed(step: MotionGateTracker.Step): MotionGateTracker.Step.Pass {
        assertTrue("the episode passes, got $step", step is MotionGateTracker.Step.Pass)
        return step as MotionGateTracker.Step.Pass
    }

    @Test
    fun `an allowed class on the first frame lets the episode through at once`() {
        val look = admitted()

        val passed = passed(gate.onFrame(look.token, hit("person")))

        assertEquals(listOf("person"), passed.labels)
        assertFalse(passed.byRecheck)
        assertEquals(episode.delta, passed.episode.delta, 0.0)
        assertEquals(episode.zones, passed.episode.zones)
    }

    @Test
    fun `a first miss books a second frame, and only a second miss suppresses`() {
        val look = admitted()

        // One empty frame is not a verdict: the episode is held for its second look.
        assertEquals(MotionGateTracker.Step.SubmitLater(look.token), gate.onFrame(look.token, miss))
        secondFrameDue(look.token)
        assertEquals(MotionGateTracker.Step.None, gate.onSubmitDue(look.token)) // booked once, handed over once

        val step = gate.onFrame(look.token, miss)

        assertTrue("two misses suppress, got $step", step is MotionGateTracker.Step.Suppressed)
        // Suppressed is final for the episode: a late frame result passes nothing.
        assertEquals(MotionGateTracker.Step.None, gate.onFrame(look.token, miss))
    }

    @Test
    fun `an allowed class on the second frame lets the episode through with that frame's labels`() {
        val token = firstMiss()
        secondFrameDue(token)

        val passed = passed(gate.onFrame(token, hit("cat")))

        assertEquals(listOf("cat"), passed.labels)
        assertFalse(passed.byRecheck)
        assertEquals(episode.zones, passed.episode.zones)
    }

    @Test
    fun `no verdict passes unlabelled from either frame, and books no second look`() {
        val look = admitted()
        val first = passed(gate.onFrame(look.token, noVerdict))
        assertTrue(first.labels.isEmpty())
        assertEquals(MotionGateTracker.Step.None, gate.onFrame(look.token, miss)) // the look is settled

        val token = firstMiss()
        secondFrameDue(token)
        val second = passed(gate.onFrame(token, noVerdict))
        assertTrue(second.labels.isEmpty())
    }

    @Test
    fun `a re-check with motion under way gets a fresh look, and its pass is a re-check's`() {
        val recheck = suppressed()

        assertEquals(MotionGateTracker.Step.Classify(recheck), gate.onRecheckDue(recheck, motionUnderWay = true))

        val passed = passed(gate.onFrame(recheck, hit("person")))

        assertTrue(passed.byRecheck)
        assertEquals(listOf("person"), passed.labels)
        // The re-check answers for the suppressed episode: its peak and zones ride the event.
        assertEquals(episode.delta, passed.episode.delta, 0.0)
        assertEquals(episode.zones, passed.episode.zones)
    }

    @Test
    fun `a re-check with no motion under way is dropped, and nothing stays armed`() {
        val recheck = suppressed()

        assertEquals(MotionGateTracker.Step.None, gate.onRecheckDue(recheck, motionUnderWay = false))
        assertEquals(MotionGateTracker.Step.None, gate.onRecheckDue(recheck, motionUnderWay = true))
        assertEquals(MotionGateTracker.Step.None, gate.release(recheck))
    }

    @Test
    fun `each suppressed re-check arms the next one, two misses at a time`() {
        val first = suppressed()
        assertEquals(MotionGateTracker.Step.Classify(first), gate.onRecheckDue(first, motionUnderWay = true))
        assertEquals(MotionGateTracker.Step.SubmitLater(first), gate.onFrame(first, miss))
        secondFrameDue(first)

        val step = gate.onFrame(first, miss)

        assertTrue("a re-check that misses twice is suppressed again, got $step", step is MotionGateTracker.Step.Suppressed)
        val second = (step as MotionGateTracker.Step.Suppressed).token
        assertTrue(second != first)

        assertEquals(MotionGateTracker.Step.Classify(second), gate.onRecheckDue(second, motionUnderWay = true))
        val passed = passed(gate.onFrame(second, hit("dog")))
        assertTrue(passed.byRecheck)
        assertEquals(listOf("dog"), passed.labels)
    }

    @Test
    fun `an episode admitted while a re-check is armed starts a fresh look and retires the re-check`() {
        val recheck = suppressed()

        val fresh = admitted(delta = 7.0)

        assertTrue(fresh.token != recheck)
        assertEquals(MotionGateTracker.Step.None, gate.onRecheckDue(recheck, motionUnderWay = true))
        val passed = passed(gate.onFrame(fresh.token, hit("person")))
        assertEquals(7.0, passed.episode.delta, 0.0)
        assertFalse(passed.byRecheck)
    }

    @Test
    fun `the newest episode takes an in-flight look over as its own first frame`() {
        val first = admitted()

        assertEquals(MotionGateTracker.Step.None, gate.onEpisode(MotionGateTracker.Episode(7.0, listOf("Porch"))))

        // The frame already in flight answers for the newcomer, not the episode that booked it.
        val passed = passed(gate.onFrame(first.token, hit("person")))
        assertEquals(7.0, passed.episode.delta, 0.0)
        assertEquals(listOf("Porch"), passed.episode.zones)
        assertFalse(passed.byRecheck)
    }

    @Test
    fun `an in-flight frame that misses after a takeover is only the newcomer's first strike`() {
        val first = admitted()
        gate.onEpisode(MotionGateTracker.Episode(7.0, emptyList()))

        assertEquals(MotionGateTracker.Step.SubmitLater(first.token), gate.onFrame(first.token, miss))
        secondFrameDue(first.token)
        val step = gate.onFrame(first.token, miss)
        assertTrue("the newcomer's two strikes, no more, got $step", step is MotionGateTracker.Step.Suppressed)

        val recheck = (step as MotionGateTracker.Step.Suppressed).token
        assertEquals(MotionGateTracker.Step.Classify(recheck), gate.onRecheckDue(recheck, motionUnderWay = true))
        val passed = passed(gate.onFrame(recheck, hit("cat")))
        assertEquals(7.0, passed.episode.delta, 0.0)
        assertEquals(listOf("cat"), passed.labels)
    }

    @Test
    fun `the newest episode takes a booked second frame over as its first`() {
        val token = firstMiss()

        // The second frame was booked for the first episode; a new one arrives before it is due.
        assertEquals(MotionGateTracker.Step.None, gate.onEpisode(MotionGateTracker.Episode(7.0, emptyList())))
        secondFrameDue(token)

        // That frame is the newcomer's first now: a miss books another, it does not suppress.
        assertEquals(MotionGateTracker.Step.SubmitLater(token), gate.onFrame(token, miss))
        secondFrameDue(token)
        val passed = passed(gate.onFrame(token, hit("dog")))
        assertEquals(7.0, passed.episode.delta, 0.0)
        assertEquals(listOf("dog"), passed.labels)
    }

    @Test
    fun `a frame result or timer from a settled look is stale and does nothing`() {
        val look = admitted()
        passed(gate.onFrame(look.token, hit("person")))

        assertEquals(MotionGateTracker.Step.None, gate.onFrame(look.token, miss))
        assertEquals(MotionGateTracker.Step.None, gate.onSubmitDue(look.token))
        assertEquals(MotionGateTracker.Step.None, gate.onDeferred(look.token))
        assertEquals(MotionGateTracker.Step.None, gate.release(look.token))
    }

    @Test
    fun `a deferred frame is handed to the ladder once due, once only`() {
        val look = admitted()

        assertEquals(MotionGateTracker.Step.SubmitLater(look.token), gate.onDeferred(look.token))
        secondFrameDue(look.token)
        assertEquals(MotionGateTracker.Step.None, gate.onSubmitDue(look.token))
    }

    @Test
    fun `release lets a held episode through unlabelled - mid-look, or awaiting its re-check`() {
        val midLook = firstMiss()
        val passed = passed(gate.release(midLook))
        assertTrue(passed.labels.isEmpty())
        assertFalse(passed.byRecheck)
        assertEquals(episode.delta, passed.episode.delta, 0.0)
        assertEquals(MotionGateTracker.Step.None, gate.onSubmitDue(midLook)) // the look left with it

        val recheck = suppressed()
        val late = passed(gate.release(recheck))
        assertTrue(late.labels.isEmpty())
        assertTrue(late.byRecheck)
        assertEquals(MotionGateTracker.Step.None, gate.onRecheckDue(recheck, motionUnderWay = true))
    }

    // ── an open session's check: one look at the quiet deadline ──

    @Test
    fun `a session's check takes one look, and its pass counts as a re-check's`() {
        val check = MotionGateTracker.Episode(7.0, listOf("Porch"))

        val step = gate.onCheck(check)

        assertTrue("the check books a look, got $step", step is MotionGateTracker.Step.Classify)
        val passed = passed(gate.onFrame((step as MotionGateTracker.Step.Classify).token, hit("person")))
        assertTrue(passed.byRecheck)
        assertEquals(listOf("person"), passed.labels)
        assertEquals(7.0, passed.episode.delta, 0.0)
    }

    @Test
    fun `a check that misses twice is suppressed, and arms the next look like any other`() {
        val token = (gate.onCheck(episode) as MotionGateTracker.Step.Classify).token
        assertEquals(MotionGateTracker.Step.SubmitLater(token), gate.onFrame(token, miss))
        secondFrameDue(token)

        val step = gate.onFrame(token, miss)

        assertTrue("a check that misses twice suppresses, got $step", step is MotionGateTracker.Step.Suppressed)
        val recheck = (step as MotionGateTracker.Step.Suppressed).token
        assertEquals(MotionGateTracker.Step.Classify(recheck), gate.onRecheckDue(recheck, motionUnderWay = true))
    }

    @Test
    fun `a check beside a look under way starts nothing - that look answers for the scene`() {
        val look = admitted()

        assertEquals(MotionGateTracker.Step.None, gate.onCheck(MotionGateTracker.Episode(7.0, emptyList())))

        val passed = passed(gate.onFrame(look.token, hit("person")))
        assertFalse(passed.byRecheck)
    }

    // ── what a step says about itself: the gate outcome, the reason, the label scores ──

    /** An episode as the coordinator hands it over: what it opened with, and when it arrived. */
    private val scene = MotionGateTracker.Episode(
        42.0,
        listOf("Doorway"),
        facts = MotionEpisodeFacts(changedCells = 31, threshold = 13.5f),
        arrivedAtMs = 1_000L,
    )

    @Test
    fun `a ruled pass says which frame ruled, with the labels' scores and the episode as it arrived`() {
        val scores = mapOf("person" to 0.91f, "dog" to 0.4f)
        val look = gate.onEpisode(scene) as MotionGateTracker.Step.Classify

        val passed = passed(gate.onFrame(look.token, MotionGateTracker.FrameResult.Hit(listOf("person", "dog"), scores)))

        assertEquals(MotionGateTracker.Outcome.PASSED, passed.outcome)
        assertEquals(MotionGateTracker.REASON_FIRST_FRAME, passed.reason)
        assertEquals(scores, passed.scores)
        assertEquals(scene, passed.episode)
    }

    @Test
    fun `a pass on the second frame, a re-check, or a session's check says so`() {
        val token = firstMiss()
        secondFrameDue(token)
        val second = passed(gate.onFrame(token, hit("cat")))
        assertEquals(MotionGateTracker.Outcome.PASSED, second.outcome)
        assertEquals(MotionGateTracker.REASON_SECOND_FRAME, second.reason)
        // A hit that carries no scores passes none.
        assertTrue(second.scores.isEmpty())

        val recheck = suppressed()
        assertEquals(MotionGateTracker.Step.Classify(recheck), gate.onRecheckDue(recheck, motionUnderWay = true))
        assertEquals(MotionGateTracker.REASON_RECHECK, passed(gate.onFrame(recheck, hit("person"))).reason)

        val check = gate.onCheck(scene) as MotionGateTracker.Step.Classify
        assertEquals(MotionGateTracker.REASON_RECHECK, passed(gate.onFrame(check.token, hit("person"))).reason)
    }

    @Test
    fun `a pass with no verdict carries the ladder's word for why, from either frame`() {
        val look = admitted()
        val first = passed(gate.onFrame(look.token, noVerdict, noVerdictReason = "model_unavailable"))
        assertEquals(MotionGateTracker.Outcome.NO_VERDICT, first.outcome)
        assertEquals("model_unavailable", first.reason)
        assertTrue(first.scores.isEmpty())

        // The second frame's no-verdict is the ladder's word too — not a pass on that frame.
        val token = firstMiss()
        secondFrameDue(token)
        val second = passed(gate.onFrame(token, noVerdict, noVerdictReason = "inference_failed"))
        assertEquals(MotionGateTracker.Outcome.NO_VERDICT, second.outcome)
        assertEquals("inference_failed", second.reason)

        // No word from the ladder: the outcome alone says the gate never ruled.
        assertNull(passed(gate.onEpisode(scene).let { gate.onFrame((it as MotionGateTracker.Step.Classify).token, noVerdict) }).reason)

        val recheck = suppressed()
        gate.onRecheckDue(recheck, motionUnderWay = true)
        val late = passed(gate.onFrame(recheck, noVerdict, noVerdictReason = "no_frame"))
        assertTrue(late.byRecheck)
        assertEquals(MotionGateTracker.Outcome.NO_VERDICT, late.outcome)
        assertEquals("no_frame", late.reason)
    }

    @Test
    fun `a release passes the episode as ungated`() {
        val midLook = firstMiss()
        val passed = passed(gate.release(midLook))
        assertEquals(MotionGateTracker.Outcome.OFF, passed.outcome)
        assertNull(passed.reason)
        assertTrue(passed.scores.isEmpty())

        val recheck = suppressed()
        val late = passed(gate.release(recheck))
        assertEquals(MotionGateTracker.Outcome.OFF, late.outcome)
        assertNull(late.reason)
        assertTrue(late.scores.isEmpty())
    }

    @Test
    fun `a suppression hands back the episode it suppressed, as it arrived`() {
        val look = gate.onEpisode(scene) as MotionGateTracker.Step.Classify
        gate.onFrame(look.token, miss)
        secondFrameDue(look.token)

        val step = gate.onFrame(look.token, miss) as MotionGateTracker.Step.Suppressed

        assertEquals(scene, step.episode)

        // After a takeover it is the newcomer that was suppressed.
        val held = admitted()
        val newcomer = scene.copy(delta = 7.0, zones = listOf("Porch"), arrivedAtMs = 2_000L)
        assertEquals(MotionGateTracker.Step.None, gate.onEpisode(newcomer))
        assertEquals(MotionGateTracker.Step.SubmitLater(held.token), gate.onFrame(held.token, miss))
        secondFrameDue(held.token)
        assertEquals(newcomer, (gate.onFrame(held.token, miss) as MotionGateTracker.Step.Suppressed).episode)
    }

    @Test
    fun `the outcomes and the pass reasons keep their wire names`() {
        // On the wire in the event feed, the webhook and the MQTT payload;
        // docs/nvr-integration.md names them.
        assertEquals(
            listOf("passed", "no_verdict", "off"),
            MotionGateTracker.Outcome.entries.map { it.wireName },
        )
        assertEquals(listOf("first_frame", "second_frame", "recheck"), listOf(
            MotionGateTracker.REASON_FIRST_FRAME,
            MotionGateTracker.REASON_SECOND_FRAME,
            MotionGateTracker.REASON_RECHECK,
        ))
    }
}
