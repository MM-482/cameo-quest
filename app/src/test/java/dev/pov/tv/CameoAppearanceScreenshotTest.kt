package dev.pov.tv

import android.app.UiModeManager
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import java.io.File
import java.util.concurrent.ExecutorService

/** Renders the actual Appearance screen without starting catalog or account services. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class CameoAppearanceScreenshotTest {
    @Test
    @Config(qualifiers = "w390dp-h844dp-port-mdpi")
    fun capturePhone() = capture("Cameo-Appearance-Phone", 390, 844, television = false)

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-television-mdpi")
    fun captureTv() = capture("Cameo-Appearance-TV", 960, 540, television = true)

    @Test
    @Config(qualifiers = "w816dp-h616dp-land-mdpi")
    fun captureUnfoldedPhone() = capture("Cameo-Appearance-Unfolded", 816, 616, television = false, light = true)

    @Test
    @Config(qualifiers = "w960dp-h540dp-land-television-mdpi")
    fun captureLightTv() = capture("Cameo-Appearance-TV-Light", 960, 540, television = true, light = true)

    private fun capture(name: String, width: Int, height: Int, television: Boolean, light: Boolean = false) {
        val path = System.getProperty("cameo.appearance.capture").orEmpty()
        assumeTrue(path.isNotBlank())
        val output = File(path)
        require(output.isAbsolute)
        check(output.mkdirs() || output.isDirectory)
        val activity = Robolectric.buildActivity(MainActivity::class.java).get()
        activity.setTheme(R.style.AppTheme)
        shadowOf(activity.packageManager).setSystemFeature(PackageManager.FEATURE_TOUCHSCREEN, !television)
        val mode = requireNotNull(activity.getSystemService(UiModeManager::class.java))
        shadowOf(mode).setCurrentModeType(if (television) Configuration.UI_MODE_TYPE_TELEVISION else Configuration.UI_MODE_TYPE_NORMAL)

        fun field(name: String) = MainActivity::class.java.getDeclaredField(name).apply { isAccessible = true }
        fun invoke(name: String) = MainActivity::class.java.getDeclaredMethod(name).apply { isAccessible = true }.invoke(activity)
        try {
            val selected = if (light) ThemeSpec.CAMEO_PEARL else ThemeSpec.CAMEO_GLASS
            val mobileSelected = if (light) MobileCameoTheme.PEARL else MobileCameoTheme.GLASS
            field("theme").set(activity, if (television) selected else mobileSelected.foundation)
            field("themePreferences").set(activity, ThemePreferences(activity))
            field("playbackPreferences").set(activity, PlaybackPreferences(activity))
            field("publicPreview").set(activity, true)
            field("destination").set(activity, "settings")
            invoke("shell")
            invoke("appearance")
            val root = field("shellRoot").get(activity) as View
            root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            root.layout(0, 0, width, height)
            if (television) assertTrue(root.findViewWithTag<View>("theme:cameo-aurora").requestFocus())
            val bitmap = Bitmap.createBitmap(width * 2, height * 2, Bitmap.Config.ARGB_8888)
            try {
                val canvas = Canvas(bitmap)
                canvas.scale(2f, 2f)
                root.draw(canvas)
                File(output, "$name.png").outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally {
                bitmap.recycle()
            }
        } finally {
            for (executor in listOf("worker", "images", "authWorker")) (field(executor).get(activity) as ExecutorService).shutdownNow()
        }
    }
}
