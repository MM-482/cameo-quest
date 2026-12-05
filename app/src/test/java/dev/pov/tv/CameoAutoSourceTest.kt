package dev.pov.tv

import dev.pov.tv.data.SourceItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CameoAutoSourceTest {
    private fun cached(title: String, detail: String = "") = SourceItem(title, "Torrentio", infoHash = title, cached = true, detail = detail)
    private val fourK = CameoAutoSource.Preferences(CameoAutoSource.Limit.UHD, englishAudio = true, av1Decoder = false)

    @Test fun `the best quality within the limit starts first and 4K falls back to 1080p`() {
        val sources = listOf(cached("Film 720p WEB"), cached("Film 1080p BluRay"), cached("Film 2160p WEB-DL HDR"))
        assertEquals("Film 2160p WEB-DL HDR", CameoAutoSource.rank(sources, fourK).first().title)
        assertEquals("Film 1080p BluRay", CameoAutoSource.rank(sources.take(2), fourK).first().title)
    }

    @Test fun `a lower limit never starts a higher resolution`() {
        val limit = fourK.copy(limit = CameoAutoSource.Limit.FHD)
        val ranked = CameoAutoSource.rank(listOf(cached("Film 2160p"), cached("Film 1080p"), cached("Film 720p")), limit)
        assertEquals(listOf("Film 1080p", "Film 720p"), ranked.map { it.title })
    }

    @Test fun `only versions that can start now take part`() {
        val waiting = SourceItem("Film 2160p", "Torrentio", infoHash = "a", cached = false)
        val direct = SourceItem("Film 1080p", "Addon", directUrl = "https://media.example/film.mkv")
        assertEquals(listOf("Film 1080p"), CameoAutoSource.rank(listOf(waiting, direct), fourK).map { it.title })
        assertTrue(CameoAutoSource.rank(listOf(waiting), fourK).isEmpty())
    }

    @Test fun `English audio is preferred within a quality and other-language-only releases go last`() {
        val ranked = CameoAutoSource.rank(listOf(cached("Film 1080p ITA"), cached("Film 1080p"),
            cached("Show S01E01 1080p Dual Audio")), fourK)
        assertEquals(listOf("Show S01E01 1080p Dual Audio", "Film 1080p", "Film 1080p ITA"), ranked.map { it.title })
    }

    @Test fun `original audio keeps the list order within a quality`() {
        val original = fourK.copy(englishAudio = false)
        val ranked = CameoAutoSource.rank(listOf(cached("Film 1080p ITA"), cached("Film 1080p Dual Audio")), original)
        assertEquals(listOf("Film 1080p ITA", "Film 1080p Dual Audio"), ranked.map { it.title })
    }

    @Test fun `Dolby Vision without HDR10 and AV1 without a decoder are not chosen ahead of safe versions`() {
        val ranked = CameoAutoSource.rank(listOf(cached("Film 2160p DV"), cached("Film 2160p AV1"),
            cached("Film 1080p x265"), cached("Film 2160p DV HDR10")), fourK)
        assertEquals(listOf("Film 2160p DV HDR10", "Film 1080p x265", "Film 2160p DV"), ranked.map { it.title })
    }

    @Test fun `a 4K encode starts ahead of a 4K remux`() {
        val ranked = CameoAutoSource.rank(listOf(cached("Film 2160p REMUX"), cached("Film 2160p WEB-DL")), fourK)
        assertEquals("Film 2160p WEB-DL", ranked.first().title)
    }

    @Test fun `a version too heavy for the connection starts after every version that fits`() {
        val sources = listOf(cached("Film 2160p BluRay x265 52 GB"), cached("Film 2160p WEB-DL 18 GB"), cached("Film 1080p BluRay 9 GB"))
        assertEquals("Film 2160p BluRay x265 52 GB", CameoAutoSource.rank(sources, fourK).first().title)
        val limit = CameoDeliverySpeed.Limit(ceilingKbit = 32_300, minutes = 97)
        assertEquals(listOf("Film 2160p WEB-DL 18 GB", "Film 1080p BluRay 9 GB", "Film 2160p BluRay x265 52 GB"),
            CameoAutoSource.rank(sources, fourK, limit).map { it.title })
    }

    @Test fun `when every 4K version is too heavy a 1080p version that fits starts and the lightest heavy one follows`() {
        val sources = listOf(cached("Film 2160p REMUX 70 GB"), cached("Film 2160p BluRay 45 GB"), cached("Film 1080p WEB 6 GB"))
        val limit = CameoDeliverySpeed.Limit(ceilingKbit = 32_300, minutes = 97)
        assertEquals(listOf("Film 1080p WEB 6 GB", "Film 2160p BluRay 45 GB", "Film 2160p REMUX 70 GB"),
            CameoAutoSource.rank(sources, fourK, limit).map { it.title })
    }

    @Test fun `a version with no size on offer is never held back`() {
        val sources = listOf(cached("Film 2160p WEB-DL"), cached("Film 1080p WEB 6 GB"))
        val limit = CameoDeliverySpeed.Limit(ceilingKbit = 8_000, minutes = 97)
        assertEquals("Film 2160p WEB-DL", CameoAutoSource.rank(sources, fourK, limit).first().title)
    }

    @Test fun `unknown limits fall back to 4K`() {
        assertEquals(CameoAutoSource.Limit.UHD, CameoAutoSource.Limit.from(null))
        assertEquals(CameoAutoSource.Limit.HD, CameoAutoSource.Limit.from("720p"))
    }
}
