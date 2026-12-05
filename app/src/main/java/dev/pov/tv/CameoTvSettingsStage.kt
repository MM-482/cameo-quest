package dev.pov.tv

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * tvOS Settings: a large icon holds the left half of the screen while the rows fill the right half, and a page's
 * explanation sits under the icon. The stage lives under the page's scroller (it never scrolls) and leaves with the
 * page: [anchor] is a view of that page, and the stage goes when the anchor leaves the window.
 */
internal object CameoTvSettingsStage {
    const val TAG = "cameo-tv:settings-stage"
    /** Where the list begins, in the 960-wide logical screen: just short of the middle, as on tvOS. */
    const val LIST_START = 440

    enum class Glyph { GEAR, PERSON, CAPTIONS, LINK, SHIELD, SYNC }

    fun install(root: FrameLayout, scroller: ScrollView, anchor: View, glyph: Glyph, explanation: CharSequence?,
        ui: ConceptUi, palette: ThemePalette) {
        root.findViewWithTag<View>(TAG)?.let { old -> old.visibility = View.GONE; root.removeView(old) }
        val context = root.context
        val stage = FrameLayout(context).apply {
            tag = TAG
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            clipChildren = false
        }
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            clipChildren = false
        }
        val size = ui.px(208)
        column.addView(Icon(context, glyph).apply { tag = "cameo-tv:settings-icon:${glyph.name.lowercase()}" },
            LinearLayout.LayoutParams(size, size))
        explanation?.toString()?.trim()?.takeIf(String::isNotEmpty)?.let { words ->
            column.addView(ui.text(words, 14, ui.alpha(palette.text, 168)).apply {
                tag = "cameo-tv:settings-explanation"
                gravity = Gravity.CENTER_HORIZONTAL
                maxLines = 6
                setLineSpacing(ui.px(3).toFloat(), 1f)
            }, LinearLayout.LayoutParams(ui.px(300), -2).apply { topMargin = ui.px(22) })
        }
        // Centred in the left part of the screen, a little above the middle of the space under the tab bar.
        val header = (scroller.layoutParams as? FrameLayout.LayoutParams)?.topMargin ?: ui.px(CameoTvSafeArea.HEADER)
        val left = ui.px(CameoTvSafeArea.SIDE)
        val width = ui.px(LIST_START) - left
        stage.addView(column, FrameLayout.LayoutParams(width, -2, Gravity.START or Gravity.CENTER_VERTICAL).apply {
            leftMargin = left
            topMargin = header - ui.px(18)
        })
        root.addView(stage, root.indexOfChild(scroller).coerceAtLeast(0), FrameLayout.LayoutParams(-1, -1))
        anchor.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) = Unit
            override fun onViewDetachedFromWindow(view: View) {
                view.removeOnAttachStateChangeListener(this)
                // The next page is being drawn; the stage goes with this one. Removal waits for the current walk.
                stage.visibility = View.GONE
                root.post { if (stage.parent === root) root.removeView(stage) }
            }
        })
        if (CameoTvGlassPreferences.motionEnabled(context)) {
            column.alpha = 0f
            column.scaleX = .94f
            column.scaleY = .94f
            column.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(260L)
                .setInterpolator(android.view.animation.PathInterpolator(.2f, .8f, .2f, 1f)).start()
        }
    }

    /** The icon: a dark glass tile with a soft top light and a pale glyph, drawn at any size. */
    private class Icon(context: Context, private val glyph: Glyph) : View(context) {
        private val tile = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val ink = Paint(Paint.ANTI_ALIAS_FLAG)
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val letters = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        private val box = RectF()
        private val path = Path()

        init {
            elevation = 18f * resources.displayMetrics.density
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(view: View, outline: android.graphics.Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, view.width * .225f)
                }
            }
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            tile.shader = LinearGradient(0f, 0f, 0f, h.toFloat(), 0xFF4A4A4E.toInt(), 0xFF232326.toInt(), Shader.TileMode.CLAMP)
            val glyphTop = h * .22f
            val glyphBottom = h * .78f
            val pale = LinearGradient(0f, glyphTop, 0f, glyphBottom, 0xFFF7F7FA.toInt(), 0xFFB4B4BA.toInt(), Shader.TileMode.CLAMP)
            ink.shader = pale
            stroke.shader = pale
            letters.shader = pale
            rim.strokeWidth = maxOf(1f, w / 160f)
            rim.shader = LinearGradient(0f, 0f, 0f, h.toFloat(), 0x55FFFFFF, 0x0DFFFFFF, Shader.TileMode.CLAMP)
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            val corner = w * .225f
            box.set(0f, 0f, w, h)
            canvas.drawRoundRect(box, corner, corner, tile)
            box.inset(rim.strokeWidth / 2, rim.strokeWidth / 2)
            canvas.drawRoundRect(box, corner, corner, rim)
            val cx = w / 2
            val cy = h / 2
            val r = min(w, h) * .3f
            when (glyph) {
                Glyph.GEAR -> gear(canvas, cx, cy, r)
                Glyph.PERSON -> person(canvas, cx, cy, r)
                Glyph.CAPTIONS -> captions(canvas, cx, cy, r)
                Glyph.LINK -> link(canvas, cx, cy, r)
                Glyph.SHIELD -> shield(canvas, cx, cy, r)
                Glyph.SYNC -> sync(canvas, cx, cy, r)
            }
        }

        private fun gear(canvas: Canvas, cx: Float, cy: Float, r: Float) {
            path.reset()
            val teeth = 10
            val outer = r * 1.04f
            val inner = r * .80f
            val step = (2 * Math.PI / teeth).toFloat()
            for (tooth in 0 until teeth) {
                val start = tooth * step
                // Each tooth: a flat top on the outer ring with sloped flanks down to the inner ring.
                val points = listOf(start to inner, start + step * .16f to outer, start + step * .46f to outer, start + step * .62f to inner)
                points.forEachIndexed { index, (angle, radius) ->
                    val x = cx + cos(angle) * radius
                    val y = cy + sin(angle) * radius
                    if (tooth == 0 && index == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                val next = start + step
                path.lineTo(cx + cos(next) * inner, cy + sin(next) * inner)
            }
            path.close()
            path.addCircle(cx, cy, r * .36f, Path.Direction.CCW)
            path.fillType = Path.FillType.EVEN_ODD
            canvas.drawPath(path, ink)
        }

        private fun person(canvas: Canvas, cx: Float, cy: Float, r: Float) {
            canvas.drawCircle(cx, cy - r * .42f, r * .40f, ink)
            path.reset()
            box.set(cx - r * .86f, cy + r * .08f, cx + r * .86f, cy + r * 1.7f)
            path.addArc(box, 180f, 180f)
            path.lineTo(cx - r * .86f, cy + r * .89f)
            path.close()
            canvas.drawPath(path, ink)
        }

        private fun captions(canvas: Canvas, cx: Float, cy: Float, r: Float) {
            stroke.strokeWidth = r * .14f
            box.set(cx - r * 1.05f, cy - r * .72f, cx + r * 1.05f, cy + r * .72f)
            canvas.drawRoundRect(box, r * .26f, r * .26f, stroke)
            letters.textSize = r * .78f
            canvas.drawText("CC", cx, cy + r * .28f, letters)
        }

        private fun link(canvas: Canvas, cx: Float, cy: Float, r: Float) {
            stroke.strokeWidth = r * .2f
            canvas.save()
            canvas.rotate(-45f, cx, cy)
            box.set(cx - r * 1.08f, cy - r * .36f, cx + r * .12f, cy + r * .36f)
            canvas.drawRoundRect(box, r * .36f, r * .36f, stroke)
            box.set(cx - r * .12f, cy - r * .36f, cx + r * 1.08f, cy + r * .36f)
            canvas.drawRoundRect(box, r * .36f, r * .36f, stroke)
            canvas.restore()
        }

        private fun shield(canvas: Canvas, cx: Float, cy: Float, r: Float) {
            path.reset()
            path.moveTo(cx, cy - r * 1.02f)
            path.cubicTo(cx + r * .42f, cy - r * .74f, cx + r * .74f, cy - r * .72f, cx + r * .86f, cy - r * .70f)
            path.cubicTo(cx + r * .86f, cy + r * .12f, cx + r * .54f, cy + r * .72f, cx, cy + r * 1.04f)
            path.cubicTo(cx - r * .54f, cy + r * .72f, cx - r * .86f, cy + r * .12f, cx - r * .86f, cy - r * .70f)
            path.cubicTo(cx - r * .74f, cy - r * .72f, cx - r * .42f, cy - r * .74f, cx, cy - r * 1.02f)
            path.close()
            canvas.drawPath(path, ink)
        }

        private fun sync(canvas: Canvas, cx: Float, cy: Float, r: Float) {
            stroke.strokeWidth = r * .18f
            box.set(cx - r * .8f, cy - r * .8f, cx + r * .8f, cy + r * .8f)
            canvas.drawArc(box, 200f, 130f, false, stroke)
            canvas.drawArc(box, 20f, 130f, false, stroke)
            fun head(angle: Double, turn: Float) {
                val x = cx + cos(angle).toFloat() * r * .8f
                val y = cy + sin(angle).toFloat() * r * .8f
                path.reset()
                path.moveTo(x + turn * r * .32f, y - r * .02f)
                path.lineTo(x - turn * r * .06f, y - r * .34f * turn)
                path.lineTo(x - turn * r * .1f, y + r * .2f * turn)
                path.close()
                canvas.drawPath(path, ink)
            }
            head(Math.toRadians(330.0), 1f)
            head(Math.toRadians(150.0), -1f)
        }
    }

    /** The resting look of a tvOS Settings row: no plate; the focused row becomes a lit white plate. */
    fun rowSurface(ui: ConceptUi): android.graphics.drawable.StateListDrawable =
        android.graphics.drawable.StateListDrawable().apply {
            val focus = android.R.attr.state_focused
            val pressed = android.R.attr.state_pressed
            addState(intArrayOf(-android.R.attr.state_enabled), android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
            addState(intArrayOf(focus, pressed), ui.rounded(0xFFD9D9DE.toInt(), 12))
            addState(intArrayOf(focus), ui.gradient(intArrayOf(0xFFFFFFFF.toInt(), 0xFFF2F2F5.toInt()),
                android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM, 12))
            addState(intArrayOf(pressed), ui.rounded(0x2EFFFFFF, 12))
            addState(intArrayOf(), android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
        }

    /** Small-capital group heading, as tvOS heads each group of settings. */
    fun heading(ui: ConceptUi, palette: ThemePalette, title: String): TextView =
        ui.text(title.uppercase(java.util.Locale.getDefault()), 13, ui.alpha(palette.text, 150), true).apply {
            letterSpacing = .06f
            maxLines = 1
            if (android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
            contentDescription = title
        }
}
