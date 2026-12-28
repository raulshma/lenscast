package com.raulshma.lenscast.companion.console

import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.raulshma.lenscast.companion.client.LenscastApiClient
import com.raulshma.lenscast.companion.playback.DecodedFrame
import com.raulshma.lenscast.companion.playback.HlsSession
import com.raulshma.lenscast.companion.playback.MjpegPlayer
import com.raulshma.lenscast.companion.playback.MjpegState
import com.raulshma.lenscast.companion.playback.PlaybackRung
import com.raulshma.lenscast.companion.playback.PlayerLadder
import com.raulshma.lenscast.companion.playback.RetryBudget
import com.raulshma.lenscast.companion.playback.WhepState
import com.raulshma.lenscast.companion.playback.WhepViewer
import io.mockk.every
import io.mockk.mockk
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The playback controller's ladder choreography against fake rung
 * sessions (MockK viewers/players whose state flows the test drives),
 * on an Unconfined scope so a state emission runs the demote chain
 * synchronously on the test thread and every interleaving is asserted
 * on the recorded event order — no virtual clock, no sleeps. The
 * terminal-retry pause is a test gate: releasing it is the retry's fire
 * moment, so the generation fence is pinned deterministically.
 */
@RunWith(RobolectricTestRunner::class)
class ConsolePlaybackControllerTest {

    private val harnesses = mutableListOf<Harness>()

    @After
    fun tearDown() {
        harnesses.forEach { it.scope.cancel() }
    }

    private class FakeWhep(
        val id: Int,
        val viewer: WhepViewer,
        val stateFlow: MutableStateFlow<WhepState>,
    )

    private class FakeHls(
        val id: Int,
        val session: HlsSession,
        val player: ExoPlayer,
        val errorsFlow: MutableSharedFlow<Throwable>,
    ) {
        var playbackState: Int = Player.STATE_BUFFERING
        var isPlaying: Boolean = false

        /** The controller's phase listener, captured at addListener time. */
        var listener: Player.Listener? = null
    }

    private class FakeMjpeg(
        val id: Int,
        val player: MjpegPlayer,
        val stateFlow: MutableStateFlow<MjpegState>,
    )

    private inner class Harness {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val events = CopyOnWriteArrayList<String>()
        val wheps = mutableListOf<FakeWhep>()
        val hlsSessions = mutableListOf<FakeHls>()
        val mjpegs = mutableListOf<FakeMjpeg>()
        val pauses = mutableListOf<Long>()

        var isActive = true
        var client: LenscastApiClient? = mockk(relaxed = true)
        var pauseGate: CompletableDeferred<Unit>? = null
        var hlsFactoryFailure: Throwable? = null
        var hlsFactoryCalls = 0

        val ladder = PlayerLadder(start = PlaybackRung.WHEP, nowMs = { 0L })

        val controller = ConsolePlaybackController(
            ladder = ladder,
            whepFactory = { createWhep() },
            hlsFactory = { createHls() },
            mjpegFactory = { createMjpeg() },
            scope = scope,
            pauseMs = { ms ->
                pauses.add(ms)
                pauseGate?.await()
            },
            isActive = { isActive },
            clientResolver = { client },
        )

        init {
            harnesses.add(this)
        }

        private fun createWhep(): WhepViewer {
            val id = wheps.size + 1
            val stateFlow = MutableStateFlow<WhepState>(WhepState.Idle)
            val viewer = mockk<WhepViewer>()
            every { viewer.state } returns stateFlow
            every { viewer.start() } answers { events += "whep.start#$id"; Unit }
            every { viewer.stop() } answers { events += "whep.stop#$id"; Unit }
            every { viewer.detachRenderer() } answers { events += "whep.detach#$id"; Unit }
            wheps += FakeWhep(id, viewer, stateFlow)
            return viewer
        }

        private fun createHls(): HlsSession {
            hlsFactoryCalls++
            hlsFactoryFailure?.let { throw it }
            val id = hlsSessions.size + 1
            val errorsFlow = MutableSharedFlow<Throwable>(extraBufferCapacity = 8)
            val player = mockk<ExoPlayer>()
            val session = mockk<HlsSession>()
            val fake = FakeHls(id, session, player, errorsFlow)
            every { player.playbackState } answers { fake.playbackState }
            every { player.isPlaying } answers { fake.isPlaying }
            every { player.addListener(any()) } answers {
                fake.listener = firstArg()
                events += "hls.addListener#$id"; Unit
            }
            every { player.removeListener(any()) } answers {
                events += "hls.removeListener#$id"; Unit
            }
            every { session.player } returns player
            every { session.errors } returns errorsFlow.asSharedFlow()
            every { session.release() } answers { events += "hls.release#$id"; Unit }
            hlsSessions += fake
            return session
        }

        private fun createMjpeg(): MjpegPlayer {
            val id = mjpegs.size + 1
            val stateFlow = MutableStateFlow<MjpegState>(MjpegState.Idle)
            val frameFlow = MutableStateFlow<DecodedFrame?>(null)
            val player = mockk<MjpegPlayer>()
            every { player.state } returns stateFlow
            every { player.frame } returns frameFlow
            every { player.start() } answers { events += "mjpeg.start#$id"; Unit }
            every { player.stop() } answers { events += "mjpeg.stop#$id"; Unit }
            mjpegs += FakeMjpeg(id, player, stateFlow)
            return player
        }

        fun failCurrentWhep(reason: String) {
            wheps.last().stateFlow.value = WhepState.Failed(reason)
        }

        fun failCurrentHls(message: String) {
            check(hlsSessions.last().errorsFlow.tryEmit(IllegalStateException(message)))
        }

        fun failCurrentMjpeg(reason: String) {
            mjpegs.last().stateFlow.value = MjpegState.Failed(reason)
        }
    }

