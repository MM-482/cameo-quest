package dev.pov.tv.data

import java.net.URI
import java.util.Locale
import org.json.JSONObject

/** Stremio stream protocol adapter; torrent transfers are performed by TorBox, never on-device. */
class SourceResolver internal constructor(
    private val sourceEndpoint: () -> String,
    private val torbox: SourceTorBox,
    private val publicJson: (String) -> JSONObject = { Net.json(it) },
    private val monotonicNanos: () -> Long = System::nanoTime,
    private val pause: (Long) -> Unit = Thread::sleep
) {
    constructor(store: SecureStore, torbox: TorBoxApi) : this({ store.get("sources.endpoint") }, ApiSourceTorBox(torbox))
    /** Fetching choices is read-only: checking the TorBox cache does not create a transfer. */
    fun sources(identity: PlaybackIdentity, expectedRevision: String? = null): List<SourceItem> = sourceChoices(identity, true, expectedRevision)

    /** Other accounts must not inherit TorBox cache claims or perform TorBox account requests. */
    fun sourcesUncached(identity: PlaybackIdentity): List<SourceItem> = sourceChoices(identity, false)

    private fun sourceChoices(identity: PlaybackIdentity, checkTorBox: Boolean, expectedRevision: String? = null): List<SourceItem> {
        SourceIdentityPolicy.catalog(identity)
        val cacheRevision = if (checkTorBox) expectedRevision ?: torbox.accountRevision() else null
        val endpoint = endpoint(sourceEndpoint())
        val id = if (identity.type == "series") {
            "${identity.imdbId}:${identity.season}:${identity.episode}"
        } else identity.imdbId
        val payload = try {
            publicJson("$endpoint/stream/${identity.type}/$id.json")
        } catch (_: Exception) {
            throw IllegalStateException("The source provider could not be reached. Try again or check the source endpoint in Settings.")
        }
        val streams = payload.optJSONArray("streams") ?: return emptyList()
        val provider = URI(endpoint).host
        val choices = (0 until minOf(streams.length(), 300)).mapNotNull { index ->
            val stream = streams.optJSONObject(index) ?: return@mapNotNull null
            // Header-dependent URLs cannot be represented by SourceItem yet; never silently discard headers.
            if (stream.optJSONObject("behaviorHints")?.optJSONObject("proxyHeaders") != null) return@mapNotNull null
            val hash = stream.optString("infoHash").lowercase(Locale.ROOT).takeIf(HASH::matches).orEmpty()
            val direct = stream.optString("url").takeIf(::isHttps).orEmpty()
            if (hash.isBlank() && direct.isBlank()) return@mapNotNull null
            val description = stream.optString("description").ifBlank { stream.optString("title") }
            val filename = stream.optJSONObject("behaviorHints")?.optString("filename").orEmpty()
            val title = filename.ifBlank { description.lineSequence().firstOrNull().orEmpty() }
                .ifBlank { stream.optString("name").ifBlank { "Video source" } }.take(500)
            if (EpisodeFilename.isSourceMismatch(title, identity, direct)) {
                return@mapNotNull null
            }
            val fileIndex = if (stream.has("fileIdx") && !stream.isNull("fileIdx")) {
                stream.optInt("fileIdx", -1).takeIf { it >= 0 }
            } else null
            SourceItem(
                title = title,
                provider = provider,
                infoHash = hash,
                fileIndex = fileIndex,
                directUrl = direct,
                detail = listOf(stream.optString("name"), description.lineSequence().drop(1).joinToString(" · "))
                    .filter { it.isNotBlank() }.joinToString(" · ").take(800)
            )
        }.distinctBy { Triple(it.infoHash, it.fileIndex, it.directUrl) }
        if (!checkTorBox) return choices.map { it.copy(cached = false) }
        val cached = mutableSetOf<String>()
        var cacheAvailable = true
        try {
            choices.map { it.infoHash }.filter { it.isNotBlank() }.distinct().chunked(40).forEach {
                cached += torbox.forRevision(requireNotNull(cacheRevision)).cached(it).map { hash -> hash.lowercase(Locale.ROOT) }
            }
        } catch (_: Exception) {
            cacheAvailable = false
        }
        return choices.map { source ->
            source.copy(
                cached = source.infoHash in cached,
                detail = if (!cacheAvailable && source.infoHash.isNotBlank() && source.infoHash !in cached) {
                    listOf(source.detail, "Cache status unavailable").filter { it.isNotBlank() }.joinToString(" · ")
                } else source.detail
            )
        }.sortedByDescending { it.cached }
    }

    /** Called only after the user selects a source. May add that source to the user's TorBox library. */
    fun prepare(source: SourceItem, identity: PlaybackIdentity, expectedRevision: String? = null): PreparedSource {
        SourceIdentityPolicy.selected(source, identity)
        val revision = expectedRevision ?: torbox.accountRevision()
        if (expectedRevision != null && torbox.accountRevision() != expectedRevision) {
            throw ApiException(401, "The TorBox account changed. Reopen this source or cloud folder.")
        }
        val session = torbox.forRevision(revision)
        if (source.directUrl.isNotBlank()) {
            require(isHttps(source.directUrl)) { "Only HTTPS video sources are supported." }
            return PreparedSource.Direct(source.directUrl, identity)
        }
        val hash = source.infoHash.lowercase(Locale.ROOT)
        require(HASH.matches(hash)) { "The selected source has no valid torrent hash." }
        val transfer = session.addMagnet(hash)
        // Cached transfers normally expose files immediately. Uncached transfers stay in TorBox;
        // a bounded wait keeps the UI from spinning indefinitely and never deletes user transfers.
        val deadline = monotonicNanos() + 20_000_000_000L
        do {
            if (Thread.currentThread().isInterrupted) throw InterruptedException("Source preparation was cancelled.")
            val folder = try {
                session.folder("torrents", transfer)
            } catch (error: ApiException) {
                // A freshly accepted transfer may not have appeared in the library yet.
                if (error.code == 404 || error.errorKey == "ITEM_NOT_FOUND") null else throw error
            }
            if (folder != null && folder.ready && folder.files.isNotEmpty()) {
                check(folder.id == transfer && folder.kind == "torrents") { "TorBox returned a different transfer. Open the selected file in your cloud library." }
                val videos = folder.files.map { VideoCandidate(it.id, it.name, it.size) }
                val eligible = EpisodeFilename.choices(videos, source.title, identity)
                val files = eligible.map { CloudFile(it.id, it.name, it.size) }
                val preferred = EpisodeFilename.preferredId(eligible, source.title) ?: files.singleOrNull()?.id
                return PreparedSource.Files(folder, files, identity, preferred)
            }
            val remaining = deadline - monotonicNanos()
            if (remaining <= 0) break
            pause(minOf(1_500, (remaining + 999_999) / 1_000_000))
        } while (!Thread.currentThread().isInterrupted)
        throw IllegalStateException("This transfer is not ready to play yet. It remains in your TorBox library; try again once TorBox has finished processing it.")
    }

    /** Compatibility for callers that can handle only a single, unambiguous stream. */
    fun resolve(source: SourceItem, identity: PlaybackIdentity, expectedRevision: String? = null): String {
        val revision = expectedRevision ?: torbox.accountRevision()
        return when (val prepared = prepare(source, identity, revision)) {
            is PreparedSource.Direct -> prepared.url
            is PreparedSource.Files -> {
                val file = prepared.automaticFile ?: throw IllegalStateException("This source contains multiple video versions. Choose a video file before playing.")
                val url = torbox.forRevision(revision).streamUrl(prepared.folder.kind, prepared.folder.id, file.id)
                require(isHttps(url)) { "TorBox did not return a supported HTTPS playback link." }
                url
            }
        }
    }

    private fun endpoint(value: String): String {
        val candidate = value.trim().ifEmpty { DEFAULT_ENDPOINT }.removeSuffix("/").removeSuffix("/manifest.json")
        require(candidate.length <= 4_096 && isHttps(candidate)) { "Enter a valid HTTPS Stremio add-on endpoint." }
        val uri = URI(candidate)
        require(uri.query == null && uri.fragment == null) { "Use the add-on base URL or manifest URL, without a query or fragment." }
        return candidate.trimEnd('/')
    }

    private fun isHttps(value: String): Boolean = try {
        val uri = URI(value)
        uri.scheme.equals("https", true) && !uri.host.isNullOrBlank() && uri.userInfo == null
    } catch (_: Exception) { false }

    private companion object {
        const val DEFAULT_ENDPOINT = "https://torrentio.strem.fun"
        val HASH = Regex("[a-f0-9]{40}")
    }
}

