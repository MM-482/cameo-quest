package dev.pov.tv

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.os.PowerManager
import android.view.View
import android.view.ViewTreeObserver
import android.widget.ImageView
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/** A single tiny artwork sample per TV shell. Decoder surfaces and the window are never captured. */
internal class CameoTvGlassScene private constructor(root: View, artwork: ImageView) {
    private val rootRef = WeakReference(root)
    private var artwork = WeakReference(artwork)
    private val preferences = CameoTvGlassPreferences(root.context)
    private var sourceDrawable: Drawable? = null
    private var sourceBitmap: Bitmap? = null
    private var sourceContent = 0
    private var sourceWidth = 0
    private var sourceHeight = 0
    private var failedDrawable: Drawable? = null
    private var failedBitmap: Bitmap? = null
    private var failedWidth = 0
    private var failedHeight = 0
    private val failedMatrix = Matrix()
    private var policyAt = -2000L
    private var opticalAllowed = true
    private val power = root.context.getSystemService(PowerManager::class.java)
    private val imageMatrix = Matrix()
    private val sourceLocation = IntArray(2)
    private val rootLocation = IntArray(2)
    private var tree: ViewTreeObserver? = null
    private val listeners = mutableListOf<WeakReference<Drawable>>()
    private var sampleCanvas: Canvas? = null
    var sample: Bitmap? = null
        private set
    val artworkBounds = RectF()
    var tint: Int = Color.GRAY
        private set
    var generation = 0
        private set
    internal var captureCount = 0
        private set
    private val preDraw = ViewTreeObserver.OnPreDrawListener { update(); true }

    fun setArtwork(source: ImageView) {
        if (artwork.get() === source) return
        artwork = WeakReference(source)
        sourceDrawable = null
        sourceBitmap = null
        failedDrawable = null
        rootRef.get()?.invalidate()
    }

    fun observe(drawable: Drawable) {
        if (listeners.any { it.get() === drawable }) return
        listeners.removeAll { it.get() == null }
        listeners += WeakReference(drawable)
    }

    private fun attach() {
        val view = rootRef.get() ?: return
        if (tree?.isAlive == true) return
        tree = view.viewTreeObserver.also { it.addOnPreDrawListener(preDraw) }
    }

    private fun release() {
        tree?.takeIf { it.isAlive }?.removeOnPreDrawListener(preDraw)
        tree = null
        sampleCanvas = null
        sample = null
        sourceDrawable = null
        sourceBitmap = null
        failedDrawable = null
        artworkBounds.setEmpty()
        changed()
        listeners.clear()
    }

