package dev.pov.tv

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Typeface
import android.os.Looper
import android.view.View
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Draws TV screens that need multiple fixture profiles (for example the launch
 * picker, which needs two profiles) into PNG previews under java.io.tmpdir/cameo-previews. Sample names only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w960dp-h540dp-land-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CameoTvPreviewRenderTest {
    private fun save(view: View, name: String) {
        view.measure(View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, 1920, 1080)
        val picture = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(picture))
        val folder = File(System.getProperty("java.io.tmpdir"), "cameo-previews").apply { mkdirs() }
        File(folder, "$name.png").outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun `launch picker preview`() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val inter = { weight: Int ->
                Typeface.Builder(activity.assets, "fonts/Inter-Variable.ttf").setFontVariationSettings("'wght' $weight").setWeight(weight).build()
            }
            val picker = CameoTvWhoIsWatching(activity, ThemeSpec.CAMEO_AURORA.palette, inter)
            val dialog = picker.showAtLaunch(activity, listOf(
                CameoTvWhoIsWatching.Person("default", "Jordan", kids = false, current = true),
                CameoTvWhoIsWatching.Person("a", "Alex Rivera", kids = false, current = false),
                CameoTvWhoIsWatching.Person("b", "Robin", kids = true, current = false),
            ), {}, {})
            shadowOf(Looper.getMainLooper()).idle()
            val root = requireNotNull(dialog.window).decorView
            assertTrue(root.findViewWithTag<View>("cameo-tv:who:default").hasFocus())
            save(root, "who-is-watching")
            dialog.dismiss()
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun `profile pictures preview`() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val inter = { weight: Int ->
                Typeface.Builder(activity.assets, "fonts/Inter-Variable.ttf").setFontVariationSettings("'wght' $weight").setWeight(weight).build()
            }
            val picker = CameoTvWhoIsWatching(activity, ThemeSpec.CAMEO_AURORA.palette, inter)
            val chooser = picker.choosePicture(activity, CameoTvWhoIsWatching.Person("a", "Alex", false, true, "fox")) {}
            shadowOf(Looper.getMainLooper()).idle()
            save(requireNotNull(chooser.window).decorView, "picture-chooser")
            chooser.dismiss()
            val launch = picker.showAtLaunch(activity, listOf(
                CameoTvWhoIsWatching.Person("a", "Alex", kids = false, current = true, picture = "fox"),
                CameoTvWhoIsWatching.Person("b", "Sam Lee", kids = false, current = false, picture = "penguin"),
                CameoTvWhoIsWatching.Person("c", "Robin", kids = true, current = false),
            ), {}, {})
            shadowOf(Looper.getMainLooper()).idle()
            save(requireNotNull(launch.window).decorView, "who-is-watching-pictures")
            launch.dismiss()
        } finally { controller.pause().stop().destroy() }
    }
}
