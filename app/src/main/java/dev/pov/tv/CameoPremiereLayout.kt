package dev.pov.tv

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import kotlin.math.roundToInt

/** Native measurements from the 348-unit Midnight Premiere phone reference. */
internal class CameoPremiereLayout private constructor(private val context: Context, width: Int) {
    private val scale = width / 348f
    private val density = context.resources.displayMetrics.density

    val browseHero = units(363)
    val detailHero = units(352)
    val contentInset = units(17)
    val categoryInset = units(14)
    val categoryTop = units(69)
    val categoryHeight = maxOf(units(47), 48)
    val browseContentTop = categoryTop + categoryHeight
    val topControls = units(14)
    val displayTitle = units(35)
    val captionBottom = units(15)
    val imageGap = units(9)
    val titleSpacing = -.066f

    fun units(reference: Int): Int = (reference * scale).roundToInt()

    fun scrim(): Drawable {
        val colors = intArrayOf(0x43070910, Color.TRANSPARENT, Color.TRANSPARENT, 0x600D0E10, 0xFF0D0E10.toInt())
        return GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, colors).apply {
            if (Build.VERSION.SDK_INT >= 29) setColors(colors, floatArrayOf(0f, .35f, .51f, .72f, 1f))
        }
    }

    fun coralAction(visualHeight: Int, touchHeight: Int, circular: Boolean = false): Drawable {
        val fill = GradientDrawable().apply {
            setColor(0xFFFC6374.toInt())
            cornerRadius = visualHeight * density / 2f
            setStroke(density.roundToInt().coerceAtLeast(1), 0x6EFFB1AD)
        }
        val inset = ((touchHeight - visualHeight).coerceAtLeast(0) * density / 2f).roundToInt()
        val sides = if (circular) inset else 0
        return RippleDrawable(ColorStateList.valueOf(0x28000000), InsetDrawable(fill, sides, inset, sides, inset), null)
    }

    companion object {
        fun forScreen(context: Context, theme: MobileCameoTheme): CameoPremiereLayout? {
            val configuration = context.resources.configuration
            val width = configuration.screenWidthDp
            return if (theme == MobileCameoTheme.MIDNIGHT_PREMIERE && width in 1..599) CameoPremiereLayout(context, width)
            else null
        }
    }
}
