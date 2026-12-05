package dev.pov.tv

import android.content.Context
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Locale

/** An inline remote keyboard; the Search screen retains ownership of its query and results. */
internal class CameoTvSearchKeyboard(
    context: Context,
    theme: ThemeSpec,
    private val onInsert: (String) -> Unit,
    private val onDelete: () -> Unit,
    private val onSubmit: () -> Unit,
    private val onHide: () -> Unit,
    /** Opens the TV's own voice input; null hides the microphone key. */
    private val onDictate: (() -> Unit)? = null,
    private val submitLabel: String = "Search",
    private val submitDescription: String = "Search for the entered title",
    private val hideLabel: String = "Done",
    private val hideDescription: String = "Hide keyboard",
    /** The characters the "123" key shows in place of the letters. */
    private val symbolKeys: String = "1234567890.'-?&!:",
    /** Adds tvOS's "ABC" key, which switches the letters to capitals until it is pressed again. */
    private val shiftKey: Boolean = false,
    /** Points from one letter to the next: 52.6 in the kit's Search keyboard, 54.2 in its standard one. */
    private val letterPitch: Float = 52.64f,
    /** The kit's PIN entry row: the ten digits and delete, with one button under them. */
    private val digitsOnly: Boolean = false,
) {
    private val ui = ConceptUi(context, theme)
    private val palette = theme.palette
    private val controls = CameoTvControlStyle(ui, palette)
    private val keys = mutableListOf<TextView>()
    private var lastDeleteTime = 0L
    private val pane = object : LinearLayout(context) {
        override fun onDetachedFromWindow() {
            resetPresses()
            super.onDetachedFromWindow()
        }
        override fun onVisibilityChanged(changedView: View, visibility: Int) {
            super.onVisibilityChanged(changedView, visibility)
            if (visibility != View.VISIBLE) resetPresses()
        }
    }.apply {
        tag = "tv:search:keyboard"
        orientation = LinearLayout.VERTICAL
        isFocusable = false
        descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        clipChildren = false
        clipToPadding = false
        // The kit's keyboard has no box around it.
        gravity = Gravity.CENTER_HORIZONTAL
    }

    val view: View get() = pane

    private val letters = mutableListOf<TextView>()
    private val symbols = mutableListOf<TextView>()
    private var mode: TextView? = null
    /** The standard keyboard's digits (their own row) and the abc / ABC / #+- switcher under them. */
    private val digits = mutableListOf<TextView>()
    private val segments = mutableListOf<TextView>()
    /** Keys that follow one another left to right; Left and Right stay inside a row. */
    private val rows = mutableListOf<List<TextView>>()
    private var startOnDigits = false
    private var symbolMode = false
    private var capitals = false
    private var shift: TextView? = null

    init { if (digitsOnly) pinLayout() else fullLayout() }

    /**
     * The kit's PIN entry row: the digits 54.2 points apart, each on a key's white plate under focus, the delete
     * glyph 20 points after the last one, and one system button (500 by 66 points) 78 points under the row.
     */
    private fun pinLayout() {
        val strip = strip()
        "1234567890".forEach { character ->
            digits += key(character.toString(), character.toString(), character.toString(), LETTER) {
                onInsert(character.toString())
            }.also {
                strip.addView(it, LinearLayout.LayoutParams(pt(letterPitch + 12f), pt(76f)).apply { marginStart = -pt(6f); marginEnd = -pt(6f) })
            }
        }
        strip.addView(deleteKey(), LinearLayout.LayoutParams(pt(66.2f), pt(76f)).apply { marginStart = pt(8f) })
        val firstRow = keys.toList()
        pane.addView(strip, LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.CENTER_HORIZONTAL })
        val submit = key(submitLabel, "submit", submitDescription, SYSTEM, onSubmit).apply { isSelected = true }
        pane.addView(submit, LinearLayout.LayoutParams(pt(500f), pt(66f)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = pt(78f) })
        rows += listOf(firstRow, listOf(submit))
        startOnDigits = true
        linkFocus()
    }

    /** The kit's delete key: its glyph alone, at half strength; under focus it stands on a key's white plate. */
    private fun deleteKey(): TextView {
        val erase = DeleteGlyph(pt(3f).toFloat())
        val delete = key("", "delete", "Delete the previous character. Hold Select to keep deleting", WORD, onDelete).apply {
            foreground = erase
            foregroundGravity = Gravity.CENTER
            background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), plate(CameoTvKit.PLATE, 8f))
                addState(intArrayOf(), ColorDrawable(0))
            }
            val resting = onFocusChangeListener
            setOnFocusChangeListener { button, focused ->
                resting?.onFocusChange(button, focused)
                erase.ink = if (focused) CameoTvKit.INK else CameoTvKit.TEXT_SECONDARY
            }
            erase.ink = CameoTvKit.TEXT_SECONDARY
        }
        // Android supplies remote key repeats. Consuming them avoids the platform's
        // long-click popup and needs no repeating task that could survive detachment.
        delete.setOnKeyListener { button, code, event ->
            val select = code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER ||
                code == KeyEvent.KEYCODE_NUMPAD_ENTER || code == KeyEvent.KEYCODE_BUTTON_A
            if (!select) return@setOnKeyListener false
            when (event.action) {
                KeyEvent.ACTION_DOWN -> {
                    button.isPressed = true
                    if (event.repeatCount == 0 || event.eventTime - lastDeleteTime >= 70L) {
                        lastDeleteTime = event.eventTime
                        onDelete()
                    }
                    true
                }
                KeyEvent.ACTION_UP -> { button.isPressed = false; lastDeleteTime = 0L; true }
                else -> false
            }
        }
        return delete
    }

    private fun fullLayout() {
        // The kit's linear keyboard: one line of keys across the screen. Letters are 48 point Medium at half
        // strength, 54.2 points apart; the focused key stands on a white plate 66 by 76 points, so neighbouring
        // keys overlap by 12. Word keys are small light plates 38 points tall. The two actions sit under the
        // line as the kit's small alert buttons, 250 by 66 points.
        val strip = strip()
        fun word(width: Float) = LinearLayout.LayoutParams(pt(width), pt(38f)).apply { marginEnd = pt(8f) }
        fun letter(pitch: Float) = LinearLayout.LayoutParams(pt(pitch + 12f), pt(76f)).apply { marginStart = -pt(6f); marginEnd = -pt(6f) }
        // The standard keyboard (the kit's sign-in screen) has the digits in a row of their own and a switcher
        // for abc, ABC and #+- under the rows; the Search keyboard keeps its 123 key in the row.
        val standard = shiftKey
        // The kit's Search row starts at the page margin with a glyph key 48.7 points wide, then "123" 17.6 after
        // it, SPACE 29.3 after that and the letters 29.2 after SPACE. The kit's glyph changes the keyboard's
        // language; Cameo's is the microphone, which this TV's remote cannot offer an app by itself.
        val search = onDictate != null
        if (search) {
            val glyph = MicGlyph(pt(2.2f).toFloat())
            val mic = key("", "dictate", "Search by voice", WORD) { onDictate?.invoke() }.apply {
                foreground = glyph
                foregroundGravity = Gravity.CENTER
                background = StateListDrawable().apply {
                    addState(intArrayOf(android.R.attr.state_focused), plate(CameoTvKit.PLATE, 7f))
                    addState(intArrayOf(), ColorDrawable(0))
                }
                val resting = onFocusChangeListener
                setOnFocusChangeListener { button, focused ->
                    resting?.onFocusChange(button, focused)
                    glyph.ink = if (focused) CameoTvKit.INK else CameoTvKit.TEXT_SECONDARY
                }
                glyph.ink = CameoTvKit.TEXT_SECONDARY
            }
            strip.addView(mic, LinearLayout.LayoutParams(pt(48.7f), pt(38f)).apply { marginEnd = pt(17.6f) })
        }
        if (!standard) mode = key("123", "mode", "Numbers and symbols", WORD) { toggleMode() }.also {
            strip.addView(it, word(57.5f).apply { if (search) marginEnd = pt(29.3f) })
        }
        val space = key("space", "space", "Insert a space", WORD) { onInsert(" ") }
        strip.addView(space, word(if (letterPitch > 53f) 89.3f else 86.8f).apply { marginEnd = pt(if (search) 29.2f else 12f) })
        ('A'..'Z').forEachIndexed { index, character ->
            // Each letter takes the whole pixels between its own start and the next one's, so 26 fractions of a
            // point never add up to a row that ends a few points late.
            val cell = pt((index + 1) * letterPitch) - pt(index * letterPitch)
            letters += key(character.lowercaseChar().toString(), character.toString(), character.toString(), LETTER) {
                onInsert(if (capitals) character.toString() else character.lowercaseChar().toString())
            }.also {
                strip.addView(it, LinearLayout.LayoutParams(cell + 2 * pt(6f), pt(76f)).apply { marginStart = -pt(6f); marginEnd = -pt(6f) })
            }
        }
        // The symbols share the letters' width, however many there are.
        // A short set (the ten digits of a PIN) keeps the letters' own spacing, as the kit's number row does.
        val rowSymbols = if (standard) symbolKeys.filterNot(Char::isDigit) else symbolKeys
        val symbolPitch = if (rowSymbols.length <= 12) letterPitch else 26f * letterPitch / rowSymbols.length.coerceAtLeast(1)
        rowSymbols.forEach { character ->
            val (keyName, label) = when (character) {
                '.' -> "period" to "Period"; '\'' -> "apostrophe" to "Apostrophe"; '-' -> "hyphen" to "Hyphen"
                '?' -> "question" to "Question mark"; '&' -> "ampersand" to "Ampersand"
                '!' -> "exclamation" to "Exclamation mark"; ':' -> "colon" to "Colon"; '/' -> "slash" to "Slash"
                '_' -> "underscore" to "Underscore"; '=' -> "equals" to "Equals"; '@' -> "at" to "At sign"
                '%' -> "percent" to "Percent"; '+' -> "plus" to "Plus"; '#' -> "hash" to "Number sign"
                '~' -> "tilde" to "Tilde"; ',' -> "comma" to "Comma"
                else -> character.toString() to character.toString()
            }
            symbols += key(character.toString(), keyName, label, LETTER) { onInsert(character.toString()) }.also {
                it.visibility = View.GONE
                strip.addView(it, letter(symbolPitch))
            }
        }
        strip.addView(deleteKey(), LinearLayout.LayoutParams(pt(66.2f), pt(76f)).apply { marginStart = pt(if (search) 6.3f else 4f) })
        val firstRow = keys.toList()
        val block = LinearLayout(ui.context).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        block.addView(strip, LinearLayout.LayoutParams(-2, -2))
        if (standard && symbolKeys.any(Char::isDigit)) {
            // The digits' row begins 112 points right of the first letter and 80 points below the letters' row.
            val numbers = strip()
            symbolKeys.filter(Char::isDigit).forEach { character ->
                digits += key(character.toString(), character.toString(), character.toString(), LETTER) {
                    onInsert(character.toString())
                }.also { numbers.addView(it, letter(letterPitch)) }
            }
            block.addView(numbers, LinearLayout.LayoutParams(-2, -2).apply {
                topMargin = pt(4f)
                marginStart = pt(89.3f + 12f + 112.4f)
            })
        }
        pane.addView(block, LinearLayout.LayoutParams(-2, -2).apply { gravity = if (search) Gravity.START else Gravity.CENTER_HORIZONTAL })
        if (standard) {
            // The kit's switcher: a bar 297 by 50 points (white at 20%, 7 point corners) holding abc, ABC and #+-.
            val switcher = strip().apply { background = plate(0x33FFFFFF, 7f) }
            listOf("abc" to "Small letters", "ABC" to "Capital letters", "#+-" to "Symbols").forEachIndexed { index, (label, description) ->
                segments += key(label, "set-$index", description, SEGMENT) { showSet(index) }.also {
                    it.isSelected = index == 0
                    switcher.addView(it, LinearLayout.LayoutParams(pt(99f), pt(50f)))
                }
            }
            pane.addView(switcher, LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = pt(18f) })
        }
        val submit = key(submitLabel, "submit", submitDescription, if (standard) SYSTEM else ACTION, onSubmit).apply { isSelected = true }
        val hide = key(hideLabel, "hide", hideDescription, if (standard) SYSTEM else ACTION, onHide)
        if (standard) {
            // The kit's system buttons: 500 by 66 points, one under the other 14 points apart.
            val actions = LinearLayout(ui.context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                clipChildren = false
                clipToPadding = false
            }
            actions.addView(submit, LinearLayout.LayoutParams(pt(500f), pt(66f)))
            actions.addView(hide, LinearLayout.LayoutParams(pt(500f), pt(66f)).apply { topMargin = pt(14f) })
            pane.addView(actions, LinearLayout.LayoutParams(-1, -2).apply { topMargin = pt(114f) })
            rows += listOf(firstRow, digits.toList(), segments.toList(), listOf(submit), listOf(hide))
        } else {
            val actions = strip().apply { gravity = Gravity.CENTER }
            actions.addView(submit, LinearLayout.LayoutParams(pt(250f), pt(66f)).apply { marginEnd = pt(16f) })
            actions.addView(hide, LinearLayout.LayoutParams(pt(250f), pt(66f)))
            pane.addView(actions, LinearLayout.LayoutParams(-1, -2).apply { topMargin = pt(24f) })
            rows += listOf(firstRow, listOf(submit, hide))
        }
        linkFocus()
    }

    /** "123" swaps the letters for digits and punctuation in the same line; "abc" swaps back. */
    private fun toggleMode() {
        symbolMode = !symbolMode
        letters.forEach { it.visibility = if (symbolMode) View.GONE else View.VISIBLE }
        symbols.forEach { it.visibility = if (symbolMode) View.VISIBLE else View.GONE }
        mode?.text = if (symbolMode) "abc" else "123"
        mode?.contentDescription = if (symbolMode) "Letters" else "Numbers and symbols"
        linkFocus()
    }

    fun focusFirst(): Boolean = ((if (startOnDigits) digits.firstOrNull() else null)
        ?: (if (symbolMode) symbols else letters).firstOrNull())?.requestFocus() ?: false

    /** Opens on the digits, for PINs and other numbers. */
    fun showSymbols() {
        if (digits.isNotEmpty()) startOnDigits = true
        else if (!symbolMode) toggleMode()
    }

    /** The switcher's choice: 0 small letters, 1 capitals, 2 symbols. */
    private fun showSet(set: Int) {
        if ((set == 2) != symbolMode) toggleMode()
        if (set != 2 && (set == 1) != capitals) toggleCapitals()
        segments.forEachIndexed { index, segment -> segment.isSelected = index == set }
    }

    private fun toggleCapitals() {
        capitals = !capitals
        letters.forEachIndexed { index, key ->
            val character = 'a' + index
            key.text = if (capitals) character.uppercaseChar().toString() else character.toString()
        }
        shift?.apply {
            text = if (capitals) "abc" else "ABC"
            contentDescription = if (capitals) "Small letters" else "Capital letters"
        }
    }

    /** Kit points to pixels. */
    private fun pt(points: Float) = (points * ui.scale / 2f + .5f).toInt()

    private fun plate(color: Int, radius: Float) = GradientDrawable().apply { setColor(color); cornerRadius = pt(radius).toFloat() }

    private fun key(label: String, name: String, description: String, size: Int, action: () -> Unit): TextView =
        ui.text(label, size, palette.text).apply {
            id = View.generateViewId()
            tag = "tv:search:key:$name"
            contentDescription = description
            gravity = Gravity.CENTER
            maxLines = 1
            isFocusable = true
            isFocusableInTouchMode = true
            isClickable = true
            defaultFocusHighlightEnabled = false
            // A single letter never shortens to an ellipsis, even in the narrow keys of the one-line keyboard.
            if (size != WORD) { ellipsize = null; setPadding(0, 0, 0, 0); includeFontPadding = false } else setPadding(ui.px(2), 0, ui.px(2), 0)
            typeface = ui.font(500)
            isAllCaps = size == WORD
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,
                CameoTvTextStyle.size(pt(when (size) { LETTER -> 48f; ACTION, SEGMENT -> 29f; SYSTEM -> 38f; else -> 20f }).toFloat()))
            val focus = intArrayOf(android.R.attr.state_focused)
            val rest = intArrayOf()
            // Letters: white at half strength, black on the white plate under focus. Word keys: black on their
            // light plate. Actions: white on a resting button, black on the focused one.
            val chosen = intArrayOf(android.R.attr.state_selected)
            setTextColor(when (size) {
                LETTER -> android.content.res.ColorStateList(arrayOf(focus, rest), intArrayOf(CameoTvKit.INK, CameoTvKit.TEXT_SECONDARY))
                ACTION, SYSTEM -> android.content.res.ColorStateList(arrayOf(focus, rest), intArrayOf(CameoTvKit.INK, CameoTvKit.TEXT))
                // The switcher's chosen set is white, the others at half strength.
                SEGMENT -> android.content.res.ColorStateList(arrayOf(focus, chosen, rest), intArrayOf(CameoTvKit.INK, CameoTvKit.TEXT, CameoTvKit.TEXT_SECONDARY))
                else -> android.content.res.ColorStateList(arrayOf(focus, rest), intArrayOf(CameoTvKit.INK, CameoTvKit.INK))
            })
            background = StateListDrawable().apply {
                when (size) {
                    LETTER -> { addState(focus, plate(CameoTvKit.PLATE, 8f)); addState(rest, ColorDrawable(0)) }
                    ACTION -> { addState(focus, plate(CameoTvKit.PLATE_ALERT, 16f)); addState(rest, CameoTvKit.Added(CameoTvKit.ALERT_BUTTON, pt(16f).toFloat())) }
                    SEGMENT -> { addState(focus, plate(0xFFFFFFFF.toInt(), 7f)); addState(rest, ColorDrawable(0)) }
                    // The kit's system button: #828282 at 65% with 12 point corners.
                    SYSTEM -> { addState(focus, plate(CameoTvKit.PLATE, 12f)); addState(rest, plate(0xA6828282.toInt(), 12f)) }
                    else -> { addState(focus, plate(CameoTvKit.PLATE, 7f)); addState(rest, plate(CameoTvKit.TEXT_SECONDARY, 7f)) }
                }
            }
            setOnFocusChangeListener { button, focused ->
                if (!focused) { button.isPressed = false; lastDeleteTime = 0L }
                controls.moveFocus(button, focused)
            }
            setOnClickListener { action() }
            keys += this
        }

    /** A small microphone drawn in the key's ink, as tvOS marks dictation. */
    private class MicGlyph(private val stroke: Float) : android.graphics.drawable.Drawable() {
        private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            strokeCap = android.graphics.Paint.Cap.ROUND
        }
        var ink = 0xFFFFFFFF.toInt()
            set(value) { field = value; invalidateSelf() }
        override fun getIntrinsicWidth() = (stroke * 9).toInt()
        override fun getIntrinsicHeight() = (stroke * 11).toInt()
        override fun draw(canvas: android.graphics.Canvas) {
            val b = bounds
            val w = b.width().toFloat(); val h = b.height().toFloat()
            paint.color = ink
            paint.style = android.graphics.Paint.Style.FILL
            canvas.drawRoundRect(b.left + w * .32f, b.top.toFloat(), b.left + w * .68f, b.top + h * .62f, w * .18f, w * .18f, paint)
            paint.style = android.graphics.Paint.Style.STROKE
            paint.strokeWidth = stroke
            canvas.drawArc(b.left + w * .14f, b.top + h * .22f, b.left + w * .86f, b.top + h * .78f, 20f, 140f, false, paint)
            canvas.drawLine(b.exactCenterX(), b.top + h * .78f, b.exactCenterX(), b.bottom - stroke / 2, paint)
        }
        override fun setAlpha(alpha: Int) { paint.alpha = alpha }
        override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) { paint.colorFilter = colorFilter }
        @Deprecated("Drawable opacity") override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
    }

    private companion object {
        /** Kinds of key, passed as the label's starting size. */
        const val WORD = 13
        const val LETTER = 19
        const val ACTION = 15
        const val SEGMENT = 16
        const val SYSTEM = 17
    }

    /** The kit's delete glyph: a tag pointing left with a cross in it, drawn in the key's ink. */
    private class DeleteGlyph(private val stroke: Float) : android.graphics.drawable.Drawable() {
        private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            style = android.graphics.Paint.Style.STROKE
            strokeCap = android.graphics.Paint.Cap.ROUND
            strokeJoin = android.graphics.Paint.Join.ROUND
        }
        private val outline = android.graphics.Path()
        var ink = 0xFFFFFFFF.toInt()
            set(value) { field = value; invalidateSelf() }
        override fun getIntrinsicWidth() = (stroke * 15).toInt()
        override fun getIntrinsicHeight() = (stroke * 11).toInt()
        override fun draw(canvas: android.graphics.Canvas) {
            val b = bounds
            val w = b.width().toFloat(); val h = b.height().toFloat()
            val inset = stroke / 2f
            paint.color = ink
            paint.strokeWidth = stroke
            outline.rewind()
            outline.moveTo(b.left + inset, b.exactCenterY())
            outline.lineTo(b.left + h * .48f, b.top + inset)
            outline.lineTo(b.right - inset, b.top + inset)
            outline.lineTo(b.right - inset, b.bottom - inset)
            outline.lineTo(b.left + h * .48f, b.bottom - inset)
            outline.close()
            canvas.drawPath(outline, paint)
            val cx = b.left + w * .62f; val cy = b.exactCenterY(); val reach = h * .19f
            canvas.drawLine(cx - reach, cy - reach, cx + reach, cy + reach, paint)
            canvas.drawLine(cx - reach, cy + reach, cx + reach, cy - reach, paint)
        }
        override fun setAlpha(alpha: Int) { paint.alpha = alpha }
        override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) { paint.colorFilter = colorFilter }
        @Deprecated("Drawable opacity") override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
    }

    private fun strip() = LinearLayout(ui.context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        clipChildren = false
        clipToPadding = false
        isFocusable = false
    }

    private fun linkFocus() {
        rows.ifEmpty { listOf(keys) }.forEach { row ->
            val line = row.filter { it.visibility == View.VISIBLE }
            line.forEachIndexed { index, button ->
                button.nextFocusLeftId = line.getOrNull(index - 1)?.id ?: button.id
                button.nextFocusRightId = line.getOrNull(index + 1)?.id ?: button.id
                // The query field above, the other rows and the suggestions below own the vertical moves.
                button.nextFocusUpId = View.NO_ID
                button.nextFocusDownId = View.NO_ID
            }
        }
    }

    private fun resetPresses() {
        lastDeleteTime = 0L
        keys.forEach { button ->
            button.isPressed = false
            button.animate().cancel()
            button.scaleX = 1f
            button.scaleY = 1f
            button.translationZ = 0f
        }
    }
}
