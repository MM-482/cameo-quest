package dev.pov.tv

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt

internal fun cameoGlassEpisodeRow(
    context: Context,
    theme: MobileCameoTheme,
    number: String,
    title: String,
    detail: String,
    thumbnail: String,
    tag: String,
    loadImage: (ImageView, String) -> Unit,
    play: () -> Unit,
    more: (() -> Unit)?,
): View {
    val palette = theme.palette
    val density = context.resources.displayMetrics.density
    val typography = ConceptUi(context, theme.foundation)
    fun dp(value: Int) = (value * density).roundToInt()
    val radius = dp(if (theme == MobileCameoTheme.VELVET_HOUSE) 8 else CameoPhoneKit.GROUP_RADIUS).toFloat()
    // To Apple's iOS 27 kit on the glass designs: the kit's tall row, with its text styles.
    val kit = theme.design.isGlass
    fun shape(color: Int, corner: Float) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = corner
    }
    fun focusRing(corner: Float) = shape(Color.TRANSPARENT, corner).apply {
        setStroke(dp(2).coerceAtLeast(1), palette.accent)
    }
    val highlight = ColorStateList.valueOf(if (Color.luminance(palette.panel) > .45f) 0x19000000 else 0x26FFFFFF)
    fun ripple(corner: Float) = RippleDrawable(highlight, null, shape(Color.WHITE, corner))
    fun label(value: String, size: Float, ink: Int, weight: Int) = TextView(context).apply {
        text = value
        textSize = size
        setTextColor(ink)
        typeface = typography.font(weight)
        includeFontPadding = false
        gravity = Gravity.START
        textDirection = View.TEXT_DIRECTION_FIRST_STRONG
        breakStrategy = android.graphics.text.LineBreaker.BREAK_STRATEGY_SIMPLE
        setHorizontallyScrolling(false)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    val row = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = shape(palette.panel, radius)
        clipToOutline = true
    }
    val main = LinearLayout(context).apply {
        id = View.generateViewId()
        this.tag = tag
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(68)
        isFocusable = true
        isClickable = true
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        descendantFocusability = LinearLayout.FOCUS_BLOCK_DESCENDANTS
        contentDescription = listOf(number, title, detail).filter(String::isNotBlank).joinToString(". ")
        accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = Button::class.java.name
            }
        }
        background = ripple(radius)
        // The kit sets a row's content 16 points in.
        if (kit) setPaddingRelative(dp(16), dp(10), dp(if (more == null) 16 else 4), dp(10))
        else setPaddingRelative(dp(12), dp(10), dp(if (more == null) 12 else 4), dp(10))
        setOnFocusChangeListener { view, focused -> view.foreground = if (focused) focusRing(radius) else null }
        setOnClickListener { play() }
        if (more != null) setOnLongClickListener { more(); true }
    }
    if (thumbnail.isNotBlank()) {
        val configuration = context.resources.configuration
        val compact = configuration.screenWidthDp in 1..359 || configuration.fontScale > 1.3f
        val still = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = shape(palette.background, dp(8).toFloat())
            clipToOutline = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        main.addView(still, LinearLayout.LayoutParams(dp(if (compact) 64 else 84), dp(if (compact) 36 else 47)).apply {
            marginEnd = dp(10)
        })
        loadImage(still, thumbnail)
    }
    val copy = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        addView(label(number, 12f, palette.accent, 650).apply {
            if (kit) CameoPhoneKit.apply(this, CameoPhoneKit.FOOTNOTE, emphasized = true)
        }, LinearLayout.LayoutParams(-1, -2))
        addView(label(title, 15f, palette.text, 650).apply {
            if (kit) CameoPhoneKit.apply(this, CameoPhoneKit.HEADLINE)
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(if (kit) 0 else 3) })
        if (detail.isNotBlank()) addView(label(detail, 12f, palette.muted, 400).apply {
            if (kit) CameoPhoneKit.apply(this, CameoPhoneKit.FOOTNOTE)
        }, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = dp(if (kit) 1 else 4)
        })
    }
    main.addView(copy, LinearLayout.LayoutParams(0, -2, 1f))
    row.addView(main, LinearLayout.LayoutParams(0, -2, 1f))

    if (more != null) {
        val overflowRadius = dp(24).toFloat()
        val overflow = ImageButton(context).apply {
            id = View.generateViewId()
            scaleType = ImageView.ScaleType.CENTER
            setImageResource(R.drawable.pov_ic_more)
            imageTintList = ColorStateList.valueOf(palette.text)
            background = ripple(overflowRadius)
            setPadding(0, 0, 0, 0)
            isFocusable = true
            contentDescription = "More options for $number. $title"
            tooltipText = "Episode options"
            setOnFocusChangeListener { view, focused ->
                view.foreground = if (focused) focusRing(overflowRadius) else null
            }
            setOnClickListener { more() }
        }
        main.nextFocusForwardId = overflow.id
        row.addView(overflow, LinearLayout.LayoutParams(dp(48), dp(48)))
    }
    return row
}
