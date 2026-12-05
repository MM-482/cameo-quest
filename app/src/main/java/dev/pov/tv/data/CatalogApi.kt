package dev.pov.tv.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.util.Locale

data class CatalogPage(
    val items: List<MediaItemData>,
    val nextOffset: Int?,
    val notice: String?,
)

/** One person of a title's billing: [role] is "director" or "cast". */
internal data class CatalogCredit(
    val role: String,
    val name: String,
    val character: String,
    val portraitPath: String,
    val tmdbPersonId: Int?,
)

/** Public Cinemeta metadata, with no embedded third-party account credentials. Call on a worker. */
class CatalogApi private constructor(private val diskCache: PublicCatalogCache?, private val publicJson: (String) -> JSONObject) {
    internal constructor(publicJson: (String) -> JSONObject) : this(null, publicJson)
    constructor() : this(Net::publicJson)
    constructor(context: Context) : this(PublicCatalogCache(context))
    internal constructor(cache: PublicCatalogCache) : this(cache, cache::json)
    val lastCacheRead: PublicCatalogCacheReply? get() = diskCache?.lastRead
    fun cacheInfo(): PublicCatalogCacheInfo = diskCache?.info() ?: PublicCatalogCacheInfo(0, 0, 200, 24 * 1024 * 1024L)
    fun clearCache() { diskCache?.clear() }
    fun popular(type: String, skip: Int = 0, genre: String = ""): List<MediaItemData> = popularPage(type, skip, genre).items

    fun popularPage(type: String, skip: Int = 0, genre: String = ""): CatalogPage {
        requireType(type)
        require(skip >= 0) { "The catalog offset cannot be negative." }
        val suffix = genre.trim().takeUnless { it.isBlank() || it == "All" || it == "All genres" }?.also {
            require(it in genres(type)) { "Choose a supported catalog genre." }
        }?.let { "&genre=${Net.encode(it)}" }.orEmpty()
        val address = "$BASE/catalog/$type/top/skip=$skip$suffix.json"
        val reply = diskCache?.read(address)
        val metas = catalogEntries(reply?.json ?: publicJson(address))
        val rawCount = metas.length()
        // Skip counts provider rows, including rows rejected or deduplicated in the UI.
        val nextOffset = (skip.toLong() + rawCount).takeIf { rawCount > 0 && it <= Int.MAX_VALUE }?.toInt()
        return CatalogPage(parseCatalog(metas, type), nextOffset, reply?.notice?.takeIf(String::isNotBlank))
    }

    /** Official Cinemeta top-catalog manifest genre options, verified November 2, 2026. */
    fun genres(type: String): List<String> {
        requireType(type)
        return MOVIE_GENRES + if (type == "series") listOf("Reality-TV", "Talk-Show", "Game-Show") else emptyList()
    }

    fun search(query: String, type: String): List<MediaItemData> {
        requireType(type)
        val term = query.trim().take(200)
        if (term.isEmpty()) return emptyList()
        val response = publicJson("$BASE/catalog/$type/top/search=${Net.encode(term)}.json")
        return parseCatalog(catalogEntries(response), type)
    }

    fun trailerIds(item: MediaItemData): List<String> {
        requireType(item.type)
        require(IMDB_ID.matches(item.imdbId))
        val meta = publicJson("$BASE/meta/${item.type}/${item.imdbId}.json").optJSONObject("meta")
            ?: return emptyList()
        if (meta.optString("type", item.type) != item.type ||
            meta.optString("imdb_id").ifBlank { meta.optString("id") } != item.imdbId) return emptyList()
        val trailers = meta.optJSONArray("trailers") ?: return emptyList()
        return (0 until minOf(trailers.length(), 20)).mapNotNull { index ->
            val candidate = trailers.optJSONObject(index) ?: return@mapNotNull null
            if (!candidate.optString("type").equals("Trailer", true)) return@mapNotNull null
            candidate.optString("source").takeIf { it.matches(Regex("[A-Za-z0-9_-]{11}")) }
        }.distinct().take(5)
    }

    /** Fallback names for the chosen title. Cinemeta names alone do not identify people. */
    internal fun creditNames(item: MediaItemData): List<Pair<String, String>> {
        requireType(item.type)
        require(IMDB_ID.matches(item.imdbId))
        val meta = publicJson("$BASE/meta/${item.type}/${item.imdbId}.json").optJSONObject("meta") ?: return emptyList()
        if (meta.optString("type", item.type) != item.type ||
            meta.optString("imdb_id").ifBlank { meta.optString("id") } != item.imdbId) return emptyList()
        return listOf("director", "cast").flatMap { role ->
            val values = meta.optJSONArray(role) ?: return@flatMap emptyList()
            (0 until minOf(values.length(), 40)).mapNotNull { index ->
                (values.opt(index) as? String)?.trim()?.takeIf { it.length in 1..200 && it.none(Char::isISOControl) }?.let { role to it }
            }
        }.distinct()
    }

