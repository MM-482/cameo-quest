package dev.pov.tv

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.media3.ui.PlayerView
import kotlin.math.roundToInt

/**
 * Styles the phone and tablet playback dock. The playing surface stays with its existing video engine.
 * Television playback has its own layout and chrome in [CameoTvPlayerChrome].
 */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
internal class CameoGlassPlayerChrome(
    private val context: Context,
    private val design: CameoDesign,
) {
    private val material = CameoGlassChrome(context, design)
    private val radius = if (design == CameoDesign.VELVET_HOUSE) 12 else 22

    fun dock(playerView: PlayerView) {
        val strip = playerView.findViewById<LinearLayout>(R.id.pov_bottom_scrim)
        val actions = playerView.findViewById<LinearLayout>(R.id.pov_player_actions)
        val label = playerView.findViewById<TextView>(R.id.pov_playback_title)
        val title = label.parent as LinearLayout
        val timeline = playerView.findViewById<View>(androidx.media3.ui.R.id.exo_progress)

        strip.background = material.playbackSurface(radius)
        strip.elevation = dp(4).toFloat()
        strip.setPaddingRelative(dp(14), dp(6), dp(14), dp(8))
        setHeight(strip, WRAP_CONTENT)
        setHeight(title, WRAP_CONTENT)
        title.minimumHeight = dp(20)
        label.textSize = 14f
        val timelineHeight = dp(28)
        setHeight(timeline, timelineHeight)
        setHeight(timeline.parent as View, timelineHeight)
        for (id in listOf(androidx.media3.ui.R.id.exo_position, androidx.media3.ui.R.id.exo_duration)) {
            val time = playerView.findViewById<TextView>(id)
            time.layoutParams = time.layoutParams.apply { width = WRAP_CONTENT }
            time.minimumWidth = dp(39)
            time.maxLines = 1
        }
        setHeight(actions, WRAP_CONTENT)
        setHeight(actions.parent as View, WRAP_CONTENT)
        val transport = actions.findViewById<LinearLayout>(R.id.pov_player_transport)
        val utilities = actions.findViewById<LinearLayout>(R.id.pov_player_utilities)
        for (group in listOf(transport, utilities)) {
            for (index in 0 until group.childCount) {
                val button = group.getChildAt(index)
                button.layoutParams = (button.layoutParams as LinearLayout.LayoutParams).apply {
                    height = dp(48)
                    width = dp(48)
                    marginEnd = 0
                }
                button.minimumWidth = dp(48)
                button.minimumHeight = dp(48)
                if (button is ImageView) {
                    button.scaleType = ImageView.ScaleType.CENTER_INSIDE
                    val padding = dp(12)
                    button.setPaddingRelative(padding, padding, padding, padding)
                }
            }
        }
        for (index in 0 until utilities.childCount) {
            val button = utilities.getChildAt(index) as Button
            val name = button.contentDescription ?: button.text
            val icon = button.compoundDrawablesRelative[0] ?: context.getDrawable(R.drawable.pov_ic_more)
            val image = ImageButton(context).apply {
                id = button.id
                layoutParams = button.layoutParams
                scaleType = ImageView.ScaleType.CENTER
                setImageDrawable(icon)
                setPaddingRelative(0, 0, 0, 0)
                contentDescription = name
                tooltipText = name
            }
            utilities.removeViewAt(index)
            utilities.addView(image, index)
        }
        playerView.findViewById<ImageView>(androidx.media3.ui.R.id.exo_play_pause).apply {
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            val inset = dp(14)
            setPaddingRelative(inset, inset, inset, inset)
        }
        updateActionLayout(playerView, context.resources.configuration.screenWidthDp)
    }

    fun button(primary: Boolean, focused: Boolean): Drawable {
        if (primary) {
            // Keep the 28dp disc and its focus halo centered independently inside the 48dp target.
            val disc = InsetDrawable(material.frostedSurface(14, primary = true), dp(10))
            if (!focused) return disc
            val halo = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.TRANSPARENT)
                setStroke(dp(2), 0xFFF5F8FC.toInt())
            }
            return LayerDrawable(arrayOf(disc, InsetDrawable(halo, dp(5)))).apply {
                paddingMode = LayerDrawable.PADDING_MODE_STACK
            }
        }
        val shape = GradientDrawable().apply {
            cornerRadius = dp(radius).toFloat()
            setColor(if (focused) 0x22FFFFFF else Color.TRANSPARENT)
            if (focused) setStroke(dp(2), 0xFFF5F8FC.toInt())
        }
        val mask = GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = dp(radius).toFloat() }
        return RippleDrawable(ColorStateList.valueOf(0x24FFFFFF), shape, mask)
    }

    fun updateActionLayout(playerView: PlayerView, widthDp: Int): Boolean {
        val strip = playerView.findViewById<View>(R.id.pov_bottom_scrim)
        val actions = playerView.findViewById<LinearLayout>(R.id.pov_player_actions)
        val utilities = actions.findViewById<LinearLayout>(R.id.pov_player_utilities)
        val available = (widthDp - 28).coerceAtLeast(1)
        val dockWidth = minOf(available, 548)
        val params = strip.layoutParams as FrameLayout.LayoutParams
        val width = if (widthDp > 0) dp(dockWidth) else FrameLayout.LayoutParams.MATCH_PARENT
        val bottom = dp(12)
        val placement = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        if (params.width != width || params.bottomMargin != bottom || params.gravity != placement) {
            params.width = width
            params.bottomMargin = bottom
            params.gravity = placement
            strip.layoutParams = params
        }
        val compact = widthDp in 1 until 496
        actions.orientation = if (compact) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        actions.gravity = if (compact) Gravity.CENTER_HORIZONTAL else Gravity.CENTER_VERTICAL
        actions.findViewById<View>(R.id.pov_player_action_space).visibility =
            if (compact) View.GONE else View.VISIBLE
        val utilityParams = utilities.layoutParams as LinearLayout.LayoutParams
        val rowGap = if (compact) dp(4) else 0
        if (utilityParams.topMargin != rowGap) {
            utilityParams.topMargin = rowGap
            utilities.layoutParams = utilityParams
        }
        return compact
    }

    private fun setHeight(view: View, height: Int) {
        view.layoutParams = view.layoutParams.apply { this.height = height }
    }

    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).roundToInt()
}
