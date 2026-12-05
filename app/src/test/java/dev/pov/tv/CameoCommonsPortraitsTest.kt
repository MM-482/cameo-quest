package dev.pov.tv

import dev.pov.tv.data.CatalogApi
import dev.pov.tv.data.MediaItemData
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.IOException

private const val SOURCE = "https://commons.wikimedia.org/wiki/File:Sample_portrait.jpg"
private const val THUMBNAIL = "https://upload.wikimedia.org/wikipedia/commons/thumb/a/a1/Sample_portrait.jpg/250px-Sample_portrait.jpg"

internal fun fixtureCastPortrait() = CameoPortrait(THUMBNAIL, SOURCE, "Sample portrait", "A. Photographer",
    "CC BY-SA 4.0", "https://creativecommons.org/licenses/by-sa/4.0/")

@RunWith(RobolectricTestRunner::class)
class CameoCommonsPortraitsTest {
    @Test fun `normalized and redirected titles keep the correct photos and custom credits`() {
        val alias = "sample_alias.jpg"
        val response = reply(
            page("Other photo.jpg", fields = mapOf("Artist" to "B. Photographer", "Credit" to "Photo collection")),
            page(fields = mapOf("Artist" to "Original name", "Credit" to "Private label replacement",
                "Attribution" to "<a href=\"https://example.invalid\">A. Photographer</a>", "ObjectName" to "Sample portrait",
                "LicenseUrl" to "http://creativecommons.org/licenses/by-sa/4.0/")),
        )
        response.getJSONObject("query").apply {
            put("normalized", JSONArray().put(JSONObject().put("from", "File:$alias").put("to", "File:Sample alias.jpg")))
            put("redirects", JSONArray().put(JSONObject().put("from", "File:Sample alias.jpg").put("to", "File:Sample portrait.jpg")))
        }
        val found = CameoCommonsPortraits.parse(listOf(alias, "Other photo.jpg", "Wrong name.jpg"), response)
        assertEquals(fixtureCastPortrait(), found[alias])
        assertEquals("B. Photographer / Photo collection", found["Other photo.jpg"]?.credit)
        assertFalse(found.containsKey("Wrong name.jpg"))
    }

    @Test fun `missing ambiguous and unsafe license results stay unpictured`() {
        val examples = listOf(
            page(fields = mapOf("Artist" to "")),
            page(fields = mapOf("LicenseUrl" to "https://creativecommons.org/licenses/by-nc/4.0/")),
            page(fields = mapOf("License" to "cc-by-sa-3.0")),
            page(fields = mapOf("LicenseUrl" to "https://creativecommons.org.example.invalid/licenses/by-sa/4.0/")),
            page(fields = mapOf("NonFree" to "true")),
            page(thumbnail = "https://upload.wikimedia.org/wikipedia/commons/%2e%2e/external.jpg"),
            page(thumbnail = "https://upload.wikimedia.org.example.invalid/wikipedia/commons/image.jpg"),
            page().put("imagerepository", "shared"),
            page().also { it.getJSONArray("imageinfo").getJSONObject(0).put("thumbwidth", 4_000) },
        )
        for (row in examples) assertTrue(CameoCommonsPortraits.parse(listOf("Sample portrait.jpg"), reply(row)).isEmpty())
        assertTrue(CameoCommonsPortraits.parse(listOf("Sample portrait.jpg"), reply(page(), page())).isEmpty())
    }

    @Test fun `CC0 and explicitly declared public domain preserve the source and rights terms`() {
        val cc0 = page("Free portrait.jpg", fields = mapOf("Artist" to "", "LicenseShortName" to "CC0 1.0",
            "LicenseUrl" to "https://creativecommons.org/publicdomain/zero/1.0/", "License" to "cc0", "AttributionRequired" to "false"))
        val public = page("Public portrait.jpg", fields = mapOf("LicenseShortName" to "Public domain", "LicenseUrl" to "",
            "License" to "pd", "AttributionRequired" to "false", "Copyrighted" to "false"))
        val ambiguous = page("Claimed portrait.jpg", fields = mapOf("LicenseShortName" to "Public domain", "LicenseUrl" to "",
            "License" to "pd", "AttributionRequired" to "false"))
        val found = CameoCommonsPortraits.parse(listOf("Free portrait.jpg", "Public portrait.jpg", "Claimed portrait.jpg"),
            reply(cc0, public, ambiguous))
        assertEquals("CC0 1.0", found["Free portrait.jpg"]?.licenseLabel)
        assertEquals("Wikimedia Commons", found["Free portrait.jpg"]?.credit)
        val publicPhoto = requireNotNull(found["Public portrait.jpg"])
        assertEquals("Public domain", publicPhoto.licenseLabel)
        assertEquals(publicPhoto.sourceUrl, publicPhoto.licenseUrl)
        assertEquals(publicPhoto, CameoCommonsPortraits.cachedPortrait(CameoCommonsPortraits.cacheRecord(publicPhoto)))
        assertNull(found["Claimed portrait.jpg"])
    }

