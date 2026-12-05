package dev.pov.tv

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import kotlin.math.max

/** Bundled, account-independent artwork shared by the five layout previews. */
internal class CameoPreviewArtwork(context: Context) {
    val feature = still(context, "sintel")
    val first = still(context, "spring")
    val second = still(context, "sprite-fright")
    val logo = BitmapFactory.decodeResource(context.resources, R.drawable.cameo_arc,
        BitmapFactory.Options().apply { inSampleSize = 4 })

    private fun still(context: Context, name: String): Bitmap? =
        context.assets.open("cameo_appearance/$name.webp").use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = 2 })
        }
}

/** A small, display-only sample of each theme's existing home composition. */
internal class CameoDesignPreview(
    private val design: CameoDesign,
    private val portrait: Boolean,
    private val art: CameoPreviewArtwork,
) : Drawable() {
    private val palette = design.palette
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val medium = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val titleFace = if (design.serifTitle) Typeface.create("serif", Typeface.NORMAL) else medium
    override fun getIntrinsicWidth() = if (portrait) 192 else 320
    override fun getIntrinsicHeight() = if (portrait) 256 else 180

    override fun draw(canvas: Canvas) {
        val width = intrinsicWidth.toFloat()
        val height = intrinsicHeight.toFloat()
        canvas.save()
        canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
        canvas.scale(bounds.width() / width, bounds.height() / height)
        canvas.box(0f, 0f, width, height, palette.background)
        canvas.picture(art.logo, 9f, 5f, 12f, 12f)
        canvas.label("CAMEO", 25f, 14f, 8f, palette.text, medium)
        if (!portrait) {
            canvas.label("Movies", 199f, 14f, 7f, palette.muted)
            canvas.label("Shows", 239f, 14f, 7f, palette.muted)
            canvas.label("Library", 278f, 14f, 7f, palette.muted)
        }
        canvas.box(0f, 22f, width, 1f, palette.border)
        if (portrait) canvas.phone() else canvas.television()
        canvas.restore()
    }

    private fun Canvas.phone() {
        when (design) {
            CameoDesign.AFTER_HOURS -> {
                picture(art.feature, 0f, 23f, 192f, 106f)
                caption(8f, 123f, 18f)
                shelf("Discover", 8f, 176f, 176f, 47f)
            }
            CameoDesign.PRINT_EDITION -> {
                box(8f, 30f, 176f, 130f, palette.panel, 4f)
                picture(art.feature, 8f, 30f, 176f, 82f, 4f)
                caption(16f, 135f, 17f)
                shelf("Discover", 8f, 180f, 176f, 43f)
            }
            CameoDesign.SIGNAL -> {
                picture(art.feature, 8f, 30f, 176f, 98f, 4f)
                box(8f, 133f, 176f, 48f, palette.panel, 4f)
                caption(16f, 153f, 16f)
                shelf("Discover", 8f, 200f, 176f, 32f)
            }
            CameoDesign.MARQUEE -> {
                picture(art.feature, 8f, 30f, 176f, 85f, 4f)
                caption(8f, 135f, 18f)
                shelf("Tonight", 8f, 176f, 176f, 47f)
            }
            CameoDesign.STILLWATER -> {
                shelf("Continue Watching", 8f, 40f, 176f, 49f)
                progress(8f, 99f, 70f)
                picture(art.feature, 8f, 113f, 176f, 75f, 4f)
                caption(8f, 210f, 17f)
            }
            CameoDesign.MIDNIGHT_PREMIERE, CameoDesign.VELVET_HOUSE, CameoDesign.DEEP_CURRENT -> {
                val inset = if (design == CameoDesign.VELVET_HOUSE) 8f else 0f
                picture(art.feature, inset, 23f, 192f - inset * 2, 112f, inset / 2)
                box(9f, 36f, 174f, 18f, palette.panel, if (inset > 0) 4f else 9f)
                label("Shows     Movies     Anime     Library", 18f, 48f, 8f, palette.text, medium)
                caption(8f, 151f, 18f)
                shelf("New releases", 8f, 190f, 176f, 43f)
            }
        }
    }

    private fun Canvas.television() {
        when (design) {
            CameoDesign.AFTER_HOURS -> {
                picture(art.feature, 0f, 23f, 320f, 95f)
                box(0f, 76f, 320f, 42f, 0xBB101014.toInt())
                caption(12f, 94f, 18f, Color.WHITE)
                shelf("Discover", 12f, 134f, 180f, 30f)
            }
            CameoDesign.PRINT_EDITION -> {
                box(12f, 32f, 296f, 84f, palette.panel, 4f)
                caption(24f, 76f, 23f)
                picture(art.feature, 141f, 32f, 167f, 84f, 4f)
                shelf("Discover", 12f, 134f, 180f, 30f)
            }
            CameoDesign.SIGNAL -> {
                picture(art.feature, 12f, 32f, 182f, 84f, 4f)
                box(202f, 32f, 106f, 84f, palette.panel, 4f)
                caption(212f, 70f, 17f)
                shelf("Discover", 12f, 134f, 180f, 30f)
            }
            CameoDesign.MARQUEE, CameoDesign.STILLWATER -> {
                picture(art.feature, 12f, 32f, 182f, 56f, 4f)
                caption(12f, 107f, 18f)
                box(202f, 32f, 106f, 94f, palette.panel, 4f)
                val resume = design == CameoDesign.STILLWATER
                shelf(if (resume) "Continue Watching" else "Tonight", 210f, 51f, 90f, 38f)
                if (resume) progress(210f, 102f, 71f)
            }
            CameoDesign.MIDNIGHT_PREMIERE, CameoDesign.VELVET_HOUSE, CameoDesign.DEEP_CURRENT ->
                picture(art.feature, 0f, 23f, 320f, 157f)
        }
    }

    private fun Canvas.caption(x: Float, baseline: Float, size: Float, color: Int = palette.text) {
        label("Sintel", x, baseline, size, color, titleFace)
        box(x, baseline + 6f, 50f, 15f, palette.primaryButton, 3f)
        label("Explore", x + 9f, baseline + 17f, 8f, palette.buttonText, medium)
    }

    private fun Canvas.shelf(name: String, x: Float, baseline: Float, width: Float, height: Float) {
        label(name, x, baseline, 10f, palette.text, medium)
        val tile = (width - 6f) / 2f
        picture(art.first, x, baseline + 6f, tile, height, 3f)
        picture(art.second, x + tile + 6f, baseline + 6f, tile, height, 3f)
    }

    private fun Canvas.progress(x: Float, y: Float, width: Float) {
        box(x, y, width, 2f, palette.border, 1f)
        box(x, y, width * .48f, 2f, palette.accent, 1f)
    }

    private fun Canvas.label(value: String, x: Float, baseline: Float, size: Float, color: Int, font: Typeface = Typeface.DEFAULT) {
        paint.typeface = font
        paint.textSize = size
        paint.color = color
        drawText(value, x, baseline, paint)
    }

    private fun Canvas.box(x: Float, y: Float, width: Float, height: Float, color: Int, radius: Float = 0f) {
        paint.color = color
        drawRoundRect(x, y, x + width, y + height, radius, radius, paint)
    }

    private fun Canvas.picture(bitmap: Bitmap?, x: Float, y: Float, width: Float, height: Float, radius: Float = 0f) {
        if (bitmap == null) {
            box(x, y, width, height, palette.panel, radius)
            return
        }
        val bounds = RectF(x, y, x + width, y + height)
        val aspectFill = max(width / bitmap.width, height / bitmap.height)
        val bitmapWidth = bitmap.width * aspectFill
        val bitmapHeight = bitmap.height * aspectFill
        val image = RectF(x + (width - bitmapWidth) / 2, y + (height - bitmapHeight) / 2,
            x + (width + bitmapWidth) / 2, y + (height + bitmapHeight) / 2)
        save()
        clipPath(Path().apply { addRoundRect(bounds, radius, radius, Path.Direction.CW) })
        paint.color = Color.WHITE
        drawBitmap(bitmap, null, image, paint)
        restore()
    }

    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(colorFilter: ColorFilter?) = Unit
    @Suppress("OVERRIDE_DEPRECATION")
    override fun getOpacity() = PixelFormat.OPAQUE
}
