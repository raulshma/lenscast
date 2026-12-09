package com.raulshma.lenscast.streaming

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The NV21 polygon rasteriser's scanline spans (issue #36). */
class PolygonScanlineTest {

    private fun rect(x1: Float, y1: Float, x2: Float, y2: Float) =
        listOf(x1 to y1, x2 to y1, x2 to y2, x1 to y2)

    @Test
    fun `an axis-aligned ring spans its full rows conservatively`() {
        val spans = PolygonScanline.spans(rect(16f, 16f, 48f, 48f), 16, 48)
        assertEquals(32, spans.size)
        assertEquals(listOf(16 until 48), spans[20])
    }

    @Test
    fun `a triangle narrows toward its apex`() {
        // Apex top-centre, base at the bottom: row 8 crosses near x≈28..36,
        // row 56 near x≈4..60.
        val spans = PolygonScanline.spans(listOf(32f to 0f, 60f to 60f, 4f to 60f), 0, 64)
        val top = spans[8]!!.single()
        val bottom = spans[56]!!.single()
        assertTrue(top.first > bottom.first)
        assertTrue(top.last < bottom.last)
    }

    @Test
    fun `a concave ring yields two spans on the notched rows`() {
        // A U: outer box with a rectangular notch cut from the top middle.
        val u = listOf(
            0f to 0f, 20f to 0f, 20f to 20f, 40f to 20f,
            40f to 0f, 60f to 0f, 60f to 60f, 0f to 60f,
        )
        val spans = PolygonScanline.spans(u, 0, 60)
        assertEquals(2, spans[10]!!.size)
        assertEquals(1, spans[40]!!.size)
    }

    @Test
    fun `degenerate input spans nothing`() {
        assertTrue(PolygonScanline.spans(listOf(0f to 0f, 1f to 1f), 0, 10).isEmpty())
        assertTrue(PolygonScanline.spans(rect(0f, 0f, 10f, 10f), 10, 10).isEmpty())
    }
}
