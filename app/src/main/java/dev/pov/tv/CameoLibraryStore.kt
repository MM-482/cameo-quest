package dev.pov.tv

import dev.pov.tv.data.MediaItemData
import dev.pov.tv.data.EpisodeData
import dev.pov.tv.data.PlaybackIdentity
import dev.pov.tv.data.SecureStore
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.security.MessageDigest
import java.util.UUID

/** Stable identities are saved; resolved provider links and authentication headers are not. */
data class CameoLibraryEntry(
    val id: String,
    val name: String,
    val kind: String,
    val uri: String = "",
    val media: MediaItemData? = null,
    val identity: PlaybackIdentity? = null,
    val providerId: String = "",
    val folderId: String = "",
    val fileId: String = "",
    val accountRevision: String = "",
    val remoteSourceId: String = ""
) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("name", name).put("kind", kind)
        .put("uri", uri).put("media", media?.let { item -> JSONObject().put("id", item.imdbId)
            .put("type", item.type).put("title", item.title).put("year", item.year).put("poster", item.poster)
            .put("background", item.background).put("description", item.description).put("genres",JSONArray(item.genres))
            .put("runtime",item.runtime).put("rating",item.rating).put("episodes",JSONArray().apply{item.episodes.forEach{episode->put(JSONObject()
                .put("season",episode.season).put("episode",episode.episode).put("title",episode.title).put("released",episode.released).put("thumbnail",episode.thumbnail))}}) })
        .put("identity", identity?.toJson()).put("provider", providerId).put("folder", folderId)
        .put("file", fileId).put("revision", accountRevision).put("remoteSourceId", remoteSourceId)

    companion object {
        fun catalog(item: MediaItemData, identity: PlaybackIdentity? = null): CameoLibraryEntry {
            val selected = identity ?: PlaybackIdentity(item.imdbId, item.type, item.title)
            return CameoLibraryEntry("catalog:${selected.catalogNamespace}:${selected.type}:${selected.imdbId}:${selected.season}:${selected.episode}",
                selected.title + if (selected.episode > 0) " · S${selected.season} E${selected.episode}" else "",
                "catalog", media = item, identity = selected)
        }
        fun fromJson(value: JSONObject): CameoLibraryEntry {
            val item = value.optJSONObject("media")?.let { MediaItemData(it.getString("id"), it.getString("type"),
                it.getString("title"), it.optString("year"), it.optString("poster"), it.optString("background"), it.optString("description"),
                it.optJSONArray("genres")?.let{values->(0 until values.length()).map{index->values.getString(index)}}.orEmpty(),it.optString("runtime"),it.optString("rating"),
                it.optJSONArray("episodes")?.let{values->(0 until values.length()).map{index->values.getJSONObject(index).let{episode->EpisodeData(episode.getInt("season"),episode.getInt("episode"),episode.getString("title"),episode.optString("released"),episode.optString("thumbnail"))}}}.orEmpty()) }
            val entry = CameoLibraryEntry(value.getString("id"), value.getString("name"), value.getString("kind"),
                value.optString("uri"), item, value.optJSONObject("identity")?.let(PlaybackIdentity::fromJson),
                value.optString("provider"), value.optString("folder"), value.optString("file"), value.optString("revision"), value.optString("remoteSourceId"))
            require(entry.kind in setOf("local", "stream", "catalog", "provider", "server")) { "Unsupported saved library entry." }
            return entry
        }
    }
}

data class CameoPlaylist(val id: String, val name: String, val entries: List<CameoLibraryEntry>)

internal interface CameoLibraryStorage {
    fun read(): String
    fun write(value: String)
}

