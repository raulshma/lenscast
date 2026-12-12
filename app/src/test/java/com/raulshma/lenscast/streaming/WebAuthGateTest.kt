package com.raulshma.lenscast.streaming

import com.raulshma.lenscast.core.StreamAuthCrypto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WebAuthGateTest {

    private var nowMs = 1_000_000L

    // ── helpers ──

    /** The gate under test over a fake clock this test advances by hand. */
    private fun gate(
        username: String? = USER,
        password: String? = PASSWORD,
    ): WebAuthGate = WebAuthGate(clock = { nowMs }).apply {
        if (username != null && password != null) {
            setCredentials(username, StreamAuthCrypto.hashPassword(password))
        }
    }

    private fun WebAuthGate.loginAs(
        user: String = USER,
        pass: String = PASSWORD,
        ip: String = CLIENT_IP,
    ): WebAuthGate.LoginResult = login(ip, user, pass)

    private fun cookie(token: String): String = "${WebAuthGate.COOKIE_NAME}=$token"

    /** Burns the rate-limit budget: ten checked-and-rejected bad attempts. */
    private fun WebAuthGate.exhaustAttemptBudget(ip: String = CLIENT_IP) {
        repeat(10) { attempt ->
            val result = loginAs(pass = "wrong-$attempt", ip = ip)
            assertEquals(WebAuthGate.LoginFailure.InvalidCredentials, result.failure)
        }
    }

    // ── login ──

    @Test
    fun `correct password logs in and mints a session token`() {
        val gate = gate()
        val result = gate.loginAs()
        assertTrue(result.success)
        assertNull(result.failure)
        assertNull(result.error)
        assertFalse(result.token.isNullOrBlank())
        assertTrue(gate.authenticate(cookie(result.token!!)))
    }

    @Test
    fun `wrong password fails with invalid credentials`() {
        val result = gate().loginAs(pass = "wrong")
        assertFalse(result.success)
        assertNull(result.token)
        assertEquals("Invalid credentials", result.error)
        assertEquals(WebAuthGate.LoginFailure.InvalidCredentials, result.failure)
    }

    @Test
    fun `wrong username fails with invalid credentials`() {
        val result = gate().loginAs(user = "intruder")
        assertFalse(result.success)
        assertNull(result.token)
        assertEquals("Invalid credentials", result.error)
        assertEquals(WebAuthGate.LoginFailure.InvalidCredentials, result.failure)
    }

    @Test
    fun `login without configured credentials is not configured`() {
        val gate = gate(username = null)
        assertFalse(gate.isEnabled)
        val result = gate.loginAs()
        assertFalse(result.success)
        assertNull(result.token)
        assertEquals("Auth not configured", result.error)
        assertEquals(WebAuthGate.LoginFailure.NotConfigured, result.failure)
    }

    @Test
    fun `a blank password hash disables the gate`() {
        val gate = WebAuthGate(clock = { nowMs }).apply { setCredentials(USER, "   ") }
        assertFalse(gate.isEnabled)
        assertEquals(WebAuthGate.LoginFailure.NotConfigured, gate.loginAs().failure)
    }

    // ── login rate limiting ──

    @Test
    fun `eleventh attempt is rate limited even with the correct password`() {
        val gate = gate()
        gate.exhaustAttemptBudget()
        val eleventh = gate.loginAs()
        assertFalse(eleventh.success)
        assertNull(eleventh.token)
        assertEquals("Too many attempts. Try again later.", eleventh.error)
        assertEquals(WebAuthGate.LoginFailure.RateLimited, eleventh.failure)
    }

    @Test
    fun `lockout window lasts exactly sixty seconds`() {
        val gate = gate()
        val windowStartMs = nowMs
        gate.exhaustAttemptBudget()
        // The next attempt arms the 60s lockout...
        assertEquals(WebAuthGate.LoginFailure.RateLimited, gate.loginAs(pass = "wrong").failure)
        // ...still locked one millisecond before the mark...
        nowMs = windowStartMs + 59_999
        assertEquals(WebAuthGate.LoginFailure.RateLimited, gate.loginAs().failure)
        // ...and open again exactly at it.
        nowMs = windowStartMs + 60_000
        assertTrue(gate.loginAs().success)
    }

    @Test
    fun `the rate limit counts attempts per client ip`() {
        val gate = gate()
        gate.exhaustAttemptBudget(ip = "10.0.0.9")
        // A different client's budget is untouched.
        assertTrue(gate.loginAs(ip = "10.0.0.8").success)
    }

    // ── sessions ──

    @Test
    fun `session survives until exactly the twenty-four-hour mark`() {
        val gate = gate()
        val loginTimeMs = nowMs
        val sessionCookie = cookie(gate.loginAs().token!!)
        nowMs = loginTimeMs + WebAuthGate.SESSION_DURATION_MS
        assertTrue(gate.authenticate(sessionCookie))
        nowMs = loginTimeMs + WebAuthGate.SESSION_DURATION_MS + 1
        assertFalse(gate.authenticate(sessionCookie))
    }

    @Test
    fun `authenticate rejects missing malformed and unknown tokens`() {
        val gate = gate()
        assertFalse(gate.authenticate(null))
        assertFalse(gate.authenticate("garbage"))
        assertFalse(gate.authenticate(cookie("unknown-token")))
        assertTrue(gate.authenticate(cookie(gate.loginAs().token!!)))
    }

    @Test
    fun `authenticate lets everything through when auth is disabled`() {
        val gate = gate(username = null)
        assertTrue(gate.authenticate(null))
        assertTrue(gate.authenticate(cookie("anything")))
    }

    @Test
    fun `logout invalidates the session token`() {
        val gate = gate()
        val sessionCookie = cookie(gate.loginAs().token!!)
        assertTrue(gate.authenticate(sessionCookie))
        gate.logout(gate.tokenFromCookie(sessionCookie))
        assertFalse(gate.authenticate(sessionCookie))
    }

    // ── CSRF origin checks ──

    @Test
    fun `a requested-with header is csrf safe on its own`() {
        val gate = gate()
        assertTrue(gate.isCsrfSafe(originHeader = null, hasRequestedWithHeader = true, port = 8080))
    }

    @Test
    fun `localhost and loopback origins at the server port are csrf safe`() {
        val gate = gate()
        assertTrue(gate.isCsrfSafe("http://localhost:8080", hasRequestedWithHeader = false, port = 8080))
        assertTrue(gate.isCsrfSafe("http://127.0.0.1:8080", hasRequestedWithHeader = false, port = 8080))
    }

    @Test
    fun `an origin is compared by scheme host and port`() {
        val gate = gate()
        assertFalse(gate.isCsrfSafe("http://localhost:8081", hasRequestedWithHeader = false, port = 8080))
        assertFalse(gate.isCsrfSafe("https://localhost:8080", hasRequestedWithHeader = false, port = 8080))
        assertFalse(gate.isCsrfSafe("http://evil.example", hasRequestedWithHeader = false, port = 8080))
    }

    @Test
    fun `an unparseable origin is not csrf safe`() {
        val gate = gate()
        assertFalse(gate.isCsrfSafe("not a uri", hasRequestedWithHeader = false, port = 8080))
    }

    @Test
    fun `no origin and no requested-with header is not csrf safe`() {
        val gate = gate()
        assertFalse(gate.isCsrfSafe(originHeader = null, hasRequestedWithHeader = false, port = 8080))
    }

    // ── viewer roles (login ladder, sessions, targeted revocation) ──

    private fun gateWithViewer(
        user: String = USER,
        password: String = PASSWORD,
        viewerUser: String? = VIEWER_USER,
        viewerPass: String? = VIEWER_PASSWORD,
    ): WebAuthGate = WebAuthGate(clock = { nowMs }).apply {
        setCredentials(user, StreamAuthCrypto.hashPassword(password))
        if (viewerUser != null && viewerPass != null) {
            setViewerCredentials(viewerUser, StreamAuthCrypto.hashPassword(viewerPass))
        }
    }

    @Test
    fun `admin credentials mint an admin session`() {
        val gate = gateWithViewer()
        val result = gate.loginAs()
        assertTrue(result.success)
        assertEquals(SessionRole.ADMIN, result.role)
        assertEquals(SessionRole.ADMIN, gate.sessionRoleFor(cookie(result.token!!)))
    }

    @Test
    fun `viewer credentials mint a viewer session`() {
        val gate = gateWithViewer()
        val result = gate.login(CLIENT_IP, VIEWER_USER, VIEWER_PASSWORD)
        assertTrue(result.success)
        assertEquals(SessionRole.VIEWER, result.role)
        assertTrue(gate.authenticate(cookie(result.token!!)))
        assertEquals(SessionRole.VIEWER, gate.sessionRoleFor(cookie(result.token!!)))
    }

    @Test
    fun `viewer password with the admin username fails like any other wrong password`() {
        val gate = gateWithViewer()
        val result = gate.loginAs(pass = VIEWER_PASSWORD)
        assertFalse(result.success)
        assertNull(result.token)
        assertEquals(WebAuthGate.LoginFailure.InvalidCredentials, result.failure)
        assertEquals("Invalid credentials", result.error)
    }

    @Test
    fun `both-wrong and admin-username-viewer-password failures are identical`() {
        val gate = gateWithViewer()
        val bothWrong = gate.loginAs(user = "intruder", pass = "nope")
        val viewerPassAdminUser = gate.loginAs(pass = VIEWER_PASSWORD)
        assertEquals(bothWrong.failure, viewerPassAdminUser.failure)
        assertEquals(bothWrong.error, viewerPassAdminUser.error)
        assertEquals(bothWrong.success, viewerPassAdminUser.success)
    }

    @Test
    fun `viewer credentials without a configured viewer pair fail as invalid`() {
        val gate = gateWithViewer(viewerUser = null, viewerPass = null)
        val result = gate.login(CLIENT_IP, VIEWER_USER, VIEWER_PASSWORD)
        assertFalse(result.success)
        assertEquals("Invalid credentials", result.error)
        assertEquals(WebAuthGate.LoginFailure.InvalidCredentials, result.failure)
        assertFalse(gate.isViewerConfigured)
    }

    @Test
    fun `the login ladder shares one rate-limit budget per ip`() {
        val gate = gateWithViewer()
        // Ten bad viewer attempts exhaust the budget...
        repeat(10) {
            assertEquals(
                WebAuthGate.LoginFailure.InvalidCredentials,
                gate.login(CLIENT_IP, VIEWER_USER, "wrong-$it").failure,
            )
        }
        // ...and even the correct admin password is then locked out.
        assertEquals(WebAuthGate.LoginFailure.RateLimited, gate.loginAs().failure)
    }

    @Test
    fun `revoking viewer sessions leaves admin sessions signed in`() {
        val gate = gateWithViewer()
        val adminToken = gate.loginAs().token!!
        val viewerToken = gate.login(CLIENT_IP, VIEWER_USER, VIEWER_PASSWORD).token!!
        gate.revokeViewerSessions()
        assertTrue(gate.authenticate(cookie(adminToken)))
        assertFalse(gate.authenticate(cookie(viewerToken)))
    }

    @Test
    fun `revoking viewer sessions with none present is a harmless no-op`() {
        val gate = gateWithViewer()
        val adminToken = gate.loginAs().token!!
        gate.revokeViewerSessions()
        assertTrue(gate.authenticate(cookie(adminToken)))
    }

    @Test
    fun `sessions info carries the role of each session`() {
        val gate = gateWithViewer()
        gate.loginAs()
        gate.login(CLIENT_IP, VIEWER_USER, VIEWER_PASSWORD)
        val roles = gate.sessionsInfo().map { it.role }.sortedBy { it.wireName }
        assertEquals(listOf(SessionRole.ADMIN, SessionRole.VIEWER), roles)
    }

    @Test
    fun `the roster spells twelve characters of each token and no more`() {
        val gate = gateWithViewer()
        val adminToken = gate.loginAs().token!!
        // The roster reads soonest end first; the second sign-in lands a
        // tick later, so its deadline really is the later one — under a
        // frozen clock the two tie and the order is the map's, not the sign-in's.
        nowMs += 1
        val viewerToken = gate.login(CLIENT_IP, VIEWER_USER, VIEWER_PASSWORD).token!!

        val roster = gate.sessionsInfo()
        assertEquals(listOf(adminToken.take(12), viewerToken.take(12)), roster.map { it.tokenPrefix })
        assertTrue(adminToken.length > 12)
    }

    @Test
    fun `sessions info carries the address each session signed in from`() {
        val gate = gateWithViewer()
        gate.loginAs(ip = "192.0.2.10")
        // Distinct deadlines, or the roster order of the two is the map's.
        nowMs += 1
        gate.login("198.51.100.25", VIEWER_USER, VIEWER_PASSWORD)

        assertEquals(
            listOf("192.0.2.10", "198.51.100.25"),
            gate.sessionsInfo().map { it.remoteIp },
        )
    }

    @Test
    fun `a session minted for a caller with no known address carries none`() {
        val gate = gate()
        gate.login(clientIp = null, username = USER, password = PASSWORD)

        assertEquals("", gate.sessionsInfo().single().remoteIp)
    }

    // ── revoking by the id the roster spells ──

    /**
     * A persistence hook preloaded with [tokens] — real minting cannot be
     * made to produce a shared prefix, and these tests need two. It keeps
     * whatever the gate saves, so a removal is seen in both places.
     */
    private class PreloadedSessions(vararg tokens: String) : WebAuthGate.SessionPersistence {
        val saved = LinkedHashMap<String, WebAuthGate.StoredSession>()

        init {
            tokens.forEachIndexed { index, token ->
                saved[token] = WebAuthGate.StoredSession(expiresAtMs = 2_000_000L + index, role = SessionRole.ADMIN)
            }
        }

        override fun loadSessions(): Map<String, WebAuthGate.StoredSession> = saved

        override fun saveSessions(sessions: Map<String, WebAuthGate.StoredSession>) {
            saved.clear()
            saved.putAll(sessions)
        }
    }

    @Test
    fun `revoking by prefix removes every session that shares it`() {
        val sharedPrefix = "abcd1234ef56"
        val store = PreloadedSessions(sharedPrefix + "0".repeat(52), sharedPrefix + "1".repeat(52))
        val gate = WebAuthGate(clock = { nowMs }, sessionPersistence = store)

        // Two sessions under one roster id: one revoke clears the id.
        assertEquals(listOf(sharedPrefix, sharedPrefix), gate.sessionsInfo().map { it.tokenPrefix })
        assertTrue(gate.revokeSessionByPrefix(sharedPrefix))
        assertTrue(gate.sessionsInfo().isEmpty())
        assertTrue(store.saved.isEmpty())
    }

    @Test
    fun `a shorter prefix still revokes the session it names`() {
        val token = "abcd1234ef56" + "0".repeat(52)
        val store = PreloadedSessions(token)
        val gate = WebAuthGate(clock = { nowMs }, sessionPersistence = store)

        // A page that loaded before the roster widened still holds eight characters.
        assertTrue(gate.revokeSessionByPrefix(token.take(8)))
        assertTrue(store.saved.isEmpty())
    }

    @Test
    fun `a prefix naming no live session revokes nothing`() {
        val token = "abcd1234ef56" + "0".repeat(52)
        val gate = WebAuthGate(clock = { nowMs }, sessionPersistence = PreloadedSessions(token))

        assertFalse(gate.revokeSessionByPrefix("ffff0000ffff"))
        assertEquals(1, gate.sessionsInfo().size)
    }

    @Test
    fun `an empty prefix revokes nothing`() {
        val token = "abcd1234ef56" + "0".repeat(52)
        val gate = WebAuthGate(clock = { nowMs }, sessionPersistence = PreloadedSessions(token))

        // Every token starts with the empty string; none may go for it.
        assertFalse(gate.revokeSessionByPrefix(""))
        assertEquals(1, gate.sessionsInfo().size)
    }

    // ── the per-account expiry policy (issue #41) ──

    @Test
    fun `a sign-in for an account whose sessions never expire gets no expiry`() {
        val gate = gateWithViewer()
        gate.setSessionExpiryPolicy(adminSessionsExpire = false, viewerSessionsExpire = true)

        val admin = gate.loginAs()
        val viewer = gate.login(CLIENT_IP, VIEWER_USER, VIEWER_PASSWORD)

        // Each flag speaks for its own account's sign-ins.
        assertTrue(admin.neverExpires)
        assertFalse(viewer.neverExpires)
        val roster = gate.sessionsInfo()
        assertNull(roster.single { it.role == SessionRole.ADMIN }.expiresAtMs)
        assertEquals(
            nowMs + WebAuthGate.SESSION_DURATION_MS,
            roster.single { it.role == SessionRole.VIEWER }.expiresAtMs,
        )
    }

    @Test
    fun `a never-expiring session outlives the day and the year`() {
        val gate = gateWithViewer()
        gate.setSessionExpiryPolicy(adminSessionsExpire = false, viewerSessionsExpire = false)
        val adminToken = gate.loginAs().token!!
        val viewerToken = gate.login(CLIENT_IP, VIEWER_USER, VIEWER_PASSWORD).token!!

        nowMs += 400L * 24 * 60 * 60 * 1000

        assertTrue(gate.authenticate(cookie(adminToken)))
        assertTrue(gate.authenticate(cookie(viewerToken)))
    }

    @Test
    fun `turning expiry back on gives that account's live sessions a day from now`() {
        val gate = gateWithViewer()
        gate.setSessionExpiryPolicy(adminSessionsExpire = false, viewerSessionsExpire = false)
        val adminToken = gate.loginAs().token!!
        val viewerToken = gate.login(CLIENT_IP, VIEWER_USER, VIEWER_PASSWORD).token!!
        nowMs += 3_600_000L
        val tightenedAtMs = nowMs

        gate.setSessionExpiryPolicy(adminSessionsExpire = true, viewerSessionsExpire = false)

        val deadlineMs = tightenedAtMs + WebAuthGate.SESSION_DURATION_MS
        val roster = gate.sessionsInfo()
        assertEquals(deadlineMs, roster.single { it.role == SessionRole.ADMIN }.expiresAtMs)
        // The viewer account kept its rule: its session still never runs out.
        assertNull(roster.single { it.role == SessionRole.VIEWER }.expiresAtMs)
        nowMs = deadlineMs
        assertTrue(gate.authenticate(cookie(adminToken)))
        nowMs = deadlineMs + 1
        assertFalse(gate.authenticate(cookie(adminToken)))
        assertTrue(gate.authenticate(cookie(viewerToken)))
    }

    @Test
    fun `turning expiry off leaves live sessions their deadline and the next sign-in none`() {
        val gate = gate()
        val signedInAtMs = nowMs
        val oldToken = gate.loginAs().token!!

        nowMs += 3_600_000L
        gate.setSessionExpiryPolicy(adminSessionsExpire = false, viewerSessionsExpire = true)

        // Its cookie was minted to die with it, so the record keeps that end.
        assertEquals(
            signedInAtMs + WebAuthGate.SESSION_DURATION_MS,
            gate.sessionsInfo().single { it.expiresAtMs != null }.expiresAtMs,
        )
        val fresh = gate.loginAs()
        assertTrue(fresh.neverExpires)

        nowMs = signedInAtMs + WebAuthGate.SESSION_DURATION_MS + 1
        assertFalse(gate.authenticate(cookie(oldToken)))
        assertTrue(gate.authenticate(cookie(fresh.token!!)))
    }

    /**
     * A gate's sessions as a restart hands them back: it keeps whatever the
     * gate saves, and counts the saves.
     */
    private class RestartedStore(vararg records: Pair<String, WebAuthGate.StoredSession>) :
        WebAuthGate.SessionPersistence {

        val saved = LinkedHashMap<String, WebAuthGate.StoredSession>(records.toMap())
        var saves = 0

        override fun loadSessions(): Map<String, WebAuthGate.StoredSession> = saved

        override fun saveSessions(sessions: Map<String, WebAuthGate.StoredSession>) {
            saves++
            saved.clear()
            saved.putAll(sessions)
        }
    }

    private val immortalToken = "abcd1234ef56" + "0".repeat(52)

    private fun restartedGate(): Pair<WebAuthGate, RestartedStore> {
        val store = RestartedStore(
            immortalToken to WebAuthGate.StoredSession(expiresAtMs = null, role = SessionRole.ADMIN),
        )
        return WebAuthGate(clock = { nowMs }, sessionPersistence = store) to store
    }

    @Test
    fun `the first policy a gate hears is its baseline not a change`() {
        // The settings store replays its defaults until the first disk read
        // lands, and the applier hands that placeholder to the gate before
        // the saved flag follows it: expiry "on", then the saved "off".
        val (gate, store) = restartedGate()

        gate.setSessionExpiryPolicy(adminSessionsExpire = true, viewerSessionsExpire = true)
        assertNull(
            "the placeholder must not cut a restored session down",
            gate.sessionsInfo().single().expiresAtMs,
        )
        gate.setSessionExpiryPolicy(adminSessionsExpire = false, viewerSessionsExpire = true)
        assertNull(gate.sessionsInfo().single().expiresAtMs)
        assertEquals("nothing moved, so nothing was written", 0, store.saves)
    }

    @Test
    fun `a real switch back to expiry after the baseline still tightens and persists`() {
        val (gate, store) = restartedGate()
        gate.setSessionExpiryPolicy(adminSessionsExpire = false, viewerSessionsExpire = true)

        nowMs += 3_600_000L
        gate.setSessionExpiryPolicy(adminSessionsExpire = true, viewerSessionsExpire = true)

        assertEquals(nowMs + WebAuthGate.SESSION_DURATION_MS, store.saved.getValue(immortalToken).expiresAtMs)
        assertEquals(1, store.saves)
    }

    @Test
    fun `the roster lists sessions that never run out last oldest sign-in first`() {
        val gate = gateWithViewer()
        gate.setSessionExpiryPolicy(adminSessionsExpire = false, viewerSessionsExpire = true)
        val older = gate.loginAs().token!!
        nowMs += 1_000L
        val withDeadline = gate.login(CLIENT_IP, VIEWER_USER, VIEWER_PASSWORD).token!!
        nowMs += 1_000L
        val newer = gate.loginAs().token!!

        // Signed in before both, yet after the one that has an end.
        assertEquals(
            listOf(withDeadline.take(12), older.take(12), newer.take(12)),
            gate.sessionsInfo().map { it.tokenPrefix },
        )
    }

    @Test
    fun `clearing viewer credentials stops viewer logins but keeps admin`() {
        val gate = gateWithViewer()
        gate.setViewerCredentials(null, null)
        assertFalse(gate.isViewerConfigured)
        assertEquals(WebAuthGate.LoginFailure.InvalidCredentials, gate.login(CLIENT_IP, VIEWER_USER, VIEWER_PASSWORD).failure)
        assertTrue(gate.loginAs().success)
    }

    // ── basic (RFC 7617) ──

    @Test
    fun `basic presentation of the admin pair answers admin`() {
        assertEquals(SessionRole.ADMIN, gate().basicRole(USER, PASSWORD))
    }

    @Test
    fun `basic presentation of the viewer pair answers viewer`() {
        assertEquals(SessionRole.VIEWER, gateWithViewer().basicRole(VIEWER_USER, VIEWER_PASSWORD))
    }

    @Test
    fun `basic wrong password answers null without revealing the username`() {
        val gate = gateWithViewer()
        assertNull(gate.basicRole(USER, "wrong"))
        assertNull(gate.basicRole(VIEWER_USER, "wrong"))
        assertNull(gate.basicRole("nobody", PASSWORD))
    }

    @Test
    fun `basic with auth disabled passes as admin like authenticate does`() {
        assertEquals(SessionRole.ADMIN, gate(username = null).basicRole("anyone", "anything"))
    }

    @Test
    fun `basic credential guessing is rate limited per username`() {
        val gate = gate()
        repeat(10) { attempt -> assertNull(gate.basicRole(USER, "wrong-$attempt")) }
        // Locked: even the CORRECT password is refused inside the window —
        // then time travel past the lockout re-arms the pair.
        assertNull(gate.basicRole(USER, PASSWORD))
        nowMs += 2 * 60_000L
        assertEquals(SessionRole.ADMIN, gate.basicRole(USER, PASSWORD))
    }

    @Test
    fun `basic cache invalidates when credentials rotate and respects lockout`() {
        val gate = gateWithViewer()
        assertEquals(SessionRole.ADMIN, gate.basicRole(USER, PASSWORD))
        assertEquals(SessionRole.VIEWER, gate.basicRole(VIEWER_USER, VIEWER_PASSWORD))

        // Rotating password invalidates cached verification immediately.
        gate.setCredentials(USER, StreamAuthCrypto.hashPassword("new pass"))
        assertNull(gate.basicRole(USER, PASSWORD))
        assertEquals(SessionRole.ADMIN, gate.basicRole(USER, "new pass"))

        // Exhausting failed attempts still locks out even after a prior cached hit.
        repeat(10) { attempt -> assertNull(gate.basicRole(VIEWER_USER, "wrong-$attempt")) }
        assertNull(gate.basicRole(VIEWER_USER, VIEWER_PASSWORD))
    }

    companion object {
        private const val USER = "admin"
        private const val PASSWORD = "correct horse battery staple"
        private const val VIEWER_USER = "doorbell"
        private const val VIEWER_PASSWORD = "peek viewer pass"
        private const val CLIENT_IP = "10.0.0.7"
    }
}
