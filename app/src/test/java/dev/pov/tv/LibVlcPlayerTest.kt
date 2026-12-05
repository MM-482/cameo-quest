package dev.pov.tv

import android.net.Uri
import android.view.SurfaceView
import android.view.View
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.ui.PlayerView
import android.os.Looper
import java.time.Duration
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.LooperMode
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
@LooperMode(LooperMode.Mode.PAUSED)
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
class LibVlcPlayerTest {
    private class Driver : VlcPlaybackDriver {
        override var listener: ((VlcEvent) -> Unit)? = null
        override var position = 0L
        override var duration = 120_000L
        override var seekable = false
        override var buffering = true
        override var renderedFrames = 0L
        override var actuallyPlaying = false
        override var surfacesReady = true
        override var retainsVideoOutput = false
        override var nativeVideoTrack = -1
        override var remoteOutputName: String? = null
        override val rendererSupported = true
        override val videoSize = VideoSize(1920, 1080)
        var trackList = listOf(
            VlcTrack(7, C.TRACK_TYPE_AUDIO, Format.Builder().setSampleMimeType("audio/ac3").setLanguage("en").build(), true),
            VlcTrack(42, C.TRACK_TYPE_TEXT, Format.Builder().setSampleMimeType("application/x-subrip").setLanguage("es").build(), false))
        var plays = 0
        var openCount = 0
        var openFailure: VlcDocumentOpenException? = null
        var pauses = 0
        var stops = 0
        var released = false
        var attached: SurfaceView? = null
        val selections = mutableListOf<Pair<Int, Int>>()
        val automaticSelections = mutableListOf<Pair<Int, String>>()
        val seeks = mutableListOf<Long>()
        val volumes = mutableListOf<Float>()
        var lastRate = 1f
        var delayMicros = 0L
        var acceptDelay = true
        override val subtitleDelayMicros: Long get() = delayMicros
        var chapterList = listOf(PlaybackChapter(0, "Opening", 0, 30_000, true), PlaybackChapter(1, "Arrival", 30_000, 90_000, false))
        var chapterSelected = -1
        override fun tracks() = trackList
        override fun open(item: MediaItem, subtitleLanguage: String) {
            openCount++
            openFailure?.let { throw it }
            position = 0; renderedFrames = 0; actuallyPlaying = false; delayMicros = 0; lastRate = 1f
        }
        override fun play() { plays++ }
        override fun pause() { pauses++ }
        override fun stop() { stops++ }
        override fun seekTo(position: Long) { this.position = position; seeks += position; renderedFrames++ }
        override fun setVolume(volume: Float) { volumes += volume }
        override fun setPlaybackSpeed(speed: Float): Boolean { lastRate = speed; return true }
        override fun setSubtitleDelayMicros(delay: Long): Boolean { if (!acceptDelay) return false; delayMicros = delay; return true }
        override fun chapters() = chapterList
        override fun selectChapter(index: Int): Boolean {
            if (chapterList.none { it.index == index }) return false
            chapterSelected = index; return true
        }
        override fun playbackDetails() = NativePlaybackDetails(20, renderedFrames, 1, 2500)
        override fun selectTrack(type: Int, id: Int): Boolean { selections += type to id; return true }
        override fun selectAutomatic(type: Int, language: String) { automaticSelections += type to language }
        override fun attach(view: SurfaceView) { attached = view }
        override fun detach() { attached = null }
        override fun addSubtitle(uri: Uri) = true
        override fun selectRenderer(id: String): Boolean {
            if (id != "fixture-display") return false
            remoteOutputName = "Fixture display"
            return true
        }
        override fun disconnectRenderer(): Boolean { remoteOutputName = null; return true }
        override fun release() { released = true }
        fun started() { buffering = false; seekable = true; actuallyPlaying = true; listener?.invoke(VlcEvent.READY) }
        fun outputFrame() { renderedFrames++; listener?.invoke(VlcEvent.CHANGED) }
        fun acknowledgePause() { actuallyPlaying = false; listener?.invoke(VlcEvent.PAUSED) }
        fun ready() {
            val previousPauses = pauses
            started(); outputFrame(); listener?.invoke(VlcEvent.CHANGED)
            if (pauses > previousPauses) acknowledgePause()
        }
    }

    @Test fun `remote route accepts native clock without pretending local pictures were rendered`() {
        val driver = Driver(); val player = LibVlcPlayer(driver, "en")
        player.setMediaItem(MediaItem.fromUri("https://media.example/fixture.mp4"))
        player.prepare(); player.play(); driver.started()
        assertEquals(Player.STATE_BUFFERING, player.playbackState)
        assertTrue(player.selectRenderer("fixture-display"))
        assertEquals("Fixture display", player.remoteOutputName)
        assertEquals(0L, player.renderedOutputFrames)
        assertEquals(Player.STATE_READY, player.playbackState)
        player.seekTo(22_000)
        assertEquals(22_000L, driver.position)
        assertEquals(1, driver.plays)
        player.release()
    }

