package com.raulshma.lenscast.capture.motion

import com.raulshma.lenscast.core.YuvConverter
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The frame-to-grid reduction: 8 px cells at the production sizes, each the
 * mean of its 4×4 box, with the output rotation applied while sampling. The
 * 16×12 frames here get one cell per pixel, so a single lit pixel pins where
 * a rotation puts it.
 */
class LumaGridSamplerTest {

    /** A [w]×[h] NV21 frame whose Y plane comes from [y] and whose chroma is neutral. */
    private fun nv21(w: Int, h: Int, y: (x: Int, row: Int) -> Int): ByteArray {
        val frame = ByteArray(w * h * 3 / 2) { 128.toByte() }
        for (row in 0 until h) {
            for (col in 0 until w) frame[row * w + col] = y(col, row).toByte()
        }
        return frame
    }

    @Test
    fun `a flat frame samples flat at every rotation`() {
        val frame = nv21(1280, 720) { _, _ -> 110 }
        for (rotation in listOf(0, 90, 180, 270)) {
            val grid = LumaGridSampler.sample(frame, 1280, 720, rotation)
            val portrait = rotation == 90 || rotation == 270
            assertEquals(if (portrait) 90 else 160, grid.cols)
            assertEquals(if (portrait) 160 else 90, grid.rows)
            assertTrue("rotation $rotation", grid.cells.all { it == 110f })
        }
        val fourThree = LumaGridSampler.sample(nv21(960, 720) { _, _ -> 110 }, 960, 720, 0)
        assertEquals(120, fourThree.cols)
        assertEquals(90, fourThree.rows)
        assertTrue(fourThree.cells.all { it == 110f })
    }

    @Test
    fun `at 720p a cell is 8 px - an 8 px block lights exactly one`() {
        val frame = nv21(1280, 720) { x, y -> if (x in 320..327 && y in 320..327) 200 else 100 }
        val grid = LumaGridSampler.sample(frame, 1280, 720, 0)
        assertEquals(160, grid.cols)
        assertEquals(90, grid.rows)
        assertEquals(200f, grid.cells[40 * 160 + 40], 0f)
        assertEquals(1, grid.cells.count { it != 100f })
    }

    @Test
    fun `a cell is the mean of its 4x4 box`() {
        // A vertical edge through the middle of a column of cells: half of each box's probes sit on either side.
        val frame = nv21(1280, 720) { x, _ -> if (x >= 324) 200 else 0 }
        val grid = LumaGridSampler.sample(frame, 1280, 720, 0)
        assertEquals(0f, grid.cells[40 * 160 + 39], 0f)
        assertEquals(100f, grid.cells[40 * 160 + 40], 0f)
        assertEquals(200f, grid.cells[40 * 160 + 41], 0f)
    }

    @Test
    fun `each rotation maps the sensor's pixels where the picture puts them`() {
        val cases = listOf(
            Triple(0, 5 to 7, 7 * 16 + 5),
            // The sensor's bottom row becomes the picture's left column.
            Triple(90, 3 to 11, 3 * 12 + 0),
            // Bottom-right becomes top-left.
            Triple(180, 15 to 11, 0),
            // The sensor's right column becomes the picture's top row.
            Triple(270, 15 to 4, 0 * 12 + 4),
        )
        for ((rotation, pixel, cell) in cases) {
            val frame = nv21(16, 12) { x, y -> if (x == pixel.first && y == pixel.second) 200 else 0 }
            val grid = LumaGridSampler.sample(frame, 16, 12, rotation)
            val cols = if (rotation == 90 || rotation == 270) 12 else 16
            assertEquals("$rotation: cols", cols, grid.cols)
            assertEquals("$rotation: rows", 28 - cols, grid.rows)
            assertEquals("$rotation: lit cell", 200f, grid.cells[cell], 0f)
            assertEquals("$rotation: lit cells", 1, grid.cells.count { it != 0f })
        }
    }

    @Test
    fun `sampling at a rotation equals sampling the frame the pipeline's rotateNv21 produced`() {
        val frame = nv21(16, 12) { x, y -> (x * 37 + y * 91) % 256 }
        for (rotation in listOf(0, 90, 180, 270)) {
            val rotated = YuvConverter.rotateNv21(frame, 16, 12, rotation)
            val (width, height) = LumaGridSampler.uprightSize(16, 12, rotation)
            val expected = LumaGridSampler.sample(rotated, width, height, 0)
            val actual = LumaGridSampler.sample(frame, 16, 12, rotation)
            assertEquals("rotation $rotation: cols", expected.cols, actual.cols)
            assertEquals("rotation $rotation: rows", expected.rows, actual.rows)
            assertArrayEquals("rotation $rotation", expected.cells, actual.cells, 0f)
        }
    }

    @Test
    fun `a rotation off the ladder is the identity`() {
        val frame = nv21(16, 12) { x, y -> (x * 37 + y * 91) % 256 }
        val upright = LumaGridSampler.sample(frame, 16, 12, 0)
        assertEquals(16 to 12, LumaGridSampler.uprightSize(16, 12, 45))
        assertArrayEquals(upright.cells, LumaGridSampler.sample(frame, 16, 12, 45).cells, 0f)
    }

    @Test
    fun `a short or empty buffer yields zeros where the frame is missing`() {
        // The first row and four pixels of the second, all lit.
        val short = ByteArray(20) { 200.toByte() }
        val grid = LumaGridSampler.sample(short, 16, 12, 0)
        assertEquals(200f, grid.cells[1], 0f)
        assertEquals(200f, grid.cells[16 + 3], 0f)
        assertEquals(0f, grid.cells[16 + 4], 0f)
        assertEquals(0f, grid.cells[5 * 16 + 1], 0f)

        val empty = LumaGridSampler.sample(ByteArray(0), 16, 12, 0)
        assertTrue(empty.cells.all { it == 0f })
    }

    @Test
    fun `sampling into an existing grid rewrites every cell`() {
        val out = LumaGrid(16, 12)
        LumaGridSampler.sample(nv21(16, 12) { _, _ -> 200 }, 16, 12, 0, out)
        assertTrue(out.cells.all { it == 200f })
        LumaGridSampler.sample(nv21(16, 12) { _, _ -> 10 }, 16, 12, 0, out)
        assertTrue(out.cells.all { it == 10f })
    }

    @Test
    fun `a grid of the wrong shape is refused`() {
        val frame = nv21(16, 12) { _, _ -> 0 }
        assertThrows(IllegalArgumentException::class.java) {
            LumaGridSampler.sample(frame, 16, 12, 0, LumaGrid(4, 4))
        }
    }
}
