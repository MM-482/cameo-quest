package dev.pov.tv

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout

/** A header shortcut to the active player. The mini-player retains the only video output. */
internal class CameoTvNowPlaying(context: Context, private val theme: ThemeSpec, onOpen: () -> Unit) :
    FrameLayout(context) {
    private val ui = ConceptUi(context, theme)
    private val style = CameoTvControlStyle(ui, theme.palette)
    private val icon = NavigationIconView(context, "nowplaying", theme.palette.text)
    private val caption = ui.text("Now playing", 11, theme.palette.text, bold = true).apply { maxLines = 1 }
    private val title = ui.text("", 9, theme.palette.muted).apply { maxLines = 1 }

    init {
        id = View.generateViewId()
        tag = "nav:nowplaying"
        isFocusableInTouchMode = true
        isClickable = true
        descendantFocusability = FOCUS_BLOCK_DESCENDANTS
        val row = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPaddingRelative(ui.px(9), 0, ui.px(9), 0)
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            addView(icon, LinearLayout.LayoutParams(ui.px(16), ui.px(16)).apply { marginEnd = ui.px(7) })
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(caption)
                addView(title)
            }, LinearLayout.LayoutParams(0, -2, 1f))
        }
        addView(row, LayoutParams(-1, -1))
        setOnFocusChangeListener { _, focused -> paint(focused) }
        setOnClickListener { onOpen() }
        paint(false)
    }

    private var brand: View? = null

    fun attachTo(header: FrameLayout, firstTab: View) {
        // While something is playing this chip takes the wordmark's place, clear of the centred tab bar.
        brand = header.findViewWithTag<View>("cameo-tv:brand")?.also { it.visibility = View.INVISIBLE }
        ui.place(header, this, CameoTvSafeArea.SIDE, CameoTvRenderer.BAR_TOP, 114, CameoTvRenderer.BAR_HEIGHT)
        firstTab.nextFocusLeftId = id
        nextFocusLeftId = id
        nextFocusRightId = firstTab.id
        nextFocusUpId = id
        if (CameoTvGlassPreferences.motionEnabled(context)) {
            alpha = .72f
            translationX = -ui.px(5).toFloat()
            animate().alpha(1f).translationX(0f).setDuration(160L).setInterpolator(DecelerateInterpolator()).start()
        }
    }

    override fun onDetachedFromWindow() {
        brand?.visibility = View.VISIBLE
        brand = null
        super.onDetachedFromWindow()
    }

    fun update(name: String, status: String) {
        if (title.text != name) title.text = name
        val description = "Now playing. $name. $status. Return to video."
        if (contentDescription != description) contentDescription = description
    }

    private fun paint(focused: Boolean) {
        if (background !is CameoTvLiquidGlass) background =
            CameoTvLiquidGlass(resources.displayMetrics.density, CameoTvLiquidGlass.mode(context))
        val focusInk = 0xFF1C1C1E.toInt()
        val ink = if (focused) focusInk else theme.palette.text
        caption.setTextColor(ink)
        title.setTextColor(if (focused) focusInk else theme.palette.muted)
        icon.tint = ink
    }
}
