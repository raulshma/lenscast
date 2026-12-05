package com.raulshma.lenscast.capture.motion

import com.raulshma.lenscast.camera.model.MotionZone

/** A [cols]×[rows] grid at [luma], with [paint] left to draw the scene on it. */
internal fun gridOf(cols: Int, rows: Int, luma: Float, paint: LumaGrid.() -> Unit = {}): LumaGrid =
    LumaGrid(cols, rows).also {
        it.cells.fill(luma)
        it.paint()
    }

/** Sets a rectangle of cells (cell coordinates, row-major) to [luma]. */
internal fun LumaGrid.paint(x: Int, y: Int, w: Int, h: Int, luma: Float) {
    for (row in y until y + h) {
        for (col in x until x + w) cells[row * cols + col] = luma
    }
}

/** A zone covering the given fraction of the picture: [x], [y], [w], [h] in 0..1. */
internal fun zoneOf(label: String, x: Float = 0f, y: Float = 0f, w: Float = 1f, h: Float = 1f): MotionZone =
    MotionZone(label = label, x = x, y = y, width = w, height = h, enabled = true)
