package dev.pov.tv

import android.animation.ValueAnimator
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.PathInterpolator
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView
import androidx.media3.ui.TimeBar

/** All playback chrome lives under Media3's controller, including buffering status and feature actions. */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
internal object PlayerControlVisibility {
    fun bind(playerView: PlayerView, animateDock: Boolean = false, onDismissed: () -> Unit = {}): Binding =
        Binding(playerView, animateDock, onDismissed)

    class Binding internal constructor(private val view: PlayerView, animateDock: Boolean, onDismissed: () -> Unit) {
        private val handler = Handler(Looper.getMainLooper())
        private val controllerStrip = view.findViewById<View>(R.id.pov_bottom_scrim)
        // The television strip carries a tall transparent shade. Captions clear its first row of controls.
        private val captionDock = view.findViewById<View>(R.id.cameo_player_tv_heading) ?: controllerStrip
        private val captionClearance = view.subtitleView?.let { subtitles ->
            PlayerCaptionClearance(subtitles, captionDock) {
                active && view.isControllerFullyVisible && view.player !is LibVlcPlayer
            }
        }
        private val glassView = if (animateDock && controllerStrip != null) view as? CameoFullscreenPlayerView else null
        private val nativeTapToHide = glassView?.controllerHideOnTouch == true
        private val nativeAutoShow = view.controllerAutoShow
        private var controllerUseBeforeSheet = view.useController
        private var optionSheetOpen = false
        private var openingHeld = false
        private var controllerUseBeforeOpening = view.useController
        private var dockKeptForSheet = false
        private var closingDock = false
        private var autoHidingDock = false
        private var touchReopenedDock = false
        private val clearTouchReopen = Runnable { touchReopenedDock = false }
        private val television = CameoDevice.isTelevision(view.context)
        private val dockTravel = (if (television) 16f else 5f) * view.resources.displayMetrics.density
        private val dockScale = 1f
        private val revealEasing = if (television) PathInterpolator(.16f, 1f, .3f, 1f) else DecelerateInterpolator()
        private val hideEasing = if (television) PathInterpolator(.44f, 0f, .85f, .64f) else revealEasing
        private val timeBar = view.findViewById<View>(androidx.media3.ui.R.id.exo_progress) as? TimeBar
        private var active = true
        private var controllerVisible = view.isControllerFullyVisible
        private val captionSurfacePlace = IntArray(2)
        private val captionDockPlace = IntArray(2)
        private var captionLift = 0f
        // The controls are measured only after they first appear, a moment after their visibility is announced, and
        // a tab's panel opens above them later still: the captions take their place again after any layout.
        private val liftAfterLayout = Runnable { liftVlcCaptions(active && controllerVisible) }
        private val chromeLaidOut = android.view.ViewTreeObserver.OnGlobalLayoutListener {
            view.removeCallbacks(liftAfterLayout)
            view.post(liftAfterLayout)
        }
        private var touchHeld = false
        private var scrubbing = false
        private var heldControllerTimeout: Int? = null
        private var lastInteractionAt = SystemClock.elapsedRealtime()
        private val hide = Runnable {
            if (active && !touchHeld && !scrubbing && !optionSheetOpen && shouldAutoHide()) hideDock(automatic = true)
        }
        private val scrubListener = object : TimeBar.OnScrubListener {
            override fun onScrubStart(timeBar: TimeBar, position: Long) {
                if (!active) return
                scrubbing = true
                suspendHideWhileHeld()
            }
            override fun onScrubMove(timeBar: TimeBar, position: Long) = Unit
            override fun onScrubStop(timeBar: TimeBar, position: Long, canceled: Boolean) {
                scrubbing = false
                if (active) renewAfterRelease() else restoreControllerTimeout()
            }
        }