    @Test
    fun `explicit viewer modes retry only the selected transport`() {
        val h = Harness()
        h.pauseGate = CompletableDeferred()
        h.controller.start(PlaybackRung.WHEP)
        h.failCurrentWhep("offline")
        assertEquals(PlaybackRung.WHEP, h.controller.playback.value.rung)
        assertEquals(0, h.hlsFactoryCalls)
        h.controller.stopAll()
        h.controller.start(PlaybackRung.MJPEG)
        h.pauseGate?.complete(Unit)
        assertEquals(PlaybackRung.MJPEG, h.controller.playback.value.rung)
        assertEquals(1, h.wheps.size)
        assertEquals(1, h.mjpegs.size)
    }

    @Test
    fun `demote chain walks whep to hls to mjpeg and a failure burst collapses`() {
        val h = Harness()
        h.controller.start()
        assertEquals(PlaybackRung.WHEP, h.controller.playback.value.rung)
        assertEquals(listOf("whep.start#1"), h.events.toList())

        // The burst: a second failure emission on the already-demoted
        // viewer must not double-demote — its collector is cancelled (and
        // identity-guarded), so HLS is built exactly once.
        h.failCurrentWhep("whep boom")
        h.wheps.last().stateFlow.value = WhepState.Failed("whep boom again")

        assertEquals(1, h.hlsSessions.size)
        assertEquals(PlaybackRung.HLS, h.ladder.current)
        assertEquals(PlaybackRung.HLS, h.controller.playback.value.rung)

        h.failCurrentHls("hls boom")
        assertEquals(1, h.mjpegs.size)
        assertEquals(PlaybackRung.MJPEG, h.ladder.current)

        // The terminal rung schedules the slow auto-retry instead of demoting.
        h.pauseGate = CompletableDeferred()
        h.failCurrentMjpeg("mjpeg boom")
        assertEquals(listOf(RetryBudget.MAX_EXHAUSTED_RETRY_MS), h.pauses)
        assertEquals(PlaybackRung.MJPEG, h.ladder.current)
        assertEquals(1, h.mjpegs.size)

        // Every rung replaced so far was stopped exactly once, in ladder order.
        assertTrue("whep.stop#1" in h.events)
        assertTrue("hls.release#1" in h.events)
    }

    @Test
    fun `synchronous hls factory failure demotes onward to mjpeg`() {
        val h = Harness().apply { hlsFactoryFailure = IOException("no player") }
        h.controller.start()

        h.failCurrentWhep("whep boom")

        // The demote restart hit the throwing HLS factory with the gate
        // open (the nested-demote rule): the chain reached MJPEG instead
        // of stranding one rung short.
        assertEquals(1, h.hlsFactoryCalls)
        assertTrue(h.hlsSessions.isEmpty())
        assertEquals(1, h.mjpegs.size)
        assertEquals(PlaybackRung.MJPEG, h.controller.playback.value.rung)
        assertEquals("no player", h.controller.playback.value.failureReason)
    }

