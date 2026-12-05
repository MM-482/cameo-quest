package dev.pov.tv

import android.content.Context
import dev.pov.tv.data.AnimeTitle
import dev.pov.tv.data.MediaItemData
import dev.pov.tv.data.PlaybackIdentity
import org.json.JSONArray
import org.json.JSONObject

/** Relaunch navigation only: never a resolved stream, provider file, credential, or account snapshot. */
internal data class CameoTvLocation(
    val route: String = "home",
    val query: String = "",
    val genre: String = "",
    val type: String = "movie",
    val offset: Int = 0,
    val season: Int? = null,
    val title: PlaybackIdentity? = null,
    val resume: PlaybackIdentity? = null,
    val focus: TvFocusSnapshot = TvFocusSnapshot(null, 0),
    val shelves: Map<String, Int> = emptyMap(),
    val titles: List<MediaItemData> = emptyList(),
    val nextOffset: Int? = null,
    val searchFilter: String = "all",
    val animeType: String = "all",
    val animeOnly: Boolean = false,
    val animeTitles: List<AnimeTitle> = emptyList(),
)

internal class CameoTvLocationStore(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("cameo_tv_location", Context.MODE_PRIVATE)
    private fun key() = "location:${CameoProfiles.activeId(app)}"
    fun read(): CameoTvLocation? = runCatching { decode(prefs.getString(key(), null) ?: return null) }.getOrNull()
    fun save(location: CameoTvLocation) { prefs.edit().putString(key(), encode(location)).apply() }

    companion object {
        const val MAX_TITLES = 2000
        private const val MAX_ANIME_TITLES = 600
        private val routes = setOf("home", "movie", "series", "anime", "search", "library", "title")
        private fun safe(value: String, limit: Int) = value.take(limit).takeUnless { it.contains("://") || it.contains('\u0000') }.orEmpty()
        private fun canonical(value: PlaybackIdentity?): PlaybackIdentity? = value?.takeIf {
            it.type in setOf("movie", "series") && it.season >= 0 && it.episode >= 0 &&
                (it.catalogNamespace.isBlank() && it.imdbId.matches(Regex("tt[0-9]+")) || it.catalogNamespace == "kitsu" && it.imdbId.matches(Regex("[0-9]+")))
        }?.let { it.copy(title = safe(it.title, 300)) }

        internal fun encode(value: CameoTvLocation): String {
            require(value.route in routes)
            val title = canonical(value.title)
            val resume = canonical(value.resume)
            // A partial snapshot must never skip unloaded remote pages on the next launch.
            val canRestoreCatalog = value.titles.size <= MAX_TITLES && value.animeTitles.size <= MAX_ANIME_TITLES
            val root = JSONObject().put("version", 1).put("route", value.route)
                .put("query", safe(value.query, 200)).put("genre", safe(value.genre, 80))
                .put("type", value.type.takeIf { it in setOf("movie", "series", "special") } ?: "movie")
                .put("offset", value.offset.coerceAtLeast(0)).put("season", value.season?.coerceAtLeast(0))
                .put("title", title?.toJson()).put("resume", resume?.toJson())
                .put("focus", if (canRestoreCatalog) safe(value.focus.key.orEmpty(), 500) else "")
                .put("scroll", if (canRestoreCatalog) value.focus.scrollY.coerceAtLeast(0) else 0)
                .put("searchFilter", value.searchFilter.takeIf { it in setOf("all", "movie", "series", "anime") } ?: "all")
                .put("animeType", value.animeType.takeIf { it in setOf("all", "series", "movie", "special") } ?: "all")
                .put("animeOnly", value.animeOnly)
                .put("nextOffset", value.nextOffset?.coerceAtLeast(0)?.takeIf { canRestoreCatalog })
            root.put("shelves", JSONObject().apply { value.shelves.forEach { (key, position) ->
                if (key.startsWith("cameo-tv:shelf:") && key.length <= 100 && safe(key, 100) == key) put(key, position.coerceAtLeast(0))
            } })
            root.put("titles", JSONArray().apply { value.titles.takeIf { canRestoreCatalog }.orEmpty().asSequence()
                .filter { it.imdbId.matches(Regex("tt[0-9]+")) && it.type in setOf("movie", "series") }
                .distinctBy { it.type to it.imdbId }.take(MAX_TITLES).forEach {
                    put(JSONObject().put("id", it.imdbId).put("type", it.type).put("title", safe(it.title, 300)).put("year", safe(it.year, 16)))
                }
            })
            root.put("animeTitles", JSONArray().apply {
                value.animeTitles.takeIf { canRestoreCatalog }.orEmpty().asSequence()
                    .filter { it.kitsuId.matches(Regex("[1-9][0-9]{0,14}")) && it.type in setOf("movie", "series") }
                    .distinctBy { it.kitsuId }.forEach {
                        put(JSONObject().put("id", it.kitsuId).put("type", it.type).put("title", safe(it.title, 300))
                            .put("year", safe(it.year, 16)).put("subtype", safe(it.subtype, 30))
                            .put("poster", publicAnimeArt(it.poster)).put("background", publicAnimeArt(it.background)))
                    }
            })
            return root.toString()
        }

        internal fun decode(raw: String): CameoTvLocation {
            require(raw.length <= 2_000_000)
            val root = JSONObject(raw)
            require(root.optInt("version") == 1 && root.optString("route") in routes)
            fun identity(key: String) = root.optJSONObject(key)?.let { canonical(PlaybackIdentity.fromJson(it)) }
            val entries = root.optJSONArray("titles") ?: JSONArray()
            val titles = (0 until minOf(entries.length(), MAX_TITLES)).mapNotNull { index ->
                val item = entries.optJSONObject(index) ?: return@mapNotNull null
                val id = item.optString("id")
                val type = item.optString("type")
                if (!id.matches(Regex("tt[0-9]+")) || type !in setOf("movie", "series")) return@mapNotNull null
                MediaItemData(id, type, safe(item.optString("title"), 300), safe(item.optString("year"), 16))
            }
            val shelves = buildMap {
                val values = root.optJSONObject("shelves") ?: JSONObject()
                values.keys().forEach { if (it.startsWith("cameo-tv:shelf:") && it.length <= 100 && safe(it, 100) == it) put(it, values.optInt(it).coerceAtLeast(0)) }
            }
            val savedAnime = root.optJSONArray("animeTitles") ?: JSONArray()
            val animeTitles = (0 until minOf(savedAnime.length(), MAX_ANIME_TITLES)).mapNotNull { index ->
                val item = savedAnime.optJSONObject(index) ?: return@mapNotNull null
                val id = item.optString("id")
                val type = item.optString("type")
                if (!id.matches(Regex("[1-9][0-9]{0,14}")) || type !in setOf("movie", "series")) return@mapNotNull null
                AnimeTitle(id, safe(item.optString("title"), 300), type, safe(item.optString("year"), 16),
                    poster = publicAnimeArt(item.optString("poster")), background = publicAnimeArt(item.optString("background")),
                    subtype = safe(item.optString("subtype"), 30))
            }
            return CameoTvLocation(root.getString("route"), safe(root.optString("query"), 200), safe(root.optString("genre"), 80),
                root.optString("type", "movie").takeIf { it in setOf("movie", "series", "special") } ?: "movie", root.optInt("offset").coerceAtLeast(0),
                root.optInt("season").takeIf { root.has("season") && !root.isNull("season") && it >= 0 }, identity("title"), identity("resume"),
                TvFocusSnapshot(safe(root.optString("focus"), 500).takeIf(String::isNotBlank), root.optInt("scroll").coerceAtLeast(0)), shelves, titles,
                root.optInt("nextOffset").takeIf { root.has("nextOffset") && !root.isNull("nextOffset") && it >= 0 },
                root.optString("searchFilter", "all").takeIf { it in setOf("all", "movie", "series", "anime") } ?: "all",
                root.optString("animeType", "all").takeIf { it in setOf("all", "series", "movie", "special") } ?: "all",
                root.optBoolean("animeOnly"), animeTitles)
        }

        private fun publicAnimeArt(raw: String): String = runCatching {
            val url = java.net.URI(raw)
            raw.takeIf {
                raw.length <= 400 && url.scheme == "https" && url.host in setOf("media.kitsu.app", "media.kitsu.io") &&
                    url.userInfo == null && url.query == null && url.fragment == null
            }.orEmpty()
        }.getOrDefault("")
    }
}
