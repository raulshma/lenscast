package com.raulshma.lenscast.streaming.web

import com.raulshma.lenscast.contracttest.fixtureFile
import com.raulshma.lenscast.contracttest.stringAnyMapAdapter
import com.raulshma.lenscast.core.AppJson
import com.raulshma.lenscast.core.StreamAuthCrypto
import com.raulshma.lenscast.data.SettingsDataStore
import com.raulshma.lenscast.data.StreamAuthSettings
import com.raulshma.lenscast.streaming.SessionRole
import com.raulshma.lenscast.streaming.WebAuthGate
import com.raulshma.lenscast.streaming.model.SuccessResponse
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The credential-rotation verdicts behind POST /api/auth/config: an empty
 * password keeps the stored hash (the write-only-secret contract), rotation
 * with a new password revokes every session, and the enabled-without-usable-
 * credential combinations are rejected without saving. The viewer section
 * follows the same contract with a targeted revocation (viewer sessions
 * only), and the config read redacts the admin username from a viewer-role
 * caller. Deps are mocked; the handler's validation is the decision under test.
 * The store mock folds the handler's editAuthSettings transform onto `current`
 * — the same base the real transaction hands the transform.
 */
class AuthWebHandlerTest {

    private val settingsDataStore = mockk<SettingsDataStore>(relaxed = true)
    private val webAuthGate = mockk<WebAuthGate>(relaxed = true)
    private val saved = slot<StreamAuthSettings>()

    private fun stored(
        enabled: Boolean = true,
        username: String = "dash",
        passwordHash: String = "stored-hash",
        rtspDigestHa1: String = "stored-ha1",
        viewerUsername: String? = null,
        viewerPasswordHash: String? = null,
        sessionsExpire: Boolean = true,
        viewerSessionsExpire: Boolean = true,
        trustForwardedClientIp: Boolean = false,
    ) = StreamAuthSettings(
        enabled = enabled,
        username = username,
        passwordHash = passwordHash,
        rtspDigestHa1 = rtspDigestHa1,
        viewerUsername = viewerUsername,
        viewerPasswordHash = viewerPasswordHash,
        sessionsExpire = sessionsExpire,
        viewerSessionsExpire = viewerSessionsExpire,
        trustForwardedClientIp = trustForwardedClientIp,
    )

    private fun handlerWith(current: StreamAuthSettings): AuthWebHandler {
        every { settingsDataStore.authSettings } returns MutableStateFlow(current)
        coEvery { settingsDataStore.editAuthSettings(any()) } answers {
            val transform = firstArg<(StreamAuthSettings) -> StreamAuthSettings>()
            saved.captured = transform(current)
        }
        return AuthWebHandler(settingsDataStore, webAuthGate)
    }

    private fun put(current: StreamAuthSettings, body: String): String =
        runBlocking { handlerWith(current).put(body) }

    private fun successOf(body: String): Boolean =
        AppJson.moshi.adapter(SuccessResponse::class.java).fromJson(body)!!.success

    private fun nothingSaved() {
        // Rejections throw out of the store call's transform — DataStore
        // abandons that transaction, so nothing ever commits into the slot.
        assertFalse(saved.isCaptured)
        verify(exactly = 0) { webAuthGate.revokeAllSessions() }
        verify(exactly = 0) { webAuthGate.revokeViewerSessions() }
    }

    // ── rotation with a new password ──

    @Test
    fun `a rotation with a new password hashes it and revokes every session`() {
        val response = put(
            stored(),
            """{"enabled":true,"username":"  dash  ","password":"s3cret"}""",
        )

        assertTrue(successOf(response))
        assertTrue(saved.isCaptured)
        assertEquals("dash", saved.captured.username) // the username is stored trimmed
        assertTrue(StreamAuthCrypto.verifyPassword("s3cret", saved.captured.passwordHash))
        assertEquals(
            StreamAuthCrypto.computeRtspDigestHa1("dash", "s3cret"),
            saved.captured.rtspDigestHa1,
        )
        verify(exactly = 1) { webAuthGate.revokeAllSessions() }
    }

