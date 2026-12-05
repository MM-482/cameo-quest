package dev.pov.tv

import android.app.Activity
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import dev.pov.tv.data.ApiException
import java.time.Duration
import java.util.concurrent.CompletableFuture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w360dp-h780dp-port-mdpi")
class MobileCameoSearchTest {
    private data class Query(
        val input: MobileSearchRequest,
        val reply: (Result<MobileSearchPage>) -> Unit,
        val task: CompletableFuture<Unit> = CompletableFuture(),
    ) {
        fun succeed(vararg titles: MobileSearchTitle) = reply(Result.success(MobileSearchPage(titles.toList())))
    }

    @Test fun `all search shows the faster section without replacing its rows when the slower section arrives`() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val context = controller.get()
            val body = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            context.setContentView(body)
            val queries = mutableListOf<Query>()
            val state = MobileSearchState(MobileSearchFilter.ALL, "Dune")
            var ready = 0
            MobileCameoSearch(context, MobileCameoTheme.DEEP_CURRENT, state,
                search = { input, reply -> Query(input, reply).also { queries += it }.task },
                loadImage = { _, _ -> },
                scope = MobileSearchScope.CATALOG,
                onInitialResultsReady = { ready++ },
            ).mount(body, openKeyboard = false)
            fun request(term: String, type: String) = queries.single { it.input.query == term && it.input.type == type }
            fun result(description: String) = descendants(body).singleOrNull { it.contentDescription == description }
            fun enter(term: String) {
                body.findViewWithTag<EditText>("mobile:search-query").setText(term)
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(350))
            }

            shadowOf(Looper.getMainLooper()).idle()
            val slowMovie = request("Dune", "movie")
            request("Dune", "series").succeed(MobileSearchTitle("Dune", "TV show", "2024", "", "media:series:tt7654321") {})
            val shown = requireNotNull(result("Dune, TV show, 2024"))
            assertEquals(1, ready)
            slowMovie.succeed(MobileSearchTitle("Dune", "Movie", "2021", "", "media:movie:tt1234567") {})
            request("Dune", "all").succeed()
            assertSame(shown, result("Dune, TV show, 2024"))
            assertTrue(result("Dune, Movie, 2021") != null)
            assertEquals(1, ready)

            enter("Arrival")
            val previousMovie = request("Arrival", "movie")
            enter("Solaris")
            assertTrue(previousMovie.task.isCancelled)
            previousMovie.succeed(MobileSearchTitle("Arrival", "Movie", "", "", "media:movie:tt1234568") {})
            request("Solaris", "movie").succeed(MobileSearchTitle("Solaris", "Movie", "", "", "media:movie:tt1234569") {})
            assertTrue(result("Arrival, Movie") == null)
            assertTrue(result("Dune, TV show, 2024") == null)
            assertTrue(result("Solaris, Movie") != null)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun `unified search rejects stale replies and opens the show instead of a same-name movie`() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val context = controller.get()
            val body = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            context.setContentView(body)
            val queries = mutableListOf<Query>()
            val opened = mutableListOf<String>()
            val state = MobileSearchState(MobileSearchFilter.ALL)
            MobileCameoSearch(context, MobileCameoTheme.MIDNIGHT_PREMIERE, state,
                { input, reply -> Query(input, reply).also { queries += it }.task },
                { _, _ -> }, MobileSearchScope.CATALOG,
            ).mount(body, openKeyboard = false)
            val input = body.findViewWithTag<EditText>("mobile:search-query")
            input.setText("Du")
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(350))
            assertEquals(listOf("movie" to false, "series" to false, "all" to true), queries.map { it.input.type to it.input.anime })
            input.setText("Dune")
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(350))
            assertTrue(queries.filter { it.input.query == "Du" }.all { it.task.isCancelled })
            val movie = MobileSearchTitle("Dune", "Movie", "2021", "", "media:movie:tt1234567") { opened += "movie" }
            val show = MobileSearchTitle("Dune", "TV show", "2024", "", "media:series:tt7654321") { opened += "series" }
            queries.single { it.input.query == "Du" && it.input.type == "movie" }.succeed(movie.copy(title = "Stale"))
            queries.single { it.input.query == "Dune" && it.input.type == "movie" }.succeed(movie)
            queries.single { it.input.query == "Dune" && it.input.type == "series" }.succeed(show)
            queries.single { it.input.query == "Dune" && it.input.anime }.succeed()
            assertTrue(descendants(body).none { it.contentDescription?.startsWith("Stale") == true })
            assertTrue(descendants(body).any { it.contentDescription == "Dune, Movie, 2021" })
            descendants(body).single { it.contentDescription == "Dune, TV show, 2024" }.performClick()
            assertEquals(listOf("series"), opened)

            val priorRequests = queries.size
            descendants(body).filterIsInstance<TextView>().single { it.text == "TV Shows" && it.isClickable }.performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(priorRequests, queries.size)
            assertTrue(body.findViewWithTag<View>(show.tag) != null)
            input.setText("Dune Messiah")
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(350))
            assertEquals("Dune Messiah" to "series", queries.last().input.let { it.query to it.type })
            queries.last().reply(Result.failure(IllegalStateException("Offline")))
            assertTrue(descendants(body).filterIsInstance<TextView>().any { it.text == "Try again" && it.isClickable })
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun `global search keeps Movies TV Shows and Anime in order and opens the exact anime title`() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val context = controller.get()
            val body = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            context.setContentView(body)
            val queries = mutableListOf<Query>()
            val opened = mutableListOf<String>()
            val state = MobileSearchState(MobileSearchFilter.ALL, "Orbit")
            var ready = 0
            fun mount() {
                MobileCameoSearch(context, MobileCameoTheme.DEEP_CURRENT, state,
                    search = { input, reply -> Query(input, reply).also { queries += it }.task },
                    loadImage = { _, _ -> },
                    scope = MobileSearchScope.CATALOG,
                    onInitialResultsReady = { ready++ },
                ).mount(body, openKeyboard = false)
            }
            fun title(key: String, format: String) =
                MobileSearchTitle("Orbit", format, "2024", "", key) { opened += key }
            fun chip(label: String) =
                descendants(body).filterIsInstance<TextView>().single { it.text == label && it.isClickable }
            val movie = title("media:movie:tt1234567", "Movie")
            val show = title("media:series:tt1234568", "TV show")
            val animeSeries = title("anime:101", "Series / season")
            val animeMovie = title("anime:102", "Anime movie")
            val main = shadowOf(Looper.getMainLooper())
            mount()
            main.idle()

            assertEquals(3, queries.size)
            assertTrue(queries.all { it.input.query == "Orbit" && it.input.offset == 0 })
            val anime = queries.single { it.input.anime }
            assertEquals("all", anime.input.type)
            anime.succeed(animeSeries, animeMovie)
            val earlyAnime = requireNotNull(body.findViewWithTag<View>(animeMovie.tag))
            assertEquals(1, ready)
            queries.single { it.input.type == "series" }.succeed(show)
            queries.single { it.input.type == "movie" }.succeed(movie)
            val labels = listOf("Movies", "TV Shows", "Anime")
            assertEquals(labels, descendants(body).filterIsInstance<TextView>()
                .filter { !it.isClickable && it.text.toString() in labels }.map { it.text.toString() })
            assertSame(earlyAnime, body.findViewWithTag<View>(animeMovie.tag))
            assertEquals(1, ready)
            assertEquals("Orbit, Anime movie, 2024", earlyAnime.contentDescription)
            assertTrue(earlyAnime.performClick())
            assertEquals(listOf("anime:102"), opened)

            assertTrue(chip("Anime").performClick())
            main.idle()
            assertTrue(chip("Anime").isSelected)
            assertEquals("The same anime page is used by All and the Anime filter", 3, queries.size)
            assertTrue(body.findViewWithTag<View>(animeSeries.tag) != null)
            assertTrue(body.findViewWithTag<View>(animeMovie.tag) != null)
            assertTrue(body.findViewWithTag<View>(movie.tag) == null)
            assertTrue(body.findViewWithTag<View>(show.tag) == null)

            fun format(type: String) = requireNotNull(body.findViewWithTag<TextView>("mobile:search:anime-format:$type"))
            assertEquals(listOf("All anime", "Series", "Films", "Specials"),
                listOf("all", "series", "movie", "special").map { format(it).text.toString() })
            assertTrue(format("all").isSelected)
            assertTrue(format("movie").performClick())
            main.idle()
            assertEquals(4, queries.size)
            val filmRequest = queries.last()
            assertTrue(filmRequest.input.anime)
            assertEquals(Triple("Orbit", "movie", 0), filmRequest.input.let { Triple(it.query, it.type, it.offset) })
            filmRequest.succeed(animeMovie)
            assertTrue(body.findViewWithTag<View>(animeSeries.tag) == null)
            assertTrue(body.findViewWithTag<View>(animeMovie.tag) != null)

            val priorRequests = queries.size
            body.removeAllViews()
            mount()
            main.idle()
            assertEquals(priorRequests, queries.size)
            assertEquals("Orbit", body.findViewWithTag<EditText>("mobile:search-query").text.toString())
            assertTrue(chip("Anime").isSelected)
            assertTrue(format("movie").isSelected)
            assertTrue(body.findViewWithTag<View>(animeMovie.tag) != null)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun `anime search keeps exact result format and retains the selected filter and page`() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val context = controller.get()
            val body = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            context.setContentView(body)
            val queries = mutableListOf<Query>()
            val opened = mutableListOf<String>()
            val state = MobileSearchState(MobileSearchFilter.ALL)
            fun mount() {
                MobileCameoSearch(context, MobileCameoTheme.DEEP_CURRENT, state,
                    { input, reply -> Query(input, reply).also { queries += it }.task },
                    { _, _ -> }, MobileSearchScope.ANIME,
                ).mount(body, openKeyboard = false)
            }
            fun show(label: String): TextView =
                descendants(body).filterIsInstance<TextView>().single { it.text == label && it.isClickable }
            fun title(id: String, format: String, year: String, name: String = "Blue Horizon") =
                MobileSearchTitle(name, format, year, "", "anime:$id") { opened += id }

            mount()
            val input = body.findViewWithTag<EditText>("mobile:anime-search-query")
            input.setText("K")
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(350))
            assertEquals(listOf("K" to "all"), queries.map { it.input.query to it.input.type })
            assertTrue(queries.single().input.anime)
            input.setText("Blue Horizon")
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(350))
            assertTrue(queries.first().task.isCancelled)
            queries.first().succeed(title("99", "Anime movie", "1999", "Stale"))
            val series = title("101", "Series / season", "2022")
            val film = title("102", "Anime movie", "2024")
            val special = title("103", "OVA / extra", "2023")
            queries.last().succeed(series, film, special)
            assertTrue(descendants(body).none { it.contentDescription?.startsWith("Stale") == true })
            assertEquals("Blue Horizon, Anime movie, 2024", body.findViewWithTag<View>("anime:102").contentDescription)
            body.findViewWithTag<View>("anime:103").performClick()
            assertEquals(listOf("103"), opened)

            show("Movies").performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("movie" to 0, queries.last().input.let { it.type to it.offset })
            queries.last().reply(Result.success(MobileSearchPage(listOf(film), nextOffset = 20)))
            show("More results").performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("movie" to 20, queries.last().input.let { it.type to it.offset })
            queries.last().reply(Result.success(MobileSearchPage(listOf(film), previousOffset = 0)))
            body.findViewWithTag<View>("anime:102").performClick()
            assertEquals(listOf("103", "102"), opened)

            val priorRequests = queries.size
            body.removeAllViews()
            mount()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("Blue Horizon", body.findViewWithTag<EditText>("mobile:anime-search-query").text.toString())
            assertTrue(show("Movies").isSelected)
            assertEquals(20, state.offset)
            assertEquals(priorRequests, queries.size)
            assertTrue(body.findViewWithTag<View>("anime:102") != null)
            body.findViewWithTag<EditText>("mobile:anime-search-query").setText("New anime query")
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(350))
            assertEquals(Triple("New anime query", "movie", 0), queries.last().input.let { Triple(it.query, it.type, it.offset) })
            queries.last().reply(Result.failure(ApiException(429, "Busy", retryAfterSeconds = 45)))
            assertTrue(descendants(body).filterIsInstance<TextView>().any { it.text == "Kitsu is busy. Try again in 45 seconds." })
            assertTrue(show("Try again").isClickable)
        } finally { controller.pause().stop().destroy() }
    }

    private fun descendants(view: View): List<View> = listOf(view) +
        if (view is ViewGroup) (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) } else emptyList()
}
