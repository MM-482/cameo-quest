package dev.pov.tv

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View

/**
 * visionOS's tab bar ("Tab Bar" in Apple's visionOS 26 kit), standing beside Cameo's window as an ornament: a glass
 * capsule (corners fully round, 12 points of padding, tabs 12 apart) holding a 44 point circle for each of Cameo's
 * places, its symbol Medium 19. The chosen place stands on a light plate with its symbol near white; the others are
 * quiet. When the pointer comes to it the bar opens out to show each name (Medium 19, 4 points after the symbol, 28
 * points of room after it), as visionOS's does when you look at it. Its unit is the kit's point (one dp here).
 */
internal class CameoQuestTabBar(context: Context) : View(context) {
    private val point = resources.displayMetrics.density
    private fun pt(value: Float) = value * point
    private val glass = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = CameoSpatial.GLASS }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = pt(1.4f) }
    private val plate = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glyph = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; strokeWidth = pt(1.9f)
    }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = pt(19f)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val area = RectF()
    private var expanded = false
    private var hovered = -1
    private val watcher: () -> Unit = { invalidate() }

    init { isClickable = true; isFocusable = false }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); CameoSpatial.watch(watcher) }
    override fun onDetachedFromWindow() { CameoSpatial.unwatch(watcher); super.onDetachedFromWindow() }

    private val places get() = CameoSpatial.places

    /**
     * The open tab's width as the kit sizes it: the 44 point symbol box, 4 points, the longest name, 28 points after it
     * (126 points for the kit's own names). It was a fixed 160, wider than visionOS's, so the open bar spread further
     * over the window than visionOS's does.
     */
    private fun openTab(): Float {
        val longest = CameoSpatial.places.maxOfOrNull { label.measureText(it.label) } ?: 0f
        return (TAB + 4f + longest / point + 28f).coerceIn(126f, EXPANDED_TAB)
    }

    private fun barWidth() = if (expanded) pt(PAD * 2 + openTab()) else pt(COLLAPSED)
    private fun barHeight(count: Int) = pt(PAD * 2 + count * TAB + (count - 1).coerceAtLeast(0) * GAP)
    private fun barTop(count: Int) = (height - barHeight(count)) / 2f

    override fun onDraw(canvas: Canvas) {
        val list = places
        if (list.isEmpty()) return
        val top = barTop(list.size)
        area.set(0f, top, barWidth(), top + barHeight(list.size))
        val corner = pt(34f)
        canvas.drawRoundRect(area, corner, corner, glass)
        edge.shader = LinearGradient(area.left, area.top, area.right, area.bottom,
            intArrayOf(0x66FFFFFF, 0x00FFFFFF, 0x00FFFFFF, 0x1AFFFFFF), floatArrayOf(0f, .37f, .57f, 1f), Shader.TileMode.CLAMP)
        val inset = edge.strokeWidth / 2f
        area.inset(inset, inset)
        canvas.drawRoundRect(area, corner - inset, corner - inset, edge)
        list.forEachIndexed { index, place ->
            val y = top + pt(PAD + index * (TAB + GAP))
            val chosen = place.key == CameoSpatial.selected
            val lit = index == hovered
            if (chosen || lit) {
                // The kit's plate: white at 7% and #5E5E5E at 18% in Color Dodge over the glass; the hovered one a
                // little lighter, as visionOS's hover glow.
                plate.color = if (chosen) CHOSEN_PLATE else HOVER_PLATE
                val right = if (expanded) pt(PAD + openTab()) else pt(PAD + TAB)
                area.set(pt(PAD), y, right, y + pt(TAB))
                canvas.drawRoundRect(area, pt(TAB / 2f), pt(TAB / 2f), plate)
            }
            val ink = if (chosen || lit) CHOSEN_INK else QUIET_INK
            glyph.color = ink
            label.color = ink
            drawGlyph(canvas, place.key, pt(PAD + TAB / 2f), y + pt(TAB / 2f))
            if (expanded) {
                val baseline = y + pt(TAB / 2f) - (label.ascent() + label.descent()) / 2f
                canvas.drawText(place.label, pt(PAD + TAB + 4f), baseline, label)
            }
        }
    }

    /** Each place's symbol, drawn in strokes 19 points across (Cameo has no SF Symbols). */
    private fun drawGlyph(canvas: Canvas, key: String, cx: Float, cy: Float) {
        val s = pt(9.5f)
        val path = Path()
        when (key) {
            "home" -> {
                path.moveTo(cx - s, cy - s * .05f); path.lineTo(cx, cy - s * .9f); path.lineTo(cx + s, cy - s * .05f)
                path.moveTo(cx - s * .72f, cy - s * .3f); path.lineTo(cx - s * .72f, cy + s * .85f); path.lineTo(cx + s * .72f, cy + s * .85f)
                path.lineTo(cx + s * .72f, cy - s * .3f)
            }
            "movie", "movies" -> {
                path.addRoundRect(cx - s * .95f, cy - s * .7f, cx + s * .95f, cy + s * .7f, s * .2f, s * .2f, Path.Direction.CW)
                path.moveTo(cx - s * .5f, cy - s * .7f); path.lineTo(cx - s * .5f, cy + s * .7f)
                path.moveTo(cx + s * .5f, cy - s * .7f); path.lineTo(cx + s * .5f, cy + s * .7f)
            }
            "series", "shows" -> {
                path.addRoundRect(cx - s, cy - s * .75f, cx + s, cy + s * .5f, s * .18f, s * .18f, Path.Direction.CW)
                path.moveTo(cx - s * .45f, cy + s * .9f); path.lineTo(cx + s * .45f, cy + s * .9f)
            }
            "anime" -> {
                // A four-pointed star.
                for (i in 0 until 8) {
                    val angle = Math.toRadians(i * 45.0 - 90.0)
                    val reach = if (i % 2 == 0) s else s * .32f
                    val x = cx + (reach * Math.cos(angle)).toFloat(); val y = cy + (reach * Math.sin(angle)).toFloat()
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                path.close()
            }
            "library" -> {
                path.addRoundRect(cx - s * .9f, cy - s * .8f, cx - s * .3f, cy + s * .85f, s * .1f, s * .1f, Path.Direction.CW)
                path.addRoundRect(cx - s * .15f, cy - s * .8f, cx + s * .45f, cy + s * .85f, s * .1f, s * .1f, Path.Direction.CW)
                path.moveTo(cx + s * .6f, cy - s * .7f); path.lineTo(cx + s, cy + s * .8f)
            }
            "search" -> {
                path.addCircle(cx - s * .15f, cy - s * .15f, s * .62f, Path.Direction.CW)
                path.moveTo(cx + s * .32f, cy + s * .32f); path.lineTo(cx + s * .9f, cy + s * .9f)
            }
            "settings" -> {
                path.addCircle(cx, cy, s * .35f, Path.Direction.CW)
                for (i in 0 until 8) {
                    val angle = Math.toRadians(i * 45.0)
                    path.moveTo(cx + (s * .62f * Math.cos(angle)).toFloat(), cy + (s * .62f * Math.sin(angle)).toFloat())
                    path.lineTo(cx + (s * .92f * Math.cos(angle)).toFloat(), cy + (s * .92f * Math.sin(angle)).toFloat())
                }
            }
            else -> path.addCircle(cx, cy, s * .25f, Path.Direction.CW)
        }
        canvas.drawPath(path, glyph)
    }

    private fun indexAt(y: Float): Int {
        val list = places
        val top = barTop(list.size) + pt(PAD)
        val index = ((y - top) / pt(TAB + GAP)).toInt()
        val within = (y - top) - index * pt(TAB + GAP) in 0f..pt(TAB)
        return if (y >= top && index in list.indices && within) index else -1
    }

    /**
     * Closing waits a moment: Android ends a pointer's hover the instant a pinch begins (and starts it again after), so
     * closing at once made the bar snap shut and open again on every press, and a press could land on the closed bar.
     */
    private val collapse = Runnable { expanded = false; hovered = -1; invalidate() }

    override fun onHoverEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE -> {
                removeCallbacks(collapse)
                val opening = !expanded && event.x <= barWidth()
                if (opening) expanded = true
                val now = if (event.x <= barWidth()) indexAt(event.y) else -1
                if (opening || now != hovered) { hovered = now; invalidate() }
            }
            MotionEvent.ACTION_HOVER_EXIT -> { removeCallbacks(collapse); postDelayed(collapse, CLOSE_AFTER_MS) }
        }
        return true
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                removeCallbacks(collapse)
                if (!expanded && event.x <= barWidth()) { expanded = true; invalidate() }
            }
            MotionEvent.ACTION_UP -> {
                if (event.x <= barWidth()) indexAt(event.y).takeIf { it >= 0 }?.let { places.getOrNull(it) }?.let { place ->
                    CameoSpatial.open(place.key)
                    performClick()
                }
                // Hover normally resumes after a press; if it does not, the bar still closes.
                removeCallbacks(collapse)
                postDelayed(collapse, CLOSE_AFTER_MS * 3)
            }
            MotionEvent.ACTION_CANCEL -> { removeCallbacks(collapse); postDelayed(collapse, CLOSE_AFTER_MS) }
        }
        return true
    }

    override fun performClick(): Boolean { super.performClick(); return true }

    companion object {
        /** How long the bar stays open after the pointer leaves it. */
        const val CLOSE_AFTER_MS = 450L
        /** The kit's tab bar, in points. */
        const val PAD = 12f
        const val GAP = 12f
        const val TAB = 44f
        const val COLLAPSED = 68f
        const val EXPANDED_TAB = 160f
        const val EXPANDED = PAD * 2 + EXPANDED_TAB
        /** The ornament's panel: wide enough to open out, tall enough for eight places. */
        const val PANEL_WIDTH = EXPANDED
        const val PANEL_HEIGHT = PAD * 2 + 8 * TAB + 7 * GAP
        /** The kit's colours, worked out over the glass: the chosen plate, the hover glow, the chosen and quiet ink. */
        const val CHOSEN_PLATE = 0xFF48484C.toInt()
        const val HOVER_PLATE = 0xFF404044.toInt()
        const val CHOSEN_INK = 0xF5FFFFFF.toInt()
        const val QUIET_INK = 0xFF8E8E92.toInt()
    }
}

