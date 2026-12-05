package dev.pov.tv

import dev.pov.tv.data.MediaItemData
import dev.pov.tv.data.SourceItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CameoDeliverySpeedTest {
    private fun source(title: String, detail: String = "") = SourceItem(title, "Torrentio", infoHash = title, cached = true, detail = detail)
    private val day = 24L * 60 * 60 * 1000

    @Test fun `the advertised size is read from the name or the details`() {
        assertEquals((58.2 * (1L shl 30)).toLong(), CameoDeliverySpeed.advertisedBytes(source("Film 2160p REMUX", "Seeds 12  58.2 GB")))
        assertEquals((1.4 * (1L shl 30)).toLong(), CameoDeliverySpeed.advertisedBytes(source("Film 1080p 1,4 GB")))
        assertEquals(700L shl 20, CameoDeliverySpeed.advertisedBytes(source("Film 720p", "700 MB")))
        assertNull(CameoDeliverySpeed.advertisedBytes(source("Film 1080p DDP5.1 10bit")))
    }

    @Test fun `size and running time give the weight of a version`() {
        val remux = CameoDeliverySpeed.kbit(source("Film 2160p REMUX 58.2 GB"), 97)!!
        assertTrue("$remux", remux in 85_000..87_000)
        val web = CameoDeliverySpeed.kbit(source("Film 2160p WEB-DL 18 GB"), 97)!!
        assertTrue("$web", web in 26_000..27_000)
        // A whole season's size says nothing about one episode.
        assertNull(CameoDeliverySpeed.kbit(source("Show S01 2160p 480 GB"), 45))
        assertNull(CameoDeliverySpeed.kbit(source("Film 1080p"), 97))
    }

    @Test fun `the limit leaves room under the measured speed and lapses after two weeks`() {
        val learned = CameoDeliverySpeed.Learned(starvedKbit = 38_000, starvedAt = 1_000L)
        assertEquals(32_300, CameoDeliverySpeed.ceilingKbit(learned, 1_000L + day))
        assertNull(CameoDeliverySpeed.ceilingKbit(learned, 1_000L + 15 * day))
        assertNull(CameoDeliverySpeed.ceilingKbit(learned, 0L))
        assertNull(CameoDeliverySpeed.ceilingKbit(CameoDeliverySpeed.Learned(), day))
    }

    @Test fun `a heavier version that played steadily raises the limit to its own weight`() {
        val learned = CameoDeliverySpeed.Learned(starvedKbit = 38_000, starvedAt = 1_000L, carriedKbit = 60_000)
        assertEquals(60_000, CameoDeliverySpeed.ceilingKbit(learned, 1_000L + day))
    }

    @Test fun `only a version known to weigh more than the limit is held back`() {
        val limit = CameoDeliverySpeed.Limit(ceilingKbit = 32_300, minutes = 97)
        assertTrue(CameoDeliverySpeed.tooHeavy(source("Film 2160p REMUX 58.2 GB"), limit))
        assertFalse(CameoDeliverySpeed.tooHeavy(source("Film 2160p WEB-DL 18 GB"), limit))
        assertFalse(CameoDeliverySpeed.tooHeavy(source("Film 2160p WEB-DL"), limit))
        assertFalse(CameoDeliverySpeed.tooHeavy(source("Film 2160p REMUX 58.2 GB"), null))
    }

    @Test fun `a title page teaches the running time and a guess stands in until then`() {
        assertEquals(110, CameoDeliverySpeed.minutes("movie", "tt0000001"))
        assertEquals(45, CameoDeliverySpeed.minutes("series", "tt0000002"))
        CameoDeliverySpeed.noteRuntime(MediaItemData("tt0000001", "movie", "Film", runtime = "97 min"))
        assertEquals(97, CameoDeliverySpeed.minutes("movie", "tt0000001"))
    }

    @Test fun `a saved place under two minutes is not called 0 minutes`() {
        assertEquals("45 seconds", CameoDeliverySpeed.place(45_000))
        assertEquals("1 minute", CameoDeliverySpeed.place(68_220))
        assertEquals("37 minutes", CameoDeliverySpeed.place(37 * 60_000L + 5_000))
    }

    @Test fun `speeds are told in whole megabits once they are large`() {
        assertEquals("37 Mbps", CameoDeliverySpeed.describe(37_280))
        assertEquals("4.7 Mbps", CameoDeliverySpeed.describe(4_660))
    }
}
