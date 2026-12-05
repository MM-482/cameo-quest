package dev.pov.tv

import android.content.Context
import dev.pov.tv.data.ApiException
import dev.pov.tv.data.MediaItemData
import dev.pov.tv.data.Net
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * The way to the public film database (Wikidata), which tells Cameo who is in a title and what else they are in.
 *
 * Its operators limit how often an app may ask. Since 2026 an app that does not say who runs it gets ten requests
 * a minute; one that names a contact (an email or web address) in its User-Agent gets two hundred. Whatever the
 * limit, they ask for one request at a time and under five a second, and for an app that is refused to wait as
 * long as the reply says.
 *
 * So every request goes through here: one at a time, a little apart, and after a refusal nothing more is sent until
 * the time the service named has passed. What the caller gets then is a plain sentence saying how long to wait.
 */
internal object CameoFilmDatabase {
    /**
     * Who the service's operators can reach about this app, as their rules ask: an email address or a web address.
     * The owner of this app chose this public page on 2026-12-03. Empty would mean the lower limit applies.
     */
    const val CONTACT = "https://github.com/MM-482"

    val identified: Boolean get() = CONTACT.isNotBlank()

    /** The service's own format: name/version (contact) platform. */
    fun userAgent(version: String): String =
        if (identified) "Cameo/$version ($CONTACT) Android" else "Cameo-Android/$version"

    internal const val SPACING_MILLIS = 220L
    /** A refusal that asks for no longer than this is simply waited out. */
    internal const val PATIENCE_SECONDS = 3

    private val gate = Gate()

    fun fetch(address: String): JSONObject = gate.pass {
        Net.json(address, headers = mapOf("User-Agent" to userAgent(BuildConfig.VERSION_NAME)))
    }

    /** One request at a time, [SPACING_MILLIS] apart, and none while the service has said to stay away. */
    internal class Gate(
        private val now: () -> Long = android.os.SystemClock::elapsedRealtime,
        private val pause: (Long) -> Unit = Thread::sleep,
    ) {
        private var lastAt = Long.MIN_VALUE / 2
        private var refusedUntil = Long.MIN_VALUE / 2

        @Synchronized fun <T> pass(request: () -> T): T {
            var retried = false
            while (true) {
                val wait = refusedUntil - now()
                if (wait > 0) throw refusal(wait)
                val gap = lastAt + SPACING_MILLIS - now()
                if (gap > 0) pause(gap)
                try {
                    return request().also { lastAt = now() }
                } catch (refused: ApiException) {
                    lastAt = now()
                    if (refused.code != 429) throw refused
                    // The reply says how long; without that the service's rule is at least five seconds.
                    val seconds = refused.retryAfterSeconds.takeIf { it > 0 } ?: 5
                    if (seconds <= PATIENCE_SECONDS && !retried) {
                        retried = true
                        pause(seconds * 1_000L)
                        continue
                    }
                    refusedUntil = now() + seconds * 1_000L
                    throw refusal(seconds * 1_000L)
                }
            }
        }

        private fun refusal(millis: Long): ApiException {
            val seconds = ((millis + 999) / 1_000).toInt().coerceAtLeast(1)
            val time = if (seconds == 1) "a second" else "$seconds seconds"
            return ApiException(429, "The film database allows only a few lookups a minute. Try again in $time.",
                retryAfterSeconds = seconds)
        }
    }
}

/**
 * What the film database said about titles and people, kept for two weeks, so the same question is not asked
 * twice. It holds public facts only: titles, names and credited portraits.
 */
internal class CameoPeopleCache(private val file: File?, private val now: () -> Long = System::currentTimeMillis) {
    private val entries = LinkedHashMap<String, Pair<Long, JSONArray>>(64, .75f, true)
    private var loaded = false

