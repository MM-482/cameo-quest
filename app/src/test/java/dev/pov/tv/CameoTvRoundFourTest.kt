package dev.pov.tv

import android.app.UiModeManager
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import dev.pov.tv.data.CatalogApi
import dev.pov.tv.data.MdbListApi
import dev.pov.tv.data.MediaItemData
import dev.pov.tv.data.ProviderHub
import dev.pov.tv.data.TorBoxApi
import dev.pov.tv.data.SecureStore
import dev.pov.tv.data.SimklApi
import dev.pov.tv.data.TraktApi
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowDialog
import java.io.File
import java.time.Duration
import java.util.concurrent.ExecutorService

/**
 * The fourth round of tvOS screens, on Main's real shell at the TV's 1920x1080. With CAMEO_RENDER_DIR set, each
 * check also saves its picture there (native test renders of fixture data, not physical-TV captures).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w960dp-h540dp-land-television-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class CameoTvRoundFourTest {
    private val out = System.getenv("CAMEO_RENDER_DIR")?.takeIf(String::isNotBlank)?.let(::File)

    @Test fun `Settings holds a large icon on the left and plain rows on the right that light up under focus`() =
        withScreen { activity, root ->
            invoke(activity, "settings")
            frame(root)
            val icon = requireNotNull(root.findViewWithTag<View>("cameo-tv:settings-icon:gear"))
            val rows = descendants(root).filter { (it.tag as? String)?.startsWith("action:") == true && it.isFocusable && it.isShown }
            assertTrue(rows.size > 8)
            val width = root.width
            assertTrue("The icon stays in the left half", bounds(root, icon).right < width * .46f)
            assertTrue("Rows fill the right half", rows.all { bounds(root, it).left >= width * .44f })
            val heading = descendants(root).filterIsInstance<TextView>().first { it.text == "Settings" }
            assertEquals("The title is centred over the whole screen", width / 2f, bounds(root, heading).exactCenterX(), width * .02f)
            assertFalse("A resting row has no plate", rows.first().background.state.contains(android.R.attr.state_focused))
            export(root, "settings.png")
            assertTrue(rows.first().requestFocus())
            frame(root)
            export(root, "settings-focus.png")
        }

    @Test fun `typing opens tvOS's full-screen keyboard and Save hands back the line`() = withScreen { activity, _ ->
        var saved: String? = null
        val typing = MainActivity::class.java.getDeclaredMethod("inputSetting", String::class.java, String::class.java,
            String::class.java, Boolean::class.javaPrimitiveType, Boolean::class.javaPrimitiveType, Function1::class.java)
        typing.isAccessible = true
        typing.invoke(activity, "Add profile", "Profile name", "", false, true, { value: String -> saved = value })
        val dialog = ShadowDialog.getLatestDialog()
        val decor = requireNotNull(dialog.window).decorView as ViewGroup
        frame(decor)
        val field = requireNotNull(decor.findViewWithTag<EditText>("cameo-tv:text-entry:field"))
        listOf("A", "L", "E", "X").forEach { requireNotNull(decor.findViewWithTag<View>("tv:search:key:$it")).performClick() }
        // A name gets its capital at the start of the word; the other letters stay small.
        assertEquals("Alex", field.text.toString())
        frame(decor)
        export(decor, "typing.png")
        requireNotNull(decor.findViewWithTag<View>("tv:search:key:submit")).performClick()
        assertEquals("Alex", saved)
        assertFalse(dialog.isShowing)
    }

    @Test fun `Search's keys start at the page margin with the microphone where the kit has its glyph key`() = withScreen { activity, root ->
        // A TV that can listen: any app answering the speech request.
        shadowOf(activity.packageManager).addResolveInfoForIntent(
            android.content.Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH),
            android.content.pm.ResolveInfo().apply {
                activityInfo = android.content.pm.ActivityInfo().apply { packageName = "voice.fixture"; name = "Listen" }
            })
        requireNotNull(root.findViewWithTag<View>("nav:search")).performClick()
        val decor = requireNotNull(ShadowDialog.getLatestDialog().window).decorView as ViewGroup
        frame(decor)
        fun left(tag: String) = bounds(decor, requireNotNull(decor.findViewWithTag<View>(tag)) { tag }).left.toFloat()
        // The kit's Search row, in its own points: glyph key from 80, "123" from 146.3, SPACE from 233.1, the first
        // letter's cell from 349.1 (its plate reaches 6 further out), delete's plate from 1724.3.
        assertEquals(80f, left("tv:search:key:dictate"), 2f)
        assertEquals(146.3f, left("tv:search:key:mode"), 2f)
        assertEquals(233.1f, left("tv:search:key:space"), 2f)
        assertEquals(343.1f, left("tv:search:key:A"), 2f)
        assertEquals(1724.3f, left("tv:search:key:delete"), 3f)
        // Where the kit's bar has its hint, right-aligned to the page margin.
        val phone = requireNotNull(decor.findViewWithTag<TextView>("tv:search:phone"))
        assertEquals(1838f, bounds(decor, phone).right.toFloat(), 2f)
        assertEquals(CameoTvKit.TEXT_TERTIARY, phone.currentTextColor)
        assertTrue("The bar keeps one way to submit: the key under the row", decor.findViewWithTag<View>("tv:search:submit") == null)
        export(decor, "search.png")
    }

    @Test fun `a household PIN is typed on the kit's PIN screen with a box for every digit`() = withScreen { activity, _ ->
        var saved: String? = null
        val typing = MainActivity::class.java.getDeclaredMethod("inputSetting", String::class.java, String::class.java,
            String::class.java, Boolean::class.javaPrimitiveType, Boolean::class.javaPrimitiveType, Function1::class.java)
        typing.isAccessible = true
        typing.invoke(activity, "Household PIN", "4 to 8 digits", "", true, true, { value: String -> saved = value })
        val dialog = ShadowDialog.getLatestDialog()
        val decor = requireNotNull(dialog.window).decorView as ViewGroup
        frame(decor)
        val boxes = requireNotNull(decor.findViewWithTag<CameoTvPinBoxes>("cameo-tv:text-entry:pin"))
        assertEquals(4, boxes.boxes)
        // The kit's PIN entry, in its own points: title from 168, boxes 437 to 617, digits' plates from 712, button from 866.
        assertEquals(168f, bounds(decor, requireNotNull(decor.findViewWithTag<View>("cameo-tv:text-entry:title"))).top.toFloat(), 2f)
        assertEquals(437f, bounds(decor, boxes).top.toFloat(), 2f)
        assertEquals(180, boxes.height)
        // Only the ten digits, delete and one button: no letters and no line of text.
        assertTrue(decor.findViewWithTag<View>("tv:search:key:A") == null)
        assertTrue(decor.findViewWithTag<View>("cameo-tv:text-entry:field") == null)
        assertEquals(712f, bounds(decor, requireNotNull(decor.findViewWithTag<View>("tv:search:key:1"))).top.toFloat(), 2f)
        listOf("4", "0", "7", "1", "9").forEach { requireNotNull(decor.findViewWithTag<View>("tv:search:key:$it")).performClick() }
        assertEquals(5, boxes.typed)
        assertEquals("A fifth digit gets a fifth box", 5, boxes.boxes)
        frame(decor)
        export(decor, "pin.png")
        val done = requireNotNull(decor.findViewWithTag<View>("tv:search:key:submit"))
        assertEquals(866f, bounds(decor, done).top.toFloat(), 2f)
        assertEquals(500, done.width)
        done.performClick()
        assertEquals("40719", saved)
        assertFalse(dialog.isShowing)
    }

    @Test fun `Library lists its collections down the left and shows the newest titles first beside them`() =
        withScreen(publicPreview = false) { activity, root ->
            val library = field(activity, "library") as CameoLibraryStore
            listOf(
                MediaItemData("tt0000101", "movie", "Oldest Film", "2001"),
                MediaItemData("tt0000102", "series", "Middle Show", "2012"),
                MediaItemData("tt0000103", "movie", "Newest Film", "2024"),
            ).forEach { library.setWatchlist(it, true) }
            invoke(activity, "libraryPage")
            frame(root)
            val sidebar = requireNotNull(root.findViewWithTag<View>(CameoTvLibrarySidebar.TAG))
            assertTrue(bounds(root, sidebar).right < root.width * .32f)
            val recent = requireNotNull(root.findViewWithTag<View>("library:section:recent"))
            assertTrue(recent.isSelected)
            val grid = descendants(root).filterIsInstance<CameoTvCatalogGrid>().single()
            assertEquals(3, grid.childCount)
            assertTrue("Newest first", grid.getChildAt(0).contentDescription?.contains("Newest Film") == true ||
                descendants(grid.getChildAt(0)).filterIsInstance<TextView>().any { it.text == "Newest Film" })
            export(root, "library.png")
            assertTrue(requireNotNull(root.findViewWithTag<View>("library:section:movies")).requestFocus())
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(CameoTvLibrarySidebar.DWELL_MS + 50))
            frame(root)
            assertEquals(2, descendants(root).filterIsInstance<CameoTvCatalogGrid>().single().childCount)
            assertTrue(descendants(root).filterIsInstance<TextView>().any { it.text == "Movies" && it.textSize > 40 })
            export(root, "library-movies.png")
        }

    @Test fun `Movies opens on one glass segmented bar of genres`() = withScreen { activity, root ->
        set(activity, "catalog", CatalogApi { JSONObject("""{"metas":[]}""") })
        MainActivity::class.java.getDeclaredMethod("catalogPage", String::class.java, String::class.java,
            Int::class.javaPrimitiveType, String::class.java).apply { isAccessible = true }.invoke(activity, "movie", "", 0, "")
        frame(root)
        val bar = requireNotNull(root.findViewWithTag<ViewGroup>("cameo-tv:segmented-bar"))
        val labels = (0 until bar.childCount).map { (bar.getChildAt(it) as TextView).text.toString() }
        assertEquals(listOf("Search", "All", "Action", "Comedy", "Drama", "Thriller", "Sci-Fi", "Animation", "More Genres"), labels)
        val last = bar.getChildAt(bar.childCount - 1)
        assertTrue("The whole bar fits on the screen", bounds(root, last).right <= root.width - 96)
        assertTrue((bar.getChildAt(1) as TextView).isSelected)
        export(root, "movies-bar.png")
    }

    @Test fun `source versions are glass cards carrying the badges their names advertise`() = withScreen { activity, root ->
        invoke(activity, "sourceChoiceAudit")
        frame(root)
        val rows = descendants(root).filterIsInstance<TvChoiceRow>()
        assertEquals(70, rows.size)
        assertTrue(descendants(rows.first()).filterIsInstance<TextView>().any { it.text == "4K" })
        assertTrue(descendants(rows.last()).filterIsInstance<TextView>().any { it.text == "HD" })
        assertTrue(rows.first().requestFocus())
        frame(root)
        export(root, "sources.png")
    }

    @Test fun `an alert stands centred over the darkened page`() = withScreen { activity, root ->
        invoke(activity, "settings")
        frame(root)
        CameoPanels.builder(activity, ThemeSpec.CAMEO_GLASS).setTitle("Public metadata cache")
            .setMessage("12 entries · 3 MB. Only public title metadata is cached.")
            .setPositiveButton("Clear cache", null).setNegativeButton("Close", null).show()
        val decor = requireNotNull(ShadowDialog.getLatestDialog().window).decorView as ViewGroup
        frame(decor)
        assertNotNull(decor.findViewWithTag<View>("cameo:tv-alert"))
        export(decor, "alert.png")
    }

    private fun withScreen(publicPreview: Boolean = true, test: (MainActivity, FrameLayout) -> Unit) {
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
        // The library is kept in memory: the test machine cannot encrypt account data.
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
            set(activity, "publicPreview", publicPreview)
            val root = field(activity, "shellRoot") as FrameLayout
            frame(root)
            test(activity, root)
        } finally {
            listOf("worker", "images", "authWorker").forEach { (field(activity, it) as ExecutorService).shutdownNow() }
            activity.finish()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun frame(root: View) {
        repeat(2) {
            root.measure(View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY))
            root.layout(0, 0, 1920, 1080)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))
        }
    }

    private fun export(root: View, name: String) {
        val folder = out ?: return
        check(folder.mkdirs() || folder.isDirectory)
        val bitmap = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(0xFF101012.toInt())
        root.draw(canvas)
        File(folder, name).outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }

    private fun bounds(root: ViewGroup, view: View) = Rect(0, 0, view.width, view.height).also { root.offsetDescendantRectToMyCoords(view, it) }
    private fun descendants(view: View): List<View> = listOf(view) + if (view is ViewGroup)
        (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) } else emptyList()
    private fun invoke(activity: MainActivity, name: String) = MainActivity::class.java.getDeclaredMethod(name).apply { isAccessible = true }.invoke(activity)
    private fun field(activity: MainActivity, name: String) = MainActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.get(activity)
    private fun set(activity: MainActivity, name: String, value: Any?) = MainActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.set(activity, value)
}
