package dev.pov.tv

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.util.TypedValue
import android.widget.TextView
import kotlin.math.roundToInt

/**
 * Apple's iOS 27 design kit ("iOS and iPadOS 27"), dark appearance, as Cameo's phone layouts use it.
 *
 * Sizes are the kit's points, which Android calls dp (sp for text, so the system text size still applies).
 * Colours are the kit's dark colour scheme. The kit's tint (blue there) is each Cameo theme's accent, and the
 * glass is Cameo's own glass material: both are what makes a theme the owner's.
 */
internal object CameoPhoneKit {
    // Labels and fills of the dark colour scheme.
    const val LABEL = 0xFFFFFFFF.toInt()
    const val LABEL_SECONDARY = 0xB3EBEBF5.toInt()
    const val LABEL_TERTIARY = 0x4DEBEBF5
    const val LABEL_QUATERNARY = 0x29EBEBF5
    /** Text and symbols drawn on glass. */
    const val VIBRANT = 0xFFF5F5F5.toInt()
    const val VIBRANT_SECONDARY = 0xFF8A8A8A.toInt()
    const val VIBRANT_TERTIARY = 0xFF404040.toInt()
    const val FILL_PRIMARY = 0x5C787880
    const val FILL_SECONDARY = 0x52787880
    const val FILL_TERTIARY = 0x3D767680
    const val FILL_QUATERNARY = 0x2E767680
    const val SEPARATOR = 0x2BFFFFFF
    const val OVERLAY = 0x7A000000
    /** The plate under the selected tab of a tab bar. */
    const val TAB_SELECTION = 0xFF121212.toInt()
    /** The selected option of a segmented control. */
    const val SEGMENT_SELECTED = 0x45FFFFFF
    const val GRABBER = 0xFF333333.toInt()
    const val RED = 0xFFFF4245.toInt()
    const val GREEN = 0xFF30D158.toInt()
    /** The kit's dark glass, for surfaces with no artwork behind them (alerts, sheets, menus). */
    const val GLASS = 0xF21A1A1A.toInt()
    const val GLASS_EDGE = 0x33A6A6A6

    /** A text style: size and line height in points, tracking in points, and the weight of its emphasized form. */
    class Style(val size: Float, val line: Float, val tracking: Float, val weight: Int = 400, val emphasized: Int = 600)

    val LARGE_TITLE = Style(34f, 41f, .4f, emphasized = 700)
    val TITLE1 = Style(28f, 34f, .38f, emphasized = 700)
    val TITLE2 = Style(22f, 28f, -.26f, emphasized = 700)
    val TITLE3 = Style(20f, 25f, -.45f)
    val HEADLINE = Style(17f, 22f, -.43f, weight = 600)
    val BODY = Style(17f, 22f, -.43f)
    val CALLOUT = Style(16f, 21f, -.31f)
    val SUBHEADLINE = Style(15f, 20f, -.23f)
    val FOOTNOTE = Style(13f, 18f, -.08f)
    val CAPTION1 = Style(12f, 16f, 0f)
    val CAPTION2 = Style(11f, 13f, .06f)
    /** A tab's label, and a segmented control's. */
    val TAB_LABEL = Style(10f, 12f, -.1f, weight = 600)
    val SEGMENT_LABEL = Style(13.33f, 18f, -.08f, weight = 500)

    // Controls.
    const val BUTTON_LARGE = 50
    const val BUTTON_MEDIUM = 34
    const val BUTTON_SMALL = 28
    const val SEGMENTED_LARGE = 50
    const val SEGMENTED_SMALL = 32
    const val ROW = 52
    const val ROW_TALL = 68
    const val GROUP_RADIUS = 26
    const val ALERT_WIDTH = 300
    const val ALERT_RADIUS = 34
    const val ALERT_PADDING = 14
    const val ALERT_BUTTON = 48
    const val ALERT_GAP = 8
    const val MENU_ROW = 40
    const val SHEET_TOP_RADIUS = 38
    const val SHEET_INSET = 6

    // The tab bar with the Search role.
    const val TAB_BAR = 62
    const val TAB_BAR_MARGIN = 21
    const val TAB_BAR_ABOVE = 12
    const val TAB_SEARCH_GAP = 8
    /** The widest the bar grows: Apple's foldable held upright shows it this wide, centred. */
    const val TAB_BAR_WIDEST = 367
    /** The rail a foldable shows at its right edge when the screen is wider than tall. */
    const val RAIL = 48
    const val RAIL_PITCH = 50
    const val RAIL_MARGIN = 24
    const val RAIL_SEARCH_GAP = 12
    /** The column the rail stands in; page content keeps out of it. */
    const val RAIL_COLUMN = 84

