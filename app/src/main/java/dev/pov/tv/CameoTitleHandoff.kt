package dev.pov.tv

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.view.View
import android.view.ViewTreeObserver
import android.view.animation.DecelerateInterpolator
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView

/** An artwork-only overlay. Navigation, focus and pointer input continue underneath. */
internal class CameoTitleHandoff private constructor(
    private val root: FrameLayout,
    private val safeBounds: Rect,
    private val topInset: Int,
    private val artworkPlane: View,
    private var poster: PosterLayer?,
) {
    private var motion: ValueAnimator? = null
    private var coveredPoster: Pair<ImageView, Float>? = null
    private var preDraw: Pair<ViewTreeObserver, ViewTreeObserver.OnPreDrawListener>? = null
    private var started = false
    private var presented = false
    private var destinationReady = false
    private var returnLayoutDeadline = 0L
    private var planeLeft = 0
    private var planeTop = 0
    private val expiry = Runnable { cancel() }
    private val layout = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
        if (!viewportMatches()) cancel()
    }
    private val attachment = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) = Unit
        override fun onViewDetachedFromWindow(view: View) { cancel() }
    }

    fun startReturning(destination: () -> ImageView?) = awaitDestination(true, destination)

    fun startTowards(destination: () -> ImageView?) = awaitDestination(false, destination)

    private fun awaitDestination(returning: Boolean, destination: () -> ImageView?) {
        if (!attach()) return
        if (returning && artworkPlane !== root) poster?.alpha = 190
        if (!returning) coverPoster(destination()?.takeIf { it.isShown })
        observePreDraw {
            val layer = poster
            if (layer == null || !viewportMatches() || !motionEnabled(root)) {
                cancel()
                return@observePreDraw
            }
            val view = destination()?.takeIf { it.isShown }
            // The browser's final crop depends on its restored focus and scroll.
            if (returning) coverPoster(view)
            if (destinationReady) {
                val target = view?.let { cropInRoot(root, it, safeBounds, cornerRadius(it)) }
                // A recycled poster can attach immediately after the browser restores
                // its scroll position. Let it receive a layout before giving up on the reverse motion.
                if (returning && target == null && SystemClock.uptimeMillis() < returnLayoutDeadline) {
                    root.postInvalidateOnAnimation()
                    return@observePreDraw
                }
                clearPreDraw()
                presented = true
                root.removeCallbacks(expiry)
                if (target != null && target != layer.target) {
                    if (!returning) coverPoster(view)
                    moveTo(target, 235L, dissolve = !returning)
                } else fade(layer)
            }
        }
        root.invalidate()
    }

    fun presentDestination(): Boolean {
        if (!started || presented || poster == null) return false
        if (!destinationReady) returnLayoutDeadline = SystemClock.uptimeMillis() + 140L
        destinationReady = true
        root.invalidate()
        return true
    }

    private fun attach(): Boolean {
        val layer = poster ?: return false
        if (started) return false
        planeLeft = artworkPlaneLeft()
        planeTop = artworkPlaneTop()
        if (!artworkPlane.isAttachedToWindow || !motionEnabled(root) || !viewportMatches()) {
            cancel()
            return false
        }
        started = true
        layer.alignToPlane(safeBounds, planeLeft, planeTop)
        artworkPlane.overlay.add(layer)
        root.addOnAttachStateChangeListener(attachment)
        root.addOnLayoutChangeListener(layout)
        root.postDelayed(expiry, 400L)
        return true
    }

    private fun artworkPlaneLeft() = if (artworkPlane === root) 0 else artworkPlane.left - root.scrollX
    private fun artworkPlaneTop() = if (artworkPlane === root) 0 else artworkPlane.top - root.scrollY

    private fun viewportMatches(): Boolean =
        safeBounds.left == root.paddingLeft && safeBounds.top == maxOf(root.paddingTop, topInset) &&
            safeBounds.right == root.width - root.paddingRight && safeBounds.bottom == root.height - root.paddingBottom &&
            planeLeft == artworkPlaneLeft() && planeTop == artworkPlaneTop()

    private fun observePreDraw(callback: () -> Unit) {
        val observer = root.viewTreeObserver
        val listener = ViewTreeObserver.OnPreDrawListener {
            callback()
            true
        }
        preDraw = observer to listener
        observer.addOnPreDrawListener(listener)
    }

    fun cancel() {
        val layer = poster ?: return
        poster = null
        uncoverPoster()
        clearPreDraw()
        stopMotion()
        root.removeCallbacks(expiry)
        if (started) {
            root.removeOnAttachStateChangeListener(attachment)
            root.removeOnLayoutChangeListener(layout)
            artworkPlane.overlay.remove(layer)
        }
    }

    private fun moveTo(target: Crop, durationMs: Long, dissolve: Boolean = false) {
        val layer = poster ?: return
        val from = layer.snapshot()
        val startAlpha = layer.alpha
        val blendStart = if (artworkPlane === root) .20f else .42f
        layer.target = target
        animate(durationMs, {
            layer.interpolate(from, target, it)
            if (dissolve) {
                val blend = ((it - blendStart) / (1f - blendStart)).coerceIn(0f, 1f)
                layer.alpha = ((1f - blend) * 255f).toInt()
                coveredPoster?.let { (view, alpha) -> view.alpha = blend * alpha }
            } else if (startAlpha != 255) {
                layer.alpha = (startAlpha + (255 - startAlpha) * it).toInt()
            }
        }) {
            if (dissolve) cancel()
            else fade(layer)
        }
    }

    private fun fade(layer: PosterLayer) {
        uncoverPoster()
        val alpha = layer.alpha
        animate(115L, { layer.alpha = ((1f - it) * alpha).toInt() }, ::cancel)
    }

    private fun coverPoster(view: ImageView?) {
        if (coveredPoster?.first === view) return
        uncoverPoster()
        if (view != null) {
            coveredPoster = view to view.alpha
            view.alpha = 0f
        }
    }

    private fun uncoverPoster() {
        coveredPoster?.let { (view, alpha) -> view.alpha = alpha }
        coveredPoster = null
    }

    private fun animate(durationMs: Long, update: (Float) -> Unit, finish: () -> Unit) {
        stopMotion()
        val animation = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = durationMs
            interpolator = if (topInset > 0) PathInterpolator(.18f, .72f, .22f, 1f) else DecelerateInterpolator()
            addUpdateListener {
                if (!motionEnabled(root) || !viewportMatches()) this@CameoTitleHandoff.cancel()
                else update(it.animatedValue as Float)
            }
        }
        animation.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(ended: Animator) {
                if (motion !== ended) return
                motion = null
                finish()
            }
        })
        motion = animation
        animation.start()
    }

    private fun stopMotion() {
        val previous = motion
        motion = null
        previous?.cancel()
    }

    private fun clearPreDraw() {
        preDraw?.let { (observer, listener) -> if (observer.isAlive) observer.removeOnPreDrawListener(listener) }
        preDraw = null
    }

    private data class Crop(val box: RectF, val clip: RectF, val radius: Float)

    private class PosterLayer(private val bitmap: Bitmap, source: Crop) : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val path = Path()
        private val box = RectF(source.box)
        private val clip = RectF(source.clip)
        private val image = RectF()
        private var radius = source.radius
        private var planeLeft = 0
        private var planeTop = 0
        var target = source

        fun snapshot() = Crop(RectF(box), RectF(clip), radius)

        // The crop travels in shell coordinates. Drawable bounds are local to its host.
        fun alignToPlane(safe: Rect, left: Int, top: Int) {
            planeLeft = left
            planeTop = top
            setBounds(safe.left - left, safe.top - top, safe.right - left, safe.bottom - top)
        }

        fun interpolate(from: Crop, to: Crop, t: Float) {
            fun lerp(a: Float, b: Float) = a + (b - a) * t
            fun set(rect: RectF, a: RectF, b: RectF) {
                rect.set(lerp(a.left, b.left), lerp(a.top, b.top), lerp(a.right, b.right), lerp(a.bottom, b.bottom))
            }
            set(box, from.box, to.box)
            set(clip, from.clip, to.clip)
            radius = lerp(from.radius, to.radius)
            invalidateSelf()
        }

        override fun draw(canvas: Canvas) {
            if (bitmap.isRecycled || box.isEmpty || clip.isEmpty) return
            if (bitmap.config == Bitmap.Config.HARDWARE && !canvas.isHardwareAccelerated) return
            val ratio = maxOf(box.width() / bitmap.width, box.height() / bitmap.height)
            val halfWidth = bitmap.width * ratio / 2f
            val halfHeight = bitmap.height * ratio / 2f
            image.set(box.centerX() - halfWidth, box.centerY() - halfHeight, box.centerX() + halfWidth, box.centerY() + halfHeight)
            val draw = canvas.save()
            canvas.clipRect(bounds)
            canvas.translate(-planeLeft.toFloat(), -planeTop.toFloat())
            canvas.clipRect(clip)
            if (radius > 0f) {
                path.rewind()
                path.addRoundRect(box, radius, radius, Path.Direction.CW)
                canvas.clipPath(path)
            }
            canvas.drawBitmap(bitmap, null, image, paint)
            canvas.restoreToCount(draw)
        }

        override fun setAlpha(alpha: Int) { paint.alpha = alpha; invalidateSelf() }
        override fun getAlpha() = paint.alpha
        override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter; invalidateSelf() }
        @Suppress("DEPRECATION") override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    companion object {
        private fun motionEnabled(root: View) = if (CameoDevice.isTelevision(root.context))
            CameoTvGlassPreferences.motionEnabled(root.context) else ValueAnimator.areAnimatorsEnabled()
        fun capture(root: FrameLayout, source: ImageView, topInset: Int = 0, artworkPlane: View = root): CameoTitleHandoff? {
            if (!motionEnabled(root) || !root.isAttachedToWindow ||
                source.scaleType != ImageView.ScaleType.CENTER_CROP) return null
            if (artworkPlane !== root && (artworkPlane.parent !== root || !artworkPlane.isLaidOut)) return null
            val image = (source.drawable as? BitmapDrawable)?.bitmap?.takeUnless { it.isRecycled } ?: return null
            val safe = safeArea(root, topInset)
            val crop = cropInRoot(root, source, safe, cornerRadius(source)) ?: return null
            return CameoTitleHandoff(root, safe, topInset, artworkPlane, PosterLayer(image, crop))
        }

        private fun cornerRadius(view: View): Float {
            if (view.clipToOutline) return (view.background as? GradientDrawable)?.cornerRadius ?: 0f
            // A search result clips its poster inside a same-sized thumbnail with a fallback icon.
            val frame = view.parent as? FrameLayout ?: return 0f
            return if (frame.clipToOutline && view.left == 0 && view.top == 0 &&
                frame.width == view.width && frame.height == view.height) {
                (frame.background as? GradientDrawable)?.cornerRadius ?: 0f
            } else 0f
        }

        private fun safeArea(root: FrameLayout, topInset: Int) =
            Rect(root.paddingLeft, maxOf(root.paddingTop, topInset), root.width - root.paddingRight, root.height - root.paddingBottom)

        private fun cropInRoot(root: FrameLayout, view: View, safeArea: Rect, radius: Float): Crop? {
            if (!view.isShown || !view.isLaidOut || view.width <= 0 || view.height <= 0) return null
            val box = RectF(0f, 0f, view.width.toFloat(), view.height.toFloat())
            var child = view
            while (child !== root) {
                val parent = child.parent as? View ?: return null
                child.matrix.mapRect(box)
                box.offset((child.left - parent.scrollX).toFloat(), (child.top - parent.scrollY).toFloat())
                child = parent
            }
            val origin = Point()
            if (!root.getGlobalVisibleRect(Rect(), origin)) return null
            val clip = Rect()
            if (!view.getGlobalVisibleRect(clip)) return null
            clip.offset(-origin.x, -origin.y)
            if (!clip.intersect(safeArea)) return null
            return Crop(box, RectF(clip), radius * box.width() / view.width)
        }
    }
}
