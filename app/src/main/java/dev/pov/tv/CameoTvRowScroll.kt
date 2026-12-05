package dev.pov.tv

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Rect
import android.view.FocusFinder
import android.view.View
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import android.widget.HorizontalScrollView

/**
 * A TV row that glides. Android's row restarts a 250 ms scroll on every move, so a held remote (a move every
 * 65-105 ms) lurches. Here each move continues from where the row is: while the remote is held the row moves
 * at an even pace that hands over from one move to the next, and a single press eases to a stop.
 */
internal open class CameoTvRowScroll(context: Context) : HorizontalScrollView(context) {
    private val rect = Rect()
    private var glide: ValueAnimator? = null
    private var destination = 0
    private val settle = PathInterpolator(.2f, .8f, .25f, 1f)
    private val even = LinearInterpolator()

    init {
        isHorizontalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
    }

    private fun holding(): Boolean =
        generateSequence(parent as? View) { it.parent as? View }.filterIsInstance<CameoTvScrollView>().firstOrNull()?.isRemoteRepeating == true

    /** The remote's arrow: focus moves to the neighbour and the row follows it with its own motion. */
    override fun arrowScroll(direction: Int): Boolean {
        val current = findFocus() ?: return super.arrowScroll(direction)
        val next = FocusFinder.getInstance().findNextFocus(this, current, direction)
        if (next == null || next === current || !ValueAnimator.areAnimatorsEnabled()) return super.arrowScroll(direction)
        return next.requestFocus(direction)
    }

    override fun requestChildFocus(child: View?, focused: View?) {
        val reveal = focused != null && focused.revealOnFocusHint && isLaidOut && !isLayoutRequested &&
            ValueAnimator.areAnimatorsEnabled() && isAttachedToWindow
        if (!reveal) { super.requestChildFocus(child, focused); return }
        val target = requireNotNull(focused)
        // HorizontalScrollView scrolls to the child itself unless the hint is off; this row does it instead.
        target.revealOnFocusHint = false
        try { super.requestChildFocus(child, target) } finally { target.revealOnFocusHint = true }
        target.getDrawingRect(rect)
        offsetDescendantRectToMyCoords(target, rect)
        glideTo(rect)
    }

    private fun glideTo(area: Rect) {
        val content = getChildAt(0) ?: return
        val running = glide?.isRunning == true
        val base = if (running) destination else scrollX
        val viewport = width - paddingLeft - paddingRight
        var position = base
        // The row's own padding is room at its ends, not part of a card: counting it moves the row by whole
        // cards, so the page's margins stay true and no edge of the card before shows at the row's side.
        val lead = content.paddingLeft
        val trail = content.paddingRight
        if (area.right + trail > base + paddingLeft + viewport) position = area.right + trail - viewport - paddingLeft
        if (area.left - lead < position + paddingLeft) position = area.left - lead - paddingLeft
        val maxScroll = (content.width - viewport).coerceAtLeast(0)
        position = position.coerceIn(0, maxScroll)
        if (position == base && !running) return
        if (position == destination && running) return
        glide?.cancel()
        destination = position
        val held = holding()
        glide = ValueAnimator.ofInt(scrollX, position).apply {
            duration = if (held) 120L else (180L + kotlin.math.abs(position - scrollX) * 90L / width.coerceAtLeast(1)).coerceAtMost(300L)
            interpolator = if (held) even else settle
            addUpdateListener { scrollTo(it.animatedValue as Int, scrollY) }
            start()
        }
    }

    override fun onDetachedFromWindow() {
        glide?.cancel()
        glide = null
        super.onDetachedFromWindow()
    }
}
