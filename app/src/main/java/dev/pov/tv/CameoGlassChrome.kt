package dev.pov.tv

import android.annotation.TargetApi
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.os.PowerManager
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.accessibility.AccessibilityManager
import android.widget.ImageView
import kotlin.math.roundToInt

internal data class CameoGlassBackdropScene(val hero: View, val heroShades: List<View>, val headerShade: View)

/** The glass material lives behind the control, so the text and icon are always sharp. */
internal class CameoGlassChrome(private val context: Context, private val design: CameoDesign) {
    private val density = context.resources.displayMetrics.density
    private val tint = when (design) {
        CameoDesign.VELVET_HOUSE -> 0xFF2A1722.toInt()
        // The kit's dark Liquid Glass is a neutral #1A1A1A, with no colour of its own.
        CameoDesign.DEEP_CURRENT -> 0xFF1A1A1A.toInt()
        else -> 0xFF141924.toInt()
    }
    private val reflection = when (design) {
        CameoDesign.VELVET_HOUSE -> 0xFFFFE3D9.toInt()
        CameoDesign.DEEP_CURRENT -> 0xFFFFFFFF.toInt()
        else -> 0xFFE9F4FF.toInt()
    }

    private fun highContrast() = Build.VERSION.SDK_INT >= 36 &&
        context.getSystemService(AccessibilityManager::class.java)?.isHighContrastTextEnabled == true

    fun surface(radius: Int, primary: Boolean = false): Drawable {
        val tone = if (primary) GlassTone.ACTION else GlassTone.SMOKED
        return glass(primary, finish(radius, tone), null)
    }

    /** Uses the navigation material's fine rim and static tint where there is no artwork sample. */
    fun frostedSurface(radius: Int, primary: Boolean = false): Drawable =
        if (primary) glass(true, finish(radius, GlassTone.ACTION, GlassStyle.FROSTED), null)
        else finish(radius, GlassTone.SMOKED, GlassStyle.FROSTED)

    /** Lets the video show through a graded, softly lit edge without sampling the decoder surface. */
    fun playbackSurface(radius: Int): Drawable = finish(radius, GlassTone.SMOKED, GlassStyle.PLAYBACK)

    /** A static optical finish over a hardware video layer; the producer is never read or redirected. */
    fun televisionPlaybackSurface(radius: Int, sheet: Boolean = false): Drawable =
        finish(radius, GlassTone.SMOKED,
            if (sheet || CameoTvGlassPreferences(context).mode == CameoTvGlassMode.FROSTED) GlassStyle.TV_READING else GlassStyle.TV_PLAYBACK,
            opaque = CameoTvGlassPreferences.highContrast(context))

    fun frost(target: View, artwork: View, radius: Int, navigation: Boolean = false, scene: CameoGlassBackdropScene? = null) {
        val opaque = highContrast()
        val useBlur = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            !opaque && context.getSystemService(PowerManager::class.java)?.isPowerSaveMode != true
        val sampled = if (useBlur) prepareBackdrop(target, artwork, radius, navigation, scene) else null
        val finish = finish(radius, GlassTone.SMOKED, if (navigation) GlassStyle.NAVIGATION else GlassStyle.FROSTED,
            opaque = opaque, sampled = sampled != null)
        val start = target.paddingStart
        val top = target.paddingTop
        val end = target.paddingEnd
        val bottom = target.paddingBottom
        target.background = glass(false, finish, sampled)
        target.setPaddingRelative(start, top, end, bottom)
    }

    private fun finish(
        radius: Int,
        tone: GlassTone,
        style: GlassStyle = GlassStyle.STANDARD,
        opaque: Boolean = highContrast(),
        sampled: Boolean = false,
    ) = CameoGlassFinish(density * radius, density,
        if (tone == GlassTone.ACTION) design.palette.primaryButton else tint,
        reflection, tone, style, opaque, sampled)

    private fun glass(primary: Boolean, finish: Drawable, backdrop: Drawable?): Drawable {
        val content = backdrop?.let { LayerDrawable(arrayOf(it, finish)) } ?: finish
        return RippleDrawable(ColorStateList.valueOf(if (primary) 0x28000000 else 0x22FFFFFF), content, null)
    }

