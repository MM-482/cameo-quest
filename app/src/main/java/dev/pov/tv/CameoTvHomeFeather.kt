package dev.pov.tv

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.ComposeShader
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.view.View
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/**
 * The lower part of the Apple TV app's Home in Apple's tvOS kit ("Sidebar with Up Next Videos"): the featured
 * artwork fills the screen, and under a feathered mask its lower part is blurred (the kit's 136 point background
 * blur) and darkened (#111111 at 50%), so the Up Next row reads over it.
 *
 * The mask, read from the kit: nothing above 579 points down the 1080 point screen, 41% at 644, the whole of it from
 * 799 to the bottom. The blur is worked out once per picture on a small copy (a tenth of the screen) and stretched
 * with filtering, so scrolling and focus cost nothing extra.
 */
internal class CameoTvHomeFeather(context: Context) : View(context) {
    private var blurred: Bitmap? = null
    private var revision = 0
    private val picture = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    private val darken = Paint(Paint.DITHER_FLAG)
    // What a material over this picture shows: the same blurred picture, and the feather's darkening where it reaches.
    private val crop = Matrix()
    private var behindArt: BitmapShader? = null
    private var behindDark: LinearGradient? = null
    // tvOS's dark material keeps its darkness over a bright picture: what shows through is toned down before the
    // tint, so a bar or button over snow or sky stays dark and its white type reads.
    private val behindArtPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG).apply {
        colorFilter = android.graphics.ColorMatrixColorFilter(android.graphics.ColorMatrix().apply { setScale(.6f, .6f, .6f, 1f) })
    }
    private val behindDarkPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
    private val shift = Matrix()
    private val hostAt = IntArray(2)
    private val mineAt = IntArray(2)

    init {
        tag = TAG
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** Follows the featured picture: [drawable] is what the artwork shows now (or null while it has none). */
    fun follow(drawable: Drawable?) {
        val mine = ++revision
        val source = (drawable as? BitmapDrawable)?.bitmap
        if (source == null || source.isRecycled) {
            blurred = null
            shade()
            invalidate()
            materialsChanged()
            return
        }
        worker.execute {
            val result = runCatching { blur(source) }.getOrNull()
            post { if (mine == revision) { blurred = result; shade(); invalidate(); materialsChanged() } }
        }
    }

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        super.onSizeChanged(width, height, oldWidth, oldHeight)
        shade()
    }

    private fun shade() {
        val h = height.toFloat()
        val w = width.toFloat()
        if (h <= 0f || w <= 0f) return
        // The kit measures its mask on the screen; the picture may run a little past the screen's foot.
        val screen = screenHeight().coerceAtMost(h)
        val stops = floatArrayOf(START * screen / h, LIGHT * screen / h, FULL * screen / h, 1f)
        fun darkening() = LinearGradient(0f, 0f, 0f, h,
            intArrayOf(0, 0, alpha(DARKEN, .41f), alpha(DARKEN, 1f), alpha(DARKEN, 1f)),
            floatArrayOf(0f, stops[0], stops[1], stops[2], 1f), Shader.TileMode.CLAMP)
        darken.shader = darkening()
        behindDark = darkening()
        val image = blurred ?: run { picture.shader = null; behindArt = null; return }
        // Placed as the sharp artwork is: centred and cropped to fill the screen.
        val scale = maxOf(w / image.width, h / image.height)
        crop.setScale(scale, scale)
        crop.postTranslate((w - image.width * scale) / 2f, (h - image.height * scale) / 2f)
        val art = BitmapShader(image, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply { setLocalMatrix(crop) }
        behindArt = BitmapShader(image, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        val mask = LinearGradient(0f, 0f, 0f, h, intArrayOf(0, 0, 0x69000000, 0xFF000000.toInt(), 0xFF000000.toInt()),
            floatArrayOf(0f, stops[0], stops[1], stops[2], 1f), Shader.TileMode.CLAMP)
        picture.shader = ComposeShader(art, mask, PorterDuff.Mode.DST_IN)
    }

    /**
     * Paints, in [area] of [host] (a rounded rectangle with [corner] radius), what the kit's material shows of this
     * picture: the picture behind it blurred (the kit's 136 point blur), darkened as the feather darkens it there.
     * The material's own tint goes on top. False when Home's picture is not on screen.
     */
    fun paintBehind(canvas: Canvas, host: View, area: android.graphics.RectF, corner: Float): Boolean {
        val art = behindArt ?: return false
        if (!isShown || width == 0 || height == 0) return false
        var layer: View? = this
        while (layer != null) {
            if (layer.alpha <= .01f) return false
            layer = layer.parent as? View
        }
        host.getLocationOnScreen(hostAt)
        getLocationOnScreen(mineAt)
        val dx = (hostAt[0] - mineAt[0]).toFloat()
        val dy = (hostAt[1] - mineAt[1]).toFloat()
        shift.set(crop)
        shift.postTranslate(-dx, -dy)
        art.setLocalMatrix(shift)
        behindArtPaint.shader = art
        canvas.drawRoundRect(area, corner, corner, behindArtPaint)
        behindDark?.let { dark ->
            shift.setTranslate(-dx, -dy)
            dark.setLocalMatrix(shift)
            behindDarkPaint.shader = dark
            canvas.drawRoundRect(area, corner, corner, behindDarkPaint)
        }
        return true
    }

    private fun materialsChanged() = hosts.keys.toList().forEach(View::invalidate)

    // Leaving Home hides the picture: the tab bar must stop showing it (it kept a stale blur on Movies).
    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        materialsChanged()
    }

    private fun screenHeight(): Float = (rootView?.height?.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels).toFloat()

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val top = screenHeight().coerceAtMost(h) * START
        if (picture.shader != null) canvas.drawRect(0f, top, w, h, picture)
        if (darken.shader != null) canvas.drawRect(0f, top, w, h, darken)
    }

    companion object {
        const val TAG = "cameo-tv:home-feather"
        /** The kit's mask, as fractions of the screen's height (579, 644 and 799 of 1080 points). */
        const val START = 579f / 1080f
        const val LIGHT = 644f / 1080f
        const val FULL = 799f / 1080f
        /** The kit's darkening: #111111 at 50%. */
        const val DARKEN = 0x80111111.toInt()
        /** The working copy's width: a tenth of the kit's 1920 points. */
        private const val SMALL = 192
        /** The kit's 136 point blur is a Gaussian of about 68 points: about 6.8 pixels on the small copy, as three box passes. */
        private const val BOX = 6

        /** Views whose material shows this picture; they repaint when it changes. */
        internal val hosts = java.util.WeakHashMap<View, Boolean>()

        private val worker = Executors.newSingleThreadExecutor { task -> Thread(task, "cameo-home-feather").apply { isDaemon = true } }

        private fun alpha(color: Int, share: Float): Int =
            (((color ushr 24) * share).roundToInt().coerceIn(0, 255) shl 24) or (color and 0xFFFFFF)

        /** A small, softly blurred copy of [source]. */
        internal fun blur(source: Bitmap): Bitmap {
            val readable = if (source.config == Bitmap.Config.HARDWARE) source.copy(Bitmap.Config.ARGB_8888, false) else source
            val width = SMALL
            val height = (SMALL * readable.height / readable.width.toFloat()).roundToInt().coerceAtLeast(1)
            val small = Bitmap.createScaledBitmap(readable, width, height, true)
            val pixels = IntArray(width * height)
            small.getPixels(pixels, 0, width, 0, 0, width, height)
            repeat(3) {
                boxHorizontal(pixels, width, height, BOX)
                boxVertical(pixels, width, height, BOX)
            }
            return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
        }

        private fun boxHorizontal(pixels: IntArray, width: Int, height: Int, radius: Int) {
            val line = IntArray(width)
            val span = radius * 2 + 1
            for (y in 0 until height) {
                val row = y * width
                var r = 0; var g = 0; var b = 0
                for (k in -radius..radius) { val p = pixels[row + k.coerceIn(0, width - 1)]; r += p shr 16 and 255; g += p shr 8 and 255; b += p and 255 }
                for (x in 0 until width) {
                    line[x] = (0xFF shl 24) or ((r / span) shl 16) or ((g / span) shl 8) or (b / span)
                    val out = pixels[row + (x - radius).coerceIn(0, width - 1)]
                    val into = pixels[row + (x + radius + 1).coerceIn(0, width - 1)]
                    r += (into shr 16 and 255) - (out shr 16 and 255)
                    g += (into shr 8 and 255) - (out shr 8 and 255)
                    b += (into and 255) - (out and 255)
                }
                System.arraycopy(line, 0, pixels, row, width)
            }
        }

        private fun boxVertical(pixels: IntArray, width: Int, height: Int, radius: Int) {
            val column = IntArray(height)
            val span = radius * 2 + 1
            for (x in 0 until width) {
                var r = 0; var g = 0; var b = 0
                for (k in -radius..radius) { val p = pixels[k.coerceIn(0, height - 1) * width + x]; r += p shr 16 and 255; g += p shr 8 and 255; b += p and 255 }
                for (y in 0 until height) {
                    column[y] = (0xFF shl 24) or ((r / span) shl 16) or ((g / span) shl 8) or (b / span)
                    val out = pixels[(y - radius).coerceIn(0, height - 1) * width + x]
                    val into = pixels[(y + radius + 1).coerceIn(0, height - 1) * width + x]
                    r += (into shr 16 and 255) - (out shr 16 and 255)
                    g += (into shr 8 and 255) - (out shr 8 and 255)
                    b += (into and 255) - (out and 255)
                }
                for (y in 0 until height) pixels[y * width + x] = column[y]
            }
        }
    }
}
