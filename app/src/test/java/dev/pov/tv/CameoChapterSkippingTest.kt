package dev.pov.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CameoChapterSkippingTest {
    @Test fun `only explicit bounded recap and opening chapters provide skip targets`() {
        val chapters = listOf(
            PlaybackChapter(0, "Previously on", 0L, 0L, false),
            PlaybackChapter(1, "Opening Credits", 20_000L, 45_000L, false),
            PlaybackChapter(2, "Episode", 65_000L, 0L, false),
        )
        assertEquals(CameoChapterSkipping.Segment(CameoChapterSkipping.Kind.RECAP, 0L, 20_000L),
            CameoChapterSkipping.current(chapters, 12_000L, 180_000L))
        assertEquals(CameoChapterSkipping.Segment(CameoChapterSkipping.Kind.INTRO, 20_000L, 65_000L),
            CameoChapterSkipping.current(chapters, 45_000L, 180_000L))
        assertNull(CameoChapterSkipping.current(chapters, 64_500L, 180_000L))
        assertNull(CameoChapterSkipping.current(chapters, 100_000L, 180_000L))
    }

    @Test fun `generic overlapping and unbounded labels never guess a skip`() {
        val intro = PlaybackChapter(0, "Opening", 0L, 0L, true)
        assertNull(CameoChapterSkipping.current(listOf(intro), 10_000L, 180_000L))
        assertNull(CameoChapterSkipping.current(listOf(intro.copy(name = "The opening of the door", durationMillis = 60_000L)), 10_000L, 180_000L))
        assertNull(CameoChapterSkipping.current(listOf(intro.copy(durationMillis = 60_000L),
            intro.copy(index = 1, name = "Recap", durationMillis = 45_000L)), 10_000L, 180_000L))
        assertNull(CameoChapterSkipping.current(listOf(intro.copy(startMillis = 135_000L, durationMillis = 15_000L)), 140_000L, 180_000L))
    }
}
