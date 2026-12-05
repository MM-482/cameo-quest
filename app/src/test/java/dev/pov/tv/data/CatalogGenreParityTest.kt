package dev.pov.tv.data

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class CatalogGenreParityTest {
    @get:Rule
    val temporary = TemporaryFolder()

    @Test fun `movie genre and page use official Cinemeta path extras accepted by public cache`() {
        var requested = ""
        val api = CatalogApi { url -> requested = url; JSONObject("""{"metas":[]}""") }
        api.popular("movie", 100, "Sci-Fi")
        assertEquals("https://v3-cinemeta.strem.io/catalog/movie/top/skip=100&genre=Sci-Fi.json", requested)
        PublicCatalogCache.validateAddress(requested)
        api.popular("movie", genre = "All genres")
        assertEquals("https://v3-cinemeta.strem.io/catalog/movie/top/skip=0.json", requested)
    }

    @Test fun `series genres include official series-only formats and reject them for movies`() {
        var requests = 0
        val api = CatalogApi { requests++; JSONObject("""{"metas":[]}""") }
        assertEquals(19, api.genres("movie").size)
        assertEquals(22, api.genres("series").size)
        api.popular("series", genre = "Reality-TV")
        try { api.popular("movie", genre = "Reality-TV"); fail("Expected movie genre rejection") } catch (_: IllegalArgumentException) { }
        try { api.popular("movie", genre = "Action&apikey=private-fixture"); fail("Expected unsupported genre rejection") } catch (_: IllegalArgumentException) { }
        assertEquals(1, requests)
    }

    @Test fun `popular page advances by raw entries and only empty provider output ends the catalog`() {
        val api = CatalogApi { url ->
            when {
                url.endsWith("/skip=100.json") -> JSONObject("""{"metas":[
                    {"id":"tt1234501","name":"A valid title"},
                    {"id":"tt1234501","name":"Duplicate title"},
                    {"id":"unsupported","name":"Unsupported ID"},
                    {"id":"tt1234502","name":" "},
                    null
                ]}""")
                url.endsWith("/skip=105.json") -> JSONObject("""{"metas":[{"name":"Missing ID"}]}""")
                url.endsWith("/skip=106.json") -> JSONObject("""{"metas":[]}""")
                else -> error("Unexpected catalog URL: $url")
            }
        }
        val page = api.popularPage("movie", 100)
        assertEquals(listOf("A valid title"), page.items.map { it.title })
        assertEquals(105, page.nextOffset)
        assertEquals(page.items, api.popular("movie", 100))

        val ignored = api.popularPage("movie", requireNotNull(page.nextOffset))
        assertTrue(ignored.items.isEmpty())
        assertEquals(106, ignored.nextOffset)

        val end = api.popularPage("movie", requireNotNull(ignored.nextOffset))
        assertTrue(end.items.isEmpty())
        assertNull(end.nextOffset)
    }

    @Test fun `popular page returns the notice from the corresponding cache read`() {
        var requests = 0
        val cache = PublicCatalogCache(temporary.newFolder(), {
            requests++
            JSONObject("""{"metas":[{"id":"tt1234501","name":"Cached show"}]}""")
        }, now = { 1_000_000L })
        val api = CatalogApi(cache)
        assertNull(api.popularPage("series", genre = "Reality-TV").notice)
        val saved = api.popularPage("series", genre = "Reality-TV")
        assertEquals(listOf("Cached show"), saved.items.map { it.title })
        assertEquals(1, saved.nextOffset)
        assertEquals("Showing recently saved public catalog metadata.", saved.notice)
        assertEquals(1, requests)
    }

    @Test fun `invalid response remains a retryable failure and offset cannot wrap`() {
        val api = CatalogApi { url ->
            if (url.endsWith("/skip=${Int.MAX_VALUE}.json"))
                JSONObject("""{"metas":[{"id":"tt1234501","name":"Last possible offset"}]}""")
            else JSONObject("""{"unexpected":[]}""")
        }
        assertEquals(1, api.popularPage("movie", Int.MAX_VALUE).items.size)
        assertNull(api.popularPage("movie", Int.MAX_VALUE).nextOffset)
        assertThrows(IllegalStateException::class.java) { api.popularPage("movie") }
    }
}
