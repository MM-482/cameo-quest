package dev.pov.tv

import org.junit.Assert.*
import org.junit.Test

class CameoTvJumpToTest {
    @Test fun initialsAndReleaseGroupsSelectTheFirstMatchingLoadedTitle() {
        val sections = CameoTvJumpIndex.sections(listOf(
            CameoTvJumpEntry("first-e", "Éclair", "2004"),
            CameoTvJumpEntry("first-non-latin", "東京", ""),
            CameoTvJumpEntry("first-a", "Avanti", "1998"),
            CameoTvJumpEntry("another-e", "Echo", "2001"),
            CameoTvJumpEntry("newer-a", "À toute vitesse", "2004-05-20"),
            CameoTvJumpEntry("first-e", "Duplicate title", "2012"),
            CameoTvJumpEntry("latest", "Zulu", "2023"),
            CameoTvJumpEntry("invalid-year", "1984", "store2020"),
            CameoTvJumpEntry("", "Skipped", "2030"),
        ))
        assertEquals(3, sections.size)
        assertEquals(listOf(
            CameoTvJumpGroup("A", "first-a", 2),
            CameoTvJumpGroup("E", "first-e", 2),
            CameoTvJumpGroup("Z", "latest", 1),
            CameoTvJumpGroup("#", "first-non-latin", 2),
        ), sections[0].groups)
        assertEquals(listOf(
            CameoTvJumpGroup("2023", "latest", 1),
            CameoTvJumpGroup("2004", "first-e", 2),
            CameoTvJumpGroup("2001", "another-e", 1),
            CameoTvJumpGroup("1998", "first-a", 1),
        ), sections[1].groups)
        assertEquals(listOf(
            CameoTvJumpGroup("2020s", "latest", 1),
            CameoTvJumpGroup("2000s", "first-e", 3),
            CameoTvJumpGroup("1990s", "first-a", 1),
        ), sections[2].groups)
    }

    @Test fun noLoadedTitlesCreateNoGroupsAndMissingYearCreatesNoDateSection() {
        assertTrue(CameoTvJumpIndex.sections(emptyList()).isEmpty())
        val sections = CameoTvJumpIndex.sections(listOf(CameoTvJumpEntry("loaded", "Zulu")))
        assertEquals(listOf(CameoTvJumpGroup("Z", "loaded", 1)), sections.single().groups)
    }
}
