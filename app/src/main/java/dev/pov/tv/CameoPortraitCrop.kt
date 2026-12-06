package dev.pov.tv

import android.graphics.Bitmap
import android.graphics.PointF
import android.media.FaceDetector
import kotlin.math.roundToInt

/**
 * Cast photos come from Wikimedia Commons and TMDB in any shape: many are tall, and some are full-length. Drawn into a
 * round frame with a centre crop, the middle of a tall picture was kept and a head could be cut off (the user saw it on
 * the pause screen on every device, 2026-12-06). A cast photo is cut to a square around the face instead: around the
 * face Android's own face finder sees, or, when it finds none, from the top of a tall picture, where a head is.
 */
internal object CameoPortraitCrop {
    /** A tall picture with no face found keeps its top, below a sliver of headroom (4% of its height): heads sit there. */
    const val TALL_HEADROOM = .04f

    fun square(source: Bitmap): Bitmap {
        val width = source.width
        val height = source.height
        if (width <= 0 || height <= 0 || width == height) return source
        val side = minOf(width, height)
        val face = face(source)
        val left = ((face?.x ?: (width / 2f)) - side / 2f).roundToInt().coerceIn(0, width - side)
        val top = when {
            face != null -> (face.y - side / 2f).roundToInt()
            height > width -> (height * TALL_HEADROOM).roundToInt()
            else -> (height - side) / 2
        }.coerceIn(0, height - side)
        return runCatching { Bitmap.createBitmap(source, left, top, side, side) }.getOrDefault(source)
    }

    /** The middle of the most likely face, a little below the eyes; null when none is found or detection fails. */
    private fun face(source: Bitmap): PointF? = runCatching {
        // The finder reads RGB 565 pictures of even width.
        val evenWidth = source.width and 1.inv()
        if (evenWidth < 32 || source.height < 32) return@runCatching null
        val sized = if (evenWidth == source.width) source else Bitmap.createScaledBitmap(source, evenWidth, source.height, true)
        val readable = sized.copy(Bitmap.Config.RGB_565, false) ?: return@runCatching null
        try {
            val found = arrayOfNulls<FaceDetector.Face>(1)
            val count = FaceDetector(readable.width, readable.height, 1).findFaces(readable, found)
            val face = found[0]?.takeIf { count > 0 && it.confidence() >= .3f } ?: return@runCatching null
            val eyes = PointF()
            face.getMidPoint(eyes)
            val scale = source.width.toFloat() / readable.width
            PointF(eyes.x * scale, eyes.y + face.eyesDistance() * .45f)
        } finally {
            readable.recycle()
            if (sized !== source) sized.recycle()
        }
    }.getOrNull()

    /** True for the cast photo addresses Cameo shows in round frames. */
    fun isPortrait(address: String) = CameoCommonsPortraits.isThumbnailUrl(address) || CameoTmdbPortraits.isThumbnailUrl(address)
}
