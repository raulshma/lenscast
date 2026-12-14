package com.raulshma.lenscast.streaming

import com.raulshma.lenscast.capture.DetectionEventMutation
import com.raulshma.lenscast.streaming.web.DetectionEventsWebHandler
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.io.InputStream

/**
 * The SSE detection-event channel: GET /api/detection/events/stream replays
 * the latest [REPLAY_EVENTS] events as `data:` frames on connect, then
 * streams every log mutation live — upserts (recorded, clip-linked,
 * acknowledged) as the same unnamed `data:` frames the polling GET
 * returns, deletions as `event: deleted` frames carrying the removed ids,
 * and a clear as `event: cleared`. Clients that predate the named frames
 * simply miss a live deletion until their next refetch. A `: ping` comment
 * goes out whenever [pingIntervalMs] passes with no mutation. Served by
 * the [StreamingServer] outside the JSON router — the same never-ending
 * chunked response shape as the `/api/events` status stream
 * ([SseStatusStream]), on the shared [SseClientPump] transport (client
 * cap, whole-chunk queue, one writer thread per client, bounded lifetime).
 */
class SseDetectionEventStream(
    private val events: DetectionEventsWebHandler,
    private val pingIntervalMs: Long = DEFAULT_PING_INTERVAL_MS,
) {

    private val pump = SseClientPump(writerThreadName = "SseDetectionEventWriter")

    /** Null when the client cap is reached — the transport answers 503. */
    fun open(): InputStream? = pump.open {
        val live = Channel<DetectionEventMutation>(Channel.UNLIMITED)
        runBlocking {
            // The live subscription lands BEFORE the backlog snapshot:
            // with the flow at replay = 0, a mutation between snapshot and
            // subscribe would fall in the gap forever. It buffers here
            // instead and flushes after the backlog (a duplicate frame can
            // reach the client — it dedupes by event id, the same way it
            // survives a reconnect replay).
            val subscription = launch {
                events.mutationFlow().collect { live.trySend(it) }
            }
            try {
                // Connect-time backlog: the latest events, oldest first, in
                // the exact per-event JSON the polling GET returns.
                events.replayBacklog(REPLAY_EVENTS).forEach { event ->
                    enqueue("data: ${events.eventJson(event)}\n\n")
                }
                while (isOpen && !lifetimeSpent) {
                    val mutation = nextMutationWithin(pingIntervalMs, live)
                    if (!isOpen) break
                    when (mutation) {
                        null -> enqueue(": ping\n\n")
                        is DetectionEventMutation.Upsert ->
                            enqueue("data: ${events.eventJson(mutation.event)}\n\n")
                        is DetectionEventMutation.Deleted ->
                            enqueue("event: deleted\ndata: ${deletedJson(mutation.ids)}\n\n")
                        DetectionEventMutation.Cleared ->
                            enqueue("event: cleared\ndata: {}\n\n")
                    }
                }
            } finally {
                subscription.cancel()
            }
        }
    }

    /** `{"ids":[...]}` — hand-built like the pump's own frames; ids are UUIDs, but quote-escape anyway. */
    private fun deletedJson(ids: List<String>): String =
        ids.joinToString(separator = ",", prefix = "{\"ids\":[", postfix = "]}") { id ->
            "\"" + id.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
        }

    /** The next live mutation, or null when [timeoutMs] passed with none. */
    private suspend fun nextMutationWithin(
        timeoutMs: Long,
        live: Channel<DetectionEventMutation>,
    ): DetectionEventMutation? {
        return try {
            withTimeoutOrNull(timeoutMs) { live.receive() }
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        private const val DEFAULT_PING_INTERVAL_MS = 15_000L

        /** Connect-time backlog size: the latest events replayed as `data:` frames. */
        const val REPLAY_EVENTS = 50
    }
}
