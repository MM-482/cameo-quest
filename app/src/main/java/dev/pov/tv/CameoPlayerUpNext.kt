package dev.pov.tv

import android.animation.ValueAnimator
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.pov.tv.data.PlaybackIdentity
import kotlin.math.roundToInt

/** A suggestion that leaves the underlying video and player focus active. */
internal class CameoPlayerUpNext(private val parent: FrameLayout, private val television: Boolean) {
    // On the TV this is the kit's post-play card: a 25 point caption at half strength, the title in 29 point
    // Medium on a 38 point line, and two stacked buttons 455 by 66 points, with no box behind them.
    private val heading = label(13, if (television) CameoTvKit.TEXT_SECONDARY else 0xFFE6C69D.toInt(), bold = true).apply {
        if (television) kit(25f, 32f, 500)
    }
    private val title = label(17, if (television) CameoTvKit.TEXT else 0xFFFFF8EF.toInt(), bold = true).apply {
        maxLines = if (television) 3 else 2
        ellipsize = TextUtils.TruncateAt.END
        if (television) { kit(29f, 38f, 500); gravity = Gravity.CENTER_HORIZONTAL }
    }
    // tvOS's post-play offers Play; the other choice stops watching. Back only dismisses the card.
    private val continueButton = button("Play", true)
    private val stayButton = button("Stop", false)
    private val card = LinearLayout(parent.context).apply {
        tag = "cameo_player_up_next"
        orientation = LinearLayout.VERTICAL
        if (!television) {
            background = shape(0xEC1E1B1B.toInt(), 17, 0x4EFFF0DC)
            elevation = dp(12).toFloat()
            setPadding(dp(15), dp(13), dp(15), dp(11))
        }
        clipChildren = false
        clipToPadding = false
        visibility = View.GONE
        if (android.os.Build.VERSION.SDK_INT >= 28) accessibilityPaneTitle = "Up next"
        addView(heading, LinearLayout.LayoutParams(-1, -2).apply { if (television) marginStart = pt(26.5f) })
        addView(title, LinearLayout.LayoutParams(-1, -2).apply { topMargin = if (television) pt(18f) else dp(5) })
        if (television) {
            addView(continueButton, LinearLayout.LayoutParams(-1, pt(66f)).apply { topMargin = pt(14f) })
            addView(stayButton, LinearLayout.LayoutParams(-1, pt(66f)).apply { topMargin = pt(24f) })
            continueButton.nextFocusDownId = stayButton.id
            stayButton.nextFocusUpId = continueButton.id
            for (button in listOf(continueButton, stayButton)) { button.nextFocusLeftId = button.id; button.nextFocusRightId = button.id }
        } else addView(LinearLayout(context).apply {
            addView(continueButton, LinearLayout.LayoutParams(0, dp(41), 1f))
            addView(stayButton, LinearLayout.LayoutParams(0, dp(41), 1f).apply { marginStart = dp(8) })
            continueButton.nextFocusRightId = stayButton.id
            stayButton.nextFocusLeftId = continueButton.id
            continueButton.nextFocusLeftId = continueButton.id
            stayButton.nextFocusRightId = stayButton.id
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(11) })
    }

    init {
        val inset = if (television) pt(80f) else dp(16)
        val preferredWidth = if (television) pt(455f) else dp(280)
        parent.addView(card, FrameLayout.LayoutParams(preferredWidth, -2, Gravity.TOP or Gravity.END).apply {
            marginEnd = inset
            topMargin = inset
        })
        parent.addOnLayoutChangeListener { _, left, _, right, _, _, _, _, _ ->
            val width = preferredWidth.coerceAtMost((right - left - inset * 2).coerceAtLeast(1))
            if (card.layoutParams.width != width) card.layoutParams = card.layoutParams.apply { this.width = width }
        }
    }

    /** Told when the card appears or leaves, so the player can make room for it. */
    var onShowingChanged: ((Boolean) -> Unit)? = null

    val showing get() = card.visibility == View.VISIBLE
    val hasFocus get() = showing && card.hasFocus()
    fun focus(): Boolean = showing && continueButton.requestFocus()
    fun moveFocus(left: Boolean) = (if (left) continueButton else stayButton).requestFocus()

