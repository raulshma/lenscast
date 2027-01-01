package com.raulshma.lenscast.core

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class BackupConnectionsTest {
    private class Connection(url: URL) : HttpURLConnection(url) {
        override fun setRequestMethod(value: String) { method = value }
        override fun getResponseCode() = 201
        override fun getOutputStream() = ByteArrayOutputStream()
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy() = false
    }

    @Test
    fun `each directory and PUT use the selected route and a lost route fails the attempt`() {
        val paths = mutableListOf<String>()
        val uploader = WebDavUploader("https://example.invalid/a/b", "", "") { url ->
            paths += url.path
            if (url.path.endsWith(".jpg")) throw IOException("network lost")
            Connection(url)
        }
        assertFalse(uploader.upload("test.jpg", 1, byteArrayOf(1).inputStream()))
        assertEquals(listOf("/a", "/a/b", "/a/b/test.jpg"), paths)
    }

    @Test
    fun `both Telegram upload paths use the selected route`() = runBlocking {
        val calls = mutableListOf<Connection>()
        val uploader = TelegramUploader("unused", "unused") { Connection(it).also(calls::add) }
        for (size in listOf(1L, -1L)) {
            val source = BackupUploadSource.StreamSource({ byteArrayOf(1).inputStream() }, size)
            assertTrue(uploader.upload(source, "test.jpg"))
        }
        assertEquals(listOf("POST", "POST"), calls.map { it.requestMethod })
    }
}
