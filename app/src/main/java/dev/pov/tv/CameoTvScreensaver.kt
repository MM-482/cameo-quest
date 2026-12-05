package dev.pov.tv

import android.animation.ValueAnimator
import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import dev.pov.tv.data.MediaItemData
import kotlin.math.roundToInt

/**
 * tvOS's screensaver, from the viewer's own library: full-screen artwork from Continue Watching and the
 * watchlist drifts slowly and dissolves into the next picture, with the title's logo and the time. OK opens
 * the title on screen; any other button returns to where the viewer was.
 */
internal class CameoTvScreensaver(
    private val activity: Activity,
    private val font: (Int) -> Typeface,
    private val loadImage: (ImageView, String) -> Unit,
) {
    private val scale = activity.resources.displayMetrics.widthPixels / 960f
    private fun px(value: Float) = (value * scale).roundToInt()
    private val main = Handler(Looper.getMainLooper())
    private var dialog: Dialog? = null
    private var index = 0
    private var front = 0
    private var drift: ValueAnimator? = null

    val showing get() = dialog?.isShowing == true

    fun show(items: List<MediaItemData>, open: (MediaItemData, ImageView) -> Unit) {
        val slides = items.filter { it.background.startsWith("https://") }.distinctBy { it.type to it.imdbId }.take(30)
        if (slides.isEmpty() || showing || activity.isFinishing || activity.isDestroyed) return
        index = 0
        front = 0
        val root = FrameLayout(activity).apply {
            setBackgroundColor(Color.BLACK)
            tag = "cameo-tv:screensaver"
            keepScreenOn = false
        }
        val pictures = List(2) {
            ImageView(activity).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                alpha = 0f
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
        }
        pictures.forEach { root.addView(it, FrameLayout.LayoutParams(-1, -1)) }
        root.addView(View(activity).apply {
            background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP,
                intArrayOf(0xB3000000.toInt(), 0x33000000, Color.TRANSPARENT))
        }, FrameLayout.LayoutParams(-1, px(220f), Gravity.BOTTOM))
        val name = text("", 30f, 700).apply { maxLines = 2 }
        val logoBox = CameoTvTitleLogo(activity, name).apply { tag = "cameo-tv:screensaver-logo" }
        root.addView(logoBox, FrameLayout.LayoutParams(px(380f), px(96f), Gravity.BOTTOM or Gravity.START).apply {
            marginStart = px(56f); bottomMargin = px(64f)
        })
        val hint = text("Press OK to open", 13f, 600).apply { alpha = .72f }
        root.addView(hint, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply {
            marginStart = px(56f); bottomMargin = px(38f)
        })
        val clock = text("", 26f, 600).apply { alpha = .92f }
        root.addView(clock, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply {
            marginEnd = px(56f); topMargin = px(34f)
        })
        val timeFormat = android.text.format.DateFormat.getTimeFormat(activity)
        val tick = object : Runnable {
            override fun run() {
                clock.text = timeFormat.format(java.util.Date())
                main.postDelayed(this, 15_000L)
            }
        }
        fun present(slide: MediaItemData) {
            val incoming = pictures[1 - front]
            val outgoing = pictures[front]
            front = 1 - front
            incoming.setImageDrawable(null)
            incoming.setTag(R.id.cameo_artwork_request, null)
            loadImage(incoming, slide.background)
            logoBox.show(slide.title, slide.imdbId, loadImage)
            val motion = CameoTvGlassPreferences.motionEnabled(activity)
            incoming.animate().cancel(); outgoing.animate().cancel()
            if (motion) {
                incoming.alpha = 0f
                incoming.animate().alpha(1f).setDuration(1_600L).start()
                outgoing.animate().alpha(0f).setDuration(1_600L).start()
            } else { incoming.alpha = 1f; outgoing.alpha = 0f }
            // A slow pan and push-in, as the aerials drift.
            drift?.cancel()
            drift = if (!motion) null else ValueAnimator.ofFloat(0f, 1f).apply {
                duration = SLIDE_MS + 1_600L
                interpolator = LinearInterpolator()
                val towardRight = index % 2 == 0
                addUpdateListener {
                    val value = it.animatedValue as Float
                    val zoom = 1.06f + .06f * value
                    incoming.scaleX = zoom; incoming.scaleY = zoom
                    incoming.translationX = incoming.width * .025f * (if (towardRight) value - .5f else .5f - value)
                }
                start()
            }
        }
        val advance = object : Runnable {
            override fun run() {
                present(slides[index % slides.size])
                index++
                if (slides.size > 1) main.postDelayed(this, SLIDE_MS)
            }
        }
        val window = Dialog(activity, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        window.setContentView(root)
        window.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.BLACK))
            setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
            setWindowAnimations(android.R.style.Animation_Dialog)
        }
        window.setOnKeyListener { _, code, event ->
            if (event.action != KeyEvent.ACTION_UP) return@setOnKeyListener true
            val current = slides[(index - 1).coerceAtLeast(0) % slides.size]
            val art = pictures[front]
            window.dismiss()
            if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER) open(current, art)
            true
        }
        window.setOnDismissListener {
            main.removeCallbacks(advance)
            main.removeCallbacks(tick)
            drift?.cancel(); drift = null
            if (dialog === window) dialog = null
        }
        dialog = window
        window.show()
        main.post(tick)
        main.post(advance)
    }

    fun dismiss() { dialog?.dismiss() }

    private fun text(value: String, size: Float, weight: Int) = TextView(activity).apply {
        text = value
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_PX, CameoTvTextStyle.size(px(size).toFloat()))
        typeface = font(weight)
        includeFontPadding = false
        setShadowLayer(px(8f).toFloat(), 0f, px(2f).toFloat(), 0x99000000.toInt())
        ellipsize = android.text.TextUtils.TruncateAt.END
    }

    companion object {
        const val SLIDE_MS = 9_000L
    }
}
