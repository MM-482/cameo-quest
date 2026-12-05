package dev.pov.tv

import android.graphics.Color
import kotlin.math.roundToInt

internal enum class CameoDesign(
    val title: String,
    val description: String,
    val palette: ThemePalette,
    val isGlass: Boolean = false,
) {
    AFTER_HOURS("After Hours", "Full-width artwork and a dark cinema palette.",
        palette(0xFF101014, 0xFF25242A, 0xFFF8F5F0, 0xFFC3BAC1, 0xFFFF8574, 0xFFF8F5F0)),
    PRINT_EDITION("Print Edition", "An ivory canvas, serif titles, and a framed feature.",
        palette(0xFFF4ECDF, 0xFFE9DFCF, 0xFF211B1A, 0xFF5B5048, 0xFF9A3340, 0xFF9A3340, light = true)),
    SIGNAL("Signal", "Cool blue panels with the feature and its actions side by side.",
        palette(0xFF101827, 0xFF1E2B43, 0xFFF1F6FF, 0xFFBAC7DD, 0xFF9BBCFF, 0xFF9BBCFF)),
    MARQUEE("Marquee", "Plum, apricot, and a compact lineup alongside your feature.",
        palette(0xFF211421, 0xFF38263A, 0xFFFFF2ED, 0xFFE0C4D2, 0xFFFFAB88, 0xFFFFAB88)),
    STILLWATER("Stillwater", "Deep forest tones and a home screen that puts resuming first.",
        palette(0xFF101D1A, 0xFF1A2B24, 0xFFF2F5ED, 0xFFB2C7B9, 0xFFA8D9BA, 0xFFA8D9BA)),
    MIDNIGHT_PREMIERE("Midnight Premiere", "Full-bleed artwork, smoked glass, and a coral play button.",
        palette(0xFF0D0E10, 0xFF24242A, 0xFFF8F7F5, 0xFFD0C9C7, 0xFFFC6374, 0xFFFC6374)
            .copy(buttonText = 0xFF201015.toInt()), isGlass = true),
    VELVET_HOUSE("Velvet House", "Rose-tinted glass, large serif titles, and ivory controls.",
        palette(0xFF24151F, 0xFF392530, 0xFFFCF1EB, 0xFFE0BFC9, 0xFFF5E3D9, 0xFFF5E3D9), isGlass = true),
    /** The mobile dark appearance uses black and charcoal surfaces, white labels and a blue accent. */
    DEEP_CURRENT("Deep Current", "Apple's iOS 27 dark colours: black, glass, and the system blue for what you can press.",
        ThemePalette(
            background = 0xFF000000.toInt(),        // Backgrounds / Primary
            panel = 0xFF1C1C1E.toInt(),             // Backgrounds / Secondary (a grouped list's rows)
            text = 0xFFFFFFFF.toInt(),              // Labels / Primary
            muted = 0xB3EBEBF5.toInt(),             // Labels / Secondary: #EBEBF5 at 70%
            accent = 0xFF0091FF.toInt(),            // Accents / Blue, the kit's tint
            secondaryAccent = 0xFF3CD3FE.toInt(),   // Accents / Cyan
            buttonText = 0xFFFFFFFF.toInt(),        // a prominent button's label is white on the tint
            border = 0x2BFFFFFF,                    // Separators / Non-opaque: white at 17%
            navSelected = 0xFF1C1C1E.toInt(),
            progress = 0xFF0091FF.toInt(),
            primaryButton = 0xFF0091FF.toInt(),
            success = 0xFF30D158.toInt(),           // Accents / Green
        ), isGlass = true);

    val serifTitle get() = this == PRINT_EDITION || this == MARQUEE || this == STILLWATER || this == VELVET_HOUSE

    companion object {
        fun forPreference(id: String): CameoDesign = when (id) {
            "pearl" -> PRINT_EDITION
            "aurora" -> SIGNAL
            "cinema" -> MARQUEE
            "slate" -> STILLWATER
            else -> AFTER_HOURS
        }
    }
}

private fun palette(background: Long, panel: Long, ink: Long, muted: Long, accent: Long, button: Long, light: Boolean = false): ThemePalette {
    val surface = background.toInt()
    val text = ink.toInt()
    val focus = accent.toInt()
    return ThemePalette(surface, panel.toInt(), text, muted.toInt(), focus,
        blend(focus, text, .25f), if (light) Color.WHITE else surface,
        blend(surface, text, .25f), blend(surface, focus, .17f),
        focus, button.toInt())
}

/**
 * Television uses one neutral dark canvas in every dark theme, so artwork supplies the colour.
 * Buttons rest as glass and light up when focused; a theme keeps only its accent as a tint.
 */
internal fun ThemePalette.televisionCanvas(): ThemePalette {
    val surface = 0xFF131316.toInt()
    val ink = 0xFFFFFFFF.toInt()
    return copy(background = surface, panel = 0xFF25252A.toInt(), text = ink, muted = 0xFFA6A6AE.toInt(),
        secondaryAccent = blend(accent, ink, .25f), buttonText = ink, border = blend(surface, ink, .2f),
        navSelected = blend(surface, ink, .14f), progress = ink, primaryButton = 0x3DFFFFFF)
}

private fun blend(first: Int, second: Int, fraction: Float): Int {
    fun channel(shift: Int): Int {
        val start = (first ushr shift) and 0xff
        val end = (second ushr shift) and 0xff
        return (start + (end - start) * fraction).roundToInt() shl shift
    }
    return (0xff shl 24) or channel(16) or channel(8) or channel(0)
}
