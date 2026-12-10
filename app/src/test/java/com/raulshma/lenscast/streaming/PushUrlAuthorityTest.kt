package com.raulshma.lenscast.streaming

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The shared push-endpoint authority parser behind [com.raulshma.lenscast.streaming.rtmp.RtmpUrl],
 * [com.raulshma.lenscast.streaming.srt.SrtUrl] and
 * [com.raulshma.lenscast.streaming.whip.WhipUrl]: userinfo colons, IPv6
 * brackets, the unified strict verdict (blank host / `:port` refused for
 * every transport), bad-port tolerance, and the caller-supplied default.
 */
class PushUrlAuthorityTest {

    @Test
    fun `a plain host takes the default port`() {
        val parsed = PushUrlAuthority.parse("example.com", defaultPort = 1935)!!
        assertEquals("example.com", parsed.host)
        assertEquals(1935, parsed.port)
        assertNull(parsed.username)
        assertNull(parsed.password)
    }

    @Test
    fun `an explicit port overrides the default`() {
        val parsed = PushUrlAuthority.parse("example.com:1936", defaultPort = 1935)!!
        assertEquals("example.com", parsed.host)
        assertEquals(1936, parsed.port)
    }

    @Test
    fun `userinfo credentials split on the first colon`() {
        // A password may contain colons; only the first colon separates user and pass.
        val parsed = PushUrlAuthority.parse("user:pa:ss@example.com:1936", defaultPort = 1935)!!
        assertEquals("user", parsed.username)
        assertEquals("pa:ss", parsed.password)
        assertEquals("example.com", parsed.host)
        assertEquals(1936, parsed.port)

        val noPassword = PushUrlAuthority.parse("justuser@example.com", defaultPort = 1935)!!
        assertEquals("justuser", noPassword.username)
        assertNull(noPassword.password)

        val emptyUser = PushUrlAuthority.parse(":secret@example.com", defaultPort = 1935)!!
        assertNull(emptyUser.username)
        assertEquals("secret", emptyUser.password)

        val emptyPassword = PushUrlAuthority.parse("user:@example.com", defaultPort = 1935)!!
        assertEquals("user", emptyPassword.username)
        assertNull(emptyPassword.password)
    }

    @Test
    fun `userinfo splits on the last at sign`() {
        val parsed = PushUrlAuthority.parse("a@b@host", defaultPort = 80)!!
        assertEquals("a@b", parsed.username)
        assertEquals("host", parsed.host)
    }

    @Test
    fun `a bracketed IPv6 literal without a port keeps its colons`() {
        val parsed = PushUrlAuthority.parse("[2001:db8::1]", defaultPort = 1935)!!
        assertEquals("[2001:db8::1]", parsed.host)
        assertEquals(1935, parsed.port)
    }

    @Test
    fun `a bracketed IPv6 literal with a port parses both`() {
        val parsed = PushUrlAuthority.parse("[::1]:8000", defaultPort = 80)!!
        assertEquals("[::1]", parsed.host)
        assertEquals(8000, parsed.port)
    }

    @Test
    fun `a blank host is refused`() {
        assertNull(PushUrlAuthority.parse("", defaultPort = 1935))
        assertNull(PushUrlAuthority.parse("   ", defaultPort = 1935))
        assertNull(PushUrlAuthority.parse("@", defaultPort = 1935))
        assertNull(PushUrlAuthority.parse("user@", defaultPort = 1935))
        assertNull(PushUrlAuthority.parse("user:pass@", defaultPort = 1935))
    }

    @Test
    fun `a host-port starting with a colon is refused for every transport`() {
        // The unified SRT verdict: "rtmp://:1935/..." and "https://:443/..."
        // carry no host, so they are not usable endpoints.
        assertNull(PushUrlAuthority.parse(":1935", defaultPort = 1935))
        assertNull(PushUrlAuthority.parse(":", defaultPort = 1935))
        assertNull(PushUrlAuthority.parse("user@:9000", defaultPort = 9710))
        assertNull(PushUrlAuthority.parse("user:pass@:9000", defaultPort = 9710))
    }

    @Test
    fun `an out-of-range or garbage port does not parse as a port`() {
        // Tolerant: the tail stays in the host string, the default port holds.
        val outOfRange = PushUrlAuthority.parse("example.com:99999", defaultPort = 80)!!
        assertEquals(80, outOfRange.port)
        assertEquals("example.com:99999", outOfRange.host)

        val garbage = PushUrlAuthority.parse("example.com:port", defaultPort = 80)!!
        assertEquals(80, garbage.port)
        assertEquals("example.com:port", garbage.host)
    }
}
