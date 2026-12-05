package dev.pov.tv

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Handles adjacent-tab swipes while each tab remains an independent accessible click target. On the iOS 27 layout
 * it is the kit's top tab bar, and its selection is the glass plate of [CameoLensLayout].
 */
internal class HomeCategoryStrip(context: Context, private val onStep: (Int) -> Unit) : CameoLensLayout(context) {
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val swipeDistance = maxOf(slop * 2, (40 * resources.displayMetrics.density).roundToInt())
    private var startX = 0f
    private var startY = 0f
    private var swipeAllowed = false
    private var dragging = false

    /**
     * Makes the strip the kit's top tab bar ("Tab Bar - iPad"): the selection is a [plate] under the chosen tab,
     * labels are [rest] and the chosen one [chosenInk] in the heavier face. Each label takes the chosen colour and
     * face as far as the plate stands on it.
     */
    fun glassTabs(plate: Int, rest: Int, chosenInk: Int, restFace: Typeface, chosenFace: Typeface) {
        ink = { index, near ->
            (getChildAt(index) as? TextView)?.let { label ->
                label.setTextColor(blend(rest, chosenInk, near))
                val face = if (near >= .5f) chosenFace else restFace
                if (label.typeface !== face) label.typeface = face
            }
        }
        glassPlate(plate)
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean = when (event.actionMasked) {
        MotionEvent.ACTION_DOWN -> {
            startX = event.x
            startY = event.y
            swipeAllowed = true
            dragging = false
            false
        }
        MotionEvent.ACTION_MOVE -> {
            trackDrag(event)
            dragging || !swipeAllowed
        }
        MotionEvent.ACTION_POINTER_DOWN -> {
            swipeAllowed = false
            dragging
        }
        else -> false
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> trackDrag(event)
            MotionEvent.ACTION_POINTER_DOWN -> swipeAllowed = false
            MotionEvent.ACTION_UP -> {
                val distance = event.x - startX
                if (dragging && swipeAllowed && abs(distance) >= swipeDistance && abs(distance) > abs(event.y - startY)) {
                    val towardEnd = if (layoutDirection == View.LAYOUT_DIRECTION_RTL) distance > 0 else distance < 0
                    onStep(if (towardEnd) 1 else -1)
                }
                reset()
            }
            MotionEvent.ACTION_CANCEL -> reset()
        }
        return true
    }

    private fun trackDrag(event: MotionEvent) {
        if (!swipeAllowed || dragging) return
        val horizontal = abs(event.x - startX)
        val vertical = abs(event.y - startY)
        if (horizontal > slop && horizontal > vertical) dragging = true
        else if (vertical > slop) swipeAllowed = false
    }

    private fun reset() {
        swipeAllowed = false
        dragging = false
    }
}
