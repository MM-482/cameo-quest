package dev.pov.tv

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.FocusFinder
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.pov.tv.data.SourceItem
import java.security.MessageDigest
import kotlin.math.roundToInt

/** A vertical choice list has one remote target per card, irrespective of text length or geometry. */
internal class TvChoiceList(context: Context) : LinearLayout(context) {
    init {
        orientation = VERTICAL
        isFocusable = false
        descendantFocusability = FOCUS_AFTER_DESCENDANTS
        clipChildren = false
        clipToPadding = false
    }

    fun addChoice(row: TvChoiceRow) {
        if (row.id == View.NO_ID) row.id = View.generateViewId()
        val previous = (0 until childCount).map(::getChildAt).lastOrNull { it.isFocusable }
        previous?.nextFocusDownId = row.id
        row.nextFocusUpId = previous?.id ?: View.NO_ID
        addView(row, LayoutParams(-1, row.cardHeight).apply { bottomMargin = row.gap })
    }

    companion object {
        /**
         * Enter/leave a vertical list by reading order, as well as moving between its rows.
         * API 26 FocusFinder's int distance score overflows for tall lists and can select
         * a far-offscreen row when Down is pressed on the action immediately above them.
         */
        fun findNext(root: ViewGroup, focused: View, direction: Int): View? {
            val grid = focused.parent as? CameoTvCatalogGrid
            grid?.neighbor(focused, direction)?.takeIf(::eligible)?.let { return it }
            val vertical = direction == View.FOCUS_UP || direction == View.FOCUS_DOWN
            if (vertical) {
                nextFrom(focused, direction)?.let { return it }
                val leaves = focusableLeaves(root)
                val index = leaves.indexOf(focused)
                if (index >= 0) {
                    val adjacent = leaves.getOrNull(index + if (direction == View.FOCUS_DOWN) 1 else -1)
                    if (focused.parent is TvChoiceList || adjacent?.parent is TvChoiceList) return adjacent
                }
            }
            val candidate = FocusFinder.getInstance().findNextFocus(root, focused, direction)
            // An entry from a horizontal action row must also enter at the list boundary,
            // regardless of which distant child the platform's geometry search selected.
            val list = candidate?.parent as? TvChoiceList
            if (vertical && list != null && focused.parent !== list) {
                val rows = (0 until list.childCount).map(list::getChildAt).filter(::eligible)
                return if (direction == View.FOCUS_DOWN) rows.firstOrNull() else rows.lastOrNull()
            }
            return candidate
        }

        private fun eligible(view: View) = view.isShown && view.isEnabled && view.isFocusable
        private fun focusableLeaves(root: ViewGroup): List<View> {
            val leaves = mutableListOf<View>()
            fun collect(view: View) {
                if (view !== root && eligible(view)) leaves += view
                if (view is ViewGroup && view.descendantFocusability != FOCUS_BLOCK_DESCENDANTS)
                    for (index in 0 until view.childCount) collect(view.getChildAt(index))
            }
            collect(root)
            return leaves
        }

        /** Shared by normal navigation and the mini player's edge detection. */
        fun nextFrom(focused: View, direction: Int): View? {
            if (direction != View.FOCUS_UP && direction != View.FOCUS_DOWN) return null
            val list = focused.parent as? TvChoiceList ?: return null
            val index = list.indexOfChild(focused)
            val step = if (direction == View.FOCUS_DOWN) 1 else -1
            var candidate = index + step
            while (candidate in 0 until list.childCount) {
                val row = list.getChildAt(candidate)
                if (row.isShown && row.isEnabled && row.isFocusable) return row
                candidate += step
            }
            return null
        }
    }
}

