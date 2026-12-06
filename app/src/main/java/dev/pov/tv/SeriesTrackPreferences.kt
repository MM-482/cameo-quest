package dev.pov.tv

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.TrackSelectionParameters
import dev.pov.tv.data.PlaybackIdentity
import java.util.Locale

internal data class SeriesTracks(val audio: String? = null, val subtitles: String? = null) {
    val subtitlesOff get() = subtitles == "off"
    val subtitleLanguage get() = subtitles?.takeUnless { subtitlesOff }

    fun apply(base: TrackSelectionParameters): TrackSelectionParameters = base.buildUpon().apply {
        audio?.let { setPreferredAudioLanguage(it) }
        if (subtitlesOff) setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
        else subtitleLanguage?.let { setPreferredTextLanguage(it); setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false) }
    }.build()
}

/** Only language choices travel across episodes. Native track indices and external files stay with their video. */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
internal class SeriesTrackPreferences(context: Context, profileId: String = CameoProfiles.activeId(context)) {
    private val settings = context.applicationContext.getSharedPreferences(
        CameoProfiles.scopedKey("cameo_series_languages", profileId), Context.MODE_PRIVATE
    )

    fun get(identity: PlaybackIdentity?): SeriesTracks {
        val key = key(identity) ?: return SeriesTracks()
        return SeriesTracks(settings.getString("$key:audio", null), settings.getString("$key:subtitles", null))
    }

    fun remember(identity: PlaybackIdentity?, choice: PlayerTrackChoice) {
        val key = key(identity) ?: return
        if (!choice.selectable) return
        val type = when (choice.type) {
            C.TRACK_TYPE_AUDIO -> "audio"
            C.TRACK_TYPE_TEXT -> "subtitles"
            else -> return
        }
        val value = when (choice.kind) {
            TrackChoiceKind.AUTOMATIC -> null
            TrackChoiceKind.OFF -> if (choice.type == C.TRACK_TYPE_TEXT) "off" else return
            TrackChoiceKind.TRACK -> {
                val group = choice.group ?: return
                if (choice.index !in 0 until group.length) return
                validLanguage(group.getFormat(choice.index).language) ?: return
            }
        }
        val field = "$key:$type"
        settings.edit().apply { if (value == null) remove(field) else putString(field, value) }.apply()
    }

    private fun key(identity: PlaybackIdentity?): String? {
        if (identity?.type != "series" || identity.imdbId.isBlank() ||
            identity.imdbId.length > 180 || identity.catalogNamespace.length > 180) return null
        return "${identity.catalogNamespace.length}:${identity.catalogNamespace}:${identity.imdbId}"
    }

    private fun validLanguage(raw: String?): String? {
        val value = raw?.trim()?.replace('_', '-')?.lowercase(Locale.ROOT).orEmpty()
        return value.takeIf { it != "und" && LANGUAGE.matches(it) }
    }

    private companion object {
        val LANGUAGE = Regex("[a-z]{2,3}(?:-[a-z0-9]{2,8}){0,3}")
    }
}
