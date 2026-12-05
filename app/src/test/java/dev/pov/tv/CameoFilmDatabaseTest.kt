package dev.pov.tv

import dev.pov.tv.data.ApiException
import dev.pov.tv.data.MediaItemData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class CameoFilmDatabaseTest {
    private class Clock(var at: Long = 1_000L) {
        val pauses = mutableListOf<Long>()
        fun gate() = CameoFilmDatabase.Gate({ at }, { pauses += it; at += it })
    }

    @Test fun `requests go one after another a little apart`() {
        val clock = Clock()
        val gate = clock.gate()
        assertEquals("a", gate.pass { clock.at += 10; "a" })
        assertEquals("b", gate.pass { "b" })
        assertEquals(listOf(CameoFilmDatabase.SPACING_MILLIS), clock.pauses)
    }

    @Test fun `after a refusal nothing is sent until the time the service named, and the viewer is told how long`() {
        val clock = Clock()
        val gate = clock.gate()
        var sent = 0
        val refuse = { sent++; throw ApiException(429, "busy", retryAfterSeconds = 43) }
        val first = runCatching { gate.pass<String>(refuse) }.exceptionOrNull() as ApiException
        assertEquals(429, first.code)
        assertTrue(first.message, first.message!!.contains("43 seconds"))
        clock.at += 10_000
        val second = runCatching { gate.pass { sent++; "x" } }.exceptionOrNull() as ApiException
        assertTrue(second.message, second.message!!.contains("33 seconds"))
        assertEquals("Only the refused request went out", 1, sent)
        clock.at += 33_000
        assertEquals("x", gate.pass { sent++; "x" })
        assertEquals(2, sent)
    }

    @Test fun `a refusal of a few seconds is waited out once`() {
        val clock = Clock()
        val gate = clock.gate()
        var sent = 0
        val reply = gate.pass { if (sent++ == 0) throw ApiException(429, "busy", retryAfterSeconds = 2) else "done" }
        assertEquals("done", reply)
        assertEquals(listOf(2_000L), clock.pauses)
        try {
            gate.pass<String> { throw ApiException(429, "busy", retryAfterSeconds = 2) }
            fail("A second refusal in a row is reported")
        } catch (refused: ApiException) { assertEquals(429, refused.code) }
    }

    @Test fun `other failures pass through as they are`() {
        val failure = runCatching { Clock().gate().pass<String> { throw ApiException(500, "down") } }.exceptionOrNull() as ApiException
        assertEquals(500, failure.code)
    }

    @Test fun `Cameo names its contact in the service's own format`() {
        // name/version (contact) platform, where the contact is a web address or an email address.
        assertTrue(CameoFilmDatabase.identified)
        assertEquals("Cameo/1.2 (${CameoFilmDatabase.CONTACT}) Android", CameoFilmDatabase.userAgent("1.2"))
        assertTrue(CameoFilmDatabase.CONTACT.startsWith("https://") || CameoFilmDatabase.CONTACT.matches(Regex("[^@ ]+@[^@ ]+")))
    }

    @Test fun `answers are kept on disk for two weeks and then asked for again`() {
        val file = File.createTempFile("people", ".json").apply { delete() }
        try {
            var now = 1_000_000L
            val people = listOf(CameoPersonCredit("Q201", "Alex Same", "cast", fixtureCastPortrait(), "The lead"))
            val titles = listOf(MediaItemData("tt1234567", "movie", "Original film", "2001"))
            CameoPeopleCache(file) { now }.apply { putPeople("credits:movie:tt1234567", people); putTitles("films:P161:Q201", titles) }
            val reopened = CameoPeopleCache(file) { now }
            assertEquals(people, reopened.people("credits:movie:tt1234567"))
            assertEquals(listOf("tt1234567" to "Original film"), reopened.titles("films:P161:Q201")!!.map { it.imdbId to it.title })
            assertNull(reopened.people("credits:movie:tt7654321"))
            now += CameoPeopleCache.KEEP_MILLIS + 1
            assertNull(reopened.people("credits:movie:tt1234567"))
        } finally { file.delete(); File(file.path + ".new").delete() }
    }
}
