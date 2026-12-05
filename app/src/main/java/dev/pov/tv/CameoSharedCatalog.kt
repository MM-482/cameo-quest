package dev.pov.tv

import dev.pov.tv.data.MediaItemData
import dev.pov.tv.data.PlaybackIdentity
import org.json.JSONArray
import org.json.JSONObject

/** The wire payload is rebuilt from allowlisted data. Files and service credentials stay local. */
internal object CameoSharedCatalog {
    enum class Kind { PROGRESS, WATCHLIST, PLAYLIST }

    data class Record(val kind: Kind, val id: String, val clock: Long, val writer: String, val value: JSONObject?) {
        val key get() = kind.name + ":" + id
    }

    data class Progress(val identity: PlaybackIdentity, val position: Long, val duration: Long)
    data class Playlist(val id: String, val name: String, val entries: List<PlaybackIdentity>)

    private val imdb = Regex("tt[0-9]{5,12}")
    private val uuid = Regex("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")
    private val mediaKey = Regex("""(?:movie|series):tt[0-9]{5,12}:[0-9]{1,4}:[0-9]{1,5}""")
    private val forbiddenText = Regex("""(?i)(?:https?://|content://|file://|bearer\s|apikey=|access_token=)""")
    private const val MAX_CLOCK = 4_000_000_000_000L
    private const val MAX_DURATION = 86_400_000L
    private const val MAX_RECORDS = 2_000

    fun identity(raw: PlaybackIdentity?, progress: Boolean = false): PlaybackIdentity? {
        if (raw == null || raw.catalogNamespace.isNotBlank() || !imdb.matches(raw.imdbId) ||
            raw.season !in 0..9999 || raw.episode !in 0..99_999) return null
        if (raw.type == "movie" && (raw.season != 0 || raw.episode != 0)) return null
        if (raw.type == "series" && (raw.episode == 0 && (progress || raw.season != 0))) return null
        if (raw.type != "movie" && raw.type != "series") return null
        val title = label(raw.title, 280) ?: return null
        return raw.copy(title = title)
    }

    fun identity(value: JSONObject, progress: Boolean = false): PlaybackIdentity? =
        identity(PlaybackIdentity.fromJson(value), progress)

    fun key(identity: PlaybackIdentity): String =
        listOf(identity.type, identity.imdbId, identity.season, identity.episode).joinToString(":")

    fun same(first: PlaybackIdentity?, second: PlaybackIdentity?): Boolean {
        val a = identity(first, progress = true)
        val b = identity(second, progress = true)
        return a != null && b != null && key(a) == key(b)
    }

    fun label(raw: String, max: Int): String? = raw.trim().takeIf { it.length in 1..max &&
        it.none(Char::isISOControl) && !forbiddenText.containsMatchIn(it) }

    fun progress(data: JSONObject): Progress? {
        val identity = data.optJSONObject("media")?.let { identity(it, progress = true) } ?: return null
        val position = data.optLong("position", -1)
        val duration = data.optLong("duration", -1)
        return if (duration in 1..MAX_DURATION && position in 0..duration) Progress(identity, position, duration) else null
    }

    fun progress(entry: PlaybackStore.Recent): JSONObject? {
        val media = identity(entry.identity, progress = true) ?: return null
        if (entry.duration !in 1..MAX_DURATION || entry.position !in 0..entry.duration) return null
        return progressJson(Progress(media, entry.position, entry.duration))
    }

    private fun progressJson(row: Progress): JSONObject =
        JSONObject().put("media", row.identity.toJson()).put("position", row.position).put("duration", row.duration)

    fun catalog(entry: CameoLibraryEntry): PlaybackIdentity? = entry.takeIf { it.kind == "catalog" }?.let { identity(it.identity) }

    fun entry(identity: PlaybackIdentity): CameoLibraryEntry =
        CameoLibraryEntry.catalog(MediaItemData(identity.imdbId, identity.type, identity.title), identity)

