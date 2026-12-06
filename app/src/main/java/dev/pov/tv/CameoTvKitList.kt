package dev.pov.tv

import android.content.Context
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt

/**
 * The list of Apple's tvOS design kit ("Views/Sidebar" list items and section headers), as the kit measures it in
 * points on its 1920 x 1080 screen (read from the kit in Figma):
 * - a row is a cell 78 tall holding a plate 72 tall, 10 in from the cell's sides and 3 from its top and bottom,
 *   with 16 point corners. The plate never grows and casts no shadow.
 * - at rest the plate is empty; the label is Medium 25 on a 32 line, white at 50% added to what lies behind it
 *   (the kit's Linear Dodge), and the glyph (21 points, centred in a 44 point box 24 in from the cell) is white
 *   at 70%, added the same way. In the Library's plain list the glyph stands without a circle.
 * - focused, the plate is white at 90% and the label and glyph are black.
 * - a section header is a cell 70 tall: Bold 23 on a 30 line, white at 30% added, 25 in and 28 down.
 */
internal object CameoTvKitList {
    const val CELL = 78f
    const val PLATE = 72f
    const val INSET = 10f
    const val RISE = 3f
    const val CORNER = 16f
    const val GLYPH_X = 24f
    const val GLYPH = 44f
    const val LABEL_X = 84f
    const val LABEL = 25f
    const val LINE = 32f
    const val END = 16f
    const val SECTION = 70f
    const val SECTION_X = 25f
    const val SECTION_TOP = 28f
    const val SECTION_SIZE = 23f
    const val SECTION_LINE = 30f
    /** A glyph at rest: white at 70%, added to what lies behind it. */
    const val GLYPH_INK = 0xB3FFFFFF.toInt()
    /** A row's far-end detail on a lit plate: black at 60%. */
    const val DETAIL_LIT = 0x99000000.toInt()

    /** visionOS kit points in this screen's pixels: the Quest's window is 1280 points wide. */
    fun visionPoints(ui: ConceptUi, points: Float): Int = (points * ui.context.resources.displayMetrics.widthPixels / 1280f).roundToInt()

    /** Kit points in this screen's pixels: the kit's 1920 points span the screen's width. */
    fun pt(ui: ConceptUi, points: Float): Int = (points * ui.scale / 2f).roundToInt()
    fun ptf(ui: ConceptUi, points: Float): Float = points * ui.scale / 2f

    /**
     * Type that, at rest, is added to the colours behind it (the kit's Linear Dodge) and, on a lit plate, is drawn
     * plainly in [lit]. A [chosen] colour marks the selected row while focus is elsewhere.
     */
    class Label(context: Context, rest: Int, private val lit: Int = CameoTvKit.INK,
        private val chosen: Int? = null) : TextView(context) {
        // visionOS's sidebar titles are plain near-white (Regular 17), not tvOS's half-white added type.
        private val vision = CameoSpatial.active
        private val rest = if (vision && rest == CameoTvKit.TEXT_SECONDARY) CameoTvKit.VISION_TEXT else rest
        init {
            isDuplicateParentStateEnabled = true
            includeFontPadding = false
            setTextColor(rest)
            ink()
        }

        override fun drawableStateChanged() {
            super.drawableStateChanged()
            ink()
        }

        private fun ink() {
            val state = drawableState ?: return
            val focused = android.R.attr.state_focused in state
            val selected = android.R.attr.state_selected in state
            val color = when {
                focused -> lit
                selected && chosen != null -> chosen
                else -> rest
            }
            if (currentTextColor != color) setTextColor(color)
            if (Build.VERSION.SDK_INT >= 29) {
                val mode = if (vision || focused || (selected && chosen != null)) null else BlendMode.PLUS
                if (paint.blendMode != mode) {
                    paint.blendMode = mode
                    invalidate()
                }
            }
        }
    }

    /** Sets [view] in the kit's type: [points] on a [line] point line, Medium or Bold, one line. */
    fun type(ui: ConceptUi, view: TextView, points: Float, line: Float, bold: Boolean = false) {
        view.typeface = ui.font(if (bold) 700 else 500)
        view.setTextSize(TypedValue.COMPLEX_UNIT_PX, CameoTvTextStyle.size(ptf(ui, points)))
        if (Build.VERSION.SDK_INT >= 28) view.lineHeight = (CameoTvTextStyle.size(ptf(ui, line))).roundToInt()
        view.maxLines = 1
        view.ellipsize = TextUtils.TruncateAt.END
        view.gravity = Gravity.CENTER_VERTICAL or Gravity.START
    }

