package com.raulshma.lenscast.streaming.web

import com.raulshma.lenscast.core.AppJson
import com.raulshma.lenscast.core.SirenPlayer
import com.raulshma.lenscast.streaming.model.SuccessResponse
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * POST /api/deterrence: `siren == true` starts the siren, anything else
 * stops it. The true/false branches are pinned separately so an inverted
 * start↔stop swap fails exactly one of them. A body that fails to decode
 * answers `success:false` and touches neither call. The `{}` case pins the
 * actual absent-field behavior: `siren` decodes to null, which is not
 * `true`, so the handler stops the siren and still answers success.
 */
class DeterrenceWebHandlerTest {

    private val sirenPlayer: SirenPlayer = mockk()
    private val handler = DeterrenceWebHandler(sirenPlayer)

    private fun stubSiren() {
        every { sirenPlayer.start() } returns Unit
        every { sirenPlayer.stop() } returns Unit
    }

    private fun successOf(body: String): Boolean =
        AppJson.moshi.adapter(SuccessResponse::class.java).fromJson(body)!!.success

    @Test
    fun `siren true starts the siren exactly once and never stops it`() {
        stubSiren()

        val response = handler.setSiren("""{"siren":true}""")

        assertTrue(successOf(response))
        verify(exactly = 1) { sirenPlayer.start() }
        verify(exactly = 0) { sirenPlayer.stop() }
    }

    @Test
    fun `siren false stops the siren exactly once and never starts it`() {
        stubSiren()

        val response = handler.setSiren("""{"siren":false}""")

        assertTrue(successOf(response))
        verify(exactly = 1) { sirenPlayer.stop() }
        verify(exactly = 0) { sirenPlayer.start() }
    }

    @Test
    fun `an absent siren field stops the siren and still answers success`() {
        stubSiren()

        val response = handler.setSiren("{}")

        // Pinned actual behavior: null is not true, so the else branch stops.
        assertTrue(successOf(response))
        verify(exactly = 1) { sirenPlayer.stop() }
        verify(exactly = 0) { sirenPlayer.start() }
    }

    @Test
    fun `malformed JSON answers failure and touches neither siren call`() {
        stubSiren()

        val response = handler.setSiren("not json")

        assertFalse(successOf(response))
        verify(exactly = 0) { sirenPlayer.start() }
        verify(exactly = 0) { sirenPlayer.stop() }
    }
}
