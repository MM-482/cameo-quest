package dev.pov.tv

import android.app.Activity
import android.graphics.drawable.Drawable
import android.view.Gravity
import android.view.View
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout

/**
 * tvOS's profile switch: the page frosts over, the next person's picture grows in the middle above
 * "Switching to Name", the new Home is built behind it, and the moment fades away.
 */
internal object CameoTvProfileSwitch {
    const val TAG = "cameo-tv:profile-switch"

    fun show(activity: Activity, theme: ThemeSpec, picture: Drawable, name: String, switch: () -> Unit) {
        val decor = activity.window?.decorView as? FrameLayout
        if (decor == null || !decor.isAttachedToWindow) { switch(); return }
        decor.findViewWithTag<View>(TAG)?.let(decor::removeView)
        val ui = ConceptUi(activity, theme)
        val overlay = FrameLayout(activity).apply {
            tag = TAG
            isClickable = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            contentDescription = "Switching to $name"
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        CameoTvFrost.behind(overlay, activity.window, resting = 0xEB0E0E10.toInt(), darken = 0xB8000000.toInt())
        val column = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            clipChildren = false
        }
        val portrait = View(activity).apply {
            background = picture
            outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
            clipToOutline = true
            elevation = ui.px(16).toFloat()
        }
        column.addView(portrait, LinearLayout.LayoutParams(ui.px(150), ui.px(150)))
        val words = ui.text("Switching to $name", 24, 0xFFFFFFFF.toInt(), true).apply {
            gravity = Gravity.CENTER
            maxLines = 1
        }
        column.addView(words, LinearLayout.LayoutParams(-2, -2).apply { topMargin = ui.px(24) })
        overlay.addView(column, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        decor.addView(overlay, FrameLayout.LayoutParams(-1, -1))
        // The remote waits for the new Home: nothing below acts for the old profile meanwhile.
        overlay.isFocusable = true
        overlay.isFocusableInTouchMode = true
        overlay.setOnKeyListener { _, _, _ -> true }
        overlay.requestFocus()
        val motion = CameoTvGlassPreferences.motionEnabled(activity)
        val ease = PathInterpolator(.2f, .9f, .25f, 1f)
        if (motion) {
            portrait.scaleX = .62f; portrait.scaleY = .62f; portrait.alpha = 0f
            portrait.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(460L).setInterpolator(ease).start()
            words.alpha = 0f
            words.animate().alpha(1f).setStartDelay(140L).setDuration(260L).start()
        }
        // The picture grows first; the new Home is then built behind the moment, which leaves once it has drawn.
        overlay.postDelayed({
            switch()
            overlay.postDelayed({
                fun remove() { if (overlay.parent === decor) decor.removeView(overlay) }
                if (motion) overlay.animate().alpha(0f).setDuration(280L).withEndAction(::remove).start() else remove()
            }, 520L)
        }, if (motion) 420L else 150L)
    }
}
