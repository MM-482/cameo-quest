package dev.pov.tv

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import kotlin.math.roundToInt

/**
 * Grouped rows, to the measure of the list in Apple's iOS 27 design kit: rows 52 points tall (68 with a second
 * line) in a group with 26 point corners, 16 points in from its sides, parted by hairlines, each ending in the
 * drill-in mark. The group keeps the theme's own quiet surface so floating glass controls keep their emphasis.
 */
internal class CameoGlassList(private val context: Context, theme: MobileCameoTheme, private val body: LinearLayout,
    private val onError: (Exception) -> Unit) {
    private val palette = theme.palette
    private val density = context.resources.displayMetrics.density
    private var group: LinearLayout? = null

    /** The kit's prominent header: 20 on 25, Semibold, in line with the rows' text. */
    fun section(title: String) {
        val heading = CameoPhoneKit.text(context, title, CameoPhoneKit.TITLE3, palette.text, emphasized = true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) heading.isAccessibilityHeading = true
        heading.setPaddingRelative(dp(INSET), 0, dp(INSET), 0)
        body.addView(heading, params().apply { topMargin = dp(18); bottomMargin = dp(10) })
        group = null
    }

    /** The kit's footer text: 13 on 18, 8 points under the group and 6 above what follows. */
    fun note(value: String) {
        val underGroup = group != null
        group = null
        body.addView(CameoPhoneKit.text(context, value, CameoPhoneKit.FOOTNOTE, palette.muted).apply {
            setPaddingRelative(dp(INSET), 0, dp(INSET), 0)
        }, params().apply { topMargin = dp(if (underGroup) 4 else 0); bottomMargin = dp(6) })
    }

    fun row(title: String, detail: String? = null, connected: Boolean = false, action: () -> Unit): View {
        val container = group ?: LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = CameoPhoneKit.rounded(context, palette.panel, CameoPhoneKit.GROUP_RADIUS)
            clipToOutline = true
            body.addView(this, params().apply { bottomMargin = dp(4) })
            group = this
        }
        if (container.childCount > 0) container.addView(View(context).apply {
            setBackgroundColor(Color.argb(43, Color.red(palette.text), Color.green(palette.text), Color.blue(palette.text)))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(-1, density.roundToInt().coerceAtLeast(1)).apply { marginStart = dp(INSET); marginEnd = dp(INSET) })
        val tall = !detail.isNullOrBlank()
        val row = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(if (tall) CameoPhoneKit.ROW_TALL else CameoPhoneKit.ROW)
            setPaddingRelative(dp(INSET), dp(if (tall) 12 else 14), dp(INSET), dp(if (tall) 12 else 14))
            isFocusable = true
            contentDescription = listOfNotNull(title, detail).joinToString(", ")
            background = RippleDrawable(ColorStateList.valueOf(0x28FFFFFF), null,
                GradientDrawable().apply { setColor(Color.WHITE) })
            setOnClickListener {
                try { action() } catch (error: Exception) { onError(error) }
            }
        }
        val copy = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            addView(CameoPhoneKit.text(context, title, CameoPhoneKit.BODY, palette.text), params())
            if (!detail.isNullOrBlank()) addView(
                CameoPhoneKit.text(context, detail, CameoPhoneKit.SUBHEADLINE, if (connected) palette.success else palette.muted),
                params())
        }
        row.addView(copy, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(ImageView(context).apply {
            setImageDrawable(CameoPhoneKit.Chevron(CameoPhoneKit.LABEL_TERTIARY, back = false, density = density))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(16) })
        container.addView(row, params())
        return row
    }

    private fun params() = LinearLayout.LayoutParams(-1, -2)
    private fun dp(value: Int) = (value * density).roundToInt()

    private companion object { const val INSET = 16 }
}
