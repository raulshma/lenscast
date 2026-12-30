package com.raulshma.lenscast.capture

import android.Manifest
import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import androidx.camera.core.ImageCapture
import com.raulshma.lenscast.capture.DetectionEventStore
import com.raulshma.lenscast.capture.DetectionStatsStore
import com.raulshma.lenscast.capture.ml.AnalysisFrame
import com.raulshma.lenscast.capture.ml.AudioModelSpec
import com.raulshma.lenscast.capture.ml.DetectionModelSpec
import com.raulshma.lenscast.capture.ml.DownloadedModelStore
import com.raulshma.lenscast.capture.ml.ObjectClassifier
import com.raulshma.lenscast.capture.ml.ObjectDetectionEngine
import com.raulshma.lenscast.capture.ml.SoundClassifier
import com.raulshma.lenscast.capture.model.DetectionClassPolicy
import com.raulshma.lenscast.capture.model.DetectionEventDeepLink
import com.raulshma.lenscast.capture.model.CaptureHistory
import com.raulshma.lenscast.capture.model.CaptureType
import com.raulshma.lenscast.capture.model.RecordingConfig
import com.raulshma.lenscast.capture.model.RecordingTrigger
import com.raulshma.lenscast.camera.CameraService
import com.raulshma.lenscast.capture.motion.MotionCounters
import com.raulshma.lenscast.capture.motion.MotionEpisodeFacts
import com.raulshma.lenscast.capture.motion.MotionLiveView
import com.raulshma.lenscast.capture.motion.MotionSampleView
import com.raulshma.lenscast.core.DetectionAlert
import com.raulshma.lenscast.core.EventKind
import com.raulshma.lenscast.core.LocalWallClock
import com.raulshma.lenscast.core.SirenAutoStop
import com.raulshma.lenscast.core.StreamDefaults
import com.raulshma.lenscast.core.WebhookNotifier
import com.raulshma.lenscast.core.mqtt.MqttAlertPublisher
import com.raulshma.lenscast.core.push.WebPushSender
import com.raulshma.lenscast.data.CaptureHistoryStore
import com.raulshma.lenscast.data.SettingsDataStore
import com.raulshma.lenscast.streaming.StreamingManager
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.Base64
import java.util.Calendar
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.PriorityBlockingQueue
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicInteger

