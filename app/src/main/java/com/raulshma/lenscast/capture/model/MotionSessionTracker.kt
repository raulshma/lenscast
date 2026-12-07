package com.raulshma.lenscast.capture.model

import com.raulshma.lenscast.core.EventKind

/**
 * A motion *session*: the span in which recurring motion is one event. Pure
 * and single-threaded by contract — the Detection Coordinator owns one and
 * runs every transition under its lock, the way it does the gate's; the
 * clocks, the timers, the recorder, and the dispatch stay with it.
 *
 * A session opens on the first motion that becomes an event and alerts once.
 * It then stays open while motion recurs within the quiet time, and the
 * episodes inside it are that event's motion: no second alert, no second log
 * entry. When the quiet time has passed since the last motion the session
 * trusts, it closes.
 *
 * An episode is reported once, when it opens, and may then run for minutes:
 * while it is still being sampled the coordinator reports it as ongoing
 * ([onOngoing]), which counts as motion arriving now. Motion the session
 * trusts holds it, as an arrival would; motion the gate has not verified
 * moves the clip only.
 *
 * With the gate off every episode is trusted, so each arrival restarts the
 * quiet time. With the gate on only a pass is trusted: an episode arriving
 * inside the session is motion the gate has not verified, so it moves the
 * clip but not the close deadline. At the deadline, unverified motion gets
 * the scene one look ([Step.Check]; the verdict comes back through
 * [onChecked]) — a pass holds the session for another quiet time, a miss
 * closes it, and the gate's own re-check may open a new session later.
 *
 * The clip follows the motion rather than the session: it starts when the
 * session opens and runs until the post-roll after the last motion, in
 * segments of at most [CLIP_SEGMENT_MAX_MS] that roll over while motion
 * continues ([onClipEnded]). It is a property of the recorder that it can
 * only be one recording, so the tracker keeps one clip and lists it on every
 * event it belongs to — a session that opens while the previous one's clip
 * is still running adopts it.
 *
 * Every timer the tracker books carries a generation: one that fires after
 * it was superseded is recognised and does nothing.
 */
internal class MotionSessionTracker(private val newEventId: () -> String) {

    /** The two durations a session runs by, read off the store at every step. */
    data class Timing(val quietMs: Long, val postRollMs: Long)

    /** A timer the coordinator keeps for the open session. */
    data class Due(val atMs: Long, val generation: Long)

    /** What a step wants done with the clip, before anything else the step asks. */
    sealed interface ClipCommand {
        /** Start a segment [seconds] long that ends at [stopAtMs]. */
        data class Start(val seconds: Int, val stopAtMs: Long, val isRollover: Boolean = false) : ClipCommand

        /** The live segment runs on until [stopAtMs]. */
        data class Extend(val stopAtMs: Long) : ClipCommand
    }

    /** What the coordinator does next. */
    sealed interface Step {
        /**
         * A session opened on [eventId] for [episode]: it alerts once. [clip]
         * starts or adopts its clip; null when the recorder was taken, and
         * [hasClip] says which it was.
         */
        data class Opened(
            val eventId: String,
            val kind: EventKind,
            val episode: MotionGateTracker.Episode,
            val clip: ClipCommand?,
        ) : Step

        /** Motion inside the open session: nothing to alert. [clip] keeps the clip running, or starts one it lost. */
        data class Held(val clip: ClipCommand?) : Step

        /**
         * The session on [eventId] ended. [stopClip] when it must not run out
         * its post-roll. [durationMs] is first motion to last, and
         * [peakChangedCells] the most changed cells any of its episodes showed
         * (null when none reported a count): what the event says about itself
         * once it is over.
         */
        data class Closed(
            val eventId: String,
            val kind: EventKind,
            val stopClip: Boolean,
            val durationMs: Long,
            val peakChangedCells: Int?,
        ) : Step

        /** Unverified motion kept the session past its quiet time: the scene gets one look for [episode]. */
        data class Check(val episode: MotionGateTracker.Episode) : Step

        /** The [kind] sensor's state goes out again, so the broker's side of the session does not time out. */
        data class Refresh(val kind: EventKind) : Step

        /** Nothing to do: no session is open, or the timer was superseded. */
        data object None : Step
    }

    private class Session(
        val eventId: String,
        val kind: EventKind,
        /** When the motion that opened it began, as the coordinator heard it: the session's duration counts from here. */
        val openedAtMs: Long,
        /** The last motion the gate passed; with the gate off, every arrival counts as passed. */
        var lastPassedMs: Long,
        /** The last motion episode, verified or not. */
        var lastArrivalMs: Long,
        /** The latest episode, for the look the quiet time may ask for. */
        var episode: MotionGateTracker.Episode,
        var close: Due,
        /** Whether the look the close deadline asked for is still under way: the deadline is handed over once. */
        var checkOutstanding: Boolean = false,
        /** The most changed cells an episode of this session showed, when any reported a count. */
        var peakChangedCells: Int? = null,
    )

