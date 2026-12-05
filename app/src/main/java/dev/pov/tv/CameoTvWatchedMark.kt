package dev.pov.tv

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.View

/** tvOS's watched mark: a small white disc with a dark check, in the corner of a finished episode or film. */
internal class CameoTvWatchedMark(context: Context) : View(context) {
    private val disc = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xF2FFFFFF.toInt() }
    private val tick = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF1C1C1E.toInt()
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val path = Path()

    init {
        tag = "cameo-tv:watched"
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        elevation = 3f * resources.displayMetrics.density
        outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(view: View, outline: android.graphics.Outline) = outline.setOval(0, 0, view.width, view.height)
        }
    }

    override fun onDraw(canvas: Canvas) {
        val size = minOf(width, height).toFloat()
        canvas.drawCircle(width / 2f, height / 2f, size / 2f, disc)
        tick.strokeWidth = size * .11f
        path.reset()
        path.moveTo(width / 2f - size * .22f, height / 2f + size * .01f)
        path.lineTo(width / 2f - size * .06f, height / 2f + size * .17f)
        path.lineTo(width / 2f + size * .23f, height / 2f - size * .15f)
        canvas.drawPath(path, tick)
    }
}
