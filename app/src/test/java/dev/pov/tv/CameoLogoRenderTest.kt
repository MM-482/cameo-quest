package dev.pov.tv

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Draws Cameo's mark the way iOS 27 draws an app icon: Apple's icon shape and grid (a 256 unit canvas whose key
 * circles are 205, 128 and 51 across), a quiet dark ground, and the mark as a lit piece of glass lying on it.
 * With CAMEO_RENDER_DIR set the pictures are saved there; nothing in the app is changed by this test.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CameoLogoRenderTest {
    private val out = System.getenv("CAMEO_RENDER_DIR")?.takeIf(String::isNotBlank)?.let(::File)

    /**
     * Apple's icon outline: a rounded square whose corners ease into the sides instead of starting abruptly
     * ("continuous corners"). The corner size is the icon grid's: 66.56 on a 256 unit canvas.
     */
    private fun outline(size: Float, inset: Float = 0f): Path {
        val w = size - inset * 2
        val r = w * 66.56f / 256f
        val path = Path()
        // One corner, worked out for the top right and turned for the other three, in one unbroken outline.
        val corner = floatArrayOf(
            w - 1.52866483f * r, 0f,
            w - 1.08849323f * r, 0f, w - 0.86840689f * r, 0f, w - 0.63149399f * r, 0.07491100f * r,
            w - 0.37282392f * r, 0.16905899f * r, w - 0.16905899f * r, 0.37282401f * r, w - 0.07491100f * r, 0.63149399f * r,
            w, 0.86840689f * r, w, 1.08849323f * r, w, 1.52866483f * r)
        for ((index, turn) in listOf(0f, 90f, 180f, 270f).withIndex()) {
            val points = corner.copyOf()
            android.graphics.Matrix().apply { setRotate(turn, w / 2f, w / 2f); postTranslate(inset, inset) }.mapPoints(points)
            if (index == 0) path.moveTo(points[0], points[1]) else path.lineTo(points[0], points[1])
            path.cubicTo(points[2], points[3], points[4], points[5], points[6], points[7])
            path.cubicTo(points[8], points[9], points[10], points[11], points[12], points[13])
            path.cubicTo(points[14], points[15], points[16], points[17], points[18], points[19])
        }
        path.close()
        return path
    }

    /** The arc of the C and its play triangle as one outline, on a canvas [size] across. */
    private fun mark(size: Float): Path {
        val unit = size / 256f
        val centre = size / 2f
        // The ring sits between the grid's 128 and 205 circles: 160 across, 26 thick, open to the right.
        val outer = 80f * unit
        val thick = 26f * unit
        val middle = outer - thick / 2f
        val gap = 37f
        val ring = Path()
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = thick; strokeCap = Paint.Cap.ROUND
        }
        val arc = Path().apply { addArc(RectF(centre - middle, centre - middle, centre + middle, centre + middle), gap, 360f - 2 * gap) }
        stroke.getFillPath(arc, ring)
        // The play triangle, its point to the right, with softened corners.
        val triangle = Path()
        val reach = 21f * unit
        val left = centre + 8f * unit
        triangle.moveTo(left, centre - reach)
        triangle.lineTo(left + reach * 1.62f, centre)
        triangle.lineTo(left, centre + reach)
        triangle.close()
        val soft = Path()
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL_AND_STROKE; strokeWidth = 5f * unit; strokeJoin = Paint.Join.ROUND
        }.getFillPath(triangle, soft)
        ring.addPath(soft)
        return ring
    }

    private fun icon(size: Int, light: Boolean): Bitmap {
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val s = size.toFloat()
        val unit = s / 256f
        val shape = outline(s)
        // The ground: graphite to near black (or warm ivory in the light icon), lit a little from above.
        val ground = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = if (light) LinearGradient(0f, 0f, 0f, s, intArrayOf(0xFFFFFBF2.toInt(), 0xFFEFE3CC.toInt()), null, Shader.TileMode.CLAMP)
                else LinearGradient(0f, 0f, 0f, s, intArrayOf(0xFF34343A.toInt(), 0xFF17171A.toInt(), 0xFF0A0A0C.toInt()), floatArrayOf(0f, .55f, 1f), Shader.TileMode.CLAMP)
        }
        canvas.drawPath(shape, ground)
        canvas.save()
        canvas.clipPath(shape)
        // A warm glow under the mark, as glass throws onto what it lies on.
        canvas.drawCircle(s / 2f, s * .54f, s * .46f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(s / 2f, s * .54f, s * .46f,
                intArrayOf(if (light) 0x33C8954A else 0x2EE0B36A, 0x00000000), null, Shader.TileMode.CLAMP)
        })
        val glyph = mark(s)
        // Its shadow, soft and a little below.
        canvas.save()
        canvas.translate(0f, 5f * unit)
        canvas.drawPath(glyph, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (light) 0x3D6B4A1A else 0x73000000
            maskFilter = BlurMaskFilter(7f * unit, BlurMaskFilter.Blur.NORMAL)
        })
        canvas.restore()
        // The glass itself: pale gold where the light lands, deeper gold where it leaves.
        val body = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(s * .22f, s * .16f, s * .78f, s * .86f,
                if (light) intArrayOf(0xFFE2BE7C.toInt(), 0xFFC6964C.toInt(), 0xFFA9762F.toInt())
                else intArrayOf(0xFFFBEBC8.toInt(), 0xFFE3C084.toInt(), 0xFFBE8F4A.toInt()), floatArrayOf(0f, .5f, 1f), Shader.TileMode.CLAMP)
        }
        canvas.drawPath(glyph, body)
        // Light caught along the upper edge, and the edge turning away at the bottom: both drawn inside the mark.
        val layer = canvas.saveLayer(0f, 0f, s, s, null)
        canvas.drawPath(glyph, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE })
        val inside = Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN) }
        canvas.drawRect(0f, 0f, s, s, inside.apply { color = 0 })
        canvas.restoreToCount(layer)
        val rim = canvas.saveLayer(0f, 0f, s, s, null)
        canvas.drawPath(glyph, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 3.2f * unit
            shader = LinearGradient(0f, s * .18f, 0f, s * .82f, intArrayOf(0xE6FFFFFF.toInt(), 0x26FFFFFF, 0x00FFFFFF, 0x4D3A2408),
                floatArrayOf(0f, .34f, .6f, 1f), Shader.TileMode.CLAMP)
        })
        // Keep the rim's inner half only, so it reads as an edge of the glass and not an outline around it.
        canvas.drawPath(glyph, Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN); color = Color.WHITE })
        canvas.restoreToCount(rim)
        // A broad sheen across the upper half of the mark.
        val sheen = canvas.saveLayer(0f, 0f, s, s, null)
        canvas.drawRect(0f, 0f, s, s * .5f, Paint().apply {
            shader = LinearGradient(0f, s * .14f, 0f, s * .5f, intArrayOf(0x40FFFFFF, 0x00FFFFFF), null, Shader.TileMode.CLAMP)
        })
        canvas.drawPath(glyph, Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN); color = Color.WHITE })
        canvas.restoreToCount(sheen)
        // The icon's own edge: a hair of light at the top, as every iOS icon has.
        canvas.drawPath(outline(s, 1.2f * unit), Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 2.2f * unit
            shader = LinearGradient(0f, 0f, 0f, s, intArrayOf(if (light) 0x99FFFFFF.toInt() else 0x47FFFFFF, 0x00FFFFFF, if (light) 0x1A000000 else 0x33000000),
                floatArrayOf(0f, .42f, 1f), Shader.TileMode.CLAMP)
        })
        canvas.restore()
        return bitmap
    }

    @Test fun `the mark is drawn inside Apple's icon grid`() {
        val dark = icon(1024, light = false)
        // The corners are outside the icon's outline; the centre of the ring's left side is gold.
        assertTrue(Color.alpha(dark.getPixel(6, 6)) == 0)
        val gold = dark.getPixel((1024 * (128 - 67) / 256f).toInt(), 512)
        assertTrue("gold ${Integer.toHexString(gold)}", Color.red(gold) > 170 && Color.blue(gold) < Color.red(gold))
        val folder = out ?: return
        check(folder.mkdirs() || folder.isDirectory)
        for ((name, picture) in listOf("cameo-arc-ios-dark" to dark, "cameo-arc-ios-light" to icon(1024, light = true))) {
            File(folder, "$name.png").outputStream().use { check(picture.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        }
    }
}
