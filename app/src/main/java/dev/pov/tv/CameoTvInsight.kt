package dev.pov.tv

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Outline
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import dev.pov.tv.data.MediaItemData
import dev.pov.tv.data.PlaybackIdentity
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.Future
import javax.net.ssl.HttpsURLConnection
import kotlin.math.roundToInt

/**
 * tvOS's InSight while paused: a glass strip with the title's cast, faces and names, in the top-left corner.
 * It appears a moment after the pause, leaves as soon as playback resumes, and only uses public Wikidata
 * relations for the exact IMDb title (CameoCreditsApi). Nothing is shown when no cast is known.
 */
internal class CameoTvInsight(private val root: FrameLayout) {
    private val context: Context = root.context
    private val scale = context.resources.displayMetrics.widthPixels / 960f
    private fun px(value: Float) = (value * scale).roundToInt()
    private val main = Handler(Looper.getMainLooper())
    private var strip: View? = null
    private var shownFor = ""
    private var shownCast = emptyList<CameoPersonCredit>()
    private var wantedFor = ""
    private var pending: Runnable? = null
    private val work = mutableListOf<Future<*>>()

    /** The interactive InSight panel can show credits for the exact photos used in this strip. */
    fun displayedCast(identity: PlaybackIdentity): List<CameoPersonCredit> =
        if (shownFor == "${identity.type}:${identity.imdbId}") shownCast else emptyList()

    /** Call whenever play or pause may have changed. */
    fun update(paused: Boolean, identity: PlaybackIdentity?) {
        val key = identity?.takeIf { it.catalogNamespace.isBlank() && it.imdbId.matches(IMDB) && it.type in setOf("movie", "series") }
            ?.let { "${it.type}:${it.imdbId}" }.orEmpty()
        if (!paused || key.isEmpty()) {
            wantedFor = ""
            pending?.let(main::removeCallbacks)
            pending = null
            hide()
            return
        }
        if (wantedFor == key) return
        wantedFor = key
        val chosen = requireNotNull(identity)
        pending?.let(main::removeCallbacks)
        pending = Runnable { load(chosen, key) }.also { main.postDelayed(it, 1_200L) }
    }

    private fun load(identity: PlaybackIdentity, key: String) {
        cached.get(key)?.let { show(it, key); return }
        work += pool.submit {
            val cast = runCatching {
                CameoCreditsApi(context).credits(MediaItemData(identity.imdbId, identity.type, identity.title))
                    .filter { it.role == "cast" }.take(8)
            }.getOrDefault(emptyList())
            cached.put(key, cast)
            main.post { if (wantedFor == key) show(cast, key) }
        }
    }

