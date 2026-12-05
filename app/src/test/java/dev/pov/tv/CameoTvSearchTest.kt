package dev.pov.tv

import android.app.Activity
import android.app.Dialog
import android.app.UiModeManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.Looper
import android.util.LruCache
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.pov.tv.data.AnimeCatalogApi
import dev.pov.tv.data.CatalogApi
import dev.pov.tv.data.MdbListApi
import dev.pov.tv.data.SecureStore
import dev.pov.tv.data.SimklApi
import dev.pov.tv.data.TraktApi
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowDialog
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w960dp-h540dp-land-television-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class CameoTvSearchTest {
    @Test fun `TV search mixes three catalogs and a result opens from the underlying catalog`() {
        val previous = "media:movie:tt1234501"
        val movie = "media:movie:tt1234502"
        val show = "media:series:tt1234503"
        val anime = "anime:90101"
        fixture(
            cinema = { url -> when {
                url.endsWith("/meta/movie/tt1234502.json") -> JSONObject().put("meta", media("tt1234502", "movie", "Orbit movie"))
                url.contains("/catalog/movie/") && url.contains("/search=") -> metas(media("tt1234502", "movie", "Orbit movie"))
                url.contains("/catalog/series/") && url.contains("/search=") -> metas(media("tt1234503", "series", "Orbit show"))
                url.contains("/catalog/movie/") -> metas(media("tt1234501", "movie", "Previous movie"))
                else -> error("Unexpected offline catalog request")
            } },
            anime = { animeResults("90101", "Orbit anime") },
        ).use { screen ->
            screen.click("nav:movie")
            screen.renderCompletedWork()
            assertTrue(screen.showing(previous))
            assertTrue(screen.view(previous).requestFocus())
            screen.click("nav:search")
            assertTrue(screen.input().isFocusable)
            screen.input().setText("Orbit")
            screen.input().onEditorAction(EditorInfo.IME_ACTION_SEARCH)
            screen.renderCompletedWork()
            assertTrue(listOf(movie, show, anime).all(screen::showing))
            // The kit's result tile: a 16:9 picture with its title centred under it at half strength.
            val tile = screen.view(movie) as android.view.ViewGroup
            val picture = (tile.getChildAt(0) as android.view.ViewGroup).getChildAt(0)
            assertEquals(410f / 231f, picture.width.toFloat() / picture.height, .04f)
            val name = tile.findViewWithTag<TextView>("tv:search:tile-title")
            assertEquals("Orbit movie", name.text.toString())
            assertEquals(CameoTvKit.TEXT_SECONDARY, name.currentTextColor)

            screen.click("tv:search:filter:series")
            screen.renderCompletedWork()
            assertTrue(screen.showing(show))
            assertFalse(screen.showing(movie) || screen.showing(anime))
            screen.click("tv:search:filter:anime")
            screen.renderCompletedWork()
            assertTrue(screen.showing(anime))
            assertFalse(screen.showing(movie) || screen.showing(show))
            screen.click("tv:search:filter:movie")
            screen.renderCompletedWork()
            assertTrue(screen.showing(movie))
            assertFalse(screen.showing(show) || screen.showing(anime))

            assertTrue(screen.view(movie).requestFocus())
            screen.click(movie)
            screen.renderCompletedWork()
            assertTrue(screen.showing("featured-hero"))
            screen.back()
            screen.renderCompletedWork()
            assertFalse(screen.showing("tv:search:input"))
            assertTrue(screen.showing(previous))
            assertTrue(screen.view("nav:movie").isSelected)
        }
    }

    @Test fun `a slow old TV search cannot replace a newer submission`() {
        val oldStarted = CountDownLatch(1)
        val releaseOld = CountDownLatch(1)
        val oldMovie = "media:movie:tt1234511"
        val newMovie = "media:movie:tt1234512"
        fixture(
            threads = 2,
            cinema = { url -> when {
                url.contains("/catalog/movie/") && url.contains("older") -> {
                    oldStarted.countDown()
                    // Even if the app interrupts the worker, the fake service still returns a late response.
                    try { check(releaseOld.await(5, TimeUnit.SECONDS)) }
                    catch (_: InterruptedException) { check(releaseOld.await(5, TimeUnit.SECONDS)) }
                    metas(media("tt1234511", "movie", "Old result"))
                }
                url.contains("/catalog/movie/") && url.contains("newer") -> metas(media("tt1234512", "movie", "New result"))
                url.contains("/catalog/series/") -> metas()
                else -> error("Unexpected offline search request")
            } },
            anime = { JSONObject("""{"data":[]}""") },
        ).use { screen ->
            try {
                screen.click("nav:search")
                screen.input().setText("older")
                screen.click("tv:search:key:submit")
                assertTrue(oldStarted.await(5, TimeUnit.SECONDS))
                screen.input().setText("newer")
                screen.click("tv:search:key:submit")
                screen.renderCompletedWork()
                assertTrue(screen.showing(newMovie))
                assertFalse(screen.showing(oldMovie))

                releaseOld.countDown()
                screen.worker.shutdown()
                assertTrue(screen.worker.awaitTermination(5, TimeUnit.SECONDS))
                screen.frame()
                assertEquals("newer", screen.input().text.toString())
                assertTrue(screen.showing(newMovie))
                assertFalse(screen.showing(oldMovie))
            } finally {
                releaseOld.countDown()
            }
        }
    }

    @Test fun `Anime Search opens with formats and debounced suggestions accessible by remote`() {
        val popular = "tv:search:suggestion:anime:90110"
        val suggestion = "tv:search:suggestion:anime:90111"
        val season = "anime:90111"
        val film = "anime:90112"
        val requests = ConcurrentLinkedQueue<String>()
        fixture(cinema = { error("Anime search should not request the movie or TV catalog") }, anime = { url ->
            requests += url
            if (url.contains("filter%5Btext%5D=Orbit")) JSONObject().put("data", JSONArray()
                .put(animeRecord("90111", "Orbit Season Two", "TV", "2024-04-06"))
                .put(animeRecord("90112", "Orbit: The Film", "movie", "2022-01-14")))
            else animeResults("90110", "Popular title")
        }).use { screen ->
            screen.click("nav:anime")
            screen.renderCompletedWork()
            screen.clickText("Search anime")
            screen.renderCompletedWork()
            assertEquals("Search anime", (screen.view("tv:search:heading") as TextView).text.toString())
            assertEquals("Enter an anime title", screen.input().hint.toString())
            assertFalse(screen.showing("tv:search:filter:movie"))
            assertEquals("Series & seasons", (screen.view("tv:search:anime-type:series") as TextView).text.toString())
            assertTrue(screen.view("tv:search:anime-type:all").isSelected)
            assertTrue(screen.showing(popular))

            screen.input().setText("Orb")
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(150))
            screen.input().setText("Orbit")
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(350))
            screen.renderCompletedWork()
            assertFalse(screen.showing(popular))
            assertTrue(screen.showing(suggestion))
            assertEquals("Orbit Season Two, Series / season · 2024", screen.view(suggestion).contentDescription.toString())
            assertEquals(1, requests.count { it.contains("filter%5Btext%5D=") })

            assertTrue(screen.view("tv:search:anime-type:all").requestFocus())
            assertTrue(screen.dispatch(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN)))
            // The scope bar stands in the middle of the page, as in the kit, so Down lands on the suggestion under it.
            assertTrue("Down from the formats reaches a suggestion", (screen.focused()?.tag as? String)?.startsWith("tv:search:suggestion:") == true)
            assertTrue(screen.view(suggestion).isClickable)

            screen.input().onEditorAction(EditorInfo.IME_ACTION_SEARCH)
            screen.renderCompletedWork()
            assertFalse(screen.showing(suggestion))
            assertTrue(screen.showing(season))
            assertTrue(screen.showing(film))
            assertEquals(1, requests.count { it.contains("filter%5Btext%5D=") })
            screen.click("tv:search:anime-type:movie")
            screen.renderCompletedWork()
            assertFalse(screen.showing(season))
            assertTrue(screen.showing(film))
        }
    }

    @Test fun `late anime suggestions cannot replace a newer draft or its selected title`() {
        val owner = Robolectric.buildActivity(Activity::class.java).setup().visible()
        val activity = owner.get()
        try {
            val body = LinearLayout(activity)
            activity.setContentView(body)
            val replies = mutableMapOf<String, (Result<TvSearchPage>) -> Unit>()
            CameoTvSearch(activity, ThemeSpec.CAMEO_GLASS, TvSearchState(TvSearchFilter.ANIME, animeOnly = true),
                fetch = { request, reply ->
                    replies[request.query] = reply
                    CompletableFuture<Unit>()
                }, loadImage = { _, _ -> },
            ).mount(body, openKeyboard = false)
            val input = body.findViewWithTag<EditText>("tv:search:input")
            val main = shadowOf(Looper.getMainLooper())
            input.setText("older")
            main.idleFor(Duration.ofMillis(350))
            input.setText("newer")
            main.idleFor(Duration.ofMillis(350))
            var opened: Any? = null
            val current = TvSearchTitle("anime:90121", "Newer anime", "Anime movie · 2025", "") {
                opened = it.getTag(R.id.cameo_artwork_origin)
            }
            val obsolete = TvSearchTitle("anime:90122", "Older anime", "Series / season · 2020", "") {
                fail("The old result must not be present or openable")
            }
            replies.getValue("newer")(Result.success(TvSearchPage(listOf(current))))
            replies.getValue("older")(Result.success(TvSearchPage(listOf(obsolete))))
            assertNull(body.findViewWithTag<View>("tv:search:suggestion:anime:90122"))
            val result = requireNotNull(body.findViewWithTag<View>("tv:search:suggestion:anime:90121"))
            assertTrue(result.performClick())
            assertEquals("tv:search:suggestion:anime:90121", opened)
        } finally {
            owner.pause().stop().destroy()
        }
    }

    @Test fun `Anime search opens the inline keyboard on Select and retains the draft when Done is chosen`() {
        val animeTag = "anime:90131"
        fixture(
            cinema = { error("Anime search should not request the movie or TV catalog") },
            anime = { url ->
                if (url.contains("filter%5Btext%5D=orbit")) animeResults("90131", "Orbit Season Three")
                else animeResults("90130", "Popular title")
            },
        ).use { screen ->
            screen.click("nav:anime")
            screen.renderCompletedWork()
            screen.clickText("Search anime")
            screen.renderCompletedWork()
            assertFalse(screen.showing(KEYBOARD))
            assertFalse(screen.input().showSoftInputOnFocus)

            screen.pressSelect("tv:search:input")
            assertTrue(screen.showing(KEYBOARD))
            assertSame(screen.view("tv:search:key:A"), screen.focused())
            listOf("O", "R", "B", "X", "delete").forEach(screen::key)
            assertEquals("orb", screen.input().text.toString())

            screen.key("hide")
            assertFalse(screen.showing(KEYBOARD))
            assertSame(screen.input(), screen.focused())
            assertEquals("orb", screen.input().text.toString())

            screen.pressSelect("tv:search:input")
            assertTrue(screen.showing(KEYBOARD))
            listOf("I", "T", "submit").forEach(screen::key)
            screen.renderCompletedWork()
            assertFalse(screen.showing(KEYBOARD))
            assertEquals("orbit", screen.input().text.toString())
            assertTrue(screen.showing(animeTag))

            screen.back()
            screen.renderCompletedWork()
            assertFalse(screen.showing("tv:search:input"))
            assertTrue(screen.view("nav:anime").isSelected)
        }
    }

    @Test fun `Back closes contextual search in one press without replacing the underlying movie view`() {
        val previous = "media:movie:tt1234520"
        val movie = "media:movie:tt1234521"
        fixture(
            cinema = { url -> when {
                url.endsWith("/catalog/movie/top/search=hi.json") -> metas(media("tt1234521", "movie", "High Moon"))
                url.endsWith("/catalog/movie/top/skip=0.json") -> metas(media("tt1234520", "movie", "Previous movie"))
                else -> metas()
            } },
            anime = { JSONObject("""{"data":[]}""") },
        ).use { screen ->
            screen.click("nav:movie")
            screen.renderCompletedWork()
            val poster = screen.view(previous)
            assertTrue(poster.requestFocus())
            screen.click("nav:search")
            assertTrue(screen.showing(KEYBOARD))
            assertFalse(screen.input().showSoftInputOnFocus)
            screen.key("G")

            screen.key("hide")
            assertFalse(screen.showing(KEYBOARD))
            assertEquals("g", screen.input().text.toString())
            screen.pressSelect("tv:search:input")
            assertTrue(screen.showing(KEYBOARD))
            assertEquals("g", screen.input().text.toString())

            screen.back()
            screen.renderCompletedWork()
            assertFalse(screen.showing("tv:search:input"))
            assertTrue(screen.view("nav:movie").isSelected)
            assertSame(poster, screen.view(previous))
            assertSame(poster, screen.focused())

            screen.click("catalog:search:movie")
            assertTrue(screen.showing(KEYBOARD))
            assertTrue(screen.view("tv:search:filter:movie").isSelected)
            listOf("H", "I", "submit").forEach(screen::key)
            screen.renderCompletedWork()
            assertTrue(screen.showing(movie))
            assertFalse(screen.showing(KEYBOARD))
        }
    }

    @Test fun `live TV suggestions mix movies and shows in All without taking focus from the keyboard`() {
        val movie = "media:movie:tt1234531"
        val show = "media:series:tt1234532"
        val anime = "anime:90133"
        val requests = ConcurrentLinkedQueue<String>()
        fixture(cinema = { url ->
            requests += url
            when {
                url.endsWith("/catalog/movie/top/search=orbit.json") -> metas(media("tt1234531", "movie", "Orbit movie"))
                url.endsWith("/catalog/series/top/search=orbit.json") -> metas(media("tt1234532", "series", "Orbit TV show"))
                else -> metas()
            }
        }, anime = { url ->
            if (url.contains("filter%5Btext%5D=orbit")) animeResults("90133", "Orbit anime")
            else JSONObject("""{"data":[]}""")
        }).use { screen ->
            screen.click("nav:search")
            listOf("O", "R", "B", "I", "T").forEach(screen::key)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(350))
            screen.renderCompletedWork()
            assertTrue(screen.showing(KEYBOARD))
            assertSame(screen.view("tv:search:key:T"), screen.focused())
            assertTrue(listOf(movie, show, anime).all { screen.showing("tv:search:suggestion:$it") })

            screen.click("tv:search:filter:series")
            assertEquals("Enter a TV show title", screen.input().hint.toString())
            assertTrue(screen.showing("tv:search:suggestion:$show"))
            assertFalse(screen.showing("tv:search:suggestion:$movie"))
            screen.key("submit")
            screen.renderCompletedWork()
            assertTrue(screen.showing(show))
            assertFalse(screen.showing(movie))
            assertEquals(2, requests.count { it.contains("/search=") })
        }
    }

    private class Screen(val activity: MainActivity, val root: FrameLayout, val worker: ExecutorService) : AutoCloseable {
        private val body = field(activity, "body") as View

        private fun overlay(): Dialog? = ShadowDialog.getLatestDialog()?.takeIf {
            it.isShowing && it.window?.decorView?.findViewWithTag<View>("tv:search:overlay") != null
        }
        private fun find(tag: String): View? = overlay()?.window?.decorView?.findViewWithTag<View>(tag) ?: root.findViewWithTag(tag)
        fun view(tag: String): View = requireNotNull(find(tag)) { "Expected view $tag" }
        fun input() = view("tv:search:input") as EditText
        fun showing(tag: String) = find(tag)?.isShown == true
        fun focused(): View? = overlay()?.window?.decorView?.findFocus() ?: root.findFocus()
        fun dispatch(event: KeyEvent) = overlay()?.dispatchKeyEvent(event) ?: activity.dispatchKeyEvent(event)
        fun back() {
            if (overlay() != null) {
                assertTrue(dispatch(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK)))
                assertTrue(dispatch(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK)))
            } else activity.onBackPressed()
            frame()
        }
        fun click(tag: String) {
            assertTrue("Activate $tag", view(tag).performClick())
            frame()
        }
        fun pressSelect(tag: String) {
            assertTrue("Focus $tag", view(tag).requestFocus())
            for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
                assertTrue("Select $tag, action $action",
                    dispatch(KeyEvent(action, KeyEvent.KEYCODE_DPAD_CENTER)))
            }
            frame()
        }
        fun key(name: String) = pressSelect("tv:search:key:$name")
        fun clickText(label: String) {
            fun find(node: View): View? {
                if (node is TextView && node.isClickable && node.text.toString() == label) return node
                if (node is ViewGroup) {
                    for (index in 0 until node.childCount) find(node.getChildAt(index))?.let { return it }
                }
                return null
            }
            assertTrue("Activate $label", requireNotNull(find(root)).performClick())
            frame()
        }
        fun renderCompletedWork() {
            worker.submit {}.get(5, TimeUnit.SECONDS)
            frame()
        }
        fun frame() {
            layout()
            shadowOf(Looper.getMainLooper()).idle()
            layout()
            body.viewTreeObserver.dispatchOnPreDraw()
        }
        private fun layout() {
            root.measure(View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(540, View.MeasureSpec.EXACTLY))
            root.layout(0, 0, 960, 540)
            overlay()?.window?.decorView?.let { pane ->
                pane.measure(View.MeasureSpec.makeMeasureSpec(884, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(476, View.MeasureSpec.EXACTLY))
                pane.layout(0, 0, 884, 476)
                pane.viewTreeObserver.dispatchOnPreDraw()
            }
        }
        override fun close() {
            overlay()?.dismiss()
            for (name in listOf("worker", "images", "authWorker")) (field(activity, name) as ExecutorService).shutdownNow()
            activity.finish()
        }
    }

    private fun fixture(threads: Int = 1, cinema: (String) -> JSONObject, anime: (String) -> JSONObject): Screen {
        val owner = Robolectric.buildActivity(MainActivity::class.java)
        val activity = owner.get()
        shadowOf(requireNotNull(activity.getSystemService(UiModeManager::class.java)))
            .setCurrentModeType(Configuration.UI_MODE_TYPE_TELEVISION)
        activity.setTheme(R.style.AppTheme)
        val store = SecureStore(activity)
        val worker = Executors.newFixedThreadPool(threads)
        (field(activity, "worker") as ExecutorService).shutdownNow()
        set(activity, "worker", worker)
        set(activity, "theme", ThemeSpec.CAMEO_GLASS)
        set(activity, "publicPreview", true)
        set(activity, "playbackPreferences", PlaybackPreferences(activity))
        set(activity, "library", CameoLibraryStore(store))
        set(activity, "trakt", TraktApi(store))
        set(activity, "mdblist", MdbListApi(store))
        set(activity, "simkl", SimklApi(store))
        set(activity, "catalog", CatalogApi(cinema))
        set(activity, "anime", AnimeCatalogApi(publicJson = anime, lookupId = { _, _, _ -> null }))
        @Suppress("UNCHECKED_CAST")
        val cache = field(activity, "bitmapCache") as LruCache<String, Bitmap>
        cache.put(ARTWORK, Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888))
        MainActivity::class.java.getDeclaredMethod("shell").apply { isAccessible = true }.invoke(activity)
        owner.visible().windowFocusChanged(true)
        set(activity, "publicPreview", false)
        return Screen(activity, field(activity, "shellRoot") as FrameLayout, worker).also { it.frame() }
    }

    private companion object {
        const val ARTWORK = "https://fixture.invalid/tv-search-poster.png"
        const val KEYBOARD = "tv:search:keyboard"
        fun media(id: String, type: String, name: String) =
            JSONObject().put("id", id).put("type", type).put("name", name).put("poster", ARTWORK)

        fun metas(vararg items: JSONObject) = JSONObject().put("metas", JSONArray(items.toList()))

        fun animeResults(id: String, title: String): JSONObject =
            JSONObject().put("data", JSONArray().put(animeRecord(id, title)))

        fun animeRecord(id: String, title: String, subtype: String = "TV", startDate: String = ""): JSONObject {
            val attributes = JSONObject().put("canonicalTitle", title).put("subtype", subtype).put("startDate", startDate)
                .put("posterImage", JSONObject().put("original", ARTWORK))
            return JSONObject().put("id", id).put("type", "anime").put("attributes", attributes)
        }

        fun field(activity: MainActivity, name: String) =
            MainActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.get(activity)

        fun set(activity: MainActivity, name: String, value: Any) =
            MainActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.set(activity, value)
    }
}