/**
 * First Robolectric pass over the REAL [DetectionCoordinator] dispatch — the
 * coordinator itself under test, with its collaborators either real
 * (SettingsDataStore, DetectionEventStore, RecordingController), inert by
 * construction (the webhook notifier configured to never dispatch, null
 * provider lambdas), or faked across the seams this refactor opened (the
 * [DetectionSink] fan-out list, the [ObjectClassifier]/[SoundClassifier]
 * classifier seams, the analysis-frame provider).
 *
 * Every test pins one CURRENT behavior discovered by reading the dispatch:
 * - the ML gate ladder: two empty verdicts before a suppression, a second
 *   episode taking the look under way over (never a second inference, never
 *   a blind pass), the throttle's wait, the re-check once per cooldown while
 *   motion lasts, the gate letting go when it is switched off mid-look, and
 *   fail-open on a crashed or unavailable engine;
 * - motion sessions: episodes inside the quiet time are one event (no
 *   second alert, no inference, a clip that runs on), the session's one look
 *   at the quiet time, the re-check's new session, the heartbeat that keeps a
 *   long episode's session alive, the clip's three-minute segments, and the
 *   sensor's ON/OFF across it all;
 * - the sink fan-out: historical sink order, one alert shape for every
 *   sink, the claimed actions riding the log with the exact strings the
 *   feed has always persisted, and — pinned, not fixed — a sink that
 *   THROWS aborts the later sinks AND the event-log write (today's
 *   semantics: the real sinks are fail-open by contract, and the
 *   coordinator adds no try/catch of its own);
 * - quiet hours: the notification sink is held, the webhook claim and the
 *   log entry are not (quiet hours silence the phone, not the integrations);
 * - the arm schedule: a disarmed motion dispatches nothing and logs
 *   nothing, while tamper bypasses the schedule and never records or
 *   auto-photos;
 * - the sound-classification seam feed gating;
 * - the auto-photo's link back to its event: the saved photo names the event
 *   (by its gallery entry) once it lands, stands in as the snapshot only when
 *   the stream had no frame, and a missing snapshot logs which fact explains
 *   it.
 *
 * The coordinator's dispatch scope is injected as `Dispatchers.Unconfined`,
 * so the whole fan-out runs synchronously on the caller up to the first
 * real suspension — the ML-gate tests only await because their verdicts
 * land on the coordinator's single ML worker thread. The gate's own timers
 * (a second frame, a re-check) are a fake the tests fire by hand.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DetectionCoordinatorTest {

    private lateinit var context: Context
    private lateinit var store: SettingsDataStore
    private lateinit var eventStore: DetectionEventStore
    private lateinit var recordingController: RecordingController

    /** The mutable clock the coordinator reads; tests advance it to drive the throttle. */
    private var nowMsValue = BASE_NOW_MS

    /** The gate's timers (a second frame, a re-check), each waiting here until a test fires it. */
    private val gateTimers = FakeGateScheduler()

    /** The session's timers (its close deadline, the state refresh, the episode heartbeat), by due time. */
    private val sessionTimers = FakeSessionScheduler { nowMsValue }

    /** What the gate is told when a re-check comes due: is the motion still under way? */
    private var motionUnderWay = false

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        // One SettingsDataStore for the whole class run: the underlying
        // DataStore is already a classloader-wide singleton (see the reset
        // note below), and a fresh instance per test would spin up ~a hundred
        // new Eagerly-shared flows per method against the same store.
        // shareInScope is Unconfined on purpose: the default Default-pool
        // scope makes every setFlag/awaitFlag hostage to worker scheduling,
        // which under a loaded JVM (this box runs several builds at once)
        // stalled a write's emission past the 30 s budget. Unconfined
        // propagates each re-emission on the writing thread, so settings
        // land independent of pool load.
        if (!::store.isInitialized) {
            store = SettingsDataStore(
                context,
                shareInScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            )
        }
        eventStore = DetectionEventStore.get(
            context,
            statsStore = DetectionStatsStore(java.io.File(context.filesDir, "test_detection_stats.json")),
        )
        eventStore.clear()
        recordingController = RecordingController(context)
        nowMsValue = BASE_NOW_MS
        resetDetectionSettings()
    }

    /**
     * The `preferencesDataStore` delegate is a classloader singleton, so the
     * store — and its persisted file — spans every test in this class run: a
     * flag one test saves leaks into the next (a leftover disarmed arm
     * schedule silently drops later sound events). Every test therefore
     * starts from the persisted defaults its dispatch assumes.
     */
    private fun resetDetectionSettings() {
        setFlag(store.motionArmScheduleEnabled, expected = false) { store.saveMotionArmScheduleEnabled(false) }
        setFlag(store.alertQuietHoursEnabled, expected = false) { store.saveAlertQuietHoursEnabled(false) }
        setFlag(store.motionDetectionEnabled, expected = true) { store.saveMotionDetectionEnabled(true) }
        setFlag(store.mlDetectionEnabled, expected = false) { store.saveMlDetectionEnabled(false) }
        setFlag(store.motionRecordingEnabled, expected = false) { store.saveMotionRecordingEnabled(false) }
        setFlag(store.soundDetectionEnabled, expected = false) { store.saveSoundDetectionEnabled(false) }
        setFlag(store.soundClassificationEnabled, expected = false) { store.saveSoundClassificationEnabled(false) }
        setFlag(store.soundRecordingEnabled, expected = false) { store.saveSoundRecordingEnabled(false) }
        setInt(store.motionCooldownSeconds, StreamDefaults.MOTION_COOLDOWN_SECONDS_DEFAULT) { store.saveMotionCooldownSeconds(it) }
    }

    // ── the ML gate ladder, on a fake classifier ──

    @Test
    fun `two empty verdicts in a row suppress the motion event entirely`() {
        val classifier = FakeObjectClassifier { ObjectDetectionEngine.Classification.Success(emptyList()) }
        val webhook = FakeSink(DetectionEventAction.WEBHOOK)
        val coordinator = coordinator(
            sinks = listOf(webhook),
            objectClassifier = classifier,
            analysisFrame = testFrame(),
        )
        enableMlGate()
        setFlag(store.motionRecordingEnabled) { store.saveMotionRecordingEnabled(true) }

        coordinator.onMotion(42.0)
        awaitUntil { classifier.classifyCalls.get() == 1 }
        // One empty frame is no verdict: the episode is held for a second
        // look, a second out.
        awaitGateTimer()
        assertEquals(listOf(SECOND_FRAME_MS), gateTimers.delays())

        fireGateTimer()
        awaitUntil { classifier.classifyCalls.get() == 2 }
        // The suppressed verdict runs on the ML worker right after classify
        // returns — settle (suppression is a silent non-dispatch, there is
        // nothing observable to await), then pin the silence: no sinks, no
        // log entry.
        awaitGateTimer()
        Thread.sleep(500)

        assertEquals(0, eventStore.count())
        assertTrue(webhook.dispatched.isEmpty())
        // What the silence left behind: a re-check a cooldown out. No motion
        // is under way by the time it fires, so it costs no inference.
        assertEquals(listOf(COOLDOWN_MS), gateTimers.delays())
        fireGateTimer()
        Thread.sleep(300)
        assertEquals(2, classifier.classifyCalls.get())
        assertTrue("a re-check without motion books nothing", gateTimers.isEmpty())
    }

    @Test
    fun `one empty verdict does not suppress - the second frame decides`() {
        val seen = AtomicInteger()
        val classifier = FakeObjectClassifier {
            if (seen.incrementAndGet() == 1) {
                ObjectDetectionEngine.Classification.Success(emptyList())
            } else {
                ObjectDetectionEngine.Classification.Success(listOf(DetectionClassPolicy.Detection("cat", 0.9f)))
            }
        }
        val coordinator = coordinator(
            sinks = emptyList(),
            objectClassifier = classifier,
            analysisFrame = testFrame(),
        )
        enableMlGate()
        setFlag(store.motionRecordingEnabled) { store.saveMotionRecordingEnabled(true) }

        coordinator.onMotion(42.0, listOf("Porch"))
        awaitUntil { classifier.classifyCalls.get() == 1 }
        awaitGateTimer() // held, not shipped and not suppressed
        assertEquals(0, eventStore.count())

        fireGateTimer()

        awaitUntil { eventStore.count() == 1 }
        val entry = eventStore.events().single()
        assertEquals(listOf("cat"), entry.labels)
        assertEquals(listOf("Porch"), entry.zones)
        assertEquals(2, classifier.classifyCalls.get())
        assertTrue("a pass books nothing further", gateTimers.isEmpty())
    }

    @Test
    fun `an allowed-class verdict lets the event through with its labels, clip hint, and one alert identity`() {
        val classifier = FakeObjectClassifier {
            ObjectDetectionEngine.Classification.Success(
                listOf(
                    DetectionClassPolicy.Detection("person", 0.9f, DetectionClassPolicy.Box(0.3f, 0.2f, 0.5f, 0.9f)),
                    DetectionClassPolicy.Detection("car", 0.2f), // below the 60% floor
                ),
            )
        }
        val webhook = FakeSink(DetectionEventAction.WEBHOOK)
        val mqtt = FakeSink(DetectionEventAction.MQTT)
        val push = FakeSink(DetectionEventAction.PUSH)
        val notify = FakeSink(DetectionEventAction.NOTIFY)
        val coordinator = coordinator(
            sinks = listOf(webhook, mqtt, push, notify),
            objectClassifier = classifier,
            analysisFrame = testFrame(),
        )
        enableMlGate()
        setFlag(store.motionRecordingEnabled) { store.saveMotionRecordingEnabled(true) }

        coordinator.onMotion(42.0)
        awaitUntil { eventStore.count() == 1 }

        val entry = eventStore.events().single()
        assertEquals("motion", entry.type)
        assertEquals(listOf("person"), entry.labels)
        // The four sinks in the historical order — and no `recording` yet:
        // this dispatch logs the sinks, while the Recorded action is the
        // clip linkage's claim, made only once a clip finalizes and links
        // (issue #30; unwired history here, so none ever does).
        assertEquals(
            listOf("webhook", "mqtt", "push", "notify"),
            entry.dispatchedActions,
        )
        // One alert shape feeds every sink, carrying the gate's labels.
        val alerts = listOf(webhook, mqtt, push, notify).map { sink -> sink.dispatched.single().alert }
        assertTrue(alerts.all { it === alerts[0] }) // literally one instance
        assertEquals(EventKind.MOTION, alerts[0].kind)
        assertEquals(listOf("person"), alerts[0].labels)
        assertNull(alerts[0].snapshotJpegBase64) // no streaming manager in this test
        // The push sink carries the event id and the clip hint: a bounded
        // recording was started by this same dispatch (the hint is the
        // start's; the Recorded action on the log waits for the linkage).
        assertEquals(entry.id, push.dispatched.single().eventId)
        assertTrue(push.dispatched.single().clipAvailable)
        // One look was all it took: no second frame, no re-check.
        assertEquals(1, classifier.classifyCalls.get())
        assertTrue(gateTimers.isEmpty())
        // The frame as the gate accepted it is kept for the live overlay, its
        // box in upright picture fractions.
        assertEquals(
            listOf(DetectionClassPolicy.Detection("person", 0.9f, DetectionClassPolicy.Box(0.3f, 0.2f, 0.5f, 0.9f))),
            coordinator.latestGateDetections(),
        )
    }

    @Test
    fun `a second episode inside the throttle window is looked at once the interval passes, not passed blind`() {
        val classifier = FakeObjectClassifier {
            ObjectDetectionEngine.Classification.Success(listOf(DetectionClassPolicy.Detection("person", 0.9f)))
        }
        val coordinator = coordinator(
            sinks = emptyList(),
            objectClassifier = classifier,
            analysisFrame = testFrame(),
            // No per-event cooldown: the ladder itself is under test here.
            motionCooldownMs = { 0L },
        )
        enableMlGate()
        setFlag(store.motionRecordingEnabled) { store.saveMotionRecordingEnabled(true) }

        coordinator.onMotion(1.0, listOf("first"))
        awaitUntil { eventStore.count() == 1 } // classified event, labeled
        assertEquals(1, classifier.classifyCalls.get())

        awaitSessionCloseBooked()
        fireSessionTimer() // a zero quiet time: the session it opened closes at once

        nowMsValue += 500 // < the 1s ML throttle window
        coordinator.onMotion(2.0, listOf("second"))
        // Nothing passes blind: the episode waits out what is left of the interval.
        awaitGateTimer()
        assertEquals(listOf(SECOND_FRAME_MS - 500), gateTimers.delays())
        Thread.sleep(300)
        assertEquals(1, eventStore.count())
        assertEquals(1, classifier.classifyCalls.get())

        fireGateTimer() // ...and is then looked at like any other episode.

        awaitUntil { eventStore.count() == 2 }
        val second = eventStore.events().first { it.zones == listOf("second") }
        assertEquals(listOf("person"), second.labels)
        assertEquals(2, classifier.classifyCalls.get())
    }

    @Test
    fun `a burst arriving mid-classification takes the look over - one alert, the newcomer's, not two`() {
        val classifier = FakeObjectClassifier {
            ObjectDetectionEngine.Classification.Success(listOf(DetectionClassPolicy.Detection("person", 0.9f)))
        }
        classifier.block = CountDownLatch(1)
        val coordinator = coordinator(
            sinks = emptyList(),
            objectClassifier = classifier,
            analysisFrame = testFrame(),
            motionCooldownMs = { 0L },
        )
        enableMlGate()
        setFlag(store.motionRecordingEnabled) { store.saveMotionRecordingEnabled(true) }

        coordinator.onMotion(1.0, listOf("first")) // occupies the single ML worker
        awaitUntil { classifier.classifyCalls.get() == 1 }
        coordinator.onMotion(2.0, listOf("second")) // the same scene, still moving: it takes the look over
        Thread.sleep(300)
        assertEquals("no blind pass while the look is in flight", 0, eventStore.count())

        classifier.block?.countDown() // let the verdict land

        awaitUntil { eventStore.count() == 1 }
        Thread.sleep(300)
        val entry = eventStore.events().single()
        assertEquals("the alert is the newcomer's episode", listOf("second"), entry.zones)
        assertEquals(listOf("person"), entry.labels)
        assertEquals(1, classifier.classifyCalls.get()) // one in flight at a time, and one was enough
        assertTrue(gateTimers.isEmpty())
    }

    // ── motion sessions: recurring motion is one event ──
    // The detector reports episode starts. A session opens on the first
    // episode that becomes an event and alerts once; the episodes inside the
    // quiet time are that event's own motion — they hold the session and run
    // its clip, and alert nobody. The session's timers (its close deadline,
    // the state refresh, the heartbeat) are a fake the tests fire by hand.
    //
    // Every gate-on test here has motion recording on, as the gate-ladder
    // tests above do. With it off, a pass on the ML worker takes the auto-photo
    // path, whose off-Main hop to the main looper never comes back under
    // Robolectric's paused looper: the single ML worker is parked for good,
    // and the session's look at the quiet time queues behind it. (The
    // gate-off tests take the same path on the test thread, which is the main
    // thread — a direct call, no hop.)

    @Test
    fun `an episode inside the quiet time is the session's own motion - no look, no second alert`() {
        val classifier = FakeObjectClassifier {
            ObjectDetectionEngine.Classification.Success(listOf(DetectionClassPolicy.Detection("person", 0.9f)))
        }
        val coordinator = coordinator(
            sinks = emptyList(),
            objectClassifier = classifier,
            analysisFrame = testFrame(),
            motionCooldownMs = { 10_000L },
        )
        enableMlGate()
        setFlag(store.motionRecordingEnabled) { store.saveMotionRecordingEnabled(true) }

        coordinator.onMotion(1.0)
        awaitUntil { eventStore.count() == 1 }

        // Well past the ladder's own one-second interval, twice over.
        nowMsValue += 3_000
        coordinator.onMotion(2.0)
        nowMsValue += 3_000
        coordinator.onMotion(3.0)
        Thread.sleep(500)

        assertEquals("one event for the visit", 1, eventStore.count())
        assertEquals("the session's own motion never reaches the engine", 1, classifier.classifyCalls.get())
        assertTrue("and books no look", gateTimers.isEmpty())
    }

    @Test
    fun `a visit is one alert, one log entry, and a clip that runs on with every episode`() {
        val webhook = FakeSink(DetectionEventAction.WEBHOOK)
        val push = FakeSink(DetectionEventAction.PUSH)
        val recorder = FakeClipRecorder()
        val mqtt = FakeMqtt()
        val coordinator = coordinator(
            sinks = listOf(MqttDetectionSink { mqtt.publisher }, webhook, push),
            analysisFrame = testFrame(),
            motionCooldownMs = { 10_000L },
            motionPostRollMs = { 5_000L },
            recorder = recorder,
            mqtt = mqtt.publisher,
        )
        setFlag(store.motionRecordingEnabled) { store.saveMotionRecordingEnabled(true) }

        coordinator.onMotion(1.0, listOf("Porch"))
        awaitUntil { eventStore.count() == 1 }
        recorder.confirm()

        // The clip starts with the session, a post-roll long...
        assertEquals(5L, recorder.starts.single().config.durationSeconds)
        assertEquals(RecordingTrigger.MOTION, recorder.starts.single().config.trigger)
        // ...and everything went out the once: the sinks in order, no
        // `recording` claim yet — that is the clip linkage's, once the
        // session's clip finalizes and links (issue #30).
        assertEquals(listOf("mqtt", "webhook", "push"), eventStore.events().single().dispatchedActions)
        assertTrue(push.dispatched.single().clipAvailable)

        nowMsValue += 3_000
        coordinator.onMotion(2.0, listOf("Porch"))
        nowMsValue += 3_000
        coordinator.onMotion(3.0, listOf("Step"))
        // The clip runs on: the post-roll after the latest episode.
        assertEquals(listOf(BASE_NOW_MS + 8_000L, BASE_NOW_MS + 11_000L), recorder.extends)

        Thread.sleep(300)
        assertEquals(1, eventStore.count())
        assertEquals(1, webhook.dispatched.size)
        assertEquals(1, mqtt.events)
        assertTrue("no state refresh before 20 s, and no close", mqtt.states.isEmpty())
    }

    @Test
    fun `a clip start the recorder refuses claims no recording - the event ships without a clip it never had`() {
        // The busy-start shape of issue #31 seen from the detector: a manual
        // take (or the loop) holds the recorder when motion fires. The
        // service used to drop the start while the log still said
        // "recording" and the session asked deadlines of a clip that did not
        // exist; the controller's verdict now closes that before the intent.
        val recorder = FakeClipRecorder(verdict = RecordingStart.AlreadyActive)
        val push = FakeSink(DetectionEventAction.PUSH)
        val coordinator = coordinator(
            sinks = listOf(push),
            analysisFrame = testFrame(),
            motionCooldownMs = { 10_000L },
            motionPostRollMs = { 5_000L },
            recorder = recorder,
        )
        setFlag(store.motionRecordingEnabled) { store.saveMotionRecordingEnabled(true) }

        coordinator.onMotion(1.0, listOf("Porch"))
        awaitUntil { eventStore.count() == 1 }

        // The event itself is unaffected — it is logged, and the sinks fan
        // out — but recording is not among its actions...
        assertEquals(listOf("push"), eventStore.events().single().dispatchedActions)
        assertEquals(false, push.dispatched.single().clipAvailable)
        // ...no start was taken...
        assertTrue("a refused start must not be recorded as the session's clip", recorder.starts.isEmpty())

        // ...and the episode that follows asks no deadline of it.
        nowMsValue += 3_000
        coordinator.onMotion(2.0, listOf("Step"))
        assertTrue("no deadline for a clip that never started", recorder.extends.isEmpty())
        Thread.sleep(300)
        assertEquals("the visit is still one event", 1, eventStore.count())
    }

    @Test
    fun `an accepted recording claims no Recorded action until its clip links - the sinks still get the clip hint`() {
        // Issue #30's dashboard lie, from the detector's side: the start
        // being accepted is not a clip saved. The event logs without the
        // recording action (the linkage claims it later, once a clip
        // finalizes and links — see DetectionEventClipLinkTest), while
        // the alert fan-out still hears that a bounded recording is on
        // its way for this event.
        val push = FakeSink(DetectionEventAction.PUSH)
        val recorder = FakeClipRecorder()
        val coordinator = coordinator(
            sinks = listOf(push),
            analysisFrame = testFrame(),
            motionCooldownMs = { 10_000L },
            motionPostRollMs = { 5_000L },
            recorder = recorder,
        )
        setFlag(store.motionRecordingEnabled) { store.saveMotionRecordingEnabled(true) }

        coordinator.onMotion(1.0, listOf("Porch"))
        awaitUntil { eventStore.count() == 1 }
        recorder.confirm()

        val entry = eventStore.events().single()
        assertEquals(listOf("push"), entry.dispatchedActions)
        assertNull("no clip has finalized, so none has linked", entry.clipMediaId)
        assertTrue("the sinks still learn a recording is under way for this event", push.dispatched.single().clipAvailable)
    }

    @Test
    fun `the Recorded action lands when the session clip finalizes and links`() {
        // The other half of the claim's move (issue #30): the same session
        // clip, once it finalizes into the capture history, links to the
        // event — and the linkage is what puts `recording` on the event,
        // after the dispatch-time sinks.
        val history = CaptureHistoryStore(context)
        val push = FakeSink(DetectionEventAction.PUSH)
        val recorder = FakeClipRecorder()
        val coordinator = coordinator(
            sinks = listOf(push),
            analysisFrame = testFrame(),
            motionCooldownMs = { 10_000L },
            motionPostRollMs = { 5_000L },
            recorder = recorder,
            captureHistoryStore = history,
        )
        setFlag(store.motionRecordingEnabled) { store.saveMotionRecordingEnabled(true) }

        coordinator.onMotion(1.0, listOf("Porch"))
        awaitUntil { eventStore.count() == 1 }
        recorder.confirm(BASE_NOW_MS)

        val unlinked = eventStore.events().single()
        assertEquals(listOf("push"), unlinked.dispatchedActions)
        assertNull(unlinked.clipMediaId)

        // A newer, unrelated clip must never win the link, even in the same second.
        val clipId = requireNotNull(recorder.starts.single().config.detectionClipId)
        history.add(
            CaptureHistory(
                id = "clip-77",
                detectionClipId = clipId,
                type = CaptureType.VIDEO,
                fileName = "VID_77.mp4",
                filePath = "content://media/external/video/media/77",
                timestamp = BASE_NOW_MS,
                fileSizeBytes = 123_456L,
                durationMs = 5_000L,
            ),
        )
        history.add(
            history.history.value.single().copy(
                id = "clip-78",
                detectionClipId = "different-segment",
                fileName = "VID_78.mp4",
                filePath = "content://media/external/video/media/78",
                timestamp = BASE_NOW_MS + 1,
            ),
        )
        recorder.end()

        awaitUntil("the clip link never reached the event") {
            eventStore.events().single().clipMediaId == 77L
        }
        val linked = eventStore.events().single()
        assertEquals("VID_77.mp4", linked.clipFileName)
        assertEquals(listOf("push", "recording"), linked.dispatchedActions)
    }

    @Test
    fun `the sensor goes on with the event, is refreshed every 20 seconds while the session stays open, and off at the close`() {
        val mqtt = FakeMqtt()
        val coordinator = coordinator(
            sinks = listOf(MqttDetectionSink { mqtt.publisher }),
            analysisFrame = testFrame(),
            // A quiet time long enough for the visit to outlast two refreshes.
            motionCooldownMs = { 60_000L },
            mqtt = mqtt.publisher,
        )

        coordinator.onMotion(1.0)
        awaitUntil { eventStore.count() == 1 }
        // The event's own dispatch is the ON.
        assertEquals(1, mqtt.events)
        assertTrue(mqtt.states.isEmpty())

        fireSessionTimer() // the heartbeat's first tick: no episode is under way, it ends there
        assertEquals(BASE_NOW_MS + 1_000L, nowMsValue)

        fireSessionTimer()
        assertEquals(BASE_NOW_MS + 20_000L, nowMsValue)
        assertEquals(listOf(true), mqtt.states)

        fireSessionTimer()
        assertEquals(BASE_NOW_MS + 40_000L, nowMsValue)
        assertEquals(listOf(true, true), mqtt.states)

        fireSessionTimer()
        assertEquals("the close, a quiet time after the event", BASE_NOW_MS + 60_000L, nowMsValue)
        assertEquals(listOf(true, true, false), mqtt.states)
    }

    @Test
    fun `the quiet time starts over at every episode inside the session, and a second event follows only a quiet time without motion`() {
        val mqtt = FakeMqtt()
        val coordinator = coordinator(
            sinks = emptyList(),
            analysisFrame = testFrame(),
            motionCooldownMs = { 10_000L },
            mqtt = mqtt.publisher,
        )

        coordinator.onMotion(1.0, listOf("first"))
        awaitUntil { eventStore.count() == 1 }
        val firstId = eventStore.events().single().id

        nowMsValue += 5_000
        coordinator.onMotion(2.0, listOf("held"))

        // The first deadline comes and goes with the session still open.
        fireSessionTimersUntil(BASE_NOW_MS + 10_000L)
        assertTrue("the held episode's arrival started the quiet time over", mqtt.states.isEmpty())

        val closedAt = fireUntilClosed(mqtt)
        assertEquals("a full quiet time after the last episode", BASE_NOW_MS + 15_000L, closedAt)
        assertEquals(listOf(false), mqtt.states)

        coordinator.onMotion(3.0, listOf("second"))
        awaitUntil { eventStore.count() == 2 }
        val second = eventStore.events().first()
        assertNotEquals(firstId, second.id)
        assertEquals(listOf("second"), second.zones)
    }

    @Test
    fun `the quiet time follows the persisted motion cooldown`() {
        setInt(store.motionCooldownSeconds, 2) { store.saveMotionCooldownSeconds(it) }
        val mqtt = FakeMqtt()
        val coordinator = coordinator(sinks = emptyList(), analysisFrame = testFrame(), mqtt = mqtt.publisher)

        coordinator.onMotion(1.0)
        awaitUntil { eventStore.count() == 1 }

        nowMsValue += 1_999
        coordinator.onMotion(2.0)

        fireSessionTimersUntil(BASE_NOW_MS + 2_000L)
        assertTrue("still open at the first deadline", mqtt.states.isEmpty())
        assertEquals("the persisted 2 s, from the last episode", BASE_NOW_MS + 3_999L, fireUntilClosed(mqtt))
    }

    @Test
    fun `unverified motion at the quiet time gets one look - a pass holds the session, with no second alert`() {
        val classifier = FakeObjectClassifier {
            ObjectDetectionEngine.Classification.Success(listOf(DetectionClassPolicy.Detection("person", 0.9f)))
        }
        val mqtt = FakeMqtt()
        val coordinator = coordinator(
            sinks = emptyList(),
            objectClassifier = classifier,
            analysisFrame = testFrame(),
            motionCooldownMs = { 10_000L },
            mqtt = mqtt.publisher,
        )
        enableMlGate()
        setFlag(store.motionRecordingEnabled) { store.saveMotionRecordingEnabled(true) }

        coordinator.onMotion(1.0, listOf("Porch"))
        awaitUntil { eventStore.count() == 1 }

        // A second episode the gate has not verified: it holds the session,
        // and the close deadline stays with the first pass.
        nowMsValue += 2_000
        coordinator.onMotion(2.0, listOf("Porch"))
        assertEquals(1, classifier.classifyCalls.get())

        fireSessionTimersUntil(BASE_NOW_MS + 10_000L) // the quiet time of that pass runs out
        awaitUntil { classifier.classifyCalls.get() == 2 }
        Thread.sleep(300)

        assertTrue("a pass holds the session: no close", mqtt.states.isEmpty())
        assertEquals(1, eventStore.count())
        assertTrue("the look passed at once: nothing further booked", gateTimers.isEmpty())

        // Held for another whole quiet time, and then closed like any session.
        assertEquals(BASE_NOW_MS + 20_000L, fireUntilClosed(mqtt))
        assertEquals("[refresh at 20 s, close]", listOf(true, false), mqtt.states)
    }

    @Test
    fun `a look that misses at the quiet time closes the session, and the next gap counts from that close`() {
        val seen = AtomicInteger()
        val classifier = FakeObjectClassifier {
            // A person walked through (passed at once); what moves now is a tree.
            ObjectDetectionEngine.Classification.Success(
                if (seen.incrementAndGet() == 1) listOf(DetectionClassPolicy.Detection("person", 0.9f)) else emptyList(),
            )
        }
        val mqtt = FakeMqtt()
        val coordinator = coordinator(
            sinks = emptyList(),
            objectClassifier = classifier,
            analysisFrame = testFrame(),
            motionCooldownMs = { 10_000L },
            mqtt = mqtt.publisher,
        )
        enableMlGate()
        setFlag(store.motionRecordingEnabled) { store.saveMotionRecordingEnabled(true) }

        coordinator.onMotion(1.0, listOf("Porch"))
        awaitUntil { eventStore.count() == 1 }

        nowMsValue += 2_000
        coordinator.onMotion(2.0, listOf("tree"))
        fireSessionTimersUntil(BASE_NOW_MS + 10_000L)
        awaitUntil { classifier.classifyCalls.get() == 2 }
        fireGateTimer() // the look's second frame, a miss too

        awaitUntil { mqtt.states == listOf(false) }
        assertEquals("two frames, and no more", 3, classifier.classifyCalls.get())
        assertEquals(1, eventStore.count())
        // The close publishes first; the gate books its re-check after it.
        awaitGateTimer()
        assertEquals("suppressed, with a re-check a quiet time out", listOf(COOLDOWN_MS), gateTimers.delays())

        // The admission stamp moved with the close: an episode inside the
        // quiet time after it is dropped before the gate, and never extends
        // the gap.
        nowMsValue += 5_000
        coordinator.onMotion(3.0)
        Thread.sleep(300)
        assertEquals(3, classifier.classifyCalls.get())

        nowMsValue += 5_000 // a quiet time on from the look the close came out of
        coordinator.onMotion(4.0)
        awaitUntil { classifier.classifyCalls.get() == 4 }
        assertEquals(SECOND_FRAME_MS, gateTimers.delays().last())
    }

    @Test
    fun `a re-check's pass after a closed session opens a new one, with its own alert`() {
        val seen = AtomicInteger()
        val classifier = FakeObjectClassifier {
            // A person walks past the porch (passed at once). A tree on the
            // step keeps moving after: two empty looks close the session, and
            // the re-check a quiet time later finds a person there.
            ObjectDetectionEngine.Classification.Success(
                if (seen.incrementAndGet() == 1 || seen.get() >= 4) listOf(DetectionClassPolicy.Detection("person", 0.9f)) else emptyList(),
            )
        }
        val mqtt = FakeMqtt()
        val coordinator = coordinator(
            sinks = emptyList(),
            objectClassifier = classifier,
            analysisFrame = testFrame(),
            motionCooldownMs = { COOLDOWN_MS },
            mqtt = mqtt.publisher,
        )
        enableMlGate()
        setFlag(store.motionRecordingEnabled) { store.saveMotionRecordingEnabled(true) }

        coordinator.onMotion(1.0, listOf("Porch"))
        awaitUntil { eventStore.count() == 1 }
        nowMsValue += 2_000
        coordinator.onMotion(2.0, listOf("Step"))
        fireSessionTimersUntil(BASE_NOW_MS + COOLDOWN_MS)
        awaitUntil { classifier.classifyCalls.get() == 2 }
        fireGateTimer()
        awaitUntil { mqtt.states == listOf(false) } // the session is over; its one look missed twice

        // The motion is still under way a quiet time later: the re-check looks,
        // and passes — a new session, answering for the episode it looked at.
        motionUnderWay = true
        fireGateTimer()
        motionUnderWay = false

        awaitUntil { eventStore.count() == 2 }
        val second = eventStore.events().first()
        assertEquals(listOf("person"), second.labels)
        assertEquals(listOf("Step"), second.zones)
        assertEquals(4, classifier.classifyCalls.get())
        // The new session runs its own quiet time from the pass that opened
        // it; the first session's stale refresh fires on the way and says
        // nothing.
        val closedAt = BASE_NOW_MS + COOLDOWN_MS + SECOND_FRAME_MS + COOLDOWN_MS + COOLDOWN_MS
        assertEquals(closedAt, fireUntilClosed(mqtt, offs = 2))
        assertEquals(listOf(false, false), mqtt.states)
    }

    @Test
    fun `an episode still running keeps the session and its clip alive - thirty seconds of motion, one event`() {
        val recorder = FakeClipRecorder()
        val mqtt = FakeMqtt()
        val coordinator = coordinator(
            sinks = emptyList(),
            analysisFrame = testFrame(),
            motionCooldownMs = { 15_000L },
            motionPostRollMs = { 5_000L },
            recorder = recorder,
            mqtt = mqtt.publisher,
        )
        setFlag(store.motionRecordingEnabled) { store.saveMotionRecordingEnabled(true) }

        coordinator.onMotion(1.0)
        awaitUntil { eventStore.count() == 1 }
        recorder.confirm()
        motionUnderWay = true

        // The episode is reported once; thirty seconds of it are thirty ticks.
        // Every other timer due on the way fires too: the deadlines each tick
        // supersedes, and the state refresh at 20 s.
        fireSessionTimersUntil(BASE_NOW_MS + 30_000)

        assertEquals(BASE_NOW_MS + 30_000L, nowMsValue)
        assertEquals(
            "a clip that runs on with every tick, a post-roll ahead",
            (1..30).map { BASE_NOW_MS + it * 1_000L + 5_000L },
            recorder.extends,
        )
        assertEquals(1, recorder.starts.size)
        assertEquals("one event, two quiet times in", 1, eventStore.count())
        assertEquals("the sensor state went out again at 20 s, and the session never closed", listOf(true), mqtt.states)

        // The episode ends: the session closes a quiet time after the last
        // tick, and the clip is left to run out the post-roll it already has.
        motionUnderWay = false
        assertEquals(BASE_NOW_MS + 45_000L, fireUntilClosed(mqtt))
        assertEquals(listOf(true, true, false), mqtt.states)
        assertEquals(BASE_NOW_MS + 35_000L, recorder.extends.last())
    }

    @Test
    fun `a clip runs in segments of three minutes, rolling over while the motion goes on`() {
        val recorder = FakeClipRecorder()
        val mqtt = FakeMqtt()
        val coordinator = coordinator(
            sinks = emptyList(),
            analysisFrame = testFrame(),
            motionCooldownMs = { 10_000L },
            motionPostRollMs = { 5_000L },
            recorder = recorder,
            mqtt = mqtt.publisher,
        )
        setFlag(store.motionRecordingEnabled) { store.saveMotionRecordingEnabled(true) }

        coordinator.onMotion(1.0)
        awaitUntil { eventStore.count() == 1 }
        recorder.confirm()
        motionUnderWay = true

        // Three minutes of motion, a tick a second, right up to the cap.
        val cap = BASE_NOW_MS + 180_000L
        fireSessionTimersUntil(cap)
        assertEquals(cap, nowMsValue)
        assertEquals("no deadline the session moves ever outlives the segment's cap", cap, recorder.extends.last())

        recorder.end() // the first segment finalizes, on time
        awaitUntil("the session never rolled the clip over") { recorder.starts.size == 2 }
        assertEquals("rolled over: the post-roll after the last motion", 5L, recorder.starts[1].config.durationSeconds)
        assertEquals("still the one event", 1, eventStore.count())
        assertEquals("still the one session", listOf(true, true, true, true, true, true, true, true, true), mqtt.states)

        // The motion ends with the second segment: no third.
        recorder.confirm()
        motionUnderWay = false
        fireSessionTimer() // the tick that finds the episode over
        nowMsValue = cap + 5_000L
        recorder.end()
        Thread.sleep(300)
        assertEquals(2, recorder.starts.size)
        assertEquals("and the session closes a quiet time after its last motion", cap + 10_000L, fireUntilClosed(mqtt))
        assertEquals(false, mqtt.states.last())
    }

    @Test
    fun `motion detection switched off ends the session at once, its clip with it`() {
        val recorder = FakeClipRecorder()
        val mqtt = FakeMqtt()
        val coordinator = coordinator(
            sinks = emptyList(),
            analysisFrame = testFrame(),
            motionCooldownMs = { 60_000L },
            recorder = recorder,
            mqtt = mqtt.publisher,
        )
        setFlag(store.motionRecordingEnabled) { store.saveMotionRecordingEnabled(true) }

        coordinator.onMotion(1.0)
        awaitUntil { eventStore.count() == 1 }
        recorder.confirm()
        assertTrue(mqtt.states.isEmpty())

        setFlag(store.motionDetectionEnabled, expected = false) { store.saveMotionDetectionEnabled(false) }

        awaitUntil { mqtt.states == listOf(false) }
        assertEquals("the clip is re-aimed to end now, through the policy path", listOf(BASE_NOW_MS), recorder.extends)
        // And nothing the detector might still report becomes an event.
        coordinator.onMotion(2.0)
        Thread.sleep(300)
        assertEquals(1, eventStore.count())
    }

    @Test
    fun `an arm schedule that ends mid-visit closes the session at its next tick, its clip with it`() {
        val recorder = FakeClipRecorder()
        val mqtt = FakeMqtt()
        val coordinator = coordinator(
            sinks = emptyList(),
            analysisFrame = testFrame(),
            motionCooldownMs = { 60_000L },
            recorder = recorder,
            mqtt = mqtt.publisher,
        )
        setFlag(store.motionRecordingEnabled) { store.saveMotionRecordingEnabled(true) }

        coordinator.onMotion(1.0)
        awaitUntil { eventStore.count() == 1 }
        recorder.confirm()
        motionUnderWay = true // the visit is still under way

        disarmScheduleForNow()
        fireSessionTimer() // the heartbeat's next tick, a second on

        assertEquals(listOf(false), mqtt.states)
        assertEquals(listOf(BASE_NOW_MS + 1_000L), recorder.extends)
    }

    @Test
    fun `a crashed classification fails open and ships the event unlabeled`() {
        val classifier = FakeObjectClassifier { throw IllegalStateException("inference boom") }
        val coordinator = coordinator(
            sinks = emptyList(),
            objectClassifier = classifier,
            analysisFrame = testFrame(),
        )
        enableMlGate()
        setFlag(store.motionRecordingEnabled) { store.saveMotionRecordingEnabled(true) }

        coordinator.onMotion(7.0)
        awaitUntil { eventStore.count() == 1 }

        val entry = eventStore.events().single()
        assertTrue(entry.labels.isEmpty())
        assertEquals(1, classifier.classifyCalls.get())
    }

    @Test
    fun `a second look that crashes fails open too - the episode passes unlabeled`() {
        val seen = AtomicInteger()
        val classifier = FakeObjectClassifier {
            if (seen.incrementAndGet() == 1) {
                ObjectDetectionEngine.Classification.Success(emptyList())
            } else {
                throw IllegalStateException("inference boom on the second look")
            }
        }
        val coordinator = coordinator(
            sinks = emptyList(),
            objectClassifier = classifier,
            analysisFrame = testFrame(),
        )
        enableMlGate()
        setFlag(store.motionRecordingEnabled) { store.saveMotionRecordingEnabled(true) }

        coordinator.onMotion(7.0)
        awaitGateTimer()
        fireGateTimer()

        awaitUntil { eventStore.count() == 1 }
        assertTrue(eventStore.events().single().labels.isEmpty())
        assertEquals(2, classifier.classifyCalls.get())
        assertTrue("a failed frame books nothing further", gateTimers.isEmpty())
    }

    @Test
    fun `an unavailable verdict is not a suppression - the event passes through ungated`() {
        val classifier = FakeObjectClassifier { ObjectDetectionEngine.Classification.Unavailable }
        val coordinator = coordinator(
            sinks = emptyList(),
            objectClassifier = classifier,
            analysisFrame = testFrame(),
        )
        enableMlGate()
        setFlag(store.motionRecordingEnabled) { store.saveMotionRecordingEnabled(true) }

        coordinator.onMotion(7.0)
        awaitUntil { eventStore.count() == 1 }

        assertTrue(eventStore.events().single().labels.isEmpty())
    }

    // ── the re-check: a suppressed scene, looked at again while its motion lasts ──
    // Two empty verdicts suppress an episode, but the motion may go on for
    // minutes. The gate looks again once per cooldown, and only while the
    // detector still reports the episode under way.

    @Test
    fun `a suppressed episode is looked at again while its motion lasts, and a pass then is an alert`() {
        val seen = AtomicInteger()
        val classifier = FakeObjectClassifier {
            // A cat on the couch (two empty verdicts), then a person walking in.
            ObjectDetectionEngine.Classification.Success(
                if (seen.incrementAndGet() <= 2) emptyList() else listOf(DetectionClassPolicy.Detection("person", 0.9f)),
            )
        }
        val coordinator = coordinator(
            sinks = emptyList(),
            objectClassifier = classifier,
            analysisFrame = testFrame(),
            motionCooldownMs = { COOLDOWN_MS },
        )
        enableMlGate()
        setFlag(store.motionRecordingEnabled) { store.saveMotionRecordingEnabled(true) }
        motionUnderWay = true

        coordinator.onMotion(42.0, listOf("Porch"))
        awaitUntil { classifier.classifyCalls.get() == 1 }
        fireGateTimer() // the second frame
        awaitUntil { classifier.classifyCalls.get() == 2 }
        awaitGateTimer()
        assertEquals("suppressed, with a re-check a cooldown out", listOf(COOLDOWN_MS), gateTimers.delays())
        assertEquals(0, eventStore.count())

        fireGateTimer() // the cooldown has passed; the motion is still under way

        awaitUntil { eventStore.count() == 1 }
        val entry = eventStore.events().single()
        assertEquals(listOf("person"), entry.labels)
        assertEquals("the re-check answers for the suppressed episode", listOf("Porch"), entry.zones)
        assertEquals(3, classifier.classifyCalls.get())
        assertTrue(gateTimers.isEmpty())

        // Its alert opened a session: an episode inside the quiet time is that
        // session's own motion — no second alert, no look.
        nowMsValue += COOLDOWN_MS - 1_000
        coordinator.onMotion(1.0, listOf("too soon"))
        Thread.sleep(500)
        assertEquals(1, eventStore.count())
        assertEquals("the session's own motion costs no inference", 3, classifier.classifyCalls.get())
    }

    @Test
    fun `a suppressed episode is not looked at again once its motion has ended`() {
        val classifier = FakeObjectClassifier { ObjectDetectionEngine.Classification.Success(emptyList()) }
        val coordinator = coordinator(
            sinks = emptyList(),
            objectClassifier = classifier,
            analysisFrame = testFrame(),
            motionCooldownMs = { COOLDOWN_MS },
        )
        enableMlGate()
        setFlag(store.motionRecordingEnabled) { store.saveMotionRecordingEnabled(true) }
        motionUnderWay = true

        coordinator.onMotion(42.0)
        awaitUntil { classifier.classifyCalls.get() == 1 }
        fireGateTimer()
        awaitUntil { classifier.classifyCalls.get() == 2 }
        awaitGateTimer()

        // The motion ends before the cooldown does.
        motionUnderWay = false
        fireGateTimer()

        Thread.sleep(500)
        assertEquals("the re-check cost no inference", 2, classifier.classifyCalls.get())
        assertEquals(0, eventStore.count())
        assertTrue("and booked nothing further", gateTimers.isEmpty())
    }

    @Test
    fun `each suppressed re-check books the next one, so a lasting nuisance is looked at once per cooldown`() {
        val classifier = FakeObjectClassifier { ObjectDetectionEngine.Classification.Success(emptyList()) }
        val coordinator = coordinator(
            sinks = emptyList(),
            objectClassifier = classifier,
            analysisFrame = testFrame(),
            motionCooldownMs = { COOLDOWN_MS },
        )
        enableMlGate()
        setFlag(store.motionRecordingEnabled) { store.saveMotionRecordingEnabled(true) }
        motionUnderWay = true

        coordinator.onMotion(42.0)
        awaitUntil { classifier.classifyCalls.get() == 1 }
        // Two frames a second apart, then — twice over — a re-check a cooldown
        // after each suppression, with its own second frame.
        fireGateTimer()
        awaitUntil { classifier.classifyCalls.get() == 2 }
        awaitGateTimer()
        assertEquals(listOf(COOLDOWN_MS), gateTimers.delays())

        fireGateTimer()
        awaitUntil { classifier.classifyCalls.get() == 3 }
        awaitGateTimer()
        assertEquals(listOf(SECOND_FRAME_MS), gateTimers.delays())

        fireGateTimer()
        awaitUntil { classifier.classifyCalls.get() == 4 }
        awaitGateTimer()
        assertEquals(listOf(COOLDOWN_MS), gateTimers.delays())

        assertEquals(0, eventStore.count())
    }

    @Test
    fun `an episode admitted while a re-check is armed starts its own look, and the re-check retires`() {
        val seen = AtomicInteger()
        val classifier = FakeObjectClassifier {
            ObjectDetectionEngine.Classification.Success(
                if (seen.incrementAndGet() <= 2) emptyList() else listOf(DetectionClassPolicy.Detection("person", 0.9f)),
            )
        }
        val coordinator = coordinator(
            sinks = emptyList(),
            objectClassifier = classifier,
            analysisFrame = testFrame(),
            motionCooldownMs = { COOLDOWN_MS },
        )
        enableMlGate()
        setFlag(store.motionRecordingEnabled) { store.saveMotionRecordingEnabled(true) }
        motionUnderWay = true

        coordinator.onMotion(1.0, listOf("first"))
        awaitUntil { classifier.classifyCalls.get() == 1 }
        fireGateTimer()
        awaitUntil { classifier.classifyCalls.get() == 2 }
        awaitGateTimer() // suppressed; the re-check is armed

        // A cooldown on from the first episode, a new one is admitted — with its own first frame.
        nowMsValue += COOLDOWN_MS
        coordinator.onMotion(2.0, listOf("second"))
        awaitUntil { eventStore.count() == 1 }
        assertEquals(listOf("second"), eventStore.events().single().zones)
        assertEquals(3, classifier.classifyCalls.get())

        // The retired re-check still fires (its timer was already booked) and finds nothing to answer for.
        fireGateTimer()
        Thread.sleep(300)
        assertEquals(3, classifier.classifyCalls.get())
        assertEquals(1, eventStore.count())
    }

    @Test
    fun `the gate switched off while it holds an episode lets it through`() {
        val classifier = FakeObjectClassifier { ObjectDetectionEngine.Classification.Success(emptyList()) }
        val coordinator = coordinator(
            sinks = emptyList(),
            objectClassifier = classifier,
            analysisFrame = testFrame(),
        )
        enableMlGate()
        setFlag(store.motionRecordingEnabled) { store.saveMotionRecordingEnabled(true) }

        coordinator.onMotion(7.0)
        awaitGateTimer() // held for its second frame

        setFlag(store.mlDetectionEnabled, expected = false) { store.saveMlDetectionEnabled(false) }
        fireGateTimer()

        awaitUntil { eventStore.count() == 1 }
        assertTrue(eventStore.events().single().labels.isEmpty())
        assertEquals("the second frame never ran", 1, classifier.classifyCalls.get())
    }

    @Test
    fun `the gate switched off while a suppressed scene awaits its re-check lets the episode through`() {
        val classifier = FakeObjectClassifier { ObjectDetectionEngine.Classification.Success(emptyList()) }
        val coordinator = coordinator(
            sinks = emptyList(),
            objectClassifier = classifier,
            analysisFrame = testFrame(),
            motionCooldownMs = { COOLDOWN_MS },
        )
        enableMlGate()
        setFlag(store.motionRecordingEnabled) { store.saveMotionRecordingEnabled(true) }
        motionUnderWay = true

        coordinator.onMotion(7.0)
        awaitUntil { classifier.classifyCalls.get() == 1 }
        fireGateTimer()
        awaitUntil { classifier.classifyCalls.get() == 2 }
        awaitGateTimer() // suppressed; the re-check is armed

        setFlag(store.mlDetectionEnabled, expected = false) { store.saveMlDetectionEnabled(false) }
        fireGateTimer()

        awaitUntil { eventStore.count() == 1 }
        assertTrue(eventStore.events().single().labels.isEmpty())
        assertEquals("no re-check ran", 2, classifier.classifyCalls.get())
    }

    // ── the sink fan-out ──

    @Test
    fun `sinks fan out in the historical order and the log lists the claimed actions as wire names`() {
        val webhook = FakeSink(DetectionEventAction.WEBHOOK)
        val mqtt = FakeSink(DetectionEventAction.MQTT)
        val push = FakeSink(DetectionEventAction.PUSH)
        val notify = FakeSink(DetectionEventAction.NOTIFY)
        val uncaught = mutableListOf<Throwable>()
        val coordinator = coordinator(sinks = listOf(webhook, mqtt, push, notify), uncaught = uncaught)

        coordinator.onSound(55.0) // sound: no recording, no auto-photo, fully synchronous

        // Every sink dispatched exactly once, in list order — and the
        // dispatch coroutine itself never faulted. The sinks dispatch inside
        // the fan-out's launch (yielding at the suspending log write), so
        // await the row the same way its assertions below do.
        awaitUntil { eventStore.count() == 1 }
        assertTrue("fan-out faulted: $uncaught", uncaught.isEmpty())
        listOf(webhook, mqtt, push, notify).forEach { sink ->
            assertEquals(1, sink.dispatched.size)
        }
        val alert = webhook.dispatched.single().alert
        assertEquals(EventKind.SOUND, alert.kind)
        assertEquals(55.0, alert.value, 0.0)
        // One alert instance for the whole fan-out.
        assertTrue(notify.dispatched.single().alert === alert)
        // Sound recording is off → the recording was not claimed → no clip hint.
        assertTrue(!push.dispatched.single().clipAvailable)
        assertEquals(
            listOf("webhook", "mqtt", "push", "notify"),
            eventStore.events().single().dispatchedActions,
        )
    }

    @Test
    fun `a sink dispatch returns false claims nothing - the no-go sink is absent from the log`() {
        val webhook = FakeSink(DetectionEventAction.WEBHOOK, verdict = false)
        val mqtt = FakeSink(DetectionEventAction.MQTT)
        val coordinator = coordinator(sinks = listOf(webhook, mqtt))

        coordinator.onSound(10.0)

        // The fan-out launches (yielding at the suspending log write): await
        // the row whose dispatchedActions pins the no-go sink's absence.
        awaitUntil { eventStore.count() == 1 }
        assertEquals(1, webhook.dispatched.size) // called, answered no
        assertEquals(listOf("mqtt"), eventStore.events().single().dispatchedActions)
    }

    @Test
    fun `a throwing sink aborts the later sinks AND the log write (pinned, not fixed)`() {
        val webhook = FakeSink(DetectionEventAction.WEBHOOK).apply {
            throwable = IllegalStateException("sink blew up")
        }
        val mqtt = FakeSink(DetectionEventAction.MQTT)
        val uncaught = mutableListOf<Throwable>()
        val coordinator = coordinator(sinks = listOf(webhook, mqtt), uncaught = uncaught)

        coordinator.onSound(10.0)
        awaitUntil { uncaught.isNotEmpty() }

        assertTrue(mqtt.dispatched.isEmpty()) // fan-out stopped at the thrower
        assertEquals(0, eventStore.count()) // the entry (and deterrence) never ran
        assertEquals("sink blew up", uncaught.single().message)
    }

    // ── quiet hours: silence the phone, not the integrations ──

    @Test
    fun `quiet hours hold the notification sink but not the webhook dispatch or the log entry`() {
        Shadows.shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val webhook = FakeSink(DetectionEventAction.WEBHOOK)
        val notifierSink = NotificationDetectionSink(
            notifier = { DetectionNotifier(context) },
            store = store,
            minuteOfDay = { minuteOfDayNow() },
        )
        val uncaught = mutableListOf<Throwable>()
        val coordinator = coordinator(sinks = listOf(webhook, notifierSink), uncaught = uncaught)

        val minute = minuteOfDayNow()
        setFlag(store.alertQuietHoursEnabled) { store.saveAlertQuietHoursEnabled(true) }
        setInt(store.alertQuietHoursStartMinute, minute) { store.saveAlertQuietHoursStartMinute(it) }
        setInt(store.alertQuietHoursEndMinute, (minute + 30) % 1440) { store.saveAlertQuietHoursEndMinute(it) }

        coordinator.onSound(50.0)
        // The log write is the fan-out's suspending tail — under Unconfined
        // the launch yields at the DataStore persist, so the row lands after
        // onSound returns. Await it like every other event-row assertion.
        awaitUntil("the held event never logged") { eventStore.events().isNotEmpty() }
        assertTrue("fan-out faulted: $uncaught", uncaught.isEmpty())
        assertEquals(
            listOf("webhook"),
            eventStore.events().single().dispatchedActions,
        )

        // The window opens: the same choreography now claims the notification.
        setFlag(store.alertQuietHoursEnabled, expected = false) { store.saveAlertQuietHoursEnabled(false) }
        coordinator.onSound(51.0)
        awaitUntil("the claimed event never logged") {
            eventStore.events().any { it.dispatchedActions.contains("notify") }
        }
        assertEquals(
            listOf("webhook", "notify"),
            eventStore.events().first { it.dispatchedActions.contains("notify") }.dispatchedActions,
        )
    }

    // ── the arm schedule ──

    @Test
    fun `a schedule-disarmed motion dispatches nothing and writes no log entry`() {
        val webhook = FakeSink(DetectionEventAction.WEBHOOK)
        val coordinator = coordinator(sinks = listOf(webhook))
        disarmScheduleForNow()

        coordinator.onMotion(20.0) // ML gate off: straight to onEvent, dropped by the arm verdict

        assertTrue(webhook.dispatched.isEmpty())
        assertEquals(0, eventStore.count())
    }

    @Test
    fun `tamper bypasses the arm schedule and never claims recording or photo`() {
        val webhook = FakeSink(DetectionEventAction.WEBHOOK)
        val mqtt = FakeSink(DetectionEventAction.MQTT)
        val coordinator = coordinator(sinks = listOf(webhook, mqtt))
        disarmScheduleForNow() // the motion schedule is disarmed right now
        setFlag(store.motionRecordingEnabled) { store.saveMotionRecordingEnabled(true) }

        coordinator.onTamper(85)

        // The fan-out launches (yielding at the suspending log write): await
        // the tamper row before pinning its claimed actions.
        awaitUntil { eventStore.count() == 1 }
        val entry = eventStore.events().single()
        assertEquals("tamper", entry.type) // alerted despite the disarmed window
        assertEquals(
            listOf("webhook", "mqtt"), // no recording, no photo — tamper records nothing
            entry.dispatchedActions,
        )
        assertEquals(85.0, webhook.dispatched.single().alert.value, 0.0)
    }

    // ── the action vocabulary on the wire ──

    @Test
    fun `the event-log action vocabulary byte-matches the historical string constants`() {
        assertEquals(
            listOf("recording", "photo", "webhook", "mqtt", "push", "notify", "siren", "torch"),
            DetectionEventAction.entries.map { it.wireName },
        )
    }

    // ── the test alert stays outside the fan-out seam ──

    @Test
    fun `the dashboard test alert dispatches through the raw deps and never writes the log`() = runBlocking {
        val coordinator = coordinator(sinks = emptyList())

        // Every dependency here is inert (no webhook URL, null providers),
        // so nothing claims — and the test alert never touches the log.
        assertEquals(emptyList<String>(), coordinator.dispatchTestAlert())
        assertEquals(0, eventStore.count())
    }

    @Test
    fun `the dashboard test alert passes a null eventId and the events deep link to Web Push without swapping them`() = runBlocking {
        val sender = mockk<WebPushSender>(relaxed = true)
        val alertSlot = slot<DetectionAlert>()
        val clipAvailableSlot = slot<Boolean>()
        val deepLinkSlot = slot<String>()
        // A null eventId cannot ride a capture slot (capture requires a
        // non-null type), so it is read out of the invocation directly.
        var capturedEventId: String? = null
        var pushCalled = false
        every {
            sender.notifyEvent(capture(alertSlot), any(), capture(clipAvailableSlot), capture(deepLinkSlot))
        } answers {
            pushCalled = true
            capturedEventId = secondArg<String?>()
            true
        }
        val coordinator = coordinator(sinks = emptyList(), webPushSender = sender)

        // The push sender is the only live dependency (webhook inert, MQTT and
        // the local notifier null), so only its claim is reported.
        assertEquals(listOf("push"), coordinator.dispatchTestAlert())

        assertEquals(EventKind.TEST, alertSlot.captured.kind)
        // Distinctness pin: the synthetic test alert has no event id, and its
        // click target is the events feed. A swap would deliver
        // eventId="#/events" and a null click url (and still compile: both
        // parameters are String/String?).
        assertTrue(pushCalled)
        assertNull(capturedEventId)
        assertEquals(false, clipAvailableSlot.captured)
        assertEquals("#/events", deepLinkSlot.captured)
        assertEquals(DetectionEventDeepLink.EVENTS, deepLinkSlot.captured)
        verify(exactly = 1) {
            sender.notifyEvent(any(), eventId = null, clipAvailable = false, deepLink = "#/events")
        }
        verify(exactly = 0) {
            sender.notifyEvent(any(), eventId = "#/events", clipAvailable = false, deepLink = null)
        }
        assertEquals(0, eventStore.count())
    }

    // ── the sound-classification seam ──

    @Test
    fun `sound classification feeds only reach the classifier when both sound gates are on`() {
        val soundClassifier = FakeSoundClassifier()
        val coordinator = coordinator(sinks = emptyList(), soundClassifier = soundClassifier)
        val chunk = ByteArray(64) { it.toByte() }

        coordinator.feedSoundClassification(chunk, 48_000, 1) // gates off (the defaults)
        assertTrue(soundClassifier.feeds.isEmpty())

        setFlag(store.soundDetectionEnabled) { store.saveSoundDetectionEnabled(true) }
        setFlag(store.soundClassificationEnabled) { store.saveSoundClassificationEnabled(true) }
        coordinator.feedSoundClassification(chunk, 48_000, 1)

        assertEquals(1, soundClassifier.feeds.size)
        assertTrue(soundClassifier.feeds.single().first.contentEquals(chunk))
        assertEquals(48_000, soundClassifier.feeds.single().second)
        assertEquals(1, soundClassifier.feeds.single().third)
    }

    // ── what an event says about itself ──
    // Every motion event carries the episode as the detector opened it and
    // the gate's word on it, in the log and in the alert alike. A session's
    // event learns its duration and its peak once it is over; a suppression
    // leaves a record; and the stats count it all.

    /** An episode that opened on 31 changed cells at a luma threshold of 13.5. */
    private val episodeFacts = MotionEpisodeFacts(changedCells = 31, threshold = 13.5f)

    /** What the detector shows while an episode is still being sampled: a latest episode that peaked at [peakCells]. */
    private fun overlaySample(peakCells: Int) = MotionSampleView(
        atMs = nowMsValue,
        cols = 8,
        rows = 4,
        changed = ByteArray(32),
        changedCells = 0,
        totalChangedCells = 0,
        threshold = 12f,
        minAreaCells = 6,
        hit = false,
        active = false,
        episodePeakCells = peakCells,
    )

    /** The gate on and motion recording on, as every gate-on test here has it. */
    private fun gateOnWithRecording() {
        enableMlGate()
        setFlag(store.motionRecordingEnabled) { store.saveMotionRecordingEnabled(true) }
    }

    @Test
    fun `with the gate off an event carries the episode as the detector opened it, and says that no gate ruled`() {
        val webhook = FakeSink(DetectionEventAction.WEBHOOK)
        val coordinator = coordinator(sinks = listOf(webhook), analysisFrame = testFrame())

        coordinator.onMotion(42.0, listOf("Porch"), episodeFacts)

        awaitUntil { eventStore.count() == 1 }
        val entry = eventStore.events().single()
        assertEquals(31, entry.changedCells)
        assertEquals(13.5f, entry.threshold)
        assertEquals("off", entry.gateOutcome)
        assertNull("nobody ruled, so there is no reason to give", entry.gateReason)
        assertNull(entry.labelScores)
        // The alert says the same: one shape feeds every sink and the log.
        val alert = webhook.dispatched.single().alert
        assertEquals(31, alert.changedCells)
        assertEquals(13.5f, alert.threshold)
        assertEquals("off", alert.gateOutcome)
        assertNull(alert.gateReason)
    }

    @Test
    fun `an episode the detector reported no facts for still says the gate was off`() {
        val coordinator = coordinator(sinks = emptyList(), analysisFrame = testFrame())

        coordinator.onMotion(7.0)

        awaitUntil { eventStore.count() == 1 }
        val entry = eventStore.events().single()
        assertNull(entry.changedCells)
        assertNull(entry.threshold)
        assertEquals("off", entry.gateOutcome)
        assertNull(entry.gateReason)
    }

    @Test
    fun `a pass on the first frame says so, with each label's score`() {
        val classifier = FakeObjectClassifier {
            ObjectDetectionEngine.Classification.Success(
                listOf(
                    DetectionClassPolicy.Detection("person", 0.9f, DetectionClassPolicy.Box(0.3f, 0.2f, 0.5f, 0.9f)),
                    DetectionClassPolicy.Detection("car", 0.95f),
                ),
            )
        }
        val webhook = FakeSink(DetectionEventAction.WEBHOOK)
        val coordinator = coordinator(sinks = listOf(webhook), objectClassifier = classifier, analysisFrame = testFrame())
        gateOnWithRecording()

        coordinator.onMotion(42.0, listOf("Porch"), episodeFacts)

        awaitUntil { eventStore.count() == 1 }
        val entry = eventStore.events().single()
        assertEquals(listOf("person", "car"), entry.labels)
        assertEquals("passed", entry.gateOutcome)
        assertEquals("first_frame", entry.gateReason)
        assertEquals(mapOf("person" to 0.9f, "car" to 0.95f), entry.labelScores)
        assertEquals("the episode's own facts ride the pass", 31, entry.changedCells)
        assertEquals(13.5f, entry.threshold)
        val alert = webhook.dispatched.single().alert
        assertEquals("passed", alert.gateOutcome)
        assertEquals("first_frame", alert.gateReason)
        assertEquals(mapOf("person" to 0.9f, "car" to 0.95f), alert.labelScores)
    }

    @Test
    fun `a pass on the second frame says so`() {
        val seen = AtomicInteger()
        val classifier = FakeObjectClassifier {
            ObjectDetectionEngine.Classification.Success(
                if (seen.incrementAndGet() == 1) emptyList() else listOf(DetectionClassPolicy.Detection("person", 0.8f)),
            )
        }
        val coordinator = coordinator(sinks = emptyList(), objectClassifier = classifier, analysisFrame = testFrame())
        gateOnWithRecording()

        coordinator.onMotion(42.0, listOf("Porch"), episodeFacts)
        awaitGateTimer()
        fireGateTimer()

        awaitUntil { eventStore.count() == 1 }
        val entry = eventStore.events().single()
        assertEquals(listOf("person"), entry.labels)
        assertEquals("passed", entry.gateOutcome)
        assertEquals("second_frame", entry.gateReason)
        assertEquals(mapOf("person" to 0.8f), entry.labelScores)
    }

    @Test
    fun `a re-check's pass says it came from a re-check, and answers for the episode it looked at`() {
        val seen = AtomicInteger()
        val classifier = FakeObjectClassifier {
            ObjectDetectionEngine.Classification.Success(
                if (seen.incrementAndGet() <= 2) emptyList() else listOf(DetectionClassPolicy.Detection("person", 0.9f)),
            )
        }
        val coordinator = coordinator(
            sinks = emptyList(),
            objectClassifier = classifier,
            analysisFrame = testFrame(),
            motionCooldownMs = { COOLDOWN_MS },
        )
        gateOnWithRecording()
        motionUnderWay = true

        coordinator.onMotion(42.0, listOf("Porch"), episodeFacts)
        awaitUntil { classifier.classifyCalls.get() == 1 }
        fireGateTimer()
        awaitUntil { classifier.classifyCalls.get() == 2 }
        awaitGateTimer()
        fireGateTimer()

        awaitUntil { eventStore.count() == 1 }
        val entry = eventStore.events().single()
        assertEquals("passed", entry.gateOutcome)
        assertEquals("recheck", entry.gateReason)
        assertEquals(listOf("Porch"), entry.zones)
        assertEquals(31, entry.changedCells)
    }

    @Test
    fun `a pass with no verdict says which fail-open let it through`() {
        // The model never loads: Unavailable, from the engine itself.
        val noModel = coordinator(
            sinks = emptyList(),
            objectClassifier = FakeObjectClassifier { ObjectDetectionEngine.Classification.Unavailable },
            analysisFrame = testFrame(),
        )
        gateOnWithRecording()
        noModel.onMotion(42.0, listOf("Porch"), episodeFacts)
        awaitUntil { eventStore.count() == 1 }
        val missing = eventStore.events().single()
        assertEquals("no_verdict", missing.gateOutcome)
        assertEquals("model_unavailable", missing.gateReason)
        assertTrue(missing.labels.isEmpty())
        assertNull("no labels, so no scores", missing.labelScores)
        assertEquals("the detector's facts still ride it", 31, missing.changedCells)
        assertEquals(MotionCounters(BASE_NOW_MS, 1, 0, 0, 1, 1, 0), noModel.motionCounters())

        // An inference that throws.
        eventStore.clear()
        val crashed = coordinator(
            sinks = emptyList(),
            objectClassifier = FakeObjectClassifier { throw IllegalStateException("inference boom") },
            analysisFrame = testFrame(),
        )
        crashed.onMotion(7.0)
        awaitUntil { eventStore.count() == 1 }
        assertEquals("inference_failed", eventStore.events().single().gateReason)

        // No frame to classify: the camera has fed nothing.
        eventStore.clear()
        val frameless = coordinator(sinks = emptyList(), analysisFrame = null)
        frameless.onMotion(7.0)
        awaitUntil { eventStore.count() == 1 }
        val blind = eventStore.events().single()
        assertEquals("no_verdict", blind.gateOutcome)
        assertEquals("no_frame", blind.gateReason)
    }

    @Test
    fun `an episode the gate lets go as it is switched off passes ungated, with its facts`() {
        val classifier = FakeObjectClassifier { ObjectDetectionEngine.Classification.Success(emptyList()) }
        val coordinator = coordinator(sinks = emptyList(), objectClassifier = classifier, analysisFrame = testFrame())
        gateOnWithRecording()

        coordinator.onMotion(42.0, listOf("Porch"), episodeFacts)
        awaitGateTimer() // held for its second frame

        setFlag(store.mlDetectionEnabled, expected = false) { store.saveMlDetectionEnabled(false) }
        fireGateTimer()

        awaitUntil { eventStore.count() == 1 }
        val entry = eventStore.events().single()
        assertEquals("off", entry.gateOutcome)
        assertNull(entry.gateReason)
        assertTrue(entry.labels.isEmpty())
        assertEquals(31, entry.changedCells)
        assertEquals(13.5f, entry.threshold)
        // The gate was not in the episode's way: none of its verdicts counts it.
        assertEquals(MotionCounters(BASE_NOW_MS, 1, 0, 0, 0, 1, 0), coordinator.motionCounters())
    }

    @Test
    fun `the stats count episodes, the gate's outcomes, sessions and re-baselines since the coordinator was built`() {
        val streaming = mockk<StreamingManager>()
        every { streaming.motionRebaseCount() } returns 7L
        every { streaming.latestSnapshotJpeg() } returns null
        val seen = AtomicInteger()
        val classifier = FakeObjectClassifier {
            ObjectDetectionEngine.Classification.Success(
                if (seen.incrementAndGet() <= 2) emptyList() else listOf(DetectionClassPolicy.Detection("person", 0.9f)),
            )
        }
        val coordinator = coordinator(
            sinks = emptyList(),
            objectClassifier = classifier,
            analysisFrame = testFrame(),
            motionCooldownMs = { COOLDOWN_MS },
            streamingManager = streaming,
        )
        gateOnWithRecording()
        assertNull("no record unless one is kept", coordinator.suppressedEpisodes())
        assertEquals(MotionCounters(BASE_NOW_MS, 0, 0, 0, 0, 0, 7), coordinator.motionCounters())

        // Two empty looks: the episode is suppressed — counted, with no record to go to.
        motionUnderWay = true
        coordinator.onMotion(42.0, listOf("Porch"), episodeFacts)
        awaitUntil { classifier.classifyCalls.get() == 1 }
        fireGateTimer()
        awaitUntil { classifier.classifyCalls.get() == 2 }
        awaitGateTimer()
        assertEquals(MotionCounters(BASE_NOW_MS, 1, 0, 1, 0, 0, 7), coordinator.motionCounters())

        // The re-check a cooldown later passes: an event, and the session it opens.
        fireGateTimer()
        awaitUntil { eventStore.count() == 1 }
        assertEquals(MotionCounters(BASE_NOW_MS, 1, 1, 1, 0, 1, 7), coordinator.motionCounters())
    }

    @Test
    fun `a suppression goes on the record with what the gate's last frame saw`() {
        val record = SuppressedEpisodeStore(File(context.cacheDir, "test-suppressed-record"))
        val streaming = mockk<StreamingManager>()
        every { streaming.latestSnapshotJpeg() } returns null
        val classifier = FakeObjectClassifier {
            // A cat on the couch, in two boxes, and someone far off: nothing near the floor.
            ObjectDetectionEngine.Classification.Success(
                listOf(
                    DetectionClassPolicy.Detection("cat", 0.44f),
                    DetectionClassPolicy.Detection("cat", 0.31f),
                    DetectionClassPolicy.Detection("person", 0.2f),
                ),
            )
        }
        val coordinator = coordinator(
            sinks = emptyList(),
            objectClassifier = classifier,
            analysisFrame = testFrame(),
            motionCooldownMs = { COOLDOWN_MS },
            suppressedStore = record,
            streamingManager = streaming,
        )
        gateOnWithRecording()
        assertTrue(coordinator.suppressedEpisodes() === record)

        coordinator.onMotion(42.0, listOf("Porch"), episodeFacts)
        awaitUntil { classifier.classifyCalls.get() == 1 }
        fireGateTimer()
        awaitUntil { record.count() == 1 }

        val entry = record.entries().single()
        assertEquals(
            SuppressedEpisode(entry.id, BASE_NOW_MS + SECOND_FRAME_MS, mapOf("cat" to 0.44f, "person" to 0.2f), listOf("Porch"), 31, 13.5f),
            entry,
        )
        // The camera fed no frame, so there is no snapshot; and still no event.
        assertNull(record.snapshot(entry.id))
        assertEquals(0, eventStore.count())
    }

    @Test
    fun `a session's event learns how long its motion lasted and its peak once the session is over`() {
        val mqtt = FakeMqtt()
        val coordinator = coordinator(
            sinks = emptyList(),
            analysisFrame = testFrame(),
            motionCooldownMs = { 10_000L },
            mqtt = mqtt.publisher,
            // A running episode that never showed more than the arrivals did.
            motionOverlay = { MotionLiveView(sample = overlaySample(peakCells = 20), ageMs = 0L, detections = emptyList()) },
        )

        coordinator.onMotion(1.0, listOf("Porch"), episodeFacts)
        awaitUntil { eventStore.count() == 1 }
        val eventId = eventStore.events().single().id
        assertNull("how long it lasted is not known while it lasts", eventStore.events().single().durationMs)
        assertNull(eventStore.events().single().peakChangedCells)

        nowMsValue += 5_000
        coordinator.onMotion(2.0, listOf("Step"), episodeFacts.copy(changedCells = 48))

        assertEquals("a quiet time after the last episode", BASE_NOW_MS + 15_000L, fireUntilClosed(mqtt))

        val entry = eventStore.events().single()
        assertEquals(eventId, entry.id)
        assertEquals(5_000L, entry.durationMs)
        assertEquals(48, entry.peakChangedCells)
        assertEquals("the event keeps the episode that opened it", 31, entry.changedCells)
    }

    @Test
    fun `an update that arrives before its event waits for it - a slow sink holds the log write back`() {
        // Motion recording on, so the session takes no auto-photo: that path
        // hops to the main looper, which never answers the dispatch's own
        // thread below, there being no main thread but this one. The recorder
        // is the fake: the session claims its clip, and no real one rolls on
        // into the next test.
        setFlag(store.motionRecordingEnabled) { store.saveMotionRecordingEnabled(true) }
        val mqtt = FakeMqtt()
        val sink = HoldingSink()
        val coordinator = coordinator(
            sinks = listOf(sink),
            analysisFrame = testFrame(),
            motionCooldownMs = { 10_000L },
            mqtt = mqtt.publisher,
            recorder = FakeClipRecorder(),
            motionOverlay = { MotionLiveView(sample = overlaySample(peakCells = 70), ageMs = 0L, detections = emptyList()) },
        )

        // The dispatch runs on its caller up to the sink, and the sink holds it there.
        val dispatch = Thread { coordinator.onMotion(1.0, listOf("Porch"), episodeFacts) }
        dispatch.start()
        awaitUntil("the sink never saw the alert") { sink.dispatched.isNotEmpty() }

        // Meanwhile the visit goes on and its session ends: the log write is
        // still behind the sink.
        nowMsValue += 4_000
        coordinator.onMotion(2.0, listOf("Step"), episodeFacts.copy(changedCells = 48))
        assertEquals(BASE_NOW_MS + 14_000L, fireUntilClosed(mqtt))
        assertEquals("the log write is the dispatch's last act", 0, eventStore.count())

        sink.release()
        dispatch.join(30_000)

        awaitUntil { eventStore.count() == 1 }
        val entry = eventStore.events().single()
        assertEquals(4_000L, entry.durationMs)
        assertEquals("the heartbeat's last tick saw more than either arrival did", 70, entry.peakChangedCells)
        // Only the sink that held the write: the session's clip was
        // started, but its `recording` claim waits for the linkage
        // (issue #30) — and this rig wires no history for it to link from.
        assertEquals(listOf("webhook"), entry.dispatchedActions)
    }

    @Test
    fun `motion pre-roll setting populates RecordingConfig preRollSeconds and usePreRollMuxer`() {
        setFlag(store.motionDetectionEnabled) { store.saveMotionDetectionEnabled(true) }
        setFlag(store.motionRecordingEnabled) { store.saveMotionRecordingEnabled(true) }
        setInt(store.motionPreRollSeconds, 8) { store.saveMotionPreRollSeconds(8) }
        val fakeRecorder = FakeClipRecorder()
        val coordinator = coordinator(
            sinks = listOf(FakeSink(DetectionEventAction.WEBHOOK)),
            recorder = fakeRecorder,
        )

        coordinator.onMotion(30.0)

        awaitUntil("pre-roll recording did not start") { fakeRecorder.starts.isNotEmpty() }
        val started = fakeRecorder.starts.single().config
        assertEquals(8, started.preRollSeconds)
        assertTrue(started.usePreRollMuxer)
    }

    // ── the auto-photo links back to its event ──

    /** A motion event whose auto-photo is still in the air, over a camera the test saves through. */
    private fun photoEvent(
        streaming: StreamingManager?,
        history: CaptureHistoryStore,
        camera: RiggedPhotoCamera,
    ): DetectionCoordinator {
        val coordinator = coordinator(
            sinks = emptyList(),
            streamingManager = streaming,
            photoCaptureManager = PhotoCaptureManager(context, camera.service, history),
            captureHistoryStore = history,
        )
        coordinator.onMotion(20.0) // ML gate off, motion recording off: the event takes a photo
        awaitUntil { eventStore.count() == 1 }
        return coordinator
    }

    /** A genuinely decodable JPEG file on disk, as a saved capture would be. */
    private fun realJpeg(name: String, width: Int, height: Int): File {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.rgb(41, 120, 186))
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)
        bitmap.recycle()
        return File(context.cacheDir, name).apply { writeBytes(out.toByteArray()) }
    }

    @Test
    fun `the auto-photo links back to its event and stands in as the snapshot when the stream had no frame`() {
        val streaming = mockk<StreamingManager>()
        every { streaming.latestSnapshotJpeg() } returns null // the camera closed, or nothing retained yet
        val history = CaptureHistoryStore(context)
        val camera = RiggedPhotoCamera()
        photoEvent(streaming, history, camera)

        val recorded = eventStore.events().single()
        assertEquals(listOf("photo"), recorded.dispatchedActions)
        assertNull("the stream retained no frame for it", recorded.snapshotJpegBase64)
        assertNull("the photo is still in the air", recorded.photoId)

        camera.saves(realJpeg("event-photo.jpg", width = 1280, height = 960))
        awaitUntil("the photo link never reached the event") { eventStore.events().single().photoId != null }

        val linked = eventStore.events().single()
        // The gallery entry the capture just recorded — its id, its name.
        val photo = history.history.value.single { it.type == CaptureType.PHOTO }
        assertEquals(photo.id, linked.photoId)
        assertEquals(photo.fileName, linked.photoFileName)
        // The photo is the snapshot: a complete JPEG, down the snapshot's own
        // ladder (1280 at the 640 target → a 640x480 frame).
        val snapshot = Base64.getDecoder().decode(linked.snapshotJpegBase64)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(snapshot, 0, snapshot.size, bounds)
        assertEquals(640, bounds.outWidth)
        assertEquals(480, bounds.outHeight)
    }

    @Test
    fun `the stream's own frame stays the event's snapshot - the photo only links`() {
        val streaming = mockk<StreamingManager>()
        every { streaming.latestSnapshotJpeg() } returns realJpeg("stream-frame.jpg", 1280, 960).readBytes()
        val camera = RiggedPhotoCamera()
        photoEvent(streaming, CaptureHistoryStore(context), camera)

        val fromStream = eventStore.events().single().snapshotJpegBase64
        assertNotNull(fromStream)

        camera.saves(realJpeg("event-photo.jpg", width = 1280, height = 960))
        awaitUntil("the photo link never reached the event") { eventStore.events().single().photoId != null }

        assertEquals("the frame the event was caught on is worth more than its photo", fromStream, eventStore.events().single().snapshotJpegBase64)
        assertNotNull(eventStore.events().single().photoFileName)
    }

    @Test
    fun `a save that reports nothing landed links no photo`() {
        val history = CaptureHistoryStore(context)
        val camera = RiggedPhotoCamera()
        photoEvent(null, history, camera)
        val recorded = eventStore.events().single()

        camera.savesNothing()
        Thread.sleep(300)

        // The capture still recorded a gallery entry with an empty path: a
        // photo that points nowhere is not one the event may name.
        assertEquals(1, history.history.value.count { it.type == CaptureType.PHOTO && it.filePath.isEmpty() })
        assertEquals(recorded, eventStore.events().single())
    }

    @Test
    fun `a photo that cannot be read back still links - only the snapshot is given up`() {
        val history = CaptureHistoryStore(context)
        val camera = RiggedPhotoCamera()
        photoEvent(null, history, camera)

        // Saved, recorded in the gallery, and gone before the event reads it.
        camera.saves(File(context.cacheDir, "vanished-photo.jpg"))
        awaitUntil("the photo link never reached the event") { eventStore.events().single().photoId != null }

        val linked = eventStore.events().single()
        assertEquals(history.history.value.single { it.type == CaptureType.PHOTO }.id, linked.photoId)
        assertNull(linked.snapshotJpegBase64)
    }

    @Test
    fun `an event recorded without a snapshot logs which of the three facts explains it`() {
        fun snapshotAbsenceLogs(streaming: StreamingManager?, frame: ByteArray?): List<String> {
            eventStore.clear()
            if (streaming != null) every { streaming.latestSnapshotJpeg() } returns frame
            val logged = ShadowLog.getLogsForTag("DetectionCoordinator").size
            coordinator(sinks = emptyList(), streamingManager = streaming).onSound(10.0)
            awaitUntil { eventStore.count() == 1 }
            return ShadowLog.getLogsForTag("DetectionCoordinator")
                .drop(logged)
                .map { it.msg }
                .filter { it.startsWith("Event recorded without a snapshot: ") }
        }

        // Nothing is wired to hand the dispatch a frame.
        assertEquals(listOf("Event recorded without a snapshot: no streaming manager"), snapshotAbsenceLogs(null, null))
        // Wired, but the camera retained no frame (closed, or nothing produced yet).
        val streaming = mockk<StreamingManager>()
        assertEquals(
            listOf("Event recorded without a snapshot: no camera frame retained"),
            snapshotAbsenceLogs(streaming, null),
        )
        // A frame was there and no snapshot came out of it — here a frame
        // with no bytes in it (Robolectric's default graphics decode any
        // other byte array into a picture).
        assertEquals(
            listOf("Event recorded without a snapshot: the retained frame could not be encoded"),
            snapshotAbsenceLogs(streaming, ByteArray(0)),
        )
    }

    // ── harness ──

    private fun coordinator(
        sinks: List<DetectionSink>,
        objectClassifier: ObjectClassifier? = null,
        soundClassifier: SoundClassifier? = null,
        analysisFrame: AnalysisFrame? = null,
        uncaught: MutableList<Throwable>? = null,
        motionCooldownMs: (() -> Long)? = null,
        recorder: ClipRecorder? = null,
        motionPostRollMs: (() -> Long)? = null,
        mqtt: MqttAlertPublisher? = null,
        webPushSender: WebPushSender? = null,
        suppressedStore: SuppressedEpisodeStore? = null,
        motionOverlay: (() -> MotionLiveView)? = null,
        streamingManager: StreamingManager? = null,
        /** A capture manager of the test's own — the one with the rigged camera; the default's camera never answers. */
        photoCaptureManager: PhotoCaptureManager? = null,
        /** The capture history the coordinator reads photo entries back from; unwired, it links neither clips nor photos. */
        captureHistoryStore: CaptureHistoryStore? = null,
    ): DetectionCoordinator {
        val handler = CoroutineExceptionHandler { _, throwable -> uncaught?.add(throwable) }
        // The real stores with an offline connection factory: the gated
        // paths' model auto-requests fail cleanly into the stores' own
        // Failed state instead of touching a network.
        val offline = { _: String -> throw IOException("offline test") }
        return DetectionCoordinator(
            settingsDataStore = store,
            recordingController = recorder ?: recordingController,
            photoCaptureManager = photoCaptureManager ?: PhotoCaptureManager(
                context,
                CameraService(context),
                CaptureHistoryStore(context),
            ),
            captureHistoryStore = captureHistoryStore,
            // Inert: willDispatch answers no, so the notifier never queues
            // a real POST behind the fake-sink fan-outs.
            webhookNotifier = WebhookNotifier({ false to "" }),
            eventStore = eventStore,
            appContext = context,
            suppressedStore = suppressedStore,
            detectionModelStore = DownloadedModelStore(
                modelsDir = File(context.filesDir, "test-detection-models"),
                spec = DetectionModelSpec,
                connectionFactory = offline,
            ),
            audioModelStore = DownloadedModelStore(
                modelsDir = File(context.filesDir, "test-audio-models"),
                spec = AudioModelSpec,
                connectionFactory = offline,
            ),
            streamingManager = { streamingManager },
            mqttPublisher = { mqtt },
            webPushSender = { webPushSender },
            cameraService = { null },
            batteryPercent = { null },
            sirenAutoStop = SirenAutoStop(CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)),
            nowMs = { nowMsValue },
            objectClassifier = objectClassifier,
            soundClassifier = soundClassifier,
            analysisFrameProvider = { analysisFrame },
            // The gate's seams: whether the motion is still under way when a
            // re-check comes due, and a timer queue the tests fire by hand.
            motionEpisodeActive = { motionUnderWay },
            // No sample unless a test brings one: the coordinator's own
            // default would ask a streaming manager mock for what it never
            // stubbed.
            motionOverlay = motionOverlay ?: { MotionLiveView(sample = null, ageMs = null, detections = emptyList()) },
            gateScheduler = { delayMs, action -> gateTimers.book(delayMs, action) },
            // The session's timers go to a fake of their own, always: a real
            // delayed launch would close sessions on the wall clock, mid-test.
            sessionScheduler = { delayMs, action -> sessionTimers.book(delayMs, action) },
            // Unspecified, the coordinator's own default: the persisted cooldown.
            motionCooldownMs = motionCooldownMs ?: { store.motionCooldownSeconds.value * 1_000L },
            motionPostRollMs = motionPostRollMs ?: { store.motionPostRollSeconds.value * 1_000L },
            sinks = sinks,
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined + handler),
        )
    }

    private fun enableMlGate() {
        setFlag(store.mlDetectionEnabled) { store.saveMlDetectionEnabled(true) }
    }

    /** A motion window that excludes "now" whatever the sandbox time zone: [m+10, m+20] never covers m. */
    private fun disarmScheduleForNow() {
        val minute = minuteOfDayNow()
        setFlag(store.motionArmScheduleEnabled) { store.saveMotionArmScheduleEnabled(true) }
        setInt(store.motionArmStartMinute, (minute + 10) % 1440) { store.saveMotionArmStartMinute(it) }
        setInt(store.motionArmEndMinute, (minute + 20) % 1440) { store.saveMotionArmEndMinute(it) }
    }

    /** The same minute-of-day derivation the coordinator's quiet/arm verdicts read. */
    private fun minuteOfDayNow(): Int =
        LocalWallClock.minuteOfDay(Calendar.getInstance().apply { timeInMillis = nowMsValue })

    private fun testFrame() = AnalysisFrame(ByteArray(32), 8, 4)

    /** Waits for the gate to book its next timer (a second frame, or a re-check). */
    private fun awaitGateTimer() {
        awaitUntil("the gate booked no timer") { gateTimers.peek() != null }
    }

    /**
     * Fires the gate's oldest booked timer once there is one. The clock first
     * runs for the delay it was booked with, as real time would have — so the
     * look that follows finds the throttle window and the cooldown spent.
     */
    private fun fireGateTimer() {
        awaitGateTimer()
        val booked = gateTimers.remove()
        nowMsValue += booked.delayMs
        booked.action()
    }

    /**
     * Saves through DataStore until the shared StateFlow reflects the value.
     * One re-save per miss: under parallel-build load a write's emission to
     * the derived flows can lag, and a fresh write always re-triggers one.
     */
    private fun setFlag(flow: StateFlow<Boolean>, expected: Boolean = true, save: suspend () -> Unit) {
        runBlocking {
            var attempts = 0
            while (flow.value != expected) {
                check(++attempts <= 5) { "setting never propagated to $expected (still ${flow.value})" }
                save()
                awaitFlag(flow, expected)
            }
        }
    }

    private fun setInt(flow: StateFlow<Int>, value: Int, save: suspend (Int) -> Unit) {
        runBlocking {
            var attempts = 0
            while (flow.value != value) {
                check(++attempts <= 5) { "setting never propagated to $value (still ${flow.value})" }
                save(value)
                awaitUntil("setting never propagated (still ${flow.value})") { flow.value == value }
            }
        }
    }

    private fun awaitFlag(flow: StateFlow<Boolean>, expected: Boolean) {
        awaitUntil("setting never propagated (still ${flow.value}, want $expected)") {
            flow.value == expected
        }
    }

    private fun awaitUntil(message: String = "condition never became true", condition: () -> Boolean) {
        // Generous budget: the box runs several Gradle builds in parallel and
        // DataStore's writes serialize through one actor, so flow propagation
        // and the ML worker can lag for many seconds under load.
        val deadline = System.currentTimeMillis() + 30_000
        while (!condition()) {
            check(System.currentTimeMillis() < deadline) { message }
            Thread.sleep(10)
        }
    }

    /**
     * The scheduler seam fake: every booking waits here until a test fires
     * it through [fireGateTimer]. Thread-safe because the gate books from the
     * coordinator's caller thread and from its ML worker alike.
     */
    private class FakeGateScheduler {
        class Booked(val delayMs: Long, val action: () -> Unit)

        private val booked = ConcurrentLinkedQueue<Booked>()

        fun book(delayMs: Long, action: () -> Unit) {
            booked.add(Booked(delayMs, action))
        }

        fun peek(): Booked? = booked.peek()

        fun remove(): Booked = booked.remove()

        fun isEmpty(): Boolean = booked.isEmpty()

        fun delays(): List<Long> = booked.map { it.delayMs }
    }

    /**
     * Waits until the session's close deadline is booked. It is booked after
     * the opening alert's dispatch, where the episode ticker is booked inside
     * the lock before it — a fire that does not wait can take the ticker (due
     * a second out) instead, leaving the session open. A just-opened session's
     * deadline is the only booking due by the fake clock.
     */
    private fun awaitSessionCloseBooked() {
        awaitUntil("the session booked no close timer") { sessionTimers.snapshot().any { it <= nowMsValue } }
    }

    /**
     * Fires the session's next timer once there is one — the one due soonest.
     * The clock first runs to that timer's due time, as real time would have.
     */
    private fun fireSessionTimer() {
        awaitUntil("the session booked no timer") { sessionTimers.isNotEmpty() }
        val next = sessionTimers.poll() ?: return
        nowMsValue = maxOf(nowMsValue, next.dueAtMs)
        next.action()
    }

    /**
     * Fires every session timer due by [untilMs], in order — the ones a
     * rebooking superseded too, which is what makes them no-ops.
     */
    private fun fireSessionTimersUntil(untilMs: Long) {
        while (true) {
            awaitUntil("the session booked no timer") { sessionTimers.isNotEmpty() }
            val next = sessionTimers.peek() ?: return
            if (next.dueAtMs > untilMs) return
            fireSessionTimer()
        }
    }

    /**
     * Fires the session's timers one after another, stale ones included, until
     * the sensor has gone off [offs] times: a session ended. Returns the clock
     * then — the moment it closed.
     */
    private fun fireUntilClosed(mqtt: FakeMqtt, offs: Int = 1): Long {
        repeat(400) {
            if (mqtt.states.count { !it } >= offs) return nowMsValue
            fireSessionTimer()
        }
        throw AssertionError("the session never closed: ${mqtt.states}")
    }

    /**
     * The scheduler seam fake for the session's timers — the close deadline,
     * the state refresh, the episode heartbeat — kept by due time rather than
     * in arrival order: a deadline a rebooking moved up comes due before a
     * refresh booked before it. Each booking is stamped with the clock as it
     * was booked, so firing it runs the clock to that due time.
     */
    private class FakeSessionScheduler(private val now: () -> Long) {
        class Booked(val dueAtMs: Long, val seq: Long, val action: () -> Unit)

        private val nextSeq = AtomicLong()
        private val booked = PriorityBlockingQueue<Booked>(16, compareBy<Booked> { it.dueAtMs }.thenBy { it.seq })

        fun book(delayMs: Long, action: () -> Unit) {
            booked.add(Booked(now() + delayMs, nextSeq.getAndIncrement(), action))
        }

        fun peek(): Booked? = booked.peek()

        fun poll(): Booked? = booked.poll()

        fun isNotEmpty(): Boolean = !booked.isEmpty()

        fun snapshot(): List<Long> = booked.map { it.dueAtMs }.sorted()
    }

    /**
     * The MQTT seam fake: the sensor states the session publishes — ON again
     * while it stays open, OFF at its close — and the events its dispatch
     * sent, each of which is the session's first ON.
     */
    private class FakeMqtt {
        private val lock = Any()
        private val published = mutableListOf<Boolean>()

        val states: List<Boolean> get() = synchronized(lock) { published.toList() }

        @Volatile
        var events = 0
            private set

        val publisher = mockk<MqttAlertPublisher>(relaxed = true)

        init {
            every { publisher.notifyState(any(), any()) } answers {
                synchronized(lock) { published += secondArg<Boolean>() }
            }
            every { publisher.notifyEvent(any(), any()) } answers {
                events++
                true
            }
        }
    }

    /**
     * The recorder seam fake: every start with its config, and every deadline
     * the session asked of the clip. A start is not live until the test
     * confirms it, as the service's confirmation would make it, and stays
     * taken until the test ends it — the real controller takes a deadline for
     * a start on its way the same way. A fake built with a refusing
     * [verdict] takes no start at all, as the real controller answers over a
     * recorder that is already live or draining.
     */
    private class FakeClipRecorder(private val verdict: RecordingStart = RecordingStart.Accepted) : ClipRecorder {
        class Start(val config: RecordingConfig)

        private val lock = Any()
        private val started = mutableListOf<Start>()
        private val deadlines = mutableListOf<Long>()
        private var live = false
        private val mutableState = MutableStateFlow<RecordingState>(RecordingState.Idle)
        override val state: StateFlow<RecordingState> = mutableState
        override val isRecording: StateFlow<Boolean> = MutableStateFlow(false)

        val starts: List<Start> get() = synchronized(lock) { started.toList() }
        val extends: List<Long> get() = synchronized(lock) { deadlines.toList() }

        override fun start(config: RecordingConfig, startAtMs: Long?): RecordingStart = synchronized(lock) {
            if (verdict != RecordingStart.Accepted) return@synchronized verdict
            started += Start(config)
            live = true
            RecordingStart.Accepted
        }

        override fun extendTo(stopAtMs: Long): Boolean {
            synchronized(lock) {
                deadlines += stopAtMs
                return live
            }
        }

        /** The service confirmed the last start: the segment is recording. */
        fun confirm(startedAtMs: Long = System.currentTimeMillis()) {
            mutableState.value = RecordingState.Recording(
                startedAtMs = startedAtMs,
                config = synchronized(lock) { started.last().config },
            )
        }

        /** The segment ended — it ran out its deadline, or was cut short. */
        fun end() {
            synchronized(lock) { live = false }
            mutableState.value = RecordingState.Idle
        }
    }

    /** A sink that records its dispatches and answers [verdict] (or throws [throwable]). */
    private class FakeSink(
        override val action: DetectionEventAction,
        private val verdict: Boolean = true,
    ) : DetectionSink {

        class Dispatch(val alert: DetectionAlert, val eventId: String, val clipAvailable: Boolean)

        val dispatched = mutableListOf<Dispatch>()
        var throwable: Throwable? = null

        override suspend fun dispatch(
            alert: DetectionAlert,
            eventId: String,
            clipAvailable: Boolean,
        ): Boolean {
            synchronized(dispatched) { dispatched += Dispatch(alert, eventId, clipAvailable) }
            throwable?.let { throw it }
            return verdict
        }
    }

    /**
     * A sink that records its dispatch and then holds it until released — a
     * webhook that takes its time. The dispatch it holds is the one that
     * writes the event to the log, so the event is not in the log until it
     * lets go.
     */
    private class HoldingSink : DetectionSink {
        override val action = DetectionEventAction.WEBHOOK

        private val lock = Any()
        private val release = CountDownLatch(1)
        private var held = mutableListOf<FakeSink.Dispatch>()

        val dispatched: List<FakeSink.Dispatch> get() = synchronized(lock) { held.toList() }

        override suspend fun dispatch(alert: DetectionAlert, eventId: String, clipAvailable: Boolean): Boolean {
            synchronized(lock) { held += FakeSink.Dispatch(alert, eventId, clipAvailable) }
            release.await()
            return true
        }

        /** Lets the held dispatch run on. */
        fun release() = release.countDown()
    }

    /**
     * The classifier seam fake: [outcome] answers each classify. [block],
     * when armed, holds the ML worker inside classify so a test can pin the
     * single-flight half of the ladder.
     */
    private class FakeObjectClassifier(
        private val outcome: (AnalysisFrame) -> ObjectDetectionEngine.Classification,
    ) : ObjectClassifier {

        val classifyCalls = AtomicInteger(0)
        @Volatile var block: CountDownLatch? = null

        override fun classify(frame: AnalysisFrame): ObjectDetectionEngine.Classification {
            classifyCalls.incrementAndGet()
            block?.await()
            return outcome(frame)
        }
    }

    /** The sound seam fake: records every chunk that reaches the classifier. */
    private class FakeSoundClassifier : SoundClassifier {

        val feeds = mutableListOf<Triple<ByteArray, Int, Int>>()

        override fun feed(pcm16: ByteArray, sampleRateHz: Int, channelCount: Int) {
            synchronized(feeds) { feeds += Triple(pcm16, sampleRateHz, channelCount) }
        }
    }

    /**
     * A camera whose photo use case is a mock that never saves on its own: a
     * test fires the save through [saves], and the real capture path runs in
     * between — the MediaStore destination, the gallery entry, the use-case
     * release, and the save callback the coordinator links the event from.
     */
    private class RiggedPhotoCamera {
        private val imageCapture: ImageCapture = mockk(relaxed = true)
        private val pending = slot<ImageCapture.OnImageSavedCallback>()

        val service: CameraService = mockk<CameraService>(relaxed = true)

        init {
            every { service.acquirePhotoCapture() } returns imageCapture
            every {
                imageCapture.takePicture(
                    any<ImageCapture.OutputFileOptions>(),
                    any<Executor>(),
                    capture(pending),
                )
            } just Runs
        }

        /** The capture in flight saves [file]. */
        fun saves(file: File) {
            pending.captured.onImageSaved(mockk<ImageCapture.OutputFileResults> {
                every { imageFormat } returns android.graphics.ImageFormat.JPEG
                every { savedUri } returns Uri.fromFile(file)
            })
        }

        /** The capture in flight ends the way a rejected save does: nothing to show for it. */
        fun savesNothing() {
            pending.captured.onImageSaved(mockk<ImageCapture.OutputFileResults> {
                every { imageFormat } returns android.graphics.ImageFormat.JPEG
                every { savedUri } returns null
            })
        }
    }

    private companion object {
        /** A fixed wall-clock stamp; tests only ever advance it, never read the real clock. */
        const val BASE_NOW_MS = 1_700_000_000_000L

        /** The gate's second frame: booked this long after the first was submitted. */
        const val SECOND_FRAME_MS = 1_000L

        /** The default per-event cooldown, which is also the gate's re-check interval. */
        val COOLDOWN_MS = StreamDefaults.MOTION_COOLDOWN_SECONDS_DEFAULT * 1_000L
    }
}
