package com.raulshma.lenscast.companion.console

import android.util.Log
import androidx.media3.common.Player
import com.raulshma.lenscast.companion.client.LenscastApiClient
import com.raulshma.lenscast.companion.playback.HlsSession
import com.raulshma.lenscast.companion.playback.MjpegPlayer
import com.raulshma.lenscast.companion.playback.MjpegState
import com.raulshma.lenscast.companion.playback.PlaybackRung
import com.raulshma.lenscast.companion.playback.PlayerLadder
import com.raulshma.lenscast.companion.playback.RetryBudget
import com.raulshma.lenscast.companion.playback.WhepState
import com.raulshma.lenscast.companion.playback.WhepViewer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * The remote console's playback choreography: the WHEP → HLS → MJPEG ladder
 * driver extracted verbatim from `DeviceConsoleViewModel` (the live tab's
 * logic — demote chains, the terminal-rung generation-stamped auto-retry,
 * the HLS `STATE_ENDED` demote, and [stopRungs]' release order all moved
 * unchanged; the generation/demote interleavings are the risky edges and
 * are preserved line-for-line).
 *
 * The controller owns the three rung sessions and the published ladder
 * state; the ViewModel only delegates its concrete playback surface
 * (`playback` / `hlsPlayer` / `whepViewer` / `onCycleRung` /
 * `detachWhepSurface`) to here, so the preview stage is untouched. The
 * rung factories are ctor-injected with their production signatures, the
 * client resolves per (re)start through [clientResolver] (a transport
 * switch rebuilds the session's client in place), and [isActive] is the
 * owner's composition-visibility verdict re-read at every failure/retry —
 * the demote gate and the terminal retry both stand down while inactive.
 *
 * The listen/talkback lanes are deliberately NOT here: they stay on the
 * ViewModel, which owns the mic gate and the audio scope.
 */
class ConsolePlaybackController(
    /** The ladder decision math (WHEP → HLS → MJPEG, cooldowns). */
    private val ladder: PlayerLadder,
    private val whepFactory: (LenscastApiClient) -> WhepViewer,
    private val hlsFactory: (LenscastApiClient) -> HlsSession,
    private val mjpegFactory: (LenscastApiClient) -> MjpegPlayer,
    /** The observation/retry lanes' home (the owner's scope). */
    private val scope: CoroutineScope,
    /** The terminal-retry pacing seam (tests gate it; production sleeps). */
    private val pauseMs: suspend (Long) -> Unit,
    /** The owner's composition-visibility verdict, re-read per failure/retry. */
    private val isActive: () -> Boolean,
    /** The client every rung (re)start resolves through, per call. */
    private val clientResolver: () -> LenscastApiClient?,
) {

    private val _playback = MutableStateFlow(ConsolePlayback(rung = ladder.current))
    val playback: StateFlow<ConsolePlayback> = _playback.asStateFlow()

    /** The active HLS player, for the preview stage's PlayerView host (null off the HLS rung). */
    private val _hlsPlayer = MutableStateFlow<Player?>(null)
    val hlsPlayer: StateFlow<Player?> = _hlsPlayer.asStateFlow()

    /** Serializes demote→restart chains so error bursts cannot double-demote. */
    private val demoteGate = AtomicBoolean(false)

    private var observation: Job? = null
    private var frameMirror: Job? = null
    private var activeWhep: WhepViewer? = null
    private var activeHls: HlsSession? = null
    private var activeMjpeg: MjpegPlayer? = null

    /**
     * The active WHEP viewer, published for the preview stage's renderer
     * binding. The controller never retains the render surface itself: the
     * renderer is created, bound and released by the stage for its own
     * composition lifecycle — the stage re-binds through this flow whenever
     * a rung (re)start produces a new viewer, and detaches through
     * [detachWhepSurface] before it releases the renderer.
     */
    private val _whepViewer = MutableStateFlow<WhepViewer?>(null)
    val whepViewer: StateFlow<WhepViewer?> = _whepViewer.asStateFlow()

    /**
     * The playback generation: bumped by every [startActiveRung] (each call
     * replaces the playing session). Delayed restarts — the terminal-rung
     * auto-retry — stamp it, so a retry that fires against a playback
     * REPLACED mid-pause (a user cycle, a reconnect re-run) stands down
     * instead of restarting the later session.
     */
    private val playbackGeneration = AtomicLong(0)

    /**
     * A playback session (re)start: re-promote to the best eligible rung
     * from the top of the ladder (cooldowns honored), then start it. The
     * owner's activation and reconnect edges call this.
     */
    private var fixedRung: PlaybackRung? = null

    fun start(preferred: PlaybackRung? = null) {
        fixedRung = preferred
        ladder.reset(preferred ?: PlaybackRung.WHEP)
        startActiveRung()
    }

    /** The manual toggle: one rung down, wrapping MJPEG → WHEP, cooldown-blind. */
    fun cycle() {
        if (clientResolver() == null) return
        ladder.cycle()
        Log.i(TAG, "onCycleRung → ${ladder.current}")
        startActiveRung()
    }

    /**
     * Stops every rung (the owner's deactivation/dispose edge). The
     * release order is [stopRungs]' — observation/frame-mirror jobs first,
     * then WHEP stop, HLS listener-remove + release, MJPEG stop — and the
     * owner calls this exactly where it called the inline `stopRungs`, so
     * the ordering against dispose (session freeze/stop, scope cancel)
     * is unchanged.
     */
    fun stopAll() {
        stopRungs()
    }

    /** Detaches the active WHEP viewer's render sink — the preview stage's teardown seam. */
    fun detachWhepSurface() {
        activeWhep?.detachRenderer()
    }

    /**
     * Starts playback on the ladder's current rung, stopping whatever ran.
     * [preserveFailureReason] carries the failed rung's reason across the
     * replacement so the fallback's CONNECTING beats keep showing WHY the
     * ladder fell; an independent attempt (default) starts clean.
     */
    private fun startActiveRung(preserveFailureReason: Boolean = false) {
        val client = clientResolver() ?: return
        Log.i(TAG, "startActiveRung → ${ladder.current}")
        playbackGeneration.incrementAndGet()
        stopRungs(preserveFailureReason)
        when (val rung = ladder.current) {
            PlaybackRung.WHEP -> {
                val viewer = whepFactory(client)
                activeWhep = viewer
                _whepViewer.value = viewer
                observation = scope.launch {
                    viewer.state.collect { state ->
                        if (activeWhep !== viewer || ladder.current != PlaybackRung.WHEP) return@collect
                        when (state) {
                            is WhepState.Connecting -> setRungPhase(rung, RungPhase.CONNECTING)
                            is WhepState.Live -> setRungPhase(rung, RungPhase.LIVE)
                            is WhepState.Failed -> {
                                Log.w(TAG, "WHEP rung failed: ${state.reason}")
                                setRungPhase(rung, RungPhase.FAILED, state.reason)
                                onRungFailed()
                            }
                            is WhepState.Idle -> Unit
                        }
                    }
                }
                // The render surface rides the stage's binding (it attaches
                // through the whepViewer flow for this composition's
                // lifecycle) — the viewer starts surface-less here.
                viewer.start()
            }
            PlaybackRung.HLS -> {
                val created = runCatching { hlsFactory(client) }
                created.onSuccess { hls ->
                    activeHls = hls
                    _hlsPlayer.value = hls.player
                    hls.player.addListener(hlsPhaseListener)
                    observation = scope.launch {
                        hls.errors.collect { error ->
                            if (activeHls === hls && ladder.current == PlaybackRung.HLS) {
                                setRungPhase(rung, RungPhase.FAILED, error.message)
                                onRungFailed()
                            }
                        }
                    }
                }.onFailure {
                    // Player construction failed (e.g. codec/datasource) — a
                    // rung failure like any other: demote. The exception
                    // rides the log: a silent swallow here strands a device
                    // on the terminal rung with no trace of why.
                    Log.w(TAG, "HLS factory failed: $it")
                    setRungPhase(rung, RungPhase.FAILED, it.message)
                    onRungFailed()
                    return
                }
            }
            PlaybackRung.MJPEG -> {
                val player = mjpegFactory(client)
                activeMjpeg = player
                observation = scope.launch {
                    player.state.collect { state ->
                        if (activeMjpeg !== player || ladder.current != PlaybackRung.MJPEG) return@collect
                        when (state) {
                            is MjpegState.Connecting ->
                                setRungPhase(rung, RungPhase.CONNECTING)
                            is MjpegState.Live ->
                                setRungPhase(rung, RungPhase.LIVE)
                            is MjpegState.Failed -> {
                                setRungPhase(rung, RungPhase.FAILED, state.reason)
                                onRungFailed()
                            }
                            is MjpegState.Idle -> Unit
                        }
                    }
                }
                launchFrameMirror(player)
                player.start()
            }
        }
        publishRung()
    }

    /**
     * Mirrors the active MJPEG rung's decoded frames into the playback state
     * — a separate job so the phase collector stays small; cancelled with
     * the rung via [stopRungs].
     */
    private fun launchFrameMirror(player: MjpegPlayer) {
        frameMirror?.cancel()
        frameMirror = scope.launch {
            player.frame.collect { frame ->
                if (activeMjpeg === player && ladder.current == PlaybackRung.MJPEG) {
                    _playback.value = _playback.value.copy(mjpegFrame = frame)
                }
            }
        }
    }

    /**
     * The HLS player's phase beats: READY+playing = LIVE, everything else
     * connecting — except a clean STATE_ENDED, which is a dead rung and
     * demotes like any failure ([updateHlsPhase]).
     */
    private val hlsPhaseListener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            updateHlsPhase()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            updateHlsPhase()
        }
    }

    private fun updateHlsPhase() {
        val hls = activeHls ?: return
        if (ladder.current != PlaybackRung.HLS) return
        val player = hls.player
        if (player.playbackState == Player.STATE_ENDED) {
            // The live window closed cleanly (the device stopped streaming):
            // neither onPlayerError nor the BUFFERING-only stall watchdog
            // fires on a clean end, and the session never restarts itself —
            // mapped as CONNECTING this rung would sit on "Connecting…"
            // forever. Route it into the same demote the error lane uses.
            setRungPhase(PlaybackRung.HLS, RungPhase.FAILED, "HLS stream ended")
            onRungFailed()
            return
        }
        val phase = if (player.playbackState == Player.STATE_READY && player.isPlaying) {
            RungPhase.LIVE
        } else {
            RungPhase.CONNECTING
        }
        setRungPhase(PlaybackRung.HLS, phase)
    }

    /**
     * One rung failure: demote and restart on the next rung; at the terminal
     * rung (demote is a no-op) schedule the web's slow auto-retry so the
     * stream never sticks. The gate collapses an error burst into one chain.
     */
    private fun onRungFailed() {
        if (!isActive()) return
        if (!demoteGate.compareAndSet(false, true)) return
        try {
            val before = ladder.current
            if (fixedRung == null) ladder.demote()
            Log.w(TAG, "onRungFailed: $before → ${ladder.current}")
            if (ladder.current == before) {
                // Terminal rung: schedule the slow auto-retry, stamped with
                // the playback generation. The active-rung check alone can
                // not distinguish sessions (a user cycle or a reconnect
                // re-run can land back on the same rung with a NEW player
                // session) — only the session that actually failed may
                // restart, and any playback replacement bumps the generation.
                val generation = playbackGeneration.get()
                scope.launch {
                    pauseMs(RetryBudget.MAX_EXHAUSTED_RETRY_MS)
                    if (isActive() && playbackGeneration.get() == generation) {
                        startActiveRung(preserveFailureReason = true)
                    }
                }
            } else {
                // The restart runs with the gate OPEN: startActiveRung can hit
                // a synchronous construction failure (HLS on a player-less
                // device) whose handler re-enters here and must demote onward
                // — holding the gate would swallow the nested demote and
                // strand the chain one rung short of the terminal one.
                demoteGate.set(false)
                // The demoted restart carries the failure reason: the next
                // rung's CONNECTING phase must keep showing WHY the ladder
                // fell (only LIVE or an independent attempt clears it).
                startActiveRung(preserveFailureReason = true)
            }
        } finally {
            demoteGate.set(false)
        }
    }

    private fun stopRungs(preserveFailureReason: Boolean = false) {
        observation?.cancel()
        observation = null
        frameMirror?.cancel()
        frameMirror = null
        activeWhep?.stop()
        activeWhep = null
        _whepViewer.value = null
        activeHls?.let { hls ->
            runCatching { hls.player.removeListener(hlsPhaseListener) }
            runCatching { hls.release() }
        }
        activeHls = null
        _hlsPlayer.value = null
        activeMjpeg?.stop()
        activeMjpeg = null
        _playback.value = ConsolePlayback(
            rung = ladder.current,
            failureReason = if (preserveFailureReason) _playback.value.failureReason else null,
        )
    }

    private fun publishRung() {
        _playback.value = _playback.value.copy(rung = ladder.current, mjpegFrame = null)
    }

    /**
     * Writes a phase only while the reported rung is still the ladder's
     * current one. A phase without an explicit reason keeps the previous
     * one — the fallback's CONNECTING beats must not erase the failed
     * rung's WHY; LIVE always clears it.
     */
    private fun setRungPhase(rung: PlaybackRung, phase: RungPhase, failureReason: String? = null) {
        if (rung != ladder.current) return
        _playback.value = _playback.value.copy(
            rung = rung,
            phase = phase,
            failureReason = when {
                phase == RungPhase.LIVE -> null
                failureReason != null -> failureReason
                else -> _playback.value.failureReason
            },
            mjpegFrame = if (rung != PlaybackRung.MJPEG) null else _playback.value.mjpegFrame,
        )
    }

    private companion object {
        const val TAG = "DeviceConsole"
    }
}
