package dev.pov.tv

import android.content.Context
import android.graphics.Color
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import dev.pov.tv.data.MediaItemData

/**
 * The rows tvOS puts under a title's episodes: Trailers, Cast & Crew, More Like This and About. The page makes
 * the four places in this order at once; each fills when its data arrives and stays hidden if there is none.
 */
internal class CameoTvTitleExtras(
    private val context: Context,
    private val theme: ThemeSpec,
    private val loadImage: (ImageView, String) -> Unit,
) {
    class Sections(val trailers: LinearLayout, val cast: LinearLayout, val similar: LinearLayout, val about: LinearLayout)

    private val ui = ConceptUi(context, theme)
    private val palette = theme.palette
    private val lit = 0xFFF5F5F7.toInt()

    fun mount(container: LinearLayout): Sections {
        fun section(key: String) = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            visibility = View.GONE
            tag = "cameo-tv:title-section:$key"
        }.also { container.addView(it, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.px(18) }) }
        return Sections(section("trailers"), section("cast"), section("similar"), section("about"))
    }

    fun trailers(section: LinearLayout, title: String, backdrop: String, open: (View) -> Unit) {
        section.removeAllViews()
        section.addView(heading("Trailers"))
        val row = row(section)
        val width = ui.px(300)
        val card = FrameLayout(context).apply {
            tag = "cameo-tv:trailer"
            contentDescription = "Play trailer, $title"
            focusable(this) { open(this) }
            clipChildren = false
            clipToPadding = false
            setPadding(ui.px(6), ui.px(6), ui.px(6), ui.px(6))
        }
        val art = artwork(10)
        val picture = CameoTvArtworkImage(context)
        art.addView(picture, FrameLayout.LayoutParams(-1, -1))
        art.addView(View(context).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(Color.TRANSPARENT, 0xCC000000.toInt()))
        }, FrameLayout.LayoutParams(-1, -1))
        art.addView(label("▶  Trailer", 14, Color.WHITE, 700), FrameLayout.LayoutParams(-2, -2, Gravity.START or Gravity.BOTTOM).apply {
            marginStart = ui.px(14); bottomMargin = ui.px(12)
        })
        card.addView(art, FrameLayout.LayoutParams(-1, (width - ui.px(12)) * 9 / 16))
        if (backdrop.startsWith("https://")) loadImage(picture, backdrop)
        val depth = CameoTvPosterDepth(art, 10, lit)
        card.setOnFocusChangeListener { _, focused -> depth.focus(focused) }
        row.addView(card, LinearLayout.LayoutParams(width, -2))
        section.visibility = View.VISIBLE
    }

    fun cast(section: LinearLayout, people: List<CameoPersonCredit>, open: (CameoPersonCredit) -> Unit) {
        section.removeAllViews()
        if (people.isEmpty()) { section.visibility = View.GONE; return }
        section.addView(heading("Cast & Crew"))
        val row = row(section)
        val displayed = people.distinctBy { it.name to it.role }.take(20)
        val photoCredits = CameoPortraitCredits.action(context, displayed, theme)
        val cells = displayed.map { person ->
            val face = FrameLayout(context).apply {
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; colors = intArrayOf(0xFF8E8E93.toInt(), 0xFF5A5A5F.toInt()) }
                outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: Outline) = outline.setOval(0, 0, view.width, view.height)
                }
                clipToOutline = true
            }
            face.addView(label(CameoTvWhoIsWatching.initials(person.name), 22, Color.WHITE, 700).apply { gravity = Gravity.CENTER },
                FrameLayout.LayoutParams(-1, -1))
            person.portrait?.let { portrait ->
                val photo = CameoTvArtworkImage(context).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
                face.addView(photo, FrameLayout.LayoutParams(-1, -1))
                loadImage(photo, portrait.thumbnailUrl)
            }
            val name = label(person.name, 13, palette.text, 600).apply { gravity = Gravity.CENTER_HORIZONTAL; maxLines = 2 }
            val role = label(when {
                person.role == "director" -> "Director"
                person.character.isNotBlank() -> person.character
                else -> ""
            }, 11, palette.muted, 500).apply { gravity = Gravity.CENTER_HORIZONTAL; maxLines = 1 }
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                tag = "cameo-tv:cast:${person.role}:${person.name}"
                contentDescription = listOf(person.name, role.text.toString()).filter(String::isNotBlank).joinToString(", ")
                clipChildren = false
                clipToPadding = false
                setPadding(0, ui.px(6), 0, ui.px(4))
                focusable(this) { open(person) }
                if (photoCredits != null) nextFocusDownId = photoCredits.id
                addView(face, LinearLayout.LayoutParams(ui.px(92), ui.px(92)))
                addView(name, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.px(9) })
                addView(role, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.px(2) })
                setOnFocusChangeListener { card, focused ->
                    if (focused && photoCredits != null) photoCredits.nextFocusUpId = card.id
                    val zoom = if (focused) 1.1f else 1f
                    face.animate().cancel()
                    if (CameoTvGlassPreferences.motionEnabled(context) && face.isLaidOut)
                        face.animate().scaleX(zoom).scaleY(zoom).translationZ(if (focused) ui.px(8).toFloat() else 0f).setDuration(150L).start()
                    else { face.scaleX = zoom; face.scaleY = zoom }
                    face.foreground = if (focused) GradientDrawable().apply {
                        shape = GradientDrawable.OVAL; setStroke(ui.px(3).coerceAtLeast(2), lit)
                    } else null
                    name.setTextColor(if (focused) Color.WHITE else palette.text)
                }
            }
        }
        cells.forEach { row.addView(it, LinearLayout.LayoutParams(ui.px(124), -2).apply { marginEnd = ui.px(6) }) }
        link(cells)
        if (photoCredits != null) section.addView(photoCredits, LinearLayout.LayoutParams(-2, -2).apply { topMargin = ui.px(6) })
        section.visibility = View.VISIBLE
    }

    fun similar(section: LinearLayout, items: List<MediaItemData>, open: (MediaItemData, ImageView) -> Unit) {
        section.removeAllViews()
        if (items.isEmpty()) { section.visibility = View.GONE; return }
        section.addView(heading("More Like This"))
        val row = row(section)
        val width = ui.px(150)
        val cells = items.map { item ->
            val art = artwork(10)
            art.addView(label(item.title, 14, palette.text, 600).apply {
                gravity = Gravity.CENTER; maxLines = 3; setPadding(ui.px(10), ui.px(10), ui.px(10), ui.px(10))
            }, FrameLayout.LayoutParams(-1, -1))
            val poster = CameoTvArtworkImage(context).apply {
                tag = "cameo-tv:card-art"
                setTag(R.id.cameo_artwork_origin, "tv:title:similar:${item.type}:${item.imdbId}")
            }
            art.addView(poster, FrameLayout.LayoutParams(-1, -1))
            if (item.poster.startsWith("https://")) loadImage(poster, item.poster)
            val caption = label(item.title, 12, palette.text, 600).apply { maxLines = 1; alpha = 0f }
            FrameLayout(context).apply {
                tag = "cameo-tv:similar:${item.type}:${item.imdbId}"
                contentDescription = item.title
                clipChildren = false
                clipToPadding = false
                setPadding(ui.px(6), ui.px(6), ui.px(6), ui.px(6))
                focusable(this) { open(item, poster) }
                addView(art, FrameLayout.LayoutParams(-1, (width - ui.px(12)) * 3 / 2).apply { bottomMargin = ui.px(24) })
                addView(caption, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
                val depth = CameoTvPosterDepth(art, 10, lit)
                setOnFocusChangeListener { _, focused ->
                    depth.focus(focused)
                    caption.animate().cancel()
                    caption.animate().alpha(if (focused) 1f else 0f).setDuration(120L).start()
                }
            }
        }
        cells.forEach { row.addView(it, LinearLayout.LayoutParams(width, -2).apply { marginEnd = ui.px(4) }) }
        link(cells)
        section.visibility = View.VISIBLE
    }

    /** tvOS's About: the plain facts, in two columns. The block takes focus so the remote can scroll to it. */
    fun about(section: LinearLayout, item: MediaItemData, people: List<CameoPersonCredit>) {
        val facts = listOf(
            "Genre" to item.genres.take(3).joinToString(", "),
            "Released" to item.year,
            "Runtime" to item.runtime,
            "IMDb rating" to item.rating.takeIf { it.isNotBlank() }?.let { "$it / 10" }.orEmpty(),
            "Directed by" to people.filter { it.role == "director" }.take(2).joinToString(", ") { it.name },
            "Starring" to people.filter { it.role == "cast" }.take(4).joinToString(", ") { it.name },
        ).filter { it.second.isNotBlank() }
        section.removeAllViews()
        if (facts.isEmpty()) { section.visibility = View.GONE; return }
        section.addView(heading("About"))
        val block = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            tag = "cameo-tv:about"
            contentDescription = facts.joinToString(". ") { "${it.first}: ${it.second}" }
            background = ui.rounded(0x14FFFFFF, 16)
            setPadding(ui.px(20), ui.px(16), ui.px(20), ui.px(14))
            isFocusable = true
            isFocusableInTouchMode = true
            defaultFocusHighlightEnabled = false
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            setOnFocusChangeListener { view, focused ->
                view.foreground = if (focused) ui.rounded(Color.TRANSPARENT, 16, lit).apply { setStroke(ui.px(2).coerceAtLeast(1), lit) } else null
            }
        }
        facts.chunked(2).forEach { pair ->
            val line = LinearLayout(context)
            pair.forEach { (name, value) ->
                line.addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(label(name.uppercase(), 10, palette.muted, 700).apply { letterSpacing = .06f })
                    addView(label(value, 14, palette.text, 500).apply { maxLines = 2 }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = ui.px(4) })
                }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = ui.px(18) })
            }
            if (pair.size == 1) line.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
            block.addView(line, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = ui.px(10) })
        }
        section.addView(block, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = ui.px(24) })
        section.visibility = View.VISIBLE
    }

    private fun heading(value: String) = label(value, 17, palette.text, 700).apply {
        tag = "cameo-tv:section:$value"
        maxLines = 1
        setPadding(0, 0, 0, ui.px(8))
    }

    private fun row(section: LinearLayout): LinearLayout {
        val line = LinearLayout(context).apply { clipChildren = false; clipToPadding = false }
        section.addView(CameoTvRowScroll(context).apply {
            clipChildren = false
            clipToPadding = false
            isFocusable = false
            descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
            addView(line)
        }, LinearLayout.LayoutParams(-1, -2))
        return line
    }

    private fun artwork(radius: Int) = FrameLayout(context).apply {
        background = GradientDrawable().apply { setColor(palette.panel); cornerRadius = ui.px(radius).toFloat() }
        clipToOutline = true
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }

    private fun focusable(view: View, run: () -> Unit) {
        view.isFocusable = true
        view.isFocusableInTouchMode = true
        view.isClickable = true
        view.defaultFocusHighlightEnabled = false
        view.id = View.generateViewId()
        view.setOnClickListener { run() }
    }

    private fun link(cells: List<View>) = cells.forEachIndexed { index, cell ->
        cell.nextFocusLeftId = cells.getOrNull(index - 1)?.id ?: cell.id
        cell.nextFocusRightId = cells.getOrNull(index + 1)?.id ?: cell.id
    }

    private fun label(value: String, size: Int, color: Int, weight: Int) = TextView(context).apply {
        text = value
        setTextColor(color)
        setTextSize(TypedValue.COMPLEX_UNIT_PX, CameoTvTextStyle.size(ui.px(size).toFloat()))
        typeface = ui.font(weight)
        includeFontPadding = false
        ellipsize = TextUtils.TruncateAt.END
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
}