/**
 * The grab bar under a visionOS window ("Window Controls" in the kit): a capsule 136 x 10 points, white at 30%, its top
 * edge 22 points under the window. Pointed at, it widens to 176 points and brightens, as visionOS's does when looked at.
 * The whole band around it is the grab area (560 x 96 points, about 70 x 12 cm): a thin capsule at arm's length was too
 * hard to take hold of. Pinching anywhere in the band and moving moves the window (the scene makes this panel grabbable).
 * The close button beside the capsule is a panel of its own, in front, so a pinch on it closes instead of grabbing.
 */
internal class CameoQuestWindowBar(context: Context) : View(context) {
    private val point = resources.displayMetrics.density
    private fun pt(value: Float) = value * point
    private val bar = Paint(Paint.ANTI_ALIAS_FLAG)
    private val area = RectF()
    private var over = false
    /** The app's name under the bar while it is pointed at, fading in and out (0 to 1). */
    private var named = 0f
    private var fade: android.animation.ValueAnimator? = null
    private val name = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        textAlign = Paint.Align.CENTER
        textSize = pt(NAME_SIZE)
        typeface = CameoTvPlayerChrome.typeface(context, 590)
        setShadowLayer(pt(4f), 0f, pt(1f), 0x66000000)
    }
    private val label = context.applicationInfo.loadLabel(context.packageManager).toString().ifBlank { "Cameo" }

    init { contentDescription = "Move $label" }

    override fun onDraw(canvas: Canvas) {
        bar.color = if (over) 0xB3FFFFFF.toInt() else 0x4DFFFFFF
        val wide = pt(if (over) BAR_WIDTH_LIT else BAR_WIDTH)
        val left = (width - wide) / 2f
        val top = pt(CAPSULE_TOP)
        area.set(left, top, left + wide, top + pt(BAR_HEIGHT))
        canvas.drawRoundRect(area, pt(5f), pt(5f), bar)
        if (named > 0f) {
            name.alpha = (named * 0xE6).toInt()
            canvas.drawText(label, width / 2f, top + pt(BAR_HEIGHT) + pt(NAME_GAP) + pt(NAME_SIZE) * .8f - (1f - named) * pt(4f), name)
        }
    }

    override fun onHoverEvent(event: MotionEvent): Boolean {
        val now = event.actionMasked != MotionEvent.ACTION_HOVER_EXIT
        if (now != over) {
            over = now
            fade?.cancel()
            fade = android.animation.ValueAnimator.ofFloat(named, if (now) 1f else 0f).apply {
                duration = if (now) 180L else 140L
                addUpdateListener { named = it.animatedValue as Float; invalidate() }
                start()
            }
            invalidate()
        }
        return true
    }

    override fun onDetachedFromWindow() {
        fade?.cancel()
        super.onDetachedFromWindow()
    }

    companion object {
        const val BAR_WIDTH = 136f
        const val BAR_WIDTH_LIT = 176f
        const val BAR_HEIGHT = 10f
        /** The app's name under the bar while pointed at: Semibold 17, 10 points below it. */
        const val NAME_SIZE = 17f
        const val NAME_GAP = 10f
        /** From the window's bottom edge (the band's top) to the capsule's top edge. */
        const val CAPSULE_TOP = 22f
        const val PANEL_WIDTH = 560f
        const val PANEL_HEIGHT = 96f
    }
}

