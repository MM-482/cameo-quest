package dev.pov.tv

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Cameo in a visionOS-style room (the Meta Quest build): Cameo runs in a window, and visionOS's tab bar stands beside
 * the window as an ornament (drawn by the Quest scene). This is what the two share: the places Cameo can go, the one
 * it is on, a way to open one, and the window's glass.
 */
internal object CameoSpatial {
    /** True in the Quest build. */
    val active: Boolean get() = BuildConfig.BUILD_TYPE == "quest"

    data class Place(val key: String, val label: String)

    @Volatile var places: List<Place> = emptyList()
        private set
    @Volatile var selected: String = ""
        private set
    @Volatile private var opener: ((String) -> Unit)? = null
    private val watchers = CopyOnWriteArrayList<() -> Unit>()
    private val main = Handler(Looper.getMainLooper())

    /** Cameo's window offers its places and how to open one. */
    fun offer(places: List<Place>, open: (String) -> Unit) {
        this.places = places
        opener = open
        changed()
    }

    fun select(key: String?) {
        if (key.isNullOrBlank() || key == selected) return
        selected = key
        changed()
    }

    /** The ornament opens a place in Cameo's window. */
    fun open(key: String) {
        val open = opener ?: return
        main.post { open(key) }
    }

    /**
     * True while Cameo's player is on screen in the window. visionOS dims the room around a playing video and the
     * window's tab bar steps aside for it; the Quest scene does the same while this is true.
     */
    @Volatile var playerShown: Boolean = false
        private set

    fun playerOnScreen(shown: Boolean) {
        if (playerShown == shown) return
        playerShown = shown
        if (!shown) theater = false
        changed()
    }

    /**
     * Theater: while a film plays the room goes completely dark and the window becomes a cinema screen, far larger and
     * further away. Chosen from the player's bar; leaving the player ends it.
     */
    @Volatile var theater: Boolean = false
        private set

    fun theater(on: Boolean) {
        val wanted = on && playerShown
        if (theater == wanted) return
        theater = wanted
        changed()
    }

    fun watch(watcher: () -> Unit) { watchers += watcher }
    fun unwatch(watcher: () -> Unit) { watchers -= watcher }
    private fun changed() = main.post { watchers.forEach { it() } }

    /**
     * visionOS lights what you look at; on the Quest, what the pointer rests on takes focus, so Cameo's own focus
     * look answers the pointer. True when a view under ([x], [y]) took focus.
     */
    fun focusUnder(root: View, x: Float, y: Float): Boolean {
        val target = deepestFocusable(root, x.toInt(), y.toInt()) ?: return false
        return steadyFocus(target)
    }

    private val hit = Rect()
    private val at = IntArray(2)

    private fun deepestFocusable(view: View, x: Int, y: Int): View? {
        if (!view.isShown) return null
        view.getLocationInWindow(at)
        hit.set(at[0], at[1], at[0] + view.width, at[1] + view.height)
        if (!hit.contains(x, y)) return null
        if (view is ViewGroup) {
            for (index in view.childCount - 1 downTo 0) {
                deepestFocusable(view.getChildAt(index), x, y)?.let { return it }
            }
        }
        return view.takeIf { it.isFocusable && it.isEnabled }
    }