    private fun show(cast: List<CameoPersonCredit>, key: String) {
        if (cast.isEmpty() || wantedFor != key) return
        if (shownFor == key && strip != null) return
        hide()
        shownFor = key
        shownCast = cast
        val footnote = "Photo credits in InSight".takeIf { cast.any { person -> person.portrait != null } }
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = CameoTvLiquidGlass(context.resources.displayMetrics.density, CameoTvLiquidGlass.mode(context),
                CameoTvLiquidGlass.Kind.PANEL, radiusDp = 22f, animated = false)
            setPadding(px(18f), px(12f), px(18f), px(14f))
            tag = "cameo-tv:insight"
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            contentDescription = listOfNotNull("Cast: " + cast.joinToString(", ") { it.name }, footnote).joinToString(". ")
            alpha = 0f
        }
        panel.addView(text("Cast", 13f, 0xB3FFFFFF.toInt(), 650), LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = px(9f) })
        val faces = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        cast.forEachIndexed { index, person ->
            val column = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
            }
            val face = FrameLayout(context).apply {
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    colors = intArrayOf(0xFF8E8E93.toInt(), 0xFF5A5A5F.toInt())
                }
                outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: Outline) = outline.setOval(0, 0, view.width, view.height)
                }
                clipToOutline = true
            }
            face.addView(text(CameoTvWhoIsWatching.initials(person.name), 17f, 0xFFFFFFFF.toInt(), 700).apply {
                gravity = Gravity.CENTER
            }, FrameLayout.LayoutParams(-1, -1))
            person.portrait?.let { credited ->
                val photo = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
                face.addView(photo, FrameLayout.LayoutParams(-1, -1))
                portrait(photo, credited.thumbnailUrl)
            }
            column.addView(face, LinearLayout.LayoutParams(px(54f), px(54f)))
            column.addView(text(person.name, 11.5f, 0xF2FFFFFF.toInt(), 600).apply {
                gravity = Gravity.CENTER
                maxLines = 2
            }, LinearLayout.LayoutParams(px(76f), -2).apply { topMargin = px(7f) })
            faces.addView(column, LinearLayout.LayoutParams(-2, -2).apply { if (index > 0) marginStart = px(8f) })
        }
        // The row's own width: a vertical LinearLayout's default for a child is its own width, which in this card
        // is the footnote's, and that squeezed everyone after the first face into a sliver (seen 2026-12-06).
        panel.addView(faces, LinearLayout.LayoutParams(-2, -2))
        if (footnote != null) panel.addView(text(footnote, 11.5f, 0xD9FFFFFF.toInt(), 500).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = px(8f) })
        root.addView(panel, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply {
            topMargin = px(28f)
            marginStart = px(48f)
        })
        strip = panel
        if (CameoTvGlassPreferences.motionEnabled(context)) panel.animate().alpha(1f).setDuration(220L).start() else panel.alpha = 1f
    }

    private fun portrait(view: ImageView, address: String) {
        portraits.get(address)?.let { view.setImageBitmap(it); return }
        work += pool.submit {
            val picture = runCatching {
                val connection = URL(address).openConnection() as HttpsURLConnection
                connection.connectTimeout = 8_000; connection.readTimeout = 8_000
                connection.instanceFollowRedirects = false
                if (CameoCommonsPortraits.isThumbnailUrl(address)) {
                    connection.setRequestProperty("User-Agent", CameoCommonsPortraits.userAgent)
                }
                try {
                    val bytes = connection.inputStream.use { it.readBytes() }
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                    val sample = Integer.highestOneBit((minOf(bounds.outWidth, bounds.outHeight) / 128).coerceAtLeast(1))
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
                        ?.let(CameoPortraitCrop::square)
                } finally { connection.disconnect() }
            }.getOrNull() ?: return@submit
            portraits.put(address, picture)
            main.post { if (view.isAttachedToWindow) view.setImageBitmap(picture) }
        }
    }

    private fun hide() {
        val current = strip ?: return
        strip = null
        shownFor = ""
        shownCast = emptyList()
        current.animate().cancel()
        if (CameoTvGlassPreferences.motionEnabled(context) && current.isAttachedToWindow) {
            current.animate().alpha(0f).setDuration(140L).withEndAction { (current.parent as? FrameLayout)?.removeView(current) }.start()
        } else (current.parent as? FrameLayout)?.removeView(current)
    }

    fun release() {
        pending?.let(main::removeCallbacks)
        pending = null
        work.forEach { it.cancel(true) }
        work.clear()
        wantedFor = ""
        hide()
    }

    private fun text(value: String, size: Float, color: Int, weight: Int) = TextView(context).apply {
        text = value
        setTextColor(color)
        setTextSize(TypedValue.COMPLEX_UNIT_PX, px(size).toFloat())
        typeface = CameoTvPlayerChrome.typeface(context, weight)
        includeFontPadding = false
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
        setShadowLayer(px(3f).toFloat(), 0f, px(1f).toFloat(), 0x80000000.toInt())
    }

    private companion object {
        val IMDB = Regex("tt[0-9]{5,12}")
        val pool = Executors.newFixedThreadPool(2) { task ->
            Thread({ android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND); task.run() }, "cameo-insight")
                .apply { isDaemon = true }
        }
        val cached = LruCache<String, List<CameoPersonCredit>>(24)
        val portraits = object : LruCache<String, Bitmap>(6 * 1024 * 1024) {
            override fun sizeOf(key: String, value: Bitmap) = value.byteCount
        }
    }
}