    /** What a screen of this size gets: an iPhone's measures, or those of Apple's foldable ("iPhone Duo"). */
    class Screen(val widthDp: Int, val heightDp: Int) {
        /** Wider than any iPhone on its short side: a foldable's cover or inner screen, or a tablet. */
        val large = minOf(widthDp, heightDp) >= 466
        /**
         * The tabs stand as a rail at the right edge: on a foldable's screens when they are wider than tall, as on
         * Apple's foldable. An ordinary phone keeps its tab bar along the bottom however it is held, as an iPhone does.
         */
        val rail = large && widthDp > heightDp
        /** Page margin. */
        val margin = if (large) 20 else 16
        /** A toolbar's glass buttons and its search field. */
        val control = if (large) 48 else 44
        /** The toolbar: its controls and the 10 points the kit leaves between them and a large title. */
        val toolbar = control + 10
        val titleStyle get() = if (large) TITLE1 else LARGE_TITLE
        /** How far page content stays from the bottom edge for the tab bar, measured above the system bar. */
        val bottomClearance = if (rail) 0 else TAB_BAR_ABOVE + TAB_BAR + 8
        /** How far page content stays from the right edge for the rail. */
        val endClearance = if (rail) RAIL_COLUMN - margin else 0
        val contentTop = toolbar
        val segmentedTop = toolbar
        val contentTopUnderSegments = toolbar + SEGMENTED_LARGE + 10
    }

    fun screen(context: Context): Screen {
        val configuration = context.resources.configuration
        val metrics = context.resources.displayMetrics
        val width = configuration.screenWidthDp.takeIf { it > 0 } ?: (metrics.widthPixels / metrics.density).roundToInt()
        val height = configuration.screenHeightDp.takeIf { it > 0 } ?: (metrics.heightPixels / metrics.density).roundToInt()
        return Screen(width, height)
    }

    /**
     * The kit's text style for a size written in the old layouts, so every piece of text on a page stands on the
     * kit's type scale (its size, line height and tracking) and none is left between two styles.
     */
    fun nearest(size: Float): Style = when {
        size >= 31f -> LARGE_TITLE
        size >= 25f -> TITLE1
        size >= 21f -> TITLE2
        size >= 18.5f -> TITLE3
        size >= 16.5f -> BODY
        size >= 15.5f -> CALLOUT
        size >= 14f -> SUBHEADLINE
        size >= 12.5f -> FOOTNOTE
        size >= 11.5f -> CAPTION1
        else -> CAPTION2
    }

    private val fonts = HashMap<Int, Typeface>()

    /** Inter at the kit's weights (SF Pro itself may only ship on Apple's platforms). */
    fun font(context: Context, weight: Int): Typeface = synchronized(fonts) {
        fonts.getOrPut(weight) {
            runCatching {
                Typeface.Builder(context.assets, "fonts/Inter-Variable.ttf")
                    .setFontVariationSettings("'wght' $weight").setWeight(weight).build()
            }.getOrNull() ?: Typeface.create("sans-serif", if (weight >= 600) Typeface.BOLD else Typeface.NORMAL)
        }
    }