    /**
     * The window's glass, after visionOS's (#808080 at 30% in Luminosity over a 100 point blur, a 1.4 point edge of
     * light from white at 40% to nothing and back to white at 10%): the Quest cannot blur the room behind an app, so
     * the glass is a deeper, nearly even grey that keeps the room faintly visible, with the kit's edge of light, and
     * visionOS's window corners (46 points).
     */
    class WindowGlass(private val corner: Float, private val edgeWidth: Float, colour: Int = GLASS) : Drawable() {
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = colour }
        private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = edgeWidth }
        private val area = RectF()

        override fun onBoundsChange(bounds: Rect) {
            super.onBoundsChange(bounds)
            edge.shader = LinearGradient(bounds.left.toFloat(), bounds.top.toFloat(), bounds.right.toFloat(), bounds.bottom.toFloat(),
                intArrayOf(0x66FFFFFF, 0x00FFFFFF, 0x00FFFFFF, 0x1AFFFFFF), floatArrayOf(0f, .37f, .57f, 1f), Shader.TileMode.CLAMP)
        }

        override fun draw(canvas: Canvas) {
            area.set(bounds)
            canvas.drawRoundRect(area, corner, corner, fill)
            val half = edgeWidth / 2f
            area.inset(half, half)
            canvas.drawRoundRect(area, corner - half, corner - half, edge)
        }

        override fun getOutline(outline: Outline) = outline.setRoundRect(bounds, corner)
        override fun setAlpha(alpha: Int) { fill.alpha = alpha }
        override fun setColorFilter(colorFilter: ColorFilter?) { fill.colorFilter = colorFilter }
        @Deprecated("Drawable opacity") override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    /** visionOS's hover plate behind a control: nothing at rest, lighter when pointed at or focused, more when pressed. */
    fun hoverPlate(oval: Boolean, corner: Float = 0f, rest: Int = 0) = android.graphics.drawable.StateListDrawable().apply {
        fun plate(color: Int) = android.graphics.drawable.GradientDrawable().apply {
            if (oval) shape = android.graphics.drawable.GradientDrawable.OVAL else cornerRadius = corner
            setColor(color)
        }
        addState(intArrayOf(android.R.attr.state_pressed), plate(0x4DFFFFFF))
        addState(intArrayOf(android.R.attr.state_hovered), plate(CameoTvKit.VISION_HOVER))
        addState(intArrayOf(android.R.attr.state_focused), plate(CameoTvKit.VISION_HOVER))
        addState(intArrayOf(), plate(rest))
    }

    /**
     * visionOS's back button: a 44 point glass circle with a chevron, at the window's top leading corner, 24 points in.
     * The Quest has no remote, so without it a page opened from another could not be left.
     */
    fun backButton(context: android.content.Context, point: Float, back: () -> Unit): View =
        android.widget.ImageView(context).apply {
            tag = "cameo-vision:back"
            contentDescription = "Back"
            background = WindowGlass(22f * point, 1.4f * point)
            foreground = hoverPlate(oval = true)
            setImageDrawable(Chevron(point))
            scaleType = android.widget.ImageView.ScaleType.CENTER
            isClickable = true
            isFocusable = true
            elevation = 12f * point
            setOnClickListener { back() }
        }

    /**
     * One pinch for a press in a dialog too. Cameo's pop-ups (Search, profiles, quick settings, option sheets, alerts)
     * are windows of their own, so the main window's pointer focus never reached them, and every control that takes
     * focus on a first press needed a second pinch: Search's keyboard typed a letter every other pinch (2026-12-06).
     * Here the control under the pointer takes focus as the pointer rests on it and as a pinch starts, as in the main
     * window. Everything else the dialog does is left as it is (its own window callback still handles every event).
     */
    fun pointerFocus(dialog: android.app.Dialog) {
        if (!active) return
        val window = dialog.window ?: return
        val original = window.callback ?: return
        if (java.lang.reflect.Proxy.isProxyClass(original.javaClass)) return
        window.callback = java.lang.reflect.Proxy.newProxyInstance(android.view.Window.Callback::class.java.classLoader,
            arrayOf(android.view.Window.Callback::class.java)) { _, method, args ->
            val event = args?.firstOrNull() as? android.view.MotionEvent
            if (event != null) {
                val starts = when (method.name) {
                    "dispatchTouchEvent" -> event.actionMasked == android.view.MotionEvent.ACTION_DOWN
                    "dispatchGenericMotionEvent" -> event.actionMasked == android.view.MotionEvent.ACTION_HOVER_MOVE ||
                        event.actionMasked == android.view.MotionEvent.ACTION_HOVER_ENTER
                    else -> false
                }
                if (starts) window.peekDecorView()?.let { focusUnder(it, event.x, event.y) }
            }
            try { if (args == null) method.invoke(original) else method.invoke(original, *args) }
            catch (failure: java.lang.reflect.InvocationTargetException) { throw failure.targetException ?: failure }
        } as android.view.Window.Callback
    }

    /** visionOS's close button: a 44 point glass circle with an xmark, for a sheet the Quest has no Back key to leave. */
    fun closeButton(context: android.content.Context, point: Float, close: () -> Unit): View =
        android.widget.ImageView(context).apply {
            tag = "cameo-vision:close"
            contentDescription = "Close"
            background = WindowGlass(22f * point, 1.4f * point)
            foreground = hoverPlate(oval = true)
            setImageDrawable(XMark(point))
            scaleType = android.widget.ImageView.ScaleType.CENTER
            isClickable = true
            isFocusable = true
            setOnClickListener { close() }
        }

    /** xmark, drawn: 13 points across, a 2.2 point rounded stroke. */
    private class XMark(private val point: Float) : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFFFFFF.toInt(); style = Paint.Style.STROKE; strokeWidth = 2.2f * point; strokeCap = Paint.Cap.ROUND
        }
        override fun getIntrinsicWidth() = (14f * point).toInt()
        override fun getIntrinsicHeight() = (14f * point).toInt()
        override fun draw(canvas: Canvas) {
            val reach = 6.5f * point
            val x = bounds.exactCenterX(); val y = bounds.exactCenterY()
            canvas.drawLine(x - reach, y - reach, x + reach, y + reach, paint)
            canvas.drawLine(x - reach, y + reach, x + reach, y - reach, paint)
        }
        override fun setAlpha(alpha: Int) { paint.alpha = alpha }
        override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
        @Deprecated("Drawable opacity") override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    /** visionOS's Regular capsule button (44 points tall, 20 either side, Semibold 17) on a dark cover. */
    fun capsuleButton(context: android.content.Context, label: String, point: Float, run: () -> Unit): android.widget.TextView =
        android.widget.TextView(context).apply {
            text = label
            gravity = android.view.Gravity.CENTER
            setTextColor(0xFFFFFFFF.toInt())
            typeface = CameoTvPlayerChrome.typeface(context, 590)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, CameoTvTextStyle.size(17f * point))
            includeFontPadding = false
            minHeight = (44f * point).toInt()
            setPadding((20f * point).toInt(), 0, (20f * point).toInt(), 0)
            background = hoverPlate(oval = false, corner = 22f * point, rest = CameoTvKit.VISION_PLATTER)
            isClickable = true
            isFocusable = true
            setOnClickListener { run() }
        }

    /** chevron.left, drawn: 10 by 17 points, a 2.2 point rounded stroke. */
    private class Chevron(private val point: Float) : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFFFFFF.toInt(); style = Paint.Style.STROKE; strokeWidth = 2.4f * point
            strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
        }
        private val line = android.graphics.Path()
        override fun getIntrinsicWidth() = (12f * point).toInt()
        override fun getIntrinsicHeight() = (19f * point).toInt()
        override fun draw(canvas: Canvas) {
            val b = bounds
            val w = 12f * point; val h = 19f * point
            val left = b.exactCenterX() - w / 2f + 2.5f * point
            val top = b.exactCenterY() - h / 2f + 1.5f * point
            line.rewind()
            line.moveTo(left + 7.5f * point, top)
            line.lineTo(left, top + 8f * point)
            line.lineTo(left + 7.5f * point, top + 16f * point)
            canvas.drawPath(line, paint)
        }
        override fun setAlpha(alpha: Int) { paint.alpha = alpha }
        override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
        @Deprecated("Drawable opacity") override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    /**
     * Cameo's window root on the Quest: it cuts its own rounded shape on every frame and wipes the corners outside it.
     * The window is see-through with no background of its own, so nothing else ever cleared those corners: pictures
     * left there by earlier frames showed through them and flickered as the buffers turned over (seen 2026-12-06).
     */
    class RoundedWindowFrame(context: android.content.Context) : android.widget.FrameLayout(context) {
        private val shape = android.graphics.Path()
        private val corners = android.graphics.Path()
        private val wipe = Paint().apply { xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.CLEAR) }
        private var radius = 0f

        init { setWillNotDraw(false) }

        fun corner(radius: Float) { this.radius = radius; shapeFor(width, height); invalidate() }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            shapeFor(w, h)
        }

        private fun shapeFor(w: Int, h: Int) {
            shape.rewind()
            shape.addRoundRect(0f, 0f, w.toFloat(), h.toFloat(), radius, radius, android.graphics.Path.Direction.CW)
            corners.rewind()
            corners.fillType = android.graphics.Path.FillType.EVEN_ODD
            corners.addRect(0f, 0f, w.toFloat(), h.toFloat(), android.graphics.Path.Direction.CW)
            corners.addPath(shape)
        }

        override fun draw(canvas: Canvas) {
            if (radius <= 0f) { super.draw(canvas); return }
            canvas.drawPath(corners, wipe)
            val saved = canvas.save()
            canvas.clipPath(shape)
            super.draw(canvas)
            canvas.restoreToCount(saved)
        }
    }

    /**
     * Focus from the pointer (hover, or the start of a pinch) without moving any page: the TV design scrolls whatever has
     * focus into view, so pointing near the bottom focused the row below, which scrolled the page, which put the next
     * row under the pointer, down to the end. Pinch-drag is how pages scroll on the Quest.
     */
    @Volatile var pointerFocusing = false
        private set

    fun steadyFocus(target: View): Boolean {
        if (target.isFocused) return true
        val hint = target.revealOnFocusHint
        pointerFocusing = true
        target.revealOnFocusHint = false
        return try { target.requestFocus() } finally {
            target.revealOnFocusHint = hint
            pointerFocusing = false
        }
    }

    /** visionOS's corners for a window, and its glass as Cameo can show it on the Quest. */
    const val WINDOW_CORNER_POINTS = 46f
    const val GLASS = 0xC2303033.toInt()
    /** The window's own glass made solid: the glass as it looks over the dark room (#303033 at 76% over black). */
    const val WINDOW_FILL = 0xFF242427.toInt()

    /** A view clipped to visionOS's window corners. */
    fun roundWindow(view: View, corner: Float) {
        view.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(target: View, outline: Outline) = outline.setRoundRect(0, 0, target.width, target.height, corner)
        }
        view.clipToOutline = true
    }
}
