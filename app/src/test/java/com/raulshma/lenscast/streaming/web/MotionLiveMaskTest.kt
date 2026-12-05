package com.raulshma.lenscast.streaming.web

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The live overlay's changed-cell mask on the wire: bit-packed row-major
 * from the upright picture's top-left, the leftmost cell of each byte in its
 * highest bit, base64. The overlay decodes it with nothing but `cols` and
 * `rows`, so the packing is a contract, not an implementation detail.
 */
class MotionLiveMaskTest {

    /** The grid's mask with [changedCells] set (the rest unchanged), encoded. */
    private fun mask(cols: Int, rows: Int, vararg changedCells: Int): String {
        val changed = ByteArray(cols * rows)
        changedCells.forEach { changed[it] = 1 }
        return MotionLiveMask.encode(changed, cols, rows)
    }

    @Test
    fun `row-major from the top-left, the leftmost cell of each byte in its highest bit`() {
        // Cells 0 and 7 of the first row: the outer bits of the first byte.
        assertEquals("gQAAAA==", mask(8, 4, 0, 7))
        // Cell 8 opens the second byte; cell 10 sits two bits further in.
        assertEquals("AKAAAA==", mask(8, 4, 8, 10))
        // A row is not a byte: on a 10-wide grid cells 8 and 9 still share byte one.
        assertEquals("AMA=", mask(10, 1, 8, 9))
    }

    @Test
    fun `a grid that is not whole bytes pads the last byte with zeros`() {
        // Six cells, all changed: one byte whose last two bits stay zero.
        assertEquals("/A==", mask(6, 1, 0, 1, 2, 3, 4, 5))
        // 10 cells fill two bytes, and only the first two bits of the second.
        assertEquals("AMA=", mask(10, 1, 8, 9))
        assertEquals("APA=", mask(12, 1, 8, 9, 10, 11))
    }

    @Test
    fun `an unchanged grid is all zero bytes, and an empty one is nothing`() {
        assertEquals("AAAAAA==", mask(8, 4))
        assertEquals("", mask(0, 0))
        // The detector's own grid: 64×32 is 2,048 cells, 256 bytes on the wire.
        val wide = mask(64, 32)
        assertEquals(256, java.util.Base64.getDecoder().decode(wide).size)
    }

    @Test
    fun `the mask is cut to the grid, and a short one reads as unchanged beyond its end`() {
        // Longer than the grid: the surplus cells are nobody's.
        assertEquals("/w==", MotionLiveMask.encode(ByteArray(16) { 1 }, 8, 1))
        // Shorter: the cells it does not cover are unchanged, not an error.
        assertEquals("wAA=", MotionLiveMask.encode(byteArrayOf(1, 1), 8, 2))
    }

    @Test
    fun `the contract fixture's mask is the fourteen cells it claims`() {
        // web/contract/motion-live.json: an 8×4 grid, 14 changed cells in three runs.
        val changed = java.util.Base64.getDecoder().decode("PH48AA==")

        assertEquals("PH48AA==", mask(8, 4, 2, 3, 4, 5, 9, 10, 11, 12, 13, 14, 18, 19, 20, 21))
        assertEquals(14, changed.sumOf { Integer.bitCount(it.toInt() and 0xFF) })
    }
}
