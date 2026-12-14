package com.raulshma.lenscast.streaming.web

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The audit trail's file-backed behavior: append newest-first, the cap,
 * persistence across instances, and the clear. No Android types — the log is
 * a plain file store like the detection event log.
 */
class AuditLogTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private var nowMs = 1_000L

    private fun newLog(): AuditLog = AuditLog(
        file = java.io.File(tmp.root, "audit_log.json"),
        nowMs = { nowMs },
    )

    @Test
    fun `entries append newest-first with stamped time and outcome`() {
        val log = newLog()
        log.record("PUT /api/settings")
        nowMs = 2_000L
        log.record("login.failed", detail = "192.168.1.20", outcome = AuditEntry.OUTCOME_ERROR)

        val entries = log.entries()
        assertEquals(2, entries.size)
        assertEquals("login.failed", entries[0].action)
        assertEquals(2_000L, entries[0].timestampMs)
        assertEquals("192.168.1.20", entries[0].detail)
        assertEquals(AuditEntry.OUTCOME_ERROR, entries[0].outcome)
        assertEquals("PUT /api/settings", entries[1].action)
        assertEquals(AuditEntry.OUTCOME_OK, entries[1].outcome)
    }

    @Test
    fun `the cap evicts the oldest`() {
        val log = newLog()
        repeat(AuditLog.MAX_ENTRIES + 10) { index ->
            log.record("action-$index")
        }
        val entries = log.entries()
        assertEquals(AuditLog.MAX_ENTRIES, entries.size)
        // Oldest ten evicted: the first surviving entry is action-10.
        assertEquals("action-10", entries.last().action)
        assertEquals("action-${AuditLog.MAX_ENTRIES + 9}", entries.first().action)
    }

    @Test
    fun `entries persist and reload across instances`() {
        val file = java.io.File(tmp.root, "audit_log.json")
        val first = AuditLog(file = file, nowMs = { 5_000L })
        first.record("POST /api/capture")
        first.record("DELETE /api/audit")

        val second = AuditLog(file = file, nowMs = { 6_000L })
        val entries = second.entries()
        assertEquals(2, entries.size)
        assertEquals("DELETE /api/audit", entries[0].action)
        assertEquals("POST /api/capture", entries[1].action)
    }

    @Test
    fun `limit bounds the read, not the store`() {
        val log = newLog()
        repeat(5) { index -> log.record("action-$index") }
        assertEquals(3, log.entries(limit = 3).size)
        assertEquals(5, log.count())
    }

    @Test
    fun `non-positive limits mean the whole trail`() {
        val log = newLog()
        repeat(3) { index -> log.record("action-$index") }
        assertEquals(3, log.entries(limit = 0).size)
        assertEquals(3, log.entries(limit = -1).size)
    }

    @Test
    fun `the requester's address is recorded and persists with the entry`() {
        val file = java.io.File(tmp.root, "audit_log.json")
        val first = AuditLog(file = file, nowMs = { 5_000L })
        first.record("PUT /api/settings", remoteIp = "192.0.2.10")
        first.record("login.failed", outcome = AuditEntry.OUTCOME_ERROR, remoteIp = "198.51.100.25")
        // No address given is an empty one, never a stale one from the entry before.
        first.record("POST /api/capture")

        val entries = AuditLog(file = file, nowMs = { 6_000L }).entries()
        assertEquals(listOf("", "198.51.100.25", "192.0.2.10"), entries.map { it.remoteIp })
    }

    @Test
    fun `a log written before addresses existed reads back with none`() {
        val file = java.io.File(tmp.root, "audit_log.json")
        file.writeText(
            """[{"timestampMs":1000,"action":"PUT /api/settings","detail":"","outcome":"ok"},""" +
                """{"timestampMs":500,"action":"login.failed","detail":"192.0.2.10","outcome":"error"}]""",
        )

        val entries = AuditLog(file = file).entries()
        assertEquals(2, entries.size)
        assertEquals(listOf("", ""), entries.map { it.remoteIp })
        assertEquals("login.failed", entries[1].action)
        // The history survives a rewrite under the new shape.
        AuditLog(file = file).record("POST /api/capture", remoteIp = "198.51.100.25")
        assertEquals(listOf("198.51.100.25", "", ""), AuditLog(file = file).entries().map { it.remoteIp })
    }

    @Test
    fun `clear empties the trail and persists the empty state`() {
        val file = java.io.File(tmp.root, "audit_log.json")
        val first = newLog().let { log ->
            log.record("PUT /api/settings")
            log
        }
        first.clear()
        assertEquals(0, AuditLog(file = file).count())
        assertTrue(first.entries().isEmpty())
    }

    @Test
    fun `record mints ids and persists the actor lane fields`() {
        val file = java.io.File(tmp.root, "audit_log.json")
        val first = AuditLog(file = file, nowMs = { 5_000L })
        first.record(
            "PUT /api/settings",
            remoteIp = "192.0.2.10",
            actorKind = AuditEntry.ACTOR_SESSION,
            role = "admin",
            sessionPrefix = "abc123abc123",
        )
        first.record("local.settings.save", actorKind = AuditEntry.ACTOR_LOCAL, role = "admin")

        val entries = AuditLog(file = file, nowMs = { 6_000L }).entries()
        assertEquals(2, entries.size)
        assertEquals(true, entries.all { it.id.isNotBlank() })
        assertEquals(true, entries[0].id != entries[1].id)
        assertEquals(AuditEntry.ACTOR_LOCAL, entries[0].actorKind)
        assertEquals(AuditEntry.ACTOR_SESSION, entries[1].actorKind)
        assertEquals("admin", entries[1].role)
        assertEquals("abc123abc123", entries[1].sessionPrefix)
    }

    @Test
    fun `a log written before ids existed reads back with minted ids`() {
        val file = java.io.File(tmp.root, "audit_log.json")
        file.writeText(
            """[{"timestampMs":1000,"action":"PUT /api/settings","detail":"","outcome":"ok","remoteIp":"192.0.2.10"}]""",
        )

        val entries = AuditLog(file = file).entries()
        assertEquals(1, entries.size)
        assertEquals(true, entries[0].id.isNotBlank())
        assertEquals("", entries[0].actorKind)
        // And the minted id survives the next append's rewrite.
        AuditLog(file = file).record("POST /api/capture")
        val reloaded = AuditLog(file = file).entries()
        assertEquals(entries[0].id, reloaded[1].id)
    }

    @Test
    fun `recordLocal stamps the local actor`() {
        val log = newLog()
        log.recordLocal("local.events.clear", detail = "3 events")
        val entry = log.entries().single()
        assertEquals(AuditEntry.ACTOR_LOCAL, entry.actorKind)
        assertEquals("admin", entry.role)
        assertEquals("", entry.sessionPrefix)
    }

    @Test
    fun `auth failures throttle per ip inside the window`() {
        val log = newLog()
        log.recordAuthFailure("auth.failed", "basic GET /api/audit", "203.0.113.7", AuditEntry.ACTOR_BASIC)
        log.recordAuthFailure("auth.failed", "basic GET /api/audit", "203.0.113.7", AuditEntry.ACTOR_BASIC)
        assertEquals(1, log.count())

        // A different address is its own lane.
        log.recordAuthFailure("auth.failed", "token GET /api/audit", "203.0.113.8", AuditEntry.ACTOR_TOKEN)
        assertEquals(2, log.count())

        // Past the window the same address records again; failures are errors.
        nowMs += AuditLog.AUTH_FAILURE_THROTTLE_MS
        log.recordAuthFailure("auth.failed", "basic GET /api/audit", "203.0.113.7", AuditEntry.ACTOR_BASIC)
        assertEquals(3, log.count())
        assertEquals(AuditEntry.OUTCOME_ERROR, log.entries().first().outcome)
    }

    @Test
    fun `retention prunes aged entries on append`() {
        val file = java.io.File(tmp.root, "audit_log.json")
        var clock = 1_000L
        val log = AuditLog(file = file, retentionDays = { 7 }, nowMs = { clock })
        log.record("old.action")
        clock += 8L * 24 * 60 * 60 * 1000
        log.record("fresh.action")

        val entries = log.entries()
        assertEquals(listOf("fresh.action"), entries.map { it.action })
        // And the prune persisted.
        assertEquals(
            listOf("fresh.action"),
            AuditLog(file = file, retentionDays = { 7 }, nowMs = { clock }).entries().map { it.action },
        )
    }

    @Test
    fun `cursor query pages and filters like the feed contract`() {
        val log = newLog()
        log.record("PUT /api/settings", actorKind = AuditEntry.ACTOR_SESSION, role = "admin")
        nowMs += 1_000L
        log.record("login.failed", outcome = AuditEntry.OUTCOME_ERROR, actorKind = AuditEntry.ACTOR_SESSION)
        nowMs += 1_000L
        log.record("local.events.clear", actorKind = AuditEntry.ACTOR_LOCAL, role = "admin")

        val page1 = log.query(limit = 2)
        assertEquals(3, page1!!.total)
        assertEquals(listOf("local.events.clear", "login.failed"), page1.entries.map { it.action })
        assertEquals(page1.entries.last().id, page1.nextBeforeId)

        val page2 = log.query(beforeId = page1.nextBeforeId, limit = 2)
        assertEquals(listOf("PUT /api/settings"), page2!!.entries.map { it.action })
        assertEquals(null, page2.nextBeforeId)

        // Unknown anchor: null, so the handler can say so.
        assertEquals(null, log.query(beforeId = "nope"))

        // Facets: actor lane + outcome + substring, AND-across.
        val tokens = log.query(AuditQuery(actorKind = AuditEntry.ACTOR_LOCAL))
        assertEquals(listOf("local.events.clear"), tokens!!.entries.map { it.action })
        val errors = log.query(AuditQuery(outcome = AuditEntry.OUTCOME_ERROR))
        assertEquals(listOf("login.failed"), errors!!.entries.map { it.action })
        val searched = log.query(AuditQuery(query = "SETTINGS"))
        assertEquals(listOf("PUT /api/settings"), searched!!.entries.map { it.action })

        // Oldest-first reverses the page order.
        val oldest = log.query(limit = 1, newestFirst = false)
        assertEquals(listOf("PUT /api/settings"), oldest!!.entries.map { it.action })
    }
}
