package dev.pov.tv

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.media3.common.Player
import kotlin.math.abs
import kotlin.math.roundToInt

/** A remote moves a preview cursor; only activating it commits a seek. */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
internal class CameoSceneBrowser(
    private val activity: Activity,
    private val timeline: CameoPlayerTimeline,
    private val clock: (Long) -> String,
    private val design: CameoDesign,
) {
    data class Scene(val time: Long, val chapter: String?)
    class Cursor(val scenes: List<Scene>, position: Long) {
        var index = scenes.indices.minByOrNull { abs(scenes[it].time - position) } ?: 0
            private set
        val current get() = scenes[index]
        fun move(delta: Int): Boolean {
            val next = (index + delta).coerceIn(0, scenes.lastIndex)
            if (next == index) return false
            index = next
            return true
        }
    }

    private data class Tile(val host: LinearLayout, val frame: ImageView?, val heading: TextView, val chapter: TextView)
    private val frames = android.util.LruCache<Long, Bitmap>(9)

    fun show(player: Player, onSeek: (Long) -> Unit, onDismiss: () -> Unit): FullscreenPlayerOptionDialog? {
        val points = timeline.sceneChoices(player)
        if (points.isEmpty()) return null
        val cursor = Cursor(points, player.currentPosition)
        val canReadFrames = timeline.canReadSceneFrames(player)
        val hasChapters = points.any { it.chapter != null }
        val dialog = FullscreenPlayerOptionDialog(activity)
        val strip = LinearLayout(activity).apply {
            isFocusableInTouchMode = true
            defaultFocusHighlightEnabled = false
            gravity = Gravity.CENTER
            tag = "cameo_scene_filmstrip"
        }
        val density = activity.resources.displayMetrics.density
        val glassMode = CameoTvLiquidGlass.mode(activity)
        val title = text("Scenes", 15f, Color.WHITE, true)
        val hint = text("Left and right to browse · Select to jump", 12f, 0xD1FFFFFF.toInt())
        val caption = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(15), dp(8), dp(15), dp(8))
            background = CameoTvLiquidGlass(density, glassMode, animated = false)
            addView(title, LinearLayout.LayoutParams(-2, -2))
            addView(hint, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(14) })
        }
        val progress = object : View(activity) {
            private val inset = dp(4).toFloat()
            private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                strokeCap = Paint.Cap.ROUND
                strokeWidth = dp(2).toFloat()
            }
            override fun onDraw(canvas: Canvas) {
                val end = (width - inset).coerceAtLeast(inset)
                val fraction = (cursor.current.time.toDouble() / points.last().time.coerceAtLeast(1L)).toFloat()
                val marker = inset + (end - inset) * fraction
                val center = height / 2f
                paint.strokeWidth = dp(4).toFloat()
                paint.color = 0xA6000000.toInt()
                canvas.drawLine(inset, center, end, center, paint)
                paint.strokeWidth = dp(2).toFloat()
                paint.color = 0x73FFFFFF
                canvas.drawLine(inset, center, end, center, paint)
                paint.color = Color.WHITE
                canvas.drawLine(inset, center, marker, center, paint)
                canvas.drawCircle(marker, center, inset, paint)
            }
        }.apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
        val pane = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(7), dp(5), dp(7), dp(5))
            addView(caption, LinearLayout.LayoutParams(-2, -2).apply { bottomMargin = dp(6) })
            addView(progress, LinearLayout.LayoutParams(-1, dp(12)).apply { bottomMargin = dp(7) })
            addView(strip, LinearLayout.LayoutParams(-1, -2))
        }
        val tiles = (0..4).map { index ->
            val frame = if (canReadFrames) ImageView(activity).apply {
                tag = "cameo_scene_frame_$index"
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = shape(Color.TRANSPARENT, Color.TRANSPARENT)
                clipToOutline = true
                visibility = View.GONE
            } else null
            val time = text("", 14f, Color.WHITE, true).apply { setShadowLayer(0f, 0f, 0f, 0) }
            val chapter = text("", 12f, 0xD1FFFFFF.toInt())
            val tile = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dp(3), dp(3), dp(3), dp(3))
                frame?.let { addView(it, LinearLayout.LayoutParams(-1, dp(67))) }
                time.setPadding(dp(12), dp(5), dp(12), dp(5))
                addView(time, LinearLayout.LayoutParams(-2, -2).apply { if (frame != null) topMargin = dp(5) })
                if (hasChapters) {
                    addView(chapter, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(3) })
                }
            }
            strip.addView(tile, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(3); marginEnd = dp(3) })
            Tile(tile, frame, time, chapter)
        }

        var revision = 0
        val missingFrames = mutableSetOf<Long>()
        fun refreshFrame(index: Int, position: Long?) {
            val frame = tiles[index].frame ?: return
            val bitmap = position?.let(frames::get)
            frame.setImageBitmap(bitmap)
            frame.visibility = when {
                bitmap != null -> View.VISIBLE
                frames.size() > 0 -> View.INVISIBLE
                else -> View.GONE
            }
            frame.foreground = if (index == 2 && bitmap != null) GradientDrawable().apply {
                cornerRadius = dp(13).toFloat()
                setColor(Color.TRANSPARENT)
                setStroke(dp(2), Color.WHITE)
            } else null
            tiles[index].heading.layoutParams = (tiles[index].heading.layoutParams as LinearLayout.LayoutParams).apply {
                topMargin = if (frames.size() > 0) dp(5) else 0
            }
        }
        fun render() {
            val stamp = ++revision
            timeline.clearPreview()
            tiles.forEachIndexed { index, tile ->
                val point = cursor.scenes.getOrNull(cursor.index + index - 2)
                tile.host.visibility = if (point == null) View.INVISIBLE else View.VISIBLE
                // The scene under the cursor is the lit one, as focus is everywhere else on television.
                tile.heading.background = if (index == 2) shape(0xFFF5F5F7.toInt(), Color.WHITE)
                    else CameoTvLiquidGlass(density, glassMode, animated = false)
                tile.heading.setTextColor(if (index == 2) CameoTvLiquidGlass.LIT_INK else CameoTvLiquidGlass.INK)
                refreshFrame(index, point?.time)
                tile.heading.text = point?.let { clock(it.time) }.orEmpty()
                tile.chapter.text = point?.chapter.orEmpty()
            }
            val selected = cursor.current
            strip.contentDescription = listOfNotNull("Scene", clock(selected.time), selected.chapter).joinToString(", ")
            progress.invalidate()
            if (!canReadFrames) return
            val missing = listOf(0, -1, 1, -2, 2).mapNotNull { cursor.scenes.getOrNull(cursor.index + it)?.time }
                .filter { frames.get(it) == null && it !in missingFrames }
            if (missing.isNotEmpty()) timeline.requestSceneFrames(player, missing) { time, bitmap ->
                if (stamp != revision || !dialog.isShowing || dialog.blocksRefresh) {
                    bitmap?.recycle()
                } else if (bitmap == null) {
                    missingFrames += time
                } else {
                    val firstFrame = frames.size() == 0
                    frames.put(time, bitmap)
                    if (firstFrame) {
                        tiles.indices.forEach { index -> refreshFrame(index, cursor.scenes.getOrNull(cursor.index + index - 2)?.time) }
                    } else {
                        val index = cursor.scenes.indexOfFirst { it.time == time } - cursor.index + 2
                        if (index in tiles.indices) refreshFrame(index, time)
                    }
                }
            }
        }
        var confirmKey = KeyEvent.KEYCODE_UNKNOWN
        strip.setOnKeyListener { _, key, event ->
            when (key) {
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (event.action == KeyEvent.ACTION_DOWN &&
                        cursor.move(if (key == KeyEvent.KEYCODE_DPAD_LEFT) -1 else 1)) render()
                    true
                }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                    if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) confirmKey = key
                    if (event.action == KeyEvent.ACTION_UP && confirmKey == key) {
                        confirmKey = KeyEvent.KEYCODE_UNKNOWN
                        if (!event.isCanceled) dialog.select { onSeek(cursor.current.time) }
                    }
                    true
                }
                else -> false
            }
        }
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setWindowAnimations(0)
            setGravity(Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
            attributes = attributes.apply { y = dp(52) - dialog.travel }
            @Suppress("DEPRECATION")
            decorView.systemUiVisibility = activity.window.decorView.systemUiVisibility
        }
        dialog.setOnDismissListener {
            revision++
            timeline.clearPreview()
            frames.evictAll()
            onDismiss()
        }
        dialog.present(pane, continuing = false)
        dialog.show()
        dialog.window?.setLayout(minOf(dp(650), activity.resources.displayMetrics.widthPixels - dp(60)).coerceAtLeast(1), -2)
        strip.requestFocus()
        render()
        return dialog
    }

    private fun text(value: String, size: Float, tint: Int, bold: Boolean = false) = TextView(activity).apply {
        text = value
        textSize = size
        setTextColor(tint)
        if (!CameoTvGlassPreferences.highContrast(activity)) setShadowLayer(dp(2).toFloat(), 0f, dp(1).toFloat(), Color.BLACK)
        typeface = CameoTvPlayerChrome.typeface(activity, if (bold) 650 else 500)
        includeFontPadding = false
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

    private fun shape(color: Int, edge: Int) = GradientDrawable().apply {
        cornerRadius = dp(13).toFloat()
        setColor(color)
        if (edge != Color.TRANSPARENT) setStroke(dp(1), edge)
    }

    private fun dp(value: Int) = (value * activity.resources.displayMetrics.density).roundToInt().coerceAtLeast(1)

    companion object {
        fun points(duration: Long, at: Long, chapters: List<PlaybackChapter>): List<Scene> {
            if (duration <= 0) return emptyList()
            val last = (duration - 1_000L).coerceAtLeast(0)
            val step = maxOf(10_000L, ((duration / 120L + 4_999L) / 5_000L) * 5_000L)
            val known = chapters.filter { it.startMillis in 0..last }.take(100).sortedBy { it.startMillis }
            return ((0L..last step step).take(121) + known.map { it.startMillis } + at.coerceIn(0, last) + last)
                .distinct().sorted().map { position ->
                    Scene(position, known.lastOrNull { it.startMillis <= position }?.name)
                }
        }
    }
}
