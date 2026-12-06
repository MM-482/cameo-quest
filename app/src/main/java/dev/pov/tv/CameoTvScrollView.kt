package dev.pov.tv

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Rect
import android.view.MotionEvent
import android.view.View
import android.view.animation.PathInterpolator
import android.widget.ScrollView
import kotlin.math.abs

/** A remote focus move can change its destination before the last scroll has settled. */
internal class CameoTvScrollView(context: Context) : ScrollView(context) {
    private val focusRect = Rect()
    private val screenLocation = IntArray(2)
    private val easing = PathInterpolator(.19f, .70f, .25f, 1f)
    private var animation: ValueAnimator? = null
    private var destination = 0
    private var preserveViewport = false
    private var remoteRepeating = false
    private var deferredPosterDepth: CameoTvPosterDepth? = null
    val isRemoteRepeating: Boolean get() = remoteRepeating

    fun setRemoteRepeating(active: Boolean) { remoteRepeating = active }

    fun deferPosterDepth(depth: CameoTvPosterDepth) { deferredPosterDepth = depth }

    fun settleRemoteScroll() {
        remoteRepeating = false
        if (animation?.isRunning == true) animateTo(destination, 110L)
        val poster = deferredPosterDepth
        deferredPosterDepth = null
        poster?.restoreDepthAfterScroll()
    }

    fun preserveViewportOnNextLayout() {
        preserveViewport = true
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val previousY = scrollY
        val keepPosition = preserveViewport
        preserveViewport = false
        super.onLayout(changed, left, top, right, bottom)
        // An append can wake ScrollView's pending native focus reveal. The remote
        // animation already owns that reveal, so keep its current frame in place.
        if (keepPosition && scrollY != previousY) scrollTo(scrollX, previousY)
    }

    fun revealWithMotion(view: View, inset: Int, obstruction: Rect?) {
        // On the Quest focus that follows the pointer never moves the page (CameoSpatial.steadyFocus).
        if (CameoSpatial.pointerFocusing) return
        val content = getChildAt(0) ?: return
        view.getDrawingRect(focusRect)
        offsetDescendantRectToMyCoords(view, focusRect)
        var viewportBottom = height - paddingBottom
        if (obstruction != null) {
            getLocationOnScreen(screenLocation)
            val left = screenLocation[0] + focusRect.left - scrollX
            val right = screenLocation[0] + focusRect.right - scrollX
            val obstructionTop = obstruction.top - screenLocation[1]
            if (left < obstruction.right && right > obstruction.left && obstructionTop > paddingTop) {
                viewportBottom = minOf(viewportBottom, obstructionTop - dp(12))
            }
        }
        val safeInset = minOf(inset, ((viewportBottom - paddingTop - focusRect.height()) / 2).coerceAtLeast(0))
        val currentTarget = if (animation?.isRunning == true) destination else scrollY
        val top = currentTarget + paddingTop + safeInset
        val bottom = currentTarget + viewportBottom - safeInset
        val position = when {
            focusRect.top < top -> focusRect.top - paddingTop - safeInset
            focusRect.bottom > bottom -> (focusRect.bottom - viewportBottom + safeInset).coerceAtMost(focusRect.top - paddingTop)
            else -> currentTarget
        }
        val maxScroll = (content.height - height + paddingTop + paddingBottom).coerceAtLeast(0)
        val target = position.coerceIn(0, maxScroll)
        if (target == currentTarget) return
        val duration = if (remoteRepeating) 115L else
            (145L + abs(target - scrollY) * 105L / width.coerceAtLeast(1)).coerceIn(165L, 285L)
        animateTo(target, duration)
    }

    private fun animateTo(target: Int, durationMillis: Long) {
        stopFocusScroll()
        if (target == scrollY) return
        if (!ValueAnimator.areAnimatorsEnabled() || !isAttachedToWindow) {
            scrollTo(0, target)
            return
        }
        destination = target
        animation = ValueAnimator.ofInt(scrollY, target).apply {
            duration = durationMillis
            interpolator = easing
            addUpdateListener { scrollTo(0, it.animatedValue as Int) }
            start()
        }
    }

    fun stopFocusScroll() {
        animation?.cancel()
        animation = null
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) { remoteRepeating = false; stopFocusScroll() }
        return super.dispatchTouchEvent(event)
    }

    override fun onDetachedFromWindow() {
        remoteRepeating = false
        deferredPosterDepth = null
        stopFocusScroll()
        super.onDetachedFromWindow()
    }

    private fun dp(value: Int) = value * resources.displayMetrics.widthPixels / 960
}