    @TargetApi(Build.VERSION_CODES.S)
    private fun prepareBackdrop(target: View, art: View, radius: Int, navigation: Boolean, scene: CameoGlassBackdropScene?): Drawable {
        val backdrop = CameoGlassBackdrop(target, art, radius * density, density, design.palette.background, navigation, scene)
        val update = ViewTreeObserver.OnPreDrawListener {
            backdrop.update()
            true
        }
        val watch = object : View.OnAttachStateChangeListener {
            private var tree: ViewTreeObserver? = null

            override fun onViewAttachedToWindow(view: View) {
                if (tree != null) return
                tree = view.viewTreeObserver.also { it.addOnPreDrawListener(update) }
            }

            override fun onViewDetachedFromWindow(view: View) {
                tree?.takeIf { it.isAlive }?.removeOnPreDrawListener(update)
                tree = null
                backdrop.release()
            }
        }
        target.addOnAttachStateChangeListener(watch)
        if (target.isAttachedToWindow) watch.onViewAttachedToWindow(target)
        return backdrop
    }
}

private enum class GlassTone { SMOKED, ACTION }
private enum class GlassStyle { STANDARD, FROSTED, NAVIGATION, PLAYBACK, TV_PLAYBACK, TV_READING }

private class CameoGlassFinish(
    private val radius: Float,
    private val density: Float,
    private val tint: Int,
    private val light: Int,
    private val tone: GlassTone,
    finishStyle: GlassStyle,
    private val opaque: Boolean,
    private val sampled: Boolean,
) : Drawable() {
    private val navigation = finishStyle == GlassStyle.NAVIGATION
    private val televisionDock = finishStyle == GlassStyle.TV_PLAYBACK
    private val televisionSheet = finishStyle == GlassStyle.TV_READING
    private val televisionPlayback = televisionDock || televisionSheet
    private val playback = finishStyle == GlassStyle.PLAYBACK || televisionPlayback
    private val lens = finishStyle != GlassStyle.STANDARD
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val diffusion = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bevel = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val innerShade = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val area = RectF()
    private val bevelArea = RectF()
    private val shadowArea = RectF()
    private val rimArea = RectF()
    private var corner = 0f
    private var bevelCorner = 0f
    private var shadowCorner = 0f
    private var rimCorner = 0f
    override fun onBoundsChange(bounds: Rect) {
        area.set(bounds)
        if (bounds.isEmpty) return
        val height = area.height()
        val shortest = minOf(area.width(), height)
        corner = minOf(radius, shortest / 2f)
        val bevelDp = when {
            televisionPlayback -> 4.2f
            navigation -> 4.2f
            playback -> 2.6f
            else -> 3.5f
        }
        val bevelDepth = minOf(density * bevelDp, shortest * .13f)
        val lip = when {
            navigation || playback -> density * .44f
            lens -> density * .65f
            else -> minOf(density * .8f, bevelDepth * .34f)
        }
        rim.strokeWidth = lip
        bevel.strokeWidth = bevelDepth
        innerShade.strokeWidth = bevelDepth * .84f
        rimCorner = insetContour(rimArea, lip / 2f)
        bevelCorner = insetContour(bevelArea, bevelDepth / 2f)
        shadowCorner = insetContour(shadowArea, bevelDepth * 1.03f)

        // The surface catches a grazing light, with a broader, softer falloff into its face.
        val bright = tone != GlassTone.SMOKED
        val lightReach = minOf(area.width() * .72f, height * 4.2f).coerceAtLeast(1f)
        val softLight = when {
            televisionDock -> 57
            televisionSheet -> 43
            playback -> 35
            lens -> 42
            bright -> 118
            else -> 72
        }
        diffusion.shader = RadialGradient(area.left + area.width() * .20f, area.top - height * .24f, lightReach,
            intArrayOf(alpha(light, softLight), Color.TRANSPARENT), null, Shader.TileMode.CLAMP)

        fill.shader = when {
            opaque -> null
            televisionDock -> direction(intArrayOf(alpha(tint, 154), alpha(tint, 178), alpha(tint, 205)),
                floatArrayOf(0f, .48f, 1f), .12f)
            televisionSheet -> direction(intArrayOf(alpha(tint, 199), alpha(tint, 217), alpha(tint, 237)),
                floatArrayOf(0f, .48f, 1f), .12f)
            playback -> direction(intArrayOf(alpha(tint, 213), alpha(tint, 224), alpha(tint, 234)),
                floatArrayOf(0f, .48f, 1f), 0f)
            bright -> direction(intArrayOf(alpha(tint, 217), tint, tint),
                floatArrayOf(0f, .56f, 1f), 0f)
            else -> null
        }
        val shade = if (bright) alpha(Color.BLACK, 49) else alpha(Color.BLACK, 84)
        bevel.shader = direction(
            intArrayOf(alpha(light, if (bright) 128 else 101), alpha(light, 24), Color.TRANSPARENT, shade, alpha(light, 57)),
            floatArrayOf(0f, .27f, .49f, .79f, 1f), .26f,
        )
        innerShade.shader = direction(
            intArrayOf(Color.TRANSPARENT, alpha(Color.BLACK, 16), alpha(Color.BLACK, if (bright) 25 else 44), Color.TRANSPARENT),
            floatArrayOf(0f, .55f, .82f, 1f), -.14f,
        )
        rim.shader = if (televisionPlayback) direction(
            intArrayOf(alpha(light, 155), alpha(light, 70), alpha(light, 18), alpha(light, 88)),
            floatArrayOf(0f, .22f, .71f, 1f), .65f,
        ) else if (navigation || playback) direction(
            intArrayOf(alpha(light, 109), alpha(light, 30), alpha(light, 6), alpha(light, 47)),
            floatArrayOf(0f, .19f, .69f, 1f), .52f,
        ) else if (lens) direction(
            intArrayOf(alpha(light, 112), alpha(light, 48), alpha(light, 15), alpha(light, 67)),
            floatArrayOf(0f, .22f, .67f, 1f), .46f,
        ) else direction(
            intArrayOf(alpha(light, 192), alpha(light, 80), alpha(light, 21), alpha(light, 111)),
            floatArrayOf(0f, .23f, .62f, 1f), .40f,
        )
        diffusion.alpha = when (tone) {
            GlassTone.ACTION -> 220
            GlassTone.SMOKED -> if (lens) 140 else 153
        }
        bevel.alpha = if (televisionPlayback) 155 else if (navigation || playback) 105 else 236
        innerShade.alpha = if (navigation || playback) 169 else 242
        rim.alpha = if (televisionPlayback) 214 else if (navigation || playback) 150 else if (opaque) 157 else 235
    }

    private fun direction(colors: IntArray, stops: FloatArray, lean: Float): LinearGradient {
        val shift = minOf(area.width(), area.height()) * lean
        return LinearGradient(area.centerX() - shift / 2, area.top, area.centerX() + shift / 2, area.bottom,
            colors, stops, Shader.TileMode.CLAMP)
    }

    private fun insetContour(contour: RectF, distance: Float): Float {
        contour.set(area)
        contour.inset(distance, distance)
        return (corner - distance).coerceAtLeast(0f)
    }

    override fun draw(canvas: Canvas) {
        if (area.isEmpty) return
        val hardwareSample = sampled && canvas.isHardwareAccelerated
        val opticalEdge = navigation && hardwareSample && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
        fill.color = if (!opaque && !playback && tone == GlassTone.SMOKED) {
            // A constant tint keeps the whole bar from flashing as individual bright pixels pass behind it.
            alpha(tint, if (opticalEdge) 132 else if (hardwareSample) 142 else 224)
        } else tint
        canvas.drawRoundRect(area, corner, corner, fill)
        if (!opaque) {
            canvas.drawRoundRect(area, corner, corner, diffusion)
            if (!lens || playback || navigation && !opticalEdge) {
                canvas.drawRoundRect(shadowArea, shadowCorner, shadowCorner, innerShade)
                canvas.drawRoundRect(bevelArea, bevelCorner, bevelCorner, bevel)
            }
        }
        canvas.drawRoundRect(rimArea, rimCorner, rimCorner, rim)
    }

    override fun getOutline(outline: Outline) {
        if (bounds.isEmpty) outline.setEmpty() else outline.setRoundRect(bounds, corner)
    }

    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(colorFilter: ColorFilter?) = Unit
    @Suppress("OVERRIDE_DEPRECATION")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}

