package com.raulshma.lenscast.capture

import android.content.Context
import com.raulshma.lenscast.streaming.web.AuditEntry
import com.raulshma.lenscast.streaming.web.AuditLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import kotlin.time.Duration.Companion.seconds

/**
 * The LOCAL events backend's paging/mutation rules over the real
 * file-backed [DetectionEventStore] (Robolectric, the
 * DetectionEventPhotoUnlinkTest harness — the store is a process singleton,
 * so every test starts from a cleared log):
 *
 * - the first page is 50 deep with the filtered total beside it, and
 *   load-older appends the next cursor page instead of silently capping;
 * - ack stamps the row, drops the unread count, and audits `local.events.ack`;
 * - delete removes the row and audits `local.events.delete`;
 * - the unread filter answers through the store's query predicate.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LocalEventsSourceTest {

    private lateinit var context: Context
    private lateinit var store: DetectionEventStore
    private lateinit var auditLog: AuditLog
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var stampMs = 1_000_000L

    private fun event(id: String): DetectionEvent = DetectionEvent(
        id = id,
        type = "motion",
        source = "lenscast",
        timestampMs = stampMs++,
    )

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        store = DetectionEventStore.get(
            context,
            statsStore = DetectionStatsStore(File(context.filesDir, "local-events-source-stats.json")),
        )
        store.clear()
        val auditFile = File(context.cacheDir, "local-events-source-audit.json")
        auditFile.delete()
        auditLog = AuditLog(auditFile)
    }

    @After
    fun tearDown() {
        store.clear()
        scope.cancel()
    }

    private fun source() = LocalEventsSource(store = store, scope = scope, auditLog = auditLog)

    // The audit append runs on the source's IO scope after the flow reload
    // publishes, so poll for the entry instead of racing it — the same
    // deadline pattern the flow waits above already use. (Without this the
    // fdroid suite flakes on whichever audit assert loses the race.)
    private suspend fun awaitAudit(predicate: (AuditEntry) -> Boolean) {
        withTimeout(30.seconds) {
            while (auditLog.entries().none(predicate)) delay(25)
        }
        assertTrue(auditLog.entries().any(predicate))
    }

    @Test
    fun `the first page is 50 deep and load-older appends the next cursor page`() = runBlocking {
        repeat(60) { index -> store.record(event("e$index")) }
        val src = source()
        val first = withTimeout(30.seconds) { src.events.first { it.size == 50 } }
        assertEquals(50, first.size)
        assertEquals(60, withTimeout(30.seconds) { src.totalCount.first { it == 60 } })
        assertEquals(60, withTimeout(30.seconds) { src.unreadCount.first { it == 60 } })

        src.loadOlder()
        val all = withTimeout(30.seconds) { src.events.first { it.size == 60 } }
        // Newest first across both pages: the last recorded leads.
        assertEquals("e59", all.first().id)
        assertEquals("e0", all.last().id)
        Unit
    }

    @Test
    fun `ack stamps the row, drops unread, and audits the local action`() = runBlocking {
        store.record(event("e1"))
        store.record(event("e2"))
        val src = source()
        withTimeout(30.seconds) { src.events.first { it.size == 2 } }

        src.setAcknowledged(listOf("e1"), acknowledged = true)
        val acked = withTimeout(30.seconds) {
            src.events.first { list -> list.firstOrNull { it.id == "e1" }?.acknowledgedAtMs != null }
        }
        assertNotNull(acked.first { it.id == "e1" }.acknowledgedAtMs)
        assertNull(acked.first { it.id == "e2" }.acknowledgedAtMs)
        assertEquals(1, withTimeout(30.seconds) { src.unreadCount.first { it == 1 } })
        awaitAudit { it.action == "local.events.ack" && it.detail.contains("e1") }

        // Un-ack returns the row to the unread set.
        src.setAcknowledged(listOf("e1"), acknowledged = false)
        withTimeout(30.seconds) {
            src.events.first { list -> list.first { it.id == "e1" }.acknowledgedAtMs == null }
        }
        assertEquals(2, withTimeout(30.seconds) { src.unreadCount.first { it == 2 } })
        Unit
    }

    @Test
    fun `delete removes the row and audits the local action`() = runBlocking {
        store.record(event("e1"))
        store.record(event("e2"))
        val src = source()
        withTimeout(30.seconds) { src.events.first { it.size == 2 } }

        src.deleteEvents(listOf("e1"))
        val remaining = withTimeout(30.seconds) { src.events.first { it.size == 1 } }
        assertEquals(listOf("e2"), remaining.map { it.id })
        assertEquals(1, withTimeout(30.seconds) { src.totalCount.first { it == 1 } })
        awaitAudit { it.action == "local.events.delete" && it.detail.contains("e1") }
        Unit
    }

    @Test
    fun `the unread filter pages through the store query`() = runBlocking {
        store.record(event("e1"))
        store.record(event("e2"))
        store.record(event("e3"))
        store.setAcknowledged(listOf("e2"), acknowledged = true)
        val src = source()
        withTimeout(30.seconds) { src.events.first { it.size == 3 } }

        src.applyFilter(DetectionEventQuery(acknowledged = false))
        val unreadOnly = withTimeout(30.seconds) { src.events.first { it.size == 2 } }
        assertEquals(setOf("e1", "e3"), unreadOnly.map { it.id }.toSet())
        assertEquals(2, withTimeout(30.seconds) { src.totalCount.first { it == 2 } })
        // The unread badge count stays unfiltered.
        assertEquals(2, withTimeout(30.seconds) { src.unreadCount.first { it == 2 } })
        Unit
    }

    @Test
    fun `clear empties the log and audits the local action`() = runBlocking {
        store.record(event("e1"))
        val src = source()
        withTimeout(30.seconds) { src.events.first { it.size == 1 } }

        src.clear()
        withTimeout(30.seconds) { src.events.first { it.isEmpty() } }
        assertEquals(0, withTimeout(30.seconds) { src.totalCount.first { it == 0 } })
        // The mutations tail keeps the list honest after a store-side clear too.
        store.record(event("e2"))
        val back = withTimeout(30.seconds) { src.events.first { it.size == 1 } }
        assertEquals("e2", back.single().id)
        awaitAudit { it.action == "local.events.clear" }
        Unit
    }

    @Test
    fun `fetchEvent answers from the store beyond the loaded page`() = runBlocking {
        repeat(55) { index -> store.record(event("e$index")) }
        val src = source()
        withTimeout(30.seconds) { src.events.first { it.size == 50 } }
        // e0 sits past the first page's cursor but is retained.
        val fetched = src.fetchEvent("e0")
        assertNotNull(fetched)
        assertEquals("e0", fetched?.id)
        assertNull(src.fetchEvent("never-recorded"))
        delay(50)
        Unit
    }
}
