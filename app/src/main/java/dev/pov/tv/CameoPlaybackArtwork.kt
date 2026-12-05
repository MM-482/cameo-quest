package dev.pov.tv

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.BitmapDrawable
import android.os.SystemClock
import android.view.View
import android.view.animation.PathInterpolator
import android.widget.ImageView
import java.util.UUID

/** Hands the already decoded, public catalog artwork to a fresh fullscreen playback activity. */
internal object CameoPlaybackArtwork {
    const val EXTRA = "cameo.playback.artwork_token"
    data class Seed(val bitmap: Bitmap, val position: RectF)
    private data class Pending(val token: String, val seed: Seed, val expires: Long)
    private var pending: Pending? = null

    fun capture(root: View, image: ImageView): Seed? {
        val bitmap = (image.drawable as? BitmapDrawable)?.bitmap?.takeUnless { it.isRecycled } ?: return null
        val viewport = Rect()
        val artwork = Rect()
        if (!image.isShown || !root.getGlobalVisibleRect(viewport) || !image.getGlobalVisibleRect(artwork) ||
            !artwork.intersect(viewport) || viewport.isEmpty) return null
        val left = (artwork.left - viewport.left).toFloat() / viewport.width()
        val top = (artwork.top - viewport.top).toFloat() / viewport.height()
        val right = (artwork.right - viewport.left).toFloat() / viewport.width()
        val bottom = (artwork.bottom - viewport.top).toFloat() / viewport.height()
        return Seed(bitmap, RectF(left, top, right, bottom))
    }

    fun offer(seed: Seed): String {
        val token = UUID.randomUUID().toString()
        val offered = Pending(token, seed, SystemClock.uptimeMillis() + 10_000L)
        pending = offered
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            if (pending?.token == token) pending = null
        }, 10_000L)
        return token
    }

    fun take(token: String?): Seed? {
        val current = pending?.takeIf { it.token == token } ?: return null
        pending = null
        return current.seed.takeIf { SystemClock.uptimeMillis() <= current.expires && !it.bitmap.isRecycled }
    }
}

internal class CameoPlaybackArtworkStage(context: Context) : View(context) {
    private val pictureArea = RectF()
    private val crop = RectF()
    private val clip = Path()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private var picture: Bitmap? = null
    private var origin: RectF? = null
    private var progress = 1f
    private var motion: ValueAnimator? = null

    init {
        tag = "cameo_playback_expanding_artwork"
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun show(bitmap: Bitmap, start: RectF? = null) {
        clear()
        picture = bitmap
        origin = start
        val moving = start != null && CameoTvGlassPreferences.motionEnabled(context)
        progress = if (moving) 0f else 1f
        if (moving) motion = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 330L
            interpolator = PathInterpolator(.18f, .72f, .22f, 1f)
            addUpdateListener {
                progress = it.animatedValue as Float
                invalidate()
            }
            start()
        }
        invalidate()
    }

    fun clear() {
        motion?.cancel()
        motion = null
        picture = null
        origin = null
        progress = 1f
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val bitmap = picture?.takeUnless { it.isRecycled } ?: return
        val bounds = origin
        val remaining = 1f - progress
        if (bounds == null) pictureArea.set(0f, 0f, width.toFloat(), height.toFloat())
        else pictureArea.set(
            width * bounds.left * remaining, height * bounds.top * remaining,
            width * (bounds.right * remaining + progress), height * (bounds.bottom * remaining + progress),
        )
        val scale = maxOf(pictureArea.width() / bitmap.width, pictureArea.height() / bitmap.height)
        val halfWidth = bitmap.width * scale / 2f
        val halfHeight = bitmap.height * scale / 2f
        crop.set(pictureArea.centerX() - halfWidth, pictureArea.centerY() - halfHeight,
            pictureArea.centerX() + halfWidth, pictureArea.centerY() + halfHeight)
        val save = canvas.save()
        clip.rewind()
        val radius = 18f * resources.displayMetrics.density * remaining
        clip.addRoundRect(pictureArea, radius, radius, Path.Direction.CW)
        canvas.clipPath(clip)
        canvas.drawBitmap(bitmap, null, crop, paint)
        canvas.restoreToCount(save)
    }
}
