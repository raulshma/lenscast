package com.raulshma.lenscast.camera

import android.util.Range
import androidx.camera.core.Camera
import androidx.camera.core.SessionConfig
import androidx.camera.core.UseCase
import androidx.lifecycle.LifecycleOwner
import com.raulshma.lenscast.camera.model.BindChoreography
import com.raulshma.lenscast.camera.model.BindChoreography.SessionKind
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Pins the session bind executor's rung order and failure semantics over
 * recording fakes — the behaviour the two inline bind producers used to
 * carry untested (the ladder 5ad333c had to fix by hand): the STANDARD
 * plan's six rungs, the RECORDING plan's publish-free four, the failed
 * bind stopping the ladder, the lens-re-enumeration retry, and the
 * corrective-rebind abort. The plan data itself is pinned in
 * [BindChoreographyTest]; this pins its one interpretation.
 *
 * Robolectric only because the seams speak CameraX/Android types
 * ([Camera], [Range]); no framework behaviour is exercised — both fakes
 * are plain recording stands-ins ([CameraBinding] is the executor's only
 * CameraX surface, which is the point of the seam).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = CameraServiceTestApplication::class)
class SessionBindExecutorTest {

    private val events = ArrayList<String>()
    private val camera = mockk<Camera>(relaxed = true)
    private val owner = mockk<LifecycleOwner>(relaxed = true)

    private fun useCase() = mockk<UseCase>(relaxed = true)

    /** The recording [CameraBinding]: events plus a scriptable failure queue and fps-pass refusal. */
    private inner class FakeBinding : CameraBinding {
        /** Exceptions thrown by the next binds, in order — one per attempt, then binds succeed. */
        val failures = ArrayDeque<Exception>()

        /** When true, every session-fps bind is refused (the legacy pass still lands). */
        var refuseSessionFps = false

        var camerasAvailable = true

        var bindAttempts = 0
            private set

        override fun unbindAll() {
            events += "unbind"
        }

        override fun bind(owner: LifecycleOwner, useCases: List<UseCase>, sessionFps: Range<Int>?): Camera {
            bindAttempts++
            events += if (sessionFps != null) "bind(sessionFps)" else "bind(legacy)"
            failures.removeFirstOrNull()?.let { throw it }
            if (sessionFps != null && refuseSessionFps) {
                throw IllegalArgumentException("SessionConfig frame rate rejected")
            }
            return camera
        }

        override fun hasCameras(): Boolean = camerasAvailable
    }

    /** The recording [BindEffects]: events plus the standard bind's offered fps range. */
    private inner class FakeEffects(
        var ladder: List<List<UseCase>>,
        override var sessionFps: Range<Int>? = null,
        var correctiveOwed: Boolean = false,
    ) : BindEffects {
        var publishedOutcome: BindOutcome? = null
            private set

        var boundWriteBack: Boolean? = null
            private set

        var boundSessionFps: Range<Int>? = null
            private set

        override fun buildSession(kind: SessionKind): List<List<UseCase>> {
            events += "build($kind)"
            return ladder
        }

        override fun sessionDetaching() {
            events += "detach"
        }

        override fun sessionUnbound() {
            events += "unbound"
        }

        override fun sessionBound(camera: Camera, useCases: List<UseCase>, writeBack: Boolean, appliedSessionFps: Range<Int>?) {
            events += "bound"
            boundWriteBack = writeBack
            boundSessionFps = appliedSessionFps
        }

        override fun lensesEnumerated() {
            events += "enumerated"
        }

        override fun observationsAttached(camera: Camera) {
            events += "attach"
        }

        override fun capabilitiesRead(camera: Camera): Boolean {
            events += "read"
            return correctiveOwed
        }

        override fun postBindAppliesScheduled() {
            events += "schedule"
        }

        override fun published(outcome: BindOutcome) {
            publishedOutcome = outcome
            events += "publish($outcome)"
        }
    }

    private lateinit var binding: FakeBinding

    @Before
    fun setUp() {
        binding = FakeBinding()
    }

    private fun run(kind: SessionKind, effects: FakeEffects): Boolean =
        SessionBindExecutor { binding }.run(BindChoreography.sessionBindPlan(kind), owner, effects)

    @Test
    fun `the standard plan runs detach, unbind, bind, bound, attach, read, schedule, publish`() {
        val full = listOf(useCase(), useCase())
        val effects = FakeEffects(ladder = listOf(full), sessionFps = Range(30, 60))

        assertTrue(run(SessionKind.STANDARD, effects))

        assertEquals(
            listOf(
                "detach", "unbind", // the detach rung
                "build(STANDARD)", "unbind", "bind(sessionFps)", "bound",
                "attach", "read", "schedule", "publish(Bound)",
            ),
            events,
        )
        assertEquals(true, effects.boundWriteBack)
        assertEquals(Range(30, 60), effects.boundSessionFps)
        assertEquals(BindOutcome.Bound, effects.publishedOutcome)
    }

