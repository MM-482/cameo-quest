package dev.pov.tv

import dev.pov.tv.data.PlaybackIdentity
import dev.pov.tv.data.SecureStore
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal enum class CameoEditionKind(val label: String, val isMainCut: Boolean) {
    THEATRICAL("Theatrical cut", true),
    DIRECTORS("Director’s cut", true),
    EXTENDED("Extended cut", true),
    ALTERNATE("Alternate cut", true),
    COMMENTARY("Commentary", false),
    BONUS("Bonus feature", false),
}

/** A chosen edition links a concrete file. Alternate cuts each have their own playback key. */
internal class CameoEditions(private val secure: SecureStore) {
    data class Edition(val movieId: String, val id: String, val name: String, val kind: CameoEditionKind, val file: CameoLibraryEntry) {
        val playbackKey get() = "edition:$movieId:$id"
    }

    fun list(title: PlaybackIdentity): List<Edition> = synchronized(lock) {
        read(title).let { records ->
            (0 until records.length()).map { index ->
                val row = records.getJSONObject(index)
                Edition(title.imdbId, row.getString("id"), row.getString("name"), CameoEditionKind.valueOf(row.getString("kind")),
                    CameoLibraryEntry.fromJson(row.getJSONObject("file")))
            }
        }
    }

    fun attach(title: PlaybackIdentity, name: String, kind: CameoEditionKind, file: CameoLibraryEntry): Edition = synchronized(lock) {
        val label = name.trim()
        require(label.length in 1..95 && label.none(Char::isISOControl)) { "Use an edition name between 1 and 95 characters." }
        require(isLinkable(file)) { "Choose a saved video file from your library." }
        val current = list(title)
        require(current.size < 50) { "This title has reached the edition limit." }
        require(current.none { it.file.id == file.id }) { "This file already has an edition on this title." }
        val edition = Edition(title.imdbId, UUID.randomUUID().toString(), label, kind, file.copy(media = null, identity = null))
        write(title, current + edition)
        edition
    }

    fun remove(title: PlaybackIdentity, editionId: String) = synchronized(lock) {
        write(title, list(title).filterNot { it.id == editionId })
    }

    fun findByPlaybackKey(value: String): Edition? {
        val match = PLAYBACK_KEY.matchEntire(value) ?: return null
        return list(PlaybackIdentity(match.groupValues[1], "movie", ""))
            .firstOrNull { it.playbackKey == value }
    }

    private fun read(title: PlaybackIdentity): JSONArray = JSONArray(secure.get(key(title), "[]"))

    private fun write(title: PlaybackIdentity, records: List<Edition>) {
        val result = JSONArray().apply {
            records.forEach {
                put(JSONObject().put("id", it.id).put("name", it.name).put("kind", it.kind.name).put("file", it.file.toJson()))
            }
        }
        secure.put(key(title), result.toString())
    }

    private fun key(title: PlaybackIdentity): String {
        require(title.type == "movie" && title.catalogNamespace.isBlank() && title.season == 0 && title.episode == 0 &&
            title.imdbId.matches(Regex("tt[0-9]{7,12}"))) { "Choose a movie with an exact catalog identity." }
        return "cameo.editions.v1." + title.imdbId
    }

    companion object {
        private val lock = Any()
        private val PLAYBACK_KEY = Regex("edition:(tt[0-9]{7,12}):[0-9a-f-]{36}")

        fun isLinkable(entry: CameoLibraryEntry): Boolean = when (entry.kind) {
            "local" -> entry.uri.startsWith("content://")
            "server" -> entry.providerId.isNotBlank() && entry.fileId.isNotBlank() && entry.accountRevision.isNotBlank()
            "provider" -> entry.providerId.isNotBlank() && entry.fileId.isNotBlank() &&
                entry.folderId.isNotBlank() && entry.accountRevision.isNotBlank()
            else -> false
        }
    }
}