    @Test fun `disconnect preserves current native player clock and pause while requiring fresh local output`() {
        val driver = Driver(); val player = LibVlcPlayer(driver, "en")
        player.setMediaItem(MediaItem.fromUri("https://media.example/fixture.mp4"))
        player.prepare(); player.play(); driver.ready()
        driver.position = 31_000
        assertTrue(player.selectRenderer("fixture-display"))
        player.pause(); driver.acknowledgePause()
        val plays = driver.plays; val pauses = driver.pauses
        assertTrue(player.disconnectRenderer())
        assertNull(player.remoteOutputName)
        assertFalse(player.playWhenReady)
        assertEquals(31_000L, driver.position)
        assertEquals(plays, driver.plays); assertEquals(pauses, driver.pauses)
        assertEquals(Player.STATE_BUFFERING, player.playbackState)
        driver.outputFrame()
        assertEquals(Player.STATE_READY, player.playbackState)
        player.release()
    }

    @Test fun `desktop playback speed reaches VLC and survives a caption reload while paused`() {
        val driver = Driver(); val player = LibVlcPlayer(driver, "en")
        player.setMediaItem(MediaItem.fromUri("https://media.example/fixture.mkv"), 15_000)
        player.prepare(); driver.ready()
        player.setPlaybackSpeed(1.5f)
        assertEquals(1.5f, driver.lastRate)
        assertEquals(1.5f, player.playbackParameters.speed)
        player.adjustSubtitleDelay(500_000)
        driver.position = 23_000
        assertTrue(player.reloadCaptionAppearance())
        assertFalse(player.playWhenReady)
        driver.ready()
        assertEquals(23_000L, player.currentPosition)
        assertEquals(1.5f, driver.lastRate)
        assertEquals(500_000L, driver.subtitleDelayMicros)
        assertTrue(driver.selections.contains(C.TRACK_TYPE_AUDIO to 7))
        player.release()
    }

    @Test fun `explicit retry reopens a ready stalled decoder at its current position`() {
        val driver = Driver()
        val player = LibVlcPlayer(driver, "en")
        try {
            player.setMediaItem(MediaItem.fromUri("https://media.example/fixture.mkv"))
            player.prepare()
            driver.ready()
            driver.position = 42_000L
            player.pause()
            driver.acknowledgePause()
            val opened = driver.openCount

            assertTrue(player.retryCurrentInput())
            assertEquals(opened + 1, driver.openCount)
            assertTrue(player.playWhenReady)
            driver.ready()
            assertTrue(42_000L in driver.seeks)
        } finally { player.release() }
    }

    @Test fun `chapters caption timing and safe diagnostics are exposed without private source details`() {
        val driver = Driver(); val player = LibVlcPlayer(driver, "en")
        player.setMediaItem(MediaItem.fromUri("https://media.example/fixture.mkv")); player.prepare(); driver.ready()
        assertEquals("Arrival", player.chapters()[1].name)
        assertTrue(player.selectChapter(1)); assertEquals(1, driver.chapterSelected)
        assertFalse(player.selectChapter(99))
        assertTrue(player.adjustSubtitleDelay(-500_000)); assertEquals(-500_000L, player.subtitleDelayMicros)
        assertTrue(player.resetSubtitleDelay()); assertEquals(0L, player.subtitleDelayMicros)
        assertEquals(2500L, player.playbackDetails()?.inputKbitPerSecond)
        player.release()
        assertTrue(player.chapters().isEmpty()); assertNull(player.playbackDetails()); assertFalse(player.selectChapter(1))
    }

    @Test fun `restored caption delay survives early refusal until native input becomes ready`() {
        val driver = Driver().apply { acceptDelay = false }; val player = LibVlcPlayer(driver, "en")
        player.setMediaItem(MediaItem.fromUri("https://media.example/fixture.mkv"))
        player.prepare()
        assertTrue(player.restoreSubtitleDelay(1_250_000L))
        assertEquals(0L, driver.subtitleDelayMicros)
        driver.ready()
        assertEquals(0L, driver.subtitleDelayMicros)
        driver.acceptDelay = true
        driver.listener?.invoke(VlcEvent.CHANGED)
        assertEquals(1_250_000L, driver.subtitleDelayMicros)
        player.setMediaItem(MediaItem.fromUri("https://media.example/next-episode.mkv"))
        player.prepare(); driver.ready()
        assertEquals(0L, driver.subtitleDelayMicros)
        player.release()
    }

