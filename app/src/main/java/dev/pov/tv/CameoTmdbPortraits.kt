package dev.pov.tv

/** Provider-attributed billing portraits from Cinemeta. TMDB does not supply a photographer or license per image. */
internal object CameoTmdbPortraits {
    private const val CDN = "https://image.tmdb.org/t/p/w185"
    private const val SITE = "https://www.themoviedb.org"
    private val profilePath = Regex("/[A-Za-z0-9_-]{6,80}\\.(?:jpg|jpeg|png)")

    fun create(name: String, path: String, personId: Int?): CameoPortrait? {
        if (!profilePath.matches(path)) return null
        val thumbnail = CDN + path
        return CameoPortrait(
            thumbnailUrl = thumbnail,
            sourceUrl = personId?.takeIf { it > 0 }?.let { "$SITE/person/$it" } ?: thumbnail,
            title = "$name portrait",
            credit = "Photo provided by The Movie Database (TMDB).",
            licenseLabel = "TMDB Terms of Use",
            licenseUrl = "$SITE/terms-of-use",
            provider = CameoPortraitProvider.TMDB,
        )
    }

    fun isThumbnailUrl(address: String): Boolean =
        address.startsWith(CDN) && profilePath.matches(address.removePrefix(CDN))
}
