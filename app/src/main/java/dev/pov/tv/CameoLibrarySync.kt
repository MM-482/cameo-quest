package dev.pov.tv

import android.content.Context
import dev.pov.tv.data.SecureStore
import org.json.JSONObject
import java.util.UUID

/** One explicitly chosen local profile per exchange, with deterministic revisions and deletions. */
internal class CameoLibrarySync(context: Context, private val profile: String, private val includePlaylists: Boolean) {
    private val app = context.applicationContext
    private val secure = SecureStore(app)
    private val library = CameoLibraryStore(secure, profile)
    private val history = PlaybackStore(app, profile)
    private val indexKey = CameoProfiles.scopedKey("cameo.peer.library.index", profile)
    private val pendingKey = CameoProfiles.scopedKey(if (includePlaylists) "cameo.peer.household.pending" else "cameo.peer.library.pending", profile)

    fun snapshot(): ByteArray = synchronized(lock) {
        checkProfile()
        resumePending()
        val captured = capture()
        secure.put(indexKey, String(CameoSharedCatalog.encode(captured), Charsets.UTF_8))
        CameoSharedCatalog.encode(captured.filter { includePlaylists || it.kind != CameoSharedCatalog.Kind.PLAYLIST })
    }

    fun apply(bytes: ByteArray) = synchronized(lock) {
        val incoming = CameoSharedCatalog.parse(bytes)
        require(includePlaylists || incoming.none { it.kind == CameoSharedCatalog.Kind.PLAYLIST })
        checkProfile()
        resumePending()
        val merged = CameoSharedCatalog.merge(capture(), incoming)
        val encoded = CameoSharedCatalog.encode(merged)
        secure.put(pendingKey, String(encoded, Charsets.UTF_8))
        finish(merged, encoded)
    }

    private fun capture(): List<CameoSharedCatalog.Record> {
        val preceding = secure.get(indexKey).takeIf(String::isNotBlank)?.toByteArray(Charsets.UTF_8)
            ?.let(CameoSharedCatalog::parse).orEmpty().associateBy { it.key }.toMutableMap()
        val playlists = if (includePlaylists) library.playlists() else emptyList()
        val blocked = playlists.filter { CameoSharedCatalog.playlist(it) == null }.map(CameoPlaylist::id).toSet()
        val writer = writerId()
        var clock = preceding.values.maxOfOrNull { it.clock } ?: 0L
        val present = mutableSetOf<String>()
        fun track(kind: CameoSharedCatalog.Kind, id: String, value: JSONObject) {
            val key = kind.name + ":" + id
            if (!present.add(key)) return
            if (preceding[key]?.value?.toString() != value.toString()) {
                preceding[key] = CameoSharedCatalog.Record(kind, id, ++clock, writer, value)
            }
        }
        // Oldest first, so the latest progress gets priority if the viewer's recent list is full.
        val recent = history.recent().filterNot { it.key.startsWith("edition:") }.distinctBy { row ->
            CameoSharedCatalog.identity(row.identity, progress = true)?.let(CameoSharedCatalog::key)
        }
        recent.asReversed().forEach { row ->
            val media = CameoSharedCatalog.identity(row.identity, progress = true) ?: return@forEach
            CameoSharedCatalog.progress(row)?.let { track(CameoSharedCatalog.Kind.PROGRESS, CameoSharedCatalog.key(media), it) }
        }
        library.watchlist().mapNotNull(CameoSharedCatalog::catalog).forEach {
            track(CameoSharedCatalog.Kind.WATCHLIST, CameoSharedCatalog.key(it), it.toJson())
        }
        playlists.mapNotNull(CameoSharedCatalog::playlist).forEach {
            track(CameoSharedCatalog.Kind.PLAYLIST, it.id, CameoSharedCatalog.playlistJson(it))
        }
        preceding.entries.toList().forEach { (key, row) ->
            if (key !in present && row.value != null && row.kind != CameoSharedCatalog.Kind.PROGRESS &&
                !(row.kind == CameoSharedCatalog.Kind.PLAYLIST && (!includePlaylists || row.id in blocked))) {
                preceding[key] = row.copy(clock = ++clock, writer = writer, value = null)
            }
        }
        return preceding.values.toList()
    }

    private fun resumePending() {
        val pending = secure.get(pendingKey).takeIf(String::isNotBlank)?.toByteArray(Charsets.UTF_8) ?: return
        finish(CameoSharedCatalog.parse(pending), pending)
    }

    private fun finish(rows: List<CameoSharedCatalog.Record>, bytes: ByteArray) {
        checkProfile()
        val order = compareByDescending<CameoSharedCatalog.Record> { it.clock }.thenByDescending { it.writer }
        val active = rows.filter { it.value != null }.groupBy { it.kind }
        library.applyPeerCatalog(
            active[CameoSharedCatalog.Kind.WATCHLIST].orEmpty().mapNotNull { CameoSharedCatalog.identity(requireNotNull(it.value)) },
            if (includePlaylists) active[CameoSharedCatalog.Kind.PLAYLIST].orEmpty().mapNotNull {
                CameoSharedCatalog.playlist(requireNotNull(it.value))
            } else null,
        )
        checkProfile()
        history.applyPeerProgress(active[CameoSharedCatalog.Kind.PROGRESS].orEmpty().sortedWith(order)
            .mapNotNull { CameoSharedCatalog.progress(requireNotNull(it.value)) })
        secure.putAll(mapOf(indexKey to String(bytes, Charsets.UTF_8), pendingKey to ""))
    }

    private fun writerId(): String =
        secure.get("cameo.peer.device").takeIf(String::isNotBlank) ?: UUID.randomUUID().toString()
            .also { secure.put("cameo.peer.device", it) }

    private fun checkProfile() = check(CameoProfiles.activeId(app) == profile && !CameoKidsMode(app).isChild(profile)) { "The viewing profile changed. Reopen device sharing." }

    private companion object { val lock = Any() }
}