/** The card owns focus; bounded, non-interactive text cannot scroll itself or intercept the D-pad. */
internal class TvChoiceRow(
    context: Context,
    key: String,
    title: String,
    detail: String = "",
    eyebrow: String = "",
    palette: ThemePalette = ThemeSpec.CINEMATIC.palette,
    action: () -> Unit,
) : FrameLayout(context) {
    private fun px(value: Int) = (value * if(CameoDevice.isTelevision(context))resources.displayMetrics.widthPixels/960f else resources.displayMetrics.density).roundToInt().coerceAtLeast(1)
    val cardHeight = px(if (eyebrow.isBlank()) 79 else 101)
    val gap = px(9)

    init {
        tag = key
        contentDescription = listOf(eyebrow, title, detail).filter(String::isNotBlank).joinToString(". ")
        isFocusable = true
        isFocusableInTouchMode = CameoDevice.isTelevision(context)
        isClickable = true
        descendantFocusability = FOCUS_BLOCK_DESCENDANTS
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(15), px(10), px(15), px(10))
            isFocusable = false
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        val labels = mutableListOf<Pair<TextView, Int>>()
        fun label(value: String, size: Int, lines: Int, bold: Boolean, unfocusedInk: Int): TextView = TextView(context).apply {
            text = value
            setTextSize(TypedValue.COMPLEX_UNIT_PX, px(size).toFloat())
            typeface = Typeface.create("sans-serif", if (bold) Typeface.BOLD else Typeface.NORMAL)
            includeFontPadding = false
            maxLines = lines
            ellipsize = TextUtils.TruncateAt.END
            isFocusable = false
            isClickable = false
            isLongClickable = false
            setTextIsSelectable(false)
            movementMethod = null
            setHorizontallyScrolling(false)
            labels += this to unfocusedInk
        }
        if (eyebrow.isNotBlank()) column.addView(label(eyebrow, 10, 1, true, palette.muted), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(5) })
        column.addView(label(title, 14, 2, true, palette.text), LinearLayout.LayoutParams(-1, -2))
        if (detail.isNotBlank()) column.addView(label(detail, 11, 1, false, palette.muted), LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(5) })
        addView(column, LayoutParams(-1, -1))
        val television = CameoDevice.isTelevision(context)
        // tvOS shows what a version offers as small badges beside it: 4K, Dolby Vision, Atmos, its size.
        val badges = if (television) CameoSourceBadges.of("$title $detail") else emptyList()
        val chips = badges.map { badge ->
            TextView(context).apply {
                text = badge.uppercase(java.util.Locale.ROOT)
                setTextSize(TypedValue.COMPLEX_UNIT_PX, px(9).toFloat())
                typeface = Typeface.create("sans-serif", Typeface.BOLD)
                letterSpacing = .04f
                includeFontPadding = false
                gravity = Gravity.CENTER
                maxLines = 1
                setPadding(px(6), 0, px(6), 0)
            }
        }
        if (chips.isNotEmpty()) {
            val strip = LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL or Gravity.END
                isFocusable = false
                importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            chips.forEach { chip -> strip.addView(chip, LinearLayout.LayoutParams(-2, px(18)).apply { marginStart = px(5) }) }
            addView(strip, LayoutParams(-2, -2, Gravity.END or Gravity.CENTER_VERTICAL).apply { marginEnd = px(15) })
            column.setPaddingRelative(px(15), px(10), px(16 + 64 * minOf(chips.size, 4)), px(10))
        }
        // Black and white give equal contrast on an opaque background at luminance 0.179.
        val focusedInk = if (Color.luminance(palette.accent) >= .179f) Color.BLACK else Color.WHITE
        fun paint(focused: Boolean) {
            if (television) {
                // tvOS: clear glass at rest, a lit white plate under focus, and the same lift as every control.
                background = GradientDrawable().apply {
                    setColor(if (focused) 0xFFF5F5F7.toInt() else 0x1AFFFFFF)
                    cornerRadius = px(14).toFloat()
                    if (!focused) setStroke(px(1), 0x24FFFFFF)
                }
                foreground = null
                labels.forEach { (label, unfocusedInk) -> label.setTextColor(if (focused) 0xFF1C1C1E.toInt() else unfocusedInk) }
                chips.forEach { chip ->
                    chip.setTextColor(if (focused) 0xFF3A3A3C.toInt() else 0xD9FFFFFF.toInt())
                    chip.background = GradientDrawable().apply {
                        cornerRadius = px(4).toFloat()
                        setStroke(px(1), if (focused) 0x993A3A3C.toInt() else 0x8CFFFFFF.toInt())
                    }
                }
                // Full-width cards rise on their shadow without growing: growing would push past the page edge.
                animate().cancel()
                if (isLaidOut && CameoTvGlassPreferences.motionEnabled(context))
                    animate().translationZ(if (focused) px(6).toFloat() else 0f).setDuration(160L).start()
                else translationZ = if (focused) px(6).toFloat() else 0f
                return
            }
            background = GradientDrawable().apply {
                setColor(if (focused) palette.accent else palette.panel)
                cornerRadius = px(7).toFloat()
            }
            foreground = FocusRingDrawable(if (focused) palette.accent else palette.border,
                px(7).toFloat(), focused, px(if (focused) 2 else 1).toFloat())
            labels.forEach { (label, unfocusedInk) -> label.setTextColor(if (focused) focusedInk else unfocusedInk) }
        }
        setOnFocusChangeListener { _, focused -> paint(focused) }
        setOnClickListener { action() }
        paint(false)
    }
}

/** Keys preserve a chosen version across Back/rebuilds without exposing signed stream URLs in tags. */
internal object TvChoiceKeys {
    fun source(source: SourceItem): String {
        val identity = when {
            source.directUrl.isNotBlank() -> listOf("direct", source.directUrl)
            source.infoHash.isNotBlank() -> listOf("torrent", source.infoHash.lowercase(java.util.Locale.ROOT), source.fileIndex?.toString().orEmpty())
            else -> listOf("source", source.provider, source.title, source.detail)
        }.joinToString("\u0000")
        val digest = MessageDigest.getInstance("SHA-256").digest(identity.toByteArray(Charsets.UTF_8))
        return "source:" + digest.joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }
    fun folder(kind: String, folderId: Long) = "folder:$kind:$folderId"
    fun file(kind: String, folderId: Long, fileId: Long) = "file:$kind:$folderId:$fileId"
}
