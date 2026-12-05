package dev.pov.tv

import android.content.Context
import android.graphics.Typeface
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt

internal class MobileThemePickerRenderer(private val context: Context) {
    private val density = context.resources.displayMetrics.density
    private fun dp(value: Int) = (value * density).roundToInt()

    fun render(body: LinearLayout, selected: MobileCameoTheme, apply: (MobileCameoTheme) -> Unit) {
        val config = context.resources.configuration
        val screenWidth = config.screenWidthDp.takeIf { it > 0 } ?: (context.resources.displayMetrics.widthPixels / density).roundToInt()
        val available = screenWidth - ((body.paddingLeft + body.paddingRight) / density).roundToInt()
        val geometry = geometry(available, config.screenHeightDp)
        val art = CameoPreviewArtwork(context)
        val list = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            tag = "mobile-theme-grid"
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val rows = MobileCameoTheme.selectable.chunked(geometry.columns)
        rows.forEachIndexed { rowIndex, themes ->
            val row = LinearLayout(context).apply { gravity = Gravity.TOP; tag = "mobile-theme-row" }
            themes.forEachIndexed { index, theme ->
                row.addView(option(theme, selected, geometry.compact, art) { apply(theme) },
                    columnParams(index, geometry.columns))
            }
            // Keep column widths stable when the last row has fewer choices.
            for (index in themes.size until geometry.columns) row.addView(View(context), columnParams(index, geometry.columns).apply { height = 1 })
            list.addView(row, LinearLayout.LayoutParams(-1, -2).apply {
                if (rowIndex < rows.lastIndex) bottomMargin = dp(GAP)
            })
        }
        body.addView(list, LinearLayout.LayoutParams(dp(geometry.width), -2).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = dp(12)
        })
    }

    private fun columnParams(index: Int, columns: Int) = LinearLayout.LayoutParams(0, -2, 1f).apply {
        if (index < columns - 1) marginEnd = dp(GAP)
    }

    private fun option(
        theme: MobileCameoTheme,
        selected: MobileCameoTheme,
        compact: Boolean,
        art: CameoPreviewArtwork,
        apply: () -> Unit,
    ): View {
        val active = theme == selected
        val palette = selected.palette
        val inset = dp(if (compact) 8 else 12)
        val option = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            tag = "mobile-theme:${theme.name}"
            background = themeCardBackground(palette, density, active)
            setPadding(inset, inset, inset, inset)
            minimumHeight = dp(48)
            bindThemeChoice(theme.title, theme.design.description, active, television = false, apply = apply)
        }
        val thumbnail = ImageView(context).apply {
            tag = "mobile-theme-image:${theme.name}"
            scaleType = ImageView.ScaleType.FIT_CENTER
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            background = themePreviewFrame(theme.palette.background, density)
            clipToOutline = true
            setImageDrawable(CameoDesignPreview(theme.design, portrait = true, art = art))
        }
        option.addView(thumbnail, LinearLayout.LayoutParams(dp(if (compact) 36 else 60), dp(if (compact) 48 else 80)))
        val caption = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        // On the glass designs, to Apple's iOS 27 kit: the name in Headline, what it is like in Subheadline.
        val kit = selected.design.isGlass
        caption.addView(label(theme.title, if (compact) 14f else 16f, palette.text, medium = true).apply {
            tag = "mobile-theme-name:${theme.name}"
            if (kit && !compact) CameoPhoneKit.apply(this, CameoPhoneKit.HEADLINE)
        }, LinearLayout.LayoutParams(-1, -2))
        if (!compact) caption.addView(label(theme.design.description.trimEnd('.'), 14f, palette.muted).apply {
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
            if (kit) CameoPhoneKit.apply(this, CameoPhoneKit.SUBHEADLINE)
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(if (kit) 2 else 4) })
        if (active) caption.addView(currentThemeLabel(context, label("In use", 12f, palette.text, medium = true),
            density, palette.accent).apply { tag = "mobile-theme-selected" },
            LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(4) })
        option.addView(caption, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(if (compact) 8 else 12) })
        return option
    }

    private fun label(value: String, size: Float, color: Int, medium: Boolean = false) = TextView(context).apply {
        text = value
        textSize = size
        setTextColor(color)
        includeFontPadding = false
        if (medium) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    internal data class Geometry(val columns: Int, val width: Int, val compact: Boolean)

    companion object {
        private const val GAP = 8

        internal fun geometry(availableWidth: Int, screenHeight: Int): Geometry {
            val compact = screenHeight in 1..480
            val columns = when {
                compact && availableWidth >= 570 -> 3
                availableWidth >= 600 -> 2
                else -> 1
            }
            return Geometry(columns, minOf(availableWidth, if (columns == 1) 480 else 760).coerceAtLeast(1), compact)
        }
    }
}
