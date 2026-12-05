package dev.pov.tv

import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.widget.ImageView
import java.util.concurrent.Executors

/**
 * A softened copy of a title's artwork for the tvOS title page, made once per picture on a background thread:
 * the small copy the glass already keeps (or the picture itself) is shrunk to a few dozen pixels, blurred
 * there, and drawn back at full size, where the scaling smooths it further. Nothing heavy runs per frame;
 * scrolling only changes the copy's opacity.
 */
internal object CameoTvSoftArtwork {
    private val main = Handler(Looper.getMainLooper())
    private val work = Executors.newSingleThreadExecutor { task ->
        Thread({ android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND); task.run() }, "cameo-soft-art")
            .apply { isDaemon = true }
    }

    fun soften(drawable: Drawable?, target: ImageView) {
        val picture = (drawable as? BitmapDrawable)?.bitmap
        val ticket = picture?.let { System.identityHashCode(it).toString() }
        target.setTag(R.id.cameo_artwork_request, ticket)
        if (picture == null) { target.setImageDrawable(null); return }
        val source = CameoTvGlassScene.sampleOf(picture) ?: picture.takeIf { it.config != Bitmap.Config.HARDWARE } ?: return
        work.execute {
            val soft = runCatching { blur(source) }.getOrNull() ?: return@execute
            main.post { if (target.getTag(R.id.cameo_artwork_request) == ticket) target.setImageBitmap(soft) else soft.recycle() }
        }
    }

    /** Three box passes over a 64 pixel wide copy, close to a Gaussian at that size. */
    internal fun blur(source: Bitmap): Bitmap {
        val width = 64
        val height = (source.height * width / source.width.toFloat()).toInt().coerceAtLeast(1)
        val small = Bitmap.createScaledBitmap(source, width, height, true)
        val pixels = IntArray(width * height)
        small.getPixels(pixels, 0, width, 0, 0, width, height)
        if (small !== source) small.recycle()
        val scratch = IntArray(pixels.size)
        repeat(3) {
            box(pixels, scratch, width, height, 3, horizontal = true)
            box(scratch, pixels, width, height, 3, horizontal = false)
        }
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }

    private fun box(input: IntArray, output: IntArray, width: Int, height: Int, radius: Int, horizontal: Boolean) {
        val lines = if (horizontal) height else width
        val length = if (horizontal) width else height
        for (line in 0 until lines) {
            for (at in 0 until length) {
                var r = 0; var g = 0; var b = 0; var count = 0
                for (offset in -radius..radius) {
                    val position = (at + offset).coerceIn(0, length - 1)
                    val color = if (horizontal) input[line * width + position] else input[position * width + line]
                    r += color shr 16 and 0xFF; g += color shr 8 and 0xFF; b += color and 0xFF; count++
                }
                val index = if (horizontal) line * width + at else at * width + line
                output[index] = (0xFF shl 24) or (r / count shl 16) or (g / count shl 8) or (b / count)
            }
        }
    }
}
