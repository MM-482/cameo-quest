package dev.pov.tv

import android.content.Context
import java.util.Locale

/** Device preferences contain no service credentials. Engine changes apply to the next video. */
class PlaybackPreferences(context: Context, profileId: String = CameoProfiles.activeId(context)) {
    private val preferences = context.applicationContext.getSharedPreferences("pov_playback_preferences", Context.MODE_PRIVATE)
    private val subtitleLanguageKey = CameoProfiles.scopedKey("subtitle_language", profileId)
    private val audioLanguageKey = CameoProfiles.scopedKey("audio_language", profileId)
    private val autoStartKey = CameoProfiles.scopedKey("auto_start", profileId)
    private val qualityLimitKey = CameoProfiles.scopedKey("quality_limit", profileId)
    private val subtitlesOffKey = CameoProfiles.scopedKey("subtitles_off", profileId)

    /**
     * Control Center's Subtitles switch: off means videos start without subtitles, even where a file marks a
     * track as its default. Choosing a subtitle track in the player still shows it.
     */
    var subtitlesOff: Boolean
        get() = runCatching { preferences.getBoolean(subtitlesOffKey, false) }.getOrDefault(false)
        set(value) { check(preferences.edit().putBoolean(subtitlesOffKey, value).commit()) { "Subtitle preference could not be saved." } }

    /**
     * English unless the viewer chose otherwise. Null means Automatic: each file's own default track.
     * Automatic is stored explicitly, so an unset preference keeps the English default.
     */
    internal var audioLanguage: String?
        get() {
            val stored = runCatching { preferences.getString(audioLanguageKey, null) }.getOrNull()
            return when {
                stored == null -> DEFAULT_AUDIO
                stored == AUTOMATIC_AUDIO -> null
                LANGUAGE.matches(stored) -> stored
                else -> DEFAULT_AUDIO
            }
        }
        set(value) {
            val language = value?.trim()?.lowercase(Locale.ROOT)
            require(language == null || LANGUAGE.matches(language)) { "Enter an audio language such as en, ja, or es." }
            check(preferences.edit().putString(audioLanguageKey, language ?: AUTOMATIC_AUDIO).commit()) {
                "Audio language could not be saved."
            }
        }

    /** Play starts the best version that is ready now, instead of showing the source list first. */
    var startAutomatically: Boolean
        get() = runCatching { preferences.getBoolean(autoStartKey, true) }.getOrDefault(true)
        set(value) { check(preferences.edit().putBoolean(autoStartKey, value).commit()) { "Playback preference could not be saved." } }

    /** The highest resolution an automatic start may choose: 4k, 1080p or 720p. */
    var qualityLimit: String
        get() = runCatching { preferences.getString(qualityLimitKey, QUALITY_LIMITS.first()) }.getOrNull()
            ?.takeIf { it in QUALITY_LIMITS } ?: QUALITY_LIMITS.first()
        set(value) {
            require(value in QUALITY_LIMITS) { "Choose 4K, 1080p or 720p." }
            check(preferences.edit().putString(qualityLimitKey, value).commit()) { "Quality preference could not be saved." }
        }

    var selectedEngine: PlaybackEngine
        get() = runCatching { PlaybackEngine.valueOf(preferences.getString("engine", "MEDIA3") ?: "MEDIA3") }
            .getOrDefault(PlaybackEngine.MEDIA3)
        set(value) { check(preferences.edit().putString("engine", value.name).commit()) { "Playback preference could not be saved." } }

    var matchContentFrameRate: Boolean
        get() = runCatching { preferences.getBoolean("match_content_frame_rate", false) }.getOrDefault(false)
        set(value) {
            check(preferences.edit().putBoolean("match_content_frame_rate", value).commit()) { "Frame rate preference could not be saved." }
        }
    var providerId: String
        get() = runCatching { preferences.getString("provider", "torbox").orEmpty() }.getOrDefault("torbox")
            .takeIf { value -> dev.pov.tv.data.ProviderHub.SPECS.any { it.id == value } } ?: "torbox"
        set(value) {
            require(dev.pov.tv.data.ProviderHub.SPECS.any { it.id == value }) { "Choose a supported playback service." }
            check(preferences.edit().putString("provider", value).commit()) { "Playback service could not be saved." }
        }

    var subtitleLanguage: String
        get() = runCatching { preferences.getString(subtitleLanguageKey, "en").orEmpty() }.getOrDefault("en")
            .takeIf(LANGUAGE::matches) ?: "en"
        set(value) {
            val language = value.trim().lowercase(Locale.ROOT)
            require(LANGUAGE.matches(language)) { "Enter a subtitle language such as en, es, or pt-br." }
            check(preferences.edit().putString(subtitleLanguageKey, language).commit()) { "Subtitle preference could not be saved." }
        }

    internal var captionAppearance: CaptionAppearance
        get() {
            fun number(key: String, fallback: Int, allowed: List<Int>): Int =
                runCatching { preferences.getInt(key, fallback) }.getOrDefault(fallback).takeIf { it in allowed } ?: fallback
            return CaptionAppearance(
                number("caption_size", 16, CaptionAppearance.SIZES),
                number("caption_color", 0xFFFFFF, CaptionAppearance.COLORS),
                number("caption_background", 0, CaptionAppearance.BACKGROUNDS),
                number("caption_margin", 0, CaptionAppearance.MARGINS),
            )
        }
        set(value) {
            check(preferences.edit().putInt("caption_size", value.size).putInt("caption_color", value.color)
                .putInt("caption_background", value.backgroundOpacity).putInt("caption_margin", value.bottomMargin).commit()) {
                "Caption appearance could not be saved."
            }
        }
    internal companion object {
        private val LANGUAGE = Regex("[a-z]{2,3}(?:-[a-z0-9]{2,8})*")
        private const val DEFAULT_AUDIO = "en"
        private const val AUTOMATIC_AUDIO = "auto"
        val QUALITY_LIMITS = listOf("4k", "1080p", "720p")
    }
}
