package dev.pov.tv

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * tvOS's full-screen keyboard: the page frosts over, a large title and the line being typed stand at the top,
 * and the one-line keyboard runs under them. Save hands the text to the caller; an error it throws is shown under
 * the line and the screen stays open. Select on the line opens the TV's own keyboard, for pasting or a phone.
 */
internal object CameoTvTextEntry {
    /** Words that read as a name get a capital at the start of each word. */
    fun looksLikeName(hint: String) = hint.endsWith("name", ignoreCase = true) && !hint.contains("username", ignoreCase = true)

    /** PINs, ages and other numbers open on the digits. */
    fun looksNumeric(title: String, hint: String) = title.contains("PIN") || hint.contains("digits") || hint.contains("age from")

    fun show(
        activity: Activity,
        theme: ThemeSpec,
        title: String,
        hint: String,
        initial: String,
        secret: Boolean = false,
        trimInput: Boolean = true,
        describe: (Exception) -> String,
        save: (String) -> Unit,
    ): Dialog {
        val ui = ConceptUi(activity, theme)
        val words = !secret && looksLikeName(hint)
        val numeric = looksNumeric(title, hint)
        // A household PIN is typed on the kit's PIN entry screen: boxes for the digits, a row of digits, one button.
        val pin = secret && (title.contains("PIN") || hint.contains("PIN"))
        fun pt(points: Float) = (points * ui.scale / 2f + .5f).toInt()
        val dialog = object : Dialog(activity, android.R.style.Theme_DeviceDefault_NoActionBar_Fullscreen) {
            // On the Quest what the pointer rests on takes focus, so a key lights under it and one pinch types it
            // (keys take focus on a first press otherwise, so every letter needed two).
            override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean {
                if (CameoSpatial.active && event.actionMasked == android.view.MotionEvent.ACTION_DOWN)
                    window?.decorView?.let { CameoSpatial.focusUnder(it, event.x, event.y) }
                return super.dispatchTouchEvent(event)
            }

            override fun dispatchGenericMotionEvent(event: android.view.MotionEvent): Boolean {
                if (CameoSpatial.active && (event.actionMasked == android.view.MotionEvent.ACTION_HOVER_MOVE ||
                        event.actionMasked == android.view.MotionEvent.ACTION_HOVER_ENTER))
                    window?.decorView?.let { CameoSpatial.focusUnder(it, event.x, event.y) }
                return super.dispatchGenericMotionEvent(event)
            }
        }
        val root = FrameLayout(activity).apply {
            tag = "cameo-tv:text-entry"
            clipChildren = false
        }
        CameoTvFrost.behind(root, activity.window, resting = 0xE6101012.toInt(), darken = 0xA6000000.toInt())
        val column = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            clipChildren = false
            clipToPadding = false
        }
        // The kit's sign-in screen: a 48 point Medium title 144 points down and a 29 point Medium line at 30% under it.
        // The kit's PIN entry: a 57 point Bold title at half strength 168 points down, two 29 point lines at 30%
        // from 273, the digit boxes from 437, the digits' plates from 712 and the button from 866.
        column.addView(ui.text(title, 24, if (pin) CameoTvKit.TEXT_SECONDARY else Color.WHITE).apply {
            typeface = ui.font(if (pin) 700 else 500)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, CameoTvTextStyle.size((if (pin) 28.5f else 24f) * ui.scale))
            tag = "cameo-tv:text-entry:title"
            gravity = Gravity.CENTER
            maxLines = if (pin) 1 else 2
            if (android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
        }, LinearLayout.LayoutParams(-1, if (pin) pt(66f) else -2))
        column.addView(ui.text(hint, 14, CameoTvKit.TEXT_TERTIARY).apply {
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, CameoTvTextStyle.size(14.5f * ui.scale))
            tag = "cameo-tv:text-entry:hint"
            gravity = if (pin) Gravity.CENTER_HORIZONTAL or Gravity.TOP else Gravity.CENTER
            maxLines = 2
        }, LinearLayout.LayoutParams(ui.px(480), if (pin) pt(72f) else -2).apply { topMargin = if (pin) pt(39f) else ui.px(20) })
        val boxes = if (pin) CameoTvPinBoxes(activity, ui.scale / 2f).apply { tag = "cameo-tv:text-entry:pin" } else null
        if (boxes != null) column.addView(boxes, LinearLayout.LayoutParams(pt(960f), pt(180f)).apply { topMargin = pt(92f) })

        val field = object : EditText(activity) {
            override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
                // Select on the line asks for the TV's own keyboard (paste, a phone remote, voice).
                if ((keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) && event.repeatCount == 0) {
                    context.getSystemService(InputMethodManager::class.java)?.showSoftInput(this, 0)
                    return true
                }
                return super.onKeyDown(keyCode, event)
            }
        }.apply {
            id = View.generateViewId()
            tag = "cameo-tv:text-entry:field"
            setSingleLine()
            setText(initial.trim().takeIf { it.isNotEmpty() } ?: "")
            setSelection(text.length)
            this.hint = ""
            showSoftInputOnFocus = false
            inputType = InputType.TYPE_CLASS_TEXT or when {
                secret -> InputType.TYPE_TEXT_VARIATION_PASSWORD
                words -> InputType.TYPE_TEXT_FLAG_CAP_WORDS
                else -> InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            }
            setTextColor(Color.WHITE)
            // The kit's field: a platter 600 by 70 points with 12 point corners, white at 5%, and 38 point Medium
            // type 20 points in.
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, ui.px(19) * CameoTvTextStyle.sizeFactor)
            typeface = ui.font(500)
            includeFontPadding = false
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            background = android.graphics.drawable.StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), ui.rounded(0x0DFFFFFF, 6, 0x99FFFFFF.toInt()))
                addState(intArrayOf(), ui.rounded(0x0DFFFFFF, 6))
            }
            setPaddingRelative(ui.px(10), 0, ui.px(10), 0)
            defaultFocusHighlightEnabled = false
            contentDescription = title
        }
        val caret = View(activity).apply {
            setBackgroundColor(Color.WHITE)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val line = FrameLayout(activity).apply { clipChildren = false }
        line.addView(field, FrameLayout.LayoutParams(-1, -1))
        line.addView(caret, FrameLayout.LayoutParams(ui.px(2), ui.px(22), Gravity.START or Gravity.CENTER_VERTICAL))
        if (!pin) column.addView(line, LinearLayout.LayoutParams(ui.px(300), ui.px(35)).apply { topMargin = ui.px(55) })
        val error = ui.text("", 11, 0xFFFFB9AA.toInt()).apply {
            tag = "cameo-tv:text-entry:error"
            gravity = Gravity.CENTER
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            visibility = View.INVISIBLE
        }
        column.addView(error, LinearLayout.LayoutParams(ui.px(720), if (pin) pt(26f) else ui.px(13)).apply {
            topMargin = if (pin) pt(20f) else ui.px(1)
            // The digits' plates begin 95 points under the boxes.
            if (pin) bottomMargin = pt(49f)
        })

        fun showError(message: String) {
            error.text = message
            error.visibility = View.VISIBLE
        }
        fun insert(value: String) {
            if (pin && (value.length != 1 || value[0] !in '0'..'9' || field.text.length >= 8)) return
            val text = field.text
            val start = minOf(field.selectionStart, field.selectionEnd).takeIf { it >= 0 } ?: text.length
            val end = maxOf(field.selectionStart, field.selectionEnd).takeIf { it >= 0 } ?: start
            val before = text.subSequence(0, start)
            val typed = if (words && value.length == 1 && value[0].isLetter() && (before.isEmpty() || before.last() == ' '))
                value.uppercase() else value
            text.replace(start, end, typed)
            field.setSelection((start + typed.length).coerceAtMost(field.text.length))
        }
        fun delete() {
            val text = field.text
            val start = minOf(field.selectionStart, field.selectionEnd).takeIf { it >= 0 } ?: text.length
            val end = maxOf(field.selectionStart, field.selectionEnd).takeIf { it >= 0 } ?: start
            if (end == 0) return
            if (start != end) text.delete(start, end) else {
                val previous = Character.offsetByCodePoints(text, end, -1)
                text.delete(previous, end)
            }
        }
        fun submit() {
            val value = field.text.toString().let { if (trimInput) it.trim() else it }
            if (value.isBlank()) { showError("Enter a value before saving."); return }
            try { save(value); dialog.dismiss() }
            catch (problem: Exception) { showError(describe(problem)) }
        }
        val keyboard = CameoTvSearchKeyboard(activity, theme, ::insert, ::delete, ::submit, { dialog.cancel() },
            onDictate = null, submitLabel = if (pin) "Done" else "Save", submitDescription = if (pin) "Confirm $title" else "Save $title",
            hideLabel = "Cancel",
            hideDescription = "Close without saving", symbolKeys = if (secret) "1234567890" else "1234567890.-_/:@?=&%+#",
            shiftKey = !secret, letterPitch = 54.2f, digitsOnly = pin)
        keyboard.view.background = null
        column.addView(keyboard.view, LinearLayout.LayoutParams(-1, -2))
        root.addView(column, FrameLayout.LayoutParams(-1, -2, Gravity.TOP).apply {
            leftMargin = ui.px(CameoTvSafeArea.SIDE)
            rightMargin = ui.px(CameoTvSafeArea.SIDE)
            topMargin = if (pin) pt(168f) else ui.px(72)
        })

        // The caret blinks at the end of the line while the keyboard has focus; the field's own cursor takes over
        // when Select is pressed on it.
        val blink = object : Runnable {
            var on = true
            override fun run() {
                on = !on
                caret.alpha = if (on && !field.isFocused) 1f else 0f
                caret.postDelayed(this, 530L)
            }
        }
        fun placeCaret() {
            val layout = field.layout
            val end = field.text.length
            val x = if (layout != null) layout.getPrimaryHorizontal(end) - field.scrollX else 0f
            caret.translationX = (field.paddingStart + x).coerceAtMost((field.width - field.paddingEnd).toFloat())
            blink.on = true
            caret.alpha = if (field.isFocused) 0f else 1f
        }
        field.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                boxes?.typed = s?.length ?: 0
                if (error.visibility == View.VISIBLE) error.visibility = View.INVISIBLE
                field.post(::placeCaret)
            }
        })
        field.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> placeCaret() }
        field.setOnFocusChangeListener { _, _ -> placeCaret() }
        // Up from the keys reaches the line, and Down from the line returns to the keys.
        field.nextFocusDownId = View.NO_ID

        root.isFocusableInTouchMode = false
        dialog.setContentView(root)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
            setWindowAnimations(0)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN or
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
            if (secret) addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        dialog.setOnKeyListener { _, code, event ->
            // A hardware or phone keyboard types into the line while the on-screen keys hold focus.
            if (!keyboard.view.hasFocus() || event.isCtrlPressed || event.isAltPressed) return@setOnKeyListener false
            if (code == KeyEvent.KEYCODE_DEL) {
                if (event.action == KeyEvent.ACTION_DOWN) delete()
                return@setOnKeyListener true
            }
            val character = event.unicodeChar
            if (character <= 0 || !Character.isValidCodePoint(character) || Character.isISOControl(character)) return@setOnKeyListener false
            if (event.action == KeyEvent.ACTION_DOWN) insert(String(Character.toChars(character)))
            true
        }
        dialog.setOnShowListener {
            if (numeric) keyboard.showSymbols()
            keyboard.focusFirst()
            caret.post(blink)
            if (CameoTvGlassPreferences.motionEnabled(activity)) {
                column.alpha = 0f
                column.translationY = ui.px(14).toFloat()
                column.animate().alpha(1f).translationY(0f).setDuration(200L)
                    .setInterpolator(android.view.animation.DecelerateInterpolator()).start()
            }
        }
        dialog.setOnDismissListener { caret.removeCallbacks(blink) }
        dialog.show()
        return dialog
    }
}