    // ── the write-only-secret contract ──

    @Test
    fun `an empty password keeps the stored hash and digest without revoking sessions`() {
        val response = put(
            stored(passwordHash = "stored-hash", rtspDigestHa1 = "stored-ha1"),
            """{"enabled":true,"username":"dash","password":""}""",
        )

        assertTrue(successOf(response))
        assertEquals("stored-hash", saved.captured.passwordHash)
        assertEquals("stored-ha1", saved.captured.rtspDigestHa1)
        // No admin credential actually moved, so live browsers stay signed in.
        verify(exactly = 0) { webAuthGate.revokeAllSessions() }
    }

    @Test
    fun `a username edit without a password is rejected when a digest HA1 exists`() {
        val response = put(
            stored(username = "old", rtspDigestHa1 = "stored-ha1"),
            """{"enabled":true,"username":"new","password":""}""",
        )

        assertFalse(successOf(response))
        nothingSaved()
    }

    @Test
    fun `a username edit without a digest HA1 may keep the stored password`() {
        val response = put(
            stored(username = "old", rtspDigestHa1 = ""),
            """{"enabled":true,"username":"new","password":""}""",
        )

        assertTrue(successOf(response))
        assertEquals("new", saved.captured.username)
        assertEquals("stored-hash", saved.captured.passwordHash)
        verify(exactly = 1) { webAuthGate.revokeAllSessions() }
    }

    @Test
    fun `an admin save that omits the viewer fields preserves the pair`() {
        val response = put(
            stored(viewerUsername = "doorbell", viewerPasswordHash = "viewer-hash"),
            """{"enabled":true,"username":"dash","password":""}""",
        )

        assertTrue(successOf(response))
        assertEquals("doorbell", saved.captured.viewerUsername)
        assertEquals("viewer-hash", saved.captured.viewerPasswordHash)
        verify(exactly = 0) { webAuthGate.revokeViewerSessions() }
    }

    // ── rejection verdicts ──

    @Test
    fun `enabling with a blank username is rejected without saving`() {
        val response = put(
            stored(enabled = false),
            """{"enabled":true,"username":"   ","password":"s3cret"}""",
        )

        assertFalse(successOf(response))
        nothingSaved()
    }

    @Test
    fun `enabling with an empty password and no stored hash is rejected`() {
        val response = put(
            stored(enabled = false, passwordHash = ""),
            """{"enabled":true,"username":"dash","password":""}""",
        )

        assertFalse(successOf(response))
        nothingSaved()
    }

    @Test
    fun `disabling auth needs no username and keeps the stored secret`() {
        val response = put(
            stored(enabled = true, username = "dash", passwordHash = "stored-hash"),
            """{"enabled":false,"username":"","password":""}""",
        )

        assertTrue(successOf(response))
        assertEquals(false, saved.captured.enabled)
        assertEquals("stored-hash", saved.captured.passwordHash)
        // Disabling auth must not leave a live admin session that becomes
        // valid again the moment auth is re-enabled.
        verify(exactly = 1) { webAuthGate.revokeAllSessions() }
    }

    @Test
    fun `a null body answers failure without saving`() {
        val response = put(stored(), "null")

        assertFalse(successOf(response))
        nothingSaved()
    }

    // ── the config read ──

    @Test
    fun `the config read never returns the stored secret`() {
        val handler = handlerWith(
            stored(enabled = true, username = "dash", passwordHash = "stored-hash"),
        )
        val json = handler.get()
        val config = AppJson.moshi.adapter(AuthWebHandler.AuthConfigDto::class.java).fromJson(json)!!

        assertEquals(true, config.enabled)
        assertEquals("dash", config.username)
        assertEquals("", config.password)
        assertEquals(false, config.viewerEnabled)
        assertFalse(config.viewerConfigured)
        assertNull(config.viewerUsername)
    }

    // ── the viewer section of the config read ──