internal data class VideoCandidate(val id: Long, val name: String, val size: Long)

/** The adapter never treats a provider's zero-based file index as a TorBox file ID. */
internal interface SourceTorBox {
    fun accountRevision(): String = ""
    fun forRevision(revision: String): SourceTorBox = this
    fun cached(hashes: List<String>): Set<String>
    fun addMagnet(hash: String): Long
    fun folder(kind: String, id: Long): CloudFolder
    fun streamUrl(kind: String, folderId: Long, fileId: Long): String
}

/** Production requests bind to one account; default methods keep existing offline mocks compatible. */
private class ApiSourceTorBox(private val api: TorBoxApi, private val revision: String? = null) : SourceTorBox {
    override fun accountRevision() = api.accountRevision()
    override fun forRevision(revision: String): SourceTorBox = ApiSourceTorBox(api, revision)
    override fun cached(hashes: List<String>) = api.cached(hashes, revision)
    override fun addMagnet(hash: String) = api.addMagnet(hash, revision)
    override fun folder(kind: String, id: Long) = api.folder(kind, id, revision)
    override fun streamUrl(kind: String, folderId: Long, fileId: Long) = api.streamUrl(kind, folderId, fileId, revision)
}

/** File selection intentionally does not equate a provider's zero-based fileIdx with a TorBox file id. */
internal object EpisodeFilename {
    private val videoExtension = Regex("(?i)\\.(mkv|mp4|m4v|avi|mov|ts|m2ts|mts|webm|mpg|mpeg|wmv|flv)$")
    private val sample = Regex("(?i)(?:^|[/\\\\ ._-])(?:sample|featurette|proof)(?:[/\\\\ ._-]|$)|(?:^|[/\\\\])(?:extras|trailers)[/\\\\]|[ ._-]trailer\\.[a-z0-9]+$")
    private val seasonEpisode = Regex("(?i)(?:^|[^a-z0-9])s(\\d{1,2})[ ._-]*e(\\d{1,3})((?:(?:[ ._-]*(?:-|to)[ ._-]*e?\\d{1,3})|(?:[ ._-]*e\\d{1,3}))*)")
    private val crossEpisode = Regex("(?i)(?:^|[^a-z0-9])(\\d{1,2})x(\\d{1,3})(?:[ ._-]*-[ ._-]*(\\d{1,3}))?(?=$|[^0-9])")
    private val tailEpisode = Regex("(?i)(?:[ ._-]*(?:-|to)[ ._-]*e?(\\d{1,3}))|(?:[ ._-]*e(\\d{1,3}))")


