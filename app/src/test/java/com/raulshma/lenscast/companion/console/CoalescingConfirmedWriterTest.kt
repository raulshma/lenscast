package com.raulshma.lenscast.companion.console

import java.util.ArrayDeque
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The coalescing confirmed writer's train discipline, on real threads with
 * an Unconfined scope: a gated first send parks the drain deterministically
 * (submit returns with the drain suspended inside `send`), so the
 * coalesce / demote / failure interleavings are proven by the recorded
 * send sequence instead of raced. No virtual clock anywhere.
 */
class CoalescingConfirmedWriterTest {

    private val harnesses = mutableListOf<Harness>()

    @After
    fun tearDown() {
        harnesses.forEach { it.scope.cancel() }
    }

    private inner class Harness(
        var anchorValue: Float = 1f,
        outcomes: List<Boolean> = listOf(true),
    ) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

        var canControl = true
        var clientAvailable = true
        var gateFirstSend = false
        var onConfirmHook: (() -> Unit)? = null

        val sent = mutableListOf<Float>()
        val optimistic = mutableListOf<Float>()
        val rollbacks = mutableListOf<Float>()
        val inFlight = mutableListOf<Boolean>()
        var confirms = 0
        var publishes = 0

        private val sendGate = CompletableDeferred<Unit>()
        private val outcomeQueue = ArrayDeque<Boolean>().apply { addAll(outcomes) }

        val writer = CoalescingConfirmedWriter<Float>(
            scope = scope,
            anchor = { anchorValue },
            applyOptimistic = { optimistic.add(it) },
            applyRollback = { rollbacks.add(it) },
            send = { target ->
                sent.add(target)
                if (gateFirstSend && sent.size == 1) sendGate.await()
                outcomeQueue.pollFirst() ?: true
            },
            canControl = { canControl },
            onConfirm = {
                confirms++
                onConfirmHook?.invoke()
            },
            onInFlight = { inFlight.add(it) },
            clientAvailable = { clientAvailable },
            onPublish = { publishes++ },
        )

        init {
            harnesses.add(this)
        }

