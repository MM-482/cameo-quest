package dev.pov.tv

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.view.View
import dev.pov.tv.data.EpisodeData
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.temporal.ChronoUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w960dp-h540dp-land-mdpi")
class CameoTvosRoundTwoTest {
    private val now = Instant.parse("2026-12-01T12:00:00Z")
    private fun episode(season: Int, number: Int, daysAgo: Long) =
        EpisodeData(season, number, "Episode $number", released = now.minus(daysAgo, ChronoUnit.DAYS).toString())

    @After fun reset() {
        CameoTvTextStyle.bold = false
        CameoTvTextStyle.larger = false
    }

    @Test fun `New Episode marks a later episode that came out recently`() {
        val episodes = listOf(episode(1, 1, 60), episode(1, 2, 53), episode(1, 3, 4))
        assertTrue(CameoNewEpisodes.hasNew(1, 2, episodes, now))
        // Already on the newest episode, or the later one came out long ago, or it is still to come.
        assertFalse(CameoNewEpisodes.hasNew(1, 3, episodes, now))
        assertFalse(CameoNewEpisodes.hasNew(1, 1, listOf(episode(1, 2, 40)), now))
        assertFalse(CameoNewEpisodes.hasNew(1, 1, listOf(episode(1, 2, -3)), now))
        // A new season counts; specials do not.
        assertTrue(CameoNewEpisodes.hasNew(1, 8, listOf(episode(2, 1, 2)), now))
        assertFalse(CameoNewEpisodes.hasNew(1, 8, listOf(episode(0, 9, 2)), now))
    }

    @Test fun `Bold Text steps every weight up and Larger Text grows labels once`() {
        // tvOS's two weights: Medium for everything lighter than semibold, Bold from there up.
        CameoTvTextStyle.television = true
        assertEquals(510, CameoTvTextStyle.weight(400))
        assertEquals(510, CameoTvTextStyle.weight(550))
        assertEquals(700, CameoTvTextStyle.weight(600))
        assertEquals(700, CameoTvTextStyle.weight(700))
        assertEquals(800, CameoTvTextStyle.weight(800))
        // A phone keeps what it asked for.
        CameoTvTextStyle.television = false
        assertEquals(400, CameoTvTextStyle.weight(400))
        CameoTvTextStyle.television = true
        CameoTvTextStyle.bold = true
        assertEquals(660, CameoTvTextStyle.weight(400))
        assertEquals(850, CameoTvTextStyle.weight(650))
        assertEquals(900, CameoTvTextStyle.weight(800))
        CameoTvTextStyle.larger = true
        val label = android.widget.TextView(RuntimeEnvironment.getApplication()).apply {
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 20f)
        }
        val holder = android.widget.FrameLayout(RuntimeEnvironment.getApplication()).apply { addView(label) }
        CameoTvTextStyle.enlarge(holder)
        CameoTvTextStyle.enlarge(holder)
        assertEquals(20f * CameoTvTextStyle.LARGER, label.textSize, .01f)
    }

    @Test fun `the screensaver choice steps through its times and off`() {
        assertEquals(5, CameoTvGlassSettings.nextScreensaver(2))
        assertEquals(10, CameoTvGlassSettings.nextScreensaver(5))
        assertEquals(0, CameoTvGlassSettings.nextScreensaver(10))
        assertEquals(2, CameoTvGlassSettings.nextScreensaver(0))
        assertEquals("Off", CameoTvGlassSettings.screensaverLabel(0))
        assertEquals("After 5 minutes", CameoTvGlassSettings.screensaverLabel(5))
    }

    @Test fun `a profile keeps the picture chosen for it`() {
        val profiles = CameoProfiles(RuntimeEnvironment.getApplication())
        assertNull(profiles.picture(CameoProfiles.DEFAULT_ID))
        profiles.setPicture(CameoProfiles.DEFAULT_ID, "fox")
        assertEquals("fox", profiles.picture(CameoProfiles.DEFAULT_ID))
        profiles.setPicture(CameoProfiles.DEFAULT_ID, null)
        assertNull(profiles.picture(CameoProfiles.DEFAULT_ID))
        assertEquals(12, CameoProfilePictures.all.map { it.key }.distinct().size)
    }

    @Test fun `the softened title artwork is small and keeps the picture's colour`() {
        val picture = Bitmap.createBitmap(640, 360, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(200, 60, 30)) }
        val soft = CameoTvSoftArtwork.blur(picture)
        assertEquals(64, soft.width)
        assertEquals(36, soft.height)
        val middle = soft.getPixel(32, 18)
        assertTrue(kotlin.math.abs(Color.red(middle) - 200) <= 2)
        assertTrue(kotlin.math.abs(Color.green(middle) - 60) <= 2)
    }

    @Test fun `the picture chooser offers initials and every picture`() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val picker = CameoTvWhoIsWatching(activity, ThemeSpec.CAMEO_GLASS.palette) { Typeface.DEFAULT_BOLD }
            var chosen: String? = "unset"
            val dialog = picker.choosePicture(activity, CameoTvWhoIsWatching.Person("default", "Jordan", false, true)) { chosen = it }
            val root = dialog.window!!.decorView
            assertNotNull(root.findViewWithTag<View>("cameo-tv:picture:initials"))
            CameoProfilePictures.all.forEach { assertNotNull(it.key, root.findViewWithTag<View>("cameo-tv:picture:${it.key}")) }
            root.findViewWithTag<View>("cameo-tv:picture:panda").performClick()
            assertEquals("panda", chosen)
            assertFalse(dialog.isShowing)
        } finally { controller.pause().stop().destroy() }
    }
}