    @Test
    fun `the admin view of the config shows both usernames and viewer state`() {
        val handler = handlerWith(
            stored(
                enabled = true,
                username = "dash",
                viewerUsername = "doorbell",
                viewerPasswordHash = "viewer-hash",
            ),
        )
        val config = parse(handler.get())
        assertTrue(config.viewerEnabled == true)
        assertTrue(config.viewerConfigured)
        assertEquals("doorbell", config.viewerUsername)
        assertEquals("dash", config.username)
    }

    @Test
    fun `the viewer view of the config redacts the admin username but shows the viewer's own`() {
        val handler = handlerWith(
            stored(
                enabled = true,
                username = "dash",
                passwordHash = "stored-hash",
                viewerUsername = "doorbell",
                viewerPasswordHash = "viewer-hash",
            ),
        )
        val config = parse(handler.get(callerRole = SessionRole.VIEWER))
        // Defense in depth: the gate already 403s viewer GETs on this route.
        assertEquals("", config.username)
        assertEquals(true, config.enabled)
        assertTrue(config.viewerConfigured)
        assertEquals("doorbell", config.viewerUsername)
        assertEquals("", config.password)
    }

    private fun parse(json: String): AuthWebHandler.AuthConfigDto =
        AppJson.moshi.adapter(AuthWebHandler.AuthConfigDto::class.java).fromJson(json)!!

    // ── the viewer section of the config write ──

    @Test
    fun `enabling the viewer with a username and password hashes it and revokes only viewer sessions`() {
        val response = put(
            stored(),
            """{"enabled":true,"username":"dash","password":"","viewerEnabled":true,"viewerUsername":"doorbell","viewerPassword":"v3ry-secret"}""",
        )

        assertTrue(successOf(response))
        assertTrue(saved.isCaptured)
        assertEquals("doorbell", saved.captured.viewerUsername)
        assertTrue(StreamAuthCrypto.verifyPassword("v3ry-secret", saved.captured.viewerPasswordHash!!))
        verify(exactly = 0) { webAuthGate.revokeAllSessions() }
        verify(exactly = 1) { webAuthGate.revokeViewerSessions() }
    }

    @Test
    fun `an empty viewer password keeps the stored viewer hash without revoking sessions`() {
        val response = put(
            stored(viewerUsername = "doorbell", viewerPasswordHash = "viewer-hash"),
            """{"enabled":true,"username":"dash","password":"","viewerEnabled":true,"viewerUsername":"doorbell","viewerPassword":""}""",
        )

        assertTrue(successOf(response))
        assertEquals("viewer-hash", saved.captured.viewerPasswordHash)
        assertEquals("doorbell", saved.captured.viewerUsername)
        verify(exactly = 0) { webAuthGate.revokeAllSessions() }
        verify(exactly = 0) { webAuthGate.revokeViewerSessions() }
    }

    @Test
    fun `a viewer username edit without a password revokes only viewer sessions`() {
        val response = put(
            stored(viewerUsername = "doorbell", viewerPasswordHash = "viewer-hash"),
            """{"enabled":true,"username":"dash","password":"","viewerEnabled":true,"viewerUsername":"door2","viewerPassword":""}""",
        )

        assertTrue(successOf(response))
        assertEquals("door2", saved.captured.viewerUsername)
        assertEquals("viewer-hash", saved.captured.viewerPasswordHash)
        verify(exactly = 1) { webAuthGate.revokeViewerSessions() }
        verify(exactly = 0) { webAuthGate.revokeAllSessions() }
    }

    @Test
    fun `disabling the viewer clears the pair and revokes only viewer sessions`() {
        val response = put(
            stored(viewerUsername = "doorbell", viewerPasswordHash = "viewer-hash"),
            """{"enabled":true,"username":"dash","password":"","viewerEnabled":false,"viewerUsername":"","viewerPassword":""}""",
        )

        assertTrue(successOf(response))
        assertNull(saved.captured.viewerUsername)
        assertNull(saved.captured.viewerPasswordHash)
        verify(exactly = 1) { webAuthGate.revokeViewerSessions() }
        verify(exactly = 0) { webAuthGate.revokeAllSessions() }
    }

