package dev.pov.tv

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.animation.PathInterpolator
import java.util.WeakHashMap

/** One edge-only lens follows a compact group. Its clear centre never paints over labels. */
internal object CameoTvFocusLens {
    private val installed = WeakHashMap<ViewGroup, Boolean>()
    fun install(group: ViewGroup, theme: ThemeSpec, accepts: (View) -> Boolean) {
        if (installed.put(group, true) != null) return
        val lens = Lens(group, theme)
        var tree: ViewTreeObserver? = null
        fun inside(view: View): Boolean {
            var parent = view.parent
            while (parent is View) { if (parent === group) return true; parent = parent.parent }
            return false
        }
        val focus = ViewTreeObserver.OnGlobalFocusChangeListener { _, next ->
            if (next != null && inside(next) && accepts(next)) {
                val rect = Rect(0, 0, next.width, next.height)
                group.offsetDescendantRectToMyCoords(next, rect)
                lens.move(RectF(rect))
            } else lens.hide()
        }
        fun attach() {
            if (tree != null) return
            group.overlay.add(lens)
            tree = group.viewTreeObserver.also { it.addOnGlobalFocusChangeListener(focus) }
            group.findFocus()?.let { focus.onGlobalFocusChanged(null, it) }
        }
        group.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) { attach() }
            override fun onViewDetachedFromWindow(view: View) {
                tree?.takeIf { it.isAlive }?.removeOnGlobalFocusChangeListener(focus)
                tree = null; lens.stop(); group.overlay.remove(lens)
            }
        })
        group.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> group.findFocus()?.let { focus.onGlobalFocusChanged(null, it) } }
        if (group.isAttachedToWindow) attach()
    }

    private class Lens(private val group: ViewGroup, theme: ThemeSpec) : Drawable(), Drawable.Callback {
        private val scale = group.resources.displayMetrics.widthPixels / 960f
        private val material = CameoTvGlassMaterial(group.context, 0xFFF5F5F7.toInt(), 14 * scale, scale,
            light = true, edgeOnly = true, target = group).also { it.callback = this }
        private val frame = RectF()
        private val destination = RectF()
        private val damage = RectF()
        private val easing = PathInterpolator(.19f, .70f, .25f, 1f)
        private var animator: ValueAnimator? = null
        private var opacity = 0f
        fun move(rect: RectF) {
            if (rect.isEmpty) return
            if (destination == rect && opacity == 1f && animator?.isRunning != true) return
            if (frame.isEmpty || opacity == 0f) frame.set(rect)
            transition(rect, 1f)
        }
        fun hide() { if (opacity > 0f) transition(RectF(frame), 0f) }
        private fun transition(rect: RectF, alpha: Float) {
            animator?.cancel(); destination.set(rect)
            damage.set(frame); damage.union(rect); damage.inset(-scale * 3f, -scale * 3f)
            setBounds(kotlin.math.floor(damage.left).toInt(), kotlin.math.floor(damage.top).toInt(),
                kotlin.math.ceil(damage.right).toInt(), kotlin.math.ceil(damage.bottom).toInt())
            if (!CameoTvGlassPreferences.motionEnabled(group.context) || !group.isAttachedToWindow) {
                frame.set(rect); opacity = alpha; invalidateSelf(); return
            }
            val start = RectF(frame)
            val startAlpha = opacity
            animator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = if (alpha == 0f) 95L else 165L
                interpolator = easing
                addUpdateListener { value ->
                    val part = value.animatedValue as Float
                    frame.set(start.left + (rect.left - start.left) * part, start.top + (rect.top - start.top) * part,
                        start.right + (rect.right - start.right) * part, start.bottom + (rect.bottom - start.bottom) * part)
                    opacity = startAlpha + (alpha - startAlpha) * part
                    invalidateSelf()
                }
                start()
            }
        }
        fun stop() { animator?.cancel(); animator = null; opacity = 0f }
        override fun draw(canvas: Canvas) {
            if (opacity <= 0f || frame.isEmpty) return
            material.setFrame(frame); material.alpha = (255 * opacity).toInt(); material.draw(canvas)
        }
        override fun invalidateDrawable(who: Drawable) = invalidateSelf()
        override fun scheduleDrawable(who: Drawable, what: Runnable, `when`: Long) = scheduleSelf(what, `when`)
        override fun unscheduleDrawable(who: Drawable, what: Runnable) = unscheduleSelf(what)
        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(colorFilter: ColorFilter?) = Unit
        @Deprecated("Drawable opacity") override fun getOpacity() = PixelFormat.TRANSLUCENT
    }
}