        init {
            if (television) view.viewTreeObserver.addOnGlobalLayoutListener(chromeLaidOut)
            view.isFocusableInTouchMode = television
            view.setControllerAnimationEnabled(false)
            view.setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
            view.setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { visibility ->
                val visible = visibility == View.VISIBLE
                // A native touch reveal is fresh interaction even when our previous
                // idle deadline expired long ago. Repeated visibility/playback refreshes
                // while already visible must not renew that deadline.
                val revealed = visible && !controllerVisible
                if (revealed) lastInteractionAt = SystemClock.elapsedRealtime()
                controllerVisible = visible
                captionClearance?.update(active && visible && view.player !is LibVlcPlayer)
                liftVlcCaptions(active && visible)
                if (visible) {
                    if (revealed) revealDock(fresh = true)
                    updateDockDescription()
                    if (touchHeld || scrubbing) suspendHideWhileHeld()
                    schedule()
                } else {
                    handler.removeCallbacks(hide)
                    resetDockMotion()
                    if (active && !optionSheetOpen) onDismissed()
                }
            })
            if (glassView != null) {
                // The app owns the glass dock deadline; Media3 must not hide it
                // before its shared fade or run its partial timeline animation.
                glassView.manageControllerTimeout {
                    lastInteractionAt = SystemClock.elapsedRealtime()
                    if (autoHidingDock) revealDock(fresh = false)
                    schedule()
                }
                glassView.controllerHideOnTouch = false
                if (nativeTapToHide) glassView.onVisibleControllerTap = {
                    if (closingDock || touchReopenedDock) show() else hideDock(automatic = false)
                }
                updateDockDescription()
            }
            timeBar?.addListener(scrubListener)
            refreshPlaybackState()
        }

        fun start() { active = true; lastInteractionAt = SystemClock.elapsedRealtime(); refreshPlaybackState() }
        fun stop() {
            active = false; touchHeld = false; scrubbing = false
            handler.removeCallbacks(clearTouchReopen); touchReopenedDock = false
            setOptionSheetOpen(false)
            handler.removeCallbacks(hide); resetDockMotion(); restoreControllerTimeout(); captionClearance?.update(visible = false)
            liftVlcCaptions(false)
        }

        /**
         * VLC draws subtitles on a surface of its own, laid over the video, so Media3's caption view cannot
         * move them. While the controls show, that surface slides up by as much of it as the controls cover,
         * and a caption is never drawn across the title, the timeline or the tabs. A tab's panel open above the
         * controls counts as part of them, so a caption does not show through it either.
         */
        private fun liftVlcCaptions(visible: Boolean) {
            val surface = view.findViewById<View>(androidx.media3.ui.R.id.exo_content_frame)
                ?.findViewWithTag<View>("pov_vlc_subtitle_surface") ?: return
            val dock = captionDock
            val lift = if (visible && television && view.player is LibVlcPlayer && dock != null && dock.isShown &&
                dock.height > 0 && surface.height > 0) {
                surface.getLocationInWindow(captionSurfacePlace)
                dock.getLocationInWindow(captionDockPlace)
                val surfaceBottom = captionSurfacePlace[1] - surface.translationY + surface.height
                var top = captionDockPlace[1] - dock.translationY
                view.findViewWithTag<View>("cameo-tv:player-panel")?.takeIf { it.isShown && it.height > 0 }?.let { panel ->
                    panel.getLocationInWindow(captionDockPlace)
                    top = minOf(top, captionDockPlace[1] - panel.translationY)
                }
                (surfaceBottom - top).coerceAtLeast(0f)
            } else 0f
            if (captionLift == lift) return
            captionLift = lift
            surface.animate().cancel()
            if (surface.isLaidOut && ValueAnimator.areAnimatorsEnabled()) surface.animate().translationY(-lift).setDuration(180L).start()
            else surface.translationY = -lift
        }
        fun release() {
            stop()
            view.viewTreeObserver.takeIf { it.isAlive }?.removeOnGlobalLayoutListener(chromeLaidOut)
            view.removeCallbacks(liftAfterLayout)
            captionClearance?.release()
            timeBar?.removeListener(scrubListener)
            view.setControllerVisibilityListener(null as PlayerView.ControllerVisibilityListener?)
            glassView?.let {
                it.onVisibleControllerTap = null
                it.controllerHideOnTouch = nativeTapToHide
                it.manageControllerTimeout(null)
            }
        }
        /**
         * A full sheet replaces the dock while it is open. A floating menu ([keepDock]) leaves the
         * dock on screen beneath it and only suspends the idle timeout.
         */
        fun setOptionSheetOpen(open: Boolean, keepDock: Boolean = false) {
            val themedView = glassView ?: return
            if (optionSheetOpen == open && (!open || dockKeptForSheet == keepDock)) return
            if (open) {
                handler.removeCallbacks(hide)
                if (!optionSheetOpen) controllerUseBeforeSheet = if (openingHeld) controllerUseBeforeOpening else themedView.useController
                optionSheetOpen = true
                dockKeptForSheet = keepDock
                if (keepDock) {
                    themedView.controllerAutoShow = nativeAutoShow
                    themedView.useController = controllerUseBeforeSheet
                    if (controllerUseBeforeSheet && !view.isControllerFullyVisible) view.showController()
                    if (closingDock) revealDock(fresh = false)
                } else {
                    themedView.controllerAutoShow = false
                    // Media3 handles the remote key that opened the sheet after its click callback returns.
                    // Disable controller input as well as automatic show.
                    themedView.useController = false
                }
            } else {
                optionSheetOpen = false
                dockKeptForSheet = false
                themedView.controllerAutoShow = nativeAutoShow
                themedView.useController = controllerUseBeforeSheet
            }
        }

