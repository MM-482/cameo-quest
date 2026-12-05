package dev.pov.tv.data

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class AnimeCatalogApiTest {
    private fun api(
        fetch: (String) -> JSONObject = { error("Unexpected request") },
        lookup: (String, String, String) -> MediaItemData? = { _, _, _ -> null },
        clock: () -> Long = { 0L }
    ) = AnimeCatalogApi(fetch, lookup, clock)

    private fun anime(id: String = "42", subtype: String = "TV", attributes: JSONObject = JSONObject()): JSONObject = JSONObject()
        .put("type", "anime").put("id", id).put("attributes", JSONObject()
            .put("canonicalTitle", "Example Anime").put("subtype", subtype).put("startDate", "2023-04-01")
            .also { target -> attributes.keys().forEach { target.put(it, attributes.get(it)) } })

    private fun page(vararg records: JSONObject): JSONObject = JSONObject().put("data", JSONArray(records.toList()))
    private fun reference(type: String, id: String) = JSONObject().put("type", type).put("id", id)
    private fun relation(id: String, role: String, destination: String) = reference("mediaRelationships", id)
        .put("attributes", JSONObject().put("role", role))
        .put("relationships", JSONObject().put("destination", JSONObject().put("data", reference("anime", destination))))
    private fun relations(relationships: List<JSONObject>, titles: List<JSONObject>) =
        page(*relationships.toTypedArray()).put("included", JSONArray(titles))
    private fun mapping(id: String, site: String, externalId: String) = reference("mappings", id)
        .put("attributes", JSONObject().put("externalSite", site).put("externalId", externalId))

    private fun withMappings(record: JSONObject, vararg records: JSONObject): JSONObject {
        record.put("relationships", JSONObject().put("mappings", JSONObject().put("data", JSONArray(records.map {
            reference("mappings", it.getString("id"))
        }))))
        return page(record).put("included", JSONArray(records.toList()))
    }

    @Test fun `public discovery uses real Kitsu identity and secure artwork with English title preference`() {
        val record = anime(attributes = JSONObject().put("titles", JSONObject().put("en", "English Title"))
            .put("posterImage", JSONObject().put("large", "http://unsafe.test/poster.jpg")
                .put("medium", "https://media.kitsu.app/poster.jpg"))
            .put("coverImage", JSONObject().put("large", "https://user:password@unsafe.test/backdrop.jpg")))
        val result = api().parsePage(page(record)).items.single()
        assertEquals("42", result.kitsuId)
        assertEquals("English Title", result.title)
        assertEquals("series", result.type)
        assertEquals("2023", result.year)
        assertEquals("https://media.kitsu.app/poster.jpg", result.poster)
        assertEquals("", result.background)
        assertEquals(listOf("Anime"), result.genres)
        assertTrue(result.mappingNotice.contains("verified episodes"))
    }

    @Test fun `explicit adult records unknown formats manga and malformed IDs are omitted`() {
        val response = page(
            anime("1", attributes = JSONObject().put("nsfw", true)),
            anime("2", attributes = JSONObject().put("ageRating", "R18")),
            anime("3", "music"), anime("4").put("type", "manga"), anime("../bad"), anime("5", "movie")
        )
        assertEquals(listOf("5"), api().parsePage(response).items.map { it.kitsuId })
        assertEquals("movie", api().parsePage(response).items.single().type)
    }

    @Test fun `English romaji and native matches retain the same provider identity and original spelling`() {
        val names = JSONObject().put("en", "Attack on Titan").put("en_us", "Attack on Titan")
            .put("en_jp", "Shingeki no Kyojin").put("ja_jp", "進撃の巨人")
        val target = anime("7442", attributes = JSONObject().put("canonicalTitle", "Attack on Titan")
            .put("titles", names).put("abbreviatedTitles", JSONArray(listOf("AoT", " Aot "))))
        val prefix = anime("8671", attributes = JSONObject().put("canonicalTitle", "Attack on Titan Season 2")
            .put("titles", JSONObject().put("en_jp", "Shingeki no Kyojin Season 2").put("ja_jp", "進撃の巨人 Season 2")))
        val calls = mutableListOf<String>()
        val catalog = api(fetch = { address -> calls += address; page(prefix, target) })
        for ((query, expectedAlias) in listOf("Attack on Titan" to null, "SHINGEKI NO KYOJIN" to "Shingeki no Kyojin",
            "進撃の巨人" to "進撃の巨人", "AoT" to "AoT")) {
            val found = catalog.search(query).items.first()
            assertEquals("7442", found.kitsuId)
            assertEquals("Attack on Titan", found.title)
            assertEquals(listOf("Shingeki no Kyojin", "進撃の巨人", "AoT"), found.aliases)
            assertEquals(expectedAlias, found.matchedAlias(query))
        }
        assertTrue(calls.any { it.contains("filter%5Btext%5D=%E9%80%B2%E6%92%83%E3%81%AE%E5%B7%A8%E4%BA%BA") })
    }

    @Test fun `alternate titles deduplicate only identical catalog identity and preserve different formats`() {
        val named = JSONObject().put("canonicalTitle", "Example Franchise")
            .put("titles", JSONObject().put("en_jp", "Test Franchise"))
        val alternate = JSONObject().put("canonicalTitle", "Example Franchise")
            .put("titles", JSONObject().put("ja_jp", "テスト"))
        val payload = page(anime("12", "TV", named), anime("12", "TV", alternate),
            anime("13", "movie", named), anime("14", "OVA", named))
        val catalog = api()
        val results = catalog.parsePage(payload, query = "Test Franchise").items
        assertEquals(listOf("12" to "series", "13" to "movie", "14" to "special"), results.map { it.kitsuId to it.category })
        assertEquals(listOf("Test Franchise", "テスト"), results.first().aliases)
        assertEquals("13", catalog.parsePage(payload, type = "movie", query = "Test Franchise").items.single().kitsuId)
        assertEquals("14", catalog.parsePage(payload, type = "special", query = "Test Franchise").items.single().kitsuId)
    }

    @Test fun `pagination advances by raw records even when records are filtered`() {
        val response = page(anime("1", attributes = JSONObject().put("nsfw", true)), anime("2"), anime("3", "movie"))
            .put("links", JSONObject().put("next", "https://kitsu.app/api/edge/anime?page[offset]=23"))
        val result = api().parsePage(response, 20, "series")
        assertEquals(listOf("2"), result.items.map { it.kitsuId })
        assertEquals(23, result.nextOffset)
        assertTrue(result.hasMore)
        assertFalse(api().parsePage(page(), 23).hasMore)
    }

    @Test fun `browse preserves provider order and isolates series films and extras`() {
        val data = page(anime("8"), anime("4", "movie"), anime("2", "ONA"), anime("8"),
            anime("7", "OVA"), anime("3", "special"), anime("20"), anime("20", "movie"))
        val catalog = api()
        assertEquals(listOf("8", "2"), catalog.parsePage(data, type = "series").items.map { it.kitsuId })
        assertEquals(listOf("4"), catalog.parsePage(data, type = "movie").items.map { it.kitsuId })
        assertEquals(listOf("7", "3"), catalog.parsePage(data, type = "special").items.map { it.kitsuId })
        assertEquals(listOf("8", "4", "2", "7", "3"), catalog.parsePage(data).items.map { it.kitsuId })
    }

    @Test fun `browse uses validated server offsets even when no visible titles survive`() {
        val calls = mutableListOf<String>()
        val catalog = api(fetch = { address ->
            calls += address
            if (address.contains("page%5Boffset%5D=25")) page(anime("77")).put("links",
                JSONObject().put("prev", "/api/edge/anime?page%5Boffset%5D=9"))
            else page(anime("42", "movie")).put("links", JSONObject().put("next",
                JSONObject().put("href", "?page%5Boffset%5D=25")))
        })
        val first = catalog.popular(skip = 9)
        assertTrue(first.items.isEmpty())
        assertTrue(first.hasMore)
        assertEquals(25, first.nextOffset)
        assertEquals(9, catalog.popular(skip = first.nextOffset).previousOffset)
        assertEquals(2, calls.size)
        assertTrue(calls.all { it.startsWith("https://kitsu.app/api/edge/anime?") && "sort=popularityRank" in it })
    }

    @Test fun `malformed foreign or looping continuation links cannot advance the catalog`() {
        val catalog = api()
        for (link in listOf("https://foreign.example/api/edge/anime?page[offset]=21",
            "https://kitsu.app/api/edge/manga?page[offset]=21", "?page[offset]=20",
            "?page[offset]=21&page[offset]=22", "?page[offset]=12345")) {
            val data = page(anime()).put("links", JSONObject().put("next", link))
            assertFalse(link, catalog.parsePage(data, skip = 20).hasMore)
        }
    }

    @Test fun `Kitsu seasons only carry explicit show IDs and never assign playback episodes`() {
        val response = withMappings(anime(), mapping("a", "trakt", "1420"),
            mapping("b", "thetvdb", "267440/4"), mapping("c", "thetvdb/season", "991122"))
        val title = api().parsePage(response).items.single()
        assertEquals("1420", title.traktId)
        assertEquals("267440", title.tvdbId)
        assertFalse(title.tvdbId.contains("991122"))
    }

    @Test fun `ambiguous direct mappings and conflicting TVDB show mappings are ignored`() {
        val response = withMappings(anime(), mapping("a", "trakt", "11"), mapping("b", "trakt", "12"),
            mapping("c", "thetvdb/series", "21"), mapping("d", "thetvdb", "22/1"))
        val title = api().parsePage(response).items.single()
        assertEquals("", title.traktId)
        assertEquals("", title.tvdbId)
    }

    @Test fun `mapping resources cannot be borrowed from another anime without a relationship`() {
        val response = withMappings(anime(), mapping("a", "trakt", "11"))
        response.getJSONArray("data").put(anime("43"))
        val titles = api().parsePage(response).items
        assertEquals("11", titles.first().traktId)
        assertEquals("", titles.last().traktId)
        response.getJSONArray("included").put(mapping("a", "trakt", "22"))
        assertThrows(ApiException::class.java) { api().parsePage(response) }
    }

    @Test fun `catalog requests encode search terms and page safely without mass fetching`() {
        val calls = mutableListOf<String>()
        val catalog = api(fetch = { calls += it; page(anime()) })
        catalog.search("Frieren & action/romance?", "series", 20)
        assertEquals(1, calls.size)
        val address = calls.single()
        assertTrue(address.startsWith("https://kitsu.app/api/edge/anime?"))
        assertTrue(address.contains("page%5Blimit%5D=20"))
        assertTrue(address.contains("page%5Boffset%5D=20"))
        assertTrue(address.contains("filter%5Btext%5D=Frieren%20%26%20action%2Fromance%3F"))
        assertTrue(address.contains("filter%5Bsubtype%5D=TV%2CONA"))
        assertFalse(address.contains("sort="))
        assertEquals(0, catalog.search("  ").items.size)
        assertEquals(1, calls.size)
        assertThrows(IllegalArgumentException::class.java) { catalog.popular("manga") }
        assertThrows(IllegalArgumentException::class.java) { catalog.popular(skip = -1) }
    }

    @Test fun `discovery page cache expires without accumulating an offline anime database`() {
        var count = 0
        var now = 0L
        val catalog = api(fetch = { count++; page(anime()) }, clock = { now })
        catalog.popular("movie"); catalog.popular("movie")
        assertEquals(1, count)
        now = 600_001L
        catalog.popular("movie")
        assertEquals(2, count)
    }

    @Test fun `rate limited catalog respects retry delay rather than repeating requests`() {
        var count = 0
        var now = 0L
        val catalog = api(fetch = { count++; throw ApiException(429, "Do not display server body", retryAfterSeconds = 60) }, clock = { now })
        val first = assertThrows(ApiException::class.java) { catalog.popular() }
        assertEquals(60, first.retryAfterSeconds)
        assertFalse(first.message.orEmpty().contains("server body"))
        assertThrows(ApiException::class.java) { catalog.popular() }
        assertEquals(1, count)
        now = 60_001L
        assertThrows(ApiException::class.java) { catalog.popular() }
        assertEquals(2, count)
    }

    @Test fun `same-ID Trakt match returns canonical show stub and bypasses community mapping`() {
        var lookups = 0
        val catalog = api(lookup = { site, id, type ->
            assertEquals("trakt", site); assertEquals("1420", id); assertEquals("series", type)
            lookups++
            MediaItemData("tt2560140", "series", "Canonical Whole Show")
        })
        val title = AnimeTitle("42", "Season Four", "series", traktId = "1420")
        val result = catalog.resolve(title)
        assertEquals("Canonical Whole Show", result.title)
        assertEquals("tt2560140", result.imdbId)
        assertTrue(result.episodes.isEmpty())
        catalog.resolve(title)
        assertEquals(1, lookups)
    }

    private fun mappedMeta(title: AnimeTitle, imdb: String = "tt1234567"): JSONObject = JSONObject().put("meta", JSONObject()
        .put("id", "kitsu:${title.kitsuId}").put("kitsu_id", title.kitsuId).put("type", title.type).put("imdb_id", imdb))

    @Test fun `movie can use explicit same-Kitsu IMDb mapping without a Trakt account`() {
        val title = AnimeTitle("11614", "Your Name.", "movie", "2016")
        val catalog = api(fetch = { address ->
            assertEquals("https://anime-kitsu.strem.fun/meta/movie/kitsu:11614.json", address)
            mappedMeta(title, "tt5311514")
        })
        val result = catalog.resolve(title)
        assertEquals("tt5311514", result.imdbId)
        assertEquals("movie", result.type)
    }

    @Test fun `fallback metadata must match both requested Kitsu identity and media type`() {
        val title = AnimeTitle("42", "Example", "series")
        for ((key, value) in listOf("id" to "kitsu:43", "kitsu_id" to "43", "type" to "movie", "imdb_id" to "nm1234567")) {
            val meta = mappedMeta(title)
            meta.getJSONObject("meta").put(key, value)
            assertThrows(ApiException::class.java) { api().parseImdbMapping(meta, title) }
        }
    }

    @Test fun `series video mappings supply root IMDb only and never guessed season episode numbers`() {
        val title = AnimeTitle("42", "A second cour", "series")
        val response = mappedMeta(title).also { it.getJSONObject("meta").remove("imdb_id") }
        response.getJSONObject("meta").put("videos", JSONArray().put(JSONObject()
            .put("id", "kitsu:42:1").put("imdb_id", "tt1234567").put("imdbSeason", 8).put("imdbEpisode", 14)))
        val result = api().parseImdbMapping(response, title)
        assertEquals("tt1234567", result.imdbId)
        assertTrue(result.episodes.isEmpty())
    }

    @Test fun `mixed IMDb anthology identity and foreign video identities require user selection`() {
        val title = AnimeTitle("42", "Anthology", "series")
        val response = mappedMeta(title)
        val videos = JSONArray().put(JSONObject().put("id", "kitsu:42:1").put("imdb_id", "tt7654321"))
        response.getJSONObject("meta").put("videos", videos)
        val error = assertThrows(ApiException::class.java) { api().parseImdbMapping(response, title) }
        assertTrue(error.message.orEmpty().contains("unambiguous IMDb"))
        videos.getJSONObject(0).put("id", "kitsu:43:1").put("imdb_id", "tt1234567")
        assertThrows(ApiException::class.java) { api().parseImdbMapping(response, title) }
    }

    @Test fun `Trakt rejection can use public mapping but rate limiting remains visible`() {
        val title = AnimeTitle("42", "Example", "series", traktId = "11")
        val fallback = api(fetch = { mappedMeta(title) }, lookup = { _, _, _ -> throw ApiException(401, "No client") })
        assertEquals("tt1234567", fallback.resolve(title).imdbId)
        val busy = api(lookup = { _, _, _ -> throw ApiException(429, "Wait") })
        assertEquals(429, assertThrows(ApiException::class.java) { busy.resolve(title) }.code)
    }

    private fun trakt() = TraktApi(object : TraktCredentials {
        override fun get(key: String, default: String) = default
        override fun putAll(values: Map<String, String>) = Unit
        override fun remove(key: String) = Unit
    })

    @Test fun `paged relationships keep explicit story order and skip duplicate and foreign format links`() {
        val calls = mutableListOf<String>()
        val storyStart = anime("1", attributes = JSONObject().put("startDate", "2025-01-01"))
        val earlyReleaseSequel = anime("2", attributes = JSONObject().put("startDate", "2021-01-01"))
        val film = anime("3", "movie")
        val extra = anime("4", "OVA")
        val otherSeries = anime("5")
        val catalog = api(fetch = { address ->
            calls += address
            when {
                "/anime/1/" in address && "page%5Boffset%5D=2" !in address ->
                    relations(listOf(relation("10", "sequel", "2"), relation("11", "summary", "3")),
                        listOf(earlyReleaseSequel, film)).put("links", JSONObject().put("next",
                        "/api/edge/anime/1/media-relationships?page%5Boffset%5D=2"))
                "/anime/1/" in address -> relations(listOf(relation("10", "sequel", "2"),
                    relation("12", "side_story", "4"), relation("13", "alternative_setting", "5")),
                    listOf(earlyReleaseSequel, extra, otherSeries))
                "/anime/2/" in address -> relations(listOf(relation("20", "prequel", "1")), listOf(storyStart))
                else -> error("Unexpected request: $address")
            }
        })
        val selected = AnimeTitle("1", "First story", "series", startDate = "2025-01-01", subtype = "TV")
        val related = catalog.related(selected)
        assertEquals(listOf("1", "2"), related.seasons.map { it.kitsuId })
        assertEquals(listOf("3"), related.movies.map { it.kitsuId })
        assertEquals(listOf("4"), related.specials.map { it.kitsuId })
        assertEquals(listOf("5"), related.otherSeries.map { it.kitsuId })
        assertFalse(related.truncated)
        assertEquals(3, calls.size)
        assertEquals(related, catalog.related(selected))
        assertEquals(3, calls.size)
    }

    @Test fun `recap film exposes explicitly linked original chapters and keeps recap sequels out of seasons`() {
        val catalog = api(fetch = { address ->
            when {
                "/anime/10/" in address -> relations(listOf(relation("1", "full_story", "11"),
                    relation("2", "sequel", "12")), listOf(anime("11", "special"), anime("12", "OVA")))
                "/anime/11/" in address -> relations(listOf(relation("3", "prequel", "9")), listOf(anime("9")))
                "/anime/9/" in address -> page()
                else -> error("Unexpected request: $address")
            }
        })
        val movie = AnimeTitle("10", "Recap film", "movie", subtype = "movie")
        val related = catalog.related(movie)
        assertEquals(listOf("9", "11"), related.seasons.map { it.kitsuId })
        assertEquals(listOf("10"), related.movies.map { it.kitsuId })
        assertEquals(listOf("12"), related.specials.map { it.kitsuId })
    }

    @Test fun `a recap the seasons' links pass through is listed with the extras, not as a season`() {
        // Exactly as the catalog has it for My Hero Academia (2026-12-05): Season 1 leads to Season 2; the recap leads to
        // Season 2 too, and nothing leads to the recap; Season 2 names both as its prequels.
        fun dated(id: String, subtype: String, start: String) = anime(id, subtype, JSONObject().put("startDate", start))
        val first = dated("1", "TV", "2016-04-03")
        val recap = dated("2", "special", "2017-03-25")
        val second = dated("3", "TV", "2017-04-01")
        val catalog = api(fetch = { address ->
            when (address.substringAfter("/anime/").substringBefore('/')) {
                "1" -> relations(listOf(relation("1", "sequel", "3")), listOf(second))
                "2" -> relations(listOf(relation("4", "sequel", "3")), listOf(second))
                "3" -> relations(listOf(relation("5", "prequel", "1"), relation("6", "prequel", "2")), listOf(first, recap))
                else -> error("Unexpected request: $address")
            }
        })
        for (opened in listOf(AnimeTitle("1", "Hero", "series", subtype = "TV", startDate = "2016-04-03"),
            AnimeTitle("3", "Hero Season 2", "series", subtype = "TV", startDate = "2017-04-01"))) {
            val related = catalog.related(opened)
            assertEquals(listOf("1", "3"), related.seasons.map { it.kitsuId })
            assertEquals("The recap is one of the show's extras", listOf("2"), related.specials.map { it.kitsuId })
        }
    }

    @Test fun `explicit story sequel through a film retains season order and a separate TV alternate`() {
        val firstSeason = anime("41370", attributes = JSONObject().put("startDate", "2025-01-01"))
        val film = anime("42586", "movie", JSONObject().put("startDate", "2023-01-01"))
        val nextSeason = anime("44081", attributes = JSONObject().put("startDate", "2021-01-01"))
        val alternate = anime("45249")
        val calls = mutableListOf<String>()
        val catalog = api(fetch = { address ->
            val id = address.substringAfter("/anime/").substringBefore('/')
            calls += id
            when (id) {
                "41370" -> relations(listOf(relation("1", "sequel", "42586")), listOf(film))
                "42586" -> relations(listOf(relation("2", "prequel", "41370"), relation("3", "sequel", "44081"),
                    relation("4", "alternative_version", "45249")), listOf(firstSeason, nextSeason, alternate))
                "44081" -> relations(listOf(relation("5", "prequel", "42586")), listOf(film))
                else -> error("Unexpected request: $address")
            }
        })
        val selected = AnimeTitle("41370", "First season", "series", subtype = "TV", startDate = "2025-01-01")
        val related = catalog.related(selected)
        assertEquals(listOf("41370", "44081"), related.seasons.map { it.kitsuId })
        assertEquals(listOf("42586"), related.movies.map { it.kitsuId })
        assertEquals(listOf("45249"), related.otherSeries.map { it.kitsuId })
        assertEquals("alternative_version", related.otherSeries.single().relationRole)
        assertEquals(listOf("41370", "42586", "44081"), calls)
    }

    @Test fun `Trakt exact-ID lookup rejects wrong media type mismatched IDs and ambiguous IMDb roots`() {
        val valid = JSONObject("""{"type":"show","show":{"title":"Example","ids":{"tvdb":267440,"imdb":"tt2560140"}}}""")
        assertEquals("tt2560140", trakt().parseCatalogLookup(JSONArray().put(valid), "tvdb", "267440", "series")?.imdbId)
        assertNull(trakt().parseCatalogLookup(JSONArray().put(valid), "tvdb", "267441", "series"))
        assertNull(trakt().parseCatalogLookup(JSONArray().put(valid), "tvdb", "267440", "movie"))
        val another = JSONObject(valid.toString())
        another.getJSONObject("show").getJSONObject("ids").put("imdb", "tt7654321")
        assertNull(trakt().parseCatalogLookup(JSONArray().put(valid).put(another), "tvdb", "267440", "series"))
    }

    /** A small catalog: a show of four seasons with a film between two of them, its extras, and titles of their own. */
    private val showRecords = mapOf(
        "1" to Triple("Show", "TV", "2013-04-07"),
        "2" to Triple("Show Season 2", "TV", "2017-04-01"),
        "3" to Triple("Show Season 3", "TV", "2018-07-23"),
        "7" to Triple("Show: The Film", "movie", "2019-01-11"),
        "8" to Triple("Show Season 4", "TV", "2020-12-07"),
        "4" to Triple("Show OVA", "OVA", "2014-12-09"),
        "5" to Triple("Show Recap", "special", "2017-03-10"),
        "6" to Triple("Other Show", "TV", "2015-10-05"),
        "9" to Triple("Show Prologue", "special", "2012-12-01"),
    )
    private val showLinks = listOf(
        Triple("1", "prequel", "9"), Triple("1", "sequel", "2"), Triple("1", "side_story", "4"),
        Triple("2", "prequel", "1"), Triple("2", "sequel", "3"), Triple("2", "summary", "5"),
        Triple("3", "prequel", "2"), Triple("3", "sequel", "7"),
        Triple("7", "prequel", "3"), Triple("7", "sequel", "8"),
        Triple("8", "prequel", "7"),
        Triple("4", "parent_story", "1"),
        Triple("5", "full_story", "2"),
        Triple("9", "sequel", "1"),
    )

    private fun showTitle(id: String): AnimeTitle {
        val (name, subtype, start) = showRecords.getValue(id)
        return AnimeTitle(id, name, if (subtype == "movie") "movie" else "series", start.take(4), subtype = subtype, startDate = start)
    }

    /** Answers the catalog's link requests from [showLinks], as Kitsu does: only the asked-for roles of the asked-for titles. */
    private fun showCatalog(requests: MutableList<String>): (String) -> JSONObject = { url ->
        requests += url
        // Every request goes through the phone's catalogue cache, which lets only known public addresses through.
        PublicCatalogCache.validateAddress(url)
        check("/media-relationships?" in url) { url }
        val query = java.net.URLDecoder.decode(url.substringAfter('?'), "UTF-8")
        val ids = query.substringAfter("filter[source_id]=").substringBefore('&').split(',')
        val roles = query.substringAfter("filter[role]=").substringBefore('&').split(',')
        val data = JSONArray()
        val included = JSONArray()
        val added = mutableSetOf<String>()
        fun record(id: String) {
            if (!added.add(id)) return
            val (name, subtype, start) = showRecords.getValue(id)
            included.put(anime(id, subtype, JSONObject().put("canonicalTitle", name).put("startDate", start)))
        }
        showLinks.filter { (from, role, _) -> from in ids && role in roles }.forEachIndexed { index, (from, role, to) ->
            data.put(reference("mediaRelationships", "r$index").put("attributes", JSONObject().put("role", role))
                .put("relationships", JSONObject()
                    .put("source", JSONObject().put("data", reference("anime", from)))
                    .put("destination", JSONObject().put("data", reference("anime", to)))))
            record(from)
            record(to)
        }
        JSONObject().put("data", data).put("included", included)
    }

    @Test fun `later seasons story parts and extras lead back to the show they belong to`() {
        val requests = mutableListOf<String>()
        val catalog = api(fetch = showCatalog(requests))
        val shows = catalog.shows(listOf("3", "6", "4", "2", "8", "5", "9", "1").map(::showTitle))
        assertEquals("A later season and the season after a film lead to the first; extras to their show; the others stand alone",
            mapOf("3" to "1", "6" to "6", "4" to "1", "2" to "1", "8" to "1", "5" to "1", "9" to "9", "1" to "1"),
            shows.mapValues { it.value.kitsuId })
        assertEquals("Show", shows.getValue("8").title)
        assertTrue("A page's links are read together (${requests.size} requests)", requests.size <= 3)
        assertTrue(requests.all { "filter%5Bsource_type%5D=Anime" in it && "include=destination%2Csource" in it })
        // Asked again, the catalog is not read again.
        val before = requests.size
        assertEquals("1", catalog.shows(listOf(showTitle("3"))).getValue("3").kitsuId)
        assertEquals(before, requests.size)
    }

    @Test fun `a season list asks only for the links that lead from one season to another`() {
        val requests = mutableListOf<String>()
        api(fetch = showCatalog(requests)).shows(listOf(showTitle("2"), showTitle("3")))
        assertTrue(requests.first().contains("filter%5Brole%5D=prequel%2Cfull_story%2Cparent_story&"))
    }

    @Test fun `without the catalog's links every title stands for itself`() {
        val catalog = api(fetch = { throw ApiException(503, "The catalog is down.") })
        assertEquals(mapOf("2" to "2", "4" to "4"), catalog.shows(listOf(showTitle("2"), showTitle("4"))).mapValues { it.value.kitsuId })
    }

    @Test fun `the catalog's removed titles are left out`() {
        val response = page(anime("1", attributes = JSONObject().put("canonicalTitle", "deleted")), anime("2"))
        assertEquals(listOf("2"), api().parsePage(response).items.map { it.kitsuId })
    }
}
