package dev.pov.tv

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.TrackGroup
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import java.util.Locale

internal enum class TrackChoiceKind { AUTOMATIC, OFF, TRACK }

@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
internal data class PlayerTrackChoice(
    val label: String,
    val type: Int,
    val kind: TrackChoiceKind,
    val checked: Boolean,
    val group: TrackGroup? = null,
    val index: Int = -1,
    val selectable: Boolean = true,
    val selected: Boolean = false,
    val unavailableReason: String? = null,
    val presentation: PlayerSheetRowText = PlayerSheetRowText(label),
) {
    val focusKey: Any get() = TrackFocusKey(type, kind, group?.id, group?.getFormat(index)?.id, index)
}

private data class TrackFocusKey(val type: Int, val kind: TrackChoiceKind, val group: String?, val track: String?, val index: Int)

/** Track overrides affect only the requested type; selecting subtitles never resets audio. */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
internal object PlayerTrackOptions {
    fun choices(tracks: Tracks, parameters: TrackSelectionParameters, type: Int): List<PlayerTrackChoice> {
        require(type == C.TRACK_TYPE_AUDIO || type == C.TRACK_TYPE_TEXT)
        val disabled = type in parameters.disabledTrackTypes
        val overrides = parameters.overrides.values.filter { it.type == type }
        val result = mutableListOf(
            PlayerTrackChoice("Automatic", type, TrackChoiceKind.AUTOMATIC, !disabled && overrides.isEmpty())
        )
        if (type == C.TRACK_TYPE_TEXT) result += PlayerTrackChoice("Off", type, TrackChoiceKind.OFF, disabled)
        var ordinal = 0
        tracks.groups.filter { it.type == type }.forEach { group ->
            for (index in 0 until group.length) {
                val checked = !disabled && overrides.any { it.mediaTrackGroup == group.mediaTrackGroup && index in it.trackIndices }
                val selected = group.isTrackSelected(index)
                val reason = unsupportedReason(group.getTrackSupport(index))
                val labels = trackLabels(group.getTrackFormat(index), ++ordinal)
                val state = when {
                    selected -> if (type == C.TRACK_TYPE_AUDIO) "Playing" else "Active"
                    checked && reason == null -> "Requested"
                    else -> null
                }
                result += PlayerTrackChoice(
                    labels.full + buildString {
                        if (selected) append(" · Selected for playback")
                        if (reason != null) append(" · Manual selection unavailable: $reason")
                        else if (checked && !selected) append(" · Requested")
                    },
                    type, TrackChoiceKind.TRACK, checked, group.mediaTrackGroup, index,
                    selectable = reason == null, selected = selected, unavailableReason = reason,
                    presentation = labels.row.copy(
                        detail = listOfNotNull(labels.row.detail.takeIf(String::isNotBlank),
                            reason?.let { "Unavailable: $it" }).joinToString(" · "),
                        status = state,
                    ),
                )
            }
        }
        val titles = result.filter { it.kind == TrackChoiceKind.TRACK }
            .groupingBy { it.presentation.title }.eachCount()
        var trackNumber = 0
        return result.map { choice ->
            if (choice.kind != TrackChoiceKind.TRACK) return@map choice
            trackNumber++
            val row = choice.presentation
            if (titles.getValue(row.title) == 1) choice else choice.copy(
                presentation = row.copy(detail = listOf("Track $trackNumber", row.detail)
                    .filter(String::isNotBlank).joinToString(" · "))
            )
        }
    }

    fun apply(parameters: TrackSelectionParameters, choice: PlayerTrackChoice): TrackSelectionParameters {
        require(choice.type == C.TRACK_TYPE_AUDIO || choice.type == C.TRACK_TYPE_TEXT)
        require(choice.kind != TrackChoiceKind.OFF || choice.type == C.TRACK_TYPE_TEXT)
        require(choice.selectable) { "This device cannot select the track's format" }
        val builder = parameters.buildUpon().clearOverridesOfType(choice.type)
            .setTrackTypeDisabled(choice.type, choice.kind == TrackChoiceKind.OFF)
        if (choice.kind == TrackChoiceKind.TRACK) {
            val group = requireNotNull(choice.group)
            require(choice.index in 0 until group.length && group.type == choice.type)
            builder.setOverrideForType(TrackSelectionOverride(group, choice.index))
        }
        return builder.build()
    }

    fun label(format: Format, ordinal: Int): String = trackLabels(format, ordinal).full

    private data class TrackLabels(val full: String, val row: PlayerSheetRowText)

