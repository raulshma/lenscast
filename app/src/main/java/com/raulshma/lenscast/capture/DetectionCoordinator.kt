package com.raulshma.lenscast.capture

import android.content.Context
import android.util.Log
import com.raulshma.lenscast.capture.ml.AnalysisFrame
import com.raulshma.lenscast.capture.ml.DownloadedModelStore
import com.raulshma.lenscast.capture.ml.ObjectClassifier
import com.raulshma.lenscast.capture.ml.ObjectDetectionEngine
import com.raulshma.lenscast.capture.ml.SoundClassifier
import com.raulshma.lenscast.capture.ml.SoundClassificationEngine
import com.raulshma.lenscast.capture.model.DetectionClassPolicy
import com.raulshma.lenscast.capture.model.SoundClassPolicy
import com.raulshma.lenscast.capture.model.SoundLabelTracker
import com.raulshma.lenscast.camera.CameraService
import com.raulshma.lenscast.capture.model.DetectionEventDeepLink
import com.raulshma.lenscast.capture.model.MotionGateTracker
import com.raulshma.lenscast.capture.model.MotionSessionTracker
import com.raulshma.lenscast.capture.motion.MotionCounters
import com.raulshma.lenscast.capture.motion.MotionEpisodeFacts
import com.raulshma.lenscast.capture.motion.MotionLiveView
import com.raulshma.lenscast.core.DetectionAlert
import com.raulshma.lenscast.core.EventKind
import com.raulshma.lenscast.core.JpegDownscaler
import com.raulshma.lenscast.core.LocalWallClock
import com.raulshma.lenscast.core.SirenAutoStop
import com.raulshma.lenscast.core.StreamDefaults
import com.raulshma.lenscast.core.WebhookNotifier
import com.raulshma.lenscast.core.mqtt.MqttAlertPublisher
import com.raulshma.lenscast.capture.model.CaptureType
import com.raulshma.lenscast.capture.model.RecordingConfig
import com.raulshma.lenscast.capture.model.RecordingQuality
import com.raulshma.lenscast.capture.model.RecordingTrigger
import com.raulshma.lenscast.data.CaptureHistoryStore
import com.raulshma.lenscast.data.SettingsDataStore
import com.raulshma.lenscast.streaming.StreamingManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.UUID

/**
 * Single owner of the detection-event choreography: a motion or sound event
 * is armed against the schedule, then dispatched — a bounded motion recording
 * (started only from Idle), the legacy auto-photo when recording-trigger mode
 * is off, the webhook notification (custom headers + snapshot), the Web Push
 * notification to subscribed browsers, the persisted event-log entry, and
 * the optional auto-siren/auto-torch deterrence. The verdicts are
 * [DetectionEventPolicy]'s and [DeterrenceAutomationPolicy]'s; this module
 * keeps the store reads, the recording controller handle, the cooldown clock,
 * and the dispatch. Events arrive off the frame/audio paths, so the dispatch
 * work runs on this coordinator's own scope.
 *
 * Motion episodes additionally pass through the ML object-detection gate
 * when `mlDetectionEnabled` is on: the episode's frame is classified
 * off-path (one worker, at most one classification a second) and an allowed
 * class lets the event through at once; two empty verdicts in a row suppress
 * it entirely — no alert, no recording, no log entry — until a re-check
 * while the motion lasts says otherwise. A missing model or a failed
 * classification never suppresses. Surviving events carry the detected
 * class labels on the alert and the log entry. [MotionGateTracker] keeps
 * the decisions; this class runs the ladder around it.
 *
 * The motion events that survive it — and, with the gate off, every motion
 * episode that passes the quiet time — are not one alert each: recurring
 * motion is one *session*, and a session is one event. It alerts when it
 * opens, stays open while motion recurs within the quiet time, and its
 * episodes inside are its own: no second alert, no second log entry. The
 * clip is the session's and follows the motion — it runs until the post-roll
 * after the last episode, in segments that roll over — and every segment is
 * listed on the event. MQTT gets `ON` while the session is open and `OFF`
 * when it closes. [MotionSessionTracker] keeps the session's decisions; the
 * look an open session gets at its quiet deadline runs the same gate ladder
 * as an episode's.
 *
 * All of it leaves a trail for the user who is missing events, or getting
 * too many. A motion event says what the detector judged it by (the changed
 * cells and the threshold) and how the gate ruled, and once its session
 * closes, how long the motion lasted and how much of the frame it moved.
 * The episodes the gate suppressed go to a rolling record of their own
 * ([SuppressedEpisodeStore]) — what the gate saw, and a snapshot — never to
 * the event log. The counters behind both ([motionCounters]) and the
 * detector's latest sample ([motionLive]) feed the detection stats and the
 * live overlay.
 *
 * Sound events ride the same `labels` field through YAMNet classification
 * when `soundClassificationEnabled` is on — annotate-only by design: the
 * same PCM the RMS detector consumes feeds the classifier off-path, its
 * window labels pass the pure SoundClassPolicy gate, and a missing model,
 * API < 24, error, or empty verdict never suppresses or delays the RMS
 * event; it just ships unlabeled.
 *
 * An armed event's auto-photo is tied back to the event: once it saves, the
 * event links the photo — its gallery entry — and, when the stream had no
 * frame for the event, the photo stands in as its snapshot. An event recorded
 * with the camera closed (a sound event, say) still shows a thumbnail, and
 * opens the photo it took. Why a snapshot is missing is logged either way
 * ([DetectionEventLogPolicy.snapshotAbsenceReason]).
 *
 * The deterrence runtime (siren handle, torch control, latest web frame) is
 * not touched at composition — first touch is a detection event — so the
 * collaborators arrive as lazy provider lambdas wired by the composition
 * root, resolving on first event with no construction-order cycle. The
 * alert fan-out rides the [DetectionSink] list (constructor default: the
 * four adapters in `DetectionSinks.kt` over this class's own notifier/
 * publisher/sender/notification dependencies), so a new sink is a list
 * entry, not an edit to the dispatch — each sink answers its own go/no-go
 * and the claimed [DetectionEventAction]s feed the event log with the exact
 * strings the feed has always persisted.
 */
