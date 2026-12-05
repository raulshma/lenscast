package com.raulshma.lenscast.capture

import android.Manifest
import android.app.Application
import android.content.Context
import com.raulshma.lenscast.capture.ml.AnalysisFrame
import com.raulshma.lenscast.capture.ml.AudioModelStore
import com.raulshma.lenscast.capture.ml.DetectionModelStore
import com.raulshma.lenscast.capture.ml.ObjectClassifier
import com.raulshma.lenscast.capture.ml.ObjectDetectionEngine
import com.raulshma.lenscast.capture.ml.SoundClassifier
import com.raulshma.lenscast.capture.model.DetectionClassPolicy
import com.raulshma.lenscast.camera.CameraService
import com.raulshma.lenscast.core.DetectionAlert
import com.raulshma.lenscast.core.EventKind
import com.raulshma.lenscast.core.LocalWallClock
import com.raulshma.lenscast.core.SirenAutoStop
import com.raulshma.lenscast.core.StreamDefaults
import com.raulshma.lenscast.core.WebhookNotifier
import com.raulshma.lenscast.data.CaptureHistoryStore
import com.raulshma.lenscast.data.SettingsDataStore
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.util.Calendar
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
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
 * - the per-event motion cooldown: a dropped episode costs no inference and
 *   never extends the gap, which follows the persisted setting;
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
 * - the sound-classification seam feed gating.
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
        eventStore = DetectionEventStore.get(context)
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
        // Recording claimed first, then the four sinks in the historical order.
        assertEquals(
            listOf("recording", "webhook", "mqtt", "push", "notify"),
            entry.dispatchedActions,
        )
        // One alert shape feeds every sink, carrying the gate's labels.
        val alerts = listOf(webhook, mqtt, push, notify).map { sink -> sink.dispatched.single().alert }
        assertTrue(alerts.all { it === alerts[0] }) // literally one instance
        assertEquals(EventKind.MOTION, alerts[0].kind)
        assertEquals(listOf("person"), alerts[0].labels)
        assertNull(alerts[0].snapshotJpegBase64) // no streaming manager in this test
        // The push sink carries the event id and the clip hint: the bounded
        // recording was claimed by this same dispatch.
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

    // ── the per-event motion cooldown ──
    // The detector reports episode starts; the cooldown is what keeps two
    // bursts close together from becoming two alerts. It sits in front of the
    // gate, so a dropped episode costs no inference.

    @Test
    fun `a motion episode inside the cooldown is dropped before the gate`() {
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

        nowMsValue += 9_999 // still inside the 10 s gap
        coordinator.onMotion(2.0)
        // A drop is a silent non-dispatch: settle, then pin the silence.
        Thread.sleep(500)
        assertEquals(1, eventStore.count())
        assertEquals(1, classifier.classifyCalls.get()) // never reached the engine
    }

    @Test
    fun `the cooldown counts from the episode that was let through, not from a dropped one`() {
        val coordinator = coordinator(
            sinks = emptyList(),
            analysisFrame = testFrame(),
            motionCooldownMs = { 10_000L },
        )

        coordinator.onMotion(1.0, listOf("first"))
        awaitUntil { eventStore.count() == 1 }

        nowMsValue += 5_000
        coordinator.onMotion(2.0, listOf("dropped")) // dropped: 5 s after the first
        nowMsValue += 5_000 // 10 s after the first, exactly the gap's end
        coordinator.onMotion(3.0, listOf("second"))
        awaitUntil { eventStore.count() == 2 }

        assertEquals(listOf("second"), eventStore.events().first().zones)
    }

    @Test
    fun `the cooldown follows the persisted motion cooldown`() {
        val coordinator = coordinator(sinks = emptyList(), analysisFrame = testFrame())
        setInt(store.motionCooldownSeconds, 2) { store.saveMotionCooldownSeconds(it) }

        coordinator.onMotion(1.0)
        awaitUntil { eventStore.count() == 1 }

        nowMsValue += 1_999
        coordinator.onMotion(2.0)
        Thread.sleep(500)
        assertEquals(1, eventStore.count())

        nowMsValue += 1 // the 2 s gap's end
        coordinator.onMotion(3.0)
        awaitUntil { eventStore.count() == 2 }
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

        // Its alert is an alert like any other: the cooldown counts from it.
        nowMsValue += COOLDOWN_MS - 1_000
        coordinator.onMotion(1.0, listOf("too soon"))
        Thread.sleep(500)
        assertEquals(1, eventStore.count())
        assertEquals("a dropped episode costs no inference", 3, classifier.classifyCalls.get())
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

    // ── harness ──

    private fun coordinator(
        sinks: List<DetectionSink>,
        objectClassifier: ObjectClassifier? = null,
        soundClassifier: SoundClassifier? = null,
        analysisFrame: AnalysisFrame? = null,
        uncaught: MutableList<Throwable>? = null,
        motionCooldownMs: (() -> Long)? = null,
    ): DetectionCoordinator {
        val handler = CoroutineExceptionHandler { _, throwable -> uncaught?.add(throwable) }
        // The real stores with an offline connection factory: the gated
        // paths' model auto-requests fail cleanly into the stores' own
        // Failed state instead of touching a network.
        val offline = { _: String -> throw IOException("offline test") }
        return DetectionCoordinator(
            settingsDataStore = store,
            recordingController = recordingController,
            photoCaptureManager = PhotoCaptureManager(
                context,
                CameraService(context),
                CaptureHistoryStore(context),
            ),
            // Inert: willDispatch answers no, so the notifier never queues
            // a real POST behind the fake-sink fan-outs.
            webhookNotifier = WebhookNotifier({ false to "" }),
            eventStore = eventStore,
            appContext = context,
            detectionModelStore = DetectionModelStore(
                modelsDir = File(context.filesDir, "test-detection-models"),
                connectionFactory = offline,
            ),
            audioModelStore = AudioModelStore(
                modelsDir = File(context.filesDir, "test-audio-models"),
                connectionFactory = offline,
            ),
            streamingManager = { null },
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
            gateScheduler = { delayMs, action -> gateTimers.book(delayMs, action) },
            // Unspecified, the coordinator's own default: the persisted cooldown.
            motionCooldownMs = motionCooldownMs ?: { store.motionCooldownSeconds.value * 1_000L },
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

    private companion object {
        /** A fixed wall-clock stamp; tests only ever advance it, never read the real clock. */
        const val BASE_NOW_MS = 1_700_000_000_000L

        /** The gate's second frame: booked this long after the first was submitted. */
        const val SECOND_FRAME_MS = 1_000L

        /** The default per-event cooldown, which is also the gate's re-check interval. */
        val COOLDOWN_MS = StreamDefaults.MOTION_COOLDOWN_SECONDS_DEFAULT * 1_000L
    }
}
