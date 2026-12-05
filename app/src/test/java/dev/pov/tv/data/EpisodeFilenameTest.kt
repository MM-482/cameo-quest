package dev.pov.tv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EpisodeFilenameTest {
    private val episode = PlaybackIdentity("tt0903747", "series", "Example Show", 1, 2)

    @Test fun selectsRequestedEpisodeInsteadOfLargestFile() {
        val files = listOf(
            VideoCandidate(10, "Example.Show.S01E01.mkv", 8_000_000),
            VideoCandidate(20, "Example.Show.S01E02.mkv", 2_000_000)
        )
        assertEquals(20L, EpisodeFilename.select(files, "Example Show Season 1", episode).id)
    }

    @Test fun sampleIsNeverSelectedAsTheOnlyVideo() {
        expectFailure { EpisodeFilename.select(listOf(VideoCandidate(0, "sample.mkv", 1_000)), "Sample", episode) }
    }

    @Test fun duplicateEpisodeVersionsAreAmbiguousWithoutExactFilename() {
        val files = listOf(
            VideoCandidate(1, "Example.Show.S01E02.720p.mkv", 2_000),
            VideoCandidate(2, "Example.Show.S01E02.1080p.mkv", 4_000)
        )
        expectFailure { EpisodeFilename.select(files, "Example Show", episode) }
        assertEquals(2L, EpisodeFilename.select(files, "Example.Show.S01E02.1080p.mkv", episode).id)
    }

    @Test fun wrongSingleEpisodeIsRejected() {
        expectFailure {
            EpisodeFilename.select(listOf(VideoCandidate(0, "Example.Show.S02E02.mp4", 2_000)), "Example Show", episode)
        }
    }

    @Test fun episodeRangeAndConsecutiveEpisodeTagsIncludeRequestedEpisode() {
        assertFalse(EpisodeFilename.isExplicitMismatch("Example.S01E01-E03.mkv", 1, 2))
        assertFalse(EpisodeFilename.isExplicitMismatch("Example.S01E01E02.mkv", 1, 2))
        assertTrue(EpisodeFilename.isExplicitMismatch("Example.S01E01E02.mkv", 1, 3))
        assertFalse(EpisodeFilename.isExplicitMismatch("Example.1x02.mkv", 1, 2))
        assertTrue(EpisodeFilename.isExplicitMismatch("Example.2x02.mkv", 1, 2))
    }

    @Test fun multiMoviePackRequiresAnExactFilename() {
        val movie = PlaybackIdentity("tt0133093", "movie", "The Matrix")
        val files = listOf(VideoCandidate(1, "The.Matrix.1999.mkv", 3_000), VideoCandidate(2, "The.Matrix.Reloaded.mkv", 4_000))
        expectFailure { EpisodeFilename.select(files, "The Matrix Collection", movie) }
        assertEquals(1L, EpisodeFilename.select(files, "The Matrix 1999", movie).id)
    }

    @Test fun legitimateTrailerParkTitleIsPlayable() {
        val movie = PlaybackIdentity("tt0384254", "movie", "Trailer Park Boys")
        assertEquals(1L, EpisodeFilename.select(listOf(VideoCandidate(1, "Trailer.Park.Boys.2006.mkv", 3_000)), movie.title, movie).id)
    }


    @Test fun `movie packs keep numbered installments title numbers and separate named films`() {
        val movie = PlaybackIdentity("tt3646944", "movie", "Attack on Titan: Crimson Bow and Arrow")
        val files = listOf(
            VideoCandidate(1, "[Anime Time] Attack on Titan - 01-25 [1080p].mkv", 3_000),
            VideoCandidate(2, "Attack.on.Titan.Crimson.Bow.and.Arrow.Disc.01.mkv", 4_000),
            VideoCandidate(3, "Attack.on.Titan.Crimson.Bow.and.Arrow.Disc.02.mkv", 4_000),
            VideoCandidate(4, "Other Feature 2015 2160p.mkv", 4_000),
            VideoCandidate(5, "Elusive.Movie.4x3.720p.mkv", 4_000),
        )
        assertEquals(listOf(2L, 3L, 4L, 5L), EpisodeFilename.choices(files, "Film collection", movie).map { it.id })
        val starWars = PlaybackIdentity("tt0120915", "movie", "Star Wars: Episode I - The Phantom Menace")
        assertFalse(EpisodeFilename.isSourceMismatch("Star Wars Episode 1 The Phantom Menace 1080p.mkv", starWars))
        assertFalse(EpisodeFilename.isSourceMismatch("Apollo - 13 [1080p].mkv", movie.copy(title = "Apollo 13")))
        assertTrue(EpisodeFilename.isSourceMismatch("Attack on Titan (Season 1)", movie))
        assertTrue(EpisodeFilename.isSourceMismatch("Attack on Titan - Episode 6", movie))
        assertTrue(EpisodeFilename.isSourceMismatch("Film source", movie, "https://fixture.invalid/Attack%20on%20Titan%20-%2001%20%5B1080p%5D.mkv"))
    }


    @Test fun `verified Attack on Titan movie aliases keep the two compilations separate`() {
        val first = PlaybackIdentity("tt3646944", "movie", "Attack on Titan: Crimson Bow and Arrow")
        val second = PlaybackIdentity("tt3646946", "movie", "Attack on Titan: Wings of Freedom")
        val wrong = "[Anime Time] Attack on Titan Movie 02 - Jiyuu no Tsubasa.mkv"
        val good = "[Anime Time] Shingeki no Kyojin Movie 01 - Guren no Yumiya.mkv"
        assertTrue(EpisodeFilename.isSourceMismatch(wrong, first))
        assertTrue(EpisodeFilename.isSourceMismatch("Shingeki no Kyojin - Jiyū no Tsubasa.mkv", first))
        assertTrue(EpisodeFilename.isSourceMismatch("Shingeki no Kyojin [Jiyuu no Tsubasa].mkv", first))
        assertTrue(EpisodeFilename.isSourceMismatch("Attack on Titan: Wings of Freedom.mkv", first))
        assertTrue(EpisodeFilename.isSourceMismatch("Shingeki no Kyojin Film II.mkv", first))
        assertTrue(EpisodeFilename.isSourceMismatch(good, second))
        assertFalse(EpisodeFilename.isSourceMismatch(good, first))
        assertFalse(EpisodeFilename.isSourceMismatch(wrong, second))
        assertFalse(EpisodeFilename.isSourceMismatch("Crimson Bow and Arrow - Part 02.mkv", first))
        assertFalse(EpisodeFilename.isSourceMismatch("Unlabeled video.mkv", first))
        assertFalse(EpisodeFilename.isSourceMismatch("Wings of Freedom.mkv", first.copy(catalogNamespace = "independent-addon")))

        val files = listOf(
            VideoCandidate(22, wrong, 3_000),
            VideoCandidate(42, good, 4_000),
            VideoCandidate(59, "Movie feature 1080p.mkv", 4_100),
        )
        assertEquals(listOf(42L, 59L), EpisodeFilename.choices(files, "Movie collection", first).map { it.id })
        expectFailure { EpisodeFilename.select(listOf(files.first()), wrong, first) }
    }

    @Test fun `explicit film numbers are compared only within that franchise`() {
        val movie = PlaybackIdentity("tt1234567", "movie", "Example Saga Part II")
        assertTrue(EpisodeFilename.isSourceMismatch("[Release] Example Saga Movie 1 [1080p].mkv", movie))
        assertFalse(EpisodeFilename.isSourceMismatch("Example Saga Part 02 - Disc 1.mkv", movie))
        assertFalse(EpisodeFilename.isSourceMismatch("Another Collection Film I.mkv", movie))
        assertFalse(EpisodeFilename.isSourceMismatch("Example feature 1080p.mkv", movie))
    }

    @Test fun `a clearly named conflicting scene release is filtered only for the verified film pair`() {
        val first = PlaybackIdentity("tt3646944", "movie", "Attack on Titan: Crimson Bow and Arrow")
        val foreign = "I Religeoux La Pelicula 2019 1080p WEBRip 10bit.mkv"
        assertTrue(EpisodeFilename.isSourceMismatch(foreign, first))
        assertTrue(EpisodeFilename.isSourceMismatch(foreign, first.copy(imdbId = "tt3646946", title = "Attack on Titan: Wings of Freedom")))
        assertFalse(EpisodeFilename.isSourceMismatch(foreign, first.copy(imdbId = "tt1234567")))
        assertFalse(EpisodeFilename.isSourceMismatch(foreign, first.copy(catalogNamespace = "independent-addon")))
        assertFalse(EpisodeFilename.isSourceMismatch("I Religeoux La Pelicula 1080p.mkv", first))
        assertFalse(EpisodeFilename.isSourceMismatch("Unlabeled video 2019 1080p.mkv", first))
        assertFalse(EpisodeFilename.isSourceMismatch("Guren no Yumiya 2019 1080p.mkv", first))
        assertFalse(EpisodeFilename.isSourceMismatch("AOT 2024 2160p.mkv", first))
        assertFalse(EpisodeFilename.isSourceMismatch("Local release name 2015 1080p.mkv", first))

        val actual = VideoCandidate(43, "Guren no Yumiya 2021 1080p.mkv", 4_100)
        assertEquals(listOf(actual),
            EpisodeFilename.choices(listOf(VideoCandidate(42, foreign, 4_000), actual), "Source listing", first))
    }

    private fun expectFailure(block: () -> Unit) {
        var failed = false
        try { block() } catch (_: IllegalStateException) { failed = true }
        assertTrue("Expected an ambiguous or mismatched video to be rejected", failed)
    }
}
