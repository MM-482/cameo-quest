package dev.pov.tv

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import java.io.ByteArrayOutputStream
import java.net.URI
import java.util.concurrent.Executors
import java.util.concurrent.Future
import javax.net.ssl.HttpsURLConnection
import kotlin.math.roundToInt

/** A fresh opening covers the shutter; fullscreen/mini handoffs keep their existing picture. */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
internal class CameoPlaybackOpening(
    private val view: PlayerView,
    private val television: Boolean = false,
    private val onOpened: () -> Unit = {},
    /** True while the opening covers the screen on television, so the player keeps its controls out of the way. */
    private val onCovering: (Boolean) -> Unit = {},
    private val ownsOutput: () -> Boolean,
) {
    private val host = view.findViewById<FrameLayout>(androidx.media3.ui.R.id.exo_overlay)
    private val poster = ImageView(view.context).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        background = GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(0xFF17191C.toInt()) }
        clipToOutline = true
        visibility = View.GONE
    }
    private val title = label(24, 0xFFFFF6EC.toInt(), bold = true)
    private val stage = if (television) CameoPlaybackArtworkStage(view.context) else null
    private val content = LinearLayout(view.context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = if (television) Gravity.START else Gravity.CENTER
        setPadding(dp(if (television) 48 else 24), 0, dp(24), dp(if (television) 42 else 0))
        if (!television) addView(poster, LinearLayout.LayoutParams(dp(128), dp(192)).apply { bottomMargin = dp(14) })
        addView(title, LinearLayout.LayoutParams(-1, -2))
        addView(label(14, 0xFFC8CED4.toInt(), bold = false).apply { text = "Opening video…" },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(5) })
    }
    private val cover = FrameLayout(view.context).apply {
        tag = "cameo_playback_opening"
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
            intArrayOf(0xFF171C23.toInt(), 0xFF090A0C.toInt(), 0xFF0D0D10.toInt()))
        visibility = View.GONE
        stage?.let { addView(it, FrameLayout.LayoutParams(-1, -1)) }
        if (television) addView(View(context).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0x14000000, 0x10000000, 0xDF000000.toInt()))
        }, FrameLayout.LayoutParams(-1, -1))
        addView(content, FrameLayout.LayoutParams(-1, -2, if (television) Gravity.BOTTOM else Gravity.CENTER))
    }
    private val artworkWorker = Executors.newSingleThreadExecutor { task ->
        Thread(task, "Cameo opening artwork").apply { isDaemon = true }
    }
    private var artworkWork: Future<*>? = null
    private var artworkUrl = ""
    private var artwork: Bitmap? = null
    private var version = 0
    private var active = false
    private var watched: Player? = null
    private var baseline = -1L
    private var fadePosted = false
    private var animateOpeningDock = false
    private val frameListener = object : Player.Listener {
        override fun onRenderedFirstFrame() {
            val current = watched ?: return
            if (active && current === view.player && ownsOutput()) finishAfterComposition(current)
        }
    }

    init { host.addView(cover, FrameLayout.LayoutParams(-1, -1)) }

    fun begin(name: String, address: String, current: Player? = null, seed: CameoPlaybackArtwork.Seed? = null) {
        stopWatching()
        cover.animate().cancel()
        active = true
        fadePosted = false
        version++
        title.text = name.ifBlank { "Now playing" }
        cover.alpha = 1f
        cover.visibility = View.VISIBLE
        if (television) onCovering(true)
        if (artworkUrl != address) {
            artworkWork?.cancel(true)
            artwork = null
            artworkUrl = address
        }
        animateOpeningDock = television && current == null && (seed != null || address.isNotBlank())
        if (seed != null && stage != null) stage.show(seed.bitmap, seed.position) else setArtwork(artwork)
        // The picture carried over from the page can be a small card's; on television the full-size background
        // is still fetched and takes its place as soon as it arrives.
        val sharperWanted = television && seed != null && seed.bitmap.width < SHARP_WIDTH
        if ((seed == null || sharperWanted) && artwork == null && address.isNotBlank()) {
            artworkWork?.cancel(true)
            val request = version
            artworkWork = artworkWorker.submit {
                val bitmap = readArtwork(address) ?: return@submit
                cover.post {
                    if (request == version && active && cover.isAttachedToWindow) {
                        artwork = bitmap
                        setArtwork(bitmap)
                    }
                }
            }
        }
        watch(current)
    }

    fun watch(current: Player?) {
        if (!active || current === watched) return
        stopWatching()
        watched = current
        baseline = frames(current)
        current?.addListener(frameListener)
    }

    fun update(current: Player?) {
        if (!active || current == null) return
        watch(current)
        if (current !== view.player || !ownsOutput()) return
        val route = current as? LibVlcPlayer
        val knownAudioOnly = current.isPlaying && current.currentTracks.groups.isNotEmpty() &&
            current.currentTracks.groups.any { it.type == C.TRACK_TYPE_AUDIO && it.isSelected } &&
            current.currentTracks.groups.none { it.type == C.TRACK_TYPE_VIDEO }
        if (knownAudioOnly || route?.remoteOutputName != null ||
            frames(current) > baseline && frames(current) > 0 &&
            current.videoSize.width > 0 && (route == null || route.startupOutputReady)) {
            finishAfterComposition(current)
        }
    }

    fun stopWatching() {
        watched?.removeListener(frameListener)
        watched = null
    }

    fun hide() {
        active = false
        version++
        fadePosted = false
        artworkWork?.cancel(true)
        stopWatching()
        cover.animate().cancel()
        cover.visibility = View.GONE
        cover.alpha = 1f
        stage?.clear()
        animateOpeningDock = false
        if (television) onCovering(false)
    }

    fun release() {
        hide()
        artworkWorker.shutdownNow()
        poster.setImageDrawable(null)
        artwork = null
        host.removeView(cover)
    }

    private fun finishAfterComposition(current: Player) {
        if (fadePosted) return
        fadePosted = true
        val request = version
        cover.postOnAnimation {
            if (request != version) return@postOnAnimation
            fadePosted = false
            if (!active || current !== view.player || !ownsOutput()) return@postOnAnimation
            active = false
            artworkWork?.cancel(true)
            stopWatching()
            val finish = {
                if (request == version) {
                    cover.visibility = View.GONE
                    stage?.clear()
                    if (television) onCovering(false)
                    if (animateOpeningDock) onOpened()
                    animateOpeningDock = false
                }
            }
            val motion = if (television) CameoTvGlassPreferences.motionEnabled(view.context) else ValueAnimator.areAnimatorsEnabled()
            if (motion) cover.animate().alpha(0f).setDuration(160L).setInterpolator(DecelerateInterpolator())
                .withEndAction(finish).start()
            else finish()
        }
    }

    private fun setArtwork(bitmap: Bitmap?) {
        if (stage != null) {
            if (bitmap == null) stage.clear() else stage.show(bitmap)
            return
        }
        poster.setImageBitmap(bitmap)
        poster.visibility = if (bitmap == null) View.GONE else View.VISIBLE
        if (bitmap != null) {
            val landscape = bitmap.width > bitmap.height
            poster.layoutParams = poster.layoutParams.apply {
                width = dp(if (landscape) 224 else 128)
                height = dp(if (landscape) 126 else 192)
            }
        }
    }

    private fun label(size: Int, tint: Int, bold: Boolean) = TextView(view.context).apply {
        textSize = size.toFloat()
        gravity = if (television) Gravity.START else Gravity.CENTER
        setTextColor(tint)
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        includeFontPadding = false
        typeface = Typeface.create(if (bold) "sans-serif-medium" else "sans-serif", Typeface.NORMAL)
    }

    private fun dp(value: Int) = (value * view.resources.displayMetrics.density).roundToInt().coerceAtLeast(1)

    private companion object {
        fun frames(player: Player?): Long = when (player) {
            is LibVlcPlayer -> player.renderedOutputFrames
            is ExoPlayer -> player.videoDecoderCounters?.renderedOutputBufferCount?.toLong() ?: -1L
            else -> -1L
        }

        fun readArtwork(address: String): Bitmap? = runCatching {
            val uri = URI(address)
            if (uri.scheme != "https" || uri.host.isNullOrBlank() || uri.userInfo != null || address.length > 2_048) return null
            val connection = uri.toURL().openConnection() as HttpsURLConnection
            val bytes = try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 5_000
                connection.readTimeout = 6_000
                if (connection.responseCode != 200 || connection.contentLength > MAX_BYTES) return null
                connection.inputStream.use { stream ->
                    val data = ByteArrayOutputStream()
                    val block = ByteArray(16_384)
                    while (!Thread.currentThread().isInterrupted) {
                        val count = stream.read(block)
                        if (count < 0) break
                        if (data.size() + count > MAX_BYTES) return null
                        data.write(block, 0, count)
                    }
                    data.toByteArray()
                }
            } finally { connection.disconnect() }
            val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, size)
            val edge = maxOf(size.outWidth, size.outHeight)
            if (edge !in 1..16_384) return null
            // Kept at full HD (the size the TV draws its screens at): only pictures at least twice that size shrink.
            val sample = BitmapFactory.Options().apply { inSampleSize = Integer.highestOneBit((edge / 1920).coerceAtLeast(1)) }
            val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, sample) ?: return null
            // Moved to graphics memory here, so the opening's first frames do not wait for the upload.
            runCatching { decoded.copy(Bitmap.Config.HARDWARE, false) }.getOrNull()?.also { decoded.recycle() } ?: decoded
        }.getOrNull()

        /** Wider than this, a picture carried over from the page is sharp enough to keep. */
        const val SHARP_WIDTH = 1600
        const val MAX_BYTES = 8_000_000
    }
}
