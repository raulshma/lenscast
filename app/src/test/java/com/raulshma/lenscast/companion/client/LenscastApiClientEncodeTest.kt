package com.raulshma.lenscast.companion.client

import com.raulshma.lenscast.companion.model.CompanionAuthKind
import com.raulshma.lenscast.companion.model.CompanionDevice
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/**
 * The client-side encode assemblies, pinned with exact recorded bodies /
 * literal URLs: a positional swap at the assembly site (login's
 * `LoginRequest(username, password)`, `FocusRequest(x, y)`, the auth-config
 * `password`/`viewerPassword` pair) is invisible to path/header-only
 * assertions (AuthTest) and to a DTO-level round trip, so each test drives
 * the public client method over MockWebServer — the AuthTest harness and
 * its `setTorch` exact-body shape (`write.body.readUtf8()`) — and asserts
 * the bytes that actually left.
 *
 * The setFocus pin intentionally duplicates DeviceConsoleViewModelTest's
 * tapToFocus wire assertion: that one pins the VM→client call, this one
 * pins the client's own `FocusRequest(x, y)` assembly.
 */
class LenscastApiClientEncodeTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun device(
        host: String = "127.0.0.1",
        port: Int = server.port,
        useTls: Boolean = false,
    ) = CompanionDevice(
        id = "test-device",
        name = "Test Device",
        host = host,
        port = port,
        useTls = useTls,
        auth = CompanionAuthKind.TOKEN,
        role = "admin",
        addedAtMs = 0L,
    )

    private fun client(device: CompanionDevice = device()) =
        LenscastApiClient(device) { null }

    private fun ok(body: String): MockResponse =
        MockResponse().setResponseCode(200).setBody(body)

    @Test
    fun `login encodes username and password under their own keys`() {
        server.enqueue(ok("""{"success":true,"role":"admin"}"""))

        runBlocking { client().login("user-sentinel", "pass-sentinel") }

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/auth/login", request.path)
        assertEquals(
            """{"username":"user-sentinel","password":"pass-sentinel"}""",
            request.body.readUtf8(),
        )
    }

    @Test
    fun `setFocus encodes x and y under their own keys`() {
        server.enqueue(ok("""{"success":true}"""))

        runBlocking { client().setFocus(0.25, 0.75) }

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/camera/focus", request.path)
        assertEquals("""{"x":0.25,"y":0.75}""", request.body.readUtf8())
    }

    @Test
    fun `putAuthConfig encodes admin and viewer passwords under their own keys`() {
        server.enqueue(ok("""{"success":true}"""))

        runBlocking {
            client().putAuthConfig(
                enabled = true,
                username = "admin-sentinel",
                password = "AdminPass1!",
                viewerEnabled = false,
                viewerUsername = "viewer-sentinel",
                viewerPassword = "ViewerPass2!",
            )
        }

        val request = server.takeRequest()
        assertEquals("PUT", request.method)
        assertEquals("/api/auth/config", request.path)
        assertEquals(
            """{"enabled":true,"username":"admin-sentinel","password":"AdminPass1!",""" +
                """"viewerEnabled":false,"viewerUsername":"viewer-sentinel","viewerPassword":"ViewerPass2!"}""",
            request.body.readUtf8(),
        )
    }

    // ── Pure URL builders (no network): scheme, host bracketing, path ──

    @Test
    fun `hls and thumbnail URLs over plain http`() {
        val client = client(device(host = "192.168.1.10", port = 8080, useTls = false))

        assertEquals("http://192.168.1.10:8080/hls/playlist.m3u8", client.hlsPlaylistUrl())
        assertEquals(
            "http://192.168.1.10:8080/api/media/clip-42/thumbnail",
            client.mediaThumbnailUrl("clip-42"),
        )
    }

    @Test
    fun `hls and thumbnail URLs over https`() {
        val client = client(device(host = "camera.local", port = 8443, useTls = true))

        assertEquals("https://camera.local:8443/hls/playlist.m3u8", client.hlsPlaylistUrl())
        assertEquals(
            "https://camera.local:8443/api/media/clip-42/thumbnail",
            client.mediaThumbnailUrl("clip-42"),
        )
    }

    @Test
    fun `hls and thumbnail URLs bracket a bare IPv6 host`() {
        val client = client(device(host = "2001:db8::1", port = 8080, useTls = false))

        assertEquals("http://[2001:db8::1]:8080/hls/playlist.m3u8", client.hlsPlaylistUrl())
        assertEquals(
            "http://[2001:db8::1]:8080/api/media/clip-42/thumbnail",
            client.mediaThumbnailUrl("clip-42"),
        )
    }

    @Test
    fun `hls and thumbnail URLs keep an already-bracketed IPv6 host`() {
        val client = client(device(host = "[2001:db8::2]", port = 8443, useTls = true))

        assertEquals("https://[2001:db8::2]:8443/hls/playlist.m3u8", client.hlsPlaylistUrl())
        assertEquals(
            "https://[2001:db8::2]:8443/api/media/clip-42/thumbnail",
            client.mediaThumbnailUrl("clip-42"),
        )
    }

    @Test
    fun `thumbnail URL percent-encodes the media id segment`() {
        val client = client(device(host = "192.168.1.10", port = 8080, useTls = false))

        assertEquals(
            "http://192.168.1.10:8080/api/media/a%20b%2Fc/thumbnail",
            client.mediaThumbnailUrl("a b/c"),
        )
    }
}
