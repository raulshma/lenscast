package com.raulshma.lenscast.streaming

/** Immutable speaker gate. Deadlines use elapsed realtime, including device sleep. */
sealed interface TalkbackPhase {
    val untilMs: Long
    data object Idle : TalkbackPhase { override val untilMs = 0L }
    data class Clip(override val untilMs: Long) : TalkbackPhase
    data class Held(val owner: Long, override val untilMs: Long) : TalkbackPhase
}

object TalkbackPolicy {
    const val HELD_INACTIVITY_TIMEOUT_MS = 3_000L
    const val RELEASE_TAIL_MS = 150L
    const val HTTP_HOLD_MS = 800L

    fun shouldDropMic(phase: TalkbackPhase, nowMs: Long): Boolean = nowMs < phase.untilMs

    /** Null owner denotes an HTTP clip. A live WS hold has exclusive use of the speaker. */
    fun receive(phase: TalkbackPhase, owner: Long?, nowMs: Long): TalkbackPhase? {
        if (phase is TalkbackPhase.Held && nowMs < phase.untilMs && phase.owner != owner) return null
        return if (owner == null) TalkbackPhase.Clip(nowMs + HTTP_HOLD_MS)
        else TalkbackPhase.Held(owner, nowMs + HELD_INACTIVITY_TIMEOUT_MS)
    }

    /** Stop followed by close must preserve the drain tail, as must an unrelated close. */
    fun release(phase: TalkbackPhase, owner: Long, nowMs: Long): TalkbackPhase {
        if (phase !is TalkbackPhase.Held || owner != phase.owner || nowMs >= phase.untilMs) return phase
        return TalkbackPhase.Clip(nowMs + RELEASE_TAIL_MS)
    }
}
