package dev.pov.tv

import android.app.Activity
import android.content.Context
import dev.pov.tv.data.PlaybackIdentity
import org.json.JSONArray

/** Upcoming playback order. Opening a source picker leaves the entry pending until playback starts. */
internal class CameoMovieNight(context: Context) {
    private val app = context.applicationContext
    private val profile = CameoProfiles.activeId(app)
    private val settings = app.getSharedPreferences("cameo_movie_night", Context.MODE_PRIVATE)

    fun entries(): List<PlaybackIdentity> = synchronized(lock) {
        if (!active()) return emptyList()
        val values = runCatching { JSONArray(settings.getString(profile, "[]")) }.getOrNull() ?: return emptyList()
        (0 until minOf(values.length(), LIMIT)).mapNotNull { values.optJSONObject(it)?.let(PlaybackIdentity::fromJson) }
            .filter(::accepts).distinctBy(::key)
    }

    fun next(): PlaybackIdentity? = entries().firstOrNull()

    fun playNext(identity: PlaybackIdentity): Boolean = accepts(identity) && change {
        listOf(identity) + it.filterNot { row -> key(row) == key(identity) }
    }

    fun remove(identity: PlaybackIdentity): Boolean = change { rows ->
        rows.filterNot { key(it) == key(identity) }
    }

    fun move(identity: PlaybackIdentity, distance: Int): Boolean = change { rows ->
        val from = rows.indexOfFirst { key(it) == key(identity) }
        val to = from + distance
        if (from !in rows.indices || to !in rows.indices) rows
        else rows.toMutableList().apply { add(to, removeAt(from)) }
    }

    fun started(identity: PlaybackIdentity?) {
        if (identity == null) return
        remove(identity)
    }

    fun show(activity: Activity, design: CameoDesign, open: (PlaybackIdentity) -> Unit) {
        if (!active() || activity.isFinishing || activity.isDestroyed) return
        val rows = entries()
        val choices: List<PlayerSheetChoice> = rows.mapIndexed { index, identity ->
            val label = display(identity)
            PlayerSheetChoice("${index + 1}. $label") {
                val current = entries()
                val slot = current.indexOfFirst { key(it) == key(identity) }
                if (slot < 0 || activity.isDestroyed || activity.isFinishing) return@PlayerSheetChoice
                val options = buildList<PlayerSheetChoice> {
                    add(PlayerSheetChoice("Choose sources") { if (active()) open(identity) })
                    if (slot > 0) add(PlayerSheetChoice("Move earlier") { move(identity, -1); show(activity, design, open) })
                    if (slot < current.lastIndex) add(PlayerSheetChoice("Move later") { move(identity, 1); show(activity, design, open) })
                    add(PlayerSheetChoice("Remove") { this@CameoMovieNight.remove(identity); show(activity, design, open) })
                    add(PlayerSheetChoice("Back to queue") { show(activity, design, open) })
                }
                PlayerOptionSheet.create(activity, label, "Upcoming title", options, design.palette.accent, design).show()
            }
        }
        PlayerOptionSheet.create(activity, "Movie-night queue",
            if (rows.isEmpty()) "Hold Select on a title and choose Play Next." else "${rows.size} upcoming",
            choices, design.palette.accent, design).show()
    }

    private fun active(): Boolean = profile == CameoProfiles.activeId(app)

    private fun change(update: (List<PlaybackIdentity>) -> List<PlaybackIdentity>): Boolean = synchronized(lock) {
        if (!active()) return false
        val old = entries()
        val updated = update(old).take(LIMIT)
        if (updated == old) return true
        val stored = JSONArray().apply { updated.forEach { put(it.toJson()) } }
        settings.edit().putString(profile, stored.toString()).apply()
        true
    }

    private fun display(identity: PlaybackIdentity): String = if (identity.type == "series")
        "${identity.title} · S${identity.season} E${identity.episode}" else identity.title

    companion object {
        private const val LIMIT = 30
        private val lock = Any()
        private val imdb = Regex("tt[0-9]{5,12}")
        fun accepts(identity: PlaybackIdentity): Boolean =
            identity.catalogNamespace.isBlank() && imdb.matches(identity.imdbId) &&
                identity.title.length in 1..220 &&
                (identity.type == "movie" && identity.season == 0 && identity.episode == 0 ||
                    identity.type == "series" && identity.season >= 0 && identity.episode > 0)

        private fun key(identity: PlaybackIdentity) = identity.copy(title = "")
    }
}
