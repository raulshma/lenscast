package com.raulshma.lenscast.capture.model

import com.raulshma.lenscast.capture.motion.MotionEpisodeFacts

/**
 * The ML motion gate's decision state, one motion episode at a time. Pure and
 * single-threaded by contract — the Detection Coordinator owns one and runs
 * every transition under its lock; the classifier, the clocks, and the timers
 * stay with the coordinator.
 *
 * An episode admitted to the gate gets a *look*: its frame is classified, and
 * an allowed class at or above the confidence floor lets the episode through
 * at once. An empty verdict is one strike, not the verdict — the look books a
 * second frame about a second later, and only two misses in a row suppress
 * the episode. A look with no verdict (model missing, inference failed, no
 * frame to classify) never suppresses: the episode passes unlabelled.
 *
 * A suppressed episode is not forgotten while its motion lasts: one cooldown
 * later the coordinator asks whether motion is still under way, and a new
 * look answers for the scene as it is then. A pass from a re-check is an
 * alert like any other ([Step.Pass.byRecheck] tells the coordinator so).
 * An open motion session asks the same way at its quiet deadline
 * ([onCheck]) when motion arrived that the gate never verified.
 *
 * Episodes are admitted at least a cooldown apart, but a look can still be
 * under way when the next one comes (a slow phone, a one-second cooldown).
 * The newest episode then takes the look over as its own first frame —
 * booked or already in flight — rather than passing blind beside it, or
 * queueing a second inference of the same scene.
 *
 * Every step carries the token of the look it belongs to, so a frame result
 * or a timer that comes due after that look was settled or taken over is
 * recognised as stale and does nothing.
 */
internal class MotionGateTracker {

    /**
     * The motion episode a look answers for: what the event carries if it
     * passes. [facts] is the episode as the detector saw it open — what it was
     * judged by — when the detector reported them; [arrivedAtMs] is when the
     * coordinator heard it, on its own clock, where a session times its
     * duration from.
     */
    data class Episode(
        val delta: Double,
        val zones: List<String>,
        val facts: MotionEpisodeFacts? = null,
        val arrivedAtMs: Long? = null,
    )

    /** How a pass came to pass: the gate outcome an event carries, as [wireName]. */
    enum class Outcome(val wireName: String) {
        /** The gate ruled, and an allowed class at or above the floor was seen. */
        PASSED("passed"),

        /** The gate never ruled — no model, a failed inference, no frame — and the episode passed unlabelled. */
        NO_VERDICT("no_verdict"),

        /** The gate was not in the episode's way: it stopped applying while it held the episode, and let it through ungated. */
        OFF("off"),
    }

    /** What one classified frame said. */
    sealed interface FrameResult {
        /** Inference ran and found allowed classes at or above the floor, each with its score. */
        data class Hit(val labels: List<String>, val scores: Map<String, Float> = emptyMap()) : FrameResult

        /** Inference ran and found nothing allowed at or above the floor — one strike. */
        data object Miss : FrameResult

        /** No verdict exists: the model is missing, or the decode or the inference failed. */
        data object NoVerdict : FrameResult
    }

    /** What the coordinator does next. */
    sealed interface Step {
        /** Classify a frame for the look [token] and report it back through [onFrame]. */
        data class Classify(val token: Long) : Step

        /**
         * The classifier may not run again yet (its once-a-second interval is
         * still running): call [onSubmitDue] with [token] once it has passed.
         * The look's next frame — its first, or the second a miss booked.
         */
        data class SubmitLater(val token: Long) : Step

        /**
         * Both frames of a look missed — the [episode] is suppressed. Call
         * [onRecheckDue] with [token] one cooldown from now.
         */
        data class Suppressed(val token: Long, val episode: Episode) : Step

        /**
         * Let the episode through, with its [labels] and their [scores] (both
         * empty when the gate never ruled on it). [outcome] and [reason] are
         * what the event says about its gate.
         */
        data class Pass(
            val episode: Episode,
            val labels: List<String>,
            val byRecheck: Boolean,
            val outcome: Outcome,
            val reason: String?,
            val scores: Map<String, Float>,
        ) : Step

        /** Nothing to do: a stale token, or a re-check with no motion under way. */
        data object None : Step
    }

    /** One look at the scene on an episode's behalf, while it is booked or under way. */
    private class Look(
        val token: Long,
        var episode: Episode,
        /** True once the look is one a suppression earned: its pass is a re-check's. */
        var byRecheck: Boolean,
        /** Misses counted for the episode the look answers for right now: 0 or 1. */
        var strikes: Int,
        var awaiting: Awaiting,
    )

    private enum class Awaiting { NOTHING, SUBMISSION, RESULT }

    /** The look booked or under way; null once its episode is settled. */
    private var look: Look? = null

    /** The re-check a suppression armed; retired by the next episode admitted. */
    private var recheck: Look? = null

    private var nextToken = 0L

