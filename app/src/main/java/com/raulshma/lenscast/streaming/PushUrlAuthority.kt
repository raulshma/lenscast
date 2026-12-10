package com.raulshma.lenscast.streaming

/**
 * The push-endpoint authority (`[user:pass@]host[:port]`) shared by the three
 * push URL parsers ([com.raulshma.lenscast.streaming.rtmp.RtmpUrl],
 * [com.raulshma.lenscast.streaming.srt.SrtUrl],
 * [com.raulshma.lenscast.streaming.whip.WhipUrl]) — the one pure authority
 * decode behind their `scheme://authority/...` heads. Each transport keeps
 * only its legitimate divergences (scheme matching, path/query/streamid
 * semantics, result construction) and delegates this head to [parse].
 *
 * Strict where silence would lie: a null return means "no usable authority"
 * — a blank authority, a blank host after userinfo, or a host-port starting
 * with ':' (`rtmp://:1935/...`, `srt://user@:9000`) is refused for every
 * transport. Pure Kotlin, no Android — JVM-tested.
 */
internal data class PushUrlAuthority(
    val host: String,
    val port: Int,
    val username: String?,
    val password: String?,
) {
    companion object {
        /**
         * Parses [authority] (`[user:pass@]host[:port]`), defaulting a
         * portless authority to [defaultPort]; null when the authority
         * carries no usable host.
         */
        fun parse(authority: String, defaultPort: Int): PushUrlAuthority? {
            if (authority.isBlank()) return null

            // userinfo@host:port — credentials are optional and split on the
            // first ':' (a password may contain colons).
            val userInfo: String?
            val hostPort: String
            val at = authority.lastIndexOf('@')
            if (at >= 0) {
                userInfo = authority.substring(0, at)
                hostPort = authority.substring(at + 1)
            } else {
                userInfo = null
                hostPort = authority
            }
            if (hostPort.isBlank() || hostPort.startsWith(":")) return null
            var username: String? = null
            var password: String? = null
            if (!userInfo.isNullOrBlank()) {
                val colon = userInfo.indexOf(':')
                if (colon >= 0) {
                    username = userInfo.substring(0, colon).takeIf { it.isNotEmpty() }
                    password = userInfo.substring(colon + 1).takeIf { it.isNotEmpty() }
                } else {
                    username = userInfo
                }
            }

            // host[:port] — split on the last ':' only when the tail parses as
            // a port, so bracketed IPv6 literals survive (their colons are
            // inside brackets and the last ':' is the port separator at most).
            var host = hostPort
            var port = defaultPort
            val colon = hostPort.lastIndexOf(':')
            if (colon > 0 && hostPort.indexOf(']') < colon) {
                val portPart = hostPort.substring(colon + 1)
                val parsed = portPart.toIntOrNull()
                if (parsed != null && parsed in 1..65535) {
                    host = hostPort.substring(0, colon)
                    port = parsed
                }
            }
            if (host.isBlank()) return null

            return PushUrlAuthority(
                host = host,
                port = port,
                username = username,
                password = password,
            )
        }
    }
}
