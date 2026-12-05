package dev.pov.tv

import android.app.Activity
import android.app.Dialog
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.roundToInt

/**
 * tvOS's Control Center, for Cameo: a glass column at the right edge with who is watching (and the other
 * profiles to switch to), what is playing, and the switches people reach for most as a grid of tiles.
 * Back closes it. The column scrolls when it is taller than the screen.
 */
internal class CameoTvQuickPanel(
    private val activity: Activity,
    private val palette: ThemePalette,
    private val font: (Int) -> Typeface,
) {
    data class Toggle(val label: String, val value: String, val key: String, val change: () -> Unit)

    private val scale = activity.resources.displayMetrics.widthPixels / 960f
    private fun px(value: Float) = (value * scale).roundToInt()

    fun show(
        people: List<CameoTvWhoIsWatching.Person>,
        choosePerson: (CameoTvWhoIsWatching.Person) -> Unit,
        nowPlaying: String?,
        returnToVideo: () -> Unit,
        toggles: () -> List<Toggle>,
        openSettings: () -> Unit,
    ): Dialog {
        val dialog = Dialog(activity, android.R.style.Theme_Translucent_NoTitleBar)
        val column = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(22f), px(22f), px(22f), px(20f))
            clipChildren = false
            clipToPadding = false
            tag = "cameo-tv:quick-panel"
        }
        val safeHeight = activity.resources.displayMetrics.heightPixels - px(52f)
        val sheet = object : ScrollView(activity) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
                super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(safeHeight, MeasureSpec.AT_MOST))
        }.apply {
            // A dark frosted sheet: without a live blur the page behind must not read through the tiles.
            background = android.graphics.drawable.LayerDrawable(arrayOf(
                android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = px(30f).toFloat()
                    colors = intArrayOf(0xF7333336.toInt(), 0xF7242427.toInt())
                },
                CameoTvLiquidGlass(activity.resources.displayMetrics.density, CameoTvLiquidGlass.mode(activity),
                    CameoTvLiquidGlass.Kind.PANEL, radiusDp = 30f, animated = false),
            ))
            outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
            clipToOutline = true
            elevation = px(18f).toFloat()
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            isFocusable = false
            addView(column, ViewGroup.LayoutParams(-1, -2))
        }
        val current = people.firstOrNull(CameoTvWhoIsWatching.Person::current)
        column.addView(text("Control Center", 13f, 0xB3FFFFFF.toInt(), 650), LinearLayout.LayoutParams(-1, -2).apply {
            bottomMargin = px(10f)
        })
        // Who is watching: the people row from the profile picker, compact.
        val picker = CameoTvWhoIsWatching(activity, palette, font)
        val row = picker.row(people, { person -> dialog.dismiss(); if (!person.current) choosePerson(person) }, null, compact = true)
        column.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(14f) })
        if (nowPlaying != null) {
            column.addView(text("Now Playing", 13f, 0xB3FFFFFF.toInt(), 650), LinearLayout.LayoutParams(-1, -2).apply {
                bottomMargin = px(6f)
            })
            column.addView(wide(nowPlaying, "Return", "cameo-tv:quick:now-playing") { dialog.dismiss(); returnToVideo() },
                LinearLayout.LayoutParams(-1, px(48f)).apply { bottomMargin = px(12f) })
        }
        val grid = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        fun fill() {
            val focusedKey = (grid.findFocus()?.tag as? String)
            grid.removeAllViews()
            val tiles = toggles().map { toggle ->
                tile(toggle.label, toggle.value, "cameo-tv:quick:${toggle.key}") { toggle.change(); fillLater(grid) }
            } + tile("Settings", "", "cameo-tv:quick:settings") { dialog.dismiss(); openSettings() }
            tiles.chunked(2).forEach { pair ->
                val line = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
                pair.forEachIndexed { index, view ->
                    line.addView(view, LinearLayout.LayoutParams(0, px(54f), 1f).apply { if (index > 0) marginStart = px(8f) })
                }
                if (pair.size == 1) line.addView(View(activity), LinearLayout.LayoutParams(0, px(54f), 1f).apply { marginStart = px(8f) })
                grid.addView(line, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(8f) })
            }
            tiles.forEach { view ->
                view.id = View.generateViewId()
                if (view.tag == focusedKey) view.post { view.requestFocus() }
            }
            tiles.forEachIndexed { index, view ->
                view.nextFocusLeftId = if (index % 2 == 1) tiles[index - 1].id else view.id
                view.nextFocusRightId = tiles.getOrNull(index + 1)?.takeIf { index % 2 == 0 }?.id ?: view.id
                // Down goes to the tile below, or to the last tile when the row below has only one.
                view.nextFocusDownId = (tiles.getOrNull(index + 2) ?: tiles.last().takeIf { tiles.lastIndex / 2 > index / 2 })?.id ?: view.id
                if (index >= 2) view.nextFocusUpId = tiles[index - 2].id
            }
            CameoTvTextStyle.enlarge(grid)
        }
        refill = ::fill
        fill()
        column.addView(grid, LinearLayout.LayoutParams(-1, -2))
        val root = FrameLayout(activity).apply {
            clipChildren = false
            setOnClickListener { dialog.dismiss() }
        }
        // Behind Control Center the page frosts over (a blurred still: this TV cannot blur live), and once it has,
        // the panel itself lets the frost show through, as tvOS's glass does.
        CameoTvFrost.behind(root, activity.window, resting = 0x73000000, darken = 0x59000000) {
            ((sheet.background as? android.graphics.drawable.LayerDrawable)?.getDrawable(0) as? android.graphics.drawable.GradientDrawable)
                ?.colors = intArrayOf(0xC7333336.toInt(), 0xC7242427.toInt())
        }
        root.addView(sheet, FrameLayout.LayoutParams(px(400f), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.END or Gravity.TOP).apply {
            topMargin = px(26f)
            marginEnd = px(36f)
        })
        CameoTvTextStyle.enlarge(column)
        dialog.setContentView(root)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(0))
            setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
            setWindowAnimations(android.R.style.Animation_Toast)
        }
        dialog.setOnKeyListener { _, code, event ->
            if (code == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) { dialog.dismiss(); true } else false
        }
        dialog.setOnShowListener {
            (row.findViewWithTag<View>("cameo-tv:who:${current?.id}") ?: row.getChildAt(0))?.requestFocus()
        }
        dialog.show()
        return dialog
    }

    private var refill: (() -> Unit)? = null
    private fun fillLater(view: View) = view.post { refill?.invoke() }

    private fun surface() = CameoTvLiquidGlass(activity.resources.displayMetrics.density, CameoTvLiquidGlass.mode(activity),
        CameoTvLiquidGlass.Kind.ROW, radiusDp = 14f)

    private fun focusable(view: View, key: String, label: String, value: String, run: () -> Unit) = view.apply {
        isFocusable = true
        isFocusableInTouchMode = true
        isClickable = true
        defaultFocusHighlightEnabled = false
        tag = key
        contentDescription = listOf(label, value).filter(String::isNotBlank).joinToString(", ")
        background = surface()
        setOnClickListener { run() }
    }

    /** A switch tile: its name, and what it is set to under it. */
    private fun tile(label: String, value: String, key: String, run: () -> Unit): View {
        val tile = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPaddingRelative(px(14f), 0, px(10f), 0)
        }
        focusable(tile, key, label, value, run)
        val name = text(label, 13.5f, palette.text, 600)
        val detail = text(value, 12f, palette.muted, 550)
        tile.addView(name, LinearLayout.LayoutParams(-1, -2))
        if (value.isNotEmpty()) tile.addView(detail, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(3f) })
        tile.setOnFocusChangeListener { _, focused ->
            name.setTextColor(if (focused) CameoTvLiquidGlass.LIT_INK else palette.text)
            detail.setTextColor(if (focused) CameoTvLiquidGlass.LIT_INK else palette.muted)
        }
        return tile
    }

    /** A full-width row, for what is playing. */
    private fun wide(label: String, value: String, key: String, run: () -> Unit): View {
        val row = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPaddingRelative(px(16f), 0, px(14f), 0)
        }
        focusable(row, key, label, value, run)
        val name = text(label, 15f, palette.text, 600)
        val detail = text(value, 13f, palette.muted, 550).apply { gravity = Gravity.END }
        row.addView(name, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(detail, LinearLayout.LayoutParams(-2, -2).apply { marginStart = px(10f) })
        row.setOnFocusChangeListener { _, focused ->
            name.setTextColor(if (focused) CameoTvLiquidGlass.LIT_INK else palette.text)
            detail.setTextColor(if (focused) CameoTvLiquidGlass.LIT_INK else palette.muted)
        }
        return row
    }

    private fun text(value: String, size: Float, color: Int, weight: Int) = TextView(activity).apply {
        text = value
        setTextColor(color)
        setTextSize(TypedValue.COMPLEX_UNIT_PX, px(size).toFloat())
        typeface = font(weight)
        includeFontPadding = false
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
    }
}
