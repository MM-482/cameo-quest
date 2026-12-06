package dev.pov.tv

import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.view.KeyEvent
import android.widget.ScrollView

internal data class TvFocusSnapshot(val key: String?, val scrollY: Int)

/** Scroll containers never own the invisible focus used to navigate TV controls. */
internal class TvFocusController(
    private val body: ViewGroup,
    private val scroll: ScrollView,
    private val obstruction: () -> Rect? = { null },
) {
    private var lastKey: String? = null
    private val motion = scroll as? CameoTvScrollView
    private var changingFocus = false
    private val remotePace = CameoTvRemotePace()

    init {
        scroll.isFocusable = false; scroll.isFocusableInTouchMode = false
        scroll.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        body.isFocusable = false; body.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
    }

    fun capture(): TvFocusSnapshot {
        val focused = body.findFocus()
        return TvFocusSnapshot(focused?.let(::key) ?: lastKey, scroll.scrollY)
    }

    /** Call once for TV arrow events before normal Activity routing; true consumes a too-early repeat. */
    fun paceRemoteKey(event: KeyEvent): Boolean {
        if (event.keyCode != KeyEvent.KEYCODE_DPAD_UP && event.keyCode != KeyEvent.KEYCODE_DPAD_DOWN &&
            event.keyCode != KeyEvent.KEYCODE_DPAD_LEFT && event.keyCode != KeyEvent.KEYCODE_DPAD_RIGHT) return false
        if (event.action == KeyEvent.ACTION_UP) {
            if (remotePace.release(event.keyCode)) motion?.settleRemoteScroll()
            return false
        }
        if (event.action != KeyEvent.ACTION_DOWN) return false
        val focused = body.findFocus()
        if (focused == null || !isContentFocus(focused) || (focused.tag as? String)?.startsWith("tv:search:key:") == true) {
            remotePace.reset()
            motion?.setRemoteRepeating(false)
            return false
        }
        val consume = remotePace.down(event.keyCode, event.repeatCount, event.downTime, event.eventTime)
        motion?.setRemoteRepeating(remotePace.repeating)
        return consume
    }

    fun move(direction: Int): Boolean {
        if (!hasVisibleLeafFocus()) return first()
        return moveTo(next(direction))
    }

    fun moveTo(target: View?): Boolean {
        target?.let { select(it, animate = true) }
        // Keep the last visible leaf selected at an edge rather than scrolling empty space.
        return true
    }

    fun next(direction: Int): View? = body.findFocus()?.let { focused ->
        val linked = when (direction) {
            View.FOCUS_LEFT -> focused.nextFocusLeftId
            View.FOCUS_RIGHT -> focused.nextFocusRightId
            View.FOCUS_UP -> focused.nextFocusUpId
            View.FOCUS_DOWN -> focused.nextFocusDownId
            else -> View.NO_ID
        }
        // Explicit remote links take priority over geometry; a self-link is an intentional edge.
        (if (linked == focused.id && linked != View.NO_ID) focused else
            linked.takeIf { it != View.NO_ID }?.let { body.findViewById<View>(it) })
            ?.takeIf(::isContentFocus)
            ?: TvChoiceList.findNext(body, focused, direction)?.takeIf(::isContentFocus)
    }

    fun first(): Boolean {
        val target = lastKey?.let(::find) ?: findLeaf(body) { true } ?: return false
        return select(target)
    }

    fun restore(snapshot: TvFocusSnapshot?): Boolean {
        remotePace.reset()
        motion?.setRemoteRepeating(false)
        val target = snapshot?.key?.let(::find) ?: if (snapshot?.key == null) findLeaf(body) { true } else null
        if (target == null) return false
        motion?.stopFocusScroll()
        if (!requestFocus(target, suppressNativeReveal = false)) return false
        lastKey = key(target)
        if (snapshot != null) scroll.scrollTo(0, snapshot.scrollY)
        reveal(target)
        return true
    }

    fun hasVisibleLeafFocus(): Boolean = body.findFocus()?.let(::isContentFocus) == true

    fun revealCurrent() {
        if (!changingFocus) body.findFocus()?.let { reveal(it) }
    }

    fun reset() {
        lastKey = null
        remotePace.reset()
        motion?.setRemoteRepeating(false)
        motion?.stopFocusScroll()
    }

    private fun eligible(view: View) = view !== body && view.isFocusable && view.isEnabled && view.isShown

    private fun isContentFocus(view: View): Boolean {
        if (!eligible(view)) return false
        var parent = view.parent
        while (parent is View) {
            if (parent === body) return true
            if (parent is ViewGroup && parent.descendantFocusability == ViewGroup.FOCUS_BLOCK_DESCENDANTS) return false
            parent = parent.parent
        }
        return false
    }

    private fun find(value: String): View? {
        findLeaf(body) { key(it) == value }?.let { return it }
        fun materialize(view: View): View? {
            if (view is CameoTvCatalogGrid && view.isShown) view.materializeKey(value)?.takeIf(::isContentFocus)?.let { return it }
            if (view is ViewGroup && view.descendantFocusability != ViewGroup.FOCUS_BLOCK_DESCENDANTS) {
                for (index in 0 until view.childCount) materialize(view.getChildAt(index))?.let { return it }
            }
            return null
        }
        return materialize(body)
    }
    private fun key(view: View): String? = (view.tag as? String) ?: view.contentDescription?.toString()
    private fun select(view: View, animate: Boolean = false): Boolean {
        val smooth = animate && motion != null && view.isLaidOut
        val result = requestFocus(view, suppressNativeReveal = smooth)
        if (result) {
            lastKey = key(view)
            reveal(view, animate = smooth)
        }
        return result
    }

    private fun requestFocus(view: View, suppressNativeReveal: Boolean): Boolean {
        val originalHint = view.revealOnFocusHint
        changingFocus = true
        if (suppressNativeReveal) view.revealOnFocusHint = false
        return try {
            view.requestFocus()
        } finally {
            view.revealOnFocusHint = originalHint
            changingFocus = false
        }
    }

    private fun reveal(view: View, animate: Boolean = false) {
        // On the Quest focus follows the pointer, and pages scroll only by pinch-drag: revealing what has focus there
        // ran the page away under the pointer (CameoSpatial.steadyFocus).
        if (CameoSpatial.active) return
        val inset = CameoTvSafeArea.revealInset(view, scroll)
        if (animate && motion != null) {
            motion.revealWithMotion(view, inset, obstruction())
            return
        }
        motion?.stopFocusScroll()
        view.requestRectangleOnScreen(Rect(0, -inset, view.width, view.height + inset), true)
        val blocked = obstruction() ?: return
        val visible = Rect()
        if (view.getGlobalVisibleRect(visible) && Rect.intersects(visible, blocked)) {
            scroll.scrollBy(0, (visible.bottom - blocked.top + 12).coerceAtLeast(0))
        }
    }
    private fun findLeaf(view: View, matches: (View) -> Boolean): View? {
        if (eligible(view) && matches(view)) return view
        if (view is ViewGroup && view.descendantFocusability != ViewGroup.FOCUS_BLOCK_DESCENDANTS) {
            for (index in 0 until view.childCount) {
                findLeaf(view.getChildAt(index), matches)?.let { return it }
            }
        }
        return null
    }
}
