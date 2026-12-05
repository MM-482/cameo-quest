package dev.pov.tv

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View

/**
 * tvOS's page indicator, to the measure of Apple's tvOS design kit: round dots 10 points across and 22 apart in a
 * dark capsule 26 points tall. The current page's dot is white and the rest are dim; the light passes from one
 * dot to the next as the page turns.
 */
internal class CameoTvPageDots(context: Context, private val count: Int) : View(context) {
    private val scale = resources.displayMetrics.widthPixels / 960f
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var selected = 0
    private var shown = 0f

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        isFocusable = false
    }

    fun select(index: Int) {
        if (index == selected) return
        val from = selected.toFloat()
        selected = index.coerceIn(0, count - 1)
        if (CameoTvGlassPreferences.motionEnabled(context) && isAttachedToWindow) {
            android.animation.ValueAnimator.ofFloat(from, selected.toFloat()).apply {
                duration = 260L
                addUpdateListener { shown = it.animatedValue as Float; invalidate() }
            }.start()
        } else { shown = selected.toFloat(); invalidate() }
    }

    override fun onDraw(canvas: Canvas) {
        val dot = DOT * scale
        val step = STEP * scale
        // The dots sit centred in the view (which carries the capsule behind them).
        val total = (count - 1) * step + dot
        val start = (width - total) / 2f + dot / 2f
        val middle = height / 2f
        for (page in 0 until count) {
            val nearness = (1f - kotlin.math.abs(shown - page)).coerceIn(0f, 1f)
            paint.color = android.graphics.Color.argb((77 + 178 * nearness).toInt(), 255, 255, 255)
            canvas.drawCircle(start + page * step, middle, dot / 2f, paint)
        }
    }

    companion object {
        /** Kit points / 2: the dot, the distance between dots, the capsule's height and its padding at each end. */
        const val DOT = 5
        const val STEP = 11
        const val HEIGHT = 13
        const val END = 9
        /** The capsule's width for [count] pages. */
        fun width(count: Int) = (count - 1) * STEP + DOT + END * 2
    }
}
