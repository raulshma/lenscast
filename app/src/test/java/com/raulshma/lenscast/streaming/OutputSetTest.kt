package com.raulshma.lenscast.streaming

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The OutputSet gate matrix over fake [LiveOutput]s: the decisive web
 * short-circuit, the snapshot restore, the suspend/resume rules per output
 * (including RTMP's configured-URL gate input and the preserved SRT/WHIP
 * never-resume asymmetry), the pause/stop suspend clearing, and the roster
 * assembly. Registration mirrors production: WEB decisive; WEB/RTSP/RTMP
 * resume-on-enable.
 */
class OutputSetTest {

    /** A fake output: plain enabled flip (RtspOutput semantics) unless [stopOnDisable] mimics the push outputs' internal disable-stop. */
    private class FakeOutput(
        override val id: OutputId,
        var enabled: Boolean = true,
        var startSucceeds: Boolean = true,
        var connected: Int = 0,
        private val stopOnDisable: Boolean = false,
        private val onStart: (OutputId) -> Unit = {},
    ) : LiveOutput {
        private val activeFlow = MutableStateFlow(false)
        override val activeState: StateFlow<Boolean> = activeFlow

        var startCalls = 0
        var stopCalls = 0

        override fun isEnabled(): Boolean = enabled

        override fun setEnabled(on: Boolean): Boolean {
            val changed = enabled != on
            enabled = on
            if (changed && !on && stopOnDisable) activeFlow.value = false
            return changed
        }

        override fun isActive(): Boolean = activeFlow.value

        /** Arrangement helper: put the output live without a start call. */
        fun forceActive() {
            activeFlow.value = true
        }

        override fun start(): Boolean {
            startCalls++
            onStart(id)
            if (!startSucceeds) return false
            activeFlow.value = true
            return true
        }

        override fun stop() {
            stopCalls++
            activeFlow.value = false
        }

        override fun connectedCount(): Int = connected
    }

    private class Fixture(
        scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
    ) {
        val startOrder = mutableListOf<OutputId>()

        val web = FakeOutput(OutputId.WEB, onStart = { startOrder += it })
        val rtsp = FakeOutput(OutputId.RTSP, onStart = { startOrder += it })
        val rtmp = FakeOutput(OutputId.RTMP, stopOnDisable = true, onStart = { startOrder += it })
        val whip = FakeOutput(OutputId.WHIP, stopOnDisable = true, onStart = { startOrder += it })
        val srt = FakeOutput(OutputId.SRT, stopOnDisable = true, onStart = { startOrder += it })

        /** RTMP's gate-input provider fact: whether a push URL is configured. */
        var rtmpUrlConfigured = false

        val all: List<FakeOutput> = listOf(web, rtsp, rtmp, whip, srt)

        val set = OutputSet(
            outputs = all,
            decisive = setOf(OutputId.WEB),
            resumeOnEnable = setOf(OutputId.WEB, OutputId.RTSP, OutputId.RTMP),
            resumeGateExtra = mapOf(OutputId.RTMP to { rtmpUrlConfigured }),
            scope = scope,
        )
    }

    // ── startAllEnabled ──

    @Test
    fun `a web failure is decisive and short-circuits every later output`() {
        val f = Fixture()
        f.web.startSucceeds = false

        assertFalse(f.set.startAllEnabled())

        assertEquals(1, f.web.startCalls)
        assertEquals(0, f.rtsp.startCalls)
        assertEquals(0, f.rtmp.startCalls)
        assertEquals(0, f.whip.startCalls)
        assertEquals(0, f.srt.startCalls)
    }

    @Test
    fun `a non-decisive failure neither stops the ladder nor flips the verdict`() {
        val f = Fixture()
        f.rtsp.startSucceeds = false

        assertTrue(f.set.startAllEnabled())

        assertEquals(1, f.web.startCalls)
        assertEquals(1, f.rtsp.startCalls)
        assertEquals(1, f.rtmp.startCalls)
        assertEquals(1, f.whip.startCalls)
        assertEquals(1, f.srt.startCalls)
    }

    @Test
    fun `startAllEnabled starts in registration order and skips disabled outputs`() {
        val f = Fixture()
        f.rtsp.enabled = false

        assertTrue(f.set.startAllEnabled())

        assertEquals(
            listOf(OutputId.WEB, OutputId.RTMP, OutputId.WHIP, OutputId.SRT),
            f.startOrder,
        )
        assertEquals(0, f.rtsp.startCalls)
    }