        /**
         * tvOS shows only the title's picture while a video opens: the controls stay hidden (and do not answer the
         * remote) until the first picture replaces the opening.
         */
        fun holdForOpening(hold: Boolean) {
            if (openingHeld == hold) return
            openingHeld = hold
            if (hold) {
                handler.removeCallbacks(hide)
                controllerUseBeforeOpening = view.useController
                view.controllerAutoShow = false
                view.hideController()
                view.useController = false
            } else if (!optionSheetOpen) {
                view.useController = controllerUseBeforeOpening
                view.controllerAutoShow = nativeAutoShow
            }
        }

        fun show() {
            if (optionSheetOpen || openingHeld) return
            lastInteractionAt = SystemClock.elapsedRealtime(); view.showController()
            if (closingDock) revealDock(fresh = false)
            if (touchHeld || scrubbing) suspendHideWhileHeld()
            schedule()
        }
        fun dismissFromRemote(): Boolean {
            if (optionSheetOpen || closingDock || !view.isControllerFullyVisible) return false
            hideDock(automatic = false)
            return true
        }

        fun userInteraction() {
            // Activity handles some directional moves itself, before PlayerView can
            // reset Media3's own hide deadline. Refresh both timers for those moves.
            if (view.isControllerFullyVisible) show()
        }

        /** Observe Activity touch dispatch without consuming it or revealing hidden chrome. */
        fun touchInteraction(action: Int) {
            if (!active) return
            when (action and MotionEvent.ACTION_MASK) {
                MotionEvent.ACTION_DOWN -> {
                    handler.removeCallbacks(clearTouchReopen)
                    touchReopenedDock = autoHidingDock
                    touchHeld = true
                    suspendHideWhileHeld()
                }
                MotionEvent.ACTION_MOVE -> if (touchHeld) suspendHideWhileHeld()
                MotionEvent.ACTION_CANCEL -> {
                    touchReopenedDock = false
                    if (touchHeld) {
                        touchHeld = false
                        renewAfterRelease()
                    }
                }
                MotionEvent.ACTION_UP -> if (touchHeld) {
                    touchHeld = false
                    renewAfterRelease()
                }
            }
        }

        fun finishTouchDispatch(action: Int) {
            if (action == MotionEvent.ACTION_UP && touchReopenedDock) {
                // View can post performClick from ACTION_UP. Clear after that callback,
                // including when a child consumes the tap and the backdrop never gets a click.
                handler.post(clearTouchReopen)
            }
        }

        private fun suspendHideWhileHeld() {
            handler.removeCallbacks(hide)
            if (glassView != null) {
                if (autoHidingDock) revealDock(fresh = false)
                return
            }
            if (view.isControllerFullyVisible && heldControllerTimeout == null) {
                heldControllerTimeout = view.controllerShowTimeoutMs
                // Media3 has its own deadline too. Keep both timers suspended for
                // a held touch; changing this setting never reveals a hidden view.
                view.controllerShowTimeoutMs = 0
            }
        }

