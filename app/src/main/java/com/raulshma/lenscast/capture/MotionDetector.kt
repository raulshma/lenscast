package com.raulshma.lenscast.capture

import android.util.Log
import com.raulshma.lenscast.camera.model.MotionZone
import com.raulshma.lenscast.capture.motion.LumaGrid
import com.raulshma.lenscast.capture.motion.LumaGridSampler
import com.raulshma.lenscast.capture.motion.MotionCaptureFrame
import com.raulshma.lenscast.capture.motion.MotionDetectorPolicy
import com.raulshma.lenscast.capture.motion.MotionEpisodeFacts
import com.raulshma.lenscast.capture.motion.MotionGridPipeline
import com.raulshma.lenscast.capture.motion.MotionSampleView
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/**
 * The first-stage motion detector on the frame path: samples the newest
 * analysis frame every [MotionDetectorPolicy.SAMPLE_INTERVAL_MS], whatever the
 * stream fps, into an upright [LumaGrid] and hands each sample to a
 * [MotionGridPipeline] — the pure decision code the JVM replay harness drives.
 * Calls [onMotion] when an episode opens, synchronously on the frame thread
 * (the caller dispatches), with the strongest changed cell's luma distance,
 * the zones the episode started in, and the episode's facts as it opened.
 * Disabled by default.
 *
 * The diagnostics read back through [latestSample], [sampleAgeMs] and
 * [rebaseCount]: what the latest sample showed, for the live overlay and the
 * session that times itself on it, and the process's re-baseline count.
 *
 * [zones] are picture-space and address the upright grid directly, so nothing
 * is remapped: the frame thread notices a new list or a new [rotation] on its
 * next sample. A rotation change (or a new frame size) re-seeds, since the
 * grid may change shape; [reset] asks for a re-seed and takes effect on the
 * next sample, as does the way in from disabled.
 *
 * The frame thread owns the sampling state; [enabled], [sensitivity], [zones],
 * [rotation] and [captureSink] are the cross-thread writes, and [episodeActive]
 * the cross-thread read — whether an episode is open right now.
 */