    @Test fun `prepare while paused seeks resume clock once and does not turn into autoplay`() {
        val driver = Driver(); val player = LibVlcPlayer(driver, "en")
        player.setMediaItem(MediaItem.fromUri("https://media.example/video.mkv"), 15_000)
        player.prepare()
        assertEquals(Player.STATE_BUFFERING, player.playbackState)
        driver.ready()
        assertEquals(listOf(15_000L), driver.seeks)
        assertEquals(15_000L, player.currentPosition)
        assertFalse(player.playWhenReady)
        assertTrue(driver.pauses > 0)
        player.play(); assertTrue(player.playWhenReady)
        player.pause(); assertFalse(player.playWhenReady)
        player.release()
    }

    @Test fun `fresh zero-position open does not seek during initial native playing notification`() {
        val driver = Driver(); val player = LibVlcPlayer(driver, "en")
        player.setMediaItem(MediaItem.fromUri("https://media.example/video.mpd"), 0)
        player.prepare()
        driver.ready()
        assertTrue("Fresh playback must not reset the demux with a redundant zero seek", driver.seeks.isEmpty())
        assertEquals(Player.STATE_READY, player.playbackState)
        assertFalse(player.playWhenReady)
        assertEquals(1, driver.pauses)
        player.release()
    }

    @Test fun `paused prepare silently waits for first output then native pause acknowledgement`() {
        val driver = Driver(); val player = LibVlcPlayer(driver, "en")
        player.setMediaItem(MediaItem.fromUri("https://media.example/progressive.mkv")); player.prepare()
        driver.started()
        assertEquals(Player.STATE_BUFFERING, player.playbackState)
        assertEquals(0, driver.pauses)
        assertEquals(0f, driver.volumes.last())
        driver.outputFrame()
        assertEquals(1, driver.pauses)
        assertTrue(player.nativePausePending)
        assertEquals("Paused READY cannot precede native acknowledgement", Player.STATE_BUFFERING, player.playbackState)
        driver.acknowledgePause()
        assertEquals(Player.STATE_READY, player.playbackState)
        assertFalse(player.playWhenReady)
        assertFalse(player.nativeIsPlaying)
        assertTrue(player.startupOutputReady)
        assertEquals(1f, driver.volumes.last())
        player.release()
    }

    @Test fun `explicit play during pending native startup does not enqueue duplicate play commands`() {
        val driver = Driver(); val player = LibVlcPlayer(driver, "en")
        player.setMediaItem(MediaItem.fromUri("https://media.example/progressive.mkv")); player.prepare()
        assertTrue(player.nativePlayPending)
        player.play()
        assertEquals(1, driver.plays)
        driver.started(); driver.outputFrame()
        assertFalse(player.nativePlayPending)
        assertTrue(player.isPlaying)
        assertEquals(0, driver.pauses)
        player.release()
    }

    @Test fun `late buffering cannot demote acknowledged paused ready or request repeated pauses`() {
        val driver = Driver(); val player = LibVlcPlayer(driver, "en")
        player.setMediaItem(MediaItem.fromUri("https://media.example/progressive.mkv")); player.prepare(); driver.ready()
        assertEquals(Player.STATE_READY, player.playbackState)
        val pauses = driver.pauses
        driver.buffering = true; driver.listener?.invoke(VlcEvent.BUFFERING)
        assertEquals(Player.STATE_READY, player.playbackState)
        assertFalse(player.isPlaying)
        assertEquals(pauses, driver.pauses)
        player.release()
    }

    @Test fun `initial Vout alone cannot expose first frame but prepared target handoff can release its shutter`() {
        val driver = Driver(); val player = LibVlcPlayer(driver, "en")
        var notifications = 0
        player.addListener(object : Player.Listener { override fun onRenderedFirstFrame() { notifications++ } })
        player.setMediaItem(MediaItem.fromUri("https://media.example/progressive.mkv")); player.prepare()
        driver.listener?.invoke(VlcEvent.FIRST_FRAME)
        assertEquals(0, notifications)
        driver.ready()
        assertTrue(notifications > 0)
        val first = notifications
        val plays = driver.plays
        player.setVideoSurfaceView(SurfaceView(RuntimeEnvironment.getApplication()))
        driver.listener?.invoke(VlcEvent.FIRST_FRAME)
        assertTrue("A new prepared target must not remain behind PlayerView's shutter", notifications > first)
        assertFalse(player.playWhenReady)
        assertEquals(plays, driver.plays)
        player.release()
    }

