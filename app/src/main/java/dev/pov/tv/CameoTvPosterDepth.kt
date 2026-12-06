package dev.pov.tv

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.view.View
import android.view.animation.PathInterpolator

/**
 * Bounded image-only growth and light; no backdrop sampling or bitmap copies.
 *
 * With [growth] set, the picture grows as tvOS grows a focused lockup: by a set amount ([growth] logical pixels
 * wider, 25 for the 50 points of Apple's tvOS kit) whatever its size, floating over its neighbours on a soft
 * shadow, with only a faint edge of light. Without it the picture keeps the old slight zoom and white edge.
 */
internal class CameoTvPosterDepth(private val surface: View, radius: Int, focusColor: Int = 0xFFF5F5F7.toInt(),
    private val growth: Int = 0) {
    private val scale = surface.resources.displayMetrics.widthPixels / 960f
    private val highlight = PosterLight(radius * scale, 2f * scale, focusColor)
    private val easing = PathInterpolator(.19f, .70f, .25f, 1f)
    private var scroller: CameoTvScrollView? = null
    private var lit = false
    // One band of light crosses the image each time it gains focus. It only repaints this image's foreground.
    private var swept = false
    private var sweep: ValueAnimator? = null
    /** A caption under the picture: it steps down by as much as the focused picture reaches over its place. */
    var follower: View? = null

    init {
        // Replacing a foreground requests layout. Install once; focus changes only repaint it.
        surface.foreground = highlight
        surface.cameraDistance = (surface.resources.displayMetrics.widthPixels * 2f).coerceAtLeast(1280f)
        surface.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) = Unit
            override fun onViewDetachedFromWindow(view: View) { reset(); scroller = null }
        })
    }

    /**
     * Which way the grown picture leans when it stands at the edge of its page, where the page would cut it:
     * 1 keeps its left side in place, -1 its right side, 0 grows it evenly.
     */
    var lean = 0

    fun focus(focused: Boolean, animate: Boolean = true) {
        lit = focused
        val viewport = scroller ?: generateSequence(surface.parent) { it.parent }
            .filterIsInstance<CameoTvScrollView>().firstOrNull()?.also { scroller = it }
        val scrollingFast = viewport?.isRemoteRepeating == true
        val motion = ValueAnimator.areAnimatorsEnabled()
        val dimensional = focused && motion && !scrollingFast
        // Once the picture has grown, its size says it is focused; the bright edge is for when it cannot grow.
        highlight.setLit(focused, detailed = !scrollingFast, quiet = dimensional && growth > 0)
        if (focused && scrollingFast) viewport?.deferPosterDepth(this)
        val zoom = if (dimensional) grown() else 1f
        // A perspective tilt makes the rounded image clip and its shadow far more expensive to draw on TV GPUs.
        val pitch = 0f
        val yaw = 0f
        val lift = if (dimensional) (if (growth > 0) 9f else 3f) * scale else 0f
        surface.animate().cancel()
        val moving = animate && motion && !scrollingFast && surface.isLaidOut && surface.isAttachedToWindow
        val shift = if (growth > 0) surface.width * (zoom - 1f) / 2f * lean else 0f
        if (moving) {
            surface.animate().scaleX(zoom).scaleY(zoom).rotationX(pitch).rotationY(yaw).translationZ(lift).translationX(shift)
                .setDuration(150L).setInterpolator(easing).start()
        } else {
            surface.scaleX = zoom; surface.scaleY = zoom
            surface.rotationX = pitch; surface.rotationY = yaw
            surface.translationZ = lift
            surface.translationX = shift
        }
        follower?.let { caption ->
            val drop = if (growth > 0) surface.height * (zoom - 1f) / 2f else 0f
            caption.animate().cancel()
            if (moving && caption.isLaidOut) caption.animate().translationY(drop).setDuration(150L).setInterpolator(easing).start()
            else caption.translationY = drop
        }
        when {
            !focused -> stopSweep()
            moving && !swept && CameoTvGlassPreferences.motionEnabled(surface.context) -> startSweep()
        }
    }

    fun reset() { focus(focused = false, animate = false) }

    /** The scale of the focused picture. A tall poster stops short of the row above it. */
    private fun grown(): Float {
        if (growth <= 0) return 1.018f
        val width = surface.width
        val height = surface.height
        if (width <= 0 || height <= 0) return 1.08f
        return minOf(1f + growth * scale / width, 1f + MAX_RISE * 2f * scale / height).coerceIn(1.03f, 1.2f)
    }

    private fun startSweep() {
        swept = true
        val animator = sweep ?: ValueAnimator.ofFloat(0f, 1f).apply {
            duration = SWEEP_MS
            startDelay = SWEEP_DELAY_MS
            interpolator = PathInterpolator(.37f, 0f, .63f, 1f)
            addUpdateListener { highlight.setSweep(it.animatedValue as Float) }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) = highlight.setSweep(NO_SWEEP)
            })
        }.also { sweep = it }
        animator.cancel()
        animator.start()
    }

    private fun stopSweep() {
        swept = false
        sweep?.cancel()
        highlight.setSweep(NO_SWEEP)
    }

    /** Counts the short start delay too, which ValueAnimator.isRunning leaves out. */
    internal val sweepRunning: Boolean get() = sweep?.isStarted == true

    /** Tests only: paints the band at one point of its path (Robolectric's animation clock cannot step it). */
    internal fun paintSweepAt(progress: Float) = highlight.setSweep(progress)

    fun restoreDepthAfterScroll() {
        if (lit && surface.isAttachedToWindow) focus(focused = true)
    }

    private class PosterLight(private val radius: Float, private val stroke: Float, private val color: Int) : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = stroke }
        private val shape = RectF()
        private val outline = RectF()
        private var sheen: Shader? = null
        private var rim: Shader? = null
        private val bandPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val bandShift = Matrix()
        private var band: Shader? = null
        private var sweep = NO_SWEEP
        private var opacity = 255
        private var lit = false
        private var detailed = true
        private var quiet = false

        fun setLit(value: Boolean, detailed: Boolean, quiet: Boolean = false) {
            if (lit == value && this.detailed == detailed && this.quiet == quiet) return
            lit = value
            this.detailed = detailed
            this.quiet = quiet
            invalidateSelf()
        }

        fun setSweep(progress: Float) {
            if (sweep == progress) return
            sweep = progress
            invalidateSelf()
        }

        override fun onBoundsChange(bounds: Rect) {
            shape.set(bounds)
            outline.set(shape)
            outline.inset(stroke / 2f, stroke / 2f)
            sheen = LinearGradient(shape.left, shape.top, shape.right.coerceAtLeast(shape.left + 1f), shape.bottom.coerceAtLeast(shape.top + 1f),
                intArrayOf(0x39FFF8ED, 0x0AFFF8ED, 0x00FFF8ED), floatArrayOf(0f, .37f, 1f), Shader.TileMode.CLAMP)
            rim = LinearGradient(shape.left, shape.top, shape.right.coerceAtLeast(shape.left + 1f), shape.bottom.coerceAtLeast(shape.top + 1f),
                intArrayOf(color, color, (color and 0x00FFFFFF) or 0x91000000.toInt()),
                floatArrayOf(0f, .42f, 1f), Shader.TileMode.CLAMP)
            // A narrow band slanted like light on a glossy card, laid across the image's centre; drawing moves it sideways.
            val reach = shape.width() * BAND_X + shape.height() * BAND_Y
            val cx = shape.centerX(); val cy = shape.centerY()
            band = LinearGradient(cx - BAND_X * reach / 2f, cy - BAND_Y * reach / 2f, cx + BAND_X * reach / 2f, cy + BAND_Y * reach / 2f,
                intArrayOf(0x00FFFFFF, 0x00FFFFFF, 0x66FFFFFF, 0x24FFFFFF, 0x00FFFFFF, 0x00FFFFFF),
                floatArrayOf(0f, .30f, .48f, .56f, .70f, 1f), Shader.TileMode.CLAMP)
        }

        override fun draw(canvas: Canvas) {
            if (!lit) return
            if (detailed) {
                paint.shader = sheen
                paint.alpha = opacity
                canvas.drawRoundRect(shape, radius, radius, paint)
                val light = band
                if (light != null && sweep in 0f..1f) {
                    bandShift.setTranslate((sweep * 2f - 1f) * SWEEP_REACH * shape.width(), 0f)
                    light.setLocalMatrix(bandShift)
                    bandPaint.shader = light
                    bandPaint.alpha = opacity
                    canvas.drawRoundRect(shape, radius, radius, bandPaint)
                }
            }
            edge.color = color
            edge.shader = rim.takeIf { detailed }
            edge.alpha = if (quiet) opacity * QUIET_EDGE / 255 else opacity
            canvas.drawRoundRect(outline, radius, radius, edge)
        }

        override fun setAlpha(alpha: Int) { opacity = alpha.coerceIn(0, 255); invalidateSelf() }
        override fun setColorFilter(colorFilter: ColorFilter?) {
            paint.colorFilter = colorFilter; edge.colorFilter = colorFilter; bandPaint.colorFilter = colorFilter; invalidateSelf()
        }
        @Deprecated("Drawable opacity") override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    companion object {
        /**
         * How long after a poster gains focus its light has finished crossing it. Heavier work that follows focus
         * (the Home backdrop and its text, 5-13 ms on the main thread) waits until then so it cannot stall the sweep.
         */
        fun settledAfterFocusMillis(context: android.content.Context): Long {
            val scale = if (android.os.Build.VERSION.SDK_INT >= 33) ValueAnimator.getDurationScale()
                else android.provider.Settings.Global.getFloat(context.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
            if (scale <= 0f || !CameoTvGlassPreferences.motionEnabled(context)) return 240L
            return maxOf(240L, ((SWEEP_DELAY_MS + SWEEP_MS) * scale).toLong() + 40L)
        }

        private const val NO_SWEEP = -1f
        /** The most a focused picture rises above its resting edge, in logical pixels. */
        private const val MAX_RISE = 13f
        /** The edge light's strength (of 255) on a picture that has grown. */
        /** The grown picture keeps only the kit's inner hairline: white at 16%. */
        private const val QUIET_EDGE = 41
        private const val SWEEP_MS = 800L
        private const val SWEEP_DELAY_MS = 90L
        /** How far, in image widths, the band starts left of centre and ends right of it; far enough to enter and leave unseen. */
        private const val SWEEP_REACH = 1.1f
        /** Direction of the band's gradient: mostly sideways, slightly downwards (a 105 degree CSS gradient). */
        private const val BAND_X = .966f
        private const val BAND_Y = .259f
    }
}
