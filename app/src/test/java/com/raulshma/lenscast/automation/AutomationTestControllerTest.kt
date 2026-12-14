package com.raulshma.lenscast.automation

import androidx.camera.core.CameraSelector
import com.raulshma.lenscast.AppGraph
import com.raulshma.lenscast.automation.schedule.AutomationRule
import com.raulshma.lenscast.automation.schedule.AutomationActionSpec
import com.raulshma.lenscast.capture.RecordingState
import com.raulshma.lenscast.camera.CameraService
import com.raulshma.lenscast.camera.model.CameraSettings
import com.raulshma.lenscast.camera.model.NightVisionMode
import com.raulshma.lenscast.camera.model.SelectedLens
import com.raulshma.lenscast.camera.model.StreamToggle
import com.raulshma.lenscast.capture.RecordingController
import com.raulshma.lenscast.capture.RecordingStart
import com.raulshma.lenscast.data.SettingsDataStore
import com.raulshma.lenscast.settings.CameraApplier
import com.raulshma.lenscast.streaming.StreamStateJournal
import com.raulshma.lenscast.streaming.StreamingManager
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The Automation Test controller's restore-vs-apply ordering, JVM-tested
 * against a FAKE applier: the POCO F1 on-device failure class — restore
 * rewound the persisted store but the live camera kept the fired state —
 * happened because restore never joined the applier's in-flight camera apply
 * and never drove the live session itself. These tests pin the new contract:
 * restore (1) joins the pending arm-side apply BEFORE its own live apply,
 * (2) applies the snapshot's touched axes (auto where the snapshot had auto,
 * torch off where it was off), (3) is idempotent — nothing armed or a second
 * restore is a no-op — and (4) snapshots from DISK at arm time, so the
 * shared flow's lagging `.value` can never become the "pre-test" state (the
 * store-left-unreset cycle).
 */
class AutomationTestControllerTest {

    private val app: AppGraph = mockk()
    private val settingsDataStore: SettingsDataStore = mockk()
    private val cameraService: CameraService = mockk()
    private val streamingManager: StreamingManager = mockk()
    private val recordingController: RecordingController = mockk()
    private val cameraApplier: CameraApplier = mockk()
    private val streamToggle: StreamToggle = mockk(relaxed = true)
    private val streamStateJournal: StreamStateJournal = mockk()

    /** The store's shared flow — deliberately stale-able, like the real share-in. */
    private val settings = MutableStateFlow(CameraSettings())

    /** The disk truth `settingsFromDisk()` answers (read-your-write). */
    private var diskWorld = CameraSettings()

    /** The rule under test: fire manual ISO + torch on; restore rewinds both. */
    private val rule = AutomationRule(
        id = "r1",
        name = "deterrence",
        actions = listOf(
            AutomationActionSpec("camera_exposure", mapOf("iso" to "1600")),
            AutomationActionSpec("torch", mapOf("enabled" to "true")),
        ),
    )

    @Before
    fun setUp() {
        every { app.settingsDataStore } returns settingsDataStore
        every { app.cameraService } returns cameraService
        every { app.streamingManager } returns streamingManager
        every { app.recordingController } returns recordingController
        every { app.cameraApplier } returns cameraApplier
        every { app.streamToggle } returns streamToggle
        every { app.streamStateJournal } returns streamStateJournal

        every { settingsDataStore.settings } returns settings
        coEvery { settingsDataStore.automationRulesFromDisk() } returns listOf(rule)
        // The real store serves a save read-your-write on disk immediately
        // and delivers it to the shared flow on the async share-in hop; the
        // default stub models both (the hop lands inside these tests).
        coEvery { settingsDataStore.saveSettings(any()) } answers {
            diskWorld = firstArg()
            settings.value = firstArg()
        }
        // Default disk world: auto ISO/exposure, torch dark.
        coEvery { settingsDataStore.settingsFromDisk() } answers { diskWorld }
        coEvery { settingsDataStore.motionDetectionEnabledFromDisk() } returns false
        coEvery { settingsDataStore.soundDetectionEnabledFromDisk() } returns true
        // The detection executor's save seam and the recording start's audio
        // read — stubbed here so the live-axis tests below only restub the
        // four capture sources themselves.
        coEvery { settingsDataStore.saveMotionDetectionEnabled(any()) } returns Unit
        coEvery { settingsDataStore.saveSoundDetectionEnabled(any()) } returns Unit
        every { settingsDataStore.recordingAudioEnabled } returns MutableStateFlow(false)

        every { cameraService.selectedLens } returns MutableStateFlow(
            SelectedLens(CameraSelector.DEFAULT_BACK_CAMERA, isFront = false, index = 0),
        )
        // The arm-time torch snapshot reads the live LED fact (a store-
        // answering snapshot re-lit a dark LED on restore — the 0.2.2 repro);
        // the default world here is a dark LED.
        every { cameraService.isTorchOn() } returns false
        every { streamingManager.isServerRunning } returns MutableStateFlow(false)
        every { recordingController.state } returns MutableStateFlow(RecordingState.Idle)
        every { recordingController.start(any()) } returns RecordingStart.Accepted
        every { recordingController.stop() } returns Unit
        // tileStart over the never-lived journal defaults to the WEB output.
        coEvery { streamStateJournal.load() } returns StreamStateJournal.State()

        coEvery { cameraApplier.flushCameraApply() } returns Unit
        coEvery { cameraApplier.applyCameraSettingsNow(any()) } returns Unit
        // The arm/restore torch actions ride the applier's intent-honored
        // apply (issue #21); the real seam persists the document it applied,
        // so model that read-your-write for the later actions of a run.
        coEvery { cameraApplier.applyCameraAction(any(), any()) } coAnswers {
            settingsDataStore.saveSettings(firstArg())
        }
    }

