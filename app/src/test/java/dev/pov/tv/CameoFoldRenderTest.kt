package dev.pov.tv

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Looper
import android.view.View
import dev.pov.tv.data.MediaItemData
import dev.pov.tv.data.PlaybackIdentity
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import java.io.File

/**
 * The phone Home at a foldable's three shapes: the cover screen, and the inner screen held upright and sideways.
 * With CAMEO_RENDER_DIR set each one is saved as a picture (native test renders of made-up artwork, not captures
 * from a phone).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class CameoFoldRenderTest {
    private val out = System.getenv("CAMEO_RENDER_DIR")?.takeIf(String::isNotBlank)?.let(::File)

    // Reference foldable viewports: cover
    // 1248 x 1972 pixels and inner 2448 x 1848 at 360 dpi.
    @Test @Config(qualifiers = "w555dp-h876dp-port-mdpi")
    fun `the cover screen shows the phone Home`() = home("fold-cover", 555, 876)

    @Test @Config(qualifiers = "w821dp-h1088dp-port-mdpi")
    fun `the unfolded screen held upright fills its width`() = home("fold-open-upright", 821, 1088)

    @Test @Config(qualifiers = "w1088dp-h821dp-land-mdpi")
    fun `the unfolded screen held sideways fills its width`() = home("fold-open-sideways", 1088, 821)

    private fun art(seed: Int, wide: Boolean): Bitmap {
        val bitmap = Bitmap.createBitmap(if (wide) 320 else 200, if (wide) 180 else 300, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val hue = (seed * 47 % 360).toFloat()
        canvas.drawColor(Color.HSVToColor(floatArrayOf(hue, .55f, .55f)))
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.HSVToColor(floatArrayOf((hue + 40) % 360, .5f, .85f)) }
        canvas.drawCircle(bitmap.width * .68f, bitmap.height * .36f, bitmap.width * .26f, paint)
        return bitmap
    }

    private fun home(name: String, width: Int, height: Int) {
        val controller = Robolectric.buildActivity(Activity::class.java)
        controller.get().setTheme(android.R.style.Theme_Material_NoActionBar)
        controller.setup()
        val made = mutableListOf<Bitmap>()
        try {
            val activity = controller.get()
            fun address(id: String, wide: Boolean = false) = "https://fixture.invalid/$id" + if (wide) "-wide" else ""
            val titles = listOf("Interstellar" to "2014", "Dune: Part Two" to "2024", "The Batman" to "2022", "Arrival" to "2016",
                "The Grand Budapest Hotel" to "2014", "Blade Runner 2049" to "2017", "Mank" to "2020", "Anon" to "2018")
            val movies = titles.mapIndexed { index, (title, year) ->
                MediaItemData("tt00000${10 + index}", "movie", title, year, address("m$index"), address("m$index", wide = true),
                    genres = listOf("Sci-Fi"), runtime = "2h 9m")
            }
            val shows = titles.reversed().mapIndexed { index, (title, year) ->
                MediaItemData("tt00001${10 + index}", "series", "$title: The Series", year, address("s$index"), address("s$index", wide = true))
            }
            val recent = listOf(
                PlaybackStore.Recent("fixture:batman", "The Batman", PlaybackIdentity("tt0000012", "movie", "The Batman"), 1_440_000, 10_560_000),
                PlaybackStore.Recent("fixture:dune", "Dune: Part Two", PlaybackIdentity("tt0000011", "movie", "Dune: Part Two"), 2_880_000, 9_960_000))
            val destinations = listOf("home", "movie", "series", "anime", "library", "search", "settings").map { key -> ConceptDestination(key, key) {} }
            // The fixed mobile appearance.
            val renderer = MobileCameoRenderer(activity, MobileCameoTheme.DEEP_CURRENT)
            val shell = renderer.shell(destinations) { "home" }
            var seed = 0
            val callbacks = ConceptHomeCallbacks(loadImage = { view, address ->
                if (address.isNotBlank()) view.setImageBitmap(art(++seed + address.hashCode() % 7, address.endsWith("-wide")).also { made += it })
            }, details = {}, play = {}, resume = {}, browse = {}, bindContinue = { _, _ -> }, episode = {})
            renderer.home(shell.body, ConceptHomeData(movies, shows, recent), callbacks) {}
            activity.setContentView(shell.root)
            repeat(2) {
                shadowOf(Looper.getMainLooper()).idle()
                shell.root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
                shell.root.layout(0, 0, width, height)
            }
            // Nothing may be laid out wider than the screen.
            fun widest(view: View): Int = if (view is android.view.ViewGroup && view !is android.widget.HorizontalScrollView)
                maxOf(view.width, (0 until view.childCount).maxOfOrNull { widest(view.getChildAt(it)) } ?: 0) else view.width
            assertTrue("Home is laid out within $width", shell.body.width in 1..width)
            val folder = out ?: return
            check(folder.mkdirs() || folder.isDirectory)
            val bitmap = Bitmap.createBitmap(width * 2, height * 2, Bitmap.Config.ARGB_8888)
            try {
                val canvas = Canvas(bitmap)
                canvas.drawColor(0xFF0B0B0D.toInt())
                canvas.scale(2f, 2f)
                shell.root.draw(canvas)
                File(folder, "$name.png").outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally { bitmap.recycle() }
        } finally {
            made.forEach { it.recycle() }
            controller.pause().stop().destroy()
        }
    }
}
