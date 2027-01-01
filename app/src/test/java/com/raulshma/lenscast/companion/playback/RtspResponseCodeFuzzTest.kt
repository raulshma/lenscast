package com.raulshma.lenscast.companion.playback

import java.io.IOException
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RtspResponseCodeFuzzTest {
    @Test
    fun `only a complete RTSP method and response code survive nested errors`() {
        val random = Random(48)
        val methods = listOf("OPTIONS", "DESCRIBE", "SETUP", "PLAY", "GET_PARAMETER")
        repeat(500) {
            val code = random.nextInt(100, 600)
            val message = "${methods.random(random)} $code"
            var failure = IOException(message)
            repeat(random.nextInt(6)) { failure = IOException("wrapper", failure) }
            assertEquals(code, rtspResponseCode(failure))
            val noise = random.nextInt().toString()
            assertNull(rtspResponseCode(IOException(message + noise)))
            assertNull(rtspResponseCode(IOException(noise + message)))
            assertNull(rtspResponseCode(IOException("DESCRIBE ${random.nextInt(600, 1000)}")))
        }
    }
}