@TargetApi(Build.VERSION_CODES.S)
private class CameoGlassBackdrop(
    private val target: View,
    private val artwork: View,
    private val radius: Float,
    private val density: Float,
    private val backingColor: Int,
    private val navigation: Boolean,
    private val scene: CameoGlassBackdropScene?,
) : Drawable() {
    private val diffusion = density * if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) 3.2f else 8f
    private val blur = RenderEffect.createBlurEffect(diffusion, diffusion, Shader.TileMode.CLAMP)
    private val fallback = RenderEffect.createColorFilterEffect(ColorMatrixColorFilter(floatArrayOf(
        .72f, 0f, 0f, 0f, 0f,
        0f, .72f, 0f, 0f, 0f,
        0f, 0f, .72f, 0f, 0f,
        0f, 0f, 0f, 1f, 0f,
    )), blur)
    private val pad = (20f * density).roundToInt()
    private val node = RenderNode("Cameo glass artwork")
    private val targetOrigin = Point()
    private val targetTransform = Matrix()
    private val toTarget = Matrix()
    private val visible = Rect()
    private val captureArea = Rect()
    private val clip = Path()
    private val outlineBounds = Rect()
    private val outline = Outline()
    private val posterClip = Path()
    private var needsRecording = true
    private var current = ArtworkBand()
    private var pending = ArtworkBand()

    override fun onBoundsChange(bounds: Rect) {
        needsRecording = true
        clip.rewind()
        if (bounds.isEmpty) return
        val corner = minOf(radius, bounds.width() / 2f, bounds.height() / 2f)
        clip.addRoundRect(RectF(bounds), corner, corner, Path.Direction.CW)
        val opticalEffect = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            CameoGlassRefraction.effect(bounds, pad, corner, density, navigation, blur, fallback)
        } else fallback
        node.setRenderEffect(opticalEffect)
    }

    fun update() {
        if (!target.isLaidOut || target.width == 0 || target.height == 0) return
        pending.clear()
        if (target.isShown && target.getGlobalVisibleRect(visible, targetOrigin)) {
            targetTransform.reset()
            target.transformMatrixToGlobal(targetTransform)
            if (!targetTransform.invert(toTarget)) return
            captureArea.set(visible)
            captureArea.inset(-pad, -pad)
            val scene = scene
            if (scene == null) {
                if (artwork.isShown) collect(artwork, inheritedOpacity(artwork))
            } else {
                val opacity = toAlpha(inheritedOpacity(scene.hero) * scene.hero.alpha)
                if (opacity > 0 && scene.hero.isShown) {
                    if (artwork.isShown) collect(artwork, 1f)
                    for (shade in scene.heroShades) collectShade(shade, shade.alpha)
                    pending.groupedSize = pending.size
                    if (pending.groupedSize > 0) pending.groupOpacity = opacity
                }
                collectShade(scene.headerShade, inheritedOpacity(scene.headerShade) * scene.headerShade.alpha)
            }
        }
        if (current.matches(pending)) return
        val old = current
        current = pending
        pending = old
        pending.clear()
        needsRecording = true
        invalidateSelf()
    }

    fun release() {
        current.clear()
        pending.clear()
        needsRecording = true
        node.discardDisplayList()
    }

    private fun collect(view: View, parentOpacity: Float) {
        val opacity = parentOpacity * view.alpha
        if (!intersectsBand(view, opacity)) return
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) collect(view.getChildAt(i), opacity)
        } else if (view is ImageView) {
            val picture = view.drawable ?: return
            addSample(view, picture, opacity, image = view)
        }
    }

    private fun inheritedOpacity(view: View): Float {
        var opacity = 1f
        var parent = view.parent as? View
        while (parent != null) {
            opacity *= parent.alpha
            parent = parent.parent as? View
        }
        return opacity
    }

    private fun intersectsBand(view: View, opacity: Float): Boolean =
        pending.size < pending.samples.size && view.visibility == View.VISIBLE && opacity * 255f >= .5f &&
            view.getGlobalVisibleRect(visible) && visible.intersect(captureArea)

    private fun collectShade(view: View, opacity: Float) {
        val shade = view.background ?: return
        if (view.isShown && intersectsBand(view, opacity)) addSample(view, shade, opacity)
    }

    private fun toAlpha(opacity: Float) = (opacity * 255f).roundToInt().coerceIn(0, 255)

    private fun addSample(view: View, picture: Drawable, opacity: Float, image: ImageView? = null) {
        val sample = pending.samples[pending.size++]
        sample.view = view
        sample.image = picture
        sample.opacity = toAlpha(opacity)
        inTarget(view, sample.transform)
        if (image != null) {
            sample.transform.preTranslate(image.paddingLeft.toFloat(), image.paddingTop.toFloat())
            sample.transform.preConcat(image.imageMatrix)
        }
        sample.clip.set(visible)
        sample.clip.offset(-targetOrigin.x, -targetOrigin.y)
        sample.width = view.width
        sample.height = view.height
        sample.outlineRadius = 0f
        val frame = if (view.clipToOutline) view else (view.parent as? View)?.takeIf { it.clipToOutline }
        frame?.outlineProvider?.let { provider ->
            outline.setEmpty()
            provider.getOutline(frame, outline)
            if (outline.getRect(outlineBounds) && outline.radius > 0f) {
                sample.outlineRadius = outline.radius
                sample.outlineBounds.set(outlineBounds)
                inTarget(frame, sample.outlineTransform)
            }
        }
    }

    private fun inTarget(view: View, result: Matrix) {
        result.reset()
        view.transformMatrixToGlobal(result)
        result.postConcat(toTarget)
    }

    override fun draw(canvas: Canvas) {
        if (!canvas.isHardwareAccelerated || bounds.isEmpty) return
        if (needsRecording || !node.hasDisplayList()) {
            val left = bounds.left - pad
            val top = bounds.top - pad
            node.setPosition(left, top, bounds.right + pad, bounds.bottom + pad)
            val recording = node.beginRecording()
            try {
                // A composed backplate fills real gaps between posters at the same exposure as the material.
                recording.drawColor(backingColor)
                recording.translate(-left.toFloat(), -top.toFloat())
                val groupLayer = current.groupedSize > 0 && current.groupOpacity < 255
                if (groupLayer) {
                    // Compose the art and its scrims first, so a fade applies to the whole hero once.
                    recording.saveLayerAlpha(left.toFloat(), top.toFloat(), (bounds.right + pad).toFloat(),
                        (bounds.bottom + pad).toFloat(), current.groupOpacity)
                }
                for (i in 0 until current.groupedSize) drawSample(recording, current.samples[i])
                if (groupLayer) recording.restore()
                for (i in current.groupedSize until current.size) drawSample(recording, current.samples[i])
            } finally {
                node.endRecording()
            }
            needsRecording = false
        }
        canvas.save()
        canvas.clipPath(clip)
        canvas.drawRenderNode(node)
        canvas.restore()
    }

    private fun drawSample(canvas: Canvas, sample: ArtworkSample) {
        val picture = sample.image ?: return
        val checkpoint = canvas.save()
        canvas.clipRect(sample.clip)
        if (sample.outlineRadius > 0f) {
            posterClip.rewind()
            posterClip.addRoundRect(sample.outlineBounds, sample.outlineRadius, sample.outlineRadius, Path.Direction.CW)
            posterClip.transform(sample.outlineTransform)
            canvas.clipPath(posterClip)
        }
        if (sample.opacity < 255) canvas.saveLayerAlpha(sample.clip.left.toFloat(), sample.clip.top.toFloat(),
            sample.clip.right.toFloat(), sample.clip.bottom.toFloat(), sample.opacity)
        canvas.concat(sample.transform)
        picture.draw(canvas)
        canvas.restoreToCount(checkpoint)
    }

    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(colorFilter: ColorFilter?) = Unit
    @Suppress("OVERRIDE_DEPRECATION")
    override fun getOpacity() = PixelFormat.TRANSLUCENT

    /** Only the visible artwork near the control enters its hardware backdrop. */
    private class ArtworkBand {
        val samples = Array(8) { ArtworkSample() }
        var size = 0
        var groupedSize = 0
        var groupOpacity = 255

        fun matches(other: ArtworkBand): Boolean = size == other.size && groupedSize == other.groupedSize &&
            groupOpacity == other.groupOpacity && (0 until size).all { i ->
            val a = samples[i]
            val b = other.samples[i]
            a.view === b.view && a.image === b.image && a.transform == b.transform && a.opacity == b.opacity &&
                a.width == b.width && a.height == b.height && a.clip == b.clip && a.outlineRadius == b.outlineRadius &&
                (a.outlineRadius == 0f || a.outlineBounds == b.outlineBounds && a.outlineTransform == b.outlineTransform)
        }

        fun clear() {
            for (i in 0 until size) { samples[i].view = null; samples[i].image = null }
            size = 0
            groupedSize = 0
            groupOpacity = 255
        }
    }

    private class ArtworkSample {
        var view: View? = null
        var image: Drawable? = null
        var opacity = 255
        val transform = Matrix()
        var width = 0
        var height = 0
        val clip = Rect()
        var outlineRadius = 0f
        val outlineBounds = RectF()
        val outlineTransform = Matrix()
    }
}

