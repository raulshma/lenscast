package com.raulshma.lenscast.streaming

import com.raulshma.lenscast.core.IpAddressPolicy
import com.raulshma.lenscast.core.StreamDefaults
import com.raulshma.lenscast.streaming.rtsp.RtspAddressing

/**
 * The pure bind-address grammar shared by the web and RTSP listeners
 * (issue #44): how a persisted bind setting — `"all"`, `"loopback"`, or a
 * custom IP literal — parses, canonicalizes, and resolves against the
 * addresses actually assigned to this device's interfaces. Android-free,
 * so the grammar (including its reject cases) is JVM-tested; the
 * transports only ever receive the concrete host this policy resolves to.
 *
 * Two layers, deliberately different failure postures:
 *
 * - **Write side** ([canonicalSetting], used by the store descriptor's
 *   encode and the wire catalog's normalize): an unparseable value folds
 *   to `"all"`. That is the store's persist-a-valid-value invariant acting
 *   as a corrupt-write guard — the UI validators refuse to save garbage in
 *   the first place, so this arm only ever fires on hand-corrupted data.
 * - **Runtime side** ([resolve]): an unknown stored string is [Resolution.Invalid]
 *   and a valid literal that no interface currently holds is
 *   [Resolution.Unavailable] — never a silent widening to all interfaces.
 *   The caller still hands the transport the attempted host, so the bind
 *   fails closed (a down server with a clear error) rather than the
 *   setting silently meaning something broader than the user chose.
 *
 * Grammar notes: only IP *literals* are accepted — hostnames are rejected
 * outright (resolving one would be a DNS lookup at bind time, and a name
 * the user typed is never what a bind address means). IPv6 zone ids
 * (`fe80::1%wlan0`) are rejected: the zone is link-local routing scope, not
 * an address a remote client can be handed. Any spelling of a wildcard
 * (`::`, `0.0.0.0`) folds to the `"all"` preset, whose concrete bind host
 * is the dual-stack `::` the RTSP listener already binds
 * ([RtspAddressing.BIND_HOST]) — one socket accepting both families.
 * The `"loopback"` preset binds IPv4 loopback only; `::1` remains
 * available as a custom literal.
 */
object ServerBindPolicy {

    /** The concrete bind host behind the `"all"` preset: dual-stack wildcard. */
    const val ALL_HOST = RtspAddressing.BIND_HOST

    /** The concrete bind host behind the `"loopback"` preset. */
    const val LOOPBACK_HOST = "127.0.0.1"

    /** How one bind setting resolves against the assigned addresses. */
    sealed interface Resolution {
        /** The concrete host to hand the listening socket. */
        val bindHost: String

        /**
         * The setting names an address this device holds (or a preset that
         * needs no assignment check). [advertisedHost] is the host URLs
         * should carry — null only for `"all"`, where the caller falls back
         * to its usual LAN-address pick.
         */
        data class Ready(
            override val bindHost: String,
            val advertisedHost: String?,
        ) : Resolution

        /**
         * A valid literal no interface currently holds (Tailscale down, DHCP
         * moved, VPN not yet up). [bindHost] is the literal itself: the
         * caller attempts the bind with it and fails closed, loudly.
         */
        data class Unavailable(
            override val bindHost: String,
            val requested: String,
        ) : Resolution

        /**
         * Not a preset and not an IP literal. [bindHost] is the trimmed raw
         * text: handed to the socket it cannot resolve to a wildcard, so
         * the start fails instead of widening.
         */
        data class Invalid(
            override val bindHost: String,
            val raw: String,
        ) : Resolution
    }

    private sealed interface Parsed {
        data object All : Parsed
        data object Loopback : Parsed
        data class Literal(val canonical: String) : Parsed
        data class Invalid(val trimmed: String) : Parsed
    }

    /**
     * The write-side canonical form persisted for [raw]: presets by name,
     * literals in compressed canonical spelling, blank and any
     * unparseable value folded to `"all"` (see the type doc for why the
     * fold lives only here).
     */
    fun canonicalSetting(raw: String): String = when (val parsed = parse(raw)) {
        Parsed.All -> StreamDefaults.BIND_ALL
        Parsed.Loopback -> StreamDefaults.BIND_LOOPBACK
        is Parsed.Literal -> parsed.canonical
        is Parsed.Invalid -> StreamDefaults.BIND_ALL
    }

    /** True when [raw] is a preset or a valid IP literal (blank counts as `"all"`). */
    fun isValidSetting(raw: String): Boolean = parse(raw) !is Parsed.Invalid