    internal fun update() {
        val owner = rootRef.get() ?: return
        val art = artwork.get()
        val now = android.os.SystemClock.uptimeMillis()
        if (now - policyAt >= 1000L) {
            opticalAllowed = !CameoTvGlassPreferences.highContrast(owner.context) && power?.isPowerSaveMode != true
            policyAt = now
        }
        if (!opticalAllowed || preferences.mode == CameoTvGlassMode.HIGH_CONTRAST ||
            art == null || !art.isShown || art.width <= 0 || art.height <= 0 || art.drawable == null) {
            if (sample != null || !artworkBounds.isEmpty) {
                sample = null; sampleCanvas = null; sourceDrawable = null; artworkBounds.setEmpty(); changed()
            }
            return
        }
        art.getLocationOnScreen(sourceLocation)
        owner.getLocationOnScreen(rootLocation)
        val left = (sourceLocation[0] - rootLocation[0]).toFloat()
        val top = (sourceLocation[1] - rootLocation[1]).toFloat()
        val moved = artworkBounds.left != left || artworkBounds.top != top || artworkBounds.width() != art.width.toFloat() || artworkBounds.height() != art.height.toFloat()
        artworkBounds.set(left, top, left + art.width, top + art.height)
        val picture = art.drawable ?: return
        val bitmapSource = (picture as? BitmapDrawable)?.bitmap
        val content = bitmapSource?.generationId ?: (picture as? ColorDrawable)?.color ?: 0
        val recapture = sample == null || picture !== sourceDrawable || bitmapSource !== sourceBitmap || content != sourceContent ||
            sourceWidth != art.width || sourceHeight != art.height || imageMatrix != art.imageMatrix
        if (recapture && picture === failedDrawable && bitmapSource === failedBitmap && art.width == failedWidth && art.height == failedHeight && art.imageMatrix == failedMatrix) {
            if (moved) changed()
            return
        }
        if (recapture) {
            try {
                val width = if (preferences.mode == CameoTvGlassMode.CLEAR) 192 else 96
                val height = width * 9 / 16
                if (sample?.width != width || sample?.height != height) {
                    sample = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                    sampleCanvas = Canvas(requireNotNull(sample))
                }
                val canvas = requireNotNull(sampleCanvas)
                canvas.drawColor(Color.TRANSPARENT, android.graphics.PorterDuff.Mode.CLEAR)
                val checkpoint = canvas.save()
                canvas.scale(width / art.width.toFloat(), height / art.height.toFloat())
                canvas.translate(art.paddingLeft.toFloat(), art.paddingTop.toFloat())
                canvas.concat(art.imageMatrix)
                // Artwork in graphics memory cannot be drawn on a software canvas; its small copy stands in for it.
                val stand = bitmapSource?.takeIf { it.config == Bitmap.Config.HARDWARE }?.let(::sampleOf)
                if (stand != null) canvas.drawBitmap(stand, null, RectF(picture.bounds), samplePaint) else picture.draw(canvas)
                canvas.restoreToCount(checkpoint)
                sourceDrawable = picture; sourceWidth = art.width; sourceHeight = art.height; imageMatrix.set(art.imageMatrix)
                sourceBitmap = bitmapSource; sourceContent = content
                val bitmap = requireNotNull(sample)
                var red = 0L; var green = 0L; var blue = 0L; var count = 0
                for (y in 3 until height step 9) for (x in 3 until width step 12) {
                    val color = bitmap.getPixel(x, y)
                    if (Color.alpha(color) < 64) continue
                    red += Color.red(color); green += Color.green(color); blue += Color.blue(color); count++
                }
                tint = if (count > 0) Color.rgb((red / count).toInt(), (green / count).toInt(), (blue / count).toInt()) else Color.GRAY
                captureCount++
                failedDrawable = null
                failedBitmap = null
            } catch (_: Exception) {
                // Unsupported/hardware-only drawables keep the deliberate tinted fallback.
                sample = null; sampleCanvas = null; sourceDrawable = picture
                failedDrawable = picture; failedBitmap = bitmapSource; failedWidth = art.width; failedHeight = art.height; failedMatrix.set(art.imageMatrix)
            }
        }
        if (recapture || moved) changed()
    }

    private fun changed() {
        generation++
        val iterator = listeners.iterator()
        while (iterator.hasNext()) iterator.next().get()?.invalidateSelf() ?: iterator.remove()
    }

    fun originInRoot(view: View, result: IntArray) {
        view.getLocationOnScreen(result)
        result[0] -= rootLocation[0]
        result[1] -= rootLocation[1]
    }

    companion object {
        private val samplePaint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
        /** Small software copies of artwork that lives in graphics memory, keyed by that artwork. */
        private val samples = WeakHashMap<Bitmap, Bitmap>()

        /** Called on the image worker before [software] is released, for artwork the glass may sample. */
        fun rememberSample(hardware: Bitmap, software: Bitmap) {
            val width = minOf(320, software.width).coerceAtLeast(1)
            val height = (software.height * width / software.width.toFloat()).toInt().coerceAtLeast(1)
            // createScaledBitmap hands back the source itself at the same size, and the caller releases the source.
            val small = Bitmap.createScaledBitmap(software, width, height, true)
                .let { if (it === software) software.copy(Bitmap.Config.ARGB_8888, false) else it } ?: return
            synchronized(samples) { samples[hardware] = small }
        }

        fun sampleOf(hardware: Bitmap): Bitmap? = synchronized(samples) { samples[hardware] }

        private val roots = WeakHashMap<View, WeakReference<CameoTvGlassScene>>()
        private val owners = WeakHashMap<Context, WeakReference<CameoTvGlassScene>>()
        private fun owner(context: Context): Context {
            var result = context
            while (result is ContextWrapper && result !is android.app.Activity && result.baseContext !== result) result = result.baseContext
            return result
        }
        fun install(root: View, artwork: ImageView): CameoTvGlassScene = CameoTvGlassScene(root, artwork).also { scene ->
            roots[root] = WeakReference(scene); owners[owner(root.context)] = WeakReference(scene)
            root.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(view: View) { scene.attach() }
                override fun onViewDetachedFromWindow(view: View) { scene.release() }
            })
            if (root.isAttachedToWindow) scene.attach()
        }
        fun find(view: View): CameoTvGlassScene? {
            var parent: View? = view
            while (parent != null) {
                roots[parent]?.get()?.let { return it }
                parent = parent.parent as? View
            }
            return owners[owner(view.context)]?.get()
        }
    }
}
