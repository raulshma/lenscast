package com.raulshma.lenscast.companion.console

import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * The [Lane] race pins, driven against deferred dials so the interleavings
 * are exact (the MockWebServer-level pin of the same race through
 * [RemoteCaptureSource] lives in RemoteCaptureSourceTest):
 *
 * - a poll response that lands after a command completes is rejected by
 *   the generation stamp and never overwrites the command's truth;
 * - the command refresh dials WHILE HOLDING the publish mutex — a poll
 *   whose dial finished during that hold cannot publish until the refresh
 *   has landed;
 * - the generation bumps only on the completed-command path (after the
 *   command call, before the refresh dial): a failed command call, a
 *   failed poll, and a failed refresh each leave their distinct marks;
 * - cancellation propagates out of every dial shape.
 *
 * Plain JUnit, real threads — the lane is pure coroutines, no Android API.
 */
class RemoteCaptureLaneTest {

    @Test
    fun `a delayed poll landing after a command completes does not overwrite the command truth`() =
        runBlocking {
            val published = AtomicReference<String?>("initial")
            val lane = Lane<String> { published.set(it) }
            lane.fetchStaleGuarded(call = { "initial" })
            assertEquals(0L, lane.currentGeneration())

            // The pre-command poll: stamped at generation 0, dial in flight.
            val staleGate = CompletableDeferred<Unit>()
            val staleEntered = CompletableDeferred<Unit>()
            val stalePoll = async {
                lane.fetchStaleGuarded(call = {
                    staleEntered.complete(Unit)
                    staleGate.await()
                    "stale-pre-command"
                })
            }
            staleEntered.await()

            // The command completes while the poll is in flight: bump + refresh publish.
            lane.command(call = { }, refresh = { "command-truth" })
            assertEquals("command-truth", published.get())
            assertEquals(1L, lane.currentGeneration())

            // The stale answer lands now — stamp 0 != generation 1, so it rejects.
            staleGate.complete(Unit)
            stalePoll.await()
            assertEquals("command-truth", published.get())
            assertEquals(1L, lane.currentGeneration())
        }

    @Test
    fun `the command refresh dials under the publish mutex so a finished poll cannot publish mid-refresh`() =
        runBlocking {
            val events = CopyOnWriteArrayList<String>()
            val lane = Lane<String> { events.add(it) }

            // The command's refresh dial blocks INSIDE publishNow's mutex hold.
            val refreshGate = CompletableDeferred<Unit>()
            val refreshEntered = CompletableDeferred<Unit>()
            val commandJob = async {
                lane.command(
                    call = { },
                    refresh = {
                        refreshEntered.complete(Unit)
                        refreshGate.await()
                        "command"
                    },
                )
            }
            refreshEntered.await()

            // A poll dials (outside the lock) and finishes while the refresh
            // is still in flight. It stamped after the bump, so its answer
            // is fresh — but it must still wait for the mutex: no publish
            // may land while the refresh dial holds it. If the refresh dial
            // ever moved outside the lock, "poll" would appear here.
            val pollDialed = CompletableDeferred<Unit>()
            val pollJob = async {
                lane.fetchStaleGuarded(call = {
                    pollDialed.complete(Unit)
                    "poll"
                })
            }
            pollDialed.await()
            delay(200) // ample for the poll to reach its publish attempt
            assertTrue("poll published during the refresh dial: $events", events.isEmpty())

            refreshGate.complete(Unit)
            commandJob.await()
            pollJob.await()
            // The refresh publishes first (under the held mutex); the poll's
            // post-bump answer then publishes after it — the original order.
            assertEquals(listOf("command", "poll"), events.toList())
            assertEquals(1L, lane.currentGeneration())
        }

    @Test
    fun `the generation bumps only on the completed-command path`() = runBlocking {
        val published = AtomicReference<String?>()
        val lane = Lane<String> { published.set(it) }
        val generations = mutableListOf<Long>()

        // A landed poll publishes but never bumps.
        lane.fetchStaleGuarded(call = { "a" })
        generations += lane.currentGeneration()
        assertEquals("a", published.get())

        // A failed command call bumps nothing, publishes nothing, and never dials the refresh.
        val refreshDials = AtomicInteger(0)
        lane.command(
            call = { throw IOException("command lost") },
            refresh = { refreshDials.incrementAndGet(); "x" },
        )
        generations += lane.currentGeneration()
        assertEquals("a", published.get())
        assertEquals(0, refreshDials.get())

        // A completed command whose refresh dial fails: the bump (before the
        // dial) stands, the last truth is kept.
        lane.command(
            call = { },
            refresh = { throw IOException("refresh lost") },
        )
        generations += lane.currentGeneration()
        assertEquals("a", published.get())

        // A completed command with a landed refresh bumps again and publishes.
        lane.command(call = { }, refresh = { "b" })
        generations += lane.currentGeneration()
        assertEquals("b", published.get())

        // A failed poll swallows and changes nothing; the next landed poll publishes, still no bump.
        lane.fetchStaleGuarded(call = { throw IOException("poll lost") })
        assertEquals("b", published.get())
        lane.fetchStaleGuarded(call = { "c" })
        generations += lane.currentGeneration()
        assertEquals("c", published.get())

        // Monotonic, and bumped exactly twice: the two completed commands.
        assertEquals(listOf(0L, 0L, 1L, 2L, 2L), generations)
        assertTrue(generations.zipWithNext().all { (a, b) -> b >= a })
    }

    @Test
    fun `cancellation propagates from poll and command dials and bumps nothing on the call path`() =
        runBlocking {
            val published = AtomicReference<String?>()
            val lane = Lane<String> { published.set(it) }
            lane.fetchStaleGuarded(call = { "a" })

            try {
                lane.fetchStaleGuarded(call = { throw CancellationException("poll cancelled") })
                fail("poll cancellation must propagate")
            } catch (e: CancellationException) {
                assertEquals("poll cancelled", e.message)
            }
            assertEquals(0L, lane.currentGeneration())
            assertEquals("a", published.get())

            try {
                lane.command(
                    call = { throw CancellationException("command cancelled") },
                    refresh = { "x" },
                )
                fail("command cancellation must propagate")
            } catch (e: CancellationException) {
                assertEquals("command cancelled", e.message)
            }
            // The call never completed, so no bump was earned.
            assertEquals(0L, lane.currentGeneration())
            assertEquals("a", published.get())
        }
}
