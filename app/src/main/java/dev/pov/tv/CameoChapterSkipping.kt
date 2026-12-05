package dev.pov.tv

/** Embedded chapter titles and bounds belong to the currently opened file. */
internal object CameoChapterSkipping {
    enum class Kind(val label: String) {
        INTRO("Skip intro"),
        RECAP("Skip recap"),
    }

    data class Segment(val kind: Kind, val startMillis: Long, val endMillis: Long)

    fun current(chapters: List<PlaybackChapter>, positionMillis: Long, durationMillis: Long): Segment? {
        if (positionMillis < 0 || durationMillis <= 0 || positionMillis >= durationMillis) return null
        val ordered = chapters.sortedBy { it.startMillis }
        val matching = ordered.indexOfLast { it.startMillis <= positionMillis }
        if (matching < 0) return null
        val chapter = ordered[matching]
        val start = chapter.startMillis
        if (start !in 0..minOf(900_000L, durationMillis / 2) ||
            ordered.count { it.startMillis == start } != 1) return null
        val kind = when (chapter.name.trim().lowercase(java.util.Locale.ROOT).replace(Regex("[^a-z0-9]+"), " ").trim()) {
            "intro", "introduction", "opening", "opening credits", "opening titles", "opening theme" -> Kind.INTRO
            "recap", "episode recap", "previous episode recap", "previously", "previously on" -> Kind.RECAP
            else -> return null
        }
        val nextStart = ordered.getOrNull(matching + 1)?.startMillis?.takeIf { it > start && it < durationMillis }
        val explicitEnd = chapter.durationMillis.takeIf { it > 0 && it < durationMillis - start }?.let { start + it }
        val end = listOfNotNull(explicitEnd, nextStart).minOrNull() ?: return null
        // A named sequence still needs a bounded, credible interval with part of the video left.
        if (end - start !in 5_000L..300_000L || durationMillis - end < 2_000 || positionMillis >= end - 750) return null
        return Segment(kind, start, end)
    }
}
