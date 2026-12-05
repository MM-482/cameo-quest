package dev.pov.tv

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.net.URL
import java.util.concurrent.Executors
import javax.net.ssl.HttpsURLConnection
import kotlin.math.roundToInt

/**
 * tvOS's player tabs as one panel: choosing Info, InSight, Episodes or Chapters opens a glass panel just above
 * the playback controls, and moving across the tabs changes what it shows, while the video keeps playing.
 * The panel only arranges content; the player fills it for each tab.
 */
internal class CameoTvPlayerPanel(private val root: FrameLayout, private val dock: View) {
    private val context = root.context
    private val scale = context.resources.displayMetrics.widthPixels / 960f
    fun px(value: Float) = (value * scale).roundToInt()
    private val main = Handler(Looper.getMainLooper())
    private var revision = 0

    /** The tab whose content is showing, or View.NO_ID. */
    var tab: Int = View.NO_ID
        private set
    /** Back inside the content (for example InSight's "Also with" row); true when it handled Back. */
    var back: (() -> Boolean)? = null
    private var closing: (() -> Unit)? = null

    val content = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        clipChildren = false
        clipToPadding = false
    }
    private val title = text("", 15f, 0xD9FFFFFF.toInt(), 700)
    private val sheet = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        tag = "cameo-tv:player-panel"
        // The kit's panel: its material, with 24 point corners.
        background = GradientDrawable().apply { setColor(CameoTvKit.MATERIAL); cornerRadius = px(12f).toFloat() }
        setPadding(px(24f), px(16f), px(24f), px(16f))
        clipChildren = false
        clipToPadding = false
        addView(title, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(10f) })
        addView(content, LinearLayout.LayoutParams(-1, -2))
    }

    val showing: Boolean get() = sheet.parent != null && sheet.isShown
    val hasFocus: Boolean get() = showing && sheet.hasFocus()

    /** The panel is still showing this tab's content (for replies that arrive later). */
    fun live(ticket: Int) = ticket == revision && sheet.parent != null

    /** Shows [label]'s content for [tabId]; returns a ticket that later replies check with [live]. */
    fun open(tabId: Int, label: String, onClose: (() -> Unit)? = null): Int {
        closing?.invoke()
        closing = onClose
        back = null
        tab = tabId
        revision++
        title.text = label
        // The kit's Info tab has no heading of its own: the focused tab names it.
        title.visibility = if (label.isBlank()) View.GONE else View.VISIBLE
        content.removeAllViews()
        if (sheet.parent == null) {
            root.addView(sheet, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply {
                leftMargin = px(40f); rightMargin = px(40f)
            })
            sheet.alpha = 0f
            sheet.translationY = px(12f).toFloat()
            if (CameoTvGlassPreferences.motionEnabled(context)) sheet.animate().alpha(1f).translationY(0f).setDuration(200L).start()
            else { sheet.alpha = 1f; sheet.translationY = 0f }
        }
        place()
        return revision
    }

    /** Keeps the panel just above the controls, whatever their height. */
    fun place() {
        val params = sheet.layoutParams as? FrameLayout.LayoutParams ?: return
        val above = (root.height - controlsTop()).takeIf { dock.isLaidOut && root.height > 0 } ?: px(170f)
        val margin = above + px(10f)
        if (params.bottomMargin != margin) sheet.layoutParams = params.apply { bottomMargin = margin }
    }

    /** Where the controls themselves begin: the shade behind them reaches higher than their first row. */
    private fun controlsTop(): Int {
        val group = dock as? ViewGroup ?: return dock.top
        val first = (0 until group.childCount).map(group::getChildAt)
            .filter { it.visibility == View.VISIBLE && it.height > 0 }.minOfOrNull { it.top }
        return dock.top + (first ?: 0)
    }

    fun close() {
        closing?.invoke()
        closing = null
        back = null
        tab = View.NO_ID
        revision++
        content.removeAllViews()
        (sheet.parent as? ViewGroup)?.removeView(sheet)
    }

    /** The first thing in the panel the remote can land on. */
    fun firstFocusable(): View? = ArrayList<View>().also { content.addFocusables(it, View.FOCUS_DOWN) }.firstOrNull()

    /** A sideways row for cards, scrolled smoothly by the remote. */
    fun row(): LinearLayout {
        val line = LinearLayout(context).apply { clipChildren = false; clipToPadding = false }
        content.addView(CameoTvRowScroll(context).apply {
            clipChildren = false
            clipToPadding = false
            isFocusable = false
            descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
            addView(line)
        }, LinearLayout.LayoutParams(-1, -2))
        return line
    }

    fun note(value: String) = text(value, 14f, 0xB3FFFFFF.toInt(), 500).also { content.addView(it) }

    /** A focusable capsule button in the panel's style. */
    fun button(label: String, run: () -> Unit): TextView = text(label, 14f, Color.WHITE, 600).apply {
        gravity = Gravity.CENTER
        setPadding(px(18f), 0, px(18f), 0)
        isFocusable = true
        isFocusableInTouchMode = true
        isClickable = true
        defaultFocusHighlightEnabled = false
        id = View.generateViewId()
        background = capsule(0x33FFFFFF)
        setOnFocusChangeListener { view, focused ->
            (view as TextView).setTextColor(if (focused) 0xFF1C1C1E.toInt() else Color.WHITE)
            view.background = capsule(if (focused) 0xFFF5F5F7.toInt() else 0x33FFFFFF)
        }
        setOnClickListener { run() }
    }

    /**
     * The Info tab's button in Apple's tvOS kit: a rounded plate 66 points tall, dark at rest and white under
     * focus, growing from 360 to 390 points wide. [play] sets a play mark before the label.
     */
    fun plate(label: String, play: Boolean = false, run: () -> Unit): TextView = text(if (play) "\u25B6\uFE0E  $label" else label, 15.5f, Color.WHITE, 700).apply {
        tag = "cameo-tv:player-plate:$label"
        contentDescription = label
        gravity = Gravity.CENTER
        maxLines = 1
        setPadding(px(6f), 0, px(6f), 0)
        isFocusable = true
        isFocusableInTouchMode = true
        isClickable = true
        defaultFocusHighlightEnabled = false
        id = View.generateViewId()
        fun surface(color: Int) = GradientDrawable().apply { setColor(color); cornerRadius = px(6f).toFloat() }
        // The kit's button: its material at rest, white at 90% with black type under focus.
        background = surface(CameoTvKit.MATERIAL)
        setOnFocusChangeListener { view, focused ->
            (view as TextView).setTextColor(if (focused) CameoTvKit.INK else Color.WHITE)
            view.background = surface(if (focused) CameoTvKit.PLATE else CameoTvKit.MATERIAL)
            val zoom = if (focused) 390f / 360f else 1f
            view.animate().cancel()
            if (view.isLaidOut && CameoTvGlassPreferences.motionEnabled(context))
                view.animate().scaleX(zoom).scaleY(zoom).translationZ(if (focused) px(5f).toFloat() else 0f).setDuration(150L).start()
            else { view.scaleX = zoom; view.scaleY = zoom; view.translationZ = if (focused) px(5f).toFloat() else 0f }
        }
        setOnClickListener { run() }
    }

    /** The Info tab's views that are filled in later: the still, the title, the description and the line of facts. */
    class Info(val still: ImageView, val name: TextView, val about: TextView, val facts: TextView, val primary: TextView, val secondary: TextView)

    /**
     * tvOS's Info tab, to the measure of Apple's tvOS design kit: a 16:9 still (368 by 207 points) at the left of
     * the panel, then the title, up to three lines about it and one line of facts ending in the badges, and at the
     * right two stacked buttons 360 points wide and 66 tall.
     */
    fun info(title: String, facts: String, badges: List<String>, primaryLabel: String, onPrimary: () -> Unit,
        secondaryLabel: String, onSecondary: () -> Unit): Info {
        val line = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL; clipChildren = false; clipToPadding = false }
        val still = ImageView(context).apply {
            tag = "cameo-tv:player-info-still"
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = GradientDrawable().apply { setColor(0xFF2C2C2E.toInt()); cornerRadius = px(6f).toFloat() }
            clipToOutline = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val name = text(title, 15.5f, Color.WHITE, 700).apply { tag = "cameo-tv:player-info-title"; maxLines = 1 }
        val about = text("", 12.5f, 0x80FFFFFF.toInt(), 500).apply {
            tag = "cameo-tv:player-info-about"
            maxLines = 3
            // 25 points on a 32 point line.
            androidx.core.widget.TextViewCompat.setLineHeight(this, CameoTvTextStyle.size(px(16f).toFloat()).toInt())
            visibility = View.GONE
        }
        val factLine = text(facts, 12.5f, Color.WHITE, 500).apply { tag = "cameo-tv:player-info-facts"; maxLines = 1 }
        val foot = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        foot.addView(factLine, LinearLayout.LayoutParams(-2, -2))
        if (badges.isNotEmpty()) {
            val strip = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL; tag = "cameo-tv:player-badges" }
            badges.forEachIndexed { index, badge ->
                strip.addView(text(badge, 9f, 0xE6FFFFFF.toInt(), 700).apply {
                    letterSpacing = .04f
                    gravity = Gravity.CENTER
                    maxLines = 1
                    setPadding(px(5f), 0, px(5f), 0)
                    background = GradientDrawable().apply {
                        cornerRadius = px(3f).toFloat()
                        setStroke(px(1f).coerceAtLeast(1), 0xA6FFFFFF.toInt())
                    }
                    contentDescription = when (badge) { "CC" -> "Subtitles available"; "HD" -> "High definition"; else -> badge }
                }, LinearLayout.LayoutParams(-2, px(12f)).apply { if (index > 0) marginStart = px(5f) })
            }
            foot.addView(strip, LinearLayout.LayoutParams(-2, -2).apply { marginStart = px(9f) })
            // The badges always show whole; a long line of facts gives way to them.
            foot.addOnLayoutChangeListener { _, left, _, right, _, _, _, _, _ ->
                val free = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
                strip.measure(free, free)
                val room = (right - left - strip.measuredWidth - px(9f)).coerceAtLeast(px(40f))
                if (factLine.maxWidth != room) { factLine.maxWidth = room; foot.post { foot.requestLayout() } }
            }
        }
        val copy = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(name)
            addView(about, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(3f) })
            addView(foot, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(7f) })
        }
        val primary = plate(primaryLabel, play = true, run = onPrimary)
        val secondary = plate(secondaryLabel, run = onSecondary)
        val buttons = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            addView(primary, LinearLayout.LayoutParams(-1, px(33f)))
            addView(secondary, LinearLayout.LayoutParams(-1, px(33f)).apply { topMargin = px(14f) })
        }
        primary.nextFocusDownId = secondary.id; secondary.nextFocusUpId = primary.id
        listOf(primary, secondary).forEach { it.nextFocusLeftId = it.id; it.nextFocusRightId = it.id }
        line.addView(still, LinearLayout.LayoutParams(px(184f), px(103.5f)))
        line.addView(copy, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = px(20f); marginEnd = px(28f) })
        line.addView(buttons, LinearLayout.LayoutParams(px(180f), -2).apply { marginEnd = px(8f) })
        // The still sits 20 points inside the panel's edge, as in the kit (the panel pads its other tabs more).
        content.addView(line, LinearLayout.LayoutParams(-1, -2).apply {
            marginStart = -px(14f); marginEnd = -px(6f); topMargin = -px(6f); bottomMargin = -px(6f)
        })
        return Info(still, name, about, factLine, primary, secondary)
    }

    /** A 16:9 picture card with a title and a quiet line, for episodes and chapters. */
    fun card(key: String, picture: String?, heading: String, detail: String, active: Boolean, width: Float, run: () -> Unit): Pair<View, ImageView> {
        val art = FrameLayout(context).apply {
            background = GradientDrawable().apply { setColor(0xFF2C2C2E.toInt()); cornerRadius = px(9f).toFloat() }
            clipToOutline = true
        }
        val still = CameoTvArtworkImage(context)
        art.addView(still, FrameLayout.LayoutParams(-1, -1))
        if (active) art.addView(text("NOW PLAYING", 9f, 0xFF1C1C1E.toInt(), 700).apply {
            setPadding(px(7f), px(3f), px(7f), px(3f))
            background = capsule(0xF2F5F5F7.toInt())
        }, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply { topMargin = px(7f); leftMargin = px(7f) })
        if (picture != null && picture.startsWith("https://")) load(still, picture)
        val name = text(heading, 13f, Color.WHITE, 600)
        val line = text(detail, 11f, 0xB3FFFFFF.toInt(), 500)
        val cell = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            tag = key
            contentDescription = listOf(heading, detail, if (active) "now playing" else "").filter(String::isNotBlank).joinToString(", ")
            isFocusable = true
            isFocusableInTouchMode = true
            isClickable = true
            defaultFocusHighlightEnabled = false
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            id = View.generateViewId()
            clipChildren = false
            clipToPadding = false
            setPadding(px(5f), px(5f), px(5f), px(5f))
            addView(art, LinearLayout.LayoutParams(-1, (px(width - 10f) * 9f / 16f).roundToInt()))
            addView(name, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(7f) })
            if (detail.isNotBlank()) addView(line, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(2f) })
            val depth = CameoTvPosterDepth(art, 9, 0xFFF5F5F7.toInt())
            setOnFocusChangeListener { _, focused -> depth.focus(focused) }
            setOnClickListener { run() }
        }
        return cell to still
    }

    fun link(cells: List<View>) = cells.forEachIndexed { index, cell ->
        cell.nextFocusLeftId = cells.getOrNull(index - 1)?.id ?: cell.id
        cell.nextFocusRightId = cells.getOrNull(index + 1)?.id ?: cell.id
    }

    fun text(value: String, size: Float, color: Int, weight: Int) = TextView(context).apply {
        text = value
        setTextColor(color)
        setTextSize(TypedValue.COMPLEX_UNIT_PX, CameoTvTextStyle.size(px(size).toFloat()))
        typeface = CameoTvPlayerChrome.typeface(context, weight)
        includeFontPadding = false
        maxLines = 2
        ellipsize = android.text.TextUtils.TruncateAt.END
    }

    private fun capsule(color: Int) = GradientDrawable().apply { setColor(color); cornerRadius = px(15f).toFloat() }

    /** Small pictures (posters, episode stills) for the panel, decoded off the main thread and kept briefly. */
    fun load(view: ImageView, address: String) {
        pictures.get(address)?.let { view.setImageBitmap(it); return }
        val ticket = revision
        pool.execute {
            val picture = runCatching {
                val connection = URL(address).openConnection() as HttpsURLConnection
                connection.connectTimeout = 8_000; connection.readTimeout = 8_000
                try {
                    val bytes = connection.inputStream.use { it.readBytes() }
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                    val sample = Integer.highestOneBit((maxOf(bounds.outWidth, bounds.outHeight) / 480).coerceAtLeast(1))
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
                } finally { connection.disconnect() }
            }.getOrNull() ?: return@execute
            pictures.put(address, picture)
            main.post { if (ticket == revision && view.isAttachedToWindow) view.setImageBitmap(picture) }
        }
    }

    private companion object {
        val pool = Executors.newFixedThreadPool(2) { task ->
            Thread({ android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND); task.run() }, "cameo-player-panel")
                .apply { isDaemon = true }
        }
        val pictures = object : LruCache<String, Bitmap>(10 * 1024 * 1024) {
            override fun sizeOf(key: String, value: Bitmap) = value.byteCount
        }
    }
}