/** visionOS's close button: a 14 point dot 24 points before the grab bar that grows and shows its cross when pointed at. */
internal class CameoQuestCloseButton(context: Context, private val close: () -> Unit) : View(context) {
    private val point = resources.displayMetrics.density
    private fun pt(value: Float) = value * point
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cross = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeWidth = pt(1.6f); color = 0xE6FFFFFF.toInt() }
    private var over = false

    init { isClickable = true; contentDescription = "Close Cameo" }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val radius = pt(if (over) CLOSE else CLOSE / 2f)
        dot.color = if (over) CameoSpatial.GLASS else 0x4DFFFFFF
        canvas.drawCircle(cx, cy, radius, dot)
        if (over) {
            val arm = radius * .38f
            canvas.drawLine(cx - arm, cy - arm, cx + arm, cy + arm, cross)
            canvas.drawLine(cx - arm, cy + arm, cx + arm, cy - arm, cross)
        }
    }

    override fun onHoverEvent(event: MotionEvent): Boolean {
        val now = event.actionMasked != MotionEvent.ACTION_HOVER_EXIT
        if (now != over) { over = now; invalidate() }
        return true
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_UP) { performClick(); close() }
        return true
    }

    override fun performClick(): Boolean { super.performClick(); return true }

    companion object {
        const val CLOSE = 14f
        const val PANEL = 32f
        /** From the grab bar's centre to the close button's: half the widened bar, 16 points, half the dot (24 from the resting bar). */
        const val OFFSET = 88f + 16f + 7f
    }
}

