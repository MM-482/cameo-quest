package dev.pov.tv

import android.content.Context
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/** Remote focus updates the sample. Activating a row is the only way to apply it. */
internal class CameoTvThemePickerRenderer(private val context: Context, private val selected: ThemeSpec) {
    private val palette = selected.palette
    private val type = ConceptUi(context, selected)
    private val controls = CameoTvControlStyle(type, palette)
    private fun px(value: Int) = type.px(value)

    fun render(body: LinearLayout, apply: (ThemeSpec) -> Unit) {
        val artwork = CameoPreviewArtwork(context)
        val list = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        val preview = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            background = type.rounded(controls.panel, 17, controls.border)
            setPadding(px(12), px(12), px(12), px(14))
        }
        val image = object : ImageView(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val width = View.MeasureSpec.getSize(widthMeasureSpec)
                val height = View.MeasureSpec.makeMeasureSpec(width * 9 / 16, View.MeasureSpec.EXACTLY)
                super.onMeasure(widthMeasureSpec, height)
            }
        }.apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            clipToOutline = true
        }
        val title = label("", 26, palette.text, 600).apply { tag = "tv-theme-preview-title" }
        val description = label("", 15, palette.muted)
        val caption = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(4), 0, px(4), 0)
            addView(title, LinearLayout.LayoutParams(0, -2, 1f))
            addView(label("TV preview", 13, palette.muted, 500), LinearLayout.LayoutParams(-2, -2))
        }
        preview.addView(image, LinearLayout.LayoutParams(-1, -2))
        preview.addView(caption, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(13) })
        preview.addView(description, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = px(5)
            marginStart = px(4)
            marginEnd = px(4)
        })
        var shown: ThemeSpec? = null
        fun show(choice: ThemeSpec) {
            if (shown == choice) return
            shown = choice
            image.background = type.rounded(choice.palette.background, 11)
            image.setImageDrawable(CameoDesignPreview(choice.cameoDesign, portrait = false, art = artwork))
            title.text = choice.displayName
            description.text = choice.description.trimEnd('.')
            CameoMotion.revealPane(image)
        }
        show(selected)
        val choices = ThemeSpec.allSelectableThemes
        choices.forEachIndexed { index, choice ->
            val active = choice == selected
            val row = LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                tag = "theme:${choice.id}"
                minimumHeight = px(56)
                background = controls.buttonSurface(radius = 14)
                setPadding(px(14), px(9), px(14), px(9))
                bindThemeChoice(choice.displayName, choice.description, active, television = true) { apply(choice) }
                setOnFocusChangeListener { view, focused ->
                    controls.moveFocus(view, focused)
                    if (focused) show(choice)
                }
            }
            row.addView(swatch(choice.palette), LinearLayout.LayoutParams(px(43), px(25)))
            row.addView(label(choice.displayName, 17, palette.text, 500).apply {
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                isDuplicateParentStateEnabled = true
                setTextColor(controls.labelColors())
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = px(12) })
            if (active) {
                row.addView(label("In use", 12, controls.activeAccent, 600).apply {
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    isDuplicateParentStateEnabled = true
                    setTextColor(controls.labelColors(controls.activeAccent))
                }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = px(8) })
            }
            list.addView(row, LinearLayout.LayoutParams(-1, -2).apply {
                if (index < choices.lastIndex) bottomMargin = px(9)
            })
        }
        val content = LinearLayout(context).apply {
            isBaselineAligned = false
            clipChildren = false
            clipToPadding = false
            addView(list, LinearLayout.LayoutParams(px(257), -2))
            addView(preview, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = px(26) })
        }
        body.addView(content, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = px(12)
            bottomMargin = px(12)
        })
    }

    private fun swatch(colors: ThemePalette) = LinearLayout(context).apply {
        background = type.rounded(controls.border, 6)
        clipToOutline = true
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        val border = px(1).coerceAtLeast(1)
        setPadding(border, border, border, border)
        listOf(colors.background to 4f, colors.panel to 3f, colors.accent to 2f).forEach { (color, width) ->
            addView(View(context).apply { setBackgroundColor(color) }, LinearLayout.LayoutParams(0, -1, width))
        }
    }

    private fun label(value: String, size: Int, color: Int, weight: Int = 400) = TextView(context).apply {
        text = value
        setTextSize(TypedValue.COMPLEX_UNIT_PX, px(size).toFloat())
        setTextColor(color)
        typeface = type.font(weight)
        includeFontPadding = false
    }
}
