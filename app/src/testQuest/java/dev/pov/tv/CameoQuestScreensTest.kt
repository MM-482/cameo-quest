package dev.pov.tv

import android.app.Activity
import android.app.UiModeManager
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import dev.pov.tv.data.CatalogApi
import dev.pov.tv.data.MdbListApi
import dev.pov.tv.data.MediaItemData
import dev.pov.tv.data.ProviderHub
import dev.pov.tv.data.SecureStore
import dev.pov.tv.data.SimklApi
import dev.pov.tv.data.TorBoxApi
import dev.pov.tv.data.TraktApi
import org.json.JSONObject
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
import java.time.Duration
import java.util.concurrent.ExecutorService
import kotlin.math.roundToInt

/**
 * Cameo's screens as the Quest's window shows them, on Main's real shell at the window's 1920 x 1080 pixels. With
 * CAMEO_RENDER_DIR set each is saved over a stand-in room (renders of fixture data, not captures from a headset).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w960dp-h540dp-land-television-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class CameoQuestScreensTest {
    private val out = System.getenv("CAMEO_RENDER_DIR")?.takeIf(String::isNotBlank)?.let(::File)

    @Test fun `the Quest's screens`() = withScreen { activity, root ->
        assertTrue(CameoSpatial.active)
        invoke(activity, "settings")
        frame(root)
        export(root, "quest-settings.png")

        val library = field(activity, "library") as CameoLibraryStore
        listOf(MediaItemData("tt0000101", "movie", "Oldest Film", "2001"), MediaItemData("tt0000102", "series", "Middle Show", "2012"),
            MediaItemData("tt0000103", "movie", "Newest Film", "2024")).forEach { library.setWatchlist(it, true) }
        set(activity, "publicPreview", false)
        invoke(activity, "libraryPage")
        frame(root)
        export(root, "quest-library.png")
        set(activity, "publicPreview", true)

        val metas = (1..14).joinToString(",") { "{\"id\":\"tt90000$it\",\"type\":\"movie\",\"name\":\"Film $it\",\"releaseInfo\":\"2025\",\"poster\":\"https://fixture.example/p$it.jpg\"}" }
        set(activity, "catalog", CatalogApi { JSONObject("{\"metas\":[" + metas + "]}") })
        MainActivity::class.java.getDeclaredMethod("catalogPage", String::class.java, String::class.java,
            Int::class.javaPrimitiveType, String::class.java).apply { isAccessible = true }.invoke(activity, "movie", "", 0, "")
        frame(root)
        export(root, "quest-movies.png")

        MainActivity::class.java.getDeclaredMethod("tvSearch", TvSearchState::class.java, Boolean::class.javaPrimitiveType)
            .apply { isAccessible = true }.invoke(activity, TvSearchState(), false)
        frame(root)
        export(root, "quest-search.png")

        invoke(activity, "sourceChoiceAudit")
        frame(root)
        export(root, "quest-sources.png")
    }

    @Test fun `the Quest's title page`() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        shadowOf(requireNotNull(activity.getSystemService(UiModeManager::class.java))).setCurrentModeType(Configuration.UI_MODE_TYPE_TELEVISION)
        val renderer = CameoTvRenderer(activity, ThemeSpec.CAMEO_AURORA)
        val labels = mapOf("home" to "Home", "movie" to "Movies", "series" to "Shows", "anime" to "Anime", "library" to "Library",
            "search" to "Search", "settings" to "Settings")
        val shell = renderer.shell(labels.map { (key, label) -> ConceptDestination(key, label) {} }) { "series" }
        val item = MediaItemData("tt7654321", "series", "Harbour Lights", "2025", "https://public-fixture.example/s.jpg",
            "https://public-fixture.example/s-backdrop.jpg",
            "When the lamp at Carrow Point goes dark for the first time in ninety years, the keeper's daughter comes home to " +
                "a town that has been keeping more than one secret from the sea. A slow, salt-stained mystery in six parts.",
            listOf("Drama", "Mystery"), "52 min", "8.1")
        shell.body.setPadding(0, 56, 0, 0)
        activity.setContentView(shell.root)
        frame(shell.root)
        renderer.titleHero(shell.body, item, { image, address -> image.setImageDrawable(still(activity, address)) })
        renderer.titleActions(shell.body, "Play S1 E1" to {}, false, { true }, "Browse Episodes" to {}) {}
        frame(shell.root)
        export(shell.root, "quest-title.png")
        activity.finish()
    }

    private fun withScreen(test: (MainActivity, FrameLayout) -> Unit) {
        val owner = Robolectric.buildActivity(MainActivity::class.java)
        val activity = owner.get()
        shadowOf(requireNotNull(activity.getSystemService(UiModeManager::class.java))).setCurrentModeType(Configuration.UI_MODE_TYPE_TELEVISION)
        activity.setTheme(R.style.AppTheme)
        activity.getSharedPreferences("pov_appearance", Context.MODE_PRIVATE).edit().clear().putString("theme", ThemeSpec.CAMEO_GLASS.id).commit()
        val preferences = ThemePreferences(activity)
        val store = SecureStore(activity)
        set(activity, "themePreferences", preferences)
        set(activity, "theme", preferences.selectedCameoTv())
        set(activity, "publicPreview", true)
        set(activity, "playbackPreferences", PlaybackPreferences(activity))
        val saved = object : CameoLibraryStorage {
            var value = "{}"
            override fun read() = value
            override fun write(value: String) { this.value = value }
        }
        set(activity, "library", CameoLibraryStore(saved))
        set(activity, "store", store)
        set(activity, "torbox", TorBoxApi(store))
        set(activity, "providers", ProviderHub(store))
        set(activity, "trakt", TraktApi(store))
        set(activity, "mdblist", MdbListApi(store))
        set(activity, "simkl", SimklApi(store))
        try {
            invoke(activity, "shell")
            owner.visible().windowFocusChanged(true)
            shadowOf(Looper.getMainLooper()).idle()
            val root = field(activity, "shellRoot") as FrameLayout
            frame(root)
            test(activity, root)
        } finally {
            listOf("worker", "images", "authWorker").forEach { (field(activity, it) as ExecutorService).shutdownNow() }
            activity.finish()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun still(context: Context, address: String): BitmapDrawable {
        val hue = (address.hashCode() and 0x7FFFFFFF) % 360
        val bitmap = Bitmap.createBitmap(64, 36, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).drawRect(0f, 0f, 64f, 36f, Paint().apply {
            shader = LinearGradient(0f, 0f, 64f, 36f, Color.HSVToColor(floatArrayOf(hue.toFloat(), .55f, .62f)),
                Color.HSVToColor(floatArrayOf((hue + 48f) % 360f, .65f, .28f)), Shader.TileMode.CLAMP)
        })
        return BitmapDrawable(context.resources, bitmap)
    }

    private fun frame(root: View) {
        repeat(2) {
            root.measure(View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY))
            root.layout(0, 0, 1920, 1080)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))
        }
    }

    /** The window over a stand-in room, clipped to visionOS's window corners as the headset shows it. */
    private fun export(root: View, name: String) {
        val folder = out ?: return
        check(folder.mkdirs() || folder.isDirectory)
        val margin = 80
        val bitmap = Bitmap.createBitmap(1920 + margin * 2, 1080 + margin * 2, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawRect(0f, 0f, bitmap.width.toFloat(), bitmap.height.toFloat(), Paint().apply {
            shader = LinearGradient(0f, 0f, 0f, bitmap.height.toFloat(), 0xFF8A8278.toInt(), 0xFF4A443D.toInt(), Shader.TileMode.CLAMP)
        })
        canvas.save(); canvas.translate(margin.toFloat(), margin.toFloat())
        val corner = CameoSpatial.WINDOW_CORNER_POINTS * 1.5f
        canvas.clipPath(Path().apply { addRoundRect(0f, 0f, 1920f, 1080f, corner, corner, Path.Direction.CW) })
        root.draw(canvas)
        canvas.restore()
        File(folder, name).outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }

    private fun invoke(activity: MainActivity, name: String) = MainActivity::class.java.getDeclaredMethod(name).apply { isAccessible = true }.invoke(activity)
    private fun field(activity: MainActivity, name: String) = MainActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.get(activity)
    private fun set(activity: MainActivity, name: String, value: Any?) = MainActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.set(activity, value)
}