@TargetApi(Build.VERSION_CODES.TIRAMISU)
private object CameoGlassRefraction {
    fun effect(bounds: Rect, pad: Int, corner: Float, density: Float, navigation: Boolean, blur: RenderEffect,
        fallback: RenderEffect): RenderEffect =
        runCatching {
            val shader = RuntimeShader(OPTICS)
            shader.setFloatUniform("extent", bounds.width().toFloat(), bounds.height().toFloat())
            shader.setFloatUniform("origin", pad.toFloat())
            shader.setFloatUniform("radius", corner)
            shader.setFloatUniform("density", density)
            shader.setFloatUniform("navigation", if (navigation) 1f else 0f)
            RenderEffect.createChainEffect(RenderEffect.createRuntimeShaderEffect(shader, "artwork"), blur)
        }.getOrElse { error ->
            if (BuildConfig.DEBUG) Log.w("CameoGlass", "Artwork refraction is unavailable on this renderer", error)
            fallback
        }

    private const val OPTICS = """
        uniform shader artwork;
        uniform float2 extent;
        uniform float origin;
        uniform float radius;
        uniform float density;
        uniform float navigation;

        half4 main(float2 pos) {
            float2 point = pos - float2(origin);
            float2 corner = abs(point - extent * 0.5) - extent * 0.5 + radius;
            float2 outside = max(corner, float2(0.0));
            float distance = length(outside) + min(max(corner.x, corner.y), 0.0) - radius;
            float depth = max(0.0, -distance);
            float falloff = 1.0 - smoothstep(0.2 * density, mix(10.0, 13.0, navigation) * density, depth);

            float2 normal = length(outside) > 0.0001
                ? normalize(outside)
                : (corner.x > corner.y ? float2(1.0, 0.0) : float2(0.0, 1.0));
            normal *= sign(point - extent * 0.5);
            float bend = mix(4.4, 6.8, navigation);
            float2 shift = normal * density * (bend * falloff * falloff + 0.8 * falloff);
            half4 pixel = artwork.eval(pos + shift);
            float3 rgb = float3(pixel.rgb);
            if (navigation > 0.5 && falloff > 0.06) {
                float2 split = normal * (0.5 * density * falloff * falloff * falloff);
                rgb.r = float(artwork.eval(pos + shift + split).r);
                rgb.b = float(artwork.eval(pos + shift - split).b);
            }
            float luma = dot(rgb, float3(0.2126, 0.7152, 0.0722));
            float peak = max(max(rgb.r, rgb.g), rgb.b);
            // Compress bright pixels locally rather than changing an entire control's tint.
            float attenuation = 1.0 - 0.29 * smoothstep(0.42, 0.95, max(luma, peak * 0.88));
            float lip = 1.0 - smoothstep(0.0, mix(2.3, 3.1, navigation) * density, abs(depth - 0.75 * density));
            float upper = max(0.0, dot(normal, float2(-0.52, -0.85)));
            float lower = max(0.0, dot(normal, float2(0.57, 0.82)));
            float innerWall = smoothstep(0.8 * density, 4.0 * density, depth)
                * (1.0 - smoothstep(4.0 * density, 9.0 * density, depth));
            float reflection = lip * (mix(0.105, 0.16, navigation) * upper * upper + 0.04 * lower * lower)
                + navigation * 0.09 * upper * innerWall;
            float wallShade = 1.0 - navigation * 0.18 * lower * innerWall;
            return half4(half3(mix(rgb * attenuation * wallShade, float3(0.83, 0.90, 0.98), reflection)), pixel.a);
        }
    """
}

private fun alpha(color: Int, opacity: Int) = (color and 0x00FFFFFF) or (opacity shl 24)