    @Test
    fun `enabling the viewer with a blank username is rejected without saving`() {
        val response = put(
            stored(),
            """{"enabled":true,"username":"dash","password":"","viewerEnabled":true,"viewerUsername":"  ","viewerPassword":"pw"}""",
        )

        assertFalse(successOf(response))
        nothingSaved()
    }

    @Test
    fun `enabling the viewer with an empty password and no stored hash is rejected`() {
        val response = put(
            stored(),
            """{"enabled":true,"username":"dash","password":"","viewerEnabled":true,"viewerUsername":"doorbell","viewerPassword":""}""",
        )

        assertFalse(successOf(response))
        nothingSaved()
    }

    // ── the session roster wire shape ──

    @Test
    fun `listSessions matches the auth-sessions fixture text and map`() {
        every { webAuthGate.sessionsInfo() } returns listOf(
            WebAuthGate.SessionInfo("3f9a1c2e5b7d", 1_788_825_600_000L, SessionRole.ADMIN, remoteIp = "192.0.2.10"),
            // Minted for an account whose sessions never run out: no expiry to send.
            WebAuthGate.SessionInfo("7b4d8e019a6c", null, SessionRole.VIEWER, remoteIp = "198.51.100.25"),
        )
        val handler = handlerWith(stored())
        val json = handler.listSessions()
        val fixtureText = fixtureFile("auth-sessions.json").readText().trim()

        // Byte-exact: the Moshi DTO order (sessions/count, then
        // tokenPrefix/expiresAtMs/role/remoteIp per entry) is the served
        // order, and a null expiry is left out rather than sent as null.
        assertEquals(fixtureText, json)
        // Map equality too, so the pin reads as decoded keys, not only bytes.
        assertEquals(
            stringAnyMapAdapter.fromJson(fixtureText),
            stringAnyMapAdapter.fromJson(json),
        )
        val decoded = AppJson.moshi.adapter(AuthWebHandler.SessionsResponseDto::class.java).fromJson(json)!!
        assertEquals(2, decoded.count)
        assertEquals(listOf("admin", "viewer"), decoded.sessions.map { it.role })
        assertEquals(listOf("192.0.2.10", "198.51.100.25"), decoded.sessions.map { it.remoteIp })
        assertEquals(1_788_825_600_000L, decoded.sessions[0].expiresAtMs)
        assertNull(decoded.sessions[1].expiresAtMs)
    }

    // ── the per-account expiry flags (issue #41) ──

    @Test
    fun `the config read carries both expiry flags as stored`() {
        val handler = handlerWith(stored(sessionsExpire = false, viewerSessionsExpire = true))

        val config = parse(handler.get())

        assertEquals(false, config.sessionsExpire)
        assertEquals(true, config.viewerSessionsExpire)
    }

    @Test
    fun `a write that leaves the expiry flags out keeps the stored values`() {
        // The shape every client sent before the flags existed.
        val response = put(
            stored(sessionsExpire = false, viewerSessionsExpire = false),
            """{"enabled":true,"username":"dash","password":""}""",
        )

        assertTrue(successOf(response))
        assertEquals(false, saved.captured.sessionsExpire)
        assertEquals(false, saved.captured.viewerSessionsExpire)
    }

    @Test
    fun `a write that names an expiry flag saves it and leaves the other alone`() {
        // The admin section's own save: it speaks for its account only.
        val response = put(
            stored(sessionsExpire = true, viewerSessionsExpire = false),
            """{"enabled":true,"username":"dash","password":"","sessionsExpire":false}""",
        )

        assertTrue(successOf(response))
        assertEquals(false, saved.captured.sessionsExpire)
        assertEquals(false, saved.captured.viewerSessionsExpire)
    }

