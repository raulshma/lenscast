package com.raulshma.lenscast.settings

import com.raulshma.lenscast.streaming.web.AuditLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.time.Duration.Companion.seconds

/**
 * The LOCAL audit backend's rules over the real [AuditLog] (plain JVM — the
 * log is a file store with no Android types, the AuditLogTest harness):
 *
 * - cursor pages of 50, load-more appending behind the loaded depth;
 * - the clear reopens the trail with its own `local.audit.clear` entry;
 * - the CSV export matches the server export's columns/escaping.
 */
class LocalAuditSourceTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var auditLog: AuditLog
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Before
    fun setUp() {
        auditLog = AuditLog(File(tmp.root, "audit_log.json"))
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    private fun record(count: Int, from: Int = 0) {
        repeat(count) { index -> auditLog.record("action-${from + index}", detail = "d${from + index}") }
    }

    @Test
    fun `the first page is 50 deep and load-more appends the next cursor page`() = runBlocking {
        record(60)
        val src = LocalAuditSource(auditLog, scope)
        val first = withTimeout(30.seconds) { src.entries.first { it.entries.size == 50 } }
        assertEquals(60, first.total)
        assertFalse(first.exhausted)
        // Newest first: the last recorded action leads.
        assertEquals("action-59", first.entries.first().action)

        src.loadMore()
        val all = withTimeout(30.seconds) { src.entries.first { it.entries.size == 60 } }
        assertTrue(all.exhausted)
        assertEquals("action-0", all.entries.last().action)
        Unit
    }

    @Test
    fun `clear reopens the trail with its own clear entry`() = runBlocking {
        record(3)
        val src = LocalAuditSource(auditLog, scope)
        withTimeout(30.seconds) { src.entries.first { it.entries.size == 3 } }

        src.clear()
        val cleared = withTimeout(30.seconds) {
            src.entries.first { it.entries.singleOrNull()?.action == "local.audit.clear" }
        }
        assertEquals(1, cleared.entries.size)
        assertEquals(1, cleared.total)
        assertTrue(cleared.exhausted)
        assertEquals("local", cleared.entries.single().actorKind)
        Unit
    }

    @Test
    fun `the csv export matches the server columns and escaping`() = runBlocking {
        auditLog.record("PUT /api/settings", detail = "has,comma \"quoted\"", remoteIp = "192.168.1.5")
        auditLog.record("login.failed", outcome = com.raulshma.lenscast.streaming.web.AuditEntry.OUTCOME_ERROR)
        val src = LocalAuditSource(auditLog, scope)
        withTimeout(30.seconds) { src.entries.first { it.entries.size == 2 } }

        val csv = src.exportCsv()
        val lines = csv.split("\r\n")
        assertEquals(com.raulshma.lenscast.streaming.web.AuditCsvExport.HEADER, lines.first())
        assertEquals(3, lines.size)
        // Newest first, with the comma/quote detail RFC-4180 escaped.
        assertTrue(lines[1].contains(",login.failed,"))
        assertTrue(lines[2].contains("\"has,comma \"\"quoted\"\"\""))
        assertTrue(lines[2].contains(",192.168.1.5,"))
        Unit
    }
}
