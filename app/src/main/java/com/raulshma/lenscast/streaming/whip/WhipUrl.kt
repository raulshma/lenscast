package com.raulshma.lenscast.streaming.whip

import com.raulshma.lenscast.streaming.PushUrlAuthority

/**
 * The WHIP push endpoint parsed out of its URL — the one pure mapper between
 * what the user configures and what the signaling needs on the wire
 * (RFC 9725's configured publish resource):
 *
 * `http(s)://[user:pass@]host[:port]/endpoint[?query]`
 *
 * - the path is the WHIP resource the offer is POSTed to, one non-blank
 *   segment at least; a `?query` stays with the path (some services embed
 *   the publish id there);
 * - [username]/[password] come from the URL userinfo and ride an HTTP Basic
 *   Authorization header — RFC 9725 expects a bearer token instead, which is
 *   the separate `whip_token` setting ([WhipSignaling.authorizationHeader]
 *   prefers it over URL Basic);
 * - plain `http://` is accepted (a LAN WHIP server such as MediaMTX);
 *   `https://` is validated with the system trust stores — LensCast has no
 *   client-side self-signed-trust helper (the TlsCertManager issues the
 *   phone's *server* identity only), so there is no `whips://` scheme and no
 *   trust-all opt-in: a private CA must be installed as a user credential.
 *
 * Tolerant where tolerance is free (blank path segments skipped, scheme case
 * ignored), strict where silence would lie: a null return means "not a usable
 * WHIP endpoint URL", and the caller surfaces the readable error. Pure
 * Kotlin, no Android — JVM-tested.
 */
data class WhipUrl(
    /** True for `https://`. */
    val secure: Boolean,
    val host: String,
    val port: Int,
    val username: String?,
    val password: String?,
    /** The resource path (with optional query string), with the leading slash. */
    val resourcePath: String,
) {
    /** The full URL the offer is POSTed to. */
    val resourceUrl: String
        get() = "${if (secure) "https" else "http"}://$hostAndPort$resourcePath"

    /** host[:port], the port shown only when it differs from the scheme default. */
    val hostAndPort: String
        get() = if (port == defaultPort) host else "$host:$port"

    /** The scheme's default port — 443 for https, 80 for http. */
    val defaultPort: Int
        get() = if (secure) DEFAULT_SECURE_PORT else DEFAULT_PORT

    companion object {
        const val DEFAULT_PORT = 80
        const val DEFAULT_SECURE_PORT = 443

        /** The tolerant decode: null for anything not a usable WHIP endpoint. */
        fun parse(raw: String): WhipUrl? {
            val url = raw.trim()
            val secure: Boolean
            val afterScheme: String
            val lower = url.lowercase()
            when {
                lower.startsWith("http://") -> {
                    secure = false
                    afterScheme = url.substring("http://".length)
                }
                lower.startsWith("https://") -> {
                    secure = true
                    afterScheme = url.substring("https://".length)
                }
                else -> return null
            }

            val slash = afterScheme.indexOf('/')
            if (slash <= 0) return null // no path at all, or no authority
            val authority = PushUrlAuthority.parse(
                authority = afterScheme.substring(0, slash),
                defaultPort = if (secure) DEFAULT_SECURE_PORT else DEFAULT_PORT,
            ) ?: return null
            val pathAndQuery = afterScheme.substring(slash)

            val segments = pathAndQuery.split('?').first().split('/').filter { it.isNotBlank() }
            if (segments.isEmpty()) return null // a bare "/" is not an endpoint

            return WhipUrl(
                secure = secure,
                host = authority.host,
                port = authority.port,
                username = authority.username,
                password = authority.password,
                resourcePath = pathAndQuery,
            )
        }
    }
}
