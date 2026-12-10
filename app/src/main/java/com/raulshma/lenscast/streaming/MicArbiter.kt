package com.raulshma.lenscast.streaming

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The shared microphone capture behind a narrow seam: start/stop/isRunning
 * over the one [AudioStreamingManager]. The RTSP output keeps its wider
 * `RtspAudioSource` handle on the same manager; this seam is only what mic
 * arbitration drives. JVM tests substitute a fake.
 */
internal interface SharedMicCapture {
    fun start(): Boolean
    fun stop()
    fun isRunning(): Boolean
}

/** Production [SharedMicCapture]: the manager's recorder, started with the live audio config. */
internal class AudioStreamingManagerSharedMicCapture(
    private val audioStreamingManager: AudioStreamingManager,
    private val config: () -> AudioStreamingManager.Config,
) : SharedMicCapture {
    override fun start(): Boolean = audioStreamingManager.start(config())
    override fun stop() = audioStreamingManager.stop()
    override fun isRunning(): Boolean = audioStreamingManager.isRunning()
}

/**
 * The deep module behind the manager's mic application protocol: the pure
 * [MicArbitrationPolicy] verdicts were already one place; the APPLICATION of
 * them — snapshot before/after a flag mutation, the direction-dependent
 * refresh/hub ordering, the WHIP re-arm on a verdict flip, and the capture
 * handle behind [SharedMicCapture] — was repeated at every setter site.
 * This class owns that protocol plus the mutable flags
 * ([streamAudioEnabled], [recordingAudioCaptureActive]) and the three flows
 * the app runtime watches; [StreamingManager] keeps the setters as one-line
 * `update {}` delegations and supplies the facts it still owns (web/eco
 * state, the sound detector, the pre-roll arm verdict, and the output-active
 * providers) as lambdas.
 *
 * Threading: the flags are read lock-free on the frame thread (the hub's
 * audio-wanted lambdas land here per frame), so they stay atomic/volatile and
 * [update] holds NO lock across `hubRefresh` — the hub has its own state
 * lock, and the pre-extraction sites were unsynchronized the same way (the
 * applier collector and the service callbacks are the de facto serializers).
 */