    @Test
    fun `the recording plan runs detach, bind, attach, schedule - and publishes nothing`() {
        val effects = FakeEffects(ladder = listOf(listOf(useCase())))

        assertTrue(run(SessionKind.RECORDING, effects))

        // No read rung, no publish rung — and no session-fps pass even
        // though the ladder could offer one: the plan carries passes=false.
        assertEquals(
            listOf("detach", "unbind", "build(RECORDING)", "unbind", "bind(legacy)", "bound", "attach", "schedule"),
            events,
        )
        assertEquals(false, effects.boundWriteBack)
        assertEquals(null, effects.publishedOutcome)
    }

    @Test
    fun `a refused session-fps pass falls back to the legacy bind for the full set before dropping a use case`() {
        binding.refuseSessionFps = true
        val full = listOf(useCase(), useCase())
        val smaller = listOf(full[0])
        val effects = FakeEffects(ladder = listOf(full, smaller), sessionFps = Range(30, 60))

        assertTrue(run(SessionKind.STANDARD, effects))

        // Full set at session-fps refused, full set legacy accepted — the
        // smaller combination is never attempted.
        assertEquals(2, binding.bindAttempts)
        assertEquals(null, effects.boundSessionFps)
        assertEquals(BindOutcome.Bound, effects.publishedOutcome)
    }

    @Test
    fun `a failed bind unbinds, publishes the failure, and stops the ladder`() {
        binding.failures += IllegalStateException("HAL refused")
        binding.failures += IllegalStateException("HAL refused")
        val effects = FakeEffects(ladder = listOf(listOf(useCase())), sessionFps = Range(30, 60))

        assertFalse(run(SessionKind.STANDARD, effects))

        // Both passes failed: unbound + Failed published, and no
        // attach/read/schedule/publish(Bound) rung ever ran.
        assertEquals(
            listOf(
                "detach", "unbind", "build(STANDARD)",
                "unbind", "bind(sessionFps)", "unbind", "bind(legacy)",
                "unbound", "publish(Failed(message=HAL refused))",
            ),
            events,
        )
        assertEquals(BindOutcome.Failed("HAL refused"), effects.publishedOutcome)
    }

    @Test
    fun `a failed recording bind unbinds and publishes nothing`() {
        binding.failures += IllegalStateException("HAL refused")
        val effects = FakeEffects(ladder = listOf(listOf(useCase())))

        assertFalse(run(SessionKind.RECORDING, effects))

        // D5: no PublishOutcome rung — the failure path unbinds silently,
        // exactly as the inline recording bind left the standing state.
        assertEquals(
            listOf("detach", "unbind", "build(RECORDING)", "unbind", "bind(legacy)", "unbound"),
            events,
        )
        assertEquals(null, effects.publishedOutcome)
    }

    @Test
    fun `a missing camera re-enumerates the lenses and walks the ladder once more`() {
        binding.failures += IllegalArgumentException("No available camera can be found")
        val effects = FakeEffects(ladder = listOf(listOf(useCase())), sessionFps = Range(30, 60))

        assertTrue(run(SessionKind.STANDARD, effects))

        // The No-available-camera abort ends the first pass at once; the
        // enumerated event marks the single retry before the bind lands.
        assertEquals(
            listOf(
                "detach", "unbind", "build(STANDARD)", "unbind", "bind(sessionFps)",
                "enumerated", "unbind", "bind(sessionFps)", "bound",
                "attach", "read", "schedule", "publish(Bound)",
            ),
            events,
        )
        assertEquals(2, binding.bindAttempts)
    }

    @Test
    fun `a missing camera with none available does not retry`() {
        binding.camerasAvailable = false
        binding.failures += IllegalArgumentException("No available camera can be found")
        val effects = FakeEffects(ladder = listOf(listOf(useCase())), sessionFps = Range(30, 60))

        assertFalse(run(SessionKind.STANDARD, effects))

        assertEquals(1, binding.bindAttempts)
        assertFalse("enumerated" in events)
        assertEquals(BindOutcome.Failed("No available camera can be found"), effects.publishedOutcome)
    }

    @Test
    fun `a corrective rebind owed aborts after the capability read - no schedule, no publish`() {
        val effects = FakeEffects(
            ladder = listOf(listOf(useCase())),
            sessionFps = Range(30, 60),
            correctiveOwed = true,
        )

        assertFalse(run(SessionKind.STANDARD, effects))

        // The session stays bound (no unbound event): the caller runs the
        // corrective rebind, whose own bind publishes the outcome.
        assertEquals(
            listOf(
                "detach", "unbind", "build(STANDARD)", "unbind", "bind(sessionFps)", "bound", "attach", "read",
            ),
            events,
        )
        assertEquals(null, effects.publishedOutcome)
    }

    @Test
    fun `no binding available runs nothing`() {
        val effects = FakeEffects(ladder = listOf(listOf(useCase())))

        assertFalse(SessionBindExecutor { null }.run(BindChoreography.sessionBindPlan(SessionKind.STANDARD), owner, effects))
        assertTrue(events.isEmpty())
    }

    @Test
    fun `an all-empty ladder fails without a bind attempt`() {
        val effects = FakeEffects(ladder = listOf(emptyList()), sessionFps = Range(30, 60))

        assertFalse(run(SessionKind.STANDARD, effects))

        assertEquals(0, binding.bindAttempts)
        assertEquals(
            BindOutcome.Failed("No compatible camera use case combination found"),
            effects.publishedOutcome,
        )
    }
}