    private fun controller() = AutomationTestController(app)

    /**
     * Sets all four live sources behind the controller's snapshot assembly
     * (motion/sound disk reads, server-running flow, recording state) to an
     * explicit vector, so a test never inherits a paired value from `setUp`
     * by accident.
     */
    private fun stubLiveAxes(motion: Boolean, sound: Boolean, stream: Boolean, recording: RecordingState) {
        coEvery { settingsDataStore.motionDetectionEnabledFromDisk() } returns motion
        coEvery { settingsDataStore.soundDetectionEnabledFromDisk() } returns sound
        every { streamingManager.isServerRunning } returns MutableStateFlow(stream)
        every { recordingController.state } returns MutableStateFlow(recording)
    }

    // ── restore: join the pending apply, then drive the live camera ──

    @Test
    fun `restore joins the pending applier apply before driving the restored camera live`() = runBlocking {
        val controller = controller()
        assertTrue(controller.arm("r1"))
        // The arm's persisted write lands in the shared flow (what the real
        // store's async share-in delivers).
        settings.value = CameraSettings(iso = 1600, torchEnabled = true)

        controller.restore()

        // Join FIRST, direct apply SECOND — the ordering that keeps an
        // in-flight arm-side apply from landing after the restore's.
        coVerifyOrder {
            cameraApplier.flushCameraApply()
            cameraApplier.applyCameraSettingsNow(any())
        }
        val applied = slot<CameraSettings>()
        coVerify { cameraApplier.applyCameraSettingsNow(capture(applied)) }
        // Snapshot (disk) held auto ISO and torch dark: the live payload
        // must fold both back to auto/off, not carry the fired manual state.
        assertNull(applied.captured.iso)
        assertFalse(applied.captured.torchEnabled)
        // And the persisted rewind ran through the same executor save.
        coVerify { settingsDataStore.saveSettings(match { it.iso == 1600 && it.torchEnabled }) }
        coVerify { settingsDataStore.saveSettings(match { it.iso == null && !it.torchEnabled }) }
    }

    // ── snapshot freshness: disk, not the lagging shared flow ──

    @Test
    fun `arm snapshots from disk so a stale shared flow cannot become the pre-test state`() = runBlocking {
        val controller = controller()
        // The shared flow still carries the previous cycle's FIRED values
        // while disk holds the restored auto world (the real share-in hop).
        settings.value = CameraSettings(iso = 1600, torchEnabled = true)

        assertTrue(controller.arm("r1"))
        controller.restore()

        val applied = slot<CameraSettings>()
        coVerify { cameraApplier.applyCameraSettingsNow(capture(applied)) }
        // A `.value` snapshot would have restored iso=1600/torch on — the
        // store-left-unreset cycle. The disk snapshot restores auto/off.
        assertNull(applied.captured.iso)
        assertFalse(applied.captured.torchEnabled)
    }

    // ── idempotence ──

