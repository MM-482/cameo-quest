package dev.pov.tv

import android.animation.ValueAnimator
import android.app.Activity
import android.app.Dialog
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

internal class CameoTvAnimeChooser(
    private val activity: Activity,
    theme: ThemeSpec,
    private val loadImage: (ImageView, String) -> Unit,
) {
    data class Entry(val title: String, val detail: String = "", val artwork: String = "")

    private val ui = ConceptUi(activity, theme)
    private val palette = ThemeSpec.CAMEO_GLASS.palette

    fun show(
        title: String,
        entries: List<Entry>,
        selected: Int? = null,
        returnFocus: View? = null,
        onSelect: (Int) -> Unit,
    ) {
        if (entries.isEmpty() || activity.isFinishing || activity.isDestroyed) return
        val dim = View(activity).apply {
            background = ui.gradient(
                intArrayOf(0x24000000, 0x55000000, 0xB0000000.toInt()),
                GradientDrawable.Orientation.LEFT_RIGHT,
            )
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val panel = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ui.px(16), ui.px(21), ui.px(16), ui.px(16))
            background = CameoTvPane.surface(ui, palette, radius = 24)
            elevation = ui.px(14).toFloat()
        }
        val heading = ui.text(title, 27, 0xFFFFF6ED.toInt(), bold = true).apply {
            if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
        }
        var close: () -> Unit = {}
        if (CameoSpatial.active) {
            // The Quest has no Back key: visionOS's close button beside the title, and a press beside the panel.
            val point = activity.resources.displayMetrics.widthPixels / 1280f
            panel.addView(LinearLayout(activity).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(heading, LinearLayout.LayoutParams(0, -2, 1f))
                addView(CameoSpatial.closeButton(activity, point) { close() },
                    LinearLayout.LayoutParams((44f * point).toInt(), (44f * point).toInt()))
            }, LinearLayout.LayoutParams(-1, -2).apply {
                marginStart = ui.px(9)
                marginEnd = ui.px(4)
                bottomMargin = ui.px(15)
            })
        } else panel.addView(heading, LinearLayout.LayoutParams(-1, -2).apply {
            marginStart = ui.px(9)
            marginEnd = ui.px(9)
            bottomMargin = ui.px(15)
        })

        val scroll = CameoTvScrollView(activity).apply {
            isFocusable = false
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        }
        val list = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
        }
        scroll.addView(list, FrameLayout.LayoutParams(-1, -2))
        val showArtwork = entries.any { it.artwork.isNotBlank() }
        val rowHeight = ui.px(if (showArtwork) 70 else 60)
        val gap = ui.px(5)
        val room = activity.resources.displayMetrics.heightPixels - ui.px(145)
        val visible = ((room + gap) / (rowHeight + gap)).coerceIn(1, 5).coerceAtMost(entries.size)
        panel.addView(scroll, LinearLayout.LayoutParams(-1, visible * rowHeight + (visible - 1) * gap))
        val navigator = TvFocusController(list, scroll)
        val root = FrameLayout(activity).apply {
            addView(dim, FrameLayout.LayoutParams(-1, -1))
            addView(panel, FrameLayout.LayoutParams(ui.px(401), -2, Gravity.RIGHT or Gravity.CENTER_VERTICAL).apply {
                rightMargin = ui.px(46)
                topMargin = ui.px(35)
                bottomMargin = ui.px(35)
            })
        }
        val dialog = ChooserDialog(activity, panel, dim, ui.px(24), navigator).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            setTitle(title)
            setContentView(root)
            setCancelable(true)
            setCanceledOnTouchOutside(false)
            window?.apply {
                setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                setWindowAnimations(0)
                @Suppress("DEPRECATION")
                decorView.systemUiVisibility = activity.window.decorView.systemUiVisibility
            }
        }
        close = { dialog.close(null) }
        // A press beside the panel leaves the chooser, as a tap outside a visionOS sheet does.
        dim.isClickable = true
        dim.setOnClickListener { dialog.close(null) }
        val rows = entries.mapIndexed { index, entry ->
            row(entry, showArtwork, selected == index) { dialog.close(index) }.also { row ->
                list.addView(row, LinearLayout.LayoutParams(-1, rowHeight).apply {
                    if (index < entries.lastIndex) bottomMargin = gap
                })
            }
        }
        rows.forEachIndexed { index, row ->
            row.nextFocusLeftId = row.id
            row.nextFocusRightId = row.id
            row.nextFocusUpId = rows[(index - 1).coerceAtLeast(0)].id
            row.nextFocusDownId = rows[(index + 1).coerceAtMost(rows.lastIndex)].id
        }
        val firstFocus = rows.getOrNull(selected ?: -1) ?: rows.first()
        dialog.setOnDismissListener {
            if (activity.isFinishing || activity.isDestroyed) return@setOnDismissListener
            returnFocus?.takeIf { it.isAttachedToWindow && it.isShown }?.requestFocus()
            dialog.selection?.let(onSelect)
        }
        firstFocus.requestFocus()
        dialog.show()
        dialog.window?.setLayout(-1, -1)
        if (!firstFocus.hasFocus()) firstFocus.requestFocus()
        dialog.reveal()
    }

    private fun row(entry: Entry, showArtwork: Boolean, current: Boolean, onClick: () -> Unit): View {
        val item = object : LinearLayout(activity) {
            override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(info)
                info.className = "android.widget.Button"
            }
        }.apply {
            id = View.generateViewId()
            gravity = Gravity.CENTER_VERTICAL
            val h = ui.px(10)
            val v = ui.px(6)
            setPadding(h, v, h, v)
            isFocusableInTouchMode = true
            defaultFocusHighlightEnabled = false
            isSelected = current
            contentDescription = listOf(entry.title, entry.detail).filter(String::isNotBlank).joinToString(", ")
            if (current && Build.VERSION.SDK_INT >= 30) stateDescription = "Current"
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused, android.R.attr.state_pressed),
                    ui.rounded(0xFFDCCFBF.toInt(), 13, 0xFFFFFBF5.toInt()))
                addState(intArrayOf(android.R.attr.state_focused), ui.gradient(
                    intArrayOf(0xFFFFF8EE.toInt(), 0xFFEFE3D4.toInt()), GradientDrawable.Orientation.TL_BR,
                    13, 0xFFFFFBF5.toInt(),
                ))
                addState(intArrayOf(android.R.attr.state_selected), ui.rounded(0x19FFF0DF, 13, 0x39FFF0DF))
                addState(intArrayOf(), ui.rounded(0x0BFDF4E8, 13))
            }
            setOnClickListener { onClick() }
        }
        if (showArtwork) {
            val art = ImageView(activity).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = ui.rounded(0x4921252B, 7)
                clipToOutline = true
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            if (entry.artwork.isNotBlank()) loadImage(art, entry.artwork)
            item.addView(art, LinearLayout.LayoutParams(ui.px(52), ui.px(43)).apply {
                marginEnd = ui.px(11)
            })
        }
        val labels = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            isDuplicateParentStateEnabled = true
        }
        labels.addView(label(entry.title, 16, 0xFFFFF9F1.toInt(), 0xFF211A15.toInt(), true, 2))
        if (entry.detail.isNotBlank()) {
            labels.addView(label(entry.detail, 12, 0xFFD5CFC8.toInt(), 0xFF584A40.toInt()).apply {
                setPadding(0, ui.px(3), 0, 0)
            })
        }
        item.addView(labels, LinearLayout.LayoutParams(0, -2, 1f))
        if (current) {
            item.addView(label("Current", 12, 0xFFEAD2B5.toInt(), 0xFF62462C.toInt(), true),
                LinearLayout.LayoutParams(-2, -2).apply { marginStart = ui.px(10) })
        }
        return item
    }

    private fun label(value: String, size: Int, idle: Int, focused: Int, bold: Boolean = false, lines: Int = 1): TextView =
        ui.text(value, size, idle, bold).apply {
            isDuplicateParentStateEnabled = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            maxLines = lines
            setTextColor(ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()),
                intArrayOf(focused, idle),
            ))
        }

    private class ChooserDialog(
        activity: Activity,
        private val panel: View,
        private val dim: View,
        private val travel: Int,
        private val navigator: TvFocusController,
    ) : Dialog(activity, android.R.style.Theme_Material_NoActionBar_Fullscreen) {
        private val revealEasing = PathInterpolator(.16f, 1f, .3f, 1f)
        private val hideEasing = PathInterpolator(.4f, 0f, .72f, .7f)
        private var leaving = false
        var selection: Int? = null
            private set

        fun reveal() {
            if (!ValueAnimator.areAnimatorsEnabled()) return
            dim.alpha = 0f
            panel.alpha = 0f
            panel.translationX = travel.toFloat()
            dim.animate().alpha(1f).setDuration(210L).setInterpolator(revealEasing).start()
            panel.animate().alpha(1f).translationX(0f)
                .setDuration(210L).setInterpolator(revealEasing).start()
        }

        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            if (event.action == KeyEvent.ACTION_DOWN && navigator.hasVisibleLeafFocus()) {
                val direction = when (event.keyCode) {
                    KeyEvent.KEYCODE_DPAD_UP -> View.FOCUS_UP
                    KeyEvent.KEYCODE_DPAD_DOWN -> View.FOCUS_DOWN
                    else -> null
                }
                if (direction != null) return navigator.move(direction)
            }
            return super.dispatchKeyEvent(event)
        }

        override fun cancel() = close(null)

        // On the Quest what the pointer rests on takes focus, so a row lights under it and one pinch picks it.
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

        fun close(index: Int?) {
            if (leaving || !isShowing) return
            leaving = true
            selection = index
            if (!ValueAnimator.areAnimatorsEnabled() || !panel.isAttachedToWindow) {
                dismiss()
                return
            }
            dim.animate().cancel()
            panel.animate().cancel()
            dim.animate().alpha(0f).setDuration(155L).setInterpolator(hideEasing).start()
            panel.animate().alpha(0f).translationX(travel.toFloat())
                .setDuration(155L).setInterpolator(hideEasing).withEndAction { dismiss() }.start()
        }

        override fun dismiss() {
            dim.animate().cancel()
            panel.animate().cancel()
            super.dismiss()
        }
    }
}