    private val movieCrossEpisode = Regex("""(?i)(?:^|[^a-z0-9])\d{1,2}x\d{2,3}(?=$|[^a-z0-9])""")
    private val episodeLabel = Regex("""(?i)(?:^|[^a-z0-9])(?:episode|ep)[ ._-]*\d{1,3}(?:v\d{1,2})?(?=$|[^a-z0-9])""")
    private val seasonLabel = Regex("""(?i)(?:^|[^a-z0-9])season[ ._-]+\d{1,2}(?=$|[^a-z0-9])""")
    private val episodeWord = Regex("""(?i)\bepisode\b""")
    private val releaseGroup = Regex("""^(?:\s*\[[^\[\]]+]\s*)+""")
    private val releaseTail = Regex(
        """(?i)(?:\s*\[[^\[\]]*]|\s*\([^()]*(?:\d{3,4}p|bluray|web-dl)[^()]*\)|[ ._-]+(?:\d{3,4}p|[xh]26[45]|hevc|av1|4k|uhd|bluray|bdrip|webrip|web-dl|remux|aac|flac|dual[ ._-]audio))+$""",
    )
    private val detachedNumber = Regex("""(?i)^(.+?)\s+[-–—]\s*(\d{1,3})(?:v\d{1,2})?(?:\s*[-–—]\s*(\d{1,3})(?:v\d{1,2})?)?$""")
    private val siblingNumber = Regex("""(?i)^(?:(.+?)[ ._-]+)?(\d{1,3})(?:v\d{1,2})?$""")
    private val moviePart = Regex("""(?i)(?:^|[ ._-])(?:part|pt|disc|disk|cd|volume|vol)$""")


    private data class MovieOrdinal(val franchise: String, val number: Int, val explicitLabel: Boolean)

