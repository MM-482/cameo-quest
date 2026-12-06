package dev.pov.tv

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.media3.ui.PlayerView

/**
 * tvOS's picture in picture while browsing: the video itself, with rounded corners, a hairline of light on its
 * edge and a soft shadow, in a corner of the screen (570 by 320 points with 24 point corners in Apple's tvOS
 * design kit). A small glass caption lies on it. Select returns to the video, holding Select opens its options
 * (which can move the picture to another corner), and the corner is remembered.
 */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
internal class CameoTvPictureInPicture(private val context: Context, theme: ThemeSpec) {
    enum class Corner { BOTTOM_END, BOTTOM_START, TOP_START, TOP_END }

    private val ui = ConceptUi(context, theme)
    private val prefs = context.applicationContext.getSharedPreferences("cameo_tv_glass", Context.MODE_PRIVATE)
    var corner: Corner = Corner.entries.getOrNull(prefs.getInt("pip_corner", 0)) ?: Corner.BOTTOM_END
        private set

    val video = PlayerView(context).apply {
        useController = false
        setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
        isFocusable = false
        isFocusableInTouchMode = false
        isClickable = false
        descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        setShutterBackgroundColor(Color.BLACK)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }
    /** The kit's label on the picture: 29 point Medium, centred near its foot over a shade. */
    val title: TextView = ui.text("", 14, Color.WHITE).apply {
        maxLines = 1
        tag = "cameo-tv:pip-title"
        gravity = Gravity.CENTER
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, CameoTvTextStyle.size(14.5f * ui.scale))
    }
    private val status: TextView = ui.text("", 10, 0xCCFFFFFF.toInt()).apply { maxLines = 1; tag = "cameo-tv:pip-status"; visibility = View.GONE }

    val frame: FrameLayout = object : FrameLayout(context) {
        // A pointer (the Quest's controller, a mouse) picks the control it rests on, and a press acts on the
        // control under it. The remote keeps choosing with left and right.
        override fun dispatchHoverEvent(event: android.view.MotionEvent): Boolean {
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_HOVER_ENTER, android.view.MotionEvent.ACTION_HOVER_MOVE -> point(event.x, event.y)
                // Hover also ends when a pinch begins, on the spot: only a pointer that left lets go of the choice.
                android.view.MotionEvent.ACTION_HOVER_EXIT ->
                    if (event.x < 0f || event.y < 0f || event.x >= width || event.y >= height) point(-1f, -1f)
            }
            return super.dispatchHoverEvent(event)
        }

        override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean {
            if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN) point(event.x, event.y)
            return super.dispatchTouchEvent(event)
        }
    }.apply {
        id = View.generateViewId()
        tag = "cameo-tv:pip"
        isFocusable = true
        isFocusableInTouchMode = true
        isClickable = true
        defaultFocusHighlightEnabled = false
        // The video surface lies behind this window and shows through the hole its view clears in it. Clipping
        // the frame to its rounded outline rounds that hole, so the video's own corners are round and nothing
        // stands behind them. The black is only seen until the first picture and beside a narrower video.
        background = ui.rounded(Color.BLACK, RADIUS)
        outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
        clipToOutline = true
        elevation = ui.px(14).toFloat()
    }

    private var captionView: View? = null
    private var controlLine: View? = null
    private val controls = mutableListOf<Control>()
    private val controlName: TextView = ui.text("", 10, Color.WHITE).apply {
        tag = "cameo-tv:pip-control-name"
        gravity = Gravity.CENTER
        maxLines = 1
        ellipsize = null
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, CameoTvTextStyle.size(pt(21f).toFloat()))
        setShadowLayer(pt(6f).toFloat(), 0f, pt(1f).toFloat(), 0x99000000.toInt())
        visibility = View.GONE
    }

    init {
        frame.addView(video, FrameLayout.LayoutParams(-1, -1))
        // The hairline of light on the picture's edge. Because this view draws over the whole picture, the
        // system also stops treating that part of the window as see-through, which would bring the video's
        // square corners back in front of the page.
        frame.addView(View(context).apply {
            tag = "cameo-tv:pip-edge"
            background = GradientDrawable().apply {
                cornerRadius = ui.px(RADIUS).toFloat()
                setColor(Color.TRANSPARENT)
                setStroke(ui.px(1).coerceAtLeast(1), 0x29FFFFFF)
            }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, FrameLayout.LayoutParams(-1, -1))
        // The kit's shade under the label: black at 60% at the picture's foot, 40% a little above, clear at its top.
        val caption = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            tag = "cameo-tv:pip-caption"
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP,
                intArrayOf(0x99000000.toInt(), 0x66000000, 0x00000000)).apply {
                if (android.os.Build.VERSION.SDK_INT >= 29) setColors(intArrayOf(0x99000000.toInt(), 0x66000000, 0x00000000), floatArrayOf(0f, .29f, 1f))
            }
            setPadding(ui.px(12), 0, ui.px(12), ui.px(8))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            addView(title, LinearLayout.LayoutParams(-1, ui.px(19)))
            addView(status, LinearLayout.LayoutParams(-2, -2))
        }
        frame.addView(caption, FrameLayout.LayoutParams(-1, -1))
        captionView = caption
        // The kit's controls, shown while the picture has focus: three round buttons 90 points apart, their
        // centres 235 points down the picture, and the chosen one's name under it.
        val line = LinearLayout(context).apply {
            tag = "cameo-tv:pip-controls"
            gravity = Gravity.CENTER
            clipChildren = false
            clipToPadding = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            visibility = View.GONE
        }
        for (kind in 0..2) {
            val control = Control(kind)
            controls += control
            // Each control's view is 150 points square, overlapping its neighbours, so its shadow has room.
            line.addView(control, LinearLayout.LayoutParams(pt(150f), pt(150f)).apply { marginStart = -pt(30f); marginEnd = -pt(30f) })
        }
        controlLine = line
        frame.addView(line, FrameLayout.LayoutParams(-2, pt(150f), Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = pt(160f) })
        // (The kit's label box is 110 points; a longer name such as "Full Screen" is given the room to show whole.)
        frame.addView(controlName, FrameLayout.LayoutParams(pt(200f), pt(28f), Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = pt(282f) })
    }

    /** The chosen control while the picture has focus: 0 returns to the video, 1 moves the picture, 2 closes it. */
    var chosen = FULL_SCREEN
        private set

    /** Moves the choice left (-1) or right (1); false at either end, where focus may leave the picture. */
    fun move(direction: Int): Boolean {
        pointing = false
        val next = (chosen + direction).coerceIn(0, controls.lastIndex)
        if (next == chosen) return false
        chosen = next
        paintControls()
        return true
    }

    private fun paintControls() {
        val shown = if (pointing) pointed else chosen
        controls.forEachIndexed { index, control -> control.lit = index == shown }
        controlName.text = CONTROL_NAMES[shown.coerceAtLeast(0)]
        controlName.translationX = (shown.coerceAtLeast(0) - 1) * pt(90f).toFloat()
        controlName.alpha = if (shown < 0) 0f else 1f
    }

    private var pointing = false
    private var pointed = -1

    /**
     * The control under a pointer at ([x], [y]) lights and becomes the choice; anywhere else on the picture nothing
     * is lit and a press returns to the video.
     */
    private fun point(x: Float, y: Float) {
        val line = controlLine
        pointing = x >= 0f && y >= 0f
        pointed = if (!pointing || line == null || line.visibility != View.VISIBLE) -1 else controls.indexOfFirst { control ->
            val cx = line.left + control.left + control.width / 2f
            val cy = line.top + control.top + control.height / 2f
            kotlin.math.hypot(x - cx, y - cy) <= control.width * 50f / 150f
        }
        chosen = if (pointed >= 0) pointed else FULL_SCREEN
        if (line?.visibility == View.VISIBLE) paintControls()
    }

    /** Kit points to pixels (the kit's screen is 1920 points wide). */
    private fun pt(points: Float) = (points * ui.scale / 2f + .5f).toInt()

    /**
     * One of the kit's round controls. At rest a 70 point disc (#1E1E1E at 40% with a hairline; the close control
     * red at 30%) with a white (or red) glyph; chosen, a 90 point disc, white at 75% on a shadow, with a black glyph.
     */
    private inner class Control(private val kind: Int) : View(context) {
        var lit = false
            set(value) { if (field != value) { field = value; invalidate() } }
        private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            strokeCap = android.graphics.Paint.Cap.ROUND
            strokeJoin = android.graphics.Paint.Join.ROUND
        }
        private val shape = android.graphics.Path()

        override fun onDraw(canvas: android.graphics.Canvas) {
            val unit = width / 150f
            val cx = width / 2f
            val cy = height / 2f
            val radius = (if (lit) 45f else 35f) * unit
            paint.style = android.graphics.Paint.Style.FILL
            if (lit) {
                paint.setShadowLayer(15f * unit, 0f, 7.5f * unit, 0x66000000)
                paint.color = 0xBFFFFFFF.toInt()
                canvas.drawCircle(cx, cy, radius, paint)
                paint.clearShadowLayer()
            } else {
                paint.color = if (kind == CLOSE) 0x1A828282 else 0x661E1E1E
                canvas.drawCircle(cx, cy, radius, paint)
                if (kind == CLOSE) { paint.color = 0x4DFF453A; canvas.drawCircle(cx, cy, radius, paint) }
                paint.style = android.graphics.Paint.Style.STROKE
                paint.strokeWidth = unit
                paint.color = 0x1AFFFFFF
                canvas.drawCircle(cx, cy, radius - unit / 2f, paint)
            }
            paint.style = android.graphics.Paint.Style.STROKE
            paint.strokeWidth = (if (lit) 3.6f else 2.9f) * unit
            paint.color = if (lit) 0xFF000000.toInt() else if (kind == CLOSE) 0xFFFF453A.toInt() else Color.WHITE
            val g = (if (lit) 12.5f else 10f) * unit
            when (kind) {
                FULL_SCREEN -> {
                    // Two arrows pointing apart: to the whole screen.
                    val head = g * .62f
                    canvas.drawLine(cx - g * .22f, cy + g * .22f, cx - g, cy + g, paint)
                    canvas.drawLine(cx + g * .22f, cy - g * .22f, cx + g, cy - g, paint)
                    shape.rewind()
                    shape.moveTo(cx - g, cy + g - head); shape.lineTo(cx - g, cy + g); shape.lineTo(cx - g + head, cy + g)
                    shape.moveTo(cx + g, cy - g + head); shape.lineTo(cx + g, cy - g); shape.lineTo(cx + g - head, cy - g)
                    canvas.drawPath(shape, paint)
                }
                MOVE -> {
                    // A screen with the small picture in one corner: to another corner.
                    canvas.drawRoundRect(cx - g * 1.25f, cy - g * .9f, cx + g * 1.25f, cy + g * .9f, g * .28f, g * .28f, paint)
                    paint.style = android.graphics.Paint.Style.FILL
                    canvas.drawRoundRect(cx + g * .1f, cy, cx + g * .85f, cy + g * .5f, g * .12f, g * .12f, paint)
                }
                else -> {
                    val reach = g * .78f
                    canvas.drawLine(cx - reach, cy - reach, cx + reach, cy + reach, paint)
                    canvas.drawLine(cx - reach, cy + reach, cx + reach, cy - reach, paint)
                }
            }
        }
    }

    fun update(name: String, playback: String) {
        // The kit shows one label. While the video is not playing, that state leads the label.
        val line = if (playback == "Playing") name else "$playback  ·  $name"
        if (title.text != line) title.text = line
        if (status.text != playback) status.text = playback
        val description = "Return to video. $name. $playback."
        if (frame.contentDescription != description) frame.contentDescription = description
    }

    /**
     * With focus the kit shows the three controls in place of the label; the picture itself keeps its size and
     * gains no ring.
     */
    fun focus(focused: Boolean) {
        if (focused && !pointing) { chosen = FULL_SCREEN; paintControls() }
        controlLine?.visibility = if (focused) View.VISIBLE else View.GONE
        controlName.visibility = if (focused) View.VISIBLE else View.GONE
        captionView?.visibility = if (focused) View.GONE else View.VISIBLE
        frame.foreground = null
    }

    fun layout(header: Int): FrameLayout.LayoutParams {
        val gravity = when (corner) {
            Corner.BOTTOM_END -> Gravity.BOTTOM or Gravity.END
            Corner.BOTTOM_START -> Gravity.BOTTOM or Gravity.START
            Corner.TOP_START -> Gravity.TOP or Gravity.START
            Corner.TOP_END -> Gravity.TOP or Gravity.END
        }
        return FrameLayout.LayoutParams(ui.px(WIDTH), ui.px(WIDTH) * 9 / 16, gravity).apply {
            marginStart = ui.px(CameoTvSafeArea.SIDE)
            marginEnd = ui.px(CameoTvSafeArea.SIDE)
            bottomMargin = ui.px(30)
            topMargin = header + ui.px(14)
        }
    }

    /** Moves the picture to the next corner (clockwise from the bottom right), gliding there. */
    fun moveToNextCorner(header: Int) {
        val from = IntArray(2).also(frame::getLocationOnScreen)
        corner = Corner.entries[(corner.ordinal + 1) % Corner.entries.size]
        prefs.edit().putInt("pip_corner", corner.ordinal).apply()
        frame.layoutParams = layout(header)
        if (!CameoTvGlassPreferences.motionEnabled(context)) return
        androidx.core.view.OneShotPreDrawListener.add(frame) {
            val to = IntArray(2).also(frame::getLocationOnScreen)
            frame.translationX = (from[0] - to[0]).toFloat()
            frame.translationY = (from[1] - to[1]).toFloat()
            frame.animate().translationX(0f).translationY(0f).setDuration(360L)
                .setInterpolator(android.view.animation.PathInterpolator(.2f, .9f, .25f, 1f)).start()
        }
    }

    companion object {
        /** The picture's width in the 960-wide logical screen (16:9): 570 points in the kit. */
        const val WIDTH = 285
        /** Its corners: 24 points in the kit. */
        const val RADIUS = 12
        const val FULL_SCREEN = 0
        const val MOVE = 1
        const val CLOSE = 2
        private val CONTROL_NAMES = listOf("Full Screen", "Move", "Close")
    }
}
