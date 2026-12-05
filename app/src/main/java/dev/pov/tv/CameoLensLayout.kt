package dev.pov.tv

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.os.Build
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import android.widget.LinearLayout
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * A row or column of options whose selection is one piece of glass, as on iOS 26 and 27. At rest it is the plate
 * Apple's design kit draws under the chosen option. When the choice changes, or while a finger slides a page, the
 * plate glides between the options and rises into clear glass that enlarges and bends what is under it; then it
 * settles flat again. Every bar that shows a choice uses this: the tab bar, the rail, the bar across the top and
 * the segmented controls.
 */
internal open class CameoLensLayout(context: Context) : LinearLayout(context) {
    /** The layout draws the selection itself, as one plate that can stand between two options. */
    var glassSelection = false
        private set
    /** Where the plate stands, counted in options from the first; 1.5 is half way from the second to the third. */
    var position = 0f
        private set
    /** 0 while the plate rests, 1 while it is being moved. */
    var lift = 0f
        private set
    /** Whether any option is chosen; with none the plate is not drawn. */
    var chosen = true
        private set
    /** Called for every option with how far the plate stands on it, from 0 to 1, so it can take the chosen look. */
    var ink: ((index: Int, near: Float) -> Unit)? = null
    private var plate = 0
    /** How far inside an option's bounds the resting plate stands, in pixels: across the row, and along it. */
    private var restAcross = 0f
    private var restAlong = 0f
    /** How far the raised plate grows past an option's bounds, in pixels; it never leaves the layout. */
    private var rise = 0f
    private var goal = 0
    private var settling: ValueAnimator? = null
    /**
     * A finger may pick the selection up: pressed on the bar and moved along it, it carries the plate as a lens, and
     * the option it is let go on is chosen, as on iOS 26 and 27.
     */
    var carries = false
    /** True while a finger carries the plate. */
    var carrying = false
        private set
    /** Told which option a carried plate was let go on, before that option is pressed. */
    var onCarried: ((Int) -> Unit)? = null
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var downAlong = 0f
    private var downAcross = 0f
    private var carryHome = -1
    private var carryFrom = 0f
    private var carryAt = 0f
    private var carryLift = 0f
    private var pickup: ValueAnimator? = null
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private var lens: RuntimeShader? = if (Build.VERSION.SDK_INT >= 33) lensShader() else null

    /**
     * Turns the glass selection on: [color] is the resting plate; it stands [insetAcross] points inside an option
     * on the sides that face the bar's long edges and [insetAlong] on the sides that face its neighbours; raised,
     * it grows [grow] points past the option.
     */
    fun glassPlate(color: Int, insetAcross: Float = 0f, insetAlong: Float = 0f, grow: Float = 3f) {
        val density = resources.displayMetrics.density
        plate = color
        restAcross = insetAcross * density
        restAlong = insetAlong * density
        rise = grow * density
        glassSelection = true
        applyInk()
        invalidate()
    }

