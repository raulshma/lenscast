package com.raulshma.lenscast.streaming.web

import com.raulshma.lenscast.capture.DetectionEvent
import com.raulshma.lenscast.capture.DetectionEventClip
import com.raulshma.lenscast.capture.DetectionEventLogPolicy
import com.raulshma.lenscast.capture.DetectionEventPage
import com.raulshma.lenscast.capture.DetectionEventQuery
import com.raulshma.lenscast.capture.DetectionEventStore
import com.raulshma.lenscast.capture.DetectionStatsPolicy
import com.raulshma.lenscast.capture.DetectionStatsStore
import com.raulshma.lenscast.capture.model.DetectionEventDeepLink
import com.raulshma.lenscast.capture.motion.MotionCounters
import com.raulshma.lenscast.core.AppJson
import com.raulshma.lenscast.streaming.model.DailyCountDto
import com.raulshma.lenscast.streaming.model.DetectionEventClipDto
import com.raulshma.lenscast.streaming.model.DetectionEventDto
import com.raulshma.lenscast.streaming.model.DetectionEventsResponseDto
import com.raulshma.lenscast.streaming.model.DetectionStatsResponseDto
import com.raulshma.lenscast.streaming.model.LabeledCountDto
import com.raulshma.lenscast.streaming.model.MotionCountersDto
import com.raulshma.lenscast.streaming.model.SuccessResponse
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * The maximal pass-through of [DetectionEventsWebHandler.toDto]: a fully
 * populated two-clip motion event must survive onto the wire — every domain
 * field, the `everyClip()` list, the first-clip-plus-derived-URL pair, and
 * the whole diagnostics block — through both the public serializer
 * ([DetectionEventsWebHandler.eventJson], the one the SSE stream reuses) and
 * the polling GET [DetectionEventsWebHandler.list]. The store is mocked
 * (its constructor is private and file-backed; the handler only reads
 * through `allEvents(type)` and `events(limit, type)` here), mirroring the
 * mock-coordinator pattern in `MotionDiagnosticsWebHandlerTest`.
 *
 * Further tests pin the two remaining maximal surfaces over the same
 * harness: [DetectionEventsWebHandler.stats] (the `DetectionStatsPolicy`
 * windows/per-day/tops plus every distinct motion counter, via the injected
 * `nowMs`/`motionCounters` lambdas) and the CSV branch of
 * [DetectionEventsWebHandler.export] (exact header/rows/CRLF bytes). The
 * last two pin [DetectionEventsWebHandler.clear] driving the store's clear
 * exactly once under its success payload, and
 * [DetectionEventsWebHandler.replayBacklog] reversing the store's
 * newest-first, limit-truncated read into chronological order.
 */
class DetectionEventsWebHandlerTest {

    @get:Rule
    val temp = TemporaryFolder()

    private inline fun <reified T> decode(json: String): T =
        AppJson.moshi.adapter(T::class.java).fromJson(json) ?: error("Decoded to null: $json")

    /**
     * Every field set to a distinctive value (nothing left at a default a
     * dropped mapping could hide behind), two clips linked the production
     * way — [DetectionEvent.withClip] fills the first-clip fields from the
     * first clip linked, as `DetectionEventClipLinkTest` pins.
     */
    private fun fullyPopulatedEvent(): DetectionEvent = DetectionEvent(
        id = "evt-max-001",
        type = "motion",
        source = "porch-camera",
        timestampMs = 1_788_825_600_000L,
        snapshotJpegBase64 = "c25hcHNoYXQ=",
        dispatchedActions = listOf("recording", "webhook", "notify"),
        zones = listOf("Porch", "Driveway"),
        labels = listOf("person", "dog"),
        changedCells = 27,
        threshold = 13.5f,
        durationMs = 42_000L,
        peakChangedCells = 63,
        gateOutcome = "passed",
        gateReason = "second_frame",
        labelScores = mapOf("person" to 0.91f, "dog" to 0.44f),
        value = 42.5,
        acknowledgedAtMs = 1_788_825_700_000L,
    )
        .withClip(DetectionEventClip(91_001L, "VID_91001.mp4"))
        .withClip(DetectionEventClip(91_002L, "VID_91002.mp4"))
        .withPhoto("gallery-entry-91", "IMG_91000.jpg")

