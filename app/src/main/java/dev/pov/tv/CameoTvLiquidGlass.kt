package dev.pov.tv

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.view.animation.DecelerateInterpolator

/**
 * Clear glass for controls that sit directly over video. The decoder surface is never sampled:
 * the material is a local dim, a light veil and a lit rim, so it costs nothing per video frame.
 * A focused control turns into a solid lit surface and takes dark content.
 */
internal class CameoTvLiquidGlass(
    private val density: Float,
    private val mode: Mode,
    private val kind: Kind = Kind.CONTROL,
    /** Corner radius in dp. Null draws a capsule. */
    private val radiusDp: Float? = null,
    private val animated: Boolean = true,
) : Drawable() {
    enum class Mode { CLEAR, FROSTED, CONTRAST }

    /** CONTROL is a resting glass button. PANEL is a menu surface. ROW is clear until focused. */
    enum class Kind { CONTROL, PANEL, ROW }

    companion object {
        const val INK = 0xFFFFFFFF.toInt()
        const val MUTED_INK = 0xD1FFFFFF.toInt()
        const val LIT_INK = 0xFF1C1C1E.toInt()
        const val LIT_MUTED_INK = 0xFF5E5E62.toInt()

        /**
         * The viewer's own Glass setting chooses the material. Android's high-contrast text switch
         * concerns type, so it only steps Clear up to Frosted; it never replaces the glass with solid panels.
         */
        fun mode(context: Context): Mode = when (CameoTvGlassPreferences(context).mode) {
            CameoTvGlassMode.HIGH_CONTRAST -> Mode.CONTRAST
            CameoTvGlassMode.CLEAR -> if (CameoTvGlassPreferences.highContrast(context)) Mode.FROSTED else Mode.CLEAR
            CameoTvGlassMode.FROSTED -> Mode.FROSTED
        }
    }

    private val dim = Paint(Paint.ANTI_ALIAS_FLAG)
    private val veil = Paint(Paint.ANTI_ALIAS_FLAG)
    private val heldVeil = Paint(Paint.ANTI_ALIAS_FLAG)
    private val lit = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val litRim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Color.WHITE }
    private val body = RectF()
    private val edge = RectF()
    private var corner = 0f
    private var edgeCorner = 0f
    private var focus = 0f
    private var held = false
    private var layerAlpha = 255
    private var animator: ValueAnimator? = null
    private var focusTarget = 0f
    private val dimBase: Int = when (kind) {
        Kind.PANEL -> when (mode) {
            Mode.CLEAR -> 0x99202022.toInt()
            Mode.FROSTED -> 0xC41E1E20.toInt()
            Mode.CONTRAST -> 0xF7101012.toInt()
        }
        else -> when (mode) {
            Mode.CLEAR -> 0x1F000000
            Mode.FROSTED -> 0x33000000
            Mode.CONTRAST -> 0xB8000000.toInt()
        }
    }

    init {
        dim.color = dimBase
        val lip = density * if (mode == Mode.CONTRAST) 1.25f else 1f
        rim.strokeWidth = lip
        litRim.strokeWidth = lip
    }

    override fun onBoundsChange(bounds: Rect) {
        body.set(bounds)
        if (bounds.isEmpty) return
        val shortest = minOf(body.width(), body.height())
        corner = minOf(radiusDp?.times(density) ?: shortest / 2f, shortest / 2f)
        val half = rim.strokeWidth / 2f
        edge.set(body)
        edge.inset(half, half)
        edgeCorner = (corner - half).coerceAtLeast(0f)
        fun white(alpha: Int) = Color.argb(alpha, 255, 255, 255)
        fun vertical(top: Int, bottom: Int) =
            LinearGradient(0f, body.top, 0f, body.bottom, top, bottom, Shader.TileMode.CLAMP)
        val panel = kind == Kind.PANEL
        veil.shader = when (mode) {
            Mode.CLEAR -> if (panel) vertical(white(34), white(16)) else vertical(white(92), white(58))
            Mode.FROSTED -> if (panel) vertical(white(30), white(14)) else vertical(white(86), white(54))
            Mode.CONTRAST -> vertical(white(26), white(14))
        }
        heldVeil.shader = vertical(white(168), white(128))
        lit.shader = vertical(0xFFFFFFFF.toInt(), 0xFFE9E9EE.toInt())
        // Light grazes the upper-left lip, falls away around the body and returns faintly at the lower right.
        rim.shader = if (mode == Mode.CONTRAST) null else LinearGradient(
            body.left + body.width() * .18f, body.top, body.right - body.width() * .18f, body.bottom,
            intArrayOf(white(if (panel) 150 else 205), white(64), white(34), white(if (panel) 84 else 118)),
            floatArrayOf(0f, .32f, .7f, 1f), Shader.TileMode.CLAMP,
        )
        if (mode == Mode.CONTRAST) rim.color = white(190)
    }

    override fun isStateful() = kind != Kind.PANEL

    override fun onStateChange(state: IntArray): Boolean {
        if (kind == Kind.PANEL) return false
        val focused = android.R.attr.state_focused in state
        val window = android.R.attr.state_window_focused in state
        // A control whose menu is open keeps focus in a window that has lost it.
        val nowHeld = kind == Kind.CONTROL && ((focused && !window) || android.R.attr.state_activated in state)
        val target = if (focused && window) 1f else 0f
        var changed = false
        if (held != nowHeld) { held = nowHeld; changed = true }
        if (focusTarget != target) { moveFocus(target); changed = true }
        if (changed) invalidateSelf()
        return changed
    }

    private fun moveFocus(target: Float) {
        animator?.cancel()
        animator = null
        focusTarget = target
        if (!animated || !isVisible || !ValueAnimator.areAnimatorsEnabled() || bounds.isEmpty) {
            focus = target
            return
        }
        animator = ValueAnimator.ofFloat(focus, target).apply {
            duration = if (target > focus) 150L else 190L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                focus = it.animatedValue as Float
                invalidateSelf()
            }
            start()
        }
    }

    override fun setVisible(visible: Boolean, restart: Boolean): Boolean {
        if (!visible) {
            animator?.cancel()
            animator = null
            focus = focusTarget
        }
        return super.setVisible(visible, restart)
    }

    override fun draw(canvas: Canvas) {
        if (body.isEmpty) return
        val rest = ((1f - focus) * layerAlpha).toInt()
        if (kind != Kind.ROW && rest > 0) {
            dim.alpha = Color.alpha(dimBase) * rest / 255
            canvas.drawRoundRect(body, corner, corner, dim)
            val face = if (held) heldVeil else veil
            face.alpha = rest
            canvas.drawRoundRect(body, corner, corner, face)
            rim.alpha = if (mode == Mode.CONTRAST) 190 * rest / 255 else rest
            canvas.drawRoundRect(edge, edgeCorner, edgeCorner, rim)
        }
        val glow = (focus * layerAlpha).toInt()
        if (glow > 0) {
            lit.alpha = glow
            canvas.drawRoundRect(body, corner, corner, lit)
            litRim.alpha = glow
            canvas.drawRoundRect(edge, edgeCorner, edgeCorner, litRim)
        }
    }

    override fun getOutline(outline: Outline) {
        outline.setRoundRect(bounds, corner)
        // The cast shadow belongs to the lit surface only; resting glass stays flat on the picture.
        outline.alpha = if (kind == Kind.PANEL) .9f else focus * .85f
    }

    override fun setAlpha(alpha: Int) { layerAlpha = alpha; invalidateSelf() }
    override fun setColorFilter(colorFilter: ColorFilter?) = Unit
    @Suppress("DEPRECATION") override fun getOpacity() = PixelFormat.TRANSLUCENT
}

