package dev.pov.tv.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder
import java.text.Normalizer
import java.util.Locale

/** Anime discovery identity is kept separate from playback/Trakt's IMDb identity. */
data class AnimeTitle(
    val kitsuId: String,
    val title: String,
    val type: String,
    val year: String = "",
    val poster: String = "",
    val background: String = "",
    val description: String = "",
    val subtype: String = "",
    val genres: List<String> = emptyList(),
    internal val traktId: String = "",
    internal val tvdbId: String = "",
    val startDate: String = "",
    val relationRole: String = "",
    val aliases: List<String> = emptyList(),
) {
    /** The exact spelling is supplied by Kitsu. Normalization is only for comparing search text. */
    fun matchedAlias(query: String): String? {
        val term = normalizeAnimeTitle(query)
        if (term.length < 2 || normalizeAnimeTitle(title) == term) return null
        return aliases.firstOrNull { normalizeAnimeTitle(it) == term }
            ?: aliases.firstOrNull { normalizeAnimeTitle(it).startsWith(term) && !normalizeAnimeTitle(title).startsWith(term) }
    }

    internal fun relevance(query: String): Int {
        val term = normalizeAnimeTitle(query)
        if (term.length < 2) return 0
        val searchable = (listOf(title) + aliases).map(::normalizeAnimeTitle)
        return when {
            term in searchable -> 2
            searchable.any { it.startsWith(term) } -> 1
            else -> 0
        }
    }

    /** Discovery format is separate from the movie/series identity required for playback. */
    val category: String get() = when (subtype.lowercase(Locale.ROOT)) {
        "movie" -> "movie"
        "ova", "special" -> "special"
        "tv", "ona" -> if (relationRole == "summary") "special" else "series"
        else -> if (type == "movie") "movie" else "series"
    }
    val mappingNotice: String get() = if (type == "series")
        "Only this anime season or part's verified episodes are shown, using their original show episode numbers."
    else "Playback availability depends on your source provider and TorBox."
}

private val titlePunctuation = Regex("[^\\p{L}\\p{M}\\p{N}]+")
private fun normalizeAnimeTitle(value: String): String = Normalizer.normalize(value, Normalizer.Form.NFKC)
    .lowercase(Locale.ROOT).replace(titlePunctuation, " ").trim()

data class AnimePage(
    val items: List<AnimeTitle>,
    val hasMore: Boolean,
    val nextOffset: Int,
    val previousOffset: Int? = null,
)

internal data class AnimeAirDate(val number: Int, val title: String, val airDate: String)
internal data class AnimeAirDates(val episodes: List<AnimeAirDate>, val limited: Boolean)

/** Only catalog-declared relationships are included. Main-story special parts remain in seasons. */
data class AnimeRelated(
    val seasons: List<AnimeTitle>,
    val movies: List<AnimeTitle>,
    val specials: List<AnimeTitle>,
    val otherSeries: List<AnimeTitle> = emptyList(),
    val truncated: Boolean = false,
    val notice: String = "Catalog-linked seasons and story parts, movies, and extras are listed separately."
)

/**
 * Credential-free, paged Kitsu discovery. Call on a worker. Browse/search never use account tokens.
 * Explicit Kitsu -> Trakt/TVDB relationships are preferred for matching. The community Anime Kitsu
 * metadata endpoint can supply a same-Kitsu IMDb mapping when those relationships are absent.
 * No title-similarity matching, guessed IMDb IDs, or guessed season/absolute episode numbers.
 */