    @Test
    fun `startAllEnabled with every output disabled answers false and starts nothing`() {
        val f = Fixture()
        f.all.forEach { it.enabled = false }

        assertFalse(f.set.startAllEnabled())
        f.all.forEach { assertEquals(0, it.startCalls) }
    }

    // ── by-id verbs ──

    @Test
    fun `start by id starts only the named output`() {
        val f = Fixture()

        assertTrue(f.set.start(OutputId.RTMP))

        assertEquals(1, f.rtmp.startCalls)
        assertTrue(f.rtmp.isActive())
        assertEquals(0, f.web.startCalls)
        assertEquals(0, f.rtsp.startCalls)
        assertEquals(0, f.whip.startCalls)
        assertEquals(0, f.srt.startCalls)
    }

    @Test
    fun `start by id answers the named output's own verdict`() {
        val f = Fixture()
        f.srt.startSucceeds = false

        assertFalse(f.set.start(OutputId.SRT))
        assertFalse(f.srt.isActive())
        assertEquals(0, f.web.startCalls)
        assertEquals(0, f.rtmp.startCalls)
    }

    @Test
    fun `stop by id stops only the named output`() {
        val f = Fixture()
        f.web.forceActive()
        f.rtmp.forceActive()
        f.srt.forceActive()

        f.set.stop(OutputId.RTMP)

        assertEquals(1, f.rtmp.stopCalls)
        assertFalse(f.rtmp.isActive())
        assertEquals(0, f.web.stopCalls)
        assertEquals(0, f.srt.stopCalls)
        assertTrue(f.web.isActive())
        assertTrue(f.srt.isActive())
    }

    @Test
    fun `connectedCount by id answers the named output's count`() {
        val f = Fixture()
        f.web.connected = 3
        f.rtmp.connected = 1
        f.srt.connected = 0

        assertEquals(3, f.set.connectedCount(OutputId.WEB))
        assertEquals(1, f.set.connectedCount(OutputId.RTMP))
        assertEquals(0, f.set.connectedCount(OutputId.SRT))
    }

    // ── snapshot / restore ──

    @Test
    fun `snapshot captures exactly the live outputs`() {
        val f = Fixture()
        f.web.forceActive()
        f.srt.forceActive()

        assertEquals(setOf(OutputId.WEB, OutputId.SRT), f.set.snapshot().live)
    }

    @Test
    fun `restore restarts only snapshot-live enabled dark outputs`() {
        val f = Fixture()
        f.web.forceActive()
        f.rtmp.forceActive()
        f.whip.forceActive()
        val snapshot = f.set.snapshot()

        // The disturbance: everything dark. RTMP is then disabled and WHIP
        // comes back on its own before the restore runs.
        f.all.forEach { it.stop() }
        f.all.forEach { it.startCalls = 0 }
        f.rtmp.enabled = false
        f.whip.forceActive()

        f.set.restore(snapshot)

        assertEquals(1, f.web.startCalls)
        assertEquals(0, f.rtsp.startCalls) // not in the snapshot
        assertEquals(0, f.rtmp.startCalls) // snapshot-live but disabled
        assertEquals(0, f.whip.startCalls) // snapshot-live but already back
        assertEquals(0, f.srt.startCalls) // not in the snapshot
        assertTrue(f.web.isActive())
    }

    @Test
    fun `restore does not short-circuit on a web failure`() {
        val f = Fixture()
        f.web.forceActive()
        f.rtsp.forceActive()
        val snapshot = f.set.snapshot()
        f.all.forEach { it.stop() }
        f.all.forEach { it.startCalls = 0 }
        f.web.startSucceeds = false

        f.set.restore(snapshot)

        assertEquals(1, f.web.startCalls)
        assertEquals(1, f.rtsp.startCalls)
    }

    // ── the enable gate matrix ──

    @Test
    fun `disabling a live web output suspends it and re-enabling resumes it`() {
        val f = Fixture()
        f.web.forceActive()

        f.set.setEnabled(OutputId.WEB, false)
        assertFalse(f.web.isEnabled())
        assertFalse(f.web.isActive())
        f.web.startCalls = 0

        f.set.setEnabled(OutputId.WEB, true)
        assertEquals(1, f.web.startCalls)
        assertTrue(f.web.isActive())
    }

    @Test
    fun `enabling web with no suspend and nothing live does not start it`() {
        val f = Fixture()
        f.web.enabled = false

        f.set.setEnabled(OutputId.WEB, true)

        assertEquals(0, f.web.startCalls)
        assertFalse(f.web.isActive())
    }

    @Test
    fun `enabling web while another output is live starts it even without a suspend`() {
        val f = Fixture()
        f.web.enabled = false
        f.rtsp.forceActive()

        f.set.setEnabled(OutputId.WEB, true)

        assertEquals(1, f.web.startCalls)
        assertTrue(f.web.isActive())
    }