    @Test fun `changing the selected audio track cannot close the shutter over active native video`() {
        val driver = Driver()
        val player = LibVlcPlayer(driver, "en")
        val view = PlayerView(RuntimeEnvironment.getApplication()).apply {
            useController = false
            this.player = player
        }
        val shutter = view.findViewById<View>(androidx.media3.ui.R.id.exo_shutter)
        val english = driver.trackList.first()
        val french = english.copy(id = 9, format = english.format.buildUpon().setLanguage("fr").build(), selected = false)
        driver.trackList = driver.trackList + french
        player.setMediaItem(MediaItem.fromUri("https://media.example/video.mkv"))
        player.prepare()
        player.play()
        assertFalse(player.currentTracks.isTypeSelected(C.TRACK_TYPE_VIDEO))
        assertEquals(View.VISIBLE, shutter.visibility)

        driver.nativeVideoTrack = 0
        driver.ready()
        assertTrue(player.currentTracks.isTypeSelected(C.TRACK_TYPE_VIDEO))
        assertEquals(View.INVISIBLE, shutter.visibility)

        driver.trackList = driver.trackList.map {
            when (it.id) {
                english.id -> it.copy(selected = false)
                french.id -> it.copy(selected = true)
                else -> it
            }
        }
        driver.listener?.invoke(VlcEvent.CHANGED)
        assertTrue(player.currentTracks.groups.any { it.type == C.TRACK_TYPE_AUDIO && it.isSelected &&
            it.getTrackFormat(0).language == "fr" })
        assertEquals(View.INVISIBLE, shutter.visibility)
        view.player = null
        player.release()
    }

    @Test fun `play crossed with queued pause resumes once after its acknowledgement without self play loop`() {
        val driver = Driver(); val player = LibVlcPlayer(driver, "en")
        player.setMediaItem(MediaItem.fromUri("https://media.example/progressive.mkv")); player.prepare()
        driver.started(); driver.outputFrame()
        assertEquals(1, driver.pauses)
        val plays = driver.plays
        player.play()
        assertEquals("Wait for queued pause before issuing crossed Play", plays, driver.plays)
        driver.acknowledgePause()
        assertEquals(plays + 1, driver.plays)
        assertEquals(Player.STATE_BUFFERING, player.playbackState)
        driver.started()
        assertTrue(player.isPlaying)
        driver.acknowledgePause() // Unsolicited native/system pause must not start a retry loop.
        assertFalse(player.playWhenReady)
        assertEquals(plays + 1, driver.plays)
        player.release()
    }

    @Test fun `newer pause cancels a play waiting for the previous pause acknowledgement`() {
        val driver = Driver(); val player = LibVlcPlayer(driver, "en")
        player.setMediaItem(MediaItem.fromUri("https://media.example/progressive.mkv")); player.prepare()
        driver.started(); driver.outputFrame()
        val plays = driver.plays
        player.play(); player.pause(); driver.acknowledgePause()
        assertEquals(plays, driver.plays)
        assertFalse(player.playWhenReady)
        assertEquals(Player.STATE_READY, player.playbackState)
        player.release()
    }

    @Test fun `pause requested before queued play starts is honored on its eventual native playing event`() {
        val driver = Driver(); val player = LibVlcPlayer(driver, "en")
        player.setMediaItem(MediaItem.fromUri("https://media.example/progressive.mkv")); player.prepare(); driver.ready()
        val pauses = driver.pauses
        player.play(); player.pause()
        assertEquals(pauses, driver.pauses) // Native is still paused; no redundant Pause command.
        driver.started()
        assertEquals(pauses + 1, driver.pauses)
        driver.acknowledgePause()
        assertFalse(player.playWhenReady)
        assertEquals(Player.STATE_READY, player.playbackState)
        player.release()
    }