    @Test
    fun `restore with nothing armed is a no-op and a second restore does not re-apply`() = runBlocking {
        val controller = controller()

        controller.restore()
        coVerify(exactly = 0) { cameraApplier.flushCameraApply() }
        coVerify(exactly = 0) { cameraApplier.applyCameraSettingsNow(any()) }

        assertTrue(controller.arm("r1"))
        settings.value = CameraSettings(iso = 1600, torchEnabled = true)
        controller.restore()
        controller.restore()

        coVerify(exactly = 1) { cameraApplier.flushCameraApply() }
        coVerify(exactly = 1) { cameraApplier.applyCameraSettingsNow(any()) }
        assertNull(controller.armedRuleId.value)
    }

    @Test
    fun `arm of an unknown rule id touches nothing`() = runBlocking {
        val controller = controller()
        assertFalse(controller.arm("nope"))
        coVerify(exactly = 0) { settingsDataStore.saveSettings(any()) }
        coVerify(exactly = 0) { cameraApplier.applyCameraSettingsNow(any()) }
        assertNull(controller.armedRuleId.value)
    }

    // ── torch convergence: a camera-only rule's fire and restore must not ──
    // ── re-assert stale stored intent over a live-only lit LED (issue #16) ──

    @Test
    fun `a camera-only rule fire and restore keep a live lit torch`() = runBlocking {
        // The deterrence coordinator lit the LED live-only; stored intent says off.
        every { cameraService.isTorchOn() } returns true
        val cameraOnlyRule = AutomationRule(
            id = "r2",
            name = "night iso",
            actions = listOf(AutomationActionSpec("camera_exposure", mapOf("iso" to "1600"))),
        )
        coEvery { settingsDataStore.automationRulesFromDisk() } returns listOf(rule, cameraOnlyRule)

        val controller = controller()
        assertTrue(controller.arm("r2"))

        // The fire's persisted write is the disk-truth merge VERBATIM — the
        // untouched torch pair rides the stored off. Writer-side convergence
        // to the lit LED is gone: the verdict lives in
        // CameraService.applySettings, which converges this save to the live
        // fact when the applier applies it (pinned in
        // CameraServiceTorchConvergenceTest).
        coVerify { settingsDataStore.saveSettings(match { it.iso == 1600 && !it.torchEnabled }) }

        // Model that completed convergence: the applier applied the fire's
        // save, found the torch pair untouched, and persisted the live lit
        // fact back through its own save. restore() flush-joins exactly that
        // apply before it reads the disk, so the disk it folds onto already
        // carries the lit pair.
        diskWorld = diskWorld.copy(torchEnabled = true)
        settings.value = diskWorld

        controller.restore()

        // The restore touches only the axes the rule moved (ISO) — the torch
        // rides the arm-time snapshot, which answered the LIVE lit fact, so
        // the persisted store and the direct live apply both carry lit.
        coVerify { settingsDataStore.saveSettings(match { it.iso == null && it.torchEnabled }) }
        val applied = slot<CameraSettings>()
        coVerify { cameraApplier.applyCameraSettingsNow(capture(applied)) }
        assertTrue(applied.captured.torchEnabled)
    }

    // ── torch snapshot divergence: the arm-time snapshot must answer the ──
    // ── LIVE LED fact, not the stored intent live-only writers leave stale ──

    @Test
    fun `a torch rule restore answers from the live dark fact, not stale stored lit intent`() = runBlocking {
        // The camera-section save converged the store to a lit LED, then a
        // live-only writer (web torch route / deterrence) darkened it: stored
        // intent says on, the LED is off. The 0.2.2 on-device repro — a
        // snapshot answering from the store re-lit the LED on restore.
        diskWorld = CameraSettings(torchEnabled = true)
        every { cameraService.isTorchOn() } returns false

        val controller = controller()
        assertTrue(controller.arm("r1"))
        controller.restore()

        // The rewind must land the pre-test DARK live fact on both surfaces —
        // the persisted store and the live session — not the stale stored lit.
        coVerify { settingsDataStore.saveSettings(match { !it.torchEnabled }) }
        val applied = slot<CameraSettings>()
        coVerify { cameraApplier.applyCameraSettingsNow(capture(applied)) }
        assertFalse(applied.captured.torchEnabled)
    }