internal class MicArbiter(
    private val capture: SharedMicCapture,
    private val audioConfig: () -> AudioStreamingManager.Config,
    private val buildAudioUrl: () -> String,
    @PublishedApi internal val hubRefresh: () -> Unit,
    @PublishedApi internal val whipRearm: () -> Unit,
    private val webStreamingActive: () -> Boolean,
    private val webStreamingEnabled: () -> Boolean,
    private val ecoIdleActive: () -> Boolean,
    private val soundDetectionEnabled: () -> Boolean,
    /** The pre-roll arm facts without the recording claim: audio enabled and (armed now or recording). */
    private val preRollBaseWanted: () -> Boolean,
    // Output-active providers for [microphoneTypeNeeded] — lambdas so a future
    // OutputSet can supply them without the arbiter reaching into outputs.
    private val sharedMicCapturing: () -> Boolean,
    private val rtspAudioActive: () -> Boolean,
    private val rtmpAudioActive: () -> Boolean,
    private val whipAudioActive: () -> Boolean,
) {

    // The user's stream-audio toggle — atomic because the frame path reads it
    // per frame through [streamAudioWantedNow].
    private val streamAudioEnabledFlag = AtomicBoolean(true)

    /** The stream-audio toggle; written only inside an [update] mutate block. */
    var streamAudioEnabled: Boolean
        get() = streamAudioEnabledFlag.get()
        internal set(value) {
            streamAudioEnabledFlag.set(value)
        }

    // The recording pipeline's claim on the mic — volatile because the frame
    // path reads it per frame through [streamAudioWantedNow] /
    // [preRollAudioWantedNow] and the hosted-recording claim-before-ask reads
    // [microphoneTypeNeeded] right after setting it.
    @Volatile private var recordingAudioCaptureActiveFlag = false

    /** True while a recording owns the mic; written only inside an [update] mutate block. */
    var recordingAudioCaptureActive: Boolean
        get() = recordingAudioCaptureActiveFlag
        internal set(value) {
            recordingAudioCaptureActiveFlag = value
        }

    private val _audioStreamUrl = MutableStateFlow("")
    val audioStreamUrl: StateFlow<String> = _audioStreamUrl

    private val _isAudioStreaming = MutableStateFlow(false)
    val isAudioStreaming: StateFlow<Boolean> = _isAudioStreaming

    /**
     * True while the shared mic capture runs purely for sound detection — no
     * viewer-facing audio behind it. The app runtime watches this to re-assert
     * the foreground service's MICROPHONE type, without which the OS silences
     * a headless detection capture.
     */
    private val _isDetectionMicActive = MutableStateFlow(false)
    val isDetectionMicActive: StateFlow<Boolean> = _isDetectionMicActive

    /**
     * The arbitration inputs, snapshotted from the live state — the single
     * snapshot every verdict below reads so they can never disagree. The two
     * hub-side wantedNow reads ([streamAudioWantedNow], [preRollAudioWantedNow])
     * are this snapshot's own terms, not parallel derivations.
     */
    @PublishedApi
    internal fun snapshot(): MicArbitrationPolicy.Inputs = MicArbitrationPolicy.Inputs(
        webStreamingActive = webStreamingActive(),
        webStreamingEnabled = webStreamingEnabled(),
        streamAudioEnabled = streamAudioEnabled,
        recordingAudioCaptureActive = recordingAudioCaptureActive,
        ecoIdleActive = ecoIdleActive(),
        soundDetectionEnabled = soundDetectionEnabled(),
        preRecordingWantsAudio = preRollAudioWantedNow(),
    )

    /** Viewer-facing stream audio right now: the toggle on, no recording claim, no eco drop. */
    fun streamAudioWantedNow(): Boolean =
        streamAudioEnabled && !recordingAudioCaptureActive && !ecoIdleActive()

    /** Pre-roll recording audio right now: armed/recording with its audio on, and no recording claim. */
    fun preRollAudioWantedNow(): Boolean =
        preRollBaseWanted() && !recordingAudioCaptureActive

    /** The before/after comparison [update] settles from: the policy inputs plus the live audio config. */
    @PublishedApi
    internal data class UpdateSnapshot(
        val inputs: MicArbitrationPolicy.Inputs,
        val audioConfig: AudioStreamingManager.Config,
    )

    @PublishedApi
    internal fun updateSnapshot(): UpdateSnapshot = UpdateSnapshot(snapshot(), audioConfig())

    /**
     * The application protocol every flag mutation rides: snapshot the
     * verdicts, run [mutate], then settle in the direction-dependent order
     * the pre-roll sites established. A rise — the detection hold or viewer
     * web audio flipping on — refreshes the capture first so the hub taps a
     * running recorder; a fall refreshes the hub first so it stops tapping
     * before the capture stops under it; an audio-config change with no
     * verdict flip still refreshes first (the running capture must restart
     * at the new config); no change at all only settles the hub — unless the
     * capture disagrees with the verdicts (the mic-permission-grant pickup:
     * `setStreamAudioEnabled(true)` on an already-true toggle must still
     * restart a capture its earlier start refused), which refreshes first.
     * A WHIP verdict flip re-arms a live push last, against the settled
     * capture state. [mutate] is inline-invocable: a bare `return` inside it
     * (the audio-config dedupe) leaves the enclosing setter at once and skips
     * this post-pass entirely, exactly as the inline sites did.
     *
     * [forceRefresh] preserves the two sites that refreshed unconditionally
     * before this protocol existed (`setStreamAudioEnabled`,
     * `setSoundDetection`): in the no-movement branch it refreshes even when
     * the capture agrees with the verdicts — a wedged-but-running recorder
     * must still stop+start, and a permission grant landing on an
     * already-true toggle must still pick the mic up. The rise/fall/config
     * branches already refresh, so forcing changes nothing there and the
     * direction ordering is untouched.
     */
    inline fun <T> update(forceRefresh: Boolean = false, mutate: () -> T): T {
        val before = updateSnapshot()
        val whipVerdictBefore = whipAudioAllowed()
        val result = mutate()
        val after = updateSnapshot()
        val detectionRise = !MicArbitrationPolicy.detectionWantsMic(before.inputs) &&
            MicArbitrationPolicy.detectionWantsMic(after.inputs)
        val detectionFall = MicArbitrationPolicy.detectionWantsMic(before.inputs) &&
            !MicArbitrationPolicy.detectionWantsMic(after.inputs)
        val webRise = !MicArbitrationPolicy.webAudioWanted(before.inputs) &&
            MicArbitrationPolicy.webAudioWanted(after.inputs)
        val webFall = MicArbitrationPolicy.webAudioWanted(before.inputs) &&
            !MicArbitrationPolicy.webAudioWanted(after.inputs)
        when {
            detectionRise || webRise -> {
                refresh()
                hubRefresh()
            }
            detectionFall || webFall -> {
                hubRefresh()
                refresh()
            }
            before.audioConfig != after.audioConfig -> {
                refresh()
                hubRefresh()
            }
            else -> {
                // No verdict or config movement: settle the hub only, unless
                // the capture's running state disagrees with the verdicts —
                // the stale-capture pickup the unconditional inline refreshes
                // used to cover (a permission grant landing on an already-true
                // toggle, a refused start since settled) — or the caller
                // forced the refresh (the unconditional sites, whose capture
                // may be wedged-but-running: agreement is not health).
                val wantsCapture = MicArbitrationPolicy.webAudioWanted(after.inputs) ||
                    MicArbitrationPolicy.detectionWantsMic(after.inputs)
                if (forceRefresh || wantsCapture != capture.isRunning()) {
                    refresh()
                }
                hubRefresh()
            }
        }
        if (whipAudioAllowed() != whipVerdictBefore) {
            whipRearm()
        }
        return result
    }

    /**
     * Re-settle the shared capture against the current verdicts: stop it,
     * then restart it only when web audio or the detection hold wants it,
     * publishing the three flows from the outcome. The detection-only hold
     * publishes no audio URL (no consumer while the stream is down) but does
     * publish [isDetectionMicActive] for the foreground-type re-assert.
     */
    @PublishedApi
    internal fun refresh() {
        capture.stop()

        val inputs = snapshot()
        val webAudioWanted = MicArbitrationPolicy.webAudioWanted(inputs)
        val detectionWantsMic = MicArbitrationPolicy.detectionWantsMic(inputs)

        if (!webAudioWanted && !detectionWantsMic) {
            clearWebAudioState()
            _isDetectionMicActive.value = false
            return
        }

        val audioStarted = capture.start()
        // The viewer-facing state tracks the web verdict only: a capture kept
        // up purely for detection publishes no audio URL — there is no
        // consumer for it while the stream is down.
        _isAudioStreaming.value = webAudioWanted && audioStarted
        _audioStreamUrl.value = if (webAudioWanted && audioStarted) buildAudioUrl() else ""
        // The detection-only hold is what the app runtime watches to re-assert
        // the foreground service's MICROPHONE type: without it the OS silences
        // a capture that started after the service was already up.
        _isDetectionMicActive.value = detectionWantsMic && audioStarted
    }

    /**
     * The eco-idle Drop's audio half: no stream consumers by definition, so
     * the viewer-facing state drops — but an armed sound detector (or an
     * armed pre-roll) keeps the raw capture up, surveillance surviving eco
     * idle exactly like motion does. The hub refresh stays the caller's: the
     * eco evaluation runs under the manager's eco lock and refreshes the hub
     * after this, as it always has.
     */
    fun dropWebAudioForEcoIdle() {
        if (capture.isRunning()) {
            if (!MicArbitrationPolicy.detectionWantsMic(snapshot())) {
                capture.stop()
            }
            clearWebAudioState()
        }
    }

    /** Rebuilds the advertised audio URL after a transport change, while web audio is live. */
    fun refreshAudioStreamUrl() {
        if (_isAudioStreaming.value) {
            _audioStreamUrl.value = buildAudioUrl()
        }
    }

    private fun clearWebAudioState() {
        _isAudioStreaming.value = false
        _audioStreamUrl.value = ""
    }

    /**
     * The WHIP publisher's audio verdict: audio on unless recording owns the
     * mic or the shared live capture is running for viewer-facing web audio —
     * the WHIP publisher owns a dedicated AudioRecord, so a web-audio-busy
     * capture means it runs video-only. A capture held up only by sound
     * detection does not block the push: WHIP's own record and the detection
     * capture coexist in-process, and disarming detection while a push runs
     * would leave surveillance deaf. Evaluated at publisher-construction time;
     * [update] re-arbitrates a live push on every verdict flip.
     */
    @PublishedApi
    internal fun whipAudioAllowed(): Boolean =
        MicArbitrationPolicy.whipAudioAllowed(
            snapshot(),
            sharedCaptureRunning = capture.isRunning(),
        )

    /**
     * The one MICROPHONE foreground-type verdict: true while any live output
     * captures the mic, OR over the five provider terms below. The RTMP push
     * taps the same AAC path and the WHIP push owns its dedicated AudioRecord,
     * so both count alongside RTSP; the shared capture also covers the
     * sound-detection hold, which keeps the mic up with no stream consumers
     * at all. SRT has no read of its own: it is covered indirectly because
     * the encoded hub starts the shared capture whenever audio is wanted
     * while an encoded sink (incl. SRT) is active — so [sharedMicCapturing]
     * already answers for it. Keep that chain intact; a change to the hub's
     * capture-start behavior changes this verdict.
     *
     * A recording that owns the mic counts too ([recordingAudioCaptureActive]):
     * a recording running inside the runtime host's own promotion — the
     * hosted-recording path, taken because a newly started service cannot
     * take a while-in-use promotion from the background — captures through
     * that same foreground service, so the service must carry the MICROPHONE
     * type while it does. Without this the hosted take would open the mic
     * with no while-in-use microphone standing and fail.
     */
    fun microphoneTypeNeeded(): Boolean =
        sharedMicCapturing() || rtspAudioActive() || rtmpAudioActive() ||
            whipAudioActive() || recordingAudioCaptureActive
}
