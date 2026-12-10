package com.raulshma.lenscast.companion.console

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * One control's single write owner: the coalescing optimistic-write train
 * both of the remote console's twin controls (zoom ratio, torch on/off) run,
 * extracted verbatim from `DeviceConsoleViewModel`'s two line-for-line
 * writers (`runZoomWriter` / `runTorchWriter`) so the train discipline has
 * exactly one home.
 *
 * The entry point only records the latest target and sticks the optimistic
 * mirror ([submit]); the writer coroutine drains the pending slot, so
 * intermediate targets coalesce, attempts never interleave, and a stale
 * completion or failure can neither release ownership early, reconcile the
 * status lane, nor roll back a newer target. The pending slot and running
 * flag are the ownership hand-off: an entry that loses the claim leaves its
 * target for the running writer; a writer that drains empty re-checks the
 * slot after clearing the flag (and re-claims it) so a racing entry's target
 * is never orphaned.
 *
 * Train outcomes: TOTAL failure (no write in the train landed) rolls the
 * mirror back to the pre-train [anchor] pinned at claim time and republishes;
 * ANY success leaves the device at its last accepted target, so the train
 * ends in the demand confirmation ([onConfirm]), never a partial rollback to
 * a value the device already moved past. A role demote re-read per dequeue
 * ([canControl]) splits the same way: an untouched train rolls back, a
 * partially landed one confirms. With no client at dequeue the target
 * cannot be sent: ownership and the in-flight flag release (and the mirror
 * republishes) so a post-reconnect edit starts a clean writer — the status
 * lane reconciles the mirror on reconnect.
 *
 * The seams are the two lanes' only differences, supplied by the owner:
 * [anchor] reads the device-reported pre-train fact, [applyOptimistic] /
 * [applyRollback] stick / revert the owner's mirror, [send] POSTs one
 * target (the owner's client resolves inside it, per attempt) and answers
 * success, [onConfirm] fires the owner's demand status read,
 * [onInFlight] drives the owner's per-field in-flight flag the status lane
 * reconciles against, and [onPublish] republishes the owner's snapshot on
 * the release paths that do not confirm. [clientAvailable] is the drain's
 * per-dequeue client resolve (the verbatim null-client branch — [send]
 * itself re-resolves at POST time, the same no-suspension window).
 */
class CoalescingConfirmedWriter<T>(
    /** The writer coroutine's home (the owner's scope). */
    private val scope: CoroutineScope,
    /** The rollback anchor read at claim time — the device-reported pre-train fact. */
    private val anchor: () -> T,
    /** Sticks the optimistic mirror for [target] (called on every [submit]). */
    private val applyOptimistic: (T) -> Unit,
    /** Rolls the mirror back to the pinned pre-train anchor. */
    private val applyRollback: (T) -> Unit,
    /** POSTs one target through the owner's current client; true on success. */
    private val send: suspend (T) -> Boolean,
    /** The write gate, re-read per dequeue. */
    private val canControl: () -> Boolean,
    /** Fires the owner's demand confirmation read (train landed, wholly or partly). */
    private val onConfirm: () -> Unit,
    /** Drives the owner's per-field in-flight flag (true at submit, false at release). */
    private val onInFlight: (Boolean) -> Unit,
    /** The per-dequeue client resolve: false releases the train unsent (see class KDoc). */
    private val clientAvailable: () -> Boolean = { true },
    /** Republishes the owner's snapshot on the non-confirming release paths. */
    private val onPublish: () -> Unit = {},
) {

    private val pendingTarget = AtomicReference<T?>(null)
    private val writerRunning = AtomicBoolean(false)

    /** The rollback anchor for the train: the pre-train device fact, pinned at claim. */
    private val pinnedAnchor = AtomicReference<T?>(null)

    /**
     * Records [target] as the latest intent and sticks the optimistic
     * mirror. Claiming the write pins the rollback anchor BEFORE the first
     * optimistic stick; losing the claim leaves the target for the running
     * writer (whose drain coalesces it).
     */
    fun submit(target: T) {
        val claimed = writerRunning.compareAndSet(false, true)
        if (claimed) {
            pinnedAnchor.set(anchor())
        }
        onInFlight(true)
        applyOptimistic(target)
        pendingTarget.set(target)
        if (claimed) scope.launch { drain() }
    }

    /**
     * The single write owner loop: drains the latest pending target (a
     * train's intermediate steps coalesce into the newest one), attempts one
     * POST at a time, and releases ownership only once the latest target has
     * completed.
     */
    private suspend fun drain() {
        // Train outcome bookkeeping: a coalesced train can succeed some
        // writes and fail a later one — TOTAL failure (no write landed) rolls
        // the mirror back to the pinned pre-train anchor; ANY success leaves
        // the device at its last accepted target, so the train ends in the
        // demand confirmation, never a partial rollback to a value the
        // device already moved past.
        var finalAttemptFailed = false
        var anyWriteSucceeded = false
        while (true) {
            val target = pendingTarget.getAndSet(null)
            if (target != null) {
                // The entry gate read the role when this target was queued; a
                // retained console can be re-paired to viewer while it sat —
                // re-read at the writer, or a demoted pairing would send a
                // write its gate no longer allows. Nothing sent, nothing
                // accepted: an untouched train rolls back to the anchor, a
                // partially landed one confirms the device's truth instead.
                if (!canControl()) {
                    writerRunning.set(false)
                    onInFlight(false)
                    if (anyWriteSucceeded) {
                        onConfirm()
                    } else {
                        applyRollback(pinnedAnchor())
                        onPublish()
                    }
                    return
                }
                if (!clientAvailable()) {
                    writerRunning.set(false)
                    onInFlight(false)
                    onPublish()
                    return
                }
                val ok = send(target)
                if (ok) anyWriteSucceeded = true
                finalAttemptFailed = !ok && pendingTarget.get() == null
                if (finalAttemptFailed && !anyWriteSucceeded) {
                    // Total train failure: roll the mirror back to the pinned
                    // pre-train fact (a newer target still pending owns the
                    // mirror instead).
                    applyRollback(pinnedAnchor())
                }
                continue
            }
            if (pendingTarget.get() != null) continue
            writerRunning.set(false)
            // Re-claim if a target raced the exit (its caller saw the flag
            // still set and skipped launching its own writer).
            if (pendingTarget.get() != null && writerRunning.compareAndSet(false, true)) {
                continue
            }
            // Ownership released: confirm the accepted fact with a DEMAND
            // read — the SSE lane's newest sample may predate the write, so
            // the fresh GET (not the next frame) reconciles the mirror. A
            // failed read arms the control's accepted-pending hold (one-frame
            // grace; the owner's confirmation lane). A TOTAL train failure
            // skips the read: the anchor already shows the pre-train truth
            // and the republish renders it.
            onInFlight(false)
            if (finalAttemptFailed && !anyWriteSucceeded) {
                onPublish()
            } else {
                onConfirm()
            }
            return
        }
    }

    /** The pinned pre-train anchor (set at claim; every rollback path runs claimed). */
    @Suppress("UNCHECKED_CAST")
    private fun pinnedAnchor(): T = pinnedAnchor.get() as T
}
