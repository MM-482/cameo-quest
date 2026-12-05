package dev.pov.tv

import android.content.Context

/** What the remote's Play button does on a focused title tile (kept as a view tag). */
internal class CameoPlayAction(val run: () -> Unit)

/**
 * tvOS Accessibility's Bold Text and Larger Text, read by Cameo's shared type helpers. The values are kept in
 * memory so building a page never reads preferences per label; [load] refreshes them when an Activity starts.
 */
internal object CameoTvTextStyle {
    @Volatile var bold = false
    @Volatile var larger = false
    /** False on a phone, where type keeps the weights it asked for. */
    @Volatile var television = true

    fun load(context: Context) {
        val preferences = CameoTvGlassPreferences(context)
        bold = preferences.boldText
        larger = preferences.largerText
        television = CameoDevice.isTelevision(context)
    }

    /**
     * tvOS sets its type in two weights: every label in Apple's tvOS design kit is SF Pro Medium (510) or Bold
     * (700). Lighter requests become Medium and semibold ones Bold; display weights above Bold are kept.
     * Bold Text then makes each one step heavier, as tvOS does.
     */
    fun weight(requested: Int): Int {
        val kit = when {
            !television -> requested
            requested < 600 -> MEDIUM
            requested < 750 -> BOLD
            else -> requested
        }
        return if (!bold) kit else when {
            kit < 500 -> 600
            else -> (kit + 150).coerceAtMost(900)
        }
    }

    /** The factor applied to text sizes, in pixels or sp. */
    val sizeFactor: Float get() = if (larger) LARGER else 1f

    fun size(pixels: Float): Float = pixels * sizeFactor

    /** For panels that set their own sizes: every label in [root] grows once (it is marked so it never grows twice). */
    fun enlarge(root: android.view.View) {
        if (!larger) return
        if (root is android.widget.TextView && root.getTag(R.id.cameo_text_enlarged) == null) {
            root.setTag(R.id.cameo_text_enlarged, true)
            root.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, root.textSize * LARGER)
        }
        if (root is android.view.ViewGroup) for (index in 0 until root.childCount) enlarge(root.getChildAt(index))
    }

    const val LARGER = 1.12f
    const val MEDIUM = 510
    const val BOLD = 700
}
