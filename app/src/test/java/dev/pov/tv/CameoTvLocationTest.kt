package dev.pov.tv

import dev.pov.tv.data.MediaItemData
import dev.pov.tv.data.PlaybackIdentity
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class CameoTvLocationTest {
    @Test fun savedLocationRetainsCanonicalNavigationAndPublicTitleOrder() {
        val film = PlaybackIdentity("tt1234567", "movie", "Film")
        val anime = PlaybackIdentity("8674", "series", "Anime special", 1, 2, "kitsu")
        val first = MediaItemData("tt2345678", "series", "Second", "2024", poster = "https://private.invalid/image")
        val second = MediaItemData("tt1234567", "movie", "First", "2001")
        val location = CameoTvLocation(
            route = "title",
            query = "Previous search",
            genre = "Science Fiction",
            type = "series",
            offset = 40,
            season = 1,
            title = anime,
            resume = film,
            focus = TvFocusSnapshot("anime-episode:8674:1:2", 420),
            shelves = linkedMapOf("cameo-tv:shelf:movies" to 82),
            titles = listOf(first, second, first.copy(title = "Duplicate")),
            nextOffset = 60,
            searchFilter = "anime",
            animeType = "special",
            animeOnly = true,
        )
        val serialized = CameoTvLocationStore.encode(location)
        assertFalse(serialized.contains("private.invalid"))
        assertEquals(location.copy(titles = listOf(first.copy(poster = ""), second)), CameoTvLocationStore.decode(serialized))
    }

    @Test fun unsupportedOrMalformedSavedRoutesCannotBeOpened() {
        assertThrows(IllegalArgumentException::class.java) {
            CameoTvLocationStore.encode(CameoTvLocation(route = "source"))
        }
        val known = JSONObject(CameoTvLocationStore.encode(CameoTvLocation(route = "movie")))
        assertThrows(IllegalArgumentException::class.java) {
            CameoTvLocationStore.decode(known.put("route", "settings").toString())
        }
        assertThrows(IllegalArgumentException::class.java) {
            CameoTvLocationStore.decode(known.put("route", "movie").put("version", 999).toString())
        }
        assertThrows(Exception::class.java) { CameoTvLocationStore.decode("invalid json") }
    }

    @Test fun unsafeStringsAndProviderIdentitiesStayOutOfSavedLocations() {
        val address = "https://private.invalid/file?token=fixture"
        val unsupported = PlaybackIdentity("provider:file", "movie", "File", catalogNamespace = "offcloud")
        val location = CameoTvLocation(
            route = "search",
            query = address,
            genre = address,
            title = unsupported,
            focus = TvFocusSnapshot("source:$address", -10),
            shelves = mapOf("cameo-tv:shelf:$address" to 95, "unknown" to 23),
            titles = listOf(MediaItemData("tt1234567", "movie", address, "2026")),
            searchFilter = address,
            animeType = address,
        )
        val serialized = CameoTvLocationStore.encode(location)
        assertFalse(serialized.contains("private.invalid"))
        val injected = JSONObject(serialized)
            .put("query", address)
            .put("searchFilter", address)
            .put("animeType", address)
            .put("shelves", JSONObject().put("cameo-tv:shelf:$address", 35))
            .put("resume", unsupported.toJson())
            .put("titles", JSONArray().put(JSONObject().put("id", address).put("type", "movie")).put("invalid"))
        val result = CameoTvLocationStore.decode(injected.toString())
        assertEquals("", result.query)
        assertEquals("", result.genre)
        assertNull(result.title)
        assertNull(result.resume)
        assertEquals(TvFocusSnapshot(null, 0), result.focus)
        assertTrue(result.shelves.isEmpty())
        assertTrue(result.titles.isEmpty())
        assertEquals("all", result.searchFilter)
        assertEquals("all", result.animeType)
    }

    @Test fun oversizedSnapshotRestartsTheSameCatalogWithoutSkippingPages() {
        val limit = CameoTvLocationStore.MAX_TITLES
        val titles = (0..limit).map { index -> MediaItemData("tt${1_000_000 + index}", "movie", "Film $index") }
        val limited = CameoTvLocation(route = "movie", genre = "Comedy", titles = titles.take(limit), nextOffset = limit)
        assertEquals(limited.titles, CameoTvLocationStore.decode(CameoTvLocationStore.encode(limited)).titles)
        val oversized = limited.copy(titles = titles, nextOffset = limit + 1, focus = TvFocusSnapshot("last", 200_000))
        val restored = CameoTvLocationStore.decode(CameoTvLocationStore.encode(oversized))
        assertEquals("Comedy", restored.genre)
        assertTrue(restored.titles.isEmpty())
        assertNull(restored.nextOffset)
        assertEquals(TvFocusSnapshot(null, 0), restored.focus)
    }

    @Test fun recentLocationSurvivesReopeningAndStaysWithItsProfile() {
        val app = RuntimeEnvironment.getApplication()
        val profiles = CameoProfiles(app)
        val store = CameoTvLocationStore(app)
        val movies = CameoTvLocation(route = "movie", genre = "Comedy", focus = TvFocusSnapshot("movie:tt1234", 350))
        val anime = CameoTvLocation(route = "anime", type = "special")
        assertNull(store.read())
        store.save(movies)
        val guest = profiles.create("Family")
        profiles.activate(guest.id)
        assertNull(store.read())
        store.save(anime)
        assertEquals(anime, CameoTvLocationStore(app).read())
        profiles.activate(CameoProfiles.DEFAULT_ID)
        assertEquals(movies, CameoTvLocationStore(app).read())
    }
}