class MotionDetector(
    private val onMotion: (delta: Double, zones: List<String>, facts: MotionEpisodeFacts) -> Unit,
    private val elapsedMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {

    /**
     * The way in from disabled re-seeds — the frame under the lens becomes
     * the new scene — so that motion already under way when the switch lands
     * is reported once, from its own baseline: an episode a [captureSink] saw
     * open while nothing was reported would otherwise stay open, and its
     * motion would go unreported. A re-applied `true` changes nothing: the
     * Settings Applier writes it for a sensitivity or zones change too, and
     * that must not blind the detector or forget an open episode.
     */
    @Volatile var enabled: Boolean = false
        set(value) {
            val wasOn = field
            field = value
            if (!value) episodeOpen = false
            if (value && !wasOn) reset()
        }

    /**
     * Whether a motion episode is open and still being sampled — what the ML
     * gate asks before it looks again at a scene it suppressed ("while the
     * motion lasts"). The frame thread publishes it per sample; it reads
     * false whenever detection is off, the frame thread re-seeded, or no
     * sample landed within [MotionDetectorPolicy.GAP_RESEED_MS] (a stopped
     * camera) — the gap after which the detector itself lets an episode go.
     */
    val episodeActive: Boolean
        get() = episodeOpen &&
            lastSampleMs != NO_SAMPLE &&
            elapsedMs() - lastSampleMs < MotionDetectorPolicy.GAP_RESEED_MS

    /** 0 (deaf) .. 1 (eager); see [MotionDetectorPolicy.minAreaCells]. */
    @Volatile var sensitivity: Float = MotionDetectorPolicy.DEFAULT_SENSITIVITY

    /** The enabled zones in picture space, as persisted. */
    @Volatile var zones: List<MotionZone> = emptyList()

    /**
     * The clockwise degrees the sensor frame is rotated by on its way to the
     * upright picture (0/90/180/270). Written per frame by the frame path;
     * an unchanged write costs nothing.
     */
    @Volatile var rotation: Int = 0

    /**
     * Sees every sampled frame while set (the capture route's recorder);
     * called on the frame thread with live buffers. With a sink installed the
     * detector keeps sampling even while [enabled] is false — a capture of a
     * scene is useful before detection is switched on — but never reports.
     */
    @Volatile var captureSink: ((MotionCaptureFrame) -> Unit)? = null

    private val pipeline = MotionGridPipeline()

    @Volatile private var resetRequested = false
    private val rebindSeq = AtomicInteger(0)
    private var handledRebindSeq = 0
    private var settleUntilMs: Long = NO_SAMPLE

    // Published for other threads: whether an episode is open, and when the
    // last sample landed ([episodeActive] reads both).
    @Volatile private var episodeOpen = false
    @Volatile private var lastSampleMs: Long = NO_SAMPLE

    /** The latest sample as the diagnostics read it; null until the first one. */
    @Volatile private var latest: MotionSampleView? = null

    /** Samples so far that re-seeded both backgrounds; read from other threads. */
    @Volatile private var rebaselines = 0L

    // Frame-thread state.
    private var grid: LumaGrid? = null
    private var gridWidth = 0
    private var gridHeight = 0
    private var gridRotation = 0

    /** The running peak of the latest episode's changed cells; see [MotionSampleView.episodePeakCells]. */
    private var episodePeakCells = 0

    fun feed(yuv: ByteArray, width: Int, height: Int, nowMs: Long = elapsedMs()) {
        val sink = captureSink
        if (!enabled && sink == null) return
        try {
            val last = lastSampleMs
            if (last != NO_SAMPLE && nowMs - last < MotionDetectorPolicy.SAMPLE_INTERVAL_MS) return
            val currentRebindSeq = rebindSeq.get()
            if (currentRebindSeq != handledRebindSeq) {
                handledRebindSeq = currentRebindSeq
                settleUntilMs = nowMs + MotionDetectorPolicy.REBIND_SETTLE_MS
                resetRequested = false
                reseed()
            } else if (resetRequested) {
                resetRequested = false
                reseed()
            }
            val settling = settleUntilMs != NO_SAMPLE && nowMs < settleUntilMs
            if (settling) {
                // Re-seed every sample while AE/AWB settle so normal diffing
                // starts from the settled scene rather than a stale first frame.
                reseed()
            } else {
                settleUntilMs = NO_SAMPLE
            }
            val rotation = this.rotation
            var target = grid
            if (target == null || gridWidth != width || gridHeight != height || gridRotation != rotation) {
                gridWidth = width
                gridHeight = height
                gridRotation = rotation
                target = LumaGridSampler.sample(yuv, width, height, rotation)
                grid = target
                reseed()
            } else {
                LumaGridSampler.sample(yuv, width, height, rotation, target)
            }
            pipeline.setSensitivity(sensitivity)
            pipeline.setZones(zones)
            val sample = pipeline.process(target, nowMs)
            lastSampleMs = nowMs
            // Published before the episode is reported, so a listener that
            // asks (the ML gate) finds the episode it was just told about.
            episodeOpen = enabled && pipeline.active
            sink?.invoke(MotionCaptureFrame(yuv, width, height, rotation, target, sample, nowMs))
            if (sample.rebaselined && !settling) rebaselines++
            // The episode's peak runs while the episode is sampled and stays
            // with it once it is over; the next episode starts its own.
            if (sample.started) {
                episodePeakCells = sample.changedCells
            } else if (sample.active || sample.ended) {
                episodePeakCells = maxOf(episodePeakCells, sample.changedCells)
            }
            // A copy of the mask: the pipeline's is borrowed, and this one is read after the fact.
            latest = MotionSampleView(
                atMs = nowMs,
                cols = target.cols,
                rows = target.rows,
                changed = sample.changed.copyOf(),
                changedCells = sample.changedCells,
                totalChangedCells = sample.totalChangedCells,
                threshold = sample.threshold,
                minAreaCells = pipeline.minAreaCells(),
                hit = sample.hit,
                active = pipeline.active,
                episodePeakCells = episodePeakCells,
            )
            if (sample.started) {
                Log.d(
                    TAG,
                    "Motion episode started (changed=${sample.changedCells}/${pipeline.minAreaCells()}, " +
                        "threshold=${format(sample.threshold)}, peak=${format(sample.peakDelta)}, zones=${sample.zones})",
                )
                if (enabled) {
                    onMotion(
                        sample.peakDelta.toDouble(),
                        sample.zones,
                        MotionEpisodeFacts(sample.changedCells, sample.threshold),
                    )
                }
            } else if (sample.ended) {
                Log.d(TAG, "Motion episode ended")
            }
        } catch (e: Exception) {
            Log.w(TAG, "Motion feed failed", e)
        }
    }

    /** The latest sample, for the live overlay and the session that times itself on it; null until the first one. */
    fun latestSample(): MotionSampleView? = latest

    /**
     * How long ago the latest sample landed, on the detector's clock — the
     * overlay's staleness verdict. Null until the first sample.
     */
    fun sampleAgeMs(): Long? = latest?.let { elapsedMs() - it.atMs }

    /** Samples so far that re-seeded both backgrounds: most of the grid changed at once. */
    fun rebaseCount(): Long = rebaselines

    /** Forgets the backgrounds and any open episode; the next sample re-seeds. */
    fun reset() {
        resetRequested = true
        episodeOpen = false
    }

    /**
     * Marks a Camera2 session rebind (recording bind/unbind, lens switch,
     * preview rebind): clears any open episode immediately and keeps the
     * backgrounds re-seeding across [MotionDetectorPolicy.REBIND_SETTLE_MS]
     * from the first post-rebind sample so AE/AWB startup transients cannot
     * trigger false motion.
     */
    fun onCameraRebind() {
        rebindSeq.incrementAndGet()
        episodeOpen = false
    }

    private fun reseed() {
        pipeline.reset()
    }

    private fun format(value: Float): String = String.format(Locale.US, "%.1f", value)

    private companion object {
        private const val TAG = "MotionDetector"
        private const val NO_SAMPLE = Long.MIN_VALUE
    }
}
