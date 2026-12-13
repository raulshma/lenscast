package com.raulshma.lenscast.streaming

/**
 * The caller's address as every server surface records it (issue #41
 * follow-up): the login's rate-limit key and session record, the audit log,
 * the connected-clients roster and the HLS viewer identity all read this one
 * verdict, so a deployment behind a reverse proxy has exactly one place that
 * decides whose address that is.
 *
 * Untrusted (the default), the verdict is the socket peer — what the kernel
 * accepted the connection from, which no header can forge. Trusted, the
 * proxy's word may speak instead: the rightmost valid `X-Forwarded-For`
 * entry first — the hop the nearest proxy appended, which a client cannot
 * pre-forge by sending its own chain ahead of it — then `X-Real-IP`. A
 * chain with no valid entry, or no forwarding headers at all, falls back to
 * the socket peer: behind a proxy that sets neither, the faces keep showing
 * the proxy's address exactly as before.
 *
 * Trust is an explicit deployment choice, never inferred from the peer's
 * address: with trust on and the server directly reachable, any client can
 * name a false address here (and rotate it past the login lockout), so the
 * switch belongs to deployments whose proxy is the only way in.
 *
 * Tokens are validated by shape only — never resolved: a hostname in a
 * forwarding header is garbage to drop, not a name to look up.
 */
object ClientAddressResolver {

    fun resolve(remoteIp: String?, headers: Map<String, String>, trustForwarded: Boolean): String {
        val peer = remoteIp.orEmpty()
        if (!trustForwarded) return peer
        forwardedFor(headers)?.mapNotNull { cleanToken(it) }?.lastOrNull()?.let { return it }
        headers.header("x-real-ip")?.let { cleanToken(it) }?.let { return it }
        return peer
    }

    private fun forwardedFor(headers: Map<String, String>): List<String>? =
        headers.header("x-forwarded-for")?.split(',')

    /** NanoHTTPD lowercases its header names; the scan keeps callers honest anyway. */
    private fun Map<String, String>.header(name: String): String? =
        entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value

    /**
     * One forwarding token to the address it manual-validates as, or null:
     * brackets and a port suffix come off (`[2001:db8::1]:51234`, `1.2.3.4:80`),
     * and the `unknown` placeholder some proxies emit is absence, not an address.
     */
    internal fun cleanToken(raw: String): String? {
        val token = raw.trim()
        if (token.isEmpty() || token.equals("unknown", ignoreCase = true)) return null
        val address = when {
            token.startsWith("[") -> {
                val close = token.indexOf(']')
                if (close < 0) return null
                val suffix = token.substring(close + 1)
                if (suffix.isNotEmpty() && !suffix.matches(Regex(":\\d+"))) return null
                token.substring(1, close)
            }
            token.count { it == ':' } == 1 &&
                token.substringAfter(':').let { it.isNotEmpty() && it.all(Char::isDigit) } ->
                token.substringBefore(':')
            else -> token
        }
        return address.takeIf { isValidAddress(it) }
    }

    private fun isValidAddress(address: String): Boolean =
        if (address.contains(':')) isValidIpv6(address) else isValidIpv4(address)

    private fun isValidIpv4(address: String): Boolean {
        val parts = address.split('.')
        return parts.size == 4 && parts.all { part ->
            part.length in 1..3 && part.all(Char::isDigit) && part.toInt() <= 255
        }
    }

    private fun isValidIpv6(address: String): Boolean {
        // A zone id rides along verbatim (`fe80::1%wlan0`); only the address validates.
        val bare = address.substringBefore('%')
        val normalized = if (bare.contains('.')) {
            // An embedded IPv4 tail counts as two groups; rewrite it as hex so
            // the group checks below stay one shape.
            val lastColon = bare.lastIndexOf(':')
            if (lastColon < 0) return false
            val tail = bare.substring(lastColon + 1)
            if (!isValidIpv4(tail)) return false
            val octets = tail.split('.').map { it.toInt() }
            val hi = ((octets[0] shl 8) or octets[1]).toString(16)
            val lo = ((octets[2] shl 8) or octets[3]).toString(16)
            "${bare.substring(0, lastColon + 1)}$hi:$lo"
        } else {
            bare
        }
        val compressions = normalized.split("::").size - 1
        if (compressions > 1) return false
        fun groups(side: String): List<String> =
            if (side.isEmpty()) emptyList() else side.split(':')
        fun validGroup(group: String): Boolean =
            group.length in 1..4 && group.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
        return if (compressions == 1) {
            val (left, right) = normalized.split("::", limit = 2)
            val count = groups(left).size + groups(right).size
            // "::" stands for at least one group of zeros.
            count < 8 && (groups(left) + groups(right)).all(::validGroup)
        } else {
            val all = groups(normalized)
            all.size == 8 && all.all(::validGroup)
        }
    }
}