class DetectionCoordinator(
    private val settingsDataStore: SettingsDataStore,
    private val recordingController: ClipRecorder,
    private val photoCaptureManager: PhotoCaptureManager,
    private val webhookNotifier: WebhookNotifier,
    private val eventStore: DetectionEventStore,
    /** The capture history, consulted when a bounded motion recording finalizes so the event can link its clip. */
    private val captureHistoryStore: CaptureHistoryStore? = null,
    /**
     * The rolling record of episodes the ML gate suppressed, for the tuning
     * panel. Unspecified, suppressions are counted and not recorded.
     */
    private val suppressedStore: SuppressedEpisodeStore? = null,
    /**
     * Application context for the ML engine — MediaPipe's task factory is
     * context-based (unlike the old TFLite task library's file-based one).
     */
    private val appContext: Context,
    /**
     * The on-demand model store behind the ML gate: its gate auto-fetches the
     * model on the first gated motion event and resolves the file per init
     * attempt.
     */
    private val detectionModelStore: DownloadedModelStore,
    /**
     * The on-demand home of the YAMNet classifier behind sound
     * classification: same auto-fetch/resolve contract as the ML gate's
     * store, one store per model.
     */
    private val audioModelStore: DownloadedModelStore,
    private val streamingManager: () -> StreamingManager?,
    private val cameraService: () -> CameraService?,
    private val mqttPublisher: () -> MqttAlertPublisher? = { null },
    private val webPushSender: () -> com.raulshma.lenscast.core.push.WebPushSender? = { null },
    private val detectionNotifier: () -> DetectionNotifier? = { null },
    private val batteryPercent: () -> Int? = { null },
    private val sirenAutoStop: SirenAutoStop,
    private val nowMs: () -> Long = System::currentTimeMillis,
    /**
     * The quiet time that ends a motion event, in ms: the persisted motion
     * cooldown. A session closes this long after the last motion it trusts,
     * and with no session open it is the gap between two motion episodes the
     * gate looks at. An episode that arrives inside the gap with no session
     * open is dropped before the gate, and the gate's re-check waits it out
     * after a suppression; tests inject a zero so back-to-back verdicts reach
     * the gate.
     */
    private val motionCooldownMs: () -> Long = { settingsDataStore.motionCooldownSeconds.value * 1_000L },
    /**
     * How long a motion session's clip runs on after its last episode, in
     * ms: the persisted post-roll (floored at the minimum clip length).
     */
    private val motionPostRollMs: () -> Long = { settingsDataStore.motionPostRollSeconds.value * 1_000L },
    /**
     * The ML object-detection gate's classifier seam
     * ([ObjectClassifier]): the MediaPipe-backed engine by default —
     * resolved lazily, exactly like the old `mlEngine by lazy` — and a
     * fake for JVM tests pinning the submit ladder.
     */
    private val objectClassifier: ObjectClassifier? = null,
    /**
     * The sound-classification seam ([SoundClassifier]): the YAMNet-backed
     * engine by default — resolved lazily on first fed chunk, exactly like
     * the old `soundClassifier by lazy` — and a fake for JVM tests.
     */
    private val soundClassifier: SoundClassifier? = null,
    /**
     * The analysis-frame source the ML gate classifies (a defensive copy is
     * taken before any inference). Defaults to the streaming manager's
     * retained frame; tests inject a static frame to keep StreamingManager
     * out of the ladder pins.
     */
    private val analysisFrameProvider: () -> AnalysisFrame? = { streamingManager()?.latestAnalysisFrame() },
    /**
     * Whether a motion episode is open and still being sampled — what the
     * gate asks when a re-check comes due, and runs it only then. Defaults to
     * the streaming manager's detector; tests inject a switch.
     */
    private val motionEpisodeActive: () -> Boolean = { streamingManager()?.motionEpisodeActive() ?: false },
    /**
     * What the detector and the gate see right now: the episode heartbeat
     * reads the running peak of the latest episode off it, and the live
     * overlay reads everything. Defaults to the streaming manager's detector;
     * tests inject one.
     */
    private val motionOverlay: () -> MotionLiveView = {
        MotionLiveView(
            sample = streamingManager()?.latestMotionSample(),
            ageMs = streamingManager()?.motionSampleAgeMs(),
            detections = emptyList(),
        )
    },
    /**
     * Runs an action after a delay, for the gate's second frame and its
     * re-check. Unspecified, a delayed launch on [scope]; tests inject a fake
     * they fire by hand.
     */
    private val gateScheduler: ((delayMs: Long, action: () -> Unit) -> Unit)? = null,
    /**
     * Runs an action after a delay, for the open motion session's close
     * deadline and its state refresh. Unspecified, a delayed launch on
     * [scope]; tests inject a fake they fire by hand — a second one, so the
     * gate's timers and the session's never read as each other's.
     */
    private val sessionScheduler: ((delayMs: Long, action: () -> Unit) -> Unit)? = null,
    /**
     * The alert fan-out, in dispatch order: webhook, MQTT, Web Push, local
     * notification. The default builds this class's four adapters over the
     * dependencies above — the same sequence the god-method used to spell
     * out inline — so a fifth sink is a list entry here, not an edit to the
     * dispatch body.
     */
    private val sinks: List<DetectionSink> = listOf(
        WebhookDetectionSink(webhookNotifier) { settingsDataStore.webhookHeaders.value },
        MqttDetectionSink(mqttPublisher),
        WebPushDetectionSink(webPushSender),
        NotificationDetectionSink(
            notifier = detectionNotifier,
            store = settingsDataStore,
            minuteOfDay = { minuteOfDayFrom(nowMs()) },
        ),
    ),
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) {

    /** Time the auto-deterrence last fired; the cooldown compares against it. */
    @Volatile
    private var lastAutoDeterrenceMs = 0L

    // ── ML object-detection gate ──
    // When `mlDetectionEnabled` is on, a motion episode no longer dispatches
    // directly. Its frame is classified (EfficientDet-Lite0 through
    // [ObjectDetectionEngine]) and an allowed class at/above the confidence
    // floor ([DetectionClassPolicy]) lets the event through at once. An
    // empty verdict is one strike, not the verdict: the episode gets a
    // second look about a second later, and only two misses in a row
    // suppress it. The gate is fail-open by design — a missing model, a
    // failed or unavailable classification passes the event, never suppresses
    // one. A suppressed episode is looked at again while its motion lasts,
    // at most once per cooldown. [MotionGateTracker] holds the decisions;
    // this is the ladder that runs them: one inference at a time, at most
    // one per [ML_MIN_INTERVAL_MS], off the frame path.

    /**
     * The engine is built on first gated motion event; the model file (not
     * bundled in the APK) is resolved through [DownloadedModelStore] per init
     * attempt, so a model downloaded later is picked up on the next event.
     * The injected [objectClassifier] seam short-circuits the construction
     * (tests pin the submit ladder on fakes; the real engine stays unbuilt).
     */
    private val mlEngine: ObjectClassifier by lazy {
        objectClassifier ?: ObjectDetectionEngine(
            context = appContext,
            modelFileProvider = { detectionModelStore.resolveModelFile() },
        )
    }

    /** One inference at a time, off the frame path — the frame listener never blocks on the model. */
    private val mlExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "MlDetection").apply { isDaemon = true }
    }

    /** The gate's decision state; every transition runs under [mlLock]. */
    private val gate = MotionGateTracker()

    /** The gate's timers: the injected scheduler, or a delayed launch on [scope]. */
    private val scheduleGate: (delayMs: Long, action: () -> Unit) -> Unit =
        gateScheduler ?: { delayMs, action -> scope.launch { delay(delayMs); action() } }

    /** Serializes the gate's transitions and the ladder's decide-and-claim. */
    private val mlLock = Any()
    private var mlLastSubmitMs = 0L
    private val mlInferring = AtomicBoolean(false)

    /** The last frame the gate classified, as it accepted it; see [latestGateDetections]. */
    @Volatile
    private var lastGateDetections: List<DetectionClassPolicy.Detection> = emptyList()

    /** Everything that same frame found, whatever its score: what a suppression records; see [gateFrameResult]. */
    @Volatile
    private var lastGateSaw: List<DetectionClassPolicy.Detection> = emptyList()

    // ── Motion sessions ──
    // Recurring motion is one event. A session opens on the first episode
    // that becomes an event and alerts once; the episodes inside it are its
    // own motion — they hold it open and run its clip, and alert nobody.
    // With the gate off every episode is trusted. With it on, an episode
    // inside the session is unverified: it moves the clip but not the close
    // deadline, and at that deadline the scene gets one look — a pass holds
    // the session, a miss closes it (and arms the gate's re-check, whose
    // later pass opens a new session, with a new alert). [MotionSessionTracker]
    // keeps the decisions; this is the choreography around them.

    /** The sessions' decision state; every transition runs under [sessionLock]. */
    private val sessions = MotionSessionTracker(newEventId = { UUID.randomUUID().toString() })

    /** Serializes the decide-and-claim step of the motion quiet time. */
    private val motionCooldownLock = Any()
    private var lastMotionEventMs: Long? = null

    /**
     * Serializes the sessions' transitions together with the clip commands
     * that follow them, so two episodes arriving together cannot both start a
     * segment. Never held across the alert fan-out, the gate's lock, or a
     * recording wait.
     */
    private val sessionLock = Any()

    /** The session's timers: the injected scheduler, or a delayed launch on [scope]. */
    private val scheduleSession: (delayMs: Long, action: () -> Unit) -> Unit =
        sessionScheduler ?: { delayMs, action -> scope.launch { delay(delayMs); action() } }

    /** The session's two timers as last booked, so only a change books a new one. */
    private var bookedClose: MotionSessionTracker.Due? = null
    private var bookedRefresh: MotionSessionTracker.Due? = null

    /**
     * The episode heartbeat's state: whether a tick is booked. An episode is
     * reported once, when it opens, and may then run for minutes, so while
     * it is still being sampled a tick a second keeps the session and its
     * clip current — the motion has not stopped, it has merely not started
     * again. The first tick that finds the episode over, or the session
     * closed, stops it, so a brief episode costs one tick and a quiet scene
     * none. Guarded by [sessionLock].
     */
    private var episodeTickerOn = false

    /** The motion counters behind the detection stats, since this coordinator was built. */
    private val motionStats = MotionStats(nowMs())

    init {
        // Motion detection switched off ends an open session at once — MQTT
        // OFF, its clip with it — rather than at its next timer: the detector
        // stops with the setting, so no episode will come in to end it. (An
        // arm schedule that ends is caught by the session's own timers,
        // [sessionEndedMeanwhile].)
        scope.launch {
            settingsDataStore.motionDetectionEnabled.collect { enabled ->
                if (!enabled) sessionStep { sessions.closeNow() }
            }
        }
    }

    /** Motion event entry point (wired from StreamingManager's detector). [facts] is the episode as the detector saw it open. */
    fun onMotion(delta: Double, zones: List<String> = emptyList(), facts: MotionEpisodeFacts? = null) {
        motionStats.episodes.incrementAndGet()
        // Stamped here, on this clock: the episode is reported as it opens,
        // so for a session that forms around it this is when its motion began.
        val episode = MotionGateTracker.Episode(delta, zones, facts, arrivedAtMs = nowMs())
        // Motion that cannot alert ends an open session — MQTT OFF, clip
        // stopped — and opens none. A disarmed schedule costs no inference.
        if (!sessionAllowed()) {
            sessionStep { sessions.closeNow() }
            return
        }
        val held = sessionStep {
            sessions.onMotion(nowMs(), sessionTiming(), gateAppliesNow(), episode)
        }
        if (held is MotionSessionTracker.Step.Held) return
        if (!motionCooldownAllows(nowMs())) return
        if (!gateAppliesNow()) {
            // Gate off: the episode is an event at once — the session it
            // opens alerts, and the next episodes inside the quiet time are
            // its own.
            openSession(episode, MotionEventFacts.ungated(episode))
            return
        }
        // The model ships outside the APK: the first gated event after the
        // feature (or the download) was requested fetches it. Idempotent in
        // the store — no-op while Ready or already downloading — and the gate
        // fail-opens until the model is in place.
        detectionModelStore.requestDownload()
        gateStep { gate.onEpisode(episode) }
    }

    /**
     * Claims the quiet time for a motion episode at [nowMs], with no session
     * open: false when one was let through less than the quiet time ago.
     * Only an episode that passes here starts the next gap — a dropped one
     * never extends it.
     */
    private fun motionCooldownAllows(nowMs: Long): Boolean = synchronized(motionCooldownLock) {
        val last = lastMotionEventMs
        if (last != null && nowMs - last < motionCooldownMs()) return false
        lastMotionEventMs = nowMs
        true
    }

    /**
     * Starts the quiet time over at [nowMs], for a re-check that let a
     * suppressed episode through and for the look an open session gets: the
     * next episode is looked at a quiet time later, not beside either.
     */
    private fun claimMotionCooldown(nowMs: Long) {
        synchronized(motionCooldownLock) { lastMotionEventMs = nowMs }
    }

    /**
     * Whether the ML gate rules on motion right now: switched on, and the
     * arm schedule armed. Re-read at every step of a look — a gate switched
     * off while it holds an episode lets it through.
     */
    private fun gateAppliesNow(): Boolean =
        settingsDataStore.mlDetectionEnabled.value && motionArmedNow()

    /** Whether motion may become an event right now: detection on, and the arm schedule armed. */
    private fun sessionAllowed(): Boolean =
        settingsDataStore.motionDetectionEnabled.value && motionArmedNow()

    /** The two durations a session runs by, read off the store at every step. */
    private fun sessionTiming() = MotionSessionTracker.Timing(
        quietMs = motionCooldownMs(),
        postRollMs = motionPostRollMs(),
    )

    /**
     * Motion became an event — the gate passed an episode, or the gate is off
     * — and no session is open: one opens on it. [facts] is what the alert
     * says about the trigger and the gate.
     */
    private fun openSession(episode: MotionGateTracker.Episode, facts: MotionEventFacts) {
        sessionStep(facts) {
            sessions.onPassed(nowMs(), sessionTiming(), EventKind.MOTION, episode)
        }
    }

    /**
     * Runs one transition of the sessions and what it asks. The transition
     * and the clip command it returns share [sessionLock] — a segment is
     * started, extended, or stopped before the lock opens, so an episode
     * arriving on another thread finds the clip already there. Everything
     * slower — the alert, the sensor state, the look, the timers — runs
     * after it. [facts] goes to the alert, when the transition opens a
     * session. Returns the step, for a caller that needs to know what the
     * transition said.
     */
    private fun sessionStep(
        facts: MotionEventFacts? = null,
        transition: MotionSessionTracker.() -> MotionSessionTracker.Step,
    ): MotionSessionTracker.Step {
        val step = synchronized(sessionLock) {
            sessions.transition().also(::followClip).also { followed ->
                // An episode that opened or joined a session may still be
                // running: follow it until it is over.
                if (followed is MotionSessionTracker.Step.Opened || followed is MotionSessionTracker.Step.Held) {
                    startEpisodeTicker()
                }
            }
        }
        when (step) {
            is MotionSessionTracker.Step.Opened -> {
                motionStats.sessions.incrementAndGet()
                dispatchSessionEvent(step, facts)
            }

            is MotionSessionTracker.Step.Closed -> {
                mqttPublisher()?.notifyState(step.kind, on = false)
                closeEventDiagnostics(step)
            }

            is MotionSessionTracker.Step.Check -> checkSession(step.episode)

            is MotionSessionTracker.Step.Refresh -> mqttPublisher()?.notifyState(step.kind, on = true)

            is MotionSessionTracker.Step.Held, MotionSessionTracker.Step.None -> Unit
        }
        syncSessionTimers()
        return step
    }

    /** The clip command a step carries, if any. */
    private fun MotionSessionTracker.Step.clipCommand(): MotionSessionTracker.ClipCommand? =
        (this as? MotionSessionTracker.Step.Opened)?.clip ?: (this as? MotionSessionTracker.Step.Held)?.clip

    /**
     * Follows a step's clip command, under [sessionLock]: a start the
     * recorder takes becomes the session's clip; an extension the recorder
     * refuses means that clip is gone, and the session rules on what is
     * left of the motion. A forced close ends the clip through the
     * recorder's own duration policy rather than a stop, so it reads as an
     * auto-stop everywhere — the continuous-recording loop does not take it
     * for a user's stop and pause its chain.
     */
    private fun followClip(step: MotionSessionTracker.Step) {
        if (step is MotionSessionTracker.Step.Closed && step.stopClip) {
            recordingController.extendTo(nowMs())
            return
        }
        var command = step.clipCommand()
        while (command != null) {
            command = when (command) {
                is MotionSessionTracker.ClipCommand.Start -> {
                    startSessionClip(command.seconds, command.stopAtMs, command.isRollover)
                    null
                }

                is MotionSessionTracker.ClipCommand.Extend ->
                    if (recordingController.extendTo(command.stopAtMs)) {
                        null
                    } else {
                        sessions.onClipEnded(nowMs(), sessionTiming()).clipCommand()
                    }
            }
        }
    }

    /**
     * Starts a segment of the session's clip, [seconds] long, ending at
     * [stopAtMs] — only from Idle, as any event clip, and only while motion
     * recording is on and armed. A recorder held by something else (the
     * NVR-style loop, a recording the user started) means the session has no
     * clip; the next episode asks again.
     */
    private fun startSessionClip(seconds: Int, stopAtMs: Long, isRollover: Boolean = false) {
        val store = settingsDataStore
        val action = DetectionEventPolicy.recordingAction(
            motionRecordingEnabled = store.motionRecordingEnabled.value,
            armed = motionArmedNow(),
            // The state itself, not its shared derivative: a segment rolling
            // over needs the verdict of this moment, and `isRecording` lags
            // the state by a dispatch.
            recordingActive = recordingController.state.value is RecordingState.Recording,
        )
        if (action != DetectionEventPolicy.RecordingAction.START) return
        // Taken only when the controller launched the start: a recorder
        // already live or on its way (the state read above can lag a start
        // by a dispatch) means there is no clip of this session's.
        val started = runCatching {
            startBoundedRecording(durationSeconds = seconds.toLong(), isRollover = isRollover)
        }
            .onFailure { Log.w(TAG, "Session clip start failed: ${it.message}") }
            .getOrNull() == RecordingStart.Accepted
        if (!started) return
        sessions.onClipStarted(nowMs(), stopAtMs)
        watchSessionClip()
    }

    /**
     * The unverified motion at the quiet deadline gets its one look, through
     * the episode ladder. The admission stamp moves with it: the close a
     * miss produces must not invite a second look at the same scene. A gate
     * that has no look to give — one is already under way for this scene —
     * holds the session until that look's verdict lands.
     */
    private fun checkSession(episode: MotionGateTracker.Episode) {
        claimMotionCooldown(nowMs())
        val step = gateStep { gate.onCheck(episode) }
        if (step == MotionGateTracker.Step.None) {
            sessionStep { sessions.onChecked(nowMs(), sessionTiming(), passed = true) }
        }
    }

    /** The session's alert, sent once — when it opens — with the clip it has, if it has one, and what [facts] says about its trigger. */
    private fun dispatchSessionEvent(step: MotionSessionTracker.Step.Opened, facts: MotionEventFacts?) {
        val store = settingsDataStore
        val armed = motionArmedNow()
        val dispatchedActions = mutableListOf<DetectionEventAction>()
        // The clip hint for the sinks only: the tracker having the clip
        // means a bounded recording is under way for this session, but the
        // persisted `recording` action is claimed by the clip's linkage
        // once it finalizes (issue #30) — never here.
        val recordingStarted = sessionClipClaimed(step.eventId)
        if (DetectionEventPolicy.shouldAutoPhoto(
                motionRecordingEnabled = store.motionRecordingEnabled.value,
                armed = armed,
                isSound = false,
            )
        ) {
            takeEventPhoto(step.eventId, dispatchedActions)
        }
        dispatchEvent(
            eventId = step.eventId,
            eventTimeMs = nowMs(),
            kind = step.kind,
            value = step.episode.delta,
            zones = step.episode.zones,
            armed = armed,
            labels = facts?.labels ?: emptyList(),
            dispatchedActions = dispatchedActions,
            recordingStarted = recordingStarted,
            motion = facts,
        )
    }

    /**
     * The session's event learns how long its motion lasted and how much of
     * the frame it moved, now that both are known. Off the caller's thread:
     * that may be the frame path, and the write is the whole log. An event
     * still on its way to the log keeps the update waiting for it
     * ([DetectionEventStore.updateEvent]).
     */
    private fun closeEventDiagnostics(step: MotionSessionTracker.Step.Closed) {
        val durationMs = step.durationMs
        val peakChangedCells = step.peakChangedCells
        scope.launch {
            runCatching {
                eventStore.updateEvent(step.eventId) {
                    it.copy(durationMs = durationMs, peakChangedCells = peakChangedCells)
                }
            }.onFailure { Log.w(TAG, "Event close update failed: ${it.message}") }
        }
    }

    private fun sessionClipClaimed(eventId: String): Boolean = synchronized(sessionLock) {
        sessions.hasClip(eventId)
    }

    /**
     * Books the session's timers as they stand: a close deadline or a
     * refresh the tracker rebooked gets a new timer, and the one it
     * supersedes is left to fire and be recognised as stale.
     */
    private fun syncSessionTimers() {
        synchronized(sessionLock) {
            val now = nowMs()
            val close = sessions.closeDue
            if (close != bookedClose) {
                bookedClose = close
                close?.let { scheduleSession((it.atMs - now).coerceAtLeast(0L)) { onCloseDue(it) } }
            }
            val refresh = sessions.refreshDue
            if (refresh != bookedRefresh) {
                bookedRefresh = refresh
                refresh?.let { scheduleSession((it.atMs - now).coerceAtLeast(0L)) { onRefreshDue(it) } }
            }
        }
    }

    /**
     * A session timer came due and motion can no longer alert — detection
     * switched off, or the arm schedule ended, meanwhile. The session ends
     * whole, MQTT OFF and its clip with it, instead of running a post-roll
     * out for motion nobody is looking at. True when it did end; false when
     * the session may go on.
     */
    private fun sessionEndedMeanwhile(): Boolean {
        if (sessionAllowed()) return false
        sessionStep { sessions.closeNow() }
        return true
    }

    private fun onCloseDue(due: MotionSessionTracker.Due) {
        if (sessionEndedMeanwhile()) return
        sessionStep { sessions.onDeadline(due, nowMs(), sessionTiming(), gateAppliesNow()) }
    }

    private fun onRefreshDue(due: MotionSessionTracker.Due) {
        if (sessionEndedMeanwhile()) return
        sessionStep { sessions.onRefreshDue(due, nowMs()) }
    }

    /** Books the heartbeat's first tick, unless one is already booked. Under [sessionLock]. */
    private fun startEpisodeTicker() {
        if (episodeTickerOn) return
        episodeTickerOn = true
        scheduleSession(EPISODE_TICK_MS) { onEpisodeTick() }
    }

    /**
     * One heartbeat tick. The episode is asked first, under the lock and
     * before anything else: over, and the heartbeat ends without touching the
     * session — the last tick already set its clip and deadline. Its peak is
     * booked either way, before the question: the tick that finds the
     * episode over is the last to see what it showed. Still running, the
     * next tick is booked and the session hears the motion.
     */
    private fun onEpisodeTick() {
        synchronized(sessionLock) {
            if (!episodeTickerOn) return
            if (!sessions.isOpen) {
                episodeTickerOn = false
                return
            }
            sessions.notePeak(motionOverlay().sample?.episodePeakCells)
            if (!motionEpisodeActive()) {
                episodeTickerOn = false
                return
            }
            scheduleSession(EPISODE_TICK_MS) { onEpisodeTick() }
        }
        if (sessionEndedMeanwhile()) return
        sessionStep {
            sessions.onOngoing(nowMs(), sessionTiming(), gateAppliesNow(), motionOverlay().sample?.episodePeakCells)
        }
    }

    /** Serializes the decide-and-claim step of [runAutoDeterrence]. */
    private val deterrenceLock = Any()

    /** A cooldown claim in flight, kept so a nothing-fired dispatch can roll it back. */
    private class DeterrenceClaim(
        val verdict: DeterrenceAutomationPolicy.Verdict,
        val previousMs: Long,
        val claimedAtMs: Long,
    )

    // ── YAMNet sound classification (annotate-only) ──
    // When `soundClassificationEnabled` is on (and sound detection itself
    // armed — classification only annotates the events the RMS detector
    // fires), the same PCM the detector consumes also feeds the YAMNet
    // engine: every 0.96 s window's top-1 passes the pure SoundClassPolicy
    // gate (confidence + allow-list) into the SoundLabelTracker, and the
    // tracker's winning labels ride the sound event's payload — the same
    // `labels` field the ML gate's class names ride. Classification NEVER
    // suppresses an RMS event: any error, missing model, API < 24, or busy
    // worker simply ships the event unlabeled (fail-open, annotate-only).

    /**
     * Built on first fed audio chunk while enabled; the YAMNet file (not
     * bundled) resolves through [DownloadedModelStore] per init attempt, so a
     * download landing later is picked up by the next window. The injected
     * [soundClassifier] seam short-circuits the construction (tests pin the
     * feed gating on fakes; the real engine stays unbuilt). The member keeps
     * the old `soundClassifier by lazy` timing — built on first use, so the
     * window listener can reference this instance.
     */
    private val soundEngine: SoundClassifier by lazy {
        soundClassifier ?: SoundClassificationEngine(
            context = appContext,
            modelFileProvider = { audioModelStore.resolveModelFile() },
        ) { label, scorePercent -> onSoundWindow(label, scorePercent) }
    }

    /** The label-stability state behind [onSound]'s payload labels. */
    private val soundLabelTracker = SoundLabelTracker()

    /** Serializes the audio-model auto-request throttle's decide-and-claim. */
    private val audioModelRequestLock = Any()
    private var lastAudioModelRequestMs = 0L

    /** The class-trigger path's last-fire stamp; its cooldown compares against it. */
    @Volatile
    private var lastSoundClassTriggerMs = 0L

    /**
     * Audio entry point for classification (wired from StreamingManager's
     * chunk tap, audio reader thread). Cheap when the feature is off — one
     * flow read — and fail-open by contract: nothing here may throw onto the
     * audio path or delay it.
     */
    fun feedSoundClassification(pcm16: ByteArray, sampleRateHz: Int, channelCount: Int) {
        // No sound detector, no sound events — and without events,
        // classification is pure CPU burn.
        if (!settingsDataStore.soundClassificationEnabled.value ||
            !settingsDataStore.soundDetectionEnabled.value
        ) {
            return
        }
        requestAudioModelDownloadIfNeeded()
        try {
            soundEngine.feed(pcm16, sampleRateHz, channelCount)
        } catch (_: Exception) {
            // Never onto the audio path.
        }
    }

    /**
     * One completed YAMNet window, on the classifier worker: the raw top-1
     * through the policy gate, then into the tracker. Reads the settings
     * live, like the ML gate does per verdict.
     *
     * The second decision path — the opt-in class trigger — rides the same
     * window: a label in the chosen trigger classes at/above the confidence
     * floor fires a detection event of its own (recording/alert/log, exactly
     * the choreography an RMS event gets) *independent of the RMS threshold*
     * and behind the persisted sound cooldown. Additive only: nothing here
     * can suppress or delay an RMS event — the two paths never meet.
     */
    private fun onSoundWindow(label: String?, scorePercent: Float) {
        try {
            val store = settingsDataStore
            val qualified = SoundClassPolicy.windowLabel(
                topLabel = label,
                scorePercent = scorePercent,
                minConfidencePercent = store.soundClassificationConfidencePercent.value,
                allowedClasses = SoundClassPolicy.normalizeAllowed(
                    store.soundClassificationAllowedClasses.value,
                ),
            )
            soundLabelTracker.onWindow(qualified, nowMs())
            if (store.soundTriggerEnabled.value) {
                val now = nowMs()
                if (SoundClassPolicy.shouldTriggerOnClass(
                        topLabel = label,
                        scorePercent = scorePercent,
                        minConfidencePercent = store.soundClassificationConfidencePercent.value,
                        triggerClasses = SoundClassPolicy.normalizeTriggerClasses(
                            store.soundTriggerClasses.value,
                        ),
                        nowMs = now,
                        lastTriggerMs = lastSoundClassTriggerMs,
                        cooldownMs = store.soundCooldownSeconds.value * 1_000L,
                    )
                ) {
                    lastSoundClassTriggerMs = now
                    // The metric column carries the classifier's confidence
                    // percent; the label rides the same `labels` field every
                    // sound event carries.
                    onEvent(EventKind.SOUND, scorePercent.toDouble(), labels = listOfNotNull(label))
                }
            }
        } catch (_: Exception) {
            // Fail-open: a dropped window never blocks anything.
        }
    }

    /**
     * The store's auto-fetch, throttled: the ML gate asks per gated *event*,
     * but audio chunks arrive ~50×/s and an unthrottled ask on a persistent
     * network failure would retry-storm. One attempt per interval at most;
     * manual retries (settings row, web route) bypass this entirely.
     */
    private fun requestAudioModelDownloadIfNeeded() {
        synchronized(audioModelRequestLock) {
            val now = nowMs()
            if (now - lastAudioModelRequestMs < AUDIO_MODEL_REQUEST_INTERVAL_MS) return
            lastAudioModelRequestMs = now
        }
        audioModelStore.requestDownload()
    }

    /**
     * Sound event entry point (wired from the audio reader's detector). When
     * classification is enabled, the tracker's winning labels ride the same
     * `labels` field ML class names ride — never suppressing the RMS event:
     * an empty verdict (feature off, model missing, nothing qualified) is the
     * plain unlabeled sound event.
     */
    fun onSound(rmsPercent: Double) {
        val labels = if (settingsDataStore.soundClassificationEnabled.value) {
            try {
                soundLabelTracker.winningLabels(nowMs())
            } catch (_: Exception) {
                emptyList()
            }
        } else {
            emptyList()
        }
        onEvent(EventKind.SOUND, rmsPercent, labels = labels)
    }

    /**
     * The motion arm-schedule verdict, consulted before the ML gate so a
     * schedule-disarmed window costs no inference, and re-derived by
     * [onEvent] for the dispatch itself (the settings can flip between the
     * two reads, so the dispatch trusts its own fresh verdict). The one
     * home of the seven-argument [MotionArmingPolicy.isArmed] call.
     */
    private fun motionArmedNow(): Boolean = MotionArmingPolicy.isArmed(
        detectionEnabled = true,
        scheduleEnabled = settingsDataStore.motionArmScheduleEnabled.value,
        startMinute = settingsDataStore.motionArmStartMinute.value,
        endMinute = settingsDataStore.motionArmEndMinute.value,
        minuteOfDay = currentMinuteOfDay(),
        daysMask = settingsDataStore.motionArmDaysMask.value,
        isoDayIndex = currentIsoDayIndex(),
    )

    /**
     * The last frame the gate classified, as it accepted it — one detection
     * per allowed class at or above the floor, with its box in upright
     * picture fractions. A diagnostic read for the live overlay; empty until
     * the first classified frame, and after a frame that missed.
     */
    fun latestGateDetections(): List<DetectionClassPolicy.Detection> = lastGateDetections

    /**
     * What the detector and the gate see right now — the live overlay's read.
     * Null-sampled until the camera has fed the detector one frame.
     */
    fun motionLive(): MotionLiveView = motionOverlay().copy(detections = lastGateDetections)

    /** The motion counters behind the detection stats: episodes, the gate's outcomes, sessions, and re-baselines. */
    fun motionCounters(): MotionCounters = with(motionStats) {
        MotionCounters(
            sinceMs = sinceMs,
            episodes = episodes.get(),
            gatePassed = gatePassed.get(),
            gateSuppressed = gateSuppressed.get(),
            gateNoVerdict = gateNoVerdict.get(),
            sessions = sessions.get(),
            rebaselines = streamingManager()?.motionRebaseCount() ?: 0L,
        )
    }

    /** The rolling record of suppressed episodes, for the tuning panel; null when none is kept. */
    fun suppressedEpisodes(): SuppressedEpisodeStore? = suppressedStore

    /**
     * One transition of the gate under [mlLock], and the step it returns run
     * outside it: a step may dispatch an event, book a timer, or hand a frame
     * to the ML worker, and none of that may hold the lock. The step comes
     * back to the caller, for the one that needs to know whether the gate
     * had a look to give.
     */
    private fun gateStep(transition: () -> MotionGateTracker.Step): MotionGateTracker.Step {
        val step = synchronized(mlLock) { transition() }
        when (step) {
            is MotionGateTracker.Step.Classify -> classifyForGate(step.token)

            is MotionGateTracker.Step.SubmitLater -> scheduleGate(delayUntilClassifyAllowed()) {
                // The gate may have been switched off, or the schedule disarmed, while the interval ran out.
                gateStep { if (gateAppliesNow()) gate.onSubmitDue(step.token) else gate.release(step.token) }
            }

            is MotionGateTracker.Step.Suppressed -> {
                motionStats.gateSuppressed.incrementAndGet()
                Log.d(TAG, "Motion event suppressed by ML gate (two frames, no allowed class at/above threshold)")
                recordSuppressed(step.episode)
                // Under an open session this miss is that session's own
                // check: the session ends here, and the re-check below may
                // still open a new one.
                sessionStep { sessions.onSuppressed() }
                scheduleGate(motionCooldownMs()) {
                    gateStep {
                        if (gateAppliesNow()) gate.onRecheckDue(step.token, motionEpisodeActive()) else gate.release(step.token)
                    }
                }
            }

            is MotionGateTracker.Step.Pass -> {
                when (step.outcome) {
                    MotionGateTracker.Outcome.PASSED -> motionStats.gatePassed.incrementAndGet()
                    MotionGateTracker.Outcome.NO_VERDICT -> motionStats.gateNoVerdict.incrementAndGet()
                    // Off is no verdict of the gate's: the gate was not in the way.
                    MotionGateTracker.Outcome.OFF -> Unit
                }
                if (step.byRecheck) claimMotionCooldown(nowMs())
                // A pass is an event unless motion cannot alert right now —
                // detection switched off, or the schedule ended, while the
                // look was under way.
                if (sessionAllowed()) openSession(step.episode, MotionEventFacts.passed(step))
            }

            MotionGateTracker.Step.None -> Unit
        }
        return step
    }

    /**
     * A suppressed episode goes on the rolling record: when, what the gate
     * saw in its last frame — every label with its score, whatever the floor
     * — where, how much of the frame moved, and a snapshot. It is how a
     * missing event is read back on a day the log says nothing.
     */
    private fun recordSuppressed(episode: MotionGateTracker.Episode) {
        val store = suppressedStore ?: return
        val entry = SuppressedEpisode(
            id = UUID.randomUUID().toString(),
            timestampMs = nowMs(),
            labels = lastGateSaw.groupBy({ it.label }, { it.score }).mapValues { (_, scores) -> scores.max() },
            zones = episode.zones,
            changedCells = episode.facts?.changedCells,
            threshold = episode.facts?.threshold,
        )
        scope.launch {
            runCatching {
                store.add(entry, prepareSnapshotBase64(streamingManager()?.latestSnapshotJpeg()))
            }.onFailure { Log.w(TAG, "Suppressed episode record failed: ${it.message}") }
        }
    }

    /** What the ladder did with a frame the gate asked to have classified. */
    private sealed interface Submission {
        /** The frame is on the ML worker; its verdict comes back through [reportGateFrame]. */
        class Accepted(val frame: AnalysisFrame) : Submission

        /** The once-a-second interval is still running: ask again when it has passed. */
        data object Deferred : Submission

        /** No verdict is to be had — and [reason] says why ([NO_VERDICT_BUSY] or [NO_VERDICT_NO_FRAME]). */
        data class Refused(val reason: String) : Submission
    }

    /**
     * Runs one frame of the gate's look [token] through the ladder. A frame
     * the ladder takes is classified on the single ML worker and its verdict
     * reported from there; one the ladder defers is booked for when its
     * interval has passed; one it refuses leaves the episode with no verdict.
     */
    private fun classifyForGate(token: Long) {
        when (val submission = claimSubmission()) {
            is Submission.Accepted -> mlExecutor.execute {
                var noVerdictReason: String? = null
                val result = try {
                    when (val verdict = mlEngine.classify(submission.frame)) {
                        is ObjectDetectionEngine.Classification.Success -> gateFrameResult(verdict.detections)
                        ObjectDetectionEngine.Classification.Unavailable -> {
                            noVerdictReason = NO_VERDICT_MODEL
                            MotionGateTracker.FrameResult.NoVerdict
                        }
                    }
                } catch (e: Exception) {
                    // Fail open, same as Unavailable: a crashed classification
                    // must never eat the motion event on its way through.
                    Log.w(TAG, "ML classification failed; failing open", e)
                    noVerdictReason = NO_VERDICT_INFERENCE
                    MotionGateTracker.FrameResult.NoVerdict
                } finally {
                    mlInferring.set(false)
                }
                reportGateFrame(token, result, noVerdictReason)
            }

            Submission.Deferred -> gateStep { gate.onDeferred(token) }
            is Submission.Refused -> reportGateFrame(token, MotionGateTracker.FrameResult.NoVerdict, submission.reason)
        }
    }

    /**
     * The ladder's decide-and-claim, under [mlLock]: one inference in flight
     * at a time and one per [ML_MIN_INTERVAL_MS]. The frame is copied here —
     * for an episode's first frame on the motion call stack — so the ML
     * worker owns its bytes outright, whatever the frame path does next.
     */
    private fun claimSubmission(): Submission = synchronized(mlLock) {
        if (mlInferring.get()) return Submission.Refused(NO_VERDICT_BUSY)
        val frame = analysisFrameProvider() ?: return Submission.Refused(NO_VERDICT_NO_FRAME)
        if (nowMs() - mlLastSubmitMs < ML_MIN_INTERVAL_MS) return Submission.Deferred
        mlLastSubmitMs = nowMs()
        mlInferring.set(true)
        Submission.Accepted(AnalysisFrame(frame.nv21.copyOf(), frame.width, frame.height, frame.rotation))
    }

    /** How long until the ladder may classify again. */
    private fun delayUntilClassifyAllowed(): Long = synchronized(mlLock) {
        (ML_MIN_INTERVAL_MS - (nowMs() - mlLastSubmitMs)).coerceAtLeast(0L)
    }

    /** The frame's verdict goes back to the gate, which passes, books, or suppresses on it. */
    private fun reportGateFrame(token: Long, result: MotionGateTracker.FrameResult, noVerdictReason: String? = null) {
        gateStep { gate.onFrame(token, result, noVerdictReason) }
    }

    /**
     * One classified frame through the allow-list: what the gate accepted, or
     * the miss. Reads the settings live — the floor and the class groups may
     * have changed since the frame was taken.
     */
    private fun gateFrameResult(detections: List<DetectionClassPolicy.Detection>): MotionGateTracker.FrameResult {
        val accepted = DetectionClassPolicy.accepted(
            detections,
            settingsDataStore.mlMinScorePercent.value,
            allowedClasses = DetectionClassPolicy.allowList(
                includePerson = settingsDataStore.mlIncludePerson.value,
                includePets = settingsDataStore.mlIncludePets.value,
                includeVehicles = settingsDataStore.mlIncludeVehicles.value,
            ),
        )
        lastGateDetections = accepted
        // And everything the frame found, for the record a suppression keeps.
        lastGateSaw = detections
        // A miss logs what the detector did see, whatever its score: on the
        // device this is how a suppression is read back ("cat 0.44" is a miss
        // at the default 60% floor) and how the boxes are checked upright.
        Log.d(
            TAG,
            "ML gate look: " + (if (accepted.isEmpty()) detections else accepted).take(3).joinToString { describe(it) },
        )
        return if (accepted.isEmpty()) {
            MotionGateTracker.FrameResult.Miss
        } else {
            // One detection per allowed class, its best: that is the score the
            // event's `labelScores` carries for the label.
            MotionGateTracker.FrameResult.Hit(accepted.map { it.label }, accepted.associate { it.label to it.score })
        }
    }

    /** `person 0.91 [0.31,0.20,0.55,0.88]`: label, confidence, box in upright picture fractions. */
    private fun describe(detection: DetectionClassPolicy.Detection): String =
        detection.label + String.format(Locale.US, " %.2f", detection.score) + (detection.box?.let { box ->
            String.format(Locale.US, " [%.2f,%.2f,%.2f,%.2f]", box.left, box.top, box.right, box.bottom)
        } ?: "")

    /**
     * Tamper event entry point (wired from [TamperMonitor]): a power cut on a
     * live, charging camera. Tamper bypasses the arm schedule — that schedule
     * is a motion concept, and yanked power is never "outside the window" —
     * and triggers no motion recording or auto-photo; it still alerts
     * everywhere and can fire the deterrence automation.
     */
    fun onTamper(batteryPercentValue: Int?) = onEvent(
        EventKind.TAMPER,
        // The metric column is non-null; an unknown level reads 0 there while
        // the payload's batteryPercent field carries the honest omission.
        batteryPercentValue?.toDouble() ?: 0.0,
        zones = emptyList(),
        respectSchedule = false,
    )

    /**
     * The dashboard's "send test alert" dispatch: one synthetic [EventKind.TEST]
     * alert through the alert sinks — webhook, MQTT, Web Push, local
     * notification — so a new integration can be verified end to end without
     * waiting for a real event. Never recorded to the event log, never gated
     * by the arm schedule or the ML gate, never fires the deterrence
     * automation or a recording — and deliberately NOT routed through
     * [sinks]: the test alert exists to prove the sinks fire, so unlike the
     * real fan-out it posts even inside a quiet window. Returns the sinks
     * that actually dispatched (the same action wire names the event log
     * uses), read from each sink's own go/no-go verdict.
     */
    suspend fun dispatchTestAlert(): List<String> {
        val store = settingsDataStore
        val dispatched = mutableListOf<String>()
        val alert = DetectionAlert(
            kind = EventKind.TEST,
            value = 0.0,
            timestampMs = nowMs(),
            batteryPercent = batteryPercent(),
            snapshotJpegBase64 = runCatching {
                prepareSnapshotBase64(streamingManager()?.latestSnapshotJpeg())
            }.getOrNull(),
        )
        val webhookDispatched = webhookNotifier.notifyEvent(
            alert,
            headers = WebhookNotifier.parseHeaders(store.webhookHeaders.value),
            deepLink = DetectionEventDeepLink.EVENTS,
        )
        if (webhookDispatched) dispatched.add(DetectionEventAction.WEBHOOK.wireName)
        if (mqttPublisher()?.notifyEvent(alert, deepLink = DetectionEventDeepLink.EVENTS) == true) {
            dispatched.add(DetectionEventAction.MQTT.wireName)
        }
        // Same claim contract: push fires only when a gate is on and at
        // least one target on that transport is subscribed (the verdict is
        // the sender's own).
        val pushed = webPushSender()?.notifyEvent(
            alert,
            eventId = null,
            clipAvailable = false,
            deepLink = DetectionEventDeepLink.EVENTS,
        ) == true
        if (pushed) dispatched.add(DetectionEventAction.PUSH.wireName)
        val notified = store.detectionNotificationsEnabled.value &&
            detectionNotifier()?.notify(EventKind.TEST, emptyList(), alert.snapshotJpegBase64) == true
        if (notified) dispatched.add(DetectionEventAction.NOTIFY.wireName)
        Log.d(TAG, "Test alert dispatched: $dispatched")
        return dispatched
    }

    /**
     * A sound or tamper event, dispatched as its own: motion no longer comes
     * here — its episodes ride sessions ([onMotion]).
     */
    private fun onEvent(
        kind: EventKind,
        value: Double,
        zones: List<String> = emptyList(),
        respectSchedule: Boolean = true,
        /** ML class labels the object-detection gate attached (motion-gated events only). */
        labels: List<String> = emptyList(),
    ) {
        // One event-moment stamp and one id: the alert (webhook + MQTT
        // bodies), the persisted log entry, and the clip-linkage watcher all
        // read them, so every sink reports the same identity instead of each
        // minting its own.
        val eventTimeMs = nowMs()
        val eventId = UUID.randomUUID().toString()
        val store = settingsDataStore
        val armed = !respectSchedule || motionArmedNow()

        val dispatchedActions = mutableListOf<DetectionEventAction>()
        // The sinks' clip hint only (see dispatchSessionEvent): an accepted
        // start is under way for this event, but the persisted `recording`
        // action waits for the clip linkage (issue #30).
        var recordingStarted = false
        if (kind == EventKind.MOTION || kind == EventKind.SOUND) {
            val isSound = kind == EventKind.SOUND
            val action = DetectionEventPolicy.recordingAction(
                motionRecordingEnabled = store.motionRecordingEnabled.value,
                armed = armed,
                recordingActive = recordingController.isRecording.value,
                soundRecordingEnabled = store.soundRecordingEnabled.value,
                isSound = isSound,
            )
            // Continuous-recording interplay: while the NVR-style loop holds
            // the recorder, `recordingActive` is true and the verdict is
            // KEEP_ROLLING — the event-triggered bounded clip is skipped and
            // the event's clip link fields stay null. The event itself (and
            // its alert fan-out) still fires and is still logged.
            when (action) {
                DetectionEventPolicy.RecordingAction.START -> {
                    // The watcher is armed only when the controller took
                    // the start: over a recorder already live or on its
                    // way, the service would have dropped it, and the clip
                    // link would have waited on a file that never existed.
                    // The watcher is also what claims `recording` on the
                    // event — at linkage, once the clip finalized — so a
                    // start that never becomes a file never reads Recorded.
                    val started = runCatching { startBoundedRecording(isSound = isSound) }
                        .onFailure { Log.w(TAG, "Bounded recording start failed: ${it.message}") }
                        .getOrNull() == RecordingStart.Accepted
                    recordingStarted = started
                    if (started) {
                        // The event is already on disk when the clip link
                        // lands: the watcher updates it once the recording
                        // finalizes (the same post-event-update path other
                        // sinks use), never blocks the dispatch.
                        watchEventClip(eventId)
                    }
                }
                DetectionEventPolicy.RecordingAction.KEEP_ROLLING, DetectionEventPolicy.RecordingAction.NONE -> Unit
            }
            if (armed && DetectionEventPolicy.shouldAutoPhoto(
                    motionRecordingEnabled = store.motionRecordingEnabled.value,
                    armed = armed,
                    isSound = isSound,
                )
            ) {
                takeEventPhoto(eventId, dispatchedActions)
            }
        }

        dispatchEvent(
            eventId = eventId,
            eventTimeMs = eventTimeMs,
            kind = kind,
            value = value,
            zones = zones,
            armed = armed,
            labels = labels,
            dispatchedActions = dispatchedActions,
            recordingStarted = recordingStarted,
        )
    }

    /**
     * The auto-photo an armed event takes, tied back to the event: the
     * capture starts fire-and-forget, and once it saves the event links the
     * photo ([onEventPhotoSaved]). The log line claims `photo` when the
     * capture call returns, as it did before the link existed.
     */
    private fun takeEventPhoto(eventId: String, dispatchedActions: MutableList<DetectionEventAction>) {
        runCatching {
            photoCaptureManager.captureToGallery(
                onSaved = { filePath, fileSizeBytes -> onEventPhotoSaved(eventId, filePath, fileSizeBytes) },
            )
        }
            .onSuccess { dispatchedActions.add(DetectionEventAction.PHOTO) }
            .onFailure { Log.w(TAG, "Auto-photo after detection failed: ${it.message}") }
    }

    /**
     * The event's auto-photo saved: the event links the photo — the gallery
     * entry recorded just before this callback, found by the path it saved
     * to — and, when the stream had no frame for the event, the photo stands
     * in as its snapshot. One post-event update for both
     * ([DetectionEventStore.updateEvent]), parked for an event still on its
     * way to the log. The save callback runs on the main thread, so the photo
     * is read back on IO, off it.
     */
    private fun onEventPhotoSaved(eventId: String, filePath: String, fileSizeBytes: Long) {
        // The "could not be saved" shape: an empty path says nothing landed.
        if (filePath.isEmpty()) return
        val photo = captureHistoryStore?.history?.value
            ?.find { it.type == CaptureType.PHOTO && it.filePath == filePath }
        scope.launch {
            val snapshot = withContext(Dispatchers.IO) {
                runCatching { photoCaptureManager.readEventSnapshot(filePath, fileSizeBytes) }
                    .onFailure { Log.w(TAG, "Event photo snapshot read failed: ${it.message}") }
                    .getOrNull()
                    ?.let(::encodeSnapshotBase64)
            }
            eventStore.updateEvent(eventId) { event ->
                val linked = if (photo != null) event.withPhoto(photo.id, photo.fileName) else event
                linked.withSnapshotIfMissing(snapshot)
            }
        }
    }

    /**
     * One event's alert: the snapshot, the fan-out — every sink answers its
     * own go/no-go at dispatch time —, the deterrence verdict, and the log
     * entry, on the coordinator's scope. A session sends this once, when it
     * opens; a sound or tamper event sends it for itself.
     */
    private fun dispatchEvent(
        eventId: String,
        eventTimeMs: Long,
        kind: EventKind,
        value: Double,
        zones: List<String>,
        armed: Boolean,
        labels: List<String>,
        dispatchedActions: MutableList<DetectionEventAction>,
        /**
         * A bounded recording was started for this event: the sinks' clip
         * hint (`clipAvailable`), nothing more. The persisted `recording`
         * action is deliberately NOT part of [dispatchedActions] — the
         * clip linkage claims it when the file finalizes and links
         * (issue #30), so the log never says Recorded for a clip that
         * never saved.
         */
        recordingStarted: Boolean = false,
        /** What a motion session's alert says about its trigger; null for the other kinds. */
        motion: MotionEventFacts? = null,
    ) {
        Log.d(TAG, "Detection event (${kind.wireName}=${String.format(java.util.Locale.US, "%.1f", value)}, zones=$zones, armed=$armed)")
        if (!armed) return
        scope.launch {
            val snapshot = eventSnapshot()
            // One alert shape feeds every sink — webhook, MQTT, local
            // notification, and the persisted log entry all read the
            // same event.
            val alert = DetectionAlert(
                kind = kind,
                value = value,
                zones = zones,
                labels = labels,
                batteryPercent = batteryPercent(),
                snapshotJpegBase64 = snapshot,
                timestampMs = eventTimeMs,
                changedCells = motion?.changedCells,
                threshold = motion?.threshold,
                gateOutcome = motion?.gateOutcome,
                gateReason = motion?.gateReason,
                labelScores = motion?.takeIf { it.labelScores.isNotEmpty() }?.labelScores,
            )
            // The fan-out: every sink gets the same alert and answers its
            // own go/no-go at dispatch time (the settings can flip while
            // the snapshot encodes, and the log must follow the verdict
            // each sink actually acted on, not a pre-encode one). The
            // list order is the historical sequence — webhook, MQTT,
            // Web Push, local notification — and a sink that returns
            // false claims nothing. The quiet-hours hold lives inside the
            // notification sink: it silences the phone only — the
            // remote sinks above already dispatched, and the event
            // still logs.
            val clipAvailable = recordingStarted
            sinks.forEach { sink ->
                if (sink.dispatch(alert, eventId, clipAvailable)) {
                    dispatchedActions.add(sink.action)
                }
            }
            // The deterrence verdict lands before the log write so the
            // recorded entry lists every action the event dispatched.
            runAutoDeterrence(dispatchedActions)
            runCatching {
                eventStore.record(
                    DetectionEvent(
                        id = eventId,
                        type = kind.wireName,
                        source = SOURCE,
                        timestampMs = eventTimeMs,
                        snapshotJpegBase64 = snapshot,
                        // The persisted protocol stays the string list it
                        // always was: the enum's wire names ARE the old
                        // ACTION_* constants, byte for byte.
                        dispatchedActions = dispatchedActions.map { it.wireName },
                        zones = zones,
                        labels = labels,
                        changedCells = motion?.changedCells,
                        threshold = motion?.threshold,
                        gateOutcome = motion?.gateOutcome,
                        gateReason = motion?.gateReason,
                        labelScores = motion?.takeIf { it.labelScores.isNotEmpty() }?.labelScores,
                        // The log keeps the metric the sinks already carry, so
                        // the feed can say how hard the detector fired.
                        value = value,
                    ),
                )
            }.onFailure { Log.w(TAG, "Event log write failed: ${it.message}") }
        }
    }

    /** The auto-siren/auto-torch half of the dispatch, behind the cooldown. */
    private suspend fun runAutoDeterrence(dispatchedActions: MutableList<DetectionEventAction>) {
        val store = settingsDataStore
        // Decide and claim under one lock: two near-simultaneous events must
        // not both pass the cooldown check and double-fire.
        val claim = synchronized(deterrenceLock) {
            val verdict = DeterrenceAutomationPolicy.decide(
                autoSiren = store.autoSiren.value,
                autoTorch = store.autoTorch.value,
                sirenDurationSeconds = store.sirenDurationSeconds.value,
                cooldownRemainingMs = lastAutoDeterrenceMs + store.autoDeterrenceCooldownSeconds.value * 1_000L - nowMs(),
            )
            if (verdict.isNoop) {
                null
            } else {
                val previous = lastAutoDeterrenceMs
                val claimedAt = nowMs()
                lastAutoDeterrenceMs = claimedAt
                DeterrenceClaim(verdict, previous, claimedAt)
            }
        } ?: return
        var deterred = false
        if (claim.verdict.startSiren) {
            val siren = runCatching { streamingManager()?.sirenController() }.getOrNull()
            if (siren != null) {
                runCatching { siren.start() }
                    .onSuccess {
                        dispatchedActions.add(DetectionEventAction.SIREN)
                        deterred = true
                        // The timer replaces (never stacks) per run: the siren
                        // duration can outlive the cooldown, so an uncancelled
                        // stop from an older dispatch would cut the newer
                        // siren short. Concurrent dispatches are safe — the
                        // timer serializes its own cancel/replace.
                        sirenAutoStop.armAfterStart(claim.verdict.sirenDurationMs) { siren.stop() }
                    }
                    .onFailure { Log.w(TAG, "Auto-siren failed: ${it.message}") }
            }
        }
        if (claim.verdict.triggerTorch) {
            // Claimed only when the flip actually landed — the resolution runs
            // on Main before the log write, so the recorded entry lists only
            // actions that really ran (the one torch control path, shared
            // with LensWebHandler's route).
            val service = cameraService()
            if (service != null) {
                val flipped = kotlinx.coroutines.withContext(Dispatchers.Main) {
                    runCatching { service.setTorchEnabled(true) }
                        .onFailure { Log.w(TAG, "Auto-torch failed: ${it.message}") }
                        .isSuccess
                }
                if (flipped) {
                    dispatchedActions.add(DetectionEventAction.TORCH)
                    deterred = true
                }
            }
        }
        // A rolled-back claim (nothing fired) leaves the next event free to
        // try — rolled back only while it is still the latest claim, so a
        // newer event's cooldown is never shortened by this dispatch.
        if (!deterred) {
            synchronized(deterrenceLock) {
                if (lastAutoDeterrenceMs == claim.claimedAtMs) {
                    lastAutoDeterrenceMs = claim.previousMs
                }
            }
        }
    }

    /**
     * Issues the bounded-recording start on the caller's thread and hands
     * back its verdict: the controller's start is itself a non-blocking
     * intent dispatch, and the dispatch verdict must be known here so the
     * event log claims the action only when it ran — the recorder may be
     * taken or draining, in which case the service would have dropped the
     * start and the clip would never have existed. A sound clip runs the
     * persisted post-roll; a motion session's segment runs as long as the
     * session says, its end being a deadline the session keeps moving
     * ([ClipRecorder.extendTo]).
     */
    private fun startBoundedRecording(
        isSound: Boolean = false,
        durationSeconds: Long? = null,
        isRollover: Boolean = false,
    ): RecordingStart {
        val store = settingsDataStore
        // The store clamps the persisted range (0..120); a clip still needs a
        // positive length, so zero post-roll floors at the minimum clip.
        val postRoll = store.motionPostRollSeconds.value
        val duration = durationSeconds
            ?: (if (postRoll < MIN_CLIP_SECONDS) MIN_CLIP_SECONDS else postRoll).toLong()
        val configuredPreRoll = store.motionPreRollSeconds.value
        val preRollArmedForClip = if (isSound) {
            configuredPreRoll > 0 &&
                store.motionDetectionEnabled.value &&
                store.motionRecordingEnabled.value &&
                motionArmedNow()
        } else {
            configuredPreRoll > 0
        }
        val preRollSeconds = if (preRollArmedForClip && !isRollover) configuredPreRoll else 0
        return recordingController.start(
            RecordingConfig(
                durationSeconds = duration,
                repeatIntervalSeconds = 0,
                quality = RecordingQuality.HIGH,
                includeAudio = store.recordingAudioEnabled.value,
                // Clip provenance: the finalized capture's history entry (and
                // with it the timeline) attributes to the event kind that
                // started it.
                trigger = if (isSound) RecordingTrigger.SOUND else RecordingTrigger.MOTION,
                preRollSeconds = preRollSeconds,
                usePreRollMuxer = preRollArmedForClip,
            ),
        )
    }

    /**
     * The event→clip linkage for a sound clip: watches the Recording
     * Controller's state for the bounded recording this event just started,
     * waits for it to finalize, and links the resulting clip (MediaStore id
     * + file name, resolved from the capture history as the newest video
     * recorded since the event) into the persisted event via
     * [DetectionEventStore.updateEvent]. Every wait is bounded, so a start
     * that never came live or a user stop costs one expiring watcher, never
     * a leaked job — and the event stays honest, keeping null clip fields
     * when no clip can be attributed.
     */
    private fun watchEventClip(eventId: String) {
        val history = captureHistoryStore ?: return
        scope.launch {
            runCatching {
                val recording = awaitClipRecording() ?: return@launch
                awaitClipIdle()
                linkClip(history, recording, listOf(eventId))
            }.onFailure { Log.w(TAG, "Clip linkage watch failed: ${it.message}") }
        }
    }

    /**
     * The same linkage for a motion session's segment, and the hand-back
     * that keeps the clip following the motion: once the segment has ended —
     * it ran out its deadline, something cut it short, or it never came live —
     * the session rules on whether the motion still needs one, and rolls the
     * next segment while it does. The segment is listed on every event the
     * session has it on, a later session that adopted it included.
     */
    private fun watchSessionClip() {
        val history = captureHistoryStore
        scope.launch {
            runCatching {
                val recording = awaitClipRecording()
                if (recording != null) {
                    awaitClipIdle()
                    history?.let { linkClip(it, recording, sessionClipEventIds()) }
                }
            }.onFailure { Log.w(TAG, "Clip linkage watch failed: ${it.message}") }
            sessionStep { sessions.onClipEnded(nowMs(), sessionTiming()) }
        }
    }

    /** The recording a start just asked for, once the service confirms it; null if none does in time. */
    private suspend fun awaitClipRecording(): RecordingState.Recording? =
        withTimeoutOrNull(CLIP_START_TIMEOUT_MS) {
            recordingController.state.first { it is RecordingState.Recording }
        } as? RecordingState.Recording

    /** Waits for the confirmed recording to end; false if it is still running when the wait runs out. */
    private suspend fun awaitClipIdle(): Boolean =
        withTimeoutOrNull(CLIP_LINK_TIMEOUT_MS) { recordingController.state.first { it is RecordingState.Idle } } != null

    private fun sessionClipEventIds(): List<String> = synchronized(sessionLock) { sessions.clipEventIds() }

    /**
     * Links the clip that just finalized to each of [eventIds]: the newest
     * video the capture history recorded since [recording] began, by
     * MediaStore id and file name. The window is what keeps a recording a
     * user starts later from being claimed as this event's clip.
     */
    private suspend fun linkClip(
        history: CaptureHistoryStore,
        recording: RecordingState.Recording,
        eventIds: List<String>,
    ) {
        val windowEndMs = nowMs() + CLIP_TIMESTAMP_SLACK_MS
        val clip = history.history.value
            .filter {
                it.type == CaptureType.VIDEO &&
                    it.timestamp >= recording.startedAtMs - CLIP_TIMESTAMP_SLACK_MS &&
                    it.timestamp <= windowEndMs
            }
            .maxByOrNull { it.timestamp } ?: return
        val mediaId = DetectionEvent.clipMediaIdFromContentUri(clip.filePath) ?: return
        val linked = DetectionEventClip(clipMediaId = mediaId, clipFileName = clip.fileName)
        eventIds.forEach { eventId ->
            eventStore.updateEvent(eventId) { event -> event.withClip(linked) }
        }
    }

    private fun currentMinuteOfDay(): Int = minuteOfDayFrom(nowMs())

    /**
     * The ISO day index the arm-schedule mask bits reference (0 = Monday …
     * 6 = Sunday) — the shared [LocalWallClock] derivation, the same numbers
     * the automation scheduler reads.
     */
    private fun currentIsoDayIndex(): Int = isoDayIndexFrom(nowMs())

    /**
     * The event's snapshot — and, when there is none, the log line that says
     * why ([DetectionEventLogPolicy.snapshotAbsenceReason]): a thumbnail-less
     * event on a device reads back to its cause, and the event's own photo
     * stands in where it can ([onEventPhotoSaved]).
     */
    private fun eventSnapshot(): String? {
        val streaming = streamingManager()
        val frame = runCatching { streaming?.latestSnapshotJpeg() }.getOrNull()
        val snapshot = runCatching { prepareSnapshotBase64(frame) }.getOrNull()
        if (snapshot == null) {
            Log.i(
                TAG,
                "Event recorded without a snapshot: " +
                    DetectionEventLogPolicy.snapshotAbsenceReason(streaming != null, frame != null),
            )
        }
        return snapshot
    }

    /**
     * Trigger-time snapshot: the latest M-JPEG frame re-encoded at
     * [com.raulshma.lenscast.core.StreamDefaults.SNAPSHOT_TARGET_WIDTH_PX]
     * via the shared [JpegDownscaler] ladder — downscaled further until the
     * encoding fits the log policy's size cap — then base64-encoded. Null
     * when no frame was ever rendered or the frame cannot be decoded — the
     * event logs fine without it.
     */
    private fun prepareSnapshotBase64(frame: ByteArray?): String? {
        val bytes = JpegDownscaler.downscale(
            jpeg = frame,
            targetMaxPx = StreamDefaults.SNAPSHOT_TARGET_WIDTH_PX,
            quality = StreamDefaults.SNAPSHOT_JPEG_QUALITY,
            accepts = DetectionEventLogPolicy::acceptsSnapshot,
        ) ?: return null
        return encodeSnapshotBase64(bytes)
    }

    private fun encodeSnapshotBase64(bytes: ByteArray): String =
        java.util.Base64.getEncoder().encodeToString(bytes)

    companion object {
        private const val TAG = "DetectionCoordinator"
        private const val SOURCE = "lenscast"
        private const val MIN_CLIP_SECONDS = 5

        /**
         * ML gate throttle: at most one classification per this interval —
         * which also makes it the gap between an episode's two frames.
         */
        private const val ML_MIN_INTERVAL_MS = 1_000L

        /**
         * Why a gate look had no verdict. The wire's `gateReason` on a
         * `no_verdict` event: which of the ladder's fail-opens let it through.
         */
        private const val NO_VERDICT_MODEL = "model_unavailable"
        private const val NO_VERDICT_INFERENCE = "inference_failed"
        private const val NO_VERDICT_NO_FRAME = "no_frame"
        private const val NO_VERDICT_BUSY = "busy"

        /** Audio-model auto-request throttle; manual retries bypass it. */
        private const val AUDIO_MODEL_REQUEST_INTERVAL_MS = 60_000L

        /**
         * How long a clip's start has to be confirmed live. A start the
         * service never picks up must not hold a motion session's clip for
         * long: past this, the session treats the segment as over and the
         * motion decides whether another is started.
         */
        private const val CLIP_START_TIMEOUT_MS = 15 * 1000L

        /** Bounded wait for a live clip to finalize. */
        private const val CLIP_LINK_TIMEOUT_MS = 10 * 60 * 1000L

        /**
         * How often a running motion episode is heard while it lasts. Every
         * tick pushes the session's clip and close deadline ahead by their
         * full durations, so it needs to be well under the shortest post-roll
         * — and it bounds how long either outlives the motion, to about a
         * second.
         */
        private const val EPISODE_TICK_MS = 1_000L

        /** Clock-granularity slack when matching history entries to the recording's start stamp. */
        private const val CLIP_TIMESTAMP_SLACK_MS = 1_000L

        /**
         * Minute-of-day over the caller's clock — the shared [LocalWallClock]
         * derivation, companion-level so the [sinks] constructor default's
         * quiet-hours lambda can reach it (constructor defaults cannot touch
         * instance members).
         */
        private fun minuteOfDayFrom(nowMsValue: Long): Int =
            LocalWallClock.minuteOfDay(java.util.Calendar.getInstance().apply { timeInMillis = nowMsValue })

        /** The companion twin of [currentIsoDayIndex], same constructor-default rationale. */
        private fun isoDayIndexFrom(nowMsValue: Long): Int =
            LocalWallClock.isoDayIndex(java.util.Calendar.getInstance().apply { timeInMillis = nowMsValue })
    }
}