    @Synchronized fun people(key: String): List<CameoPersonCredit>? = read(key)?.let { rows ->
        (0 until rows.length()).mapNotNull { index ->
            val row = rows.optJSONObject(index) ?: return@mapNotNull null
            val portrait = row.optJSONObject("p")?.let { CameoCommonsPortraits.cachedPortrait(it) }
            val filename = CameoCommonsPortraits.fileName(row.optString("f")) ?: CameoCommonsPortraits.legacyFile(row.optString("p"))
            CameoPersonCredit(row.optString("i"), row.optString("n"), row.optString("r"), portrait, row.optString("c"), filename)
        }
    }

    @Synchronized fun putPeople(key: String, people: List<CameoPersonCredit>) = write(key, JSONArray().apply {
        people.forEach {
            val portrait = it.portrait?.takeIf { photo -> photo.provider == CameoPortraitProvider.COMMONS }
            put(JSONObject().put("i", it.id).put("n", it.name).put("r", it.role).put("c", it.character)
                .put("p", portrait?.let { photo -> CameoCommonsPortraits.cacheRecord(photo) }).put("f", it.portraitFile))
        }
    })

    @Synchronized fun titles(key: String): List<MediaItemData>? = read(key)?.let { rows ->
        (0 until rows.length()).mapNotNull { index ->
            val row = rows.optJSONObject(index) ?: return@mapNotNull null
            val id = row.optString("i")
            MediaItemData(id, row.optString("t"), row.optString("n"), row.optString("y"),
                poster = "https://images.metahub.space/poster/medium/$id/img")
        }
    }

    @Synchronized fun putTitles(key: String, titles: List<MediaItemData>) = write(key, JSONArray().apply {
        titles.forEach { put(JSONObject().put("i", it.imdbId).put("t", it.type).put("n", it.title).put("y", it.year)) }
    })

    private fun read(key: String): JSONArray? {
        load()
        val (at, rows) = entries[key] ?: return null
        if (now() - at !in 0..KEEP_MILLIS) { entries.remove(key); return null }
        return rows
    }

    private fun write(key: String, rows: JSONArray) {
        load()
        entries[key] = now() to rows
        while (entries.size > LIMIT) entries.remove(entries.keys.first())
        val target = file ?: return
        runCatching {
            val rows = mutableListOf<Pair<String, JSONObject>>()
            var remaining = MAX_CACHE_BYTES - 3
            for ((name, value) in entries.entries.reversed()) {
                val row = JSONObject().put("t", value.first).put("v", value.second)
                val size = JSONObject.quote(name).toByteArray(Charsets.UTF_8).size + row.toString().toByteArray(Charsets.UTF_8).size + 2
                if (size > remaining) break
                rows += name to row
                remaining -= size
            }
            val all = JSONObject()
            rows.asReversed().forEach { (name, value) -> all.put(name, value) }
            val draft = File(target.path + ".new")
            draft.writeText(all.toString())
            if (!draft.renameTo(target)) { target.delete(); draft.renameTo(target) }
        }
    }

    private fun load() {
        if (loaded) return
        loaded = true
        val saved = file?.takeIf { it.isFile && it.length() < MAX_CACHE_BYTES } ?: return
        runCatching {
            val all = JSONObject(saved.readText())
            all.keys().forEach { name ->
                val row = all.optJSONObject(name) ?: return@forEach
                val rows = row.optJSONArray("v") ?: return@forEach
                entries[name] = row.optLong("t") to rows
            }
            while (entries.size > LIMIT) entries.remove(entries.keys.first())
        }
    }

    companion object {
        const val KEEP_MILLIS = 14L * 24 * 60 * 60 * 1000
        const val LIMIT = 300
        private const val MAX_CACHE_BYTES = 4 * 1024 * 1024
        @Volatile private var shared: CameoPeopleCache? = null

        fun of(context: Context): CameoPeopleCache = shared ?: synchronized(this) {
            shared ?: CameoPeopleCache(File(context.applicationContext.cacheDir, "film-database-people.json")).also { shared = it }
        }
    }
}
