package dev.pov.tv

import android.content.Context
import android.content.Intent
import androidx.media3.common.C
import dev.pov.tv.data.PlaybackIdentity
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class CameoProfilesTest {
    private val application get() = RuntimeEnvironment.getApplication()
    private val episode = PlaybackIdentity("tt1234567", "series", "Test series", 2, 3)

    @Test fun existingDefaultHistoryAndLanguageSurviveAnIndependentProfile() {
        val original = CameoProfiles.DEFAULT_ID
        val key = "library:test"
        val legacy = application.getSharedPreferences("pov_playback_preferences", Context.MODE_PRIVATE)
        legacy.edit().putString("subtitle_language", "es").putString("provider", "realdebrid").commit()
        val defaultHistory = PlaybackStore(application, original)
        defaultHistory.save(key, episode.title, episode, 120_000, 600_000)
        defaultHistory.hideFromContinueWatching(key, episode)
        SeriesTrackPreferences(application, original).remember(episode,
            PlayerTrackChoice("Off", C.TRACK_TYPE_TEXT, TrackChoiceKind.OFF, false))

        val profiles = CameoProfiles(application)
        assertEquals(original, profiles.active().id)
        val guest = profiles.create("Guest")
        profiles.activate(guest.id)
        assertEquals(guest.id, CameoProfiles.activeId(application))
        val guestHistory = PlaybackStore(application)
        val guestLanguages = PlaybackPreferences(application)
        assertEquals("en", guestLanguages.subtitleLanguage)
        assertEquals("realdebrid", guestLanguages.providerId)
        assertEquals("A new profile starts with English audio until it chooses otherwise", "en", guestLanguages.audioLanguage)
        assertEquals(0L, guestHistory.resume(key))
        assertFalse(guestHistory.isHidden(key, episode))
        assertEquals(SeriesTracks(), SeriesTrackPreferences(application).get(episode))
        guestHistory.save(key, episode.title, episode, 180_000, 600_000)
        guestLanguages.subtitleLanguage = "ja"
        guestLanguages.audioLanguage = "ko"

        profiles.activate(original)
        assertEquals("es", PlaybackPreferences(application).subtitleLanguage)
        assertEquals("The guest's Korean choice stays with the guest", "en", PlaybackPreferences(application).audioLanguage)
        assertEquals(120_000L, PlaybackStore(application).resume(key))
        assertTrue(PlaybackStore(application).isHidden(key, episode))
        assertTrue(SeriesTrackPreferences(application).get(episode).subtitlesOff)

        defaultHistory.save(key, episode.title, episode, 240_000, 600_000)
        profiles.rename(guest.id, "Family")
        profiles.activate(guest.id)
        assertEquals(CameoProfile(guest.id, "Family"), CameoProfiles(application).active())
        assertEquals(180_000L, PlaybackStore(application).resume(key))
        assertEquals("ja", PlaybackPreferences(application).subtitleLanguage)
        assertEquals("ko", PlaybackPreferences(application).audioLanguage)
    }

    @Test fun namedProfilesAreUniqueAndCannotActivateAnUnknownId() {
        val profiles = CameoProfiles(application)
        val entry = profiles.create("  Family ")
        assertEquals("Family", entry.name)
        assertThrows(IllegalArgumentException::class.java) { profiles.create("family") }
        assertThrows(IllegalArgumentException::class.java) { profiles.rename(entry.id, "Default") }
        assertThrows(IllegalArgumentException::class.java) { profiles.activate("missing") }
        assertEquals(listOf("Default", "Family"), profiles.list().map(CameoProfile::name))
    }

    @Test fun stalePlaybackIntentCannotStartUnderAnotherProfile() {
        val profiles = CameoProfiles(application)
        profiles.activate(profiles.create("Guest").id)
        val previousProfileIntent = Intent().putExtra(CameoProfiles.PLAYBACK_EXTRA, CameoProfiles.DEFAULT_ID)
            .putExtra("url", "https://test.invalid/movie.mkv").putExtra("key", "private-test")

        assertFalse(InAppPlaybackSession.start(application, previousProfileIntent))
        assertTrue(InAppPlaybackSession.startFailure.orEmpty().contains("different Cameo profile"))
    }
}