    /** An episode admitted to the gate: book its first frame, or take the look under way over. */
    fun onEpisode(episode: Episode): Step {
        // The newest episode is the scene now: a re-check booked for older
        // motion would answer for a moment that has passed.
        recheck = null
        val current = look
        if (current != null) {
            current.episode = episode
            current.byRecheck = false
            current.strikes = 0
            return Step.None
        }
        return Step.Classify(open(episode, byRecheck = false))
    }

    /**
     * The ladder turned the frame away — its interval is still running. The
     * look's next frame is booked instead: [onSubmitDue] asks for it.
     */
    fun onDeferred(token: Long): Step {
        val current = look ?: return Step.None
        if (current.token != token) return Step.None
        current.awaiting = Awaiting.SUBMISSION
        return Step.SubmitLater(token)
    }

    /** The interval has passed: hand the look's booked frame to the ladder. */
    fun onSubmitDue(token: Long): Step {
        val current = look ?: return Step.None
        if (current.token != token || current.awaiting != Awaiting.SUBMISSION) return Step.None
        current.awaiting = Awaiting.RESULT
        return Step.Classify(token)
    }

    /**
     * One frame's verdict for the look [token]. [noVerdictReason] is the
     * ladder's word for why a [FrameResult.NoVerdict] happened, and rides on
     * to the pass it produces.
     */
    fun onFrame(token: Long, result: FrameResult, noVerdictReason: String? = null): Step {
        val current = look ?: return Step.None
        if (current.token != token || current.awaiting != Awaiting.RESULT) return Step.None
        current.awaiting = Awaiting.NOTHING
        return when (result) {
            is FrameResult.Hit -> settle(current, result.labels, result.scores, Outcome.PASSED, passedReason(current))
            FrameResult.NoVerdict -> settle(current, emptyList(), emptyMap(), Outcome.NO_VERDICT, noVerdictReason)
            FrameResult.Miss ->
                if (current.strikes == 0) {
                    current.strikes = 1
                    current.awaiting = Awaiting.SUBMISSION
                    Step.SubmitLater(token)
                } else {
                    look = null
                    val armed = Look(
                        ++nextToken,
                        current.episode,
                        byRecheck = true,
                        strikes = 0,
                        awaiting = Awaiting.NOTHING,
                    )
                    recheck = armed
                    Step.Suppressed(armed.token, current.episode)
                }
        }
    }

    /**
     * The cooldown after a suppression has passed. With motion still under
     * way the scene gets a new look; without it the re-check is dropped —
     * nothing runs for a still scene.
     */
    fun onRecheckDue(token: Long, motionUnderWay: Boolean): Step {
        val armed = recheck ?: return Step.None
        if (armed.token != token) return Step.None
        recheck = null
        if (!motionUnderWay) return Step.None
        armed.awaiting = Awaiting.RESULT
        look = armed
        return Step.Classify(armed.token)
    }

    /**
     * An open motion session reached its quiet time on motion the gate has
     * not verified: the scene gets one look on the session's behalf, ruled
     * like a re-check — a pass counts as one, a miss arms the next. A look
     * already under way answers for the scene instead; nothing else starts.
     */
    fun onCheck(episode: Episode): Step {
        if (look != null) return Step.None
        return Step.Classify(open(episode, byRecheck = true))
    }

    /**
     * The gate stopped applying (switched off, or the arm schedule disarmed)
     * while it still held this episode — mid-look, or as a suppressed scene
     * awaiting its re-check. It passes now, ungated.
     */
    fun release(token: Long): Step {
        look?.takeIf { it.token == token }?.let { held ->
            look = null
            return Step.Pass(held.episode, emptyList(), byRecheck = held.byRecheck, Outcome.OFF, null, emptyMap())
        }
        val armed = recheck?.takeIf { it.token == token } ?: return Step.None
        recheck = null
        return Step.Pass(armed.episode, emptyList(), byRecheck = true, Outcome.OFF, null, emptyMap())
    }

    /** A look opens on the understanding that the coordinator submits its frame at once. */
    private fun open(episode: Episode, byRecheck: Boolean): Long {
        val fresh = Look(++nextToken, episode, byRecheck, strikes = 0, awaiting = Awaiting.RESULT)
        look = fresh
        return fresh.token
    }

    /**
     * Why a look that was ruled on passed: a look a suppression or an open
     * session asked for says so, whoever's frame did it; its own look says
     * which frame.
     */
    private fun passedReason(look: Look): String = when {
        look.byRecheck -> REASON_RECHECK
        look.strikes == 0 -> REASON_FIRST_FRAME
        else -> REASON_SECOND_FRAME
    }

    private fun settle(
        look: Look,
        labels: List<String>,
        scores: Map<String, Float>,
        outcome: Outcome,
        reason: String?,
    ): Step {
        this.look = null
        return Step.Pass(look.episode, labels, byRecheck = look.byRecheck, outcome, reason, scores)
    }

    companion object {
        /** A pass on the look's first frame. */
        const val REASON_FIRST_FRAME = "first_frame"

        /** A pass on the look's second frame: the first missed. */
        const val REASON_SECOND_FRAME = "second_frame"

        /** A pass on a look a suppression's re-check or an open session's quiet time asked for. */
        const val REASON_RECHECK = "recheck"
    }
}
