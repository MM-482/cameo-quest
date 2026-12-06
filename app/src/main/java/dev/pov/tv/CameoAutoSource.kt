package dev.pov.tv

import android.media.MediaCodecList
import dev.pov.tv.data.SourceItem

/**
 * Chooses the version Cameo starts when the viewer presses Play without asking which source to use.
 *
 * Only versions that can start now take part: a direct link or a file already cached in the debrid account.
 * They are ordered by the best advertised resolution that does not exceed the viewer's limit (4K, then 1080p,
 * then 720p), then by the preferred audio language, keeping the source list's own order as the tie-breaker.
 *
 * Where the device has learned how fast video reaches it ([CameoDeliverySpeed]), versions that weigh more than
 * that come after every version that fits: a picture that keeps pausing is worse than a lighter one that plays.
 * Versions this device's video hardware cannot keep up with ([CameoVideoHardware]: codec, 10-bit colour, size and
 * frame rate) come after all of those: they stutter however fast they arrive.
 */
internal object CameoAutoSource {
    enum class Limit(val id: String, val label: String, val tier: Int) {
        UHD("4k", "4K", 4), FHD("1080p", "1080p", 3), HD("720p", "720p", 2);

        companion object {
            fun from(id: String?): Limit = entries.firstOrNull { it.id == id } ?: UHD
        }
    }

    data class Preferences(val limit: Limit, val englishAudio: Boolean, val av1Decoder: Boolean,
        val hardware: CameoVideoHardware.Device? = null)

    private const val UNKNOWN_TIER = 1
    private val tiers = mapOf("4K" to 4, "1080p" to 3, "720p" to 2, "576p" to 1, "480p" to 1, "360p" to 0, "240p" to 0)
    private fun word(value: String) = Regex("(?<![A-Za-z0-9])(?:$value)(?![A-Za-z0-9])", RegexOption.IGNORE_CASE)
    private val av1 = word("av1")
    private val dolbyVision = word("dv|dovi|dolby[ ._-]?vision")
    private val hdr = word("hdr|hdr10|hdr10\\+|hdr10plus")
    private val remux = word("remux")
    private val english = word("eng|english|dual[ ._-]?audio|dual|multi|multi[ ._-]?audio|dub|dubbed|en")
    private val otherLanguageOnly = word(
        "ita|italian|fre|french|truefrench|vff|vf|vostfr|spa|spanish|esp|latino|castellano|ger|german|deu|" +
            "rus|russian|hin|hindi|tam|tamil|tel|telugu|kor|korean|chi|chinese|pol|polish|por|portuguese|" +
            "tur|turkish|ara|arabic|jpn|japanese|raw")

    /** Whether this device can decode AV1 video in hardware or software. Sources in AV1 are skipped otherwise. */
    val deviceDecodesAv1: Boolean by lazy {
        runCatching {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { info ->
                !info.isEncoder && info.supportedTypes.any { it.equals("video/av01", ignoreCase = true) }
            }
        }.getOrDefault(false)
    }

    /** A hardware AV1 decoder (not Android's software one), which Media3 can use for AV1 versions. */
    val hardwareAv1: Boolean by lazy {
        runCatching {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { info ->
                !info.isEncoder && info.supportedTypes.any { it.equals("video/av01", ignoreCase = true) } &&
                    (if (android.os.Build.VERSION.SDK_INT >= 29) info.isHardwareAccelerated else !info.name.startsWith("c2.android."))
            }
        }.getOrDefault(false)
    }

    fun preferences(limitId: String?, audioLanguage: String?) =
        Preferences(Limit.from(limitId), audioLanguage == "en", deviceDecodesAv1, CameoVideoHardware.device)

    fun playableNow(source: SourceItem) = source.directUrl.isNotBlank() || source.cached

    /** Every version Cameo would start, best first. Empty when nothing suitable can start right away. */
    fun rank(sources: List<SourceItem>, preferences: Preferences, delivery: CameoDeliverySpeed.Limit? = null): List<SourceItem> =
        sources.withIndex().mapNotNull { (index, source) ->
            if (!playableNow(source)) return@mapNotNull null
            val text = source.title + " " + source.detail
            if (!preferences.av1Decoder && av1.containsMatchIn(text)) return@mapNotNull null
            val resolution = tiers[CameoSourceQuality.label(source)] ?: UNKNOWN_TIER
            if (resolution > preferences.limit.tier) return@mapNotNull null
            // A Dolby Vision file without an HDR10 base layer shows wrong colours outside a Dolby Vision
            // pipeline. It may still start, but only after every version of the next quality down.
            val tier = resolution * 2 - if (dolbyVision.containsMatchIn(text) && !hdr.containsMatchIn(text)) 3 else 0
            val language = when {
                !preferences.englishAudio -> 0
                english.containsMatchIn(text) -> 2
                otherLanguageOnly.containsMatchIn(text) -> -2
                else -> 0
            }
            // A 4K remux streams at several times an encode's bitrate; prefer an encode of the same resolution.
            val steady = if (resolution >= 4 && remux.containsMatchIn(text)) -1 else 0
            // Among versions too heavy for the connection, the lightest pauses least.
            val weight = if (CameoDeliverySpeed.tooHeavy(source, delivery)) CameoDeliverySpeed.kbit(source, delivery!!.minutes) ?: 0 else 0
            Ranked(source, tier, language + steady, index, weight, preferences.hardware?.plays(source) == false)
        }.sortedWith(compareBy<Ranked> { it.stutters }.thenBy { it.tooHeavyKbit }.thenByDescending { it.tier }.thenByDescending { it.preference }
            .thenBy { it.order }).map { it.source }

    /**
     * [tooHeavyKbit] is 0 for a version that fits the connection, or whose weight is not known. [stutters] is true for
     * a version this device's video hardware is known not to keep up with.
     */
    private data class Ranked(val source: SourceItem, val tier: Int, val preference: Int, val order: Int, val tooHeavyKbit: Int,
        val stutters: Boolean)
}
