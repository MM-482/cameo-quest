package dev.pov.tv

import android.app.Activity
import android.net.Uri
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.ui.DefaultTimeBar
import dev.pov.tv.data.PlaybackIdentity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w960dp-h540dp-land-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
class CameoPlayerOverlayTest {
    @Test fun `Up Next does not steal player focus and exposes separate actions`() = withHost { host ->
        val transport = Button(host.context).apply {
            text = "Play"
            isFocusableInTouchMode = true
        }
        host.addView(transport, FrameLayout.LayoutParams(160, 48, Gravity.BOTTOM))
        val next = PlaybackIdentity("tt1234567", "series", "Series fixture", 3, 4)
        val card = CameoPlayerUpNext(host, television = true)
        var stayed = 0
        var sourcesOpened = 0
        fun suggest() = card.show(next,
            onContinue = { sourcesOpened++; card.hide() },
            onStay = { stayed++; card.hide() },
        )
        layout(host)
        assertTrue(transport.requestFocus())
        suggest()
        layout(host)
        assertSame("A suggestion does not grab focus", transport, host.findFocus())
        assertEquals(0, sourcesOpened)
        assertTrue(card.focus())
        assertEquals("Choose sources", (host.findFocus() as TextView).text.toString())
        assertTrue(card.moveFocus(left = false))
        val stay = host.findFocus() as TextView
        assertEquals("Keep watching", stay.text.toString())
        assertTrue(stay.performClick())
        assertFalse(card.showing)
        assertFalse(card.hasFocus)
        assertEquals(1, stayed)
        assertEquals(0, sourcesOpened)

        suggest()
        layout(host)
        assertTrue(card.focus())
        assertTrue(host.findFocus().performClick())
        assertFalse(card.showing)
        assertEquals(1, sourcesOpened)
        assertEquals(1, stayed)
    }

    @Test fun `remote scrubbing displays a moving time label and clears it when the gesture ends`() = withHost { host ->
        val bar = DefaultTimeBar(host.context)
        host.addView(bar, FrameLayout.LayoutParams(-1, 48, Gravity.BOTTOM))
        val timeline = CameoPlayerTimeline(host, bar) { millis -> (millis / 1_000L).toString() + "s" }
        val remote = object : SimpleBasePlayer(Looper.getMainLooper()) {
            override fun getState(): State = State.Builder()
                .setAvailableCommands(Player.Commands.Builder().addAll(Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
                    Player.COMMAND_GET_TIMELINE).build())
                .setPlaylist(listOf(MediaItemData.Builder("remote-fixture")
                    .setMediaItem(MediaItem.fromUri("https://video.example.invalid/fixture.mkv"))
                    .setDurationUs(120_000_000).build()))
                .setPlaybackState(Player.STATE_READY)
                .build()
        }
        try {
            layout(host)
            timeline.update(remote, protected = false)
            timeline.onScrubStart(bar, 20_000L)
            val preview = host.findViewWithTag<LinearLayout>("cameo_player_seek_preview")
            assertTrue(preview.isShown)
            assertEquals(View.GONE, preview.getChildAt(0).visibility)
            assertEquals("20s", (preview.getChildAt(1) as TextView).text.toString())
            layout(host)
            val left = preview.left

            timeline.onScrubMove(bar, 110_000L)
            assertEquals("110s", (preview.getChildAt(1) as TextView).text.toString())
            layout(host)
            assertTrue(preview.left > left)
            assertTrue(preview.right <= host.width)
            timeline.onScrubStop(bar, 110_000L, canceled = true)
            assertEquals(View.GONE, preview.visibility)
        } finally {
            timeline.release()
        }
        assertNull(host.findViewWithTag<View>("cameo_player_seek_preview"))
    }

