package com.raulshma.lenscast.capture.ml

import android.graphics.Bitmap
import android.graphics.Color
import com.raulshma.lenscast.core.YuvConverter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The model's input, turned upright: the frame the engine decodes must land
 * where the stream's own `YuvConverter.rotateNv21` puts it, because the
 * boxes the gate reports are drawn over that rotated stream.
 *
 * Pinned on the rotation alone. The engine's own decode hops through
 * `YuvImage.compressToJpeg`, which Robolectric's native graphics leaves
 * unimplemented, so the frames here are painted from luma instead — the
 * same sensor orientation a lossless decode would give, and an exact
 * comparison rather than a loose one.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class UprightBitmapTest {

    private companion object {
        const val WIDTH = 64
        const val HEIGHT = 32
    }

    /** A sensor frame in four luma quadrants over neutral chroma. */
    private fun quadrantFrame(): ByteArray {
        val nv21 = ByteArray(WIDTH * HEIGHT * 3 / 2) { 128.toByte() }
        for (y in 0 until HEIGHT) {
            for (x in 0 until WIDTH) {
                val luma = when {
                    x < WIDTH / 2 && y < HEIGHT / 2 -> 50
                    x >= WIDTH / 2 && y < HEIGHT / 2 -> 100
                    x < WIDTH / 2 -> 150
                    else -> 200
                }
                nv21[y * WIDTH + x] = luma.toByte()
            }
        }
        return nv21
    }

    /** The frame as a bitmap, one gray pixel per luma sample. */
    private fun painted(nv21: ByteArray, width: Int, height: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val luma = nv21[y * width + x].toInt() and 0xFF
                bitmap.setPixel(x, y, Color.rgb(luma, luma, luma))
            }
        }
        return bitmap
    }

    @Test
    fun `a frame turned upright lands where the stream's own rotation puts it, at every quarter turn`() {
        for (rotation in listOf(0, 90, 180, 270)) {
            val nv21 = quadrantFrame()
            val upright = UprightBitmap.rotate(painted(nv21, WIDTH, HEIGHT), rotation)
            val turned = rotation % 180 != 0
            assertEquals("rotation $rotation: width", if (turned) HEIGHT else WIDTH, upright.width)
            assertEquals("rotation $rotation: height", if (turned) WIDTH else HEIGHT, upright.height)

            val reference = painted(YuvConverter.rotateNv21(nv21, WIDTH, HEIGHT, rotation), upright.width, upright.height)
            for (y in 0 until upright.height) {
                for (x in 0 until upright.width) {
                    assertEquals("rotation $rotation, pixel ($x, $y)", reference.getPixel(x, y), upright.getPixel(x, y))
                }
            }
        }
    }

    @Test
    fun `a frame that needs no turn comes back as it was, and a turned one replaces its source`() {
        val source = Bitmap.createBitmap(8, 4, Bitmap.Config.ARGB_8888)
        source.eraseColor(Color.LTGRAY)

        assertSame("upright input is not copied", source, UprightBitmap.rotate(source, 0))
        assertSame("a full turn is no turn", source, UprightBitmap.rotate(source, 360))

        val upright = UprightBitmap.rotate(source, 90)
        assertEquals(4, upright.width)
        assertEquals(8, upright.height)
        assertTrue("the source is spent once the upright bitmap exists", source.isRecycled)
    }
}