    /** The plate behind a row: empty at rest, white at 90% under focus, a little dimmer while pressed. */
    fun plate(ui: ConceptUi): StateListDrawable = StateListDrawable().apply {
        val corner = ptf(ui, CORNER)
        fun fill(color: Int) = android.graphics.drawable.GradientDrawable().apply { setColor(color); cornerRadius = corner }
        addState(intArrayOf(-android.R.attr.state_enabled), ColorDrawable(0))
        addState(intArrayOf(android.R.attr.state_focused, android.R.attr.state_pressed), fill(0xCCFFFFFF.toInt()))
        addState(intArrayOf(android.R.attr.state_focused), fill(CameoTvKit.PLATE))
        addState(intArrayOf(), ColorDrawable(0))
    }

    /**
     * A row of the kit's list as a focusable plate: an optional [glyph] (one of [Glyph]'s kinds), the [label] and an
     * optional [detail] at the far end. Lay it out with [rowParams]. The plate does not grow under focus.
     */
    fun row(ui: ConceptUi, label: String, detail: String? = null, glyph: String? = null, detailInk: Int? = null,
        chosen: Int? = null): LinearLayout {
        val context = ui.context
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isFocusable = true
            isFocusableInTouchMode = true
            isClickable = true
            defaultFocusHighlightEnabled = false
            contentDescription = listOfNotNull(label, detail).joinToString(", ")
            background = plate(ui)
            val start = if (glyph != null) GLYPH_X - INSET else SECTION_X - INSET
            setPaddingRelative(pt(ui, start), 0, pt(ui, END), 0)
            if (glyph != null) {
                addView(Glyph(context, glyph, ui.scale, chosen), LinearLayout.LayoutParams(pt(ui, GLYPH), pt(ui, GLYPH)))
            }
            val name = Label(context, CameoTvKit.TEXT_SECONDARY, chosen = chosen).apply {
                tag = "kit-row:label"
                text = label
                type(ui, this, LABEL, LINE)
            }
            addView(name, LinearLayout.LayoutParams(0, -2, 1f).apply {
                if (glyph != null) marginStart = pt(ui, LABEL_X - GLYPH_X - GLYPH)
            })
            if (!detail.isNullOrBlank()) {
                addView(Label(context, detailInk ?: CameoTvKit.TEXT_TERTIARY, DETAIL_LIT).apply {
                    tag = "kit-row:detail"
                    text = detail
                    type(ui, this, LABEL, LINE)
                    maxWidth = pt(ui, 540f)
                }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = pt(ui, 24f) })
            }
        }
    }

    /** A row's place in its list: the plate's height, 3 points above and below (rows stand 78 points apart). */
    fun rowParams(ui: ConceptUi, inset: Boolean = false): LinearLayout.LayoutParams =
        // visionOS's list row is 56 points tall (Apple's visionOS 26 kit), 2 points from the next on the Quest.
        LinearLayout.LayoutParams(-1, if (CameoSpatial.active) visionPoints(ui, 56f) else pt(ui, PLATE)).apply {
            topMargin = if (CameoSpatial.active) visionPoints(ui, 1f) else pt(ui, RISE)
            bottomMargin = if (CameoSpatial.active) visionPoints(ui, 1f) else pt(ui, RISE)
            if (inset) {
                marginStart = pt(ui, INSET)
                marginEnd = pt(ui, INSET)
            }
        }

    /** The kit's section header: Bold 23 on a 30 line, white at 30% added, as its case was written. */
    fun section(ui: ConceptUi, title: String): TextView = Label(ui.context, if (CameoSpatial.active) 0x99FFFFFF.toInt() else CameoTvKit.TEXT_TERTIARY).apply {
        isDuplicateParentStateEnabled = false
        text = title
        type(ui, this, SECTION_SIZE, SECTION_LINE, bold = true)
        // visionOS's section header: Semibold 20 on a 25 line (Apple's visionOS 26 kit), white at 60% on the glass.
        if (CameoSpatial.active) {
            val point = ui.context.resources.displayMetrics.widthPixels / 1280f
            typeface = ui.font(590)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, CameoTvTextStyle.size(20f * point))
        }
        if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
        tag = "kit-section:$title"
    }

    /** A section header's place: its 70 point cell, the label 28 down and level with the rows' labels. */
    fun sectionParams(ui: ConceptUi, inset: Boolean = false): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(-1, if (CameoSpatial.active) visionPoints(ui, 25f) else pt(ui, SECTION_LINE)).apply {
            topMargin = pt(ui, SECTION_TOP)
            bottomMargin = pt(ui, SECTION - SECTION_TOP - SECTION_LINE)
            marginStart = pt(ui, if (inset) SECTION_X else SECTION_X - INSET)
        }

    /**
     * A row's glyph, drawn in Cameo's strokes at the size of the kit's 21 point symbols: white at 70% added at rest,
     * black on a lit plate, [chosen] on the selected row while focus is elsewhere.
     */
    class Glyph(context: Context, private val kind: String, private val scale: Float, private val chosen: Int? = null) : View(context) {
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)

        init {
            isDuplicateParentStateEnabled = true
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            tag = "kit-glyph:$kind"
        }

        override fun drawableStateChanged() {
            super.drawableStateChanged()
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val state = drawableState
            val focused = android.R.attr.state_focused in state
            val selected = android.R.attr.state_selected in state && chosen != null
            // visionOS's sidebar symbols are its blue, plainly drawn.
            val vision = CameoSpatial.active
            val color = when {
                focused -> CameoTvKit.INK
                selected && !vision -> chosen!!
                vision -> CameoTvKit.VISION_BLUE
                else -> GLYPH_INK
            }
            val mode = if (Build.VERSION.SDK_INT >= 29 && !focused && !selected && !vision) BlendMode.PLUS else null
            line.color = color
            fill.color = color
            if (Build.VERSION.SDK_INT >= 29) {
                line.blendMode = mode
                fill.blendMode = mode
            }
            canvas.save()
            canvas.translate(width / 2f, height / 2f)
            canvas.scale(scale, scale)
            line.strokeWidth = 1.1f
            draw(canvas, kind, line, fill)
            canvas.restore()
        }

        companion object {
            /** Draws [kind] centred on the canvas's origin, about 12 units across (Cameo units: kit points / 2). */
            fun draw(canvas: Canvas, kind: String, line: Paint, fill: Paint) {
                when (kind) {
                    "recent" -> {
                        canvas.drawCircle(0f, 0f, 5.2f, line)
                        canvas.drawLine(0f, 0f, 0f, -3.1f, line)
                        canvas.drawLine(0f, 0f, 2.3f, 1.3f, line)
                    }
                    "movies", "video" -> {
                        canvas.drawRoundRect(-5.6f, -4.2f, 5.6f, 4.2f, 1.3f, 1.3f, line)
                        canvas.drawLine(-3.1f, -4.2f, -3.1f, 4.2f, line)
                        canvas.drawLine(3.1f, -4.2f, 3.1f, 4.2f, line)
                        canvas.drawLine(-3.1f, 0f, 3.1f, 0f, line)
                    }
                    "shows" -> {
                        canvas.drawRoundRect(-5.6f, -4.4f, 5.6f, 2.8f, 1.3f, 1.3f, line)
                        canvas.drawLine(-2.6f, 5f, 2.6f, 5f, line)
                    }
                    "downloads" -> {
                        canvas.drawLine(0f, -4.8f, 0f, 1.6f, line)
                        canvas.drawLine(-2.9f, -1.2f, 0f, 1.8f, line)
                        canvas.drawLine(2.9f, -1.2f, 0f, 1.8f, line)
                        canvas.drawLine(-4.6f, 4.6f, 4.6f, 4.6f, line)
                    }
                    "playlists" -> for (y in listOf(-3.4f, 0f, 3.4f)) {
                        canvas.drawCircle(-4.4f, y, .75f, fill)
                        canvas.drawLine(-2f, y, 5f, y, line)
                    }
                    "folder" -> {
                        val path = android.graphics.Path().apply {
                            moveTo(-5.8f, -3.6f); lineTo(-2.4f, -3.6f); lineTo(-1.2f, -2.2f); lineTo(5.8f, -2.2f)
                            lineTo(5.8f, 4.4f); lineTo(-5.8f, 4.4f); close()
                        }
                        canvas.drawPath(path, line)
                    }
                    "file" -> {
                        val path = android.graphics.Path().apply {
                            moveTo(-4.2f, -5.6f); lineTo(1.6f, -5.6f); lineTo(4.2f, -3f); lineTo(4.2f, 5.6f)
                            lineTo(-4.2f, 5.6f); close()
                        }
                        canvas.drawPath(path, line)
                        canvas.drawLine(-2f, 0f, 2f, 0f, line)
                        canvas.drawLine(-2f, 2.6f, 2f, 2.6f, line)
                    }
                    "drive" -> {
                        canvas.drawRoundRect(-6f, -2.8f, 6f, 2.8f, 1.4f, 1.4f, line)
                        canvas.drawCircle(3.6f, 0f, .8f, fill)
                    }
                    "usb" -> {
                        canvas.drawRoundRect(-2.6f, -1.6f, 2.6f, 6f, 1f, 1f, line)
                        canvas.drawRect(-1.6f, -5.6f, 1.6f, -1.6f, line)
                    }
                    "here" -> {
                        canvas.drawLine(-4.6f, .4f, -1.4f, 3.6f, line)
                        canvas.drawLine(-1.4f, 3.6f, 4.8f, -3.6f, line)
                    }
                    "key" -> {
                        canvas.drawCircle(-2.6f, 0f, 2.6f, line)
                        canvas.drawLine(0f, 0f, 5.6f, 0f, line)
                        canvas.drawLine(4f, 0f, 4f, 2.4f, line)
                    }
                    else -> for (x in listOf(-3.8f, 0f, 3.8f)) canvas.drawCircle(x, 0f, 1.15f, fill)
                }
            }
        }
    }
}
