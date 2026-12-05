package dev.pov.tv

import android.content.Context
import android.view.View
import android.widget.ScrollView
import kotlin.math.roundToInt

/** Shared logical TV distances. Artwork may bleed; selected controls stay within the viewport. */
internal object CameoTvSafeArea {
    /** The kit's side margin: 80 points. */
    const val SIDE = 40
    const val HEADER = 51
    /**
     * Room kept between a focused row and the edge of the page's viewport. A focused picture grows over this room
     * and its caption steps down into it, as tvOS's lockups do, so it is wider than the focus ring once needed.
     */
    const val FOCUS_GUTTER = 22
    fun px(context: Context, logical: Int) = (logical * context.resources.displayMetrics.widthPixels / 960f).roundToInt()

    fun revealInset(view: View, scroll: ScrollView): Int {
        val requested = (view as? CameoTvEpisodeRow)?.revealInset ?: px(scroll.context, FOCUS_GUTTER)
        val room = (scroll.height - scroll.paddingTop - scroll.paddingBottom - view.height).coerceAtLeast(0)
        return minOf(requested, room / 2)
    }
}
