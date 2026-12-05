package dev.pov.tv

import dev.pov.tv.data.EpisodeData
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

/**
 * The Apple TV app's "New Episode" mark on a show in Continue Watching: an episode after the one being watched
 * came out recently (within [WINDOW_DAYS]) and has already been released.
 */
internal object CameoNewEpisodes {
    const val WINDOW_DAYS = 21L

    fun hasNew(watchedSeason: Int, watchedEpisode: Int, episodes: List<EpisodeData>, now: Instant = Instant.now()): Boolean {
        if (watchedSeason <= 0 && watchedEpisode <= 0) return false
        val oldest = now.minus(WINDOW_DAYS, ChronoUnit.DAYS)
        return episodes.any { episode ->
            if (episode.season <= 0) return@any false
            val later = episode.season > watchedSeason || episode.season == watchedSeason && episode.episode > watchedEpisode
            val released = moment(episode.released) ?: return@any false
            later && !released.isAfter(now) && released.isAfter(oldest)
        }
    }

    private fun moment(value: String): Instant? = runCatching { Instant.parse(value) }.getOrNull()
        ?: runCatching { LocalDate.parse(value.take(10)).atStartOfDay().toInstant(ZoneOffset.UTC) }.getOrNull()
}
