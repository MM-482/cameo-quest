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
 * The segmented control of Apple's tvOS design kit ("Controls/Segmented Control/Dark"): a bar 66 points tall (white
 * at 20%, 12 point corners) holding every choice as its label with 40 points on either side, in 29 point Medium,
 * a 1 point divider (white at 30%) between choices. The chosen one is white and the others at half strength; the
 * focused one stands on a white plate reaching 3 points past it on every side (12 point corners, a soft shadow:
 * black at 25%, 20 points down, 25 points soft) with black Bold type. Nothing grows, so nothing leaves the bar.
 */
internal class CameoTvSegmentedBar(context: Context, theme: ThemeSpec, private val palette: ThemePalette) {
    private val ui = ConceptUi(context, theme)
    /**
     * On the Quest it is visionOS's picker instead (the visionOS kit's "spatial tab"): a capsule 48 points tall of glass
     * (black at 10% over the window), 6 points of padding, each choice a 36 point capsule in Regular 16 with 14 points
     * either side; the chosen one on white at 30%, the others white at 64% with no plate and no dividers. Pointing at
     * a choice lights it with visionOS's hover.
     */
    private val vision = CameoSpatial.active
    private val point = context.resources.displayMetrics.widthPixels / 1280f
    private fun pt(value: Float) = (value * point).toInt()

    val view: LinearLayout = LinearLayout(context).apply {
        tag = "cameo-tv:segmented-bar"
        gravity = Gravity.CENTER_VERTICAL
        clipChildren = false
        clipToPadding = false
        if (vision) {
            background = GradientDrawable().apply { cornerRadius = 24f * point; setColor(0x1A000000) }
            setPadding(pt(6f), pt(6f), pt(6f), pt(6f))
        } else {
            background = ui.rounded(0x33FFFFFF, 6)
            showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE
            dividerDrawable = android.graphics.drawable.GradientDrawable().apply {
                setColor(0x4DFFFFFF)
                setSize(CameoTvKitList.pt(ui, 1f).coerceAtLeast(1), ui.px(33))
            }
        }
    }

    companion object {
        /** visionOS's picker capsule (the kit's "spatial tab") around [bar]'s choices, on the Quest. */
        fun visionPicker(bar: LinearLayout) {
            val point = bar.resources.displayMetrics.widthPixels / 1280f
            bar.background = GradientDrawable().apply { cornerRadius = 24f * point; setColor(0x1A000000) }
            bar.showDividers = LinearLayout.SHOW_DIVIDER_NONE
            val inset = (6f * point).toInt()
            bar.setPadding(inset, inset, inset, inset)
        }

        /** One choice of visionOS's picker: Regular 16, 36 points tall, white at 30% when chosen, the kit's hover. */
        fun visionChoice(segment: TextView, ui: ConceptUi) {
            val point = segment.resources.displayMetrics.widthPixels / 1280f
            segment.setTextColor(ColorStateList(arrayOf(intArrayOf(android.R.attr.state_selected), intArrayOf()),
                intArrayOf(0xFFFFFFFF.toInt(), 0xA3FFFFFF.toInt())))
            segment.typeface = ui.font(400)
            segment.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, CameoTvTextStyle.size(16f * point))
            segment.setPaddingRelative((14f * point).toInt(), 0, (14f * point).toInt(), 0)
            segment.background = StateListDrawable().apply {
                fun fill(color: Int) = GradientDrawable().apply { cornerRadius = 18f * point; setColor(color) }
                addState(intArrayOf(android.R.attr.state_selected), fill(0x4DFFFFFF))
                addState(intArrayOf(android.R.attr.state_pressed), fill(0x33FFFFFF))
                addState(intArrayOf(android.R.attr.state_hovered), fill(0x1FFFFFFF))
                addState(intArrayOf(android.R.attr.state_focused), fill(0x1FFFFFFF))
                addState(intArrayOf(), ColorDrawable(0))
            }
            segment.outlineProvider = null
            segment.onFocusChangeListener = null
            segment.translationZ = 0f
        }
    }

    private fun visionSegment(segment: TextView, selected: Boolean) {
        visionChoice(segment, ui)
        segment.isSelected = selected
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
                addState(intArrayOf(android.R.attr.state_focused), FocusPlate(CameoTvKitList.ptf(ui, 3f), CameoTvKitList.ptf(ui, 12f)))
                addState(intArrayOf(), ColorDrawable(0))
            }
            // The plate's shadow follows the plate, 3 points past the segment.
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(view: View, outline: android.graphics.Outline) {
                    val reach = CameoTvKitList.pt(ui, 3f)
                    outline.setRoundRect(-reach, -reach, view.width + reach, view.height + reach, CameoTvKitList.ptf(ui, 12f))
                }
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
                // The kit's plate rises on its shadow; the segment itself keeps its size.
                focused.translationZ = if (has) CameoTvKitList.ptf(ui, 10f) else 0f
            }
            setOnClickListener { action() }
        }
        if (vision) {
            visionSegment(segment, selected)
            view.addView(segment, LinearLayout.LayoutParams(-2, pt(36f)))
            return segment
        }
        view.addView(segment, LinearLayout.LayoutParams(-2, ui.px(33)))
        return segment
    }

    /** The kit's focused segment: white, [reach] past the segment on every side, [corner] corners. */
    private class FocusPlate(private val reach: Float, private val corner: Float) : android.graphics.drawable.Drawable() {
        private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = if (CameoSpatial.active) CameoTvKit.PLATE else 0xFFFFFFFF.toInt()
        }
        private val area = android.graphics.RectF()
        override fun draw(canvas: android.graphics.Canvas) {
            area.set(bounds)
            area.inset(-reach, -reach)
            canvas.drawRoundRect(area, corner, corner, paint)
        }
        override fun setAlpha(alpha: Int) { paint.alpha = alpha }
        override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) { paint.colorFilter = colorFilter }
        @Deprecated("Drawable opacity") override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
    }
}