    fun show(next: PlaybackIdentity, onContinue: () -> Unit, onStop: () -> Unit) {
        if (showing) return
        heading.text = if (next.type == "series") "Up next · S" + next.season + " E" + next.episode else "Up next · Recommended film"
        title.text = next.title
        continueButton.setOnClickListener { onContinue() }
        stayButton.setOnClickListener { onStop() }
        card.visibility = View.VISIBLE
        if (ValueAnimator.areAnimatorsEnabled()) {
            card.alpha = 0f
            card.translationY = -dp(6).toFloat()
            card.animate().alpha(1f).translationY(0f).setDuration(170L).setInterpolator(DecelerateInterpolator()).start()
        }
        onShowingChanged?.invoke(true)
    }

    fun hide() {
        if (!showing) return
        card.animate().cancel()
        card.visibility = View.GONE
        card.alpha = 1f
        card.translationY = 0f
        continueButton.setOnClickListener(null)
        stayButton.setOnClickListener(null)
        continueButton.isPressed = false
        stayButton.isPressed = false
        onShowingChanged?.invoke(false)
    }

    private fun button(value: String, primary: Boolean) = label(13, 0xFFFFF5E9.toInt(), bold = true).apply {
        id = View.generateViewId()
        text = value
        gravity = Gravity.CENTER
        // On the Quest one pinch presses the button (a first press would only focus it), and the pointer lights it.
        isFocusableInTouchMode = television && !CameoSpatial.active
        isFocusable = true
        defaultFocusHighlightEnabled = false
        if (television) {
            // The kit's buttons: black at 50% with white 29 point Bold type; white at 90% with black type under
            // focus, when the button grows from 455 to 472.6 points on a shadow.
            kit(29f, 36f, 700)
            fun plate(color: Int) = GradientDrawable().apply { cornerRadius = pt(12f).toFloat(); setColor(color) }
            background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), plate(CameoTvKit.PLATE))
                addState(intArrayOf(android.R.attr.state_hovered), plate(CameoTvKit.PLATE))
                addState(intArrayOf(), plate(0x80000000.toInt()))
            }
            setTextColor(ColorStateList(arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf(android.R.attr.state_hovered), intArrayOf()),
                intArrayOf(CameoTvKit.INK, CameoTvKit.INK, CameoTvKit.TEXT)))
            setOnFocusChangeListener { view, focused ->
                val zoom = if (focused) 472.6f / 455f else 1f
                view.animate().cancel()
                if (ValueAnimator.areAnimatorsEnabled() && view.isLaidOut)
                    view.animate().scaleX(zoom).scaleY(zoom).translationZ(if (focused) pt(12f).toFloat() else 0f).setDuration(150L).start()
                else { view.scaleX = zoom; view.scaleY = zoom; view.translationZ = if (focused) pt(12f).toFloat() else 0f }
            }
        } else {
        background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), shape(0xFFFFF1DF.toInt(), 11))
            addState(intArrayOf(android.R.attr.state_pressed), shape(0x66473629, 11))
            addState(intArrayOf(), shape(if (primary) 0x49DCC3A7 else 0x22FDE8D6, 11))
        }
        setTextColor(ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()),
            intArrayOf(0xFF282015.toInt(), 0xFFFFF5E9.toInt()),
        ))
        }
        accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = "android.widget.Button"
            }
        }
    }

    private fun label(size: Int, color: Int, bold: Boolean) = TextView(parent.context).apply {
        textSize = size.toFloat()
        setTextColor(color)
        includeFontPadding = false
        if (bold) typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
    }

    private fun shape(color: Int, radius: Int, edge: Int? = null) = GradientDrawable().apply {
        cornerRadius = dp(radius).toFloat()
        setColor(color)
        edge?.let { setStroke(dp(1), it) }
    }

    private fun dp(value: Int) = (value * parent.resources.displayMetrics.density).roundToInt().coerceAtLeast(1)

    /** Kit points to pixels on the TV (the kit's screen is 1920 points wide). */
    private fun pt(points: Float) = (points * parent.resources.displayMetrics.widthPixels / 1920f).roundToInt().coerceAtLeast(1)

    /** The kit's type: size and line in points, in Medium (500) or Bold (700), with a shadow for reading over video. */
    private fun TextView.kit(size: Float, line: Float, weight: Int) {
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, CameoTvTextStyle.size(pt(size).toFloat()))
        typeface = CameoTvPlayerChrome.typeface(context, weight)
        androidx.core.widget.TextViewCompat.setLineHeight(this, CameoTvTextStyle.size(pt(line).toFloat()).toInt())
        setShadowLayer(pt(8f).toFloat(), 0f, pt(1f).toFloat(), 0x80000000.toInt())
    }
}