        private fun restoreControllerTimeout() {
            val previous = heldControllerTimeout ?: return
            heldControllerTimeout = null
            view.controllerShowTimeoutMs = previous
        }

        private fun renewAfterRelease() {
            lastInteractionAt = SystemClock.elapsedRealtime()
            if (!touchHeld && !scrubbing) restoreControllerTimeout()
            schedule()
        }

        fun refreshPlaybackState() {
            captionClearance?.update()
            liftVlcCaptions(active && controllerVisible)
            view.findViewById<View>(R.id.pov_buffering_status)?.visibility =
                if (view.player?.playbackState == Player.STATE_BUFFERING) View.VISIBLE else View.GONE
            if (autoHidingDock && !shouldAutoHide()) revealDock(fresh = false)
            // This timeout is independent of focused descendants. Merely focusing Audio/Boost must not pin chrome.
            schedule()
        }

        private fun updateDockDescription() {
            if (glassView != null && nativeTapToHide && controllerVisible) {
                glassView.contentDescription = glassView.context.getString(androidx.media3.ui.R.string.exo_controls_hide)
            }
        }

        private fun revealDock(fresh: Boolean) {
            val dock = controllerStrip ?: return
            if (glassView == null) return
            closingDock = false
            autoHidingDock = false
            dock.animate().cancel()
            if (!active || !dock.isAttachedToWindow || !ValueAnimator.areAnimatorsEnabled()) {
                resetDockMotion()
                return
            }
            if (fresh) {
                dock.alpha = 0f
                dock.translationY = dockTravel
                dock.scaleX = dockScale
                dock.scaleY = dockScale
            }
            dock.animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f)
                .setDuration(if (television) 235L else 175L).setInterpolator(revealEasing).start()
        }

        private fun hideDock(automatic: Boolean) {
            handler.removeCallbacks(hide)
            val dock = controllerStrip
            if (glassView == null || dock == null || !active || !dock.isAttachedToWindow || !ValueAnimator.areAnimatorsEnabled()) {
                view.hideController()
                return
            }
            if (closingDock || !view.isControllerFullyVisible) return
            closingDock = true
            autoHidingDock = automatic
            dock.animate().cancel()
            dock.animate().alpha(0f).translationY(dockTravel).scaleX(dockScale).scaleY(dockScale)
                .setDuration(if (television) 180L else 145L).setInterpolator(hideEasing).withEndAction {
                if (closingDock) {
                    closingDock = false
                    autoHidingDock = false
                    view.hideController()
                }
            }.start()
        }

        private fun resetDockMotion() {
            if (glassView == null) return
            closingDock = false
            autoHidingDock = false
            controllerStrip?.let { dock ->
                dock.animate().cancel()
                dock.alpha = 1f
                dock.translationY = 0f
                dock.scaleX = 1f
                dock.scaleY = 1f
            }
        }

        fun setCaptionMetrics(textSizeFraction: Float, bottomFraction: Float) {
            captionClearance?.setMetrics(textSizeFraction, bottomFraction)
        }

        private fun shouldAutoHide(): Boolean {
            val player = view.player ?: return false
            return player.playWhenReady && player.playbackState != Player.STATE_ENDED && player.playbackState != Player.STATE_IDLE
        }

        private fun schedule() {
            handler.removeCallbacks(hide)
            if (active && !touchHeld && !scrubbing && !closingDock && !optionSheetOpen &&
                view.isControllerFullyVisible && shouldAutoHide()) {
                val configuredTimeout = view.controllerShowTimeoutMs
                val timeout = if (glassView != null) configuredTimeout else configuredTimeout.takeIf { it > 0 } ?: 4_000
                if (timeout <= 0) return
                val remaining = (timeout - (SystemClock.elapsedRealtime() - lastInteractionAt)).coerceAtLeast(1)
                handler.postDelayed(hide, remaining)
            }
        }
    }
}

