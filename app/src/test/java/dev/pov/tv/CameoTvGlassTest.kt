package dev.pov.tv

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w960dp-h540dp-land-television-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CameoTvGlassTest {
    @Test fun `glass preferences persist independently from theme and accounts`() {
        val context = RuntimeEnvironment.getApplication()
        val theme = context.getSharedPreferences("pov_appearance", 0)
        theme.edit().putString("theme", "cameo-cinema").commit()
        val accounts = context.getSharedPreferences("pov_accounts_encrypted", 0)
        accounts.edit().putString("fixture", "preserve").commit()
        val preferences = CameoTvGlassPreferences(context)
        assertEquals(CameoTvGlassMode.FROSTED, preferences.mode)
        preferences.mode = CameoTvGlassMode.CLEAR
        preferences.reducedMotion = true
        assertEquals(CameoTvGlassMode.CLEAR, CameoTvGlassPreferences(context).mode)
        assertFalse(CameoTvGlassPreferences.motionEnabled(context))
        assertEquals("cameo-cinema", theme.getString("theme", null))
        assertEquals("preserve", accounts.getString("fixture", null))
        preferences.mode = CameoTvGlassMode.HIGH_CONTRAST
        assertTrue(CameoTvGlassPreferences.highContrast(context))
    }

    @Test fun `artwork capture is bounded cached and changes tint only when the picture changes`() {
        val owner = Robolectric.buildActivity(Activity::class.java).setup().visible()
        try {
            val activity = owner.get()
            CameoTvGlassPreferences(activity).mode = CameoTvGlassMode.CLEAR
            val root = FrameLayout(activity)
            val art = ImageView(activity).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setImageDrawable(ColorDrawable(Color.RED)) }
            root.addView(art, FrameLayout.LayoutParams(-1, 300))
            activity.setContentView(root)
            root.measure(View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(540, View.MeasureSpec.EXACTLY))
            root.layout(0, 0, 960, 540)
            val scene = CameoTvGlassScene.install(root, art)
            scene.update()
            val sample = requireNotNull(scene.sample)
            assertTrue(sample.width <= 192 && sample.height <= 108)
            assertEquals(1, scene.captureCount)
            assertTrue(Color.red(scene.tint) > Color.blue(scene.tint))
            repeat(10) { scene.update() }
            assertEquals(1, scene.captureCount)
            art.translationY = -10f
            scene.update()
            assertSame(sample, scene.sample)
            assertEquals(1, scene.captureCount)
            art.setImageDrawable(ColorDrawable(Color.BLUE))
            scene.update()
            assertEquals(2, scene.captureCount)
            assertTrue(Color.blue(scene.tint) > Color.red(scene.tint))
            val green = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GREEN) }
            art.setImageBitmap(green)
            scene.update()
            val beforeReuse = scene.captureCount
            val reusedDrawable = art.drawable
            art.setImageBitmap(Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) })
            scene.update()
            assertEquals(beforeReuse + 1, scene.captureCount)
            assertTrue(Color.red(scene.tint) > Color.green(scene.tint))
            // ImageView is allowed to reuse its BitmapDrawable while replacing its bitmap.
            assertNotNull(reusedDrawable)
            CameoTvGlassPreferences(activity).mode = CameoTvGlassMode.HIGH_CONTRAST
            val beforeContrast = scene.captureCount
            scene.update()
            assertNull(scene.sample)
            assertEquals(beforeContrast, scene.captureCount)
        } finally { owner.pause().stop().destroy() }
    }

    @Test fun `an unsupported artwork drawable uses a cached fallback rather than failing each frame`() {
        val owner = Robolectric.buildActivity(Activity::class.java).setup().visible()
        try {
            val activity = owner.get()
            val root = FrameLayout(activity)
            var attempts = 0
            val unsupported = object : ColorDrawable(Color.RED) {
                override fun draw(canvas: Canvas) {
                    if (canvas.width <= 192) { attempts++; throw UnsupportedOperationException("Fixture unsupported capture") }
                    super.draw(canvas)
                }
            }
            val art = ImageView(activity).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setImageDrawable(unsupported) }
            root.addView(art, FrameLayout.LayoutParams(-1, 300)); activity.setContentView(root)
            root.measure(View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(540, View.MeasureSpec.EXACTLY))
            root.layout(0, 0, 960, 540)
            val scene = CameoTvGlassScene.install(root, art)
            repeat(10) { scene.update() }
            assertEquals(1, attempts)
            assertNull(scene.sample)
        } finally { owner.pause().stop().destroy() }
    }

    @Test fun `high contrast is opaque and an edge lens leaves its centre completely clear`() {
        val context = RuntimeEnvironment.getApplication()
        val preferences = CameoTvGlassPreferences(context)
        preferences.mode = CameoTvGlassMode.HIGH_CONTRAST
        val opaque = CameoTvGlassMaterial(context, 0xFFF5F5F7.toInt(), 14f, 1f, true)
        opaque.setFrame(RectF(0f, 0f, 120f, 44f))
        val image = Bitmap.createBitmap(120, 44, Bitmap.Config.ARGB_8888)
        opaque.draw(Canvas(image))
        assertEquals(255, Color.alpha(image.getPixel(60, 22)))
        val edge = CameoTvGlassMaterial(context, 0xFFF5F5F7.toInt(), 14f, 1f, true, edgeOnly = true)
        edge.setFrame(RectF(0f, 0f, 120f, 44f))
        val overlay = Bitmap.createBitmap(120, 44, Bitmap.Config.ARGB_8888)
        edge.draw(Canvas(overlay))
        assertEquals(0, Color.alpha(overlay.getPixel(60, 22)))
        assertTrue(Color.alpha(overlay.getPixel(60, 0)) > 0)
    }

    @Test fun `reduced motion retargets the top focus lens immediately without changing the selected category`() {
        val owner = Robolectric.buildActivity(Activity::class.java).setup().visible()
        try {
            val activity = owner.get()
            CameoTvGlassPreferences(activity).reducedMotion = true
            val shell = CameoTvRenderer(activity, ThemeSpec.CAMEO_GLASS).shell(listOf("home", "movie").map { ConceptDestination(it, it) {} }) { "home" }
            activity.setContentView(shell.root)
            shell.root.measure(View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(540, View.MeasureSpec.EXACTLY))
            shell.root.layout(0, 0, 960, 540)
            assertTrue(shell.navigationViews.getValue("movie").requestFocus())
            val lens = requireNotNull(shell.root.findViewWithTag<CameoTvNavigationFocus>("cameo-tv:navigation-focus"))
            assertEquals(lens.destination, lens.frame)
            assertEquals(1f, lens.alpha, .001f)
            assertTrue(shell.navigationViews.getValue("home").isSelected)
        } finally { owner.pause().stop().destroy() }
    }
}
