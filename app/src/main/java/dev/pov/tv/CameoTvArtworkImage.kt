package dev.pov.tv

import android.content.Context
import android.view.ViewGroup
import android.widget.ImageView

/**
 * TV artwork whose size comes from its parent, never from the picture. ImageView asks the whole page to lay out
 * again whenever its picture's size changes, including when a poster's first picture arrives or a backdrop is
 * cleared (~7 ms for Home on the Hisense; several posters arriving during a scroll stalled frames). Here a new
 * picture only repaints. The crop is still recomputed from the current size when the picture changes.
 */
internal open class CameoTvArtworkImage(context: Context) : ImageView(context) {
    init { scaleType = ScaleType.CENTER_CROP }

    /** Told each time the picture changes (Home's blurred lower part follows the featured artwork). */
    var onArtwork: ((android.graphics.drawable.Drawable?) -> Unit)? = null

    override fun setImageDrawable(drawable: android.graphics.drawable.Drawable?) {
        super.setImageDrawable(drawable)
        onArtwork?.invoke(drawable)
    }

    override fun requestLayout() {
        val params = layoutParams
        if (isLaidOut && !isInLayout && params != null &&
            params.width == ViewGroup.LayoutParams.MATCH_PARENT && params.height == ViewGroup.LayoutParams.MATCH_PARENT) {
            invalidate()
            return
        }
        super.requestLayout()
    }
}
