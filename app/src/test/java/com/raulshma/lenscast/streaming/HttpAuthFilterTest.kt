package com.raulshma.lenscast.streaming

import com.raulshma.lenscast.contracttest.fixtureFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HttpAuthFilterTest {

    // The auth probe fixtures are byte-exact captures of the filter's
    // deterministic hand-built strings (web/contract/auth-*.json), so a
    // probe shape change fails here first and must move the fixture — and
    // with it the web/companion pins — in lockstep.
    private fun fixtureText(name: String): String = fixtureFile(name).readText().trim()

    private fun bodyText(result: HttpResult): String =
        (result.body as HttpResult.ResponseBody.Text).text

    private fun disabledGate() = WebAuthGate()

    private fun enabledGate(): WebAuthGate =
        WebAuthGate().apply { setCredentials("admin", "bogus-hash") }

    private val apiToken = "lenscast-api-token-3f9a"

    private fun tokenGate(): WebAuthGate =
        WebAuthGate().apply {
            setApiTokenProvider {
                WebAuthGate.ApiTokenConfig(enabled = true, hash = com.raulshma.lenscast.core.StreamAuthCrypto.sha256Hex(apiToken))
            }
        }

    // Routing

    @Test
    fun `non-auth route returns null from bodyless handler`() {
        val filter = HttpAuthFilter(disabledGate(), port = 8080)
        assertNull(filter.handleBodylessAuthRoute("GET", "/api/settings", emptyMap()))
        assertNull(filter.handleBodylessAuthRoute("GET", "/stream", emptyMap()))
    }

    @Test
    fun `login route matches POST only`() {
        val filter = HttpAuthFilter(disabledGate(), port = 8080)
        assertTrue(filter.isLoginRoute("POST", "/api/auth/login"))
        assertNull(filter.handleBodylessAuthRoute("GET", "/api/auth/login", emptyMap()))
    }

    @Test
    fun `protected routes are api stream audio and snapshot`() {
        val filter = HttpAuthFilter(disabledGate(), port = 8080)
        assertTrue(filter.isProtectedRoute("/api/settings"))
        assertTrue(filter.isProtectedRoute("/stream"))
        assertTrue(filter.isProtectedRoute("/stream.ts"))
        assertTrue(filter.isProtectedRoute("/audio"))
        assertTrue(filter.isProtectedRoute("/snapshot?highres=1"))
        // Media routes answer a 401 with the WWW-Authenticate Basic shape
        // (ffmpeg/tinyCam parse that; a bare 401 form-redirect loop would not).
        assertTrue(filter.isMediaRoute("/stream"))
        assertTrue(filter.isMediaRoute("/stream.ts"))
        assertTrue(filter.isMediaRoute("/audio"))
        assertEquals(false, filter.isMediaRoute("/api/settings"))
        assertEquals(false, filter.isProtectedRoute("/index.html"))
        assertEquals(false, filter.isProtectedRoute("/"))
    }

    // Gate disabled: everything passes, nothing required

    @Test
    fun `status reports not required when gate disabled`() {
        val filter = HttpAuthFilter(disabledGate(), port = 8080)
        val result = filter.handleBodylessAuthRoute("GET", "/api/auth/status", emptyMap())!!
        assertEquals(200, result.statusCode)
        assertEquals("""{"required":false}""", (result.body as HttpResult.ResponseBody.Text).text)
    }

    @Test
    fun `status reports required and matches the auth-status fixture text`() {
        val filter = HttpAuthFilter(enabledGate(), port = 8080)
        val result = filter.handleBodylessAuthRoute("GET", "/api/auth/status", emptyMap())!!
        assertEquals(200, result.statusCode)
        assertEquals(fixtureText("auth-status.json"), bodyText(result))
    }

    @Test
    fun `login reports not required when gate disabled`() {
        val filter = HttpAuthFilter(disabledGate(), port = 8080)
        val result = filter.handleLogin("1.2.3.4", 2, "{}".toByteArray())
        assertEquals(200, result.statusCode)
        assertEquals("""{"required":false}""", (result.body as HttpResult.ResponseBody.Text).text)
    }

    @Test
    fun `protected route is allowed when gate disabled`() {
        val filter = HttpAuthFilter(disabledGate(), port = 8080)
        assertNull(filter.authorize("GET", "/api/settings", emptyMap()))
    }

    // Login body handling (gate enabled, unknown user stays clear of device crypto)

    @Test
    fun `login without body is rejected`() {
        val filter = HttpAuthFilter(enabledGate(), port = 8080)
        val result = filter.handleLogin("1.2.3.4", 0, ByteArray(0))
        assertEquals(400, result.statusCode)
        assertEquals(
            """{"error":"Missing request body"}""",
            (result.body as HttpResult.ResponseBody.Text).text,
        )
    }

    @Test
    fun `login with malformed json is rejected`() {
        val filter = HttpAuthFilter(enabledGate(), port = 8080)
        val result = filter.handleLogin("1.2.3.4", 6, "{oops!".toByteArray())
        assertEquals(400, result.statusCode)
        assertEquals(
            """{"error":"Invalid request"}""",
            (result.body as HttpResult.ResponseBody.Text).text,
        )
    }

    @Test
    fun `login with blank credentials is rejected`() {
        val filter = HttpAuthFilter(enabledGate(), port = 8080)
        val body = """{"username":"","password":""}""".toByteArray()
        val result = filter.handleLogin("1.2.3.4", body.size, body)
        assertEquals(400, result.statusCode)
        assertEquals(
            """{"error":"Missing credentials"}""",
            (result.body as HttpResult.ResponseBody.Text).text,
        )
    }

    @Test
    fun `login with unknown user fails closed`() {
        val filter = HttpAuthFilter(enabledGate(), port = 8080)
        val body = """{"username":"intruder","password":"nope"}""".toByteArray()
        val result = filter.handleLogin("1.2.3.4", body.size, body)
        assertEquals(401, result.statusCode)
        assertEquals(
            """{"error":"Invalid credentials"}""",
            (result.body as HttpResult.ResponseBody.Text).text,
        )
    }

    @Test
    fun `rate limited login is unauthorized with the lockout message`() {
        val filter = HttpAuthFilter(enabledGate(), port = 8080)
        val body = """{"username":"intruder","password":"nope"}""".toByteArray()
        // Ten bad attempts fill the gate's budget; the eleventh is the lockout.
        repeat(10) { filter.handleLogin("1.2.3.4", body.size, body) }
        val result = filter.handleLogin("1.2.3.4", body.size, body)
        assertEquals(401, result.statusCode)
        assertEquals(
            """{"error":"Too many attempts. Try again later."}""",
            (result.body as HttpResult.ResponseBody.Text).text,
        )
    }

    @Test
    fun `login tolerates whitespace and field order`() {
        val filter = HttpAuthFilter(enabledGate(), port = 8080)
        val body = """{ "password" : "nope" , "username" : "intruder" }""".toByteArray()
        val result = filter.handleLogin("1.2.3.4", body.size, body)
        assertEquals(401, result.statusCode)
    }

    // Gate enabled: authorization

    @Test
    fun `protected route without cookie is unauthorized`() {
        val filter = HttpAuthFilter(enabledGate(), port = 8080)
        val result = filter.authorize("GET", "/api/settings", emptyMap())!!
        assertEquals(401, result.statusCode)
        assertEquals(
            """{"error":"Authentication required"}""",
            (result.body as HttpResult.ResponseBody.Text).text,
        )
    }

    @Test
    fun `state-changing request without csrf cover is forbidden even when gate disabled`() {
        val filter = HttpAuthFilter(disabledGate(), port = 8080)
        val result = filter.authorize("POST", "/api/settings", emptyMap())!!
        assertEquals(403, result.statusCode)
    }

    @Test
    fun `head rides get and skips the csrf check`() {
        val filter = HttpAuthFilter(disabledGate(), port = 8080)
        // No CSRF headers: HEAD is bodyless and state-safe like GET.
        assertNull(filter.authorize("HEAD", "/api/status", emptyMap()))
        // With a session (gate enabled) the same holds.
        val enabled = HttpAuthFilter(enabledGate(), port = 8080)
        assertEquals(401, enabled.authorize("HEAD", "/api/status", emptyMap())!!.statusCode)
    }

    @Test
    fun `requested-with header passes the csrf check`() {
        val filter = HttpAuthFilter(disabledGate(), port = 8080)
        val headers = mapOf("x-requested-with" to "XMLHttpRequest")
        assertNull(filter.authorize("POST", "/api/settings", headers))
    }

    @Test
    fun `local origin passes the csrf check`() {
        val filter = HttpAuthFilter(disabledGate(), port = 8080)
        val headers = mapOf("origin" to "http://localhost:8080")
        assertNull(filter.authorize("POST", "/api/settings", headers))
    }

    @Test
    fun `foreign origin fails the csrf check`() {
        val filter = HttpAuthFilter(disabledGate(), port = 8080)
        val headers = mapOf("origin" to "http://evil.example")
        val result = filter.authorize("POST", "/api/settings", headers)!!
        assertEquals(403, result.statusCode)
    }

    @Test
    fun `logout without cookie is unauthorized`() {
        val filter = HttpAuthFilter(enabledGate(), port = 8080)
        val result = filter.handleBodylessAuthRoute("POST", "/api/auth/logout", emptyMap())!!
        assertEquals(401, result.statusCode)
    }

    @Test
    fun `session without cookie reports unauthenticated`() {
        val filter = HttpAuthFilter(enabledGate(), port = 8080)
        val result = filter.handleBodylessAuthRoute("GET", "/api/auth/session", emptyMap())!!
        assertEquals("""{"authenticated":false}""", (result.body as HttpResult.ResponseBody.Text).text)
    }

    // Credential parsing

    @Test
    fun `credential parser reads flat fields`() {
        val parsed = HttpAuthFilter.parseLoginCredentials(
            """{"username":"admin","password":"s3cret"}""".toByteArray(),
        )!!
        assertEquals("admin", parsed.username)
        assertEquals("s3cret", parsed.password)
    }

    @Test
    fun `credential parser unescapes values`() {
        val parsed = HttpAuthFilter.parseLoginCredentials(
            """{"username":"a\"b","password":"c\\d"}""".toByteArray(),
        )!!
        assertEquals("a\"b", parsed.username)
        assertEquals("c\\d", parsed.password)
    }

    @Test
    fun `login with trailing garbage is rejected`() {
        val filter = HttpAuthFilter(enabledGate(), port = 8080)
        val body = """{"username":"x","password":"y"} trailing""".toByteArray()
        val result = filter.handleLogin("1.2.3.4", body.size, body)
        assertEquals(400, result.statusCode)
        assertEquals(
            """{"error":"Invalid request"}""",
            (result.body as HttpResult.ResponseBody.Text).text,
        )
    }

    @Test
    fun `credential parser rejects non-objects`() {
        assertNull(HttpAuthFilter.parseLoginCredentials("[1,2]".toByteArray()))
        assertNull(HttpAuthFilter.parseLoginCredentials("".toByteArray()))
    }

    @Test
    fun `credential parser defaults missing fields to blank`() {
        val parsed = HttpAuthFilter.parseLoginCredentials("{}".toByteArray())!!
        assertEquals("", parsed.username)
        assertEquals("", parsed.password)
    }

    // API token ladder (header extraction + authorize order)

    @Test
    fun `bearer header authorizes a GET without any session cookie`() {
        val filter = HttpAuthFilter(tokenGate(), port = 8080)
        val headers = mapOf("authorization" to "Bearer $apiToken")
        assertNull(filter.authorize("GET", "/snapshot", headers))
        assertNull(filter.authorize("GET", "/api/settings", headers))
    }

    @Test
    fun `x-api-token header authorizes a GET too`() {
        val filter = HttpAuthFilter(tokenGate(), port = 8080)
        assertNull(filter.authorize("GET", "/snapshot", mapOf("x-api-token" to apiToken)))
    }

    @Test
    fun `the bearer scheme is case-insensitive`() {
        val filter = HttpAuthFilter(tokenGate(), port = 8080)
        assertNull(filter.authorize("GET", "/snapshot", mapOf("authorization" to "bearer $apiToken")))
        assertNull(filter.authorize("GET", "/snapshot", mapOf("authorization" to "BEARER $apiToken")))
    }

    @Test
    fun `a valid token skips the csrf origin check`() {
        val filter = HttpAuthFilter(tokenGate(), port = 8080)
        // GET with a token and no requested-with/origin headers: allowed.
        assertNull(filter.authorize("GET", "/api/settings", mapOf("authorization" to "Bearer $apiToken")))
    }

    @Test
    fun `an invalid token fails closed even with no cookie`() {
        val filter = HttpAuthFilter(tokenGate(), port = 8080)
        val result = filter.authorize("GET", "/snapshot", mapOf("authorization" to "Bearer wrong"))!!
        assertEquals(401, result.statusCode)
    }

    @Test
    fun `a valid token on a state-changing method is denied by the gate`() {
        val filter = HttpAuthFilter(tokenGate(), port = 8080)
        val result = filter.authorize("POST", "/api/settings", mapOf("authorization" to "Bearer $apiToken"))!!
        assertEquals(401, result.statusCode)
    }

    @Test
    fun `a valid token writes the TokenWritePolicy POST routes without a session`() {
        val filter = HttpAuthFilter(tokenGate(), port = 8080)
        assertNull(filter.authorize("POST", "/api/recording/start", mapOf("authorization" to "Bearer $apiToken")))
        assertNull(filter.authorize("POST", "/api/capture", mapOf("x-api-token" to apiToken)))
        assertNull(filter.authorize("POST", "/api/push/unifiedpush", mapOf("authorization" to "Bearer $apiToken")))
    }

    @Test
    fun `a valid token never reaches the auth routes`() {
        val filter = HttpAuthFilter(tokenGate(), port = 8080)
        val result = filter.authorize("GET", "/api/auth/config", mapOf("authorization" to "Bearer $apiToken"))!!
        assertEquals(401, result.statusCode)
    }

    @Test
    fun `a token cannot list browser push subscriptions but a session can`() {
        val gate = WebAuthGate().apply {
            setCredentials("admin", com.raulshma.lenscast.core.StreamAuthCrypto.hashPassword("s3cret"))
            setApiTokenProvider {
                WebAuthGate.ApiTokenConfig(
                    enabled = true,
                    hash = com.raulshma.lenscast.core.StreamAuthCrypto.sha256Hex(apiToken),
                )
            }
        }
        val filter = HttpAuthFilter(gate, port = 8080)
        val tokenHeaders = mapOf("authorization" to "Bearer $apiToken")
        assertEquals(401, filter.authorize("GET", "/api/push/subscriptions", tokenHeaders)!!.statusCode)
        // The same route remains reachable with the browser session cookie.
        assertNull(filter.authorize("GET", "/api/push/subscriptions", mapOf(cookieFor(loginCookie(gate)))))
    }

    @Test
    fun `token header extraction picks bearer then x-api-token`() {
        val filter = HttpAuthFilter(tokenGate(), port = 8080)
        assertEquals(apiToken, filter.apiTokenFrom(mapOf("authorization" to "Bearer $apiToken")))
        assertEquals(apiToken, filter.apiTokenFrom(mapOf("x-api-token" to "  $apiToken ")))
        assertEquals(null, filter.apiTokenFrom(emptyMap()))
        assertEquals(null, filter.apiTokenFrom(mapOf("authorization" to "Basic dXNlcjpwYXNz")))
        assertEquals(null, filter.apiTokenFrom(mapOf("authorization" to "Bearer")))
        assertEquals(null, filter.apiTokenFrom(mapOf("authorization" to "Bearer   ")))
        assertEquals(null, filter.apiTokenFrom(mapOf("x-api-token" to "   ")))
    }

    // Token setting off: presented token headers are inert

    @Test
    fun `a token header is inert while the token setting is off`() {
        // Auth disabled and token disarmed: a stale or garbage bearer header
        // must never 401 a route that is simply public.
        val filter = HttpAuthFilter(disabledGate(), port = 8080)
        assertNull(filter.authorize("GET", "/snapshot", mapOf("authorization" to "Bearer stale-token")))
        assertNull(filter.authorize("GET", "/snapshot", mapOf("x-api-token" to "stale-token")))
    }

    @Test
    fun `a disarmed token header falls through to the cookie ladder`() {
        val gate = WebAuthGate().apply {
            setCredentials("admin", com.raulshma.lenscast.core.StreamAuthCrypto.hashPassword("s3cret"))
            setApiTokenProvider { WebAuthGate.ApiTokenConfig(enabled = false, hash = "ignored") }
        }
        val filter = HttpAuthFilter(gate, port = 8080)
        val cookie = loginCookie(gate)
        // Reached the cookie ladder: the invalid token was not failed closed.
        assertEquals(
            401,
            filter.authorize("GET", "/snapshot", mapOf("authorization" to "Bearer stale"))!!.statusCode,
        )
        val headers = mapOf(
            "authorization" to "Bearer stale",
            "cookie" to "${WebAuthGate.COOKIE_NAME}=$cookie",
        )
        assertNull(filter.authorize("GET", "/snapshot", headers))
    }

    // ── WHEP routes: protected like the stream transports, egress-tokened ──

    @Test
    fun `the whep routes are protected`() {
        val filter = HttpAuthFilter(disabledGate(), port = 8080)
        assertTrue(filter.isWhepRoute("/whep"))
        assertTrue(filter.isWhepRoute("/whep/abc123"))
        assertTrue(filter.isProtectedRoute("/whep"))
        assertTrue(filter.isProtectedRoute("/whep/abc123"))
        assertEquals(false, filter.isWhepRoute("/whep-evil"))
        assertEquals(false, filter.isWhepRoute("/whepo"))
    }

    @Test
    fun `whep requires a cookie when the gate is enabled`() {
        val filter = HttpAuthFilter(enabledGate(), port = 8080)
        assertEquals(401, filter.authorize("POST", "/whep", emptyMap())!!.statusCode)
        assertEquals(401, filter.authorize("DELETE", "/whep/abc123", emptyMap())!!.statusCode)
    }

    @Test
    fun `whep writes ride the csrf check like every cookie method`() {
        // The SDP offer and the teardown are media egress — reads in the
        // stream-transport sense — but they are POST/DELETE on the wire, so a
        // cookie-authenticated request still needs CSRF cover (the browser
        // sends Origin on the dashboard's same-origin POST/DELETE fetches;
        // the client adds X-Requested-With).
        val filter = HttpAuthFilter(disabledGate(), port = 8080)
        val covered = mapOf("x-requested-with" to "XMLHttpRequest")
        assertNull(filter.authorize("POST", "/whep", covered))
        assertNull(filter.authorize("DELETE", "/whep/abc123", covered))
        assertEquals(403, filter.authorize("POST", "/whep", emptyMap())!!.statusCode)
    }

    @Test
    fun `an armed token authorizes the whep verbs by its GET verdict`() {
        val filter = HttpAuthFilter(tokenGate(), port = 8080)
        // Media egress rides the read verdict: curl viewers need no session
        // (and no CSRF cover — header-authenticated requests skip it).
        assertNull(filter.authorize("POST", "/whep", mapOf("authorization" to "Bearer $apiToken")))
        assertNull(filter.authorize("DELETE", "/whep/abc123", mapOf("x-api-token" to apiToken)))
        // An invalid token still fails closed.
        assertEquals(
            401,
            filter.authorize("POST", "/whep", mapOf("authorization" to "Bearer wrong"))!!.statusCode,
        )
    }

    @Test
    fun `a viewer session may take the whep verbs and is denied elsewhere on them`() {
        val gate = viewerGate()
        val filter = HttpAuthFilter(gate, port = 8080)
        val viewer = mapOf(
            cookieFor(gate.login("1.2.3.4", "door", "viewer-pw").token!!),
            "x-requested-with" to "XMLHttpRequest",
        )
        assertNull(filter.authorize("POST", "/whep", viewer))
        assertNull(filter.authorize("DELETE", "/whep/abc123", viewer))
        // Non-verb requests on the path are denied (the transport would 405).
        assertEquals(403, filter.authorize("PUT", "/whep", viewer)!!.statusCode)
    }

    @Test
    fun `a viewer whep denial on a foreign method is audited`() {
        val auditLog = io.mockk.mockk<com.raulshma.lenscast.streaming.web.AuditLog>(relaxed = true)
        val gate = viewerGate()
        val filter = HttpAuthFilter(gate, port = 8080, auditLog = auditLog)
        val viewerToken = gate.login("1.2.3.4", "door", "viewer-pw").token!!
        val viewer = mapOf(
            cookieFor(viewerToken),
            "x-requested-with" to "XMLHttpRequest", // CSRF cover: the denial is the role gate's, not CSRF's
        )
        // The refusal names the address it came from (issue #41).
        filter.authorize("PUT", "/whep", viewer, remoteIp = "192.0.2.10")
        io.mockk.verify(exactly = 1) {
            auditLog.record(
                action = "access.denied",
                detail = "PUT /whep",
                outcome = "error",
                remoteIp = "192.0.2.10",
                actorKind = "session",
                role = "viewer",
                sessionPrefix = viewerToken.take(12),
            )
        }
    }

    @Test
    fun `a token header is inert on whep while the token setting is off`() {
        // Auth disabled and token disarmed: a stale or garbage bearer header
        // must never 401 a route that is simply public — it rides the same
        // public-or-cookie path, CSRF cover included.
        val filter = HttpAuthFilter(disabledGate(), port = 8080)
        val covered = mapOf("authorization" to "Bearer stale", "x-requested-with" to "XMLHttpRequest")
        assertNull(filter.authorize("POST", "/whep", covered))
    }

    private fun loginCookie(gate: WebAuthGate): String {
        val result = gate.login("1.2.3.4", "admin", "s3cret")
        assertTrue(result.success)
        return result.token!!
    }

    // ── viewer sessions: role-bearing answers + the role gate ──

    private fun viewerGate(): WebAuthGate =
        WebAuthGate().apply {
            setCredentials("admin", com.raulshma.lenscast.core.StreamAuthCrypto.hashPassword("admin-pw"))
            setViewerCredentials("door", com.raulshma.lenscast.core.StreamAuthCrypto.hashPassword("viewer-pw"))
        }

    private fun adminGate(): WebAuthGate =
        WebAuthGate().apply {
            setCredentials("admin", com.raulshma.lenscast.core.StreamAuthCrypto.hashPassword("admin-pw"))
        }

    private fun cookieFor(token: String) = "cookie" to "${WebAuthGate.COOKIE_NAME}=$token"

    @Test
    fun `a successful login answers with the session role`() {
        val filter = HttpAuthFilter(adminGate(), port = 8080)
        val body = """{"username":"admin","password":"admin-pw"}""".toByteArray()
        val result = filter.handleLogin("1.2.3.4", body.size, body)
        assertEquals(fixtureText("auth-login.json"), bodyText(result))
    }

    @Test
    fun `a viewer login answers with the viewer role and its session authenticates`() {
        val gate = viewerGate()
        val filter = HttpAuthFilter(gate, port = 8080)
        val body = """{"username":"door","password":"viewer-pw"}""".toByteArray()
        val result = filter.handleLogin("1.2.3.4", body.size, body)
        assertEquals("""{"success":true,"role":"viewer"}""", (result.body as HttpResult.ResponseBody.Text).text)
        // The minted cookie authenticates reads exactly like an admin's.
        val cookie = (result.headers["Set-Cookie"]!!)
            .substringAfter("${WebAuthGate.COOKIE_NAME}=")
            .substringBefore(';')
        assertNull(filter.authorize("GET", "/api/settings", mapOf(cookieFor(cookie))))
    }

    @Test
    fun `the login cookie lives exactly as long as its session`() {
        val filter = HttpAuthFilter(adminGate(), port = 8080)
        val body = """{"username":"admin","password":"admin-pw"}""".toByteArray()

        val cookie = filter.handleLogin("1.2.3.4", body.size, body).headers["Set-Cookie"]!!

        assertTrue(cookie, cookie.endsWith("; Max-Age=${WebAuthGate.SESSION_MAX_AGE_SEC}; HttpOnly; SameSite=Lax"))
        assertEquals(24 * 60 * 60, WebAuthGate.SESSION_MAX_AGE_SEC)
    }

    @Test
    fun `a never-expiring login cookie asks the browser to keep it as long as browsers keep any`() {
        val gate = adminGate()
        gate.setSessionExpiryPolicy(adminSessionsExpire = false, viewerSessionsExpire = true)
        val filter = HttpAuthFilter(gate, port = 8080)
        val body = """{"username":"admin","password":"admin-pw"}""".toByteArray()

        val cookie = filter.handleLogin("1.2.3.4", body.size, body).headers["Set-Cookie"]!!

        // The shared 400-day ceiling: a longer Max-Age is cut to it, not refused.
        assertEquals(400 * 24 * 60 * 60, WebAuthGate.SESSION_PERSISTENT_MAX_AGE_SEC)
        assertTrue(
            cookie,
            cookie.endsWith("; Max-Age=${WebAuthGate.SESSION_PERSISTENT_MAX_AGE_SEC}; HttpOnly; SameSite=Lax"),
        )
    }

    @Test
    fun `the session self check carries the role`() {
        val gate = viewerGate()
        val filter = HttpAuthFilter(gate, port = 8080)
        val adminCookie = cookieFor(gate.login("1.2.3.4", "admin", "admin-pw").token!!)
        assertEquals(
            fixtureText("auth-session.json"),
            bodyText(filter.handleBodylessAuthRoute("GET", "/api/auth/session", mapOf(adminCookie))!!),
        )
        val viewerCookie = cookieFor(gate.login("1.2.3.4", "door", "viewer-pw").token!!)
        assertEquals(
            """{"authenticated":true,"role":"viewer"}""",
            (filter.handleBodylessAuthRoute("GET", "/api/auth/session", mapOf(viewerCookie))!!.body as HttpResult.ResponseBody.Text).text,
        )
        assertEquals(
            """{"authenticated":false}""",
            (filter.handleBodylessAuthRoute("GET", "/api/auth/session", emptyMap())!!.body as HttpResult.ResponseBody.Text).text,
        )
    }

    @Test
    fun `a viewer session may read api routes and transports`() {
        val gate = viewerGate()
        val filter = HttpAuthFilter(gate, port = 8080)
        val viewer = mapOf(cookieFor(gate.login("1.2.3.4", "door", "viewer-pw").token!!))
        assertNull(filter.authorize("GET", "/api/settings", viewer))
        assertNull(filter.authorize("GET", "/api/status", viewer))
        assertNull(filter.authorize("GET", "/stream", viewer))
        assertNull(filter.authorize("GET", "/hls/playlist.m3u8", viewer))
    }

    @Test
    fun `a viewer session is denied the three admin-only reads with 403`() {
        val gate = viewerGate()
        val filter = HttpAuthFilter(gate, port = 8080)
        val viewer = mapOf(cookieFor(gate.login("1.2.3.4", "door", "viewer-pw").token!!))
        for (path in listOf("/api/auth/config", "/api/auth/sessions", "/api/audit")) {
            val result = filter.authorize("GET", path, viewer)!!
            assertEquals("viewer GET $path", 403, result.statusCode)
            assertEquals(
                """{"error":"Admin access required"}""",
                (result.body as HttpResult.ResponseBody.Text).text,
            )
        }
    }

    @Test
    fun `a viewer session is denied every write except logout and talkback`() {
        val gate = viewerGate()
        val filter = HttpAuthFilter(gate, port = 8080)
        val viewerCookie = cookieFor(gate.login("1.2.3.4", "door", "viewer-pw").token!!)
        // CSRF-covered writes (the dashboard's own X-Requested-With): still denied.
        val covered = mapOf(viewerCookie, "x-requested-with" to "XMLHttpRequest")
        for ((method, path) in listOf(
            "POST" to "/api/settings",
            "PUT" to "/api/settings",
            "POST" to "/api/capture",
            "DELETE" to "/api/media/IMG_1.jpg",
            "DELETE" to "/api/stream/clients/1.2.3.4:5000",
            "POST" to "/api/audio/uplink-evil", // not the talkback route
        )) {
            val result = filter.authorize(method, path, covered)!!
            assertEquals("viewer $method $path", 403, result.statusCode)
        }
        // The talkback uplink is viewer-allowed (doorbell intercom use).
        assertNull(filter.authorize("POST", "/api/audio/uplink", covered))
        // Logout never reaches authorize (handled bodyless); a viewer's cookie
        // passes its own authenticate+CSRF ladder.
        val result = filter.handleBodylessAuthRoute("POST", "/api/auth/logout", covered)!!
        assertEquals(200, result.statusCode)
        assertEquals("""{"success":true}""", bodyText(result))
    }

    @Test
    fun `an admin session keeps everything the role gate allows today`() {
        val gate = viewerGate()
        val filter = HttpAuthFilter(gate, port = 8080)
        val admin = mapOf(
            cookieFor(gate.login("1.2.3.4", "admin", "admin-pw").token!!),
            "x-requested-with" to "XMLHttpRequest",
        )
        assertNull(filter.authorize("GET", "/api/auth/config", admin))
        assertNull(filter.authorize("GET", "/api/audit", admin))
        assertNull(filter.authorize("POST", "/api/settings", admin))
    }

    @Test
    fun `a role denial is audited exactly once and an allow is not`() {
        val auditLog = io.mockk.mockk<com.raulshma.lenscast.streaming.web.AuditLog>(relaxed = true)
        val gate = viewerGate()
        val filter = HttpAuthFilter(gate, port = 8080, auditLog = auditLog)
        val viewerToken = gate.login("1.2.3.4", "door", "viewer-pw").token!!
        val viewer = mapOf(cookieFor(viewerToken))
        filter.authorize("GET", "/api/auth/config", viewer)
        io.mockk.verify(exactly = 1) {
            auditLog.record(
                action = "access.denied",
                detail = "GET /api/auth/config",
                outcome = "error",
                remoteIp = "",
                actorKind = "session",
                role = "viewer",
                sessionPrefix = viewerToken.take(12),
            )
        }
        filter.authorize("GET", "/api/settings", viewer)
        io.mockk.verify(exactly = 1) {
            auditLog.record(any(), any(), any(), any(), any(), any(), any())
        }
    }

    @Test
    fun `logout audits with the session actor captured before invalidation`() {
        val auditLog = io.mockk.mockk<com.raulshma.lenscast.streaming.web.AuditLog>(relaxed = true)
        val gate = viewerGate()
        val filter = HttpAuthFilter(gate, port = 8080, auditLog = auditLog)
        val token = gate.login("1.2.3.4", "admin", "admin-pw").token!!
        val headers = mapOf(
            cookieFor(token),
            "x-requested-with" to "XMLHttpRequest",
        )

        val result = filter.handleBodylessAuthRoute("POST", "/api/auth/logout", headers, remoteIp = "192.0.2.10")!!

        assertEquals(200, result.statusCode)
        io.mockk.verify(exactly = 1) {
            auditLog.record(
                action = "logout",
                detail = "",
                outcome = "ok",
                remoteIp = "192.0.2.10",
                actorKind = "session",
                role = "admin",
                sessionPrefix = token.take(12),
            )
        }
    }

    @Test
    fun `failed basic and token presentations audit auth-failed through the throttled lane`() {
        val auditLog = io.mockk.mockk<com.raulshma.lenscast.streaming.web.AuditLog>(relaxed = true)
        val basicFilter = HttpAuthFilter(viewerGate(), port = 8080, auditLog = auditLog)
        val basic = mapOf(
            "authorization" to "Basic " + java.util.Base64.getEncoder()
                .encodeToString("admin:wrong-pw".toByteArray()),
        )
        assertEquals(401, basicFilter.authorize("GET", "/api/settings", basic, remoteIp = "203.0.113.9")!!.statusCode)
        io.mockk.verify(exactly = 1) {
            auditLog.recordAuthFailure(
                action = "auth.failed",
                detail = "basic GET /api/settings",
                remoteIp = "203.0.113.9",
                actorKind = "basic",
                role = "",
            )
        }

        val tokenFilter = HttpAuthFilter(tokenGate(), port = 8080, auditLog = auditLog)
        val tokenHeaders = mapOf("authorization" to "Bearer not-the-token")
        assertEquals(401, tokenFilter.authorize("GET", "/api/settings", tokenHeaders, remoteIp = "203.0.113.10")!!.statusCode)
        io.mockk.verify(exactly = 1) {
            auditLog.recordAuthFailure(
                action = "auth.failed",
                detail = "token GET /api/settings",
                remoteIp = "203.0.113.10",
                actorKind = "token",
                role = "admin",
            )
        }
    }

    @Test
    fun `a csrf refusal audits as access-denied with the csrf reason`() {
        val auditLog = io.mockk.mockk<com.raulshma.lenscast.streaming.web.AuditLog>(relaxed = true)
        val gate = viewerGate()
        val filter = HttpAuthFilter(gate, port = 8080, auditLog = auditLog)
        val token = gate.login("1.2.3.4", "admin", "admin-pw").token!!
        // No X-Requested-With and no Origin: the CSRF check is what refuses.
        val headers = mapOf(cookieFor(token))

        val result = filter.authorize("POST", "/api/settings", headers, remoteIp = "192.0.2.10")!!

        assertEquals(403, result.statusCode)
        io.mockk.verify(exactly = 1) {
            auditLog.record(
                action = "access.denied",
                detail = "csrf POST /api/settings",
                outcome = "error",
                remoteIp = "192.0.2.10",
                actorKind = "session",
                role = "admin",
                sessionPrefix = token.take(12),
            )
        }
    }

    @Test
    fun `a viewer may ack detection events but still may not delete them`() {
        val gate = viewerGate()
        val filter = HttpAuthFilter(gate, port = 8080)
        val viewer = mapOf(
            cookieFor(gate.login("1.2.3.4", "door", "viewer-pw").token!!),
            "x-requested-with" to "XMLHttpRequest",
        )

        assertNull(filter.authorize("POST", "/api/detection/events/e1/ack", viewer))
        assertNull(filter.authorize("POST", "/api/detection/events/ack", viewer))
        assertEquals(403, filter.authorize("DELETE", "/api/detection/events/e1", viewer)!!.statusCode)
        assertEquals(403, filter.authorize("POST", "/api/detection/events/batch-delete", viewer)!!.statusCode)
    }

    // ── the RFC 7617 Basic lane (the companion's username/password pairing) ──

    private fun basicHeader(user: String, pass: String) =
        "authorization" to "Basic " + java.util.Base64.getEncoder().encodeToString("$user:$pass".toByteArray())

    @Test
    fun `basic admin presentation passes reads and writes without a session`() {
        val filter = HttpAuthFilter(viewerGate(), port = 8080)
        val admin = mapOf(basicHeader("admin", "admin-pw"))
        assertNull(filter.authorize("GET", "/api/settings", admin))
        // Credential-admin writes like a session admin — settings are the
        // whole point of the pairing (the token lane restricts POSTs; the
        // credential lane does not).
        assertNull(filter.authorize("POST", "/api/settings", admin))
        assertNull(filter.authorize("POST", "/api/capture", admin))
    }

    @Test
    fun `basic viewer presentation reads media but is denied admin-only reads and writes`() {
        val filter = HttpAuthFilter(viewerGate(), port = 8080)
        val viewer = mapOf(basicHeader("door", "viewer-pw"))
        assertNull(filter.authorize("GET", "/api/settings", viewer))
        // Media egress: the WHEP SDP offer is a viewer-allowed write.
        assertNull(filter.authorize("POST", "/whep", viewer))
        // The cookie lane's admin-only reads and writes deny 403 here too:
        // header credentials are a full bearer of the role, not a read bypass.
        assertEquals(403, filter.authorize("GET", "/api/auth/config", viewer)!!.statusCode)
        assertEquals(403, filter.authorize("GET", "/api/auth/sessions", viewer)!!.statusCode)
        assertEquals(403, filter.authorize("GET", "/api/audit", viewer)!!.statusCode)
        assertEquals(403, filter.authorize("POST", "/api/settings", viewer)!!.statusCode)
    }

    @Test
    fun `callerRole resolves a basic viewer instead of defaulting to admin`() {
        val filter = HttpAuthFilter(viewerGate(), port = 8080)
        assertEquals(
            SessionRole.VIEWER,
            filter.callerRole(mapOf(basicHeader("door", "viewer-pw"))),
        )
        assertEquals(
            SessionRole.ADMIN,
            filter.callerRole(mapOf(basicHeader("admin", "admin-pw"))),
        )
    }

    @Test
    fun `basic wrong credentials fail closed`() {
        val filter = HttpAuthFilter(viewerGate(), port = 8080)
        assertEquals(
            401,
            filter.authorize("GET", "/api/settings", mapOf(basicHeader("door", "wrong")))!!.statusCode,
        )
        assertEquals(
            401,
            filter.authorize("GET", "/api/settings", mapOf(basicHeader("nobody", "admin-pw")))!!.statusCode,
        )
    }

    @Test
    fun `a malformed basic header falls through the ladder untouched`() {
        val filter = HttpAuthFilter(viewerGate(), port = 8080)
        // Bad base64: not credentials, continue to the cookie path (which
        // fails without one) rather than inventing a verdict from garbage.
        assertEquals(
            401,
            filter.authorize("GET", "/api/settings", mapOf("authorization" to "Basic !!!not-base64!!!"))!!.statusCode,
        )
        // Payload without the user:pass colon splits nothing — same verdict.
        val noColon = "authorization" to "Basic " + java.util.Base64.getEncoder().encodeToString("justauser".toByteArray())
        assertEquals(401, filter.authorize("GET", "/api/settings", mapOf(noColon))!!.statusCode)
        // A bearer header is the token lane's input; basic parsing ignores it.
        assertEquals(
            401,
            filter.authorize("GET", "/api/settings", mapOf("authorization" to "Bearer whatever"))!!.statusCode,
        )
    }

    // ── the media-route Basic challenge (issue #37) ──

    @Test
    fun `media route 401s carry the Basic challenge camera clients answer`() {
        val filter = HttpAuthFilter(enabledGate(), port = 8080)
        // Every media-pull route a camera client (FFmpeg/tinyCam) fetches:
        // without the header those stacks never present credentials at all.
        for (uri in listOf("/stream", "/audio", "/snapshot", "/hls/playlist.m3u8", "/whep")) {
            val result = filter.authorize("GET", uri, emptyMap())!!
            assertEquals(401, result.statusCode)
            assertEquals(
                "Basic realm=\"LensCast\"",
                result.headers["WWW-Authenticate"],
            )
        }
    }

    @Test
    fun `api route 401s stay bare so the dashboard login flow never sees a challenge`() {
        val filter = HttpAuthFilter(enabledGate(), port = 8080)
        val result = filter.authorize("GET", "/api/settings", emptyMap())!!
        assertEquals(401, result.statusCode)
        assertNull(result.headers["WWW-Authenticate"])
    }

    @Test
    fun `wrong basic on a media route answers a retryable challenge`() {
        val filter = HttpAuthFilter(viewerGate(), port = 8080)
        val result = filter.authorize(
            "GET", "/stream", mapOf(basicHeader("admin", "wrong")),
        )!!
        assertEquals(401, result.statusCode)
        assertEquals("Basic realm=\"LensCast\"", result.headers["WWW-Authenticate"])
    }

    @Test
    fun `valid basic presentations pass the media routes including the viewer role`() {
        val filter = HttpAuthFilter(viewerGate(), port = 8080)
        assertNull(filter.authorize("GET", "/stream", mapOf(basicHeader("admin", "admin-pw"))))
        assertNull(filter.authorize("GET", "/stream", mapOf(basicHeader("door", "viewer-pw"))))
        assertNull(filter.authorize("GET", "/snapshot", mapOf(basicHeader("door", "viewer-pw"))))
        assertNull(filter.authorize("GET", "/hls/playlist.m3u8", mapOf(basicHeader("door", "viewer-pw"))))
    }
}
