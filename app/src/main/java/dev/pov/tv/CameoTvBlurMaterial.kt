package dev.pov.tv

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.view.View
import java.lang.ref.WeakReference

/**
 * The kit's material, as tvOS draws it: what lies behind, blurred (the kit's 136 point background blur), under its
 * tint ([tint], #1E1E1E at 50% for bars, buttons and page dots), with corners of [corner] pixels and, when [edge] is
 * set, the kit's hairline of light. Over Home's full-screen picture the blur is that picture's ([CameoTvHomeFeather]);
 * over Cameo's plain gray pages there is nothing to blur, and only the tint is drawn.
 */
internal class CameoTvBlurMaterial(
    tint: Int,
    private val corner: Float,
    edge: Int = 0,
    private val edgeWidth: Float = 0f,
) : Drawable() {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = tint }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = edge
        strokeWidth = edgeWidth
    }
    private val drawEdge = edge != 0 && edgeWidth > 0f
    private val area = RectF()
    private var picture: WeakReference<CameoTvHomeFeather>? = null
    private var watched: WeakReference<View>? = null

    override fun draw(canvas: Canvas) {
        area.set(bounds)
        val radius = minOf(corner, area.height() / 2f, area.width() / 2f)
        (callback as? View)?.let { host ->
            watch(host)
            behind(host)?.paintBehind(canvas, host, area, radius)
        }
        canvas.drawRoundRect(area, radius, radius, fill)
        if (drawEdge) {
            val inset = edgeWidth / 2f
            area.inset(inset, inset)
            canvas.drawRoundRect(area, radius - inset, radius - inset, line)
        }
    }

    /** Home's picture, when it is on the same screen as [host]. */
    private fun behind(host: View): CameoTvHomeFeather? {
        picture?.get()?.takeIf { it.isAttachedToWindow && it.rootView === host.rootView }?.let { return it }
        val found = host.rootView.findViewWithTag<View>(CameoTvHomeFeather.TAG) as? CameoTvHomeFeather
        picture = found?.let(::WeakReference)
        return found
    }

    /** Repaints when the picture changes, and when the page moves the picture under a fixed bar. */
    private fun watch(host: View) {
        if (watched?.get() === host) return
        watched = WeakReference(host)
        CameoTvHomeFeather.hosts[host] = true
        host.viewTreeObserver.addOnScrollChangedListener { host.invalidate() }
    }

    override fun getOutline(outline: Outline) {
        outline.setRoundRect(bounds, minOf(corner, bounds.height() / 2f, bounds.width() / 2f))
    }

    override fun setAlpha(alpha: Int) {
        fill.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        fill.colorFilter = colorFilter
    }

    @Deprecated("Drawable opacity") override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
