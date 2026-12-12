package com.raulshma.lenscast.streaming

import com.raulshma.lenscast.camera.model.StreamToggle
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * [ResumeController]'s ordering contract, over the fake idioms the
 * [StreamToggle] and [StreamStateJournal] tests already use: a real journal
 * on a temp file, a scriptable [StreamToggle.Transports], and the disk
 * reads/gates as recording lambdas — all sharing ONE call list so the
 * land-then-execute order is assertable across the read → land → execute
 * seam (the invariant's whole point).
 *
 * The relay's `rearmPersistedOutputs = false` routing never reaches this
 * class — MainApplication's one-line `if` is what keeps the flag=false
 * landing FSI-only, and the service side of that routing is pinned by
 * StreamingServiceTest's relay harness — so the not-resuming shapes pinned
 * here are the verdict-NONE forms: nothing persisted, and the standing
 * user-stopped guard.
 */
class ResumeControllerTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun journal(): StreamStateJournal =
        StreamStateJournal(File(tmp.root, "streaming/stream_state.json"))

    /**
     * Scriptable fake over the one Toggle: records every call into the
     * SHARED list, and its gate flags start where the caller sets them —
     * enabled for the boot shapes (the Settings Applier already applied),
     * gated-off for the fresh-process relaunch shape (only the controller's
     * landing can open them, exactly like the manager's live flags).
     */
    private class RecordingTransports(
        private val calls: MutableList<String>,
        override var webEnabled: Boolean = false,
        override var rtspEnabled: Boolean = false,
    ) : StreamToggle.Transports {
        override val webActive = false
        override val rtspActive = false

        override fun ensureServerRunning(): Boolean {
            calls += "ensureServer"
            return true
        }

        override fun startWeb(): Boolean {
            calls += "startWeb"
            return true
        }

        override fun stopWeb() {
            calls += "stopWeb"
        }

        override fun startRtsp(): Boolean {
            calls += "startRtsp"
            return true
        }

        override fun stopRtsp() {
            calls += "stopRtsp"
        }

        override fun stopServer() {
            calls += "stopServer"
        }

        override suspend fun beginSession() {
            calls += "beginSession"
        }

        override suspend fun endSession() {
            calls += "endSession"
        }
    }

    /** The controller under test over one shared call list and fake seam set. */
    private fun controller(
        calls: MutableList<String>,
        journal: StreamStateJournal,
        transports: RecordingTransports,
        bootSetting: Boolean = false,
        webFromDisk: Boolean = false,
        rtspFromDisk: Boolean = false,
        bootSettingError: Exception? = null,
        webFromDiskError: Exception? = null,
        gateWebError: Exception? = null,
        /** The push outputs whose start is refused (the manager's `startPushOutput` answering false). */
        pushStartRefused: Set<OutputId> = emptySet(),
        armPushError: Exception? = null,
    ): ResumeController = ResumeController(
        journal = journal,
        bootSettingEnabled = {
            calls += "readBootSetting"
            bootSettingError?.let { throw it }
            bootSetting
        },
        webEnabledFromDisk = {
            calls += "readWeb"
            webFromDiskError?.let { throw it }
            webFromDisk
        },
        rtspEnabledFromDisk = {
            calls += "readRtsp"
            rtspFromDisk
        },
        setWebGate = { enabled ->
            calls += "landWeb=$enabled"
            gateWebError?.let { throw it }
            transports.webEnabled = enabled
        },
        setRtspGate = { enabled ->
            calls += "landRtsp=$enabled"
            transports.rtspEnabled = enabled
        },
        armPush = { id ->
            calls += "arm$id"
            armPushError?.let { throw it }
        },
        pushStart = { id ->
            calls += "start$id"
            id !in pushStartRefused
        },
        pushStop = { id -> calls += "stop$id" },
        toggle = StreamToggle(transports),
    )

    // ── the boot variant: consume → decide → execute (no landing) ──

    @Test
    fun `boot resumes the journal-recorded outputs through the toggle without landing gates`() =
        runBlocking {
            val calls = mutableListOf<String>()
            val target = controller(
                calls,
                journal().apply { save(StreamStateJournal.State(web = true, rtsp = false)) },
                // The applier's gates are already open by boot time.
                transports = RecordingTransports(calls, webEnabled = true),
                bootSetting = true,
            )

            target.resume(ResumeController.Source.Boot)

            // The web record starts; the gates were never this path's to
            // touch — no land entries at all.
            assertEquals(listOf("readBootSetting", "startWeb", "beginSession"), calls)
        }

    @Test
    fun `a standing user-stopped flag blocks the first boot only — the consumption spent it`() =
        runBlocking {
            val calls = mutableListOf<String>()
            val target = controller(
                calls,
                journal().apply {
                    save(StreamStateJournal.State(web = true, rtsp = true))
                    markUserStopped()
                },
                transports = RecordingTransports(calls, webEnabled = true, rtspEnabled = true),
                bootSetting = true,
            )

            target.resume(ResumeController.Source.Boot)

            // The verdict judged the AS-STOOD snapshot (the flag stood in it)
            // and the persisted copy spent it in the same operation.
            assertEquals(
                "nothing resumed while the flag stood",
                listOf("readBootSetting"),
                calls,
            )
            assertEquals(false, journalFileUserStopped())
            // ... so a SECOND boot (the flag gates exactly one) resumes.
            target.resume(ResumeController.Source.Boot)
            assertEquals(
                listOf("readBootSetting", "readBootSetting", "startWeb", "beginSession", "startRtsp", "beginSession"),
                calls,
            )
        }

    @Test
    fun `boot with the setting off starts nothing`() = runBlocking {
        val calls = mutableListOf<String>()
        val target = controller(
            calls,
            journal().apply { save(StreamStateJournal.State(web = true, rtsp = true)) },
            transports = RecordingTransports(calls, webEnabled = true, rtspEnabled = true),
            bootSetting = false,
        )

        target.resume(ResumeController.Source.Boot)

        assertEquals(listOf("readBootSetting"), calls)
    }

    // ── the relaunch variant: disk reads → decideRearm → LAND → execute ──

    @Test
    fun `the relaunch re-arm lands the read enables on the gates BEFORE the verdict executes`() =
        runBlocking {
            val calls = mutableListOf<String>()
            val target = controller(
                calls,
                // A death with no push output recorded live: the journal
                // contributes none, and the enables live on disk.
                journal(),
                // A fresh process: both live gates still hold the defaults.
                transports = RecordingTransports(calls, webEnabled = false, rtspEnabled = false),
                webFromDisk = true,
                rtspFromDisk = true,
            )

            target.resume(ResumeController.Source.Relaunch)

            // The invariant, pinned as the literal call sequence: the read
            // enables land on the gates FIRST, and only then does the
            // verdict execute — and the starts really happened, because the
            // Toggle judged the LANDED gates, not the stale defaults. The
            // three push arms land in between, while nothing is live.
            assertEquals(
                listOf(
                    "readWeb",
                    "readRtsp",
                    "landWeb=true",
                    "landRtsp=true",
                    "armRTMP",
                    "armWHIP",
                    "armSRT",
                    "startWeb",
                    "beginSession",
                    "startRtsp",
                    "beginSession",
                ),
                calls,
            )
            assertTrue(
                "land before execute, per leg",
                calls.indexOf("landWeb=true") < calls.indexOf("startWeb") &&
                    calls.indexOf("landRtsp=true") < calls.indexOf("startRtsp"),
            )
        }

    @Test
    fun `the relaunch re-arm with nothing persisted lands the gates off and starts nothing`() =
        runBlocking {
            val calls = mutableListOf<String>()
            val target = controller(
                calls,
                journal(),
                transports = RecordingTransports(calls, webEnabled = true, rtspEnabled = true),
                webFromDisk = false,
                rtspFromDisk = false,
            )

            target.resume(ResumeController.Source.Relaunch)

            // The landing is UNCONDITIONAL (the applier's own application of
            // the same values no-ops against it), the verdict is NONE, and
            // the toggle starts nothing — the push arms are landings, not
            // starts.
            assertEquals(
                listOf("readWeb", "readRtsp", "landWeb=false", "landRtsp=false", "armRTMP", "armWHIP", "armSRT"),
                calls,
            )
        }

    @Test
    fun `a standing user-stopped flag blocks the relaunch re-arm and is never spent by it`() =
        runBlocking {
            val calls = mutableListOf<String>()
            val journal = journal().apply { markUserStopped() }
            val target = controller(
                calls,
                journal,
                transports = RecordingTransports(calls, webEnabled = false, rtspEnabled = false),
                webFromDisk = true,
                rtspFromDisk = true,
            )

            target.resume(ResumeController.Source.Relaunch)

            // The re-arm only HONORS the flag (the non-consuming read) —
            // the boot consumption and the next live output are its only
            // spenders.
            assertEquals(
                listOf("readWeb", "readRtsp", "landWeb=true", "landRtsp=true", "armRTMP", "armWHIP", "armSRT"),
                calls,
            )
            assertTrue(journal.load().userStopped)
        }

    // ── the push outputs (issue #41): the journal names them, they are
    // armed while nothing is live, and they go up AFTER the Toggle verdict ──

    @Test
    fun `the relaunch restores the journal-live push outputs after the toggle verdict executes`() =
        runBlocking {
            val calls = mutableListOf<String>()
            val target = controller(
                calls,
                // The record as a death left it: RTMP and WHIP were live. No
                // enable decides it here — the journal is the one record that
                // they were live.
                journal().apply { save(StreamStateJournal.State(web = true, rtmp = true, whip = true)) },
                transports = RecordingTransports(calls, webEnabled = false, rtspEnabled = false),
                webFromDisk = true,
                rtspFromDisk = false,
            )

            target.resume(ResumeController.Source.Relaunch)

            // Every push output is armed before anything is live (an enabling
            // landing must not be the thing that starts a push), the Toggle
            // verdict runs, and only then do the journal-live pushes go up.
            assertEquals(
                listOf(
                    "readWeb",
                    "readRtsp",
                    "landWeb=true",
                    "landRtsp=false",
                    "armRTMP",
                    "armWHIP",
                    "armSRT",
                    "startWeb",
                    "beginSession",
                    "startRTMP",
                    "beginSession",
                    "startWHIP",
                    "beginSession",
                ),
                calls,
            )
        }

    @Test
    fun `a push-only record restores its push after a NONE verdict`() = runBlocking {
        val calls = mutableListOf<String>()
        val target = controller(
            calls,
            journal().apply { save(StreamStateJournal.State(srt = true)) },
            transports = RecordingTransports(calls, webEnabled = false, rtspEnabled = false),
        )

        target.resume(ResumeController.Source.Relaunch)

        // SRT live and nothing else: no Toggle kind goes up, and the push
        // still does — the shape the web/RTSP-only re-arm used to lose.
        assertEquals(
            listOf(
                "readWeb",
                "readRtsp",
                "landWeb=false",
                "landRtsp=false",
                "armRTMP",
                "armWHIP",
                "armSRT",
                "startSRT",
                "beginSession",
            ),
            calls,
        )
    }

    @Test
    fun `a standing user-stopped flag restores no push output though the journal records one live`() =
        runBlocking {
            val calls = mutableListOf<String>()
            val target = controller(
                calls,
                // The swipe-kill + OEM-kill shape: the outputs were live when
                // the user killed the app, so the journal still names them.
                journal().apply {
                    save(StreamStateJournal.State(web = true, rtmp = true))
                    markUserStopped()
                },
                transports = RecordingTransports(calls, webEnabled = false, rtspEnabled = false),
                webFromDisk = true,
            )

            target.resume(ResumeController.Source.Relaunch)

            // The arms still land (a landing is not a start); nothing goes up.
            assertEquals(
                listOf("readWeb", "readRtsp", "landWeb=true", "landRtsp=false", "armRTMP", "armWHIP", "armSRT"),
                calls,
            )
        }

    @Test
    fun `a refused push start attaches no session and the next push still goes up`() = runBlocking {
        val calls = mutableListOf<String>()
        val target = controller(
            calls,
            journal().apply { save(StreamStateJournal.State(rtmp = true, srt = true)) },
            transports = RecordingTransports(calls, webEnabled = false, rtspEnabled = false),
            pushStartRefused = setOf(OutputId.RTMP),
        )

        target.resume(ResumeController.Source.Relaunch)

        // RTMP's start refused (its own status carries the reason): no session
        // attach for it, no rollback, and SRT is unaffected.
        assertEquals(
            listOf(
                "readWeb",
                "readRtsp",
                "landWeb=false",
                "landRtsp=false",
                "armRTMP",
                "armWHIP",
                "armSRT",
                "startRTMP",
                "startSRT",
                "beginSession",
            ),
            calls,
        )
    }

    @Test
    fun `boot restores the journal-live push outputs and arms only those`() = runBlocking {
        val calls = mutableListOf<String>()
        val target = controller(
            calls,
            journal().apply { save(StreamStateJournal.State(web = true, rtmp = true)) },
            transports = RecordingTransports(calls, webEnabled = true),
            bootSetting = true,
        )

        target.resume(ResumeController.Source.Boot)

        // The boot variant lands nothing but what it restores: the one armed
        // push is the one recorded live, ahead of the first start.
        assertEquals(
            listOf("readBootSetting", "armRTMP", "startWeb", "beginSession", "startRTMP", "beginSession"),
            calls,
        )
    }

    @Test
    fun `boot with the setting off arms no push and restores none`() = runBlocking {
        val calls = mutableListOf<String>()
        val target = controller(
            calls,
            journal().apply { save(StreamStateJournal.State(web = true, rtmp = true)) },
            transports = RecordingTransports(calls, webEnabled = true),
            bootSetting = false,
        )

        target.resume(ResumeController.Source.Boot)

        // The setting scopes the push outputs exactly as it scopes web/RTSP.
        assertEquals(listOf("readBootSetting"), calls)
    }

    // ── failure tolerance: the guards live with the CALLERS (the relay
    // contract) — the controller propagates, and the callers' runCatching
    // logs exactly as they did when the ladders lived there ──

    @Test
    fun `a throw in the relaunch input read propagates to the caller's guard and skips the leg`() =
        runBlocking {
            val calls = mutableListOf<String>()
            val target = controller(
                calls,
                journal(),
                transports = RecordingTransports(calls, webEnabled = false, rtspEnabled = false),
                webFromDiskError = IllegalStateException("store wedged"),
            )

            assertThrows(IllegalStateException::class.java) {
                runBlocking { target.resume(ResumeController.Source.Relaunch) }
            }

            // The read threw: no landing, no execute — the caller's guard
            // logs "Relaunch re-arm failed" and the server-only recovery the
            // promotion already landed stands.
            assertEquals(listOf("readWeb"), calls)
        }

    @Test
    fun `a throw in the boot setting read propagates after the consume already spent the flag`() =
        runBlocking {
            val calls = mutableListOf<String>()
            val journal = journal().apply {
                save(StreamStateJournal.State(web = true, rtsp = true))
                markUserStopped()
            }
            val target = controller(
                calls,
                journal,
                transports = RecordingTransports(calls, webEnabled = true, rtspEnabled = true),
                bootSetting = true,
                bootSettingError = IllegalStateException("store wedged"),
            )

            assertThrows(IllegalStateException::class.java) {
                runBlocking { target.resume(ResumeController.Source.Boot) }
            }

            // The consume is the read-and-spend ONE operation: it completed
            // before the setting read threw — the same property the
            // receiver's guard had (the flag is spent, nothing resumed, the
            // guard logs "Boot stream resume failed").
            assertEquals(listOf("readBootSetting"), calls)
            assertEquals(false, journal.load().userStopped)
        }

    @Test
    fun `a throw landing the gates never falls through to the execute`() = runBlocking {
        val calls = mutableListOf<String>()
        val target = controller(
            calls,
            journal(),
            transports = RecordingTransports(calls, webEnabled = false, rtspEnabled = false),
            webFromDisk = true,
            rtspFromDisk = true,
            gateWebError = IllegalStateException("manager wedged"),
        )

        assertThrows(IllegalStateException::class.java) {
            runBlocking { target.resume(ResumeController.Source.Relaunch) }
        }

        // The landing is the invariant's seam: a throw there must leave the
        // verdict unexecuted — the caller's guard reports it instead.
        assertEquals(listOf("readWeb", "readRtsp", "landWeb=true"), calls)
    }

    @Test
    fun `a throw arming a push never falls through to the execute`() = runBlocking {
        val calls = mutableListOf<String>()
        val target = controller(
            calls,
            journal(),
            transports = RecordingTransports(calls, webEnabled = false, rtspEnabled = false),
            webFromDisk = true,
            rtspFromDisk = false,
            armPushError = IllegalStateException("store wedged"),
        )

        assertThrows(IllegalStateException::class.java) {
            runBlocking { target.resume(ResumeController.Source.Relaunch) }
        }

        // Arming is part of the landing: a push whose settings the applier
        // could not land must not be executed against half-applied ones.
        assertEquals(listOf("readWeb", "readRtsp", "landWeb=true", "landRtsp=false", "armRTMP"), calls)
    }

    /** The persisted flag state after the controller's own consumption. */
    private fun journalFileUserStopped(): Boolean =
        StreamStateJournal(File(tmp.root, "streaming/stream_state.json")).load().userStopped
}
