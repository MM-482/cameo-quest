package dev.pov.tv

import org.junit.Assert.assertEquals
import org.junit.Test

class CameoSourceBadgesTest {
    @Test fun `a version shows the picture, range, sound and size its name advertises`() {
        assertEquals(listOf("4K", "Dolby Vision", "Atmos", "21.4 GB"),
            CameoSourceBadges.of("Film.2024.2160p.WEB-DL.DV.HDR.DDP5.1.Atmos-GROUP 💾 21.4 GB"))
        assertEquals(listOf("HD", "5.1", "3.2 GB"), CameoSourceBadges.of("Show.S01E02.1080p.WEB.H264.DDP5.1 3.2 GB"))
        assertEquals(listOf("4K", "HDR10+", "7.1"), CameoSourceBadges.of("Film 2160p HDR10+ TrueHD 7.1"))
        assertEquals("A DVD rip is not Dolby Vision", emptyList<String>(), CameoSourceBadges.of("Film.DVDRip.XviD"))
        assertEquals(listOf("1.5 GB"), CameoSourceBadges.of("Folder 1.5 GiB"))
    }
}
