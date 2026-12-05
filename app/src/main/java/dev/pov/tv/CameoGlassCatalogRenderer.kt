package dev.pov.tv

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import dev.pov.tv.data.MediaItemData
import kotlin.math.roundToInt

/** Keeps glass in the filter chrome while artwork and captions remain crisp and unobstructed. */
internal class CameoGlassCatalogRenderer(
    private val context: Context,
    theme: MobileCameoTheme,
    private val loadImage: (ImageView, String) -> Unit,
    /** Lets a poster's picture go when its row is far from the screen. Without it every picture is kept. */
    private val releaseImage: ((ImageView) -> Unit)? = null,
) {
    data class Control(
        val label: String,
        val description: String = label,
        val selected: Boolean = false,
        val icon: Int? = null,
        val open: () -> Unit,
    )

    data class Tile(
        val item: MediaItemData,
        val tag: String = "media:${item.type}:${item.imdbId.ifBlank { item.title }}",
        val caption: String = item.year,
        val open: (ImageView) -> Unit,
    )

    private val palette = theme.palette
    private val chrome = CameoGlassChrome(context, theme.design)
    private val density = context.resources.displayMetrics.density
    private val type = ConceptUi(context, theme.foundation)
    private val radius = if (theme == MobileCameoTheme.VELVET_HOUSE) 7 else 12
    private fun dp(value: Int) = (value * density).roundToInt()

    private companion object {
        /** Where each segmented control's plate last stood, by its options, so it can glide from there. */
        val lastChoice = HashMap<String, Int>()
        /** The choices a finger carried the glass to: the page drawn next takes the lens over where it was let go. */
        val carriedChoice = HashSet<String>()
    }

    fun controls(host: LinearLayout, controls: List<Control>) {
        val segmented = controls.any { it.selected }
        val compact = !segmented && controls.size == 1
        // To Apple's iOS 27 kit: a choice between views is its large segmented control (a glass capsule track 50
        // points tall, the chosen option on white at 27%); a lone action is its medium bordered button.
        val controlRadius = CameoPhoneKit.SEGMENTED_LARGE / 2
        // A choice between views has the glass selection: one plate under the chosen option that glides to the
        // next one as a lens. The page is drawn again when the choice changes, so the plate starts where it stood.
        val bar = CameoLensLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            if (segmented) {
                background = chrome.frostedSurface(controlRadius)
                setPaddingRelative(0, 0, 0, 0)
                glassPlate(CameoPhoneKit.SEGMENT_SELECTED, insetAcross = 2f, insetAlong = 2f, grow = 0f)
            }
        }
        if (segmented) {
            val family = controls.joinToString("|") { it.label }
            val now = controls.indexOfFirst { it.selected }
            val before = lastChoice[family]
            lastChoice[family] = now
            bar.ink = { index, near ->
                (bar.getChildAt(index) as? TextView)?.let { label ->
                    val face = CameoPhoneKit.font(context, if (near >= .5f) 600 else 500)
                    if (label.typeface !== face) label.typeface = face
                }
            }
            bar.carries = true
            bar.onCarried = { index ->
                lastChoice[family] = index
                carriedChoice += family
            }
            if (carriedChoice.remove(family) && before == now) {
                // A finger let the lens go on this option: it settles flat here.
                bar.raise(now)
                androidx.core.view.OneShotPreDrawListener.add(bar) { bar.select(now, animate = true) }
            } else if (before != null && before != now && before in controls.indices) {
                bar.select(before, animate = false)
                androidx.core.view.OneShotPreDrawListener.add(bar) { bar.select(now, animate = true) }
            } else bar.select(now, animate = false)
        }
        controls.forEach { control ->
            val ink = if (segmented) CameoPhoneKit.VIBRANT else palette.accent
            val fill = when {
                // The chosen option's plate is drawn by the bar itself.
                segmented -> Color.TRANSPARENT
                else -> CameoPhoneKit.FILL_TERTIARY
            }
            val label = label(control.label, 13f, ink, if (control.selected) 600 else 500).apply {
                if (segmented) CameoPhoneKit.apply(this, CameoPhoneKit.SEGMENT_LABEL, weight = if (control.selected) 600 else 500)
                else CameoPhoneKit.apply(this, CameoPhoneKit.SUBHEADLINE)
                gravity = Gravity.CENTER_VERTICAL or (if (control.icon != null) Gravity.START else Gravity.CENTER_HORIZONTAL)
                val sideInset = if (segmented) dp(2) else 0
                val edge = if (segmented) dp(2) else dp(7)
                background = InsetDrawable(
                    RippleDrawable(ColorStateList.valueOf(0x26FFFFFF),
                        shape(fill, controlRadius), shape(Color.WHITE, controlRadius)),
                    sideInset, edge, sideInset, edge,
                )
                minHeight = dp(if (segmented) CameoPhoneKit.SEGMENTED_LARGE else 48)
                setPaddingRelative(dp(14), dp(8), dp(14), dp(8))
                control.icon?.let { resource ->
                    setCompoundDrawablesRelativeWithIntrinsicBounds(
                        context.getDrawable(resource)?.mutate()?.apply { setTint(ink) }, null, null, null,
                    )
                    compoundDrawablePadding = dp(7)
                }
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
                contentDescription = control.description
                isSelected = control.selected
                isClickable = true
                isFocusable = true
                setOnFocusChangeListener { view, focused ->
                    view.foreground = if (focused) InsetDrawable(
                        shape(Color.TRANSPARENT, controlRadius).apply { setStroke(dp(2), palette.text) }, dp(2),
                    ) else null
                }
                // The chosen option of a segmented control is pressed again: nothing changes, as on iOS.
                setOnClickListener { if (!(segmented && control.selected)) control.open() }
            }
            bar.addView(label, LinearLayout.LayoutParams(if (compact) -2 else 0, -2, if (compact) 0f else 1f).apply {
                if (!segmented && bar.childCount > 0) marginStart = dp(8)
            })
        }
        host.addView(bar, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = dp(3)
            bottomMargin = dp(5)
        })
    }

    private class Measure(val columns: Int, val gap: Int, val posterHeight: Int)

    /** Posters across the page: three on a phone, more on a foldable's wider screens. */
    private fun measure(host: LinearLayout): Measure {
        val displayWidth = context.resources.configuration.screenWidthDp.takeIf { it > 0 }
            ?.let(::dp) ?: context.resources.displayMetrics.widthPixels
        val available = (host.width.takeIf { it > 0 } ?: displayWidth) - host.paddingStart - host.paddingEnd
        val columns = when {
            // An unfolded foldable held sideways, or a tablet, has room for more than four.
            available >= dp(1000) -> 6
            available >= dp(840) -> 5
            available >= dp(720) -> 4
            available >= dp(320) -> 3
            else -> 2
        }
        val gap = dp(12)
        val posterWidth = ((available - gap * (columns - 1)) / columns).coerceAtLeast(dp(48))
        return Measure(columns, gap, (posterWidth * 1.5f).roundToInt())
    }

    private fun blank() = View(context).apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }

    fun grid(host: LinearLayout, tiles: List<Tile>) {
        val measure = measure(host)
        tiles.chunked(measure.columns).forEach { group ->
            val row = LinearLayout(context)
            repeat(measure.columns) { index ->
                val view = group.getOrNull(index)?.let { card(it, measure.posterHeight) } ?: blank()
                row.addView(view, LinearLayout.LayoutParams(0, -2, 1f).apply {
                    if (index > 0) marginStart = measure.gap
                })
            }
            host.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        }
    }

    /** A grid that goes on as its page is scrolled. */
    fun endless(host: LinearLayout) = Endless(host)

    /**
     * Rows of posters added at the end as more titles arrive. Only the rows within a screen of what is shown hold
     * their pictures, so a list of thousands of titles costs no more memory than a few screens of them.
     */
    inner class Endless internal constructor(host: LinearLayout) {
        private inner class Row(val view: LinearLayout) {
            val posters = mutableListOf<Pair<ImageView, String>>()
            var lit = false
        }

        val view = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            tag = "mobile:catalog:endless"
        }
        private val measure = measure(host)
        private val rows = mutableListOf<Row>()
        /** How many titles the grid holds. */
        var count = 0
            private set

        init { host.addView(view, LinearLayout.LayoutParams(-1, -2)) }

        fun append(tiles: List<Tile>) {
            var next = 0
            fun fill(row: Row) {
                while (row.posters.size < measure.columns && next < tiles.size) {
                    val column = row.posters.size
                    val params = row.view.getChildAt(column).layoutParams
                    row.view.removeViewAt(column)
                    row.view.addView(card(tiles[next++], measure.posterHeight) { poster, address ->
                        row.posters += poster to address
                        if (row.lit) loadImage(poster, address)
                    }, column, params)
                    count++
                }
            }
            rows.lastOrNull()?.let(::fill)
            while (next < tiles.size) {
                val row = Row(LinearLayout(context))
                repeat(measure.columns) { column ->
                    row.view.addView(blank(), LinearLayout.LayoutParams(0, -2, 1f).apply {
                        if (column > 0) marginStart = measure.gap
                    })
                }
                view.addView(row.view, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
                rows += row
                fill(row)
            }
        }

        private val waiting = ArrayDeque<Tile>()
        /** Titles have arrived that are still to be given their rows. */
        val busy get() = waiting.isNotEmpty()
        private var afterEach: () -> Unit = {}
        private val pump = object : Runnable {
            override fun run() {
                if (!view.isAttachedToWindow) { waiting.clear(); return }
                val batch = ArrayList<Tile>()
                repeat(minOf(waiting.size, measure.columns * 2)) { batch += waiting.removeFirst() }
                append(batch)
                afterEach()
                if (waiting.isNotEmpty()) view.postOnAnimation(this)
            }
        }

        /**
         * Adds titles two rows a frame, so a list that is being flung does not stop while a hundred cards are made.
         * [each] runs after every frame's rows.
         */
        fun appendGradually(tiles: List<Tile>, each: () -> Unit) {
            val idle = waiting.isEmpty()
            waiting.addAll(tiles)
            afterEach = each
            if (idle && waiting.isNotEmpty()) pump.run()
        }

        /**
         * Tells the grid which part of it is on screen, from [top] to [bottom] in its own coordinates. Rows within
         * a screen of that hold their pictures; the others let them go until they come near again.
         */
        fun window(top: Int, bottom: Int) {
            val reach = (bottom - top).coerceAtLeast(1)
            rows.forEach { row ->
                val near = row.view.bottom > top - reach && row.view.top < bottom + reach
                if (near == row.lit) return@forEach
                row.lit = near
                row.posters.forEach { (poster, address) ->
                    if (near) loadImage(poster, address) else releaseImage?.invoke(poster)
                }
            }
        }
    }

    private fun card(tile: Tile, posterHeight: Int, deferred: ((ImageView, String) -> Unit)? = null): View {
        val item = tile.item
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            tag = tile.tag
            contentDescription = listOf(item.title, tile.caption).filter(String::isNotBlank).joinToString(", ")
            isFocusable = true
            isClickable = true
            foreground = ripple(radius)
            setOnFocusChangeListener { view, focused ->
                view.foreground = if (focused) FocusRingDrawable(palette.accent, dp(radius).toFloat(), true, density)
                else ripple(radius)
            }
        }
        // Two by three, however wide its column turns out to be.
        val poster = object : ImageView(context) {
            override fun onMeasure(widthSpec: Int, heightSpec: Int) {
                val width = MeasureSpec.getSize(widthSpec)
                if (MeasureSpec.getMode(widthSpec) == MeasureSpec.EXACTLY && width > 0) setMeasuredDimension(width, (width * 1.5f).roundToInt())
                else super.onMeasure(widthSpec, heightSpec)
            }
        }.apply {
            setTag(R.id.cameo_artwork_origin, tile.tag)
            background = shape(palette.panel, radius)
            clipToOutline = true
            scaleType = ImageView.ScaleType.CENTER_CROP
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        card.setOnClickListener { tile.open(poster) }
        val posterAddress = item.poster.ifBlank {
            if (item.imdbId.matches(Regex("tt[0-9]+")))
                "https://images.metahub.space/poster/medium/${item.imdbId}/img"
            else item.background
        }
        if (deferred != null) deferred(poster, posterAddress) else loadImage(poster, posterAddress)
        card.addView(poster, LinearLayout.LayoutParams(-1, posterHeight))
        card.addView(label(item.title, 14f, palette.text, 600).apply {
            // The kit's Subheadline, emphasized; the caption under it is its Footnote, straight after the title.
            CameoPhoneKit.apply(this, CameoPhoneKit.SUBHEADLINE, emphasized = true)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        if (tile.caption.isNotBlank()) card.addView(label(tile.caption, 12f, palette.muted, 400).apply {
            CameoPhoneKit.apply(this, CameoPhoneKit.FOOTNOTE)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(2) })
        return card
    }

    private fun label(value: String, size: Float, color: Int, weight: Int) = TextView(context).apply {
        text = value
        textSize = size
        setTextColor(color)
        typeface = type.font(weight)
        includeFontPadding = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun shape(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }

    private fun ripple(radius: Int) = RippleDrawable(
        ColorStateList.valueOf(0x26FFFFFF), null, shape(Color.WHITE, radius),
    )
}
