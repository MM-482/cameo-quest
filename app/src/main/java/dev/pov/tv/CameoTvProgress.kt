package dev.pov.tv

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.ProgressBar
import java.util.WeakHashMap
import kotlin.math.min
import kotlin.math.roundToInt

private val progressAttachments = WeakHashMap<ProgressBar, View.OnAttachStateChangeListener>()

/** Original Cameo loading arc, retaining ProgressBar's native visibility/lifecycle contract. */
internal fun ProgressBar.useCameoTvProgress(accent: Int) {
    progressAttachments.remove(this)?.let { removeOnAttachStateChangeListener(it) }
    (indeterminateDrawable as? Animatable)?.stop()
    val arc = CameoTvLoadingArc(accent, (28 * resources.displayMetrics.widthPixels / 960f).roundToInt())
    indeterminateTintList = null
    indeterminateDrawable = arc
    isIndeterminate = true
    background = null
    isFocusable = false
    isFocusableInTouchMode = false
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    val listener = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) { if (view.isShown) arc.start() }
        override fun onViewDetachedFromWindow(view: View) { arc.stop() }
    }
    progressAttachments[this] = listener
    addOnAttachStateChangeListener(listener)
    if (isAttachedToWindow && isShown) arc.start()
}

private class CameoTvLoadingArc(private val accent: Int, private val size: Int) : Drawable(), Animatable {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val ring = RectF()
    private var animator: ValueAnimator? = null
    private var requested = false
    private var phase = 0f
    private var opacity = 255

    override fun onBoundsChange(bounds: Rect) {
        val diameter = min(bounds.width(), bounds.height()).toFloat()
        paint.strokeWidth = (diameter * .075f).coerceAtLeast(1f)
        val radius = (diameter - paint.strokeWidth * 2f).coerceAtLeast(0f) / 2f
        ring.set(bounds.exactCenterX() - radius, bounds.exactCenterY() - radius,
            bounds.exactCenterX() + radius, bounds.exactCenterY() + radius)
    }

    override fun draw(canvas: Canvas) {
        paint.color = 0xFFF5F5F7.toInt()
        paint.alpha = opacity * 28 / 255
        canvas.drawOval(ring, paint)
        paint.color = accent
        paint.alpha = opacity
        // A fixed arc remains a clear loading symbol with system animations disabled.
        canvas.drawArc(ring, phase * 360f - 90f, 232f, false, paint)
    }

    override fun start() {
        requested = true
        val host = callback as? View
        if (animator?.isRunning == true || !isVisible || host?.isAttachedToWindow != true || !ValueAnimator.areAnimatorsEnabled()) return
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1100L
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                if (!ValueAnimator.areAnimatorsEnabled()) {
                    stopAnimator()
                    phase = 0f
                } else phase = it.animatedValue as Float
                invalidateSelf()
            }
            start()
        }
    }

    override fun stop() {
        requested = false
        stopAnimator()
    }

    private fun stopAnimator() {
        animator?.cancel()
        animator = null
    }

    override fun isRunning() = animator?.isRunning == true

    override fun setVisible(visible: Boolean, restart: Boolean): Boolean {
        val changed = super.setVisible(visible, restart)
        if (!visible) stopAnimator()
        else if (requested) { if (restart) { stopAnimator(); phase = 0f }; start() }
        return changed
    }

    override fun getIntrinsicWidth() = size
    override fun getIntrinsicHeight() = size
    override fun setAlpha(alpha: Int) { opacity = alpha.coerceIn(0, 255); invalidateSelf() }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter; invalidateSelf() }
    @Deprecated("Drawable opacity") override fun getOpacity() = PixelFormat.TRANSLUCENT
}
