package dev.pov.tv

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.SystemClock

/**
 * tvOS's navigation clicks: a soft tick when the remote moves focus and a rounder click for OK. Both are short,
 * quiet, preloaded sounds; a held key ticks at most about twenty times a second. Settings > Glass and motion.
 */
internal class CameoTvClicks(context: Context) : AutoCloseable {
    private val preferences = CameoTvGlassPreferences(context)
    private val pool = SoundPool.Builder()
        .setMaxStreams(3)
        .setAudioAttributes(AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build())
        .build()
    private val ready = HashSet<Int>()
    private val move: Int
    private val select: Int
    private var lastMove = 0L

    init {
        pool.setOnLoadCompleteListener { _, sound, status -> if (status == 0) ready += sound }
        move = pool.load(context, R.raw.cameo_tv_move, 1)
        select = pool.load(context, R.raw.cameo_tv_select, 1)
    }

    fun move(edge: Boolean = false) {
        val now = SystemClock.uptimeMillis()
        if (now - lastMove < 45L) return
        lastMove = now
        play(move, if (edge) .22f else .38f, if (edge) .82f else 1f)
    }

    fun select() = play(select, .42f, 1f)

    private fun play(sound: Int, volume: Float, rate: Float) {
        if (sound !in ready || !preferences.navigationSounds) return
        pool.play(sound, volume, volume, 1, 0, rate)
    }

    override fun close() = pool.release()
}