class AnimeCatalogApi internal constructor(
    private val publicJson: (String) -> JSONObject,
    private val lookupId: (String, String, String) -> MediaItemData?,
    private val monotonicMillis: () -> Long = { System.nanoTime() / 1_000_000 },
    private val canonicalDetails: (MediaItemData) -> MediaItemData = CatalogApi()::detailsForAnime
) {
    constructor(trakt: TraktApi) : this(
        { url -> Net.json(url, headers = mapOf("Accept" to "application/vnd.api+json")) },
        trakt::lookupCatalogId
    )
    constructor(context: Context, trakt: TraktApi) : this(PublicCatalogCache(context)::json,
        trakt::lookupCatalogId, canonicalDetails = CatalogApi(context)::detailsForAnime)

    private data class Cached(val at: Long, val page: AnimePage)
    private val pages = object : LinkedHashMap<String, Cached>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Cached>?): Boolean = size > 12
    }
    private val resolved = object : LinkedHashMap<String, MediaItemData>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, MediaItemData>?): Boolean = size > 128
    }
    private var unavailableUntil = 0L
    private data class Relation(val role: String, val title: AnimeTitle)
    private data class RelatedPage(val entries: List<Relation>, val hasMore: Boolean)
    /** The title each title's story leads back to, one step at a time; a title that starts its own show has none. */
    private val showParents = object : LinkedHashMap<String, AnimeTitle?>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, AnimeTitle?>?): Boolean = size > 3000
    }
    private val relationshipPages = object : LinkedHashMap<String, Pair<Long, RelatedPage>>(24, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Long, RelatedPage>>?): Boolean = size > 24
    }

    fun popular(type: String = "series", skip: Int = 0): AnimePage = browse(type, skip, "")

    internal fun titleById(kitsuId: String): AnimeTitle {
        require(NUMERIC_ID.matches(kitsuId))
        val payload = fetch("$BASE/anime/$kitsuId?include=mappings,categories")
        val record = payload.optJSONObject("data") ?: throw ApiException(0, "The selected anime is unavailable.")
        val data = JSONObject().put("data", JSONArray().put(record)).put("included", payload.optJSONArray("included"))
        return parsePage(data).items.singleOrNull()?.takeIf { it.kitsuId == kitsuId }
            ?: throw ApiException(0, "The catalog did not return the selected anime.")
    }

    /** Kitsu's own airing order only. The numbers here never become IMDb playback episodes. */
    internal fun airDates(kitsuId: String): AnimeAirDates {
        require(NUMERIC_ID.matches(kitsuId))
        val path = "anime/$kitsuId/episodes"
        fun response(offset: Int) = fetch("$BASE/$path?page%5Blimit%5D=$PAGE_SIZE&page%5Boffset%5D=$offset")
        val first = response(0)
        var previous = pageOffset(first, "last", path)?.takeIf { it > 0 }
        val pages = mutableListOf(first)
        repeat(4) {
            val offset = previous ?: return@repeat
            val next = response(offset)
            pages += next
            previous = pageOffset(next, "prev", path)?.takeIf { it in 1 until offset }
        }
        val episodes = pages.flatMap { page ->
            val data = page.optJSONArray("data") ?: throw ApiException(0, "This anime release schedule is unavailable.")
            (0 until minOf(PAGE_SIZE, data.length())).mapNotNull { index ->
                val row = data.optJSONObject(index) ?: return@mapNotNull null
                if (row.string("type") != "episodes") return@mapNotNull null
                val attributes = row.optJSONObject("attributes") ?: return@mapNotNull null
                val number = attributes.optInt("number").takeIf { it > 0 } ?: return@mapNotNull null
                val date = attributes.string("airdate").takeIf { it.matches(Regex("[12][0-9]{3}-[0-9]{2}-[0-9]{2}")) }
                    ?: return@mapNotNull null
                AnimeAirDate(number, attributes.string("canonicalTitle").take(300), date)
            }
        }.groupBy { it.number }.values.mapNotNull { it.distinct().singleOrNull() }
        return AnimeAirDates(episodes, previous != null || pages.size == 1 && pageOffset(first, "next", path) != null)
    }

    fun search(query: String, type: String = "series", skip: Int = 0): AnimePage {
        validateType(type)
        require(skip in 0..MAX_OFFSET) { "The anime catalog offset is invalid." }
        val term = query.trim().take(200)
        if (term.isBlank()) return AnimePage(emptyList(), false, skip)
        return browse(type, skip, term)
    }

    private fun browse(type: String, skip: Int, query: String): AnimePage {
        validateType(type)
        require(skip in 0..MAX_OFFSET) { "The anime catalog offset is invalid." }
        val queryParts = linkedMapOf(
            "page[limit]" to PAGE_SIZE.toString(), "page[offset]" to skip.toString(),
            "include" to "mappings,categories"
        )
        if (query.isBlank()) queryParts["sort"] = "popularityRank" else queryParts["filter[text]"] = query
        when (type) {
            "movie" -> queryParts["filter[subtype]"] = "movie"
            "series" -> queryParts["filter[subtype]"] = "TV,ONA"
            "special" -> queryParts["filter[subtype]"] = "OVA,special"
        }
        val address = "$BASE/anime?" + queryParts.entries.joinToString("&") { (key, value) ->
            "${Net.encode(key)}=${Net.encode(value)}"
        }
        synchronized(pages) {
            pages[address]?.let { if (monotonicMillis() - it.at < CACHE_MILLIS) return it.page }
        }
        val page = parsePage(fetch(address), skip, type, query)
        synchronized(pages) { pages[address] = Cached(monotonicMillis(), page) }
        return page
    }

    /**
     * The show each of [titles] belongs to, by Kitsu id: the first season of its story. A later season or story part
     * leads back through the prequels the catalog declares; a special or OVA to the show it is a side story, summary
     * or extra of. A title that starts its own show stands for itself, and so does every title whose links cannot
     * be read: this never fails. The links of a whole page are read together, a few requests a page.
     */
    fun shows(titles: List<AnimeTitle>): Map<String, AnimeTitle> {
        runCatching {
            var frontier = titles.distinctBy { it.kitsuId }
            for (level in 0 until SHOW_DEPTH) {
                val unknown = synchronized(showParents) { frontier.filter { it.kitsuId !in showParents } }
                unknown.chunked(PAGE_SIZE).forEach { chunk ->
                    val roles = if (chunk.all { it.category == "series" }) SERIES_SHOW_ROLES else SHOW_ROLES
                    val links = lineage(chunk.map { it.kitsuId }, roles)
                    synchronized(showParents) { chunk.forEach { showParents[it.kitsuId] = showParent(it, links[it.kitsuId].orEmpty()) } }
                }
                frontier = synchronized(showParents) { frontier.mapNotNull { showParents[it.kitsuId] } }.distinctBy { it.kitsuId }
                if (frontier.isEmpty()) break
            }
        }
        return titles.associate { title ->
            var show = title
            var lastShow = title.takeIf { it.category != "movie" }
            val seen = mutableSetOf(title.kitsuId)
            while (true) {
                val parent = synchronized(showParents) { showParents[show.kitsuId] } ?: break
                if (!seen.add(parent.kitsuId)) break
                show = parent
                if (show.category != "movie") lastShow = show
            }
            // A film can join two seasons, but it is never the show itself.
            title.kitsuId to (if (show.category == "movie") lastShow ?: title else show)
        }
    }

    /** The one title [title]'s story leads back to among its [links], or null when it starts its own show. */
    private fun showParent(title: AnimeTitle, links: List<Relation>): AnimeTitle? {
        fun earlier(other: AnimeTitle) = other.startDate.isBlank() || title.startDate.isBlank() || other.startDate <= title.startDate
        val first = compareBy<AnimeTitle>({ it.startDate.ifBlank { "9999" } }, { it.kitsuId.toLongOrNull() ?: Long.MAX_VALUE })
        fun pick(role: String, category: String, before: Boolean = false): AnimeTitle? = links.asSequence()
            .filter { it.role == role && it.title.kitsuId != title.kitsuId && it.title.category == category && (!before || earlier(it.title)) }
            .map { it.title }.minWithOrNull(first)
        return when (title.category) {
            // A season follows the season before it; an online part may hang from its show. A film between two
            // seasons is followed through to the season before it.
            "series" -> pick("prequel", "series", before = true) ?: pick("full_story", "series")
                ?: (if (title.subtype.equals("ONA", true)) pick("parent_story", "series") else null)
                ?: pick("prequel", "movie", before = true)
            "movie" -> pick("prequel", "series", before = true) ?: pick("prequel", "movie", before = true)
            "special" -> SPECIAL_SHOW_ROLES.firstNotNullOfOrNull { role -> pick(role, "series", before = role == "prequel") }
                ?: pick("parent_story", "special") ?: pick("full_story", "special")
            else -> null
        }
    }

    /** The links of every title in [ids] that have one of [roles], read together, a page of twenty at a time. */
    private fun lineage(ids: List<String>, roles: String): Map<String, List<Relation>> {
        val links = LinkedHashMap<String, MutableList<Relation>>()
        if (ids.isEmpty() || ids.any { !NUMERIC_ID.matches(it) }) return links
        val path = "media-relationships"
        var offset = 0
        for (pageIndex in 0 until LINEAGE_PAGE_LIMIT) {
            val address = "$BASE/$path?filter%5Bsource_id%5D=${ids.joinToString("%2C")}&filter%5Bsource_type%5D=Anime" +
                "&filter%5Brole%5D=${Net.encode(roles)}&include=destination%2Csource&fields%5Banime%5D=$LINEAGE_FIELDS" +
                "&fields%5BmediaRelationships%5D=role%2Csource%2Cdestination&page%5Blimit%5D=$PAGE_SIZE" +
                if (offset == 0) "" else "&page%5Boffset%5D=$offset"
            val payload = fetch(address)
            val data = payload.optJSONArray("data") ?: break
            val included = payload.optJSONArray("included") ?: JSONArray()
            val records = HashMap<String, JSONObject>()
            for (index in 0 until included.length()) {
                val resource = included.optJSONObject(index) ?: continue
                if (resource.string("type") == "anime") records.putIfAbsent(resource.string("id"), resource)
            }
            for (index in 0 until minOf(data.length(), PAGE_SIZE)) {
                val relationship = data.optJSONObject(index) ?: continue
                if (relationship.string("type") != "mediaRelationships") continue
                val role = relationship.optJSONObject("attributes")?.string("role").orEmpty()
                val parts = relationship.optJSONObject("relationships") ?: continue
                val source = parts.optJSONObject("source")?.optJSONObject("data") ?: continue
                val destination = parts.optJSONObject("destination")?.optJSONObject("data") ?: continue
                if (source.string("type") != "anime" || destination.string("type") != "anime") continue
                val from = source.string("id").takeIf { it in ids } ?: continue
                val record = records[destination.string("id")] ?: continue
                val title = parseTitle(record, emptyMap()) ?: continue
                links.getOrPut(from) { mutableListOf() } += Relation(role, title)
            }
            val next = pageOffset(payload, "next", path)?.takeIf { data.length() > 0 && it in offset + 1..offset + PAGE_SIZE }
            if (next == null) break
            offset = next
        }
        return links
    }

    /**
     * Returns a verified IMDb-backed title stub. Pass it through CatalogApi.details for the
     * canonical movie/show and its episode selector before building any PlaybackIdentity.
     * In particular, this method never assigns a Kitsu season's episodes to IMDb season 1.
     */
    fun resolve(title: AnimeTitle): MediaItemData {
        require(NUMERIC_ID.matches(title.kitsuId)) { "This anime has no supported catalog identifier." }
        require(title.type == "movie" || title.type == "series") { "This anime format is not supported for playback." }
        val key = "${title.type}:${title.kitsuId}"
        synchronized(resolved) { resolved[key]?.let { return it } }
        for ((site, id) in listOf("trakt" to title.traktId, "tvdb" to title.tvdbId)) {
            if (!NUMERIC_ID.matches(id)) continue
            val mapped = try { lookupId(site, id, title.type) } catch (error: ApiException) {
                // Discovery still works without a configured/available Trakt app. The separate,
                // public metadata service is allowed to supply only explicit same-Kitsu IDs.
                if (error.code == 429) throw error
                null
            }
            if (mapped != null && mapped.type == title.type && IMDB_ID.matches(mapped.imdbId)) {
                val result = mapped.copy(
                    poster = title.poster, background = title.background,
                    genres = (listOf("Anime") + title.genres + mapped.genres).distinct()
                )
                synchronized(resolved) { resolved[key] = result }
                return result
            }
        }
        val response = fetch("$MAPPING_BASE/meta/${title.type}/kitsu:${title.kitsuId}.json")
        val result = parseImdbMapping(response, title)
        synchronized(resolved) { resolved[key] = result }
        return result
    }

    /** Selected-entry episode picker. Do not replace its scoped episodes with the full parent show. */
    fun details(title: AnimeTitle): AnimeEpisodeCatalog {
        require(NUMERIC_ID.matches(title.kitsuId)) { "This anime has no supported catalog identifier." }
        require(title.type == "movie" || title.type == "series") { "This anime format is not supported for playback." }
        val payload = fetch("$MAPPING_BASE/meta/${title.type}/kitsu:${title.kitsuId}.json")
        val stub = parseImdbMapping(payload, title)
        val canonical = canonicalDetails(stub)
        check(canonical.imdbId == stub.imdbId && canonical.type == stub.type) {
            "The anime details returned a different movie or show. No episode has been selected."
        }
        return AnimeEpisodeCatalogParser.parse(payload, title, canonical)
    }

    /** Bounded walk of explicit sequel/prequel links; films and extras never become TV seasons. */
    fun related(title: AnimeTitle): AnimeRelated {
        require(NUMERIC_ID.matches(title.kitsuId)) { "This anime has no supported catalog identifier." }
        val queue = ArrayDeque<AnimeTitle>().apply { add(title) }
        val visited = mutableSetOf<String>()
        val timeline = linkedMapOf<String, AnimeTitle>()
        val movies = linkedMapOf<String, AnimeTitle>()
        val specials = linkedMapOf<String, AnimeTitle>()
        val otherSeries = linkedMapOf<String, AnimeTitle>()
        val precedence = mutableSetOf<Pair<String, String>>()
        /** Titles the opened one names as its own story: such an extra is a part of it. */
        val origins = mutableSetOf<String>()
        when (title.category) {
            "movie" -> movies[title.kitsuId] = title
            "special" -> specials[title.kitsuId] = title
            else -> timeline[title.kitsuId] = title
        }
        var truncated = false
        while (queue.isNotEmpty() && visited.size < 12) {
            val current = queue.removeFirst()
            if (!visited.add(current.kitsuId)) continue
            val relationships = relationshipPage(current.kitsuId)
            truncated = truncated || relationships.hasMore
            val outsideMainStory = (current.kitsuId !in timeline || current.category == "movie") && (current.relationRole in EXTRA_ROLES ||
                relationships.entries.any { it.role in STORY_ORIGIN_ROLES })
            relationships.entries.forEach { entry ->
                val destination = entry.title.copy(relationRole = entry.role)
                if (destination.kitsuId == current.kitsuId) return@forEach
                val storyOrigin = current.kitsuId == title.kitsuId && title.category != "series" &&
                    destination.category != "movie" &&
                    (entry.role == "full_story" || (entry.role == "parent_story" && destination.category == "series"))
                val storyLink = entry.role in STORY_ROLES && !outsideMainStory
                if (destination.category == "movie") movies.putIfAbsent(destination.kitsuId, destination)
                when {
                    storyOrigin || storyLink -> {
                        if (storyOrigin) origins += destination.kitsuId
                        // Leave film bridges in the graph until ordering completes, even though
                        // the user-facing season list contains only episodic story entries.
                        if (storyLink && current.category == "movie") timeline.putIfAbsent(current.kitsuId, current)
                        timeline.putIfAbsent(destination.kitsuId, destination)
                        when (entry.role) {
                            "prequel" -> precedence += destination.kitsuId to current.kitsuId
                            "sequel" -> precedence += current.kitsuId to destination.kitsuId
                        }
                        if (destination.kitsuId !in visited && queue.none { it.kitsuId == destination.kitsuId }) queue.add(destination)
                    }
                    destination.category == "special" -> specials.putIfAbsent(destination.kitsuId, destination)
                    destination.category == "series" -> otherSeries.putIfAbsent(destination.kitsuId, destination)
                }
            }
        }
        truncated = truncated || queue.isNotEmpty()
        val order = compareBy<AnimeTitle>({ it.startDate.ifBlank { it.year.ifBlank { "9999" } } },
            { it.kitsuId.toLongOrNull() ?: Long.MAX_VALUE })
        val seasons = mutableListOf<AnimeTitle>()
        // A recap or an OVA that leads into a season which also follows a season directly (My Hero Academia's "Hero
        // Notebook", set before Season 2, which follows Season 1) is a side step, not a season: it keeps its place in
        // the order and is listed with the extras. A special the story runs on through ("The Final Chapters") stays.
        val passing = timeline.values.filter { it.category == "special" && it.kitsuId != title.kitsuId && it.kitsuId !in origins }
            .map { it.kitsuId }.filter { special ->
                precedence.filter { it.first == special }.any { (_, next) ->
                    precedence.any { (earlier, later) -> later == next && earlier != special && timeline[earlier]?.category == "series" }
                }
            }.toSet()
        val remaining = timeline.values.sortedWith(order).associateByTo(linkedMapOf()) { it.kitsuId }
        var releaseFallback = false
        while (remaining.isNotEmpty()) {
            val ready = remaining.keys.firstOrNull { id -> precedence.none { (before, after) -> after == id && before in remaining } }
            val next = ready ?: remaining.keys.first().also { releaseFallback = true }
            val part = checkNotNull(remaining.remove(next))
            if (next !in movies && next !in passing) seasons += part
        }
        val mainIds = (timeline.keys - passing) + movies.keys
        val extras = (specials.values.filter { it.kitsuId !in mainIds } + timeline.values.filter { it.kitsuId in passing })
            .distinctBy { it.kitsuId }
        return AnimeRelated(seasons, movies.values.sortedWith(order), extras.sortedWith(order),
            otherSeries.values.filter { it.kitsuId !in mainIds && it.kitsuId !in specials }.sortedWith(order), truncated,
            when {
                truncated -> "Catalog-linked titles are shown. This large relationship chain has been limited; additional related titles may be available in search."
                releaseFallback -> "Some catalog story links conflict. Release dates order parts where an exact story sequence is unavailable."
                else -> "Catalog-linked seasons and story parts, movies, and extras are listed separately."
            })
    }

    private fun relationshipPage(id: String): RelatedPage {
        synchronized(relationshipPages) {
            relationshipPages[id]?.let { if (monotonicMillis() - it.first < CACHE_MILLIS) return it.second }
        }
        val path = "anime/$id/media-relationships"
        val entries = mutableListOf<Relation>()
        var offset = 0
        var hasMore = false
        for (pageIndex in 0 until RELATION_PAGE_LIMIT) {
            val address = "$BASE/$path?include=destination&page%5Blimit%5D=$PAGE_SIZE" +
                if (offset == 0) "" else "&page%5Boffset%5D=$offset"
            val payload = fetch(address)
            val data = payload.optJSONArray("data") ?: throw ApiException(0, "Related anime titles are currently unavailable.")
            entries += parseRelationships(payload, data)
            val next = pageOffset(payload, "next", path)?.takeIf { data.length() > 0 && it in offset + 1..offset + PAGE_SIZE }
            hasMore = next != null
            if (next == null) break
            offset = next
        }
        val page = RelatedPage(entries.distinctBy { it.role to it.title.kitsuId }, hasMore)
        synchronized(relationshipPages) { relationshipPages[id] = monotonicMillis() to page }
        return page
    }

    private fun parseRelationships(payload: JSONObject, data: JSONArray): List<Relation> {
        val included = payload.optJSONArray("included") ?: JSONArray()
        val resources = mutableMapOf<Pair<String, String>, JSONObject>()
        for (index in 0 until included.length()) {
            val resource = included.optJSONObject(index) ?: continue
            val key = resource.string("type") to resource.string("id")
            if (resources.put(key, resource) != null) throw ApiException(0, "Related anime metadata is ambiguous.")
        }
        return (0 until minOf(data.length(), PAGE_SIZE)).mapNotNull { index ->
            val relationship = data.optJSONObject(index) ?: return@mapNotNull null
            if (relationship.string("type") != "mediaRelationships") return@mapNotNull null
            val role = relationship.optJSONObject("attributes")?.string("role").orEmpty()
            if (role !in RELATION_ROLES) return@mapNotNull null
            val destination = relationship.optJSONObject("relationships")?.optJSONObject("destination")?.optJSONObject("data")
                ?: return@mapNotNull null
            if (destination.string("type") != "anime") return@mapNotNull null
            val record = resources["anime" to destination.string("id")] ?: return@mapNotNull null
            parseTitle(record, emptyMap())?.let { Relation(role, it) }
        }
    }

    private fun fetch(address: String): JSONObject {
        val now = monotonicMillis()
        val wait = synchronized(pages) { unavailableUntil - now }
        if (wait > 0) throw ApiException(429, "The anime catalog is busy. Please wait before trying again.",
            retryAfterSeconds = ((wait + 999) / 1000).coerceAtMost(86400).toInt())
        return try { publicJson(address) } catch (error: ApiException) {
            when (error.code) {
                429 -> {
                    val retry = error.retryAfterSeconds.coerceAtLeast(30).coerceAtMost(86400)
                    synchronized(pages) { unavailableUntil = now + retry * 1000L }
                    throw ApiException(429, "The anime catalog is busy. Please wait before trying again.",
                        retryAfterSeconds = retry)
                }
                404 -> throw ApiException(404, "This anime's metadata is currently unavailable. Try searching for the title in Movies or TV shows.")
                401, 403 -> throw ApiException(error.code, "The anime catalog could not be accessed. Please try again later.")
                in 500..599 -> throw ApiException(error.code, "The anime catalog is temporarily unavailable. Please try again later.")
                else -> throw error
            }
        }
    }

    internal fun parsePage(payload: JSONObject, skip: Int = 0, type: String = "all", query: String = ""): AnimePage {
        validateType(type)
        val data = payload.optJSONArray("data") ?: throw ApiException(0, "The anime catalog returned an unreadable response.")
        val included = payload.optJSONArray("included") ?: JSONArray()
        val references = mutableMapOf<Pair<String, String>, JSONObject>()
        for (i in 0 until included.length()) {
            val item = included.optJSONObject(i) ?: continue
            val identity = item.optString("type") to item.optString("id")
            // Duplicate relationship keys are ambiguous and must never cross-link identities.
            if (identity in references) throw ApiException(0, "The anime catalog returned ambiguous metadata.")
            references[identity] = item
        }
        val titles = (0 until minOf(data.length(), PAGE_SIZE)).mapNotNull { index ->
            val record = data.optJSONObject(index) ?: return@mapNotNull null
            parseTitle(record, references)
        }
        val distinct = titles.groupBy { it.kitsuId }.values.mapNotNull { duplicates ->
            val title = duplicates.first()
            if ((type != "all" && type != title.category) || duplicates.any { it.category != title.category }) return@mapNotNull null
            val names = duplicates.flatMap { listOf(it.title) + it.aliases }
            title.copy(aliases = titleAliases(names, title.title))
        }
        val items = if (query.isBlank()) distinct else distinct.sortedByDescending { it.relevance(query) }
        // The server's offset advances even when client-side filtering removes every visible record.
        val consumed = data.length().coerceAtMost(PAGE_SIZE)
        val next = pageOffset(payload, "next", "anime")?.takeIf { consumed > 0 && it in skip + 1..skip + PAGE_SIZE }
        val previous = if (skip > 0) pageOffset(payload, "prev", "anime")?.takeIf { it < skip }
            ?: (skip - PAGE_SIZE).coerceAtLeast(0) else null
        return AnimePage(items, next != null, next ?: (skip + consumed).coerceAtMost(MAX_OFFSET), previous)
    }

    /** Read only a validated offset. All requests still use locally constructed URLs. */
    private fun pageOffset(payload: JSONObject, relation: String, path: String): Int? {
        val link = when (val value = payload.optJSONObject("links")?.opt(relation)) {
            is String -> value
            is JSONObject -> value.string("href")
            else -> return null
        }
        if (link.isBlank()) return null
        return runCatching {
            val endpoint = URI("$BASE/$path")
            val uri = if (link.startsWith("?")) URI("$endpoint$link") else endpoint.resolve(link)
            if (uri.scheme != "https" || uri.host !in KITSU_HOSTS || uri.userInfo != null ||
                uri.port !in setOf(-1, 443) || uri.path != endpoint.path || uri.fragment != null) return null
            uri.rawQuery.orEmpty().split('&').mapNotNull { parameter ->
                if (URLDecoder.decode(parameter.substringBefore('='), "UTF-8") == "page[offset]") {
                    URLDecoder.decode(parameter.substringAfter('=', ""), "UTF-8")
                } else null
            }.singleOrNull()?.toIntOrNull()?.takeIf { it in 0..MAX_OFFSET }
        }.getOrNull()
    }

    private fun parseTitle(record: JSONObject, included: Map<Pair<String, String>, JSONObject>): AnimeTitle? {
        if (record.optString("type") != "anime") return null
        val kitsuId = record.string("id").takeIf(NUMERIC_ID::matches) ?: return null
        val attributes = record.optJSONObject("attributes") ?: return null
        if (attributes.optBoolean("nsfw") || attributes.string("ageRating").equals("R18", true)) return null
        val subtype = attributes.string("subtype")
        val type = when (subtype.lowercase(Locale.ROOT)) {
            "movie" -> "movie"
            "tv", "ona", "ova", "special" -> "series"
            else -> return null // Music videos and an unknown future format have no safe playback identity.
        }
        val titles = attributes.optJSONObject("titles") ?: JSONObject()
        val names = listOf(titles.string("en"), titles.string("en_us"), attributes.string("canonicalTitle"),
            titles.string("en_jp"), titles.string("ja_jp")) +
            titles.keys().asSequence().sorted().take(40).map { key -> titles.string(key) }.toList()
        val name = names.firstOrNull(String::isNotBlank)?.take(300) ?: return null
        // The catalog keeps the places of removed titles under the name "deleted".
        if (name.equals("deleted", ignoreCase = true)) return null
        val abbreviated = attributes.optJSONArray("abbreviatedTitles")
        val aliases = titleAliases(names +
            List(minOf(abbreviated?.length() ?: 0, 30)) { index -> (abbreviated?.opt(index) as? String).orEmpty() }, name)
        val mappings = relationship(record, "mappings", included).mapNotNull { it.optJSONObject("attributes") }
        fun uniqueId(site: String): String = mappings.filter { it.string("externalSite") == site }
            .map { it.string("externalId") }.filter(NUMERIC_ID::matches).distinct().singleOrNull().orEmpty()
        val directTvdb = uniqueId("thetvdb/series").takeIf { type == "series" }.orEmpty()
        // Legacy Kitsu TVDB mappings are "show-id/season-number". Only use the show-id; the
        // displayed episode selector is authoritative and no season numbers are carried over.
        val legacyTvdb = if (type == "series") mappings.filter { it.string("externalSite") == "thetvdb" }
            .map { it.string("externalId") }.filter { it.matches(Regex("[1-9][0-9]{0,14}/[0-9]{1,5}")) }
            .map { it.substringBefore('/') }.distinct().singleOrNull().orEmpty() else ""
        val tvdb = if (directTvdb.isNotBlank() && legacyTvdb.isNotBlank() && directTvdb != legacyTvdb) ""
            else directTvdb.ifBlank { legacyTvdb }
        val genres = relationship(record, "categories", included).mapNotNull { it.optJSONObject("attributes") }
            .map { it.string("title") }.filter(String::isNotBlank).distinct().take(8)
        return AnimeTitle(
            kitsuId, name, type, attributes.string("startDate").take(4).takeIf { it.matches(Regex("[12][0-9]{3}")) }.orEmpty(),
            image(attributes.optJSONObject("posterImage")), image(attributes.optJSONObject("coverImage")),
            attributes.string("description").ifBlank { attributes.string("synopsis") }.take(12_000), subtype,
            listOf("Anime") + genres, uniqueId("trakt"), tvdb,
            startDate = attributes.string("startDate").takeIf { it.matches(Regex("[12][0-9]{3}-[0-9]{2}-[0-9]{2}")) }.orEmpty(),
            aliases = aliases,
        )
    }

    private fun titleAliases(values: List<String>, title: String): List<String> {
        val seen = mutableSetOf("", normalizeAnimeTitle(title))
        return values.asSequence().map { it.trim().take(300) }
            .filter { seen.add(normalizeAnimeTitle(it)) }.take(40).toList()
    }

    internal fun parseImdbMapping(payload: JSONObject, title: AnimeTitle): MediaItemData {
        val meta = payload.optJSONObject("meta") ?: unmapped()
        if (meta.string("id") != "kitsu:${title.kitsuId}" || meta.string("kitsu_id") != title.kitsuId ||
            meta.string("type") != title.type) unmapped()
        if (meta.string("animeType").isNotBlank() && title.subtype.isNotBlank() &&
            !meta.string("animeType").equals(title.subtype, true)) unmapped()
        val ids = mutableSetOf<String>()
        fun collect(value: String) {
            if (value.isBlank()) return
            if (!IMDB_ID.matches(value)) unmapped()
            ids += value
        }
        collect(meta.string("imdb_id"))
        val videos = meta.optJSONArray("videos") ?: JSONArray()
        for (i in 0 until videos.length()) {
            val video = videos.optJSONObject(i) ?: continue
            val videoId = video.string("id")
            if (videoId != "kitsu:${title.kitsuId}" && !videoId.startsWith("kitsu:${title.kitsuId}:")) unmapped()
            collect(video.string("imdb_id"))
        }
        // An anthology or OVA collection may map to multiple IMDb titles; the user must choose.
        val id = ids.singleOrNull() ?: unmapped()
        return MediaItemData(id, title.type, title.title, title.year, title.poster, title.background,
            title.description, title.genres)
    }

    private fun relationship(record: JSONObject, name: String, included: Map<Pair<String, String>, JSONObject>): List<JSONObject> {
        val data = record.optJSONObject("relationships")?.optJSONObject(name)?.optJSONArray("data") ?: return emptyList()
        return (0 until data.length()).mapNotNull { index ->
            val ref = data.optJSONObject(index) ?: return@mapNotNull null
            if (ref.string("type") != name) return@mapNotNull null
            included[ref.string("type") to ref.string("id")]
        }
    }

    private fun image(images: JSONObject?): String = listOf("large", "medium", "original", "small")
        .map { images?.string(it).orEmpty() }.firstOrNull { value ->
            try { val uri = URI(value); uri.scheme.equals("https", true) && !uri.host.isNullOrBlank() && uri.userInfo == null }
            catch (_: Exception) { false }
        }.orEmpty()

    private fun JSONObject.string(key: String): String = (opt(key) as? String)?.trim().orEmpty()
    private fun validateType(type: String) = require(type in setOf("all", "movie", "series", "special")) { "Choose anime series, movies, or specials and OVAs." }
    private fun unmapped(): Nothing = throw ApiException(0,
        "This anime does not have one unambiguous IMDb match. Search for its title in Movies or TV shows and choose the matching title. No episode has been guessed.")

    private companion object {
        const val BASE = "https://kitsu.app/api/edge"
        const val MAPPING_BASE = "https://anime-kitsu.strem.fun"
        const val PAGE_SIZE = 20
        const val MAX_OFFSET = 100_000
        const val RELATION_PAGE_LIMIT = 3
        /** How far a show is followed back, and how many pages of links are read for one page of titles. */
        const val SHOW_DEPTH = 10
        const val LINEAGE_PAGE_LIMIT = 6
        const val SERIES_SHOW_ROLES = "prequel,full_story,parent_story"
        const val SHOW_ROLES = "prequel,full_story,parent_story,alternative_version,other,character"
        val SPECIAL_SHOW_ROLES = listOf("parent_story", "full_story", "prequel", "alternative_version", "other", "character")
        const val LINEAGE_FIELDS = "canonicalTitle%2Ctitles%2CabbreviatedTitles%2Csubtype%2CstartDate%2Cnsfw%2CageRating%2CposterImage%2CcoverImage%2Csynopsis"
        const val CACHE_MILLIS = 10 * 60 * 1000L
        val KITSU_HOSTS = setOf("kitsu.app", "kitsu.io")
        val NUMERIC_ID = Regex("[1-9][0-9]{0,14}")
        val IMDB_ID = Regex("tt[0-9]{5,12}")
        val STORY_ROLES = setOf("prequel", "sequel")
        val STORY_ORIGIN_ROLES = setOf("full_story", "parent_story")
        val EXTRA_ROLES = setOf("summary", "side_story", "character")
        val RELATION_ROLES = STORY_ROLES + STORY_ORIGIN_ROLES + EXTRA_ROLES +
            setOf("alternative_setting", "alternative_version", "spinoff", "adaptation", "other")
    }
}
