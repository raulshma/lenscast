package com.raulshma.lenscast.streaming.web

import com.raulshma.lenscast.core.AppJson
import com.raulshma.lenscast.streaming.model.AuditEntryDto
import com.raulshma.lenscast.streaming.model.AuditLogResponseDto
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The maximal pass-through of [AuditWebHandler.list]: a real file-backed
 * [AuditLog] in a temp dir (the `AuditLogTest` harness) holding one ok and
 * one error entry with distinct action/detail/outcome/timestamp must come
 * back newest-first with every field on its own wire field — an
 * action/detail swap or a dropped outcome (DTO default `ok`) mismatches.
 * The limited read pins the other wiring: `limit` bounds the entries
 * while `total` stays the whole trail's count.
 */
class AuditWebHandlerTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private inline fun <reified T> decode(json: String): T =
        AppJson.moshi.adapter(T::class.java).fromJson(json) ?: error("Decoded to null: $json")

    private var nowMs = 1_700_000_111_111L

    private val okStamp = 1_700_000_111_111L
    private val errorStamp = 1_800_000_222_222L

    private fun handler(): AuditWebHandler {
        val log = AuditLog(
            file = java.io.File(tmp.root, "audit_log.json"),
            nowMs = { nowMs },
        )
        log.record(
            action = "PUT /api/settings",
            detail = "detail-ok-alpha",
            outcome = AuditEntry.OUTCOME_OK,
            remoteIp = "192.0.2.10",
            actorKind = AuditEntry.ACTOR_SESSION,
            role = "admin",
            sessionPrefix = "abc123abc123",
        )
        nowMs = errorStamp
        log.record(
            action = "login.failed",
            detail = "bad password",
            outcome = AuditEntry.OUTCOME_ERROR,
            remoteIp = "198.51.100.25",
            actorKind = AuditEntry.ACTOR_TOKEN,
            role = "admin",
        )
        return AuditWebHandler(log)
    }

    private fun assertEntry(expected: AuditEntryDto, actual: AuditEntryDto) {
        assertEquals("timestampMs", expected.timestampMs, actual.timestampMs)
        assertEquals("action", expected.action, actual.action)
        assertEquals("detail", expected.detail, actual.detail)
        assertEquals("outcome", expected.outcome, actual.outcome)
        assertEquals("remoteIp", expected.remoteIp, actual.remoteIp)
        assertEquals("actorKind", expected.actorKind, actual.actorKind)
        assertEquals("role", expected.role, actual.role)
        assertEquals("sessionPrefix", expected.sessionPrefix, actual.sessionPrefix)
    }

    @Test
    fun `every audit field passes through newest-first for the ok and the error entry`() {
        val response = decode<AuditLogResponseDto>(handler().list())

        val expectedNewest = AuditEntryDto(
            timestampMs = errorStamp,
            action = "login.failed",
            detail = "bad password",
            outcome = "error",
            remoteIp = "198.51.100.25",
            id = response.entries[0].id,
            actorKind = "token",
            role = "admin",
        )
        val expectedOldest = AuditEntryDto(
            timestampMs = okStamp,
            action = "PUT /api/settings",
            detail = "detail-ok-alpha",
            outcome = "ok",
            remoteIp = "192.0.2.10",
            id = response.entries[1].id,
            actorKind = "session",
            role = "admin",
            sessionPrefix = "abc123abc123",
        )
        // Ids are minted per record: present, and distinct per entry.
        assertEquals(true, response.entries.all { it.id.isNotBlank() })
        assertEquals(true, response.entries[0].id != response.entries[1].id)

        // Whole-object equality first, then field-by-field.
        assertEquals(AuditLogResponseDto(entries = listOf(expectedNewest, expectedOldest), total = 2), response)
        assertEquals(2, response.total)
        assertEquals(2, response.entries.size)
        assertEntry(expectedNewest, response.entries[0])
        assertEntry(expectedOldest, response.entries[1])
        assertEquals("error", response.entries[0].outcome)
        assertEquals("ok", response.entries[1].outcome)
    }

    @Test
    fun `a limited read bounds the entries but total stays the whole trail`() {
        val response = decode<AuditLogResponseDto>(handler().list(limit = 1))

        assertEquals(2, response.total)
        assertEquals(1, response.entries.size)
        assertEntry(
            AuditEntryDto(
                timestampMs = errorStamp,
                action = "login.failed",
                detail = "bad password",
                outcome = "error",
                remoteIp = "198.51.100.25",
                actorKind = "token",
                role = "admin",
            ),
            response.entries.single(),
        )
    }
}