    @Test
    fun `a torch rule restore keeps a live-only lit LED lit across the rewind`() = runBlocking {
        // The inverse divergence: stored intent says off, but the deterrence
        // coordinator lit the LED live-only. A store-answering snapshot would
        // darken it on the way back.
        every { cameraService.isTorchOn() } returns true

        val controller = controller()
        assertTrue(controller.arm("r1"))
        controller.restore()

        // The pre-test LIT live fact survives the restore on both surfaces.
        coVerify { settingsDataStore.saveSettings(match { it.torchEnabled }) }
        val applied = slot<CameraSettings>()
        coVerify { cameraApplier.applyCameraSettingsNow(capture(applied)) }
        assertTrue(applied.captured.torchEnabled)
    }

    // ── night_vision: the mode is its own snapshot axis, rewind touches it only ──

    @Test
    fun `a night_vision rule restores the pre-test mode alongside its camera actions`() = runBlocking {
        // The reporter's night recipe as a rule: exposure up AND night mode
        // on. Pre-test world on disk: night mode off, auto ISO, torch dark.
        diskWorld = CameraSettings(nightVisionMode = NightVisionMode.OFF)
        val nightRule = AutomationRule(
            id = "r3",
            name = "night recipe",
            actions = listOf(
                AutomationActionSpec("camera_exposure", mapOf("iso" to "3200")),
                AutomationActionSpec("night_vision", mapOf("mode" to "on")),
            ),
        )
        coEvery { settingsDataStore.automationRulesFromDisk() } returns listOf(rule, nightRule)

        val controller = controller()
        assertTrue(controller.arm("r3"))

        // The fire persisted BOTH configured values onto one accumulated
        // document (the executor's disk-truth merge, composed).
        coVerify { settingsDataStore.saveSettings(match { it.iso == 3200 && it.nightVisionMode == NightVisionMode.ON }) }

        controller.restore()

        // The rewind lands the snapshot's pre-test mode (OFF) on the live
        // payload — the touched mode axis, with the auto ISO it snapshot too.
        val applied = slot<CameraSettings>()
        coVerify { cameraApplier.applyCameraSettingsNow(capture(applied)) }
        assertEquals(NightVisionMode.OFF, applied.captured.nightVisionMode)
        assertNull(applied.captured.iso)
        coVerify { settingsDataStore.saveSettings(match { it.nightVisionMode == NightVisionMode.OFF && it.iso == null }) }
        assertNull(controller.armedRuleId.value)
    }

    // ── the restored LIVE payload answers from disk, not the lagging flow ──

    @Test
    fun `restore drives the disk truth onto the live session, not the stale shared flow`() = runBlocking {
        // The restore's own saves have persisted (the disk now holds the
        // rewound world: auto ISO, the frame rate a daytime rule left), but
        // the shared flow still answers the FIRED world — the same share-in
        // lag the executor regression rides. The store stub below keeps the
        // share-in undelivered for this test, the window the bug rides. A
        // `.value` base would drive the fired values back onto the live
        // camera the restore just rewound (issue #18: configured values
        // briefly apply, then revert — the inverse half: reverted values
        // briefly apply, then stick).
        diskWorld = CameraSettings(frameRate = 15)
        settings.value = CameraSettings(iso = 1600, frameRate = 24)
        coEvery { settingsDataStore.saveSettings(any()) } answers { diskWorld = firstArg() }

        val controller = controller()
        assertTrue(controller.arm("r1"))
        controller.restore()

        val applied = slot<CameraSettings>()
        coVerify { cameraApplier.applyCameraSettingsNow(capture(applied)) }
        // Touched axis from the snapshot (auto ISO), untouched axis from the
        // DISK truth — the persisted value the applier will re-assert.
        assertNull(applied.captured.iso)
        assertEquals(15, applied.captured.frameRate)
    }

    // ── live-state wiring: each snapshot axis restores its OWN pre value ──
    // The controller's snapshot assembly (motion/sound disk reads, stream
    // running, recording idle) is private and only observable through what
    // restore writes back, so every test below arms a rule that READS the
    // axis, with all four sources set to a heterogeneous vector (paired
    // axes differ) plus its inverse. Swapping any two source lines in the
    // assembly rewires a restore to the other axis's pre value — motion↔
    // sound rewinds the wrong toggle, stream↔idle starts/stops the wrong
    // thing, and a swapped idle gate stops the user's own recording.

