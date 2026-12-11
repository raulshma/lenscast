package com.raulshma.lenscast.streaming.web

import android.content.Context
import com.raulshma.lenscast.capture.IntervalCapturePolicy
import com.raulshma.lenscast.capture.IntervalCaptureScheduler
import com.raulshma.lenscast.core.AppJson
import com.raulshma.lenscast.streaming.model.IntervalCaptureStatusDto
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

/**
 * Pins the handler -> scheduler wiring that was previously invisible in
 * tests (the handler was only ever mockk'd wholesale by ApiRouterTest):
 *
 *  - start forwards the request's intervalSeconds / totalCaptures /
 *    flashMode to the scheduler seam EXACTLY — the two counts are
 *    numerically distinct (30 vs 50) and the flash is the non-default
 *    AUTO, so an interval<->total swap or a dropped/misnamed flash
 *    cannot pass;
 *  - status mirrors the snapshot's isRunning/completedCaptures onto
 *    the DTO verbatim, at both the running (true/7) and stopped
 *    (false/0) poles, so an isRunning inversion cannot pass;
 *  - stop reaches the scheduler seam exactly once and answers success.
 *
 * Plain JUnit suffices: with the seams injected the handler never
 * touches its Context (the relaxed mock stands in only for the
 * production defaults), and android.util.Log returns defaults under
 * unitTests.returnDefaultValues. The production default seams
 * themselves are pinned separately below against the real
 * [IntervalCaptureScheduler] object (mockkObject, the
 * RecordingSessionsWebHandlerTest precedent).
 */
class IntervalCaptureWebHandlerTest {

    private val statusAdapter = AppJson.moshi.adapter(IntervalCaptureStatusDto::class.java)

    private fun handler(
        startScheduler: (intervalSeconds: Long, totalCaptures: Int, flashMode: String) -> Unit = { _, _, _ -> },
        stopScheduler: () -> Unit = {},
        statusProvider: () -> IntervalCapturePolicy.StatusSnapshot =
            { IntervalCapturePolicy.StatusSnapshot(isRunning = false, completedCaptures = 0) },
    ) = IntervalCaptureWebHandler(
        context = mockk<Context>(relaxed = true),
        startScheduler = startScheduler,
        stopScheduler = stopScheduler,
        statusProvider = statusProvider,
    )

    private fun decodeStatus(body: String): IntervalCaptureStatusDto {
        val dto = statusAdapter.fromJson(body)
        assertNotNull(dto)
        return dto!!
    }

    @Test
    fun `start forwards interval, total, and flash to the scheduler seam exactly`() = runBlocking {
        val starts = mutableListOf<Triple<Long, Int, String>>()
        val body = handler(
            startScheduler = { intervalSeconds, totalCaptures, flashMode ->
                starts += Triple(intervalSeconds, totalCaptures, flashMode)
            },
        ).start("""{"intervalSeconds":30,"totalCaptures":50,"flashMode":"AUTO"}""")

        // 30 (Long) vs 50 (Int) vs "AUTO": mutually distinct, so any
        // interval<->total swap or flash mis-forward changes this list.
        assertEquals(listOf(Triple(30L, 50, "AUTO")), starts)
        assertEquals("""{"success":true}""", body)
    }

    @Test
    fun `status mirrors a running snapshot onto the DTO`() = runBlocking {
        var statusCalls = 0
        val dto = decodeStatus(
            handler(
                statusProvider = {
                    statusCalls++
                    IntervalCapturePolicy.StatusSnapshot(isRunning = true, completedCaptures = 7)
                },
            ).status(),
        )

        assertEquals(1, statusCalls)
        assertEquals(true, dto.isRunning)
        assertEquals(7, dto.completedCaptures)
    }

    @Test
    fun `status mirrors a stopped snapshot onto the DTO`() = runBlocking {
        var statusCalls = 0
        val dto = decodeStatus(
            handler(
                statusProvider = {
                    statusCalls++
                    IntervalCapturePolicy.StatusSnapshot(isRunning = false, completedCaptures = 0)
                },
            ).status(),
        )

        assertEquals(1, statusCalls)
        assertEquals(false, dto.isRunning)
        assertEquals(0, dto.completedCaptures)
    }

    @Test
    fun `production default seams reach the scheduler object exactly`() = runBlocking {
        // The handler under test carries ONLY its Context: start/stop/status
        // must fall through the production default seams into the real
        // IntervalCaptureScheduler object (mocked at the object boundary),
        // with the start's completedCaptures=0 spelled out.
        val context = mockk<Context>(relaxed = true)
        val handler = IntervalCaptureWebHandler(context = context)
        mockkObject(IntervalCaptureScheduler)
        try {
            every { IntervalCaptureScheduler.start(any(), any(), any(), any(), any()) } returns Unit
            every { IntervalCaptureScheduler.stop(any()) } returns Unit
            every { IntervalCaptureScheduler.getStatus(any()) } returns
                IntervalCapturePolicy.StatusSnapshot(isRunning = true, completedCaptures = 7)

            val startBody = handler.start("""{"intervalSeconds":30,"totalCaptures":50,"flashMode":"AUTO"}""")
            assertEquals("""{"success":true}""", startBody)
            verify(exactly = 1) {
                IntervalCaptureScheduler.start(context, 30L, 50, "AUTO", 0)
            }

            val stopBody = handler.stop()
            assertEquals("""{"success":true}""", stopBody)
            verify(exactly = 1) { IntervalCaptureScheduler.stop(context) }

            val dto = decodeStatus(handler.status())
            verify(exactly = 1) { IntervalCaptureScheduler.getStatus(context) }
            assertEquals(true, dto.isRunning)
            assertEquals(7, dto.completedCaptures)
        } finally {
            unmockkObject(IntervalCaptureScheduler)
        }
    }

    @Test
    fun `stop reaches the scheduler seam exactly once and answers success`() = runBlocking {
        var stopCalls = 0
        val body = handler(stopScheduler = { stopCalls++ }).stop()

        assertEquals(1, stopCalls)
        assertEquals("""{"success":true}""", body)
    }
}