/**
 * visionOS's resize handle at a window's bottom corner (the kit's arc: white, 10 points thick at its weight, following
 * the window's corner), brighter when pointed at. Dragging it away from the window makes the window larger, towards
 * it smaller. [drag] gets the drag's sideways and downward travel in kit points since the pinch began (outward
 * positive), and whether the pinch has ended.
 */
internal class CameoQuestResizeHandle(context: Context, private val leading: Boolean,
    private val drag: (outwardPoints: Float, downPoints: Float, done: Boolean) -> Unit) : View(context) {
    private val point = resources.displayMetrics.density
    private fun pt(value: Float) = value * point
    private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val area = RectF()
    private var over = false
    private var held = false
    private var startX = 0f
    private var startY = 0f

    init { isClickable = true; contentDescription = "Resize the window" }

    override fun onDraw(canvas: Canvas) {
        arc.strokeWidth = pt(if (over || held) 7f else 5f)
        arc.color = if (over || held) 0xE6FFFFFF.toInt() else 0x80FFFFFF.toInt()
        // The arc wraps the window's corner (46 points round), standing 8 points off it.
        val radius = pt(CameoSpatial.WINDOW_CORNER_POINTS * .55f)
        val cx = if (leading) width - pt(INSET) else pt(INSET)
        val cy = pt(INSET)
        area.set(cx - radius, cy - radius, cx + radius, cy + radius)
        canvas.drawArc(area, if (leading) 100f else 10f, 70f, false, arc)
    }

    override fun onHoverEvent(event: MotionEvent): Boolean {
        val now = event.actionMasked != MotionEvent.ACTION_HOVER_EXIT
        if (now != over) { over = now; invalidate() }
        return true
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> { held = true; startX = event.rawX; startY = event.rawY; invalidate() }
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val sideways = (event.rawX - startX) / point * if (leading) -1f else 1f
                val down = (event.rawY - startY) / point
                val done = event.actionMasked != MotionEvent.ACTION_MOVE
                if (done) { held = false; invalidate() }
                drag(sideways, down, done)
            }
        }
        return true
    }

    companion object {
        /** The handle's panel: a generous square around the corner so a hand finds it and has room to drag. */
        const val PANEL = 96f
        /** Where the window's corner sits inside the panel, from the panel's inner top corner. */
        const val INSET = 26f
    }
}

