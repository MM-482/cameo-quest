package dev.pov.tv

import dev.pov.tv.data.AnimeEpisodeCatalog
import dev.pov.tv.data.AnimeEpisodeChoice
import dev.pov.tv.data.AnimeEpisodeGroup
import dev.pov.tv.data.AnimeTitle
import dev.pov.tv.data.EpisodeData
import dev.pov.tv.data.MediaItemData
import dev.pov.tv.data.PlaybackIdentity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TvEpisodeActionTest {
    private val film = MediaItemData("tt1234567", "series", "Night Relay", episodes = listOf(
        EpisodeData(0, 1, "Special"),
        EpisodeData(1, 2, "Night Shift"),
        EpisodeData(2, 1, "New Shift"),
        EpisodeData(2, 2, "Future Shift", released = "2999-01-01"),
    ))

    private fun episode(season: Int, number: Int) =
        PlaybackIdentity(film.imdbId, "series", film.title, season, number)

    private fun progress(identity: PlaybackIdentity, position: Long) =
        PlaybackStore.Recent("fixture", "Old title", identity, position, 120_000)

    @Test fun unstartedSeriesPlaysFirstReleasedRegularEpisode() {
        val action = tvEpisodeAction(film, null, emptyList())
        assertEquals(TvEpisodeAction("Play S1 E2", episode(1, 2)), action)
    }

    @Test fun exactResumeAndNextReleasedEpisodeUseCanonicalIdentity() {
        val renamed = episode(1, 2).copy(title = "Former title")
        assertEquals(TvEpisodeAction("Resume S1 E2", episode(1, 2)),
            tvEpisodeAction(film, null, listOf(progress(renamed, 50_000))))
        assertEquals(TvEpisodeAction("Play S2 E1", episode(2, 1)),
            tvEpisodeAction(film, null, listOf(progress(renamed, 115_000))))
        assertNull(tvEpisodeAction(film, null, listOf(progress(episode(2, 1), 115_000))))
    }

    @Test fun animeActionStaysInsideTheSelectedPartAndIgnoresMovieProgress() {
        val partEpisode = episode(2, 1)
        val anime = AnimeEpisodeCatalog(AnimeTitle("12345", "Night Relay Part Two", "series"), film,
            listOf(AnimeEpisodeGroup("Part Two", 2,
                listOf(AnimeEpisodeChoice(1, null, "New Shift", "", "", partEpisode)))))
        val rows = listOf(progress(episode(1, 2), 60_000), progress(partEpisode.copy(type = "movie"), 60_000))
        assertEquals(TvEpisodeAction("Play S2 E1", partEpisode), tvEpisodeAction(film, anime, rows))
        assertNull(tvEpisodeAction(film.copy(type = "movie"), anime, rows))
    }
}