    @Test
    fun `detection rule restores motion and sound to their own heterogeneous pre-test values`() = runBlocking {
        // Pre-test: motion on, sound off; the rule flips both.
        stubLiveAxes(motion = true, sound = false, stream = false, recording = RecordingState.Idle)
        val detectionRule = AutomationRule(
            id = "r-det",
            name = "flip detection",
            actions = listOf(
                AutomationActionSpec("detection", mapOf("motion_enabled" to "false", "sound_enabled" to "true")),
            ),
        )
        coEvery { settingsDataStore.automationRulesFromDisk() } returns listOf(detectionRule)

        val controller = controller()
        assertTrue(controller.arm("r-det"))
        controller.restore()

        // Fire wrote motion=false / sound=true; restore rewinds each axis to
        // ITS OWN pre-test value (motion=true, sound=false) — a swapped
        // snapshot would rewrite the fired values instead.
        coVerify(exactly = 1) { settingsDataStore.saveMotionDetectionEnabled(false) }
        coVerify(exactly = 1) { settingsDataStore.saveMotionDetectionEnabled(true) }
        coVerify(exactly = 1) { settingsDataStore.saveSoundDetectionEnabled(true) }
        coVerify(exactly = 1) { settingsDataStore.saveSoundDetectionEnabled(false) }
        assertNull(controller.armedRuleId.value)
    }

    @Test
    fun `detection rule restores the inverse heterogeneous vector to its own axes`() = runBlocking {
        // Inverse pre-test: motion off, sound on (and stream on, recording
        // busy); the rule flips both detection toggles the other way.
        stubLiveAxes(
            motion = false,
            sound = true,
            stream = true,
            recording = RecordingState.Recording(startedAtMs = 1_000L, config = null),
        )
        val detectionRule = AutomationRule(
            id = "r-det2",
            name = "flip detection inverse",
            actions = listOf(
                AutomationActionSpec("detection", mapOf("motion_enabled" to "true", "sound_enabled" to "false")),
            ),
        )
        coEvery { settingsDataStore.automationRulesFromDisk() } returns listOf(detectionRule)

        val controller = controller()
        assertTrue(controller.arm("r-det2"))
        controller.restore()

        coVerify(exactly = 1) { settingsDataStore.saveMotionDetectionEnabled(true) }
        coVerify(exactly = 1) { settingsDataStore.saveMotionDetectionEnabled(false) }
        coVerify(exactly = 1) { settingsDataStore.saveSoundDetectionEnabled(false) }
        coVerify(exactly = 1) { settingsDataStore.saveSoundDetectionEnabled(true) }
        assertNull(controller.armedRuleId.value)
    }

    @Test
    fun `a detection rule touching only motion restores only motion, from its own axis`() = runBlocking {
        // Pre-test motion on / sound off; the rule touches motion only, so
        // restore must rewrite motion=true and never touch sound at all.
        stubLiveAxes(motion = true, sound = false, stream = true, recording = RecordingState.Idle)
        val detectionRule = AutomationRule(
            id = "r-det3",
            name = "motion off only",
            actions = listOf(AutomationActionSpec("detection", mapOf("motion_enabled" to "false"))),
        )
        coEvery { settingsDataStore.automationRulesFromDisk() } returns listOf(detectionRule)

        val controller = controller()
        assertTrue(controller.arm("r-det3"))
        controller.restore()

        coVerify(exactly = 1) { settingsDataStore.saveMotionDetectionEnabled(false) }
        coVerify(exactly = 1) { settingsDataStore.saveMotionDetectionEnabled(true) }
        coVerify(exactly = 0) { settingsDataStore.saveSoundDetectionEnabled(any()) }
        assertNull(controller.armedRuleId.value)
    }

    @Test
    fun `a detection rule touching only sound restores only sound, from its own axis`() = runBlocking {
        // Mirror of the motion-only test with the axes swapped: pre-test
        // sound on / motion off (paired axes differ, so a motion↔sound
        // snapshot swap would restore sound=false instead of true); the
        // rule touches sound only, so restore must rewrite sound=true and
        // never touch motion at all.
        stubLiveAxes(motion = false, sound = true, stream = true, recording = RecordingState.Idle)
        val detectionRule = AutomationRule(
            id = "r-det4",
            name = "sound off only",
            actions = listOf(AutomationActionSpec("detection", mapOf("sound_enabled" to "false"))),
        )
        coEvery { settingsDataStore.automationRulesFromDisk() } returns listOf(detectionRule)

        val controller = controller()
        assertTrue(controller.arm("r-det4"))
        controller.restore()

        coVerify(exactly = 1) { settingsDataStore.saveSoundDetectionEnabled(false) }
        coVerify(exactly = 1) { settingsDataStore.saveSoundDetectionEnabled(true) }
        coVerify(exactly = 0) { settingsDataStore.saveMotionDetectionEnabled(any()) }
        assertNull(controller.armedRuleId.value)
    }

