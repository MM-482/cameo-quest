package dev.pov.tv

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.view.View
import kotlin.math.roundToInt

/**
 * tvOS shows the shape of what is coming instead of a "Loading" line: a row heading and a shelf of posters drawn
 * as quiet glass, with a soft light sweeping across them until the real page replaces them.
 */
internal class CameoTvShimmer(context: Context) : View(context) {
    private val scale = resources.displayMetrics.widthPixels / 960f
    private fun px(value: Int) = value * scale
    private val base = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x17FFFFFF }
    private val light = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sweep = Matrix()
    private val shape = RectF()
    private val motion = CameoTvGlassPreferences.motionEnabled(context)
    private val started = SystemClock.uptimeMillis()

    init {
        tag = "cameo-tv:shimmer"
        contentDescription = "Loading"
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        isFocusable = false
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec).takeIf { it > 0 } ?: px(864).roundToInt()
        val poster = (width - px(16) * (COLUMNS - 1)) / COLUMNS
        setMeasuredDimension(width, (px(34) + poster * 1.5f + px(8)).roundToInt())
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val band = w * .45f
        light.shader = LinearGradient(0f, 0f, band, 0f, intArrayOf(0x00FFFFFF, 0x24FFFFFF, 0x00FFFFFF), null, Shader.TileMode.CLAMP)
    }

    override fun onDraw(canvas: Canvas) {
        val width = width.toFloat()
        val poster = (width - px(16) * (COLUMNS - 1)) / COLUMNS
        draw(canvas, base, poster)
        if (!motion) return
        val travel = width * 1.9f
        val progress = ((SystemClock.uptimeMillis() - started) % PERIOD_MS) / PERIOD_MS.toFloat()
        sweep.setTranslate(-width * .45f + travel * progress, 0f)
        light.shader?.setLocalMatrix(sweep)
        draw(canvas, light, poster)
        if (isAttachedToWindow && isShown) postInvalidateOnAnimation()
    }

    private fun draw(canvas: Canvas, paint: Paint, poster: Float) {
        shape.set(0f, px(2), px(190), px(20))
        canvas.drawRoundRect(shape, px(6), px(6), paint)
        for (column in 0 until COLUMNS) {
            val left = column * (poster + px(16))
            shape.set(left, px(34), left + poster, px(34) + poster * 1.5f)
            canvas.drawRoundRect(shape, px(12), px(12), paint)
        }
    }

    private companion object {
        const val COLUMNS = 5
        const val PERIOD_MS = 1500L
    }
}
