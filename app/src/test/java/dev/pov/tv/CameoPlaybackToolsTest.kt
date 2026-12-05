package dev.pov.tv

import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.TrackGroup
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import com.google.common.util.concurrent.Futures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
class CameoPlaybackToolsTest {
    @Test fun `scene cursor previews a bounded time list with known chapter labels`() {
        val duration = 90L * 60L * 1_000L
        val current = 971_000L
        val chapters = listOf(
            PlaybackChapter(0, "Arrival", 0L, 290_000L, false),
            PlaybackChapter(1, "Crossing", 291_500L, 0L, false),
        )
        val points = CameoSceneBrowser.points(duration, current, chapters)
        assertTrue(points.size <= 224)
        assertEquals(0L, points.first().time)
        assertEquals(duration - 1_000L, points.last().time)
        assertEquals("Crossing", points.first { it.time == 291_500L }.chapter)
        val cursor = CameoSceneBrowser.Cursor(points, current)
        assertEquals(current, cursor.current.time)
        assertTrue(cursor.move(1))
        assertTrue(cursor.current.time > current)
        assertTrue(cursor.move(-1))
        assertEquals(current, cursor.current.time)
        assertTrue(CameoSceneBrowser.points(0L, current, chapters).isEmpty())
    }

    @Test fun `captioned replay waits on the media clock instead of elapsed pause time`() {
        val player = ReplayFixture()
        val captions = CameoCaptionReplay { player }
        try {
            assertTrue(captions.play("en"))
            assertEquals(listOf(30_000L - CameoCaptionReplay.BACK_MILLIS), player.seeks)
            assertFalse(textIsDisabled(player))

            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(25))
            assertFalse("The replay remains captioned while paused", textIsDisabled(player))
            player.progressTo(30_000L)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(250))
            assertTrue("The previous Off choice returns at the replay endpoint", textIsDisabled(player))
        } finally { captions.cancel() }
    }

    @Test fun `caption replay restores on a different seek and preserves a new explicit text selection`() {
        val player = ReplayFixture()
        val captions = CameoCaptionReplay { player }
        try {
            assertTrue(captions.play("en"))
            player.seekTo(90_000L)
            assertTrue(textIsDisabled(player))
            assertTrue(captions.play("en"))

            val manual = PlayerTrackOptions.choices(player.currentTracks, player.trackSelectionParameters, C.TRACK_TYPE_TEXT)
                .first { it.group?.getFormat(it.index)?.language == "es" }
            player.trackSelectionParameters = PlayerTrackOptions.apply(player.trackSelectionParameters, manual)
            captions.cancel()
            assertFalse(textIsDisabled(player))
            assertEquals(manual.group, player.trackSelectionParameters.overrides.keys.single())
        } finally { captions.cancel() }
    }

    @Test fun `frame-rate matching starts disabled and accepts only plausible metadata`() {
        val preferences = PlaybackPreferences(RuntimeEnvironment.getApplication())
        assertFalse(preferences.matchContentFrameRate)
        try {
            preferences.matchContentFrameRate = true
            assertTrue(preferences.matchContentFrameRate)
        } finally { preferences.matchContentFrameRate = false }
        assertTrue(CameoTvFrameRate.usable(23.976f))
        assertTrue(CameoTvFrameRate.usable(59.94f))
        assertFalse(CameoTvFrameRate.usable(null))
        assertFalse(CameoTvFrameRate.usable(Float.NaN))
        assertFalse(CameoTvFrameRate.usable(1000f))
    }

    private fun textIsDisabled(player: Player) = C.TRACK_TYPE_TEXT in player.trackSelectionParameters.disabledTrackTypes

    private class ReplayFixture : SimpleBasePlayer(Looper.getMainLooper()) {
        private val english = TrackGroup("en", caption("en"))
        private val spanish = TrackGroup("es", caption("es"))
        private var parameters = TrackSelectionParameters.Builder(RuntimeEnvironment.getApplication())
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
        private var position = 30_000L
        val seeks = mutableListOf<Long>()

        override fun getState(): State = State.Builder()
            .setAvailableCommands(Player.Commands.Builder().addAll(
                Player.COMMAND_GET_CURRENT_MEDIA_ITEM, Player.COMMAND_GET_TIMELINE, Player.COMMAND_GET_TRACKS,
                Player.COMMAND_SET_TRACK_SELECTION_PARAMETERS, Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
            ).build())
            .setPlaylist(listOf(MediaItemData.Builder("replay-fixture")
                .setMediaItem(MediaItem.fromUri("https://example.invalid/replay.mkv"))
                .setIsSeekable(true).setDurationUs(120_000_000L)
                .setTracks(Tracks(listOf(english, spanish).map { group ->
                    Tracks.Group(group, false, intArrayOf(C.FORMAT_HANDLED),
                        booleanArrayOf(group in parameters.overrides))
                })).build()))
            .setPlaybackState(Player.STATE_READY)
            .setTrackSelectionParameters(parameters)
            .setContentPositionMs(position)
            .build()

        override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int) = Futures.immediateVoidFuture().also {
            seeks.add(positionMs)
            position = positionMs
        }

        override fun handleSetTrackSelectionParameters(trackSelectionParameters: TrackSelectionParameters) =
            Futures.immediateVoidFuture().also { parameters = trackSelectionParameters }

        fun progressTo(value: Long) {
            position = value
            invalidateState()
        }

        private fun caption(language: String) = Format.Builder().setSampleMimeType("application/x-subrip")
            .setLanguage(language).build()
    }
}