    private fun expectedDto() = DetectionEventDto(
        id = "evt-max-001",
        type = "motion",
        source = "porch-camera",
        timestampMs = 1_788_825_600_000L,
        snapshotJpegBase64 = "c25hcHNoYXQ=",
        dispatchedActions = listOf("recording", "webhook", "notify"),
        zones = listOf("Porch", "Driveway"),
        labels = listOf("person", "dog"),
        clipMediaId = 91_001L,
        clipFileName = "VID_91001.mp4",
        clips = listOf(
            DetectionEventClipDto(91_001L, "VID_91001.mp4"),
            DetectionEventClipDto(91_002L, "VID_91002.mp4"),
        ),
        photoId = "gallery-entry-91",
        photoFileName = "IMG_91000.jpg",
        // forClip semantics, pinned literally: the gallery viewer on the
        // FIRST clip's media id (not the events feed, not the last clip).
        url = "#/gallery/91001",
        changedCells = 27,
        threshold = 13.5f,
        durationMs = 42_000L,
        peakChangedCells = 63,
        gateOutcome = "passed",
        gateReason = "second_frame",
        labelScores = mapOf("person" to 0.91f, "dog" to 0.44f),
        value = 42.5,
        acknowledgedAtMs = 1_788_825_700_000L,
    )

    private fun handlerFor(event: DetectionEvent): DetectionEventsWebHandler =
        handlerForEvents(listOf(event))

    /**
     * The multi-event harness: the same `allEvents(type = null)` stub the
     * single-event helper used, now returning [events] in the given order
     * (the export preserves store order; the real store is newest-first).
     * The statistics ride the real [DetectionStatsStore], seeded with the
     * same events the way the log seeds it on open, on the handler's own
     * clock — so its housekeeping and the policy's windows agree.
     * [nowMs]/[motionCounters] are the handler's own injected lambdas,
     * threaded through so `stats()` runs against a fixed clock and fixed
     * counters instead of the system defaults.
     */
    private fun handlerForEvents(
        events: List<DetectionEvent>,
        nowMs: () -> Long = System::currentTimeMillis,
        motionCounters: () -> MotionCounters? = { null },
    ): DetectionEventsWebHandler {
        val store = mockk<DetectionEventStore>()
        every { store.allEvents(type = null) } returns events
        // The cursor page, computed over the same backing list with the
        // store's own pure predicate — the handler's filter/cursor wiring
        // is what's under test here, not the predicate (pinned by the
        // store tests).
        every { store.queryEvents(any(), any(), any(), any()) } answers {
            val args = invocation.args
            val query = args[0] as DetectionEventQuery
            val beforeId = args[1] as String?
            val limit = args[2] as Int?
            val newestFirst = args[3] as Boolean
            val filtered = events.filter(query::matches)
            val ordered = if (newestFirst) filtered else filtered.reversed()
            val start = if (beforeId == null) {
                0
            } else {
                val anchor = ordered.indexOfFirst { it.id == beforeId }
                if (anchor < 0) return@answers null
                anchor + 1
            }
            val page = ordered.drop(start).take(DetectionEventLogPolicy.listLimit(limit))
            DetectionEventPage(
                events = page,
                total = filtered.size,
                unread = events.count { it.acknowledgedAtMs == null },
                nextBeforeId = if (page.isNotEmpty() && start + page.size < ordered.size) page.last().id else null,
            )
        }
        return DetectionEventsWebHandler(
            eventStore = store,
            statsStore = seededStats(events, nowMs),
            nowMs = nowMs,
            motionCounters = motionCounters,
        )
    }

