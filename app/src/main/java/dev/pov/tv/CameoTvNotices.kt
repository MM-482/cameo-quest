package dev.pov.tv

import android.animation.ValueAnimator
import android.app.Activity
import android.app.Application
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityManager
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.util.WeakHashMap
import kotlin.math.roundToInt

/** A transient part of the current Cameo window; it never opens a window or takes remote focus. */
internal object CameoTvNotices {
    internal const val TAG = "cameo-tv:notice"
    private val active = WeakHashMap<Activity, Notice>()
    private val background = WeakHashMap<Activity, Boolean>()
    private val registered = WeakHashMap<Application, Boolean>()

    private class Notice(val host: FrameLayout, val surface: LinearLayout, val label: TextView) {
        var timeout: Runnable? = null
        var announcement: Runnable? = null
        fun cancelPending() {
            timeout?.let(surface::removeCallbacks)
            announcement?.let(surface::removeCallbacks)
            timeout = null
            announcement = null
            surface.animate().cancel()
            surface.animate().withEndAction(null)
        }
    }

    fun show(activity: Activity, message: CharSequence, long: Boolean) {
        val content = message.toString().trim()
        if (content.isEmpty()) return
        activity.runOnUiThread {
            if (activity.isFinishing || activity.isDestroyed || background[activity] == true) return@runOnUiThread
            register(activity.application)
            val host = activity.window?.decorView as? FrameLayout ?: return@runOnUiThread
            val previous = active[activity]
            val current = previous?.takeIf { it.host === host && it.surface.parent === host }
            if (current == null && previous != null) remove(activity, previous)
            val notice = current ?: create(activity, host).also { active[activity] = it }
            notice.cancelPending()
            notice.label.text = content
            notice.surface.contentDescription = content
            notice.surface.alpha = if (current == null && ValueAnimator.areAnimatorsEnabled()) 0f else 1f
            notice.surface.translationY = if (current == null && ValueAnimator.areAnimatorsEnabled()) px(activity, 6).toFloat() else 0f
            if (current == null) host.addView(notice.surface, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
                leftMargin = px(activity, 48)
                rightMargin = px(activity, 48)
                @Suppress("DEPRECATION")
                val inset = host.rootWindowInsets?.systemWindowInsetBottom ?: 0
                bottomMargin = maxOf(px(activity, 48), inset + px(activity, 20))
            })
            if (ValueAnimator.areAnimatorsEnabled()) notice.surface.animate().alpha(1f).translationY(0f)
                .setDuration(150L).setInterpolator(DecelerateInterpolator()).start()
            else { notice.surface.alpha = 1f; notice.surface.translationY = 0f }
            notice.announcement = Runnable {
                if (active[activity] === notice && notice.surface.isAttachedToWindow) {
                    @Suppress("DEPRECATION")
                    notice.surface.announceForAccessibility(content)
                }
            }.also { notice.surface.post(it) }
            notice.timeout = Runnable { hide(activity, notice, animate = true) }.also {
                notice.surface.postDelayed(it, timeout(activity, long))
            }
        }
    }

    private fun create(activity: Activity, host: FrameLayout): Notice {
        val surface = LinearLayout(activity).apply {
            tag = TAG
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(activity, 18), px(activity, 14), px(activity, 20), px(activity, 14))
            background = GradientDrawable().apply {
                setColor(0xF22A251F.toInt())
                cornerRadius = px(activity, 16).toFloat()
                setStroke(px(activity, 1).coerceAtLeast(1), 0x887D7061.toInt())
            }
            elevation = px(activity, 8).toFloat()
            isFocusable = false
            isFocusableInTouchMode = false
            isClickable = false
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        }
        surface.addView(CameoMotion.mark(activity).apply { tag = "cameo-tv:notice-mark" },
            LinearLayout.LayoutParams(px(activity, 24), px(activity, 24)).apply { marginEnd = px(activity, 12) })
        val label = TextView(activity).apply {
            tag = "cameo-tv:notice-message"
            setTextColor(0xFFF5F5F7.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_PX, px(activity, 15).toFloat())
            typeface = runCatching { Typeface.Builder(activity.assets, "fonts/Inter-Variable.ttf").setWeight(550).build() }
                .getOrElse { Typeface.create("sans-serif-medium", Typeface.NORMAL) }
            includeFontPadding = false
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = minOf(px(activity, 520), activity.resources.displayMetrics.widthPixels - px(activity, 176)).coerceAtLeast(px(activity, 120))
            setLineSpacing(px(activity, 3).toFloat(), 1f)
            isFocusable = false
            isClickable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        surface.addView(label, LinearLayout.LayoutParams(-2, -2))
        val notice = Notice(host, surface, label)
        surface.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) = Unit
            override fun onViewDetachedFromWindow(view: View) {
                if (active[activity] === notice) active.remove(activity)
                notice.cancelPending()
            }
        })
        return notice
    }

    private fun hide(activity: Activity, notice: Notice, animate: Boolean) {
        if (active[activity] !== notice) return
        notice.cancelPending()
        if (animate && notice.surface.isAttachedToWindow && ValueAnimator.areAnimatorsEnabled()) {
            notice.surface.animate().alpha(0f).translationY(px(activity, 4).toFloat()).setDuration(140L)
                .setInterpolator(DecelerateInterpolator()).withEndAction { remove(activity, notice) }.start()
        } else remove(activity, notice)
    }

    private fun remove(activity: Activity, notice: Notice) {
        if (active[activity] !== notice) return
        active.remove(activity)
        notice.cancelPending()
        notice.host.removeView(notice.surface)
    }

    private fun timeout(activity: Activity, long: Boolean): Long {
        val standard = if (long) 3500 else 2000
        val manager = activity.getSystemService(AccessibilityManager::class.java)
        return if (Build.VERSION.SDK_INT >= 29 && manager != null)
            manager.getRecommendedTimeoutMillis(standard, AccessibilityManager.FLAG_CONTENT_TEXT).toLong()
        else standard.toLong()
    }

    private fun px(activity: Activity, value: Int) = (value * activity.resources.displayMetrics.widthPixels / 960f).roundToInt().coerceAtLeast(1)

    private fun register(application: Application) {
        if (registered.put(application, true) != null) return
        application.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityResumed(activity: Activity) { background.remove(activity) }
            override fun onActivityPaused(activity: Activity) {
                background[activity] = true
                active[activity]?.let { hide(activity, it, animate = false) }
            }
            override fun onActivityStopped(activity: Activity) { active[activity]?.let { hide(activity, it, animate = false) } }
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) {
                active[activity]?.let { hide(activity, it, animate = false) }
                background.remove(activity)
            }
        })
    }
}
