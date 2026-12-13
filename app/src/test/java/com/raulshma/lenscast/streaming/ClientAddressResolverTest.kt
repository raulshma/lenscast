package com.raulshma.lenscast.streaming

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The one address verdict every surface records (issue #41 follow-up):
 * untrusted, the socket peer always wins — a direct client naming a false
 * `X-Forwarded-For` must not move its audit/session address or its
 * login-lockout key. Trusted, the nearest proxy's hop (the rightmost valid
 * chain entry) speaks, then `X-Real-IP`, then the peer.
 */
class ClientAddressResolverTest {

    private fun resolve(
        peer: String? = "192.0.2.10",
        headers: Map<String, String> = emptyMap(),
        trustForwarded: Boolean = true,
    ): String = ClientAddressResolver.resolve(peer, headers, trustForwarded)

    @Test
    fun `untrusted ignores forwarding headers even when present`() {
        val headers = mapOf(
            "x-forwarded-for" to "198.51.100.25",
            "x-real-ip" to "198.51.100.25",
        )
        assertEquals("192.0.2.10", resolve(headers = headers, trustForwarded = false))
    }

    @Test
    fun `trusted with no forwarding headers keeps the socket peer`() {
        assertEquals("192.0.2.10", resolve())
        assertEquals("", resolve(peer = null))
        assertEquals("", resolve(peer = ""))
    }

    @Test
    fun `trusted reads a single forwarded address`() {
        assertEquals(
            "198.51.100.25",
            resolve(headers = mapOf("x-forwarded-for" to "198.51.100.25")),
        )
    }

    @Test
    fun `trusted takes the rightmost valid chain entry, not a client-forged prefix`() {
        // Entries a client sent itself sit left of the hop the proxy appended.
        val headers = mapOf("x-forwarded-for" to "203.0.113.9, 198.51.100.7, 192.0.2.44")
        assertEquals("192.0.2.44", resolve(headers = headers))
    }

    @Test
    fun `trusted skips unknown and malformed chain entries`() {
        assertEquals(
            "198.51.100.7",
            resolve(headers = mapOf("x-forwarded-for" to "unknown, 198.51.100.7")),
        )
        assertEquals(
            "198.51.100.7",
            resolve(headers = mapOf("x-forwarded-for" to "198.51.100.7, garbage")),
        )
        assertEquals(
            "192.0.2.10",
            resolve(headers = mapOf("x-forwarded-for" to "unknown, not-an-ip, 999.1.1.1")),
        )
    }

    @Test
    fun `x-real-ip speaks when the chain has no valid entry`() {
        val headers = mapOf(
            "x-forwarded-for" to "unknown",
            "x-real-ip" to "198.51.100.25",
        )
        assertEquals("198.51.100.25", resolve(headers = headers))
        assertEquals(
            "198.51.100.25",
            resolve(headers = mapOf("x-real-ip" to "198.51.100.25")),
        )
        assertEquals(
            "192.0.2.10",
            resolve(headers = mapOf("x-real-ip" to "also-not-an-ip")),
        )
    }

    @Test
    fun `header names match in any case`() {
        assertEquals(
            "198.51.100.25",
            resolve(headers = mapOf("X-Forwarded-For" to "198.51.100.25")),
        )
        assertEquals(
            "198.51.100.25",
            resolve(headers = mapOf("X-Real-IP" to "198.51.100.25")),
        )
    }

    @Test
    fun `ports and brackets come off before validation`() {
        assertEquals(
            "198.51.100.25",
            resolve(headers = mapOf("x-forwarded-for" to "198.51.100.25:51234")),
        )
        assertEquals(
            "2001:db8::1",
            resolve(headers = mapOf("x-forwarded-for" to "[2001:db8::1]:51234")),
        )
        assertEquals(
            "2001:db8::1",
            resolve(headers = mapOf("x-forwarded-for" to "[2001:db8::1]")),
        )
    }

    @Test
    fun `ipv6 shapes validate, malformed ones do not`() {
        assertEquals(
            "2001:0db8:85a3:0000:0000:8a2e:0370:7334",
            resolve(headers = mapOf("x-forwarded-for" to "2001:0db8:85a3:0000:0000:8a2e:0370:7334")),
        )
        assertEquals(
            "::ffff:192.0.2.1",
            resolve(headers = mapOf("x-forwarded-for" to "::ffff:192.0.2.1")),
        )
        assertEquals(
            "fe80::1%wlan0",
            resolve(headers = mapOf("x-forwarded-for" to "fe80::1%wlan0")),
        )
        // Two compressions, nine groups, a trailing single colon: shape garbage.
        assertEquals("192.0.2.10", resolve(headers = mapOf("x-forwarded-for" to "1::2::3")))
        assertEquals(
            "192.0.2.10",
            resolve(headers = mapOf("x-forwarded-for" to "1:2:3:4:5:6:7:8:9")),
        )
        assertEquals("192.0.2.10", resolve(headers = mapOf("x-forwarded-for" to "2001:db8::1:")))
        assertEquals("192.0.2.10", resolve(headers = mapOf("x-forwarded-for" to "example.com")))
    }
}
