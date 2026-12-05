package dev.pov.tv

import android.text.Html
import dev.pov.tv.data.Net
import org.json.JSONObject
import java.io.IOException
import java.net.URI
import java.util.Locale

internal enum class CameoPortraitProvider(val sourceLabel: String) {
    COMMONS("Wikimedia Commons"),
    TMDB("The Movie Database (TMDB)"),
}

internal data class CameoPortrait(
    val thumbnailUrl: String,
    val sourceUrl: String,
    val title: String,
    val credit: String,
    val licenseLabel: String,
    val licenseUrl: String,
    val provider: CameoPortraitProvider = CameoPortraitProvider.COMMONS,
)

/** Public image and credit metadata. All requests use the same Commons API endpoint. */
internal class CameoCommonsPortraits(
    private val now: () -> Long = android.os.SystemClock::elapsedRealtime,
    private val get: (String) -> JSONObject = ::fetch,
) {
    private data class Entry(val until: Long, val portrait: CameoPortrait?)
    private val cache = LinkedHashMap<String, Entry>(64, .75f, true)
    private var unavailableUntil = 0L

    @Synchronized fun lookup(filenames: List<String>): Map<String, CameoPortrait> {
        val requested = filenames.mapNotNull(::fileName).distinct().take(MAX_FILES)
        val missing = requested.filter { (cache[it]?.until ?: Long.MIN_VALUE) <= now() }
        for (batch in batches(missing)) {
            if (now() < unavailableUntil) break
            try {
                val reply = get(address(batch))
                if (reply.has("error") || reply.optJSONObject("query") == null) throw IOException("Commons lookup unavailable.")
                val found = parse(batch, reply)
                val time = now()
                batch.forEach { name ->
                    val result = found[name]
                    cache[name] = Entry(time + if (result == null) MISSING_MILLIS else CameoPeopleCache.KEEP_MILLIS, result)
                }
                while (cache.size > CACHE_SIZE) cache.remove(cache.keys.first())
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                break
            } catch (_: Exception) {
                unavailableUntil = now() + RETRY_MILLIS
                break
            }
        }
        val time = now()
        return requested.mapNotNull { name -> cache[name]?.takeIf { it.until > time }?.portrait?.let { name to it } }.toMap()
    }

    private fun batches(names: List<String>): List<List<String>> {
        val groups = mutableListOf<MutableList<String>>()
        var encodedSize = 0
        for (name in names) {
            val cost = Net.encode("File:$name").length + 3
            if (groups.isEmpty() || encodedSize + cost > TITLE_QUERY_LIMIT) {
                groups.add(mutableListOf())
                encodedSize = 0
            }
            groups.last().add(name)
            encodedSize += cost
        }
        return groups
    }

    private fun address(names: List<String>): String = "$API?action=query&format=json&formatversion=2" +
        "&redirects=1&prop=imageinfo&iiprop=url%7Cextmetadata&iilimit=1&iilocalonly=1&iiurlwidth=240" +
        "&iiextmetadatafilter=${Net.encode(FIELDS)}&titles=${Net.encode(names.joinToString("|") { "File:$it" })}"

    companion object {
        private const val API = "https://commons.wikimedia.org/w/api.php"
        private const val COMMONS = "commons.wikimedia.org"
        private const val UPLOAD = "upload.wikimedia.org"
        private const val PROJECT = "https://github.com/MM-482/cameo-android"
        private const val FIELDS = "ObjectName|Artist|Credit|Attribution|AttributionRequired|Copyrighted|License|LicenseShortName|LicenseUrl|NonFree"
        private const val MAX_FILES = 25
        private const val TITLE_QUERY_LIMIT = 6_500
        private const val CACHE_SIZE = 512
        private const val MISSING_MILLIS = 60 * 60 * 1_000L
        private const val RETRY_MILLIS = 30_000L
        private const val MAX_TEXT = 600
        private val unsafeName = setOf('/', '\\', '|', '#', '?', '[', ']', '{', '}', '<', '>')
        private val spaces = Regex("[\\s\\p{Z}]+")
        private val tokenSeparator = Regex("[\\s_-]+")
        private val ccLicensePath = Regex("/licenses/(by|by-sa)/(1\\.0|2\\.0|2\\.5|3\\.0|4\\.0)")
        private val gate = CameoFilmDatabase.Gate()
        val userAgent = "Cameo/${BuildConfig.VERSION_NAME} ($PROJECT) Android"
        val shared = CameoCommonsPortraits()

        private fun fetch(url: String): JSONObject = gate.pass {
            Net.json(url, headers = mapOf("User-Agent" to userAgent))
        }

        fun fileName(value: String): String? = value.trim().takeIf { name ->
            name.isNotEmpty() && name.toByteArray(Charsets.UTF_8).size <= 255 && name != "." && name != ".." &&
                name.none { it in unsafeName || it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() }
        }

        /** Old caches contain a bare URL. Only its filename can be reused for a fresh attribution lookup. */
        fun legacyFile(url: String): String? {
            val address = https(url, COMMONS) ?: return null
            val prefix = "/wiki/Special:FilePath/"
            if (address.rawQuery != "width=240" || !address.path.startsWith(prefix)) return null
            return fileName(address.path.removePrefix(prefix))
        }

        fun cacheRecord(portrait: CameoPortrait): JSONObject = JSONObject()
            .put("u", portrait.thumbnailUrl).put("s", portrait.sourceUrl).put("t", portrait.title)
            .put("a", portrait.credit).put("l", portrait.licenseLabel).put("h", portrait.licenseUrl)

        fun cachedPortrait(row: JSONObject): CameoPortrait? {
            val source = row.optString("s")
            if (sourceName(source) == null) return null
            val thumbnail = thumbnail(row.optString("u")) ?: return null
            val title = cleanText(row.optString("t")) ?: return null
            val credit = cleanText(row.optString("a")) ?: return null
            val label = row.optString("l")
            val href = row.optString("h")
            if (href == source && label == "Public domain") return CameoPortrait(thumbnail, source, title, credit, label, href)
            val license = ccLicense(href) ?: return null
            if (license.label != label) return null
            return CameoPortrait(thumbnail, source, title, credit, label, license.url)
        }

        /** Match normalized/redirected file titles. Response ordering does not identify the requested file. */
        internal fun parse(names: List<String>, response: JSONObject): Map<String, CameoPortrait> {
            val query = response.optJSONObject("query") ?: return emptyMap()
            val paths = mutableMapOf<String, MutableSet<String>>()
            for (key in listOf("normalized", "redirects")) {
                val links = query.optJSONArray(key) ?: continue
                for (index in 0 until minOf(links.length(), MAX_FILES * 2)) {
                    val row = links.optJSONObject(index) ?: continue
                    val from = fileTitle(row.optString("from")) ?: continue
                    val to = fileTitle(row.optString("to")) ?: continue
                    if (from != to) paths.getOrPut(from) { mutableSetOf() }.add(to)
                }
            }
            val pages = query.optJSONArray("pages") ?: return emptyMap()
            val byTitle = (0 until minOf(pages.length(), MAX_FILES)).mapNotNull { index ->
                val page = pages.optJSONObject(index) ?: return@mapNotNull null
                val title = fileTitle(page.optString("title")) ?: return@mapNotNull null
                title to page
            }.groupBy({ it.first }, { it.second })
            return names.mapNotNull { name ->
                val requested = fileTitle("File:$name") ?: return@mapNotNull null
                val canonical = resolve(requested, paths) ?: return@mapNotNull null
                val page = byTitle[canonical]?.singleOrNull() ?: return@mapNotNull null
                portrait(canonical, page)?.let { name to it }
            }.toMap()
        }

        private fun resolve(name: String, paths: Map<String, Set<String>>): String? {
            var title = name
            repeat(5) {
                val alias = paths[title] ?: return title
                title = alias.singleOrNull() ?: return null
            }
            return null
        }

        private fun fileTitle(value: String): String? = value.takeIf { it.startsWith("File:") }
            ?.removePrefix("File:")?.replace('_', ' ')?.let(::fileName)

        fun isThumbnailUrl(raw: String): Boolean = thumbnail(raw) != null

        private fun portrait(name: String, page: JSONObject): CameoPortrait? {
            if (page.optInt("ns", -1) != 6 || page.has("missing") || page.optString("imagerepository") != "local") return null
            val image = page.optJSONArray("imageinfo")?.optJSONObject(0) ?: return null
            if (image.optInt("thumbwidth") !in 1..1024 || image.optInt("thumbheight") !in 1..1024) return null
            val thumbnail = thumbnail(image.optString("thumburl")) ?: return null
            val fields = image.optJSONObject("extmetadata") ?: return null
            fun field(key: String): String = fields.optJSONObject(key)?.optString("value").orEmpty().trim()
            if (truthy(field("NonFree"))) return null
            val source = "https://$COMMONS/wiki/File:${Net.encode(name.replace(' ', '_'))}"
            val shortName = token(field("LicenseShortName"))
            val licenseId = token(field("License"))
            val href = field("LicenseUrl")
            val required = field("AttributionRequired")
            val license = if (href.isEmpty() && shortName == "public-domain" && licenseId in setOf("pd", "public-domain") &&
                falsy(required) && falsy(field("Copyrighted"))) {
                License("Public domain", source, setOf("pd", "public-domain"))
            } else {
                ccLicense(href)?.takeIf { shortName in it.ids && (licenseId.isEmpty() || licenseId in it.ids) } ?: return null
            }
            val objectName = field("ObjectName")
            val title = if (objectName.isEmpty()) cleanText(name) else htmlText(objectName)
            val custom = field("Attribution")
            val artist = field("Artist")
            val suppliedCredit = field("Credit")
            val hasCreator = custom.isNotEmpty() || artist.isNotEmpty()
            if ((license.label.startsWith("CC BY") || truthy(required)) && !hasCreator) return null
            val credit = if (custom.isNotEmpty()) htmlText(custom) ?: return null else {
                val parts = listOf(artist, suppliedCredit).filter(String::isNotEmpty).map { htmlText(it) ?: return null }
                cleanText(parts.distinct().joinToString(" / ")).orEmpty().ifEmpty {
                    if (parts.isNotEmpty()) return null
                    "Wikimedia Commons"
                }
            }
            return CameoPortrait(thumbnail, source, title ?: return null, credit, license.label, license.url)
        }

        private data class License(val label: String, val url: String, val ids: Set<String>)

        private fun ccLicense(url: String): License? {
            val uri = parseUri(url) ?: return null
            if (uri.host != "creativecommons.org" || uri.scheme !in setOf("https", "http") || uri.port != -1 ||
                uri.userInfo != null || uri.rawQuery != null || uri.rawFragment != null) return null
            val path = uri.rawPath.trimEnd('/')
            val match = ccLicensePath.matchEntire(path)
            if (match != null) {
                val (kind, version) = match.destructured
                return License("CC ${kind.uppercase(Locale.ROOT)} $version", "https://creativecommons.org$path/", setOf("cc-$kind-$version"))
            }
            return when (path) {
                "/publicdomain/zero/1.0" -> License("CC0 1.0", "https://creativecommons.org$path/", setOf("cc0", "cc0-1.0"))
                "/publicdomain/mark/1.0" -> License("Public domain", "https://creativecommons.org$path/", setOf("pd", "public-domain", "pdm", "pdm-1.0"))
                else -> null
            }
        }

        private fun thumbnail(raw: String): String? {
            val url = https(raw, UPLOAD) ?: return null
            if (url.rawQuery != null || !url.path.startsWith("/wikipedia/commons/") ||
                url.path.split('/').any { it == "." || it == ".." || '\\' in it } || url.path.any(Char::isISOControl)) return null
            return url.toASCIIString()
        }

        private fun sourceName(raw: String): String? {
            val url = https(raw, COMMONS) ?: return null
            if (url.rawQuery != null || !url.path.startsWith("/wiki/File:")) return null
            return fileName(url.path.removePrefix("/wiki/File:"))
        }

        private fun https(value: String, host: String): URI? = parseUri(value)?.takeIf {
            it.scheme == "https" && it.host == host && it.port == -1 && it.userInfo == null && it.rawFragment == null
        }

        private fun parseUri(value: String): URI? = value.takeIf { it.length in 1..2_048 }
            ?.let { runCatching { URI(it) }.getOrNull() }

        private fun htmlText(value: String): String? = value.takeIf { it.length in 1..4_096 }
            ?.let { cleanText(Html.fromHtml(it, Html.FROM_HTML_MODE_COMPACT).toString()) }

        private fun cleanText(value: String): String? = value.replace(spaces, " ").trim().takeIf { text ->
            text.length in 1..MAX_TEXT && text.none { it.isISOControl() || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' }
        }

        private fun token(value: String): String = value.lowercase(Locale.ROOT).replace(tokenSeparator, "-")
        private fun truthy(value: String): Boolean = token(value) in setOf("true", "1", "yes")
        private fun falsy(value: String): Boolean = token(value) in setOf("false", "0", "no")
    }
}