/**
 * The transport rail: a glass capsule with a lit played section and a playhead that grows with focus. On the Quest
 * ([vision]) it is the visionOS kit's video scrubber instead: a 14 point capsule of white at 10% with a soft light
 * along its lower edge (an inner shadow of white at 40%), the played part white at 60%, and no playhead.
 */
internal class CameoTvScrubberTrack(private val density: Float, mode: CameoTvLiquidGlass.Mode,
    private val vision: Boolean = false) : Drawable() {
    private val dim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = when (mode) {
            CameoTvLiquidGlass.Mode.CLEAR -> 0x24000000
            CameoTvLiquidGlass.Mode.FROSTED -> 0x38000000
            CameoTvLiquidGlass.Mode.CONTRAST -> 0xC2000000.toInt()
        }
    }
    private val veil = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = if (mode == CameoTvLiquidGlass.Mode.CONTRAST) 0x52FFFFFF else 0x57FFFFFF }
    private val loaded = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x30FFFFFF }
    private val played = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = density * .75f }
    private val head = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val headShade = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x52000000 }
    private val rail = RectF()
    private val clip = Path()
    private val marker = RectF()
    private var emphasis = 0f
    private var animator: ValueAnimator? = null
    private var layerAlpha = 255

    var fraction = 0f
        set(value) { val next = value.coerceIn(0f, 1f); if (field != next) { field = next; invalidateSelf() } }
    var buffered = 0f
        set(value) { val next = value.coerceIn(0f, 1f); if (field != next) { field = next; invalidateSelf() } }

    /** The rail thickens and the playhead stands up while the remote is on it. */
    fun setFocused(focused: Boolean, animate: Boolean) {
        val target = if (focused) 1f else 0f
        animator?.cancel()
        animator = null
        if (!animate || !ValueAnimator.areAnimatorsEnabled() || bounds.isEmpty) {
            emphasis = target
            invalidateSelf()
            return
        }
        animator = ValueAnimator.ofFloat(emphasis, target).apply {
            duration = 170L
            interpolator = DecelerateInterpolator()
            addUpdateListener { emphasis = it.animatedValue as Float; invalidateSelf() }
            start()
        }
    }

    /** Horizontal centre of the playhead in the rail's own coordinates. */
    fun headX(): Float = bounds.left + bounds.width() * fraction

    private val visionTrack = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x1AFFFFFF }
    private val visionLoaded = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x14FFFFFF }
    private val visionPlayed = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x99FFFFFF.toInt() }
    private val visionEdge = Paint(Paint.ANTI_ALIAS_FLAG)

    private fun drawVision(canvas: Canvas) {
        // 14 points: 10.5 dp, as a kit point is three quarters of a dp in Cameo's window.
        val thickness = density * 10.5f
        val centre = bounds.exactCenterY()
        rail.set(bounds.left.toFloat(), centre - thickness / 2f, bounds.right.toFloat(), centre + thickness / 2f)
        val corner = thickness / 2f
        clip.rewind()
        clip.addRoundRect(rail, corner, corner, Path.Direction.CW)
        val restore = canvas.save()
        canvas.clipPath(clip)
        canvas.drawRect(rail, visionTrack)
        val x = headX()
        if (buffered > fraction) canvas.drawRect(x, rail.top, bounds.left + bounds.width() * buffered, rail.bottom, visionLoaded)
        canvas.drawRect(rail.left, rail.top, x, rail.bottom, visionPlayed)
        // The kit's inner shadow, 2 points soft and lifted a point: light gathered along the lower edge.
        val reach = density * 2.25f
        visionEdge.shader = LinearGradient(0f, rail.bottom - reach, 0f, rail.bottom, 0x00FFFFFF, 0x66FFFFFF, Shader.TileMode.CLAMP)
        canvas.drawRect(rail.left, rail.bottom - reach, rail.right, rail.bottom, visionEdge)
        canvas.restoreToCount(restore)
    }

    override fun draw(canvas: Canvas) {
        if (bounds.isEmpty) return
        if (vision) { drawVision(canvas); return }
        val thickness = density * (6f + 2f * emphasis)
        val centre = bounds.exactCenterY()
        rail.set(bounds.left.toFloat(), centre - thickness / 2f, bounds.right.toFloat(), centre + thickness / 2f)
        val corner = thickness / 2f
        canvas.drawRoundRect(rail, corner, corner, dim)
        canvas.drawRoundRect(rail, corner, corner, veil)
        val x = headX()
        clip.rewind()
        clip.addRoundRect(rail, corner, corner, Path.Direction.CW)
        val restore = canvas.save()
        canvas.clipPath(clip)
        if (buffered > fraction) canvas.drawRect(x, rail.top, bounds.left + bounds.width() * buffered, rail.bottom, loaded)
        played.color = Color.argb((178 + 70 * emphasis).toInt(), 255, 255, 255)
        canvas.drawRect(rail.left, rail.top, x, rail.bottom, played)
        canvas.restoreToCount(restore)
        rim.shader = LinearGradient(0f, rail.top, 0f, rail.bottom, 0x8CFFFFFF.toInt(), 0x26FFFFFF, Shader.TileMode.CLAMP)
        rim.alpha = layerAlpha
        canvas.drawRoundRect(rail, corner, corner, rim)
        // Resting: a hairline through the rail. Focused: a short capsule that reads from across the room.
        val width = density * (1.5f + 2.5f * emphasis)
        val reach = density * (2f + 4.5f * emphasis)
        val left = (x - width / 2f).coerceIn(rail.left, rail.right - width)
        marker.set(left, rail.top - reach, left + width, rail.bottom + reach)
        if (emphasis > 0f) {
            headShade.alpha = (82 * emphasis).toInt()
            canvas.drawRoundRect(marker.left - density, marker.top - density, marker.right + density, marker.bottom + density,
                width, width, headShade)
        }
        canvas.drawRoundRect(marker, width / 2f, width / 2f, head)
    }

    override fun setAlpha(alpha: Int) { layerAlpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) = Unit
    @Suppress("DEPRECATION") override fun getOpacity() = PixelFormat.TRANSLUCENT
}

/** A soft floor under the transport so white type holds over a bright picture. The video stays visible through it. */
internal class CameoTvPlayerShade(private val mode: CameoTvLiquidGlass.Mode) : Drawable() {
    private val paint = Paint()
    override fun onBoundsChange(bounds: Rect) {
        val strong = mode == CameoTvLiquidGlass.Mode.CONTRAST
        paint.shader = LinearGradient(0f, bounds.top.toFloat(), 0f, bounds.bottom.toFloat(),
            intArrayOf(0x00000000, if (strong) 0x70000000 else 0x33000000, if (strong) 0xD6000000.toInt() else 0x94000000.toInt()),
            floatArrayOf(0f, .46f, 1f), Shader.TileMode.CLAMP)
    }
    override fun draw(canvas: Canvas) = canvas.drawRect(bounds, paint)
    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) = Unit
    @Suppress("DEPRECATION") override fun getOpacity() = PixelFormat.TRANSLUCENT
}
