package dev.pov.tv

import java.net.URI
import java.util.Locale

internal data class PlaybackEngineRoute(val engine: PlaybackEngine, val notice: String? = null)

/** Route identified manifests before loading native code; SIGABRT cannot become a Java error. */
internal object PlaybackEngineRouting {
    /** A release name that says AV1 (as AV1 releases are named). */
    private val av1 = Regex("(?<![A-Za-z0-9])av1(?![A-Za-z0-9])", RegexOption.IGNORE_CASE)

    fun isAv1Name(name: String?): Boolean = name != null && av1.containsMatchIn(name)

    /**
     * [videoName] is the chosen version's release or file name, when known. The bundled VLC decodes AV1 on the
     * processor (its dav1d decoder), which this TV cannot do at film speed, while Media3 uses the TV's AV1
     * hardware decoder; so an AV1 version plays in Media3 when the TV has one.
     */
    fun choose(preference: PlaybackEngine, address: String, protectedSource: Boolean, videoName: String? = null,
        hardwareAv1: Boolean = false): PlaybackEngineRoute {
        if (preference != PlaybackEngine.VLC) return PlaybackEngineRoute(preference)
        if (protectedSource) return PlaybackEngineRoute(PlaybackEngine.MEDIA3, "Using Media3 for this protected source")
        if (hardwareAv1 && isAv1Name(videoName)) return PlaybackEngineRoute(PlaybackEngine.MEDIA3, "Using Media3 so this AV1 video plays on the TV's video hardware")
        val path = try { URI(address).path?.lowercase(Locale.ROOT).orEmpty() } catch (_: Exception) { "" }
        val kind = when {
            path.endsWith(".mpd") -> "DASH"
            // HLS uses the same native adaptive plumbing. This is a precaution; the
            // reproduced Sony abort/no-output evidence is for the public DASH sample.
            path.endsWith(".m3u8") -> "HLS"
            else -> null
        }
        return if (kind == null) PlaybackEngineRoute(PlaybackEngine.VLC)
            else PlaybackEngineRoute(PlaybackEngine.MEDIA3, "Using Media3 for this $kind stream")
    }
}
