package com.raulshma.lenscast.capture.motion

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * What the gate's counters say — the rule behind the object-detection settings
 * row, kept to the web dashboard's own (`motionSuggestion.test.ts`): a
 * missing verdict leads, a suppression is said beside it, a pass only speaks
 * when neither did, and nothing ruled is nothing said.
 */
class MotionSuggestionPolicyTest {

    private fun counters(
        gatePassed: Long = 0L,
        gateSuppressed: Long = 0L,
        gateNoVerdict: Long = 0L,
    ) = MotionCounters(
        sinceMs = 0L,
        episodes = gatePassed + gateSuppressed + gateNoVerdict,
        gatePassed = gatePassed,
        gateSuppressed = gateSuppressed,
        gateNoVerdict = gateNoVerdict,
        sessions = 0L,
        rebaselines = 0L,
    )

    @Test
    fun `no counters say nothing`() {
        assertEquals(emptyList<MotionSuggestion>(), MotionSuggestionPolicy.suggest(null))
    }

    @Test
    fun `a missing verdict leads, with its own count`() {
        val said = MotionSuggestionPolicy.suggest(counters(gateNoVerdict = 3))
        assertEquals(listOf(MotionSuggestion.NoVerdict(3)), said)
    }

    @Test
    fun `a suppression is said beside a missing verdict, each on its own count`() {
        assertEquals(
            listOf(MotionSuggestion.NoVerdict(3), MotionSuggestion.Suppressed(5)),
            MotionSuggestionPolicy.suggest(counters(gateNoVerdict = 3, gateSuppressed = 5)),
        )
    }

    @Test
    fun `a suppression alone is the one thing said`() {
        assertEquals(
            listOf(MotionSuggestion.Suppressed(2)),
            MotionSuggestionPolicy.suggest(counters(gateSuppressed = 2)),
        )
    }

    @Test
    fun `a pass speaks only when the gate never missed and never kept one back`() {
        assertEquals(
            listOf(MotionSuggestion.Healthy(7)),
            MotionSuggestionPolicy.suggest(counters(gatePassed = 7)),
        )
        // A pass beside a suppression or a missing verdict is no news: the
        // miss is what the row is for.
        assertEquals(
            listOf(MotionSuggestion.Suppressed(1)),
            MotionSuggestionPolicy.suggest(counters(gatePassed = 7, gateSuppressed = 1)),
        )
        assertEquals(
            listOf(MotionSuggestion.NoVerdict(1)),
            MotionSuggestionPolicy.suggest(counters(gatePassed = 7, gateNoVerdict = 1)),
        )
    }

    @Test
    fun `until the gate has ruled on anything there is nothing to say`() {
        assertEquals(
            emptyList<MotionSuggestion>(),
            MotionSuggestionPolicy.suggest(counters(gatePassed = 0)),
        )
    }

    @Test
    fun `the other counters never speak - sessions and re-baselines are not verdicts`() {
        val busy = counters().copy(episodes = 40, sessions = 9, rebaselines = 6)
        assertEquals(emptyList<MotionSuggestion>(), MotionSuggestionPolicy.suggest(busy))
    }
}
