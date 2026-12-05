package dev.pov.tv

import android.app.Activity
import android.app.Dialog
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Outline
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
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
 * tvOS's InSight tab in the player: a glass sheet along the bottom with the cast as round portraits. Choosing
 * someone shows what else they are in, below; Back first closes that, then the sheet, and the video carries
 * on as it was the whole time.
 */
internal class CameoTvInsightPanel(private val activity: Activity) {
    private val scale = activity.resources.displayMetrics.widthPixels / 960f
    private fun px(value: Float) = (value * scale).roundToInt()
    private val main = Handler(Looper.getMainLooper())
    private val work = mutableListOf<Future<*>>()
    private var dialog: Dialog? = null

    val showing get() = dialog?.isShowing == true

    fun show(identity: PlaybackIdentity, pausedCast: List<CameoPersonCredit> = emptyList(),
        open: ((MediaItemData) -> Unit)? = null, closed: () -> Unit) {
        if (showing) return
        val sheet = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            tag = "cameo-tv:insight-panel"
            background = CameoTvLiquidGlass(activity.resources.displayMetrics.density, CameoTvLiquidGlass.mode(activity),
                CameoTvLiquidGlass.Kind.PANEL, radiusDp = 26f, animated = false)
            setPadding(px(26f), px(18f), px(26f), px(18f))
            clipChildren = false
            clipToPadding = false
        }
        val root = FrameLayout(activity).apply {
            background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(0xB3000000.toInt(), 0x00000000))
            clipChildren = false
        }
        root.addView(sheet, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply {
            leftMargin = px(36f); rightMargin = px(36f); bottomMargin = px(28f)
        })
        val window = Dialog(activity, android.R.style.Theme_Translucent_NoTitleBar)
        window.setContentView(root)
        window.window?.apply {
            setBackgroundDrawable(ColorDrawable(0))
            setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
            setWindowAnimations(android.R.style.Animation_InputMethod)
        }
        lateinit var back: () -> Boolean
        window.setOnKeyListener { _, code, event ->
            if (code != KeyEvent.KEYCODE_BACK) return@setOnKeyListener false
            if (event.action == KeyEvent.ACTION_UP && !back()) window.dismiss()
            true
        }
        window.setOnDismissListener {
            work.forEach { it.cancel(true) }
            work.clear()
            if (dialog === window) dialog = null
            closed()
        }
        dialog = window
        window.show()
        back = fill(sheet, identity, { dialog === window }, heading = true, pausedCast = pausedCast, open = open)
    }

    /**
     * Fills [sheet] with the cast and, once someone is chosen, what else they are in. Returns the Back step: it
     * closes the "Also with" row and returns true, or returns false when there is nothing left to close.
     */
    fun fill(sheet: LinearLayout, identity: PlaybackIdentity, alive: () -> Boolean, heading: Boolean = false,
        pausedCast: List<CameoPersonCredit> = emptyList(), open: ((MediaItemData) -> Unit)? = null): () -> Boolean {
        if (heading) sheet.addView(text("InSight", 15f, 0xD9FFFFFF.toInt(), 700), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(12f) })
        val status = text("Finding the cast\u2026", 14f, 0xB3FFFFFF.toInt(), 500)
        sheet.addView(status, LinearLayout.LayoutParams(-1, -2))
        val faces = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; clipChildren = false; clipToPadding = false }
        val facesScroll = scroller(faces)
        sheet.addView(facesScroll, LinearLayout.LayoutParams(-1, -2))
        val worksHeading = text("", 14f, 0xD9FFFFFF.toInt(), 650).apply { visibility = View.GONE }
        sheet.addView(worksHeading, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(14f); bottomMargin = px(8f) })
        val works = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; clipChildren = false; clipToPadding = false }
        val worksScroll = scroller(works).apply { visibility = View.GONE }
        sheet.addView(worksScroll, LinearLayout.LayoutParams(-1, -2))
        var chosenFace: View? = null
        val item = MediaItemData(identity.imdbId, identity.type, identity.title)
        work += pool.submit {
            val cast = runCatching { CameoCreditsApi(activity).credits(item).filter { it.role == "cast" }.take(16) }
                .getOrDefault(emptyList()).ifEmpty { pausedCast }
            main.post {
                if (!alive()) return@post
                if (cast.isEmpty()) { status.text = "No cast is listed for this title."; return@post }
                status.visibility = View.GONE
                val photoCredits = CameoPortraitCredits.action(activity, cast + pausedCast, ThemePreferences(activity).selectedCameoTv())
                if (photoCredits != null) sheet.addView(photoCredits, sheet.indexOfChild(facesScroll),
                    LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = px(6f) })
                val cells = cast.map { person ->
                    face(person) { cell ->
                        chosenFace = cell
                        worksHeading.text = "Also with ${person.name}"
                        worksHeading.visibility = View.VISIBLE
                        works.removeAllViews()
                        works.addView(text("Looking\u2026", 13f, 0xB3FFFFFF.toInt(), 500))
                        worksScroll.visibility = View.VISIBLE
                        loadWorks(person, identity, works, alive, open)
                    }.apply { if (photoCredits != null) nextFocusUpId = photoCredits.id }
                }
                cells.forEach { faces.addView(it, LinearLayout.LayoutParams(px(92f), -2).apply { marginEnd = px(6f) }) }
                cells.firstOrNull()?.requestFocus()
                CameoTvTextStyle.enlarge(sheet)
            }
        }
        return {
            if (worksScroll.visibility == View.VISIBLE) {
                worksScroll.visibility = View.GONE
                worksHeading.visibility = View.GONE
                works.removeAllViews()
                chosenFace?.requestFocus()
                true
            } else false
        }
    }

    /** Stops lookups started by [fill] for a sheet that has closed. */
    fun cancel() {
        work.forEach { it.cancel(true) }
        work.clear()
    }

    private fun loadWorks(person: CameoPersonCredit, playing: PlaybackIdentity, works: LinearLayout, alive: () -> Boolean,
        open: ((MediaItemData) -> Unit)?) {
        work += pool.submit {
            val looked = runCatching {
                val credits = CameoCreditsApi(activity)
                credits.resolve(person, playing.imdbId)?.let(credits::filmography).orEmpty()
                    .filterNot { it.imdbId == playing.imdbId }.take(24)
            }
            val titles = looked.getOrDefault(emptyList())
            // When the film database asks Cameo to wait, say that, not that nothing is listed.
            val refused = (looked.exceptionOrNull() as? dev.pov.tv.data.ApiException)?.takeIf { it.code == 429 }?.message
            main.post {
                if (!alive()) return@post
                works.removeAllViews()
                if (titles.isEmpty()) {
                    works.addView(text(refused ?: "No other titles are listed for ${person.name}.", 13f, 0xB3FFFFFF.toInt(), 500))
                    return@post
                }
                titles.forEach { title -> works.addView(poster(title, open), LinearLayout.LayoutParams(px(78f), -2).apply { marginEnd = px(10f) }) }
                CameoTvTextStyle.enlarge(works)
            }
        }
    }

    private fun face(person: CameoPersonCredit, choose: (View) -> Unit): View {
        val picture = FrameLayout(activity).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                colors = intArrayOf(0xFF8E8E93.toInt(), 0xFF5A5A5F.toInt())
            }
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) = outline.setOval(0, 0, view.width, view.height)
            }
            clipToOutline = true
        }
        picture.addView(text(CameoTvWhoIsWatching.initials(person.name), 20f, 0xFFFFFFFF.toInt(), 700).apply { gravity = Gravity.CENTER },
            FrameLayout.LayoutParams(-1, -1))
        person.portrait?.let { credited ->
            val photo = ImageView(activity).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
            picture.addView(photo, FrameLayout.LayoutParams(-1, -1))
            load(photo, credited.thumbnailUrl, 160)
        }
        val name = text(person.name, 12f, 0xF2FFFFFF.toInt(), 600).apply { gravity = Gravity.CENTER; maxLines = 2 }
        val role = text(person.character, 11f, 0x99FFFFFF.toInt(), 500).apply { gravity = Gravity.CENTER; maxLines = 1 }
        return LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            isFocusable = true
            isFocusableInTouchMode = true
            isClickable = true
            defaultFocusHighlightEnabled = false
            clipChildren = false
            clipToPadding = false
            setPadding(0, px(6f), 0, px(4f))
            tag = "cameo-tv:insight-person:${person.name}"
            contentDescription = listOf(person.name, person.character).filter(String::isNotBlank).joinToString(", ")
            addView(picture, LinearLayout.LayoutParams(px(68f), px(68f)))
            addView(name, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8f) })
            if (person.character.isNotBlank()) addView(role, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(2f) })
            setOnClickListener { choose(this) }
            setOnFocusChangeListener { _, focused ->
                val zoom = if (focused) 1.14f else 1f
                picture.animate().cancel()
                if (CameoTvGlassPreferences.motionEnabled(activity) && picture.isLaidOut)
                    picture.animate().scaleX(zoom).scaleY(zoom).translationZ(if (focused) px(8f).toFloat() else 0f).setDuration(150L).start()
                else { picture.scaleX = zoom; picture.scaleY = zoom }
                name.setTextColor(if (focused) 0xFFFFFFFF.toInt() else 0xF2FFFFFF.toInt())
                picture.foreground = if (focused) GradientDrawable().apply {
                    shape = GradientDrawable.OVAL; setStroke(px(3f).coerceAtLeast(2), 0xF2FFFFFF.toInt())
                } else null
            }
        }
    }

    /** A title someone is also in. Select opens its page; the video playing now carries on in the small player. */
    private fun poster(title: MediaItemData, open: ((MediaItemData) -> Unit)?): View {
        val art = ImageView(activity).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = GradientDrawable().apply { cornerRadius = px(8f).toFloat(); setColor(0xFF2C2C2E.toInt()) }
            clipToOutline = true
        }
        if (title.poster.startsWith("https://")) load(art, title.poster, 240)
        val caption = text(listOf(title.title, title.year).filter(String::isNotBlank).joinToString(" · "), 11f, 0xD9FFFFFF.toInt(), 550)
            .apply { maxLines = 2 }
        return LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            isFocusable = true
            isFocusableInTouchMode = true
            defaultFocusHighlightEnabled = false
            contentDescription = caption.text
            tag = "cameo-tv:insight-title:${title.imdbId}"
            if (open != null) {
                isClickable = true
                setOnClickListener { open(title) }
            }
            addView(art, LinearLayout.LayoutParams(-1, px(114f)))
            addView(caption, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(5f) })
            setOnFocusChangeListener { _, focused ->
                art.foreground = if (focused) GradientDrawable().apply {
                    cornerRadius = px(8f).toFloat(); setStroke(px(3f).coerceAtLeast(2), 0xF2FFFFFF.toInt())
                } else null
            }
        }
    }

    private fun scroller(row: LinearLayout) = HorizontalScrollView(activity).apply {
        isHorizontalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        clipChildren = false
        clipToPadding = false
        isFocusable = false
        descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        addView(row, ViewGroup.LayoutParams(-2, -2))
    }

    private fun load(view: ImageView, address: String, edge: Int) {
        pictures.get(address)?.let { view.setImageBitmap(it); return }
        work += pool.submit {
            val picture = runCatching {
                val connection = URL(address).openConnection() as HttpsURLConnection
                connection.connectTimeout = 8_000; connection.readTimeout = 8_000
                val commonsThumbnail = CameoCommonsPortraits.isThumbnailUrl(address)
                connection.instanceFollowRedirects = !commonsThumbnail && !CameoTmdbPortraits.isThumbnailUrl(address)
                if (commonsThumbnail) connection.setRequestProperty("User-Agent", CameoCommonsPortraits.userAgent)
                try {
                    val bytes = connection.inputStream.use { it.readBytes() }
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                    val sample = Integer.highestOneBit((minOf(bounds.outWidth, bounds.outHeight) / edge).coerceAtLeast(1))
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
                } finally { connection.disconnect() }
            }.getOrNull() ?: return@submit
            pictures.put(address, picture)
            main.post { if (view.isAttachedToWindow) view.setImageBitmap(picture) }
        }
    }

    private fun text(value: String, size: Float, color: Int, weight: Int) = TextView(activity).apply {
        text = value
        setTextColor(color)
        setTextSize(TypedValue.COMPLEX_UNIT_PX, px(size).toFloat())
        typeface = CameoTvPlayerChrome.typeface(activity, weight)
        includeFontPadding = false
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
    }

    private companion object {
        val pool = Executors.newFixedThreadPool(2) { task ->
            Thread({ android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND); task.run() }, "cameo-insight-panel")
                .apply { isDaemon = true }
        }
        val pictures = object : LruCache<String, Bitmap>(8 * 1024 * 1024) {
            override fun sizeOf(key: String, value: Bitmap) = value.byteCount
        }
    }
}
