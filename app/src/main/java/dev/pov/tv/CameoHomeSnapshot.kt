package dev.pov.tv

import android.content.Context
import dev.pov.tv.data.MediaItemData
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * The last Home lists (popular films and shows), kept on disk so Cameo can draw Home the moment it opens, as a
 * tvOS app reopens where it was, and refresh the lists behind it. Only public catalog data is kept here: no
 * history, account or profile data. A snapshot older than [MAX_AGE_MS] is not used.
 */
internal object CameoHomeSnapshot {
    const val MAX_AGE_MS = 3L * 24 * 60 * 60 * 1000
    private const val FILE = "cameo-home-snapshot.json"
    private val lock = Any()

    data class Lists(val movies: List<MediaItemData>, val series: List<MediaItemData>, val savedAt: Long)

    fun read(context: Context, now: Long = System.currentTimeMillis()): Lists? = synchronized(lock) {
        runCatching {
            val file = File(context.cacheDir, FILE)
            if (!file.isFile) return@runCatching null
            val root = JSONObject(file.readText())
            val savedAt = root.optLong("savedAt")
            if (savedAt <= 0L || now - savedAt > MAX_AGE_MS || now < savedAt) return@runCatching null
            val movies = items(root.optJSONArray("movies"))
            val series = items(root.optJSONArray("series"))
            if (movies.isEmpty() && series.isEmpty()) null else Lists(movies, series, savedAt)
        }.getOrNull()
    }

    fun save(context: Context, movies: List<MediaItemData>, series: List<MediaItemData>, now: Long = System.currentTimeMillis()) {
        if (movies.isEmpty() && series.isEmpty()) return
        synchronized(lock) {
            runCatching {
                val root = JSONObject().put("savedAt", now)
                    .put("movies", JSONArray(movies.take(40).map(::json)))
                    .put("series", JSONArray(series.take(40).map(::json)))
                val target = File(context.cacheDir, FILE)
                val temporary = File(context.cacheDir, "$FILE.tmp")
                temporary.writeText(root.toString())
                if (!temporary.renameTo(target)) { target.delete(); temporary.renameTo(target) }
            }
        }
    }

    /** True when two Home lists show the same titles in the same order. */
    fun same(first: List<MediaItemData>, second: List<MediaItemData>): Boolean =
        first.size == second.size && first.indices.all { first[it].imdbId == second[it].imdbId && first[it].type == second[it].type }

    private fun json(item: MediaItemData) = JSONObject()
        .put("imdbId", item.imdbId).put("type", item.type).put("title", item.title).put("year", item.year)
        .put("poster", item.poster).put("background", item.background).put("description", item.description.take(600))
        .put("genres", JSONArray(item.genres.take(4))).put("runtime", item.runtime).put("rating", item.rating)

    private fun items(array: JSONArray?): List<MediaItemData> = if (array == null) emptyList() else
        (0 until minOf(array.length(), 40)).mapNotNull { index ->
            val entry = array.optJSONObject(index) ?: return@mapNotNull null
            val id = entry.optString("imdbId")
            val type = entry.optString("type")
            if (id.isBlank() || type !in setOf("movie", "series")) return@mapNotNull null
            val genres = entry.optJSONArray("genres")?.let { list -> (0 until list.length()).map(list::optString) }.orEmpty()
            MediaItemData(id, type, entry.optString("title"), entry.optString("year"), entry.optString("poster"),
                entry.optString("background"), entry.optString("description"), genres, entry.optString("runtime"),
                entry.optString("rating"))
        }
}
