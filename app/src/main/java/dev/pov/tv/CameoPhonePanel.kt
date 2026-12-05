package dev.pov.tv

import android.app.AlertDialog
import android.content.Context
import android.content.DialogInterface
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.CheckedTextView
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.roundToInt

/** What a list of choices is, and what happens when one is tapped. */
internal class CameoPhoneChoices(
    val labels: Array<out CharSequence>,
    val checked: Int?,
    val listener: DialogInterface.OnClickListener?,
)

internal class CameoPhoneAction(val label: CharSequence, val listener: DialogInterface.OnClickListener?)

/**
 * iOS 27's alert and action sheet on the phone, to the measure of Apple's design kit: a card of dark glass 300
 * points wide with 34 point corners, the title in Semibold and the message in Body 22 points in from its edge, and
 * under them capsule buttons 48 points tall and 8 apart. Two buttons stand side by side, the default one in the
 * theme's tint; a list of choices is stacked as the action sheet stacks its actions.
 *
 * It is an [AlertDialog], so everything that asks for one (its buttons, its list, a form set as its view) works
 * as it did with Android's own.
 */
internal class CameoPhonePanel(
    context: Context,
    private val theme: MobileCameoTheme,
    private val choices: CameoPhoneChoices?,
    private val custom: View?,
    private val actions: Map<Int, CameoPhoneAction>,
) : AlertDialog(context) {
    private val density = this.context.resources.displayMetrics.density
    private val tint = theme.palette.accent
    private val actionViews = mutableMapOf<Int, Button>()
    private var list: ListView? = null
    private var header: TextView? = null
    private var messageView: TextView? = null
    private var messageContainer: View? = null
    private var titleText: CharSequence? = null
    private var messageText: CharSequence? = null
    private var firstInput: EditText? = null

    private fun dp(value: Int) = (value * density).roundToInt()

    override fun setTitle(title: CharSequence?) {
        super.setTitle(title)
        titleText = title
        header?.apply { text = title; visibility = if (title.isNullOrEmpty()) View.GONE else View.VISIBLE }
    }

    override fun setMessage(message: CharSequence?) {
        super.setMessage(message)
        messageText = message
        messageView?.text = message
        messageContainer?.visibility = if (message.isNullOrEmpty()) View.GONE else View.VISIBLE
    }

    override fun getButton(whichButton: Int): Button? = actionViews[whichButton]

    override fun getListView(): ListView? = list

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val card = object : LinearLayout(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val safe = (resources.displayMetrics.heightPixels - dp(96)).coerceAtLeast(dp(200))
                val limit = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) safe
                    else minOf(MeasureSpec.getSize(heightMeasureSpec), safe)
                super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST))
            }
        }.apply {
            tag = "cameo:phone-panel"
            orientation = LinearLayout.VERTICAL
            background = CameoPhoneKit.glassCard(context, CameoPhoneKit.ALERT_RADIUS)
            clipToOutline = true
            val padding = dp(CameoPhoneKit.ALERT_PADDING)
            setPadding(padding, padding, padding, padding)
        }
        // The kit sets the text 22 points from the card's edge: 8 inside its padding.
        header = CameoPhoneKit.text(context, "", CameoPhoneKit.HEADLINE, CameoPhoneKit.LABEL).apply {
            tag = "cameo:phone-panel:title"
            setPadding(dp(8), dp(8), dp(8), 0)
            if (android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
        }
        card.addView(header, LinearLayout.LayoutParams(-1, -2))
        val message = CameoPhoneKit.text(context, "", CameoPhoneKit.BODY, CameoPhoneKit.LABEL).apply {
            tag = "cameo:phone-panel:message"
            setPadding(dp(8), dp(10), dp(8), 0)
        }
        messageView = message
        val messageScroll = scrollContent(message)
        messageContainer = messageScroll
        val hasOtherContent = choices != null || custom != null
        card.addView(messageScroll, LinearLayout.LayoutParams(-1, -2, if (hasOtherContent) 0f else 1f))
        choices?.let { choice ->
            list = makeList(choice).also {
                card.addView(it, LinearLayout.LayoutParams(-1, -2, 1f).apply { topMargin = dp(GAP_UNDER_TEXT) })
            }
        }
        custom?.let { form ->
            styleInputs(form)
            (form.parent as? ViewGroup)?.removeView(form)
            val content = if (form is ScrollView) form else scrollContent(form)
            card.addView(content, LinearLayout.LayoutParams(-1, -2, 1f).apply { topMargin = dp(12) })
        }
        if (actions.isNotEmpty()) card.addView(buttons(), LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = dp(if (choices != null) CameoPhoneKit.ALERT_GAP else GAP_UNDER_TEXT)
        })
        setTitle(titleText)
        setMessage(messageText)
        // A card with nothing above its list or buttons needs no gap there.
        if (titleText.isNullOrEmpty() && messageText.isNullOrEmpty()) (card.getChildAt(2)?.layoutParams as? LinearLayout.LayoutParams)?.topMargin = 0
        setContentView(card)
        window?.apply {
            setGravity(Gravity.CENTER)
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            // The kit's overlay: black at 48%.
            setDimAmount(.48f)
            if (firstInput != null) {
                clearFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)
                setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        val screen = (context.resources.displayMetrics.widthPixels / density).roundToInt()
        // A form may need more room than the kit's alert; it never comes closer than 16 points to the screen's sides.
        val width = minOf(if (custom != null) FORM_WIDTH else CameoPhoneKit.ALERT_WIDTH, screen - 32)
        window?.setLayout(dp(width), WindowManager.LayoutParams.WRAP_CONTENT)
    }

    private fun scrollContent(content: View): ScrollView = ScrollView(context).apply {
        clipToPadding = false
        isVerticalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        addView(content, ViewGroup.LayoutParams(-1, -2))
    }

    /** The kit's text field: a row 52 points tall on the secondary fill, its text 17 point Medium 16 points in. */
    private fun styleInputs(view: View) {
        if (view is EditText) {
            if (firstInput == null && view.isEnabled && view.isFocusable) firstInput = view
            view.minimumHeight = maxOf(view.minimumHeight, dp(CameoPhoneKit.ROW))
            view.setTextColor(CameoPhoneKit.LABEL)
            view.setHintTextColor(CameoPhoneKit.LABEL_TERTIARY)
            view.textSize = 17f
            view.typeface = CameoPhoneKit.font(context, 500)
            view.background = CameoPhoneKit.rounded(context, CameoPhoneKit.FILL_SECONDARY, CameoPhoneKit.GROUP_RADIUS)
            view.setPaddingRelative(dp(16), dp(8), dp(16), dp(8))
        }
        if (view is ViewGroup) for (index in 0 until view.childCount) styleInputs(view.getChildAt(index))
    }

    private fun capsuleButton(which: Int, action: CameoPhoneAction, prominent: Boolean) = Button(context).apply {
        id = View.generateViewId()
        tag = "cameo:phone-panel:button:$which"
        text = action.label
        isAllCaps = false
        minHeight = 0
        minimumHeight = 0
        stateListAnimator = null
        backgroundTintList = null
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        setPadding(dp(12), 0, dp(12), 0)
        CameoPhoneKit.apply(this, CameoPhoneKit.HEADLINE)
        // The default action stands on the tint; the others on the kit's secondary fill.
        val ink = if (prominent) CameoPhoneKit.inkOn(tint) else CameoPhoneKit.LABEL
        setTextColor(ColorStateList(arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
            intArrayOf(CameoPhoneKit.LABEL_TERTIARY, ink)))
        background = StateListDrawable().apply {
            addState(intArrayOf(-android.R.attr.state_enabled), CameoPhoneKit.capsule(CameoPhoneKit.FILL_QUATERNARY))
            addState(intArrayOf(), CameoPhoneKit.pressable(
                CameoPhoneKit.capsule(if (prominent) tint else CameoPhoneKit.FILL_SECONDARY), CameoPhoneKit.capsule(Color.WHITE)))
        }
        setOnClickListener {
            action.listener?.onClick(this@CameoPhonePanel, which)
            dismiss()
        }
    }

    private fun buttons(): LinearLayout {
        val order = listOf(DialogInterface.BUTTON_NEGATIVE, DialogInterface.BUTTON_NEUTRAL, DialogInterface.BUTTON_POSITIVE)
            .filter { it in actions }
        // Two short labels stand side by side, Cancel first; anything more is stacked with the default on top.
        val sideBySide = order.size == 2 && order.all { actions.getValue(it).label.length <= 12 }
        return LinearLayout(context).apply {
            orientation = if (sideBySide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            val shown = if (sideBySide) order else order.reversed()
            shown.forEachIndexed { index, which ->
                val button = capsuleButton(which, actions.getValue(which), prominent = which == DialogInterface.BUTTON_POSITIVE)
                actionViews[which] = button
                addView(button, (if (sideBySide) LinearLayout.LayoutParams(0, dp(CameoPhoneKit.ALERT_BUTTON), 1f)
                    else LinearLayout.LayoutParams(-1, dp(CameoPhoneKit.ALERT_BUTTON))).apply {
                    if (index > 0) { if (sideBySide) marginStart = dp(CameoPhoneKit.ALERT_GAP) else topMargin = dp(CameoPhoneKit.ALERT_GAP) }
                })
            }
        }
    }

    private fun makeList(choice: CameoPhoneChoices): ListView {
        val single = choice.checked != null
        return ListView(context).apply {
            id = View.generateViewId()
            tag = "cameo:phone-panel:choices"
            setItemsCanFocus(false)
            isVerticalScrollBarEnabled = false
            divider = ColorDrawable(Color.TRANSPARENT)
            dividerHeight = dp(CameoPhoneKit.ALERT_GAP)
            selector = ColorDrawable(Color.TRANSPARENT)
            overScrollMode = View.OVER_SCROLL_NEVER
            choiceMode = if (single) ListView.CHOICE_MODE_SINGLE else ListView.CHOICE_MODE_NONE
            adapter = object : BaseAdapter() {
                override fun getCount(): Int = choice.labels.size
                override fun getItem(position: Int): CharSequence = choice.labels[position]
                override fun getItemId(position: Int): Long = position.toLong()
                override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                    val row = convertView as? TextView ?: choiceRow(single)
                    row.text = getItem(position)
                    return row
                }
            }
            val selected = choice.checked?.takeIf { it in choice.labels.indices }
            if (selected != null) setItemChecked(selected, true)
            if (choice.labels.isNotEmpty()) setSelection(selected ?: 0)
            choice.listener?.let { listener ->
                setOnItemClickListener { _, _, position, _ ->
                    listener.onClick(this@CameoPhonePanel, position)
                    if (!single) dismiss()
                }
            }
        }
    }

    /**
     * An action sheet's action: a capsule on the secondary fill, its label centred in Semibold. An option that
     * can be chosen is set left, with the kit's checkmark in the tint at the end of the chosen one.
     */
    private fun choiceRow(single: Boolean): TextView {
        val row = if (single) CheckedTextView(context).apply {
            setCheckMarkDrawable(CameoPhoneKit.Checkmark(tint, density))
        } else TextView(context)
        return row.apply {
            gravity = if (single) Gravity.CENTER_VERTICAL or Gravity.START else Gravity.CENTER
            minHeight = dp(CameoPhoneKit.ALERT_BUTTON)
            setPaddingRelative(dp(20), dp(6), dp(if (single) 16 else 20), dp(6))
            setTextColor(CameoPhoneKit.LABEL)
            CameoPhoneKit.apply(this, CameoPhoneKit.HEADLINE, weight = if (single) 400 else 600)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            // Two lines of label need a softer corner than a capsule's.
            background = InsetDrawable(CameoPhoneKit.pressable(
                CameoPhoneKit.rounded(context, CameoPhoneKit.FILL_SECONDARY, CameoPhoneKit.ALERT_BUTTON / 2),
                CameoPhoneKit.rounded(context, Color.WHITE, CameoPhoneKit.ALERT_BUTTON / 2)), 0)
        }
    }

    private companion object {
        /** The kit sets 24 points between an alert's text and its buttons or actions. */
        const val GAP_UNDER_TEXT = 24
        const val FORM_WIDTH = 340
    }
}
