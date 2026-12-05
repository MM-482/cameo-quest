package dev.pov.tv

import android.animation.ValueAnimator
import android.content.Context
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.PathInterpolator
import android.widget.ImageView

internal object CameoMotion {
    private fun motionEnabled(view: View) = if (CameoDevice.isTelevision(view.context))
        CameoTvGlassPreferences.motionEnabled(view.context) else ValueAnimator.areAnimatorsEnabled()
    fun mark(context: Context) = ImageView(context).apply {
        tag = "cameo:mark"
        setImageResource(R.drawable.cameo_arc)
        scaleType = ImageView.ScaleType.FIT_CENTER
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /**
     * A container fading as a whole is drawn into an offscreen image the size of the whole container,
     * on every frame of the fade (a full catalog page is several screens tall). Fading each drawing on its
     * own costs nothing extra; overlapping pieces blend into each other only for the few frames of the fade.
     */
    private fun fadeWithoutLayer(view: View) {
        if (view.hasOverlappingRendering()) view.forceHasOverlappingRendering(false)
    }

    fun navigate(body: View, direction: Int = 0) {
        body.animate().cancel()
        fadeWithoutLayer(body)
        body.translationX = 0f
        body.translationY = 0f
        if (!motionEnabled(body)) {
            body.alpha = 1f
            return
        }
        body.alpha = if (direction == 0) .82f else .89f
        body.translationY = direction * 5f * body.resources.displayMetrics.density
        body.animate().alpha(1f).translationY(0f)
            .setDuration(if (direction == 0) 165 else 210)
            .setInterpolator(DecelerateInterpolator()).start()
    }

    fun navigateTv(body: View, direction: Int) {
        body.animate().cancel()
        fadeWithoutLayer(body)
        body.translationX = 0f
        body.translationY = 0f
        if (!motionEnabled(body)) {
            body.alpha = 1f
            return
        }
        body.alpha = .66f
        body.translationX = direction * body.resources.displayMetrics.widthPixels * .009f
        body.animate().alpha(1f).translationX(0f).setDuration(235L)
            .setInterpolator(PathInterpolator(.18f, .72f, .22f, 1f)).start()
    }

    /** tvOS Settings: the next list slides in from the side it was chosen on, while the icon stays put. */
    fun slideTvList(body: View, direction: Int) {
        body.animate().cancel()
        fadeWithoutLayer(body)
        body.translationY = 0f
        if (!motionEnabled(body)) {
            body.translationX = 0f
            body.alpha = 1f
            return
        }
        body.alpha = 0f
        body.translationX = direction * body.resources.displayMetrics.widthPixels * .045f
        body.animate().alpha(1f).translationX(0f).setDuration(300L)
            .setInterpolator(PathInterpolator(.2f, .8f, .2f, 1f)).start()
    }

    fun switchCategory(body: View, direction: Int) {
        body.animate().cancel()
        fadeWithoutLayer(body)
        body.translationY = 0f
        if (!motionEnabled(body)) {
            body.translationX = 0f
            body.alpha = 1f
            return
        }
        body.alpha = .76f
        body.translationX = direction * 20f * body.resources.displayMetrics.density
        body.animate().alpha(1f).translationX(0f).setDuration(190L)
            .setInterpolator(DecelerateInterpolator()).start()
    }

    fun revealPane(view: View) {
        view.animate().cancel()
        fadeWithoutLayer(view)
        if (motionEnabled(view) && view.isAttachedToWindow) {
            view.alpha = .85f
            view.animate().alpha(1f).setDuration(150).setInterpolator(DecelerateInterpolator()).start()
        } else view.alpha = 1f
    }

    fun focus(view: View, focused: Boolean) {
        val scale = if (focused) 1.018f else 1f
        view.animate().cancel()
        if (motionEnabled(view) && view.isLaidOut) {
            view.animate().scaleX(scale).scaleY(scale).setDuration(130).setInterpolator(DecelerateInterpolator()).start()
        } else {
            view.scaleX = 1f
            view.scaleY = 1f
        }
    }
}
