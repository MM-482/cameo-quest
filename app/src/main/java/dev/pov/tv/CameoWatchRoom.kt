package dev.pov.tv

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.Player
import dev.pov.tv.data.PlaybackIdentity
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

/** A private room carries playback timing and a catalog identity, never the media source. */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
internal object CameoWatchRoom {
    data class Info(val name: String, val identity: PlaybackIdentity, val host: Boolean)
    data class Position(val millis: Long, val duration: Long, val playing: Boolean, val normalSpeed: Boolean)

    private val main = Handler(Looper.getMainLooper())
    private var current: Room? = null

    private class Room(
        val context: Context,
        val profile: String,
        val attempt: CameoLanAttempt,
        val host: Boolean,
    ) {
        var info: Info? = null
        var active = false
        var onReady: (() -> Unit)? = null
        var onFailure: ((String) -> Unit)? = null
        val position = AtomicReference<Position?>()
        var ticker: Runnable? = null
        var lastSeek = -3_000L
    }

    fun info(context: Context): Info? = current?.takeIf {
        it.active && it.profile == CameoProfiles.activeId(context)
    }?.info

    fun host(
        context: Context, name: String, profile: String, onInvite: (String) -> Unit,
        onReady: () -> Unit, onFailure: (String) -> Unit,
        relay: CameoWatchRelay.Configuration? = null,
    ): Boolean {
        val label = CameoSharedCatalog.label(name, 40) ?: return false
        val identity = CameoSharedCatalog.identity(InAppPlaybackSession.currentIdentity, progress = true) ?: return false
        if (InAppPlaybackSession.profileId != profile || InAppPlaybackSession.currentPlayer == null) return false
        leave()
        val room = Room(context.applicationContext, profile, CameoLanAttempt(context, CameoLanLink.Purpose.ROOM), true)
        val announced = Info(label, identity, true)
        room.info = announced
        room.onReady = onReady
        room.onFailure = onFailure
        current = room
        room.attempt.host(onInvite, connected = { channel ->
            channel.send(JSONObject().put("name", label).put("media", identity.toJson()).toBytes())
            main.post {
                if (current === room && validProfile(room)) {
                    room.active = true
                    scheduleHost(room)
                    notifyReady(room)
                }
            }
            val expiry = SystemClock.elapsedRealtime() + 4 * 60 * 60 * 1_000L
            while (!room.attempt.isClosed() && SystemClock.elapsedRealtime() < expiry) {
                val position = room.position.get()
                channel.send(if (position == null) JSONObject().put("waiting", true).toBytes() else encode(position))
                Thread.sleep(600)
            }
            main.post { if (current === room) leave() }
        }, failed = { error -> fail(room, error) }, relay = relay)
        return true
    }

    fun join(context: Context, code: String, profile: String, onReady: () -> Unit, onFailure: (String) -> Unit) {
        leave()
        val room = Room(context.applicationContext, profile, CameoLanAttempt(context, CameoLanLink.Purpose.ROOM), false)
        room.onReady = onReady
        room.onFailure = onFailure
        current = room
        room.attempt.join(code, connected = { channel ->
            val offer = CameoSharedCatalog.readObject(channel.read(), 8_192)
            val name = requireNotNull(CameoSharedCatalog.label(offer.getString("name"), 40))
            val identity = requireNotNull(CameoSharedCatalog.identity(offer.getJSONObject("media"), progress = true))
            main.post {
                if (current === room && validProfile(room)) {
                    room.info = Info(name, identity, false)
                    room.active = true
                    notifyReady(room)
                }
            }
            while (!room.attempt.isClosed()) {
                val message = CameoSharedCatalog.readObject(channel.read(), 8_192)
                val sample = if (message.optBoolean("waiting")) null else parse(message)
                main.post {
                    if (current === room && room.active && validProfile(room)) {
                        room.position.set(sample)
                        if (sample != null) apply(room, identity, sample)
                    }
                }
            }
        }, failed = { error -> fail(room, error) })
    }

    fun cancelPending() {
        if (current?.active != true) leave()
    }

    fun leave() {
        val room = current ?: return
        current = null
        room.ticker?.let(main::removeCallbacks)
        room.attempt.close()
    }

    fun canFollow(local: Long, remote: Long): Boolean =
        local > 0 && remote > 0 && abs(local - remote) <= minOf(8_000L, maxOf(1_500L, remote / 125))

    private fun scheduleHost(room: Room) {
        val identity = requireNotNull(room.info).identity
        val ticker = object : Runnable {
            override fun run() {
                if (current !== room || !validProfile(room)) return
                val player = InAppPlaybackSession.currentPlayer
                val duration = player?.duration ?: 0L
                if (InAppPlaybackSession.profileId == room.profile && player != null && duration in 1..86_400_000L &&
                    CameoSharedCatalog.same(InAppPlaybackSession.currentIdentity, identity)) {
                    room.position.set(Position(player.currentPosition.coerceIn(0, duration), duration, player.isPlaying,
                        player.playbackParameters.speed == 1f))
                } else room.position.set(null)
                main.postDelayed(this, 500)
            }
        }
        room.ticker = ticker
        main.post(ticker)
    }

    private fun apply(room: Room, identity: PlaybackIdentity, sample: Position) {
        val player = InAppPlaybackSession.currentPlayer ?: return
        if (InAppPlaybackSession.profileId != room.profile ||
            !CameoSharedCatalog.same(InAppPlaybackSession.currentIdentity, identity) ||
            !canFollow(player.duration, sample.duration) || !sample.normalSpeed ||
            player.playbackParameters.speed != 1f ||
            player.playbackState != Player.STATE_READY) return
        val now = SystemClock.elapsedRealtime()
        val target = sample.millis.coerceIn(0, player.duration - 1)
        if (abs(target - player.currentPosition) > 1_500L && now - room.lastSeek >= 2_500L &&
            player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)) {
            room.lastSeek = now
            player.seekTo(target)
        }
        if (sample.playing != player.playWhenReady && player.isCommandAvailable(Player.COMMAND_PLAY_PAUSE)) {
            if (sample.playing) player.play() else player.pause()
        }
    }

    private fun validProfile(room: Room): Boolean {
        if (CameoProfiles.activeId(room.context) == room.profile && !CameoKidsMode(room.context).isChild(room.profile)) return true
        if (current === room) leave()
        return false
    }

    private fun notifyReady(room: Room) {
        val notify = room.onReady
        room.onReady = null
        room.onFailure = null
        notify?.invoke()
    }

    private fun fail(room: Room, message: String) {
        if (current !== room) return
        val notify = room.onFailure
        leave()
        notify?.invoke(message)
    }

    private fun encode(value: Position): ByteArray = JSONObject().put("position", value.millis)
        .put("duration", value.duration).put("playing", value.playing).put("normalSpeed", value.normalSpeed).toBytes()

    private fun parse(value: JSONObject): Position {
        val time = value.getLong("position")
        val duration = value.getLong("duration")
        require(duration in 1..86_400_000L && time in 0..duration)
        return Position(time, duration, value.getBoolean("playing"), value.getBoolean("normalSpeed"))
    }

    private fun JSONObject.toBytes(): ByteArray = toString().toByteArray(Charsets.UTF_8)
}
