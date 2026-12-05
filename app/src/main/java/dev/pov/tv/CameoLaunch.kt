package dev.pov.tv

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.TargetApi
import android.app.Activity
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Build
import android.view.View
import android.view.ViewTreeObserver
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import kotlin.math.min

internal object CameoLaunch {
    private const val DURATION_MS = 1_600L

    fun show(activity: Activity, root: FrameLayout) {
        if (!ValueAnimator.areAnimatorsEnabled()) return
        val surface = LaunchSurface(activity)
        // Use the window content, so a phone theme's safe-area padding cannot frame the reveal.
        val windowContent = activity.findViewById<View>(android.R.id.content) as? FrameLayout ?: root
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) takeOverSystemSplash(activity, windowContent, surface)
        else windowContent.addView(surface, FrameLayout.LayoutParams(-1, -1))
    }

    fun dismiss(activity: Activity): Boolean {
        val surface = activity.findViewById<View>(android.R.id.content)
            ?.findViewWithTag<LaunchSurface>("cameo:splash") ?: return false
        surface.dismiss()
        return true
    }

    @TargetApi(Build.VERSION_CODES.S)
    private fun takeOverSystemSplash(activity: Activity, root: FrameLayout, surface: LaunchSurface) {
        val splashScreen = activity.splashScreen
        splashScreen.setOnExitAnimationListener { system ->
            splashScreen.clearOnExitAnimationListener()
            // Begin only after this window is allowed to replace Android's starting surface.
            if (root.isAttachedToWindow && !activity.isFinishing && !activity.isDestroyed) {
                root.addView(surface, FrameLayout.LayoutParams(-1, -1))
            }
            system.remove()
        }
    }

    private class LaunchSurface(activity: Activity) : View(activity) {
        private val sound = CameoStartupSound.prepare(activity)
        private val face = BitmapFactory.decodeResource(resources, R.drawable.cameo_launch_face)
        private val facePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val rimPaints = intArrayOf(
            0xFF502C17.toInt(), 0xFF663C20.toInt(), 0xFF7A4923.toInt(),
            0xFF935B2B.toInt(), 0xFFAC7136.toInt(), 0xFFCB914D.toInt(),
        ).map { color ->
            Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                colorFilter = PorterDuffColorFilter(color, PorterDuff.Mode.SRC_IN)
            }
        }
        private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val wordPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFFE8BF.toInt()
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_ATOP)
        }
        private val sheenTransform = Matrix()
        private val mark = RectF()
        private val layer = RectF()
        private var sheen: LinearGradient? = null
        private var markHeight = 0f
        private var elapsed = 0f
        private var transition: ValueAnimator? = null
        private var drawObserver: ViewTreeObserver? = null
        private val timeout = Runnable(::dismiss)
        private val firstDraw = ViewTreeObserver.OnPreDrawListener {
            stopWatchingForFirstDraw()
            startAnimation()
            true
        }

        private fun startAnimation() {
            if (!ValueAnimator.areAnimatorsEnabled()) {
                dismiss()
                return
            }
            sound?.play()
            postDelayed(timeout, DURATION_MS + 350)
            transition = ValueAnimator.ofFloat(0f, DURATION_MS.toFloat()).apply {
                duration = DURATION_MS
                interpolator = LinearInterpolator()
                addUpdateListener { animation ->
                    elapsed = animation.animatedValue as Float
                    alpha = 1f - smooth(1_320f, DURATION_MS.toFloat(), elapsed)
                    invalidate()
                }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) = dismiss()
                })
                start()
            }
        }

        init {
            tag = "cameo:splash"
            isClickable = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            setOnClickListener { dismiss() }
        }

        fun dismiss() { (parent as? FrameLayout)?.removeView(this) }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            drawObserver = viewTreeObserver.also { it.addOnPreDrawListener(firstDraw) }
        }

        private fun stopWatchingForFirstDraw() {
            drawObserver?.takeIf { it.isAlive }?.removeOnPreDrawListener(firstDraw)
            drawObserver = null
        }

        override fun onDetachedFromWindow() {
            stopWatchingForFirstDraw()
            removeCallbacks(timeout)
            transition?.removeAllListeners()
            transition?.cancel()
            transition = null
            sound?.close()
            super.onDetachedFromWindow()
        }

        override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
            super.onSizeChanged(width, height, oldWidth, oldHeight)
            val unit = resources.displayMetrics.density
            val shortSide = min(width, height).toFloat().coerceAtLeast(1f)
            markHeight = (shortSide * .43f).coerceAtMost(186f * unit)
            val cx = width * .5f
            haloPaint.shader = RadialGradient(cx, height * .44f, shortSide * .72f,
                intArrayOf(0x75673520, 0x353D210F, Color.TRANSPARENT), floatArrayOf(0f, .48f, 1f), Shader.TileMode.CLAMP)
            linePaint.shader = LinearGradient(cx - markHeight * 1.8f, 0f, cx + markHeight * 1.8f, 0f,
                intArrayOf(Color.TRANSPARENT, 0x99DBA25B.toInt(), Color.TRANSPARENT), null, Shader.TileMode.CLAMP)
            sheen = LinearGradient(-markHeight * .28f, 0f, markHeight * .24f, -markHeight * .35f,
                intArrayOf(Color.TRANSPARENT, 0xC4FFF1CA.toInt(), Color.TRANSPARENT),
                floatArrayOf(0f, .47f, 1f), Shader.TileMode.CLAMP).also { sheenPaint.shader = it }
        }

        override fun onDraw(canvas: Canvas) {
            canvas.drawColor(0xFF101014.toInt())
            val cx = width * .5f
            val cy = height * .5f - markHeight * .20f
            val markWidth = markHeight * face.width / face.height
            mark.set(cx - markWidth / 2f, cy - markHeight / 2f, cx + markWidth / 2f, cy + markHeight / 2f)
            val illuminated = smooth(35f, 620f, elapsed)
            haloPaint.alpha = (226f * illuminated).toInt()
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), haloPaint)

            // The mark stays planted. A single reflection reveals its beveled edge.
            val depth = markHeight * .044f
            for (index in rimPaints.indices) {
                val offset = depth * (rimPaints.size - index) / rimPaints.size
                canvas.save()
                canvas.translate(offset * .48f, offset)
                canvas.drawBitmap(face, null, mark, rimPaints[index])
                canvas.restore()
            }
            facePaint.alpha = (167f + 88f * illuminated).toInt()
            if (elapsed in 85f..720f && sheen != null) {
                layer.set(mark)
                val offscreen = canvas.saveLayer(layer, null)
                canvas.drawBitmap(face, null, mark, facePaint)
                val sweepX = cx - markWidth + 2f * markWidth * smooth(85f, 720f, elapsed)
                sheenTransform.setTranslate(sweepX, cy)
                sheen?.setLocalMatrix(sheenTransform)
                sheenPaint.alpha = (205f * smooth(85f, 190f, elapsed) *
                    (1f - smooth(610f, 720f, elapsed))).toInt()
                canvas.drawRect(mark, sheenPaint)
                canvas.restoreToCount(offscreen)
            } else canvas.drawBitmap(face, null, mark, facePaint)

            val wordProgress = smooth(240f, 630f, elapsed)
            val titleY = cy + markHeight * .82f
            linePaint.alpha = (118f * wordProgress).toInt()
            canvas.drawRect(cx - markHeight * 1.8f, titleY + markHeight * .14f, cx + markHeight * 1.8f,
                titleY + markHeight * .147f, linePaint)
            wordPaint.alpha = (255f * wordProgress).toInt()
            wordPaint.textSize = markHeight * .157f
            drawWordmark(canvas, cx, titleY, markHeight * .056f)
        }

        private fun drawWordmark(canvas: Canvas, center: Float, baseline: Float, spacing: Float) {
            val name = "CAMEO"
            var x = center - (wordPaint.measureText(name) + spacing * (name.length - 1)) / 2f
            for (index in name.indices) {
                canvas.drawText(name, index, index + 1, x, baseline, wordPaint)
                x += wordPaint.measureText(name, index, index + 1) + spacing
            }
        }

        private fun smooth(start: Float, end: Float, p: Float): Float {
            val t = ((p - start) / (end - start)).coerceIn(0f, 1f)
            return t * t * (3f - 2f * t)
        }
    }
}