    private val filmNumber = Regex("""\b(?:movie|film|part) *(0*[1-9]\d?|viii|vii|vi|iv|iii|ii|ix|i|v|x)\b""")
    private val terminalNumber = Regex(""" (0*[1-9]\d?|viii|vii|vi|iv|iii|ii|ix|i|v|x)$""")
    private val romanNumbers = listOf("i", "ii", "iii", "iv", "v", "vi", "vii", "viii", "ix", "x")
    private val accentMarks = Regex("""\p{M}+""")

    // Two verified compilation installments, keyed by their independent movie IMDb IDs.
    // aot-portal.com/en/animation/ and jfdb.jp/en/title/5691 document both film labels.
    private val titanMovieNumbers = mapOf("tt3646944" to 1, "tt3646946" to 2)
    private val titanTitles = mapOf(
        1 to listOf("crimson bow and arrow", "guren no yumiya", "紅蓮の弓矢"),
        2 to listOf("wings of freedom", "jiyu no tsubasa", "jiyuu no tsubasa", "自由の翼"),
    )
    private val titanFranchises = setOf("attack on titan", "shingeki no kyojin", "進撃の巨人")

    private fun movieInstallmentMismatch(name: String, identity: PlaybackIdentity): Boolean {
        val key = movieKey(releaseName(name))
        val offered = movieOrdinal(key)
        val titanNumber = titanMovieNumbers[identity.imdbId]?.takeIf { identity.catalogNamespace.isBlank() }
        if (titanNumber != null) {
            val titles = titanTitles.getValue(titanNumber)
            val counterpart = titanTitles.getValue(if (titanNumber == 1) 2 else 1)
            val aliasKey = movieKey(name)
            if (counterpart.any { hasPhrase(aliasKey, it) } && titles.none { hasPhrase(aliasKey, it) }) return true
            // A label after a complete film name may identify a split file, not a sequel.
            if (offered != null && offered.explicitLabel && offered.franchise in titanFranchises &&
                offered.number != titanNumber) return true
        }
        val expected = movieOrdinal(movieKey(identity.title))
        return expected != null && offered != null && expected.franchise == offered.franchise &&
            (expected.explicitLabel || offered.explicitLabel) && expected.number != offered.number
    }

    private fun movieOrdinal(key: String): MovieOrdinal? {
        val label = filmNumber.find(key)
        val number = label ?: terminalNumber.find(key) ?: return null
        val prefix = key.take(number.range.first).trim()
        if (prefix.length < 3) return null
        val value = number.groupValues[1]
        return MovieOrdinal(prefix, value.toIntOrNull() ?: (romanNumbers.indexOf(value) + 1), label != null)
    }

    private fun movieKey(value: String): String =
        filenameKey(java.text.Normalizer.normalize(value, java.text.Normalizer.Form.NFD).replace(accentMarks, ""))

    private fun hasPhrase(name: String, phrase: String): Boolean = (" " + name + " ").contains(" " + phrase + " ")

    private val sceneReleaseYear = Regex("""\b((?:19|20)\d{2})(?= (?:\d{3,4}p|4k|uhd|bluray|bdrip|web ?(?:rip|dl))\b)""")
    private val genericTitleWords = setOf("unknown", "unlabeled", "video", "file", "source", "movie", "film", "feature", "stream", "release")
    private val titanMovieYears = mapOf(1 to 2014, 2 to 2015)

    private fun movieReleaseYearMismatch(name: String, identity: PlaybackIdentity): Boolean {
        val number = titanMovieNumbers[identity.imdbId]?.takeIf { identity.catalogNamespace.isBlank() } ?: return false
        val key = movieKey(name.substringAfterLast('/').substringAfterLast('\\').replace(releaseGroup, ""))
        val claim = sceneReleaseYear.find(key) ?: return false
        val year = claim.groupValues[1].toInt()
        // A nearby release date can be local distribution. Recognized film and franchise names
        // also override a later remaster/encode year; the exact counterpart guard runs first.
        if (kotlin.math.abs(year - titanMovieYears.getValue(number)) <= 1) return false
        if (hasPhrase(key, "aot") || hasPhrase(key, "shingeki") || titanFranchises.any { hasPhrase(key, it) } ||
            titanTitles.getValue(number).any { hasPhrase(key, it) } || movieTitleMatches(name, identity.title)) return false
        return key.take(claim.range.first).trim().split(' ').count { word ->
            word.length >= 3 && word.any(Char::isLetter) && word !in genericTitleWords
        } >= 2
    }