    /** True when [raw] is a custom literal (neither preset nor wildcard spelling). */
    fun isCustomLiteral(raw: String): Boolean = parse(raw) is Parsed.Literal

    /**
     * True when [raw] means all interfaces — the runtime-accurate read
     * (garbage is *not* all here, unlike [canonicalSetting]'s write fold).
     * The mDNS/ONVIF suppression gates read this.
     */
    fun isAllSetting(raw: String): Boolean = parse(raw) is Parsed.All

    /**
     * The host URLs should advertise for [raw], or null when the setting
     * does not name one (`"all"`/invalid — the caller falls back to its
     * LAN-address pick).
     */
    fun advertisedHost(raw: String): String? = when (val parsed = parse(raw)) {
        Parsed.All -> null
        Parsed.Loopback -> LOOPBACK_HOST
        is Parsed.Literal -> parsed.canonical
        is Parsed.Invalid -> null
    }

    /**
     * Resolve [raw] against [assignedAddresses] (any spelling — entries
     * are canonicalized here). Presets never depend on the assignment set:
     * `"all"` binds the wildcard and `"loopback"` binds an address the
     * kernel always holds.
     */
    fun resolve(raw: String, assignedAddresses: Set<String>): Resolution {
        val assigned = assignedAddresses.mapNotNullTo(mutableSetOf()) { canonicalLiteral(it) }
        return when (val parsed = parse(raw)) {
            Parsed.All -> Resolution.Ready(bindHost = ALL_HOST, advertisedHost = null)
            Parsed.Loopback -> Resolution.Ready(bindHost = LOOPBACK_HOST, advertisedHost = LOOPBACK_HOST)
            is Parsed.Literal ->
                if (parsed.canonical in assigned) {
                    Resolution.Ready(bindHost = parsed.canonical, advertisedHost = parsed.canonical)
                } else {
                    Resolution.Unavailable(bindHost = parsed.canonical, requested = parsed.canonical)
                }
            is Parsed.Invalid -> Resolution.Invalid(bindHost = parsed.trimmed, raw = parsed.trimmed)
        }
    }

    private fun parse(raw: String): Parsed {
        val trimmed = raw.trim().removeSurrounding("[", "]")
        if (trimmed.isEmpty()) return Parsed.All
        when (trimmed.lowercase()) {
            StreamDefaults.BIND_ALL -> return Parsed.All
            StreamDefaults.BIND_LOOPBACK -> return Parsed.Loopback
        }
        // Zone ids are routing scope, not part of an address a client can
        // use — rejected even though IpAddressPolicy would strip them.
        if (trimmed.contains('%')) return Parsed.Invalid(trimmed)
        val canonical = canonicalLiteral(trimmed) ?: return Parsed.Invalid(trimmed)
        // Every spelling of the unspecified addresses is the "all" preset.
        return if (canonical == ALL_HOST || canonical == "0.0.0.0") Parsed.All
        else Parsed.Literal(canonical)
    }

    /**
     * The platform-independent canonical spelling of an IP literal: the
     * bytes come from [IpAddressPolicy] (its parser is pure), but the
     * rendering is ours — `InetAddress.getHostAddress()` spells IPv6
     * expanded on the desktop JDK and compressed on Android, and a bind
     * setting persisted on one must compare equal to an interface address
     * read on the other. IPv6 compresses the longest run of two or more
     * zero groups to `::` (first run wins a tie).
     */
    private fun canonicalLiteral(value: String): String? {
        val bytes = IpAddressPolicy.toBytes(value) ?: return null
        if (bytes.size == 4) {
            return bytes.joinToString(".") { (it.toInt() and 0xFF).toString() }
        }
        val groups = IntArray(8) { i ->
            ((bytes[i * 2].toInt() and 0xFF) shl 8) or (bytes[i * 2 + 1].toInt() and 0xFF)
        }
        var bestStart = -1
        var bestLength = 0
        var i = 0
        while (i < groups.size) {
            if (groups[i] == 0) {
                var end = i
                while (end < groups.size && groups[end] == 0) end++
                if (end - i > bestLength) {
                    bestStart = i
                    bestLength = end - i
                }
                i = end
            } else {
                i++
            }
        }
        if (bestLength < 2) return groups.joinToString(":") { it.toString(16) }
        val head = groups.copyOfRange(0, bestStart).joinToString(":") { it.toString(16) }
        val tail = groups.copyOfRange(bestStart + bestLength, groups.size)
            .joinToString(":") { it.toString(16) }
        return when {
            head.isEmpty() && tail.isEmpty() -> "::"
            head.isEmpty() -> "::$tail"
            tail.isEmpty() -> "$head::"
            else -> "$head::$tail"
        }
    }
}
