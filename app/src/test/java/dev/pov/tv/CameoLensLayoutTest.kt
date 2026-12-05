package dev.pov.tv

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The glass selection every bar shares: one plate that glides to the option that is chosen, rises into a lens on
 * the way, and can be carried by a finger. With CAMEO_RENDER_DIR set the lens is also saved as a picture (a native
 * test render of a made-up bar, not a capture from a phone).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w402dp-h874dp-port-mdpi")
class CameoLensLayoutTest {
    private val out = System.getenv("CAMEO_RENDER_DIR")?.takeIf(String::isNotBlank)?.let(::File)

    private class Bar(val bar: CameoLensLayout, val pressed: MutableList<Int>)

    private fun bar(activity: Activity, labels: List<String>, width: Int, height: Int, scale: Float = 1f): Bar {
        val pressed = mutableListOf<Int>()
        val bar = CameoLensLayout(activity).apply { gravity = Gravity.CENTER_VERTICAL }
        labels.forEachIndexed { index, name ->
            bar.addView(TextView(activity).apply {
                text = name
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
                textSize = 15f * scale
                setOnClickListener {
                    pressed += index
                    bar.select(index, animate = true)
                }
            }, LinearLayout.LayoutParams(0, -1, 1f))
        }
        bar.glassPlate(0x45FFFFFF, insetAcross = 2f, insetAlong = 2f, grow = 0f)
        bar.carries = true
        bar.select(0, animate = false)
        // On a window, as in the app: a press is delivered through the window's queue.
        val host = android.widget.FrameLayout(activity)
        host.addView(bar, android.widget.FrameLayout.LayoutParams(width, height))
        activity.setContentView(host)
        shadowOf(Looper.getMainLooper()).idle()
        host.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
        host.layout(0, 0, width, height)
        return Bar(bar, pressed)
    }