    fun isSourceMismatch(name: String, identity: PlaybackIdentity, directUrl: String = ""): Boolean {
        fun mismatch(label: String) = when (identity.type) {
            "movie" -> isMovieMismatch(label, identity)
            "series" -> isExplicitMismatch(label, identity.season, identity.episode)
            else -> false
        }
        if (mismatch(name)) return true
        if (directUrl.isBlank()) return false
        // Opaque paths do not identify a file. Only use a decoded final video filename.
        val filename = runCatching { URI(directUrl).path?.substringAfterLast('/') }.getOrNull().orEmpty()
        return videoExtension.containsMatchIn(filename) && mismatch(filename)
    }

    private fun isMovieMismatch(name: String, identity: PlaybackIdentity): Boolean {
        if (movieInstallmentMismatch(name, identity) || movieReleaseYearMismatch(name, identity)) return true
        val title = identity.title
        if (seasonEpisode.containsMatchIn(name) || movieCrossEpisode.containsMatchIn(name)) return true
        if (episodeLabel.containsMatchIn(name) && !(episodeWord.containsMatchIn(title) && movieTitleMatches(name, title))) return true
        if (seasonLabel.containsMatchIn(name) && !(seasonLabel.containsMatchIn(title) && movieTitleMatches(name, title))) return true
        val number = detachedNumber.matchEntire(releaseName(name)) ?: return false
        val prefix = number.groupValues[1]
        val range = number.groupValues[3].isNotEmpty()
        return (range || number.groupValues[2].length >= 2) && !moviePart.containsMatchIn(prefix) && !movieTitleMatches(name, title)
    }

    private data class NumberedVideo(val id: Long, val stem: String, val number: Int, val padded: Boolean)

    private fun movieChoices(files: List<VideoCandidate>, identity: PlaybackIdentity): List<VideoCandidate> {
        val title = identity.title
        val candidates = files.filterNot { isMovieMismatch(it.name, identity) }
        // Anime packs sometimes expose only numbered leaves, without an S/E marker or title.
        // Treat adjacent releases with a shared stem and padded numbers as corroborating evidence.
        val numbered = candidates.mapNotNull { file ->
            val name = releaseName(file.name)
            val match = siblingNumber.matchEntire(name) ?: return@mapNotNull null
            val prefix = match.groupValues[1]
            if (moviePart.containsMatchIn(prefix) || movieTitleMatches(file.name, title)) return@mapNotNull null
            val number = match.groupValues[2]
            NumberedVideo(file.id, filenameKey(prefix), number.toInt(), number.length > 1 && number.startsWith('0'))
        }
        val episodicIds = numbered.groupBy { it.stem }.values.flatMap { group ->
            val numbers = group.map { it.number }.distinct().sorted()
            if (group.any { it.padded } && numbers.zipWithNext().any { (a, b) -> b == a + 1 }) group.map { it.id }
            else emptyList()
        }.toSet()
        return candidates.filterNot { it.id in episodicIds }.ifEmpty {
            val cause = when {
                files.any { movieInstallmentMismatch(it.name, identity) } -> "a different movie installment"
                files.any { movieReleaseYearMismatch(it.name, identity) } -> "a release for a different movie"
                else -> "TV episode files"
            }
            throw IllegalStateException("This transfer contains $cause. Choose another source for this movie or browse files in your cloud library.")
        }
    }

    private fun releaseName(value: String): String = value.substringAfterLast('/').substringAfterLast('\\')
        .replace(videoExtension, "").replace(releaseGroup, "").replace(releaseTail, "").trim()

    private fun movieTitleMatches(name: String, title: String): Boolean {
        val key = " " + filenameKey(name) + " "
        val exact = filenameKey(title)
        if (exact.isNotBlank() && key.contains(" " + exact + " ")) return true
        val subtitle = filenameKey(title.substringAfterLast(" - ", title.substringAfterLast(':', "")))
        return subtitle.length >= 12 && subtitle.count { it == ' ' } >= 2 && key.contains(" " + subtitle + " ")
    }

    fun isExplicitMismatch(name: String, season: Int, episode: Int): Boolean {
        val markers = episodes(name)
        return markers.isNotEmpty() && (season to episode) !in markers
    }

