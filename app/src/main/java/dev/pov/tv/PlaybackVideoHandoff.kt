package dev.pov.tv

import android.os.Build
import android.os.Handler
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import android.view.SurfaceView
import android.view.View
import android.view.ViewTreeObserver
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import java.lang.ref.WeakReference

@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
internal class PlaybackVideoHandoff(private val handler: Handler) {
    private class Transfer(
        val player: Player,
        source: PlayerView,
        val retainedSurface: Surface?,
        val toFullscreen: Boolean,
        val onCancelled: () -> Unit,
    ) {
        val source = WeakReference(source)
        var destination: WeakReference<PlayerView>? = null
        var attachListener: View.OnAttachStateChangeListener? = null
        var sourceObserver: ViewTreeObserver? = null
        var output: Surface? = null
        var boundAt = 0L
        var launched = false
        var rendered = false
        var launch: Runnable? = null
        var watchingPictures = false
        /** VLC without a retained output restarts its decoder on the incoming surface. */
        val restartsDecoder = player is LibVlcPlayer && retainedSurface == null
    }

    private val picture = PlaybackFramePicture("cameo_playback_handoff_picture")
    private var transfer: Transfer? = null
    private val expire = Runnable { clear() }

    fun prepare(
        player: Player,
        source: PlayerView,
        toFullscreen: Boolean,
        onCancelled: () -> Unit,
        navigate: () -> Unit,
        retainedSurface: Surface? = null,
    ) {
        clear()
        val next = Transfer(player, source, retainedSurface, toFullscreen, onCancelled)
        transfer = next
        val launch = Runnable {
            if (transfer === next && !next.launched) {
                next.launched = true
                removeLaunch(next)
                navigate()
            }
        }
        // Source capture can fail or finish late. It cannot trap navigation.
        next.launch = launch
        handler.postDelayed(launch, if (retainedSurface == null) 85L else 180L)
        handler.postDelayed(expire, when {
            next.restartsDecoder -> VLC_RESTART_COVER_MS
            retainedSurface == null -> 1_350L
            else -> 1_850L
        })
        picture.capture(source, retainedSurface) {
            if (transfer !== next) return@capture
            val observer = source.viewTreeObserver
            if (!next.launched && retainedSurface != null && Build.VERSION.SDK_INT >= 29 && source.isHardwareAccelerated &&
                observer.isAlive && picture.showOn(source, keepOtherTargets = true)) {
                next.sourceObserver = observer
                observer.registerFrameCommitCallback(launch)
                source.postInvalidateOnAnimation()
                Log.d("CameoVlcOutput", "handoff cover mounted on outgoing view")
            } else {
                launch.run()
            }
            if (transfer === next) {
                if (picture.hasPicture) mount(next) else clear()
            }
        }
    }

    fun present(view: PlayerView, fullscreen: Boolean) {
        val current = transfer ?: return
        if (!current.launched || current.toFullscreen != fullscreen || current.source.get() === view) return
        val previous = current.destination?.get()
        if (previous === view) return
        if (previous != null) {
            if (current.retainedSurface == null) {
                clear()
                return
            }
            unmount(current)
        }
        current.destination = WeakReference(view)
        if (current.restartsDecoder) watchPictures(current)
        if (view.isAttachedToWindow) mount(current) else {
            val listener = object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(attached: View) = mount(current)
                override fun onViewDetachedFromWindow(detached: View) = detach(view)
            }
            current.attachListener = listener
            view.addOnAttachStateChangeListener(listener)
        }
    }

    fun expectOutput(player: ExoPlayer, view: PlayerView) {
        val current = transfer ?: return
        if (current.player !== player || current.destination?.get() !== view || current.rendered) return
        current.output = (view.videoSurfaceView as? SurfaceView)?.holder?.surface
        current.boundAt = SystemClock.elapsedRealtime()
        mount(current)
    }

    fun rendered(player: ExoPlayer, output: Any, renderedAt: Long) {
        val current = transfer ?: return
        val view = current.destination?.get() ?: return
        if (current.player !== player || current.output !== output || renderedAt < current.boundAt) return
        retire(current, view)
    }

    fun retainedFrameComposed(player: LibVlcPlayer, view: PlayerView, output: Surface) {
        val current = transfer ?: return
        if (current.player !== player || current.retainedSurface !== output || current.destination?.get() !== view) return
        retire(current, view)
    }

    /** Keeps the last picture up until VLC shows new pictures on the incoming view, not merely an attached surface. */
    private fun watchPictures(current: Transfer) {
        val vlc = current.player as? LibVlcPlayer ?: return
        if (current.watchingPictures) return
        current.watchingPictures = true
        var baseline: Long? = null
        val watch = object : Runnable {
            override fun run() {
                if (transfer !== current || current.rendered) return
                val view = current.destination?.get()
                val surface = view?.videoSurfaceView as? SurfaceView
                if (view == null || !vlc.drawsOn(surface) || !vlc.nativeSurfacesReady || vlc.nativeVideoTrack < 0) {
                    baseline = null
                    handler.postDelayed(this, PICTURE_POLL_MS)
                    return
                }
                val frames = vlc.renderedOutputFrames
                val start = baseline ?: frames.also { baseline = it }
                if (frames >= start + NEW_PICTURES || frames in 1 until start) retire(current, view)
                else handler.postDelayed(this, PICTURE_POLL_MS)
            }
        }
        handler.post(watch)
    }

    private fun retire(current: Transfer, view: PlayerView) {
        if (current.rendered) return
        current.rendered = true
        if (picture.isMountedOn(view)) {
            // Leave the cover in place through the first composition of the new buffer.
            view.postOnAnimation { view.postOnAnimation { if (transfer === current) clear() } }
        } else clear()
    }

    fun detach(view: PlayerView) {
        val current = transfer ?: return
        if (current.destination?.get() === view) {
            if (current.retainedSurface == null || current.rendered) clear()
            else unmount(current) // Phone rotation can replace the incoming mini view.
        } else {
            picture.detach(view)
            cancelPreparing(view)
        }
    }

    fun cancelPreparing(view: PlayerView) {
        val current = transfer ?: return
        if (!current.launched && current.source.get() === view) clear()
    }

    fun clear() {
        val current = transfer
        transfer = null
        current?.let {
            removeLaunch(it)
            unmount(it)
        }
        handler.removeCallbacks(expire)
        picture.clear()
        if (current != null && !current.launched) current.onCancelled()
    }

    private fun removeLaunch(current: Transfer) {
        val launch = current.launch ?: return
        handler.removeCallbacks(launch)
        if (Build.VERSION.SDK_INT >= 29) {
            current.sourceObserver?.takeIf { it.isAlive }?.unregisterFrameCommitCallback(launch)
        }
        current.sourceObserver = null
        current.launch = null
    }

    private fun unmount(current: Transfer) {
        current.destination?.get()?.let { view ->
            current.attachListener?.let(view::removeOnAttachStateChangeListener)
            picture.detach(view)
        }
        current.attachListener = null
        current.destination = null
    }

    private fun mount(current: Transfer) {
        if (transfer === current && !current.rendered && (current.player as? ExoPlayer)?.videoFormat?.drmInitData == null) {
            val view = current.destination?.get() ?: return
            val retained = current.retainedSurface != null
            if (picture.showOn(view, keepOtherTargets = retained) && retained) {
                Log.d("CameoVlcOutput", "handoff cover mounted on incoming view")
            }
        }
    }

    private companion object {
        const val VLC_RESTART_COVER_MS = 3_500L
        const val PICTURE_POLL_MS = 40L
        const val NEW_PICTURES = 3
    }
}
