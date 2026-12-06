package dev.pov.tv

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView

/**
 * The tvOS TV app's Library: a list of collections down the left side and the chosen collection beside it.
 * Resting on a collection for a moment shows it, as tvOS does; Select shows it at once and moves into it.
 * The list stays still while the collection scrolls, and leaves with the page.
 *
 * It is the kit's "Sidebar Plain with Library" exactly: no panel behind the list, which stands 35 points from the
 * screen's side with its first row 157 points down; each row a cell 340 x 78 with a 320 x 72 plate, the glyph
 * without a circle, the label Medium 25 white at 50% added to the screen behind it; the focused row's plate white
 * at 90% with black type, never growing. The collection beside it starts 440 points from the side ([PANE_START]).
 * The chosen collection's row keeps white type while focus is elsewhere.
 */
internal class CameoTvLibrarySidebar(
    context: Context,
    theme: ThemeSpec,
    @Suppress("UNUSED_PARAMETER") palette: ThemePalette,
    sections: List<Pair<String, String>>,
    selected: String,
    private val onShow: (key: String, enter: Boolean) -> Unit,
) {
    private val ui = ConceptUi(context, theme)
    private val rows = LinkedHashMap<String, View>()
    var selectedKey: String = selected
        private set
    private var pending: Runnable? = null

    val view: LinearLayout = LinearLayout(context).apply {
        tag = TAG
        orientation = LinearLayout.VERTICAL
        clipChildren = false
        clipToPadding = false
        // The rows' type is added to the screen behind it; without an offscreen layer that holds while it fades.
        forceHasOverlappingRendering(false)
    }

    init {
        sections.forEach { (key, label) ->
            val row = CameoTvKitList.row(ui, label, glyph = key, chosen = CameoTvKit.TEXT).apply {
                id = View.generateViewId()
                tag = "library:section:$key"
                findViewWithTag<View>("kit-row:label")?.tag = "library:section-label:$key"
                setOnFocusChangeListener { focusedRow, focused ->
                    pending?.let(focusedRow::removeCallbacks)
                    if (focused && key != selectedKey) {
                        pending = Runnable { choose(key, enter = false) }.also { focusedRow.postDelayed(it, DWELL_MS) }
                    }
                }
                setOnClickListener { choose(key, enter = true) }
            }
            rows[key] = row
            view.addView(row, CameoTvKitList.rowParams(ui, inset = true))
        }
        rows[selectedKey]?.isSelected = true
    }

    val selectedRow: View? get() = rows[selectedKey]

    private fun choose(key: String, enter: Boolean) {
        pending = null
        if (key != selectedKey) {
            rows[selectedKey]?.isSelected = false
            selectedKey = key
            rows[key]?.isSelected = true
            onShow(key, enter)
        } else if (enter) onShow(key, true)
    }

    /** Puts focus on the chosen collection; false if the list is not on screen. */
    fun focusSelected(): Boolean {
        val row = rows[selectedKey] ?: return false
        return view.isAttachedToWindow && view.isShown && row.requestFocus()
    }

    fun hasFocus(): Boolean = view.hasFocus()

    /** Places the list where the kit stands it, under the tab bar, until [anchor] (a view of the page) leaves. */
    fun install(root: FrameLayout, @Suppress("UNUSED_PARAMETER") scroller: ScrollView, anchor: View) {
        root.findViewWithTag<View>(TAG)?.let { old -> old.visibility = View.GONE; root.removeView(old) }
        root.addView(view, root.indexOfChild(scroller) + 1, FrameLayout.LayoutParams(
            CameoTvKitList.pt(ui, WIDTH_POINTS), -2, Gravity.START or Gravity.TOP).apply {
            leftMargin = CameoTvKitList.pt(ui, LEFT_POINTS)
            topMargin = CameoTvKitList.pt(ui, TOP_POINTS)
        })
        anchor.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(attached: View) = Unit
            override fun onViewDetachedFromWindow(detached: View) {
                detached.removeOnAttachStateChangeListener(this)
                pending?.let(view::removeCallbacks)
                view.visibility = View.GONE
                root.post { if (view.parent === root) root.removeView(view) }
            }
        })
        if (CameoTvGlassPreferences.motionEnabled(root.context)) {
            view.alpha = 0f
            view.translationX = -ui.px(12).toFloat()
            view.animate().alpha(1f).translationX(0f).setDuration(240L).start()
        }
    }

    companion object {
        const val TAG = "cameo-tv:library-sidebar"
        /** The kit's list, in its points: 340 wide, 35 from the screen's side, its first row's cell 157 down. */
        const val WIDTH_POINTS = 340f
        const val LEFT_POINTS = 35f
        const val TOP_POINTS = 157f
        /** Where the collection beside the list begins, in Cameo's 960-wide units (the kit's 440 points). */
        const val PANE_START = 220
        /** Where the collection's first row of pictures (or first row's plate) stands: the kit's 160 points down. */
        const val PANE_TOP_POINTS = 160f
        /** Kept for older callers: the list's width in Cameo's units. */
        const val WIDTH = 170
        const val DWELL_MS = 280L
    }
}
