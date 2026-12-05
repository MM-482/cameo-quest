package dev.pov.tv

import android.app.Activity
import android.view.KeyEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import dev.pov.tv.data.AnimeEpisodeCatalog
import dev.pov.tv.data.AnimeEpisodeChoice
import dev.pov.tv.data.AnimeEpisodeGroup
import dev.pov.tv.data.AnimeTitle
import dev.pov.tv.data.MediaItemData
import dev.pov.tv.data.PlaybackIdentity
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w960dp-h540dp-land-television-mdpi")
class CameoTvAnimeEpisodeBrowserTest {
    @Test fun `switching groups and moving to episodes keeps catalog-local and playback numbers separate`() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val host = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
            activity.setContentView(host)
            val series = MediaItemData("tt1234567", "series", "Split anime")
            val entry = AnimeTitle("90131", series.title, "series", subtype = "TV")
            val first = AnimeEpisodeChoice(1, 11, "First local number", "", "",
                PlaybackIdentity(series.imdbId, series.type, series.title, 2, 11))
            val later = AnimeEpisodeChoice(1, 15, "Second local number", "", "",
                PlaybackIdentity(series.imdbId, series.type, series.title, 3, 4))
            val catalog = AnimeEpisodeCatalog(entry, series, listOf(
                AnimeEpisodeGroup("Season 2", 2, listOf(first)),
                AnimeEpisodeGroup("Season 3", 3, listOf(later)),
            ))
            var season: Int? = null
            var played: PlaybackIdentity? = null
            val browser = CameoTvAnimeEpisodeBrowser(activity, ThemeSpec.CAMEO_GLASS, catalog, 2, { season = it }) { group, body ->
                group.episodes.forEach { choice ->
                    body.addView(TextView(activity).apply {
                        val id = choice.identity
                        tag = "episode:${id.imdbId}:${id.season}:${id.episode}"
                        isFocusable = true
                        isFocusableInTouchMode = true
                        text = choice.title
                        setOnClickListener { played = id }
                    }, LinearLayout.LayoutParams(-1, 64))
                }
            }
            browser.mount(host)
            fun layout() {
                host.measure(View.MeasureSpec.makeMeasureSpec(864, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(540, View.MeasureSpec.EXACTLY))
                host.layout(0, 0, 864, 540)
            }
            layout()
            assertNotNull(host.findViewWithTag<View>("episode:tt1234567:2:11"))
            val third = host.findViewWithTag<View>("anime-season:anime:90131:3")
            assertTrue(third.requestFocus())
            assertTrue(browser.handleRemoteKey(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT)))
            layout()
            assertEquals(3, season)
            assertNull(host.findViewWithTag<View>("episode:tt1234567:2:11"))
            val episode = host.findViewWithTag<View>("episode:tt1234567:3:4")
            assertSame(episode, host.findFocus())
            assertSame(third, host.findViewWithTag<View>("anime-group:anime:90131"))
            assertTrue(episode.performClick())
            assertEquals(later.identity, played)
            assertTrue(browser.handleRemoteKey(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_LEFT)))
            assertSame(third, host.findFocus())
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
