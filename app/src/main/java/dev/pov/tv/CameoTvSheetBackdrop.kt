package dev.pov.tv

import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.TransitionDrawable
import android.view.View
import android.view.Window
import android.widget.FrameLayout
import android.widget.ScrollView

/**
 * tvOS opens a choice (such as which version to play) as a sheet over the page it came from: that page stays
 * behind it, frosted. Start the copy before the new page replaces the old one, then [install] it under the new
 * page; it leaves with that page.
 */
internal class CameoTvSheetBackdrop private constructor(private val view: FrameLayout) {
    fun install(root: FrameLayout, scroller: ScrollView, anchor: View) {
        root.findViewWithTag<View>(TAG)?.let { old -> old.visibility = View.GONE; root.removeView(old) }
        root.addView(view, root.indexOfChild(scroller).coerceAtLeast(0), FrameLayout.LayoutParams(-1, -1))
        anchor.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(attached: View) = Unit
            override fun onViewDetachedFromWindow(detached: View) {
                detached.removeOnAttachStateChangeListener(this)
                view.visibility = View.GONE
                root.post { if (view.parent === root) root.removeView(view) }
            }
        })
    }

    companion object {
        const val TAG = "cameo-tv:sheet-backdrop"

        /** Copies the page on screen now; null where frost is off (High Contrast). */
        fun begin(window: Window?, root: FrameLayout): CameoTvSheetBackdrop? {
            if (CameoTvGlassPreferences.highContrast(root.context)) return null
            val view = FrameLayout(root.context).apply {
                tag = TAG
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                background = ColorDrawable(0)
            }
            CameoTvFrost.capture(window, darken = 0xB8000000.toInt()) { frost ->
                val fade = TransitionDrawable(arrayOf(ColorDrawable(0), frost)).apply { isCrossFadeEnabled = true }
                view.background = fade
                fade.startTransition(if (CameoTvGlassPreferences.motionEnabled(root.context)) 220 else 0)
            }
            return CameoTvSheetBackdrop(view)
        }
    }
}