        /** Releases the gated first send; the parked drain then runs to its end. */
        fun releaseFirstSend() {
            check(sendGate.complete(Unit))
        }
    }

    @Test
    fun `intermediate targets coalesce into the latest pending target`() {
        val h = Harness(outcomes = listOf(true, true)).apply { gateFirstSend = true }

        h.writer.submit(2f) // claims, pins the anchor, sticks 2x, parks in send(2)
        assertEquals(listOf(2f), h.sent)
        h.writer.submit(3f) // pending…
        h.writer.submit(4f) // … overwritten before the drain ever dequeues it

        h.releaseFirstSend()

        // 3x was never sent: the drain dequeued straight to the newest target,
        // then confirmed the landed train exactly once.
        assertEquals(listOf(2f, 4f), h.sent)
        assertEquals(listOf(2f, 3f, 4f), h.optimistic)
        assertEquals(1, h.confirms)
        assertTrue(h.rollbacks.isEmpty())
        assertEquals(0, h.publishes)
        assertEquals(false, h.inFlight.last())
    }

    @Test
    fun `total failure rolls back to the pinned anchor and publishes without confirming`() {
        val h = Harness(outcomes = listOf(false, false)).apply { gateFirstSend = true }

        h.writer.submit(5f) // claims and pins anchor 1x
        h.anchorValue = 9f // a later read must NOT move the pinned anchor
        h.writer.submit(6f)

        h.releaseFirstSend()

        assertEquals(listOf(5f, 6f), h.sent)
        // Total failure (nothing landed): rollback to the PINNED 1x, republish,
        // and no demand confirmation for a train that never reached the device.
        assertEquals(listOf(1f), h.rollbacks)
        assertEquals(1, h.publishes)
        assertEquals(0, h.confirms)
        assertEquals(false, h.inFlight.last())
    }

    @Test
    fun `partial success confirms instead of rolling back`() {
        val h = Harness(outcomes = listOf(true, false)).apply { gateFirstSend = true }

        h.writer.submit(2f)
        h.writer.submit(3f)
        h.releaseFirstSend()

        assertEquals(listOf(2f, 3f), h.sent)
        // The first write landed: the device sits at 2x, so the train ends in
        // the demand confirmation — never a rollback to the pre-train anchor.
        assertTrue(h.rollbacks.isEmpty())
        assertEquals(0, h.publishes)
        assertEquals(1, h.confirms)
        assertEquals(false, h.inFlight.last())
    }

    @Test
    fun `role demote before any send rolls back to the anchor without sending`() {
        val h = Harness(outcomes = listOf(true))

        // The target was queued while the gate read allowed (the owner's
        // entry gate); the role flipped before the drain dequeued it.
        h.canControl = false
        h.writer.submit(5f)

        assertTrue(h.sent.isEmpty())
        assertEquals(listOf(1f), h.rollbacks)
        assertEquals(1, h.publishes)
        assertEquals(0, h.confirms)
        assertEquals(false, h.inFlight.last())

        // Ownership released cleanly: once the role allows again, the next
        // submit claims a fresh writer and sends normally.
        h.canControl = true
        h.writer.submit(2f)
        assertEquals(listOf(2f), h.sent)
        assertEquals(1, h.confirms)
    }

    @Test
    fun `role demote mid-train after a success confirms instead of rolling back`() {
        val h = Harness(outcomes = listOf(true)).apply { gateFirstSend = true }

        h.writer.submit(2f) // parks inside send(2)
        h.writer.submit(3f) // queued behind it
        h.canControl = false // demoted while the train is in flight

        h.releaseFirstSend()

        // send(2) landed before the demote read; the queued 3x is never sent,
        // and the partially landed train confirms the device's truth.
        assertEquals(listOf(2f), h.sent)
        assertTrue(h.rollbacks.isEmpty())
        assertEquals(0, h.publishes)
        assertEquals(1, h.confirms)
        assertEquals(false, h.inFlight.last())
    }

    @Test
    fun `null client at dequeue releases without sending, confirming, or rolling back`() {
        val h = Harness(outcomes = listOf(true))

        // The client vanished between the entry gate and the dequeue (the
        // verbatim null-client branch): release ownership + in-flight and
        // republish — no send, no confirmation, no rollback copy.
        h.clientAvailable = false
        h.writer.submit(5f)

        assertTrue(h.sent.isEmpty())
        assertTrue(h.rollbacks.isEmpty())
        assertEquals(0, h.confirms)
        assertEquals(1, h.publishes)
        assertEquals(false, h.inFlight.last())

        // A post-reconnect submit starts a clean writer.
        h.clientAvailable = true
        h.writer.submit(6f)
        assertEquals(listOf(6f), h.sent)
        assertEquals(1, h.confirms)
    }

    @Test
    fun `entry racing the exit re-claims a fresh writer and its target is not orphaned`() {
        val h = Harness(outcomes = listOf(true, true)).apply { gateFirstSend = true }
        var raced = false
        // The production window is the confirmation read's suspension (the
        // drain has released ownership and is awaiting the demand read when
        // a new entry lands on the main lane and claims a fresh writer).
        // The hook submits from inside the first confirmation, deterministically.
        h.onConfirmHook = {
            if (!raced) {
                raced = true
                h.writer.submit(9f)
            }
        }

        h.writer.submit(2f) // parks inside send(2)
        h.releaseFirstSend()

        // The racing 9x claimed its own writer at the exit and was sent and
        // confirmed by it — neither orphaned behind the released flag nor
        // swallowed by the first train.
        assertEquals(listOf(2f, 9f), h.sent)
        assertEquals(9f, h.optimistic.last())
        assertEquals(2, h.confirms)
        assertTrue(h.rollbacks.isEmpty())
        assertEquals(false, h.inFlight.last())
    }
}
