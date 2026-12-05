package dev.pov.tv

import org.junit.Assert.*
import org.junit.Test

class CameoTvSearchFeedTest {
    private fun title(key: String, label: String = key) = TvSearchTitle(key, label, "", "") { }
    @Test fun `appended pages preserve first title identity and offsets while dropping duplicate keys`() {
        val feed = TvSearchFeed()
        val request = TvSearchRequest("orbit", TvSearchFilter.MOVIES)
        val first = title("film:1")
        assertEquals(listOf(first), feed.append(request, TvSearchPage(listOf(first), nextOffset = 20)))
        val second = title("film:2")
        assertEquals(listOf(second), feed.append(request.copy(offset = 20), TvSearchPage(listOf(title("film:1", "Wrong duplicate"), second), nextOffset = 40)))
        assertSame(first, feed.titles["film:1"])
        assertEquals(listOf("film:1", "film:2"), feed.titles.keys.toList())
        assertEquals(0, feed.offsets["film:1"])
        assertEquals(20, feed.offsets["film:2"])
        assertEquals(40, feed.nextOffset)
        assertTrue(feed.append(request.copy(offset = 20), TvSearchPage(listOf(title("film:3")))).isEmpty())
        assertEquals(40, feed.nextOffset)
    }

    @Test fun `all categories stop non advancing and repeated empty pages without inventing results`() {
        listOf(TvSearchFilter.MOVIES, TvSearchFilter.SHOWS, TvSearchFilter.ANIME).forEach { filter ->
            val feed = TvSearchFeed()
            val request = TvSearchRequest("orbit", filter)
            feed.append(request, TvSearchPage(listOf(title("one")), nextOffset = 20))
            feed.append(request.copy(offset = 20), TvSearchPage(listOf(title("one")), nextOffset = 40))
            assertEquals(40, feed.nextOffset)
            feed.append(request.copy(offset = 40), TvSearchPage(emptyList(), nextOffset = 60))
            assertNull(feed.nextOffset)
            assertEquals(1, feed.titles.size)
            val invalid = TvSearchFeed()
            invalid.append(request.copy(offset = 20), TvSearchPage(listOf(title("one")), nextOffset = 20))
            assertNull(invalid.nextOffset)
        }
    }

    @Test fun `limited suggestions have separate cache identity from full paginated results`() {
        val full = TvSearchRequest("orbit", TvSearchFilter.ANIME, "series")
        val suggestion = full.copy(suggestion = true)
        assertNotEquals(full, suggestion)
        assertEquals(false, full.suggestion)
        val state = TvSearchState(query = "orbit")
        state.pages[suggestion] = TvSearchPage(listOf(title("preview")), nextOffset = 3)
        assertNull(state.pages[full])
    }
}
