package dev.pov.tv

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.BidiFormatter
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.pov.tv.data.SourceItem
import kotlin.math.roundToInt

/** Uses the existing ordered focus host for both native row appearances. */
internal class CameoPlaybackChoiceList(
    private val context: Context,
    private val palette: ThemePalette,
    private val glassTheme: MobileCameoTheme?,
) {
    val view = TvChoiceList(context)
    val usesGlass get() = glassTheme != null
    private val density = context.resources.displayMetrics.density
    private val radius = if (glassTheme == MobileCameoTheme.VELVET_HOUSE) 7 else CameoPhoneKit.GROUP_RADIUS
    private val type by lazy { ConceptUi(context, requireNotNull(glassTheme).foundation) }
    private val bidi by lazy { BidiFormatter.getInstance(context.resources.configuration.locales[0]) }
    private fun dp(value: Int) = (value * density).roundToInt().coerceAtLeast(1)

    fun addSource(
        key: String,
        source: SourceItem,
        availability: String,
        confirmed: Boolean,
        action: () -> Unit,
    ) {
        val quality = if (usesGlass) CameoSourceQuality.label(source) else ""
        add(key, source.title, source.detail, quality, availability, confirmed, action)
    }

    fun addFile(key: String, filename: String, detail: String, action: () -> Unit) {
        // Infer resolution only from the advertised filename, never the size or protected link.
        val quality = if (usesGlass) CameoSourceQuality.label(SourceItem(filename, "")).takeUnless {
            it == CameoSourceQuality.UNKNOWN
        }.orEmpty() else ""
        add(key, filename, detail, quality, "", false, action)
    }

    private fun add(key: String, title: String, detail: String, quality: String, availability: String,
        confirmed: Boolean, action: () -> Unit) {
        if (!usesGlass) {
            view.addChoice(TvChoiceRow(context, key, title, detail, availability, palette, action))
            return
        }
        val row = FrameLayout(context).apply {
            id = View.generateViewId()
            tag = key
            minimumHeight = dp(68)
            contentDescription = listOf(quality, availability, title, detail).filter(String::isNotBlank).joinToString(". ")
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = Button::class.java.name
                }
            }
            isFocusable = true
            isFocusableInTouchMode = false
            isClickable = true
            descendantFocusability = FrameLayout.FOCUS_BLOCK_DESCENDANTS
            background = RippleDrawable(ColorStateList.valueOf(0x26FFFFFF),
                shape(palette.panel), shape(Color.WHITE))
            setOnFocusChangeListener { target, focused ->
                target.foreground = if (focused) FocusRingDrawable(palette.accent, dp(radius).toFloat(), true, density) else null
            }
            setOnClickListener { action() }
        }
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPaddingRelative(dp(16), dp(11), dp(16), dp(11))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        val labels = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        // To Apple's iOS 27 kit: the tall row, its title in Body and the lines under it in Footnote.
        labels.addView(label(title, 16f, palette.text, 650).apply {
            tag = "mobile:playback-choice-title"
            CameoPhoneKit.apply(this, CameoPhoneKit.BODY, weight = 500)
        }, LinearLayout.LayoutParams(-1, -2))

        // A file's size can sit beside its quality. Source descriptions may be
        // long and have their own row, keeping readiness easy to scan.
        val fileDetail = detail.takeIf { availability.isBlank() }.orEmpty()
        val specs = specs(quality, availability, fileDetail, confirmed)
        if (specs.isNotBlank()) {
            labels.addView(label(specs, 12f, palette.muted, 600).apply {
                tag = "mobile:playback-choice-specs"
                CameoPhoneKit.apply(this, CameoPhoneKit.FOOTNOTE, emphasized = true)
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(2) })
        }
        if (availability.isNotBlank() && detail.isNotBlank()) {
            labels.addView(label(detail, 13f, palette.muted, 400).apply {
                tag = "mobile:playback-choice-detail"
                CameoPhoneKit.apply(this, CameoPhoneKit.FOOTNOTE)
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(2) })
        }
        content.addView(labels, LinearLayout.LayoutParams(0, -2, 1f))
        content.addView(ForwardIndicator(context, CameoPhoneKit.LABEL_TERTIARY), LinearLayout.LayoutParams(dp(14), dp(24)).apply {
            marginStart = dp(8)
        })
        row.addView(content, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER_VERTICAL))
        val previous = view.getChildAt(view.childCount - 1)
        previous?.nextFocusDownId = row.id
        row.nextFocusUpId = previous?.id ?: View.NO_ID
        view.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) })
    }

    private fun specs(quality: String, availability: String, fileDetail: String, confirmed: Boolean) =
        SpannableStringBuilder().apply {
            fun part(value: String, ink: Int) {
                if (value.isBlank()) return
                if (isNotEmpty()) append(" · ")
                val start = length
                append(bidi.unicodeWrap(value))
                setSpan(ForegroundColorSpan(ink), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            part(quality, if (quality == CameoSourceQuality.UNKNOWN) palette.muted else palette.accent)
            part(availability, if (confirmed) palette.success else palette.muted)
            part(fileDetail, palette.muted)
        }

    private fun label(value: CharSequence, size: Float, color: Int, weight: Int) = TextView(context).apply {
        text = value
        textSize = size
        setTextColor(color)
        typeface = type.font(weight)
        gravity = Gravity.START
        textDirection = View.TEXT_DIRECTION_FIRST_STRONG
        setHorizontallyScrolling(false)
        breakStrategy = android.graphics.text.LineBreaker.BREAK_STRATEGY_SIMPLE
        hyphenationFrequency = Layout.HYPHENATION_FREQUENCY_NONE
        setTextIsSelectable(false)
    }

    private fun shape(fill: Int) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(radius).toFloat()
    }

    private class ForwardIndicator(context: Context, ink: Int) : View(context) {
        private val density = resources.displayMetrics.density
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ink
            style = Paint.Style.STROKE
            strokeWidth = 1.7f * density
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val path = Path()

        init {
            tag = "mobile:playback-choice-forward"
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        override fun onDraw(canvas: Canvas) {
            val x = width / 2f
            val y = height / 2f
            val direction = if (layoutDirection == LAYOUT_DIRECTION_RTL) -1f else 1f
            val reach = 3f * density * direction
            val rise = 5f * density
            path.rewind()
            path.moveTo(x - reach, y - rise)
            path.lineTo(x + reach, y)
            path.lineTo(x - reach, y + rise)
            canvas.drawPath(path, paint)
        }
    }
}