    private class Clip(
        /** The events this clip is listed on: the session that started it and any that adopted it. */
        val eventIds: MutableList<String>,
        val startedAtMs: Long,
        var stopAtMs: Long,
    )

    private var session: Session? = null
    private var clip: Clip? = null
    private var refresh: Due? = null
    private var generation = 0L

    val isOpen: Boolean get() = session != null

    /** The close deadline of the open session, if its last booking was later than anything superseded. */
    val closeDue: Due? get() = session?.close

    /** The next state refresh while a session is open. */
    val refreshDue: Due? get() = refresh

    /** Whether [eventId] is listed on the clip, running or starting. */
    fun hasClip(eventId: String): Boolean = clip?.eventIds?.contains(eventId) == true

    /** The events the live clip belongs to, oldest first. */
    fun clipEventIds(): List<String> = clip?.eventIds?.toList() ?: emptyList()

    /**
     * A motion episode arrived. Inside an open session it is that event's
     * motion — it holds the session and moves the clip — and [Step.None]
     * otherwise, leaving the episode to the admission and the gate.
     */
    fun onMotion(nowMs: Long, timing: Timing, gateOn: Boolean, episode: MotionGateTracker.Episode): Step {
        val open = session ?: return Step.None
        open.lastArrivalMs = nowMs
        open.episode = episode
        notePeak(episode.facts?.changedCells)
        if (!gateOn) {
            open.lastPassedMs = nowMs
            open.close = due(nowMs + timing.quietMs)
        }
        return Step.Held(touchClip(nowMs, timing, open.eventId))
    }

    /**
     * The latest episode is still being sampled: the motion has not stopped,
     * it has merely not started again. It counts as motion arriving now —
     * trusted while no episode came in since the last pass (the one running
     * is the passed one), which holds the session as well as the clip; an
     * episode the gate has not verified moves the clip only, as its arrival
     * did. [peakChangedCells] is the running peak of that episode, when the
     * detector reports one. [Step.None] with no session open.
     */
    fun onOngoing(nowMs: Long, timing: Timing, gateOn: Boolean, peakChangedCells: Int? = null): Step {
        val open = session ?: return Step.None
        notePeak(peakChangedCells)
        val verified = open.lastArrivalMs <= open.lastPassedMs
        open.lastArrivalMs = nowMs
        if (!gateOn || verified) {
            open.lastPassedMs = nowMs
            open.close = due(nowMs + timing.quietMs)
        }
        return Step.Held(touchClip(nowMs, timing, open.eventId))
    }

    /**
     * An episode showed this many changed cells at its most: the session's
     * event says so once it is over. For the heartbeat's last tick, the one
     * that finds the episode over — [onOngoing] never hears from it.
     */
    fun notePeak(peakChangedCells: Int?) {
        if (peakChangedCells == null) return
        val open = session ?: return
        open.peakChangedCells = maxOf(open.peakChangedCells ?: 0, peakChangedCells)
    }

    /**
     * Motion became an event: the gate passed an episode, or the gate is off.
     * No session open, one opens. One already open — a look that passed at
     * the quiet deadline — is held instead, never alerted twice.
     */
    fun onPassed(nowMs: Long, timing: Timing, kind: EventKind, episode: MotionGateTracker.Episode): Step {
        val open = session
        if (open != null) {
            open.episode = episode
            notePeak(episode.facts?.changedCells)
            return onChecked(nowMs, timing, passed = true)
        }
        val fresh = Session(
            eventId = newEventId(),
            kind = kind,
            // The episode's own arrival when it is known: with the gate on,
            // the motion began before the pass that reports it.
            openedAtMs = episode.arrivedAtMs?.coerceAtMost(nowMs) ?: nowMs,
            lastPassedMs = nowMs,
            lastArrivalMs = nowMs,
            peakChangedCells = episode.facts?.changedCells,
            episode = episode,
            close = due(nowMs + timing.quietMs),
        )
        session = fresh
        refresh = due(nowMs + ON_REFRESH_MS)
        return Step.Opened(fresh.eventId, kind, episode, touchClip(nowMs, timing, fresh.eventId))
    }

