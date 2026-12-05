package dev.pov.tv

import android.annotation.SuppressLint
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ImageView
import dev.pov.tv.data.MediaItemData

/**
 * The Apple TV app's hero trailer: after the viewer has rested on the Home hero for a few seconds, the title's
 * official trailer plays silently over its artwork. Any move of the remote, a dialog, or leaving Home stops it at
 * once and frees the player, so browsing never pays for it. Reduced motion keeps the artwork still instead.
 */
internal class CameoTvHeroTrailer(
    private val art: ImageView,
    private val find: (MediaItemData, (String?) -> Unit) -> Unit,
    private val playing: (Boolean) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private var waiting: Runnable? = null
    private var target: MediaItemData? = null
    private var web: WebView? = null
    private val focusWatch = ViewTreeObserver.OnWindowFocusChangeListener { focused -> if (!focused) cancel() }

    init {
        art.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) = view.viewTreeObserver.addOnWindowFocusChangeListener(focusWatch)
            override fun onViewDetachedFromWindow(view: View) {
                view.viewTreeObserver.takeIf { it.isAlive }?.removeOnWindowFocusChangeListener(focusWatch)
                cancel()
            }
        })
        if (art.isAttachedToWindow) art.viewTreeObserver.addOnWindowFocusChangeListener(focusWatch)
    }

    /** The hero holds focus on [item]: its trailer starts if the remote stays still for [START_DELAY_MS]. */
    fun arm(item: MediaItemData) {
        cancel()
        if (!item.imdbId.matches(Regex("tt[0-9]{5,12}")) || !CameoTvGlassPreferences.motionEnabled(art.context)) return
        target = item
        waiting = Runnable {
            waiting = null
            find(item) { clip -> if (target === item && clip != null && art.isAttachedToWindow && art.hasWindowFocus()) play(clip) }
        }.also { main.postDelayed(it, START_DELAY_MS) }
    }

    fun cancel() {
        waiting?.let(main::removeCallbacks)
        waiting = null
        target = null
        stop()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun play(id: String) {
        val host = art.parent as? FrameLayout ?: return
        if (web != null || !id.matches(Regex("[A-Za-z0-9_-]{11}"))) return
        val base = "https://${art.context.packageName}/"
        val view = WebView(art.context).apply {
            tag = "cameo-tv:hero-trailer"
            isFocusable = false
            isFocusableInTouchMode = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            setBackgroundColor(Color.BLACK)
            alpha = 0f
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                allowFileAccess = false
                allowContentAccess = false
                mediaPlaybackRequiresUserGesture = false
                setSupportMultipleWindows(false)
                javaScriptCanOpenWindowsAutomatically = false
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            }
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = request.isForMainFrame
                override fun onPageFinished(view: WebView, url: String) {
                    // The player needs a moment to draw its first picture; the artwork stays until then.
                    main.postDelayed({
                        if (web === view) {
                            view.animate().alpha(1f).setDuration(700L).start()
                            playing(true)
                        }
                    }, FADE_IN_DELAY_MS)
                }
            }
        }
        // The video covers the artwork's frame (cropping like the artwork does), under the frame's shading.
        val page = """<!DOCTYPE html><html><head><meta name="viewport" content="width=device-width,initial-scale=1"></head>
            <body style="margin:0;background:#000;overflow:hidden">
            <iframe src="https://www.youtube-nocookie.com/embed/${id}?autoplay=1&mute=1&controls=0&playsinline=1&rel=0&modestbranding=1&iv_load_policy=3&cc_load_policy=0&disablekb=1&fs=0&loop=1&playlist=${id}"
            allow="autoplay" frameborder="0" style="position:absolute;top:50%;left:50%;width:177.78vh;height:100vh;min-width:100vw;min-height:56.25vw;transform:translate(-50%,-50%);border:0;pointer-events:none"></iframe>
            </body></html>"""
        host.addView(view, host.indexOfChild(art) + 1, FrameLayout.LayoutParams(-1, -1))
        web = view
        view.loadDataWithBaseURL(base, page, "text/html", "utf-8", null)
    }

    private fun stop() {
        val current = web ?: return
        web = null
        playing(false)
        current.animate().cancel()
        fun release() {
            (current.parent as? ViewGroup)?.removeView(current)
            current.stopLoading()
            current.loadUrl("about:blank")
            current.destroy()
        }
        if (current.alpha > 0f && current.isAttachedToWindow) current.animate().alpha(0f).setDuration(160L).withEndAction { release() }.start()
        else release()
    }

    companion object {
        const val START_DELAY_MS = 6_000L
        const val FADE_IN_DELAY_MS = 2_200L
    }
}
