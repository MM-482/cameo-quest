package dev.pov.tv

import android.animation.ValueAnimator
import android.app.AlertDialog
import android.app.UiModeManager
import android.content.Context
import android.content.DialogInterface
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.StateListDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.CheckedTextView
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import java.util.function.Consumer

internal object CameoPanels {
    fun builder(context: Context, theme: ThemeSpec? = null, television: Boolean = isTelevision(context)): CameoPanelBuilder =
        CameoPanelBuilder(context, if (television) theme ?: ThemePreferences(context).selectedCameoTv() else null,
            if (television) null else phoneGlassTheme(context))

    /** A phone has one look, and with it iOS 27's alert. */
    private fun phoneGlassTheme(@Suppress("UNUSED_PARAMETER") context: Context): MobileCameoTheme = MobileCameoTheme.only

    private fun isTelevision(context: Context): Boolean =
        context.resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK == Configuration.UI_MODE_TYPE_TELEVISION ||
            context.getSystemService(UiModeManager::class.java)?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION
}

internal class CameoPanelBuilder(private val context: Context, private val tvTheme: ThemeSpec?,
    private val phoneTheme: MobileCameoTheme? = null) {
    private var title: CharSequence? = null
    private var message: CharSequence? = null
    private var custom: View? = null
    private var choices: PanelChoices? = null
    private var cancelable = true
    private var onCancel: DialogInterface.OnCancelListener? = null
    private var onDismiss: DialogInterface.OnDismissListener? = null
    private val buttons = mutableMapOf<Int, PanelAction>()

    fun setTitle(value: CharSequence?) = apply { title = value }
    fun setMessage(value: CharSequence?) = apply { message = value }
    fun setView(view: View) = apply { custom = view }
    fun setCancelable(value: Boolean) = apply { cancelable = value }
    fun setOnCancelListener(listener: DialogInterface.OnCancelListener?) = apply { onCancel = listener }
    fun setOnDismissListener(listener: DialogInterface.OnDismissListener?) = apply { onDismiss = listener }

    fun setItems(labels: Array<out CharSequence>, listener: DialogInterface.OnClickListener?) = apply {
        choices = PanelChoices(labels.copyOf(), null, listener)
    }

    fun setSingleChoiceItems(labels: Array<out CharSequence>, checked: Int, listener: DialogInterface.OnClickListener?) = apply {
        choices = PanelChoices(labels.copyOf(), checked, listener)
    }

    fun setPositiveButton(label: CharSequence, listener: DialogInterface.OnClickListener?) =
        setButton(DialogInterface.BUTTON_POSITIVE, label, listener)

    fun setNegativeButton(label: CharSequence, listener: DialogInterface.OnClickListener?) =
        setButton(DialogInterface.BUTTON_NEGATIVE, label, listener)

    fun setNeutralButton(label: CharSequence, listener: DialogInterface.OnClickListener?) =
        setButton(DialogInterface.BUTTON_NEUTRAL, label, listener)

    private fun setButton(which: Int, label: CharSequence, listener: DialogInterface.OnClickListener?) = apply {
        buttons[which] = PanelAction(label, listener)
    }

    fun create(): AlertDialog = if (tvTheme == null && phoneTheme != null) {
        CameoPhonePanel(context, phoneTheme, choices?.let { CameoPhoneChoices(it.labels, it.checked, it.listener) }, custom,
            buttons.mapValues { CameoPhoneAction(it.value.label, it.value.listener) }).apply {
            setTitle(title)
            setMessage(message)
            setCancelable(cancelable)
            // As on iOS: an alert is answered with one of its buttons, so a touch beside it does nothing. A list of
            // choices with no buttons (an action sheet) still closes that way.
            setCanceledOnTouchOutside(cancelable && buttons.isEmpty())
            setOnCancelListener(onCancel)
            setOnDismissListener(onDismiss)
        }
    } else if (tvTheme == null) {
        AlertDialog.Builder(context).apply {
            setTitle(title)
            setMessage(message)
            custom?.let { setView(it) }
            choices?.let { items ->
                if (items.checked == null) setItems(items.labels, items.listener)
                else setSingleChoiceItems(items.labels, items.checked, items.listener)
            }
            buttons[DialogInterface.BUTTON_NEGATIVE]?.let { setNegativeButton(it.label, it.listener) }
            buttons[DialogInterface.BUTTON_NEUTRAL]?.let { setNeutralButton(it.label, it.listener) }
            buttons[DialogInterface.BUTTON_POSITIVE]?.let { setPositiveButton(it.label, it.listener) }
            setCancelable(cancelable)
            setOnCancelListener(onCancel)
            setOnDismissListener(onDismiss)
        }.create()
    } else {
        CameoTvPanel(context, tvTheme, choices, custom, buttons.toMap()).apply {
            setTitle(title)
            setMessage(message)
            setCancelable(cancelable)
            setCanceledOnTouchOutside(cancelable)
            setOnCancelListener(onCancel)
            setOnDismissListener(onDismiss)
        }
    }

    fun show(): AlertDialog = create().apply { CameoSpatial.pointerFocus(this); show() }
}

