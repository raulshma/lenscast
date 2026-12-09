package com.raulshma.lenscast.camera.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The sub-region ring policy (issue #36): clamp, collapse, validate, cap. */
class ZonePolygonPolicyTest {

    private fun ring(id: String = "r1", vararg pts: Pair<Float, Float>) =
        ZonePolygon(id, pts.map { ZonePoint(it.first, it.second) })

    @Test
    fun `points clamp into the frame and duplicates collapse`() {
        val normalized = ZonePolygonPolicy.normalized(
            ring("r1", -0.5f to 0f, 0.5f to 0f, 0.5f to 0f, 0.5f to 0.5f, 0f to 0.5f),
        )!!
        assertEquals("r1", normalized.id)
        assertEquals(
            listOf(ZonePoint(0f, 0f), ZonePoint(0.5f, 0f), ZonePoint(0.5f, 0.5f), ZonePoint(0f, 0.5f)),
            normalized.points,
        )
    }

    @Test
    fun `a closing repeat of the first point is dropped`() {
        val normalized = ZonePolygonPolicy.normalized(
            ring("r1", 0f to 0f, 0.5f to 0f, 0.5f to 0.5f, 0f to 0.5f, 0f to 0f),
        )!!
        assertEquals(4, normalized.points.size)
    }

    @Test
    fun `fewer than three distinct points or zero area drops the ring`() {
        assertNull(ZonePolygonPolicy.normalized(ring("r1", 0f to 0f, 0.5f to 0.5f)))
        assertNull(ZonePolygonPolicy.normalized(ring("r1", 0f to 0f, 0.5f to 0f, 1f to 0f)))
        assertNull(ZonePolygonPolicy.normalized(ring("r1")))
    }

    @Test
    fun `a bowtie ring is not simple and drops`() {
        assertNull(
            ZonePolygonPolicy.normalized(
                ring("r1", 0f to 0f, 0.5f to 0.5f, 0.5f to 0f, 0f to 0.5f),
            ),
        )
    }

    @Test
    fun `non-finite points drop out instead of poisoning the ring`() {
        val normalized = ZonePolygonPolicy.normalized(
            ZonePolygon(
                "r1",
                listOf(ZonePoint(0f, 0f), ZonePoint(Float.NaN, 0f), ZonePoint(0.5f, 0f), ZonePoint(0.5f, 0.5f), ZonePoint(0f, 0.5f)),
            ),
        )!!
        assertEquals(4, normalized.points.size)
    }

    @Test
    fun `duplicate zone ids are re-minted so sub-regions stay addressable`() {
        val out = ZonePolygonPolicy.normalizedPolygons(listOf(ring("dup", 0f to 0f, 0.4f to 0f, 0.4f to 0.4f), ring("dup", 0.6f to 0.6f, 1f to 0.6f, 1f to 1f)))
        assertEquals(2, out.size)
        assertEquals("dup", out[0].id)
        assertNotEquals("dup", out[1].id)
    }

    @Test
    fun `counts are capped`() {
        val manyPoints = ZonePolygon("big", (0 until 200).map { ZonePoint((it % 10) * 0.1f, (it / 10 % 10) * 0.1f) })
        val one = ZonePolygonPolicy.normalized(manyPoints)
        assertTrue(one == null || one.points.size <= ZonePolygonPolicy.MAX_POINTS_PER_POLYGON)
        val manyRings = (0 until 40).map { i ->
            val x = (i % 8) * 0.1f
            ZonePolygon.rect(id = "r$i", x = x, y = 0f, width = 0.05f, height = 0.05f)
        }
        assertEquals(ZonePolygonPolicy.MAX_POLYGONS_PER_ZONE, ZonePolygonPolicy.normalizedPolygons(manyRings).size)
    }

    @Test
    fun `bbox and area of a trapezoid`() {
        val trap = ring("t", 0.1f to 0.2f, 0.5f to 0.3f, 0.4f to 0.6f, 0f to 0.5f)
        val box = trap.bbox()!!
        assertEquals(0f, box.x)
        assertEquals(0.2f, box.y)
        assertEquals(0.5f, box.width)
        assertEquals(0.4f, box.height, 0.0001f)
        assertTrue(trap.area() > 0.1)
    }
}