    @Test fun `startup observation is bounded without retrying play and later native output can still finish`() {
        val driver = Driver(); val player = LibVlcPlayer(driver, "en")
        player.setMediaItem(MediaItem.fromUri("https://media.example/progressive.mkv")); player.prepare(); driver.started()
        val plays = driver.plays
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(16))
        assertEquals(plays, driver.plays)
        assertEquals(0, driver.pauses)
        assertEquals(Player.STATE_BUFFERING, player.playbackState)
        driver.outputFrame(); driver.acknowledgePause()
        assertEquals(Player.STATE_READY, player.playbackState)
        player.release()
    }

    @Test fun `bounded startup observation detects displayed picture without a new time event and stop cancels it`() {
        val driver = Driver(); val player = LibVlcPlayer(driver, "en")
        player.setMediaItem(MediaItem.fromUri("https://media.example/progressive.mkv")); player.prepare(); driver.started()
        driver.renderedFrames = 1 // The native stats update can precede its next TimeChanged event.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(60))
        assertEquals(1, driver.pauses)
        driver.acknowledgePause()
        assertEquals(Player.STATE_READY, player.playbackState)
        player.stop()
        val plays = driver.plays
        driver.started(); driver.outputFrame()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(16))
        assertEquals(Player.STATE_IDLE, player.playbackState)
        assertEquals(plays, driver.plays)
        player.release()
    }

    @Test fun `switching views keeps player and clock while stale old view clear cannot detach new output`() {
        val driver = Driver(); val player = LibVlcPlayer(driver, "en")
        player.setMediaItem(MediaItem.fromUri("https://media.example/video.mkv"), 9_000)
        player.prepare(); driver.ready()
        val app = RuntimeEnvironment.getApplication()
        val fullscreen = SurfaceView(app); val mini = SurfaceView(app)
        player.setVideoSurfaceView(fullscreen)
        assertSame(fullscreen, driver.attached)
        player.setVideoSurfaceView(mini)
        player.clearVideoSurfaceView(fullscreen)
        assertSame(mini, driver.attached)
        assertEquals(9_000L, player.currentPosition)
        player.clearVideoSurfaceView(mini)
        assertNull(driver.attached)
        player.release()
    }

    @Test fun `initial VLC playback waits for its local output and starts once on readiness`() {
        val driver = Driver().apply { surfacesReady = false }
        val player = LibVlcPlayer(driver, "en")
        player.setMediaItem(MediaItem.fromUri("content://fixtures/video/1"))
        player.prepare(); player.play()
        assertEquals(Player.STATE_BUFFERING, player.playbackState)
        assertEquals(0, driver.plays)
        driver.listener?.invoke(VlcEvent.OUTPUT_READY)
        assertEquals(0, driver.plays)

        driver.surfacesReady = true
        driver.listener?.invoke(VlcEvent.OUTPUT_READY)
        driver.listener?.invoke(VlcEvent.OUTPUT_READY)
        assertEquals(1, driver.plays)
        driver.ready()
        assertEquals(Player.STATE_READY, player.playbackState)
        player.release()
    }

    @Test fun `a late surface event cannot start VLC after stop`() {
        val driver = Driver().apply { surfacesReady = false }
        val player = LibVlcPlayer(driver, "en")
        player.setMediaItem(MediaItem.fromUri("https://media.example/fixture.mkv"))
        player.prepare(); player.stop()
        driver.surfacesReady = true
        driver.listener?.invoke(VlcEvent.OUTPUT_READY)
        assertEquals(0, driver.plays)
        assertEquals(Player.STATE_IDLE, player.playbackState)
        player.release()
    }

    @Test fun `a paused resume waits for the surface and decodes its first picture silently`() {
        val driver = Driver().apply { surfacesReady = false }
        val player = LibVlcPlayer(driver, "en")
        player.setMediaItem(MediaItem.fromUri("https://media.example/fixture.mkv"), 9_000)
        player.prepare()
        assertEquals(0f, driver.volumes.last())
        assertEquals(0, driver.plays)
        driver.surfacesReady = true
        driver.listener?.invoke(VlcEvent.OUTPUT_READY)
        assertEquals(1, driver.plays)
        assertFalse(player.playWhenReady)
        driver.ready(); driver.outputFrame(); driver.acknowledgePause()
        assertEquals(9_000L, player.currentPosition)
        assertEquals(1, driver.pauses)
        assertEquals(Player.STATE_READY, player.playbackState)
        player.release()
    }

    @Test fun `casting can start while local VLC output is still waiting`() {
        val driver = Driver().apply { surfacesReady = false }
        val player = LibVlcPlayer(driver, "en")
        player.setMediaItem(MediaItem.fromUri("https://media.example/fixture.mkv"))
        player.prepare(); player.play()
        assertEquals(0, driver.plays)
        assertTrue(player.selectRenderer("fixture-display"))
        assertEquals(1, driver.plays)
        driver.started()
        assertEquals(Player.STATE_READY, player.playbackState)
        assertEquals(0L, player.renderedOutputFrames)
        player.release()
    }

    @Test fun `preparing an active VLC input again does not gate later handoff resume`() {
        val driver = Driver()
        val player = LibVlcPlayer(driver, "en")
        player.setMediaItem(MediaItem.fromUri("https://media.example/fixture.mkv"))
        player.prepare(); player.play(); driver.ready()
        assertEquals(1, driver.plays)
        player.prepare(); driver.outputFrame()
        player.pause(); driver.acknowledgePause()
        driver.surfacesReady = false
        player.play()
        assertEquals(2, driver.plays)
        player.release()
    }

    @Test fun `stopped stream picture counts cannot complete a new VLC start`() {
        val driver = Driver()
        val player = LibVlcPlayer(driver, "en")
        player.setMediaItem(MediaItem.fromUri("https://media.example/fixture.mkv"))
        player.prepare(); player.play(); driver.ready()
        driver.renderedFrames = 30
        player.stop()
        driver.actuallyPlaying = false
        driver.surfacesReady = false
        player.prepare()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(60))
        assertEquals(Player.STATE_BUFFERING, player.playbackState)
        assertEquals(1, driver.plays)

        driver.surfacesReady = true
        driver.listener?.invoke(VlcEvent.OUTPUT_READY)
        driver.started()
        assertEquals(2, driver.plays)
        assertEquals(Player.STATE_BUFFERING, player.playbackState)
        assertEquals(0, driver.pauses)
        driver.renderedFrames = 0
        driver.outputFrame(); driver.acknowledgePause()
        assertEquals(Player.STATE_READY, player.playbackState)
        player.release()
    }

    @Test fun `a stalled local video handoff refreshes once at the current playback position`() {
        val driver = Driver().apply { nativeVideoTrack = 0 }
        val player = startHandoff(driver, "content://fixtures/video/1")
        driver.position = 7_800
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(600))
        assertEquals(listOf(7_800L), driver.seeks)
        assertTrue(player.playWhenReady)
        assertEquals(1, driver.plays)
        assertEquals(0, driver.pauses)
        driver.listener?.invoke(VlcEvent.OUTPUT_READY)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        assertEquals(listOf(7_800L), driver.seeks)
        player.release()
    }

    @Test fun `a retained VLC output does not seek while switching the display view`() {
        val driver = Driver().apply {
            nativeVideoTrack = 0
            retainsVideoOutput = true
        }
        val player = startHandoff(driver, "content://fixtures/video/1")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(600))
        assertTrue(driver.seeks.isEmpty())
        assertEquals(1, driver.plays)
        assertEquals(7_290L, player.currentPosition)
        player.release()
    }

    @Test fun `handoff refresh yields to a new picture or an explicit seek`() {
        val pictured = Driver().apply { nativeVideoTrack = 0 }
        val picturedPlayer = startHandoff(pictured, "https://media.example/fixture.mkv")
        repeat(3) { pictured.outputFrame() }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(600))
        assertTrue(pictured.seeks.isEmpty())
        picturedPlayer.release()

        // A frame or two left over from the old output does not count as the picture coming back.
        val stray = Driver().apply { nativeVideoTrack = 0 }
        val strayPlayer = startHandoff(stray, "https://media.example/fixture.mkv")
        stray.outputFrame()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(600))
        assertEquals(listOf(7_290L), stray.seeks)
        strayPlayer.release()

        val seeking = Driver().apply { nativeVideoTrack = 0 }
        val seekingPlayer = startHandoff(seeking, "https://media.example/fixture.mkv")
        seekingPlayer.seekTo(22_000)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(600))
        assertEquals(listOf(22_000L), seeking.seeks)
        seekingPlayer.release()
    }

    @Test fun `handoff recovers a debrid file link that has no extension`() {
        val driver = Driver().apply { nativeVideoTrack = 0 }
        val player = startHandoff(driver, "https://cdn.example/dld/4f2c9a?token=abc")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(600))
        assertEquals(listOf(7_290L), driver.seeks)
        player.release()
    }

    @Test fun `handoff waits for the restarted video track before its recovery seek`() {
        val driver = Driver().apply { nativeVideoTrack = 0 }
        val player = startHandoff(driver, "https://cdn.example/dld/4f2c9a")
        driver.nativeVideoTrack = -1
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(600))
        assertTrue(driver.seeks.isEmpty())
        driver.nativeVideoTrack = 0
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
        assertEquals(listOf(7_290L), driver.seeks)
        player.release()
    }

    @Test fun `handoff does not seek a live stream, a manifest or a paused player`() {
        val live = Driver().apply { nativeVideoTrack = 0; duration = 0 }
        val livePlayer = startHandoff(live, "https://media.example/live")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(600))
        assertTrue(live.seeks.isEmpty())
        livePlayer.release()

        val manifest = Driver().apply { nativeVideoTrack = 0 }
        val manifestPlayer = startHandoff(manifest, "https://media.example/show/master.m3u8")
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(600))
        assertTrue(manifest.seeks.isEmpty())
        manifestPlayer.release()

        val paused = Driver().apply { nativeVideoTrack = 0 }
        val pausedPlayer = startHandoff(paused, "content://fixtures/video/1")
        pausedPlayer.pause()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(600))
        assertTrue(paused.seeks.isEmpty())
        pausedPlayer.release()
    }

    @Test fun `audio focus loss cancels a handoff refresh even after playback resumes`() {
        val driver = Driver().apply { nativeVideoTrack = 0 }
        val player = startHandoff(driver, "content://fixtures/video/1")
        driver.listener?.invoke(VlcEvent.FOCUS_LOSS)
        driver.acknowledgePause()
        player.play()
        driver.started()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(600))
        assertTrue(player.playWhenReady)
        assertTrue(driver.seeks.isEmpty())
        player.release()
    }

    private fun startGuarded(driver: Driver): LibVlcPlayer {
        driver.nativeVideoTrack = 0
        driver.trackList = listOf(VlcTrack(42, C.TRACK_TYPE_TEXT,
            Format.Builder().setSampleMimeType("text/x-ssa").setLanguage("en").build(), true))
        val player = LibVlcPlayer(driver, "en")
        player.setVideoSurfaceView(SurfaceView(RuntimeEnvironment.getApplication()))
        player.setMediaItem(MediaItem.fromUri("https://cdn.example/dld/4f2c9a"))
        player.prepare(); player.play(); driver.ready()
        return player
    }

    private fun showPictures(driver: Driver, perSecond: Long, seconds: Int) = repeat(seconds) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_000))
        driver.renderedFrames += perSecond
    }

    @Test fun `subtitles that starve the picture at a raised speed pause, and return at normal speed`() {
        val driver = Driver()
        val player = startGuarded(driver)
        player.setPlaybackSpeed(1.75f)
        showPictures(driver, perSecond = 8, seconds = 5) // 1.75x of 24 fps needs 42 a second
        assertTrue(player.subtitlesPausedForSpeed)
        assertEquals(C.TRACK_TYPE_TEXT to -1, driver.selections.last())
        assertEquals(true, player.takeSpeedSubtitleNotice())
        assertEquals(null, player.takeSpeedSubtitleNotice())
        player.setPlaybackSpeed(1f)
        assertFalse(player.subtitlesPausedForSpeed)
        assertEquals(C.TRACK_TYPE_TEXT to 42, driver.selections.last())
        assertEquals(false, player.takeSpeedSubtitleNotice())
        player.release()
    }

    @Test fun `a picture that keeps up at a raised speed keeps its subtitles`() {
        val driver = Driver()
        val player = startGuarded(driver)
        player.setPlaybackSpeed(2f)
        showPictures(driver, perSecond = 47, seconds = 6)
        assertFalse(player.subtitlesPausedForSpeed)
        assertTrue(driver.selections.none { it == C.TRACK_TYPE_TEXT to -1 })
        player.release()
    }

    @Test fun `subtitles come back when the picture stays starved without them`() {
        val driver = Driver()
        val player = startGuarded(driver)
        player.setPlaybackSpeed(1.75f)
        showPictures(driver, perSecond = 8, seconds = 5)
        assertTrue(player.subtitlesPausedForSpeed)
        showPictures(driver, perSecond = 8, seconds = 4) // not the subtitles: the decoder itself is slow
        assertFalse(player.subtitlesPausedForSpeed)
        assertEquals(C.TRACK_TYPE_TEXT to 42, driver.selections.last())
        player.release()
    }

    private fun startHandoff(driver: Driver, uri: String): LibVlcPlayer {
        val player = LibVlcPlayer(driver, "en")
        val app = RuntimeEnvironment.getApplication()
        player.setVideoSurfaceView(SurfaceView(app))
        player.setMediaItem(MediaItem.fromUri(uri))
        player.prepare(); player.play(); driver.ready()
        driver.position = 7_290
        player.setVideoSurfaceView(SurfaceView(app))
        driver.listener?.invoke(VlcEvent.OUTPUT_READY)
        return player
    }

    @Test fun `text track override targets native id and subtitle off leaves audio active`() {
        val driver = Driver(); val player = LibVlcPlayer(driver, "es")
        player.setMediaItem(MediaItem.fromUri("https://media.example/video.mkv"))
        player.prepare(); driver.ready()
        val choices = PlayerTrackOptions.choices(player.currentTracks, player.trackSelectionParameters, C.TRACK_TYPE_TEXT)
        val spanish = choices.single { it.kind == TrackChoiceKind.TRACK }
        player.trackSelectionParameters = PlayerTrackOptions.apply(player.trackSelectionParameters, spanish)
        assertTrue(driver.selections.contains(C.TRACK_TYPE_TEXT to 42))
        val off = PlayerTrackOptions.choices(player.currentTracks, player.trackSelectionParameters, C.TRACK_TYPE_TEXT)
            .single { it.kind == TrackChoiceKind.OFF }
        player.trackSelectionParameters = PlayerTrackOptions.apply(player.trackSelectionParameters, off)
        assertTrue(driver.selections.contains(C.TRACK_TYPE_TEXT to -1))
        assertFalse(driver.selections.contains(C.TRACK_TYPE_AUDIO to -1))
        assertTrue(player.addSubtitle(Uri.parse("file:///private/new.srt")))
        assertFalse(C.TRACK_TYPE_TEXT in player.trackSelectionParameters.disabledTrackTypes)
        player.release()
    }

    @Test fun `native error and end have distinct states and release ignores late callbacks`() {
        val driver = Driver(); val player = LibVlcPlayer(driver, "en")
        player.setMediaItem(MediaItem.fromUri("https://media.example/video.mkv")); player.prepare(); player.play(); driver.ready()
        driver.listener?.invoke(VlcEvent.ENDED)
        assertEquals(Player.STATE_ENDED, player.playbackState)
        driver.listener?.invoke(VlcEvent.ERROR)
        assertNotNull(player.playerError)
        assertEquals(Player.STATE_IDLE, player.playbackState)
        assertFalse(player.playWhenReady)
        driver.listener?.invoke(VlcEvent.PAUSED)
        assertEquals(Player.STATE_IDLE, player.playbackState)
        assertNotNull(player.playerError)
        val late = driver.listener
        player.release()
        late?.invoke(VlcEvent.READY)
        assertTrue(driver.released); assertNull(driver.listener)
    }

    @Test fun `a denied local document stays idle and can be opened on retry`() {
        val denied = VlcDocumentOpenException(PlaybackException.ERROR_CODE_IO_NO_PERMISSION)
        val driver = Driver().apply { openFailure = denied }
        val player = LibVlcPlayer(driver, "en")
        player.setMediaItem(MediaItem.fromUri("content://fixture/videos/3"), 2_000)
        player.play()
        assertSame(denied, player.playerError)
        assertEquals(Player.STATE_IDLE, player.playbackState)
        assertFalse(player.playWhenReady)
        assertEquals(0, driver.plays)
        driver.listener?.invoke(VlcEvent.READY)
        assertSame(denied, player.playerError)

        driver.openFailure = null
        player.prepare(); player.play(); driver.ready()
        assertEquals(2, driver.openCount)
        assertNull(player.playerError)
        assertEquals(Player.STATE_READY, player.playbackState)
        assertEquals(2_000L, player.currentPosition)
        player.release()
    }

    @Test fun `preparing after stop reopens a local document and retains normal stream setup`() {
        val driver = Driver()
        val player = LibVlcPlayer(driver, "en")
        player.setMediaItem(MediaItem.fromUri("content://fixture/videos/3"))
        player.prepare(); player.stop(); player.prepare()
        assertEquals(2, driver.openCount)
        player.setMediaItem(MediaItem.fromUri("https://media.example/video.mkv"))
        player.prepare(); player.stop(); player.prepare()
        assertEquals(3, driver.openCount)
        player.release()
    }

    @Test fun `explicit Automatic remains available after subtitle Off and retains preferred language`() {
        val driver = Driver(); val player = LibVlcPlayer(driver, "es")
        player.setMediaItem(MediaItem.fromUri("https://media.example/video.mkv")); player.prepare(); driver.ready()
        val off = PlayerTrackOptions.choices(player.currentTracks, player.trackSelectionParameters, C.TRACK_TYPE_TEXT)
            .single { it.kind == TrackChoiceKind.OFF }
        player.trackSelectionParameters = PlayerTrackOptions.apply(player.trackSelectionParameters, off)
        assertTrue(driver.selections.contains(C.TRACK_TYPE_TEXT to -1))
        val automatic = PlayerTrackOptions.choices(player.currentTracks, player.trackSelectionParameters, C.TRACK_TYPE_TEXT)
            .single { it.kind == TrackChoiceKind.AUTOMATIC }
        player.trackSelectionParameters = PlayerTrackOptions.apply(player.trackSelectionParameters, automatic)
        assertFalse(C.TRACK_TYPE_TEXT in player.trackSelectionParameters.disabledTrackTypes)
        assertTrue(driver.automaticSelections.contains(C.TRACK_TYPE_TEXT to "es"))
        player.release()
    }

    @Test fun `audio focus loss pauses VLC and updates shared control state`() {
        val driver = Driver(); val player = LibVlcPlayer(driver, "en")
        player.setMediaItem(MediaItem.fromUri("https://media.example/video.mkv")); player.prepare(); player.play(); driver.ready()
        driver.listener?.invoke(VlcEvent.FOCUS_LOSS)
        assertFalse(player.playWhenReady)
        assertTrue(driver.pauses > 0)
        player.release()
    }
}
