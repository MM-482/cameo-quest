package dev.pov.tv

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.Window
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.roundToInt

internal data class PlayerSheetChoice(
    val label: String,
    val checked: Boolean = false,
    val selectable: Boolean = true,
    val presentation: PlayerSheetRowText? = null,
    val focusKey: Any = label,
    val action: () -> Unit,
)

internal data class PlayerSheetRowText(val title: String, val detail: String = "", val status: String? = null)

/** A TV-focusable bottom sheet for audio, subtitles, boost, and player messages. */
internal object PlayerOptionSheet {
    const val DONE_TAG = "pov_sheet_done"
    object DoneKey

    fun create(
        context: Context,
        title: String,
        detail: String,
        choices: List<PlayerSheetChoice>,
        accent: Int,
        glassDesign: CameoDesign? = null,
        preferredKey: Any? = null,
        continuing: Boolean = false,
        scrollPosition: Int = 0,
        cardAnchor: Rect? = null,
        compactTvPopover: Boolean = false,
    ): Dialog {
        val television = CameoDevice.isTelevision(context)
        val initialChoice = initialChoice(choices, preferredKey)
        val design = glassDesign ?: CameoDesign.AFTER_HOURS.takeIf { compactTvPopover && television }
        if (design != null && (television || design.isGlass || choices.any { it.presentation != null })) {
            return themedSheet(context, title, detail, choices, design, accent, television,
                initialChoice, continuing, scrollPosition, cardAnchor = cardAnchor, compactTvPopover = compactTvPopover)
        }
        val dialog = Dialog(context)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()
        val textInk = Color.WHITE
        val detailInk = 0xFFB4C5D7.toInt()
        val content = LinearLayout(context).apply {
            tag = "pov_player_sheet"; orientation = LinearLayout.VERTICAL
            val inset = dp(32)
            setPadding(inset, dp(22), inset, dp(24))
            background = GradientDrawable().apply {
                setColor(0xFF0C1724.toInt())
                cornerRadii = floatArrayOf(dp(20).toFloat(), dp(20).toFloat(), dp(20).toFloat(), dp(20).toFloat(), 0f, 0f, 0f, 0f)
                setStroke(dp(1), 0xFF2D4156.toInt())
            }
        }
        val heading = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        heading.addView(TextView(context).apply {
            text = title; textSize = 23f; setTextColor(textInk); typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        val close = Button(context).apply {
            tag = DONE_TAG
            text = "Done"; textSize = 13f; isAllCaps = false; minWidth = dp(90)
            setTextColor(accent)
            background = ColorDrawable(Color.TRANSPARENT)
            setOnFocusChangeListener { _, focused -> background = GradientDrawable().apply {
                    setColor(if (focused) 0xFF20354B.toInt() else Color.TRANSPARENT); cornerRadius = dp(8).toFloat()
                }
            }
            setOnClickListener { dialog.dismiss() }
        }
        heading.addView(close, LinearLayout.LayoutParams(dp(96), dp(44)))
        content.addView(heading)
        if (detail.isNotBlank()) content.addView(TextView(context).apply {
            text = detail; textSize = 13f; setTextColor(detailInk)
            setPadding(0, dp(3), dp(12), dp(14))
        }, LinearLayout.LayoutParams(-1, -2))
        val rows = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val buttons = choices.mapIndexed { index, choice ->
            Button(context).apply {
                tag = "pov_sheet_choice_$index"
                text = if (choice.checked) "✓   ${choice.label}" else "     ${choice.label}"
                contentDescription = choice.label + if (choice.checked) ", selected" else ""
                textSize = 14f; isAllCaps = false; gravity = Gravity.CENTER_VERTICAL or Gravity.START
                maxLines = 2; minHeight = dp(47); setPadding(dp(14), dp(7), dp(14), dp(7))
                isFocusable = true; isFocusableInTouchMode = television
                fun style(focused: Boolean) {
                    setTextColor(if (focused) 0xFF03111C.toInt()
                        else if (choice.selectable) textInk else 0xFF96A5B6.toInt())
                    val checkedColor = 0xFF1B3349.toInt()
                    val rowColor = 0xFF111F2E.toInt()
                    val borderColor = 0xFF24364B.toInt()
                    background = GradientDrawable().apply {
                        setColor(if (focused) accent else if (choice.checked) checkedColor else rowColor)
                        cornerRadius = dp(8).toFloat()
                        setStroke(dp(1), if (focused) textInk else if (choice.checked) accent else borderColor)
                    }
                }
                style(false)
                setOnFocusChangeListener { _, focused -> style(focused) }
                // Unavailable formats remain focusable/readable, but cannot request playback.
                setOnClickListener { if (choice.selectable) { dialog.dismiss(); choice.action() } }
            }.also { rows.addView(it, LinearLayout.LayoutParams(-1, dp(49)).apply { bottomMargin = dp(6) }) }
        }
        val scroll = ScrollView(context).apply { tag = "pov_player_sheet_scroll"; isFillViewport = false; addView(rows) }
        val maxHeight = (context.resources.displayMetrics.heightPixels * 0.44).toInt()
        content.addView(scroll, LinearLayout.LayoutParams(-1, minOf(dp(55) * choices.size, maxHeight).coerceAtLeast(dp(50))))
        dialog.setContentView(content)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            if (continuing) setWindowAnimations(0)
            attributes = attributes.apply {
                dimAmount = 0.35f
                gravity = Gravity.BOTTOM
            }
        }
        dialog.setOnShowListener {
            (context as? Activity)?.window?.decorView?.systemUiVisibility?.let { flags ->
                dialog.window?.decorView?.systemUiVisibility = flags
            }
            dialog.window?.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT)
            dialog.window?.setGravity(Gravity.BOTTOM)
            focusInitialChoice(dialog, scroll, buttons.getOrNull(initialChoice) ?: close, false, continuing, scrollPosition)
        }
        return dialog
    }

