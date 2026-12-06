package dev.pov.tv

import android.app.UiModeManager
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Rect
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.pov.tv.data.AnimeCatalogApi
import dev.pov.tv.data.AnimeEpisodeCatalog
import dev.pov.tv.data.AnimeEpisodeChoice
import dev.pov.tv.data.AnimeEpisodeGroup
import dev.pov.tv.data.AnimeTitle
import dev.pov.tv.data.CatalogApi
import dev.pov.tv.data.EpisodeData
import dev.pov.tv.data.MediaItemData
import dev.pov.tv.data.PlaybackIdentity
import dev.pov.tv.data.SecureStore
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowAlertDialog
import org.robolectric.shadows.ShadowDialog
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Real Main dispatch/global reveal and asynchronously arriving source cards, including the top action. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26], qualifiers = "w1920dp-h1080dp-land-television-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class SourceScreenNavigationTest {
    @Test fun `top control enters first stream and all seventy streams traverse without bottom jumps`() {
        for (theme in ThemeSpec.selectableThemes) fixture(theme).use { screen ->
            screen.render()
            traverse(screen, visitMini = false)
        }
    }

    @Test fun `synthetic visible mini router preserves source traversal and returns from the bottom edge`() {
        // Routing coverage only: no player, media session, account, or video surface is started.
        for (theme in ThemeSpec.selectableThemes) fixture(theme).use { screen ->
            screen.render()
            screen.showSyntheticMini()
            traverse(screen, visitMini = true)
        }
    }

    @Test fun `Back restores a middle stream and its next Down reaches only the next stream`() {
        fixture(ThemeSpec.GLASS).use { screen ->
            screen.render(); screen.key(KeyEvent.KEYCODE_DPAD_DOWN)
            repeat(35) { screen.key(KeyEvent.KEYCODE_DPAD_DOWN) }
            screen.assertRow(35)
            val selectedKey = screen.rows()[35].tag
            val selectedScroll = screen.scroll.scrollY
            screen.key(KeyEvent.KEYCODE_DPAD_CENTER)
            assertTrue(screen.rows().isEmpty())
            screen.activity.onBackPressed(); screen.settle()
            screen.assertRow(35)
            assertEquals(selectedKey, screen.body.findFocus()?.tag)
            assertEquals("Back retains the exact source viewport", selectedScroll, screen.scroll.scrollY)
            screen.key(KeyEvent.KEYCODE_DPAD_DOWN); screen.assertRow(36)
            repeat(36) { screen.key(KeyEvent.KEYCODE_DPAD_UP) }
            screen.assertRow(0)
            screen.key(KeyEvent.KEYCODE_DPAD_UP)
            screen.key(KeyEvent.KEYCODE_DPAD_DOWN); screen.assertRow(0)
        }
    }

    @Test fun `TV anime seasons and parts open as tabs over a sideways row of episode cards, as TV shows do`() {
        val series = MediaItemData("tt1234567", "series", "Series fixture",
            episodes = (1..12).map { number -> EpisodeData(1, number, "Episode $number", "2024-03-0${number % 9 + 1}") } +
                (1..3).map { number -> EpisodeData(2, number, "Part two $number", if (number == 3) "2099-01-01" else "2025-01-0$number") })
        val anime = AnimeTitle("12345", "Anime fixture", "series")
        fun choices(season: Int) = series.episodes.filter { it.season == season }.map { episode ->
            AnimeEpisodeChoice(100 + episode.episode, 200 + episode.episode, episode.title, episode.released, "",
                PlaybackIdentity(series.imdbId, "series", anime.title, episode.season, episode.episode))
        }
        val catalog = AnimeEpisodeCatalog(anime, series,
            listOf(AnimeEpisodeGroup("Season 1", 1, choices(1)), AnimeEpisodeGroup("Part 2", 2, choices(2))))
        fixture(ThemeSpec.CAMEO_GLASS).use { screen ->
            val boolean = Boolean::class.javaPrimitiveType!!
            val render: () -> Unit = {
                invoke(screen.activity, "page", arrayOf(String::class.java, String::class.java, boolean), series.title, "", false)
                invoke(screen.activity, "animeEpisodePicker",
                    arrayOf(AnimeEpisodeCatalog::class.java, LinearLayout::class.java, boolean), catalog, screen.body, false)
            }
            set(screen.activity, "current", render)
            set(screen.activity, "playbackPreferences", PlaybackPreferences(screen.activity))
            set(screen.activity, "store", SecureStore(screen.activity))
            set(screen.activity, "publicPreview", false)
            val history = PlaybackStore(screen.activity)
            history.save("fixture:episode-6", "Saved", PlaybackIdentity(series.imdbId, "series", series.title, 1, 6), 180_000, 600_000)
            set(screen.activity, "history", history)
            render()
            screen.settle()

            fun episode(season: Int, number: Int): View = screen.body.findViewWithTag("episode:${series.imdbId}:$season:$number")
            val chosen = screen.body.findViewWithTag<View>("anime-group:anime:${anime.kitsuId}")
            assertEquals("Season 1, 12 episodes", chosen.contentDescription.toString())
            assertTrue(chosen.requestFocus())
            screen.key(KeyEvent.KEYCODE_DPAD_DOWN)
            assertSame(episode(1, 1), screen.body.findFocus())
            for (number in 2..4) { screen.key(KeyEvent.KEYCODE_DPAD_RIGHT); assertSame(episode(1, number), screen.body.findFocus()) }
            val card = episode(1, 6)
            assertTrue("Anime episodes are the TV shows' cards", card is CameoTvEpisodeCard)
            assertTrue(card.parent.parent is CameoTvRowScroll)
            assertTrue("Card children are decorative", descendants(card).drop(1).none { it.isFocusable || it.isClickable })
            assertTrue(requireNotNull(card.findViewWithTag<View>("tv:episode-progress")).isShown)
            assertTrue(card.contentDescription.contains("Entry episode 106"))
            assertTrue(card.isLongClickable)
            screen.key(KeyEvent.KEYCODE_DPAD_UP)
            assertSame("Up returns to the tabs", chosen, screen.body.findFocus())
            val part = screen.body.findViewWithTag<View>("anime-season:anime:${anime.kitsuId}:2")
            assertEquals(part.id, chosen.nextFocusRightId)
            assertTrue(part.requestFocus())
            screen.settle()
            assertNotNull(screen.body.findViewWithTag<View>("episode:${series.imdbId}:2:1"))
            assertNull(screen.body.findViewWithTag<View>("episode:${series.imdbId}:1:1"))
            assertEquals("Part 2, 3 episodes", screen.body.findViewWithTag<View>("anime-group:anime:${anime.kitsuId}").contentDescription.toString())
            assertFalse("Future episodes have no long-press options", episode(2, 3).isLongClickable)
        }
    }

    @Test fun `TV anime pages show every season of the show as tabs, another season's episodes in place`() {
        val series = MediaItemData("tt1234567", "series", "Series fixture",
            episodes = (1..4).map { EpisodeData(1, it, "Episode $it", "2024-03-0$it") } +
                (1..2).map { EpisodeData(2, it, "Second $it", "2025-01-0$it") })
        val first = AnimeTitle("100", "Hero Show", "series")
        val second = AnimeTitle("200", "Hero Show Season 2", "series")
        fun choices(season: Int) = series.episodes.filter { it.season == season }.map { episode ->
            AnimeEpisodeChoice(episode.episode, null, episode.title, episode.released, "",
                PlaybackIdentity(series.imdbId, "series", first.title, episode.season, episode.episode))
        }
        val current = AnimeEpisodeCatalog(first, series, listOf(AnimeEpisodeGroup("Season 1", 1, choices(1))))
        val other = AnimeEpisodeCatalog(second, series, listOf(AnimeEpisodeGroup("Season 2", 2, choices(2))))
        fixture(ThemeSpec.CAMEO_GLASS).use { screen ->
            @Suppress("UNCHECKED_CAST")
            (MainActivity::class.java.getDeclaredField("animeSeasonCatalogs").apply { isAccessible = true }
                .get(screen.activity) as MutableMap<String, AnimeEpisodeCatalog>)[second.kitsuId] = other
            set(screen.activity, "playbackPreferences", PlaybackPreferences(screen.activity))
            set(screen.activity, "store", SecureStore(screen.activity))
            set(screen.activity, "history", PlaybackStore(screen.activity))
            set(screen.activity, "publicPreview", false)
            val boolean = Boolean::class.javaPrimitiveType!!
            invoke(screen.activity, "page", arrayOf(String::class.java, String::class.java, boolean), first.title, "", false)
            invoke(screen.activity, "tvAnimeShelf", arrayOf(AnimeEpisodeCatalog::class.java, LinearLayout::class.java, List::class.java, boolean),
                current, screen.body, listOf(first, second), true)
            screen.settle()

            fun episode(season: Int, number: Int): View? = screen.body.findViewWithTag("episode:${series.imdbId}:$season:$number")
            val chosen = screen.body.findViewWithTag<TextView>("anime-group:anime:${first.kitsuId}")
            assertEquals("Season 1", chosen.text.toString())
            assertEquals("Season 1, 4 episodes", chosen.contentDescription.toString())
            assertNotNull(episode(1, 1))
            val next = screen.body.findViewWithTag<TextView>("anime-entry:anime:${first.kitsuId}:${second.kitsuId}")
            assertEquals("The show's next season is a tab beside it", "Season 2", next.text.toString())
            assertEquals(next.id, chosen.nextFocusRightId)
            assertTrue(next.requestFocus())
            screen.settle()
            assertTrue("Its episodes take the row's place", episode(2, 1) is CameoTvEpisodeCard)
            assertNull(episode(1, 1))
            assertSame(next, screen.body.findViewWithTag<View>("anime-group:anime:${first.kitsuId}"))
        }
    }

    @Test fun `TV seasons open as tabs over a sideways row of episode cards`() {
        val longTitle = "A long episode title follows the travelers through a mountain pass and back to their village"
        val series = MediaItemData("tt1234567", "series", "Series fixture",
            episodes = (1..12).map { number -> EpisodeData(1, number, if (number == 6) longTitle else "Episode $number", "2024-03-0${number % 9 + 1}") } +
                (1..3).map { number -> EpisodeData(2, number, "Second season $number", if (number == 3) "2099-01-01" else "2025-01-0$number") })
        fixture(ThemeSpec.CAMEO_GLASS).use { screen ->
            val boolean = Boolean::class.javaPrimitiveType!!
            val render: () -> Unit = {
                invoke(screen.activity, "page", arrayOf(String::class.java, String::class.java, boolean), series.title, "", false)
                invoke(screen.activity, "seasonPicker", arrayOf(MediaItemData::class.java, LinearLayout::class.java, boolean),
                    series, screen.body, false)
            }
            set(screen.activity, "current", render)
            set(screen.activity, "playbackPreferences", PlaybackPreferences(screen.activity))
            set(screen.activity, "store", SecureStore(screen.activity))
            set(screen.activity, "publicPreview", false)
            val history = PlaybackStore(screen.activity)
            history.save("fixture:episode-6", "Saved", PlaybackIdentity(series.imdbId, "series", series.title, 1, 6), 180_000, 600_000)
            set(screen.activity, "history", history)
            render()
            screen.settle()

            fun episode(season: Int, number: Int): View = screen.body.findViewWithTag("episode:${series.imdbId}:$season:$number")
            val firstSeason = screen.body.findViewWithTag<View>("season:${series.imdbId}")
            assertEquals("Season 1, 12 episodes", firstSeason.contentDescription.toString())
            assertTrue(firstSeason.requestFocus())
            screen.key(KeyEvent.KEYCODE_DPAD_DOWN)
            assertSame(episode(1, 1), screen.body.findFocus())
            for (number in 2..4) { screen.key(KeyEvent.KEYCODE_DPAD_RIGHT); assertSame(episode(1, number), screen.body.findFocus()) }
            val card = episode(1, 6)
            assertTrue(card is CameoTvEpisodeCard)
            assertTrue("Card children are decorative", descendants(card).drop(1).none { it.isFocusable || it.isClickable })
            assertTrue(requireNotNull(card.findViewWithTag<TextView>("tv:episode-title")).maxLines == 1)
            assertTrue(requireNotNull(card.findViewWithTag<View>("tv:episode-progress")).isShown)
            assertTrue(card.isLongClickable)
            screen.key(KeyEvent.KEYCODE_DPAD_UP)
            assertSame("Up returns to the season tabs", firstSeason, screen.body.findFocus())
            // Moving onto the next season tab shows that season at once. (The tabs fit on screen, so on the TV
            // Android's own focus search moves along them; this harness skips that step, so the tab is focused here.)
            assertEquals(screen.body.findViewWithTag<View>("season-tab:${series.imdbId}:2").id, firstSeason.nextFocusRightId)
            assertTrue(screen.body.findViewWithTag<View>("season-tab:${series.imdbId}:2").requestFocus())
            screen.settle()
            assertNotNull(screen.body.findViewWithTag<View>("episode:${series.imdbId}:2:1"))
            assertNull(screen.body.findViewWithTag<View>("episode:${series.imdbId}:1:1"))
            assertEquals("Season 2, 3 episodes", screen.body.findViewWithTag<View>("season:${series.imdbId}").contentDescription.toString())
            val future = episode(2, 3)
            assertTrue(future.contentDescription.contains("Not yet released"))
            assertFalse("Future episodes have no long-press options", future.isLongClickable)
        }
    }

    @Test fun `choosing a TV anime filter keeps focus on the selected rebuilt control`() {
        fixture(ThemeSpec.CAMEO_GLASS).use { screen ->
            set(screen.activity, "anime", AnimeCatalogApi(
                publicJson = { JSONObject("""{"data":[]}""") },
                lookupId = { _, _, _ -> null },
            ))
            invoke(screen.activity, "animePage",
                arrayOf(String::class.java, String::class.java, Int::class.javaPrimitiveType!!), "series", "", 0)
            screen.settle()
            fun series() = screen.body.findViewWithTag<View>("catalog:anime-type:series")
            fun movies() = screen.body.findViewWithTag<View>("catalog:anime-type:movie")
            assertTrue(series().isSelected)
            val original = movies()
            assertTrue(original.requestFocus())
            screen.key(KeyEvent.KEYCODE_DPAD_CENTER)
            assertNotSame(original, movies())
            assertSame(movies(), screen.body.findFocus())
            assertTrue(movies().isSelected)
            assertEquals("Anime movies", movies().contentDescription)
            assertFalse(series().isSelected)
        }
    }


    @Test fun `TV Movies appends and deduplicates pages without replacing the focused poster or moving its row`() {
        fixture(ThemeSpec.CAMEO_GLASS, nativeTvScroll = true).use { screen ->
            val worker = Executors.newSingleThreadExecutor()
            (field(screen.activity, "worker") as ExecutorService).shutdownNow()
            set(screen.activity, "worker", worker)
            fun settleCatalog() {
                worker.submit {}.get(5, TimeUnit.SECONDS)
                screen.settle()
            }
            fun titles(numbers: Iterable<Int>) = JSONObject().put("metas", org.json.JSONArray().apply {
                for (number in numbers) {
                    put(JSONObject().put("id", "tt100${number.toString().padStart(4, '0')}")
                        .put("name", "Movie $number").put("year", "2025"))
                }
            })
            val offsets = mutableListOf<Int>()
            val appendReady = CountDownLatch(1)
            set(screen.activity, "catalog", CatalogApi { url ->
                val offset = url.substringAfter("skip=").substringBefore('.').toInt()
                offsets += offset
                when (offset) {
                    0 -> titles(0 until 20)
                    20 -> {
                        check(appendReady.await(5, TimeUnit.SECONDS))
                        titles(listOf(19) + (20 until 30))
                    }
                    else -> titles(emptyList())
                }
            })
            invoke(screen.activity, "catalogPage",
                arrayOf(String::class.java, String::class.java, Int::class.javaPrimitiveType!!, String::class.java),
                "movie", "", 0, "")
            settleCatalog()
            val grid = screen.body.findViewWithTag<CameoTvCatalogGrid>("cameo-tv:catalog-grid")
            assertEquals(20, grid.itemCount)
            assertEquals(listOf(0), offsets)
            val selectedKey = "media:movie:tt1000017"
            assertTrue(requireNotNull(grid.materializeKey("media:movie:tt1000002")).requestFocus())
            screen.settle()
            repeat(3) { screen.key(KeyEvent.KEYCODE_DPAD_DOWN) }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
            screen.settle()
            val selected = requireNotNull(screen.body.findFocus())
            assertEquals(selectedKey, selected.tag)
            // This fixture constructs the window without Main.shell(). Invoke its
            // viewport hook once at the same point as an app scroll/layout frame.
            @Suppress("UNCHECKED_CAST")
            (field(screen.activity, "updateTvCatalogViewport") as (() -> Unit)).invoke()
            val tilePosition = grid.top + selected.top
            appendReady.countDown()
            settleCatalog()
            assertEquals(listOf(0, 20), offsets)
            assertEquals(30, grid.itemCount)
            assertTrue("Only viewport cards are attached", grid.childCount <= grid.itemCount)
            assertSame(grid, screen.body.findViewWithTag<CameoTvCatalogGrid>("cameo-tv:catalog-grid"))
            assertSame(selected, screen.body.findFocus())
            assertEquals(tilePosition, grid.top + selected.top)
            screen.key(KeyEvent.KEYCODE_DPAD_DOWN)
            assertEquals("media:movie:tt1000022", screen.body.findFocus()?.tag)
            assertTrue(descendants(screen.body).filterIsInstance<TextView>()
                .none { it.isFocusable && it.text.startsWith("More titles") })
        }
    }

    @Test
    @Config(sdk = [28], qualifiers = "w555dp-h876dp-port-mdpi")
    fun `a phone's Movies page goes on as it is scrolled and comes back as it was`() {
        fixture(MobileCameoTheme.DEEP_CURRENT.foundation, mobile = true).use { screen ->
            val worker = Executors.newSingleThreadExecutor()
            (field(screen.activity, "worker") as ExecutorService).shutdownNow()
            set(screen.activity, "worker", worker)
            fun settleCatalog() {
                worker.submit {}.get(5, TimeUnit.SECONDS)
                screen.settle()
            }
            fun titles(numbers: Iterable<Int>) = JSONObject().put("metas", org.json.JSONArray().apply {
                for (number in numbers) {
                    put(JSONObject().put("id", "tt100${number.toString().padStart(4, '0')}")
                        .put("name", "Movie $number").put("year", "2025").put("poster", "https://posters.invalid/$number.jpg"))
                }
            })
            val offsets = mutableListOf<Int>()
            set(screen.activity, "catalog", CatalogApi { url ->
                val offset = url.substringAfter("skip=").substringBefore('.').toInt()
                offsets += offset
                // Each answer is several screens of titles, so the end is far off again once it has joined the grid.
                when (offset) {
                    0 -> titles(0 until 60)
                    60 -> titles(listOf(59) + (60 until 120))
                    else -> titles(emptyList())
                }
            })
            fun cards() = descendants(screen.body).filter { (it.tag as? String)?.startsWith("media:movie:") == true }
            // Titles that arrive later join the grid a few rows a frame.
            fun settleRows() = repeat(6) { settleCatalog() }
            fun viewport() {
                // This fixture builds the window without Main.shell(), so its scroll hook is called by hand.
                @Suppress("UNCHECKED_CAST")
                (field(screen.activity, "updateTvCatalogViewport") as (() -> Unit)).invoke()
            }
            invoke(screen.activity, "catalogPage",
                arrayOf(String::class.java, String::class.java, Int::class.javaPrimitiveType!!, String::class.java),
                "movie", "", 0, "")
            settleCatalog()
            assertEquals(60, cards().size)
            assertTrue("The page has no button to press for more",
                descendants(screen.body).filterIsInstance<TextView>().none { it.text.startsWith("More titles") || it.text == "Previous page" })
            val grid = screen.body.findViewWithTag<View>("mobile:catalog:endless")
            assertTrue("More than a few screens of titles are loaded", grid.height > screen.scroll.height * 3)
            viewport()
            settleCatalog()
            assertEquals("Nothing more is read while the end is far off", listOf(0), offsets)
            val first = cards().first().let { descendants(it).filterIsInstance<android.widget.ImageView>().single() }
            assertNotNull("The posters on screen are asked for", first.getTag(R.id.cameo_artwork_request))
            // Near the end the next titles are read and join the same grid.
            screen.scroll.scrollTo(0, grid.bottom)
            viewport()
            settleRows()
            assertEquals(listOf(0, 60), offsets)
            assertEquals("Sixty new titles; the one already shown is not repeated", 120, cards().size)
            assertSame(grid, screen.body.findViewWithTag<View>("mobile:catalog:endless"))
            assertNull("A poster far above the screen lets its picture go", first.getTag(R.id.cameo_artwork_request))
            // The end of the catalog: one more read answers with nothing, and the page stops asking.
            screen.scroll.scrollTo(0, grid.bottom)
            viewport()
            settleCatalog()
            viewport()
            settleCatalog()
            assertEquals(listOf(0, 60, 121), offsets)
            // Back to this page draws every loaded title again without reading the catalog.
            @Suppress("UNCHECKED_CAST")
            (field(screen.activity, "restoreTvBrowse") as (() -> Unit)).invoke()
            screen.settle()
            assertEquals(120, cards().size)
            assertEquals(listOf(0, 60, 121), offsets)
        }
    }

    @Test
    @Config(sdk = [28], qualifiers = "w555dp-h876dp-port-mdpi")
    fun `a phone's anime Series shows each show once, and its page groups seasons, specials and films in order`() {
        fixture(MobileCameoTheme.DEEP_CURRENT.foundation, mobile = true).use { screen ->
            val worker = Executors.newSingleThreadExecutor()
            (field(screen.activity, "worker") as ExecutorService).shutdownNow()
            set(screen.activity, "worker", worker)
            fun settleCatalog() {
                worker.submit {}.get(5, TimeUnit.SECONDS)
                screen.settle()
            }
            fun record(id: String, name: String, subtype: String, start: String) = JSONObject().put("type", "anime").put("id", id)
                .put("attributes", JSONObject().put("canonicalTitle", name).put("subtype", subtype).put("startDate", start)
                    .put("posterImage", JSONObject().put("large", "https://posters.invalid/$id.jpg")))
            val records = mapOf(
                "1" to record("1", "Titan", "TV", "2013-04-07"),
                "2" to record("2", "Titan Season 2", "TV", "2017-04-01"),
                "3" to record("3", "Titan: The Final Season", "TV", "2020-12-07"),
                "4" to record("4", "Hero", "TV", "2016-04-03"),
                "5" to record("5", "Hero Season 2", "TV", "2017-04-01"),
                "8" to record("8", "Titan: Chronicle", "movie", "2020-07-17"),
                "9" to record("9", "Titan: Lost Girls", "OVA", "2017-12-08"),
            )
            val links = listOf(Triple("2", "prequel", "1"), Triple("3", "prequel", "2"), Triple("5", "prequel", "4"))
            set(screen.activity, "anime", AnimeCatalogApi(publicJson = { url ->
                // As on the phone, every address must pass the catalogue cache's gate.
                dev.pov.tv.data.PublicCatalogCache.validateAddress(url)
                if ("/media-relationships?" in url) {
                    val query = java.net.URLDecoder.decode(url.substringAfter('?'), "UTF-8")
                    val ids = query.substringAfter("filter[source_id]=").substringBefore('&').split(',')
                    val data = org.json.JSONArray()
                    val included = org.json.JSONArray()
                    links.filter { it.first in ids }.forEachIndexed { index, (from, role, to) ->
                        data.put(JSONObject().put("type", "mediaRelationships").put("id", "r$index")
                            .put("attributes", JSONObject().put("role", role))
                            .put("relationships", JSONObject()
                                .put("source", JSONObject().put("data", JSONObject().put("type", "anime").put("id", from)))
                                .put("destination", JSONObject().put("data", JSONObject().put("type", "anime").put("id", to)))))
                        included.put(records.getValue(to))
                    }
                    JSONObject().put("data", data).put("included", included)
                } else if ("filter%5Bsubtype%5D=movie" in url) JSONObject().put("data", org.json.JSONArray(listOf(records.getValue("8"))))
                else if ("filter%5Bsubtype%5D=OVA" in url) JSONObject().put("data", org.json.JSONArray(listOf(records.getValue("9"))))
                else JSONObject().put("data", org.json.JSONArray(listOf("1", "2", "4", "3", "5").map(records::getValue)))
            }, lookupId = { _, _, _ -> null }))
            invoke(screen.activity, "animePage",
                arrayOf(String::class.java, String::class.java, Int::class.javaPrimitiveType!!), "series", "", 0)
            repeat(4) { settleCatalog() }
            val cards = descendants(screen.body).mapNotNull { it.tag as? String }.filter { it.startsWith("anime:") }
            assertEquals("Each show is one poster, in the place of its first title", listOf("anime:1", "anime:4"), cards)
            assertEquals("Titan, Series · 2013", screen.body.findViewWithTag<View>("anime:1").contentDescription.toString())

            // Series pressed again: the page stays as it is, with no reading and no flicker.
            fun option(label: String) = descendants(screen.body).filterIsInstance<TextView>().first { it.text.toString() == label }
            val shown = screen.body.findViewWithTag<View>("anime:1")
            assertTrue(option("Series").performClick())
            screen.settle()
            assertSame("Series again keeps the page", shown, screen.body.findViewWithTag<View>("anime:1"))
            // Movies and Specials were read while Series was looked at, so each opens with its posters at once.
            settleCatalog()
            fun loading() = descendants(screen.body).filterIsInstance<TextView>().any { it.text.toString() == "Loading…" }
            assertTrue(option("Movies").performClick())
            screen.settle()
            assertNotNull("Movies opens with its posters in the same moment", screen.body.findViewWithTag<View>("anime:8"))
            assertFalse(loading())
            assertTrue(option("Specials").performClick())
            screen.settle()
            assertNotNull(screen.body.findViewWithTag<View>("anime:9"))
            assertFalse(loading())
            assertTrue(option("Series").performClick())
            screen.settle()
            assertEquals(listOf("anime:1", "anime:4"), descendants(screen.body).mapNotNull { it.tag as? String }.filter { it.startsWith("anime:") })
            assertFalse(loading())

            // The show's page: its titles in groups, the group it was opened for first, seasons named for their show.
            val season1 = AnimeTitle("1", "Titan", "series", "2013", subtype = "TV", startDate = "2013-04-07")
            val season2 = AnimeTitle("2", "Titan Season 2", "series", "2017", subtype = "TV", startDate = "2017-04-01")
            val final = AnimeTitle("3", "Titan: The Final Season", "series", "2020", subtype = "TV", startDate = "2020-12-07")
            val ova = AnimeTitle("6", "Titan: Lost Girls", "series", "2017", subtype = "OVA", startDate = "2017-12-08")
            val film = AnimeTitle("7", "Titan: Chronicle", "movie", "2020", subtype = "movie", startDate = "2020-07-17")
            val related = dev.pov.tv.data.AnimeRelated(listOf(season1, season2, final), listOf(film), listOf(ova))
            val host = LinearLayout(screen.activity).apply { orientation = LinearLayout.VERTICAL }
            screen.body.removeAllViews()
            screen.body.addView(host)
            invoke(screen.activity, "glassAnimeRelations",
                arrayOf(AnimeTitle::class.java, dev.pov.tv.data.AnimeRelated::class.java, LinearLayout::class.java, String::class.java),
                season2, related, host, "specials")
            screen.settle()
            val groups = descendants(host).mapNotNull { (it.tag as? String)?.takeIf { tag -> tag.startsWith("related:") && tag.count { c -> c == ':' } == 1 } }
            assertEquals(listOf("related:specials", "related:seasons", "related:movies"), groups)
            fun card(tag: String) = requireNotNull(host.findViewWithTag<View>(tag)).contentDescription.toString()
            assertEquals("Season 1, 2013", card("related:seasons:1"))
            assertEquals("Season 2, You are here", card("related:seasons:2"))
            assertEquals("The Final Season, 2020", card("related:seasons:3"))
            assertEquals("Titan: Lost Girls, OVA / extra · 2017", card("related:specials:6"))
            assertEquals("Titan: Chronicle, Anime movie · 2020", card("related:movies:7"))

            // Its episode menu holds every season of the show, this one's named as the show names it.
            set(screen.activity, "playbackPreferences", PlaybackPreferences(screen.activity))
            set(screen.activity, "store", SecureStore(screen.activity))
            set(screen.activity, "history", PlaybackStore(screen.activity))
            val media = MediaItemData("tt7654321", "series", "Titan")
            val episodes = (1..3).map { number ->
                AnimeEpisodeChoice(number, null, "Episode $number", "", "", PlaybackIdentity(media.imdbId, "series", media.title, 2, number))
            }
            val catalog = AnimeEpisodeCatalog(season2, media, listOf(AnimeEpisodeGroup("Season 2", 2, episodes)))
            val opened = mutableListOf<String>()
            val seasonsType = Class.forName("dev.pov.tv.MainActivity\$AnimeSeasons")
            val seasons = seasonsType.getDeclaredConstructor(List::class.java, kotlin.jvm.functions.Function1::class.java)
                .apply { isAccessible = true }
                .newInstance(listOf(season1, season2, final), { title: AnimeTitle -> opened += title.kitsuId })
            val section = LinearLayout(screen.activity).apply { orientation = LinearLayout.VERTICAL }
            screen.body.addView(section)
            invoke(screen.activity, "animeEpisodeMenu",
                arrayOf(AnimeEpisodeCatalog::class.java, LinearLayout::class.java, Boolean::class.javaPrimitiveType!!, seasonsType),
                catalog, section, true, seasons)
            screen.settle()
            val selector = section.findViewWithTag<TextView>("anime-group:anime:2")
            assertEquals("Season 2 · 3 episodes  \u25BE", selector.text.toString())
            assertTrue(selector.performClick())
            screen.settle()
            val sheet = requireNotNull(ShadowDialog.getLatestDialog()) { "The season menu opens" }
            val rows = descendants(sheet.window!!.decorView).filterIsInstance<TextView>().map { it.text.toString() }
            assertTrue("$rows", listOf("Season 1 · 2013", "Season 2 · 3 episodes", "The Final Season · 2020").all { it in rows })
            descendants(sheet.window!!.decorView).filterIsInstance<TextView>().first { it.text.toString() == "The Final Season · 2020" }
                .let { row -> generateSequence<View>(row) { it.parent as? View }.first { it.isClickable } }.performClick()
            screen.settle()
            assertEquals("Choosing another season opens it in this one's place", listOf("3"), opened)
        }
    }

    @Test
    @Config(sdk = [28], qualifiers = "w555dp-h876dp-port-mdpi")
    fun `a phone shows cast and crew as round portraits with names under them`() {
        fixture(MobileCameoTheme.DEEP_CURRENT.foundation, mobile = true).use { screen ->
            val people = listOf(
                CameoPersonCredit("nm1", "Peter Berg", "director"),
                CameoPersonCredit("nm2", "Nicholas Galitzine", "actor", character = "Blood"),
                CameoPersonCredit("nm3", "Bill Skarsgard", "actor", portrait = fixtureCastPortrait()),
                CameoPersonCredit("", "Ella Newton", "actor"),
                CameoPersonCredit("nm5", "Pat McAfee", "actor"),
            )
            val opened = mutableListOf<String>()
            val open: (CameoPersonCredit) -> Unit = { opened += it.name }
            invoke(screen.activity, "phoneCredits", arrayOf(List::class.java, kotlin.jvm.functions.Function1::class.java), people, open)
            screen.settle()
            val headings = descendants(screen.body).filterIsInstance<TextView>().map { it.text.toString() }
            assertTrue(headings.indexOf("Directors") in 0 until headings.indexOf("Cast"))
            val cells = descendants(screen.body).filter { (it.tag as? String)?.startsWith("credit:actor:") == true }
            assertEquals(4, cells.size)
            assertEquals("People stand across the page, not in a list", cells[0].top, cells[1].top)
            assertTrue(cells[1].left > cells[0].right)
            cells.forEach { cell ->
                val portrait = cell.findViewWithTag<View>("credit:portrait")
                assertEquals("Each portrait is a circle", portrait.width, portrait.height)
                assertTrue(portrait.width in 80..112)
                assertEquals(android.graphics.drawable.GradientDrawable.OVAL, (portrait.background as android.graphics.drawable.GradientDrawable).shape)
                assertTrue(portrait.clipToOutline)
            }
            val named = cells.first { it.contentDescription == "Nicholas Galitzine, Blood" } as ViewGroup
            assertEquals(listOf("NG", "Nicholas Galitzine", "Blood"), descendants(named).filterIsInstance<TextView>().map { it.text.toString() })
            assertTrue(named.performClick())
            assertEquals(listOf("Nicholas Galitzine"), opened)
            val unknown = cells.first { it.contentDescription == "Ella Newton" }
            assertFalse("Someone the catalog cannot identify has nothing to open", unknown.isClickable)
        }
    }

    @Test fun `choosing a TV movie genre restores focus to the updated genre button`() {
        fixture(ThemeSpec.CAMEO_GLASS).use { screen ->
            set(screen.activity, "catalog", CatalogApi { JSONObject("""{"metas":[]}""") })
            invoke(screen.activity, "catalogPage",
                arrayOf(String::class.java, String::class.java, Int::class.javaPrimitiveType!!, String::class.java),
                "movie", "", 0, "")
            screen.settle()
            // tvOS's segmented bar: common genres in one capsule, the rest behind its last segment.
            fun more() = screen.body.findViewWithTag<TextView>("catalog:genre:movie")
            fun segment(name: String) = screen.body.findViewWithTag<TextView>("catalog:genre:movie:$name")
            fun chooseInList(name: String) {
                val list = ShadowAlertDialog.getLatestAlertDialog().listView
                val index = (0 until list.adapter.count).single { list.adapter.getItem(it).toString() == name }
                assertTrue(list.performItemClick(null, index, list.adapter.getItemId(index)))
                screen.settle()
            }
            val original = more()
            assertEquals("More Genres", original.text)
            assertTrue(segment("All").isSelected)
            assertTrue(original.requestFocus())
            screen.key(KeyEvent.KEYCODE_DPAD_CENTER)
            chooseInList("Drama")
            assertNotSame(original, more())
            assertTrue(segment("Drama").isSelected)
            assertFalse(segment("All").isSelected)
            assertSame(segment("Drama"), screen.body.findFocus())
            // A genre outside the bar takes the last segment's place, chosen and focused.
            assertTrue(more().requestFocus())
            screen.key(KeyEvent.KEYCODE_DPAD_CENTER)
            chooseInList("Western")
            assertEquals("Western", more().text)
            assertTrue(more().isSelected)
            assertSame(more(), screen.body.findFocus())
        }
    }

    @Test
    @Config(sdk = [28], qualifiers = "w360dp-h800dp-notlong-port-mdpi")
    fun `glass source quality and selected option survive a file picker Back`() {
        fixture(MobileCameoTheme.MIDNIGHT_PREMIERE.foundation, mobile = true).use { screen ->
            invoke(screen.activity, "sourceChoiceAudit")
            screen.settle()
            fun quality() = screen.body.findViewWithTag<TextView>("playback:source-quality")
            fun choose(index: Int) = ShadowDialog.getLatestDialog().findViewById<ViewGroup>(android.R.id.content)
                .findViewWithTag<View>("pov_sheet_choice_$index")
            fun visibleSources() = descendants(screen.body).filter {
                (it.tag as? String)?.startsWith("source:") == true && it.visibility == View.VISIBLE
            }
            assertEquals(70, visibleSources().size)
            quality().performClick()
            assertTrue(choose(2).performClick())
            screen.settle()
            assertEquals("Quality · 1080p", quality().text)
            assertEquals(quality().text, quality().contentDescription)
            val keys = visibleSources().map { it.tag }
            assertEquals(24, keys.size)
            assertTrue(visibleSources().all { it.contentDescription.startsWith("1080p.") })
            assertTrue(visibleSources()[5].performClick())
            screen.settle()
            assertTrue(visibleSources().isEmpty())
            assertTrue(screen.body.findViewWithTag<View>("playback:back").performClick())
            screen.settle()
            assertEquals("Quality · 1080p", quality().text)
            assertEquals(keys, visibleSources().map { it.tag })
            quality().performClick()
            assertTrue(choose(2).isSelected)
            assertTrue(choose(0).performClick())
            screen.settle()
            assertEquals(70, visibleSources().size)
        }
    }

    private fun traverse(screen: Fixture, visitMini: Boolean) {
        assertEquals("fixture:source-service", screen.body.findFocus()?.tag)
        screen.key(KeyEvent.KEYCODE_DPAD_DOWN)
        for (index in 0 until 70) {
            if (index > 0) screen.key(KeyEvent.KEYCODE_DPAD_DOWN)
            screen.assertRow(index)
        }
        if (visitMini) {
            screen.key(KeyEvent.KEYCODE_DPAD_DOWN)
            screen.assertMini()
            screen.key(KeyEvent.KEYCODE_DPAD_UP)
            screen.assertRow(69)
        }
        for (index in 68 downTo 0) {
            screen.key(KeyEvent.KEYCODE_DPAD_UP)
            screen.assertRow(index)
        }
        screen.key(KeyEvent.KEYCODE_DPAD_UP)
        assertEquals("fixture:source-service", screen.body.findFocus()?.tag)
        screen.key(KeyEvent.KEYCODE_DPAD_DOWN); screen.assertRow(0)
        screen.key(KeyEvent.KEYCODE_DPAD_DOWN); screen.assertRow(1)
    }

    private class Fixture(val owner: ActivityController<MainActivity>, val activity: MainActivity,
        val body: LinearLayout, val scroll: ScrollView, val host: FrameLayout, val mini: FrameLayout,
        val listener: ViewTreeObserver.OnGlobalFocusChangeListener) : AutoCloseable {
        fun render() {
            invoke(activity, "sourceChoiceAudit"); settle()
            assertEquals("Actual Sony pixel width must be exercised", 1920, activity.resources.displayMetrics.widthPixels)
            assertEquals(70, rows().size)
            assertEquals("A source card is 202 actual pixels on the 1920px TV", 202, rows().first().height)
            val list = rows().first().parent as TvChoiceList
            assertEquals("Source row gap is 18 actual pixels", 18,
                (rows().first().layoutParams as LinearLayout.LayoutParams).bottomMargin)
            assertTrue("Seventy rows exceed Android 8 FocusFinder's squared-distance overflow range", list.height > 15_000)
        }
        fun showSyntheticMini() {
            val header = body.findFocus()
            assertEquals("fixture:source-service", header?.tag)
            set(activity, "miniFocus", MiniPlayerFocusRouter(body, mini))
            mini.visibility = View.VISIBLE
            settle()
            assertTrue("Synthetic mini is a visible focus target", mini.isShown && mini.isFocusable)
            assertSame("Showing the synthetic mini must not move natural header focus", header, body.findFocus())
        }
        fun rows() = descendants(body).filterIsInstance<TvChoiceRow>().filter { (it.tag as? String)?.startsWith("source:") == true }
        fun settle() {
            layout(); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(160)); layout()
            shadowOf(Looper.getMainLooper()).idle(); layout()
        }
        private fun layout() {
            val scale = activity.resources.displayMetrics.widthPixels / 960f
            val width = (700 * scale).toInt()
            val height = (350 * scale).toInt()
            host.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            host.layout(0, 0, width, height)
        }
        fun key(code: Int) {
            val focused = activity.window.decorView.findFocus()
            assertNotNull("Main's native window owns a selected target", focused)
            assertTrue("Only actual source content or the synthetic mini owns focus", focused === body.findFocus() || focused === mini)
            // Robolectric shadows Activity.currentFocus separately from the real decor focus.
            // Bridge only the verified native selection; all key events still use Main dispatch.
            shadowOf(activity).setCurrentFocus(focused)
            activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
            shadowOf(activity).setCurrentFocus(activity.window.decorView.findFocus())
            activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
            settle()
        }
        fun assertRow(index: Int) {
            val row = rows()[index]
            assertSame("Source $index must own focus", row, body.findFocus())
            val bounds = android.graphics.Rect(0, 0, row.width, row.height)
            body.offsetDescendantRectToMyCoords(row, bounds)
            assertTrue("Source $index top must be visible", bounds.top >= scroll.scrollY)
            assertTrue("Source $index bottom must be visible", bounds.bottom <= scroll.scrollY + scroll.height)
        }
        fun assertMini() {
            assertSame("Down at the final source reaches the synthetic mini", mini, activity.window.decorView.findFocus())
            assertFalse("The source list releases focus at its bottom edge", body.hasFocus())
        }
        override fun close() {
            activity.window.decorView.viewTreeObserver.takeIf { it.isAlive }?.removeOnGlobalFocusChangeListener(listener)
            for (name in listOf("worker", "images", "authWorker")) (field(activity, name) as ExecutorService).shutdownNow()
            activity.finish(); shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun fixture(theme: ThemeSpec, mobile: Boolean = false, nativeTvScroll: Boolean = false): Fixture {
        val owner = Robolectric.buildActivity(MainActivity::class.java)
        val activity = owner.get()
        shadowOf(requireNotNull(activity.getSystemService(UiModeManager::class.java))).setCurrentModeType(
            if (mobile) Configuration.UI_MODE_TYPE_NORMAL else Configuration.UI_MODE_TYPE_TELEVISION)
        shadowOf(activity.packageManager).setSystemFeature(PackageManager.FEATURE_TOUCHSCREEN, mobile)
        activity.setTheme(R.style.AppTheme)
        activity.window.decorView // Initialize Main's native dispatch target without starting accounts/network.
        val body = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        val scroll = (if (nativeTvScroll) CameoTvScrollView(activity) else ScrollView(activity)).apply {
            isFillViewport = true
            isSmoothScrollingEnabled = false
            addView(body)
        }
        val mini = FrameLayout(activity).apply { visibility = View.GONE; tag = "fixture:synthetic-mini-no-playback" }
        val host = FrameLayout(activity).apply {
            addView(scroll, FrameLayout.LayoutParams(-1, -1))
            addView(mini, FrameLayout.LayoutParams(494, 290, Gravity.BOTTOM or Gravity.END))
        }
        val controller = TvFocusController(body, scroll)
        set(activity, "theme", theme); set(activity, "body", body); set(activity, "scroller", scroll)
        set(activity, "focusController", controller); set(activity, "heroBackdrop", FrameLayout(activity)); set(activity, "publicPreview", true)
        activity.setContentView(host)
        val listener = field(activity, "contentFocusChanged") as ViewTreeObserver.OnGlobalFocusChangeListener
        activity.window.decorView.viewTreeObserver.addOnGlobalFocusChangeListener(listener)
        // Attach Main's real decor without invoking Main.onCreate/accounts/catalogs. This is the
        // same manual lifecycle used by ContinueWatchingMenuTest; no second Activity handles keys.
        owner.visible().windowFocusChanged(true)
        shadowOf(Looper.getMainLooper()).idle()
        return Fixture(owner, activity, body, scroll, host, mini, listener)
    }
    companion object {
        private fun invoke(activity: MainActivity, name: String, types: Array<Class<*>> = emptyArray(), vararg args: Any?) =
            MainActivity::class.java.getDeclaredMethod(name, *types).apply { isAccessible = true }.invoke(activity, *args)
        private fun field(activity: MainActivity, name: String) = MainActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.get(activity)
        private fun set(activity: MainActivity, name: String, value: Any) = MainActivity::class.java.getDeclaredField(name).apply { isAccessible = true }.set(activity, value)
        private fun descendants(view: View): List<View> = listOf(view) + if (view is ViewGroup)
            (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) } else emptyList()
    }
}
