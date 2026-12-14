package com.raulshma.lenscast.streaming

import com.raulshma.lenscast.streaming.HttpResult.ResponseBody.Text
import com.raulshma.lenscast.streaming.web.AuditEntry
import com.raulshma.lenscast.streaming.web.AuditLog
import com.raulshma.lenscast.streaming.web.RoleGatePolicy

/**
 * The HTTP translation of the [WebAuthGate] policy: the four `/api/auth/`
 * routes plus the authenticate-then-CSRF gate for protected routes. The auth
 * decisions themselves stay behind the gate's seam; this module only maps
 * requests to gate calls and gate answers to status codes, bodies, and
 * cookie headers. Media-route 401s additionally carry a
 * `WWW-Authenticate: Basic` challenge so challenge-driven camera clients
 * (FFmpeg/tinyCam) can answer them (issue #37); API-route 401s stay bare for
 * the dashboard's login flow. The [StreamingServer] module reads the request body off
 * the socket and applies the security headers. Protected routes accept either
 * a session cookie or — first in the ladder — the API token headers (GET/HEAD
 * anywhere protected, POST on the TokenWritePolicy allow-list, decided by the
 * gate). A viewer-role session additionally passes [RoleGatePolicy]: its
 * DENY answers 403 with the standard error envelope and lands in the audit
 * trail (per event, like `login.failed`; the log's entry cap is the spam
 * bound, matching the existing convention).
 */
