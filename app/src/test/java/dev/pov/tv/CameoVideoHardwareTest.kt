package dev.pov.tv

import dev.pov.tv.CameoVideoHardware.Codec
import dev.pov.tv.CameoVideoHardware.Decoder
import dev.pov.tv.data.SourceItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The two devices' own decoder tables (read from them on 2026-12-06), against release names as they come. */
class CameoVideoHardwareTest {
    private fun cached(title: String) = SourceItem(title, "Torrentio", infoHash = title, cached = true)
    private fun rates(fourK: Int, fullHd: Int, hd: Int) = mapOf(2160 to fourK, 1080 to fullHd, 720 to hd)

    /** Meta Quest 3 (XR2 Gen 2): 4K at 240 for HEVC, AV1 and H.264 (asked up to 120), VP9 4K 60; no 10-bit H.264. */
    private val quest = CameoVideoHardware.Device(listOf(
        Decoder(Codec.HEVC, tenBit = true, fastest = rates(120, 120, 120)),
        Decoder(Codec.AV1, tenBit = true, fastest = rates(120, 120, 120)),
        Decoder(Codec.AVC, tenBit = false, fastest = rates(120, 120, 120)),
        Decoder(Codec.VP9, tenBit = true, fastest = rates(60, 120, 120)),
    ))

    /** The Hisense (MT9689): HEVC and AV1 at 4K 60, H.264 and VP9 at 4K 30 (1080p 120 from the same pixel rate). */
    private val hisense = CameoVideoHardware.Device(listOf(
        Decoder(Codec.HEVC, tenBit = true, fastest = rates(60, 120, 120)),
        Decoder(Codec.AV1, tenBit = true, fastest = rates(60, 120, 120)),
        Decoder(Codec.AVC, tenBit = false, fastest = rates(30, 120, 120)),
        Decoder(Codec.VP9, tenBit = true, fastest = rates(30, 120, 120)),
    ))

    @Test fun `a name says its codec, colour depth, size and frame rate`() {
        val remux = CameoVideoHardware.version(cached("Film.2023.2160p.UHD.BluRay.REMUX.DV.HDR.HEVC.TrueHD.Atmos.7.1"))
        assertEquals(Codec.HEVC, remux.codec); assertEquals(2160, remux.height); assertTrue(remux.tenBit)
        assertEquals(CameoVideoHardware.USUAL_FPS, remux.fps)
        val web = CameoVideoHardware.version(cached("Film 2023 1080p WEB-DL H.264 DDP5.1"))
        assertEquals(Codec.AVC, web.codec); assertEquals(1080, web.height); assertFalse(web.tenBit)
        assertEquals(60, CameoVideoHardware.version(cached("Film 2160p 60fps HDR x265")).fps)
        assertEquals(60, CameoVideoHardware.version(cached("Film 2160p HFR HDR x265")).fps)
        assertEquals(Codec.AV1, CameoVideoHardware.version(cached("Film 2160p WEB-DL AV1 10bit")).codec)
        assertTrue(CameoVideoHardware.version(cached("[Group] Show - 01 (1080p Hi10P x264)")).tenBit)
        // DVDRip is not Dolby Vision.
        assertFalse(CameoVideoHardware.version(cached("Film DVDRip x264")).tenBit)
        assertNull(CameoVideoHardware.version(cached("Film 2160p WEB-DL")).codec)
    }

    @Test fun `the Quest 3 plays every 4K version a film comes in`() {
        for (name in listOf("Film 2160p REMUX DV HDR HEVC", "Film 2160p WEB-DL AV1 10bit", "Film 2160p 60fps HDR x265",
            "Film 2160p WEB-DL H.264", "Film 2160p VP9 HDR", "Film 2160p 120fps HEVC")) {
            assertEquals(name, true, quest.plays(cached(name)))
        }
    }

