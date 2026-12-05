package dev.pov.tv

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.TrackGroup
import androidx.media3.common.TrackSelectionParameters
import org.robolectric.RuntimeEnvironment
import dev.pov.tv.data.PlaybackIdentity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class SeriesTrackPreferencesTest {
    @Test fun languageChoicesFollowTheSeriesButNotAnotherTitleOrCatalog() {
        val store = SeriesTrackPreferences(RuntimeEnvironment.getApplication())
        val episode = PlaybackIdentity("tt1000010", "series", "Night Train", 1, 2)
        val audio = PlayerTrackChoice("Japanese", C.TRACK_TYPE_AUDIO, TrackChoiceKind.TRACK, false,
            group = TrackGroup(Format.Builder().setLanguage("ja").setSampleMimeType("audio/aac").build()), index = 0)
        store.remember(episode, audio)
        store.remember(episode, PlayerTrackChoice("Off", C.TRACK_TYPE_TEXT, TrackChoiceKind.OFF, false))

        val next = store.get(episode.copy(episode = 3, title = "Another episode"))
        assertEquals("ja", next.audio)
        assertTrue(next.subtitlesOff)
        val applied = next.apply(TrackSelectionParameters.DEFAULT)
        assertEquals(listOf("ja"), applied.preferredAudioLanguages)
        assertTrue(C.TRACK_TYPE_TEXT in applied.disabledTrackTypes)
        assertEquals(SeriesTracks(), store.get(episode.copy(catalogNamespace = "local")))
        assertEquals(SeriesTracks(), store.get(episode.copy(imdbId = "tt1000011")))
        assertEquals(SeriesTracks(), store.get(episode.copy(type = "movie")))

        store.remember(episode.copy(episode = 3),
            PlayerTrackChoice("Automatic", C.TRACK_TYPE_TEXT, TrackChoiceKind.AUTOMATIC, false))
        assertFalse(store.get(episode).subtitlesOff)
        assertEquals("ja", store.get(episode).audio)
    }
}
