package dev.pov.tv

import android.animation.ValueAnimator
import android.app.Activity
import android.app.Dialog
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.animation.DecelerateInterpolator
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import kotlin.math.roundToInt

/** Keeps a single modal window above the video while the user moves between playback options. */
internal class FullscreenPlayerOptionDialog(val activity: Activity) : Dialog(activity) {
    init { CameoSpatial.pointerFocus(this) }
    private val television = CameoDevice.isTelevision(activity)
    private val standardTravel = ((if (television) 16 else 8) * activity.resources.displayMetrics.density).roundToInt()
    private val popoverTravel = (6 * activity.resources.displayMetrics.density).roundToInt()
    private var popover = false
    val travel: Int get() = if (popover) popoverTravel else standardTravel
    private val host = FrameLayout(activity).apply {
        clipToPadding = false
        setPadding(0, 0, 0, travel)
    }
    private val revealEasing = if (television) PathInterpolator(.16f, 1f, .3f, 1f) else DecelerateInterpolator()
    private val hideEasing = if (television) PathInterpolator(.44f, 0f, .85f, .64f) else revealEasing
    private var panel: View? = null
    private var destination = 0
    private var choosing = false
    private var closing = false
    val blocksRefresh get() = choosing || closing

    init {
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        setContentView(host)
    }

    private fun motionEnabled() = if (television) CameoTvGlassPreferences.motionEnabled(activity) else ValueAnimator.areAnimatorsEnabled()

    fun present(content: View, continuing: Boolean, compactTvPopover: Boolean = false) {
        panel?.animate()?.cancel()
        popover = compactTvPopover && television
        host.setPadding(0, 0, 0, travel)
        closing = false
        if (!continuing) destination++
        val animate = !continuing && motionEnabled()
        if (animate) {
            content.alpha = if (isShowing) .78f else .64f
            content.translationY = travel.toFloat()
            if (television && !popover) {
                content.scaleX = .985f
                content.scaleY = .985f
            }
        } else {
            content.alpha = 1f; content.translationY = 0f; content.scaleX = 1f; content.scaleY = 1f
        }
        panel = content
        host.removeAllViews()
        host.addView(content, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        if (animate) content.post {
            if (panel === content && isShowing && !closing) {
                content.animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f)
                    .setDuration(if (popover) 150L else if (television) 235L else 185L).setInterpolator(revealEasing).start()
            }
        }
    }

    fun select(action: () -> Unit) {
        if (blocksRefresh || !isShowing) return
        val startingDestination = destination
        choosing = true
        try {
            action()
        } finally {
            choosing = false
        }
        if (isShowing && destination == startingDestination) close()
    }

    fun close() = leave { dismiss() }

    override fun cancel() = leave { super.cancel() }

    override fun dismiss() {
        panel?.animate()?.cancel()
        super.dismiss()
    }

    private fun leave(end: () -> Unit) {
        if (closing) return
        val content = panel
        if (content == null || !content.isAttachedToWindow || !isShowing || !motionEnabled()) {
            end()
            return
        }
        closing = true
        content.animate().cancel()
        val dismissedScale = if (television && !popover) .985f else 1f
        content.animate().alpha(0f).translationY(travel.toFloat()).scaleX(dismissedScale).scaleY(dismissedScale)
            .setDuration(if (popover) 110L else if (television) 170L else 135L).setInterpolator(hideEasing).withEndAction(end).start()
    }
}
