package dev.pov.tv

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

/**
 * The segmented control of Apple's tvOS design kit: a bar 66 points tall (white at 20%, 12 point corners) holding
 * every choice as its label with 40 points on either side, in 29 point Medium. The chosen one is white and the
 * others at half strength; the focused one stands on a white plate with black Bold type.
 */
internal class CameoTvSegmentedBar(context: Context, theme: ThemeSpec, private val palette: ThemePalette) {
    private val ui = ConceptUi(context, theme)
    private val controls = CameoTvControlStyle(ui, palette)

    val view: LinearLayout = LinearLayout(context).apply {
        tag = "cameo-tv:segmented-bar"
        gravity = Gravity.CENTER_VERTICAL
        clipChildren = false
        clipToPadding = false
        background = ui.rounded(0x33FFFFFF, 6)
    }

    fun add(key: String, label: String, selected: Boolean, description: String = label, icon: Int? = null,
        action: () -> Unit): TextView {
        val ink = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf(android.R.attr.state_selected), intArrayOf()),
            intArrayOf(CameoTvKit.INK, CameoTvKit.TEXT, CameoTvKit.TEXT_SECONDARY))
        val segment = ui.text(label, 14, CameoTvKit.TEXT_SECONDARY).apply {
            typeface = ui.font(500)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, CameoTvTextStyle.size(14.5f * ui.scale))
            id = View.generateViewId()
            tag = key
            gravity = Gravity.CENTER
            maxLines = 1
            isFocusable = true
            isFocusableInTouchMode = true
            isClickable = true
            isSelected = selected
            defaultFocusHighlightEnabled = false
            contentDescription = description
            setTextColor(ink)
            setPaddingRelative(ui.px(if (icon != null) 16 else 20), 0, ui.px(20), 0)
            background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), ui.rounded(0xFFFFFFFF.toInt(), 6))
                addState(intArrayOf(), ColorDrawable(0))
            }
            icon?.let { resource ->
                context.getDrawable(resource)?.mutate()?.let { glyph ->
                    val size = ui.px(16)
                    glyph.setBounds(0, 0, size, size)
                    glyph.setTintList(ink)
                    setCompoundDrawablesRelative(glyph, null, null, null)
                    compoundDrawablePadding = ui.px(7)
                }
            }
            setOnFocusChangeListener { focused, has ->
                (focused as TextView).typeface = ui.font(if (has) 700 else 500)
                controls.moveFocus(focused, has)
            }
            setOnClickListener { action() }
        }
        view.addView(segment, LinearLayout.LayoutParams(-2, ui.px(33)))
        return segment
    }
}
