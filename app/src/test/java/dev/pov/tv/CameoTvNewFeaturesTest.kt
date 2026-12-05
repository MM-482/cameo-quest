package dev.pov.tv

import android.content.Intent
import android.net.Uri
import dev.pov.tv.data.CatalogApi
import dev.pov.tv.data.MediaItemData
import dev.pov.tv.data.PlaybackIdentity
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class CameoTvNewFeaturesTest {
    private val film = PlaybackIdentity("tt1234567", "movie", "Night Relay")
    private val episode = PlaybackIdentity("tt2345678", "series", "Quiet Atlas", 2, 3)

    @Test fun movieNightReordersAndOnlyConsumesTheExactStartedEpisode() {
        val store = CameoMovieNight(RuntimeEnvironment.getApplication())
        assertTrue(store.playNext(film))
        assertTrue(store.playNext(episode))
        assertFalse(store.playNext(episode.copy(episode = 0)))
        assertEquals(listOf(episode, film), store.entries())
        assertTrue(store.move(episode, 1))
        store.started(episode.copy(episode = 4))
        assertEquals(listOf(film, episode), store.entries())
        store.started(film.copy(title = "Alternate Display Name"))
        assertEquals(episode, CameoMovieNight(RuntimeEnvironment.getApplication()).next())
    }

    @Test fun launcherRowsUseExactPublicIdentitiesAndProfileScopedTokens() {
        val mid = PlaybackStore.Recent("saved-source:secret-data", film.title, film, 210_000, 700_000)
        val finished = mid.copy(identity = episode, position = 690_000)
        val private = mid.copy(identity = film.copy(catalogNamespace = "private-source"))
        val row = CameoTvWatchNext.rows("primary", listOf(mid, finished, private)).single()
        assertEquals(film, row.identity)
        assertEquals(mid.position, row.recent.position)
        assertFalse(row.token.contains("secret"))
        assertNotEquals(row.token, CameoTvWatchNext.rows("guest", listOf(mid)).single().token)
        assertTrue(CameoTvWatchNext.requested(Intent(Intent.ACTION_VIEW, Uri.parse("cameo://watch-next/resume/${row.token}"))))
        assertFalse(CameoTvWatchNext.requested(Intent(Intent.ACTION_VIEW, Uri.parse("https://watch-next/resume/${row.token}"))))
    }

    @Test fun trailerRequiresSameCatalogTitleAndRecognizedPublisher() {
        val id = "n9xhJrPXop4"
        val catalog = CatalogApi {
            JSONObject().put("meta", JSONObject().put("id", film.imdbId).put("type", "movie")
                .put("trailers", JSONArray()
                    .put(JSONObject().put("source", "a234567890b").put("type", "Clip"))
                    .put(JSONObject().put("source", id).put("type", "Trailer"))))
        }
        assertEquals(listOf(id), catalog.trailerIds(MediaItemData(film.imdbId, "movie", film.title)))
        assertTrue(catalog.trailerIds(MediaItemData("tt7654321", "movie", "Other Film")).isEmpty())
        val data = JSONObject().put("title", "Night Relay Official Trailer")
            .put("author_url", "https://www.youtube.com/@WarnerBros")
        assertEquals(id, CameoTrailerPreview.verified(id, data)?.id)
        assertNull(CameoTrailerPreview.verified(id, data.put("author_url", "https://www.youtube.com/@FanEdits")))
        assertNull(CameoTrailerPreview.verified(id, data.put("author_url", "https://www.youtube.com@other.example/@WarnerBros")))
    }
}
