package dev.pov.tv

import android.util.TypedValue
import android.view.View
import androidx.media3.ui.SubtitleView
import kotlin.math.roundToInt

/** Fits the Media3 cue viewport above the controls, using the fitted video's coordinates. */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
internal class PlayerCaptionClearance(
    private val subtitles: SubtitleView,
    private val dock: View?,
    private val isDockVisible: () -> Boolean,
) {
    private val frame = subtitles.parent as? View
    private val originalBottom = subtitles.paddingBottom
    private val captionLocation = IntArray(2)
    private val dockLocation = IntArray(2)
    private val gap = (8 * subtitles.resources.displayMetrics.density).roundToInt()
    private val updateAfterLayout = Runnable { update() }
    private val layoutChanged = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> scheduleUpdate() }
    private var textSizeFraction = SubtitleView.DEFAULT_TEXT_SIZE_FRACTION
    private var preferredBottomFraction = SubtitleView.DEFAULT_BOTTOM_PADDING_FRACTION
    private var appliedTextSize = Float.NaN
    private var appliedBottomFraction = preferredBottomFraction

    init {
        frame?.addOnLayoutChangeListener(layoutChanged)
        subtitles.addOnLayoutChangeListener(layoutChanged)
        dock?.addOnLayoutChangeListener(layoutChanged)
    }

    fun setMetrics(textSize: Float, bottomFraction: Float) {
        if (textSizeFraction != textSize) {
            textSizeFraction = textSize
            if (subtitles.height <= 0) {
                subtitles.setFractionalTextSize(textSize)
                appliedTextSize = Float.NaN
            }
        }
        preferredBottomFraction = bottomFraction
        update()
    }

    fun update(visible: Boolean = isDockVisible()) {
        if (subtitles.isInLayout) {
            scheduleUpdate()
            return
        }
        val height = subtitles.height - subtitles.paddingTop - originalBottom
        val clearance = if (height > 0 && subtitles.width > 0 && visible &&
            dock != null && dock.width > 0 && dock.height > 0) {
            subtitles.getLocationInWindow(captionLocation)
            dock.getLocationInWindow(dockLocation)
            val horizontalOverlap = captionLocation[0] + subtitles.width - subtitles.paddingRight > dockLocation[0] &&
                dockLocation[0] + dock.width > captionLocation[0] + subtitles.paddingLeft
            val dockTop = dockLocation[1] - dock.translationY.roundToInt()
            val captionBottom = captionLocation[1] + subtitles.height - originalBottom
            if (horizontalOverlap) (captionBottom - dockTop + gap).coerceIn(0, height - 1) else 0
        } else 0

        val bottom = originalBottom + clearance
        if (subtitles.paddingBottom != bottom) {
            subtitles.setPadding(subtitles.paddingLeft, subtitles.paddingTop, subtitles.paddingRight, bottom)
        }
        if (height > 0) {
            // Fractional text would otherwise get smaller when the caption viewport is inset.
            val size = height * textSizeFraction
            if (appliedTextSize != size) {
                subtitles.setFixedTextSize(TypedValue.COMPLEX_UNIT_PX, size)
                appliedTextSize = size
            }
        }
        // The dock inset already supplies clearance. Add just enough to honor the preferred
        // normal margin if it puts an ordinary bottom caption higher than the controls do.
        val bottomFraction = if (clearance == 0) preferredBottomFraction
            else (height * preferredBottomFraction - clearance).coerceAtLeast(0f) / (height - clearance)
        if (appliedBottomFraction != bottomFraction) {
            subtitles.setBottomPaddingFraction(bottomFraction)
            appliedBottomFraction = bottomFraction
        }
    }

    fun release() {
        frame?.removeOnLayoutChangeListener(layoutChanged)
        subtitles.removeOnLayoutChangeListener(layoutChanged)
        dock?.removeOnLayoutChangeListener(layoutChanged)
        subtitles.removeCallbacks(updateAfterLayout)
        update(visible = false)
    }

    private fun scheduleUpdate() {
        // Padding remeasures SubtitleView's drawing child. Apply it after the current
        // layout pass so a newly fitted video cannot keep a stale, shorter canvas.
        subtitles.removeCallbacks(updateAfterLayout)
        subtitles.post(updateAfterLayout)
    }
}
