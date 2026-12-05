package dev.pov.tv

import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.provider.Settings

internal enum class CameoTvGlassMode(val id: String, val label: String) {
    CLEAR("clear", "Clear"), FROSTED("frosted", "Frosted"), HIGH_CONTRAST("contrast", "High Contrast"),
}

/** Device appearance only. This store contains no account or playback data. */
internal class CameoTvGlassPreferences(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("cameo_tv_glass", Context.MODE_PRIVATE)
    var mode: CameoTvGlassMode
        get() = CameoTvGlassMode.entries.firstOrNull { it.id == prefs.getString("mode", "frosted") } ?: CameoTvGlassMode.FROSTED
        set(value) { prefs.edit().putString("mode", value.id).apply() }
    var reducedMotion: Boolean
        get() = prefs.getBoolean("reduced_motion", false)
        set(value) { prefs.edit().putBoolean("reduced_motion", value).apply() }
    /** tvOS's navigation clicks: a soft tick as focus moves and a click for OK. On by default, as on tvOS. */
    var navigationSounds: Boolean
        get() = prefs.getBoolean("navigation_sounds", true)
        set(value) { prefs.edit().putBoolean("navigation_sounds", value).apply() }
    /** tvOS Accessibility's Bold Text: every weight one step heavier. */
    var boldText: Boolean
        get() = prefs.getBoolean("bold_text", false)
        set(value) { prefs.edit().putBoolean("bold_text", value).apply(); CameoTvTextStyle.bold = value }
    /** tvOS Accessibility's Larger Text: page and menu type drawn about an eighth larger. */
    var largerText: Boolean
        get() = prefs.getBoolean("larger_text", false)
        set(value) { prefs.edit().putBoolean("larger_text", value).apply(); CameoTvTextStyle.larger = value }
    /** Minutes of no remote use before the library screensaver starts; 0 turns it off. */
    var screensaverMinutes: Int
        get() = prefs.getInt("screensaver_minutes", 5).takeIf { it in SCREENSAVER_CHOICES } ?: 5
        set(value) { prefs.edit().putInt("screensaver_minutes", value).apply() }

    companion object {
        val SCREENSAVER_CHOICES = listOf(0, 2, 5, 10)
        private var contrastReadAt = -2000L
        private var systemContrast = false
        fun motionEnabled(context: Context): Boolean = !CameoTvGlassPreferences(context).reducedMotion && ValueAnimator.areAnimatorsEnabled()
        fun highContrast(context: Context): Boolean {
            if (CameoTvGlassPreferences(context).mode == CameoTvGlassMode.HIGH_CONTRAST) return true
            val now = android.os.SystemClock.uptimeMillis()
            if (now - contrastReadAt >= 1000L) {
                systemContrast = runCatching { Settings.Secure.getInt(context.contentResolver, "high_text_contrast_enabled", 0) != 0 }.getOrDefault(false)
                contrastReadAt = now
            }
            return systemContrast
        }
    }
}

internal object CameoTvGlassSettings {
    fun screensaverLabel(minutes: Int) = if (minutes <= 0) "Off" else "After $minutes minutes"
    fun nextScreensaver(minutes: Int): Int = CameoTvGlassPreferences.SCREENSAVER_CHOICES.let { choices ->
        choices[(choices.indexOf(minutes) + 1).mod(choices.size)]
    }

    fun summary(context: Context): String = CameoTvGlassPreferences(context).let {
        "${it.mode.label} · ${if (it.reducedMotion) "Reduced motion" else "Standard motion"}" +
            if (it.navigationSounds) "" else " · Sounds off"
    }

    fun show(activity: Activity, theme: ThemeSpec, onChanged: () -> Unit) {
        val preferences = CameoTvGlassPreferences(activity)
        val modes = CameoTvGlassMode.entries
        val labels = modes.map { "${if (it == preferences.mode) "✓  " else ""}${it.label}" } +
            "Reduced motion · ${if (preferences.reducedMotion) "On" else "Off"}" +
            "Navigation sounds · ${if (preferences.navigationSounds) "On" else "Off"}" +
            "Screensaver · ${screensaverLabel(preferences.screensaverMinutes)}" +
            "Bold Text · ${if (preferences.boldText) "On" else "Off"}" +
            "Larger Text · ${if (preferences.largerText) "On" else "Off"}"
        CameoPanels.builder(activity, theme).setTitle("Glass and motion")
            .setMessage("Clear reveals more artwork through the material. Frosted softens it. High Contrast uses opaque surfaces and removes refraction. Reduced motion keeps focus changes immediate. Navigation sounds click softly as you move. The screensaver shows artwork from your own titles.")
            .setItems(labels.toTypedArray()) { _, index ->
                when (index - modes.size) {
                    in Int.MIN_VALUE..-1 -> preferences.mode = modes[index]
                    0 -> preferences.reducedMotion = !preferences.reducedMotion
                    1 -> preferences.navigationSounds = !preferences.navigationSounds
                    2 -> preferences.screensaverMinutes = nextScreensaver(preferences.screensaverMinutes)
                    3 -> preferences.boldText = !preferences.boldText
                    else -> preferences.largerText = !preferences.largerText
                }
                onChanged()
            }.setNegativeButton("Close", null).show()
    }
}
