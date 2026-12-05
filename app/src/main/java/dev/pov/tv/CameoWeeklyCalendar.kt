package dev.pov.tv

import android.content.Context
import dev.pov.tv.data.AnimeCatalogApi
import dev.pov.tv.data.CatalogApi
import dev.pov.tv.data.MediaItemData
import dev.pov.tv.data.PlaybackIdentity
import org.json.JSONArray
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

internal class CameoReleaseFollows(context: Context, profileId: String = CameoProfiles.activeId(context)) {
    private val prefs = context.applicationContext.getSharedPreferences(
        CameoProfiles.scopedKey("cameo_release_follows", profileId), Context.MODE_PRIVATE
    )

    fun items(): List<PlaybackIdentity> = synchronized(lock) { read() }

    fun contains(identity: PlaybackIdentity): Boolean = synchronized(lock) {
        read().any { same(it, identity) }
    }

    fun set(identity: PlaybackIdentity, followed: Boolean) = synchronized(lock) {
        require(isSupported(identity)) { "Choose an identified TV series or anime entry to follow." }
        val kept = read().filterNot { same(it, identity) }
        val names = if (followed) kept + identity.copy(season = 0, episode = 0, title = identity.title.take(300)) else kept
        require(names.size <= 40) { "This profile can follow up to forty series." }
        check(prefs.edit().putString("titles", JSONArray(names.map(PlaybackIdentity::toJson)).toString()).commit()) {
            "Followed series could not be saved."
        }
    }

    private fun read(): List<PlaybackIdentity> = try {
        val raw = JSONArray(prefs.getString("titles", "[]"))
        require(raw.length() <= 40)
        (0 until raw.length()).map { PlaybackIdentity.fromJson(raw.getJSONObject(it)) }.filter(::isSupported)
    } catch (_: Exception) {
        throw IllegalStateException("Followed series could not be read. The saved list was preserved.")
    }

    private fun same(first: PlaybackIdentity, second: PlaybackIdentity) =
        first.catalogNamespace == second.catalogNamespace && first.type == second.type && first.imdbId == second.imdbId

    companion object {
        private val lock = Any()
        private val IMDB = Regex("tt[0-9]{5,12}")
        private val KITSU = Regex("[1-9][0-9]{0,14}")

        fun isSupported(item: PlaybackIdentity): Boolean =
            item.type == "series" && item.title.isNotBlank() && item.title.none(Char::isISOControl) &&
                (item.catalogNamespace.isBlank() && IMDB.matches(item.imdbId) ||
                    item.catalogNamespace == "kitsu" && KITSU.matches(item.imdbId))
    }
}

internal data class CameoCalendarRelease(
    val date: LocalDate,
    val series: PlaybackIdentity,
    val episodeTitle: String,
    val episodeNumber: Int,
    /** Known for IMDb series only. Kitsu's local episode number is never a playback ID. */
    val playback: PlaybackIdentity? = null,
    val availableFiles: List<CameoLibraryEntry> = emptyList(),
)

internal data class CameoWeeklyCalendarPage(
    val start: LocalDate,
    val followed: Int,
    val releases: List<CameoCalendarRelease>,
    val unavailable: Int = 0,
    val limited: Boolean = false,
    val followedTitles: List<PlaybackIdentity> = emptyList(),
)

internal object CameoWeeklyCalendar {
    fun weekStart(date: LocalDate = LocalDate.now()): LocalDate =
        date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))

    fun load(start: LocalDate, followed: List<PlaybackIdentity>, catalog: CatalogApi, anime: AnimeCatalogApi): CameoWeeklyCalendarPage =
        load(start, followed, ZoneId.systemDefault(), catalog::details, anime::airDates)

    internal fun load(
        start: LocalDate,
        followed: List<PlaybackIdentity>,
        zone: ZoneId,
        tv: (MediaItemData) -> MediaItemData,
        anime: (String) -> dev.pov.tv.data.AnimeAirDates,
    ): CameoWeeklyCalendarPage {
        val week = weekStart(start)
        val next = week.plusDays(7)
        val releases = mutableListOf<CameoCalendarRelease>()
        val unique = followed.filter { CameoReleaseFollows.isSupported(it) }.distinctBy { it.catalogNamespace to it.imdbId }
        var failures = 0
        var limited = false
        unique.forEach { item ->
            runCatching {
                if (item.catalogNamespace == "kitsu") {
                    val dates = anime(item.imdbId)
                    limited = limited || dates.limited
                    dates.episodes.mapNotNull { episode ->
                        date(episode.airDate, zone)?.takeIf { it >= week && it < next }?.let { date ->
                            CameoCalendarRelease(date, item, episode.title, episode.number)
                        }
                    }
                } else {
                    val value = tv(MediaItemData(item.imdbId, item.type, item.title))
                    check(value.imdbId == item.imdbId && value.type == item.type)
                    value.episodes.mapNotNull { episode ->
                        if (episode.season < 0 || episode.episode <= 0) return@mapNotNull null
                        date(episode.released, zone)?.takeIf { it >= week && it < next }?.let { date ->
                            CameoCalendarRelease(date, item, episode.title, episode.episode,
                                item.copy(season = episode.season, episode = episode.episode))
                        }
                    }.distinctBy { it.playback }
                }
            }.onSuccess { releases.addAll(it) }.onFailure { failures++ }
        }
        return CameoWeeklyCalendarPage(week, unique.size,
            releases.sortedWith(compareBy({ it.date }, { it.series.title }, { it.episodeNumber })),
            failures, limited, unique)
    }

    private fun date(value: String, zone: ZoneId): LocalDate? = runCatching {
        if (value.length == 10 || MIDNIGHT.matches(value)) LocalDate.parse(value.take(10))
        else Instant.parse(value).atZone(zone).toLocalDate()
    }.getOrNull()

    private val MIDNIGHT = Regex("[12][0-9]{3}-[0-9]{2}-[0-9]{2}T00:00:00(?:\\.0+)?Z")
}
