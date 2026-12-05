package dev.pov.tv

import android.content.Context

/**
 * tvOS's Audio menu switches, built on VLC's ten-band equalizer (60 Hz .. 16 kHz), the one audio stage libVLC
 * can change while a video plays. Enhance Dialogue lifts the speech range; Reduce Loud Sounds softens the deep
 * booms that make action scenes loud at night. Decoded audio only: a passthrough stream to a receiver is unchanged.
 */
internal data class CameoSoundOptions(val enhanceDialogue: Boolean, val reduceLoudSounds: Boolean) {
    val active get() = enhanceDialogue || reduceLoudSounds

    /** Preamp then ten band gains in dB, or null for VLC's untouched output. */
    fun equalizer(): Pair<Float, FloatArray>? {
        if (!active) return null
        val bands = FloatArray(10)
        var preamp = 0f
        if (enhanceDialogue) {
            DIALOGUE.forEachIndexed { index, gain -> bands[index] += gain }
            preamp -= 3f
        }
        if (reduceLoudSounds) {
            QUIETER.forEachIndexed { index, gain -> bands[index] += gain }
            preamp -= 1f
        }
        return preamp to FloatArray(10) { bands[it].coerceIn(-20f, 20f) }
    }

    companion object {
        private val DIALOGUE = floatArrayOf(-3f, -1.5f, 0f, 1f, 2.5f, 4.5f, 3f, 0f, -1f, -1.5f)
        private val QUIETER = floatArrayOf(-9f, -6f, -2.5f, 0f, 0f, 0f, -.5f, -1.5f, -2f, -2f)
        private const val FILE = "pov_playback_preferences"

        fun read(context: Context): CameoSoundOptions = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE).let {
            CameoSoundOptions(it.getBoolean("enhance_dialogue", false), it.getBoolean("reduce_loud_sounds", false))
        }

        fun save(context: Context, value: CameoSoundOptions) {
            context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
                .putBoolean("enhance_dialogue", value.enhanceDialogue)
                .putBoolean("reduce_loud_sounds", value.reduceLoudSounds).apply()
        }
    }
}