    /**
     * Puts the plate on option [index], or takes it away for a negative one. Animated, it glides there, rising into
     * a lens on the way and settling flat.
     */
    fun select(index: Int, animate: Boolean) {
        if (index < 0) {
            settling?.cancel()
            settling = null
            chosen = false
            lift = 0f
            refresh()
            return
        }
        // Asked again for where it is already going, it keeps going.
        if (settling != null && goal == index && chosen) return
        settling?.cancel()
        settling = null
        goal = index
        val target = index.toFloat()
        val glides = animate && chosen && isLaidOut && ValueAnimator.areAnimatorsEnabled() && (target != position || lift > 0f)
        chosen = true
        if (!glides) {
            place(target, 0f)
            return
        }
        val from = position
        val raised = lift
        settling = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = if (from == target) SETTLE_MS else GLIDE_MS
            interpolator = LinearInterpolator()
            addUpdateListener { step ->
                val time = step.animatedFraction
                if (from == target) place(target, raised * (1f - smooth(time)))
                else {
                    // It rises into the lens as it sets off, travels as one, and settles flat as it arrives.
                    val up = smooth(time / .2f)
                    val down = 1f - smooth((time - .6f) / .4f)
                    place(from + (target - from) * TRAVEL.getInterpolation(time), maxOf(raised * (1f - time), minOf(up, down)))
                }
                if (time >= 1f) settling = null
            }
            start()
        }
    }

    /** While a finger slides a page: the plate stands [fraction] of the way from option [from] to [to], raised. */
    fun slide(from: Int, to: Int, fraction: Float) {
        if (from < 0 || to < 0) return
        settling?.cancel()
        settling = null
        chosen = true
        goal = to
        place(from + (to - from) * fraction.coerceIn(0f, 1f), if (from == to) lift else 1f)
    }

    /** Stands the plate on option [index] as a raised lens, for a bar that takes over from one a finger let go of. */
    fun raise(index: Int) {
        if (index < 0) return
        settling?.cancel()
        settling = null
        chosen = true
        goal = index
        place(index.toFloat(), 1f)
    }

    private fun along(event: MotionEvent) = if (orientation == HORIZONTAL) event.x else event.y
    private fun across(event: MotionEvent) = if (orientation == HORIZONTAL) event.y else event.x

    /** Where a point along the bar stands, counted in options: on an option's middle it is that option's number. */
    private fun optionAt(along: Float): Float {
        val count = childCount
        if (count == 0) return 0f
        fun middle(index: Int) = getChildAt(index).let { if (orientation == HORIZONTAL) (it.left + it.right) / 2f else (it.top + it.bottom) / 2f }
        for (index in 0 until count - 1) {
            val a = middle(index)
            val b = middle(index + 1)
            if (a == b) continue
            val part = (along - a) / (b - a)
            if (part in 0f..1f) return index + part
        }
        // Past either end it stays on the nearer end's option.
        return if (abs(along - middle(0)) <= abs(along - middle(count - 1))) 0f else (count - 1).toFloat()
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        if (!carries || !glassSelection) return super.onInterceptTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downAlong = along(event)
                downAcross = across(event)
                if (carrying) drop(choose = false)
            }
            MotionEvent.ACTION_MOVE -> if (!carrying) {
                val moved = abs(along(event) - downAlong)
                if (moved > slop && moved > abs(across(event) - downAcross)) pickUp(event)
            }
        }
        return carrying
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!carrying) return super.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                carryAt = optionAt(along(event))
                carry()
            }
            MotionEvent.ACTION_UP -> drop(choose = true)
            MotionEvent.ACTION_CANCEL -> drop(choose = false)
        }
        return true
    }

    private fun pickUp(event: MotionEvent) {
        carrying = true
        parent?.requestDisallowInterceptTouchEvent(true)
        settling?.cancel()
        settling = null
        carryHome = if (chosen) goal else -1
        carryAt = optionAt(along(event))
        carryFrom = if (chosen) position else carryAt
        carryLift = lift
        chosen = true
        // The plate comes to the finger and rises into the lens in a moment, then stays under the finger.
        pickup = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 160L
            addUpdateListener { if (carrying) carry() }
            start()
        }
        carry()
    }

    private fun carry() {
        val arrived = pickup?.animatedFraction ?: 1f
        place(carryFrom + (carryAt - carryFrom) * arrived, carryLift + (1f - carryLift) * arrived)
    }

    private fun drop(choose: Boolean) {
        carrying = false
        pickup?.cancel()
        pickup = null
        val index = if (choose) carryAt.roundToInt().coerceIn(0, childCount - 1) else carryHome
        if (index < 0) { select(-1, animate = false); return }
        select(index, animate = true)
        if (choose && index != carryHome) {
            onCarried?.invoke(index)
            getChildAt(index)?.performClick()
        }
    }

    private fun place(at: Float, height: Float) {
        position = at
        lift = height.coerceIn(0f, 1f)
        refresh()
    }

    private fun refresh() {
        applyInk()
        refreshLens()
        invalidate()
    }

    private fun applyInk() {
        val paint = ink ?: return
        for (index in 0 until childCount) paint(index, if (chosen) (1f - abs(position - index)).coerceIn(0f, 1f) else 0f)
    }

    /** Where the plate stands now: left, top, right, bottom; null while nothing is chosen. */
    internal fun plateBounds(): FloatArray? {
        if (!glassSelection || !chosen || childCount == 0 || width == 0 || height == 0) return null
        val at = position.coerceIn(0f, (childCount - 1).toFloat())
        val first = getChildAt(at.toInt())
        val second = getChildAt(minOf(at.toInt() + 1, childCount - 1))
        val part = at - at.toInt()
        // Between two options the plate is as far along, and as large, as it is on its way from one to the other.
        // Resting, it stands inside the option; raised, it grows past it, but never out of the bar.
        val row = orientation == HORIZONTAL
        val sideways = rise * lift - (if (row) restAlong else restAcross) * (1f - lift)
        val upright = rise * lift - (if (row) restAcross else restAlong) * (1f - lift)
        return floatArrayOf(
            (first.left + (second.left - first.left) * part - sideways).coerceAtLeast(0f),
            (first.top + (second.top - first.top) * part - upright).coerceAtLeast(0f),
            (first.right + (second.right - first.right) * part + sideways).coerceAtMost(width.toFloat()),
            (first.bottom + (second.bottom - first.bottom) * part + upright).coerceAtMost(height.toFloat()))
    }

    private fun refreshLens() {
        val shader = lens ?: return
        if (Build.VERSION.SDK_INT < 33) return
        val bounds = plateBounds()
        // At rest the plate is as the kit draws it, flat. Raised, it is a lens: it enlarges what is under it and
        // bends it at its rim.
        if (bounds == null || lift <= .001f) { setRenderEffect(null); return }
        val density = resources.displayMetrics.density
        shader.setFloatUniform("center", (bounds[0] + bounds[2]) / 2f, (bounds[1] + bounds[3]) / 2f)
        shader.setFloatUniform("halfSize", (bounds[2] - bounds[0]) / 2f, (bounds[3] - bounds[1]) / 2f)
        shader.setFloatUniform("zoom", 1f + (ZOOM - 1f) * lift)
        shader.setFloatUniform("bend", 5f * lift * density)
        // A device that cannot make the effect keeps the plate without the lens.
        runCatching { setRenderEffect(RenderEffect.createRuntimeShaderEffect(shader, "content")) }.onFailure {
            lens = null
            android.util.Log.w("CameoLens", "The lens effect is not available: $it")
        }
    }

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        super.onSizeChanged(width, height, oldWidth, oldHeight)
        refreshLens()
    }

    override fun dispatchDraw(canvas: Canvas) {
        val bounds = plateBounds()
        if (bounds != null) {
            val radius = minOf(bounds[2] - bounds[0], bounds[3] - bounds[1]) / 2f
            // At rest the kit's plate; raised into a lens it turns to clear glass whose rim catches the light.
            fill.color = blend(plate, 0x24FFFFFF, lift)
            canvas.drawRoundRect(bounds[0], bounds[1], bounds[2], bounds[3], radius, radius, fill)
            val stroke = resources.displayMetrics.density
            rim.strokeWidth = stroke
            rim.color = ((0x70 * lift).toInt() shl 24) or 0xFFFFFF
            canvas.drawRoundRect(bounds[0] + stroke / 2, bounds[1] + stroke / 2, bounds[2] - stroke / 2, bounds[3] - stroke / 2,
                radius, radius, rim)
        }
        super.dispatchDraw(canvas)
    }

    companion object {
        /** How long the plate takes from one option to another, and to settle where it stands. */
        const val GLIDE_MS = 420L
        const val SETTLE_MS = 240L
        /** How much the raised lens enlarges what is under its middle. */
        const val ZOOM = 1.22f
        private val TRAVEL = PathInterpolator(.25f, .1f, .2f, 1f)

        private fun smooth(value: Float): Float {
            val x = value.coerceIn(0f, 1f)
            return x * x * (3f - 2f * x)
        }

        /**
         * The lens, compiled. Android reads a picture under a shader as `content.eval(point)`; a few early builds
         * of Android 13 only know the older `sample(content, point)`, so that spelling is tried second.
         */
        @androidx.annotation.RequiresApi(33)
        internal fun lensShader(): RuntimeShader? =
            runCatching { RuntimeShader(LENS) }.getOrNull()
                ?: runCatching { RuntimeShader(LENS.replace("content.eval(", "sample(content, ")) }
                    .onFailure { android.util.Log.w("CameoLens", "The lens shader did not compile: ${it.message}") }
                    .getOrNull()

        /** A colour [amount] of the way from one to another, every channel alike. */
        fun blend(from: Int, to: Int, amount: Float): Int {
            fun part(shift: Int): Int {
                val a = (from ushr shift) and 0xFF
                val b = (to ushr shift) and 0xFF
                return ((a + (b - a) * amount).roundToInt() and 0xFF) shl shift
            }
            return part(24) or part(16) or part(8) or part(0)
        }

        /**
         * The lens: inside the plate's capsule what is drawn under it is enlarged about the capsule's centre, as
         * under a dome of glass; near the rim it is bent a little and the rim itself catches the light.
         */
        internal const val LENS = """
            uniform shader content;
            uniform float2 center;
            uniform float2 halfSize;
            uniform float zoom;
            uniform float bend;
            float capsule(float2 p) {
                float r = min(halfSize.x, halfSize.y);
                float2 q = abs(p) - halfSize + float2(r);
                return length(max(q, float2(0.0))) + min(max(q.x, q.y), 0.0) - r;
            }
            half4 main(float2 xy) {
                float2 p = xy - center;
                float d = capsule(p);
                if (d > 0.0) { return content.eval(xy); }
                float r = min(halfSize.x, halfSize.y);
                // 0 in the middle of the glass, 1 at its rim.
                float rim = clamp(1.0 + d / r, 0.0, 1.0);
                // A dome: the middle is enlarged, and towards the rim the picture closes up until, at the rim
                // itself, it meets what lies outside. Nothing is taken from beyond the glass.
                float2 source = center + p * mix(1.0 / zoom, 1.0, rim * rim * rim);
                float2 e = float2(1.0, 0.0);
                float2 normal = float2(capsule(p + e.xy) - capsule(p - e.xy), capsule(p + e.yx) - capsule(p - e.yx));
                float size = length(normal);
                if (size > 0.0001) { normal = normal / size; } else { normal = float2(0.0); }
                // Thick glass: a little inside the rim the picture is taken from further in.
                source -= normal * bend * 6.0 * pow(rim, 6.0) * (1.0 - rim);
                half4 color = content.eval(source);
                // The rim catches the light, most where it faces up.
                float light = pow(rim, 10.0) * (zoom - 1.0) * (0.55 - 0.45 * normal.y);
                return min(color + half4(light), half4(1.0));
            }
        """
    }
}
