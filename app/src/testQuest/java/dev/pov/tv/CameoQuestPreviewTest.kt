package dev.pov.tv

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import dev.pov.tv.data.MediaItemData
import dev.pov.tv.data.PlaybackIdentity
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.roundToInt

/**
 * The Quest build: Cameo's window is visionOS glass with visionOS's corners, its own tab bar gives way to visionOS's
 * tab bar ornament beside the window, and the window bar sits under it. With CAMEO_RENDER_DIR set the scene is drawn
 * as seen straight on (over a stand-in for a room): these are renders of fixture data, not captures from a headset.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w960dp-h540dp-land-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CameoQuestPreviewTest {
    private val out = System.getenv("CAMEO_RENDER_DIR")?.takeIf(String::isNotBlank)?.let(::File)

    @Test fun `Cameo's Quest window is visionOS glass with the tab bar beside it and the window bar under it`() {
        assertTrue("The Quest build", CameoSpatial.active)
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        var selected = "home"
        val targets = listOf("home" to "Home", "movie" to "Movies", "series" to "TV Shows", "anime" to "Anime",
            "library" to "Library", "search" to "Search", "settings" to "Settings").map { (key, label) ->
            ConceptDestination(key, label) { selected = key }
        }
        val renderer = CameoTvRenderer(activity, ThemeSpec.CAMEO_AURORA)
        val shell = renderer.shell(targets) { selected }
        val movies = (1..7).map { MediaItemData("tt765432$it", "movie", if (it == 1) "The Last Horizon" else "Movie $it", "2026",
            "https://fixture.example/$it.jpg", "https://fixture.example/$it-wide.jpg", genres = listOf("Drama"), runtime = "2h 08m") }
        val recent = movies.take(5).mapIndexed { index, item ->
            PlaybackStore.Recent("fixture:$index", item.title, PlaybackIdentity(item.imdbId, item.type, item.title), 120_000, 600_000)
        }
        renderer.home(shell.body, shell.heroBackdrop, shell.backdropArt, ConceptHomeData(movies, emptyList(), recent),
            ConceptHomeCallbacks({ image, address -> image.setImageDrawable(BitmapDrawable(activity.resources, picture(address))) },
                {}, {}, {}, {}, { _, _ -> }, {})) {}
        activity.setContentView(shell.root)
        fun layout(view: View, width: Int, height: Int) {
            view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            view.layout(0, 0, width, height)
            shadowOf(Looper.getMainLooper()).idle()
        }
        repeat(2) { layout(shell.root, 1920, 1080) }

        assertTrue("The window is visionOS glass", shell.root.background is CameoSpatial.WindowGlass)
        assertTrue("It has visionOS's corners", shell.root.clipToOutline)
        assertEquals("Cameo's own tab bar gives way to the ornament", View.GONE,
            shell.root.findViewWithTag<View>("cameo-tv:navigation-bar")?.visibility ?: View.GONE)

        CameoSpatial.offer(targets.map { CameoSpatial.Place(it.key, it.label) }) {}
        CameoSpatial.select("home")
        shadowOf(Looper.getMainLooper()).idle()
        val point = activity.resources.displayMetrics.density
        val tabBar = CameoQuestTabBar(activity)
        layout(tabBar, (CameoQuestTabBar.PANEL_WIDTH * point).roundToInt(), (CameoQuestTabBar.PANEL_HEIGHT * point).roundToInt())
        val windowBar = CameoQuestWindowBar(activity)
        layout(windowBar, (CameoQuestWindowBar.PANEL_WIDTH * point).roundToInt(), (CameoQuestWindowBar.PANEL_HEIGHT * point).roundToInt())

        scene(shell.root, tabBar, windowBar, "quest-home.png")
        // Pointing at the tab bar opens it out with each place's name, as visionOS's does when looked at.
        val now = SystemClock.uptimeMillis()
        tabBar.dispatchGenericMotionEvent(MotionEvent.obtain(now, now, MotionEvent.ACTION_HOVER_ENTER, 30f * point, tabBar.height / 2f, 0).apply {
            source = android.view.InputDevice.SOURCE_MOUSE
        })
        scene(shell.root, tabBar, windowBar, "quest-home-tabs-open.png")
        // The pointer resting on Explore: visionOS's Selected button (white, black type), which brightens and never grows.
        shell.root.findViewWithTag<View>("cameo-tv:hero:explore")?.let { explore ->
            assertTrue(explore.requestFocus())
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("visionOS's Selected button has black type", 0xFF000000.toInt(), (explore as android.widget.TextView).currentTextColor)
            assertEquals("nothing grows under the pointer", 1f, explore.scaleX, 0f)
        }
        scene(shell.root, tabBar, windowBar, "quest-home-hover.png")
        // A page without artwork shows the window's own glass.
        shell.heroBackdrop.visibility = View.GONE
        shell.body.visibility = View.INVISIBLE
        scene(shell.root, tabBar, windowBar, "quest-window-glass.png")
    }

    /** A soft two-colour picture for a fixture address, so the scene has artwork to show. */
    private fun picture(address: String): Bitmap {
        val hue = (address.hashCode() and 0x7FFFFFFF) % 360
        val bitmap = Bitmap.createBitmap(320, 180, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint().apply {
            shader = LinearGradient(0f, 0f, 320f, 180f, Color.HSVToColor(floatArrayOf(hue.toFloat(), .55f, .75f)),
                Color.HSVToColor(floatArrayOf(((hue + 50) % 360).toFloat(), .65f, .28f)), Shader.TileMode.CLAMP)
        }
        canvas.drawRect(0f, 0f, 320f, 180f, paint)
        return bitmap
    }

    /**
     * The scene straight on, at the window's 1.5 pixels to a point: a stand-in room, the window, the tab bar 20 points
     * out from its leading edge (centred on it), the window bar under it.
     */
    private fun scene(window: View, tabBar: View, windowBar: View, name: String) {
        val folder = out ?: return
        check(folder.mkdirs() || folder.isDirectory)
        val unit = 1.5f
        val tabScale = unit / tabBar.resources.displayMetrics.density
        val windowLeft = 200f + (CameoQuestTabBar.COLLAPSED + 20f) * unit
        val windowTop = 120f
        val width = (windowLeft + 1920f + 260f).roundToInt()
        val height = (windowTop + 1080f + CameoQuestWindowBar.PANEL_HEIGHT * unit + 120f).roundToInt()
        val image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(image)
        // A stand-in for the room seen through passthrough: a warm wall and a window's light.
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), Paint().apply {
            shader = LinearGradient(0f, 0f, 0f, height.toFloat(), 0xFF8A8278.toInt(), 0xFF4A443D.toInt(), Shader.TileMode.CLAMP)
        })
        canvas.drawCircle(width * .78f, height * .2f, height * .6f, Paint().apply {
            shader = RadialGradient(width * .78f, height * .2f, height * .6f, 0x66FFF4E0, 0x00FFF4E0, Shader.TileMode.CLAMP)
        })
        // The headset clips the window to its panel and to visionOS's corners; drawing in software does neither.
        canvas.save(); canvas.translate(windowLeft, windowTop)
        val corner = CameoSpatial.WINDOW_CORNER_POINTS * unit
        canvas.clipPath(android.graphics.Path().apply { addRoundRect(0f, 0f, 1920f, 1080f, corner, corner, android.graphics.Path.Direction.CW) })
        window.draw(canvas); canvas.restore()
        canvas.save()
        canvas.translate(windowLeft - (CameoQuestTabBar.COLLAPSED + 20f) * unit, windowTop + 540f - tabBar.height * tabScale / 2f)
        canvas.scale(tabScale, tabScale); tabBar.draw(canvas); canvas.restore()
        canvas.save()
        canvas.translate(windowLeft + 960f - windowBar.width * tabScale / 2f, windowTop + 1080f)
        canvas.scale(tabScale, tabScale); windowBar.draw(canvas); canvas.restore()
        File(folder, name).outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