    fun presentFullscreen(
        dialog: FullscreenPlayerOptionDialog,
        title: String,
        detail: String,
        choices: List<PlayerSheetChoice>,
        accent: Int,
        design: CameoDesign,
        preferredKey: Any? = null,
        continuing: Boolean = false,
        scrollPosition: Int = 0,
        anchor: Rect? = null,
        compactTvPopover: Boolean = false,
    ) {
        val activity = dialog.activity
        themedSheet(activity, title, detail, choices, design, accent, CameoDevice.isTelevision(activity),
            initialChoice(choices, preferredKey), continuing, scrollPosition, dialog, anchor, compactTvPopover = compactTvPopover)
    }

    @Suppress("DEPRECATION")
    private fun themedSheet(
        context: Context,
        title: String,
        detail: String,
        choices: List<PlayerSheetChoice>,
        design: CameoDesign,
        accent: Int,
        television: Boolean,
        initialChoice: Int,
        continuing: Boolean,
        scrollPosition: Int,
        fullscreen: FullscreenPlayerOptionDialog? = null,
        anchor: Rect? = null,
        cardAnchor: Rect? = null,
        compactTvPopover: Boolean = false,
    ): Dialog {
        val popover = compactTvPopover && television
        val dialog = fullscreen ?: Dialog(context).apply { requestWindowFeature(Window.FEATURE_NO_TITLE) }
        val palette = design.palette
        val glass = CameoGlassChrome(context, design)
        val textInk = when {
            television -> CameoTvLiquidGlass.INK
            Color.luminance(palette.text) < .55f -> 0xFFF4F6FA.toInt()
            else -> palette.text
        }
        val mutedInk = when {
            television -> CameoTvLiquidGlass.MUTED_INK
            Color.luminance(palette.muted) < .38f -> 0xFFBAC8D7.toInt()
            else -> palette.muted
        }
        val panelAccent = if (television) CameoTvLiquidGlass.INK else palette.accent
        val highlight = when {
            Color.luminance(panelAccent) >= .31f -> panelAccent
            else -> Color.rgb((Color.red(panelAccent) + 255) / 2,
                (Color.green(panelAccent) + 255) / 2, (Color.blue(panelAccent) + 255) / 2)
        }
        val checkInk = if (Color.luminance(highlight) >= .179f) Color.BLACK else Color.WHITE
        val owner = (context as? Activity)?.window?.decorView
        val density = context.resources.displayMetrics.density
        fun dp(value: Int) = (value * density).roundToInt()
        fun tint(color: Int, opacity: Int) = Color.argb(opacity, Color.red(color), Color.green(color), Color.blue(color))
        val panelRadius = if (popover) 16 else if (television) 22 else if (design == CameoDesign.VELVET_HOUSE) 18 else 26
        val rowRadius = if (popover) 10 else if (television) 13 else if (design == CameoDesign.VELVET_HOUSE) 8 else 12
        val glassMode = CameoTvLiquidGlass.mode(context)
        // A focused row in a floating menu is wider than the panel it sits in.
        val overflow = if (popover) dp(6) else 0
        val rowInset = overflow + dp(if (popover) 14 else 16)
        val tvInk = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_focused, android.R.attr.state_window_focused), intArrayOf()),
            intArrayOf(CameoTvLiquidGlass.LIT_INK, textInk))
        val tvFace = if (television) CameoTvPlayerChrome.typeface(context, 500) else null
        fun shape(color: Int, radius: Int) = GradientDrawable().apply {
            cornerRadius = dp(radius).toFloat()
            setColor(color)
        }
        // On television the focused row is a lit surface with dark type. A chosen row carries only its mark.
        fun controlBackground(fill: Int, radius: Int): Drawable = if (television) {
            CameoTvLiquidGlass(density, glassMode, CameoTvLiquidGlass.Kind.ROW, radius.toFloat())
        } else RippleDrawable(
            ColorStateList.valueOf(tint(highlight, 35)),
            StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused),
                    shape(tint(highlight, 32), radius).apply { setStroke(dp(2), highlight) })
                addState(intArrayOf(), shape(fill, radius))
            },
            shape(Color.WHITE, radius),
        )

        var heightLimit = Int.MAX_VALUE
        val content = object : LinearLayout(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val available = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) {
                    heightLimit
                } else {
                    minOf(heightLimit, MeasureSpec.getSize(heightMeasureSpec))
                }
                super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(available, MeasureSpec.AT_MOST))
            }
        }.apply {
            tag = "pov_player_sheet"
            orientation = LinearLayout.VERTICAL
            // Use the shared tinted finish over live video and keep the labels sharp.
            background = when {
                television -> CameoTvLiquidGlass(density, glassMode, CameoTvLiquidGlass.Kind.PANEL, panelRadius.toFloat())
                    .let { if (overflow > 0) InsetDrawable(it, overflow, 0, overflow, 0) else it }
                fullscreen != null -> glass.playbackSurface(panelRadius)
                else -> glass.frostedSurface(panelRadius)
            }
            val side = if (popover) 0 else dp(if (television) 10 else 16)
            setPaddingRelative(side, dp(if (popover) 10 else if (television) 16 else 12), side,
                dp(if (popover) 8 else if (television) 12 else 14))
            if (Build.VERSION.SDK_INT >= 28) accessibilityPaneTitle = title
        }
        val headingText = TextView(context).apply {
            // A floating menu names itself in small capitals, as a quiet label above its rows.
            text = if (popover) title.uppercase(java.util.Locale.ROOT) else title
            textSize = if (popover) 11f else if (television) 22f else 20f
            setTextColor(if (popover) 0x99FFFFFF.toInt() else textInk)
            if (popover) letterSpacing = .07f
            typeface = if (television) CameoTvPlayerChrome.typeface(context, if (popover) 600 else 700)
                else Typeface.create("sans-serif-medium", Typeface.NORMAL)
            maxLines = if (popover) 1 else 3
            ellipsize = TextUtils.TruncateAt.END
            if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
        }
        val heading = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPaddingRelative(if (television) rowInset else dp(8), 0, if (television) dp(6) + overflow else 0,
                dp(if (popover) 4 else if (television) 8 else 6))
            addView(headingText, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(8) })
        }
        val close = Button(context).apply {
            tag = DONE_TAG
            text = if (popover) "Close" else "Done"
            contentDescription = if (popover) "Close $title menu" else "Done"
            textSize = if (television) 13f else 14f
            isAllCaps = false
            minWidth = dp(64)
            minimumWidth = dp(64)
            minHeight = dp(if (television) 0 else 48)
            if (television) minimumHeight = 0
            isFocusableInTouchMode = television
            if (television) {
                defaultFocusHighlightEnabled = false
                backgroundTintList = null
                stateListAnimator = null
                includeFontPadding = false
                typeface = CameoTvPlayerChrome.typeface(context, 600)
                setTextColor(CameoTvPlayerChrome.contentInk())
                background = CameoTvLiquidGlass(density, glassMode)
                setPaddingRelative(dp(15), 0, dp(15), 0)
                // Back closes a floating menu. Its button appears only when there is no row to hold focus.
                if (popover && choices.isNotEmpty()) visibility = View.GONE
            } else {
                setTextColor(ColorStateList.valueOf(highlight))
                background = controlBackground(Color.TRANSPARENT, 16)
                setPaddingRelative(dp(12), dp(7), dp(12), dp(7))
            }
            setOnClickListener { if (fullscreen != null) fullscreen.close() else dialog.dismiss() }
        }
        heading.addView(close, LinearLayout.LayoutParams(-2, if (television) dp(32) else -2))
        content.addView(heading, LinearLayout.LayoutParams(-1, -2))

        val rows = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        if (detail.isNotBlank()) rows.addView(TextView(context).apply {
            text = detail
            textSize = if (popover) 12f else if (television) 15f else 13f
            setTextColor(mutedInk)
            if (television) { typeface = tvFace; setLineSpacing(0f, 1.12f) }
            if (popover) { maxLines = 3; ellipsize = TextUtils.TruncateAt.END }
            if (television) setPaddingRelative(rowInset, 0, rowInset, dp(if (popover) 8 else 10))
            else setPaddingRelative(dp(8), 0, dp(8), dp(8))
        }, LinearLayout.LayoutParams(-1, -2))
        val hasSelection = choices.any { it.checked }
        val buttons = choices.mapIndexed { index, choice ->
            Button(context).apply {
                tag = "pov_sheet_choice_$index"
                val presentation = choice.presentation
                text = presentation?.let { formatTrackRow(it, mutedInk, highlight) } ?: choice.label
                if (presentation != null) contentDescription = choice.label
                isSelected = choice.checked
                isAllCaps = false
                textSize = if (popover) 15f else if (television) 16f else 15f
                gravity = Gravity.CENTER_VERTICAL or Gravity.START
                setSingleLine(false)
                setHorizontallyScrolling(false)
                minHeight = dp(if (popover) 36 else if (television) 44 else 48)
                isFocusable = true
                isFocusableInTouchMode = television
                if (television) {
                    minimumHeight = 0
                    typeface = tvFace
                    includeFontPadding = false
                    defaultFocusHighlightEnabled = false
                    backgroundTintList = null
                    stateListAnimator = null
                    setTextColor(if (choice.selectable) tvInk else ColorStateList(
                        arrayOf(intArrayOf(android.R.attr.state_focused, android.R.attr.state_window_focused), intArrayOf()),
                        intArrayOf(CameoTvLiquidGlass.LIT_MUTED_INK, 0x8CFFFFFF.toInt())))
                } else setTextColor(if (choice.selectable) textInk else mutedInk)
                background = controlBackground(if (choice.checked) tint(highlight, 38) else Color.TRANSPARENT, rowRadius)
                if (television) setPaddingRelative(rowInset, dp(if (popover) 7 else 9), rowInset, dp(if (popover) 7 else 9))
                else setPaddingRelative(dp(12), dp(10), dp(12), dp(10))
                if (television && presentation != null) setOnFocusChangeListener { _, focused ->
                    text = formatTrackRow(presentation, if (focused) CameoTvLiquidGlass.LIT_MUTED_INK else mutedInk,
                        if (focused) CameoTvLiquidGlass.LIT_MUTED_INK else highlight)
                }
                if (hasSelection) {
                    val mark = if (choice.checked && television) PopoverCheckMark(textInk, CameoTvLiquidGlass.LIT_INK)
                        else if (choice.checked) SheetCheckMark(highlight, checkInk)
                        else ColorDrawable(Color.TRANSPARENT)
                    mark.setBounds(0, 0, dp(if (television) 15 else 18), dp(if (television) 15 else 18))
                    setCompoundDrawablesRelative(null, null, mark, null)
                    compoundDrawablePadding = dp(10)
                }
                if (!choice.selectable) accessibilityDelegate = object : View.AccessibilityDelegate() {
                    override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                        super.onInitializeAccessibilityNodeInfo(host, info)
                        info.isEnabled = false
                    }
                }
                setOnClickListener {
                    if (choice.selectable) {
                        if (fullscreen != null) fullscreen.select(choice.action) else {
                            dialog.dismiss()
                            choice.action()
                        }
                    }
                }
                isClickable = choice.selectable
            }.also {
                if (!television && index > 0 && !choice.checked && !choices[index - 1].checked) {
                    rows.addView(View(context).apply {
                        setBackgroundColor(tint(textInk, 20))
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    }, LinearLayout.LayoutParams(-1, dp(1).coerceAtLeast(1)).apply {
                        marginStart = dp(12)
                        marginEnd = dp(12)
                    })
                }
                rows.addView(it, LinearLayout.LayoutParams(-1, -2))
            }
        }
        val scroll = ScrollView(context).apply {
            tag = "pov_player_sheet_scroll"
            isFocusable = false
            if (television) { isVerticalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER }
            descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
            addView(rows)
        }
        content.addView(scroll, LinearLayout.LayoutParams(-1, -2))
        if (television) CameoTvTextStyle.enlarge(content)
        if (fullscreen != null) fullscreen.present(content, continuing, compactTvPopover = popover) else dialog.setContentView(content)
        dialog.setCanceledOnTouchOutside(true)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            // Keep the fullscreen video visible behind the local TV panel, including
            // devices that compose their decoder surface in a separate hardware layer.
            val dimBehind = !popover && (!television || fullscreen == null)
            if (dimBehind) addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            else clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setWindowAnimations(0)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN or
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            attributes = attributes.apply {
                dimAmount = if (dimBehind) 0.34f else 0f
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                if (Build.VERSION.SDK_INT >= 30) {
                    setFitInsetsTypes(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                    setFitInsetsIgnoringVisibility(true)
                }
            }
        }

        var compact = false
        fun sizeToOwner() {
            val metrics = MobileCameoInsets.windowMetrics(context)
            val resources = context.resources
            val width = metrics?.let { it.frame.width() - it.bars.left - it.bars.right }
                ?: dp(resources.configuration.screenWidthDp).takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
            val height = metrics?.let { it.frame.height() - it.bars.top - it.bars.bottom }
                ?: dp(resources.configuration.screenHeightDp).takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
            val shortWindow = height < dp(440)
            if (shortWindow != compact) {
                compact = shortWindow
                headingText.maxLines = if (popover) 1 else if (compact) 2 else 3
                headingText.textSize = if (popover) 11f else if (television) 22f else if (compact) 18f else 20f
                if (!television) heading.setPaddingRelative(dp(8), 0, 0, dp(if (compact) 3 else 6))
                val side = if (popover) 0 else dp(if (television) 10 else if (compact) 14 else 16)
                content.setPaddingRelative(side, dp(if (popover) 10 else if (compact) 8 else if (television) 16 else 12), side,
                    dp(if (popover) 8 else if (compact) 10 else if (television) 12 else 14))
            }
            val preferredHeight = when {
                popover -> minOf(dp(430), (height * .72f).roundToInt())
                compact -> (height * 0.84f).roundToInt()
                television -> maxOf(dp(240), (height * 0.61f).roundToInt())
                else -> maxOf(dp(260), (height * 0.72f).roundToInt())
            }
            val safeGap = dp(if (popover || compact) 8 else 12)
            val screenTop = (metrics?.frame?.top ?: 0) + (metrics?.bars?.top ?: 0)
            val popoverAnchor = if (popover) anchor ?: cardAnchor else anchor
            val anchorTop = popoverAnchor?.top?.minus(screenTop)?.coerceIn(0, height)
            val anchorBottom = popoverAnchor?.bottom?.minus(screenTop)?.coerceIn(0, height)
            val aboveRoom = anchorTop?.minus(safeGap + dp(12))?.coerceAtLeast(0) ?: 0
            val belowRoom = anchorBottom?.let { height - it - safeGap - dp(12) }?.coerceAtLeast(0) ?: 0
            val below = popover && popoverAnchor != null && aboveRoom < dp(132) && belowRoom > aboveRoom
            val aligned = if (popover) popoverAnchor != null && !below else anchorTop != null && anchorTop >= dp(175)
            val availableHeight = when {
                popover && aligned -> aboveRoom
                below -> belowRoom
                aligned -> requireNotNull(anchorTop) - safeGap
                else -> height - dp(if (compact) 18 else 24)
            }
            val menuHeight = if (cardAnchor != null && !popover) minOf(preferredHeight, dp(260)) else preferredHeight
            val nextHeight = minOf(availableHeight - (fullscreen?.travel ?: 0), menuHeight).coerceAtLeast(1)
            if (heightLimit != nextHeight) {
                heightLimit = nextHeight
                content.requestLayout()
            }
            dialog.window?.apply {
                val preferredWidth = when {
                    popover -> 276
                    cardAnchor != null -> 300
                    aligned -> if (television) 410 else 368
                    television -> 568
                    else -> 560
                }
                val nextWidth = minOf(dp(preferredWidth), width - safeGap * 2).coerceAtLeast(1)
                // On older Android a copied immersive flag can hide the navigation inset
                // from the floating window. Keep the owner's stable bottom clearance.
                val hiddenNavigation = (owner?.systemUiVisibility ?: 0) and View.SYSTEM_UI_FLAG_HIDE_NAVIGATION != 0
                val fallbackBar = if (Build.VERSION.SDK_INT < 30 && hiddenNavigation) {
                    owner?.rootWindowInsets?.let(MobileCameoInsets::bars)?.bottom ?: 0
                } else 0
                val bottomInset = if (television && fullscreen != null) 48 else if (compact) 8 else 10
                val bottom = if (aligned) height - requireNotNull(anchorTop) + safeGap else dp(bottomInset) + fallbackBar
                val screenLeft = (metrics?.frame?.left ?: 0) + (metrics?.bars?.left ?: 0)
                val lastX = (width - nextWidth - safeGap).coerceAtLeast(safeGap)
                val positionX = when {
                    popover -> ((popoverAnchor?.right?.minus(screenLeft) ?: (width - dp(24))) - nextWidth + overflow)
                        .coerceIn(safeGap, lastX)
                    cardAnchor != null -> {
                        val right = cardAnchor.right - screenLeft + safeGap
                        val left = cardAnchor.left - screenLeft - nextWidth - safeGap
                        (if (right <= lastX) right else left).coerceIn(safeGap, lastX)
                    }
                    aligned -> (requireNotNull(anchor).centerX() - screenLeft - nextWidth / 2).coerceIn(safeGap, lastX)
                    else -> 0
                }
                val positionY = when {
                    below -> requireNotNull(anchorBottom) + safeGap
                    popover && aligned -> height - requireNotNull(anchorTop) + safeGap - (fullscreen?.travel ?: 0)
                    popover -> dp(48) - (fullscreen?.travel ?: 0)
                    cardAnchor == null -> bottom - (fullscreen?.travel ?: 0)
                    else -> (cardAnchor.top - screenTop).coerceIn(safeGap, (height - nextHeight - safeGap).coerceAtLeast(safeGap))
                }
                val gravity = when {
                    below || cardAnchor != null && !popover -> Gravity.TOP or Gravity.LEFT
                    popover || aligned -> Gravity.BOTTOM or Gravity.LEFT
                    else -> Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                }
                if (attributes.gravity != gravity || attributes.y != positionY || attributes.x != positionX) {
                    attributes = attributes.apply { this.gravity = gravity; x = positionX; y = positionY }
                }
                if (attributes.width != nextWidth || attributes.height != WindowManager.LayoutParams.WRAP_CONTENT) {
                    setLayout(nextWidth, WindowManager.LayoutParams.WRAP_CONTENT)
                }
            }
        }
        val ownerLayout = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> sizeToOwner() }
        content.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) { owner?.addOnLayoutChangeListener(ownerLayout) }
            override fun onViewDetachedFromWindow(view: View) { owner?.removeOnLayoutChangeListener(ownerLayout) }
        })
        sizeToOwner()
        val onShown = {
            val immersiveFlags = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_IMMERSIVE or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            owner?.let { dialog.window?.decorView?.systemUiVisibility = it.systemUiVisibility and immersiveFlags }
            sizeToOwner()
            if (fullscreen == null && !continuing) {
                if (popover) CameoMotion.revealPane(content) else CameoMotion.navigate(content, direction = 1)
            }
            val revealOnTouch = choices.getOrNull(initialChoice)?.checked == true
            focusInitialChoice(dialog, scroll, buttons.getOrNull(initialChoice) ?: close, revealOnTouch, continuing, scrollPosition)
        }
        if (dialog.isShowing) onShown() else dialog.setOnShowListener { onShown() }
        return dialog
    }

    private fun formatTrackRow(row: PlayerSheetRowText, muted: Int, highlight: Int): CharSequence {
        val text = SpannableStringBuilder(row.title)
        if (row.detail.isNotBlank() || row.status != null) {
            text.setSpan(StyleSpan(Typeface.BOLD), 0, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        row.status?.let { status ->
            text.append("  ")
            val start = text.length
            text.append(status)
            text.setSpan(ForegroundColorSpan(highlight), start, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            text.setSpan(RelativeSizeSpan(.83f), start, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        if (row.detail.isNotBlank()) {
            text.append("\n")
            val start = text.length
            text.append(row.detail)
            text.setSpan(ForegroundColorSpan(muted), start, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            text.setSpan(RelativeSizeSpan(.86f), start, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return text
    }

    private fun initialChoice(choices: List<PlayerSheetChoice>, preferredKey: Any?): Int {
        if (preferredKey === DoneKey) return -1
        return choices.indexOfFirst { it.focusKey == preferredKey }.takeIf { it >= 0 }
            ?: choices.indexOfFirst { it.checked && it.selectable }.takeIf { it >= 0 }
            ?: choices.indexOfFirst { it.selectable }.takeIf { it >= 0 }
            ?: choices.indices.firstOrNull() ?: -1
    }

    private fun focusInitialChoice(
        dialog: Dialog, scroll: ScrollView, target: View, revealOnTouch: Boolean, continuing: Boolean, scrollPosition: Int,
    ) {
        target.post {
            if (!dialog.isShowing || !target.isAttachedToWindow) return@post
            val focusWithKeys = !target.isInTouchMode || target.isFocusableInTouchMode
            if (focusWithKeys) target.requestFocus()
            if (continuing || (!focusWithKeys && revealOnTouch)) {
                fun restoreScroll() {
                    if (!dialog.isShowing || !target.isAttachedToWindow) return
                    if (continuing) scroll.scrollTo(0, scrollPosition.coerceAtLeast(0))
                    target.requestRectangleOnScreen(Rect(0, 0, target.width, target.height), true)
                }
                if (scroll.isLaidOut && !scroll.isLayoutRequested) restoreScroll() else {
                    val observer = scroll.viewTreeObserver
                    if (!observer.isAlive) return@post
                    observer.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
                        override fun onPreDraw(): Boolean {
                            observer.removeOnPreDrawListener(this)
                            restoreScroll()
                            return true
                        }
                    })
                    scroll.invalidate()
                }
            }
        }
    }

    private class PopoverCheckMark(private val resting: Int, private val focused: Int) : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = resting; style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
        }
        private val path = Path()
        override fun isStateful() = true
        override fun onStateChange(state: IntArray): Boolean {
            val color = if (android.R.attr.state_focused in state) focused else resting
            if (paint.color == color) return false
            paint.color = color; invalidateSelf(); return true
        }
        override fun onBoundsChange(bounds: Rect) {
            val size = bounds.width().toFloat()
            paint.strokeWidth = size * .13f
            path.rewind()
            path.moveTo(bounds.left + size * .18f, bounds.top + size * .52f)
            path.lineTo(bounds.left + size * .41f, bounds.top + size * .73f)
            path.lineTo(bounds.left + size * .83f, bounds.top + size * .28f)
        }
        override fun draw(canvas: Canvas) { canvas.drawPath(path, paint) }
        override fun setAlpha(alpha: Int) { paint.alpha = alpha; invalidateSelf() }
        override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter; invalidateSelf() }
        @Suppress("DEPRECATION") override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    private class SheetCheckMark(accent: Int, ink: Int) : Drawable() {
        private val disc = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent }
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ink
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val path = Path()

        override fun onBoundsChange(bounds: android.graphics.Rect) {
            val size = bounds.width().toFloat()
            paint.strokeWidth = size * .11f
            path.rewind()
            path.moveTo(bounds.left + size * .19f, bounds.top + size * .51f)
            path.lineTo(bounds.left + size * .41f, bounds.top + size * .70f)
            path.lineTo(bounds.left + size * .82f, bounds.top + size * .29f)
        }

        override fun draw(canvas: Canvas) {
            canvas.drawCircle(bounds.exactCenterX(), bounds.exactCenterY(), bounds.width() * .48f, disc)
            canvas.drawPath(path, paint)
        }
        override fun setAlpha(alpha: Int) { disc.alpha = alpha; paint.alpha = alpha }
        override fun setColorFilter(colorFilter: ColorFilter?) { disc.colorFilter = colorFilter; paint.colorFilter = colorFilter }
        @Suppress("DEPRECATION") override fun getOpacity() = PixelFormat.TRANSLUCENT
    }
}

