package dev.pov.tv

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.view.Window
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.pov.tv.data.Net
import org.json.JSONObject
import java.util.Locale

/** Only exact catalog trailer IDs from recognized rights-holder channels are offered. */
internal object CameoTrailerPreview {
    data class Clip(val id: String, val title: String)
    private val idPattern = Regex("[A-Za-z0-9_-]{11}")
    private val trailerMarker = Regex("trailer|bande.annonce|予告|트레일러|трейлер", RegexOption.IGNORE_CASE)
    private val publishers = setOf(
        "warnerbros", "wbd", "warnerbrosentertainment", "universalpictures", "paramountpictures",
        "sonypictures", "20thcenturystudios", "disney", "disneyplus", "pixar", "marvel",
        "netflix", "primevideo", "apple", "appletv", "hbomax", "hbo", "gameofthrones",
        "amc", "hulu", "peacock", "paramountplus", "a24", "focusfeatures", "lionsgate",
        "searchlightpictures", "neonrated", "mubi", "crunchyroll", "crunchyrollcollection",
        "tohoanimation", "kadokawaanime", "aniplex", "shonenjump", "vizmedia", "toei-animation",
    )

    fun find(ids: List<String>, lookup: (String) -> JSONObject = { Net.json(it) }): Clip? =
        ids.filter(idPattern::matches).distinct().take(5).firstNotNullOfOrNull { id ->
            val watch = "https://www.youtube.com/watch?v=$id"
            val result = runCatching { lookup("https://www.youtube.com/oembed?format=json&url=${Net.encode(watch)}") }.getOrNull()
            result?.let { verified(id, it) }
        }

    internal fun verified(id: String, data: JSONObject): Clip? {
        if (!idPattern.matches(id)) return null
        val title = data.optString("title").trim().take(160)
        if (!trailerMarker.containsMatchIn(title)) return null
        val author = Uri.parse(data.optString("author_url"))
        val path = author.pathSegments
        if (author.scheme != "https" || author.host != "www.youtube.com" || author.userInfo != null ||
            path.size != 1 || !path[0].startsWith("@") ||
            path[0].drop(1).lowercase(Locale.ROOT) !in publishers) return null
        return Clip(id, title)
    }

    @Suppress("SetJavaScriptEnabled")
    fun show(activity: Activity, theme: ThemeSpec, title: String, clip: Clip, opener: View?) {
        if (!idPattern.matches(clip.id) || activity.isDestroyed || activity.isFinishing) return
        val ui = ConceptUi(activity, theme)
        val style = CameoTvControlStyle(ui, theme.palette)
        val dialog = Dialog(activity)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val embedHost = "www.youtube-nocookie.com"
        val path = "/embed/${clip.id}"
        val loading = ui.text("Loading trailer…", 16, theme.palette.text)
        val web = WebView(activity).apply {
            tag = "cameo-tv:official-trailer"
            setBackgroundColor(Color.BLACK)
            isFocusable = true
            isFocusableInTouchMode = true
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                allowFileAccess = false
                allowContentAccess = false
                setSupportMultipleWindows(false)
                javaScriptCanOpenWindowsAutomatically = false
                mediaPlaybackRequiresUserGesture = false
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            }
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                    request.isForMainFrame && (request.url.scheme != "https" || request.url.host != embedHost ||
                        request.url.path != path)

                override fun onPageFinished(view: WebView, url: String) {
                    if (url.startsWith("https://$embedHost$path")) loading.visibility = View.GONE
                }

                override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                    if (request.isForMainFrame) {
                        loading.text = "Trailer unavailable. Press Back to return."
                        loading.visibility = View.VISIBLE
                    }
                }
            }
        }
        val header = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(ui.text(title, 22, theme.palette.text, true).apply { maxLines = 1 },
                LinearLayout.LayoutParams(0, -2, 1f))
            addView(TextView(activity).apply {
                text = "Close"
                gravity = Gravity.CENTER
                isFocusable = true
                isFocusableInTouchMode = true
                setTextColor(style.labelColors())
                background = style.buttonSurface(14)
                setOnClickListener { dialog.dismiss() }
            }, LinearLayout.LayoutParams(ui.px(94), ui.px(40)))
        }
        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = ui.rounded(theme.palette.background, 20)
            setPadding(ui.px(15), ui.px(10), ui.px(15), ui.px(15))
            addView(header, LinearLayout.LayoutParams(-1, ui.px(49)))
            addView(FrameLayout(activity).apply {
                addView(web, FrameLayout.LayoutParams(-1, -1))
                addView(loading, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
            }, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        dialog.setContentView(container)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        val player = InAppPlaybackSession.currentPlayer
        val wasPlaying = player?.playWhenReady == true
        if (wasPlaying) player?.pause()
        dialog.setOnDismissListener {
            (web.parent as? FrameLayout)?.removeView(web)
            web.stopLoading()
            web.destroy()
            if (wasPlaying && InAppPlaybackSession.currentPlayer === player) player?.play()
            opener?.post { if (opener.isAttachedToWindow && opener.isShown && !activity.isFinishing) opener.requestFocus() }
        }
        CameoSpatial.pointerFocus(dialog)
        dialog.show()
        val width = activity.resources.displayMetrics.widthPixels
        val height = activity.resources.displayMetrics.heightPixels
        val preparedWidth = (width * .83f).toInt()
        dialog.window?.setLayout(preparedWidth, minOf((height * .88f).toInt(), preparedWidth * 9 / 16 + ui.px(54)))
        web.requestFocus()
        web.loadUrl("https://$embedHost$path?autoplay=1&playsinline=1&rel=0", mapOf("Referer" to "https://${activity.packageName}/"))
    }
}