    /**
     * The quiet time ran out. Motion the gate has not verified is why a
     * session outlives its last pass, and with the gate on the scene gets a
     * look; otherwise the session is over. A deadline handed over again
     * while its look is under way asks for nothing twice.
     */
    fun onDeadline(due: Due, nowMs: Long, timing: Timing, gateOn: Boolean): Step {
        val open = session ?: return Step.None
        if (open.close != due || open.checkOutstanding) return Step.None
        if (open.lastArrivalMs <= open.lastPassedMs) return close(stopClip = false)
        if (gateOn) {
            open.checkOutstanding = true
            return Step.Check(open.episode)
        }
        // The gate went off after that motion arrived: ungated, it counts —
        // the session runs a quiet time on from it.
        open.lastPassedMs = open.lastArrivalMs
        open.close = due(open.lastArrivalMs + timing.quietMs)
        return Step.Held(null)
    }

    /**
     * The look's verdict on the unverified motion: a pass trusts the scene
     * as it is now and holds the session another quiet time; a miss ends it.
     */
    fun onChecked(nowMs: Long, timing: Timing, passed: Boolean): Step {
        val open = session ?: return Step.None
        open.checkOutstanding = false
        if (!passed) return close(stopClip = false)
        open.lastPassedMs = nowMs
        open.close = due(nowMs + timing.quietMs)
        return Step.Held(null)
    }

    /** A look missed while a session is open: the session's own check, and its verdict. */
    fun onSuppressed(): Step = close(stopClip = false)

    /** The state refresh came due while the session is still open. */
    fun onRefreshDue(due: Due, nowMs: Long): Step {
        val open = session ?: return Step.None
        if (refresh != due) return Step.None
        refresh = due(nowMs + ON_REFRESH_MS)
        return Step.Refresh(open.kind)
    }

    /**
     * The session cannot continue — motion detection went off, or the arm
     * schedule ended. It ends now, clip included: nothing is left recording
     * for an event the user disarmed.
     */
    fun closeNow(): Step = close(stopClip = true)

    /** The coordinator started the segment a step asked for. */
    fun onClipStarted(nowMs: Long, stopAtMs: Long) {
        val open = session ?: return
        clip = Clip(mutableListOf(open.eventId), startedAtMs = nowMs, stopAtMs = maxOf(stopAtMs, nowMs))
    }

    /**
     * The clip stopped — it ran out its deadline, or something cut it
     * short. A segment that ended on time rolls over while motion is still
     * being seen; anything else is the session's last clip, and the next
     * motion starts a new one.
     */
    fun onClipEnded(nowMs: Long, timing: Timing): Step {
        val live = clip ?: return Step.None
        clip = null
        val open = session ?: return Step.None
        val untilMs = open.lastArrivalMs + postRollMs(timing.postRollMs)
        if (nowMs < live.stopAtMs || untilMs <= nowMs) return Step.None
        val stopAtMs = minOf(untilMs, nowMs + CLIP_SEGMENT_MAX_MS)
        return Step.Held(ClipCommand.Start(secondsUntil(nowMs, stopAtMs), stopAtMs, isRollover = true))
    }

    private fun touchClip(nowMs: Long, timing: Timing, eventId: String): ClipCommand? {
        val live = clip ?: return ClipCommand.Start(
            seconds = secondsUntil(nowMs, nowMs + postRollMs(timing.postRollMs)),
            stopAtMs = nowMs + postRollMs(timing.postRollMs),
        )
        if (eventId !in live.eventIds) live.eventIds.add(eventId)
        // A segment never outlives its cap; the watcher rolls it over instead.
        val stopAtMs = minOf(nowMs + postRollMs(timing.postRollMs), live.startedAtMs + CLIP_SEGMENT_MAX_MS)
        if (stopAtMs <= live.stopAtMs) return null
        live.stopAtMs = stopAtMs
        return ClipCommand.Extend(stopAtMs)
    }

    private fun close(stopClip: Boolean): Step {
        val open = session ?: return Step.None
        session = null
        refresh = null
        // A clip the session leaves behind is still its event's: it ends at
        // its own deadline, the post-roll after the last motion.
        if (stopClip) clip = null
        return Step.Closed(
            eventId = open.eventId,
            kind = open.kind,
            stopClip = stopClip,
            durationMs = (open.lastArrivalMs - open.openedAtMs).coerceAtLeast(0L),
            peakChangedCells = open.peakChangedCells,
        )
    }

    private fun due(atMs: Long) = Due(atMs, ++generation)

    companion object {
        /** How often the sensor state goes out again while a session is open. */
        const val ON_REFRESH_MS = 20_000L

        /** The longest a clip segment runs before it rolls over. */
        const val CLIP_SEGMENT_MAX_MS = 180_000L

        /** A clip is never shorter than this, whatever the post-roll says. */
        const val MIN_CLIP_MS = 5_000L

        fun postRollMs(postRollMs: Long): Long = maxOf(postRollMs, MIN_CLIP_MS)

        private fun secondsUntil(fromMs: Long, toMs: Long): Int = ((toMs - fromMs + 999) / 1000).toInt()
    }
}