private data class PanelChoices(
    val labels: Array<out CharSequence>,
    val checked: Int?,
    val listener: DialogInterface.OnClickListener?,
)

private data class PanelAction(val label: CharSequence, val listener: DialogInterface.OnClickListener?)

private class CameoTvPanel(
    context: Context,
    private val theme: ThemeSpec,
    private val choices: PanelChoices?,
    private val custom: View?,
    private val actions: Map<Int, PanelAction>,
) : AlertDialog(context) {
    private val ui = ConceptUi(this.context, theme)
    // The darker Cameo overlay keeps existing service status and form colors legible over any theme.
    private val palette = ThemeSpec.CAMEO_GLASS.palette
    private val controls = CameoTvControlStyle(ui, palette)
    private val actionViews = mutableMapOf<Int, Button>()
    private var list: ListView? = null
    private var header: TextView? = null
    private var messageView: TextView? = null
    private var messageContainer: View? = null
    private var titleText: CharSequence? = null
    private var messageText: CharSequence? = null
    private var panel: View? = null
    private var firstInput: EditText? = null
    private var stopBlur: (() -> Unit)? = null
    /** A message or a list of choices, drawn as tvOS draws an alert; forms keep the card. */
    private val alert = custom == null
    /**
     * The kit's context menu: an alert that is only a list of choices (no message, and no button but a plain
     * Cancel, which Back replaces). Decided when the panel is built.
     */
    private var menu = false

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
        if (alert) { createAlert(); return }
        val card = object : LinearLayout(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val safeHeight = (resources.displayMetrics.heightPixels - ui.px(68)).coerceAtLeast(ui.px(200))
                val limit = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) safeHeight
                    else minOf(MeasureSpec.getSize(heightMeasureSpec), safeHeight)
                super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST))
            }
        }.apply {
            tag = "cameo:tv-panel"
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            background = CameoTvPane.surface(ui, palette, radius = 25)
            setPaddingRelative(ui.px(25), ui.px(22), ui.px(25), ui.px(20))
        }
        panel = card
        header = ui.text("", 30, palette.text, true).apply {
            tag = "cameo:tv-panel:title"
            typeface = ui.font(650, theme.cameoDesign.serifTitle)
            if (android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
        }
        card.addView(header, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = ui.px(13) })

        val message = ui.text("", 17, palette.muted).apply {
            tag = "cameo:tv-panel:message"
            maxLines = Int.MAX_VALUE
            ellipsize = null
            setLineSpacing(ui.px(3).toFloat(), 1f)
        }
        messageView = message
        val messageScroll = scrollContent(message)
        messageContainer = messageScroll
        val hasOtherContent = choices != null || custom != null
        card.addView(messageScroll, LinearLayout.LayoutParams(-1, -2, if (hasOtherContent) 0f else 1f))
        choices?.let { choice ->
            list = makeList(choice).also {
                card.addView(it, LinearLayout.LayoutParams(-1, -2, 1f))
            }
        }
        custom?.let { form ->
            styleInputs(form)
            val content = if (form is ScrollView) form else scrollContent(form)
            card.addView(content, LinearLayout.LayoutParams(-1, -2, 1f))
        }
        if (actions.isNotEmpty()) card.addView(buttonRow(), LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = ui.px(14)
        })
        setTitle(titleText)
        setMessage(messageText)
        setContentView(card)
        window?.apply {
            setGravity(Gravity.CENTER)
            setBackgroundDrawable(ui.rounded(0x01000000, 25))
            setWindowAnimations(0)
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(.55f)
            if (firstInput != null) {
                clearFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)
                setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                    WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (alert) window?.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
        else window?.setLayout(ui.px(540), WindowManager.LayoutParams.WRAP_CONTENT)
        val secure = (window?.attributes?.flags ?: 0) and WindowManager.LayoutParams.FLAG_SECURE != 0
        if (alert) Unit
        else if (secure) panel?.background = CameoTvPane.surface(ui, palette, radius = 25, translucent = false)
        else if (android.os.Build.VERSION.SDK_INT >= 31) configureBlur()
        val focus = firstInput ?: list?.takeIf { it.count > 0 }
            ?: actionViews[DialogInterface.BUTTON_NEGATIVE] ?: actionViews[DialogInterface.BUTTON_POSITIVE]
            ?: actionViews[DialogInterface.BUTTON_NEUTRAL]
        focus?.requestFocus()
        panel?.let { card ->
            card.animate().cancel()
            if (ValueAnimator.areAnimatorsEnabled()) {
                card.translationY = ui.px(10).toFloat()
                card.alpha = .72f
                card.animate().translationY(0f).alpha(1f).setDuration(170)
                    .setInterpolator(DecelerateInterpolator()).start()
            } else {
                card.translationY = 0f
                card.alpha = 1f
            }
        }
    }

    override fun onStop() {
        stopBlur?.invoke()
        stopBlur = null
        super.onStop()
    }

    @android.annotation.TargetApi(31)
    private fun configureBlur() {
        val owner = window ?: return
        val card = panel ?: return
        val manager = context.getSystemService(WindowManager::class.java) ?: return
        stopBlur?.invoke()
        val listener = Consumer<Boolean> { enabled ->
            owner.setBackgroundBlurRadius(if (enabled) ui.px(18) else 0)
            owner.setDimAmount(if (enabled) .43f else .55f)
            card.background = CameoTvPane.surface(ui, palette, radius = 25, frosted = enabled)
        }
        runCatching { manager.addCrossWindowBlurEnabledListener(listener) }.onSuccess {
            stopBlur = { manager.removeCrossWindowBlurEnabledListener(listener) }
        }
    }

    /**
     * tvOS's alert, to the measure of Apple's tvOS design kit: the page dims and frosts, and a compact card
     * (504 points wide, softly rounded) stands centred on it with the title, the message and the choices stacked
     * as buttons 440 wide and 66 tall. The focused button is lit white and grows a little.
     */
    private fun createAlert() {
        val root = android.widget.FrameLayout(context).apply {
            tag = "cameo:tv-alert"
            clipChildren = false
        }
        // tvOS frosts the page behind an alert; this TV cannot blur live, so a blurred still of the page is used.
        CameoTvFrost.behind(root, CameoTvFrost.activityOf(context)?.window, resting = CameoTvKit.DIM, darken = CameoTvKit.DIM)
        val column = object : LinearLayout(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val safeHeight = (resources.displayMetrics.heightPixels - ui.px(60)).coerceAtLeast(ui.px(200))
                super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(safeHeight, MeasureSpec.AT_MOST))
            }
        }.apply {
            tag = "cameo:tv-panel"
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            clipChildren = false
            clipToPadding = false
            background = alertCard()
            setPadding(ui.px(ALERT_PADDING), ui.px(24), ui.px(ALERT_PADDING), ui.px(ALERT_PADDING))
            elevation = ui.px(14).toFloat()
            outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
        }
        panel = column
        menu = choices != null && messageText.isNullOrBlank() && actions.size <= 1 && actions.values.all { it.listener == null }
        if (menu) {
            // The kit's platter: its material with 30 point corners and a hairline; the rows reach its sides.
            column.background = ui.rounded(CameoTvKit.MATERIAL, MENU_RADIUS, CameoTvKit.MATERIAL_EDGE)
            column.setPadding(0, 0, 0, ui.px(5))
        }
        header = ui.text("", 15, Color.WHITE, true).apply {
            tag = "cameo:tv-panel:title"
            if (menu) {
                // The menu's header: 23 point Medium, upper case, at half strength, 24 points in.
                typeface = ui.font(500)
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, CameoTvTextStyle.size(11.5f * ui.scale))
                setTextColor(CameoTvKit.TEXT_SECONDARY)
                isAllCaps = true
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                maxLines = 2
                setPadding(ui.px(12), ui.px(11), ui.px(12), ui.px(4))
            } else {
                typeface = ui.font(700)
                // The kit's title is 31 points Bold on a 38 point line.
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, CameoTvTextStyle.size(15.5f * ui.scale))
                gravity = Gravity.CENTER
                maxLines = 3
                setPadding(ui.px(8), 0, ui.px(8), 0)
            }
            if (android.os.Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
        }
        column.addView(header, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = if (menu) 0 else ui.px(8) })
        val message = ui.text("", 12, 0x80FFFFFF.toInt()).apply {
            tag = "cameo:tv-panel:message"
            // The kit's description is 25 points on a 32-point line.
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 12.5f * ui.scale)
            gravity = Gravity.CENTER
            maxLines = Int.MAX_VALUE
            ellipsize = null
            androidx.core.widget.TextViewCompat.setLineHeight(this, (16f * ui.scale).toInt())
            // The text keeps 48 points from the card's sides; the buttons 32.
            setPadding(ui.px(8), 0, ui.px(8), 0)
        }
        messageView = message
        val messageScroll = scrollContent(message)
        messageContainer = messageScroll
        column.addView(messageScroll, LinearLayout.LayoutParams(-1, -2, 0f).apply { bottomMargin = ui.px(2) })
        choices?.let { choice ->
            list = makeList(choice).also {
                column.addView(it, LinearLayout.LayoutParams(-1, -2, 1f).apply { topMargin = if (menu) 0 else ui.px(11) })
            }
        }
        // A menu shows no buttons: Back leaves it, as on tvOS. (Its Cancel still exists for callers that ask for it.)
        if (actions.isNotEmpty()) column.addView(stackedButtons().apply { if (menu) visibility = View.GONE }, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = ui.px(if (choices != null) ALERT_GAP else 19)
        })
        root.addView(column, android.widget.FrameLayout.LayoutParams(ui.px(if (menu) MENU_WIDTH else ALERT_WIDTH), -2, Gravity.CENTER))
        setTitle(titleText)
        setMessage(messageText)
        setContentView(root)
        CameoTvTextStyle.enlarge(root)
        window?.apply {
            setGravity(Gravity.CENTER)
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setWindowAnimations(0)
            clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        }
    }

    /** The alert's card: tvOS's dark material with a hairline of light on its edge. */
    private fun alertCard(): Drawable = ui.rounded(CameoTvKit.MATERIAL, ALERT_RADIUS, CameoTvKit.MATERIAL_EDGE)

    /** A button's label keeps to one line and shrinks to fit, as tvOS's alert buttons do. */
    private fun TextView.alertLabel() {
        maxLines = 1
        val full = CameoTvTextStyle.size(14.5f * ui.scale)
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, full)
        setAutoSizeTextTypeUniformWithConfiguration((9.5f * ui.scale).toInt().coerceAtLeast(1), full.toInt().coerceAtLeast(2),
            1, android.util.TypedValue.COMPLEX_UNIT_PX)
    }

    private fun View.alertFocusGrowth() = setOnFocusChangeListener { view, focused ->
        // 440 grows to 460 in the kit.
        val zoom = if (focused) 1.045f else 1f
        view.animate().cancel()
        if (ValueAnimator.areAnimatorsEnabled() && view.isLaidOut) view.animate().scaleX(zoom).scaleY(zoom)
            .translationZ(if (focused) ui.px(5).toFloat() else 0f).setDuration(140).start()
        else { view.scaleX = zoom; view.scaleY = zoom; view.translationZ = if (focused) ui.px(5).toFloat() else 0f }
    }

    private fun stackedButtons(): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        clipChildren = false
        clipToPadding = false
        for (which in listOf(DialogInterface.BUTTON_POSITIVE, DialogInterface.BUTTON_NEUTRAL, DialogInterface.BUTTON_NEGATIVE)) {
            val action = actions[which] ?: continue
            val button = Button(context).apply {
                id = View.generateViewId()
                tag = "cameo:tv-panel:button:$which"
                text = action.label
                isAllCaps = false
                includeFontPadding = false
                // Medium, as every alert button in the kit.
                typeface = ui.font(500)
                minHeight = 0
                minimumHeight = 0
                setPadding(ui.px(10), 0, ui.px(10), 0)
                alertLabel()
                setTextColor(ColorStateList(arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()),
                    intArrayOf(CameoTvKit.INK, Color.WHITE)))
                stateListAnimator = null
                backgroundTintList = null
                // The kit's button: #2C2C2E added to the card at rest, white at 75% under focus.
                background = StateListDrawable().apply {
                    addState(intArrayOf(android.R.attr.state_focused), ui.rounded(CameoTvKit.PLATE_ALERT, ALERT_BUTTON_RADIUS))
                    addState(intArrayOf(), CameoTvKit.Added(CameoTvKit.ALERT_BUTTON, ui.px(ALERT_BUTTON_RADIUS).toFloat()))
                }
                alertFocusGrowth()
                setOnClickListener {
                    action.listener?.onClick(this@CameoTvPanel, which)
                    dismiss()
                }
            }
            actionViews[which] = button
            addView(button, LinearLayout.LayoutParams(-1, ui.px(ALERT_BUTTON)).apply { if (childCount > 0) topMargin = ui.px(ALERT_GAP) })
        }
        val stacked = (0 until childCount).map(::getChildAt)
        stacked.forEachIndexed { index, button ->
            button.nextFocusUpId = stacked.getOrNull(index - 1)?.id ?: list?.id ?: button.id
            button.nextFocusDownId = stacked.getOrNull(index + 1)?.id ?: button.id
            button.nextFocusLeftId = button.id
            button.nextFocusRightId = button.id
        }
    }

    private fun scrollContent(content: View): ScrollView = ScrollView(context).apply {
        clipToPadding = false
        isVerticalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        addView(content, ViewGroup.LayoutParams(-1, -2))
    }

    private fun styleInputs(view: View) {
        if (view is EditText) {
            if (firstInput == null && view.isEnabled && view.isFocusable) firstInput = view
            view.minimumHeight = maxOf(view.minimumHeight, ui.px(44))
            // tvOS's text field: glass at rest, lit white with dark type under focus, with the shared lift.
            view.setTextColor(ColorStateList(arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()),
                intArrayOf(0xFF1C1C1E.toInt(), palette.text)))
            view.setHintTextColor(ColorStateList(arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()),
                intArrayOf(0xFF6E6E73.toInt(), palette.muted)))
            view.background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), ui.rounded(0xFFF5F5F7.toInt(), 12))
                addState(intArrayOf(), ui.rounded(0x24FFFFFF, 12, 0x38FFFFFF))
            }
            val inner = view.onFocusChangeListener
            view.setOnFocusChangeListener { field, focused -> inner?.onFocusChange(field, focused); controls.moveFocus(field, focused) }
            view.setPaddingRelative(ui.px(14), ui.px(8), ui.px(14), ui.px(8))
        }
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) styleInputs(view.getChildAt(index))
        }
    }

    private fun buttonRow(): LinearLayout = LinearLayout(context).apply {
        gravity = Gravity.END or Gravity.CENTER_VERTICAL
        clipChildren = false
        clipToPadding = false
        for (which in listOf(DialogInterface.BUTTON_NEUTRAL, DialogInterface.BUTTON_NEGATIVE, DialogInterface.BUTTON_POSITIVE)) {
            val action = actions[which] ?: continue
            val button = Button(context).apply {
                id = View.generateViewId()
                tag = "cameo:tv-panel:button:$which"
                text = action.label
                isAllCaps = false
                includeFontPadding = false
                typeface = ui.font(600)
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, ui.px(15).toFloat())
                setTextColor(controls.labelColors())
                minimumWidth = ui.px(92)
                setPaddingRelative(ui.px(14), 0, ui.px(14), 0)
                stateListAnimator = null
                backgroundTintList = null
                val primary = which == DialogInterface.BUTTON_POSITIVE
                isSelected = primary
                background = controls.buttonSurface(radius = 14, prominent = primary)
                setOnFocusChangeListener { view, focused -> controls.moveFocus(view, focused) }
                setOnClickListener {
                    action.listener?.onClick(this@CameoTvPanel, which)
                    dismiss()
                }
            }
            actionViews[which] = button
            addView(button, LinearLayout.LayoutParams(-2, ui.px(43)).apply { marginStart = ui.px(8) })
        }
    }

    private fun makeList(choice: PanelChoices): ListView {
        val single = choice.checked != null
        return ListView(context).apply {
            id = View.generateViewId()
            tag = "cameo:tv-panel:choices"
            isFocusable = true
            isFocusableInTouchMode = true
            setItemsCanFocus(false)
            isVerticalScrollBarEnabled = false
            divider = ColorDrawable(Color.TRANSPARENT)
            dividerHeight = if (menu) 0 else ui.px(if (alert) ALERT_GAP else 4)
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
                    listener.onClick(this@CameoTvPanel, position)
                    if (!single) dismiss()
                }
            }
        }
    }

    private fun choiceRow(single: Boolean): TextView {
        val row = if (single) CheckedTextView(context).apply {
            // tvOS marks the chosen option with a checkmark at the end of its row.
            setCheckMarkDrawable(if (alert) PanelCheckMark(ui.px(13)) else PanelChoiceMark(ui.px(16), palette.muted, controls.activeAccent))
        } else TextView(context)
        return row.apply {
            // In the kit an alert's actions are centred; its options are set left with the checkmark on the right.
            gravity = if (alert && !single && !menu) Gravity.CENTER else Gravity.CENTER_VERTICAL
            // A menu's rows are 70 points apart with their 25 point label 25 points in.
            minHeight = ui.px(if (menu) MENU_ROW else if (alert) ALERT_BUTTON else 46)
            if (menu) setPaddingRelative(ui.px(12), ui.px(3), ui.px(12), ui.px(3))
            else if (alert) setPaddingRelative(ui.px(if (single) 11 else 10), ui.px(3), ui.px(if (single) 11 else 10), ui.px(3))
            else setPaddingRelative(ui.px(15), ui.px(7), ui.px(15), ui.px(7))
            typeface = ui.font(500)
            includeFontPadding = false
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,
                CameoTvTextStyle.size(if (alert) (if (single || menu) 12.5f else 14.5f) * ui.scale else ui.px(16).toFloat()))
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            val selected = intArrayOf(android.R.attr.state_selected)
            val pressed = intArrayOf(android.R.attr.state_pressed)
            val resting = intArrayOf()
            setTextColor(ColorStateList(arrayOf(selected, pressed, resting),
                intArrayOf(if (alert) CameoTvKit.INK else 0xFF1C1C1E.toInt(), 0xFF1C1C1E.toInt(), if (alert) Color.WHITE else palette.text)))
            val radius = if (alert) ALERT_BUTTON_RADIUS else 12
            background = StateListDrawable().apply {
                // A menu's focused row is white at 95%; its other rows have no plate.
                addState(selected, ui.rounded(if (menu) CameoTvKit.PLATE_MENU else if (alert) CameoTvKit.PLATE_ALERT else 0xFFF5F5F7.toInt(), radius))
                addState(pressed, ui.rounded(0xFFE2D6C8.toInt(), radius))
                // In an alert the kit adds #2C2C2E (an action) or #0F0F0F (an option) to the card behind.
                addState(resting, if (menu) ColorDrawable(Color.TRANSPARENT)
                    else if (alert) CameoTvKit.Added(if (single) CameoTvKit.ALERT_OPTION else CameoTvKit.ALERT_BUTTON, ui.px(radius).toFloat())
                    else ui.rounded(controls.panel, radius))
            }
        }
    }

    private companion object {
        /** Apple's tvOS kit, in Cameo's 960-wide units (kit points / 2): the card, its padding and its buttons. */
        const val ALERT_WIDTH = 252
        const val ALERT_PADDING = 16
        const val ALERT_RADIUS = 24
        const val ALERT_BUTTON = 33
        const val ALERT_BUTTON_RADIUS = 8
        const val ALERT_GAP = 8
        /** The kit's context menu: 440 points wide with 30 point corners, rows 70 points apart. */
        const val MENU_WIDTH = 220
        const val MENU_RADIUS = 15
        const val MENU_ROW = 35
    }
}

