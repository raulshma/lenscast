package com.raulshma.lenscast.streaming

import com.raulshma.lenscast.camera.model.StreamToggle
import org.junit.Assert.assertEquals
import org.junit.Test

class BootResumePolicyTest {

    @Test
    fun `disabled setting never resumes`() {
        val states = listOf(
            StreamStateJournal.State(),
            StreamStateJournal.State(web = true),
            StreamStateJournal.State(rtsp = true),
            StreamStateJournal.State(web = true, rtsp = true),
        )
        states.forEach { state ->
            assertEquals(BootResumePolicy.Verdict.NONE, BootResumePolicy.decide(false, state))
        }
    }

    @Test
    fun `enabled setting maps the journal onto the resume verdicts`() {
        val decide = { state: StreamStateJournal.State ->
            BootResumePolicy.decide(settingEnabled = true, journal = state)
        }
        assertEquals(BootResumePolicy.Verdict.NONE, decide(StreamStateJournal.State()))
        assertEquals(BootResumePolicy.Verdict.WEB, decide(StreamStateJournal.State(web = true)))
        assertEquals(BootResumePolicy.Verdict.RTSP, decide(StreamStateJournal.State(rtsp = true)))
        assertEquals(
            BootResumePolicy.Verdict.BOTH,
            decide(StreamStateJournal.State(web = true, rtsp = true)),
        )
    }

    @Test
    fun `tile start ignores the setting and defaults to web`() {
        assertEquals(
            BootResumePolicy.Verdict.WEB,
            BootResumePolicy.tileStart(StreamStateJournal.State()),
        )
        assertEquals(
            BootResumePolicy.Verdict.WEB,
            BootResumePolicy.tileStart(StreamStateJournal.State(web = true)),
        )
        assertEquals(
            BootResumePolicy.Verdict.RTSP,
            BootResumePolicy.tileStart(StreamStateJournal.State(rtsp = true)),
        )
        assertEquals(
            BootResumePolicy.Verdict.BOTH,
            BootResumePolicy.tileStart(StreamStateJournal.State(web = true, rtsp = true)),
        )
    }

    // ── the user-stopped intent flag (onTaskRemoved's record) ──

    @Test
    fun `a user-stopped flag blocks boot resume even with the setting on and outputs recorded`() {
        // The swipe-kill + OEM-kill shape: the journal still records what was
        // live, but the user killed it — boot must not resurrect the stream.
        assertEquals(
            BootResumePolicy.Verdict.NONE,
            BootResumePolicy.decide(
                settingEnabled = true,
                journal = StreamStateJournal.State(web = true, rtsp = true, userStopped = true),
            ),
        )
    }

    @Test
    fun `tile start ignores the user-stopped flag`() {
        // A tile tap is an explicit manual request in the present — it is not
        // the automation the flag exists to gate.
        assertEquals(
            BootResumePolicy.Verdict.BOTH,
            BootResumePolicy.tileStart(StreamStateJournal.State(web = true, rtsp = true, userStopped = true)),
        )
    }

    // ── the post-death relaunch re-arm (decideRearm) ──

    @Test
    fun `the relaunch re-arm maps the persisted enables onto the verdicts`() {
        // The journal's web/RTSP liveness is NOT the input here — the
        // dashboard's restart promise keys on the persisted enable flags
        // (an output left stopped but enabled comes back with the rest).
        assertEquals(
            BootResumePolicy.Verdict.NONE,
            BootResumePolicy.decideRearm(StreamStateJournal.State(), webEnabled = false, rtspEnabled = false),
        )
        assertEquals(
            BootResumePolicy.Verdict.WEB,
            BootResumePolicy.decideRearm(StreamStateJournal.State(), webEnabled = true, rtspEnabled = false),
        )
        assertEquals(
            BootResumePolicy.Verdict.RTSP,
            BootResumePolicy.decideRearm(StreamStateJournal.State(), webEnabled = false, rtspEnabled = true),
        )
        assertEquals(
            BootResumePolicy.Verdict.BOTH,
            BootResumePolicy.decideRearm(StreamStateJournal.State(), webEnabled = true, rtspEnabled = true),
        )
    }

    @Test
    fun `a user-stopped flag blocks the relaunch re-arm even with enables on`() {
        // The swipe-kill + OEM-kill + sticky-restart shape: nothing may
        // resurrect the stream the user explicitly killed.
        assertEquals(
            BootResumePolicy.Verdict.NONE,
            BootResumePolicy.decideRearm(
                StreamStateJournal.State(userStopped = true),
                webEnabled = true,
                rtspEnabled = true,
            ),
        )
    }

    @Test
    fun `recorded liveness never sways the relaunch verdict`() {
        // Live before the death but no longer enabled: the enables decide.
        assertEquals(
            BootResumePolicy.Verdict.NONE,
            BootResumePolicy.decideRearm(
                StreamStateJournal.State(web = true, rtsp = true, rtmp = true),
                webEnabled = false,
                rtspEnabled = false,
            ),
        )
    }

    // ── the push outputs (issue #41) ──

