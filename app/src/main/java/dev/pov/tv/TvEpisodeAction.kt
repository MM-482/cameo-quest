package dev.pov.tv

import dev.pov.tv.data.AnimeEpisodeCatalog
import dev.pov.tv.data.MediaItemData
import dev.pov.tv.data.PlaybackIdentity

internal data class TvEpisodeAction(val label: String, val identity: PlaybackIdentity)

/** Match progress only against episodes verified for the currently open entry. */
internal fun tvEpisodeAction(
    media: MediaItemData,
    anime: AnimeEpisodeCatalog?,
    recent: List<PlaybackStore.Recent>,
): TvEpisodeAction? {
    if (media.type != "series") return null
    val episodes = if (anime != null) {
        anime.groups.flatMap { group ->
            group.episodes.filterNot { EpisodePresentation.future(it.released) }.map { it.identity }
        }
    } else {
        media.episodes.filter { it.season >= 0 && it.episode > 0 && !EpisodePresentation.future(it.released) }.map {
            PlaybackIdentity(media.imdbId, "series", media.title, it.season, it.episode)
        }
    }
    val ordered = episodes.distinctBy { key(it) }.sortedWith(
        compareBy<PlaybackIdentity> { it.season == 0 }.thenBy { it.season }.thenBy { it.episode }
    )
    val first = ordered.firstOrNull() ?: return null
    val exact = ordered.associateBy { key(it) }

    // Newest progress wins even when a title or an episode display name has changed.
    val saved = recent.firstOrNull {
        val identity = it.identity
        identity != null && it.duration > 0 && it.position > 0 && key(identity) in exact
    }
    val matched = saved?.identity?.let { exact[key(it)] }
    val finished = saved != null && saved.position.toDouble() / saved.duration >= .95
    val target = when {
        matched == null -> first
        !finished -> matched
        else -> ordered.getOrNull(ordered.indexOf(matched) + 1)
            ?.takeIf { (it.season == 0) == (matched.season == 0) } ?: return null
    }
    val verb = if (!finished && (saved?.position ?: 0) > 30_000) "Resume" else "Play"
    return TvEpisodeAction("$verb S${target.season} E${target.episode}", target)
}

private fun key(identity: PlaybackIdentity) =
    identity.copy(title = "")