    @Test
    fun `terminal retry respects the generation after a mid-pause cycle`() {
        val h = Harness()
        h.controller.start()
        h.failCurrentWhep("whep boom")
        h.failCurrentHls("hls boom")

        h.pauseGate = CompletableDeferred()
        h.failCurrentMjpeg("mjpeg boom")
        assertEquals(listOf(RetryBudget.MAX_EXHAUSTED_RETRY_MS), h.pauses)

        // A user cycle mid-pause replaces playback (MJPEG wraps to WHEP and
        // every replacement bumps the generation the retry stamped).
        h.controller.cycle()
        assertEquals(PlaybackRung.WHEP, h.controller.playback.value.rung)
        assertEquals(2, h.wheps.size)

        h.pauseGate!!.complete(Unit)

        // The stale retry stood down: no second MJPEG session, the cycled
        // WHEP session is the one playing.
        assertEquals(1, h.mjpegs.size)
        assertEquals(PlaybackRung.WHEP, h.controller.playback.value.rung)
        assertEquals("whep.start#2", h.events.last())
    }

    @Test
    fun `terminal retry restarts the same rung and preserves the failure reason`() {
        val h = Harness()
        h.controller.start()
        h.failCurrentWhep("whep boom")
        h.failCurrentHls("hls boom")

        h.pauseGate = CompletableDeferred()
        h.failCurrentMjpeg("mjpeg boom")
        h.pauseGate!!.complete(Unit)

        assertEquals(2, h.mjpegs.size)
        assertTrue("mjpeg.stop#1" in h.events)
        assertTrue("mjpeg.start#2" in h.events)
        assertEquals(PlaybackRung.MJPEG, h.controller.playback.value.rung)
        assertEquals("mjpeg boom", h.controller.playback.value.failureReason)
        assertEquals(RungPhase.CONNECTING, h.controller.playback.value.phase)
    }

    @Test
    fun `HLS STATE_ENDED demotes like a failure`() {
        val h = Harness()
        h.controller.start()
        h.failCurrentWhep("whep boom")

        val hls = h.hlsSessions.last()
        assertSame(hls.player, h.controller.hlsPlayer.value)

        // READY + playing is LIVE (and clears the preserved WHEP reason)…
        hls.playbackState = Player.STATE_READY
        hls.isPlaying = true
        hls.listener!!.onIsPlayingChanged(true)
        assertEquals(RungPhase.LIVE, h.controller.playback.value.phase)
        assertNull(h.controller.playback.value.failureReason)

        // …but a clean STATE_ENDED is a dead rung: it demotes to MJPEG with
        // its reason preserved across the replacement.
        hls.playbackState = Player.STATE_ENDED
        hls.isPlaying = false
        hls.listener!!.onPlaybackStateChanged(Player.STATE_ENDED)

        assertEquals(PlaybackRung.MJPEG, h.controller.playback.value.rung)
        assertEquals("HLS stream ended", h.controller.playback.value.failureReason)
        assertEquals(1, h.mjpegs.size)
        assertTrue("hls.release#1" in h.events)
    }

    @Test
    fun `failure reason is preserved across demoted replacements until LIVE clears it`() {
        val h = Harness()
        h.controller.start()
        h.failCurrentWhep("whep boom")

        // The fallback's CONNECTING beats keep showing why the ladder fell.
        assertEquals(PlaybackRung.HLS, h.controller.playback.value.rung)
        assertEquals(RungPhase.CONNECTING, h.controller.playback.value.phase)
        assertEquals("whep boom", h.controller.playback.value.failureReason)

        h.failCurrentHls("hls boom")
        assertEquals(PlaybackRung.MJPEG, h.controller.playback.value.rung)
        assertEquals("hls boom", h.controller.playback.value.failureReason)

        h.mjpegs.last().stateFlow.value = MjpegState.Live
        assertEquals(RungPhase.LIVE, h.controller.playback.value.phase)
        assertNull(h.controller.playback.value.failureReason)
    }

    @Test
    fun `stopRungs release order is whep stop, hls listener-remove then release, mjpeg stop`() {
        val h = Harness()
        h.controller.start()
        h.controller.cycle() // WHEP -> HLS (stops whep#1)
        h.controller.cycle() // HLS -> MJPEG (removes + releases hls#1)
        h.controller.stopAll() // stops mjpeg#1

        val releases = h.events.filter { it.contains("stop") || it.contains("removeListener") || it.contains("release") }
        assertEquals(
            listOf("whep.stop#1", "hls.removeListener#1", "hls.release#1", "mjpeg.stop#1"),
            releases,
        )
        assertNull(h.controller.hlsPlayer.value)
        assertNull(h.controller.whepViewer.value)
    }

    @Test
    fun `detachWhepSurface detaches only the active whep viewer`() {
        val h = Harness()
        h.controller.start()
        h.controller.detachWhepSurface()
        assertEquals(listOf("whep.start#1", "whep.detach#1"), h.events.toList())

        h.controller.cycle() // -> HLS; whep#1 is stopped by the replacement
        h.controller.detachWhepSurface()
        assertEquals(1, h.events.count { it == "whep.detach#1" })
    }
}