    @Test fun `preview source admission only accepts device files and known local providers`() {
        for (value in listOf("file:///data/user/0/dev.pov.tv/cache/fixture.mp4",
            "content://media/external/video/media/42", "content://media/ABCD-7412/file/42",
            "content://com.android.externalstorage.documents/document/primary%3AMovies%2Ffixture.mp4")) {
            assertTrue(value, CameoLocalPreviewFrames.allowsSource(Uri.parse(value)))
        }
        for (value in listOf("https://video.example.invalid/fixture.mkv", "http://127.0.0.1:18765/test.mp4",
            "file://networkhost/shared/fixture.mp4", "file:relative.mp4",
            "content://media/picker/video/42", "content://external.example.invalid/document/42")) {
            assertFalse(value, CameoLocalPreviewFrames.allowsSource(Uri.parse(value)))
        }
    }

    @Test fun `a protected local source keeps its seekable scene times without preview decoding`() = withHost { host ->
        val bar = DefaultTimeBar(host.context)
        host.addView(bar, FrameLayout.LayoutParams(-1, 48, Gravity.BOTTOM))
        val timeline = CameoPlayerTimeline(host, bar) { (it / 1_000L).toString() }
        val local = object : SimpleBasePlayer(Looper.getMainLooper()) {
            override fun getState(): State = State.Builder()
                .setAvailableCommands(Player.Commands.Builder().addAll(Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
                    Player.COMMAND_GET_TIMELINE, Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM).build())
                .setPlaylist(listOf(MediaItemData.Builder("local-fixture")
                    .setMediaItem(MediaItem.fromUri("file:///fixture.mp4"))
                    .setDurationUs(120_000_000).setIsSeekable(true).build()))
                .setPlaybackState(Player.STATE_READY)
                .build()
        }
        try {
            timeline.update(local, protected = false)
            assertTrue(timeline.canReadSceneFrames(local))
            timeline.update(local, protected = true)
            assertFalse(timeline.canReadSceneFrames(local))
            assertTrue(timeline.sceneChoices(local).any { it.time == 10_000L })
        } finally {
            timeline.release()
            local.release()
        }
    }

    @Test fun `opening artwork can only be taken by its single launch`() {
        val bitmap = android.graphics.Bitmap.createBitmap(32, 18, android.graphics.Bitmap.Config.ARGB_8888)
        val seed = CameoPlaybackArtwork.Seed(bitmap, android.graphics.RectF(.05f, .15f, .95f, .57f))
        try {
            val token = CameoPlaybackArtwork.offer(seed)
            assertNull(CameoPlaybackArtwork.take("another launch"))
            assertSame(seed, CameoPlaybackArtwork.take(token))
            assertNull(CameoPlaybackArtwork.take(token))
        } finally { bitmap.recycle() }
    }

    @Test fun `opening cover retires only after the active player renders on the owned output`() = withHost { host ->
        val view = androidx.media3.ui.PlayerView(host.context)
        host.addView(view, FrameLayout.LayoutParams(-1, -1))
        var owned = false
        val opening = CameoPlaybackOpening(view) { owned }
        val player = object : SimpleBasePlayer(Looper.getMainLooper()) {
            private var producedFrame = false
            fun render() { producedFrame = true; invalidateState() }
            override fun getState(): State = State.Builder()
                .setNewlyRenderedFirstFrame(producedFrame.also { producedFrame = false })
                .build()
        }
        try {
            layout(host)
            view.player = player
            opening.begin("Exact artwork fixture", "", player)
            val cover = view.findViewWithTag<View>("cameo_playback_opening")
            assertTrue(cover.isShown)
            player.render()
            org.robolectric.Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(300))
            assertTrue("An unowned picture cannot retire this cover", cover.isShown)
            owned = true
            opening.update(player)
            assertTrue("Owning an empty output is insufficient", cover.isShown)
            player.render()
            org.robolectric.Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(500))
            assertEquals(View.GONE, cover.visibility)
        } finally {
            opening.release()
            view.player = null
        }
    }

    private fun withHost(test: (FrameLayout) -> Unit) {
        val owner = Robolectric.buildActivity(Activity::class.java).setup().visible()
        val host = FrameLayout(owner.get())
        owner.get().setContentView(host)
        try { test(host) } finally { owner.pause().stop().destroy() }
    }

    private fun layout(host: FrameLayout) {
        host.measure(View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(540, View.MeasureSpec.EXACTLY))
        host.layout(0, 0, 960, 540)
    }
}
