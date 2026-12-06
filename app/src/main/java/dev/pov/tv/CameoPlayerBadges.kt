package dev.pov.tv

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player

/**
 * The badges tvOS shows in a video's Info: read from the tracks actually playing (not the file's name), so
 * a 1080p copy never claims 4K. A badge is left out when the player does not report what it needs.
 */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
internal object CameoPlayerBadges {
    fun of(player: Player): List<String> {
        val tracks = runCatching { player.currentTracks }.getOrNull() ?: return emptyList()
        fun selected(type: Int): Format? = tracks.groups.firstOrNull { it.type == type && it.isSelected }?.let { group ->
            (0 until group.length).firstOrNull(group::isTrackSelected)?.let(group::getTrackFormat)
        }
        val video = selected(C.TRACK_TYPE_VIDEO)
        val audio = selected(C.TRACK_TYPE_AUDIO)
        val size = runCatching { player.videoSize }.getOrNull()
        val height = maxOf(size?.height ?: 0, video?.height?.takeIf { it > 0 } ?: 0)
        val width = maxOf(size?.width ?: 0, video?.width?.takeIf { it > 0 } ?: 0)
        return buildList {
            when {
                height >= 2000 || width >= 3800 -> add("4K")
                height >= 700 || width >= 1260 -> add("HD")
            }
            val codecs = video?.codecs.orEmpty().lowercase()
            val transfer = video?.colorInfo?.colorTransfer
            when {
                video?.sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION || codecs.startsWith("dvh") || codecs.startsWith("dva") ||
                    codecs.startsWith("dav1") -> add("Dolby Vision")
                transfer == C.COLOR_TRANSFER_ST2084 -> add("HDR10")
                transfer == C.COLOR_TRANSFER_HLG -> add("HLG")
            }
            val audioCodecs = audio?.codecs.orEmpty().lowercase()
            if (audio?.sampleMimeType == MimeTypes.AUDIO_E_AC3_JOC || "ec+3" in audioCodecs || "joc" in audioCodecs) add("Dolby Atmos")
            when (audio?.channelCount ?: Format.NO_VALUE) {
                in 8..Int.MAX_VALUE -> add("7.1")
                6, 7 -> add("5.1")
                2 -> add("Stereo")
            }
            if (tracks.groups.any { it.type == C.TRACK_TYPE_TEXT }) add("CC")
        }
    }
}
