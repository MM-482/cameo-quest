package dev.pov.tv

import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.TransitionDrawable
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.View
import android.view.Window

/**
 * tvOS frosts the page behind menus, alerts and Control Center. This TV cannot blur live (it has no cross-window
 * blur), so the frost is a still: the window's current picture, copied small by the GPU (artwork lives in graphics
 * memory, which a software copy could not read), blurred, darkened and stretched back over the screen with
 * filtering, which smooths it further. It costs one 240x135 picture.
 */
internal object CameoTvFrost {
    private const val WIDTH = 240
    private const val HEIGHT = 135

    /** Copies [window] and hands back the frosted still on the main thread; nothing comes back if it cannot. */
    fun capture(window: Window?, darken: Int = 0x8C000000.toInt(), ready: (Drawable) -> Unit) {
        val decor = window?.peekDecorView() ?: return
        if (!decor.isAttachedToWindow || decor.width <= 0 || decor.height <= 0) return
        val bitmap = runCatching { Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888) }.getOrNull() ?: return
        runCatching {
            PixelCopy.request(window, bitmap, { result ->
                if (result != PixelCopy.SUCCESS) { bitmap.recycle(); return@request }
                blur(bitmap, 5); blur(bitmap, 4); blur(bitmap, 3)
                val still = BitmapDrawable(decor.resources, bitmap).apply { isFilterBitmap = true }
                ready(LayerDrawable(arrayOf(still, ColorDrawable(darken))))
            }, Handler(Looper.getMainLooper()))
        }.onFailure { bitmap.recycle() }
    }

    /**
     * Gives [target] a frosted copy of [window] behind it: the dark [resting] colour shows at once, and the frost
     * fades in over it when the copy arrives (a frame or two later).
     */
    fun behind(target: View, window: Window?, resting: Int = 0xC7000000.toInt(), darken: Int = 0x8C000000.toInt(),
        onFrosted: () -> Unit = {}) {
        target.background = ColorDrawable(resting)
        // High Contrast keeps solid panels: no picture shows through.
        if (CameoTvGlassPreferences.highContrast(target.context)) return
        capture(window, darken) { frost ->
            val fade = TransitionDrawable(arrayOf(ColorDrawable(resting), frost)).apply { isCrossFadeEnabled = true }
            target.background = fade
            fade.startTransition(if (CameoTvGlassPreferences.motionEnabled(target.context)) 180 else 0)
            onFrosted()
        }
    }

    /**
     * Frosts a panel shown in its own window (a dialog): the part of [window]'s picture that lies under [target]
     * is blurred and darkened behind the panel's own glass, so the page never reads through it. [radius] keeps
     * the panel's rounded outline.
     */
    fun under(target: View, window: Window?, radius: Float, darken: Int = 0x99000000.toInt()) {
        if (CameoTvGlassPreferences.highContrast(target.context)) return
        val decor = window?.peekDecorView() ?: return
        if (!decor.isAttachedToWindow || decor.width <= 0 || decor.height <= 0) return
        val bitmap = runCatching { Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888) }.getOrNull() ?: return
        runCatching {
            PixelCopy.request(window, bitmap, { result ->
                if (result != PixelCopy.SUCCESS) { bitmap.recycle(); return@request }
                blur(bitmap, 5); blur(bitmap, 4); blur(bitmap, 3)
                target.post {
                    if (!target.isAttachedToWindow || target.width <= 0) return@post
                    val at = IntArray(2).also(target::getLocationOnScreen)
                    val page = IntArray(2).also(decor::getLocationOnScreen)
                    val sx = bitmap.width / decor.width.toFloat()
                    val sy = bitmap.height / decor.height.toFloat()
                    val source = android.graphics.Rect(((at[0] - page[0]) * sx).toInt(), ((at[1] - page[1]) * sy).toInt(),
                        ((at[0] - page[0] + target.width) * sx).toInt(), ((at[1] - page[1] + target.height) * sy).toInt())
                    val crop = object : Drawable() {
                        private val paint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
                        override fun draw(canvas: android.graphics.Canvas) {
                            canvas.drawBitmap(bitmap, source, bounds, paint)
                            canvas.drawColor(darken)
                        }
                        override fun getOutline(outline: android.graphics.Outline) = outline.setRoundRect(bounds, radius)
                        override fun setAlpha(alpha: Int) { paint.alpha = alpha }
                        override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) { paint.colorFilter = colorFilter }
                        @Deprecated("Drawable opacity") override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
                    }
                    target.background = target.background?.let { glass -> LayerDrawable(arrayOf(crop, glass)) } ?: crop
                }
            }, Handler(Looper.getMainLooper()))
        }.onFailure { bitmap.recycle() }
    }

    /** The Activity under a dialog's themed context. */
    fun activityOf(context: android.content.Context): android.app.Activity? =
        generateSequence(context) { (it as? android.content.ContextWrapper)?.baseContext }
            .filterIsInstance<android.app.Activity>().firstOrNull()

    /** A box blur across and then down; three passes look like a Gaussian blur. */
    internal fun blur(bitmap: Bitmap, radius: Int) {
        val width = bitmap.width
        val height = bitmap.height
        val pixels = IntArray(width * height)
        val pass = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        box(pixels, pass, width, height, radius, across = true)
        box(pass, pixels, width, height, radius, across = false)
        bitmap.setPixels(pixels, 0, width, 0, 0, width, height)
    }

    private fun box(source: IntArray, target: IntArray, width: Int, height: Int, radius: Int, across: Boolean) {
        val lines = if (across) height else width
        val length = if (across) width else height
        val span = radius * 2 + 1
        for (line in 0 until lines) {
            val origin = if (across) line * width else line
            val stride = if (across) 1 else width
            var a = 0; var r = 0; var g = 0; var b = 0
            for (offset in -radius..radius) {
                val pixel = source[origin + offset.coerceIn(0, length - 1) * stride]
                a += pixel ushr 24; r += (pixel shr 16) and 255; g += (pixel shr 8) and 255; b += pixel and 255
            }
            for (index in 0 until length) {
                target[origin + index * stride] = ((a / span) shl 24) or ((r / span) shl 16) or ((g / span) shl 8) or (b / span)
                val leaving = source[origin + (index - radius).coerceIn(0, length - 1) * stride]
                val entering = source[origin + (index + radius + 1).coerceIn(0, length - 1) * stride]
                a += (entering ushr 24) - (leaving ushr 24)
                r += ((entering shr 16) and 255) - ((leaving shr 16) and 255)
                g += ((entering shr 8) and 255) - ((leaving shr 8) and 255)
                b += (entering and 255) - (leaving and 255)
            }
        }
    }
}