    private fun trackLabels(format: Format, ordinal: Int): TrackLabels {
        val rawLanguage = format.language.orEmpty().trim().replace('_', '-')
        var languageNames = emptyList<String>()
        val title = if (rawLanguage.isBlank() || rawLanguage.equals("und", true)) "Unknown language" else {
            val locale = Locale.forLanguageTag(rawLanguage)
            val display = locale.getDisplayName(Locale.getDefault()).ifBlank { rawLanguage }
            val native = locale.getDisplayName(locale).ifBlank { display }
            languageNames = listOf(display, native, rawLanguage)
            if (display.equals(native, true)) display else "$display / $native"
        }
        val language = if (languageNames.isEmpty()) title else "$title [${rawLanguage.take(24)}]"
        val sourceLabel = format.label?.takeIf { it.isNotBlank() && !it.equals(language, true) }?.take(70)
        val knownCodec = when (format.sampleMimeType) {
            "audio/mp4a-latm" -> "AAC"
            "audio/ac3" -> "AC-3"
            "audio/eac3" -> "E-AC-3"
            "audio/eac3-joc" -> "E-AC-3 JOC"
            "audio/vnd.dts" -> "DTS"
            "audio/vnd.dts.hd" -> "DTS-HD"
            "audio/true-hd" -> "TrueHD"
            "audio/opus" -> "Opus"
            "audio/vorbis" -> "Vorbis"
            "audio/flac" -> "FLAC"
            "audio/mpeg" -> "MP3"
            "text/vtt" -> "WebVTT"
            "application/ttml+xml" -> "TTML"
            "application/x-subrip" -> "SRT"
            "text/x-ssa" -> "SSA/ASS"
            "application/pgs" -> "PGS"
            "application/vobsub" -> "VobSub"
            else -> null
        }
        val rawCodec = format.codecs?.trim()?.takeIf(String::isNotBlank)
        val codec = knownCodec ?: rawCodec?.take(28) ?: format.sampleMimeType?.substringAfter('/')?.take(28)
        val fullCodec = codec?.takeIf(String::isNotBlank)?.let {
            val profile = rawCodec?.takeIf { value -> knownCodec != null && !value.equals(it, true) }?.take(28)
            if (profile == null) it else "$it ($profile)"
        }
        val channels = "${format.channelCount} ch".takeIf { format.channelCount > 0 }
        val flags = buildList {
            if (format.bitrate > 0) add("${format.bitrate / 1000} kb/s")
            if (format.selectionFlags and C.SELECTION_FLAG_FORCED != 0) add("Forced")
            if (format.roleFlags and C.ROLE_FLAG_COMMENTARY != 0) add("Commentary")
            if (format.roleFlags and C.ROLE_FLAG_DESCRIBES_MUSIC_AND_SOUND != 0) add("SDH")
        }
        val vendor = sourceLabel?.takeUnless { name ->
            languageNames.any { it.equals(name.trim(), true) } ||
                (format.channelCount == 2 && redundantStereoName(name, languageNames)) ||
                genericTrackName(name, languageNames)
        }
        val compactCodec = when {
            rawCodec?.startsWith("Text subtitles with various ", ignoreCase = true) == true -> knownCodec ?: "Text subtitles"
            fullCodec.equals("MPEG AAC Audio", true) || fullCodec.equals("AAC (MPEG AAC Audio)", true) -> "AAC"
            fullCodec == "x-vlc-unknown" || fullCodec == "x-vlc-subtitle" -> null
            else -> fullCodec
        }
        val channelLabel = when (format.channelCount) {
            1 -> "Mono"
            2 -> "Stereo"
            else -> channels
        }
        val full = (listOfNotNull(language, sourceLabel, fullCodec, channels) + flags).distinct().joinToString(" · ")
        val detail = (listOfNotNull(vendor, compactCodec, channelLabel) + flags).distinct().joinToString(" · ")
        return TrackLabels("$ordinal. $full", PlayerSheetRowText(title, detail))
    }

    private fun redundantStereoName(value: String, languages: List<String>): Boolean {
        val name = value.trim()
        return languages.any { language ->
            name.equals("$language stereo", true) ||
                languages.any { variant -> name.equals("$language stereo - [$variant]", true) }
        }
    }

    private val genericTrackLabel = Regex("""Track\s+\d+(?:\s*-\s*\[([^\]]+)])?""", RegexOption.IGNORE_CASE)

    private fun genericTrackName(value: String, languages: List<String>): Boolean {
        if (languages.isEmpty()) return false
        val match = genericTrackLabel.matchEntire(value.trim()) ?: return false
        val qualifier = match.groupValues[1]
        return qualifier.isEmpty() || languages.any { it.equals(qualifier, true) }
    }

    fun description(choices: List<PlayerTrackChoice>, type: Int, loading: Boolean): String {
        val tracks = choices.filter { it.kind == TrackChoiceKind.TRACK }
        val noun = if (type == C.TRACK_TYPE_AUDIO) "audio" else "subtitle"
        if (tracks.isEmpty()) return if (loading) {
            "Tracks are not loaded yet. This menu refreshes as the stream loads."
        } else {
            "This file exposes no embedded $noun tracks. The menu lists tracks from the open file."
        }
        val supported = tracks.count { it.selectable }
        val count = if (tracks.size == 1) "This file exposes only 1 $noun track." else "${tracks.size} $noun tracks in this file."
        val support = if (supported < tracks.size)
            " $supported manually selectable · ${tracks.size - supported} unavailable for manual selection." else ""
        return (count + support).trim()
    }

    private fun unsupportedReason(support: Int): String? = when (support) {
        C.FORMAT_HANDLED -> null
        C.FORMAT_EXCEEDS_CAPABILITIES -> "exceeds reported capabilities"
        C.FORMAT_UNSUPPORTED_DRM -> "unsupported copy protection"
        C.FORMAT_UNSUPPORTED_SUBTYPE -> "decoder does not support this codec"
        C.FORMAT_UNSUPPORTED_TYPE -> "unsupported media type"
        else -> "unsupported format"
    }
}