class HttpAuthFilter(
    private val webAuthGate: WebAuthGate,
    private val port: Int,
    private val scheme: String = "http",
    /** Set in production (StreamingServer) so role denials are audited; tests may omit it. */
    private val auditLog: AuditLog? = null,
) {

    /** True for the login route, whose body the transport reads first. */
    fun isLoginRoute(method: String, uri: String): Boolean =
        method == "POST" && uri == "/api/auth/login"

    /**
     * Auth routes that need no body. Null when [uri]+[method] is not one of
     * them (including the login route — see [handleLogin]).
     */
    fun handleBodylessAuthRoute(
        method: String,
        uri: String,
        headers: Map<String, String?>,
        remoteIp: String = "",
    ): HttpResult? = when {
        uri == "/api/auth/status" -> HttpResult(
            statusCode = 200,
            mimeType = "application/json",
            body = Text("""{"required":${webAuthGate.isEnabled}}"""),
            headers = NO_STORE,
        )
        uri == "/api/auth/session" && method == "GET" -> {
            val authenticated = webAuthGate.authenticate(headers["cookie"])
            // The role rides the self-check answer so a viewer dashboard can
            // render its read-only state on load without a second round trip.
            HttpResult(
                statusCode = 200,
                mimeType = "application/json",
                body = Text(
                    if (authenticated) {
                        """{"authenticated":true,"role":"${webAuthGate.sessionRoleFor(headers["cookie"]).wireName}"}"""
                    } else {
                        """{"authenticated":false}"""
                    },
                ),
                headers = NO_STORE,
            )
        }
        uri == "/api/auth/logout" && method == "POST" -> handleLogout(headers, remoteIp)
        else -> null
    }

    /**
     * The login route. [contentLength] and [body] are what the transport
     * read off the socket with its single-read semantics.
     */
    fun handleLogin(
        remoteIp: String?,
        contentLength: Int,
        body: ByteArray,
    ): HttpResult {
        if (!webAuthGate.isEnabled) {
            return HttpResult(
                statusCode = 200,
                mimeType = "application/json",
                body = Text("""{"required":false}"""),
                headers = NO_STORE,
            )
        }
        if (contentLength <= 0) {
            return HttpResult.jsonError(400, "Missing request body")
        }
        val credentials = parseLoginCredentials(body)
            ?: return HttpResult.jsonError(400, "Invalid request")
        if (credentials.username.isEmpty() || credentials.password.isEmpty()) {
            return HttpResult.jsonError(400, "Missing credentials")
        }
        val result = webAuthGate.login(remoteIp, credentials.username, credentials.password)
        if (!result.success) {
            // The typed reason picks the status; the gate's message is the
            // client's error payload, forwarded verbatim.
            val status = if (result.failure == WebAuthGate.LoginFailure.NotConfigured) 500 else 401
            return HttpResult.jsonError(status, result.error.orEmpty())
        }
        return HttpResult(
            statusCode = 200,
            mimeType = "application/json",
            // The role rides the success answer so the dashboard can render
            // its read-only state immediately after sign-in.
            body = Text("""{"success":true,"role":"${result.role.wireName}"}"""),
            // The cookie lives exactly as long as the session it carries: a
            // day, or — for an account whose sign-ins do not run out (issue
            // #41) — as long as a browser will keep a cookie at all.
            headers = NO_STORE + (
                "Set-Cookie" to
                    "${WebAuthGate.COOKIE_NAME}=${result.token}; " +
                    "Path=${WebAuthGate.COOKIE_PATH}; " +
                    "Max-Age=${if (result.neverExpires) WebAuthGate.SESSION_PERSISTENT_MAX_AGE_SEC else WebAuthGate.SESSION_MAX_AGE_SEC}; " +
                    "HttpOnly; SameSite=Lax"
                ),
        )
    }

    /**
     * The protected-route gate. Null when the request may proceed. The ladder:
     * when the token path is armed ([WebAuthGate.isApiTokenArmed]), a
     * presented API token (`Authorization: Bearer` or `X-Api-Token`) is
     * checked BEFORE the session path — a valid token authorizes without a
     * session cookie, and an invalid one fails closed (401) rather than
     * falling through to the cookie ladder. While the token setting is off,
     * token headers are inert: the request continues on the public-or-cookie
     * path exactly as if the header were absent. Token requests skip the CSRF
     * origin check: they are header-authenticated, so there are no ambient
     * cookie credentials for a cross-site page to forge. Without a token the
     * route is public, or the cookie authenticates and state-changing
     * methods pass the CSRF check. A cookie that authenticates as a
     * viewer-role session additionally passes the [RoleGatePolicy]: DENY
     * answers 403 (the standard error envelope) and is audited, with
     * [remoteIp] — the address the refused request came from (issue #41).
     * The logout, session, and status auth routes are answered before this
     * ladder runs; they are viewer-allowed self checks by policy.
     */
    fun authorize(
        method: String,
        uri: String,
        headers: Map<String, String?>,
        remoteIp: String = "",
    ): HttpResult? {
        if (!isProtectedRoute(uri)) return null
        // 401s on the media routes carry the Basic challenge (issue #37): camera
        // clients (FFmpeg under Agent DVR, tinyCam) never send credentials
        // preemptively — FFmpeg retries a 401 only when a parseable
        // WWW-Authenticate set its auth type, so our bare JSON 401 was fatal to
        // them even with user:pass@ in the URL. /api/* 401s deliberately keep
        // the bare envelope: the dashboard's fetch login/demotion contract must
        // never grow a browser-native auth prompt competing with the SPA login.
        fun unauthorized(): HttpResult {
            val base = HttpResult.jsonError(401, "Authentication required")
            return if (isMediaRoute(uri)) {
                base.copy(headers = base.headers + ("WWW-Authenticate" to BASIC_CHALLENGE))
            } else {
                base
            }
        }
        // The WHEP routes are media egress: their POST (SDP offer) and
        // DELETE (session teardown) are reads, not writes — an armed API
        // token rides its GET verdict here instead of the write-policy
        // ladder (curl viewers need no session cookie), and an invalid
        // token still fails closed.
        if (isWhepRoute(uri)) {
            val whepToken = apiTokenFrom(headers)
            if (whepToken != null && webAuthGate.isApiTokenArmed) {
                if (!webAuthGate.authorizeApiToken(whepToken, "GET", uri)) {
                    auditAuthFailed(AuditEntry.ACTOR_TOKEN, "token $method $uri", remoteIp)
                    return unauthorized()
                }
                return null
            }
        }
        val apiToken = apiTokenFrom(headers)
        if (apiToken != null && webAuthGate.isApiTokenArmed) {
            if (!webAuthGate.authorizeApiToken(apiToken, method, uri)) {
                auditAuthFailed(AuditEntry.ACTOR_TOKEN, "token $method $uri", remoteIp)
                return unauthorized()
            }
            return null
        }
        // The RFC 7617 lane: the companion's username/password pairing sends
        // `Authorization: Basic` on every request and mints no session cookie
        // (the companion client's basic dial) — the lane simply never authenticated
        // before this branch, so the pairing UI's own "Test connection" failed
        // against the very device it was pointed at. Header-authenticated like
        // the token lane: no ambient cookie credentials, so the CSRF check is
        // skipped; a viewer-role presentation passes the same RoleGatePolicy
        // ladder (and audit) as a viewer session cookie.
        val basic = basicCredentialsFrom(headers["authorization"])
        if (basic != null) {
            val role = webAuthGate.basicRole(basic.first, basic.second)
            if (role == null) {
                auditAuthFailed(AuditEntry.ACTOR_BASIC, "basic $method $uri", remoteIp)
                return unauthorized()
            }
            // Header credentials are a full bearer of the role: the viewer
            // allowance is the same for reads and writes. The old
            // non-GET-only check let a viewer Basic caller read the
            // admin-only GETs (/api/auth/config, /api/auth/sessions,
            // /api/audit) that the cookie lane already protects.
            if (
                role == SessionRole.VIEWER &&
                RoleGatePolicy.decide(SessionRole.VIEWER, method, uri) == RoleGatePolicy.Verdict.DENY
            ) {
                auditAccessDenied("$method $uri", remoteIp, AuditEntry.ACTOR_BASIC, role.wireName, "")
                return HttpResult.jsonError(403, "Admin access required")
            }
            return null
        }
        if (!webAuthGate.authenticate(headers["cookie"])) {
            return unauthorized()
        }
        // HEAD is bodyless and state-safe like GET: it rides the GET route
        // (the server maps it before dispatch) and skips the CSRF origin
        // check exactly as GET does.
        if (method != "GET" && method != "HEAD" && !isCsrfSafe(headers)) {
            auditAccessDenied(
                "csrf $method $uri",
                remoteIp,
                AuditEntry.ACTOR_SESSION,
                webAuthGate.sessionRoleFor(headers["cookie"]).wireName,
                webAuthGate.sessionPrefixFor(headers["cookie"]),
            )
            return HttpResult.jsonError(403, "CSRF check failed")
        }
        if (webAuthGate.sessionRoleFor(headers["cookie"]) == SessionRole.VIEWER &&
            RoleGatePolicy.decide(SessionRole.VIEWER, method, uri) == RoleGatePolicy.Verdict.DENY
        ) {
            auditAccessDenied(
                "$method $uri",
                remoteIp,
                AuditEntry.ACTOR_SESSION,
                SessionRole.VIEWER.wireName,
                webAuthGate.sessionPrefixFor(headers["cookie"]),
            )
            return HttpResult.jsonError(403, "Admin access required")
        }
        return null
    }

    /**
     * The presented API token, or null. `Authorization: Bearer <token>`
     * (scheme case-insensitive per RFC 7235) wins, else the `X-Api-Token`
     * header; a non-Bearer Authorization header (e.g. Basic) is not a token
     * presentation and lets the caller continue on the cookie path.
     */
    internal fun apiTokenFrom(headers: Map<String, String?>): String? {
        val authorization = headers["authorization"]?.trim()
        if (!authorization.isNullOrEmpty()) {
            val space = authorization.indexOf(' ')
            if (space <= 0) return null
            if (!authorization.substring(0, space).equals("Bearer", ignoreCase = true)) return null
            return authorization.substring(space + 1).trim().takeIf { it.isNotEmpty() }
        }
        return headers["x-api-token"]?.trim()?.takeIf { it.isNotEmpty() }
    }

    /**
     * The RFC 7617 `Authorization: Basic` pair, or null when the header is
     * absent, not Basic (the Bearer form is the API-token lane's input), or
     * malformed — a malformed presentation continues down the ladder exactly
     * like an absent one rather than inventing credentials out of garbage.
     */
    internal fun basicCredentialsFrom(authorization: String?): Pair<String, String>? {
        if (authorization.isNullOrEmpty()) return null
        val space = authorization.indexOf(' ')
        if (space <= 0) return null
        if (!authorization.substring(0, space).equals("Basic", ignoreCase = true)) return null
        val decoded = runCatching {
            String(java.util.Base64.getDecoder().decode(authorization.substring(space + 1).trim()))
        }.getOrNull() ?: return null
        val colon = decoded.indexOf(':')
        if (colon < 0) return null
        return decoded.substring(0, colon) to decoded.substring(colon + 1)
    }

    /**
     * The role the already-authorized request speaks for. The dispatch layer
     * used to derive this from the cookie alone, so a viewer's Basic request
     * (which mints no cookie) dispatched as ADMIN and read unredacted admin
     * surfaces. Mirrors [authorize]'s precedence: a presented Basic pair wins
     * over the cookie; auth-off is ADMIN.
     */
    fun callerRole(headers: Map<String, String?>): SessionRole {
        if (!webAuthGate.isEnabled) return SessionRole.ADMIN
        val basic = basicCredentialsFrom(headers["authorization"])
        if (basic != null) {
            return webAuthGate.basicRole(basic.first, basic.second) ?: SessionRole.ADMIN
        }
        return webAuthGate.sessionRoleFor(headers["cookie"])
    }

    /** The audit identity of an already-authorized request: its credential lane, role wire name, and session prefix. */
    data class AuditActor(val kind: String, val role: String, val sessionPrefix: String)

    /**
     * The lane resolution behind the audit trail's actor fields, mirroring
     * [authorize]'s precedence: an armed token presentation is the token
     * lane (role admin — a token holder is admin, full stop), then a Basic
     * presentation, then the session cookie. Auth-off reads as the session
     * lane — the dashboard acting without a login is session-shaped — with
     * the admin role. Only ever called on requests [authorize] admitted, so
     * a presented Basic pair here has already verified.
     */
    fun auditActor(headers: Map<String, String?>): AuditActor {
        if (!webAuthGate.isEnabled) {
            return AuditActor(AuditEntry.ACTOR_SESSION, SessionRole.ADMIN.wireName, "")
        }
        if (webAuthGate.isApiTokenArmed && apiTokenFrom(headers) != null) {
            return AuditActor(AuditEntry.ACTOR_TOKEN, SessionRole.ADMIN.wireName, "")
        }
        val basic = basicCredentialsFrom(headers["authorization"])
        if (basic != null) {
            val role = webAuthGate.basicRole(basic.first, basic.second)
            return AuditActor(AuditEntry.ACTOR_BASIC, role?.wireName.orEmpty(), "")
        }
        return AuditActor(
            AuditEntry.ACTOR_SESSION,
            webAuthGate.sessionRoleFor(headers["cookie"]).wireName,
            webAuthGate.sessionPrefixFor(headers["cookie"]),
        )
    }

    /** One `access.denied` line (viewer gate or CSRF), actor-enriched; never breaks the denial. */
    private fun auditAccessDenied(detail: String, remoteIp: String, actorKind: String, role: String, sessionPrefix: String) {
        runCatching {
            auditLog?.record(
                action = "access.denied",
                detail = detail,
                outcome = AuditEntry.OUTCOME_ERROR,
                remoteIp = remoteIp,
                actorKind = actorKind,
                role = role,
                sessionPrefix = sessionPrefix,
            )
        }
    }

    /** One throttled `auth.failed` line for a Basic/token-lane 401; the credential itself never reaches the trail. */
    private fun auditAuthFailed(actorKind: String, detail: String, remoteIp: String) {
        runCatching {
            auditLog?.recordAuthFailure(
                action = "auth.failed",
                detail = detail,
                remoteIp = remoteIp,
                actorKind = actorKind,
                role = if (actorKind == AuditEntry.ACTOR_TOKEN) SessionRole.ADMIN.wireName else "",
            )
        }
    }

    /**
     * The WebSocket media routes (`/ws/video`, `/ws/talkback`) — protected
     * like the stream transports. An actual upgrade never reaches the HTTP
     * auth ladder (the NanoWSD dispatch intercepts it before this caller,
     * and the upgrade's cookie gate lives in WsMediaRoutes); this entry keeps
     * a plain non-upgrade GET from falling through to the static index
     * fallback unauthenticated.
     */
    fun isProtectedRoute(uri: String): Boolean =
        uri.startsWith("/api/") || uri == "/stream" || uri == "/audio" ||
            uri.startsWith("/snapshot") || uri.startsWith("/hls/") || isWhepRoute(uri) ||
            uri.startsWith("/ws/")

    /** The WHEP viewer-session routes (`/whep`, `/whep/{id}`) — protected like the stream transports. */
    fun isWhepRoute(uri: String): Boolean =
        uri == "/whep" || uri.startsWith("/whep/")

    /**
     * The media-pull routes camera clients fetch directly (`/stream`, `/audio`,
     * the snapshot and HLS families, WHEP): their 401s carry the Basic challenge (see
     * the `unauthorized()` helper in [authorize]). Every other protected route
     * is API dashboard surface and keeps the bare JSON 401.
     */
    internal fun isMediaRoute(uri: String): Boolean =
        uri == "/stream" || uri == "/audio" || uri.startsWith("/snapshot") ||
            uri.startsWith("/hls/") || isWhepRoute(uri)

    private fun handleLogout(headers: Map<String, String?>, remoteIp: String = ""): HttpResult {
        if (!webAuthGate.authenticate(headers["cookie"])) {
            return HttpResult.jsonError(401, "Authentication required")
        }
        if (!isCsrfSafe(headers)) {
            auditAccessDenied(
                "csrf POST /api/auth/logout",
                remoteIp,
                AuditEntry.ACTOR_SESSION,
                webAuthGate.sessionRoleFor(headers["cookie"]).wireName,
                webAuthGate.sessionPrefixFor(headers["cookie"]),
            )
            return HttpResult.jsonError(403, "CSRF check failed")
        }
        // The actor identity is captured before the logout invalidates the
        // session it names — afterwards the prefix would name nothing.
        val actor = auditActor(headers)
        webAuthGate.logout(webAuthGate.tokenFromCookie(headers["cookie"]))
        runCatching {
            auditLog?.record(
                action = "logout",
                outcome = AuditEntry.OUTCOME_OK,
                remoteIp = remoteIp,
                actorKind = actor.kind,
                role = actor.role,
                sessionPrefix = actor.sessionPrefix,
            )
        }
        return HttpResult(
            statusCode = 200,
            mimeType = "application/json",
            body = Text("""{"success":true}"""),
            headers = NO_STORE + (
                "Set-Cookie" to
                    "${WebAuthGate.COOKIE_NAME}=; Path=${WebAuthGate.COOKIE_PATH}; " +
                    "Max-Age=0; HttpOnly; SameSite=Lax"
                ),
        )
    }

    private fun isCsrfSafe(headers: Map<String, String?>): Boolean =
        webAuthGate.isCsrfSafe(
            originHeader = headers["origin"] ?: headers["referer"],
            hasRequestedWithHeader = headers.containsKey("x-requested-with"),
            port = port,
            scheme = scheme,
        )

    data class LoginCredentials(val username: String, val password: String)

    companion object {
        private val NO_STORE = mapOf("Cache-Control" to "no-store")

        /**
         * The media-route Basic challenge (issue #37). The value must start
         * `Basic ` (trailing space included): FFmpeg's header parser ignores a
         * bare `WWW-Authenticate: Basic` with no parameters. Basic-only is
         * deliberate — no HTTP Digest is offered on the web port.
         */
        internal const val BASIC_CHALLENGE = "Basic realm=\"LensCast\""

        /**
         * The flat `{"username","password"}` string fields of a login body.
         * A dependency-free reader for two string fields — full escape
         * handling, last-wins on duplicates — so this module stays testable
         * without a socket or a JSON runtime. Null when the body is not
         * exactly one JSON object: trailing garbage and raw control
         * characters fail closed rather than parsing a prefix.
         */
        internal fun parseLoginCredentials(body: ByteArray): LoginCredentials? {
            val text = String(body, Charsets.UTF_8)
            val parsed = parseStringFields(text) ?: return null
            return LoginCredentials(
                username = parsed["username"] ?: "",
                password = parsed["password"] ?: "",
            )
        }

        private fun parseStringFields(text: String): Map<String, String>? {
            val reader = JsonReader(text)
            reader.skipWhitespace()
            if (!reader.consume('{')) return null
            val fields = mutableMapOf<String, String>()
            reader.skipWhitespace()
            if (reader.consume('}')) return reader.endOfInput()?.let { fields }
            while (true) {
                reader.skipWhitespace()
                val key = reader.readString() ?: return null
                reader.skipWhitespace()
                if (!reader.consume(':')) return null
                reader.skipWhitespace()
                fields[key] = reader.readValueAsText() ?: return null
                reader.skipWhitespace()
                if (reader.consume(',')) continue
                if (reader.consume('}')) return reader.endOfInput()?.let { fields }
                return null
            }
        }

        private class JsonReader(val text: String) {
            var pos = 0

            fun skipWhitespace() {
                while (pos < text.length && text[pos].isWhitespace()) pos++
            }

            /** Non-null after a complete parse: only whitespace may follow. */
            fun endOfInput(): Unit? {
                skipWhitespace()
                return if (pos == text.length) Unit else null
            }

            fun consume(c: Char): Boolean {
                if (pos < text.length && text[pos] == c) {
                    pos++
                    return true
                }
                return false
            }

            fun readString(): String? {
                if (!consume('"')) return null
                val out = StringBuilder()
                while (pos < text.length) {
                    val c = text[pos++]
                    when (c) {
                        '"' -> return out.toString()
                        '\\' -> {
                            if (pos >= text.length) return null
                            when (val e = text[pos++]) {
                                '"', '\\', '/' -> out.append(e)
                                'b' -> out.append('\b')
                                'f' -> out.append('\u000C')
                                'n' -> out.append('\n')
                                'r' -> out.append('\r')
                                't' -> out.append('\t')
                                'u' -> {
                                    if (pos + 4 > text.length) return null
                                    val hex = text.substring(pos, pos + 4)
                                    val code = hex.toIntOrNull(16) ?: return null
                                    out.append(code.toChar())
                                    pos += 4
                                }
                                else -> return null
                            }
                        }
                        // Raw control characters are never valid in JSON strings.
                        in '\u0000'..'\u001F' -> return null
                        else -> out.append(c)
                    }
                }
                return null
            }

            /**
             * A field value as the client's contract reads it: quoted
             * strings verbatim, `null` as empty, other literals raw.
             * Nested values are consumed balanced and passed through raw —
             * like the previous coercion, they never match credentials.
             */
            fun readValueAsText(): String? {
                if (pos < text.length && text[pos] == '"') return readString()
                if (pos < text.length && (text[pos] == '{' || text[pos] == '[')) {
                    return readBalanced()
                }
                val start = pos
                while (pos < text.length && text[pos] !in ",}") pos++
                val raw = text.substring(start, pos).trim()
                if (raw.isEmpty()) return null
                if (raw == "null") return ""
                return raw
            }

            private fun readBalanced(): String? {
                val start = pos
                var depth = 0
                var inString = false
                while (pos < text.length) {
                    val c = text[pos++]
                    if (inString) {
                        if (c == '\\') {
                            if (pos >= text.length) return null
                            pos++
                        } else if (c == '"') {
                            inString = false
                        }
                        continue
                    }
                    when (c) {
                        '"' -> inString = true
                        '{', '[' -> depth++
                        '}', ']' -> {
                            depth--
                            if (depth == 0) return text.substring(start, pos)
                        }
                    }
                }
                return null
            }
        }
    }
}
