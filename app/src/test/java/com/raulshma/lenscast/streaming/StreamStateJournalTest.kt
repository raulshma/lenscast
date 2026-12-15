package com.raulshma.lenscast.streaming

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class StreamStateJournalTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun journal(): StreamStateJournal =
        StreamStateJournal(File(tmp.root, "streaming/stream_state.json"))

    @Test
    fun `missing file loads all-off state`() {
        assertEquals(StreamStateJournal.State(), journal().load())
    }

    @Test
    fun `save and load round-trips both outputs`() {
        val state = StreamStateJournal.State(web = true, rtsp = true)
        val target = journal()
        target.save(state)
        assertEquals(state, target.load())
    }

    @Test
    fun `save overwrites the previous state`() {
        val target = journal()
        target.save(StreamStateJournal.State(web = true, rtsp = true))
        target.save(StreamStateJournal.State(web = false, rtsp = true))
        assertEquals(StreamStateJournal.State(web = false, rtsp = true), target.load())
    }

    @Test
    fun `corrupt file falls back to all-off state`() {
        val file = File(tmp.root, "streaming/stream_state.json")
        file.parentFile.mkdirs()
        file.writeText("{not json")
        assertEquals(StreamStateJournal.State(), journal().load())
    }

    @Test
    fun `anyLive tracks whether an output was recorded`() {
        assertEquals(false, StreamStateJournal.State().anyLive)
        assertEquals(true, StreamStateJournal.State(web = true).anyLive)
        assertEquals(true, StreamStateJournal.State(rtsp = true).anyLive)
    }

    // ── the user-stopped intent flag (onTaskRemoved's record) ──

    @Test
    fun `legacy json without the flag loads userStopped false`() {
        val file = File(tmp.root, "streaming/stream_state.json")
        file.parentFile.mkdirs()
        file.writeText("""{"web":true,"rtsp":false}""")
        assertEquals(false, journal().load().userStopped)
    }

    @Test
    fun `markUserStopped persists the flag beside the recorded outputs`() {
        val target = journal()
        target.save(StreamStateJournal.State(web = true, rtsp = true))
        target.markUserStopped()
        assertEquals(StreamStateJournal.State(web = true, rtsp = true, userStopped = true), target.load())
    }

    @Test
    fun `clearUserStopped spends the flag and keeps the outputs`() {
        val target = journal()
        target.markUserStopped()
        target.clearUserStopped()
        assertEquals(StreamStateJournal.State(userStopped = false), target.load())
    }

    @Test
    fun `recordLiveOutputs clears the flag when an output goes live again`() {
        // The next explicit start supersedes the swipe-kill intent.
        val target = journal()
        target.markUserStopped()
        target.recordLiveOutputs(web = true, rtsp = false)
        assertEquals(
            StreamStateJournal.State(web = true, rtsp = false, userStopped = false, cameraBearing = true),
            target.load(),
        )
    }

    @Test
    fun `recordLiveOutputs preserves a fresh flag when nothing goes live`() {
        // The swipe-kill's own flow transition (outputs dying with the OEM
        // kill) must not erase the flag it just wrote.
        val target = journal()
        target.markUserStopped()
        target.recordLiveOutputs(web = false, rtsp = false)
        assertEquals(StreamStateJournal.State(userStopped = true), target.load())
    }

    @Test
    fun `recordLiveOutputs never resurrects a spent flag on a plain stop`() {
        val target = journal()
        target.recordLiveOutputs(web = true, rtsp = true)
        target.recordLiveOutputs(web = false, rtsp = false)
        assertEquals(StreamStateJournal.State(userStopped = false), target.load())
    }

    @Test
    fun `consumeUserStoppedForBoot returns the as-stood snapshot and spends the flag`() {
        // The consumption's two halves: the snapshot the boot verdict judges
        // still carries the kill (decide must honor it), while the persisted
        // copy spends it — the flag gates exactly one boot.
        val target = journal()
        target.save(StreamStateJournal.State(web = true, rtsp = true))
        target.markUserStopped()

        val judged = target.consumeUserStoppedForBoot()

        assertEquals(StreamStateJournal.State(web = true, rtsp = true, userStopped = true), judged)
        assertEquals(StreamStateJournal.State(web = true, rtsp = true), target.load())
    }

    @Test
    fun `consumeUserStoppedForBoot without the flag changes nothing`() {
        val target = journal()
        target.save(StreamStateJournal.State(web = true, rtsp = false))

        val judged = target.consumeUserStoppedForBoot()

        assertEquals(StreamStateJournal.State(web = true, rtsp = false), judged)
        assertEquals(StreamStateJournal.State(web = true, rtsp = false), target.load())
    }

    @Test
    fun `peekUserStopped reads the flag without spending it`() {
        // The heartbeat's fire-time guard: a peek must leave the flag for the
        // boot path (the one consumption) and the next live output.
        val target = journal()
        target.markUserStopped()
        assertEquals(true, target.peekUserStopped())
        assertEquals(true, target.consumeUserStoppedForBoot().userStopped)
        assertEquals(false, target.peekUserStopped())
    }

    @Test
    fun `consumeUserStoppedForBoot preserves the camera-bearing witness in the judged snapshot`() {
        val target = journal()
        target.recordLiveOutputs(web = false, rtsp = true)
        target.markUserStopped()

        val judged = target.consumeUserStoppedForBoot()

        assertEquals(StreamStateJournal.State(web = false, rtsp = true, userStopped = true, cameraBearing = true), judged)
    }

    // ── the FSI-resume prompted marker (blueprint P1 item 11) ──

    @Test
    fun `legacy json without the marker loads fsiResumePrompted false`() {
        val file = File(tmp.root, "streaming/stream_state.json")
        file.parentFile.mkdirs()
        file.writeText("""{"web":true,"rtsp":false}""")
        assertEquals(false, journal().load().fsiResumePrompted)
    }

    @Test
    fun `markFsiResumePrompted persists the marker beside the recorded outputs`() {
        val target = journal()
        target.save(StreamStateJournal.State(web = true, rtsp = false))
        target.markFsiResumePrompted()
        assertEquals(
            StreamStateJournal.State(web = true, rtsp = false, fsiResumePrompted = true),
            target.load(),
        )
    }

    @Test
    fun `recordLiveOutputs preserves the marker when an output goes live again`() {
        // A relaunched output goes live the moment its session starts, but
        // its camera bind can be policy-denied in that state — clearing the
        // marker on liveness spent the once-per-death debounce on exactly
        // the denied bind the prompt exists to recover. The marker clears
        // only on observed camera recovery (clearFsiResumePrompted).
        val target = journal()
        target.markFsiResumePrompted()
        target.recordLiveOutputs(web = true, rtsp = false)
        assertEquals(
            StreamStateJournal.State(web = true, rtsp = false, fsiResumePrompted = true, cameraBearing = true),
            target.load(),
        )
    }

    @Test
    fun `clearFsiResumePrompted clears only the marker, beside the recorded outputs`() {
        val target = journal()
        target.save(StreamStateJournal.State(web = true, rtsp = false, fsiResumePrompted = true, cameraBearing = true))
        target.clearFsiResumePrompted()
        assertEquals(
            StreamStateJournal.State(web = true, rtsp = false, fsiResumePrompted = false, cameraBearing = true),
            target.load(),
        )
        // Idempotent: a recovery collector firing with no marker standing
        // changes nothing.
        target.clearFsiResumePrompted()
        assertEquals(
            StreamStateJournal.State(web = true, rtsp = false, fsiResumePrompted = false, cameraBearing = true),
            target.load(),
        )
    }

    @Test
    fun `recordLiveOutputs preserves a fresh marker when nothing goes live`() {
        // The prompt fired but the recovery never came: the marker must
        // stand, or the heartbeat cadence would re-prompt every 15 minutes.
        val target = journal()
        target.markFsiResumePrompted()
        target.recordLiveOutputs(web = false, rtsp = false)
        assertEquals(StreamStateJournal.State(fsiResumePrompted = true), target.load())
    }

    // ── the camera-bearing witness (fix C: distinguish, keep firing) ──

    @Test
    fun `recordLiveOutputs writes the camera-bearing witness as the liveness equivalence`() {
        // Today EVERY live output binds the camera (both StreamToggle kinds
        // run the session's camera bind, and so does the push ladder), so
        // the witness mirrors the OR of the recorded outputs — a web-only
        // record stays camera-bearing and the FSI prompt still fires for it.
        // The field exists so a future non-camera output kind can clear it
        // without another shape change.
        val target = journal()
        target.recordLiveOutputs(web = true, rtsp = false)
        assertEquals(true, target.load().cameraBearing)
        target.recordLiveOutputs(web = false, rtsp = true)
        assertEquals(true, target.load().cameraBearing)
        target.recordLiveOutputs(web = true, rtsp = true)
        assertEquals(true, target.load().cameraBearing)
        target.recordLiveOutputs(web = false, rtsp = false)
        assertEquals(false, target.load().cameraBearing)
    }

    @Test
    fun `legacy json without the witness loads cameraBearing false`() {
        val file = File(tmp.root, "streaming/stream_state.json")
        file.parentFile.mkdirs()
        file.writeText("""{"web":true,"rtsp":false}""")
        assertEquals(false, journal().load().cameraBearing)
    }

    @Test
    fun `the flag markers preserve the camera-bearing witness`() {
        val target = journal()
        target.recordLiveOutputs(web = false, rtsp = true)
        target.markUserStopped()
        assertEquals(true, target.load().cameraBearing)
        target.markFsiResumePrompted()
        assertEquals(true, target.load().cameraBearing)
        target.clearUserStopped()
        assertEquals(true, target.load().cameraBearing)
    }

    // ── the push outputs (issue #41): on the same last-live record ──

    @Test
    fun `push outputs round-trip and pushLive names exactly the live ones`() {
        val state = StreamStateJournal.State(web = true, rtmp = true, srt = true)
        val target = journal()
        target.save(state)
        assertEquals(state, target.load())
        assertEquals(setOf(OutputId.RTMP, OutputId.SRT), target.load().pushLive)
        assertEquals(emptySet<OutputId>(), StreamStateJournal.State().pushLive)
    }

    @Test
    fun `a push-only record is output-live without any toggle kind live`() {
        val pushOnly = StreamStateJournal.State(whip = true)
        assertEquals(false, pushOnly.anyLive)
        assertEquals(true, pushOnly.anyOutputLive)
        assertEquals(true, StreamStateJournal.State(web = true).anyOutputLive)
        assertEquals(false, StreamStateJournal.State().anyOutputLive)
    }

    @Test
    fun `legacy json without the push outputs loads them as not live`() {
        val file = File(tmp.root, "streaming/stream_state.json")
        file.parentFile.mkdirs()
        file.writeText("""{"web":true,"rtsp":false,"userStopped":false,"fsiResumePrompted":false,"cameraBearing":true}""")
        assertEquals(StreamStateJournal.State(web = true, cameraBearing = true), journal().load())
    }

    @Test
    fun `recordLiveOutputs records a push output alone as live and camera-bearing`() {
        // A push output binds the camera through the session too, and an
        // explicit push start supersedes the swipe-kill intent like any
        // other. The prompted marker stands, though: it clears only on
        // observed camera recovery, never on liveness.
        val target = journal()
        target.markUserStopped()
        target.markFsiResumePrompted()
        target.recordLiveOutputs(web = false, rtsp = false, rtmp = true)
        assertEquals(StreamStateJournal.State(rtmp = true, fsiResumePrompted = true, cameraBearing = true), target.load())
    }

    @Test
    fun `an observation that leaves a push output dark clears its record`() {
        // The record is the observation: a push that stopped is not live,
        // and the next resume must not bring it back.
        val target = journal()
        target.save(StreamStateJournal.State(web = true, rtmp = true, whip = true, cameraBearing = true))
        target.recordLiveOutputs(web = true, rtsp = false, whip = true)
        assertEquals(StreamStateJournal.State(web = true, whip = true, cameraBearing = true), target.load())
    }
}
