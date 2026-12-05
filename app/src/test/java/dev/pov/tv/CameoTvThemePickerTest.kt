package dev.pov.tv

import android.app.UiModeManager
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Looper
import android.util.LruCache
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ScrollView
import android.widget.TextView
import dev.pov.tv.data.CatalogApi
import dev.pov.tv.data.MdbListApi
import dev.pov.tv.data.PlaybackIdentity
import dev.pov.tv.data.SecureStore
import dev.pov.tv.data.SimklApi
import dev.pov.tv.data.TrackerCredentials
import dev.pov.tv.data.TraktApi
import dev.pov.tv.data.TraktCredentials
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
import org.robolectric.shadows.ShadowAlertDialog
import org.robolectric.shadows.ShadowDialog
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Main's actual renderer dispatch/picker, with no Activity startup or account/network calls. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w960dp-h540dp-land-television-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class CameoTvThemePickerTest {
    @Test fun `every removed TV theme opens a native Cameo shell with Cameo branding`() {
        listOf("glass", "essential", "premiere", "atelier", "horizon", "studio").forEach { savedId ->
            withScreen(savedId) { activity, root ->
                val expected = ThemeSpec.conceptFromId(savedId)
                assertEquals("cameo-tv:root:${expected.id}", root.tag)
                val labels = descendants(root).filterIsInstance<TextView>().map { it.text.toString() }
                assertTrue("Migrated shell must render the Cameo wordmark", "CAMEO" in labels)
                assertFalse("Removed POV branding must not be active", labels.any { it.equals("POV", ignoreCase = true) })
                assertEquals(expected.id, activity.getSharedPreferences("pov_appearance", Context.MODE_PRIVATE).getString("theme", null))
            }
        }
    }

    @Test fun `actual TV Appearance screen offers exactly five Cameo cards and no legacy previews`() {
        withScreen("studio") { activity, _ ->
            invoke(activity, "appearance")
            val root = field(activity, "shellRoot") as FrameLayout
            layout(root)
            val cards = descendants(root).filter { (it.tag as? String)?.startsWith("theme:") == true }
            assertEquals(5, cards.size)
            assertEquals(ThemeSpec.cameoTvThemes.map { "theme:${it.id}" }, cards.map { it.tag })
            assertTrue(cards.all { it.isClickable && it.isFocusable })
            cards.forEach { card ->
                val screen = Rect(0, 0, card.width, card.height)
                root.offsetDescendantRectToMyCoords(card, screen)
                assertTrue("${card.tag} fits in the TV viewport", Rect(0, 0, root.width, root.height).contains(screen))
            }
            assertEquals(ThemeSpec.cameoTvThemes.map { "Apply ${it.displayName} theme" }, cards.map { it.contentDescription.toString() })
            assertTrue(cards.first().isSelected)
            val preview = root.findViewWithTag<TextView>("tv-theme-preview-title")
            val saved = activity.getSharedPreferences("pov_appearance", Context.MODE_PRIVATE)
            assertTrue(cards.first().createAccessibilityNodeInfo().isChecked)
            cards.forEachIndexed { index, card ->
                assertTrue(card.requestFocus())
                assertEquals(ThemeSpec.cameoTvThemes[index].displayName, preview.text.toString())
                assertEquals(index == 0, card.isSelected)
                assertEquals(ThemeSpec.CAMEO_GLASS.id, saved.getString("theme", null))
                if (index < cards.lastIndex) assertEquals(cards[index + 1], TvChoiceList.findNext(root, card, View.FOCUS_DOWN))
            }
            val labels = descendants(root).filterIsInstance<TextView>().map { it.text.toString() }
            assertTrue(labels.containsAll(ThemeSpec.cameoTvThemes.map { it.displayName }))
        }
    }

    @Test fun `TV category activation preserves remote focus until Down enters content`() {
        withScreen(ThemeSpec.CAMEO_GLASS.id, attachWindow = true) { activity, root ->
            val body = field(activity, "body") as ViewGroup
            val movies = requireNotNull(root.findViewWithTag<View>("nav:movie"))
            val shows = requireNotNull(root.findViewWithTag<View>("nav:series"))
            val worker = Executors.newSingleThreadExecutor()
            (field(activity, "worker") as ExecutorService).shutdownNow()
            set(activity, "worker", worker)
            set(activity, "catalog", CatalogApi { JSONObject("""{"metas":[]}""") })

            fun open(tab: View) {
                assertTrue(tab.performClick())
                layout(root)
                worker.submit {}.get(5, TimeUnit.SECONDS)
                val main = shadowOf(Looper.getMainLooper())
                main.idle()
                layout(root)
                main.idle()
                assertTrue(descendants(body).filterIsInstance<TextView>().any { it.text.startsWith("No titles found") })
                assertTrue(tab.isSelected)
                assertSame("The activated TV tab keeps focus after the catalog renders", tab, root.findFocus())
            }

            assertTrue(movies.requestFocus())
            open(movies)
            assertSame("Right moves along the TV header", shows, movies.focusSearch(View.FOCUS_RIGHT))
            assertTrue(shows.requestFocus())
            open(shows)

            assertTrue(activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN)))
            assertEquals("Search shows", body.findFocus()?.contentDescription)
        }
    }

    @Test fun `Back from deep in TV Movies opens Home and the next Movies visit restores the poster`() {
        withScreen(ThemeSpec.CAMEO_GLASS.id, attachWindow = true) { activity, root ->
            val store = SecureStore(activity)
            set(activity, "publicPreview", false)
            set(activity, "history", PlaybackStore(activity))
            set(activity, "library", CameoLibraryStore(store))
            set(activity, "trakt", TraktApi(store))
            val artwork = "https://fixture.invalid/return-to-movies-poster.png"
            @Suppress("UNCHECKED_CAST")
            val cache = field(activity, "bitmapCache") as LruCache<String, Bitmap>
            val pixel = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
            listOf(artwork, "$artwork#tv:400", "$artwork#tv:960").forEach { cache.put(it, pixel) }
            val movieRootReads = AtomicInteger()
            val worker = Executors.newSingleThreadExecutor()
            (field(activity, "worker") as ExecutorService).shutdownNow()
            set(activity, "worker", worker)
            set(activity, "catalog", CatalogApi { url ->
                val metas = JSONArray()
                if (url.endsWith("/catalog/movie/top/skip=0.json")) {
                    movieRootReads.incrementAndGet()
                    for (index in 1..30) {
                        metas.put(JSONObject().put("id", "tt1234${index.toString().padStart(3, '0')}")
                            .put("type", "movie").put("name", "Fixture movie $index")
                            .put("poster", artwork).put("background", artwork))
                    }
                }
                JSONObject().put("metas", metas)
            })
            val body = field(activity, "body") as ViewGroup
            fun renderCompletedWork() {
                worker.submit {}.get(5, TimeUnit.SECONDS)
                shadowOf(Looper.getMainLooper()).idle()
                layout(root)
                body.viewTreeObserver.dispatchOnPreDraw()
            }

            val movies = requireNotNull(root.findViewWithTag<View>("nav:movie"))
            val home = requireNotNull(root.findViewWithTag<View>("nav:home"))
            assertTrue(movies.performClick())
            renderCompletedWork()
            assertTrue(movies.isSelected)
            val lastMovieTag = "media:movie:tt1234030"
            val initialGrid = requireNotNull(root.findViewWithTag<CameoTvCatalogGrid>("cameo-tv:catalog-grid"))
            // A virtual catalog intentionally has no View for an untouched offscreen title.
            val lastMovie = requireNotNull(initialGrid.materializeKey(lastMovieTag))
            assertTrue(lastMovie.requestFocus())
            val scroller = field(activity, "scroller") as ScrollView
            scroller.scrollTo(0, body.height)
            assertTrue("The root catalog was scrolled before pressing Back", scroller.scrollY > 0)
            assertSame(lastMovie, root.findFocus())

            activity.onBackPressed()
            renderCompletedWork()
            assertFalse(ShadowAlertDialog.getLatestAlertDialog()?.isShowing == true)
            assertTrue(home.isSelected)
            assertFalse(movies.isSelected)
            assertSame(home, root.findFocus())
            assertNotNull(root.findViewWithTag<View>("cameo-tv:home:${ThemeSpec.CAMEO_GLASS.id}"))

            val readsAfterHome = movieRootReads.get()
            assertTrue(movies.requestFocus())
            assertTrue(movies.performClick())
            renderCompletedWork()
            assertTrue(movies.isSelected)
            assertSame(movies, root.findFocus())
            assertEquals("Returning to Movies uses its saved catalog", readsAfterHome, movieRootReads.get())
            assertTrue(activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN)))
            val restoredMovie = requireNotNull(root.findViewWithTag<View>(lastMovieTag))
            assertSame(restoredMovie, root.findFocus())
            assertTrue("The restored poster is still deep in the grid", scroller.scrollY > 0)

            val observer = activity.window.decorView.viewTreeObserver
            val listener = field(activity, "contentFocusChanged") as android.view.ViewTreeObserver.OnGlobalFocusChangeListener
            observer.addOnGlobalFocusChangeListener(listener)
            try {
                val alternateTag = "media:movie:tt1234029"
                val alternate = requireNotNull(root.findViewWithTag<View>(alternateTag))
                assertTrue(alternate.requestFocus())
                val search = requireNotNull(root.findViewWithTag<View>("nav:search"))
                assertTrue(search.requestFocus())
                assertTrue(search.performClick())
                renderCompletedWork()
                val dialog = requireNotNull(org.robolectric.shadows.ShadowDialog.getLatestDialog())
                assertNotNull(dialog.window?.decorView?.findViewWithTag<View>("tv:search:input"))
                assertNull(root.findViewWithTag<View>("tv:search:input"))
                assertTrue(dialog.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK)))
                assertTrue(dialog.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK)))
                renderCompletedWork()
                assertSame(search, root.findFocus())

                assertTrue(home.requestFocus())
                assertTrue(home.performClick())
                renderCompletedWork()
                assertTrue(home.isSelected)
                val readsBeforeReturn = movieRootReads.get()
                assertTrue(movies.requestFocus())
                assertTrue(movies.performClick())
                renderCompletedWork()
                assertEquals("Leaving Search for Home also keeps the previous Movies catalog", readsBeforeReturn, movieRootReads.get())
                assertTrue(activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN)))
                assertSame("Down restores the exact poster from before focusing Search",
                    root.findViewWithTag<View>(alternateTag), root.findFocus())
            } finally {
                observer.removeOnGlobalFocusChangeListener(listener)
            }
        }
    }

    @Test fun `TV movie waits for metadata and Back restores its catalog until an explicit revisit`() {
        withScreen(ThemeSpec.CAMEO_GLASS.id, attachWindow = true) { activity, root ->
            assertTrue(CameoDevice.isTelevision(activity))
            val body = field(activity, "body") as ViewGroup
            val store = SecureStore(activity)
            set(activity, "publicPreview", false)
            set(activity, "store", store)
            set(activity, "library", CameoLibraryStore(store))
            val traktCredentials = object : TraktCredentials {
                override fun get(key: String, default: String): String = when (key) {
                    "trakt.client_id" -> "fixture-tv-client"
                    "trakt.access_token" -> "fixture-tv-access"
                    else -> default
                }
                override fun putAll(values: Map<String, String>) = error("Unexpected Trakt credential write")
                override fun remove(key: String) = error("Unexpected Trakt credential removal")
            }
            set(activity, "trakt", TraktApi(traktCredentials,
                authTransport = { _, _, _ -> error("Unexpected Trakt authorization") },
                apiTransport = { _, _, _, _ -> error("Unexpected Trakt API request") }))
            val trackerCredentials = object : TrackerCredentials {
                override fun get(key: String, default: String): String = when (key) {
                    "mdblist.token" -> "fixture-tv-mdblist"
                    "simkl.client_id" -> "fixture-tv-simkl-client"
                    "simkl.access_token" -> "fixture-tv-simkl-access"
                    else -> default
                }
                override fun putAll(values: Map<String, String>) = error("Unexpected tracker credential write")
            }
            set(activity, "mdblist", MdbListApi(trackerCredentials,
                transport = { _, _, _ -> error("Unexpected MDBList API request") }))
            set(activity, "simkl", SimklApi(trackerCredentials,
                transport = { _, _, _, _ -> error("Unexpected Simkl API request") }))

            val artwork = "https://fixture.invalid/poster.png"
            @Suppress("UNCHECKED_CAST")
            val cache = field(activity, "bitmapCache") as LruCache<String, Bitmap>
            cache.put(artwork, Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888))
            val catalog = """{"metas":[
                {"id":"tt1234567","name":"First movie","poster":"$artwork"},
                {"id":"tt1234568","name":"Selected movie","poster":"$artwork"}
            ]}"""
            val refreshedCatalog = """{"metas":[{"id":"tt1234569","name":"New movie","poster":"$artwork"}]}"""
            val metadata = """{"meta":{"id":"tt1234568","type":"movie","name":"Selected movie","poster":"$artwork",
                "description":"A fixture synopsis."}}"""
            val detailReady = CountDownLatch(1)
            val catalogVisits = AtomicInteger()
            set(activity, "catalog", CatalogApi { url ->
                val response = when {
                    url.endsWith("/meta/movie/tt1234568.json") -> {
                        check(detailReady.await(5, TimeUnit.SECONDS))
                        metadata
                    }
                    url.contains("/catalog/movie/top/skip=0.json") -> when (catalogVisits.incrementAndGet()) {
                        1 -> catalog
                        2 -> refreshedCatalog
                        else -> error("Unexpected repeat movie catalog lookup")
                    }
                    url.contains("/catalog/movie/") -> """{"metas":[]}"""
                    else -> error("Unexpected offline movie request")
                }
                JSONObject(response)
            })
            val worker = Executors.newSingleThreadExecutor()
            (field(activity, "worker") as ExecutorService).shutdownNow()
            set(activity, "worker", worker)
            val main = shadowOf(Looper.getMainLooper())
            fun frame() {
                layout(root)
                main.idle()
                layout(root)
                body.viewTreeObserver.dispatchOnPreDraw()
            }
            fun renderCompletedWork() {
                worker.submit {}.get(5, TimeUnit.SECONDS)
                frame()
            }
            fun selectFocusedView() {
                shadowOf(activity).setCurrentFocus(requireNotNull(root.findFocus()))
                activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER))
                activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER))
            }
            fun presentationState(name: String): Any? {
                val presentation = requireNotNull(field(activity, "tvPagePresentation"))
                return presentation.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(presentation)
            }
            fun poster() = body.findViewWithTag<View>("media:movie:tt1234568")

            try {
                val movies = root.findViewWithTag<View>("nav:movie")
                assertTrue(movies.requestFocus())
                assertTrue(movies.performClick())
                renderCompletedWork()
                assertEquals(1, catalogVisits.get())
                val original = requireNotNull(poster())
                assertTrue(original.requestFocus())
                selectFocusedView()

                frame()
                assertSame("The catalog stays in place until movie details arrive", original, poster())
                assertSame(original, root.findFocus())
                assertFalse(descendants(body).filterIsInstance<TextView>().any { it.text.startsWith("Loading title") })
                assertNull(body.findViewWithTag<View>("featured-hero"))

                detailReady.countDown()
                renderCompletedWork()
                assertNotNull(body.findViewWithTag<View>("featured-hero"))
                assertEquals(false, presentationState("waitingForContent"))
                // The first pre-draw consumes the reveal even when animators run at zero duration.
                assertNull("The completed title used its queued reveal", presentationState("direction"))

                fun titleAction(key: String) = requireNotNull(body.findViewWithTag<View>("cameo-tv:title-$key"))
                val primary = titleAction("primary")
                val watchlist = titleAction("watchlist")
                val options = titleAction("options")
                val actions = listOf(primary, watchlist, options)
                val row = requireNotNull(body.findViewWithTag<ViewGroup>("cameo-tv:title-actions"))
                assertEquals(actions, (0 until row.childCount).map(row::getChildAt))
                assertTrue(actions.all { it.isFocusable && it.isClickable && it.right <= row.width })
                assertEquals("Play", primary.contentDescription?.toString() ?: (primary as TextView).text.toString())
                assertSame("The movie opens on Play", primary, root.findFocus())
                assertTrue(options.requestFocus())
                selectFocusedView()
                main.idle()
                val sheet = requireNotNull(ShadowDialog.getLatestDialog())
                assertTrue(sheet.isShowing)
                val menuLabels = descendants(requireNotNull(sheet.window).decorView)
                    .filterIsInstance<TextView>()
                    .filter { (it.tag as? String)?.startsWith("pov_sheet_choice_") == true }
                    .map { (it.contentDescription ?: it.text).toString().trim() }
                listOf("Add to playlist", "Download", "Synopsis", "Watched status",
                    "Add to Trakt watchlist", "Remove from Trakt watchlist", "More list services").forEach { label ->
                    assertTrue("More options includes $label", label in menuLabels)
                }
                sheet.onBackPressed()
                main.idle()
                assertFalse(sheet.isShowing)
                assertSame("Closing More options restores its launcher", options, root.findFocus())

                selectFocusedView()
                main.idle()
                val reopenedSheet = requireNotNull(ShadowDialog.getLatestDialog())
                val services = requireNotNull(reopenedSheet.findViewById<ViewGroup>(android.R.id.content)
                    .findViewWithTag<View>("pov_sheet_choice_${menuLabels.indexOf("More list services")}"))
                assertTrue(services.performClick())
                val serviceDialog = requireNotNull(ShadowAlertDialog.getLatestAlertDialog())
                val serviceChoices = serviceDialog.listView.adapter
                assertEquals(listOf("Add to MDBList watchlist", "Remove from MDBList watchlist",
                    "Mark watched on MDBList", "Add to Simkl Plan to Watch", "Mark watched on Simkl"),
                    (0 until serviceChoices.count).map { serviceChoices.getItem(it).toString() })
                serviceDialog.onBackPressed()
                main.idle()

                assertTrue(primary.requestFocus())
                selectFocusedView()
                frame()
                assertNotNull("Find sources opens the playback service control",
                    body.findViewWithTag<View>("playback:source-service"))
                activity.onBackPressed()
                renderCompletedWork()
                assertSame(titleAction("primary"), root.findFocus())

                activity.onBackPressed()
                frame()
                val rebuilt = requireNotNull(poster()) { "Back should rebuild the selected poster by the first pre-draw" }
                assertNotSame(original, rebuilt)
                assertSame("Back restores focus to the selected poster", rebuilt, root.findFocus())
                assertNull("The returning catalog used its queued reveal", presentationState("direction"))
                worker.submit {}.get(5, TimeUnit.SECONDS)
                assertEquals("Back does not make another catalog lookup", 1, catalogVisits.get())

                assertTrue(movies.requestFocus())
                assertTrue(movies.performClick())
                renderCompletedWork()
                assertEquals("Revisiting Movies loads current results", 2, catalogVisits.get())
                assertNull(poster())
                assertNotNull(body.findViewWithTag<View>("media:movie:tt1234569"))
            } finally {
                detailReady.countDown()
            }
        }
    }

    @Test fun `TV Home keeps its focused poster during a title preload and Back cancels opening`() {
        withScreen(ThemeSpec.CAMEO_GLASS.id, attachWindow = true) { activity, root ->
            val body = field(activity, "body") as ViewGroup
            val store = SecureStore(activity)
            set(activity, "publicPreview", false)
            set(activity, "history", PlaybackStore(activity))
            set(activity, "library", CameoLibraryStore(store))
            set(activity, "trakt", TraktApi(store))
            set(activity, "mdblist", MdbListApi(store))
            set(activity, "simkl", SimklApi(store))

            val artwork = "https://fixture.invalid/preload-poster.png"
            @Suppress("UNCHECKED_CAST")
            val cache = field(activity, "bitmapCache") as LruCache<String, Bitmap>
            cache.put(artwork, Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888))
            val item = JSONObject().put("id", "tt1234571").put("type", "movie")
                .put("name", "Fixture shelf poster").put("poster", artwork)
            val firstStarted = CountDownLatch(1)
            val firstResponse = CountDownLatch(1)
            val metadataReads = AtomicInteger()
            set(activity, "catalog", CatalogApi { url ->
                when {
                    url.contains("/catalog/movie/") -> JSONObject().put("metas", JSONArray().put(item))
                    url.contains("/catalog/series/") -> JSONObject("""{"metas":[]}""")
                    url.endsWith("/meta/movie/tt1234571.json") -> {
                        val request = metadataReads.incrementAndGet()
                        if (request == 1) {
                            firstStarted.countDown()
                            check(firstResponse.await(5, TimeUnit.SECONDS))
                        }
                        val title = if (request == 1) "Canceled detail" else "Ready movie detail"
                        JSONObject().put("meta", JSONObject(item.toString()).put("name", title))
                    }
                    else -> error("Unexpected offline preload request")
                }
            })
            val worker = Executors.newSingleThreadExecutor()
            (field(activity, "worker") as ExecutorService).shutdownNow()
            set(activity, "worker", worker)
            val main = shadowOf(Looper.getMainLooper())
            fun frame() {
                layout(root)
                main.idle()
                layout(root)
                body.viewTreeObserver.dispatchOnPreDraw()
            }
            fun renderCompletedWork() {
                worker.submit {}.get(5, TimeUnit.SECONDS)
                frame()
            }
            fun poster() = body.findViewWithTag<View>("cameo-tv:poster:movie:tt1234571")
            fun assertNoDetailLoadingPage() {
                assertFalse(descendants(body).filterIsInstance<TextView>().any { it.text.startsWith("Loading title") })
            }

            try {
                assertTrue(root.findViewWithTag<View>("nav:home").performClick())
                renderCompletedWork()
                val original = requireNotNull(poster())
                assertTrue(original.requestFocus())
                fun openFocusedPoster() {
                    assertSame(original, root.findFocus())
                    shadowOf(activity).setCurrentFocus(original)
                    activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER))
                    activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER))
                }
                fun assertOriginalHome() {
                    assertSame(original, poster())
                    assertSame(original, root.findFocus())
                    assertNull(body.findViewWithTag<View>("featured-hero"))
                    assertNoDetailLoadingPage()
                }

                openFocusedPoster()
                assertTrue(firstStarted.await(5, TimeUnit.SECONDS))
                frame()
                assertOriginalHome()
                activity.onBackPressed()
                frame()
                assertOriginalHome()
                assertFalse(ShadowDialog.getLatestDialog()?.isShowing == true)
                firstResponse.countDown()
                renderCompletedWork()
                assertOriginalHome()

                openFocusedPoster()
                renderCompletedWork()
                assertNull(poster())
                val hero = requireNotNull(body.findViewWithTag<View>("featured-hero"))
                assertTrue(descendants(hero).filterIsInstance<TextView>().any { it.text.toString() == "Ready movie detail" })
                assertNoDetailLoadingPage()
                worker.submit {}.get(5, TimeUnit.SECONDS)
                assertEquals("Each selection requests metadata once", 2, metadataReads.get())
            } finally {
                firstResponse.countDown()
            }
        }
    }

    @Test fun `TV Back restores independently scrolled Home shelves and the selected poster`() {
        withScreen(ThemeSpec.CAMEO_GLASS.id, attachWindow = true) { activity, root ->
            val body = field(activity, "body") as ViewGroup
            val store = SecureStore(activity)
            val history = PlaybackStore(activity)
            set(activity, "publicPreview", false)
            set(activity, "history", history)
            set(activity, "library", CameoLibraryStore(store))
            set(activity, "trakt", TraktApi(store))
            set(activity, "mdblist", MdbListApi(store))
            set(activity, "simkl", SimklApi(store))
            for (number in 6 downTo 1) {
                val title = "Fixture movie $number"
                history.save("fixture:home-movie-$number", title,
                    PlaybackIdentity("tt123456$number", "movie", title), 120_000, 600_000)
            }

            val artwork = "https://fixture.invalid/home-poster.png"
            @Suppress("UNCHECKED_CAST")
            val cache = field(activity, "bitmapCache") as LruCache<String, Bitmap>
            cache.put(artwork, Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888))
            val movies = (1..9).map { number ->
                JSONObject().put("id", "tt123456$number").put("type", "movie")
                    .put("name", "Fixture movie $number").put("poster", artwork)
            }
            val homeReads = AtomicInteger()
            val homeReady = CountDownLatch(1)
            set(activity, "catalog", CatalogApi { url ->
                when {
                    url.contains("/catalog/movie/") -> {
                        if (homeReads.incrementAndGet() > 1) check(homeReady.await(5, TimeUnit.SECONDS))
                        JSONObject().put("metas", JSONArray(movies))
                    }
                    url.contains("/catalog/series/") -> JSONObject("""{"metas":[]}""")
                    url.endsWith("/meta/movie/tt1234564.json") -> JSONObject().put("meta", movies[3])
                    else -> error("Unexpected offline Home request")
                }
            })
            val worker = Executors.newSingleThreadExecutor()
            (field(activity, "worker") as ExecutorService).shutdownNow()
            set(activity, "worker", worker)
            val main = shadowOf(Looper.getMainLooper())
            fun frame() {
                layout(root)
                main.idle()
                layout(root)
                body.viewTreeObserver.dispatchOnPreDraw()
            }
            fun renderCompletedWork() {
                worker.submit {}.get(5, TimeUnit.SECONDS)
                frame()
            }
            fun shelves(): List<HorizontalScrollView> {
                return listOf("cameo-tv:shelf:continue", "cameo-tv:shelf:discover").map { tag ->
                    requireNotNull(body.findViewWithTag<HorizontalScrollView>(tag))
                }
            }
            fun poster() = body.findViewWithTag<HorizontalScrollView>("cameo-tv:shelf:discover")
                ?.findViewWithTag<View>("cameo-tv:poster:movie:tt1234564")

            try {
                assertTrue(root.findViewWithTag<View>("nav:home").performClick())
                renderCompletedWork()
                assertEquals(1, homeReads.get())
                for (replay in listOf(true, false)) {
                    val before = shelves()
                    before[0].scrollTo(230, 0)
                    before[1].scrollTo(140, 0)
                    val original = requireNotNull(poster())
                    assertTrue(original.requestFocus())
                    val offsets = before.map { it.scrollX }
                    assertTrue("The two shelves have distinct scroll offsets", offsets.all { it > 0 } && offsets[0] != offsets[1])
                    if (!replay) set(activity, "restoreTvBrowse", null)
                    shadowOf(activity).setCurrentFocus(original)
                    activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER))
                    activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER))
                    renderCompletedWork()
                    assertNotNull(body.findViewWithTag<View>("featured-hero"))

                    activity.onBackPressed()
                    frame()
                    if (!replay) {
                        assertNull("While reloading, Home has no poster to restore yet", poster())
                        homeReady.countDown()
                        renderCompletedWork()
                    }
                    val rebuilt = requireNotNull(poster())
                    assertNotSame(original, rebuilt)
                    assertSame("Back restores focus to the Discover poster", rebuilt, root.findFocus())
                    assertEquals("Back retains both shelf offsets", offsets, shelves().map { it.scrollX })
                    assertEquals(if (replay) 1 else 2, homeReads.get())
                }
            } finally {
                homeReady.countDown()
            }
        }
    }

    private fun withScreen(savedId: String, attachWindow: Boolean = false, test: (MainActivity, FrameLayout) -> Unit) {
        val owner = Robolectric.buildActivity(MainActivity::class.java)
        val activity = owner.get()
        shadowOf(requireNotNull(activity.getSystemService(UiModeManager::class.java))).setCurrentModeType(Configuration.UI_MODE_TYPE_TELEVISION)
        activity.setTheme(R.style.AppTheme)
        val appearance = activity.getSharedPreferences("pov_appearance", Context.MODE_PRIVATE)
        appearance.edit().clear().putString("theme", savedId).commit()
        val preferences = ThemePreferences(activity)
        set(activity, "themePreferences", preferences)
        set(activity, "theme", preferences.selectedCameoTv())
        set(activity, "publicPreview", true)
        set(activity, "playbackPreferences", PlaybackPreferences(activity))
        try {
            invoke(activity, "shell")
            if (attachWindow) {
                owner.visible().windowFocusChanged(true)
                shadowOf(Looper.getMainLooper()).idle()
            }
            val root = field(activity, "shellRoot") as FrameLayout
            layout(root)
            test(activity, root)
        } finally {
            listOf("worker", "images", "authWorker").forEach { (field(activity, it) as ExecutorService).shutdownNow() }
            if (attachWindow) activity.finish()
        }
    }
    private fun layout(root: View) {
        root.measure(View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(540, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, 960, 540)
    }
    private fun descendants(view: View): List<View> = listOf(view) + if (view is ViewGroup)
        (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) } else emptyList()
    private fun invoke(activity: MainActivity, name: String) = MainActivity::class.java.getDeclaredMethod(name).apply { isAccessible = true }.invoke(activity)
    private fun field(activity: MainActivity, name: String) = MainActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.get(activity)
    private fun set(activity: MainActivity, name: String, value: Any?) = MainActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.set(activity, value)
}
