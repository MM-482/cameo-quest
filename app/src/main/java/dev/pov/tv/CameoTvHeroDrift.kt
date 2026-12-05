package dev.pov.tv

import android.animation.ValueAnimator
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.PathInterpolator
import android.widget.ImageView

/**
 * The Home hero's slow Ken Burns drift: a gentle zoom with a small sideways travel, back and forth, only while
 * the hero's buttons have focus (so browsing the rows never pays for it). The picture that fades in over the
 * artwork moves with it. Reduced motion keeps it still.
 */
internal class CameoTvHeroDrift(private val art: ImageView) {
    private var drifting: ValueAnimator? = null
    private var settling: ValueAnimator? = null
    private var progress = 0f

    init {
        art.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) = Unit
            override fun onViewDetachedFromWindow(view: View) {
                drifting?.cancel(); drifting = null
                settling?.cancel(); settling = null
                place(0f)
            }
        })
    }

    fun start() {
        if (drifting != null || !CameoTvGlassPreferences.motionEnabled(art.context) || !art.isAttachedToWindow) return
        settling?.cancel(); settling = null
        val from = progress
        drifting = ValueAnimator.ofFloat(from, 1f).apply {
            duration = (DRIFT_MS * (1f - from)).toLong().coerceAtLeast(1_000L)
            interpolator = AccelerateDecelerateInterpolator()
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            startDelay = 600L
            addUpdateListener { place(it.animatedValue as Float) }
            start()
        }
    }

    fun stop() {
        val active = drifting ?: return
        active.cancel()
        drifting = null
        if (progress == 0f) return
        settling = ValueAnimator.ofFloat(progress, 0f).apply {
            duration = 520L
            interpolator = PathInterpolator(.3f, 0f, .2f, 1f)
            addUpdateListener { place(it.animatedValue as Float) }
            start()
        }
    }

    private fun place(value: Float) {
        progress = value
        val zoom = 1f + ZOOM * value
        val travel = -art.width * TRAVEL * value
        val incoming = (art.parent as? ViewGroup)?.findViewWithTag<View>("cameo-tv:hero-incoming")
        for (view in listOfNotNull(art, incoming)) {
            view.scaleX = zoom
            view.scaleY = zoom
            view.translationX = travel
        }
    }

    private companion object {
        const val DRIFT_MS = 15_000L
        const val ZOOM = .06f
        const val TRAVEL = .018f
    }
}