    @Test
    fun `the viewer section's save turns viewer expiry off without touching the admin flag`() {
        val response = put(
            stored(viewerUsername = "doorbell", viewerPasswordHash = "viewer-hash", sessionsExpire = false),
            """{"enabled":true,"username":"dash","password":"","viewerEnabled":true,"viewerUsername":"doorbell","viewerPassword":"","viewerSessionsExpire":false}""",
        )

        assertTrue(successOf(response))
        assertEquals(false, saved.captured.viewerSessionsExpire)
        assertEquals(false, saved.captured.sessionsExpire)
        // A flag is not a credential: nobody is logged out over it.
        verify(exactly = 0) { webAuthGate.revokeViewerSessions() }
        verify(exactly = 0) { webAuthGate.revokeAllSessions() }
    }

    // ── the forwarded-client-IP trust (issue #41 follow-up) ──

    @Test
    fun `the config read carries the forwarded trust as stored`() {
        val handler = handlerWith(stored(trustForwardedClientIp = true))

        val config = parse(handler.get())

        assertEquals(true, config.trustForwardedClientIp)
    }

    @Test
    fun `a write that leaves the forwarded trust out keeps the stored value`() {
        // The shape every client that predates the flag sends — the viewer
        // and companion saves included: neither can clear the trust by
        // saying nothing.
        val response = put(
            stored(trustForwardedClientIp = true),
            """{"enabled":true,"username":"dash","password":""}""",
        )

        assertTrue(successOf(response))
        assertEquals(true, saved.captured.trustForwardedClientIp)
    }

    @Test
    fun `a write that names the forwarded trust saves it, and a flag is not a credential`() {
        val response = put(
            stored(trustForwardedClientIp = false),
            """{"enabled":true,"username":"dash","password":"","trustForwardedClientIp":true}""",
        )

        assertTrue(successOf(response))
        assertEquals(true, saved.captured.trustForwardedClientIp)
        verify(exactly = 0) { webAuthGate.revokeViewerSessions() }
        verify(exactly = 0) { webAuthGate.revokeAllSessions() }
    }

    @Test
    fun `an admin password rotation still revokes every session including viewers`() {
        val response = put(
            stored(viewerUsername = "doorbell", viewerPasswordHash = "viewer-hash"),
            """{"enabled":true,"username":"dash","password":"new-admin-pass","viewerEnabled":true,"viewerUsername":"doorbell","viewerPassword":""}""",
        )

        assertTrue(successOf(response))
        verify(exactly = 1) { webAuthGate.revokeAllSessions() }
        // The blanket revocation subsumes the viewer one.
        verify(exactly = 0) { webAuthGate.revokeViewerSessions() }
    }

    // ── revokeSession: the prefix reaches the gate verbatim, verdict mapped ──

    @Test
    fun `revokeSession passes the prefix verbatim and maps a revoked verdict to success`() {
        val sent = slot<String>()
        every { webAuthGate.revokeSessionByPrefix(capture(sent)) } returns true
        val handler = AuthWebHandler(settingsDataStore, webAuthGate)

        val response = handler.revokeSession("abc12345")

        assertTrue(successOf(response))
        assertEquals("abc12345", sent.captured)
        verify(exactly = 1) { webAuthGate.revokeSessionByPrefix("abc12345") }
        verify(exactly = 0) { webAuthGate.revokeSessionByPrefix("deadbeef") }
    }

    @Test
    fun `revokeSession passes the prefix verbatim and maps a miss to failure`() {
        val sent = slot<String>()
        every { webAuthGate.revokeSessionByPrefix(capture(sent)) } returns false
        val handler = AuthWebHandler(settingsDataStore, webAuthGate)

        val response = handler.revokeSession("deadbeef")

        assertFalse(successOf(response))
        assertEquals("deadbeef", sent.captured)
        verify(exactly = 1) { webAuthGate.revokeSessionByPrefix("deadbeef") }
        verify(exactly = 0) { webAuthGate.revokeSessionByPrefix("abc12345") }
    }
}
