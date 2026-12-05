package dev.pov.tv

import dev.pov.tv.data.PlaybackIdentity
import dev.pov.tv.data.SecureStore
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.UUID

internal data class CameoTvChannel(
    val id: String,
    val playlistId: String,
    val name: String,
    val anchorMs: Long,
    val playlistRevision: String,
    val durationsMs: List<Long>,
)

internal data class CameoChannelProgramme(
    val index: Int, val entry: CameoLibraryEntry, val startMs: Long, val endMs: Long,
) {
    fun elapsed(nowMs: Long) = (nowMs - startMs).coerceIn(0, endMs - startMs)
}

/** A personal schedule is a clock over a manual playlist, never an external broadcast. */
internal class CameoTvChannelSchedule(val channel: CameoTvChannel, val playlist: CameoPlaylist) {
    private val lengths = channel.durationsMs
    private val period: Long
    init {
        require(playlist.entries.isNotEmpty()) { "Add videos or exact episodes to this playlist first." }
        require(channel.playlistId == playlist.id && channel.playlistRevision == revision(playlist)) {
            "This playlist changed. Review and rebuild its channel schedule."
        }
        require(lengths.size == playlist.entries.size && lengths.all { it in MIN_SLOT..MAX_SLOT }) { "Review the channel's slot lengths." }
        require(playlist.entries.all(::playable)) { "Channels need films, exact episodes or saved files. Choose episodes instead of whole shows." }
        period = lengths.sum()
        require(period > 0)
    }

    fun programmes(nowMs: Long, count: Int = 6): List<CameoChannelProgramme> {
        val elapsed = (nowMs - channel.anchorMs).coerceAtLeast(0)
        val cycleStart = channel.anchorMs + elapsed / period * period
        val phase = elapsed % period
        var before = 0L
        var index = lengths.lastIndex
        for (slot in lengths.indices) {
            if (phase < before + lengths[slot]) { index = slot; break }
            before += lengths[slot]
        }
        var start = cycleStart + before
        return List(count.coerceIn(0, 24)) {
            val result = CameoChannelProgramme(index, playlist.entries[index], start, start + lengths[index])
            start = result.endMs
            index = (index + 1) % lengths.size
            result
        }
    }

    fun tune(nowMs: Long, joinLive: Boolean, profileId: String): CameoChannelTune {
        val current = programmes(nowMs, 1).single()
        require(!joinLive || nowMs >= current.startMs) { "This channel has not started yet." }
        return CameoChannelTune(channel.id, channel.name, channel.playlistId, channel.playlistRevision,
            profileId, current, joinLive)
    }

    companion object {
        const val MIN_SLOT = 60_000L
        const val MAX_SLOT = 24 * 60 * 60_000L
        fun revision(playlist: CameoPlaylist): String {
            val value = playlist.entries.joinToString("\n") {
                listOf(it.id, it.kind, it.identity?.copy(title = "")?.toJson()?.toString().orEmpty()).joinToString("\u0000")
            }
            return MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it.toInt() and 255) }
        }
        fun playable(entry: CameoLibraryEntry): Boolean = when (entry.kind) {
            "catalog" -> entry.identity?.let { identity ->
                identity.type == "movie" || identity.type == "series" && identity.season >= 0 && identity.episode > 0
            } == true
            "local", "stream", "provider", "server" -> entry.id.isNotBlank()
            else -> false
        }
        fun runtimeMs(value: String): Long? {
            val simple = Regex("^(\\d{1,4})(?:\\s*(?:min|mins|minutes|m))?$", RegexOption.IGNORE_CASE).matchEntire(value.trim())
            val minutes = simple?.groupValues?.get(1)?.toLongOrNull() ?: return null
            return (minutes * 60_000L).takeIf { it in MIN_SLOT..MAX_SLOT }
        }
    }
}

/** Must be matched against the final selected media before applying a scheduled seek. */
internal data class CameoChannelTune(
    val channelId: String,
    val channelName: String,
    val playlistId: String,
    val playlistRevision: String,
    val profileId: String,
    val programme: CameoChannelProgramme,
    val joinLive: Boolean,
) {
    val entry: CameoLibraryEntry get() = programme.entry

    fun matches(key: String, identity: PlaybackIdentity?): Boolean {
        if (entry.kind != "catalog") return key == entry.id
        val saved = entry.identity ?: return false
        return identity != null && saved.copy(title = "") == identity.copy(title = "")
    }

    fun positionForPlayback(key: String, identity: PlaybackIdentity?, activeProfileId: String,
        playlist: CameoPlaylist?, nowMs: Long = System.currentTimeMillis()): Long? {
        if (!matches(key, identity)) return null
        check(activeProfileId == profileId) { "The viewing profile changed. Open this channel again." }
        check(playlist != null && playlist.id == playlistId && CameoTvChannelSchedule.revision(playlist) == playlistRevision) {
            "The playlist changed. Open this channel again."
        }
        if (!joinLive) return 0L
        check(nowMs >= programme.startMs && nowMs < programme.endMs) {
            "The channel moved to another title while sources were being selected. Open the channel again."
        }
        return programme.elapsed(nowMs)
    }
}

