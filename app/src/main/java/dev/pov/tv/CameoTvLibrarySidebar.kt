package dev.pov.tv

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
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
 * It is drawn to the measure of the sidebar in Apple's tvOS design kit: a glass panel 340 points wide, rows 72
 * points tall and 78 apart, each a glyph in a 44 point circle and a 25 point Medium label at half strength, the
 * focused row a white rounded plate 10 points inside the panel with black type.
 */
internal class CameoTvLibrarySidebar(
    context: Context,
    theme: ThemeSpec,
    private val palette: ThemePalette,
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
        // The kit's panel: its material with a hairline of light, 40 point corners.
        background = ui.rounded(CameoTvKit.MATERIAL, 20, CameoTvKit.MATERIAL_EDGE)
        setPadding(ui.px(RIM), ui.px(RIM + 2), ui.px(RIM), ui.px(RIM + 2))
    }

    init {
        sections.forEach { (key, label) ->
            val ink = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf(android.R.attr.state_selected), intArrayOf()),
                intArrayOf(CameoTvKit.INK, CameoTvKit.TEXT, CameoTvKit.TEXT_SECONDARY))
            val caption = ui.text(label, 14, palette.text).apply {
                tag = "library:section-label:$key"
                typeface = ui.font(500)
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, CameoTvTextStyle.size(12.5f * ui.scale))
                gravity = Gravity.CENTER_VERTICAL
                maxLines = 1
                isDuplicateParentStateEnabled = true
                setTextColor(ink)
            }
            val row = LinearLayout(context).apply {
                id = View.generateViewId()
                tag = "library:section:$key"
                gravity = Gravity.CENTER_VERTICAL
                isFocusable = true
                isFocusableInTouchMode = true
                isClickable = true
                defaultFocusHighlightEnabled = false
                contentDescription = label
                setPaddingRelative(ui.px(7), 0, ui.px(8), 0)
                background = StateListDrawable().apply {
                    addState(intArrayOf(android.R.attr.state_focused), ui.rounded(CameoTvKit.PLATE, 8))
                    addState(intArrayOf(android.R.attr.state_selected), ui.rounded(0x24FFFFFF, 8))
                    addState(intArrayOf(), ColorDrawable(0))
                }
                addView(Glyph(context, key, ink, ui.scale), LinearLayout.LayoutParams(ui.px(22), ui.px(22)))
                addView(caption, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = ui.px(8) })
                setOnFocusChangeListener { focusedRow, focused ->
                    // In the kit the focused plate stays inside the panel: it rises on a shadow without growing.
                    val lift = if (focused) ui.px(5).toFloat() else 0f
                    focusedRow.animate().cancel()
                    if (focusedRow.isLaidOut && CameoTvGlassPreferences.motionEnabled(context)) focusedRow.animate().translationZ(lift).setDuration(150L).start()
                    else focusedRow.translationZ = lift
                    pending?.let(focusedRow::removeCallbacks)
                    if (focused && key != selectedKey) {
                        pending = Runnable { choose(key, enter = false) }.also { focusedRow.postDelayed(it, DWELL_MS) }
                    }
                }
                setOnClickListener { choose(key, enter = true) }
            }
            rows[key] = row
            view.addView(row, LinearLayout.LayoutParams(-1, ui.px(ROW)).apply {
                if (view.childCount > 0) topMargin = ui.px(ROW_GAP)
            })
        }
        rows[selectedKey]?.isSelected = true
    }

    /** A collection's glyph in its circle: a clock, a film frame, a television, an arrow into a tray, a list, three dots. */
    private class Glyph(context: Context, private val kind: String, private val ink: ColorStateList, private val scale: Float) : View(context) {
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)

        init {
            isDuplicateParentStateEnabled = true
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        override fun drawableStateChanged() {
            super.drawableStateChanged()
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val color = ink.getColorForState(drawableState, ink.defaultColor)
            val lit = drawableState.contains(android.R.attr.state_focused)
            // The circle behind the glyph: light on the dark panel, dark on the white plate.
            fill.color = if (lit) CameoTvKit.GLYPH_DISC_FOCUSED else CameoTvKit.GLYPH_DISC
            canvas.drawCircle(width / 2f, height / 2f, minOf(width, height) / 2f, fill)
            line.color = color
            fill.color = color
            canvas.save()
            canvas.translate(width / 2f, height / 2f)
            canvas.scale(scale, scale)
            line.strokeWidth = 1.1f
            when (kind) {
                "recent" -> {
                    canvas.drawCircle(0f, 0f, 5.2f, line)
                    canvas.drawLine(0f, 0f, 0f, -3.1f, line)
                    canvas.drawLine(0f, 0f, 2.3f, 1.3f, line)
                }
                "movies" -> {
                    canvas.drawRoundRect(-5.6f, -4.2f, 5.6f, 4.2f, 1.3f, 1.3f, line)
                    canvas.drawLine(-3.1f, -4.2f, -3.1f, 4.2f, line)
                    canvas.drawLine(3.1f, -4.2f, 3.1f, 4.2f, line)
                    canvas.drawLine(-3.1f, 0f, 3.1f, 0f, line)
                }
                "shows" -> {
                    canvas.drawRoundRect(-5.6f, -4.4f, 5.6f, 2.8f, 1.3f, 1.3f, line)
                    canvas.drawLine(-2.6f, 5f, 2.6f, 5f, line)
                }
                "downloads" -> {
                    canvas.drawLine(0f, -4.8f, 0f, 1.6f, line)
                    canvas.drawLine(-2.9f, -1.2f, 0f, 1.8f, line)
                    canvas.drawLine(2.9f, -1.2f, 0f, 1.8f, line)
                    canvas.drawLine(-4.6f, 4.6f, 4.6f, 4.6f, line)
                }
                "playlists" -> for (y in listOf(-3.4f, 0f, 3.4f)) {
                    canvas.drawCircle(-4.4f, y, .75f, fill)
                    canvas.drawLine(-2f, y, 5f, y, line)
                }
                else -> for (x in listOf(-3.8f, 0f, 3.8f)) canvas.drawCircle(x, 0f, 1.15f, fill)
            }
            canvas.restore()
        }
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

    /** Places the list at the left of the screen, under the tab bar, until [anchor] (a view of the page) leaves. */
    fun install(root: FrameLayout, scroller: ScrollView, anchor: View) {
        root.findViewWithTag<View>(TAG)?.let { old -> old.visibility = View.GONE; root.removeView(old) }
        val header = (scroller.layoutParams as? FrameLayout.LayoutParams)?.topMargin ?: ui.px(CameoTvSafeArea.HEADER)
        root.addView(view, root.indexOfChild(scroller) + 1, FrameLayout.LayoutParams(ui.px(WIDTH), -2, Gravity.START or Gravity.TOP).apply {
            // The focused row's plate, not the panel's edge, lines up with the page's left margin.
            // The kit stands the panel 35 points from the screen's side.
            leftMargin = (35f * ui.scale / 2f).toInt()
            topMargin = header + ui.px(TOP)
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
        /**
         * Apple's tvOS kit in Cameo's 960-wide units (kit points / 2): the panel's width, where the collection
         * begins (60 points clear of the panel), a row's height, the space between rows and the rim of panel
         * around the rows.
         */
        const val WIDTH = 170
        const val PANE_START = 220
        const val TOP = 20
        const val ROW = 36
        const val ROW_GAP = 3
        const val RIM = 5
        const val DWELL_MS = 280L
    }
}
