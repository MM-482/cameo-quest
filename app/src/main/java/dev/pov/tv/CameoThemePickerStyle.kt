package dev.pov.tv

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt

internal fun themeCardBackground(palette: ThemePalette, scale: Float, selected: Boolean): StateListDrawable {
    fun surface(fill: Int, border: Int, width: Int) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = 12 * scale
        setStroke((width * scale).toInt().coerceAtLeast(1), border)
    }
    val quietBorder = (palette.text and 0x00FFFFFF) or 0x22000000
    return StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_focused, android.R.attr.state_pressed),
            surface(palette.navSelected, palette.text, 2))
        addState(intArrayOf(android.R.attr.state_focused), surface(palette.panel, palette.text, 2))
        addState(intArrayOf(android.R.attr.state_pressed), surface(palette.navSelected, palette.accent, 1))
        addState(intArrayOf(), surface(if (selected) palette.panel else palette.background,
            if (selected) palette.accent else quietBorder, 1))
    }
}

internal fun View.bindThemeChoice(
    title: String,
    description: String,
    selected: Boolean,
    television: Boolean,
    apply: () -> Unit,
) {
    isFocusable = true
    isFocusableInTouchMode = television
    isSelected = selected
    contentDescription = "Apply $title theme"
    setAccessibilityDelegate(object : View.AccessibilityDelegate() {
        override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(host, info)
            info.className = "android.widget.RadioButton"
            info.isCheckable = true
            info.isChecked = selected
            info.isSelected = false
            info.contentDescription = "${host.contentDescription}. $description"
        }
    })
    setOnClickListener { apply() }
}

internal fun currentThemeLabel(context: Context, label: TextView, scale: Float, color: Int) = LinearLayout(context).apply {
    gravity = Gravity.CENTER_VERTICAL
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    addView(CameoThemeCheck(context, color), LinearLayout.LayoutParams((14 * scale).roundToInt(), (14 * scale).roundToInt()))
    addView(label, LinearLayout.LayoutParams(-2, -2).apply { marginStart = (4 * scale).roundToInt() })
}

internal class CameoThemeCheck(context: Context, color: Int) : View(context) {
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val tick = Path()

    override fun onDraw(canvas: Canvas) {
        stroke.strokeWidth = height * .12f
        tick.rewind()
        tick.moveTo(width * .18f, height * .52f)
        tick.lineTo(width * .42f, height * .73f)
        tick.lineTo(width * .82f, height * .25f)
        canvas.drawPath(tick, stroke)
    }
}

internal fun themePreviewFrame(color: Int, scale: Float) = GradientDrawable().apply {
    setColor(color)
    cornerRadius = 4 * scale
}
