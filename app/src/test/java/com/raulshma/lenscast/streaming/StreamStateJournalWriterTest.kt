package com.raulshma.lenscast.streaming

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * The writer wiring the production graph relies on: each output's entry in
 * the liveness inventory (`outputActiveStates`, keyed by [OutputId]) lands
 * in its own journal field through `journal.recordLiveOutputs(...)`, so the
 * journal file tracks the live outputs — and the first emission is dropped,
 * so a fresh process's all-off snapshot can never erase the state the
 * previous run recorded. Swapping two entries (web ↔ rtsp, rtmp ↔ whip) is
 * invisible in production until a resume restores the wrong output; the
 * per-step journal assertions below make it fail here instead.
 */
class StreamStateJournalWriterTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun journal(): StreamStateJournal =
        StreamStateJournal(File(tmp.root, "streaming/stream_state.json"))

    /** The manager's liveness inventory shape: every output keyed by id, true for the live ones. */
    private fun states(vararg live: OutputId): Map<OutputId, Boolean> =
        OutputId.entries.associateWith { it in live }

    /** A writer whose camera-access fact stays shut unless the test drives it open. */
    private fun newWriter(
        journal: StreamStateJournal,
        outputStates: MutableStateFlow<Map<OutputId, Boolean>>,
        scope: TestScope,
        cameraAccess: MutableStateFlow<Boolean> = MutableStateFlow(false),
    ): StreamStateJournalWriter = StreamStateJournalWriter(journal, outputStates, scope, cameraAccess)

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `writer records each output in its own journal field and drops the first emission`() {
        val journal = journal()
        // The previous run's record: both toggle kinds live. The writer's
        // first emission is the fresh process's all-off snapshot — dropping
        // it leaves this record standing.
        val previousRun = StreamStateJournal.State(web = true, rtsp = true, cameraBearing = true)
        journal.save(previousRun)

        val outputStates = MutableStateFlow(states())
        // Unconfined: each flow assignment resumes the collector eagerly on
        // this thread, so every journal assertion below reads the write that
        // assignment caused — no scheduler drain to race.
        val scope = TestScope(UnconfinedTestDispatcher())
        try {
            newWriter(journal, outputStates, scope).start()

            // First emission dropped: the all-off startup snapshot did not
            // overwrite the previous run's record.
            assertEquals(previousRun, journal.load())

            outputStates.value = states(OutputId.WEB)
            assertEquals(
                StreamStateJournal.State(web = true, cameraBearing = true),
                journal.load(),
            )

            outputStates.value = states(OutputId.RTSP)
            assertEquals(
                StreamStateJournal.State(rtsp = true, cameraBearing = true),
                journal.load(),
            )

            // The push outputs (issue #41), each in its own field.
            outputStates.value = states(OutputId.RTMP)
            assertEquals(
                StreamStateJournal.State(rtmp = true, cameraBearing = true),
                journal.load(),
            )
            outputStates.value = states(OutputId.WHIP)
            assertEquals(
                StreamStateJournal.State(whip = true, cameraBearing = true),
                journal.load(),
            )
            outputStates.value = states(OutputId.SRT)
            assertEquals(
                StreamStateJournal.State(srt = true, cameraBearing = true),
                journal.load(),
            )
            outputStates.value = states(OutputId.WEB, OutputId.RTSP, OutputId.RTMP, OutputId.WHIP, OutputId.SRT)
            assertEquals(
                StreamStateJournal.State(web = true, rtsp = true, rtmp = true, whip = true, srt = true, cameraBearing = true),
                journal.load(),
            )

            // A plain stop is still a stop: every output dark records all-off.
            outputStates.value = states()
            assertEquals(StreamStateJournal.State(), journal.load())
        } finally {
            scope.cancel()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `a held writer leaves the record standing through the restart teardown's all-off transition`() {
        val journal = journal()
        val outputStates = MutableStateFlow(states(OutputId.WEB, OutputId.RTMP, OutputId.WHIP))
        val scope = TestScope(UnconfinedTestDispatcher())
        try {
            val writer = newWriter(journal, outputStates, scope)
            writer.start()

            // Before the hold, transitions record as always.
            outputStates.value = states(OutputId.WEB, OutputId.RTMP)
            val asLeftLive = StreamStateJournal.State(web = true, rtmp = true, cameraBearing = true)
            assertEquals(asLeftLive, journal.load())

            // The restart is scheduled: its quit ladder takes every output
            // down, and that must not read as "the user stopped everything".
            writer.hold()
            outputStates.value = states()
            assertEquals(asLeftLive, journal.load())

            // Nothing after the hold reaches the journal either.
            outputStates.value = states(OutputId.SRT)
            assertEquals(asLeftLive, journal.load())
        } finally {
            scope.cancel()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `a writer held across a soft restart keeps the record the ladder began on and records again afterwards`() {
        val journal = journal()
        val outputStates = MutableStateFlow(states(OutputId.WEB, OutputId.RTSP, OutputId.RTMP))
        val scope = TestScope(UnconfinedTestDispatcher())
        try {
            val asLeftLive = StreamStateJournal.State(web = true, rtsp = true, rtmp = true, cameraBearing = true)
            journal.save(asLeftLive)
            val writer = newWriter(journal, outputStates, scope)
            writer.start()

            runBlocking {
                writer.holdAcross {
                    // The ladder's stop step darkens every output…
                    outputStates.value = states()
                    assertEquals(asLeftLive, journal.load())
                    // …and its start step runs them back up: neither is a transition.
                    outputStates.value = states(OutputId.WEB, OutputId.RTSP, OutputId.RTMP)
                    assertEquals(asLeftLive, journal.load())
                }
            }

            // The process survives a soft restart: the user's next stop is still a stop.
            outputStates.value = states(OutputId.WEB, OutputId.RTSP)
            assertEquals(
                StreamStateJournal.State(web = true, rtsp = true, cameraBearing = true),
                journal.load(),
            )
        } finally {
            scope.cancel()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `the hold across a ladder is released however the ladder ends, and the restart hold outlives it`() {
        val journal = journal()
        val outputStates = MutableStateFlow(states(OutputId.RTMP))
        val scope = TestScope(UnconfinedTestDispatcher())
        try {
            val rtmpLive = StreamStateJournal.State(rtmp = true, cameraBearing = true)
            journal.save(rtmpLive)
            val writer = newWriter(journal, outputStates, scope)
            writer.start()

            runBlocking {
                // A ladder whose step throws.
                assertTrue(runCatching { writer.holdAcross { error("a failed ladder step") } }.isFailure)
                outputStates.value = states()
                assertEquals("a failed ladder must not leave the record frozen", StreamStateJournal.State(), journal.load())

                // A ladder cancelled mid-run.
                outputStates.value = states(OutputId.RTMP)
                val cancelled = launch(start = CoroutineStart.UNDISPATCHED) { writer.holdAcross { awaitCancellation() } }
                outputStates.value = states()
                assertEquals("a standing ladder holds the record", rtmpLive, journal.load())
                cancelled.cancelAndJoin()
                outputStates.value = states(OutputId.WHIP)
                assertEquals(
                    "a cancelled ladder must not leave the record frozen",
                    StreamStateJournal.State(whip = true, cameraBearing = true),
                    journal.load(),
                )
            }

            // The deep restart scheduled inside a ladder holds for good, as it does anywhere else.
            val whipLive = StreamStateJournal.State(whip = true, cameraBearing = true)
            runBlocking { writer.holdAcross { writer.hold() } }
            outputStates.value = states()
            assertEquals(whipLive, journal.load())
        } finally {
            scope.cancel()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `the writer clears the prompted marker only when camera access is observed open`() {
        val journal = journal()
        journal.save(StreamStateJournal.State(fsiResumePrompted = true))
        val outputStates = MutableStateFlow(states())
        val cameraAccess = MutableStateFlow(false)
        val scope = TestScope(UnconfinedTestDispatcher())
        try {
            newWriter(journal, outputStates, scope, cameraAccess).start()

            // The relaunched output goes live (its session started) while
            // the camera access stays shut — the policy-denied bind. The
            // marker must STAND: clearing on liveness would spend the death
            // event's one prompt on a camera that never came back.
            outputStates.value = states(OutputId.WEB)
            assertEquals(
                StreamStateJournal.State(web = true, fsiResumePrompted = true, cameraBearing = true),
                journal.load(),
            )

            // Camera access observed open: the recovery clears the marker
            // (and only the marker) — the NEXT death may prompt again.
            cameraAccess.value = true
            assertEquals(
                StreamStateJournal.State(web = true, fsiResumePrompted = false, cameraBearing = true),
                journal.load(),
            )

            // Access closing again does not resurrect the marker, and a
            // second recovery with nothing standing changes nothing.
            cameraAccess.value = false
            cameraAccess.value = true
            assertEquals(
                StreamStateJournal.State(web = true, fsiResumePrompted = false, cameraBearing = true),
                journal.load(),
            )
        } finally {
            scope.cancel()
        }
    }
}
