package com.raulshma.lenscast.capture.motion

/**
 * What the object-detection gate has been doing with the motion it saw, read
 * off the pipeline's own counters ([MotionCounters]) — the rule behind the
 * settings row under the object-detection controls, and the web dashboard's
 * Security form (`web/src/lib/motionSuggestion.ts` is this file's twin). Pure
 * like the rest of this package: the screens only word the results.
 */

/** One thing the counters say, and the episodes it says it of. */
sealed interface MotionSuggestion {
    val count: Long

    /** Episodes that went out as alerts with no verdict of the gate's — unchecked. */
    data class NoVerdict(override val count: Long) : MotionSuggestion

    /** Episodes the gate kept off the log: two frames with nothing it alerts on scored high enough. */
    data class Suppressed(override val count: Long) : MotionSuggestion

    /** The gate ruled, and let episodes through. */
    data class Healthy(override val count: Long) : MotionSuggestion
}

/**
 * The rule over the counters, worst first. A missing verdict is the one state
 * that lets alerts out unchecked, so it leads whenever it happened; a
 * suppression is the gate working, and only worth a word when something was
 * in fact kept back — the two are independent and may both be said. With
 * neither, a pass says all is well, and until the gate has ruled on anything
 * (motion off, or a quiet scene since the app started) there is nothing to
 * say. Null counters — no answer yet — say nothing either.
 */
object MotionSuggestionPolicy {
    fun suggest(counters: MotionCounters?): List<MotionSuggestion> {
        if (counters == null) return emptyList()
        val said = mutableListOf<MotionSuggestion>()
        if (counters.gateNoVerdict > 0) said += MotionSuggestion.NoVerdict(counters.gateNoVerdict)
        if (counters.gateSuppressed > 0) said += MotionSuggestion.Suppressed(counters.gateSuppressed)
        if (said.isEmpty() && counters.gatePassed > 0) said += MotionSuggestion.Healthy(counters.gatePassed)
        return said
    }
}
