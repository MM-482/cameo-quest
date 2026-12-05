package dev.pov.tv

import android.app.Activity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import dev.pov.tv.data.AnimeRelated
import dev.pov.tv.data.AnimeTitle
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w960dp-h540dp-land-television-mdpi")
class CameoTvAnimeFranchiseTest {
    private val season = AnimeTitle("7442", "Attack on Titan", "series", "2013", subtype = "TV")
    private val storySpecial = AnimeTitle("46038", "Attack on Titan Final Chapters", "series", "2023", subtype = "special")
    private val film = AnimeTitle("8672", "Attack on Titan: Crimson Bow and Arrow", "movie", "2014", subtype = "movie")
    private val ova = AnimeTitle("8674", "Attack on Titan: No Regrets", "series", "2014", subtype = "OVA")
    private val spinOff = AnimeTitle("11001", "A linked spin-off", "series", subtype = "TV")

    @Test fun `verified story specials retain their place without mixing films and extras into seasons`() {
        val related = AnimeRelated(
            seasons = listOf(season, storySpecial, film),
            movies = listOf(film, season, film),
            specials = listOf(storySpecial, ova),
            otherSeries = listOf(spinOff, season),
        )
        val groups = CameoTvAnimeFranchise.sections(related)
        assertEquals(listOf("seasons", "movies", "specials", "spin-offs"), groups.map { it.key })
        assertEquals(listOf(season, storySpecial), groups[0].entries)
        assertEquals(listOf(film), groups[1].entries)
        assertEquals(listOf(ova), groups[2].entries)
        assertEquals(listOf(spinOff), groups[3].entries)
    }

    @Test fun `movie card remains in films and forwards the exact title and artwork to playback navigation`() {
        Robolectric.buildActivity(Activity::class.java).setup().visible().use { owner ->
            val activity = owner.get()
            val body = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
            activity.setContentView(body)
            var opened: Pair<AnimeTitle, ImageView>? = null
            val bindOptions = mutableListOf<String>()
            CameoTvAnimeFranchise(activity, ThemeSpec.CAMEO_GLASS) { _, _ -> }.render(
                body, film, AnimeRelated(listOf(season), listOf(film), listOf(ova)),
                format = { it.category },
                bindOptions = { _, item, _ -> bindOptions += item.kitsuId },
            ) { title, art -> opened = title to art }
            assertNull(body.findViewWithTag<View>("tv:anime-hub:seasons:8672"))
            val card = requireNotNull(body.findViewWithTag<View>("tv:anime-hub:movies:8672"))
            assertTrue(card.isSelected)
            assertTrue(card.isFocusable)
            assertTrue(card.performClick())
            assertEquals(film, opened?.first)
            assertEquals("tv:anime-hub:movies:8672", opened?.second?.getTag(R.id.cameo_artwork_origin))
            assertEquals(listOf(season.kitsuId, film.kitsuId, ova.kitsuId), bindOptions)
        }
    }
}