/** tvOS's checkmark at the end of the chosen option; nothing is drawn for the others. */
private class PanelCheckMark(private val size: Int) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val path = android.graphics.Path()

    override fun getIntrinsicWidth() = size
    override fun getIntrinsicHeight() = size
    override fun isStateful() = true
    override fun onStateChange(state: IntArray): Boolean {
        invalidateSelf()
        return true
    }
    override fun draw(canvas: Canvas) {
        if (!state.contains(android.R.attr.state_checked)) return
        val lit = state.contains(android.R.attr.state_selected) || state.contains(android.R.attr.state_pressed)
        paint.color = if (lit) 0xFF1C1C1E.toInt() else Color.WHITE
        paint.strokeWidth = size * .13f
        val b = bounds
        path.rewind()
        path.moveTo(b.left + size * .14f, b.top + size * .54f)
        path.lineTo(b.left + size * .40f, b.top + size * .80f)
        path.lineTo(b.left + size * .88f, b.top + size * .20f)
        canvas.drawPath(path, paint)
    }
    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
    @Deprecated("Drawable opacity") override fun getOpacity() = PixelFormat.TRANSLUCENT
}

private class PanelChoiceMark(private val size: Int, private val muted: Int, private val active: Int) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun getIntrinsicWidth() = size
    override fun getIntrinsicHeight() = size
    override fun isStateful() = true
    override fun onStateChange(state: IntArray): Boolean {
        invalidateSelf()
        return true
    }
    override fun draw(canvas: Canvas) {
        val checked = state.contains(android.R.attr.state_checked)
        val focused = state.contains(android.R.attr.state_selected) || state.contains(android.R.attr.state_pressed)
        paint.color = if (focused) 0xFF1C1C1E.toInt() else if (checked) active else muted
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = size * .10f
        canvas.drawCircle(bounds.exactCenterX(), bounds.exactCenterY(), size * .38f, paint)
        if (checked) {
            paint.style = Paint.Style.FILL
            canvas.drawCircle(bounds.exactCenterX(), bounds.exactCenterY(), size * .20f, paint)
        }
    }
    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
    @Deprecated("Drawable opacity") override fun getOpacity() = PixelFormat.TRANSLUCENT
}