    @Test fun `one bounded request loads the distinct local filenames and cached results are reused`() {
        var requests = 0
        val api = CameoCommonsPortraits(now = { 0L }) { address ->
            requests++
            assertTrue(address.startsWith("https://commons.wikimedia.org/w/api.php?"))
            assertTrue("formatversion=2" in address && "prop=imageinfo" in address && "iiurlwidth=240" in address)
            assertTrue("titles=File%3ASample%20portrait.jpg%7CFile%3ASecond%20portrait.jpg" in address)
            assertFalse("Unused" in address)
            reply(page())
        }
        val names = listOf("Sample portrait.jpg", "Second portrait.jpg", "Sample portrait.jpg", "Unused|Injection.jpg")
        assertEquals(setOf("Sample portrait.jpg"), api.lookup(names).keys)
        assertEquals(setOf("Sample portrait.jpg"), api.lookup(names).keys)
        assertEquals(1, requests)
    }

    @Test fun `legacy cached credits retain people and only load photos after attribution succeeds`() {
        val key = "credits:movie:tt1234567"
        val file = File.createTempFile("legacy-portrait", ".json")
        try {
            val rows = JSONArray().put(JSONObject().put("i", "Q10").put("n", "Anna Actor").put("r", "cast")
                .put("p", "https://commons.wikimedia.org/wiki/Special:FilePath/Sample%20portrait.jpg?width=240").put("c", "Protagonist"))
            file.writeText(JSONObject().put(key, JSONObject().put("t", 1_000L).put("v", rows)).toString())
            var now = 1_000L
            var requests = 0
            val thumbnails = CameoCommonsPortraits(now = { now }) {
                if (requests++ == 0) throw IOException("Offline")
                reply(page(fields = mapOf("ObjectName" to "Sample portrait")))
            }
            val disk = CameoPeopleCache(file) { now }
            val catalog = CatalogApi { address ->
                assertEquals("https://cinemeta-live.strem.io/meta/movie/tt1234567.json", address)
                JSONObject()
            }
            val api = CameoCreditsApi(catalog, disk, thumbnails) { error("Unexpected Wikidata call") }
            val item = MediaItemData("tt1234567", "movie", "Sample film")
            val offline = api.credits(item).single()
            assertEquals("Q10", offline.id)
            assertEquals("Protagonist", offline.character)
            assertEquals("Sample portrait.jpg", offline.portraitFile)
            assertNull(offline.portrait)
            assertNull(api.credits(item).single().portrait)
            assertEquals(1, requests)
            now += 31_000L
            assertEquals(fixtureCastPortrait(), api.credits(item).single().portrait)
            assertEquals(fixtureCastPortrait(), CameoPeopleCache(file) { now }.people(key)?.single()?.portrait)
        } finally {
            file.delete()
            File(file.path + ".new").delete()
        }
    }

    private fun page(
        name: String = "Sample portrait.jpg",
        thumbnail: String = THUMBNAIL,
        fields: Map<String, String> = emptyMap(),
    ): JSONObject {
        val defaults = mapOf("Artist" to "A. Photographer", "LicenseShortName" to "CC BY-SA 4.0",
            "LicenseUrl" to "https://creativecommons.org/licenses/by-sa/4.0/", "License" to "cc-by-sa-4.0")
        val metadata = JSONObject()
        (defaults + fields).forEach { (key, value) -> metadata.put(key, JSONObject().put("value", value)) }
        val image = JSONObject().put("thumburl", thumbnail).put("thumbwidth", 250).put("thumbheight", 375).put("extmetadata", metadata)
        return JSONObject().put("ns", 6).put("title", "File:$name").put("imagerepository", "local").put("imageinfo", JSONArray().put(image))
    }

    private fun reply(vararg pages: JSONObject) = JSONObject().put("query", JSONObject().put("pages", JSONArray(pages.toList())))
}