/**
 * The kit's PIN area: boxes 100 by 180 points (#E1E1E1 at 70%, 12 point corners) 20 points apart, centred. A typed
 * digit shows as a 16 point dot at half strength. Four boxes, and one more for each digit after the fourth.
 */
internal class CameoTvPinBoxes(context: android.content.Context, private val unit: Float) : View(context) {
    var typed = 0
        set(value) {
            if (field == value) return
            field = value
            contentDescription = if (value == 1) "1 digit entered" else "$value digits entered"
            invalidate()
        }
    val boxes: Int get() = typed.coerceIn(4, 8)
    private val box = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = 0xB3E1E1E1.toInt() }
    private val dot = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = CameoTvKit.TEXT_SECONDARY }

    init { contentDescription = "0 digits entered" }

    override fun onDraw(canvas: android.graphics.Canvas) {
        val count = boxes
        val wide = 100f * unit
        val tall = 180f * unit
        val gap = 20f * unit
        var x = (width - (count * wide + (count - 1) * gap)) / 2f
        repeat(count) { index ->
            canvas.drawRoundRect(x, 0f, x + wide, tall, 12f * unit, 12f * unit, box)
            if (index < typed) canvas.drawCircle(x + wide / 2f, tall / 2f, 8f * unit, dot)
            x += wide + gap
        }
    }
}
