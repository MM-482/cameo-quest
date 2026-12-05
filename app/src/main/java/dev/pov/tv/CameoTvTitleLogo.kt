package dev.pov.tv

import android.content.Context
import android.graphics.Matrix
import android.graphics.drawable.Drawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView

/** An artwork view that wants to hear when its picture could not be fetched. */
internal interface CameoArtworkTarget {
    fun artworkFailed(address: String)
}

/**
 * tvOS shows a title's logo artwork instead of its name. This fixed box shows the logo, sitting on the box's
 * bottom-left edge, and falls back to the name in type when the catalog has no logo. Its size never depends
 * on which of the two it shows, so a logo arriving only repaints.
 */
internal class CameoTvTitleLogo(context: Context, val title: TextView) : FrameLayout(context) {
    private val logo = LogoImage(context)
    private var shown = ""

    init {
        clipChildren = false
        clipToPadding = false
        addView(title, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(logo, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        title.gravity = Gravity.BOTTOM or Gravity.START
        logo.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** Shows [name] while the logo for [imdbId] loads; the logo replaces it if the catalog has one. */
    fun show(name: String, imdbId: String, load: (ImageView, String) -> Unit) {
        title.text = name
        contentDescription = name
        val address = logoAddress(imdbId)
        if (address == shown && logo.drawable != null) return
        shown = address
        logo.animate().cancel()
        logo.alpha = 0f
        logo.onFailure = { failed -> if (failed == shown) revealName() }
        logo.onPicture = { revealLogo() }
        if (address.isEmpty() || !CameoTvTitleLogo.enabled) {
            logo.setImageDrawable(null)
            revealName()
            return
        }
        // The name waits a moment for the logo, so a quick catalog answer does not flash the name first.
        title.animate().cancel()
        title.alpha = 0f
        load(logo, address)
        if (logo.drawable != null) revealLogo()
        else postDelayed({ if (shown == address && logo.drawable == null && title.alpha == 0f) revealName() }, 900L)
    }

    private fun revealLogo() {
        title.animate().cancel()
        title.alpha = 0f
        fade(logo)
    }

    private fun revealName() {
        logo.animate().cancel()
        logo.alpha = 0f
        fade(title)
    }

    private fun fade(view: View) {
        if (view.alpha == 1f) return
        if (CameoTvGlassPreferences.motionEnabled(context) && view.isLaidOut) view.animate().alpha(1f).setDuration(160L).start()
        else view.alpha = 1f
    }

    /** Fits the logo inside the box without enlarging it past its own size, resting on the bottom-left. */
    private class LogoImage(context: Context) : CameoTvArtworkImage(context), CameoArtworkTarget {
        var onFailure: (String) -> Unit = {}
        var onPicture: () -> Unit = {}
        private val fit = Matrix()

        init { scaleType = ScaleType.MATRIX }

        override fun setImageDrawable(drawable: Drawable?) {
            super.setImageDrawable(drawable)
            place()
            if (drawable != null) onPicture()
        }

        override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
            super.onLayout(changed, left, top, right, bottom)
            place()
        }

        private fun place() {
            val picture = drawable ?: return
            val w = picture.intrinsicWidth.toFloat()
            val h = picture.intrinsicHeight.toFloat()
            if (w <= 0f || h <= 0f || width <= 0 || height <= 0) return
            // A little air under the logo keeps it off the line that follows.
            val room = height * .9f
            val scale = minOf(width / w, room / h, 1.6f)
            fit.setScale(scale, scale)
            fit.postTranslate(0f, room - h * scale)
            imageMatrix = fit
        }

        override fun artworkFailed(address: String) = onFailure(address)
    }

    companion object {
        /** Turned off in tests that compare title text layout. */
        @Volatile var enabled = true

        /** The public catalog's logo for an IMDb title; empty for anything else. */
        fun logoAddress(imdbId: String): String =
            if (imdbId.matches(Regex("tt[0-9]{5,12}"))) "https://images.metahub.space/logo/medium/$imdbId/img" else ""
    }
}
