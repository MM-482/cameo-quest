package dev.pov.tv

import android.view.View
import android.view.ViewGroup
import android.graphics.Rect
import android.widget.HorizontalScrollView
import java.lang.ref.WeakReference

/** The video surface never owns remote focus. The mini card is a reachable action at content edges. */
internal class MiniPlayerFocusRouter(
    private val content: ViewGroup,
    private val mini: ViewGroup,
    private val options: View? = null,
) {
    private var previous: WeakReference<View>? = null

    init {
        mini.isFocusable = true
        mini.isFocusableInTouchMode = CameoDevice.isTelevision(mini.context)
        mini.descendantFocusability = if (options == null) ViewGroup.FOCUS_BLOCK_DESCENDANTS
            else ViewGroup.FOCUS_BEFORE_DESCENDANTS
    }

    fun route(direction: Int, focused: View?): Boolean {
        if (!mini.isShown || !mini.isEnabled || focused == null) return false
        val rtl = mini.layoutDirection == View.LAYOUT_DIRECTION_RTL
        val towardOptions = if (rtl) View.FOCUS_LEFT else View.FOCUS_RIGHT
        val towardContent = if (rtl) View.FOCUS_RIGHT else View.FOCUS_LEFT
        if (focused === options) {
            return when (direction) {
                towardContent -> mini.requestFocus()
                View.FOCUS_UP -> restoreContentFocus()
                towardOptions, View.FOCUS_DOWN -> true
                else -> false
            }
        }
        if (focused === mini) {
            return when (direction) {
                towardContent, View.FOCUS_UP -> restoreContentFocus()
                towardOptions -> {
                    options?.takeIf { it.isShown && it.isEnabled }?.requestFocus()
                    true
                }
                View.FOCUS_DOWN -> true
                else -> false
            }
        }
        if (!inside(focused, content) || (direction != towardOptions && direction != View.FOCUS_DOWN)) return false
        if (direction == towardOptions) {
            val row = horizontalScroller(focused)
            if (row != null) {
                // Global focus search can see offscreen cards belonging to another horizontal row.
                // The current row owns focus along the shelf, including items it must scroll to.
                if (hasMoreItems(row, focused, towardOptions)) return false
                previous = WeakReference(focused)
                return mini.requestFocus()
            }
        }
        val next = TvChoiceList.findNext(content, focused, direction)
        if (next != null && next !== focused && next !== content && inside(next, content) && next.isShown && next.isFocusable) return false
        previous = WeakReference(focused)
        return mini.requestFocus()
    }

    fun restoreContentFocus(): Boolean {
        val target = previous?.get()?.takeIf { it.isShown && it.isEnabled && it.isFocusable && inside(it, content) }
            ?: content.getFocusables(View.FOCUS_FORWARD).firstOrNull { it !== content && it.isShown && it.isEnabled }
        return target?.requestFocus() == true
    }

    private fun horizontalScroller(view: View): HorizontalScrollView? {
        var parent = view.parent as? View
        while (parent != null && parent !== content) {
            if (parent is HorizontalScrollView) return parent
            parent = parent.parent as? View
        }
        return null
    }

    private fun hasMoreItems(row: HorizontalScrollView, focused: View, direction: Int): Boolean {
        val origin = Rect(0, 0, focused.width, focused.height)
        row.offsetDescendantRectToMyCoords(focused, origin)
        return row.getFocusables(View.FOCUS_FORWARD).any { candidate ->
            if (candidate === row || candidate === focused || !candidate.isShown || !candidate.isEnabled ||
                !candidate.isFocusable || candidate.width <= 0) return@any false
            val bounds = Rect(0, 0, candidate.width, candidate.height)
            row.offsetDescendantRectToMyCoords(candidate, bounds)
            if (direction == View.FOCUS_LEFT) bounds.centerX() < origin.centerX()
            else bounds.centerX() > origin.centerX()
        }
    }

    private fun inside(view: View, parent: ViewGroup): Boolean {
        var item: View? = view
        while (item != null) {
            if (item === parent) return true
            item = item.parent as? View
        }
        return false
    }
}
