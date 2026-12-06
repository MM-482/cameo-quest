package dev.pov.tv

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Locale
import kotlin.math.roundToInt

/**
 * tvOS "Who's watching?": a centred row of round monograms with names under them. The focused one lifts
 * and brightens; the current profile carries a check. Used on the Profiles page and, when a household has
 * more than one profile, as a full-screen choice when Cameo opens.
 */
internal class CameoTvWhoIsWatching(
    private val context: Context,
    private val palette: ThemePalette,
    private val font: (Int) -> Typeface,
) {
    data class Person(val id: String, val name: String, val kids: Boolean, val current: Boolean, val picture: String? = null)

    private val scale = context.resources.displayMetrics.widthPixels / 960f
    private fun px(value: Float) = (value * scale).roundToInt()
    private val easing = PathInterpolator(.19f, .70f, .25f, 1f)

    /** The row alone, for a page that already has its own heading. */
    fun row(people: List<Person>, choose: (Person) -> Unit, add: (() -> Unit)?, compact: Boolean = false): LinearLayout {
        val count = people.size + if (add != null) 1 else 0
        // Up to five sit at tvOS size; more share the safe width. Control Center uses a small row.
        val gap = if (compact) 14f else 36f
        val width = if (compact) 336f else 864f
        val diameter = minOf(if (compact) 58f else 132f, (width - gap * (count - 1)) / count.coerceAtLeast(1) - 24f)
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_HORIZONTAL
            clipChildren = false
            clipToPadding = false
            tag = "cameo-tv:who-row"
        }
        val cells = people.map { person ->
            cell(person.name, if (person.kids) "Kids" else null, Monogram(initials(person.name), person.kids, font(700),
                CameoProfilePictures.find(person.picture)),
                diameter, person.current, "cameo-tv:who:${person.id}", compact) { choose(person) }
        } + listOfNotNull(add?.let { action ->
            cell("Add Profile", null, AddMark(), diameter, false, "cameo-tv:who:add", compact, action)
        })
        if (compact) row.gravity = Gravity.START
        cells.forEachIndexed { index, cell ->
            row.addView(cell, LinearLayout.LayoutParams(px(diameter + 24f), ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                if (index > 0) marginStart = px(gap - 24f)
            })
        }
        cells.forEachIndexed { index, cell ->
            cell.nextFocusLeftId = cells.getOrNull(index - 1)?.id ?: cell.id
            cell.nextFocusRightId = cells.getOrNull(index + 1)?.id ?: cell.id
        }
        return row
    }

    private fun cell(name: String, note: String?, picture: Drawable, diameter: Float, current: Boolean, key: String,
        compact: Boolean, run: () -> Unit): LinearLayout {
        val circle = View(context).apply {
            background = picture
            elevation = 0f
            outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val check = View(context).apply {
            background = CheckBadge()
            visibility = if (current) View.VISIBLE else View.GONE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val stage = FrameLayout(context).apply { clipChildren = false; clipToPadding = false }
        stage.addView(circle, FrameLayout.LayoutParams(px(diameter), px(diameter), Gravity.CENTER_HORIZONTAL))
        // The tick sits on the circle's lower right edge, whatever the cell's width, and stays in front of the
        // picture when the picture rises under focus.
        val badge = if (compact) 18f else 26f
        stage.addView(check, FrameLayout.LayoutParams(px(badge), px(badge), Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = px(diameter * .854f - badge / 2f)
        })
        check.translationX = px(diameter * .354f).toFloat()
        check.translationZ = px(14f).toFloat()
        check.outlineProvider = null
        // An oval lockup's name in Apple's tvOS kit: 29 point Medium, close under the picture.
        val label = text(name, if (compact) 12f else 14.5f, palette.muted, if (compact) 600 else 500).apply { gravity = Gravity.CENTER; maxLines = 1 }
        val detail = note?.let { text(it, if (compact) 11f else 13f, palette.muted, 500).apply { gravity = Gravity.CENTER; maxLines = 1 } }
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            clipChildren = false
            clipToPadding = false
            isFocusable = true
            isFocusableInTouchMode = true
            isClickable = true
            defaultFocusHighlightEnabled = false
            id = View.generateViewId()
            tag = key
            contentDescription = listOfNotNull(name, note, if (current) "current profile" else null).joinToString(", ")
            addView(stage, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(diameter + if (compact) 12f else 6f)))
            addView(label, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(if (compact) 18f else 20f)).apply {
                topMargin = px(if (compact) 6f else 5f)
            })
            detail?.let { addView(it, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(if (compact) 14f else 18f))) }
            setOnClickListener { run() }
            setOnFocusChangeListener { _, focused ->
                val lift = focused && CameoTvGlassPreferences.motionEnabled(context)
                circle.animate().cancel()
                val zoom = if (focused) 1.12f else 1f
                // The name steps down as the picture grows over its place, as a lockup's caption does.
                val drop = if (focused && !compact) px(diameter * (zoom - 1f) / 2f).toFloat() else 0f
                label.animate().cancel()
                if (lift && circle.isLaidOut) {
                    circle.animate().scaleX(zoom).scaleY(zoom).translationZ(px(10f).toFloat()).setDuration(170L).setInterpolator(easing).start()
                    label.animate().translationY(drop).setDuration(170L).setInterpolator(easing).start()
                } else {
                    circle.scaleX = zoom; circle.scaleY = zoom; circle.translationZ = if (focused) px(10f).toFloat() else 0f
                    label.translationY = drop
                }
                label.setTextColor(if (focused) palette.text else palette.muted)
                (picture as? Monogram)?.lit = focused
                (picture as? AddMark)?.lit = focused
            }
        }
    }

    /**
     * The picture chooser for one profile: its initials first, then every picture, as a grid of the kit's oval
     * lockups (184 point circles 40 points apart, seven to a row, rows set left under one another). The chosen
     * key (null for initials) goes to [choose]; Back leaves the profile as it was.
     */
    fun choosePicture(activity: Activity, person: Person, choose: (String?) -> Unit): Dialog {
        val dialog = Dialog(activity, android.R.style.Theme_Translucent_NoTitleBar)
        val root = FrameLayout(activity).apply {
            // Nearly solid: the page behind must not show between the pictures.
            setBackgroundColor(0xF7000000.toInt())
            tag = "cameo-tv:picture-chooser"
        }
        val column = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            clipChildren = false
            clipToPadding = false
        }
        column.addView(text("Choose a picture for ${person.name}", 30f, palette.text, 700).apply { gravity = Gravity.CENTER; maxLines = 1 },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = px(30f) })
        val choices = listOf<CameoProfilePictures.Picture?>(null) + CameoProfilePictures.all
        val cells = choices.map { picture ->
            val name = picture?.name ?: "Initials"
            cell(name, null, Monogram(initials(person.name), person.kids, font(700), picture), PICTURE,
                picture?.key == person.picture, "cameo-tv:picture:${picture?.key ?: "initials"}", false) {
                dialog.dismiss(); choose(picture?.key)
            }
        }
        // Every row is as wide as a full one and starts at its left, so a short last row lines up under the first.
        val gridWidth = px(PICTURE * 7 + PICTURE_GAP * 6)
        cells.chunked(7).forEachIndexed { line, group ->
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.START
                clipChildren = false
                clipToPadding = false
            }
            group.forEachIndexed { index, cell ->
                row.addView(cell, LinearLayout.LayoutParams(px(PICTURE), ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    if (index > 0) marginStart = px(PICTURE_GAP)
                })
            }
            column.addView(row, LinearLayout.LayoutParams(gridWidth, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                if (line > 0) topMargin = px(18f)
            })
        }
        cells.forEachIndexed { index, cell ->
            val sameRow = index / 7
            cell.nextFocusLeftId = cells.getOrNull(index - 1)?.takeIf { (index - 1) / 7 == sameRow }?.id ?: cell.id
            cell.nextFocusRightId = cells.getOrNull(index + 1)?.takeIf { (index + 1) / 7 == sameRow }?.id ?: cell.id
            cell.nextFocusUpId = cells.getOrNull(index - 7)?.id ?: cell.id
            cell.nextFocusDownId = cells.getOrNull(index + 7)?.id ?: cells.lastOrNull()?.takeIf { index / 7 < (cells.size - 1) / 7 }?.id ?: cell.id
        }
        root.addView(column, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        root.clipChildren = false
        dialog.setContentView(root)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(0))
            setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
            setWindowAnimations(android.R.style.Animation_Dialog)
        }
        dialog.setOnShowListener {
            (cells.getOrNull(choices.indexOfFirst { it?.key == person.picture }.coerceAtLeast(0)) ?: cells.first()).requestFocus()
        }
        CameoSpatial.pointerFocus(dialog)
        dialog.show()
        return dialog
    }

    /** Full-screen choice shown when Cameo opens. Back keeps the current profile. */
    fun showAtLaunch(activity: Activity, people: List<Person>, choose: (Person) -> Unit, keep: () -> Unit): Dialog {
        val dialog = Dialog(activity, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val root = FrameLayout(activity).apply {
            background = WhoBackdrop(palette.background)
            tag = "cameo-tv:who-is-watching"
        }
        val column = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            clipChildren = false
            clipToPadding = false
        }
        column.addView(text("Who’s watching?", 38f, palette.text, 700).apply { gravity = Gravity.CENTER },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        var chosen = false
        val row = row(people, { person -> chosen = true; dialog.dismiss(); choose(person) }, null)
        column.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = px(56f)
        })
        root.addView(column, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER).apply {
            bottomMargin = px(24f)
        })
        root.clipChildren = false
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setContentView(root)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(palette.background))
            setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
            setWindowAnimations(android.R.style.Animation_Dialog)
        }
        dialog.setOnKeyListener { _, code, event ->
            if (code == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP && !chosen) {
                chosen = true; dialog.dismiss(); keep(); true
            } else false
        }
        dialog.setOnShowListener {
            val start = people.indexOfFirst(Person::current).coerceAtLeast(0)
            (row.getChildAt(start) ?: row.getChildAt(0))?.requestFocus()
        }
        CameoSpatial.pointerFocus(dialog)
        dialog.show()
        return dialog
    }

    private fun text(value: String, size: Float, color: Int, weight: Int) = TextView(context).apply {
        text = value
        setTextColor(color)
        setTextSize(TypedValue.COMPLEX_UNIT_PX, px(size).toFloat())
        typeface = font(weight)
        includeFontPadding = false
        ellipsize = android.text.TextUtils.TruncateAt.END
    }

    /** Apple's monogram: a soft grey sphere with white initials. Kids profiles take a gentle blue. */
    private class Monogram(private val initials: String, kids: Boolean, typeface: Typeface,
        private val picture: CameoProfilePictures.Picture? = null) : Drawable() {
        private val top = picture?.top ?: if (kids) 0xFF8FB8F0.toInt() else 0xFFA7A7AE.toInt()
        private val bottom = picture?.bottom ?: if (kids) 0xFF4D78B8.toInt() else 0xFF5F5F66.toInt()
        private val glyph = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val sheen = Paint(Paint.ANTI_ALIAS_FLAG)
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textAlign = Paint.Align.CENTER
            this.typeface = typeface
        }
        var lit = false
            set(value) { if (field != value) { field = value; invalidateSelf() } }

        override fun onBoundsChange(bounds: Rect) {
            fill.shader = LinearGradient(0f, bounds.top.toFloat(), 0f, bounds.bottom.toFloat(), top, bottom, Shader.TileMode.CLAMP)
            sheen.shader = RadialGradient(bounds.exactCenterX(), bounds.top + bounds.height() * .18f, bounds.width() * .62f,
                0x3DFFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP)
            ring.strokeWidth = bounds.width() / 60f
            ink.textSize = bounds.height() * .36f
            glyph.textSize = bounds.height() * .54f
        }

        override fun draw(canvas: Canvas) {
            val b = bounds
            val radius = b.width() / 2f
            canvas.drawCircle(b.exactCenterX(), b.exactCenterY(), radius, fill)
            canvas.drawCircle(b.exactCenterX(), b.exactCenterY(), radius, sheen)
            ring.color = if (lit) 0xE6FFFFFF.toInt() else 0x33FFFFFF
            canvas.drawCircle(b.exactCenterX(), b.exactCenterY(), radius - ring.strokeWidth / 2f, ring)
            if (picture != null) {
                val lift = b.exactCenterY() - (glyph.descent() + glyph.ascent()) / 2f
                canvas.drawText(picture.glyph, b.exactCenterX(), lift, glyph)
                return
            }
            val baseline = b.exactCenterY() - (ink.descent() + ink.ascent()) / 2f
            canvas.drawText(initials, b.exactCenterX(), baseline, ink)
        }

        override fun getOutline(outline: android.graphics.Outline) = outline.setOval(bounds)
        override fun setAlpha(alpha: Int) { fill.alpha = alpha; ink.alpha = alpha; invalidateSelf() }
        override fun setColorFilter(colorFilter: ColorFilter?) { fill.colorFilter = colorFilter; invalidateSelf() }
        @Deprecated("Drawable opacity") override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    /** The "Add Profile" circle: a dark grey disc with a plus. */
    private class AddMark : Drawable() {
        private val glass = Paint(Paint.ANTI_ALIAS_FLAG)
        private val plus = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; strokeCap = Paint.Cap.ROUND }
        var lit = false
            set(value) { if (field != value) { field = value; invalidateSelf() } }

        override fun draw(canvas: Canvas) {
            val b = bounds
            val radius = b.width() / 2f
            // Solid, so the lift shadow under it never shows through.
            glass.color = if (lit) 0xFF5C5C61.toInt() else 0xFF2E2E31.toInt()
            canvas.drawCircle(b.exactCenterX(), b.exactCenterY(), radius, glass)
            plus.strokeWidth = b.width() / 22f
            val arm = b.width() * .17f
            canvas.drawLine(b.exactCenterX() - arm, b.exactCenterY(), b.exactCenterX() + arm, b.exactCenterY(), plus)
            canvas.drawLine(b.exactCenterX(), b.exactCenterY() - arm, b.exactCenterX(), b.exactCenterY() + arm, plus)
        }

        override fun getOutline(outline: android.graphics.Outline) = outline.setOval(bounds)
        override fun setAlpha(alpha: Int) { glass.alpha = alpha; plus.alpha = alpha }
        override fun setColorFilter(colorFilter: ColorFilter?) = Unit
        @Deprecated("Drawable opacity") override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    /** A white check in a small dark disc, marking the profile in use. */
    private class CheckBadge : Drawable() {
        private val disc = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFF5F5F7.toInt() }
        private val mark = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF1C1C1E.toInt(); style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
        }
        private val path = android.graphics.Path()

        override fun draw(canvas: Canvas) {
            val b = bounds
            canvas.drawCircle(b.exactCenterX(), b.exactCenterY(), b.width() / 2f, disc)
            mark.strokeWidth = b.width() / 9f
            path.rewind()
            path.moveTo(b.left + b.width() * .28f, b.top + b.height() * .52f)
            path.lineTo(b.left + b.width() * .44f, b.top + b.height() * .67f)
            path.lineTo(b.left + b.width() * .73f, b.top + b.height() * .36f)
            canvas.drawPath(path, mark)
        }

        override fun setAlpha(alpha: Int) { disc.alpha = alpha; mark.alpha = alpha }
        override fun setColorFilter(colorFilter: ColorFilter?) = Unit
        @Deprecated("Drawable opacity") override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    /** The canvas colour with a faint light falling from above, as behind tvOS's user picker. */
    private class WhoBackdrop(private val base: Int) : Drawable() {
        private val paint = Paint()
        private val glow = Paint()
        override fun onBoundsChange(bounds: Rect) {
            glow.shader = RadialGradient(bounds.exactCenterX(), bounds.top - bounds.height() * .15f, bounds.height() * 1.05f,
                0x2EFFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP)
        }
        override fun draw(canvas: Canvas) {
            paint.color = base
            canvas.drawRect(bounds, paint)
            canvas.drawRect(bounds, glow)
        }
        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(colorFilter: ColorFilter?) = Unit
        @Deprecated("Drawable opacity") override fun getOpacity() = PixelFormat.OPAQUE
    }

    companion object {
        /** The chooser's circles and the space between them, in 960-wide units: the kit's 8-up oval lockup. */
        const val PICTURE = 92f
        const val PICTURE_GAP = 20f

        /** The round monogram for [name], as the tab bar's profile button wears it. */
        fun monogram(name: String, kids: Boolean, typeface: Typeface, picture: String? = null): Drawable =
            Monogram(initials(name), kids, typeface, CameoProfilePictures.find(picture))

        /** Lights a monogram made by [monogram] while its button has focus. */
        fun light(picture: Drawable, lit: Boolean) { (picture as? Monogram)?.lit = lit }

        /** Initials as tvOS shows them: first letters of the first and last words. */
        fun initials(name: String): String {
            val words = name.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            val letters = when {
                words.isEmpty() -> "?"
                words.size == 1 -> words[0].take(1)
                else -> words.first().take(1) + words.last().take(1)
            }
            return letters.uppercase(Locale.getDefault())
        }
    }
}