    /** The title's directors and top-billed actors in provider order, including character names when available. */
    internal fun billedCredits(item: MediaItemData): List<CatalogCredit> {
        requireType(item.type)
        require(IMDB_ID.matches(item.imdbId))
        val meta = publicJson("$LIVE/meta/${item.type}/${item.imdbId}.json").optJSONObject("meta") ?: return emptyList()
        if (meta.optString("type", item.type) != item.type ||
            meta.optString("imdb_id").ifBlank { meta.optString("id") } != item.imdbId) return emptyList()
        fun words(value: Any?) = (value as? String)?.trim()?.takeIf { it.length in 1..200 && it.none(Char::isISOControl) }
        fun rows(name: String, most: Int): List<JSONObject> = meta.optJSONArray(name)?.let { list ->
            (0 until minOf(list.length(), most)).mapNotNull(list::optJSONObject)
        }.orEmpty()
        fun credit(person: JSONObject, role: String): CatalogCredit? {
            val name = words(person.opt("name")) ?: return null
            return CatalogCredit(
                role = role,
                name = name,
                character = words(person.opt("character")).orEmpty(),
                portraitPath = words(person.opt("profile_path")).orEmpty(),
                tmdbPersonId = person.optString("id").toIntOrNull()?.takeIf { it > 0 },
            )
        }
        val directors = rows("credits_crew", 200).filter { it.opt("job") == "Director" }.mapNotNull { person ->
            credit(person, "director")
        }.take(4)
        val cast = rows("credits_cast", 40).mapNotNull { credit(it, "cast") }
        return (directors + cast).distinctBy { it.role to it.name.lowercase(Locale.ROOT) }
    }

    fun details(item: MediaItemData): MediaItemData = details(item, keepEpisodeConflicts = false)

    // Anime verifies explicit cross-catalog episode claims and needs to see conflicting rows.
    internal fun detailsForAnime(item: MediaItemData): MediaItemData = details(item, keepEpisodeConflicts = true)

    private fun details(item: MediaItemData, keepEpisodeConflicts: Boolean): MediaItemData {
        requireType(item.type)
        require(IMDB_ID.matches(item.imdbId)) { "This title has no supported IMDb identifier." }
        val meta = publicJson("$BASE/meta/${item.type}/${item.imdbId}.json")
            .optJSONObject("meta") ?: throw IllegalStateException("Title details are unavailable.")
        check(!meta.has("type") || meta.isNull("type") || meta.optString("type") == item.type) {
            "The catalog returned a different media type. Choose the matching movie or TV show."
        }
        val parsed = parseMeta(meta, item.type, keepEpisodeConflicts) ?: throw IllegalStateException("Title details are unavailable.")
        check(parsed.imdbId == item.imdbId) { "The catalog returned details for a different title. Please try again." }
        return parsed.copy(
            title = parsed.title.ifBlank { item.title },
            year = parsed.year.ifBlank { item.year },
            poster = parsed.poster.ifBlank { item.poster },
            background = parsed.background.ifBlank { item.background },
            description = parsed.description.ifBlank { item.description },
            genres = parsed.genres.ifEmpty { item.genres },
            runtime = parsed.runtime.ifBlank { item.runtime },
            rating = parsed.rating.ifBlank { item.rating }
        )
    }

    private fun catalogEntries(response: JSONObject): JSONArray =
        response.optJSONArray("metas")
            ?: throw IllegalStateException("The catalog is temporarily unavailable.")

    private fun parseCatalog(metas: JSONArray, type: String): List<MediaItemData> =
        (0 until metas.length()).mapNotNull { index ->
            metas.optJSONObject(index)?.let { parseMeta(it, type) }
        }.distinctBy { it.imdbId }

    private fun parseMeta(meta: JSONObject, type: String, keepEpisodeConflicts: Boolean = false): MediaItemData? {
        val id = meta.optString("imdb_id").takeIf(IMDB_ID::matches) ?: meta.optString("id")
        if (!IMDB_ID.matches(id)) return null
        val title = meta.optString("name").trim()
        if (title.isBlank()) return null
        val genres = meta.optJSONArray("genres")
        val videos = meta.optJSONArray("videos")
        val episodes = if (type == "series" && videos != null) {
            (0 until videos.length()).mapNotNull { index ->
                val video = videos.optJSONObject(index) ?: return@mapNotNull null
                val season = video.optInt("season", -1)
                val episode = video.optInt("episode", -1)
                if (season < 0 || episode < 1) return@mapNotNull null
                EpisodeData(
                    season = season,
                    episode = episode,
                    title = video.optString("title").ifBlank { video.optString("name") }.ifBlank { "Episode $episode" },
                    released = video.optString("released"),
                    thumbnail = artwork(video.optString("thumbnail"))
                )
            }.let { parsed ->
                if (keepEpisodeConflicts) parsed else parsed.distinctBy { it.season to it.episode }
            }.sortedWith(compareBy({ it.season }, { it.episode }))
        } else emptyList()
        return MediaItemData(
            imdbId = id,
            type = type,
            title = title,
            year = meta.optString("releaseInfo").ifBlank { meta.optString("year") },
            poster = artwork(meta.optString("poster")),
            background = artwork(meta.optString("background")),
            description = meta.optString("description"),
            genres = if (genres == null) emptyList() else
                (0 until genres.length()).map { genres.optString(it) }.filter { it.isNotBlank() },
            runtime = meta.optString("runtime"),
            rating = meta.optString("imdbRating"),
            episodes = episodes
        )
    }

    private fun requireType(type: String) {
        require(type == "movie" || type == "series") { "Only movies and TV series are supported." }
    }

    private fun artwork(value: String): String = try {
        val uri = URI(value)
        if (uri.scheme.equals("https", true) && !uri.host.isNullOrBlank() && uri.userInfo == null) value else ""
    } catch (_: Exception) { "" }

    private companion object {
        const val BASE = "https://v3-cinemeta.strem.io"
        /** Cinemeta's newer service: the same titles, with their whole billing. */
        const val LIVE = "https://cinemeta-live.strem.io"
        val IMDB_ID = Regex("tt[0-9]{5,12}")
        val MOVIE_GENRES = listOf("Action", "Adventure", "Animation", "Biography", "Comedy", "Crime", "Documentary", "Drama",
            "Family", "Fantasy", "History", "Horror", "Mystery", "Romance", "Sci-Fi", "Sport", "Thriller", "War", "Western")
    }
}
