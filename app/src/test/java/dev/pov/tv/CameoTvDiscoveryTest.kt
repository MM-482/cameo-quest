package dev.pov.tv

import dev.pov.tv.data.AnimeAirDate
import dev.pov.tv.data.AnimeAirDates
import dev.pov.tv.data.CatalogApi
import dev.pov.tv.data.EpisodeData
import dev.pov.tv.data.MediaItemData
import dev.pov.tv.data.PlaybackIdentity
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class CameoTvDiscoveryTest {
    @Test fun importedFilesNeverJoinSavedTitlesByNameOrDifferentEpisode() {
        val show = MediaItemData("tt1234567", "series", "A shared name")
        val first = PlaybackIdentity(show.imdbId, show.type, show.title, 2, 1)
        val second = first.copy(episode = 2)
        val watchlist = listOf(CameoLibraryEntry.catalog(show, first), CameoLibraryEntry.catalog(show, second))
        val input = listOf(
            source("unmatched", show.title, null),
            source("exact", "A library file", first),
            source("wrong-namespace", "Another file", second.copy(catalogNamespace = "server:other")),
        )
        val result = CameoTvLibraryIndex.collect(watchlist, input)
        assertEquals(setOf("unmatched", "exact", "wrong-namespace"),
            result.titles.filter { it.available }.flatMap { it.sources }.map { it.entry.id }.toSet())
        assertEquals(listOf("exact"), result.titles.single { it.identity == first }.sources.map { it.entry.id })
        assertFalse(result.titles.single { it.identity == second }.available)
    }

    @Test fun seriesSummaryRetainsExactEpisodeChoicesAndOnlyBadgesConfirmedCopies() {
        val series = MediaItemData("tt1234567", "series", "Series")
        val identity = PlaybackIdentity(series.imdbId, series.type, series.title)
        val fourth = identity.copy(season = 3, episode = 4)
        val fifth = fourth.copy(episode = 5)
        val special = fourth.copy(season = 0, episode = 1)
        val alternate = fourth.copy(catalogNamespace = "another-catalog")
        val sources = listOf(
            source("five", "Fifth episode", fifth).copy(ready = false),
            source("four", "Fourth episode", fourth),
            source("four-alt", "Alternate fourth episode", fourth),
            source("special", "Special", special),
            source("other-catalog", "Other catalog", alternate),
        )
        val result = CameoTvLibraryIndex.collect(listOf(CameoLibraryEntry.catalog(series)), sources)
        assertEquals(setOf("series" to series.imdbId), result.availableTitles)
        assertEquals(2, result.visibleTitles.size)
        val display = checkNotNull(result.availableTitle(series))
        assertEquals(identity, display.identity)
        assertEquals(listOf(fourth, fifth, special), display.episodes.map { it.identity })
        assertEquals(listOf("four", "four-alt"), display.episodes.first().sources.map { it.entry.id })
        assertFalse(display.episodes[1].available)
        assertTrue(result.titles.any { it.identity == alternate })
        val unverified = CameoTvLibraryIndex.collect(emptyList(), sources.map { it.copy(ready = false) })
        assertTrue(unverified.availableTitles.isEmpty())
        assertNull(unverified.availableTitle(series))
    }

    @Test fun calendarKeepsExactEpisodesProviderDatesAndUnaffectedTitlesDuringFailure() {
        val show = PlaybackIdentity("tt1234567", "series", "Friday show")
        val anime = PlaybackIdentity("7442", "series", "Anime", catalogNamespace = "kitsu")
        val offline = show.copy(imdbId = "tt1234568", title = "Offline")
        val dates = CameoWeeklyCalendar.load(LocalDate.of(2026, 11, 28), listOf(show, anime, offline), ZoneId.of("America/New_York"),
            tv = { value ->
                check(value.imdbId == show.imdbId)
                value.copy(episodes = listOf(EpisodeData(2, 4, "Episode Four", "2026-11-27T02:00:00Z"),
                    EpisodeData(2, 5, "Later", "2026-11-30"), EpisodeData(2, 6, "Invalid", "2026-11-99")))
            },
            anime = { AnimeAirDates(listOf(AnimeAirDate(13, "Anime Part", "2026-11-28")), limited = true) },
        )
        assertEquals(LocalDate.of(2026, 11, 23), dates.start)
        assertEquals(1, dates.unavailable)
        assertTrue(dates.limited)
        val (canonical, kitsu) = dates.releases
        assertEquals(LocalDate.of(2026, 11, 26), canonical.date)
        assertEquals(show.copy(season = 2, episode = 4), canonical.playback)
        assertEquals(anime, kitsu.series)
        assertEquals(13, kitsu.episodeNumber)
        assertNull(kitsu.playback)
    }

    @Test fun creditsAndFilmographyUseExactEntitiesAndRejectSameNamePeople() {
        val film = MediaItemData("tt1234567", "movie", "Original film")
        val response = mapOf(
            "Q101" to entity("Q101", "Original film", "P345" to listOf(film.imdbId), "P31" to listOf(link("Q11424")),
                "P161" to listOf(link("Q201")), "P57" to listOf(link("Q203"))),
            "Q102" to entity("Q102", "Other film", "P345" to listOf("tt1234568"), "P31" to listOf(link("Q11424")),
                "P161" to listOf(link("Q202"))),
            "Q201" to entity("Q201", "Alex Same", "P31" to listOf(link("Q5")), "P106" to listOf(link("Q33999"))),
            "Q202" to entity("Q202", "Alex Same", "P31" to listOf(link("Q5")), "P106" to listOf(link("Q33999"))),
            "Q203" to entity("Q203", "Riley Director", "P31" to listOf(link("Q5")), "P106" to listOf(link("Q2526255"))),
        )
        val api = CameoCreditsApi(CatalogApi { error("Unexpected fallback") }) { url ->
            when {
                "action=wbgetentities" in url -> JSONObject().put("entities", JSONObject(response))
                "action=wbsearchentities" in url -> JSONObject().put("search", JSONArray().put(
                    JSONObject().put("id", "Q201").put("label", "Alex Same"),
                ).put(JSONObject().put("id", "Q202").put("label", "Alex Same")))
                "P345%3Dtt1234567" in url -> search("Q101")
                "P161%3DQ201" in url -> search("Q101", "Q102")
                else -> error("Unexpected public fixture request")
            }
        }
        val people = api.credits(film)
        assertEquals(listOf("Q203" to "director", "Q201" to "cast"), people.map { it.id to it.role })
        assertEquals(listOf(film.imdbId), api.filmography(people.last()).map { it.imdbId })
        assertNull(api.findPerson("Alex Same", "cast"))
    }

    @Test fun aTitlesWholeBillingIsShownWithEachPersonsPublicEntryWhereThereIsOne() {
        // The catalogue bills a director and three actors; the public database knows two of them and one more actor.
        val film = MediaItemData("tt1234567", "movie", "Original film")
        val billing = JSONObject().put("meta", JSONObject().put("id", film.imdbId).put("imdb_id", film.imdbId).put("type", "movie")
            .put("credits_crew", JSONArray()
                .put(JSONObject().put("name", "Riley Director").put("job", "Director"))
                .put(JSONObject().put("name", "Sam Writer").put("job", "Screenplay")))
            .put("credits_cast", JSONArray()
                .put(JSONObject().put("id", 517).put("name", "Lead Actor").put("character", "The Lead")
                    .put("profile_path", "/leadPhoto1.jpg"))
                .put(JSONObject().put("name", "Álex Samé").put("character", "The Friend").put("profile_path", JSONObject.NULL))
                .put(JSONObject().put("name", "New Face").put("character", JSONObject.NULL))))
        val person = arrayOf("P31" to listOf<Any>(link("Q5")), "P106" to listOf<Any>(link("Q33999")))
        val response = mapOf(
            "Q101" to entity("Q101", "Original film", "P345" to listOf(film.imdbId), "P31" to listOf(link("Q11424")),
                "P161" to listOf(link("Q202"), link("Q204")), "P57" to listOf(link("Q203"))),
            "Q202" to entity("Q202", "Alex Same", *person),
            "Q203" to entity("Q203", "Riley Director", "P31" to listOf(link("Q5")), "P106" to listOf(link("Q2526255"))),
            "Q204" to entity("Q204", "Extra Person", *person),
        )
        val asked = mutableListOf<String>()
        val api = CameoCreditsApi(CatalogApi { url -> asked += url; billing }) { url ->
            when {
                "action=wbgetentities" in url -> JSONObject().put("entities", JSONObject(response))
                "P345%3Dtt1234567" in url -> search("Q101")
                else -> error("Unexpected public fixture request")
            }
        }
        val people = api.credits(film)
        assertEquals(listOf("https://cinemeta-live.strem.io/meta/movie/tt1234567.json"), asked)
        assertEquals("The billing in its order, each with its public entry where there is one, then the rest",
            listOf(Triple("Q203", "Riley Director", "director"), Triple("", "Lead Actor", "cast"), Triple("Q202", "Álex Samé", "cast"),
                Triple("", "New Face", "cast"), Triple("Q204", "Extra Person", "cast")),
            people.map { Triple(it.id, it.name, it.role) })
        val portrait = requireNotNull(people[1].portrait)
        assertEquals(CameoPortraitProvider.TMDB, portrait.provider)
        assertEquals("https://image.tmdb.org/t/p/w185/leadPhoto1.jpg", portrait.thumbnailUrl)
        assertEquals("https://www.themoviedb.org/person/517", portrait.sourceUrl)
        assertEquals("TMDB Terms of Use", portrait.licenseLabel)
        assertTrue(CameoTmdbPortraits.isThumbnailUrl(portrait.thumbnailUrl))
        assertFalse(CameoTmdbPortraits.isThumbnailUrl(portrait.thumbnailUrl + "?width=100"))
        assertEquals(listOf("", "The Lead", "The Friend", "", ""), people.map { it.character })
    }

    @Test fun billedCreditsUseCommonsWhenTheProviderImageIsMissingOrInvalid() {
        val film = MediaItemData("tt1234567", "movie", "Original film")
        val commons = fixtureCastPortrait()
        val cache = CameoPeopleCache(null).apply {
            putPeople("credits:movie:${film.imdbId}", listOf(
                CameoPersonCredit("Q25", "Known Actor", "cast", portrait = commons),
                CameoPersonCredit("Q26", "Same Name", "cast", portrait = commons),
                CameoPersonCredit("Q27", "Same Name", "cast", portrait = commons),
            ))
        }
        val billing = JSONObject().put("meta", JSONObject().put("id", film.imdbId).put("type", film.type)
            .put("credits_cast", JSONArray()
                .put(JSONObject().put("name", "Known Actor").put("profile_path", "/../badPhoto.jpg"))
                .put(JSONObject().put("name", "Same Name"))
                .put(JSONObject().put("name", "New Face").put("profile_path", "/newPhoto1.jpg"))))
        val people = CameoCreditsApi(CatalogApi { billing }, cache) {
            error("Unexpected public fixture request")
        }.credits(film)

        assertEquals(listOf("Known Actor", "Same Name", "New Face"), people.map { it.name })
        assertEquals(commons, people[0].portrait)
        assertEquals("Q25", people[0].id)
        assertNull(people[1].portrait)
        assertEquals("", people[1].id)
        val tmdb = requireNotNull(people[2].portrait)
        assertEquals(CameoPortraitProvider.TMDB, tmdb.provider)
        assertEquals(tmdb.thumbnailUrl, tmdb.sourceUrl)
    }

    @Test fun aCastListWithOnlyNamesStillOpensTheRightPersonsFilms() {
        // Three people share a name: a politician, a well known actor, and the actor credited in the title at hand
        // (whose public entry spells the name with accents).
        val response = mapOf(
            "Q101" to entity("Q101", "Original film", "P345" to listOf("tt1234567"), "P31" to listOf(link("Q11424")),
                "P161" to listOf(link("Q202"))),
            "Q102" to entity("Q102", "Other film", "P345" to listOf("tt1234568"), "P31" to listOf(link("Q11424")),
                "P161" to listOf(link("Q202"))),
            "Q200" to entity("Q200", "Alex Same", "P31" to listOf(link("Q5")), "P106" to listOf(link("Q82955"))),
            "Q201" to entity("Q201", "Alex Same", "P31" to listOf(link("Q5")), "P106" to listOf(link("Q33999"))),
            "Q202" to entity("Q202", "Álex Samé", "P31" to listOf(link("Q5")), "P106" to listOf(link("Q10800557"))),
        )
        val api = CameoCreditsApi(CatalogApi { error("Unexpected fallback") }) { url ->
            when {
                "action=wbgetentities" in url -> JSONObject().put("entities", JSONObject(response))
                "action=wbsearchentities" in url -> JSONObject().put("search", JSONArray()
                    .put(JSONObject().put("id", "Q200").put("label", "Alex Same"))
                    .put(JSONObject().put("id", "Q201").put("label", "Alex Same"))
                    .put(JSONObject().put("id", "Q202").put("label", "Álex Samé")))
                "P345%3Dtt1234567" in url -> search("Q101")
                "P161%3DQ202" in url -> search("Q101", "Q102")
                else -> error("Unexpected public fixture request")
            }
        }
        val named = CameoPersonCredit("", "Alex Same", "cast", character = "The lead")
        // With the title: the one credited in it. Without: the best known actor of that name. Never the politician.
        val inTitle = requireNotNull(api.resolve(named, "tt1234567"))
        assertEquals("Q202", inTitle.id)
        assertEquals("The lead", inTitle.character)
        assertEquals("Q201", api.resolve(named)?.id)
        assertEquals(listOf("tt1234567", "tt1234568"), api.filmography(inTitle).map { it.imdbId }.sorted())
        assertNull(api.resolve(CameoPersonCredit("", "Nobody Known", "cast")))
        // A credit that came with its public entry is left as it is.
        val known = CameoPersonCredit("Q201", "Alex Same", "cast")
        assertTrue(api.resolve(known, "tt1234567") === known)
    }

    private fun source(key: String, title: String, identity: PlaybackIdentity?) =
        CameoLibraryAvailability(CameoLibraryEntry(key, title, "local", "content://fixture/$key", identity = identity), "Imported file")

    private fun search(vararg ids: String) = JSONObject().put("query",
        JSONObject().put("search", JSONArray(ids.map { JSONObject().put("title", it) })))

    private fun link(id: String) = JSONObject().put("id", id)

    private fun entity(id: String, label: String, vararg properties: Pair<String, List<Any>>): JSONObject =
        JSONObject().put("id", id).put("labels", JSONObject().put("en", JSONObject().put("value", label)))
            .put("claims", JSONObject().apply {
                properties.forEach { (key, values) ->
                    put(key, JSONArray(values.map { value -> JSONObject().put("mainsnak",
                        JSONObject().put("datavalue", JSONObject().put("value", value))) }))
                }
            })
}
