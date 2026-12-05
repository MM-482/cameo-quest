package dev.pov.tv

import android.content.Context
import org.json.JSONArray

/** tvOS keeps the last few searches to offer again on an empty Search screen; each profile has its own. */
internal class CameoTvRecentSearches(context: Context, private val profileId: String) {
    private val prefs = context.applicationContext.getSharedPreferences("cameo_tv_search", Context.MODE_PRIVATE)
    private val key get() = "recent:$profileId"

    fun list(): List<String> = runCatching {
        val saved = JSONArray(prefs.getString(key, "[]"))
        (0 until saved.length()).mapNotNull { saved.optString(it).takeIf(String::isNotBlank) }
    }.getOrDefault(emptyList())

    fun add(query: String) {
        val words = query.trim().replace(Regex("\\s+"), " ").take(80)
        if (words.length < 2) return
        val kept = listOf(words) + list().filterNot { it.equals(words, ignoreCase = true) }
        prefs.edit().putString(key, JSONArray(kept.take(LIMIT)).toString()).apply()
    }

    fun clear() { prefs.edit().remove(key).apply() }

    companion object { const val LIMIT = 8 }
}
