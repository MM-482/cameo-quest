package dev.pov.tv

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.view.View
import androidx.core.graphics.ColorUtils

/** Bounded Android 12 optics: texture magnification only in three narrow rounded edge bands. */
internal class CameoTvGlassMaterial(
    private val context: Context,
    private val base: Int,
    private val radius: Float,
    private val line: Float,
    private val light: Boolean,
    private val translucent: Boolean = true,
    private val edgeOnly: Boolean = false,
    private val target: View? = null,
) : Drawable() {
    private val preferences = CameoTvGlassPreferences(context)
    private val face = RectF()
    private val contour = RectF()
    private val inner = RectF()
    private val shape = Path()
    private val rings = Array(3) { Path() }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val texture = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = line }
    private val shade = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x20000000 }
    private val matrix = Matrix()
    private val bent = Matrix()
    private val rimMatrix = Matrix()
    private val origin = IntArray(2)
    private val sampleArea = RectF()
    private var shader: BitmapShader? = null
    private var sampled: Bitmap? = null
    private var scene: CameoTvGlassScene? = null
    private var lastGeneration = -1
    private var tint = base
    private var lightColor = if (light) Color.WHITE else 0xFFEEE7DE.toInt()
    private var opacity = 255
    private var corner = radius
    private var gradient: LinearGradient? = null

    fun setFrame(frame: RectF) {
        if (face == frame) return
        face.set(frame)
        geometry()
    }

    override fun onBoundsChange(bounds: Rect) { face.set(bounds); geometry() }

    private fun geometry() {
        shape.rewind()
        if (face.isEmpty) return
        corner = minOf(radius, face.width() / 2f, face.height() / 2f)
        shape.addRoundRect(face, corner, corner, Path.Direction.CW)
        val band = minOf(line * 1.65f, minOf(face.width(), face.height()) / 12f)
        for (index in rings.indices) {
            val outside = band * index
            val inside = band * (index + 1)
            contour.set(face); contour.inset(outside, outside)
            inner.set(face); inner.inset(inside, inside)
            rings[index].rewind(); rings[index].fillType = Path.FillType.EVEN_ODD
            rings[index].addRoundRect(contour, (corner - outside).coerceAtLeast(0f), (corner - outside).coerceAtLeast(0f), Path.Direction.CW)
            if (!inner.isEmpty) rings[index].addRoundRect(inner, (corner - inside).coerceAtLeast(0f), (corner - inside).coerceAtLeast(0f), Path.Direction.CW)
        }
    }

    private fun targetView(): View? {
        target?.let { return it }
        var current: Drawable.Callback? = callback
        repeat(6) {
            if (current is View) return current as View
            current = (current as? Drawable)?.callback
        }
        return null
    }

    override fun draw(canvas: Canvas) {
        if (face.isEmpty) return
        val contrast = CameoTvGlassPreferences.highContrast(context)
        val mode = preferences.mode
        val view = targetView()
        val currentScene = if (!contrast && translucent && view != null) CameoTvGlassScene.find(view) else null
        if (currentScene !== scene) {
            scene = currentScene; sampled = null; shader = null; lastGeneration = -1
            currentScene?.observe(this)
        }
        if (currentScene != null && currentScene.generation != lastGeneration) {
            lastGeneration = currentScene.generation
            val neutral = if (light) Color.WHITE else 0xFFEEE7DE.toInt()
            tint = if (currentScene.sample == null) base else ColorUtils.blendARGB(base, currentScene.tint, if (mode == CameoTvGlassMode.CLEAR) .10f else .055f)
            lightColor = if (currentScene.sample == null) neutral else ColorUtils.blendARGB(neutral, currentScene.tint, .16f)
            gradient = null
        } else if (currentScene == null && tint != base) { tint = base; lightColor = if (light) Color.WHITE else 0xFFEEE7DE.toInt(); gradient = null }
        val bitmap = currentScene?.sample
        if (sampled !== bitmap) {
            sampled = bitmap
            shader = bitmap?.let { BitmapShader(it, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) }
        }
        if (!edgeOnly) {
            contour.set(face); contour.offset(0f, line * 1.25f)
            shade.alpha = opacity * 28 / 255
            canvas.drawRoundRect(contour, corner, corner, shade)
        }
        if (currentScene != null && bitmap != null && shader != null && view != null && !contrast) {
            currentScene.originInRoot(view, origin)
            val art = currentScene.artworkBounds
            sampleArea.set(art); sampleArea.offset(-origin[0].toFloat(), -origin[1].toFloat())
            sampleArea.inset(line * 3f, line * 3f)
            // CLAMP may not stretch an image edge across regions where there is no artwork.
            val backed = !sampleArea.isEmpty && sampleArea.contains(face)
            matrix.setScale(art.width() / bitmap.width, art.height() / bitmap.height)
            matrix.postTranslate(art.left - origin[0], art.top - origin[1])
            texture.shader = shader
            texture.alpha = opacity * (if (edgeOnly) 140 else if (mode == CameoTvGlassMode.CLEAR) 220 else 170) / 255
            // First preserve the centre. Only the thin ring takes the optical displacement.
            if (backed && !edgeOnly) { shader?.setLocalMatrix(matrix); canvas.drawPath(shape, texture) }
            if (backed) for (index in rings.indices) {
                val bend = line * (2.4f - index * .65f)
                val magnification = 1f + 2f * bend / maxOf(face.width(), face.height()).coerceAtLeast(1f)
                bent.set(matrix)
                bent.postScale(magnification, magnification, face.centerX(), face.centerY())
                shader?.setLocalMatrix(bent)
                canvas.drawPath(rings[index], texture)
            }
        }
        if (!edgeOnly) {
            val alpha = when {
                contrast || !translucent -> 255
                mode == CameoTvGlassMode.CLEAR -> if (light) 198 else 205
                else -> if (light) 227 else 232
            }
            fill.color = ColorUtils.setAlphaComponent(tint, alpha * opacity / 255)
            canvas.drawPath(shape, fill)
        }
        if (gradient == null) gradient = LinearGradient(0f, 0f, 1f, 1f,
            intArrayOf(ColorUtils.setAlphaComponent(lightColor, if (contrast) 255 else 210),
                ColorUtils.setAlphaComponent(lightColor, 30), if (light) 0x8C867663.toInt() else 0x84506366.toInt()),
            floatArrayOf(0f, .48f, 1f), Shader.TileMode.CLAMP)
        rimMatrix.setScale(face.width(), face.height()); rimMatrix.postTranslate(face.left, face.top)
        gradient?.setLocalMatrix(rimMatrix)
        rim.shader = gradient; rim.alpha = opacity
        contour.set(face); contour.inset(line / 2f, line / 2f)
        canvas.drawRoundRect(contour, (corner - line / 2f).coerceAtLeast(0f), (corner - line / 2f).coerceAtLeast(0f), rim)
    }

    override fun getOutline(outline: Outline) { if (bounds.isEmpty) outline.setEmpty() else outline.setRoundRect(bounds, corner) }
    override fun setAlpha(alpha: Int) {
        val next = alpha.coerceIn(0, 255)
        if (next != opacity) { opacity = next; invalidateSelf() }
    }
    override fun setColorFilter(colorFilter: ColorFilter?) { fill.colorFilter = colorFilter; texture.colorFilter = colorFilter; rim.colorFilter = colorFilter; invalidateSelf() }
    @Deprecated("Drawable opacity") override fun getOpacity() = PixelFormat.TRANSLUCENT
}