    fun playlist(entry: CameoPlaylist): Playlist? {
        val name = label(entry.name, 160) ?: return null
        if (!uuid.matches(entry.id) || entry.entries.size > 500) return null
        val contents = entry.entries.map { catalog(it) ?: return null }
        return Playlist(entry.id, name, contents)
    }

    fun playlist(data: JSONObject): Playlist? {
        val id = data.optString("id").takeIf(uuid::matches) ?: return null
        val name = label(data.optString("name"), 160) ?: return null
        val entries = data.optJSONArray("entries") ?: return null
        if (entries.length() > 500) return null
        return Playlist(id, name, List(entries.length()) { index -> identity(entries.optJSONObject(index) ?: return null) ?: return null })
    }

    fun playlistJson(list: Playlist): JSONObject = JSONObject().put("id", list.id).put("name", list.name)
        .put("entries", JSONArray(list.entries.map { it.toJson() }))

    fun readObject(raw: ByteArray, maximum: Int = CameoLanLink.MAX_MESSAGE): JSONObject {
        require(raw.size in 1..maximum)
        val text = Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(raw)).toString()
        var depth = 0
        var quoted = false
        var escaped = false
        for (letter in text) {
            if (quoted) {
                if (escaped) escaped = false
                else if (letter == '\\') escaped = true
                else if (letter == '"') quoted = false
            } else when (letter) {
                '"' -> quoted = true
                '{', '[' -> { depth++; require(depth <= 16) }
                '}', ']' -> { depth--; require(depth >= 0) }
            }
        }
        require(depth == 0 && !quoted)
        return JSONObject(text)
    }

    fun parse(raw: ByteArray): List<Record> {
        val root = readObject(raw)
        require(root.optInt("version") == 1)
        val items = root.getJSONArray("records")
        require(items.length() <= MAX_RECORDS)
        return List(items.length()) { index ->
            val record = items.getJSONObject(index)
            val kind = Kind.valueOf(record.getString("kind"))
            val id = record.getString("id")
            val clock = record.getLong("clock")
            val writer = record.getString("writer")
            require(clock in 1..MAX_CLOCK && uuid.matches(writer))
            require(if (kind == Kind.PLAYLIST) uuid.matches(id) else mediaKey.matches(id))
            val rawValue = record.optJSONObject("value")
            require(rawValue != null || record.has("value") && record.isNull("value"))
            val value = rawValue?.let { json ->
                when (kind) {
                    Kind.PROGRESS -> progress(json)?.takeIf { key(it.identity) == id }?.let(::progressJson)
                    Kind.WATCHLIST -> identity(json)?.takeIf { key(it) == id }?.toJson()
                    Kind.PLAYLIST -> playlist(json)?.takeIf { it.id == id }?.let(::playlistJson)
                } ?: throw IllegalArgumentException("A portable item could not be validated.")
            }
            Record(kind, id, clock, writer, value)
        }.also { rows -> require(rows.map { it.key }.distinct().size == rows.size) }
    }

    fun encode(records: Collection<Record>): ByteArray {
        require(records.size <= MAX_RECORDS) { "This library is too large to sync in one exchange." }
        val values = JSONArray(records.map { row -> JSONObject().put("kind", row.kind.name).put("id", row.id)
            .put("clock", row.clock).put("writer", row.writer).put("value", row.value ?: JSONObject.NULL) })
        return JSONObject().put("version", 1).put("records", values).toString().toByteArray(Charsets.UTF_8)
            .also { require(it.size <= CameoLanLink.MAX_MESSAGE) { "This library is too large to sync in one exchange." } }
    }

    fun merge(local: Collection<Record>, peer: Collection<Record>): List<Record> {
        val order = compareBy<Record>({ it.clock }, { it.writer })
        return (local + peer).groupBy { it.key }.values.map { versions ->
            if (versions.size == 2 && order.compare(versions[0], versions[1]) == 0) {
                require(versions[0].value?.toString() == versions[1].value?.toString()) { "Conflicting sync revision." }
            }
            requireNotNull(versions.maxWithOrNull(order))
        }
    }
}
