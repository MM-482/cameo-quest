package dev.pov.tv

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.tv.TvContract
import android.net.Uri
import android.os.Build
import android.provider.BaseColumns
import dev.pov.tv.data.PlaybackIdentity
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

internal object CameoTvWatchNext {
    internal data class Row(val token: String, val identity: PlaybackIdentity, val recent: PlaybackStore.Recent)

    private const val PREFS = "cameo_launcher_continue"
    private const val HOST = "watch-next"
    private const val PATH = "resume"
    private val executor = Executors.newSingleThreadScheduledExecutor()
    private var scheduled: ScheduledFuture<*>? = null

    fun supported(context: Context): Boolean =
        Build.VERSION.SDK_INT >= 26 && CameoDevice.isTelevision(context)

    fun enabled(context: Context): Boolean = preferences(context).getBoolean(CameoProfiles.activeId(context), false)

    fun setEnabled(context: Context, enabled: Boolean) {
        preferences(context).edit().putBoolean(CameoProfiles.activeId(context), enabled).apply()
        request(context, force = true)
    }

    fun onProfileChanged(context: Context) = request(context, force = true)

    /** Debounce checkpoint writes. Only public title metadata reaches Android's TV provider. */
    @Synchronized
    fun request(context: Context, force: Boolean = false) {
        val app = context.applicationContext
        if (!supported(app) || (!force && !enabled(app))) return
        if (scheduled?.isDone == false) scheduled?.cancel(false)
        scheduled = executor.schedule({ runCatching { publish(app) } }, if (force) 0L else 600L, TimeUnit.MILLISECONDS)
    }

    fun requested(intent: Intent): Boolean =
        intent.action == Intent.ACTION_VIEW && intent.data?.scheme == "cameo" &&
            intent.data?.host == HOST && intent.data?.pathSegments?.firstOrNull() == PATH

    fun resolve(context: Context, intent: Intent): PlaybackStore.Recent? {
        if (!supported(context) || !enabled(context) || !requested(intent)) return null
        val parts = intent.data?.pathSegments.orEmpty()
        if (parts.size != 2 || !parts[1].matches(Regex("[0-9a-f]{40}"))) return null
        val profile = CameoProfiles.activeId(context)
        return rows(profile, PlaybackStore(context, profile).continueWatching()).firstOrNull { it.token == parts[1] }?.recent
    }

    internal fun rows(profile: String, history: List<PlaybackStore.Recent>): List<Row> = history.asSequence().mapNotNull { recent ->
        val id = recent.identity ?: return@mapNotNull null
        if (!CameoMovieNight.accepts(id) || recent.duration <= 0 || recent.position <= 30_000 ||
            recent.position >= recent.duration * .95) return@mapNotNull null
        val key = "${profile.length}:$profile:${id.type}:${id.imdbId}:${id.season}:${id.episode}"
        val token = MessageDigest.getInstance("SHA-256").digest(key.toByteArray())
            .take(20).joinToString("") { "%02x".format(it.toInt() and 255) }
        Row(token, id, recent)
    }.distinctBy { it.token }.take(12).toList()

    @android.annotation.TargetApi(26)
    private fun publish(app: Context) {
        val profile = CameoProfiles.activeId(app)
        val wanted = if (enabled(app)) rows(profile, PlaybackStore(app, profile).continueWatching()) else emptyList()
        val resolver = app.contentResolver
        val table = TvContract.WatchNextPrograms.CONTENT_URI
        val internalId = TvContract.WatchNextPrograms.COLUMN_INTERNAL_PROVIDER_ID
        val existing = mutableMapOf<String, Long>()
        val matches = wanted.associateBy { it.token }
        resolver.query(table, arrayOf(BaseColumns._ID, internalId, TvContract.WatchNextPrograms.COLUMN_PACKAGE_NAME),
            null, null, null)?.use { cursor ->
            while (cursor.moveToNext()) {
                if (cursor.getString(2) != app.packageName) continue
                val raw = cursor.getString(1)?.takeIf { it.startsWith("cameo:") } ?: continue
                val token = raw.removePrefix("cameo:")
                val id = cursor.getLong(0)
                if (token !in matches || existing.putIfAbsent(token, id) != null)
                    resolver.delete(ContentUris.withAppendedId(table, id), null, null)
            }
        } ?: return
        for (row in wanted) {
            if (profile != CameoProfiles.activeId(app) || !enabled(app)) return
            val deepLink = Intent(Intent.ACTION_VIEW,
                Uri.Builder().scheme("cameo").authority(HOST).appendPath(PATH).appendPath(row.token).build(),
                app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            val values = ContentValues().apply {
                put(internalId, "cameo:${row.token}")
                put(TvContract.WatchNextPrograms.COLUMN_TYPE, if (row.identity.type == "movie")
                    TvContract.WatchNextPrograms.TYPE_MOVIE else TvContract.WatchNextPrograms.TYPE_TV_EPISODE)
                put(TvContract.WatchNextPrograms.COLUMN_WATCH_NEXT_TYPE, TvContract.WatchNextPrograms.WATCH_NEXT_TYPE_CONTINUE)
                put(TvContract.WatchNextPrograms.COLUMN_TITLE, row.identity.title)
                if (row.identity.type == "series") put(TvContract.WatchNextPrograms.COLUMN_EPISODE_DISPLAY_NUMBER,
                    "S${row.identity.season} E${row.identity.episode}")
                put(TvContract.WatchNextPrograms.COLUMN_LAST_ENGAGEMENT_TIME_UTC_MILLIS, System.currentTimeMillis())
                put(TvContract.WatchNextPrograms.COLUMN_LAST_PLAYBACK_POSITION_MILLIS, row.recent.position.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
                put(TvContract.WatchNextPrograms.COLUMN_DURATION_MILLIS, row.recent.duration.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
                put(TvContract.WatchNextPrograms.COLUMN_POSTER_ART_URI,
                    "https://images.metahub.space/poster/small/${row.identity.imdbId}/img")
                put(TvContract.WatchNextPrograms.COLUMN_INTENT_URI, deepLink.toUri(Intent.URI_INTENT_SCHEME))
            }
            val current = existing[row.token]
            if (current == null) resolver.insert(table, values)
            else resolver.update(ContentUris.withAppendedId(table, current), values, null, null)
        }
    }

    private fun preferences(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