    /** Sets [view] in [style]: size, line height, tracking and weight. */
    fun apply(view: TextView, style: Style, emphasized: Boolean = false, weight: Int? = null) {
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, style.size)
        view.typeface = font(view.context, weight ?: if (emphasized) style.emphasized else style.weight)
        view.letterSpacing = style.tracking / style.size
        view.includeFontPadding = false
        val line = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, style.line, view.resources.displayMetrics)
        androidx.core.widget.TextViewCompat.setLineHeight(view, line.roundToInt().coerceAtLeast(1))
    }

    fun text(context: Context, value: CharSequence, style: Style, color: Int = LABEL, emphasized: Boolean = false,
        weight: Int? = null) = TextView(context).apply {
        text = value
        setTextColor(color)
        apply(this, style, emphasized, weight)
    }

    private fun px(context: Context, value: Float) = value * context.resources.displayMetrics.density

    /** A shape with fully round ends. */
    fun capsule(color: Int): GradientDrawable = GradientDrawable().apply {
        setColor(color)
        cornerRadius = 10_000f
    }

    fun rounded(context: Context, color: Int, radius: Int, edge: Int = Color.TRANSPARENT): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = px(context, radius.toFloat())
            if (edge != Color.TRANSPARENT) setStroke(px(context, 1f).roundToInt().coerceAtLeast(1), edge)
        }

    /** A press shows as a light wash over the control, clipped to its shape. */
    fun pressable(content: Drawable?, mask: Drawable): Drawable =
        RippleDrawable(ColorStateList.valueOf(0x26FFFFFF), content, mask)

    /** The kit's glass for an alert, a sheet or a menu: nothing of the page shows through sharply. */
    fun glassCard(context: Context, radius: Int): Drawable = rounded(context, GLASS, radius, GLASS_EDGE)

    /** White ink on a bright tint would not read; the kit's dark label then. */
    fun inkOn(tint: Int): Int = if (Color.luminance(tint) > .45f) 0xFF0B0B0D.toInt() else Color.WHITE

    /**
     * The kit's chevrons, drawn so no symbol font is needed: the drill-in mark at the end of a list row, and the
     * back mark of a toolbar.
     */
    /** The kit's spinner sizes: Regular beside a line of text, Large on its own. */
    const val SPINNER = 20
    const val SPINNER_LARGE = 35

    /**
     * The kit's activity indicator ("Spinner"): eight fully rounded bars from the outer edge inward, each 13.5% of
     * the size wide and 33.5% long, in the secondary label colour. The brightest leads clockwise and every bar
     * behind it is 12 points fainter: 100, 87, 75, 63, 51, 39, 27, 15.
     */
    class Spinner(context: Context, private val color: Int = LABEL_SECONDARY) : android.view.View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val strengths = intArrayOf(100, 87, 75, 63, 51, 39, 27, 15)

        init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

        override fun onDraw(canvas: Canvas) {
            val size = minOf(width, height).toFloat()
            if (size <= 0f) return
            val step = ((android.os.SystemClock.uptimeMillis() / 125L) % 8L).toInt()
            val x = width / 2f
            val y = height / 2f
            val wide = size * .135f
            val long = size * .335f
            for (bar in 0 until 8) {
                paint.color = color
                paint.alpha = Color.alpha(color) * strengths[(step - bar + 8) % 8] / 100
                canvas.save()
                canvas.rotate(bar * 45f, x, y)
                canvas.drawRoundRect(x - wide / 2, y - size / 2, x + wide / 2, y - size / 2 + long, wide / 2, wide / 2, paint)
                canvas.restore()
            }
            if (isShown) postInvalidateDelayed(125L)
        }
    }

    /** The plus of an Add button. */
    class Plus(private val color: Int, private val density: Float, private val sizeDp: Float = 18f) : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            color = this@Plus.color
        }

        override fun getIntrinsicWidth() = (sizeDp * density).roundToInt()
        override fun getIntrinsicHeight() = (sizeDp * density).roundToInt()

        override fun draw(canvas: Canvas) {
            val half = sizeDp * density * .42f
            val x = bounds.exactCenterX()
            val y = bounds.exactCenterY()
            paint.strokeWidth = sizeDp * density * .12f
            canvas.drawLine(x - half, y, x + half, y, paint)
            canvas.drawLine(x, y - half, x, y + half, paint)
        }

        override fun setAlpha(alpha: Int) { paint.alpha = alpha }
        override fun setColorFilter(filter: android.graphics.ColorFilter?) { paint.colorFilter = filter }
        @Suppress("OVERRIDE_DEPRECATION", "DEPRECATION")
        override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
    }

    class Chevron(private val color: Int, private val back: Boolean, private val density: Float,
        private val sizeDp: Float = if (back) 17f else 13f) : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = this@Chevron.color
        }
        private val path = Path()

        override fun getIntrinsicWidth() = ((if (back) sizeDp else sizeDp * .62f) * density).roundToInt()
        override fun getIntrinsicHeight() = (sizeDp * density).roundToInt()

        override fun draw(canvas: Canvas) {
            val size = sizeDp * density
            val reach = size * .25f
            val half = size * .43f
            val x = bounds.exactCenterX()
            val y = bounds.exactCenterY()
            paint.strokeWidth = size * if (back) .135f else .15f
            path.rewind()
            if (back) {
                path.moveTo(x + reach, y - half); path.lineTo(x - reach, y); path.lineTo(x + reach, y + half)
            } else {
                path.moveTo(x - reach, y - half); path.lineTo(x + reach, y); path.lineTo(x - reach, y + half)
            }
            canvas.drawPath(path, paint)
        }

        override fun setAlpha(alpha: Int) { paint.alpha = alpha }
        override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
        @Suppress("OVERRIDE_DEPRECATION")
        override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    /** The checkmark at the end of the chosen row of a menu or a list. */
    class Checkmark(private val color: Int, private val density: Float) : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = this@Checkmark.color
        }
        private val path = Path()

        override fun getIntrinsicWidth() = (17 * density).roundToInt()
        override fun getIntrinsicHeight() = (17 * density).roundToInt()
        override fun isStateful() = true
        override fun onStateChange(state: IntArray): Boolean { invalidateSelf(); return true }

        override fun draw(canvas: Canvas) {
            if (!state.contains(android.R.attr.state_checked)) return
            val size = 17 * density
            val left = bounds.exactCenterX() - size / 2
            val top = bounds.exactCenterY() - size / 2
            paint.strokeWidth = size * .13f
            path.rewind()
            path.moveTo(left + size * .14f, top + size * .54f)
            path.lineTo(left + size * .40f, top + size * .80f)
            path.lineTo(left + size * .88f, top + size * .20f)
            canvas.drawPath(path, paint)
        }

        override fun setAlpha(alpha: Int) { paint.alpha = alpha }
        override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
        @Suppress("OVERRIDE_DEPRECATION")
        override fun getOpacity() = PixelFormat.TRANSLUCENT
    }
}
