package com.raulshma.lenscast.streaming

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * The writer wiring the production graph relies on: `combine(webActive,
 * rtspActive)` lands on `journal.recordLiveOutputs(web, rtsp)` in that order,
 * so the journal file tracks the live outputs — and the first combined
 * emission is dropped, so a fresh process's all-off snapshot can never erase
 * the state the previous run recorded. Swapping the combine arms (web ↔
 * rtsp) is invisible in production until boot resume restores the wrong
 * output; the per-step journal assertions below make it fail here instead.
 */
class StreamStateJournalWriterTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun journal(): StreamStateJournal =
        StreamStateJournal(File(tmp.root, "streaming/stream_state.json"))

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `writer records each combined output pair and drops the first emission`() {
        val journal = journal()
        // The previous run's record: both outputs live. The writer's first
        // combined emission is the fresh process's (false, false) snapshot —
        // dropping it leaves this record standing.
        val previousRun = StreamStateJournal.State(web = true, rtsp = true, cameraBearing = true)
        journal.save(previousRun)

        val webActive = MutableStateFlow(false)
        val rtspActive = MutableStateFlow(false)
        // Unconfined: each flow assignment resumes the collector eagerly on
        // this thread, so every journal assertion below reads the write that
        // assignment caused — no scheduler drain to race.
        val scope = TestScope(UnconfinedTestDispatcher())
        StreamStateJournalWriter(journal, webActive, rtspActive, scope).start()
        try {
            // First emission dropped: the (false, false) startup snapshot did
            // not overwrite the previous run's record.
            assertEquals(previousRun, journal.load())

            webActive.value = true
            assertEquals(
                StreamStateJournal.State(web = true, rtsp = false, cameraBearing = true),
                journal.load(),
            )

            webActive.value = false
            rtspActive.value = true
            assertEquals(
                StreamStateJournal.State(web = false, rtsp = true, cameraBearing = true),
                journal.load(),
            )

            rtspActive.value = false
            assertEquals(StreamStateJournal.State(web = false, rtsp = false), journal.load())
        } finally {
            scope.cancel()
        }
    }
}
