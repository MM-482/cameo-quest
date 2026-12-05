package dev.pov.tv

import android.app.Activity
import android.content.ContextWrapper
import android.graphics.PixelFormat
import android.graphics.Rect
import android.util.Log
import android.view.Surface
import android.view.SurfaceControl
import android.view.SurfaceView
import android.view.WindowManager
import androidx.annotation.RequiresApi
import org.videolan.libvlc.interfaces.IVLCVout

/** The decoder owns one output pair. Each window supplies a parent for its two layers. */
@RequiresApi(33)
internal class VlcRetainedOutput {
    private class Plane(name: String, format: Int, opaque: Boolean) {
        val control: SurfaceControl = SurfaceControl.Builder().setName(name)
            .setBufferSize(WIDTH, HEIGHT).setFormat(format).setOpaque(opaque).build()
        val surface: Surface = try {
            Surface(control)
        } catch (error: RuntimeException) {
            control.release()
            throw error
        }

        fun release() {
            surface.release()
            control.release()
        }
    }

    private val video = Plane("Cameo VLC video", PixelFormat.OPAQUE, true)
    private val subtitles = try {
        Plane("Cameo VLC subtitles", PixelFormat.RGBA_8888, false)
    } catch (error: RuntimeException) {
        video.release()
        throw error
    }
    private var parentView: SurfaceView? = null
    private var composedView: SurfaceView? = null
    private var moveGeneration = 0
    private val outputBounds = Rect(0, 0, WIDTH, HEIGHT)

    fun surfaceFor(view: SurfaceView): Surface? =
        video.surface.takeIf { composedView === view && it.isValid }

    fun connect(vout: IVLCVout, layout: IVLCVout.OnNewVideoLayoutListener) {
        vout.setVideoSurface(video.surface, null)
        vout.setSubtitlesSurface(subtitles.surface, null)
        vout.setWindowSize(WIDTH, HEIGHT)
        var ready = false
        val attachment = object : IVLCVout.Callback {
            override fun onSurfacesCreated(output: IVLCVout) { ready = true }
            override fun onSurfacesDestroyed(output: IVLCVout) { ready = false }
        }
        vout.addCallback(attachment)
        try {
            vout.attachViews(layout)
        } catch (error: IllegalArgumentException) {
            val source = error.stackTrace.firstOrNull()
            // LibVLC 3.7.7 signals Ready on the first raw surface. It installs
            // the subtitle surface before throwing on its second signal.
            if (!ready || !video.surface.isValid || !subtitles.surface.isValid || error.message != "invalid state" ||
                source?.className != "org.videolan.libvlc.AWindow" || source.methodName != "onSurfaceCreated") throw error
        } finally {
            vout.removeCallback(attachment)
        }
        check(ready) { "The retained VLC outputs did not become ready" }
        Log.d("CameoVlcOutput", "native output pair ready")
    }

    fun showOn(view: SurfaceView, onPicture: () -> Unit) {
        val parent = view.surfaceControl?.takeIf(SurfaceControl::isValid)
            ?: error("The VLC destination surface is unavailable")
        parentView = view
        composedView = null
        val generation = ++moveGeneration
        SurfaceControl.Transaction().use { transaction ->
            transaction.reparent(video.control, parent)
                .setLayer(video.control, 2)
                .setVisibility(video.control, true)
                .reparent(subtitles.control, parent)
                .setLayer(subtitles.control, 3)
                .setVisibility(subtitles.control, true)
            fit(transaction, view)
            transaction.addTransactionCommittedListener(view.context.mainExecutor) {
                if (moveGeneration != generation) return@addTransactionCommittedListener
                view.postOnAnimation {
                    if (moveGeneration == generation && view.isAttachedToWindow && view.surfaceControl === parent) {
                        composedView = view
                        onPicture()
                    }
                }
            }.apply()
        }
        Log.d("CameoVlcOutput", "moved retained layers width=${view.width} height=${view.height}")
    }

    fun resize(view: SurfaceView) {
        if (parentView !== view || !view.isAttachedToWindow || view.width <= 0 || view.height <= 0) return
        SurfaceControl.Transaction().use { transaction ->
            fit(transaction, view)
            transaction.apply()
        }
    }

    private fun fit(transaction: SurfaceControl.Transaction, view: SurfaceView) {
        // Each Surface maps its queued buffers to the layer's fixed logical
        // size. Scale that canvas, even when the decoder's frame size differs.
        val scaleX = view.width.toFloat() / WIDTH
        val scaleY = view.height.toFloat() / HEIGHT
        transaction.setCrop(video.control, outputBounds).setScale(video.control, scaleX, scaleY)
            .setCrop(subtitles.control, outputBounds).setScale(subtitles.control, scaleX, scaleY)
    }
    fun hide() {
        if (parentView == null) return
        moveGeneration++
        parentView = null
        composedView = null
        SurfaceControl.Transaction().use { transaction ->
            transaction.reparent(video.control, null).reparent(subtitles.control, null).apply()
        }
    }

    /** The caller detaches VLC's native outputs before releasing their producers. */
    fun release() {
        try {
            hide()
        } finally {
            subtitles.release()
            video.release()
        }
    }

    companion object {
        private const val WIDTH = 960
        private const val HEIGHT = 540

        fun canDisplayIn(view: SurfaceView): Boolean {
            if (!view.isAttachedToWindow || !view.isHardwareAccelerated || view.surfaceControl?.isValid != true) return false
            val activity = generateSequence(view.context) { context ->
                (context as? ContextWrapper)?.baseContext?.takeUnless { it === context }
            }.take(12).filterIsInstance<Activity>().firstOrNull() ?: return false
            return activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE == 0
        }
    }
}
