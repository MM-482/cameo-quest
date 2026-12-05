package dev.pov.tv

import android.content.Context
import dev.pov.tv.data.MediaItemData
import dev.pov.tv.data.SourceItem

/**
 * What this device has learned about how fast a video reaches it.
 *
 * A version plays without pauses only while it arrives at least as fast as it plays. The player measures how
 * fast a version arrived while it kept pausing, and Play then starts the versions that weigh less than that
 * before the ones that weigh more. A heavier version that later plays steadily lifts the limit again, and so
 * does time: the connection and the service that sends the file both change.
 *
 * It belongs to the device, not to a viewing profile, and holds no address, title or account detail.
 */
internal object CameoDeliverySpeed {
    /**
     * [starvedKbit] is the arrival speed measured at [starvedAt] (wall clock) while a version kept pausing.
     * [carriedKbit] is the heaviest version that has played steadily since then.
     */
    data class Learned(val starvedKbit: Int = 0, val starvedAt: Long = 0L, val carriedKbit: Int = 0)

    /** What Play needs to weigh a version: the limit, and how long the title runs. */
    data class Limit(val ceilingKbit: Int, val minutes: Int)

    internal const val VALID_MILLIS = 14L * 24 * 60 * 60 * 1000
    /** A version's bitrate rises and falls around its average, so it needs room under the measured speed. */
    internal const val HEADROOM = 0.85
    private const val MOVIE_MINUTES = 110
    private const val EPISODE_MINUTES = 45
    /** Below this no video plays at all; above it the size on offer is a whole season, not one video. */
    private val PLAUSIBLE_KBIT = 300..150_000
    private const val STORE = "cameo_delivery_speed"
    private val advertisedBytes =
        Regex("(?i)(?<![A-Za-z0-9_])([0-9]+(?:[.,][0-9]{1,3})?)[ \\u00a0]*(TiB|GiB|MiB|TB|GB|MB)(?![A-Za-z0-9])")
    private val runtimes = object : LinkedHashMap<String, Int>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Int>?) = size > 64
    }

    /** The heaviest version, in kbit/s, expected to play without pauses. Null when nothing says there is a limit. */
    fun ceilingKbit(learned: Learned, now: Long): Int? {
        if (learned.starvedKbit <= 0 || now - learned.starvedAt !in 0L..VALID_MILLIS) return null
        return maxOf((learned.starvedKbit * HEADROOM).toInt(), learned.carriedKbit)
    }

    /** The size a source advertises in its name or details, in bytes. */
    fun advertisedBytes(source: SourceItem): Long? {
        val match = advertisedBytes.find(source.title + "\n" + source.detail) ?: return null
        val amount = match.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return null
        // Release sizes are counted in 1024s whichever unit they are labelled with.
        val unit = when (match.groupValues[2].lowercase().first()) { 't' -> 1L shl 40; 'g' -> 1L shl 30; else -> 1L shl 20 }
        return (amount * unit).toLong().takeIf { it > 0 }
    }

    /** The average bitrate of a version from its advertised size and the title's running time. */
    fun kbit(source: SourceItem, minutes: Int): Int? {
        if (minutes <= 0) return null
        val bytes = advertisedBytes(source) ?: return null
        return (bytes * 8 / 1000 / (minutes * 60L)).toInt().takeIf { it in PLAUSIBLE_KBIT }
    }

    /** Whether [source] is known to weigh more than [limit] allows. An unknown size is never held against it. */
    fun tooHeavy(source: SourceItem, limit: Limit?): Boolean =
        limit != null && (kbit(source, limit.minutes)?.let { it > limit.ceilingKbit } == true)

    /** Title pages pass by here, so Play knows how long the title runs without asking the catalogue again. */
    fun noteRuntime(item: MediaItemData) {
        val minutes = CameoDiscoverySearch.runtime(item.runtime) ?: return
        if (item.imdbId.isNotBlank()) synchronized(runtimes) { runtimes[item.type + ":" + item.imdbId] = minutes }
    }

    fun minutes(type: String, imdbId: String): Int =
        synchronized(runtimes) { runtimes["$type:$imdbId"] } ?: if (type == "series") EPISODE_MINUTES else MOVIE_MINUTES

    fun limit(context: Context, type: String, imdbId: String, now: Long = System.currentTimeMillis()): Limit? =
        ceilingKbit(learned(context), now)?.let { Limit(it, minutes(type, imdbId)) }

    fun learned(context: Context): Learned = runCatching {
        val store = context.applicationContext.getSharedPreferences(STORE, Context.MODE_PRIVATE)
        Learned(store.getInt("starved_kbit", 0), store.getLong("starved_at", 0L), store.getInt("carried_kbit", 0))
    }.getOrDefault(Learned())

    /** A version kept pausing while it arrived at [kbit]. */
    fun noteStarved(context: Context, kbit: Int, now: Long = System.currentTimeMillis()) {
        if (kbit !in PLAUSIBLE_KBIT) return
        runCatching {
            context.applicationContext.getSharedPreferences(STORE, Context.MODE_PRIVATE).edit()
                .putInt("starved_kbit", kbit).putLong("starved_at", now).remove("carried_kbit").apply()
        }
    }

    /** A version weighing [kbit] played steadily. If that is more than the limit allowed, the limit rises to it. */
    fun noteSteady(context: Context, kbit: Int, now: Long = System.currentTimeMillis()) {
        if (kbit !in PLAUSIBLE_KBIT) return
        val ceiling = ceilingKbit(learned(context), now) ?: return
        if (kbit > ceiling) runCatching {
            context.applicationContext.getSharedPreferences(STORE, Context.MODE_PRIVATE).edit().putInt("carried_kbit", kbit).apply()
        }
    }

    fun forget(context: Context) {
        runCatching { context.applicationContext.getSharedPreferences(STORE, Context.MODE_PRIVATE).edit().clear().apply() }
    }

    /** How far into a video a saved place is, in words: "45 seconds", "1 minute", "37 minutes". */
    fun place(millis: Long): String = when (val minutes = millis / 60_000) {
        0L -> "${millis / 1000} seconds"
        1L -> "1 minute"
        else -> "$minutes minutes"
    }

    /** "38 Mbps", for telling the viewer what was measured. */
    fun describe(kbit: Int): String =
        if (kbit >= 10_000) "${(kbit + 500) / 1000} Mbps" else String.format(java.util.Locale.ROOT, "%.1f Mbps", kbit / 1000.0)
}
