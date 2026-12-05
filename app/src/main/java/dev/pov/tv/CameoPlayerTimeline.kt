package dev.pov.tv

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.media3.common.Player
import androidx.media3.ui.DefaultTimeBar
import androidx.media3.ui.TimeBar
import kotlin.math.roundToInt

/** Drawn with the controller so the scrub preview follows the same visibility as the time bar. */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
internal class CameoPlayerTimeline(
    private val host: FrameLayout,
    private val bar: DefaultTimeBar,
    /** The television rail runs edge to edge and draws its own playhead, so positions map to its full width. */
    fullWidthRail: Boolean = false,
    private val formatTime: (Long) -> String,
) : TimeBar.OnScrubListener {
    private val television = fullWidthRail
    private val previews = CameoLocalPreviewFrames(host)
    private val streamPreviews = CameoRemotePreviewFrames(host)
    private var source: Uri? = null
    /** A streamed video's address, when its scrub card may show pictures (television only). */
    private var stream: Uri? = null
    private var mediaUri: Uri? = null
    private var owner: Player? = null
    private var durationMs = 0L
    private var chapters = emptyList<PlaybackChapter>()
    private var nextChapterReadAt = 0L
    private var scrubbing = false
    private var previewBucket = -1L
    private var previewFailures = 0
    private val hideTvPreview = Runnable { clearPreview() }
    private val barLocation = IntArray(2)
    private val hostLocation = IntArray(2)
    private val startMargin = if (fullWidthRail) 0 else dp(5)
    private val previewWidth = dp(if (fullWidthRail) 192 else 164)
    private val ticks = ChapterTicks(startMargin, dp(2), dp(4), if (fullWidthRail) dp(7) else dp(4))
    private val image = ImageView(host.context).apply {
        tag = "cameo_player_seek_preview_frame"
        scaleType = ImageView.ScaleType.FIT_CENTER
        visibility = View.GONE
    }
    private val label = TextView(host.context).apply {
        textSize = 13f
        typeface = if (fullWidthRail) CameoTvPlayerChrome.typeface(host.context, 600)
            else android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        setTextColor(if (fullWidthRail) 0xFFFFFFFF.toInt() else 0xFFFFF6EC.toInt())
        gravity = Gravity.CENTER
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        setPadding(dp(8), dp(6), dp(8), dp(6))
    }
    private val popup = LinearLayout(host.context).apply {
        tag = "cameo_player_seek_preview"
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply {
            cornerRadius = dp(12).toFloat()
            // On television the picture is the preview: a bright edge around the frame, with no caption bar.
            setColor(if (fullWidthRail) 0xB3141416.toInt() else 0xF21A1819.toInt())
            setStroke(dp(if (fullWidthRail) 2 else 1), if (fullWidthRail) 0xF2FFFFFF.toInt() else 0x44FFF3E4)
        }
        elevation = dp(10).toFloat()
        clipToOutline = true
        visibility = View.GONE
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        addView(image, LinearLayout.LayoutParams(-1, dp(if (fullWidthRail) 108 else 92)))
        addView(label, LinearLayout.LayoutParams(-1, -2))
    }
    private val resizeTicks = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
        ticks.setBounds(0, 0, bar.width, bar.height)
    }

    init {
        host.addView(popup, FrameLayout.LayoutParams(previewWidth, -2, Gravity.BOTTOM or Gravity.LEFT))
        bar.overlay.add(ticks)
        bar.addOnLayoutChangeListener(resizeTicks)
        bar.addListener(this)
    }

    fun update(current: Player?, protected: Boolean) {
        val configuration = current?.currentMediaItem?.localConfiguration
        val uri = configuration?.uri
        val plain = !protected && configuration?.drmConfiguration == null && (current as? LibVlcPlayer)?.remoteOutputName == null
        val local = if (!plain) null else uri?.takeIf { CameoLocalPreviewFrames.allowsSource(it) }
        val streamed = if (!plain || !television || local != null) null else uri?.takeIf { CameoRemotePreviewFrames.allowsSource(it) }
        if (current !== owner || uri != mediaUri || local != source || streamed != stream) {
            clearPreview()
            owner = current
            mediaUri = uri
            source = local
            stream = streamed
            previewFailures = 0
            chapters = emptyList()
            nextChapterReadAt = 0L
        }
        durationMs = current?.duration?.coerceAtLeast(0L) ?: 0L
        val now = SystemClock.elapsedRealtime()
        if (current is LibVlcPlayer && current.playbackState == Player.STATE_READY &&
            chapters.isEmpty() && now >= nextChapterReadAt) {
            nextChapterReadAt = now + 10_000L
            chapters = runCatching { current.chapters().sortedBy { it.startMillis } }.getOrDefault(emptyList())
            ticks.chapterStarts = chapters.map { it.startMillis }
        }
        if (ticks.durationMs != durationMs || (chapters.isEmpty() && ticks.chapterStarts.isNotEmpty())) {
            ticks.chapterStarts = chapters.map { it.startMillis }
            ticks.durationMs = durationMs
        }
    }

    fun sceneChoices(current: Player): List<CameoSceneBrowser.Scene> =
        if (current !== owner || !current.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)) emptyList()
        else CameoSceneBrowser.points(durationMs, current.currentPosition, chapters)

    fun canReadSceneFrames(current: Player): Boolean = current === owner && source != null

    fun requestSceneFrames(
        current: Player,
        positions: List<Long>,
        result: (Long, Bitmap?) -> Unit,
    ) {
        val uri = source?.takeIf { current === owner } ?: return
        previews.request(uri, positions, dp(192)) { position, frame ->
            if (owner === current && source == uri) result(position, frame) else frame?.recycle()
        }
    }

    /**
     * Pictures at [positions] for the player's chapter cards: from a local file (up to five), or one keyframe at
     * a time from a plain stream. Positions without a picture get null.
     */
    fun requestFrames(current: Player, positions: List<Long>, width: Int, result: (Long, Bitmap?) -> Unit) {
        if (current !== owner || positions.isEmpty()) return
        source?.let { uri ->
            previews.request(uri, positions, width) { position, frame ->
                if (owner === current && source == uri) result(position, frame) else frame?.recycle()
            }
            return
        }
        val streamed = stream ?: return
        fun next(index: Int) {
            if (index >= positions.size || owner !== current || stream != streamed || scrubbing) return
            streamPreviews.request(streamed, positions[index], width) { frame ->
                result(positions[index], frame)
                if (frame != null) next(index + 1)
            }
        }
        next(0)
    }

    fun skipAt(current: Player?): CameoChapterSkipping.Segment? {
        if (current !is LibVlcPlayer || current !== owner || current.remoteOutputName != null ||
            current.playbackState != Player.STATE_READY || !current.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)) return null
        return CameoChapterSkipping.current(chapters, current.currentPosition, durationMs)
    }
    override fun onScrubStart(timeBar: TimeBar, position: Long) {
        host.removeCallbacks(hideTvPreview)
        scrubbing = true
        present(position)
    }

    override fun onScrubMove(timeBar: TimeBar, position: Long) = present(position)

    override fun onScrubStop(timeBar: TimeBar, position: Long, canceled: Boolean) {
        if (!canceled && (source != null || stream != null) && CameoDevice.isTelevision(host.context) && (popup.isShown || television)) {
            // A remote step commits quickly. Give its pending local frame time to reach the panel.
            host.removeCallbacks(hideTvPreview)
            host.postDelayed(hideTvPreview, 1_200L)
        } else clearPreview()
    }

    fun clearPreview() {
        host.removeCallbacks(hideTvPreview)
        scrubbing = false
        previews.cancel()
        streamPreviews.cancel()
        previewBucket = -1L
        image.setImageDrawable(null)
        image.visibility = View.GONE
        popup.visibility = View.GONE
    }

    fun release() {
        clearPreview()
        bar.removeListener(this)
        bar.removeOnLayoutChangeListener(resizeTicks)
        bar.overlay.remove(ticks)
        host.removeView(popup)
    }

    private fun present(position: Long) {
        if (!scrubbing || durationMs <= 0L || !bar.isShown || host.width <= 0) return
        val chapter = chapters.lastOrNull { it.startMillis <= position }
        // The television clock already sits under the playhead, so the card names only the chapter.
        label.text = if (television) chapter?.name.orEmpty()
            else listOfNotNull(formatTime(position), chapter?.name).joinToString(" · ")
        if (television) label.visibility = if (label.text.isEmpty()) View.GONE else View.VISIBLE
        bar.getLocationInWindow(barLocation)
        host.getLocationInWindow(hostLocation)
        val fraction = (position.toDouble() / durationMs).coerceIn(0.0, 1.0)
        val x = barLocation[0] - hostLocation[0] + startMargin + (fraction * (bar.width - startMargin * 2)).roundToInt()
        val width = previewWidth.coerceAtMost(host.width)
        popup.layoutParams = (popup.layoutParams as FrameLayout.LayoutParams).apply {
            this.width = width
            leftMargin = (x - width / 2).coerceIn(0, host.width - width)
            bottomMargin = host.height - (barLocation[1] - hostLocation[1]) + dp(8)
        }
        fun hasContent() = image.visibility == View.VISIBLE || label.visibility == View.VISIBLE
        popup.visibility = if (!television || hasContent()) View.VISIBLE else View.GONE
        val streamed = stream?.takeIf { source == null && previewFailures < 2 && streamPreviews.available(it) }
        if (streamed != null) {
            // A stream is read one keyframe at a time; ten-second steps keep it close to the remote.
            val bucket = position.coerceIn(0, durationMs) / 10_000L
            if (bucket == previewBucket) return
            previewBucket = bucket
            streamPreviews.request(streamed, position.coerceIn(0, (durationMs - 1).coerceAtLeast(0)), previewWidth) { frame ->
                if (!bar.isShown || stream != streamed) frame?.recycle()
                else {
                    previewFailures = if (frame == null) previewFailures + 1 else 0
                    if (frame != null) {
                        image.setImageBitmap(frame)
                        image.visibility = View.VISIBLE
                    }
                    popup.visibility = if (hasContent()) View.VISIBLE else View.GONE
                }
            }
            return
        }
        val uri = source?.takeIf { previewFailures < 2 } ?: return
        val bucket = position.coerceIn(0, durationMs) / 2_500L
        if (bucket == previewBucket) return
        previewBucket = bucket
        // A television card keeps its last frame until the next one is decoded, so it never blinks empty.
        if (!television) {
            image.setImageDrawable(null)
            image.visibility = View.GONE
        }
        previews.request(uri, listOf(position.coerceIn(0, (durationMs - 1).coerceAtLeast(0))), previewWidth) { _, frame ->
            if (!scrubbing || !bar.isShown) {
                frame?.recycle()
            } else {
                previewFailures = if (frame == null) previewFailures + 1 else 0
                image.setImageBitmap(frame)
                image.visibility = if (frame == null) View.GONE else View.VISIBLE
                if (television) popup.visibility = if (hasContent()) View.VISIBLE else View.GONE
            }
        }
    }

    private fun dp(value: Int) = (value * host.resources.displayMetrics.density).roundToInt().coerceAtLeast(1)

    private class ChapterTicks(
        private val inset: Int, private val lineWidth: Int, private val lineHeight: Int, private val lift: Int,
    ) : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xD9FFE8BD.toInt()
            strokeWidth = lineWidth.toFloat()
            strokeCap = Paint.Cap.ROUND
        }
        var chapterStarts = emptyList<Long>()
            set(value) { field = value; invalidateSelf() }
        var durationMs = 0L
            set(value) { field = value; invalidateSelf() }

        override fun draw(canvas: Canvas) {
            if (durationMs <= 0 || bounds.width() <= inset * 2) return
            val y = bounds.exactCenterY() - lift
            chapterStarts.forEach { start ->
                if (start in 1 until durationMs) {
                    val x = inset + (bounds.width() - inset * 2) * (start.toFloat() / durationMs)
                    canvas.drawLine(x, y - lineHeight, x, y, paint)
                }
            }
        }
        override fun setAlpha(alpha: Int) { paint.alpha = alpha }
        override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
        @Suppress("DEPRECATION")
        override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

}