    private fun idle(millis: Long) = shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(millis))

    @Test fun `the plate glides to the option that is pressed, as a lens on the way, and rests flat on it`() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val made = bar(controller.get(), listOf("Series", "Movies", "Specials"), 300, 50)
            val bar = made.bar
            assertEquals(0f, bar.position, 0f)
            assertEquals("At rest the plate is flat, as the kit draws it", 0f, bar.lift, 0f)
            assertEquals("and stands 2 points inside its option", listOf(2f, 2f, 98f, 48f), bar.plateBounds()!!.toList())
            // The test clock does not keep the frames of a running screen, so the glide is checked where it ends;
            // the plate on its way is checked where a finger holds it.
            assertTrue(bar.getChildAt(2).performClick())
            idle(CameoLensLayout.GLIDE_MS)
            assertEquals(2f, bar.position, 0f)
            assertEquals(0f, bar.lift, 0f)
            assertEquals(listOf(202f, 2f, 298f, 48f), bar.plateBounds()!!.toList())
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun `a finger picks the plate up, carries it as a lens, and chooses the option it lets go on`() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val made = bar(controller.get(), listOf("Series", "Movies", "Specials"), 300, 50)
            val bar = made.bar
            val start = android.os.SystemClock.uptimeMillis()
            var clock = 0L
            fun touch(action: Int, x: Float, y: Float) {
                clock += 16
                val event = MotionEvent.obtain(start, start + clock, action, x, y, 0)
                try { bar.dispatchTouchEvent(event) } finally { event.recycle() }
            }
            touch(MotionEvent.ACTION_DOWN, 50f, 25f)
            assertFalse(bar.carrying)
            touch(MotionEvent.ACTION_MOVE, 80f, 26f)
            assertTrue("Moved along the bar, the finger has the plate", bar.carrying)
            touch(MotionEvent.ACTION_MOVE, 200f, 26f)
            idle(200)
            assertEquals("The plate stands under the finger: half way from Movies to Specials", 1.5f, bar.position, .001f)
            assertEquals("as a lens", 1f, bar.lift, 0f)
            assertEquals("It is as large as the option, to the track's edge", listOf(150f, 0f, 250f, 50f), bar.plateBounds()!!.toList())
            assertEquals("Nothing is chosen while it is carried", emptyList<Int>(), made.pressed)
            touch(MotionEvent.ACTION_MOVE, 262f, 27f)
            touch(MotionEvent.ACTION_UP, 262f, 27f)
            assertFalse(bar.carrying)
            assertEquals("Let go on Specials, Specials is chosen", listOf(2), made.pressed)
            idle(CameoLensLayout.GLIDE_MS + 100)
            assertEquals(2f, bar.position, 0f)
            assertEquals("and the plate has come to rest", 0f, bar.lift, 0f)
            // Carried away and brought back to where it stood, nothing is chosen again.
            touch(MotionEvent.ACTION_DOWN, 250f, 25f)
            touch(MotionEvent.ACTION_MOVE, 200f, 25f)
            touch(MotionEvent.ACTION_MOVE, 120f, 25f)
            touch(MotionEvent.ACTION_MOVE, 255f, 25f)
            touch(MotionEvent.ACTION_UP, 255f, 25f)
            idle(CameoLensLayout.GLIDE_MS + 100)
            assertEquals(listOf(2), made.pressed)
            assertEquals(2f, bar.position, 0f)
            assertEquals(0f, bar.lift, 0f)
            // A finger that goes up and down the page does not pick the plate up.
            touch(MotionEvent.ACTION_DOWN, 150f, 25f)
            touch(MotionEvent.ACTION_MOVE, 152f, 60f)
            assertFalse(bar.carrying)
            touch(MotionEvent.ACTION_CANCEL, 152f, 60f)
            assertEquals(2f, bar.position, 0f)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun `a plain press still presses the option under it`() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val made = bar(controller.get(), listOf("Series", "Movies", "Specials"), 300, 50)
            val start = android.os.SystemClock.uptimeMillis()
            fun touch(action: Int, x: Float, at: Long) {
                val event = MotionEvent.obtain(start, start + at, action, x, 25f, 0)
                try { made.bar.dispatchTouchEvent(event) } finally { event.recycle() }
            }
            touch(MotionEvent.ACTION_DOWN, 150f, 0)
            touch(MotionEvent.ACTION_UP, 151f, 40)
            idle(500)
            assertEquals(listOf(1), made.pressed)
            assertEquals(1f, made.bar.position, 0f)
        } finally { controller.pause().stop().destroy() }
    }

    @Test @Config(sdk = [33]) @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun `the lens enlarges what is under the plate and leaves the rest as it was`() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val activity = controller.get()
            val scale = 3f
            val width = (300 * scale).toInt()
            val height = (50 * scale).toInt()
            val made = bar(activity, listOf("Series", "Movies", "Specials"), width, height, scale)
            val bar = made.bar
            // Raised, as while it glides or is carried: half way from Series to Movies, or (for the picture) on Movies.
            bar.slide(0, 1, System.getenv("CAMEO_LENS_AT")?.toFloatOrNull() ?: .5f)
            val flat = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            Canvas(flat).apply {
                drawColor(0xFF1C1C1E.toInt())
                bar.draw(this)
            }
            val bounds = bar.plateBounds()!!
            requireNotNull(CameoLensLayout.lensShader()) { "The lens shader compiles" }
            // The test pipeline does not hand a shader its numbers, so here they are written into its text.
            fun pair(name: String, x: Float, y: Float) = "const float2 $name = float2($x, $y);"
            val text = CameoLensLayout.LENS
                .replace("uniform float2 center;", pair("center", (bounds[0] + bounds[2]) / 2f, (bounds[1] + bounds[3]) / 2f))
                .replace("uniform float2 halfSize;", pair("halfSize", (bounds[2] - bounds[0]) / 2f, (bounds[3] - bounds[1]) / 2f))
                .replace("uniform float zoom;", "const float zoom = ${CameoLensLayout.ZOOM};")
                .replace("uniform float bend;", "const float bend = ${5f * scale};")
            val shader: RuntimeShader = runCatching { RuntimeShader(text) }.getOrNull()
                ?: RuntimeShader(text.replace("content.eval(", "sample(content, "))
            shader.setInputShader("content", BitmapShader(flat, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP))
            // A shader like this one is only drawn by the hardware pipeline.
            val reader = android.media.ImageReader.newInstance(width, height, android.graphics.PixelFormat.RGBA_8888, 1)
            val node = android.graphics.RenderNode("lens").apply { setPosition(0, 0, width, height) }
            node.beginRecording().drawPaint(Paint().apply { this.shader = shader })
            node.endRecording()
            val renderer = android.graphics.HardwareRenderer()
            renderer.setSurface(reader.surface)
            renderer.setContentRoot(node)
            renderer.createRenderRequest().setWaitForPresent(true).syncAndDraw()
            val image = reader.acquireNextImage()
            val plane = image.planes[0]
            val lens = Bitmap.createBitmap(plane.rowStride / 4, height, Bitmap.Config.ARGB_8888)
            lens.copyPixelsFromBuffer(plane.buffer)
            image.close()
            renderer.destroy()
            out?.let { folder ->
                folder.mkdirs()
                File(folder, "lens-flat.png").outputStream().use { flat.compress(Bitmap.CompressFormat.PNG, 100, it) }
                File(folder, "lens-raised${System.getenv("CAMEO_LENS_AT") ?: ""}.png").outputStream().use { lens.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
            // Outside the plate nothing moves.
            val outside = width - 40
            for (y in 0 until height step 7) assertEquals(flat.getPixel(outside, y), lens.getPixel(outside, y))
            // Inside it the picture is drawn larger: somewhere under the plate a pixel differs from the flat one.
            var changed = 0
            for (x in bounds[0].toInt() until bounds[2].toInt() step 3) for (y in 0 until height step 3) {
                if (flat.getPixel(x, y) != lens.getPixel(x, y)) changed++
            }
            assertTrue("The lens changes what is under it ($changed points)", changed > 50)
            assertNotEquals(0, Color.alpha(lens.getPixel(width / 2, height / 2)))
        } finally { controller.pause().stop().destroy() }
    }
}
