package com.raulshma.lenscast.streaming.web

import com.raulshma.lenscast.capture.DetectionCoordinator
import com.raulshma.lenscast.core.AppJson
import com.raulshma.lenscast.streaming.model.DetectionTestResponseDto
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * POST /api/detection/test, on the wire: the handler asks the coordinator
 * for one synthetic test dispatch and answers with the sinks that actually
 * dispatched — [DetectionTestResponseDto.dispatchedActions] is carried
 * through verbatim, and with no coordinator composed the answer is the
 * failure shape (success false, nothing dispatched) rather than the success
 * default with an empty list.
 */
class DetectionTestWebHandlerTest {

    private inline fun <reified T> decode(json: String): T =
        AppJson.moshi.adapter(T::class.java).fromJson(json) ?: error("Decoded to null: $json")

    @Test
    fun `the coordinator's dispatched actions ride the response verbatim`() = runBlocking {
        val coordinator = mockk<DetectionCoordinator>()
        coEvery { coordinator.dispatchTestAlert() } returns listOf("webhook", "mqtt")
        val handler = DetectionTestWebHandler(coordinator = { coordinator })

        val read = decode<DetectionTestResponseDto>(handler.test())

        assertTrue(read.success)
        assertEquals(listOf("webhook", "mqtt"), read.dispatchedActions)
    }

    @Test
    fun `no coordinator answers success false with nothing dispatched`() = runBlocking {
        val handler = DetectionTestWebHandler(coordinator = { null })

        val read = decode<DetectionTestResponseDto>(handler.test())

        assertFalse(read.success)
        assertEquals(emptyList<String>(), read.dispatchedActions)
    }
}
