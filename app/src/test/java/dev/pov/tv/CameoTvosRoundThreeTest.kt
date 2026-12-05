package dev.pov.tv

import dev.pov.tv.data.CatalogApi
import dev.pov.tv.data.MediaItemData
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class CameoTvosRoundThreeTest {
    private val context get() = RuntimeEnvironment.getApplication()

    @Test fun `Home snapshot keeps the lists for the next start and expires`() {
        val movies = listOf(MediaItemData("tt0000001", "movie", "First", "2026", "https://p/1", "https://b/1", "About", listOf("Drama"), "100 min", "7.1"))
        val shows = listOf(MediaItemData("tt0000002", "series", "Second"))
        val now = 1_000_000_000_000L
        CameoHomeSnapshot.save(context, movies, shows, now)
        val read = requireNotNull(CameoHomeSnapshot.read(context, now + 60_000L))
        assertEquals(movies, read.movies)
        assertEquals("Second", read.series.single().title)
        assertTrue(CameoHomeSnapshot.same(movies, read.movies))
        assertFalse(CameoHomeSnapshot.same(movies, shows))
        assertNull(CameoHomeSnapshot.read(context, now + CameoHomeSnapshot.MAX_AGE_MS + 1))
    }

    @Test fun `people search keeps actors and directors in match order and drops everyone else`() {
        fun entity(id: String, name: String, human: Boolean, job: String) = JSONObject()
            .put("id", id)
            .put("labels", JSONObject().put("en", JSONObject().put("value", name)))
            .put("claims", JSONObject()
                .put("P31", JSONArray().put(snak(if (human) "Q5" else "Q11424")))
                .put("P106", JSONArray().put(snak(job))))
        val entities = JSONObject()
            .put("Q10", entity("Q10", "Anna Actor", true, "Q33999"))
            .put("Q11", entity("Q11", "Dan Director", true, "Q2526255"))
            .put("Q12", entity("Q12", "Some Film", false, "Q33999"))
            .put("Q13", entity("Q13", "Pat Painter", true, "Q1028181"))
        val api = CameoCreditsApi(CatalogApi(context)) { address ->
            if ("wbsearchentities" in address) JSONObject().put("search", JSONArray()
                .put(JSONObject().put("id", "Q11")).put(JSONObject().put("id", "Q12"))
                .put(JSONObject().put("id", "Q10")).put(JSONObject().put("id", "Q13")))
            else JSONObject().put("entities", entities)
        }
        val people = api.searchPeople("an")
        assertTrue("too short to search", people.isEmpty())
        val found = api.searchPeople("anna")
        assertEquals(listOf("Dan Director" to "director", "Anna Actor" to "cast"), found.map { it.name to it.role })
    }

    @Test fun `an AV1 version plays in Media3 when the TV has an AV1 hardware decoder`() {
        val name = "Film.2024.2160p.WEB-DL.AV1.Opus.5.1-GROUP"
        assertTrue(PlaybackEngineRouting.isAv1Name(name))
        assertFalse(PlaybackEngineRouting.isAv1Name("Film.2024.2160p.WEB-DL.HEVC.DDP5.1"))
        assertFalse("AV10 is not AV1", PlaybackEngineRouting.isAv1Name("Film.AV10.2160p"))
        assertTrue("LibVLC's own codec description", PlaybackEngineRouting.isAv1Name("aomedia's av1 video"))
        val url = "https://cdn.example.invalid/dl/123"
        assertEquals(PlaybackEngine.MEDIA3, PlaybackEngineRouting.choose(PlaybackEngine.VLC, url, false, name, hardwareAv1 = true).engine)
        assertEquals("No hardware decoder: VLC keeps it", PlaybackEngine.VLC,
            PlaybackEngineRouting.choose(PlaybackEngine.VLC, url, false, name, hardwareAv1 = false).engine)
        assertEquals(PlaybackEngine.VLC, PlaybackEngineRouting.choose(PlaybackEngine.VLC, url, false, "Film.HEVC", hardwareAv1 = true).engine)
    }

    private fun snak(id: String) = JSONObject().put("mainsnak", JSONObject().put("datavalue", JSONObject().put("value", JSONObject().put("id", id))))
}