/**
 * visionOS's space controls, as an ornament beside the window's trailing edge, matching the tab bar on the leading one:
 * a glass capsule holding a 44 point circle for each choice (on, its circle stands on the light plate with its symbol
 * near white). Pointed at, it opens out to show each choice's name and visionOS's switch (green when on), and a press
 * anywhere on a row flips it. The choices are the room (dark, as in a cinema, or open) and the screen (curved or flat).
 */
internal class CameoQuestSpaceControls(context: Context, private val choices: List<Choice>) : View(context) {
    /** One switch: its name, its symbol, whether it is on, and flipping it. */
    class Choice(val label: String, val symbol: String, val on: () -> Boolean, val flip: () -> Unit)

    private val point = resources.displayMetrics.density
    private fun pt(value: Float) = value * point
    private val glass = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = CameoSpatial.GLASS }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = pt(1.4f) }
    private val plate = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glyph = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; strokeWidth = pt(1.9f)
    }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = pt(19f)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val track = Paint(Paint.ANTI_ALIAS_FLAG)
    private val knob = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt(); setShadowLayer(pt(2f), 0f, pt(1f), 0x40000000) }
    private val area = RectF()
    private var expanded = false
    private var hovered = -1

    init { isClickable = true; isFocusable = false; contentDescription = choices.joinToString(", ") { it.label } }

    private fun openWidth(): Float {
        val longest = choices.maxOfOrNull { label.measureText(it.label) } ?: 0f
        return TAB + 4f + longest / point + 16f + SWITCH_WIDTH + 4f
    }

    private fun barWidth() = if (expanded) pt(PAD * 2 + openWidth()) else pt(COLLAPSED)
    private fun barHeight() = pt(PAD * 2 + choices.size * TAB + (choices.size - 1).coerceAtLeast(0) * GAP)
    private fun barTop() = (height - barHeight()) / 2f

    override fun onDraw(canvas: Canvas) {
        if (choices.isEmpty()) return
        val top = barTop()
        area.set(0f, top, barWidth(), top + barHeight())
        val corner = pt(34f)
        canvas.drawRoundRect(area, corner, corner, glass)
        edge.shader = LinearGradient(area.left, area.top, area.right, area.bottom,
            intArrayOf(0x66FFFFFF, 0x00FFFFFF, 0x00FFFFFF, 0x1AFFFFFF), floatArrayOf(0f, .37f, .57f, 1f), Shader.TileMode.CLAMP)
        val inset = edge.strokeWidth / 2f
        area.inset(inset, inset)
        canvas.drawRoundRect(area, corner - inset, corner - inset, edge)
        choices.forEachIndexed { index, choice ->
            val y = top + pt(PAD + index * (TAB + GAP))
            val on = choice.on()
            val lit = index == hovered
            if (lit || (on && !expanded)) {
                plate.color = if (lit) CameoQuestTabBar.HOVER_PLATE else CameoQuestTabBar.CHOSEN_PLATE
                val right = if (expanded) pt(PAD + openWidth()) else pt(PAD + TAB)
                area.set(pt(PAD), y, right, y + pt(TAB))
                canvas.drawRoundRect(area, pt(TAB / 2f), pt(TAB / 2f), plate)
            }
            val ink = if (on || lit) CameoQuestTabBar.CHOSEN_INK else CameoQuestTabBar.QUIET_INK
            glyph.color = ink
            label.color = ink
            drawSymbol(canvas, choice.symbol, pt(PAD + TAB / 2f), y + pt(TAB / 2f))
            if (expanded) {
                val baseline = y + pt(TAB / 2f) - (label.ascent() + label.descent()) / 2f
                canvas.drawText(choice.label, pt(PAD + TAB + 4f), baseline, label)
                // visionOS's switch: a capsule, green when on, white at 16% when off, with a white knob.
                val right = pt(PAD + openWidth() - 4f)
                area.set(right - pt(SWITCH_WIDTH), y + pt((TAB - SWITCH_HEIGHT) / 2f), right, y + pt((TAB + SWITCH_HEIGHT) / 2f))
                track.color = if (on) SWITCH_ON else SWITCH_OFF
                canvas.drawRoundRect(area, area.height() / 2f, area.height() / 2f, track)
                val r = area.height() / 2f - pt(2f)
                val cx = if (on) area.right - pt(2f) - r else area.left + pt(2f) + r
                canvas.drawCircle(cx, area.centerY(), r, knob)
            }
        }
    }

    /** The symbols, 19 points across: a crescent moon for the dark room; a screen seen from above for its curve. */
    private fun drawSymbol(canvas: Canvas, key: String, cx: Float, cy: Float) {
        val s = pt(9.5f)
        val path = Path()
        when (key) {
            "room" -> {
                path.addCircle(cx, cy, s * .85f, Path.Direction.CW)
                val bite = Path().apply { addCircle(cx + s * .55f, cy - s * .45f, s * .72f, Path.Direction.CW) }
                path.op(bite, Path.Op.DIFFERENCE)
            }
            "curve" -> {
                // The screen from above: its middle further away than its ends, and the viewer in front of it.
                path.addArc(RectF(cx - s * 1.1f, cy - s * .55f, cx + s * 1.1f, cy + s * 1.35f), 205f, 130f)
                path.addCircle(cx, cy + s * .75f, s * .12f, Path.Direction.CW)
            }
        }
        canvas.drawPath(path, glyph)
    }

    private fun indexAt(y: Float): Int {
        val top = barTop() + pt(PAD)
        val index = ((y - top) / pt(TAB + GAP)).toInt()
        val within = (y - top) - index * pt(TAB + GAP) in 0f..pt(TAB)
        return if (y >= top && index in choices.indices && within) index else -1
    }

    /** As the tab bar: closing waits a moment, since a pinch ends the pointer's hover where it is. */
    private val collapse = Runnable { expanded = false; hovered = -1; invalidate() }

    override fun onHoverEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE -> {
                removeCallbacks(collapse)
                val opening = !expanded && event.x <= barWidth()
                if (opening) expanded = true
                val now = if (event.x <= barWidth()) indexAt(event.y) else -1
                if (opening || now != hovered) { hovered = now; invalidate() }
            }
            MotionEvent.ACTION_HOVER_EXIT -> { removeCallbacks(collapse); postDelayed(collapse, CameoQuestTabBar.CLOSE_AFTER_MS) }
        }
        return true
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                removeCallbacks(collapse)
                if (!expanded && event.x <= barWidth()) { expanded = true; invalidate() }
            }
            MotionEvent.ACTION_UP -> {
                if (event.x <= barWidth()) indexAt(event.y).takeIf { it >= 0 }?.let { choices[it] }?.let { choice ->
                    choice.flip()
                    performClick()
                    invalidate()
                }
                removeCallbacks(collapse)
                postDelayed(collapse, CameoQuestTabBar.CLOSE_AFTER_MS * 3)
            }
            MotionEvent.ACTION_CANCEL -> { removeCallbacks(collapse); postDelayed(collapse, CameoQuestTabBar.CLOSE_AFTER_MS) }
        }
        return true
    }

    override fun performClick(): Boolean { super.performClick(); return true }

    override fun onDetachedFromWindow() { removeCallbacks(collapse); super.onDetachedFromWindow() }

    companion object {
        const val PAD = 12f
        const val GAP = 12f
        const val TAB = 44f
        const val COLLAPSED = PAD * 2 + TAB
        /** visionOS's switch, scaled to the row: 44 x 26 points. */
        const val SWITCH_WIDTH = 44f
        const val SWITCH_HEIGHT = 26f
        const val SWITCH_ON = 0xFF30D158.toInt()
        const val SWITCH_OFF = 0x29FFFFFF
        /** Wide enough to open out with the longest name and its switch; tall enough for both choices. */
        const val PANEL_WIDTH = 300f
        const val PANEL_HEIGHT = PAD * 2 + 2 * TAB + GAP
    }
}
