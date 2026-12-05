package dev.pov.tv

import android.app.Activity
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Looper
import android.os.SystemClock
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageButton
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.text.Cue
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerControlView
import androidx.media3.ui.PlayerView
import androidx.media3.ui.DefaultTimeBar
import androidx.media3.ui.SubtitleView
import androidx.media3.ui.TimeBar
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.util.ReflectionHelpers
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w960dp-h540dp-land-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
class PlayerControlVisibilityTest {
    private val chromeIds = listOf(androidx.media3.ui.R.id.exo_progress, androidx.media3.ui.R.id.exo_play_pause,
        androidx.media3.ui.R.id.exo_rew, androidx.media3.ui.R.id.exo_ffwd, R.id.pov_audio,
        R.id.pov_subtitles, R.id.pov_boost, R.id.pov_browse, R.id.pov_more, R.id.pov_stop, R.id.pov_loading_spinner, R.id.pov_player_sections)

    @Test fun `native tap after expired idle deadline reveals controls for the full timeout`() = withPlayingView { view, binding ->
        binding.show()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_001))
        assertFalse(view.isControllerFullyVisible)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(10))
        var revealedAt = -1L
        val controller = view.findViewById<PlayerControlView>(androidx.media3.ui.R.id.exo_controller)
        val revealObserver = PlayerControlView.VisibilityListener { visibility ->
            if (visibility == View.VISIBLE) revealedAt = SystemClock.elapsedRealtime()
        }
        controller.addVisibilityListener(revealObserver)
        // Exercise PlayerView's native touch-to-click reveal, without calling binding.show
        // or the Activity observer that could conceal an expired visibility-listener timer.
        try {
            touch(view, MotionEvent.ACTION_DOWN, 480f, 100f)
            touch(view, MotionEvent.ACTION_UP, 480f, 100f)
            assertTrue(view.isControllerFullyVisible)
            assertTrue("The real native controller must report a new reveal", revealedAt >= 0L)
            idleUntil(revealedAt + 999L)
            assertTrue("A fresh native reveal must not reuse the old expired app deadline", view.isControllerFullyVisible)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(2))
            assertFalse("Revealed controls must still hide after their full idle timeout", view.isControllerFullyVisible)
        } finally { controller.removeVisibilityListener(revealObserver) }
    }

    @Test fun `glass dock keeps the video surface and existing controls in the same controller`() {
        lateinit var originalSurface: View
        var resizeMode = 0
        withPlayingView(beforeBinding = { view ->
            originalSurface = requireNotNull(view.videoSurfaceView)
            resizeMode = view.resizeMode
            CameoGlassPlayerChrome(view.context, CameoDesign.MIDNIGHT_PREMIERE).dock(view)
        }) { view, _ ->
            assertSame(originalSurface, view.videoSurfaceView)
            assertEquals(resizeMode, view.resizeMode)
            val strip = view.findViewById<android.widget.LinearLayout>(R.id.pov_bottom_scrim)
            val play = view.findViewById<View>(androidx.media3.ui.R.id.exo_play_pause)
            val actions = view.findViewById<View>(R.id.pov_player_actions)
            val rowHeights = (0 until strip.childCount).map { strip.getChildAt(it).height }
            val expectedHeight = maxOf(strip.minimumHeight, strip.paddingTop + rowHeights.sum() + strip.paddingBottom)
            assertEquals("Dock rows must fit with their padding", expectedHeight, strip.height)
            assertTrue("Expected a compact 1× dock, got ${strip.height}px with rows $rowHeights", (strip.height - view.findViewById<View>(R.id.pov_player_sections).height) in 106..135)
            assertEquals(28, view.findViewById<View>(androidx.media3.ui.R.id.exo_progress).height)
            assertEquals(14f, view.findViewById<android.widget.TextView>(R.id.pov_playback_title).textSize, 0.01f)
            assertEquals(48, play.height)
            assertEquals(48, play.width)
            val stripBounds = Rect()
            val playBounds = Rect()
            assertTrue(strip.getGlobalVisibleRect(stripBounds))
            assertEquals(548, stripBounds.width())
            assertEquals(480, stripBounds.centerX())
            assertTrue(play.getGlobalVisibleRect(playBounds))
            assertEquals(48, playBounds.height())
            assertTrue(playBounds.bottom <= stripBounds.bottom - strip.paddingBottom)
            assertEquals(actions.height, (actions.parent as View).height)
            val chrome = CameoGlassPlayerChrome(view.context, CameoDesign.MIDNIGHT_PREMIERE)
            val disc = chrome.button(primary = true, focused = false) as InsetDrawable
            disc.setBounds(0, 0, play.width, play.height)
            assertEquals(Rect(10, 10, 38, 38), requireNotNull(disc.drawable).bounds)

            val focused = chrome.button(primary = true, focused = true) as LayerDrawable
            focused.setBounds(0, 0, play.width, play.height)
            fun paintedBounds(layer: Drawable) =
                if (layer is InsetDrawable) requireNotNull(layer.drawable).bounds else layer.bounds
            assertEquals(2, focused.numberOfLayers)
            assertEquals(Rect(10, 10, 38, 38), paintedBounds(focused.getDrawable(0)))
            assertEquals(Rect(5, 5, 43, 43), paintedBounds(focused.getDrawable(1)))
            for (id in chromeIds) {
                var parent = view.findViewById<View>(id).parent
                while (parent is View && parent !== strip) parent = parent.parent
                assertSame("Control outside the themed dock: $id", strip, parent)
            }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_001))
            assertFalse(view.isControllerFullyVisible)
            chromeIds.forEach { assertFalse(rendered(view.findViewById(it))) }
        }
    }

    @Test fun `phone dock fits its nine labelled targets when the window narrows and widens`() {
        lateinit var chrome: CameoGlassPlayerChrome
        withPlayingView(beforeBinding = { view ->
            chrome = CameoGlassPlayerChrome(view.context, CameoDesign.DEEP_CURRENT).also { it.dock(view) }
        }) { view, _ ->
            val strip = view.findViewById<View>(R.id.pov_bottom_scrim)
            val transport = view.findViewById<ViewGroup>(R.id.pov_player_transport)
            val utilities = view.findViewById<ViewGroup>(R.id.pov_player_utilities)
            val targets = listOf(transport, utilities).flatMap { group -> (0 until group.childCount).map(group::getChildAt) }
            assertEquals(9, targets.size)
            val duration = view.findViewById<android.widget.TextView>(androidx.media3.ui.R.id.exo_duration)
            duration.text = "12:34:56"
            duration.textSize = 16f
            for (width in listOf(360, 496, 960)) {
                assertEquals(width < 496, chrome.updateActionLayout(view, width))
                view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(540, View.MeasureSpec.EXACTLY))
                view.layout(0, 0, width, 540)
                val dockBounds = Rect()
                assertTrue(strip.getGlobalVisibleRect(dockBounds))
                assertEquals(minOf(width - 28, 548), dockBounds.width())
                assertEquals(width / 2, dockBounds.centerX())
                assertEquals(ViewGroup.LayoutParams.WRAP_CONTENT, duration.layoutParams.width)
                assertEquals(1, duration.maxLines)
                assertTrue(duration.width >= 39)
                val topValues = targets.map { target ->
                    val bounds = Rect()
                    assertTrue(target.getGlobalVisibleRect(bounds))
                    assertTrue(dockBounds.contains(bounds))
                    assertEquals(48, bounds.width())
                    assertEquals(48, bounds.height())
                    if (target.parent === utilities) {
                        assertFalse(target.contentDescription.isNullOrBlank())
                        assertNotNull((target as ImageButton).drawable)
                    }
                    bounds.top
                }.distinct()
                assertEquals(if (width == 360) 2 else 1, topValues.size)
            }
        }
    }

    @Test fun `television transport keeps the title, one full rail, quick settings and tabs over the video`() {
        val owner = Robolectric.buildActivity(Activity::class.java).setup().visible()
        val activity = owner.get()
        val view = LayoutInflater.from(activity).inflate(R.layout.pov_player_tv, null, false) as PlayerView
        activity.setContentView(view)
        val chrome = CameoTvPlayerChrome(view)
        val binding = PlayerControlVisibility.bind(view, animateDock = true)
        try {
            chrome.setTitle("Sintel", "S1, E2")
            view.showController()
            view.measure(View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(540, View.MeasureSpec.EXACTLY))
            view.layout(0, 0, 960, 540)
            val strip = view.findViewById<View>(R.id.pov_bottom_scrim)
            val heading = view.findViewById<View>(R.id.cameo_player_tv_heading)
            val quick = view.findViewById<ViewGroup>(R.id.cameo_player_quick_settings)
            val rail = view.findViewById<View>(androidx.media3.ui.R.id.exo_progress)
            val tabs = view.findViewById<View>(R.id.pov_player_sections)
            val stripBounds = Rect()
            val headingBounds = Rect()
            val quickBounds = Rect()
            val railBounds = Rect()
            val tabBounds = Rect()
            assertTrue(strip.getGlobalVisibleRect(stripBounds))
            assertTrue(heading.getGlobalVisibleRect(headingBounds))
            assertTrue(quick.getGlobalVisibleRect(quickBounds))
            assertTrue(rail.getGlobalVisibleRect(railBounds))
            assertTrue(tabs.getGlobalVisibleRect(tabBounds))
            assertEquals("The shade spans the screen", 960, stripBounds.width())
            assertEquals(540, stripBounds.bottom)
            assertEquals("The rail runs between the safe margins", 40, railBounds.left)
            assertEquals(920, railBounds.right)
            assertTrue(headingBounds.bottom <= railBounds.top)
            assertTrue(railBounds.bottom <= tabBounds.top)
            assertEquals("Quick settings end where the rail ends", 920, quickBounds.right)
            assertEquals(CameoTvPlayerChrome.quickIds, (0 until quick.childCount).map { quick.getChildAt(it).id })
            for (index in 0 until quick.childCount) {
                val action = quick.getChildAt(index) as ImageButton
                assertFalse(action.contentDescription.isNullOrBlank())
                assertNotNull(action.drawable)
                assertEquals(36, action.width)
                assertEquals(36, action.height)
            }
            assertNull("Play and pause live on the rail", view.findViewById<View>(androidx.media3.ui.R.id.exo_play_pause))
            assertNull(view.findViewById<View>(androidx.media3.ui.R.id.exo_rew))
            assertNull(view.findViewById<View>(R.id.pov_stop))
            assertEquals("Sintel", view.findViewById<android.widget.TextView>(R.id.pov_playback_title).text.toString())
            val detail = view.findViewById<android.widget.TextView>(R.id.cameo_player_context)
            assertEquals(View.VISIBLE, detail.visibility)
            assertEquals("S1, E2", detail.text.toString())
            chrome.setTitle("Sintel", "")
            assertEquals(View.GONE, detail.visibility)

            chrome.linkFocus()
            assertEquals(R.id.pov_subtitles, rail.nextFocusUpId)
            assertEquals(R.id.pov_player_info, rail.nextFocusDownId)
            assertEquals(androidx.media3.ui.R.id.exo_progress, view.findViewById<View>(R.id.pov_audio).nextFocusDownId)
            assertEquals(androidx.media3.ui.R.id.exo_progress, view.findViewById<View>(R.id.pov_player_chapters).nextFocusUpId)
            assertEquals("Hidden tabs are skipped", R.id.pov_player_chapters,
                view.findViewById<View>(R.id.pov_player_info).nextFocusRightId)
            assertEquals(R.id.pov_browse, view.findViewById<View>(R.id.pov_browse).nextFocusRightId)

            view.hideController()
            assertFalse(rendered(rail))
            assertFalse(rendered(strip))
            assertFalse(rendered(quick))
        } finally { binding.release(); chrome.release(); owner.pause().stop().destroy() }
    }

    @Test fun `television clocks use the same form for elapsed and remaining time`() {
        assertEquals("00:11", CameoTvPlayerChrome.clock(11_000L))
        assertEquals("32:08", CameoTvPlayerChrome.clock(1_928_000L))
        assertEquals("1:05:55", CameoTvPlayerChrome.clock(3_955_000L))
        assertEquals("00:00", CameoTvPlayerChrome.clock(-40L))
    }

    @Test fun `glass surface taps and timeout hide the complete dock and restore captions together`() =
        withPlayingView(animateDock = true) { view, binding ->
            val strip = view.findViewById<View>(R.id.pov_bottom_scrim)
            val subtitles = requireNotNull(view.subtitleView)
            val shownPadding = subtitles.paddingBottom
            assertEquals(captionPaddingForDock(subtitles, strip), shownPadding)

            // Real PlayerView click path, using the themed controller toggle.
            view.performClick()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300))
            assertFalse(view.isControllerFullyVisible)
            assertEquals(0, subtitles.paddingBottom)
            chromeIds.forEach { assertFalse(rendered(view.findViewById(it))) }

            view.performClick()
            view.controllerShowTimeoutMs = 1_500
            assertEquals(1_500, view.controllerShowTimeoutMs)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))
            assertTrue(view.isControllerFullyVisible)
            assertEquals(1f, strip.alpha, 0.01f)
            assertEquals(shownPadding, subtitles.paddingBottom)

            binding.touchInteraction(MotionEvent.ACTION_DOWN)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
            assertTrue(view.isControllerFullyVisible)
            binding.touchInteraction(MotionEvent.ACTION_UP)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_300))
            assertTrue(view.isControllerFullyVisible)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
            assertFalse(view.isControllerFullyVisible)
            chromeIds.forEach { assertFalse(rendered(view.findViewById(it))) }
            assertEquals(0, subtitles.paddingBottom)
        }

    @Test fun `options dismiss the glass dock and return it with a fresh timeout`() =
        withPlayingView(animateDock = true) { view, binding ->
            assertTrue(view.isControllerFullyVisible)
            assertTrue(view.controllerAutoShow)
            binding.setOptionSheetOpen(true)
            assertFalse(view.isControllerFullyVisible)
            assertFalse(view.controllerAutoShow)
            assertFalse(view.useController)
            view.showController()
            assertFalse("A native controller reveal must be suppressed behind the sheet", view.isControllerFullyVisible)
            binding.show()
            binding.refreshPlaybackState()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3))
            assertFalse(view.isControllerFullyVisible)
            chromeIds.forEach { assertFalse(rendered(view.findViewById(it))) }

            binding.setOptionSheetOpen(false)
            assertTrue(view.controllerAutoShow)
            assertTrue(view.useController)
            binding.show()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(850))
            assertTrue(view.isControllerFullyVisible)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(350))
            assertFalse(view.isControllerFullyVisible)
        }

    @Test fun `held touch suspends native and app hide timers and release renews the full timeout`() = withPlayingView { view, binding ->
        binding.show()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(900))
        binding.touchInteraction(MotionEvent.ACTION_DOWN)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3))
        binding.refreshPlaybackState()
        assertTrue("Neither hide timer may dismiss controls while a finger remains down", view.isControllerFullyVisible)
        binding.touchInteraction(MotionEvent.ACTION_MOVE)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3))
        assertTrue(view.isControllerFullyVisible)
        binding.touchInteraction(MotionEvent.ACTION_UP)
        assertEquals("The configured timeout must be restored after the gesture", 1_000, view.controllerShowTimeoutMs)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(999))
        assertTrue(view.isControllerFullyVisible)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(2))
        assertFalse(view.isControllerFullyVisible)
    }

    @Test fun `observing a hidden gesture never forces controls visible and cancellation restores timeout`() = withPlayingView { view, binding ->
        binding.show()
        binding.touchInteraction(MotionEvent.ACTION_DOWN)
        binding.touchInteraction(MotionEvent.ACTION_CANCEL)
        assertEquals(1_000, view.controllerShowTimeoutMs)
        view.hideController()
        binding.touchInteraction(MotionEvent.ACTION_DOWN)
        binding.touchInteraction(MotionEvent.ACTION_MOVE)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3))
        assertFalse(view.isControllerFullyVisible)
        binding.touchInteraction(MotionEvent.ACTION_UP)
        assertFalse("Only PlayerView's actual tap handling should reveal hidden chrome", view.isControllerFullyVisible)
    }

    @Test fun `playback refresh alone cannot continually postpone or reveal controls`() = withPlayingView { view, binding ->
        binding.show()
        repeat(6) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(200))
            binding.refreshPlaybackState()
        }
        assertFalse("Playback polling is not user interaction", view.isControllerFullyVisible)
        repeat(6) { binding.refreshPlaybackState() }
        assertFalse(view.isControllerFullyVisible)
    }

    @Test fun `real timeline scrubbing holds chrome until scrub release even without Activity forwarding`() {
        var releasedAt = -1L
        withPlayingView(beforeBinding = { view ->
            // Observe the actual native release callback before the binding handles
            // it. Motion dispatch may itself consume simulated traversal time.
            view.findViewById<DefaultTimeBar>(androidx.media3.ui.R.id.exo_progress).addListener(object : TimeBar.OnScrubListener {
                override fun onScrubStart(timeBar: TimeBar, position: Long) = Unit
                override fun onScrubMove(timeBar: TimeBar, position: Long) = Unit
                override fun onScrubStop(timeBar: TimeBar, position: Long, canceled: Boolean) { releasedAt = SystemClock.elapsedRealtime() }
            })
        }) { view, _ ->
            view.showController()
            val timeBar = view.findViewById<DefaultTimeBar>(androidx.media3.ui.R.id.exo_progress)
            assertTrue("The real timeline must have completed layout before touch dispatch", timeBar.width > 0 && timeBar.height > 0)
            assertTrue("The fixture player must expose actual timeline seeking", timeBar.isEnabled)
            timeBar.setDuration(120_000)
            touch(timeBar, MotionEvent.ACTION_DOWN, timeBar.width / 2f, timeBar.height / 2f)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3))
            assertTrue("The app timer must respect the actual TimeBar scrub state", view.isControllerFullyVisible)
            touch(timeBar, MotionEvent.ACTION_CANCEL, timeBar.width / 2f, timeBar.height / 2f)
            assertTrue("The real timeline must report scrub release", releasedAt >= 0L)
            idleUntil(releasedAt + 999L)
            assertTrue(view.isControllerFullyVisible)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(2))
            assertFalse(view.isControllerFullyVisible)
        }
    }

    @Test fun `activity consumed directional interaction resets native and app playing hide deadlines`() {
        val owner = Robolectric.buildActivity(Activity::class.java).setup().visible()
        val activity = owner.get()
        val view = LayoutInflater.from(activity).inflate(R.layout.pov_player, null, false) as PlayerView
        activity.setContentView(view)
        val playing = object : SimpleBasePlayer(Looper.getMainLooper()) {
            override fun getState(): State = State.Builder()
                .setAvailableCommands(Player.Commands.Builder().addAll(Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
                    Player.COMMAND_GET_TIMELINE, Player.COMMAND_GET_TRACKS).build())
                .setPlaylist(listOf(MediaItemData.Builder("playing-fixture")
                    .setMediaItem(MediaItem.fromUri("https://media.example/public-fixture.mkv"))
                    .setDurationUs(120_000_000).build()))
                .setPlaybackState(Player.STATE_READY)
                .setPlayWhenReady(true, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
                .build()
        }
        view.player = playing
        val binding = PlayerControlVisibility.bind(view)
        try {
            view.measure(View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(540, View.MeasureSpec.EXACTLY))
            view.layout(0, 0, 960, 540)
            view.controllerShowTimeoutMs = 1_000
            binding.show()
            assertTrue(playing.isPlaying)
            assertTrue(view.isControllerFullyVisible)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(900))
            // This is PlayerActivity's row-to-timeline path: Activity consumes
            // the key, so PlayerView.dispatchKeyEvent never refreshes its timer.
            binding.userInteraction()
            view.findViewById<View>(androidx.media3.ui.R.id.exo_progress).requestFocus()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(101))
            assertTrue("The original Media3 deadline must not hide controls after fresh input", view.isControllerFullyVisible)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(900))
            assertFalse("Fresh input must postpone, rather than disable, automatic hiding", view.isControllerFullyVisible)
            chromeIds.forEach { assertFalse("Chrome leaked after the refreshed timeout: $it", rendered(view.findViewById(it))) }
        } finally { binding.release(); view.player = null; owner.pause().stop().destroy() }
    }

    @Test fun `caption viewport follows the inset dock and retains preferred default size and gap`() {
        val owner = Robolectric.buildActivity(Activity::class.java).setup().visible()
        val activity = owner.get()
        val view = LayoutInflater.from(activity).inflate(R.layout.pov_player, null, false) as PlayerView
        activity.setContentView(view)
        val subtitles = requireNotNull(view.subtitleView)
        subtitles.setPadding(3, 4, 5, 6)
        val binding = PlayerControlVisibility.bind(view)
        val strip = view.findViewById<View>(R.id.pov_bottom_scrim)
        strip.layoutParams = (strip.layoutParams as FrameLayout.LayoutParams).apply { bottomMargin = 18 }
        fun layout() = layoutCaptionViewport(view, 960, 540)
        try {
            binding.setCaptionMetrics(textSizeFraction = 0.065f, bottomFraction = 0.14f)
            binding.start()
            view.hideController()
            layout()
            val originalTextSize = (subtitles.height - 4 - 6) * 0.065f
            val originalGap = (subtitles.height - 4 - 6) * 0.14f
            assertEquals(originalTextSize, captionTextSizePixels(subtitles), 0.01f)
            assertEquals(originalGap, defaultCaptionInsetPixels(subtitles, originalBottom = 6), 1f)

            view.showController()
            layout()
            val shownPadding = captionPaddingForDock(subtitles, strip, originalBottom = 6)
            assertEquals(strip.height + 18 + 8, shownPadding)
            assertEquals(shownPadding, subtitles.paddingBottom)
            assertEquals(originalTextSize, captionTextSizePixels(subtitles), 0.01f)
            assertEquals(maxOf(originalGap, (shownPadding - 6).toFloat()),
                defaultCaptionInsetPixels(subtitles, originalBottom = 6), 1f)
            assertEquals(3, subtitles.paddingLeft); assertEquals(4, subtitles.paddingTop); assertEquals(5, subtitles.paddingRight)
            view.hideController()
            layout()
            assertEquals(6, subtitles.paddingBottom)
            assertEquals(originalTextSize, captionTextSizePixels(subtitles), 0.01f)
            assertEquals(originalGap, defaultCaptionInsetPixels(subtitles, originalBottom = 6), 1f)
            view.showController(); layout()
            assertEquals("Showing again must not accumulate padding", shownPadding, subtitles.paddingBottom)
            strip.layoutParams = strip.layoutParams.apply { height = 160 }
            layout()
            assertEquals(160, strip.height)
            val tallerDockPadding = captionPaddingForDock(subtitles, strip, originalBottom = 6)
            assertEquals(tallerDockPadding, subtitles.paddingBottom)
            assertEquals(originalTextSize, captionTextSizePixels(subtitles), 0.01f)
            assertEquals(maxOf(originalGap, (tallerDockPadding - 6).toFloat()),
                defaultCaptionInsetPixels(subtitles, originalBottom = 6), 1f)
            binding.release()
            assertEquals(6, subtitles.paddingBottom)
            strip.layoutParams = strip.layoutParams.apply { height = 180 }
            layout()
            assertEquals("Released binding must not change captions on later layouts", 6, subtitles.paddingBottom)
        } finally { binding.release(); owner.pause().stop().destroy() }
    }

    @Test
    @Config(qualifiers = "w960dp-h720dp-land-mdpi")
    fun `letterboxed captions keep their fitted viewport when the video clears the dock`() = withPlayingView { view, binding ->
        val subtitles = requireNotNull(view.subtitleView)
        val content = view.findViewById<AspectRatioFrameLayout>(androidx.media3.ui.R.id.exo_content_frame)
        val strip = view.findViewById<View>(R.id.pov_bottom_scrim)
        view.controllerShowTimeoutMs = 60_000
        binding.show()
        binding.setCaptionMetrics(textSizeFraction = 0.065f, bottomFraction = 0.14f)

        fun fit(aspectRatio: Float) {
            content.setAspectRatio(aspectRatio)
            layoutCaptionViewport(view, 960, 720)
        }

        fit(2.65f)
        assertTrue(view.isControllerFullyVisible)
        assertTrue(subtitles.height < view.height)
        assertTrue(windowTop(subtitles) + subtitles.height < windowTop(strip) - 8)
        assertEquals(0, subtitles.paddingBottom)
        assertEquals(subtitles.height * 0.065f, captionTextSizePixels(subtitles), 0.01f)
        assertEquals(subtitles.height * 0.14f, defaultCaptionInsetPixels(subtitles), 1f)

        fit(2f)
        val partialOverlap = captionPaddingForDock(subtitles, strip)
        val preferredInset = subtitles.height * 0.14f
        assertTrue("A small overlap should fit within the preferred caption inset",
            partialOverlap > 0 && partialOverlap < preferredInset)
        assertEquals(partialOverlap, subtitles.paddingBottom)
        assertEquals(preferredInset, defaultCaptionInsetPixels(subtitles), 1f)

        fit(4f / 3)
        assertEquals(view.height, subtitles.height)
        assertTrue(captionPaddingForDock(subtitles, strip) > 0)
        assertEquals(captionPaddingForDock(subtitles, strip), subtitles.paddingBottom)
        assertEquals(subtitles.height * 0.065f, captionTextSizePixels(subtitles), 0.01f)
        assertEquals(maxOf(subtitles.height * 0.14f, subtitles.paddingBottom.toFloat()),
            defaultCaptionInsetPixels(subtitles), 1f)

        fit(4f)
        assertEquals(240, subtitles.height)
        assertEquals("A newly letterboxed video should release the extra padding while the dock stays open",
            0, subtitles.paddingBottom)
        assertTrue(view.isControllerFullyVisible)
    }

    @Test fun `focused audio action does not pin timeline loading indicator or other controls after timeout`() {
        val owner = Robolectric.buildActivity(Activity::class.java).setup().visible()
        val activity = owner.get()
        val view = LayoutInflater.from(activity).inflate(R.layout.pov_player, null, false) as PlayerView
        activity.setContentView(view)
        view.measure(View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(540, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, 960, 540)
        val binding = PlayerControlVisibility.bind(view)
        try {
            val controller = view.findViewById<PlayerControlView>(androidx.media3.ui.R.id.exo_controller)
            controller.hide()
            controller.showTimeoutMs = 1_000
            controller.show()
            view.findViewById<View>(R.id.pov_buffering_status).visibility = View.VISIBLE
            view.findViewById<View>(R.id.pov_audio).requestFocus()
            // Making the previously GONE loading row visible requires a real layout pass before checking its rendered bounds.
            view.measure(View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(540, View.MeasureSpec.EXACTLY))
            view.layout(0, 0, 960, 540)
            assertTrue(view.findViewById<View>(R.id.pov_audio).hasFocus())
            assertTrue(rendered(view.findViewById(R.id.pov_loading_spinner)))
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_001))
            assertEquals(View.GONE, controller.visibility)
            chromeIds.forEach { assertFalse("Chrome leaked outside controller: $it", rendered(view.findViewById(it))) }
            assertFalse(rendered(view.findViewById(androidx.media3.ui.R.id.exo_buffering)))
            controller.show()
            assertTrue(controller.isFullyVisible)
            assertTrue(rendered(view.findViewById(androidx.media3.ui.R.id.exo_progress)))
            assertTrue(rendered(view.findViewById(R.id.pov_audio)))
        } finally { binding.release(); owner.pause().stop().destroy() }
    }

    @Test fun `all feature actions and loading indicator are physically within one bottom controller`() {
        val owner = Robolectric.buildActivity(Activity::class.java).setup().visible()
        val activity = owner.get()
        val view = LayoutInflater.from(activity).inflate(R.layout.pov_player, null, false) as PlayerView
        activity.setContentView(view)
        val binding = PlayerControlVisibility.bind(view)
        try {
            val controller = view.findViewById<PlayerControlView>(androidx.media3.ui.R.id.exo_controller)
            controller.show()
            view.findViewById<View>(R.id.pov_buffering_status).visibility = View.VISIBLE
            view.measure(View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(540, View.MeasureSpec.EXACTLY))
            view.layout(0, 0, 960, 540)
            val scrim = view.findViewById<View>(R.id.pov_bottom_scrim)
            val scrimBounds = Rect()
            assertTrue(scrim.getGlobalVisibleRect(scrimBounds))
            assertTrue("Controls should occupy only the lower part of the video", scrimBounds.top > 270)
            val sectionBounds = Rect()
            val timelineBounds = Rect()
            assertTrue(view.findViewById<View>(R.id.pov_player_sections).getGlobalVisibleRect(sectionBounds))
            assertTrue(view.findViewById<View>(androidx.media3.ui.R.id.exo_progress).getGlobalVisibleRect(timelineBounds))
            assertTrue("Section tabs sit below the timeline", timelineBounds.bottom <= sectionBounds.top)
            assertEquals("Original controller rows retain their compact height", 124, scrimBounds.height() - sectionBounds.height())
            assertEquals(16f, view.findViewById<android.widget.TextView>(R.id.pov_playback_title).textSize, 0.01f)
            for (id in chromeIds) {
                val child = view.findViewById<View>(id)
                val bounds = Rect()
                assertTrue("Missing visible bounds: $id", child.getGlobalVisibleRect(bounds))
                assertTrue("Control outside bottom scrim: $id", scrimBounds.contains(bounds))
                var parent = child.parent
                while (parent is View && parent !== controller) parent = parent.parent
                assertSame(controller, parent)
            }
        } finally { binding.release(); owner.pause().stop().destroy() }
    }

    @Test fun `paused indefinite controls still disappear as one root when explicitly hidden`() {
        val owner = Robolectric.buildActivity(Activity::class.java).setup().visible()
        val activity = owner.get()
        val view = LayoutInflater.from(activity).inflate(R.layout.pov_player, null, false) as PlayerView
        activity.setContentView(view)
        val binding = PlayerControlVisibility.bind(view)
        try {
            val controller = view.findViewById<PlayerControlView>(androidx.media3.ui.R.id.exo_controller)
            controller.hide(); controller.showTimeoutMs = 0; controller.show()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(20))
            assertTrue(controller.isFullyVisible)
            controller.hide()
            assertEquals(View.GONE, controller.visibility)
            chromeIds.forEach { assertFalse(view.findViewById<View>(it).isShown) }
        } finally { binding.release(); owner.pause().stop().destroy() }
    }

    @Test fun `TV expansion state can outlive a sheet and reset when the dock really hides`() {
        var dismissed = 0
        withPlayingView(animateDock = true, onDismissed = { dismissed++ }) { view, binding ->
            binding.setOptionSheetOpen(true)
            assertFalse(view.isControllerFullyVisible)
            assertEquals(0, dismissed)
            binding.setOptionSheetOpen(false)
            binding.show()
            assertTrue(view.isControllerFullyVisible)
            view.hideController()
            assertEquals(1, dismissed)
        }
    }

    private fun withPlayingView(beforeBinding: (PlayerView) -> Unit = {}, animateDock: Boolean = false, onDismissed: () -> Unit = {},
        test: (PlayerView, PlayerControlVisibility.Binding) -> Unit) {
        val owner = Robolectric.buildActivity(Activity::class.java).setup().visible()
        val activity = owner.get()
        val view = LayoutInflater.from(activity).inflate(R.layout.pov_player, null, false) as PlayerView
        activity.setContentView(view)
        val playing = object : SimpleBasePlayer(Looper.getMainLooper()) {
            override fun getState(): State = State.Builder()
                .setAvailableCommands(Player.Commands.Builder().addAll(Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
                    Player.COMMAND_GET_TIMELINE, Player.COMMAND_GET_TRACKS, Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM).build())
                .setPlaylist(listOf(MediaItemData.Builder("touch-playing-fixture")
                    .setMediaItem(MediaItem.fromUri("https://media.example/public-fixture.mkv"))
                    .setDurationUs(120_000_000).setIsSeekable(true).build()))
                .setPlaybackState(Player.STATE_READY)
                .setPlayWhenReady(true, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST).build()
        }
        view.player = playing
        beforeBinding(view)
        val binding = PlayerControlVisibility.bind(view, animateDock = animateDock, onDismissed = onDismissed)
        try {
            view.controllerShowTimeoutMs = 1_000
            binding.show()
            view.measure(View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(540, View.MeasureSpec.EXACTLY))
            view.layout(0, 0, 960, 540)
            // A real window traversal lays out newly shown controller descendants.
            // Also give PlayerView focus so the first tap is not consumed only
            // taking focus, and finish initial window work before timing begins.
            view.requestFocus()
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(playing.isPlaying)
            test(view, binding)
        } finally { binding.release(); view.player = null; playing.release(); owner.pause().stop().destroy() }
    }

    private fun touch(view: View, action: Int, x: Float, y: Float) {
        val now = SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(now, now, action, x, y, 0)
        try {
            assertTrue("The real view must handle the synthetic touch", view.dispatchTouchEvent(event))
            // Android View posts performClick for ACTION_UP; a paused test looper
            // must execute that actual click before checking the visibility result.
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL)
                shadowOf(Looper.getMainLooper()).idle()
        }
        finally { event.recycle() }
    }

    private fun idleUntil(deadline: Long) {
        // Native touch/cancel dispatch and Robolectric's traversal work can consume
        // simulated time (observed 150–360 ms). Check the complete 1,000 ms interval
        // from the actual reveal/release, rather than starting a second interval
        // after that work has already consumed part of the native timer.
        val remaining = deadline - SystemClock.elapsedRealtime()
        assertTrue("Gesture processing must finish before the tested idle deadline", remaining >= 0L)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(remaining))
        assertEquals("The visibility assertion must run at the exact original deadline", deadline, SystemClock.elapsedRealtime())
    }

    private fun rendered(view: View): Boolean {
        val bounds = Rect()
        return view.isShown && view.alpha > 0 && view.getGlobalVisibleRect(bounds) && !bounds.isEmpty
    }

    private fun windowTop(view: View): Int = IntArray(2).also(view::getLocationInWindow)[1]

    private fun captionPaddingForDock(subtitles: View, strip: View, originalBottom: Int = 0): Int =
        maxOf(originalBottom, windowTop(subtitles) + subtitles.height - windowTop(strip) + 8)

    private fun layoutCaptionViewport(view: PlayerView, width: Int, height: Int) {
        fun layout() {
            view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            view.layout(0, 0, width, height)
            view.viewTreeObserver.dispatchOnPreDraw()
        }

        layout()
        // Caption clearance posts its padding changes outside the current layout pass.
        shadowOf(Looper.getMainLooper()).idle()
        layout()

        val subtitles = requireNotNull(view.subtitleView)
        val canvas = subtitles.getChildAt(0)
        val usableHeight = subtitles.height - subtitles.paddingTop - subtitles.paddingBottom
        assertEquals("The Media3 drawing canvas must be measured to the settled caption height",
            usableHeight, canvas.measuredHeight)
        assertEquals("The Media3 drawing canvas must cover the settled caption area", usableHeight, canvas.height)
        assertEquals(subtitles.width - subtitles.paddingLeft - subtitles.paddingRight, canvas.width)
    }

    private fun captionTextSizePixels(subtitles: SubtitleView): Float {
        val textSize = ReflectionHelpers.getField<Float>(subtitles, "defaultTextSize")
        val sizeType = ReflectionHelpers.getField<Int>(subtitles, "defaultTextSizeType")
        val canvas = subtitles.getChildAt(0)
        return when (sizeType) {
            Cue.TEXT_SIZE_TYPE_ABSOLUTE -> textSize
            Cue.TEXT_SIZE_TYPE_FRACTIONAL_IGNORE_PADDING -> textSize * canvas.height
            Cue.TEXT_SIZE_TYPE_FRACTIONAL -> textSize * (canvas.height - canvas.paddingTop - canvas.paddingBottom)
            else -> error("Unexpected Media3 caption size type: $sizeType")
        }
    }

    private fun defaultCaptionInsetPixels(subtitles: SubtitleView, originalBottom: Int = 0): Float {
        val fraction = ReflectionHelpers.getField<Float>(subtitles, "bottomPaddingFraction")
        return (subtitles.paddingBottom - originalBottom) +
            fraction * (subtitles.height - subtitles.paddingTop - subtitles.paddingBottom)
    }
}

