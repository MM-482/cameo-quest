package dev.pov.tv

import android.content.ContentResolver
import android.net.Uri
import dev.pov.tv.data.DesktopMediaEntry
import dev.pov.tv.data.DesktopServiceHub
import dev.pov.tv.data.MediaItemData
import dev.pov.tv.data.PlaybackIdentity
import dev.pov.tv.data.ProviderHub
import java.util.Locale

internal data class CameoLibraryAvailability(
    val entry: CameoLibraryEntry,
    val label: String,
    val ready: Boolean = true,
)

internal data class CameoUnifiedTitle(
    val title: String,
    val item: MediaItemData?,
    val identity: PlaybackIdentity?,
    val sources: List<CameoLibraryAvailability>,
    val episodes: List<CameoUnifiedTitle> = emptyList(),
) {
    val available: Boolean get() = sources.any { it.ready } || episodes.any { it.available }
}

internal data class CameoTvLibraryPage(
    val titles: List<CameoUnifiedTitle>,
    val unavailableConnections: Int = 0,
    val limited: Boolean = false,
) {
    /** A series row is a display grouping only. Every source still belongs to its own exact episode. */
    val visibleTitles: List<CameoUnifiedTitle> by lazy {
        val grouped = titles.filter { seriesKey(it) != null }.groupBy { seriesKey(it) }
        val displayed = mutableSetOf<Pair<String, String>>()
        titles.mapNotNull { title ->
            val key = seriesKey(title) ?: return@mapNotNull title
            if (!displayed.add(key)) return@mapNotNull null
            val members = grouped.getValue(key)
            val direct = members.firstOrNull { it.identity?.episode == 0 }
            val main = direct ?: title
            val episodes = members.filter { (it.identity?.episode ?: 0) > 0 }.sortedWith(
                compareBy<CameoUnifiedTitle> { it.identity?.season == 0 }
                    .thenBy { it.identity?.season }.thenBy { it.identity?.episode }
            )
            if (episodes.isEmpty()) main else main.copy(
                identity = main.identity?.copy(season = 0, episode = 0),
                sources = direct?.sources.orEmpty(), episodes = episodes,
            )
        }.sortedByDescending { it.available }
    }

    private val readyByPublicTitle by lazy {
        visibleTitles.mapNotNull { title ->
            val identity = title.identity?.takeIf {
                it.catalogNamespace.isBlank() && it.imdbId.matches(Regex("tt[0-9]{5,12}"))
            } ?: return@mapNotNull null
            val ready = when (identity.type) {
                "movie" -> title.available && identity.season == 0 && identity.episode == 0
                "series" -> title.episodes.any { it.available }
                else -> false
            }
            if (ready) (identity.type to identity.imdbId) to title else null
        }.toMap()
    }

    val availableTitles: Set<Pair<String, String>> get() = readyByPublicTitle.keys
    fun availableTitle(item: MediaItemData): CameoUnifiedTitle? = readyByPublicTitle[item.type to item.imdbId]

    private fun seriesKey(title: CameoUnifiedTitle): Pair<String, String>? = title.identity?.takeIf {
        it.type == "series" && it.imdbId.isNotBlank() && "://" !in it.imdbId && "://" !in it.catalogNamespace &&
            (it.catalogNamespace.isNotBlank() || it.imdbId.matches(Regex("tt[0-9]{5,12}")))
    }?.let { it.catalogNamespace to it.imdbId }
}

internal object CameoTvLibraryIndex {
    private data class Identity(val namespace: String, val type: String, val id: String, val season: Int, val episode: Int)