/**
 * What a motion session's alert says about its trigger, fixed when the
 * session opens: the detector's verdict on the episode that became the
 * event, and how the gate ruled — `off` when it was never in the way.
 */
private data class MotionEventFacts(
    val changedCells: Int?,
    val threshold: Float?,
    /** The gate outcome's wire name: `passed`, `no_verdict`, or `off`. */
    val gateOutcome: String,
    val gateReason: String?,
    val labels: List<String>,
    val labelScores: Map<String, Float>,
) {
    companion object {
        /** The gate was off: the episode is the event, and nobody ruled on it. */
        fun ungated(episode: MotionGateTracker.Episode) = MotionEventFacts(
            changedCells = episode.facts?.changedCells,
            threshold = episode.facts?.threshold,
            gateOutcome = MotionGateTracker.Outcome.OFF.wireName,
            gateReason = null,
            labels = emptyList(),
            labelScores = emptyMap(),
        )

        /** The gate passed [pass] — on a class it saw, or for want of a verdict. */
        fun passed(pass: MotionGateTracker.Step.Pass) = MotionEventFacts(
            changedCells = pass.episode.facts?.changedCells,
            threshold = pass.episode.facts?.threshold,
            gateOutcome = pass.outcome.wireName,
            gateReason = pass.reason,
            labels = pass.labels,
            labelScores = pass.scores,
        )
    }
}

/**
 * The Detection Coordinator's motion counters, for the detection stats. Each
 * is bumped from its own thread — the frame path, the ML worker, the timers.
 */
private class MotionStats(val sinceMs: Long) {
    val episodes = AtomicLong()
    val gatePassed = AtomicLong()
    val gateSuppressed = AtomicLong()
    val gateNoVerdict = AtomicLong()
    val sessions = AtomicLong()
}
