package com.raulshma.lenscast.streaming

import com.raulshma.lenscast.core.StreamDefaults
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The bind-address grammar (issue #44): presets, literal canonicalization,
 * the reject cases (hostnames, zone ids, garbage), and the resolution
 * verdicts against an assigned-address set — Ready / Unavailable / Invalid,
 * with Invalid and Unavailable never widening to the wildcard host.
 */
class ServerBindPolicyTest {

    private val assigned = setOf("192.168.1.5", "100.64.0.5", "127.0.0.1", "::1", "fd7a:115c:a1e0::1")

    // ── canonicalSetting (the write side) ──

    @Test
    fun `presets canonicalize by name, case and whitespace aside`() {
        assertEquals("all", ServerBindPolicy.canonicalSetting("all"))
        assertEquals("all", ServerBindPolicy.canonicalSetting("  ALL "))
        assertEquals("loopback", ServerBindPolicy.canonicalSetting("loopback"))
        assertEquals("loopback", ServerBindPolicy.canonicalSetting(" Loopback"))
    }

    @Test
    fun `blank and every wildcard spelling fold to all`() {
        assertEquals("all", ServerBindPolicy.canonicalSetting(""))
        assertEquals("all", ServerBindPolicy.canonicalSetting("   "))
        assertEquals("all", ServerBindPolicy.canonicalSetting("::"))
        assertEquals("all", ServerBindPolicy.canonicalSetting("0.0.0.0"))
        assertEquals("all", ServerBindPolicy.canonicalSetting("[::]"))
    }

    @Test
    fun `literals canonicalize through IpAddressPolicy - brackets off, v6 compressed`() {
        assertEquals("100.64.0.5", ServerBindPolicy.canonicalSetting("100.64.0.5"))
        assertEquals("100.64.0.5", ServerBindPolicy.canonicalSetting(" 100.64.0.5 "))
        assertEquals("::1", ServerBindPolicy.canonicalSetting("[::1]"))
        assertEquals("fd7a:115c:a1e0::1", ServerBindPolicy.canonicalSetting("fd7a:115c:a1e0:0:0:0:0:1"))
        assertEquals("127.0.0.1", ServerBindPolicy.canonicalSetting("127.0.0.1"))
    }

    @Test
    fun `unparseable writes fold to all - the persist-valid guard`() {
        assertEquals("all", ServerBindPolicy.canonicalSetting("localhost"))
        assertEquals("all", ServerBindPolicy.canonicalSetting("phone.tailnet.ts.net"))
        assertEquals("all", ServerBindPolicy.canonicalSetting("999.1.1.1"))
        assertEquals("all", ServerBindPolicy.canonicalSetting("fe80::1%wlan0"))
        assertEquals("all", ServerBindPolicy.canonicalSetting("not-an-ip"))
    }

    // ── validity reads ──

    @Test
    fun `isValidSetting accepts presets and literals, rejects the rest`() {
        assertTrue(ServerBindPolicy.isValidSetting("all"))
        assertTrue(ServerBindPolicy.isValidSetting(""))
        assertTrue(ServerBindPolicy.isValidSetting("loopback"))
        assertTrue(ServerBindPolicy.isValidSetting("192.168.1.5"))
        assertTrue(ServerBindPolicy.isValidSetting("[::1]"))
        assertFalse(ServerBindPolicy.isValidSetting("localhost"))
        assertFalse(ServerBindPolicy.isValidSetting("256.0.0.1"))
        assertFalse(ServerBindPolicy.isValidSetting("fe80::1%wlan0"))
        assertFalse(ServerBindPolicy.isValidSetting("1.2.3"))
    }

    @Test
    fun `isCustomLiteral separates literals from presets`() {
        assertTrue(ServerBindPolicy.isCustomLiteral("100.64.0.5"))
        assertTrue(ServerBindPolicy.isCustomLiteral("::1"))
        assertFalse(ServerBindPolicy.isCustomLiteral("all"))
        assertFalse(ServerBindPolicy.isCustomLiteral("::"))
        assertFalse(ServerBindPolicy.isCustomLiteral("loopback"))
        assertFalse(ServerBindPolicy.isCustomLiteral("garbage"))
    }

    @Test
    fun `isAllSetting is runtime-accurate - garbage is not all`() {
        assertTrue(ServerBindPolicy.isAllSetting("all"))
        assertTrue(ServerBindPolicy.isAllSetting(""))
        assertTrue(ServerBindPolicy.isAllSetting("0.0.0.0"))
        assertFalse(ServerBindPolicy.isAllSetting("loopback"))
        assertFalse(ServerBindPolicy.isAllSetting("100.64.0.5"))
        assertFalse(ServerBindPolicy.isAllSetting("garbage"))
    }

    @Test
    fun `advertisedHost names loopback and literals, defers on all and garbage`() {
        assertNull(ServerBindPolicy.advertisedHost("all"))
        assertNull(ServerBindPolicy.advertisedHost("garbage"))
        assertEquals("127.0.0.1", ServerBindPolicy.advertisedHost("loopback"))
        assertEquals("100.64.0.5", ServerBindPolicy.advertisedHost("100.64.0.5"))
        assertEquals("::1", ServerBindPolicy.advertisedHost("[::1]"))
    }

    // ── resolve (the runtime side) ──

    @Test
    fun `all resolves to the dual-stack wildcard regardless of assignments`() {
        val resolution = ServerBindPolicy.resolve("all", emptySet())

        assertEquals(
            ServerBindPolicy.Resolution.Ready(bindHost = "::", advertisedHost = null),
            resolution,
        )
        // The wildcard literal is RtspAddressing.BIND_HOST (one home for both listeners).
        assertEquals(
            com.raulshma.lenscast.streaming.rtsp.RtspAddressing.BIND_HOST,
            ServerBindPolicy.ALL_HOST,
        )
    }

    @Test
    fun `loopback resolves to IPv4 loopback with no assignment check`() {
        val resolution = ServerBindPolicy.resolve("loopback", emptySet())

        assertEquals(
            ServerBindPolicy.Resolution.Ready(bindHost = "127.0.0.1", advertisedHost = "127.0.0.1"),
            resolution,
        )
    }

    @Test
    fun `an assigned literal resolves ready with itself as both hosts`() {
        assertEquals(
            ServerBindPolicy.Resolution.Ready(bindHost = "100.64.0.5", advertisedHost = "100.64.0.5"),
            ServerBindPolicy.resolve("100.64.0.5", assigned),
        )
        assertEquals(
            ServerBindPolicy.Resolution.Ready(bindHost = "::1", advertisedHost = "::1"),
            ServerBindPolicy.resolve("[::1]", assigned),
        )
    }

    @Test
    fun `resolution canonicalizes the assignment set before comparing`() {
        val resolution = ServerBindPolicy.resolve(
            "fd7a:115c:a1e0::1",
            setOf("FD7A:115C:A1E0:0:0:0:0:1"),
        )

        assertEquals(
            ServerBindPolicy.Resolution.Ready(bindHost = "fd7a:115c:a1e0::1", advertisedHost = "fd7a:115c:a1e0::1"),
            resolution,
        )
    }

    @Test
    fun `an unassigned literal is Unavailable - attempted as itself, never widened`() {
        val resolution = ServerBindPolicy.resolve("203.0.113.9", assigned)

        assertEquals(
            ServerBindPolicy.Resolution.Unavailable(bindHost = "203.0.113.9", requested = "203.0.113.9"),
            resolution,
        )
    }

    @Test
    fun `garbage is Invalid with the raw text as the attempted host`() {
        assertEquals(
            ServerBindPolicy.Resolution.Invalid(bindHost = "localhost", raw = "localhost"),
            ServerBindPolicy.resolve("localhost", assigned),
        )
        // A hostname that happens to resolve locally still never becomes a bind.
        val zoned = ServerBindPolicy.resolve("fe80::1%wlan0", assigned)
        assertTrue(zoned is ServerBindPolicy.Resolution.Invalid)
        assertEquals("fe80::1%wlan0", zoned.bindHost)
    }

    @Test
    fun `the loopback preset is not the all preset - defaults stay all-interfaces`() {
        assertEquals("all", StreamDefaults.WEB_BIND_DEFAULT)
        assertEquals("all", StreamDefaults.RTSP_BIND_DEFAULT)
        assertEquals("all", StreamDefaults.BIND_ALL)
        assertEquals("loopback", StreamDefaults.BIND_LOOPBACK)
    }
}