    @Test
    fun `rtsp resumes from a suspend exactly like web`() {
        val f = Fixture()
        f.rtsp.forceActive()

        f.set.setEnabled(OutputId.RTSP, false)
        assertFalse(f.rtsp.isActive())
        f.rtsp.startCalls = 0

        f.set.setEnabled(OutputId.RTSP, true)
        assertEquals(1, f.rtsp.startCalls)
        assertTrue(f.rtsp.isActive())
    }

    @Test
    fun `rtsp resumes on the any-live branch exactly like web`() {
        val f = Fixture()
        f.rtsp.enabled = false
        f.whip.forceActive()

        f.set.setEnabled(OutputId.RTSP, true)

        assertEquals(1, f.rtsp.startCalls)
        assertTrue(f.rtsp.isActive())
    }

    @Test
    fun `rtmp suspend is captured before the push auto-stop on disable`() {
        val f = Fixture()
        f.rtmp.forceActive()

        // The fake mimics PushOutput: its setEnabled(false) stops internally,
        // so the set must read was-active BEFORE flipping the flag.
        f.set.setEnabled(OutputId.RTMP, false)
        assertFalse(f.rtmp.isActive())
        f.rtmp.startCalls = 0

        f.set.setEnabled(OutputId.RTMP, true)
        assertEquals(1, f.rtmp.startCalls)
        assertTrue(f.rtmp.isActive())
    }

    @Test
    fun `rtmp any-live resume requires a configured url`() {
        // Live peer + configured URL → resumes on enable.
        val liveConfigured = Fixture()
        liveConfigured.rtmp.enabled = false
        liveConfigured.whip.forceActive()
        liveConfigured.rtmpUrlConfigured = true
        liveConfigured.set.setEnabled(OutputId.RTMP, true)
        assertEquals(1, liveConfigured.rtmp.startCalls)

        // Live peer but blank URL → stays dark.
        val liveBlank = Fixture()
        liveBlank.rtmp.enabled = false
        liveBlank.whip.forceActive()
        liveBlank.rtmpUrlConfigured = false
        liveBlank.set.setEnabled(OutputId.RTMP, true)
        assertEquals(0, liveBlank.rtmp.startCalls)

        // Configured URL but nothing live → stays dark.
        val darkConfigured = Fixture()
        darkConfigured.rtmp.enabled = false
        darkConfigured.rtmpUrlConfigured = true
        darkConfigured.set.setEnabled(OutputId.RTMP, true)
        assertEquals(0, darkConfigured.rtmp.startCalls)
    }

    @Test
    fun `srt never resumes on enable - the preserved asymmetry`() {
        val f = Fixture()
        f.srt.forceActive()

        f.set.setEnabled(OutputId.SRT, false)
        assertFalse(f.srt.isActive())

        // Even with another output live, enabling SRT must not start it:
        // its old setter only ever stopped on disable.
        f.web.forceActive()
        f.srt.startCalls = 0
        f.set.setEnabled(OutputId.SRT, true)

        assertEquals(0, f.srt.startCalls)
        assertFalse(f.srt.isActive())
    }

    @Test
    fun `whip never resumes on enable - the preserved asymmetry`() {
        val f = Fixture()
        f.whip.forceActive()

        f.set.setEnabled(OutputId.WHIP, false)
        assertFalse(f.whip.isActive())

        f.rtsp.forceActive()
        f.whip.startCalls = 0
        f.set.setEnabled(OutputId.WHIP, true)

        assertEquals(0, f.whip.startCalls)
        assertFalse(f.whip.isActive())
    }

    @Test
    fun `an unchanged enable flag is a full no-op`() {
        val f = Fixture()
        f.rtsp.forceActive()

        // Already enabled: the any-live branch must not fire.
        f.set.setEnabled(OutputId.WEB, true)
        assertEquals(0, f.web.startCalls)

        // Already disabled: no stop is issued either.
        f.srt.enabled = false
        f.set.setEnabled(OutputId.SRT, false)
        assertEquals(0, f.srt.stopCalls)
    }

    // ── pause / stop suspend clearing ──

    @Test
    fun `pause clears the suspend ledger`() {
        val f = Fixture()
        f.web.forceActive()
        f.set.setEnabled(OutputId.WEB, false) // suspends web
        assertFalse(f.web.isActive())

        f.set.pauseAll()
        f.web.startCalls = 0

        // Nothing live and no suspend left: enabling must not resume.
        f.set.setEnabled(OutputId.WEB, true)
        assertEquals(0, f.web.startCalls)
        assertFalse(f.web.isActive())
    }

