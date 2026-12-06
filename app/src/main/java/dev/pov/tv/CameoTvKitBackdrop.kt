package dev.pov.tv

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import kotlin.math.roundToInt

/**
 * The screen behind tvOS's Library in Apple's tvOS design kit ("Sidebar Plain with Library"): a wallpaper under the
 * kit's material (#1E1E1E at 85% and #1CBBFF at 25% in Color blend, over a 136 point blur). What reaches the eye is a
 * dark slate blue, lighter and bluer across the top and to the right, darker low on the left.
 *
 * The colours are the kit's own finished screen, read from the kit in Figma on a grid of points where nothing sits on
 * the background, and drawn between those points as the blur draws them: smoothly. Worked out once, a tenth of the
 * screen's size, and stretched with filtering, so it costs nothing per frame.
 */
internal class CameoTvKitBackdrop : Drawable() {
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)

    override fun draw(canvas: Canvas) {
        canvas.drawColor(GRAY)
    }

    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
    @Deprecated("Drawable opacity") override fun getOpacity(): Int = PixelFormat.OPAQUE

    companion object {
        /**
         * The screen behind an Apple TV app page: the kit's material, #1E1E1E at 85%, over the black the kit lays
         * under every template. The blue in the kit's Library template is only its sample wallpaper showing through,
         * so it is not drawn: the page is a neutral dark gray.
         */
        const val GRAY = 0xFF1A1A1A.toInt()

        /** Where the kit was read, in its 1920 x 1080 points (its Library template over its sample wallpaper). */
        internal val XS = floatArrayOf(15f, 420f, 780f, 1140f, 1500f, 1880f)
        internal val YS = floatArrayOf(20f, 90f, 150f, 392f, 676f, 960f, 1070f)
        /** The kit's finished screen at those points, row by row (top to bottom), left to right. */
        internal val COLORS = intArrayOf(
            0xFF1C313B.toInt(), 0xFF1D323D.toInt(), 0xFF1D333E.toInt(), 0xFF1C333F.toInt(), 0xFF1C3541.toInt(), 0xFF1F3843.toInt(),
            0xFF1D323C.toInt(), 0xFF1D323D.toInt(), 0xFF1D333E.toInt(), 0xFF1C343F.toInt(), 0xFF1D3642.toInt(), 0xFF1F3944.toInt(),
            0xFF1E333D.toInt(), 0xFF1C323C.toInt(), 0xFF1E343F.toInt(), 0xFF1D3541.toInt(), 0xFF1F3943.toInt(), 0xFF213A45.toInt(),
            0xFF1C3039.toInt(), 0xFF1D333D.toInt(), 0xFF1D343F.toInt(), 0xFF213A44.toInt(), 0xFF263E47.toInt(), 0xFF263E48.toInt(),
            0xFF162228.toInt(), 0xFF152229.toInt(), 0xFF162228.toInt(), 0xFF152128.toInt(), 0xFF17252B.toInt(), 0xFF23353C.toInt(),
            0xFF162329.toInt(), 0xFF1A272C.toInt(), 0xFF19272D.toInt(), 0xFF18262B.toInt(), 0xFF19262B.toInt(), 0xFF1C2F37.toInt(),
            0xFF18252A.toInt(), 0xFF1D2D33.toInt(), 0xFF1B2A30.toInt(), 0xFF1C2A2F.toInt(), 0xFF19262C.toInt(), 0xFF1B2E35.toInt(),
        )
        /** The picture's size: one pixel for every 10 points of the kit's screen. */
        internal const val WIDTH = 192
        internal const val HEIGHT = 108

        /** The kit's colour at a point of its 1920 x 1080 screen. */
        fun colorAt(x: Float, y: Float): Int {
            val (column, across) = span(XS, x)
            val (row, down) = span(YS, y)
            fun at(c: Int, r: Int) = COLORS[r * XS.size + c]
            fun mix(a: Float, b: Float, t: Float) = a + (b - a) * t
            var argb = 0xFF shl 24
            for (shift in intArrayOf(16, 8, 0)) {
                fun channel(color: Int) = (color shr shift) and 0xFF
                val top = mix(channel(at(column, row)).toFloat(), channel(at(column + 1, row)).toFloat(), across)
                val bottom = mix(channel(at(column, row + 1)).toFloat(), channel(at(column + 1, row + 1)).toFloat(), across)
                argb = argb or (mix(top, bottom, down).roundToInt().coerceIn(0, 255) shl shift)
            }
            return argb
        }

        /** The cell of [marks] that holds [value], and how far across it [value] lies (held at the ends). */
        private fun span(marks: FloatArray, value: Float): Pair<Int, Float> {
            if (value <= marks.first()) return 0 to 0f
            if (value >= marks.last()) return marks.size - 2 to 1f
            val index = (0 until marks.size - 1).first { value < marks[it + 1] }
            return index to (value - marks[index]) / (marks[index + 1] - marks[index])
        }

        internal val picture: Bitmap by lazy {
            val pixels = IntArray(WIDTH * HEIGHT) { index ->
                colorAt((index % WIDTH + .5f) * 1920f / WIDTH, (index / WIDTH + .5f) * 1080f / HEIGHT)
            }
            Bitmap.createBitmap(pixels, WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        }
    }
}
