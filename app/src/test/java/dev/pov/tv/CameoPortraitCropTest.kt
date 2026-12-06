package dev.pov.tv

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A tall cast photo keeps its top, where the head is, instead of its middle (heads were cut off in round frames). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CameoPortraitCropTest {
    @Test fun `a tall photo becomes a square taken from its top`() {
        // A full-length photo: a red head in the top fifth, a grey body below.
        val tall = Bitmap.createBitmap(120, 300, Bitmap.Config.ARGB_8888)
        Canvas(tall).apply {
            drawColor(Color.GRAY)
            drawCircle(60f, 40f, 30f, Paint().apply { color = Color.RED })
        }
        val square = CameoPortraitCrop.square(tall)
        assertEquals(120, square.width)
        assertEquals(120, square.height)
        assertEquals("the head is in the square", Color.RED, square.getPixel(60, 40))
    }

    @Test fun `a wide photo keeps its middle and a square one is left as it is`() {
        val wide = Bitmap.createBitmap(300, 100, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        val square = CameoPortraitCrop.square(wide)
        assertEquals(100, square.width); assertEquals(100, square.height)
        val already = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
        assertSame(already, CameoPortraitCrop.square(already))
    }
}