/** Per-profile schedule settings contain playlist references and lengths, never copied media URLs. */
internal class CameoTvChannelStore internal constructor(private val storage: CameoLibraryStorage) {
    constructor(store: SecureStore, profileId: String = CameoProfiles.DEFAULT_ID) : this(object : CameoLibraryStorage {
        private val key = CameoProfiles.scopedKey("cameo.tv.channels.v1", profileId)
        override fun read() = store.get(key, "[]")
        override fun write(value: String) = store.put(key, value)
    })

    fun list(): List<CameoTvChannel> = synchronized(lock) {
        try {
            val values = JSONArray(storage.read())
            require(values.length() <= 50)
            (0 until values.length()).map { index ->
                val row = values.getJSONObject(index)
                val lengths = row.getJSONArray("durations")
                require(lengths.length() in 1..5000)
                CameoTvChannel(row.getString("id"), row.getString("playlist"), row.getString("name"), row.getLong("anchor"),
                    row.getString("revision"), List(lengths.length()) { lengths.getLong(it) }).also {
                    require(it.name.isNotBlank() && it.name.length <= 160 && it.anchorMs >= 0 &&
                        it.durationsMs.all { duration -> duration in CameoTvChannelSchedule.MIN_SLOT..CameoTvChannelSchedule.MAX_SLOT })
                }
            }
        } catch (_: Exception) { throw IllegalStateException("Saved channel schedules could not be read. They were preserved.") }
    }

    fun create(playlist: CameoPlaylist, unknownMinutes: Int, nowMs: Long = System.currentTimeMillis()): CameoTvChannel = synchronized(lock) {
        require(playlist.entries.isNotEmpty() && playlist.entries.size <= 5000 && playlist.entries.all(CameoTvChannelSchedule::playable)) {
            "Use a playlist of films, exact episodes or saved files. Whole shows need an episode selected first."
        }
        val fallback = unknownMinutes * 60_000L
        require(fallback in CameoTvChannelSchedule.MIN_SLOT..CameoTvChannelSchedule.MAX_SLOT)
        val result = CameoTvChannel(UUID.randomUUID().toString(), playlist.id, playlist.name.take(160), nowMs,
            CameoTvChannelSchedule.revision(playlist), playlist.entries.map { CameoTvChannelSchedule.runtimeMs(it.media?.runtime.orEmpty()) ?: fallback })
        write(list() + result)
        result
    }

    fun rebuild(id: String, playlist: CameoPlaylist, unknownMinutes: Int, nowMs: Long = System.currentTimeMillis()) = synchronized(lock) {
        val old = list().firstOrNull { it.id == id } ?: error("This channel no longer exists.")
        require(old.playlistId == playlist.id && playlist.entries.isNotEmpty() && playlist.entries.all(CameoTvChannelSchedule::playable)) { "Review the playlist's entries first." }
        val fallback = unknownMinutes * 60_000L
        require(fallback in CameoTvChannelSchedule.MIN_SLOT..CameoTvChannelSchedule.MAX_SLOT)
        val result = old.copy(anchorMs = nowMs, playlistRevision = CameoTvChannelSchedule.revision(playlist),
            durationsMs = playlist.entries.map { CameoTvChannelSchedule.runtimeMs(it.media?.runtime.orEmpty()) ?: fallback })
        write(list().map { if (it.id == id) result else it })
    }

    fun changeDuration(id: String, index: Int, minutes: Int) = synchronized(lock) {
        val duration = minutes * 60_000L
        require(duration in CameoTvChannelSchedule.MIN_SLOT..CameoTvChannelSchedule.MAX_SLOT)
        write(list().map { channel -> if (channel.id != id) channel else {
            require(index in channel.durationsMs.indices)
            channel.copy(durationsMs = channel.durationsMs.toMutableList().apply { set(index, duration) })
        } })
    }

    fun remove(id: String) = synchronized(lock) { write(list().filterNot { it.id == id }) }

    private fun write(values: List<CameoTvChannel>) {
        require(values.size <= 50) { "Cameo supports up to 50 personal channels." }
        storage.write(JSONArray().apply { values.forEach { channel ->
            put(JSONObject().put("id", channel.id).put("playlist", channel.playlistId).put("name", channel.name)
                .put("anchor", channel.anchorMs).put("revision", channel.playlistRevision).put("durations", JSONArray(channel.durationsMs)))
        } }.toString())
    }

    companion object { private val lock = Any() }
}
