package com.raulshma.lenscast.core

import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * The keep-awake hold over a mockk [PowerManager] seam (plain JVM —
 * [android.util.Log] rides the unit-test default-values mode).
 *
 * The setting arrives as the store's placeholder-free flow: it has no value
 * until the disk read lands, and its first value is the persisted one. A
 * channel stands in for it — nothing is emitted until the test sends, so
 * "the read has not landed yet" is a state the test can hold open — and the
 * controller runs on the test scheduler, so every step is driven to
 * completion and nothing is checked on a timer.
 */
class KeepAwakeControllerTest {

    private val powerManager: PowerManager = mockk(relaxed = true)

    /**
     * The controller on a child scope of the test's, cancelled when the body
     * returns — its collector never completes on its own, and the test must
     * not wait for it.
     */
    private fun keepAwake(body: suspend TestScope.(KeepAwakeController, Channel<Boolean>) -> Unit) = runTest {
        val setting = Channel<Boolean>(Channel.UNLIMITED)
        val scope = CoroutineScope(coroutineContext + SupervisorJob(coroutineContext.job))
        try {
            body(KeepAwakeController(powerManager, scope), setting)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `the hold starts on the first value when it is on`() = keepAwake { controller, setting ->
        controller.start(setting.receiveAsFlow())
        advanceUntilIdle()
        setting.send(true)
        advanceUntilIdle()

        verify(exactly = 1) { powerManager.acquireKeepAwake() }
        verify(exactly = 0) { powerManager.releaseKeepAwake() }
    }

    @Test
    fun `nothing is held before the first value, and an off first value keeps it that way`() = keepAwake { controller, setting ->
        controller.start(setting.receiveAsFlow())
        advanceUntilIdle()

        // The disk read has not landed: no seed, no placeholder act.
        verify(exactly = 0) { powerManager.acquireKeepAwake() }
        verify(exactly = 0) { powerManager.releaseKeepAwake() }

        setting.send(false)
        advanceUntilIdle()
        verify(exactly = 0) { powerManager.acquireKeepAwake() }
        verify(exactly = 0) { powerManager.releaseKeepAwake() }
    }

    @Test
    fun `an off first value followed by on holds once`() = keepAwake { controller, setting ->
        controller.start(setting.receiveAsFlow())
        setting.send(false)
        advanceUntilIdle()
        setting.send(true)
        advanceUntilIdle()

        verify(exactly = 1) { powerManager.acquireKeepAwake() }
        verify(exactly = 0) { powerManager.releaseKeepAwake() }
    }

    @Test
    fun `toggling off releases and toggling back on re-acquires`() = keepAwake { controller, setting ->
        controller.start(setting.receiveAsFlow())
        setting.send(true)
        advanceUntilIdle()
        setting.send(false)
        advanceUntilIdle()
        verify(exactly = 1) { powerManager.releaseKeepAwake() }
        setting.send(true)
        advanceUntilIdle()

        verify(exactly = 2) { powerManager.acquireKeepAwake() }
        verify(exactly = 1) { powerManager.releaseKeepAwake() }
    }

    @Test
    fun `a repeated value is inert`() = keepAwake { controller, setting ->
        controller.start(setting.receiveAsFlow())
        setting.send(true)
        advanceUntilIdle()
        setting.send(true)
        advanceUntilIdle()

        verify(exactly = 1) { powerManager.acquireKeepAwake() }
        verify(exactly = 0) { powerManager.releaseKeepAwake() }
    }

    @Test
    fun `start is idempotent - a second call adds no collector`() = keepAwake { controller, setting ->
        val second = Channel<Boolean>(Channel.UNLIMITED)
        controller.start(setting.receiveAsFlow())
        controller.start(second.receiveAsFlow())
        setting.send(true)
        second.send(true)
        advanceUntilIdle()

        verify(exactly = 1) { powerManager.acquireKeepAwake() }
        verify(exactly = 0) { powerManager.releaseKeepAwake() }
    }
}