    @Test
    fun `stopAll clears the suspend ledger and stops every output`() {
        val f = Fixture()
        f.web.forceActive()
        f.rtsp.forceActive()
        f.set.setEnabled(OutputId.WEB, false) // suspends web, stops web

        f.set.stopAll()
        assertFalse(f.rtsp.isActive())
        assertFalse(f.web.isActive())
        f.web.startCalls = 0

        f.set.setEnabled(OutputId.WEB, true)
        assertEquals(0, f.web.startCalls)
        assertFalse(f.web.isActive())
    }

    @Test
    fun `pauseAll stops every output`() {
        val f = Fixture()
        f.all.forEach { it.forceActive() }

        f.set.pauseAll()

        f.all.forEach { assertFalse(it.isActive()) }
    }

    // ── roster + derived live state ──

    @Test
    fun `rosterCounts maps every output to its connected count`() {
        val f = Fixture()
        f.web.connected = 3
        f.rtsp.connected = 2
        f.rtmp.connected = 1
        f.whip.connected = 1
        f.srt.connected = 0

        assertEquals(
            mapOf(
                OutputId.WEB to 3,
                OutputId.RTSP to 2,
                OutputId.RTMP to 1,
                OutputId.WHIP to 1,
                OutputId.SRT to 0,
            ),
            f.set.rosterCounts(),
        )
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `activeStates flips per output and anyLive stays its OR`() {
        val f = Fixture(scope = TestScope(UnconfinedTestDispatcher()))

        // The initial inventory names every output, all dark.
        assertEquals(
            OutputId.entries.associateWith { false },
            f.set.activeStates.value,
        )
        assertFalse(f.set.anyLive.value)

        f.web.forceActive()
        assertEquals(
            OutputId.entries.associateWith { it == OutputId.WEB },
            f.set.activeStates.value,
        )
        assertTrue(f.set.anyLive.value)
        assertEquals(f.set.isAnyLive(), f.set.anyLive.value)

        f.rtmp.forceActive()
        assertTrue(f.set.activeStates.value.getValue(OutputId.WEB))
        assertTrue(f.set.activeStates.value.getValue(OutputId.RTMP))
        assertFalse(f.set.activeStates.value.getValue(OutputId.SRT))
        assertTrue(f.set.anyLive.value)

        // One output going dark leaves the inventory (and anyLive) standing
        // on the other — per-output flips, not a single shared bit.
        f.web.stop()
        assertFalse(f.set.activeStates.value.getValue(OutputId.WEB))
        assertTrue(f.set.activeStates.value.getValue(OutputId.RTMP))
        assertTrue(f.set.anyLive.value)
        assertEquals(f.set.isAnyLive(), f.set.anyLive.value)

        f.rtmp.stop()
        assertEquals(
            OutputId.entries.associateWith { false },
            f.set.activeStates.value,
        )
        assertFalse(f.set.anyLive.value)
        assertFalse(f.set.isAnyLive())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `anyLive follows the outputs active mirrors and isAnyLive reads synchronously`() {
        val f = Fixture(scope = TestScope(UnconfinedTestDispatcher()))
        assertFalse(f.set.anyLive.value)
        assertFalse(f.set.isAnyLive())

        f.web.forceActive()
        // The synchronous predicate answers at once; the unconfined flow on the same dispatch.
        assertTrue(f.set.isAnyLive())
        assertTrue(f.set.anyLive.value)

        f.web.stop()
        assertFalse(f.set.isAnyLive())
        assertFalse(f.set.anyLive.value)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `toggleLive follows the Toggle kinds only, never a push output`() {
        // The QS tile's toggle truth (TC-41-REG-16): a push-only session is
        // live but not toggle-live, so the tile tap starts beside it instead
        // of stopping a session it never started.
        val f = Fixture(scope = TestScope(UnconfinedTestDispatcher()))
        assertFalse(f.set.isToggleLive())

        f.rtmp.forceActive()
        assertTrue(f.set.isAnyLive())
        assertFalse(f.set.isToggleLive())

        f.whip.forceActive()
        f.srt.forceActive()
        assertFalse(f.set.isToggleLive())

        f.rtsp.forceActive()
        assertTrue(f.set.isToggleLive())

        f.rtsp.stop()
        assertFalse(f.set.isToggleLive())

        f.web.forceActive()
        assertTrue(f.set.isToggleLive())

        f.web.stop()
        assertFalse(f.set.isToggleLive())
        assertTrue(f.set.isAnyLive())
    }
}
