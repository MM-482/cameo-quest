package dev.pov.tv

import dev.pov.tv.data.MediaItemData
import java.text.Normalizer
import java.util.Locale

/** Ranks exact provider matches and the catalog records whose metadata fits a description. */
internal object CameoDiscoverySearch {
    data class Query(
        val original: String,
        val terms: List<String>,
        val genre: String?,
        val years: IntRange?,
        val maximumMinutes: Int?,
        val person: String?,
        val role: String?,
    ) {
        val structured: Boolean get() = genre != null || years != null || maximumMinutes != null || person != null
    }

    private val cap = Regex("""\b(?:under|shorter than|less than|up to|at most|max(?:imum)?)\s+([0-9]{1,3}|one|two|three)\s*(hours?|hrs?|h|minutes?|mins?|m)\b(?:\s*(?:and\s*)?([0-9]{1,2})\s*(?:minutes?|mins?|m)\b)?""")
    private val decade = Regex("""(?<!\d)((?:19|20)?\d0)['’]?s\b""")
    private val year = Regex("""\b(?:19|20)\d{2}\b""")
    private val people = Regex("""\b(directed by|starring|with actor|with actress|featuring)\s+([\p{L}][\p{L}\p{M} .’'-]{1,78}?)(?=\s+(?:under|from|before|after|during|in the)\b|[,;]|$)""")
    private val stop = setOf("and", "the", "about", "where", "with", "movie", "movies", "show", "shows", "film", "films",
        "series", "find", "looking", "for", "that", "from", "which", "what", "there", "they", "one", "over", "some", "was", "were", "under")
    private val genres = linkedMapOf(
        "science fiction" to "Sci-Fi", "sci-fi" to "Sci-Fi", "scifi" to "Sci-Fi", "animation" to "Animation",
        "documentary" to "Documentary", "action" to "Action", "adventure" to "Adventure", "comedy" to "Comedy",
        "drama" to "Drama", "fantasy" to "Fantasy", "horror" to "Horror", "mystery" to "Mystery",
        "romance" to "Romance", "thriller" to "Thriller", "western" to "Western", "musical" to "Musical", "crime" to "Crime",
    ).map { (alias, genre) -> Regex("""\b""" + Regex.escape(alias) + """\b""") to genre }

    fun parse(value: String): Query {
        val original = value.trim().take(200)
        var remaining = original.lowercase(Locale.ROOT)
        val person = people.find(remaining)
        if (person != null) remaining = remaining.replaceRange(person.range, " ")
        val time = cap.find(remaining)
        val limit = time?.let {
            val token = it.groupValues[1]
            val amount = token.toIntOrNull() ?: listOf("one", "two", "three").indexOf(token) + 1
            val hours = it.groupValues[2].startsWith('h')
            (amount * if (hours) 60 else 1) + if (hours) (it.groupValues[3].toIntOrNull() ?: 0) else 0
        }?.takeIf { it in 1..900 }
        if (time != null) remaining = remaining.replaceRange(time.range, " ")
        val decadeMatch = decade.find(remaining)
        val yearMatch = if (decadeMatch == null) year.find(remaining) else null
        val years = decadeMatch?.groupValues?.get(1)?.toIntOrNull()?.let { number ->
            val start = when (number) {
                in 0..20 -> number + 2000
                in 30..90 -> number + 1900
                else -> number
            }
            start..start + 9
        } ?: yearMatch?.value?.toIntOrNull()?.let { it..it }
        val dated = decadeMatch ?: yearMatch
        if (dated != null) remaining = remaining.replaceRange(dated.range, " ")
        val genreMatch = genres.firstNotNullOfOrNull { (pattern, genre) ->
            pattern.find(remaining)?.let { genre to it }
        }
        if (genreMatch != null) remaining = remaining.replaceRange(genreMatch.second.range, " ")
        return Query(original, words(remaining), genreMatch?.first, years, limit, person?.groupValues?.get(2)?.trim(),
            if (person?.groupValues?.get(1) == "directed by") "director" else person?.let { "cast" })
    }

    fun order(
        query: Query,
        providerMatches: List<MediaItemData>,
        indexed: List<MediaItemData>,
        verifiedPeople: Set<Pair<String, String>> = emptySet(),
    ): List<MediaItemData> {
        val primary = providerMatches.map { it.type to it.imdbId }.toSet()
        val text = normalize(query.original).trim()
        return (providerMatches + indexed).distinctBy { it.type to it.imdbId }.mapNotNull { item ->
            val key = item.type to item.imdbId
            val title = normalize(item.title).trim()
            val exact = title == text && query.person == null
            if (!exact) {
                if (query.person != null && key !in verifiedPeople) return@mapNotNull null
                if (query.genre != null && item.genres.none { normalize(it) == normalize(query.genre) }) return@mapNotNull null
                if (query.years != null) {
                    val release = year.find(item.year)?.value?.toIntOrNull() ?: return@mapNotNull null
                    if (release !in query.years) return@mapNotNull null
                }
                if (query.maximumMinutes != null && runtime(item.runtime)?.let { it <= query.maximumMinutes } != true) return@mapNotNull null
            }
            val titleWords = words(title).toSet()
            val synopsis = words(item.description).toSet()
            val titleHits = query.terms.count { it in titleWords }
            val plotHits = query.terms.count { it in synopsis }
            val provider = key in primary && !query.structured
            val enoughWords = query.terms.isEmpty() && query.structured ||
                query.terms.isNotEmpty() && titleHits + plotHits >= (query.terms.size + 1) / 2
            if (!exact && !provider && !enoughWords) return@mapNotNull null
            val score = if (exact) 1000 else titleHits * 16 + plotHits * 5 + if (provider) 35 else 0
            item to score
        }.sortedByDescending { it.second }.take(72).map { it.first }
    }

    fun runtime(value: String): Int? {
        val text = value.trim().lowercase(Locale.ROOT)
        if (text.isEmpty()) return null
        val hours = Regex("""\b(\d+)\s*(?:hours?|hrs?|h)""").find(text)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        val minutes = Regex("""\b(\d+)\s*(?:minutes?|mins?|m)\b""").find(text)?.groupValues?.get(1)?.toIntOrNull()
        val total = hours.toLong() * 60L + (minutes ?: if (hours == 0) text.toIntOrNull() ?: 0 else 0)
        return total.toInt().takeIf { total in 1L..900L }
    }

    private fun normalize(text: String) = Normalizer.normalize(text.lowercase(Locale.ROOT), Normalizer.Form.NFKD)
        .replace(Regex("""\p{M}+"""), "")

    private fun words(text: String): List<String> = normalize(text).split(Regex("""[^\p{L}\p{N}]+"""))
        .filter { it.length > 2 && it !in stop }.distinct()
}
