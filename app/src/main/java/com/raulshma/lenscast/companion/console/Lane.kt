package com.raulshma.lenscast.companion.console

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicLong

/**
 * One polled status lane's stale-read discipline, extracted from the two
 * copies [RemoteCaptureSource] used to carry (interval + recording) so the
 * machine exists exactly once. A lane owns the write generation and the
 * publish mutex; the caller owns the published value flow(s) and supplies
 * [publishValue] to write them (the recording lane's lambda writes its
 * snapshot + elapsed pair together). This is the capture console's lane —
 * not `PollLadderPolicy.Lane`, the SSE poll ladder's enum.
 *
 * The discipline (load-bearing — it guards a real race):
 * - every poll read stamps the write generation BEFORE dialing, and its
 *   answer publishes only if no command completed while it was in flight —
 *   a response that predates a settled command is rejected instead of
 *   overwriting the command's refreshed truth;
 * - a command's post-command refresh ([publishNow]) bumps the generation
 *   and dials the status GET **while holding the publish mutex**, then
 *   publishes unconditionally under the same hold — so it lands
 *   immediately and cannot be reordered behind an older read. Do NOT move
 *   that dial outside the lock: a poll publishing between the bump and the
 *   refresh would defeat the stamp check the bump exists for;
 * - a failed command bumps nothing (the bump follows a successful command
 *   call), and a failed read — poll or refresh — keeps the last truth;
 * - [CancellationException] always propagates; every other failure is
 *   swallowed, matching the lanes this replaces verbatim.
 *
 * @param S the wire status type the lane polls and publishes.
 */
internal class Lane<S>(
    /** Writes one dialed status into the caller's published flow(s). Invoked under [publishMutex]. */
    private val publishValue: (S) -> Unit,
) {

    /** Monotonic write stamp: bumped only by [publishNow], after a command call succeeded. */
    private val writeGeneration = AtomicLong(0)

    private val publishMutex = Mutex()

    // Test seam only: production never reads the generation directly (the
    // stamp check inside fetchStaleGuarded is its only reader); the race
    // tests pin the bump rules through this.
    fun currentGeneration(): Long = writeGeneration.get()

    /**
     * The poll half: stamp the generation, dial OUTSIDE the lock, then
     * publish under the mutex only if no command completed (bumped) while
     * the dial was in flight. A null [call] result (no client bound) and a
     * failed dial both keep the last truth.
     */
    suspend fun fetchStaleGuarded(
        call: suspend () -> S?,
    ) {
        val startGeneration = writeGeneration.get()
        val value = try {
            call()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return // transient read failure keeps the last truth rendered
        } ?: return // no client bound: nothing dialed, nothing published
        publishMutex.withLock {
            if (writeGeneration.get() == startGeneration) {
                publishValue(value)
            }
        }
    }

    /**
     * The command half's refresh: under the publish mutex, bump the
     * generation FIRST, then dial the status GET while still holding the
     * mutex (load-bearing — see the class KDoc), and publish
     * unconditionally. A failed refresh dial keeps the last truth but the
     * bump stands, so any pre-command poll still in flight rejects itself.
     */
    suspend fun publishNow(
        call: suspend () -> S?,
    ) {
        publishMutex.withLock {
            writeGeneration.incrementAndGet()
            val value = try {
                call()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                return@withLock // transient read failure keeps the last truth rendered
            } ?: return@withLock // no client bound: bump stands, nothing published
            publishValue(value)
        }
    }

    /**
     * One write op end to end: the client [call] runs outside the lock (a
     * successful return is what earns the bump), then [publishNow] refreshes
     * inside the same try. A failed call bumps nothing and swallows; a
     * failed refresh is swallowed by [publishNow] itself. Cancellation
     * propagates from either dial.
     */
    suspend fun command(
        call: suspend () -> Unit,
        refresh: suspend () -> S?,
    ) {
        try {
            call()
            publishNow(refresh)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // A failed command leaves the last truth; the next beat reconciles.
        }
    }

    /**
     * The poll beat: fetch, emit a monotonic tick, wait [pollMs], repeat —
     * shared WhileSubscribed on [scope]. The tick is a separate flow from
     * the published value because a StateFlow would conflate a beat that
     * re-publishes an equal truth; callers merge this tick with their
     * value flow(s) so every beat re-renders.
     */
    fun beat(
        scope: CoroutineScope,
        pollMs: Long,
        subscribeGraceMs: Long,
        call: suspend () -> S?,
    ): StateFlow<Long> = flow {
        var tick = 0L
        while (true) {
            fetchStaleGuarded(call)
            emit(++tick)
            delay(pollMs)
        }
    }.stateIn(scope, SharingStarted.WhileSubscribed(subscribeGraceMs), 0L)
}