    /** A real statistics store over a fresh file, seeded from [events] — the log's open-time hand-over. */
    private fun seededStats(events: List<DetectionEvent>, nowMs: () -> Long = System::currentTimeMillis): DetectionStatsStore =
        DetectionStatsStore(File(temp.newFolder(), "detection_stats.json"), nowMs = nowMs).also { it.seed(events) }

    /** A minimal stats-only event: `DetectionStatsPolicy` reads type/timestamp/zones/labels, nothing else. */
    private fun statsEvent(
        id: String,
        type: String,
        timestampMs: Long,
        zones: List<String> = emptyList(),
        labels: List<String> = emptyList(),
    ) = DetectionEvent(
        id = id,
        type = type,
        source = "stats-cam",
        timestampMs = timestampMs,
        zones = zones,
        labels = labels,
    )

    @Test
    fun `eventJson passes every populated field through to the wire, clips and diagnostics included`() {
        val event = fullyPopulatedEvent()
        val handler = handlerFor(event)

        val json = handler.eventJson(event)
        val wire = decode<DetectionEventDto>(json)

        // Whole-object equality first: any dropped or swapped mapping in
        // toDto (or a default silently substituted) mismatches here.
        assertEquals(expectedDto(), wire)

        // Field-by-field, so a failure names the surface it broke.
        assertEquals("evt-max-001", wire.id)
        assertEquals("motion", wire.type)
        assertEquals("porch-camera", wire.source)
        assertEquals(1_788_825_600_000L, wire.timestampMs)
        assertEquals("c25hcHNoYXQ=", wire.snapshotJpegBase64)
        assertEquals(listOf("recording", "webhook", "notify"), wire.dispatchedActions)
        assertEquals(listOf("Porch", "Driveway"), wire.zones)
        assertEquals(listOf("person", "dog"), wire.labels)
        assertEquals(91_001L, wire.clipMediaId)
        assertEquals("VID_91001.mp4", wire.clipFileName)
        assertEquals(2, wire.clips.size)
        assertEquals(DetectionEventClipDto(91_001L, "VID_91001.mp4"), wire.clips[0])
        assertEquals(DetectionEventClipDto(91_002L, "VID_91002.mp4"), wire.clips[1])
        // The event's auto-photo: its gallery entry, in the gallery's own id space.
        assertEquals("gallery-entry-91", wire.photoId)
        assertEquals("IMG_91000.jpg", wire.photoFileName)
        assertEquals(DetectionEventDeepLink.forClip(91_001L), wire.url)
        assertEquals("#/gallery/91001", wire.url)
        assertEquals(27, wire.changedCells)
        assertEquals(13.5f, wire.threshold)
        assertEquals(42_000L, wire.durationMs)
        assertEquals(63, wire.peakChangedCells)
        assertEquals("passed", wire.gateOutcome)
        assertEquals("second_frame", wire.gateReason)
        assertEquals(mapOf("person" to 0.91f, "dog" to 0.44f), wire.labelScores)

        // Wire-level: the fully populated event serializes every key — no
        // null-omission can quietly swallow a field that is set.
        val keys = AppJson.moshi.adapter(Map::class.java).fromJson(json)!!.keys
        assertEquals(
            setOf(
                "id", "type", "source", "timestampMs", "snapshotJpegBase64",
                "dispatchedActions", "zones", "labels", "clipMediaId", "clipFileName",
                "clips", "photoId", "photoFileName",
                "url", "changedCells", "threshold", "durationMs",
                "peakChangedCells", "gateOutcome", "gateReason", "labelScores",
                "value", "acknowledgedAtMs",
            ),
            keys,
        )
        assertTrue(json.contains(""""photoId":"gallery-entry-91","photoFileName":"IMG_91000.jpg""""))
        assertTrue(json.contains("""{"clipMediaId":91001,"clipFileName":"VID_91001.mp4"}"""))
        assertTrue(json.contains("""{"clipMediaId":91002,"clipFileName":"VID_91002.mp4"}"""))
        assertTrue(json.contains(""""url":"#/gallery/91001""""))
        assertTrue(json.contains(""""changedCells":27"""))
        assertTrue(json.contains(""""threshold":13.5"""))
        assertTrue(json.contains(""""durationMs":42000"""))
        assertTrue(json.contains(""""peakChangedCells":63"""))
        assertTrue(json.contains(""""gateOutcome":"passed""""))
        assertTrue(json.contains(""""gateReason":"second_frame""""))
        assertTrue(json.contains(""""labelScores":{"person":0.91,"dog":0.44}"""))
    }

    @Test
    fun `the list read carries the same maximal mapping as eventJson`() {
        val event = fullyPopulatedEvent()
        val handler = handlerFor(event)

        val response = decode<DetectionEventsResponseDto>(handler.list(limit = null))

        assertEquals(1, response.total)
        assertEquals(listOf(expectedDto()), response.events)
    }

    /** The handler over a mocked log and a statistics store nobody asks — for the routes that never touch the statistics. */
    private fun handlerForStore(store: DetectionEventStore): DetectionEventsWebHandler =
        DetectionEventsWebHandler(store, statsStore = mockk())

    @Test
    fun `stats count past the log's default page`() {
        // Issue #42: the statistics were aggregated over `events(limit =
        // null)` — one default page — so a log of any size reported at most
        // DEFAULT_LIST_LIMIT events. Sixty events over three hours on a
        // fixed clock: every one of them is inside every window.
        val nowMs = 1_789_041_600_000L // 2026-09-10T12:00:00Z
        val count = DetectionEventLogPolicy.DEFAULT_LIST_LIMIT + 10
        val events = (1..count).map {
            statsEvent("evt-page-$it", "motion", nowMs - it * 3 * 60 * 1000L, zones = listOf("Porch"))
        }

        val decoded = decode<DetectionStatsResponseDto>(handlerForEvents(events, nowMs = { nowMs }).stats())

        assertEquals(count, decoded.totalEvents)
        assertEquals(mapOf("motion" to count), decoded.allTime)
        assertEquals(mapOf("motion" to count), decoded.last24h)
        assertEquals(mapOf("motion" to count), decoded.last7d)
        assertEquals(listOf(LabeledCountDto("Porch", count)), decoded.topZones)
        assertEquals(count, decoded.perDay.sumOf { it.count })
    }

    @Test
    fun `the export covers the whole log while the list read pages it`() {
        // The same default-page trap, on the two log reads it shared with
        // the statistics: the export, and the list's `total`, must cover
        // everything the log still holds. The list itself stays a feed page.
        val count = DetectionEventLogPolicy.DEFAULT_LIST_LIMIT + 10
        val events = (1..count).map { statsEvent("evt-whole-$it", "motion", 1_000_000L + it) }
        val handler = handlerForEvents(events)

        val csv = handler.export(format = null, type = null).body
        assertEquals(count, csv.lineSequence().drop(1).count())
        val page = decode<DetectionEventsResponseDto>(handler.list(limit = null))
        assertEquals(DetectionEventLogPolicy.DEFAULT_LIST_LIMIT, page.events.size)
        assertEquals(count, page.total)
    }

    @Test
    fun `stats maps the policy windows, per-day ladder, tops and every distinct motion counter`() {
        // Fixed clock: 2026-09-10T12:00:00Z. Seven events lay down a ladder
        // the policy must reproduce exactly: three today, two yesterday (one
        // exactly at the inclusive 24 h boundary), one three days ago, and
        // one ten days ago that only `allTime` can see.
        val nowMs = 1_789_041_600_000L // 2026-09-10T12:00:00Z
        val hourMs = 60 * 60 * 1000L
        val dayMs = 24 * hourMs
        val events = listOf(
            statsEvent(
                "evt-stats-1", "motion", nowMs,
                zones = listOf("Porch", "Driveway"), labels = listOf("person", "dog"),
            ),
            statsEvent(
                "evt-stats-2", "motion", nowMs - hourMs,
                zones = listOf("Porch"), labels = listOf("person"),
            ),
            statsEvent(
                "evt-stats-3", "motion", nowMs - 2 * hourMs,
                zones = listOf("Porch"), labels = listOf("dog"),
            ),
            // Exactly now-24h: inside last24h (>= since) and on 2026-09-09.
            statsEvent(
                "evt-stats-4", "sound", nowMs - dayMs,
                zones = listOf("Driveway"), labels = listOf("person"),
            ),
            statsEvent(
                "evt-stats-5", "sound", nowMs - dayMs - hourMs,
                labels = listOf("car"),
            ),
            statsEvent("evt-stats-6", "motion", nowMs - 3 * dayMs),
            // Outside the 7-day window (and the per-day series): allTime only.
            statsEvent("evt-stats-7", "tamper", nowMs - 10 * dayMs),
        )
        // The fixture-distinct ladder from RemoteSettingsMappingTest /
        // DtoContractFixtureTest: sinceMs plus 14/6/5/1/4/2 — every value
        // distinct, so any swapped field in the handler's MotionCountersDto
        // mapping (episodes <-> gatePassed included) mismatches both the
        // whole-object equality and the per-field assertions below.
        val counters = MotionCounters(
            sinceMs = 1_788_825_600_000L,
            episodes = 14L,
            gatePassed = 6L,
            gateSuppressed = 5L,
            gateNoVerdict = 1L,
            sessions = 4L,
            rebaselines = 2L,
        )
        val handler = handlerForEvents(
            events,
            nowMs = { nowMs },
            motionCounters = { counters },
        )

        val decoded = decode<DetectionStatsResponseDto>(handler.stats())

        val expected = DetectionStatsResponseDto(
            last24h = mapOf("motion" to 3, "sound" to 1),
            last7d = mapOf("motion" to 4, "sound" to 2),
            allTime = mapOf("motion" to 4, "sound" to 2, "tamper" to 1),
            // Seven UTC days ending today, oldest first, zeros included:
            // the nonzero rungs 1 (09-07) / 2 (09-09) / 3 (09-10) are all
            // distinct, so a day/count transposition cannot pass.
            perDay = listOf(
                DailyCountDto("2026-09-04", 0),
                DailyCountDto("2026-09-05", 0),
                DailyCountDto("2026-09-06", 0),
                DailyCountDto("2026-09-07", 1),
                DailyCountDto("2026-09-08", 0),
                DailyCountDto("2026-09-09", 2),
                DailyCountDto("2026-09-10", 3),
            ),
            totalEvents = 7,
            // Porch fires on evt-stats-1/2/3, Driveway on 1/4: 3 vs 2.
            topZones = listOf(
                LabeledCountDto("Porch", 3),
                LabeledCountDto("Driveway", 2),
            ),
            // person on 1/2/4, dog on 1/3, car on 5: 3 vs 2 vs 1.
            topLabels = listOf(
                LabeledCountDto("person", 3),
                LabeledCountDto("dog", 2),
                LabeledCountDto("car", 1),
            ),
            motion = MotionCountersDto(
                sinceMs = 1_788_825_600_000L,
                episodes = 14L,
                gatePassed = 6L,
                gateSuppressed = 5L,
                gateNoVerdict = 1L,
                sessions = 4L,
                rebaselines = 2L,
            ),
        )
        // Whole-object equality first: any dropped, swapped or mis-windowed
        // mapping mismatches here.
        assertEquals(expected, decoded)

        // Per-field, so a failure names the surface it broke — the motion
        // block above all: seven distinct Longs, episodes (14) told apart
        // from gatePassed (6) by construction.
        assertEquals(mapOf("motion" to 3, "sound" to 1), decoded.last24h)
        assertEquals(mapOf("motion" to 4, "sound" to 2), decoded.last7d)
        assertEquals(mapOf("motion" to 4, "sound" to 2, "tamper" to 1), decoded.allTime)
        assertEquals(expected.perDay, decoded.perDay)
        assertEquals(7, decoded.perDay.size)
        assertEquals(7, decoded.totalEvents)
        assertEquals(expected.topZones, decoded.topZones)
        assertEquals(expected.topLabels, decoded.topLabels)
        val motion = decoded.motion ?: error("stats() dropped the motion block: $decoded")
        assertEquals(1_788_825_600_000L, motion.sinceMs)
        assertEquals(14L, motion.episodes)
        assertEquals(6L, motion.gatePassed)
        assertEquals(5L, motion.gateSuppressed)
        assertEquals(1L, motion.gateNoVerdict)
        assertEquals(4L, motion.sessions)
        assertEquals(2L, motion.rebaselines)
    }

    @Test
    fun `export csv writes the exact header and rows, quoting the comma-carrying label`() {
        // Row 1 is the maximal event: distinct id/type/source, both clips
        // (the CSV clips column joins everyClip() file names), zones and
        // labels in their own columns, three dispatched actions.
        val maximal = fullyPopulatedEvent()
        // Row 2 carries the one quoted-field case: a single label containing
        // a comma must come out RFC-4180-quoted (DetectionEventCsv.escape,
        // pinned on its own elsewhere), and its clipless shape pins the
        // trailing empty clipFileName column.
        val quoted = DetectionEvent(
            id = "evt-max-002",
            type = "sound",
            source = "barn-mic",
            timestampMs = 1_789_047_061_000L, // 2026-09-10T13:31:01Z
            dispatchedActions = listOf("siren"),
            zones = listOf("Barn"),
            labels = listOf("owl, barn"),
        )
        val handler = handlerForEvents(listOf(maximal, quoted))

        // format=null takes the CSV branch (anything but "json").
        val response = handler.export(format = null, type = null)

        assertEquals(200, response.httpStatus)
        assertEquals("text/csv", response.contentType)
        // Exact bytes: fixed header, CRLF between (never after the last)
        // rows, ISO-8601 UTC seconds in the timestamp column next to the raw
        // timestampMs, lists joined with "; ", no formula guard needed
        // (nothing starts with =/+/-/@/TAB), the comma label quoted.
        val expectedCsv = listOf(
            "id,type,source,timestamp,timestampMs,zones,labels,dispatchedActions,clipFileName," +
                "value,gateOutcome,gateReason,labelScores,changedCells,threshold,peakChangedCells,durationMs," +
                "photoId,photoFileName,clipMediaIds,acknowledgedAtMs",
            "evt-max-001,motion,porch-camera,2026-09-08T00:00:00Z,1788825600000,Porch; Driveway,person; dog,recording; webhook; notify,VID_91001.mp4; VID_91002.mp4," +
                "42.5,passed,second_frame,person=0.91; dog=0.44,27,13.5,63,42000,gallery-entry-91,IMG_91000.jpg,91001; 91002,2026-09-08T00:01:40Z",
            // Twelve trailing empty diagnostics cells (value..acknowledgedAtMs).
            "evt-max-002,sound,barn-mic,2026-09-10T13:31:01Z,1789047061000,Barn,\"owl, barn\",siren,,,,,,,,,,,,,",
        ).joinToString("\r\n")
        assertEquals(expectedCsv, response.body)
        assertTrue(
            response.headers["Content-Disposition"]!!.startsWith("attachment; filename=\"lenscast-events-") &&
                response.headers["Content-Disposition"]!!.endsWith(".csv\""),
        )
    }

    @Test
    fun `clear drives the store clear exactly once and answers the success payload`() {
        // A recording fake over a backing list in the real store's
        // newest-first order: clear() is stubbed to count its invocations
        // and apply itself to the backing list, so both the invocation and
        // its effect are observable. Deleting the handler's
        // `eventStore.clear()` call fails the count, the verify, and the
        // emptied backing alike.
        val backing = mutableListOf(
            statsEvent("evt-clear-2", "motion", 2_000L),
            statsEvent("evt-clear-1", "motion", 1_000L),
        )
        var clearCalls = 0
        val store = mockk<DetectionEventStore>()
        every { store.allEvents(type = null) } answers { backing.toList() }
        every { store.clear() } answers {
            clearCalls++
            backing.clear()
            Unit
        }
        val handler = handlerForStore(store)

        val json = handler.clear()
        val response = decode<SuccessResponse>(json)

        assertEquals(1, clearCalls)
        verify(exactly = 1) { store.clear() }
        assertTrue(backing.isEmpty())
        assertTrue(store.allEvents(type = null).isEmpty())
        // The clear answer is the bare SuccessResponse: success, no error
        // (and no total — that shape belongs to the list read).
        assertEquals(SuccessResponse(), response)
        assertTrue(response.success)
        assertNull(response.error)
        assertEquals("""{"success":true}""", json)
    }

    @Test
    fun `resetting the statistics zeroes them and leaves the event log alone`() {
        val nowMs = 1_789_041_600_000L
        val events = listOf(
            statsEvent("evt-reset-1", "motion", nowMs),
            statsEvent("evt-reset-2", "sound", nowMs - 3_600_000L),
        )
        val handler = handlerForEvents(events, nowMs = { nowMs })
        assertEquals(2, decode<DetectionStatsResponseDto>(handler.stats()).totalEvents)

        val response = decode<SuccessResponse>(handler.resetStats())

        assertEquals(SuccessResponse(), response)
        val after = decode<DetectionStatsResponseDto>(handler.stats())
        assertEquals(0, after.totalEvents)
        assertEquals(emptyMap<String, Int>(), after.allTime)
        assertEquals(0, after.perDay.sumOf { it.count })
        // The log is not the statistics' to clear.
        assertEquals(2, decode<DetectionEventsResponseDto>(handler.list(limit = null)).total)
    }

    @Test
    fun `replayBacklog reverses the newest-first store read to chronological and forwards the limit`() {
        // Four events, distinct ids, ascending timestamps. The backing list
        // is in the real store's newest-first order: `events(limit)` reads
        // at most the newest `limit` of them (the store's
        // `DetectionEventLogPolicy.readNewestFirst` truncation, modelled
        // here over the fake's backing list), so the handler's reversal
        // lands them oldest-first — deleting the `.reversed()` answers
        // newest-first and fails the exact sequences below.
        val oldestFirst = listOf(
            statsEvent("evt-backlog-1", "motion", 1_000L),
            statsEvent("evt-backlog-2", "motion", 2_000L),
            statsEvent("evt-backlog-3", "motion", 3_000L),
            statsEvent("evt-backlog-4", "motion", 4_000L),
        )
        val backing = oldestFirst.reversed().toMutableList()
        val store = mockk<DetectionEventStore>()
        every { store.events(limit = 4, type = null) } answers {
            DetectionEventLogPolicy.readNewestFirst(backing, 4)
        }
        every { store.events(limit = 2, type = null) } answers {
            DetectionEventLogPolicy.readNewestFirst(backing, 2)
        }
        val handler = handlerForStore(store)

        // Full backlog: the whole log, chronological (oldest first).
        assertEquals(
            listOf("evt-backlog-1", "evt-backlog-2", "evt-backlog-3", "evt-backlog-4"),
            handler.replayBacklog(4).map { it.id },
        )
        // Limit respected with the handler's actual semantics: the limit
        // truncates the store's newest-first read BEFORE the reversal, so
        // limit=2 replays the two NEWEST events in chronological order
        // (evt-backlog-3, then evt-backlog-4) — not the first two of the
        // full chronological list.
        assertEquals(
            listOf("evt-backlog-3", "evt-backlog-4"),
            handler.replayBacklog(2).map { it.id },
        )
        // The limit reached the store unchanged on both calls.
        verify(exactly = 1) { store.events(limit = 4, type = null) }
        verify(exactly = 1) { store.events(limit = 2, type = null) }
    }
}