    @Test
    fun `stream rule restores a stopped pre-test stream by stopping the test-started stream`() = runBlocking {
        // Pre-test: server stopped, recording idle (stream ≠ idle, so a
        // stream↔idle swap in the snapshot would restore "enabled=true").
        stubLiveAxes(motion = true, sound = false, stream = false, recording = RecordingState.Idle)
        val streamRule = AutomationRule(
            id = "r-stream",
            name = "start stream",
            actions = listOf(AutomationActionSpec("stream", mapOf("enabled" to "true"))),
        )
        coEvery { settingsDataStore.automationRulesFromDisk() } returns listOf(streamRule)

        val controller = controller()
        assertTrue(controller.arm("r-stream"))
        controller.restore()

        // Fire started the web output once; restore stops the whole server
        // exactly once and does not re-start anything.
        coVerify(exactly = 1) { streamToggle.startWeb() }
        coVerify(exactly = 1) { streamToggle.stopServer() }
        assertNull(controller.armedRuleId.value)
    }

    @Test
    fun `stream rule restores a running pre-test stream by restarting what the test stopped`() = runBlocking {
        // Inverse vector: server running, recording busy (stream ≠ idle).
        // The rule stops the stream; restore must bring it back to ITS OWN
        // pre-test bit (running) instead of stopping it again.
        stubLiveAxes(
            motion = false,
            sound = true,
            stream = true,
            recording = RecordingState.Recording(startedAtMs = 1_000L, config = null),
        )
        val streamRule = AutomationRule(
            id = "r-stream2",
            name = "stop stream",
            actions = listOf(AutomationActionSpec("stream", mapOf("enabled" to "false"))),
        )
        coEvery { settingsDataStore.automationRulesFromDisk() } returns listOf(streamRule)

        val controller = controller()
        assertTrue(controller.arm("r-stream2"))
        controller.restore()

        // Fire stopped the server once; restore starts the web output once
        // and does not stop it again.
        coVerify(exactly = 1) { streamToggle.stopServer() }
        coVerify(exactly = 1) { streamToggle.startWeb() }
        assertNull(controller.armedRuleId.value)
    }

    @Test
    fun `recording rule stops the test recording on restore when the controller was idle`() = runBlocking {
        // Pre-test: no recording live (idle), stream stopped (idle ≠ stream,
        // so a stream↔idle swap would read "not idle" and skip the stop).
        stubLiveAxes(motion = true, sound = false, stream = false, recording = RecordingState.Idle)
        val recordingRule = AutomationRule(
            id = "r-rec",
            name = "record",
            actions = listOf(
                AutomationActionSpec("recording", mapOf("enabled" to "true", "duration_seconds" to "60")),
            ),
        )
        coEvery { settingsDataStore.automationRulesFromDisk() } returns listOf(recordingRule)

        val controller = controller()
        assertTrue(controller.arm("r-rec"))
        controller.restore()

        verify(exactly = 1) { recordingController.start(any()) }
        verify(exactly = 1) { recordingController.stop() }
        assertNull(controller.armedRuleId.value)
    }

    @Test
    fun `recording rule restore leaves the user's live recording alone when not idle at arm`() = runBlocking {
        // Inverse vector: a recording is already live at arm time (not idle)
        // while the stream is running (idle ≠ stream, so a stream↔idle swap
        // would read "idle" and stop the user's recording on restore).
        stubLiveAxes(
            motion = false,
            sound = true,
            stream = true,
            recording = RecordingState.Recording(startedAtMs = 1_000L, config = null),
        )
        val recordingRule = AutomationRule(
            id = "r-rec2",
            name = "record over live",
            actions = listOf(
                AutomationActionSpec("recording", mapOf("enabled" to "true", "duration_seconds" to "60")),
            ),
        )
        coEvery { settingsDataStore.automationRulesFromDisk() } returns listOf(recordingRule)

        val controller = controller()
        assertTrue(controller.arm("r-rec2"))
        controller.restore()

        // The test fire issued its (mock-accepted) start, but restore must
        // NOT stop anything: the live recording is the user's, not the test's.
        verify(exactly = 1) { recordingController.start(any()) }
        verify(exactly = 0) { recordingController.stop() }
        assertNull(controller.armedRuleId.value)
    }
}
