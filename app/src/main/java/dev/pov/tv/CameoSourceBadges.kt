package dev.pov.tv

/**
 * The badges tvOS puts beside a version: picture (4K or HD), range (Dolby Vision, HDR10+, HDR), sound (Atmos,
 * 7.1, 5.1) and size, read only from what the version's own name and details advertise.
 */
internal object CameoSourceBadges {
    private fun advertised(pattern: String) = Regex("(?<![A-Za-z0-9])(?:$pattern)(?![A-Za-z0-9])", RegexOption.IGNORE_CASE)
    private val uhd = advertised("2160p|4k|uhd")
    private val hd = advertised("1080p|1080i|720p")
    private val dolbyVision = advertised("dolby[ ._-]*vision|dovi|dv")
    private val hdr10Plus = advertised("hdr10[+]|hdr10plus")
    private val hdr = advertised("hdr10|hdr|hlg")
    private val atmos = advertised("atmos")
    private val sevenOne = advertised("(?:ddp?|dd[+]|eac3|truehd|dts|aac)?7[ .]1")
    private val fiveOne = advertised("(?:ddp?|dd[+]|eac3|ac3|truehd|dts|aac)?5[ .]1")
    private val bytes = Regex("(?i)(?<![A-Za-z0-9_])([0-9]+(?:[.,][0-9]{1,3})?)[ \u00a0]*(TiB|GiB|MiB|TB|GB|MB)(?![A-Za-z0-9])")

    fun of(text: String): List<String> = buildList {
        when {
            uhd.containsMatchIn(text) -> add("4K")
            hd.containsMatchIn(text) -> add("HD")
        }
        when {
            dolbyVision.containsMatchIn(text) -> add("Dolby Vision")
            hdr10Plus.containsMatchIn(text) -> add("HDR10+")
            hdr.containsMatchIn(text) -> add("HDR")
        }
        when {
            atmos.containsMatchIn(text) -> add("Atmos")
            sevenOne.containsMatchIn(text) -> add("7.1")
            fiveOne.containsMatchIn(text) -> add("5.1")
        }
        bytes.find(text)?.let { add("${it.groupValues[1]} ${it.groupValues[2].replace("i", "")}") }
    }
}
