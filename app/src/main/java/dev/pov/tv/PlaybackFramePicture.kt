package dev.pov.tv

import android.app.Activity
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.PixelCopy
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import kotlin.math.roundToInt

/** A transient video-only picture for one playback session. Public calls are on the UI thread. */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
internal class PlaybackFramePicture(private val overlayTag: String = "pov_vlc_paused_picture") {
    private class Picture(owner: Player, item: MediaItem, val bitmap: Bitmap) {
        val player = WeakReference(owner)
        private val media = WeakReference(item)

        fun owner(): Player? {
            val current = player.get() ?: return null
            val item = media.get() ?: return null
            return current.takeIf { it.currentMediaItem === item }
        }
    }

    private class Capture(
        view: PlayerView, video: SurfaceView, val picture: Picture, val surface: Surface,
        val sourceBounds: Rect, val retained: Boolean, var onReady: (() -> Unit)?,
    ) : SurfaceHolder.Callback {
        val source = WeakReference(view)
        val sourceVideo = WeakReference(video)
        var invalidated = false
            private set
        var timeout: Runnable? = null

        override fun surfaceCreated(holder: SurfaceHolder) = Unit
        override fun surfaceDestroyed(holder: SurfaceHolder) { invalidated = true }
        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            if (width != sourceBounds.width() || height != sourceBounds.height()) invalidated = true
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var picture: Picture? = null
    private var pending: Capture? = null
    private var inFlight: Capture? = null
    private val overlays = WeakHashMap<PlayerView, WeakReference<ImageView>>()

    val hasPicture: Boolean get() = picture?.owner() != null
    val isShowing: Boolean get() = overlays.values.any { it.get()?.isShown == true }

    fun isMountedOn(view: PlayerView): Boolean = overlays[view]?.get()?.parent != null

    /** Delivers once on the UI thread unless cleared, and never waits for a failed PixelCopy indefinitely. */
    fun capture(view: PlayerView, retainedSurface: Surface? = null, onReady: () -> Unit) {
        val owner = view.player
        val item = owner?.currentMediaItem
        if (owner == null || item == null || item.localConfiguration?.drmConfiguration != null ||
            !windowAllowsPicture(view)) {
            clear()
            onReady()
            return
        }
        if (picture?.owner() === owner || inFlight != null) {
            onReady()
            return
        }
        clear()

        val video = view.videoSurfaceView as? SurfaceView
        val surface = retainedSurface ?: video?.holder?.surface
        if (video == null || surface == null || !surface.isValid || !video.isAttachedToWindow || video.width <= 0 || video.height <= 0) {
            onReady()
            return
        }
        val bounds = if (retainedSurface == null) Rect(video.holder.surfaceFrame)
        else {
            // The mini-player may be small even though the retained decoder
            // surface has a full frame. Keep the cover sharp when expanded.
            val size = owner.videoSize
            if (size.width > 0 && size.height > 0) Rect(0, 0, size.width, size.height)
            else Rect(0, 0, video.width, video.height)
        }
        if (bounds.isEmpty) {
            onReady()
            return
        }
        val scale = minOf(1f, 960f / bounds.width(), 540f / bounds.height())
        val bitmap = try {
            Bitmap.createBitmap((bounds.width() * scale).roundToInt().coerceAtLeast(1),
                (bounds.height() * scale).roundToInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        } catch (_: OutOfMemoryError) {
            onReady()
            return
        }
        val request = Capture(view, video, Picture(owner, item, bitmap), surface, bounds, retainedSurface != null, onReady)
        pending = request
        inFlight = request
        if (!request.retained) video.holder.addCallback(request)
        request.timeout = Runnable {
            if (request.retained) Log.d("CameoVlcOutput", "retained picture copy timed out")
            finishWaiting(request, deliver = true)
        }.also {
            mainHandler.postDelayed(it, if (request.retained) RETAINED_COPY_WAIT_MS else COPY_WAIT_MS)
        }
        // The legacy Surface PixelCopy call may wait inside the renderer. Keep
        // that work off the UI thread and retain the destination until it returns.
        try {
            Thread({
                try {
                    PixelCopy.request(request.surface, null, request.picture.bitmap,
                        { result -> copied(request, result) }, mainHandler)
                } catch (_: RuntimeException) {
                    mainHandler.post { copied(request, PixelCopy.ERROR_SOURCE_INVALID) }
                }
            }, "Cameo video picture").start()
        } catch (_: RuntimeException) {
            copied(request, PixelCopy.ERROR_UNKNOWN)
        } catch (_: OutOfMemoryError) {
            copied(request, PixelCopy.ERROR_UNKNOWN)
        }
    }

    fun showOn(view: PlayerView, keepOtherTargets: Boolean = false): Boolean {
        val current = picture ?: return false
        val owner = current.owner() ?: return false
        if (!windowAllowsPicture(view) || (view.player != null && view.player !== owner)) return false
        val content = view.findViewById<FrameLayout>(androidx.media3.ui.R.id.exo_content_frame) ?: return false
        val subtitles = view.findViewById<View>(androidx.media3.ui.R.id.exo_subtitles) ?: return false
        val shutter = view.findViewById<View>(androidx.media3.ui.R.id.exo_shutter) ?: return false
        val subtitleIndex = content.indexOfChild(subtitles)
        val shutterIndex = content.indexOfChild(shutter)
        if (shutterIndex < 0 || subtitleIndex <= shutterIndex) return false
        if (overlays[view]?.get()?.parent === content) return true

        if (!keepOtherTargets) removeOverlays()
        detach(view)
        val image = ImageView(view.context).apply {
            tag = overlayTag
            scaleType = ImageView.ScaleType.FIT_CENTER
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            setImageBitmap(current.bitmap)
        }
        content.addView(image, subtitleIndex, FrameLayout.LayoutParams(-1, -1))
        overlays[view] = WeakReference(image)
        return true
    }

    fun detach(view: PlayerView) {
        overlays.remove(view)?.get()?.let { image ->
            image.setImageDrawable(null)
            // A surface-loss callback can release this cover from inside the content frame's own walk.
            CameoViewRemoval.remove(image)
        }
    }

    fun clear() {
        pending?.let { finishWaiting(it, deliver = false) }
        removeOverlays()
        // A frame that was drawn can still be referenced by the renderer's old
        // display list. Drop the owned reference and leave reclamation to Android.
        picture = null
    }

    private fun copied(request: Capture, result: Int) {
        if (inFlight !== request) return
        inFlight = null
        val source = request.source.get()
        val video = request.sourceVideo.get()
        val owner = request.picture.owner()
        val sourceIsCurrent = if (request.retained) (owner as? LibVlcPlayer)?.retainsVideoOutput == true else
            source != null && video != null && source.player === owner &&
                source.videoSurfaceView === video && video.isAttachedToWindow && windowAllowsPicture(source) &&
                owner != null && video.holder.surface === request.surface && video.holder.surfaceFrame == request.sourceBounds
        val usable = pending === request && result == PixelCopy.SUCCESS && !request.invalidated &&
            request.surface.isValid && sourceIsCurrent
        if (request.retained) Log.d("CameoVlcOutput", "return picture copy result=$result accepted=$usable")
        if (usable) picture = request.picture else request.picture.bitmap.recycle()
        finishWaiting(request, deliver = true)
    }

    private fun finishWaiting(request: Capture, deliver: Boolean) {
        // Request identity fences both a timeout and a callback from a cleared session.
        if (pending !== request) return
        pending = null
        request.timeout?.let(mainHandler::removeCallbacks)
        request.timeout = null
        if (!request.retained) request.sourceVideo.get()?.holder?.removeCallback(request)
        val ready = request.onReady
        request.onReady = null
        if (deliver) ready?.invoke()
    }

    private fun removeOverlays() {
        overlays.keys.toList().forEach(::detach)
    }
    private fun windowAllowsPicture(view: View): Boolean {
        if (!view.isAttachedToWindow) return false
        var context = view.context
        repeat(12) {
            val host = context
            if (host is Activity) {
                val window = host.window
                return view.rootView === window.decorView &&
                    window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE == 0
            }
            val wrapper = host as? ContextWrapper ?: return false
            context = wrapper.baseContext ?: return false
            if (context === wrapper) return false
        }
        return false
    }

    private companion object {
        const val COPY_WAIT_MS = 180L
        const val RETAINED_COPY_WAIT_MS = 350L
    }
}