    @Test fun `the Quest 3 has no hardware for 10-bit H264 so Hi10P anime is held back`() {
        assertEquals(false, quest.plays(cached("[Group] Show - 01 (1080p Hi10P x264)")))
        assertEquals(true, quest.plays(cached("[Group] Show - 01 (1080p HEVC 10bit)")))
    }

    @Test fun `the Hisense keeps up with 4K HEVC at 60 but H264 and VP9 only at 30`() {
        assertEquals(true, hisense.plays(cached("Film 2160p 60fps HDR x265")))
        assertEquals(true, hisense.plays(cached("Film 2160p WEB-DL H.264")))
        assertEquals(false, hisense.plays(cached("Film 2160p 60fps WEB-DL H.264")))
        assertEquals(false, hisense.plays(cached("Film 2160p 60fps VP9")))
        assertEquals(false, hisense.plays(cached("Film 2160p 120fps HEVC")))
    }

    @Test fun `what a name does not say is never held against it`() {
        assertNull(quest.plays(cached("Film 2160p WEB-DL")))
        assertNull(hisense.plays(cached("Film x264")))
        assertNull(hisense.plays(cached("Film 480p Hi10P x264")))
    }

    @Test fun `a codec with no hardware decoder at all is held back from 720p up`() {
        val noAv1 = CameoVideoHardware.Device(listOf(Decoder(Codec.HEVC, tenBit = true, fastest = rates(60, 60, 60))))
        assertEquals(false, noAv1.plays(cached("Film 720p AV1")))
        assertEquals(true, noAv1.plays(cached("Film 720p HEVC")))
    }

    @Test fun `Play starts a version the hardware keeps up with before one it does not`() {
        val tv = CameoAutoSource.Preferences(CameoAutoSource.Limit.UHD, englishAudio = true, av1Decoder = true, hardware = hisense)
        val sources = listOf(cached("Film 2160p 60fps WEB-DL H.264"), cached("Film 1080p WEB-DL H.264"), cached("Film 2160p HDR x265"))
        assertEquals(listOf("Film 2160p HDR x265", "Film 1080p WEB-DL H.264", "Film 2160p 60fps WEB-DL H.264"),
            CameoAutoSource.rank(sources, tv).map { it.title })
        // The Quest 3 keeps up with all of them: the best quality starts first, in the list's own order.
        val headset = tv.copy(hardware = quest)
        assertEquals("Film 2160p 60fps WEB-DL H.264", CameoAutoSource.rank(sources, headset).first().title)
    }

    @Test fun `a version the hardware cannot play comes after one too heavy for the connection`() {
        val tv = CameoAutoSource.Preferences(CameoAutoSource.Limit.UHD, englishAudio = true, av1Decoder = true, hardware = hisense)
        val sources = listOf(cached("Film 2160p 60fps VP9 20 GB"), cached("Film 2160p REMUX HEVC 60 GB"))
        val limit = CameoDeliverySpeed.Limit(ceilingKbit = 40_000, minutes = 120)
        assertEquals(listOf("Film 2160p REMUX HEVC 60 GB", "Film 2160p 60fps VP9 20 GB"),
            CameoAutoSource.rank(sources, tv, limit).map { it.title })
    }

    @Test fun `the Quest 3 reads further ahead and the TVs keep Media3's own buffer`() {
        val mb = 1024L * 1024
        assertNull(CameoDevicePower.media3BufferBytes(192 * mb))
        assertNull(CameoDevicePower.media3BufferBytes(256 * mb))
        assertEquals((256 * mb).toInt(), CameoDevicePower.media3BufferBytes(512 * mb))
        assertEquals(128 * 1024, CameoDevicePower.readAheadKiB(strong = false, memoryBytes = 8 * 1024 * mb, capableTv = true))
        // The Hisense: 2.4 GB.
        assertEquals(64 * 1024, CameoDevicePower.readAheadKiB(strong = false, memoryBytes = 2458 * mb, capableTv = true))
    }
}
