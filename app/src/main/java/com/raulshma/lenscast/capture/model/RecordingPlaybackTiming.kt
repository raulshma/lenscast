package com.raulshma.lenscast.capture.model

/**
 * The pure estimate behind a finished recording's playback origin (issue
 * #50): which wall-clock instant the file's first frame belongs to, the
 * measured duration to pair with it, and how far that mapping can be
 * trusted. The take session samples both clocks (wall time and elapsed
 * realtime) at the CameraX Start event and again at Finalize, and passes
 * the recorder's own recorded duration through; this policy folds the
 * samples into one verdict so the arithmetic is JVM-tested instead of
 * spread through the finalize ladder.
 *
 * The estimate is deliberately conservative. The Start-event wall stamp is
 * the origin candidate — it is the closest observable to the first frame,
 * taken at the same callback that reports the recording live — and the
 * span is `verified` only when the clocks agree across the take: the
 * wall-clock span and the elapsed-realtime span must match (a wall step,
 * a stall, or a backward jump mid-take breaks the mapping from an
 * event's detection stamp to a file offset), and the recorder's duration
 * must agree with the elapsed span within the finalize-callback lag. Any
 * disagreement downgrades to `approx`: the segment still draws a bar and
 * events inside it stay visible, but no marker resolves a precise jump
 * into it (see Recording Marker Resolver). A callback timestamp alone
 * does not prove first-frame time — `verified` here means "no observable
 * clock discontinuity across this take", tiered for the device study in
 * docs/research/issue-50.md to confirm or tighten.
 */
object RecordingPlaybackTiming {

    /** The mapping survived every cross-check available at finalize. */
    const val VERIFIED = "verified"

    /** An origin exists, but a cross-check failed (or a sample is missing). */
    const val APPROX = "approx"

    /**
     * How far the wall span and the elapsed span of one take may disagree
     * before the mapping reads as clock-discontinuous. Two seconds absorbs
     * callback scheduling jitter without letting a real wall step (NTP
     * correction, user clock change) pass as verified.
     */
    const val CLOCK_TOLERANCE_MS = 2_000L

    /**
     * How far the recorder's measured duration may trail the elapsed span
     * (the Finalize callback lands after the last frame, and an encrypted
     * promotion's IO time never enters either span — the samples are taken
     * at the event, before promotion). Five seconds is finalize lag, not
     * clock trouble; a larger gap means the recorder and the clocks tell
     * different stories about the same take.
     */
    const val DURATION_TOLERANCE_MS = 5_000L

    /** The folded verdict: what to stamp on the history entry. */
    data class Estimate(
        /** Wall-clock origin of the file's first frame, or null when no sample names one. */
        val playbackStartMs: Long?,
        /** Measured duration paired with the origin; 0 only when nothing measured the take. */
        val durationMs: Long,
        /** [VERIFIED] or [APPROX]; null exactly when [playbackStartMs] is null. */
        val timingQuality: String?,
        /** Whether the take's audio-enabled path was taken; null when the caller never established it. */
        val hasAudio: Boolean?,
    )

    /**
     * Fold one take's samples. [startEventWallMs]/[startEventElapsedMs]
     * are the paired clocks at the CameraX Start event (null when the
     * event never arrived — the start failed after prepare, or the take
     * retired mid-drain); [finalizeWallMs]/[finalizeElapsedMs] the pair at
     * Finalize; [recordedDurationMs] the recorder's
     * `RecordingStats.getRecordedDurationNanos()` in milliseconds, when
     * the Finalize event carried statistics.
     *
     * Duration priority: the recorder's measurement, else the elapsed
     * span (immune to wall steps), else the wall span. Origin priority:
     * the Start-event wall stamp, else the finalize wall stamp minus the
     * duration (the best reconstruction left when Start never fired).
     */
    fun estimate(
        startEventWallMs: Long?,
        startEventElapsedMs: Long?,
        finalizeWallMs: Long,
        finalizeElapsedMs: Long,
        recordedDurationMs: Long?,
        audioTrackEnabled: Boolean?,
    ): Estimate {
        val elapsedSpanMs = if (startEventElapsedMs != null) {
            (finalizeElapsedMs - startEventElapsedMs).coerceAtLeast(0L)
        } else {
            null
        }
        val wallSpanMs = if (startEventWallMs != null) {
            finalizeWallMs - startEventWallMs
        } else {
            null
        }
        val durationMs = recordedDurationMs?.takeIf { it > 0 }
            ?: elapsedSpanMs?.takeIf { it > 0 }
            ?: wallSpanMs?.takeIf { it > 0 }
            ?: 0L
        val playbackStartMs = startEventWallMs ?: finalizeWallMs.takeIf { durationMs > 0 }
            ?.let { it - durationMs }

        val clockStable = elapsedSpanMs != null && wallSpanMs != null &&
            kotlin.math.abs(wallSpanMs - elapsedSpanMs) <= CLOCK_TOLERANCE_MS
        val durationConsistent = recordedDurationMs == null || elapsedSpanMs == null ||
            kotlin.math.abs(elapsedSpanMs - recordedDurationMs) <= DURATION_TOLERANCE_MS

        val quality = when {
            playbackStartMs == null -> null
            startEventWallMs != null && durationMs > 0 && clockStable && durationConsistent -> VERIFIED
            else -> APPROX
        }
        return Estimate(
            playbackStartMs = playbackStartMs,
            durationMs = durationMs,
            timingQuality = quality,
            hasAudio = audioTrackEnabled,
        )
    }
}
