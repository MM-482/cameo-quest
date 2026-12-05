package dev.pov.tv

import dev.pov.tv.data.MediaItemData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CameoMajorFeaturesTest {
    @Test fun `descriptive search respects supported genre decade and runtime together`() {
        val query = CameoDiscoverySearch.parse("’90s sci-fi under two hours")
        assertEquals("Sci-Fi", query.genre)
        assertEquals(1990..1999, query.years)
        assertEquals(120, query.maximumMinutes)
        val mood = movie("tt0000001", "Moon Relay", "1995", "1h 38m")
        val tooLong = movie("tt0000002", "Late Arrival", "1998", "131 min")
        val wrongYear = movie("tt0000003", "Orbit", "2019", "97 min")
        val missingDuration = movie("tt0000004", "Station", "1993", "")
        assertEquals(listOf(mood), CameoDiscoverySearch.order(query, emptyList(), listOf(tooLong, wrongYear, missingDuration, mood)))
    }

    @Test fun `credit searches use verified title identity and plot searches use available descriptions`() {
        val similar = movie("tt0000001", "Moon Relay", "1995", "94 min").copy(description = "A botanist repairs a telescope on Mars.")
        val unrelated = movie("tt0000002", "Late Arrival", "1998", "131 min")
        val named = CameoDiscoverySearch.parse("directed by Jane Smith")
        assertEquals("director", named.role)
        assertEquals(listOf(similar), CameoDiscoverySearch.order(named, emptyList(), listOf(similar, unrelated), setOf("movie" to similar.imdbId)))
        assertEquals(listOf(similar), CameoDiscoverySearch.order(CameoDiscoverySearch.parse("botanist with a telescope on Mars"),
            emptyList(), listOf(unrelated, similar)))
    }

    @Test fun `approval rules hide higher age titles unless a guardian makes an exception`() {
        val safe = CameoKidsMode.Approval(movie("tt0000001", "Moon Relay", "1995", "90 min"), 7, false)
        val high = CameoKidsMode.Approval(movie("tt0000002", "Late Arrival", "1998", "91 min"), 15, false)
        val exception = CameoKidsMode.Approval(movie("tt0000003", "Orbit", "2019", "97 min"), 15, true)
        assertEquals(listOf(safe, exception), CameoKidsMode.Rules(12, listOf(safe, high, exception)).available())
    }

    @Test fun `edition keys identify an exact movie and keep imported files separate`() {
        val file = CameoLibraryEntry("video", "Extended cut", "local", uri = "content://library/extended")
        assertTrue(CameoEditions.isLinkable(file))
        assertFalse(CameoEditions.isLinkable(file.copy(kind = "catalog")))
        val extended = CameoEditions.Edition("tt0000001", "extended", file.name, CameoEditionKind.EXTENDED, file)
        val bonus = extended.copy(id = "bonus", kind = CameoEditionKind.BONUS)
        assertEquals("edition:tt0000001:extended", extended.playbackKey)
        assertFalse(extended.playbackKey == bonus.playbackKey)
        assertFalse(bonus.kind.isMainCut)
    }

    private fun movie(id: String, title: String, year: String, duration: String) =
        MediaItemData(id, "movie", title, year, runtime = duration, genres = listOf("Sci-Fi"))
}