/** One encrypted transaction keeps library, watchlist and playlist references consistent. */
class CameoLibraryStore internal constructor(
    private val storage: CameoLibraryStorage,
    private val watchlistStorage: CameoLibraryStorage = storage,
) {
    constructor(store: SecureStore, profileId: String = CameoProfiles.DEFAULT_ID) : this(
        encrypted(store, "cameo.library.v1"),
        encrypted(store, CameoProfiles.scopedKey("cameo.library.v1", profileId)),
    )

    private fun state(source: CameoLibraryStorage = storage): JSONObject = try { JSONObject(source.read()) }
        catch (_: Exception) { throw IllegalStateException("Your saved library could not be read. It has not been replaced.") }
    private fun entries(array: JSONArray?): List<CameoLibraryEntry> = array?.let {
        (0 until it.length()).map { index -> CameoLibraryEntry.fromJson(it.getJSONObject(index)) }
    }.orEmpty()
    private fun array(entries: List<CameoLibraryEntry>) = JSONArray().apply { entries.forEach { put(it.toJson()) } }
    private fun names(value: String): String = value.trim().also { require(it.isNotBlank() && it.length <= 160) { "Use a name between 1 and 160 characters." } }
    private fun fileName(value: String): String = value.trim().ifBlank { "Video" }.take(512)

    fun local(): List<CameoLibraryEntry> = synchronized(lock) { entries(state().optJSONArray("local")) }
    fun watchlist(): List<CameoLibraryEntry> = synchronized(lock) { entries(state(watchlistStorage).optJSONArray("watchlist")) }
    fun isWatchlisted(item: MediaItemData,namespace:String="") = watchlist().any { entry -> entry.identity?.catalogNamespace.orEmpty()==namespace && entry.media?.let { it.imdbId == item.imdbId && it.type == item.type } == true }

    fun addLocal(address: String, name: String): CameoLibraryEntry = synchronized(lock) {
        val target = URI(address)
        require(target.scheme == "content" && !target.authority.isNullOrBlank()) { "Choose a video using Android's file picker." }
        val id = MessageDigest.getInstance("SHA-256").digest(address.toByteArray()).joinToString("") { "%02x".format(it) }
        val root = state()
        val local = entries(root.optJSONArray("local"))
        val entry = local.firstOrNull { it.id == "local:$id" }?.copy(name = fileName(name)) ?:
            CameoLibraryEntry("local:$id", fileName(name), "local", address)
        root.put("local", array(local.filterNot { it.id == entry.id } + entry))
        storage.write(root.toString()); entry
    }

    fun addLocalFiles(files: List<Pair<String,String>>): List<CameoLibraryEntry> = synchronized(lock) {
        val added=files.map { (address,name)->
            val uri=URI(address);require(uri.scheme=="content"&&!uri.authority.isNullOrBlank()) { "Choose local files with Android's document picker." }
            val id=MessageDigest.getInstance("SHA-256").digest(address.toByteArray()).joinToString(""){"%02x".format(it.toInt() and 255)}
            CameoLibraryEntry("local:$id",fileName(name),"local",address)
        }.distinctBy {it.id}
        val root = state()
        val previous = entries(root.optJSONArray("local")).associateBy { it.id }
        val retained = added.map { entry -> previous[entry.id]?.copy(name = entry.name) ?: entry }
        val ids = retained.map { it.id }.toSet()
        root.put("local", array(previous.values.filterNot { it.id in ids } + retained))
        storage.write(root.toString())
        retained
    }

    fun removeLocal(id: String) = synchronized(lock) {
        val root = state(); root.put("local", array(entries(root.optJSONArray("local")).filterNot { it.id == id }))
        // Removing an imported item does not delete a file or silently alter a saved playlist.
        storage.write(root.toString())
    }

    /** The caller must show the exact movie or episode for the viewer to confirm. */
    fun matchLocal(id: String, item: MediaItemData, identity: PlaybackIdentity) = synchronized(lock) {
        require(identity.catalogNamespace.isBlank() && item.imdbId.matches(Regex("tt[0-9]{5,12}")) &&
            item.imdbId == identity.imdbId && item.type == identity.type &&
            (identity.type == "movie" && identity.season == 0 && identity.episode == 0 ||
                identity.type == "series" && identity.season >= 0 && identity.episode > 0 &&
                item.episodes.any { it.season == identity.season && it.episode == identity.episode })) {
            "Choose an exact movie or episode for this file."
        }
        val root = state()
        val local = entries(root.optJSONArray("local"))
        require(local.any { it.id == id }) { "This local file is no longer in the library." }
        val title = item.copy(episodes = emptyList())
        root.put("local", array(local.map { if (it.id == id) it.copy(media = title, identity = identity) else it }))
        storage.write(root.toString())
    }

    fun setWatchlist(item: MediaItemData, added: Boolean) = setWatchlist(CameoLibraryEntry.catalog(item), added)

    fun setWatchlist(entry:CameoLibraryEntry,added:Boolean)=synchronized(lock){
        val root = state(watchlistStorage)
        val kept = entries(root.optJSONArray("watchlist")).filterNot { it.id == entry.id }
        root.put("watchlist", array(if (added) kept + entry else kept))
        watchlistStorage.write(root.toString())
    }
    fun playlists(): List<CameoPlaylist> = synchronized(lock) { playlists(state()) }
    private fun playlists(root: JSONObject): List<CameoPlaylist> {
        val values = root.optJSONArray("playlists") ?: return emptyList()
        return (0 until values.length()).map { index -> values.getJSONObject(index).let {
            CameoPlaylist(it.getString("id"), it.getString("name"), entries(it.optJSONArray("entries")))
        } }
    }
    private fun savePlaylists(root: JSONObject, values: List<CameoPlaylist>) {
        require(values.size <= 500) { "The playlist limit has been reached." }
        root.put("playlists", JSONArray().apply { values.forEach { playlist ->
            require(playlist.entries.size <= 5000) { "This playlist has too many entries." }
            put(JSONObject().put("id", playlist.id).put("name", playlist.name).put("entries", array(playlist.entries)))
        } }); storage.write(root.toString())
    }
    fun createPlaylist(name: String): String = synchronized(lock) {
        val root = state(); val id = UUID.randomUUID().toString()
        savePlaylists(root, playlists(root) + CameoPlaylist(id, names(name), emptyList())); id
    }
    fun renamePlaylist(id: String, name: String) = change(id) { it.copy(name = names(name)) }
    fun deletePlaylist(id: String) = synchronized(lock) {
        val root = state(); savePlaylists(root, playlists(root).filterNot { it.id == id })
    }
    fun addToPlaylist(id: String, entry: CameoLibraryEntry) = change(id) { it.copy(entries = it.entries + entry) }
    fun removeFromPlaylist(id: String, index: Int) = change(id) {
        require(index in it.entries.indices); it.copy(entries = it.entries.filterIndexed { row, _ -> row != index })
    }
    fun moveInPlaylist(id: String, from: Int, to: Int) = change(id) {
        require(from in it.entries.indices && to in it.entries.indices)
        val values = it.entries.toMutableList(); values.add(to, values.removeAt(from)); it.copy(entries = values)
    }
    internal fun applyPeerCatalog(watched: List<PlaybackIdentity>, sharedLists: List<CameoSharedCatalog.Playlist>?) = synchronized(lock) {
        val watch = state(watchlistStorage)
        val prior = entries(watch.optJSONArray("watchlist"))
        val existing = prior.mapNotNull { value -> CameoSharedCatalog.catalog(value)?.let {
            CameoSharedCatalog.key(it) to value
        } }.toMap()
        fun materialize(identity: PlaybackIdentity) =
            existing[CameoSharedCatalog.key(identity)] ?: CameoSharedCatalog.entry(identity)
        val watchRows = prior.filter { CameoSharedCatalog.catalog(it) == null } + watched.map(::materialize)
        if (sharedLists == null) {
            watch.put("watchlist", array(watchRows))
            watchlistStorage.write(watch.toString())
            return@synchronized
        }
        val beforePlaylists = playlists(state())
        val preserved = beforePlaylists.filter { CameoSharedCatalog.playlist(it) == null }
        val blocked = preserved.map(CameoPlaylist::id).toSet()
        val merged = preserved + sharedLists.filterNot { it.id in blocked }.map { list ->
            val previous = beforePlaylists.firstOrNull { it.id == list.id }
            val richer = previous?.entries.orEmpty().mapNotNull { entry -> CameoSharedCatalog.catalog(entry)?.let {
                CameoSharedCatalog.key(it) to entry
            } }.toMap()
            CameoPlaylist(list.id, list.name, list.entries.map { richer[CameoSharedCatalog.key(it)] ?: materialize(it) })
        }
        require(merged.size <= 500) { "This profile cannot hold all synced playlists." }
        watch.put("watchlist", array(watchRows))
        watchlistStorage.write(watch.toString())
        savePlaylists(state(), merged)
    }

    private fun change(id: String, update: (CameoPlaylist) -> CameoPlaylist) = synchronized(lock) {
        val root = state(); val values = playlists(root)
        require(values.any { it.id == id }) { "This playlist no longer exists." }
        savePlaylists(root, values.map { if (it.id == id) update(it) else it })
    }
    companion object {
        private val lock = Any()

        private fun encrypted(store: SecureStore, key: String) = object : CameoLibraryStorage {
            override fun read() = store.get(key, "{}")
            override fun write(value: String) = store.put(key, value)
        }
    }
}
