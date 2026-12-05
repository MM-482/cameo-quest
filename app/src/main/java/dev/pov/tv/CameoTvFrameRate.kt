package dev.pov.tv

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView

/** Fullscreen video advertises its cadence on the actual composed surface. Android owns mode selection. */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
internal class CameoTvFrameRate(
    private val context: Context,
    private val enabled: () -> Boolean,
) {
    private var surface: Surface? = null
    private var rate = 0f
    private val supported by lazy { supports(context) }
    private var observedHolder: SurfaceHolder? = null
    private val surfaceLifecycle = object : SurfaceHolder.Callback {
        override fun surfaceCreated(holder: SurfaceHolder) = clearSurfaceVote()
        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit
        override fun surfaceDestroyed(holder: SurfaceHolder) = clearSurfaceVote()
    }

    fun update(player: Player?, view: PlayerView, ownsOutput: Boolean) {
        val output = view.videoSurfaceView as? SurfaceView
        if (!enabled() || !supported || !ownsOutput || view.player !== player || output == null ||
            player == null || player.playbackState == Player.STATE_IDLE || player.playbackState == Player.STATE_ENDED ||
            player.playbackParameters.speed != 1f) {
            clear()
            return
        }
        if (observedHolder !== output.holder) {
            clear()
            observedHolder = output.holder
            output.holder.addCallback(surfaceLifecycle)
        }
        val fps = when (player) {
            is ExoPlayer -> player.videoFormat?.frameRate
            is LibVlcPlayer -> player.videoFrameRate.takeIf { player.remoteOutputName == null }
            else -> null
        }
        val target = if (player is LibVlcPlayer && player.retainsVideoOutput) player.retainedVideoSurface(output)
            else output.holder.surface
        if (target == null || !target.isValid || !usable(fps)) {
            clearSurfaceVote()
            return
        }
        val value = requireNotNull(fps)
        if (target === surface && rate == value) return
        if (target !== surface) clearSurfaceVote()
        // Keep an existing vote during brief pauses and buffering; avoid repeated HDMI switches.
        if (!player.isPlaying) return
        if (vote(target, value)) { surface = target; rate = value }
    }

    fun clear() {
        clearSurfaceVote()
        observedHolder?.removeCallback(surfaceLifecycle)
        observedHolder = null
    }

    private fun clearSurfaceVote() {
        val previous = surface
        surface = null
        rate = 0f
        if (previous?.isValid == true) vote(previous, 0f)
    }

    private fun vote(output: Surface, value: Float): Boolean = runCatching {
        when {
            Build.VERSION.SDK_INT >= 31 -> output.setFrameRate(value, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE,
                Surface.CHANGE_FRAME_RATE_ALWAYS)
            Build.VERSION.SDK_INT >= 30 -> output.setFrameRate(value, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE)
        }
        true
    }.getOrDefault(false)

    companion object {
        @Suppress("DEPRECATION")
        fun supports(context: Context): Boolean {
            if (Build.VERSION.SDK_INT < 30 || !CameoDevice.isTelevision(context)) return false
            val display = context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY) ?: return false
            return display.supportedModes.map { it.refreshRate }.distinct().size > 1
        }

        fun usable(rate: Float?): Boolean = rate != null && rate.isFinite() && rate in 12f..120f
    }
}
