package dev.pov.tv

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.media3.ui.PlayerView
import kotlin.math.roundToInt

@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
internal class CameoGlassMiniPlayerChrome private constructor(
    private val context: Context,
    private val design: CameoDesign,
    private val navigationClearance: Int?,
) {
    constructor(context: Context, theme: MobileCameoTheme) : this(context, theme.design, theme.bottomClearanceDp(context))
    constructor(context: Context, design: CameoDesign) : this(context, design, null)

    companion object {
        private const val OPTIONS_SIZE_DP = 48
        private const val CAPTION_GAP_DP = 12
        private const val OPTIONS_GAP_DP = 6
    }

    private val television = navigationClearance == null
    /** On a phone screen wider than tall the tabs stand in a column at the right edge; the small player keeps out of it. */
    private val railColumn = if (!television && design.isGlass && CameoPhoneKit.screen(context).rail) CameoPhoneKit.RAIL_COLUMN else null
    private val minimumHeight = if (television) 100 else 72
    private val edgeGap = if (television) 18 else 8
    private val textInk = design.palette.text.takeIf { Color.luminance(it) >= .55f } ?: 0xFFF4F6FA.toInt()
    private val labelInk = design.palette.accent.let { color ->
        if (Color.luminance(color) >= .31f) color else Color.rgb((Color.red(color) + 255) / 2,
            (Color.green(color) + 255) / 2, (Color.blue(color) + 255) / 2)
    }
    private var caption: LinearLayout? = null
    private var actionLabel: TextView? = null
    val radius = if (design == CameoDesign.VELVET_HOUSE) 12 else 22

    fun frame(): FrameLayout = object : FrameLayout(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val cap = dp(if (television) 366 else 352)
            val width = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) cap
                else minOf(MeasureSpec.getSize(widthMeasureSpec), cap)
            super.onMeasure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), heightMeasureSpec)
        }
    }.apply {
        minimumHeight = dp(this@CameoGlassMiniPlayerChrome.minimumHeight)
        id = View.generateViewId()
    }

    fun populate(frame: FrameLayout, video: PlayerView, onOptions: () -> Unit = { frame.performLongClick() }): TextView {
        // The same live video surface sits alongside a static, translucent control.
        frame.background = CameoGlassChrome(context, design).playbackSurface(radius)
        frame.clipToOutline = false
        frame.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        frame.accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = Button::class.java.name
                info.addAction(AccessibilityNodeInfo.AccessibilityAction(
                    AccessibilityNodeInfo.ACTION_LONG_CLICK,
                    "Playback options",
                ))
            }
        }
        video.setShutterBackgroundColor(design.palette.background)
        video.isClickable = false
        val preview = FrameLayout(context).apply {
            tag = "cameo:mini-player-preview"
            background = GradientDrawable().apply {
                setColor(Color.BLACK)
                cornerRadius = dp(9).toFloat()
            }
            clipToOutline = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            addView(video, FrameLayout.LayoutParams(-1, -1))
        }
        val row = object : LinearLayout(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val width = MeasureSpec.getSize(widthMeasureSpec)
                val innerWidth = (width - paddingStart - paddingEnd).coerceAtLeast(0)
                val desiredWidth = dp(if (television) 144 else if (width < dp(300)) 76 else 92)
                val reserved = dp(OPTIONS_SIZE_DP + CAPTION_GAP_DP + OPTIONS_GAP_DP + (if (television) 108 else 68))
                val previewLimit = (innerWidth - reserved).coerceAtLeast(dp(48)).coerceAtMost(innerWidth)
                val previewWidth = minOf(desiredWidth, previewLimit)
                preview.layoutParams.apply {
                    this.width = previewWidth
                    height = (previewWidth * 9f / 16).roundToInt()
                }
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }
        }.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(this@CameoGlassMiniPlayerChrome.minimumHeight)
            setPaddingRelative(dp(if (television) 12 else 10), dp(8), dp(if (television) 10 else 6), dp(8))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        row.addView(preview, LinearLayout.LayoutParams(dp(92), dp(52)))

        val title = TextView(context).apply {
            setTextColor(textInk)
            textSize = if (television) 16f else 14f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            if (television) maxLines = 2 else setSingleLine()
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
        }
        val action = TextView(context).apply {
            text = "Return to video"
            setTextColor(labelInk)
            textSize = if (television) 13f else 12f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
        }
        val caption = LinearLayout(context).apply {
            tag = "cameo:mini-player-caption"
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            addView(title, LinearLayout.LayoutParams(-1, -2))
            addView(action, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
        }
        this.caption = caption
        actionLabel = action
        row.addView(caption, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
            marginStart = dp(CAPTION_GAP_DP)
        })
        val more = ImageButton(context).apply {
            id = View.generateViewId()
            tag = if (television) "cameo-tv:mini-player-options" else "mobile:mini-player-options"
            contentDescription = "Playback options"
            isFocusable = true
            isFocusableInTouchMode = television
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            scaleType = ImageView.ScaleType.CENTER
            setImageDrawable(MoreMark(dp(if (television) 24 else 20), textInk))
            background = RippleDrawable(ColorStateList.valueOf(0x28FFFFFF), null, GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.WHITE)
            })
            setPadding(0, 0, 0, 0)
            setOnFocusChangeListener { view, focused ->
                view.foreground = if (focused) focusOutline(24) else null
            }
            setOnClickListener { onOptions() }
        }
        if (frame.id == View.NO_ID) frame.id = View.generateViewId()
        frame.nextFocusForwardId = more.id
        more.accessibilityTraversalAfter = frame.id
        frame.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            val rtl = frame.layoutDirection == View.LAYOUT_DIRECTION_RTL
            frame.nextFocusLeftId = if (rtl) more.id else View.NO_ID
            frame.nextFocusRightId = if (rtl) View.NO_ID else more.id
            more.nextFocusLeftId = if (rtl) View.NO_ID else frame.id
            more.nextFocusRightId = if (rtl) frame.id else View.NO_ID
        }
        row.addView(more, LinearLayout.LayoutParams(dp(OPTIONS_SIZE_DP), dp(OPTIONS_SIZE_DP)).apply {
            marginStart = dp(OPTIONS_GAP_DP)
        })
        frame.addView(row, FrameLayout.LayoutParams(-1, WRAP_CONTENT))
        return title
    }

    fun layout(navigationVisible: Boolean = true) =
        FrameLayout.LayoutParams(-1, WRAP_CONTENT, Gravity.BOTTOM or Gravity.END).apply {
            marginStart = dp(if (television) 24 else 16)
            marginEnd = if (navigationVisible && railColumn != null) dp(railColumn) else marginStart
            bottomMargin = dp(edgeGap + if (navigationVisible) navigationClearance ?: 0 else 0)
        }

    fun contentClearancePx(frame: View?): Int = maxOf(dp(minimumHeight), frame?.measuredHeight ?: 0) + dp(edgeGap)

    fun focusOutline(corner: Int = radius): Drawable = GradientDrawable().apply {
        setColor(Color.TRANSPARENT)
        cornerRadius = dp(corner).toFloat()
        setStroke(dp(if (television) 2 else 1), if (television) textInk else labelInk)
    }

    fun updateStatus(status: String) {
        val label = if (status == "Playing") "Return to video" else "$status · Return to video"
        actionLabel?.let { if (it.text != label) it.text = label }
    }

    fun revealCaption() {
        // The video surface stays stationary while its neighboring text settles in.
        caption?.let(CameoMotion::revealPane)
    }

    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).roundToInt()

    private class MoreMark(private val size: Int, color: Int) : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }

        override fun getIntrinsicWidth() = size
        override fun getIntrinsicHeight() = size
        override fun draw(canvas: Canvas) {
            val centerX = bounds.exactCenterX()
            val centerY = bounds.exactCenterY()
            val spacing = bounds.width() * .28f
            val dot = bounds.width() * .07f
            canvas.drawCircle(centerX - spacing, centerY, dot, paint)
            canvas.drawCircle(centerX, centerY, dot, paint)
            canvas.drawCircle(centerX + spacing, centerY, dot, paint)
        }
        override fun setAlpha(alpha: Int) { paint.alpha = alpha }
        override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
        @Suppress("DEPRECATION") override fun getOpacity() = PixelFormat.TRANSLUCENT
    }
}