    /** Preserve every eligible edition, in service order; choice belongs to the user. */
    fun choices(files: List<VideoCandidate>, sourceTitle: String, identity: PlaybackIdentity): List<VideoCandidate> {
        val videos = files.filter { it.id >= 0 && videoExtension.containsMatchIn(it.name) && !sample.containsMatchIn(it.name) }
        if (videos.isEmpty()) throw IllegalStateException("This transfer does not contain a playable video file yet.")
        if (videos.groupBy { it.id }.any { (_, entries) -> entries.distinct().size > 1 }) {
            throw IllegalStateException("TorBox returned conflicting video file identifiers. Refresh the cloud folder before selecting a file.")
        }
        val unique = videos.distinctBy { it.id }
        if (identity.type == "movie") return movieChoices(unique, identity)
        val matches = unique.filter { (identity.season to identity.episode) in episodes(it.name) }
        if (matches.isNotEmpty()) return matches
        val exact = unique.filter { filenameKey(it.name) == filenameKey(sourceTitle) && !isExplicitMismatch(it.name, identity.season, identity.episode) }
        if (exact.size == 1) return exact
        if (unique.size == 1 && !isExplicitMismatch(unique[0].name, identity.season, identity.episode)) return unique
        if (unique.all { isExplicitMismatch(it.name, identity.season, identity.episode) }) {
            throw IllegalStateException("This source contains a different episode. Choose another source.")
        }
        throw IllegalStateException("This pack's episode files could not be matched safely. Select the correct file and identify its episode from TorBox Cloud.")
    }

    fun preferredId(files: List<VideoCandidate>, sourceTitle: String): Long? =
        files.filter { filenameKey(it.name) == filenameKey(sourceTitle) }.singleOrNull()?.id

    fun select(files: List<VideoCandidate>, sourceTitle: String, identity: PlaybackIdentity): VideoCandidate {
        val playable = files.filter { videoExtension.containsMatchIn(it.name) && !sample.containsMatchIn(it.name) }
        if (playable.isEmpty()) throw IllegalStateException("This transfer does not contain a playable video file yet.")
        val videos = if (identity.type == "movie") {
            movieChoices(playable, identity)
        } else playable
        val exact = videos.filter { filenameKey(it.name) == filenameKey(sourceTitle) }
        if (exact.size == 1 && (identity.type != "series" || !isExplicitMismatch(exact[0].name, identity.season, identity.episode))) {
            return exact[0]
        }
        if (identity.type == "series") {
            val matched = videos.filter { (identity.season to identity.episode) in episodes(it.name) }
            if (matched.size == 1) return matched[0]
            if (matched.size > 1) throw IllegalStateException("This pack has multiple files for the selected episode. Choose another source or select the file from TorBox Cloud.")
        }
        if (videos.size == 1) {
            val only = videos[0]
            if (identity.type == "series" && isExplicitMismatch(only.name, identity.season, identity.episode)) {
                throw IllegalStateException("This source contains a different episode. Choose another source.")
            }
            return only
        }
        throw IllegalStateException("This pack contains multiple videos and the correct file could not be identified safely. Choose another source or select a file from TorBox Cloud.")
    }

    private fun filenameKey(value: String): String = value.substringAfterLast('/').substringAfterLast('\\')
        .replace(videoExtension, "").lowercase(Locale.ROOT).replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    private fun episodes(name: String): Set<Pair<Int, Int>> {
        val found = mutableSetOf<Pair<Int, Int>>()
        seasonEpisode.findAll(name).forEach { match ->
            val season = match.groupValues[1].toInt()
            var previous = match.groupValues[2].toInt()
            found += season to previous
            tailEpisode.findAll(match.groupValues[3]).forEach { tail ->
                val rangeEnd = tail.groupValues[1].toIntOrNull()
                if (rangeEnd != null) {
                    // Bound ranges to avoid accepting malformed huge packs as every possible episode.
                    if (rangeEnd >= previous && rangeEnd - previous <= 100) {
                        for (episode in previous..rangeEnd) found += season to episode
                    }
                    previous = rangeEnd
                } else {
                    previous = tail.groupValues[2].toInt()
                    found += season to previous
                }
            }
        }
        crossEpisode.findAll(name).forEach { match ->
            val season = match.groupValues[1].toInt()
            val start = match.groupValues[2].toInt()
            val end = match.groupValues[3].toIntOrNull() ?: start
            if (end >= start && end - start <= 100) for (episode in start..end) found += season to episode
        }
        return found
    }
}
