package dev.pov.tv

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import androidx.core.graphics.ColorUtils

/** A bounded glass tint and rim. Labels and interactive rows stay above this material. */
internal object CameoTvPane {
    fun surface(ui: ConceptUi, palette: ThemePalette, radius: Int, translucent: Boolean = true, frosted: Boolean = false): Drawable {
        val light = Color.luminance(palette.panel) > .42f && Color.luminance(palette.text) < .25f
        val base = if (light) 0xFFF2EEF0.toInt() else 0xFF17191F.toInt()
        val tint = ColorUtils.blendARGB(base, palette.panel, if (light) .28f else .22f)
        return CameoTvGlassMaterial(ui.context, tint, ui.px(radius).toFloat(), ui.px(1).coerceAtLeast(1).toFloat(),
            light, translucent = translucent)
    }

    private class GlassPane(
        private val radius: Float,
        private val line: Float,
        tint: Int,
        light: Boolean,
        private val intensity: Int,
    ) : Drawable() {
        private val face = RectF()
        private val rim = RectF()
        private val inner = RectF()
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = line }
        private val bevel = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = line * .7f }
        private val top = ColorUtils.blendARGB(tint, Color.WHITE, if (light) .70f else .12f)
        private val bottom = ColorUtils.blendARGB(tint, Color.BLACK, if (light) .08f else .19f)
        private val rimLight = if (light) 0xECFFFFFF.toInt() else 0x8CF9EFE6.toInt()
        private val rimMid = if (light) 0x39FFFFFF else 0x238F9DAA
        private val rimDeep = if (light) 0x43302B2E else 0x585F6876

        override fun onBoundsChange(bounds: Rect) {
            if (bounds.isEmpty) {
                face.setEmpty()
                return
            }
            face.set(bounds)
            rim.set(face)
            rim.inset(line / 2, line / 2)
            inner.set(face)
            inner.inset(line * 1.8f, line * 1.8f)
            val x = face.right
            val y = face.bottom
            fill.shader = LinearGradient(face.left, face.top, x, y, intArrayOf(
                ColorUtils.setAlphaComponent(top, intensity),
                ColorUtils.setAlphaComponent(bottom, intensity),
            ), null, Shader.TileMode.CLAMP)
            edge.shader = LinearGradient(face.left, face.top, x, y,
                intArrayOf(rimLight, rimMid, rimDeep), floatArrayOf(0f, .55f, 1f), Shader.TileMode.CLAMP)
            bevel.shader = LinearGradient(face.left, face.top, x, y,
                intArrayOf(0x36FFFFFF, 0x00FFFFFF, 0x19FFFFFF), floatArrayOf(0f, .58f, 1f), Shader.TileMode.CLAMP)
        }

        override fun draw(canvas: Canvas) {
            if (face.isEmpty) return
            canvas.drawRoundRect(face, radius, radius, fill)
            canvas.drawRoundRect(rim, (radius - line / 2).coerceAtLeast(0f), (radius - line / 2).coerceAtLeast(0f), edge)
            if (!inner.isEmpty) {
                val bevelRadius = (radius - line * 1.8f).coerceAtLeast(0f)
                canvas.drawRoundRect(inner, bevelRadius, bevelRadius, bevel)
            }
        }

        override fun getOutline(outline: Outline) {
            if (!bounds.isEmpty) outline.setRoundRect(bounds, radius)
        }

        override fun setAlpha(alpha: Int) {
            fill.alpha = alpha
            edge.alpha = alpha
            bevel.alpha = alpha
            invalidateSelf()
        }

        override fun setColorFilter(filter: ColorFilter?) {
            fill.colorFilter = filter
            edge.colorFilter = filter
            bevel.colorFilter = filter
            invalidateSelf()
        }

        @Deprecated("Drawable opacity") override fun getOpacity() = PixelFormat.TRANSLUCENT
    }
}
