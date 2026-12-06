package dev.pov.tv

import android.content.Intent
import android.graphics.Outline
import android.graphics.SurfaceTexture
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import com.meta.spatial.runtime.PanelDisplay
import com.meta.spatial.runtime.PanelSurface
import com.meta.spatial.runtime.SamplerConfig
import com.meta.spatial.runtime.Scene
import com.meta.spatial.toolkit.AppSystemActivity

/**
 * Cameo's window on the Quest, drawn by Cameo itself so its corners can show the room.
 *
 * Meta's activity panels put an Android screen on a virtual display with no see-through pixels: visionOS's rounded
 * corners came out as black or stale wedges (seen on the headset, 2026-12-06). Here Cameo's screens still run as they
 * are (MainActivity, the player, their dialogs), on Meta's own virtual screen for them (the SDK's PanelDisplay, the
 * Horizon task container that also carries their input and keyboard), but that screen draws into a picture this view
 * owns (a TextureView). This view is an ordinary in-app panel, like the tab bar, so it can be see-through: the picture
 * is cut to visionOS's window corners, and every pinch, drag and hover on it is handed on to the screen underneath.
 */
internal class CameoQuestWindowHost(private val activity: AppSystemActivity, private val scene: Scene,
    private val widthPx: Int, private val heightPx: Int, private val dpi: Int, cornerPx: Float) : FrameLayout(activity) {
    private val picture = TextureView(activity)
    private var screen: PanelDisplay? = null
    private var panelSurface: PanelSurface? = null
    private var surface: Surface? = null

    init {
        // visionOS's window corners, cut here, where see-through pixels reach the room.
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) = outline.setRoundRect(0, 0, view.width, view.height, cornerPx)
        }
        clipToOutline = true
        picture.isOpaque = false
        addView(picture, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        picture.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
                texture.setDefaultBufferSize(widthPx, heightPx)
                start(texture)
            }
            override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) {
                texture.setDefaultBufferSize(widthPx, heightPx)
            }
            override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean { stop(); return true }
            override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
        }
    }

    private fun start(texture: SurfaceTexture) {
        if (screen != null) return
        val target = Surface(texture)
        surface = target
        runCatching {
            // The SDK's panel surface, carrying this view's picture instead of a compositor swapchain of its own.
            val holder = PanelSurface(scene, widthPx, heightPx, 1, SamplerConfig(), true, false, "", false)
            holder.surface = target
            panelSurface = holder
            // The SDK unwraps the context it is given once to reach the activity (its own panels pass a themed wrapper).
            screen = PanelDisplay(android.view.ContextThemeWrapper(activity, R.style.CameoQuestPanel), holder, dpi, null,
                Intent(activity, MainActivity::class.java), R.style.CameoQuestPanel, {})
            android.util.Log.i("CameoQuest", "window drawn in Cameo's own panel (${widthPx}x$heightPx)")
        }.onFailure { android.util.Log.e("CameoQuest", "Cameo's window could not start", it) }
    }

    private fun stop() {
        runCatching { screen?.destroy() }
        screen = null
        runCatching { panelSurface?.destroy() }
        panelSurface = null
        surface?.release()
        surface = null
    }

    /** Hands an event on to Cameo's screen, in that screen's own pixels. */
    private fun forward(event: MotionEvent, hover: Boolean): Boolean {
        val target = screen ?: return false
        val copy = MotionEvent.obtain(event)
        if (width > 0 && height > 0) copy.setLocation(event.x * widthPx / width, event.y * heightPx / height)
        runCatching { target.dispatchEvent(copy, hover) }.onFailure { android.util.Log.w("CameoQuest", "input not passed on", it) }
        copy.recycle()
        return true
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean = forward(event, hover = false)

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean = forward(event, hover = true)

    override fun onDetachedFromWindow() {
        stop()
        super.onDetachedFromWindow()
    }
}