    @Test
    fun `a push-only record decides no toggle verdict`() {
        // Nothing here for the Toggle to start — and none of its kinds may
        // be picked by falling through, the way a bare `else -> RTSP` would.
        val pushOnly = listOf(
            StreamStateJournal.State(rtmp = true),
            StreamStateJournal.State(whip = true),
            StreamStateJournal.State(srt = true),
            StreamStateJournal.State(rtmp = true, whip = true, srt = true),
        )
        pushOnly.forEach { state ->
            assertEquals("$state", BootResumePolicy.Verdict.NONE, BootResumePolicy.decide(settingEnabled = true, journal = state))
        }
    }

    @Test
    fun `a record with a toggle kind and a push output decides on the toggle kind alone`() {
        assertEquals(
            BootResumePolicy.Verdict.WEB,
            BootResumePolicy.decide(settingEnabled = true, journal = StreamStateJournal.State(web = true, rtmp = true)),
        )
        assertEquals(
            BootResumePolicy.Verdict.RTSP,
            BootResumePolicy.decide(settingEnabled = true, journal = StreamStateJournal.State(rtsp = true, whip = true)),
        )
    }

    @Test
    fun `pushToRestore names the journal-live push outputs and none under a standing user-stopped flag`() {
        assertEquals(
            setOf(OutputId.RTMP, OutputId.SRT),
            BootResumePolicy.pushToRestore(StreamStateJournal.State(web = true, rtmp = true, srt = true)),
        )
        assertEquals(
            emptySet<OutputId>(),
            BootResumePolicy.pushToRestore(StreamStateJournal.State(web = true)),
        )
        assertEquals(
            emptySet<OutputId>(),
            BootResumePolicy.pushToRestore(StreamStateJournal.State(rtmp = true, userStopped = true)),
        )
    }

    @Test
    fun `bootPushToRestore follows the setting the way decide does`() {
        val journal = StreamStateJournal.State(rtmp = true)
        assertEquals(setOf(OutputId.RTMP), BootResumePolicy.bootPushToRestore(settingEnabled = true, journal = journal))
        assertEquals(emptySet<OutputId>(), BootResumePolicy.bootPushToRestore(settingEnabled = false, journal = journal))
    }

    @Test
    fun `executePush runs each live push through the push ladder in lifecycle order and skips the rest`() =
        kotlinx.coroutines.runBlocking {
            val transports = PushTransports()
            val calls = mutableListOf<String>()
            // SRT listed first and the toggle kinds mixed in: the order is
            // PUSH's (RTMP, WHIP, SRT), and only push ids run.
            BootResumePolicy.executePush(
                toggle = StreamToggle(transports),
                live = setOf(OutputId.SRT, OutputId.RTMP, OutputId.WEB, OutputId.RTSP),
                start = { id ->
                    calls += "start:$id"
                    true
                },
                stop = { id -> calls += "stop:$id" },
            )

            assertEquals(listOf("start:RTMP", "start:SRT"), calls)
            assertEquals(2, transports.sessionBegins)
        }

    @Test
    fun `a refused push start attaches no session and the pushes after it still start`() =
        kotlinx.coroutines.runBlocking {
            val transports = PushTransports()
            val calls = mutableListOf<String>()
            BootResumePolicy.executePush(
                toggle = StreamToggle(transports),
                live = setOf(OutputId.RTMP, OutputId.WHIP, OutputId.SRT),
                start = { id ->
                    calls += "start:$id"
                    id != OutputId.RTMP
                },
                stop = { id -> calls += "stop:$id" },
            )

            // Nothing was started for RTMP, so nothing is rolled back — the
            // refusal's reason is on that output's own status.
            assertEquals(listOf("start:RTMP", "start:WHIP", "start:SRT"), calls)
            assertEquals(2, transports.sessionBegins)
        }

    @Test
    fun `a push whose session attach fails rolls back alone and the rest still start`() =
        kotlinx.coroutines.runBlocking {
            val transports = PushTransports(failSessionBeginAt = 2)
            val calls = mutableListOf<String>()
            BootResumePolicy.executePush(
                toggle = StreamToggle(transports),
                live = setOf(OutputId.RTMP, OutputId.WHIP, OutputId.SRT),
                start = { id ->
                    calls += "start:$id"
                    true
                },
                stop = { id -> calls += "stop:$id" },
            )

            assertEquals(listOf("start:RTMP", "start:WHIP", "stop:WHIP", "start:SRT"), calls)
            assertEquals(3, transports.sessionBegins)
        }

    /** The Toggle's transports as the push ladder sees them: only the session attach is ever reached. */
    private class PushTransports(
        /** The session attach that throws (1-based); none when null. */
        private val failSessionBeginAt: Int? = null,
    ) : StreamToggle.Transports {
        var sessionBegins = 0
            private set

        override val webEnabled = false
        override val rtspEnabled = false
        override val webActive = false
        override val rtspActive = false

        override fun ensureServerRunning(): Boolean = true
        override fun startWeb(): Boolean = true
        override fun stopWeb() = Unit
        override fun startRtsp(): Boolean = true
        override fun stopRtsp() = Unit
        override fun stopServer() = Unit

        override suspend fun beginSession() {
            sessionBegins++
            if (sessionBegins == failSessionBeginAt) throw IllegalStateException("foreground service denied")
        }

        override suspend fun endSession() = Unit
    }
}