    /** Inspect one library snapshot on a worker. Source playback resolves through the existing adapters. */
    fun load(
        resolver: ContentResolver,
        library: CameoLibraryStore,
        desktopServices: DesktopServiceHub,
        providers: ProviderHub,
    ): CameoTvLibraryPage {
        val local = library.local()
        val pinned = library.watchlist()
        val saved = (pinned + library.playlists().flatMap { it.entries }).distinctBy { it.id }
        val sources = mutableListOf<CameoLibraryAvailability>()
        var failures = 0
        var limited = false
        val registeredUris = local.mapTo(mutableSetOf()) { it.uri }
        val downloads = CameoDownloads.list().filter { it.kind == "video" && it.status == "completed" && registeredUris.add(it.destination) }
        val files = local.map { it to "Imported file" } + downloads.map { download ->
            CameoLibraryEntry("download:${download.id}", download.name, "local", download.destination) to "Downloaded file"
        }
        files.forEach { (entry, label) ->
            val readable = runCatching { resolver.openFileDescriptor(Uri.parse(entry.uri), "r")?.use { true } ?: false }.getOrDefault(false)
            sources += CameoLibraryAvailability(entry, if (readable) label else "File unavailable", readable)
        }
        val connections = runCatching { desktopServices.connections() }.getOrElse { failures++; emptyList() }
            .filter { it.kind in setOf("jellyfin", "emby", "plex", "webdav", "seedr") }
        limited = limited || connections.size > 5
        connections.take(5).forEach { connection ->
            runCatching {
                val root = desktopServices.browse(connection.id)
                val nested = if (connection.kind == "plex") root.asSequence().filter { it.directory }.take(4)
                    .flatMap { desktopServices.browse(connection.id, it.id).asSequence() }.take(151).toList()
                else root
                limited = limited || nested.size > 150 || root.any { it.directory } && connection.kind in setOf("webdav", "seedr", "plex")
                nested.asSequence().filterNot { it.directory }.filter { entry ->
                    entry.media != null || entry.name.substringAfterLast('.').lowercase(Locale.ROOT) in VIDEO_EXTENSIONS
                }.take(150).forEach { item ->
                    val exact = savedServerEntry(connection.id, item)
                    val savedMatch = saved.firstOrNull { it.id == exact.id && it.accountRevision == exact.accountRevision }
                        ?.identity ?: exact.identity
                    sources += CameoLibraryAvailability(exact.copy(identity = savedMatch), connection.label)
                }
            }.onFailure { failures++ }
        }
        val matchedProviders = saved.filter { it.kind == "provider" && it.fileId.isNotBlank() }
            .associateBy { listOf(it.providerId, it.folderId, it.fileId, it.accountRevision) }
        val cloud = ProviderHub.SPECS.filter { it.cloud }
        cloud.forEach { spec ->
            runCatching {
                if (!providers.connected(spec.id)) return@runCatching
                val revision = providers.accountRevision(spec.id)
                val folders = providers.cloud(spec.id, expectedRevision = revision)
                limited = limited || folders.any { it.directory } || folders.size > 40
                folders.asSequence().filter { it.ready && !it.directory }.take(40).forEach { folder ->
                    folder.files.asSequence().filter { it.name.substringAfterLast('.').lowercase(Locale.ROOT) in VIDEO_EXTENSIONS }
                        .take(25).forEach { file ->
                            val savedFile = matchedProviders[listOf(spec.id, folder.id, file.id, revision)]
                            val entry = savedFile ?: CameoLibraryEntry(
                                "provider:${spec.id}:${folder.id}:${file.id}", file.name, "provider",
                                providerId = spec.id, folderId = folder.id, fileId = file.id, accountRevision = revision,
                            )
                            sources += CameoLibraryAvailability(entry, spec.label)
                        }
                }
            }.onFailure { failures++ }
        }
        val present = sources.map { it.entry.id to it.entry.accountRevision }.toSet()
        saved.filter { it.kind == "server" || it.kind == "provider" || it.kind == "stream" }
            .filterNot { it.id to it.accountRevision in present }
            .forEach { sources += CameoLibraryAvailability(it, "Saved source · unverified", ready = false) }
        return collect(pinned + saved.filter { it.kind == "catalog" }, sources).copy(unavailableConnections = failures, limited = limited)
    }

    internal fun collect(
        saved: List<CameoLibraryEntry>,
        sources: List<CameoLibraryAvailability>,
    ): CameoTvLibraryPage {
        data class Group(
            val entry: CameoLibraryEntry,
            val sources: MutableList<CameoLibraryAvailability> = mutableListOf(),
        )
        val groups = linkedMapOf<Any, Group>()
        saved.forEach { entry -> groups.putIfAbsent(key(entry) ?: entry.id, Group(entry)) }
        sources.forEach { source ->
            val entry = source.entry
            val group = groups.getOrPut(key(entry) ?: entry.id) { Group(entry) }
            if (group.sources.none { it.entry.id == entry.id && it.entry.accountRevision == entry.accountRevision }) group.sources += source
        }
        return CameoTvLibraryPage(groups.values.map { group ->
            val entry = group.entry
            CameoUnifiedTitle(entry.identity?.title?.ifBlank { entry.name } ?: entry.name,
                entry.media, entry.identity, group.sources.sortedByDescending { it.ready })
        }.sortedByDescending { it.available })
    }

    private fun key(entry: CameoLibraryEntry): Identity? {
        val identity = entry.identity ?: return null
        if (identity.imdbId.isBlank() || identity.type !in setOf("movie", "series")) return null
        if (identity.catalogNamespace.isBlank() && !identity.imdbId.matches(Regex("tt[0-9]{5,12}"))) return null
        if (identity.imdbId.contains("://") || identity.catalogNamespace.contains("://")) return null
        if (identity.type == "series" && (identity.season < 0 || identity.episode < 0)) return null
        return Identity(identity.catalogNamespace, identity.type, identity.imdbId, identity.season, identity.episode)
    }

    private fun savedServerEntry(connection: String, item: DesktopMediaEntry): CameoLibraryEntry {
        // Server episode providers may publish the episode IMDb ID, not its show's ID.
        val movie = item.media?.takeIf { it.type == "movie" && it.imdbId.matches(Regex("tt[0-9]{5,12}")) }
        return CameoLibraryEntry("server:$connection:${item.id}:${item.mediaSourceId}", item.name, "server",
            media = item.media, identity = movie?.let { PlaybackIdentity(it.imdbId, it.type, it.title) },
            providerId = connection, folderId = item.remotePath, fileId = item.id,
            accountRevision = item.accountRevision, remoteSourceId = item.mediaSourceId)
    }

    private val VIDEO_EXTENSIONS = setOf("mkv", "mp4", "webm", "mov", "avi", "m4v", "ts", "mpg", "mpeg", "m2ts", "wmv", "flv")
}
