package dev.pov.tv

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import dev.pov.tv.data.AnimeRelated
import dev.pov.tv.data.AnimeTitle

internal class CameoTvAnimeFranchise(
    private val context: Context,
    theme: ThemeSpec,
    private val loadArtwork: (ImageView, String) -> Unit,
) {
    private val ui = ConceptUi(context, theme)
    private val palette = theme.palette
    private val controls = CameoTvControlStyle(ui, palette)

    fun render(
        body: LinearLayout,
        current: AnimeTitle,
        related: AnimeRelated,
        format: (AnimeTitle) -> String,
        bindOptions: (View, AnimeTitle, ImageView) -> Unit = { _, _, _ -> },
        select: (AnimeTitle, ImageView) -> Unit,
    ) {
        for (section in sections(related)) {
            body.addView(ui.text(section.label, 22, palette.text, true).apply {
                if (android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
            }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = ui.px(8) })
            val shelf = HorizontalScrollView(context).apply {
                tag = "tv:anime-hub:shelf:${section.key}"
                isHorizontalScrollBarEnabled = false
                isFocusable = false
                descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
                clipChildren = false
                clipToPadding = false
            }
            val row = LinearLayout(context).apply {
                clipChildren = false
                clipToPadding = false
                setPadding(ui.px(3), ui.px(3), ui.px(3), ui.px(3))
            }
            section.entries.forEach { choice ->
                row.addView(card(section.key, choice, choice.kitsuId == current.kitsuId, format(choice), bindOptions, select),
                    LinearLayout.LayoutParams(ui.px(188), ui.px(167)).apply { marginEnd = ui.px(14) })
            }
            shelf.addView(row, FrameLayout.LayoutParams(-2, -2))
            body.addView(shelf, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = ui.px(20) })
        }
        if (related.truncated) body.addView(ui.text("Additional related entries may be available in Anime search.", 13, palette.muted))
    }

    private fun card(
        group: String,
        title: AnimeTitle,
        current: Boolean,
        format: String,
        bindOptions: (View, AnimeTitle, ImageView) -> Unit,
        select: (AnimeTitle, ImageView) -> Unit,
    ): View {
        val caption = listOf(format, title.year, if (current) "Current entry" else "").filter(String::isNotBlank).joinToString(" · ")
        val art = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = ui.rounded(controls.panel, 10)
            clipToOutline = true
            setTag(R.id.cameo_artwork_origin, "tv:anime-hub:$group:${title.kitsuId}")
        }
        loadArtwork(art, title.background.ifBlank { title.poster })
        val outline = controls.focusOutline(10)
        return LinearLayout(context).apply {
            tag = "tv:anime-hub:$group:${title.kitsuId}"
            orientation = LinearLayout.VERTICAL
            isFocusable = true
            isFocusableInTouchMode = true
            isSelected = current
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            contentDescription = "${title.title}, $caption"
            background = ui.rounded(controls.panel, 13, controls.border)
            setPadding(ui.px(5), ui.px(5), ui.px(5), ui.px(6))
            addView(art, LinearLayout.LayoutParams(-1, ui.px(98)))
            addView(ui.text(title.title, 14, palette.text, true), LinearLayout.LayoutParams(-1, -2).apply {
                topMargin = ui.px(6)
                marginStart = ui.px(4)
                marginEnd = ui.px(4)
            })
            addView(ui.text(caption, 11, if (current) controls.activeAccent else palette.muted).apply { maxLines = 1 },
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.px(3); marginStart = ui.px(4) })
            setOnFocusChangeListener { _, focused ->
                art.foreground = if (focused) outline else null
                CameoMotion.focus(art, focused)
            }
            setOnClickListener { select(title, art) }
            bindOptions(this, title, art)
        }
    }

    data class Section(val key: String, val label: String, val entries: List<AnimeTitle>)

    companion object {
        fun sections(related: AnimeRelated): List<Section> {
            val used = mutableSetOf<String>()
            fun section(key: String, label: String, items: List<AnimeTitle>, accepted: (AnimeTitle) -> Boolean) =
                Section(key, label, items.filter { accepted(it) && used.add(it.kitsuId) })
            return listOf(
                // Verified main-story parts can be typed Special by the provider.
                section("seasons", "Seasons & story parts", related.seasons) { it.type == "series" && it.category != "movie" },
                section("movies", "Anime movies", related.movies) { it.type == "movie" && it.category == "movie" },
                section("specials", "Specials & OVAs", related.specials) { it.type == "series" && it.category == "special" },
                section("spin-offs", "Spin-offs", related.otherSeries) { it.type == "series" && it.category == "series" },
            ).filter { it.entries.isNotEmpty() }
        }
    }
}
