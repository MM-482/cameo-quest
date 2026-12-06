package dev.pov.tv

import android.app.Activity
import android.app.Dialog
import android.app.PictureInPictureParams
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.net.Uri
import android.graphics.Color
import android.widget.LinearLayout
import android.view.ViewGroup
import android.view.Gravity
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.AttributeSet
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.util.Rational
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.Util
import androidx.media3.ui.DefaultTimeBar
import androidx.media3.ui.PlayerView
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.exoplayer.ExoPlayer
import dev.pov.tv.subtitles.SubtitleSearchDialog
import dev.pov.tv.data.CatalogApi
import dev.pov.tv.data.MediaItemData
import dev.pov.tv.data.PlaybackIdentity
import java.util.Locale
import java.util.concurrent.Executors

/** Keeps native click handling and lets the glass dock supply its own hide animation. */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
class CameoFullscreenPlayerView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0,
) : PlayerView(context, attrs, defStyleAttr) {
    internal var onVisibleControllerTap: (() -> Unit)? = null
    private var managedTimeout: Int? = null
    private var onTimeoutChanged: (() -> Unit)? = null

    internal fun manageControllerTimeout(listener: (() -> Unit)?) {
        if (listener == null) {
            val previous = managedTimeout
            managedTimeout = null
            onTimeoutChanged = null
            if (previous != null) super.setControllerShowTimeoutMs(previous)
        } else {
            managedTimeout = getControllerShowTimeoutMs()
            onTimeoutChanged = listener
            super.setControllerShowTimeoutMs(0)
        }
    }

    override fun getControllerShowTimeoutMs(): Int = managedTimeout ?: super.getControllerShowTimeoutMs()

    override fun setControllerShowTimeoutMs(timeoutMs: Int) {
        if (managedTimeout == null) super.setControllerShowTimeoutMs(timeoutMs) else {
            managedTimeout = timeoutMs
            onTimeoutChanged?.invoke()
        }
    }

    override fun performClick(): Boolean {
        val toggle = onVisibleControllerTap.takeIf { player != null && isControllerFullyVisible }
        val handled = super.performClick()
        toggle?.invoke()
        return handled || toggle != null
    }
}

@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
class PlayerActivity : Activity() {
    private lateinit var view: PlayerView
    private lateinit var controls: PlayerControlVisibility.Binding
    private var boostButton: View? = null
    private var tvChrome: CameoTvPlayerChrome? = null
    private var insight: CameoTvInsight? = null
    private lateinit var timeline: CameoPlayerTimeline
    private lateinit var upNext: CameoPlayerUpNext
    private lateinit var opening: CameoPlaybackOpening
    private val playbackSettings by lazy { PlaybackPreferences(this) }
    private val frameRate by lazy { CameoTvFrameRate(this) { playbackSettings.matchContentFrameRate } }
    private val captionReplay = CameoCaptionReplay { player }
    private var frameRateActive = false
    private var sceneDialog: FullscreenPlayerOptionDialog? = null
    private val sectionIds = listOf(R.id.pov_player_info, R.id.pov_player_episodes, R.id.pov_player_chapters,
        R.id.pov_player_scenes, R.id.pov_player_options, R.id.pov_skip_chapter)
    private var optionAnchor: Rect? = null
    private var activeDialog: FullscreenPlayerOptionDialog? = null
    private var activeOptionDismiss: ((Dialog) -> Unit)? = null
    private var activeOptionKeys = emptyList<Any>()
    private var optionOpenerId: Int? = null
    private var activeTrackType: Int? = null
    private var activeTrackChoices: List<PlayerTrackChoice> = emptyList()
    private var activeTracksLoading = false
    internal val currentOptionSheet: Dialog? get() = activeDialog ?: sceneDialog
    private var openingProfileId = CameoProfiles.DEFAULT_ID
    private val family by lazy { CameoKidsMode(this) }
    private val player get() = InAppPlaybackSession.currentPlayer.takeIf { InAppPlaybackSession.profileId == openingProfileId }
    private val subtitleWorker = Executors.newSingleThreadExecutor()
    private val recommendationWorker = Executors.newSingleThreadExecutor()
    private var recommendationPlayer: Player? = null
    private var recommendation: PlaybackIdentity? = null
    private var recommendationRequested = false
    private val boost get() = InAppPlaybackSession.volumeBoost
    private val mobileTheme by lazy {
        // A phone has one look.
        if (CameoDevice.isTelevision(this)) null else MobileCameoTheme.only
    }
    private val glassDesign get() = mobileTheme?.design?.takeIf { it.isGlass }
    private val televisionTheme by lazy {
        if (CameoDevice.isTelevision(this)) ThemePreferences(this).selected() else null
    }
    private val playbackDockDesign get() = mobileTheme?.design ?: televisionTheme?.cameoDesign
    private val playerChrome by lazy { mobileTheme?.design?.let { CameoGlassPlayerChrome(this, it) } }
    private val accent by lazy {
        mobileTheme?.let { if (it == MobileCameoTheme.PEARL) it.foundation.playbackAccent else it.palette.accent }
            ?: televisionTheme?.playbackAccent ?: ThemePreferences(this).selected().playbackAccent
    }
    private val health = PlaybackHealthMonitor()
    private val healthHandler = Handler(Looper.getMainLooper())
    private var healthIssueShown = false
    private var healthRenderer: String? = null
    private var delivery = PlaybackDeliveryMonitor()
    private val vlcDelivered = WrappingByteCounter()
    private var deliveryPlayer: Player? = null
    private var deliveryStarved: PlaybackDeliveryMonitor.Starved? = null
    private var deliveryTold = false
    /** Debug builds only: the playback check's clip is in no catalogue, so it asks for its delivery to be watched. */
    private val deliveryAudit by lazy {
        applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0 && intent.getBooleanExtra("delivery_audit", false)
    }
    /**
     * Debug builds only: the playback check's clip is in no catalogue, so it names a public title whose cast
     * InSight may show. It is used for nothing else: no history, no progress, no account sees it.
     */
    private val auditInsightIdentity by lazy {
        intent.getStringExtra("insight_audit")?.takeIf {
            applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0 && it.matches(Regex("tt[0-9]{5,12}"))
        }?.let { PlaybackIdentity(it, "movie", intent.getStringExtra("insight_audit_title").orEmpty()) }
    }
    private var upNextAuditHeld = false

    /** Debug builds only: shows the card that follows a film, and with it the credits corner, over the check's clip. */
    internal fun auditShowUpNext(show: Boolean) {
        check(applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0)
        upNextAuditHeld = show
        if (show) upNext.show(PlaybackIdentity("tt0111161", "movie", "The Shawshank Redemption"), onContinue = { }, onStop = { })
        else upNext.hide()
    }
    private var castScan: VlcRendererScan? = null
    private var castOwner: LibVlcPlayer? = null
    private var castSheet: Dialog? = null
    private val healthCheck = object : Runnable {
        override fun run() {
            if (stopped || isFinishing || isDestroyed) return
            val current = player
            val remoteOutput = (current as? LibVlcPlayer)?.remoteOutputName
            if (healthRenderer != remoteOutput) { health.reset(); healthRenderer = remoteOutput }
            if (isInPictureInPictureMode) {
                health.reset()
                healthHandler.postDelayed(this, 1_000L)
                return
            }
            if (current != null && healthIssueShown && current.playWhenReady && activeDialog?.isShowing != true) {
                health.reset(); healthIssueShown = false
            }
            if (current != null && !healthIssueShown && InAppPlaybackSession.error == null) {
                val frames = if (remoteOutput != null) null else when (current) {
                    is LibVlcPlayer -> current.renderedOutputFrames
                    is ExoPlayer -> current.videoDecoderCounters?.renderedOutputBufferCount?.toLong()
                    else -> null
                }
                val issue = health.sample(PlaybackHealthSample(SystemClock.elapsedRealtime(),
                    current.playWhenReady && current.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE,
                    current.playbackState == Player.STATE_BUFFERING, current.playbackState == Player.STATE_ENDED,
                    current.currentPosition.coerceAtLeast(0L), remoteOutput == null && current.videoSize.width > 0 && current.videoSize.height > 0, frames))
                if (issue != null) showHealthFailure(current, issue)
            }
            watchDelivery(current, remoteOutput)
            updateTimeline(current)
            (current as? LibVlcPlayer)?.takeSpeedSubtitleNotice()?.let { paused ->
                val rate = String.format(Locale.ROOT, "%.2f", current.playbackParameters.speed).trimEnd('0').trimEnd('.')
                notifyPlayer(if (paused) "Subtitles paused at $rate×. They come back at normal speed." else "Subtitles are back",
                    long = paused)
            }
            opening.update(current)
            if (current != null && !healthIssueShown) maybeShowUpNext(current) else upNext.hide()
            healthHandler.postDelayed(this, 1_000L)
        }
    }
    private var stopped = false
    private var leavingForBrowsing = false
    private var phoneRevealKey = KeyEvent.KEYCODE_UNKNOWN
    private val tvRevealKeys = mutableSetOf<Int>()
    private var observedError: PlaybackException? = null
    private var noticeShown = false
    private val rowIds = listOf(androidx.media3.ui.R.id.exo_rew, androidx.media3.ui.R.id.exo_play_pause,
        R.id.pov_stop, androidx.media3.ui.R.id.exo_ffwd, R.id.pov_audio, R.id.pov_subtitles, R.id.pov_boost, R.id.pov_browse,
        R.id.pov_more)
    private val sessionListener: () -> Unit = {
        if (!stopped) {
            updateControls()
            insight?.update(player?.let { !it.playWhenReady && it.playbackState == Player.STATE_READY } == true,
                auditInsightIdentity ?: InAppPlaybackSession.currentIdentity)
            activeTrackType?.let { type ->
                player?.let { current ->
                    val loading = current.playbackState == Player.STATE_IDLE || current.playbackState == Player.STATE_BUFFERING
                    if (activeDialog?.isShowing == true && (loading != activeTracksLoading ||
                        PlayerTrackOptions.choices(current.currentTracks, current.trackSelectionParameters, type) != activeTrackChoices)) {
                        showTracks(type)
                    }
                }
            }
            val failure = InAppPlaybackSession.error
            if (failure != null && observedError !== failure) showPlaybackFailure(failure)
            if (!InAppPlaybackSession.hasActive()) finish()
        }
    }

    /** On the Quest, a tap outside an open Info, Episodes or Chapters panel closes it (there is no Back button). */
    private var closingTap = false
    private var pictureTap = false
    private var tapAt = 0L
    private var tapX = 0f
    private var tapY = 0f

    private fun touches(target: View?, event: android.view.MotionEvent): Boolean {
        if (target == null || !target.isShown) return false
        val place = IntArray(2)
        target.getLocationOnScreen(place)
        return event.rawX >= place[0] && event.rawX < place[0] + target.width && event.rawY >= place[1] && event.rawY < place[1] + target.height
    }

    override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean {
        if (!::controls.isInitialized) return super.dispatchTouchEvent(event)
        if (CameoSpatial.active) {
            if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN) closingTap = playerPanel?.showing == true &&
                !touches(view.findViewWithTag("cameo-tv:player-panel"), event) && !touches(view.findViewById(R.id.pov_bottom_scrim), event)
            if (closingTap) {
                when (event.actionMasked) {
                    android.view.MotionEvent.ACTION_UP -> { closingTap = false; closePanel(focusTab = false) }
                    android.view.MotionEvent.ACTION_CANCEL -> closingTap = false
                }
                return true
            }
            // A tap on the picture itself (not on the bar, a panel or a button over the film) shows the controls, or
            // hides them when they show, as visionOS does. The whole tap is the picture's.
            if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN) {
                pictureTap = !touches(view.findViewById(R.id.pov_bottom_scrim), event) &&
                    !touches(view.findViewWithTag("cameo-tv:player-panel"), event) &&
                    !touches(view.findViewById(R.id.pov_skip_chapter), event) &&
                    !touches(view.findViewWithTag("cameo_player_up_next"), event)
                tapAt = android.os.SystemClock.uptimeMillis(); tapX = event.rawX; tapY = event.rawY
            }
            if (pictureTap) {
                when (event.actionMasked) {
                    android.view.MotionEvent.ACTION_UP -> {
                        pictureTap = false
                        val slop = android.view.ViewConfiguration.get(this).scaledTouchSlop * 3
                        if (android.os.SystemClock.uptimeMillis() - tapAt < 700 && kotlin.math.hypot(event.rawX - tapX, event.rawY - tapY) < slop) {
                            if (view.isControllerFullyVisible) { if (!controls.dismissFromRemote()) view.hideController() }
                            else controls.show()
                        }
                    }
                    android.view.MotionEvent.ACTION_CANCEL -> pictureTap = false
                }
                return true
            }
        }
        val action = event.actionMasked
        controls.touchInteraction(action)
        return try {
            super.dispatchTouchEvent(event)
        } finally {
            controls.finishTouchDispatch(action)
        }
    }

    /**
     * A phone holds the player sideways, as the manifest asks. An unfolded foldable or a tablet is wide whichever way
     * it is held, so there the player follows the device (and its rotation lock) instead of turning the picture on its
     * side. Folding back to the cover screen returns to sideways.
     */
    private fun followLargeScreen(configuration: Configuration) {
        if (CameoDevice.isTelevision(this)) return
        val wanted = if (configuration.smallestScreenWidthDp >= 600) android.content.pm.ActivityInfo.SCREEN_ORIENTATION_FULL_USER
            else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        if (requestedOrientation != wanted) requestedOrientation = wanted
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        followLargeScreen(resources.configuration)
        CameoTvTextStyle.load(this)
        volumeControlStream = AudioManager.STREAM_MUSIC
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        InAppPlaybackSession.initialize(this)
        val activeProfileId = CameoProfiles.activeId(this)
        openingProfileId = savedInstanceState?.getString(CameoProfiles.PLAYBACK_EXTRA)
            ?: intent.getStringExtra(CameoProfiles.PLAYBACK_EXTRA) ?: activeProfileId
        val layout = if (televisionTheme != null) R.layout.pov_player_tv else R.layout.pov_player
        view = LayoutInflater.from(this).inflate(layout, null, false) as PlayerView
        val approved = openingProfileId == activeProfileId && family.permits(openingProfileId, launchIdentity())
        if (approved && player != null && intent.getBooleanExtra("reuse_session", false)) {
            InAppPlaybackSession.presentVideoHandoff(view, fullscreen = true)
        }
        setContentView(view)
        // On the Quest the player is Cameo's window: visionOS's window corners, the room showing past them.
        if (CameoSpatial.active) CameoSpatial.roundWindow(view, CameoSpatial.WINDOW_CORNER_POINTS * resources.displayMetrics.widthPixels / 1280f)
        configureButtons()
        controls = PlayerControlVisibility.bind(view, animateDock = playerChrome != null || tvChrome != null)
        timeline = CameoPlayerTimeline(view.findViewById<FrameLayout>(R.id.pov_controller_root),
            view.findViewById<DefaultTimeBar>(androidx.media3.ui.R.id.exo_progress), fullWidthRail = tvChrome != null, formatTime = ::clock)
        upNext = CameoPlayerUpNext(view, televisionTheme != null)
        upNext.onShowingChanged = { showing -> creditsCorner(showing && player?.isPlaying == true) }
        opening = CameoPlaybackOpening(view, televisionTheme != null, onOpened = {
            if (hasWindowFocus() && !isFinishing) controls.show()
        }, onCovering = { covering -> controls.holdForOpening(covering) }) { InAppPlaybackSession.ownsVideoTarget(view) }
        if (!approved) return
        val reuse = player != null &&
            (intent.getBooleanExtra("reuse_session", false) || (savedInstanceState != null && InAppPlaybackSession.matches(intent)))
        if (!reuse) {
            val artwork = CameoPlaybackArtwork.take(intent.getStringExtra(CameoPlaybackArtwork.EXTRA))
            opening.begin(intent.getStringExtra("title").orEmpty(), openingArtwork(), seed = artwork)
            if (!InAppPlaybackSession.start(this, intent, savedInstanceState)) {
                opening.hide()
                showSheet("Cannot open video", InAppPlaybackSession.startFailure ?: "This playback link is invalid. Choose the source again.",
                    listOf(PlayerSheetChoice("Choose another source") { pickAnotherSource() }))
            }
        }
    }

    private fun configureButtons() {
        val television = televisionTheme != null
        if (television) {
            tvChrome = CameoTvPlayerChrome(view)
            insight = view.findViewById<FrameLayout>(R.id.pov_controller_root)?.let(::CameoTvInsight)
        }
        val glass = playerChrome
        glass?.dock(view)
        val tint = ColorStateList(
            arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf(android.R.attr.state_focused),
                intArrayOf(android.R.attr.state_activated), intArrayOf()),
            intArrayOf(0xFF697D91.toInt(), if (glass == null) accent else Color.WHITE, accent, 0xFFE3E8EF.toInt())
        )
        // The television chrome draws and focuses its own controls.
        if (!television) rowIds.forEach { id ->
            val button = view.findViewById<View>(id)
            val primary = id == androidx.media3.ui.R.id.exo_play_pause
            button.isFocusable = true
            button.isFocusableInTouchMode = false
            val padding = intArrayOf(button.paddingStart, button.paddingTop, button.paddingEnd, button.paddingBottom)
            fun style(focused: Boolean) {
                button.background = glass?.button(primary, focused) ?: GradientDrawable().apply {
                    setColor(if (focused) 0x22FFFFFF else Color.TRANSPARENT)
                    cornerRadius = dp(6).toFloat()
                    if (focused) setStroke(dp(1), accent)
                }
                if (glass != null) button.setPaddingRelative(padding[0], padding[1], padding[2], padding[3])
                if (button is TextView) {
                    button.setTextColor(if (focused) Color.WHITE else 0xFFE3E8EF.toInt())
                    button.compoundDrawableTintList = tint
                }
                if (button is ImageView) {
                    val primaryInk = if (primary) playbackDockDesign?.palette?.buttonText else null
                    button.imageTintList = primaryInk?.let(ColorStateList::valueOf) ?: tint
                }
            }
            style(false)
            button.setOnFocusChangeListener { _, focused -> style(focused) }
        }
        if (!television) layoutActionRows(resources.configuration.screenWidthDp)
        boostButton = view.findViewById(R.id.pov_boost)
        fun openFrom(id: Int, anchor: Boolean = false, action: () -> Unit) {
            view.findViewById<View>(id)?.setOnClickListener { control ->
                optionOpenerId = id
                optionAnchor = if (anchor) anchorFor(control) else null
                action()
            }
        }
        openFrom(R.id.pov_audio, anchor = true) { showTracks(C.TRACK_TYPE_AUDIO) }
        openFrom(R.id.pov_subtitles, anchor = true) { showTracks(C.TRACK_TYPE_TEXT) }
        openFrom(R.id.cameo_player_speed, anchor = true) { showSpeed() }
        // tvOS's "What did they say?": back 15 seconds with captions on just for that stretch.
        view.findViewById<View>(R.id.cameo_player_replay)?.setOnClickListener { replayWithCaptions() }
        openFrom(R.id.pov_boost) { showBoost() }
        view.findViewById<View>(R.id.pov_browse).setOnClickListener { browseWhilePlaying() }
        openFrom(R.id.pov_more) { showOptionsMenu() }
        openFrom(R.id.pov_player_options) { showOptionsMenu() }
        openFrom(R.id.pov_player_info) { if (televisionTheme != null) openPanel(R.id.pov_player_info, moveIn = true) else showPlayerInfo() }
        openFrom(R.id.cameo_player_insight) { if (televisionTheme != null) openPanel(R.id.cameo_player_insight, moveIn = true) else showInsightPanel() }
        openFrom(R.id.pov_player_episodes) { if (televisionTheme != null) openPanel(R.id.pov_player_episodes, moveIn = true) else showPlayerEpisodes() }
        openFrom(R.id.pov_player_chapters) { if (televisionTheme != null) openPanel(R.id.pov_player_chapters, moveIn = true) else showChapters() }
        openFrom(R.id.pov_player_scenes) { showSceneBrowser() }
        view.findViewById<View>(R.id.pov_skip_chapter).setOnClickListener {
            val current = player ?: return@setOnClickListener
            val segment = timeline.skipAt(current) ?: return@setOnClickListener
            captionReplay.cancel()
            current.seekTo(segment.endMillis)
        }
        if (!television) configureSectionButtons(false)
        view.findViewById<View>(R.id.pov_stop)?.setOnClickListener { InAppPlaybackSession.stop(); finish() }
        if (!television) view.findViewById<DefaultTimeBar>(androidx.media3.ui.R.id.exo_progress).apply {
            setPlayedColor(accent)
            nextFocusDownId = androidx.media3.ui.R.id.exo_play_pause
            nextFocusUpId = id
        }
        view.findViewById<ProgressBar>(R.id.pov_loading_spinner).apply {
            if (television) useCameoTvProgress(Color.WHITE)
            else indeterminateTintList = ColorStateList.valueOf(accent)
        }
    }

    private fun configureSectionButtons(television: Boolean) {
        val contrast = television && CameoTvGlassPreferences.highContrast(this)
        for (id in sectionIds) {
            view.findViewById<Button>(id).apply {
                isFocusable = true
                isFocusableInTouchMode = television
                defaultFocusHighlightEnabled = false
                isAllCaps = false
                textSize = 13f
                minimumHeight = 0
                minHeight = 0
                minimumWidth = 0
                minWidth = 0
                setSingleLine(true)
                setPaddingRelative(dp(10), 0, dp(10), 0)
                if (!television) layoutParams = layoutParams.apply { height = dp(37) }
                setTextColor(ColorStateList(
                    arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()),
                    intArrayOf(0xFF231D15.toInt(), 0xFFF7EEE3.toInt()),
                ))
                backgroundTintList = null
                background = android.graphics.drawable.StateListDrawable().apply {
                    fun fill(color: Int) = GradientDrawable().apply {
                        cornerRadius = dp(12).toFloat()
                        setColor(color)
                    }
                    addState(intArrayOf(android.R.attr.state_focused), fill(0xFFFFF3E4.toInt()))
                    addState(intArrayOf(android.R.attr.state_pressed), fill(0x60D0B8A0))
                    addState(intArrayOf(), fill(when {
                        id == R.id.pov_skip_chapter -> 0x5C6D5141
                        television -> if (contrast) 0xEF171922.toInt() else 0x70171922
                        else -> 0x263F3D3E
                    }).let { if (television) android.graphics.drawable.InsetDrawable(it, dp(3), dp(2), dp(3), dp(2)) else it })
                }
                nextFocusUpId = androidx.media3.ui.R.id.exo_progress
                nextFocusDownId = androidx.media3.ui.R.id.exo_play_pause
            }
        }
        linkSectionButtons()
    }

    private fun linkSectionButtons() {
        tvChrome?.let { it.linkFocus(); return }
        val rows = sectionIds.map { view.findViewById<View>(it) }.filter { it.visibility == View.VISIBLE }
        rows.forEachIndexed { index, button ->
            button.nextFocusLeftId = rows[(index - 1).coerceAtLeast(0)].id
            button.nextFocusRightId = rows[(index + 1).coerceAtMost(rows.lastIndex)].id
        }
    }

    /** Puts the remote on the control that plays and pauses: the rail on television, the centre button elsewhere. */
    private fun focusPrimary() {
        val chrome = tvChrome
        if (chrome != null) chrome.focusTransport()
        else view.findViewById<View>(androidx.media3.ui.R.id.exo_play_pause)?.requestFocus()
    }

    private var insightPanel: CameoTvInsightPanel? = null
    private var playerPanel: CameoTvPlayerPanel? = null
    private val panelTabs = setOf(R.id.pov_player_info, R.id.cameo_player_insight, R.id.pov_player_episodes, R.id.pov_player_chapters)

    /** On television the tabs open tvOS's one panel above the controls; elsewhere they keep their sheets. */
    private fun panel(): CameoTvPlayerPanel? {
        if (televisionTheme == null) return null
        playerPanel?.let { return it }
        val host = view.findViewById<FrameLayout>(R.id.pov_controller_root) ?: return null
        val dock = view.findViewById<View>(R.id.pov_bottom_scrim) ?: return null
        return CameoTvPlayerPanel(host, dock).also { created ->
            playerPanel = created
            // Moving across the tabs while the panel is open shows each tab's content, as tvOS does.
            view.viewTreeObserver.addOnGlobalFocusChangeListener { _, focused ->
                val id = focused?.id ?: return@addOnGlobalFocusChangeListener
                if (created.showing && id in panelTabs && id != created.tab) openPanel(id, moveIn = false)
            }
        }
    }

    private fun openPanel(tabId: Int, moveIn: Boolean) {
        val panel = panel() ?: return
        val current = player ?: return
        controls.show()
        // Like a floating menu, the open panel keeps the controls on screen until it closes.
        controls.setOptionSheetOpen(true, keepDock = true)
        when (tabId) {
            R.id.pov_player_info -> panelInfo(panel, current)
            R.id.cameo_player_insight -> panelInsight(panel)
            R.id.pov_player_episodes -> panelEpisodes(panel, current)
            R.id.pov_player_chapters -> panelChapters(panel, current)
            else -> return
        }
        // While the panel is open, Up from the tabs goes into it and Down from it comes back to the tab.
        tvChrome?.linkFocus()
        view.findViewById<View>(tabId)?.let { tab -> tab.nextFocusUpId = View.NO_ID }
        if (moveIn) view.post { panel.firstFocusable()?.requestFocus() }
        else view.post { panel.place() }
    }

    private fun closePanel(focusTab: Boolean) {
        val panel = playerPanel ?: return
        val tab = panel.tab
        panel.close()
        controls.setOptionSheetOpen(false)
        tvChrome?.linkFocus()
        if (focusTab) view.findViewById<View>(tab)?.takeIf { it.isShown }?.requestFocus()
    }

    /** tvOS's Info tab: what is playing, filled in from the catalog when the title is known. */
    private fun panelInfo(panel: CameoTvPlayerPanel, current: Player) {
        val ticket = panel.open(R.id.pov_player_info, "")
        val identity = publicPlaybackIdentity()
        val title = InAppPlaybackSession.title.ifBlank { "Now playing" }
        val context = if (identity?.type == "series") "S${identity.season}, E${identity.episode}" else if (identity?.type == "movie") "Movie" else "Video"
        val info = panel.info(title, listOfNotNull(context, current.duration.takeIf { it > 0 }?.let(::clock)).joinToString("  \u00b7  "),
            // tvOS's badges, read from the picture and sound actually playing.
            CameoPlayerBadges.of(current),
            "From Beginning", { if (player === current) { current.seekTo(0L); closePanel(focusTab = false); focusPrimary() } },
            "Playback Details", { closePanel(focusTab = false); showPlaybackDetails() })
        CameoTvTextStyle.enlarge(panel.content)
        val known = identity ?: return
        known.imdbId.takeIf { it.matches(Regex("tt[0-9]+")) }?.let { panel.load(info.still, "https://images.metahub.space/background/medium/$it/img") }
        recommendationWorker.execute {
            val item = runCatching { CatalogApi().details(MediaItemData(known.imdbId, known.type, known.title)) }.getOrNull() ?: return@execute
            runOnUiThread {
                if (!panel.live(ticket)) return@runOnUiThread
                if (item.title.isNotBlank()) info.name.text = item.title
                info.facts.text = listOfNotNull(context, item.year.takeIf(String::isNotBlank), item.genres.firstOrNull(),
                    item.rating.takeIf(String::isNotBlank)?.let { "IMDb $it" },
                    current.duration.takeIf { it > 0 }?.let(::clock)).joinToString("  \u00b7  ")
                if (item.description.isNotBlank()) { info.about.text = item.description; info.about.visibility = View.VISIBLE }
                val picture = item.background.ifBlank { item.poster }
                if (picture.startsWith("https://")) panel.load(info.still, picture)
            }
        }
    }

    private fun panelInsight(panel: CameoTvPlayerPanel) {
        val identity = insightIdentity() ?: run { panel.open(R.id.cameo_player_insight, "InSight"); panel.note("No cast is listed for this video."); return }
        val insight = insightPanel ?: CameoTvInsightPanel(this).also { insightPanel = it }
        val ticket = panel.open(R.id.cameo_player_insight, "InSight") { insight.cancel() }
        panel.back = insight.fill(panel.content, identity, { panel.live(ticket) },
            pausedCast = this.insight?.displayedCast(identity).orEmpty(), open = ::openTitleWhilePlaying)
    }

    private fun panelEpisodes(panel: CameoTvPlayerPanel, current: Player) {
        val identity = publicPlaybackIdentity()?.takeIf { it.type == "series" } ?: return
        val ticket = panel.open(R.id.pov_player_episodes, "Episodes")
        val status = panel.note("Loading episodes\u2026")
        recommendationWorker.execute {
            val item = runCatching { CatalogApi().details(MediaItemData(identity.imdbId, identity.type, identity.title)) }.getOrNull()
            runOnUiThread {
                if (!panel.live(ticket)) return@runOnUiThread
                val groups = item?.episodes.orEmpty().filter { it.season >= 0 && it.episode > 0 }
                    .distinctBy { it.season to it.episode }.groupBy { it.season }.toSortedMap()
                if (groups.isEmpty()) { status.text = "Episodes could not be loaded right now."; return@runOnUiThread }
                panel.content.removeView(status)
                val tabs = LinearLayout(this)
                val shelfHost = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false }
                fun show(season: Int) {
                    shelfHost.removeAllViews()
                    val row = LinearLayout(this).apply { clipChildren = false; clipToPadding = false }
                    shelfHost.addView(CameoTvRowScroll(this).apply {
                        clipChildren = false; clipToPadding = false; isFocusable = false
                        descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
                        addView(row)
                    }, LinearLayout.LayoutParams(-1, -2))
                    val cells = groups.getValue(season).sortedBy { it.episode }.map { episode ->
                        val active = identity.season == season && identity.episode == episode.episode
                        val future = EpisodePresentation.future(episode.released)
                        val (cell, _) = panel.card("cameo-tv:panel-episode:$season:${episode.episode}", episode.thumbnail,
                            "E${episode.episode} \u00b7 ${episode.title}", if (future) "Upcoming" else episode.released.take(10), active, 196f) {
                            if (!active && !future && player === current)
                                openPlaybackSources(identity.copy(season = season, episode = episode.episode), stopCurrent = ownsSession())
                        }
                        cell
                    }
                    cells.forEach { row.addView(it, LinearLayout.LayoutParams(panel.px(196f), -2).apply { marginEnd = panel.px(8f) }) }
                    panel.link(cells)
                    CameoTvTextStyle.enlarge(row)
                    cells.firstOrNull { it.contentDescription?.endsWith("now playing") == true }?.let { playing ->
                        view.post { if (panel.live(ticket) && panel.hasFocus) playing.requestFocus() }
                    }
                }
                if (groups.size > 1) {
                    val pills = groups.keys.map { season ->
                        panel.button(if (season == 0) "Specials" else "Season $season") {}.also { pill ->
                            pill.setOnFocusChangeListener(null)
                            val focusStyle = { focused: Boolean ->
                                pill.setTextColor(if (focused) 0xFF1C1C1E.toInt() else Color.WHITE)
                                pill.background = GradientDrawable().apply {
                                    setColor(if (focused) 0xFFF5F5F7.toInt() else 0x33FFFFFF); cornerRadius = panel.px(15f).toFloat()
                                }
                            }
                            pill.setOnFocusChangeListener { _, focused -> focusStyle(focused); if (focused) show(season) }
                            tabs.addView(pill, LinearLayout.LayoutParams(-2, panel.px(30f)).apply { marginEnd = panel.px(8f) })
                        }
                    }
                    panel.link(pills)
                    panel.content.addView(tabs, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = panel.px(10f) })
                }
                panel.content.addView(shelfHost, LinearLayout.LayoutParams(-1, -2))
                show(if (identity.season in groups) identity.season else groups.firstKey())
                panel.place()
            }
        }
    }

    private fun panelChapters(panel: CameoTvPlayerPanel, current: Player) {
        panel.open(R.id.pov_player_chapters, "Chapters")
        val vlc = current as? LibVlcPlayer
        val chapters = if (vlc == null) emptyList() else runCatching { vlc.chapters() }.getOrDefault(emptyList())
        if (vlc == null || chapters.isEmpty()) {
            panel.note(if (vlc == null) "Chapters are read by the VLC playback engine." else "This video has no chapter markers.")
            return
        }
        val row = panel.row()
        val stills = mutableMapOf<Long, ImageView>()
        val cells = chapters.map { chapter ->
            val (cell, still) = panel.card("cameo-tv:panel-chapter:${chapter.index}", null, chapter.name.ifBlank { "Chapter ${chapter.index + 1}" },
                clock(chapter.startMillis), chapter.selected, 180f) {
                if (player === current && !vlc.selectChapter(chapter.index)) notifyPlayer("That chapter is no longer available.")
            }
            stills[chapter.startMillis] = still
            cell
        }
        cells.forEach { row.addView(it, LinearLayout.LayoutParams(panel.px(180f), -2).apply { marginEnd = panel.px(8f) }) }
        panel.link(cells)
        CameoTvTextStyle.enlarge(row)
        // A picture for each chapter where the video can be read (a local file, or a plain stream up to 4K).
        val positions = chapters.map { (it.startMillis + 5_000L).coerceAtMost((current.duration - 1).coerceAtLeast(0L)) }
        timeline.requestFrames(current, positions, panel.px(180f)) { position, frame ->
            val index = positions.indexOf(position)
            val still = chapters.getOrNull(index)?.let { stills[it.startMillis] }
            if (frame == null || still == null || !still.isAttachedToWindow) frame?.recycle() else still.setImageBitmap(frame)
        }
    }
    private var inCreditsCorner = false

    /**
     * As the Apple TV app does when the credits start: the video steps back into the top-left corner while
     * Up Next stands beside it, and returns to full screen when the viewer keeps watching or moves on.
     */
    private fun creditsCorner(on: Boolean) {
        if (televisionTheme == null || on == inCreditsCorner) return
        val frame = view.findViewById<View>(androidx.media3.ui.R.id.exo_content_frame) ?: return
        inCreditsCorner = on
        val inset = dp(40).toFloat()
        frame.pivotX = 0f
        frame.pivotY = 0f
        val zoom = if (on) CREDITS_SCALE else 1f
        val shift = if (on) inset else 0f
        frame.animate().cancel()
        if (CameoTvGlassPreferences.motionEnabled(this) && frame.isLaidOut) {
            frame.animate().scaleX(zoom).scaleY(zoom).translationX(shift).translationY(shift)
                .setDuration(if (on) 520L else 360L).setInterpolator(android.view.animation.PathInterpolator(.3f, 0f, .2f, 1f)).start()
        } else {
            frame.scaleX = zoom; frame.scaleY = zoom; frame.translationX = shift; frame.translationY = shift
        }
    }

    /** The title playing now, when it is a catalog film or show whose cast InSight can look up. */
    private fun insightIdentity(): PlaybackIdentity? = (auditInsightIdentity ?: InAppPlaybackSession.currentIdentity)?.takeIf {
        televisionTheme != null && it.catalogNamespace.isBlank() && it.imdbId.matches(Regex("tt[0-9]{5,12}")) && it.type in setOf("movie", "series")
    }

    /** tvOS's InSight tab: the cast as portraits; choosing one shows what else they are in. */
    private fun showInsightPanel() {
        val identity = insightIdentity() ?: return
        val panel = insightPanel ?: CameoTvInsightPanel(this).also { insightPanel = it }
        controls.show()
        panel.show(identity, pausedCast = insight?.displayedCast(identity).orEmpty(), open = ::openTitleWhilePlaying) {
            if (!isFinishing && !isDestroyed) view.post {
                controls.show()
                view.findViewById<View>(R.id.cameo_player_insight)?.takeIf { it.isShown }?.requestFocus() ?: focusPrimary()
            }
        }
    }

    private var codecChecked: Player? = null

    /**
     * The bundled VLC decodes AV1 on the processor, too slowly for this TV (film frames arrive late and the
     * opening picture stays while the sound plays). When VLC turns out to be playing AV1 and the TV has an AV1
     * hardware decoder, the video reopens in Media3 at the same moment, which decodes it on that hardware.
     */
    private fun moveAv1ToHardware(current: Player?) {
        val vlc = current as? LibVlcPlayer ?: return
        if (codecChecked === vlc || televisionTheme == null || intent.hasExtra("engine_override")) return
        val codec = vlc.videoCodec ?: return
        codecChecked = vlc
        // LibVLC describes the codec in words ("AOMedia's AV1 Video") rather than by its fourcc.
        if (!codec.startsWith("av01") && !PlaybackEngineRouting.isAv1Name(codec) || !CameoAutoSource.hardwareAv1) return
        val position = vlc.currentPosition.coerceAtLeast(0L)
        val again = Intent(intent).putExtra("engine_override", PlaybackEngine.MEDIA3.name).putExtra("resume", position)
        again.removeExtra("reuse_session")
        notifyPlayer("Switching to the TV's video hardware for this AV1 video")
        view.postDelayed({
            if (isFinishing || isDestroyed || player !== vlc) return@postDelayed
            InAppPlaybackSession.stop()
            startActivity(again)
            @Suppress("DEPRECATION") overridePendingTransition(0, 0)
            finish()
        }, 400L)
    }

    private fun updateTimeline(current: Player?) {
        moveAv1ToHardware(current)
        view.findViewById<View>(R.id.cameo_player_insight)?.let { tab ->
            val wanted = if (insightIdentity() != null) View.VISIBLE else View.GONE
            if (tab.visibility != wanted) {
                if (wanted == View.GONE && tab.hasFocus()) view.findViewById<View>(R.id.pov_player_info).requestFocus()
                tab.visibility = wanted
                linkSectionButtons()
            }
        }
        timeline.update(current, InAppPlaybackSession.hasProtectedHeaders)
        tvChrome?.refresh(current)
        if (frameRateActive) frameRate.update(current, view, InAppPlaybackSession.ownsVideoTarget(view))
        val scenes = view.findViewById<View>(R.id.pov_player_scenes)
        val sceneVisibility = if (televisionTheme != null && current != null && current.duration > 0 &&
            current.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)) View.VISIBLE else View.GONE
        if (scenes.visibility != sceneVisibility) {
            if (sceneVisibility == View.GONE && scenes.hasFocus()) view.findViewById<View>(R.id.pov_player_info).requestFocus()
            scenes.visibility = sceneVisibility
            linkSectionButtons()
        }
        val skip = view.findViewById<Button>(R.id.pov_skip_chapter)
        val segment = timeline.skipAt(current)
        val visible = if (segment == null) View.GONE else View.VISIBLE
        if (segment != null && skip.text != segment.kind.label) skip.text = segment.kind.label
        if (skip.visibility != visible) {
            if (visible == View.GONE && skip.hasFocus()) view.findViewById<View>(R.id.pov_player_chapters).requestFocus()
            skip.visibility = visible
            linkSectionButtons()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        followLargeScreen(newConfig)
        layoutActionRows(newConfig.screenWidthDp)
    }

    private fun layoutActionRows(widthDp: Int) {
        if (tvChrome != null) return
        val compact = playerChrome?.updateActionLayout(view, widthDp) == true
        val transport = rowIds.take(4)
        val utilities = rowIds.drop(4).filter { view.findViewById<View>(it).visibility == View.VISIBLE }
        val rows = if (compact) listOf(transport, utilities) else listOf(transport + utilities)
        for (row in rows) {
            row.forEachIndexed { index, id ->
                view.findViewById<View>(id).apply {
                    nextFocusUpId = androidx.media3.ui.R.id.exo_progress
                    nextFocusDownId = View.NO_ID
                    nextFocusLeftId = row[(index - 1).coerceAtLeast(0)]
                    nextFocusRightId = row[(index + 1).coerceAtMost(row.lastIndex)]
                }
            }
        }
        if (compact) {
            fun closest(index: Int, source: List<Int>, target: List<Int>): Int {
                val centered = index + (target.size - source.size) / 2f
                return target[centered.toInt().coerceIn(0, target.lastIndex)]
            }
            transport.forEachIndexed { index, id ->
                val target = if (utilities.size == 5) utilities[listOf(0, 1, 2, 4)[index]] else closest(index, transport, utilities)
                view.findViewById<View>(id).nextFocusDownId = target
            }
            utilities.forEachIndexed { index, id ->
                val target = if (utilities.size == 5) transport[listOf(0, 1, 2, 2, 3)[index]] else closest(index, utilities, transport)
                view.findViewById<View>(id).nextFocusUpId = target
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // On the Quest the room dims while a film is on screen, as visionOS dims it around a playing video.
        if (CameoSpatial.active) CameoSpatial.playerOnScreen(true)
        if (openingProfileId != CameoProfiles.activeId(this)) {
            notifyPlayer("This video belongs to a different Cameo profile.")
            finish()
            return
        }
        if (!family.permits(openingProfileId, launchIdentity())) {
            notifyPlayer("This title is unavailable in Kids mode.")
            finish()
            return
        }
        stopped = false
        health.reset(); healthIssueShown = false
        healthHandler.removeCallbacks(healthCheck)
        healthHandler.postDelayed(healthCheck, 1_000L)
        InAppPlaybackSession.addListener(sessionListener)
        opening.watch(player)
        InAppPlaybackSession.attachPlayerView(view)
        applyCaptionAppearance()
        controls.start()
        updateControls()
        InAppPlaybackSession.error?.let { if (observedError !== it) showPlaybackFailure(it) }
        controls.show()
        tvChrome?.focusTransport()
        InAppPlaybackSession.engineNotice?.takeIf { !noticeShown }?.let {
            noticeShown = true; notifyPlayer(it, long = true)
        }
    }

    private fun updateControls() {
        updateTimeline(player)
        opening.update(player)
        val episodes = view.findViewById<View>(R.id.pov_player_episodes)
        val visibility = if (publicPlaybackIdentity()?.type == "series") View.VISIBLE else View.GONE
        if (episodes.visibility != visibility) {
            if (visibility == View.GONE && episodes.hasFocus()) view.findViewById<View>(R.id.pov_player_info).requestFocus()
            episodes.visibility = visibility
            linkSectionButtons()
        }
        // The Quest's control bar has one list button (the kit's list.bullet): a show's episodes, else a film's chapters.
        if (CameoSpatial.active) view.findViewById<View>(R.id.pov_player_chapters)?.let { chapters ->
            val wanted = if (visibility == View.VISIBLE) View.GONE else View.VISIBLE
            if (chapters.visibility != wanted) chapters.visibility = wanted
        }
        val title = InAppPlaybackSession.title.ifBlank { "Now playing" }
        val engineLabel = if (televisionTheme == null) " · ${InAppPlaybackSession.engine.label}" else ""
        val castLabel = (player as? LibVlcPlayer)?.remoteOutputName?.let { " · Cast: $it" }.orEmpty()
        val chrome = tvChrome
        if (chrome != null) {
            val identity = InAppPlaybackSession.currentIdentity
            val episode = identity?.takeIf { it.type == "series" && it.episode > 0 }?.let { "S" + it.season + ", E" + it.episode }
            val route = (player as? LibVlcPlayer)?.remoteOutputName?.let { "Cast: $it" }
            chrome.setTitle(identity?.title?.takeIf(String::isNotBlank) ?: title, listOfNotNull(episode, route).joinToString(" · "))
        } else view.findViewById<TextView>(R.id.pov_playback_title).text = title + engineLabel + castLabel
        val boostLabel = when {
            !InAppPlaybackSession.supportsVolumeBoost -> "Boost · Unavailable"
            boost.gainDb == 0 -> "Boost · Off"
            boost.state == VolumeBoostState.UNAVAILABLE -> "Boost · Unavailable"
            else -> "Boost · +${boost.gainDb} dB"
        }
        val boostControl = boostButton
        if (boostControl is Button) boostControl.text = boostLabel
        else if (boostControl != null) {
            boostControl.contentDescription = boostLabel
            boostControl.tooltipText = boostLabel
            boostControl.isActivated = boost.state == VolumeBoostState.REQUESTED && boost.gainDb > 0
        }
        controls.refreshPlaybackState()
    }

    private fun openingArtwork(): String {
        val identity = launchIdentity()?.takeIf { it.catalogNamespace.isBlank() && it.imdbId.matches(Regex("tt[0-9]{5,12}")) }
        // The television opening fills the screen, so it uses the title's 1920x1080 background (a show's own for an
        // episode) rather than the poster or a small episode still, which looked soft stretched across a 4K TV.
        if (televisionTheme != null && identity != null) return "https://images.metahub.space/background/medium/" + identity.imdbId + "/img"
        intent.getStringExtra("playback_artwork")?.takeIf { it.startsWith("https://") }?.let { return it }
        return if (identity == null) "" else "https://images.metahub.space/poster/medium/" + identity.imdbId + "/img"
    }

    private fun launchIdentity(): PlaybackIdentity? = if (intent.getBooleanExtra("reuse_session", false)) {
        InAppPlaybackSession.currentIdentity
    } else {
        intent.getStringExtra("identity")?.let { raw -> runCatching {
            PlaybackIdentity.fromJson(org.json.JSONObject(raw))
        }.getOrNull() }
    }

    private fun retryPlayback() {
        val current = player ?: return
        if (stopped || isFinishing || isDestroyed) return
        observedError = null
        health.reset()
        healthIssueShown = false
        captionReplay.cancel()
        opening.begin(InAppPlaybackSession.title, openingArtwork(), current)
        InAppPlaybackSession.retry(forceReopen = true)
    }

    /** A movie or episode from the catalogue: the kind of video that has other versions to choose from. */
    private fun catalogueIdentity() = launchIdentity()?.takeIf {
        it.catalogNamespace.isBlank() && it.imdbId.matches(Regex("tt[0-9]{5,12}")) && it.type in setOf("movie", "series") &&
            (it.type != "series" || it.season >= 0 && it.episode > 0)
    }

    /**
     * Notices a version that arrives slower than it plays. The speed it arrived at is remembered, so Play starts
     * a version that fits next time, and the viewer is told once why the video keeps pausing.
     */
    private fun watchDelivery(current: Player?, remoteOutput: String?) {
        if (deliveryPlayer !== current) {
            rememberSteadyDelivery()
            deliveryPlayer = current
            delivery = PlaybackDeliveryMonitor()
            vlcDelivered.reset()
            deliveryStarved = null
            deliveryTold = false
        }
        if (current == null) return
        val bytes = when (current) {
            is LibVlcPlayer -> current.playbackDetails()?.readBytes?.let(vlcDelivered::add)
            is ExoPlayer -> InAppPlaybackSession.deliveredBytes.get()
            else -> null
        }
        val wanted = remoteOutput == null && !healthIssueShown && current.playWhenReady &&
            current.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE &&
            current.playbackState != Player.STATE_ENDED && current.playbackState != Player.STATE_IDLE &&
            current.playbackParameters.speed == 1f && (deliveryAudit || catalogueIdentity() != null)
        delivery.sample(PlaybackDeliverySample(SystemClock.elapsedRealtime(), wanted,
            current.currentPosition.coerceAtLeast(0L), bytes))?.let { starved ->
            starved.deliveredKbit?.let { CameoDeliverySpeed.noteStarved(this, it) }
            if (!deliveryTold) deliveryStarved = starved
        }
        val pending = deliveryStarved ?: return
        if (activeDialog?.isShowing == true || sceneDialog?.isShowing == true || upNext.showing) return
        deliveryStarved = null
        deliveryTold = true
        showSlowDelivery(current, pending)
    }

    /** A version that played steadily shows what the connection carries, which can lift an earlier limit. */
    private fun rememberSteadyDelivery() {
        delivery.steadyKbit?.let { CameoDeliverySpeed.noteSteady(this, it) }
    }

    private fun showSlowDelivery(current: Player, starved: PlaybackDeliveryMonitor.Starved) {
        if (player !== current || stopped) return
        val speed = starved.deliveredKbit?.takeIf { it > 0 }?.let { " at about " + CameoDeliverySpeed.describe(it) }.orEmpty()
        showSheet("This version keeps pausing",
            "It is arriving$speed, which is slower than it plays, so the video has to stop and wait for more. " +
                "A lighter version would play without the pauses.",
            listOf(
                PlayerSheetChoice("Choose a lighter version") { pickAnotherSource() },
                PlayerSheetChoice("Keep watching") { },
            ))
    }

    /**
     * Whether the video playing is this player's own. Choosing another episode stops it (its place is saved first),
     * so it does not go on playing in the mini player while the chosen episode starts.
     */
    private fun ownsSession() = player != null && (InAppPlaybackSession.matches(intent) || intent.getBooleanExtra("reuse_session", false))

    private fun pickAnotherSource() {
        val identity = catalogueIdentity()
        val ownsSession = ownsSession()
        if (identity != null) openPlaybackSources(identity, stopCurrent = ownsSession, chooseSource = true)
        else {
            if (ownsSession) InAppPlaybackSession.stop()
            finish()
        }
    }

    private fun showPlaybackFailure(error: PlaybackException) {
        if (stopped || isFinishing || isDestroyed) return
        observedError = error
        opening.hide()
        if (error is VideoCompatibilityException) {
            showSheet("Choose a compatible video", error.issue.message,
                listOf(PlayerSheetChoice("Choose another source") { pickAnotherSource() }))
            return
        }
        val specificFailure = (error as? VlcDocumentOpenException)?.message
            ?: generateSequence(error.cause) { it.cause }.take(8)
                .filterIsInstance<OriginBoundMediaException>().firstOrNull()?.message
        showSheet("Playback stopped",
            specificFailure ?: "The link may have expired, the connection may be unavailable, or this device may not support the format. Code: ${error.errorCodeName}",
            listOf(
                PlayerSheetChoice("Retry this source") { retryPlayback() },
                PlayerSheetChoice("Choose another source") { pickAnotherSource() }
            ))
    }

    private fun showHealthFailure(current: Player, issue: PlaybackHealthIssue) {
        if (player !== current || stopped) return
        healthIssueShown = true
        opening.hide()
        current.pause()
        val message = when (issue) {
            PlaybackHealthIssue.OPENING_TIMEOUT -> "This source has not produced playable output within 30 seconds. It may be slow, unavailable, or unsupported."
            PlaybackHealthIssue.BUFFERING_TIMEOUT -> "This source has remained buffering for 90 seconds. Check the network, retry, or choose a fresh source."
            PlaybackHealthIssue.VIDEO_OUTPUT_STALLED -> "The decoder has not reported a new video picture for 45 seconds. The picture may be frozen even if audio or the timeline continues. Some sources have long still images; you can continue waiting."
            PlaybackHealthIssue.MEDIA_CLOCK_STALLED -> "The playback clock has not advanced for 45 seconds while playback was requested. The source or decoder may have stopped responding."
        }
        showSheet("Playback needs attention", message, listOf(
            PlayerSheetChoice("Retry this source") {
                if (player === current) retryPlayback()
            },
            PlayerSheetChoice("Continue waiting") {
                health.reset(); healthIssueShown = false
                if (player === current) current.play()
            },
            PlayerSheetChoice("Choose another source") { pickAnotherSource() },
        ))
    }

    private fun showTracks(type: Int) {
        val exo = player ?: return
        val title = if (type == C.TRACK_TYPE_AUDIO) "Audio" else "Subtitles"
        val choices = PlayerTrackOptions.choices(exo.currentTracks, exo.trackSelectionParameters, type)
        val loading = exo.playbackState == Player.STATE_IDLE || exo.playbackState == Player.STATE_BUFFERING
        val popover = tvChrome != null && optionAnchor != null
        val detail = if (popover && choices.any { it.kind == TrackChoiceKind.TRACK }) ""
            else PlayerTrackOptions.description(choices, type, loading)
        // Under its own heading a floating subtitle menu lists languages alone, one line each.
        val rows = choices.map { choice -> PlayerSheetChoice(choice.label, choice.checked, selectable = choice.selectable,
            presentation = choice.presentation?.let { if (popover && type == C.TRACK_TYPE_TEXT) it.copy(detail = "") else it },
            focusKey = choice.focusKey) {
            if (player === exo && !stopped) {
                val stillAvailable = choice.kind != TrackChoiceKind.TRACK || exo.currentTracks.groups.any {
                    it.mediaTrackGroup == choice.group && choice.index in 0 until it.length && it.isTrackSupported(choice.index)
                }
                if (stillAvailable) {
                    if (type == C.TRACK_TYPE_TEXT) captionReplay.cancel()
                    exo.trackSelectionParameters = PlayerTrackOptions.apply(exo.trackSelectionParameters, choice)
                    InAppPlaybackSession.rememberSeriesTrack(choice)
                    if (type == C.TRACK_TYPE_TEXT) InAppPlaybackSession.rememberSubtitleEnabled(choice.kind != TrackChoiceKind.OFF)
                }
                else showSheet(title, "Tracks changed. Open this menu again to choose a current track.",
                    listOf(PlayerSheetChoice("Close") {}))
            }
        } }.toMutableList()
        if (type == C.TRACK_TYPE_AUDIO && exo is LibVlcPlayer) {
            // tvOS's two Audio switches, applied to the sound already playing.
            val sound = CameoSoundOptions.read(this)
            fun change(next: CameoSoundOptions) {
                CameoSoundOptions.save(this, next)
                if (!exo.setSoundOptions(next)) notifyPlayer("This audio cannot be adjusted.")
                showTracks(C.TRACK_TYPE_AUDIO)
            }
            rows += PlayerSheetChoice("Enhance Dialogue", sound.enhanceDialogue) { change(sound.copy(enhanceDialogue = !sound.enhanceDialogue)) }
            rows += PlayerSheetChoice("Reduce Loud Sounds", sound.reduceLoudSounds) { change(sound.copy(reduceLoudSounds = !sound.reduceLoudSounds)) }
        }
        if (type == C.TRACK_TYPE_TEXT) {
            rows += PlayerSheetChoice(if (popover) "Appearance" else "Subtitle appearance") { showCaptionAppearance() }
            rows += PlayerSheetChoice(if (popover) "Timing" else "Subtitle timing") { showSubtitleTiming() }
            rows += PlayerSheetChoice(if (popover) "Load a subtitle file" else "Load SRT / VTT / ASS / SSA / SUB file") { chooseSubtitleFile() }
            rows += PlayerSheetChoice("Find subtitles online") { searchSubtitles() }
        }
        val refreshing = activeTrackType == type && activeDialog?.isShowing == true
        showSheet(title, detail, rows, continuing = refreshing, anchor = optionAnchor, popover = popover)
        activeTrackType = type
        activeTrackChoices = choices
        activeTracksLoading = loading
    }

    private fun showBoost() {
        if (!InAppPlaybackSession.supportsVolumeBoost) {
            showSheet("Volume boost", "Software volume boost is available with the Media3 engine. VLC currently uses its normal audio output. TV volume controls remain available.",
                listOf(PlayerSheetChoice("Close") {}))
            return
        }
        showSheet("Volume boost",
            "Boost decoded PCM audio in software for this playback session. Encoded passthrough bypasses it. Off restores normal audio.",
            SessionVolumeBoost.STEPS.map { db -> PlayerSheetChoice(
                if (db == 0) "Off · Normal audio" else "+$db dB", boost.gainDb == db
            ) {
                if (player != null && !stopped) {
                    val state = InAppPlaybackSession.setVolumeBoostGain(db)
                    updateControls()
                    val result = when (state) {
                        VolumeBoostState.OFF -> "Volume boost off"
                        VolumeBoostState.WAITING_FOR_AUDIO -> "Software boost will start when decoded audio flows"
                        VolumeBoostState.UNAVAILABLE -> "Software boost is unavailable on this audio route"
                        VolumeBoostState.REQUESTED -> "+${boost.gainDb} dB software boost active"
                    }
                    notifyPlayer(result)
                }
            } })
    }

    private fun showSceneBrowser() {
        if (televisionTheme == null || sceneDialog?.isShowing == true || activeDialog?.isShowing == true) return
        val current = player ?: return
        timeline.update(current, InAppPlaybackSession.hasProtectedHeaders)
        timeline.clearPreview()
        upNext.hide()
        controls.setOptionSheetOpen(true)
        sceneDialog = CameoSceneBrowser(this, timeline, ::clock, televisionTheme?.cameoDesign ?: CameoDesign.AFTER_HOURS).show(current, onSeek = { position ->
            if (player === current && current.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)) {
                captionReplay.cancel()
                current.seekTo(position)
            }
        }, onDismiss = {
            sceneDialog = null
            if (!stopped && !isFinishing && activeDialog == null && !isInPictureInPictureMode) {
                controls.setOptionSheetOpen(false)
                controls.show()
                view.post { if (activeDialog == null && sceneDialog == null) view.findViewById<View>(R.id.pov_player_scenes).requestFocus() }
            }
        })
        if (sceneDialog == null) {
            controls.setOptionSheetOpen(false)
            controls.show()
            notifyPlayer("There are no seekable scenes in this video.")
        }
    }

    private fun replayWithCaptions() {
        if (!captionReplay.play(playbackSettings.subtitleLanguage)) notifyPlayer("No selectable captions are available for this replay.")
    }

    private fun showOptionsMenu() {
        showSheet("Playback options", listOfNotNull(InAppPlaybackSession.engineNotice,
            "Engine: ${InAppPlaybackSession.engine.label}. Choose an action. Playback continues while you browse.").joinToString("\n"),
            buildList {
                val vlc = player as? LibVlcPlayer
                if (vlc != null && (vlc.remoteOutputName != null || vlc.rendererSupported)) add(PlayerSheetChoice(
                    if (vlc.remoteOutputName != null) "Cast · ${vlc.remoteOutputName}" else "Cast to a display") { showCastOptions() })
                if (!family.isChild(openingProfileId) && CameoPlaybackQueue.hasPrevious()) add(PlayerSheetChoice("Previous playlist item") {
                    if (CameoPlaybackQueue.previous()) finish()
                })
                if (!family.isChild(openingProfileId) && CameoPlaybackQueue.hasNext()) add(PlayerSheetChoice("Next playlist item") {
                    if (CameoPlaybackQueue.next()) finish()
                })
                televisionTheme?.let { theme ->
                    add(PlayerSheetChoice("Movie-night queue") { CameoMovieNight(this@PlayerActivity).show(this@PlayerActivity,
                        theme.cameoDesign) { identity -> openPlaybackSources(identity) } })
                }
                if (!family.isChild(openingProfileId)) {
                    add(PlayerSheetChoice("Watch Together") {
                        CameoDeviceSharing(this@PlayerActivity).show(televisionTheme ?: ThemeSpec.CAMEO_GLASS,
                            onOpenSources = { identity -> openPlaybackSources(identity) })
                    })
                }
                if (captionReplay.available(player)) add(PlayerSheetChoice("What did they say? · 15s") { replayWithCaptions() })
                add(PlayerSheetChoice("Info") { showPlayerInfo() })
                if (publicPlaybackIdentity()?.type == "series") add(PlayerSheetChoice("Episodes") { showPlayerEpisodes() })
                add(PlayerSheetChoice("Chapters") { showChapters() })
                addAll(listOf(
                PlayerSheetChoice("Audio") { showTracks(C.TRACK_TYPE_AUDIO) },
                PlayerSheetChoice("Subtitles") { showTracks(C.TRACK_TYPE_TEXT) },
                PlayerSheetChoice("Playback speed") { showSpeed() },
                PlayerSheetChoice("Sleep timer") { showSleepTimer() },
                PlayerSheetChoice("Playback details") { showPlaybackDetails() },
                PlayerSheetChoice("Volume") { showVolume() },
                PlayerSheetChoice("Volume boost") { showBoost() },
                PlayerSheetChoice("Browse while playing") { browseWhilePlaying() },
                PlayerSheetChoice("System picture-in-picture") { enterSystemPictureInPicture() },
                PlayerSheetChoice("Stop playback") { InAppPlaybackSession.stop(); finish() }
                ))
            })
    }

    private fun showCastOptions() {
        val current = player as? LibVlcPlayer ?: return
        if (InAppPlaybackSession.hasProtectedHeaders) {
            showSheet("Cast unavailable for this source", "This source uses protected request headers. Keep it on this device; Cameo does not send account headers to a receiver.",
                listOf(PlayerSheetChoice("Close") {}))
            return
        }
        if (current.remoteOutputName != null) {
            showSheet("Cast · ${current.remoteOutputName}", "The VLC output route is selected. Receiver playback depends on the device, network and media format.", listOf(
                PlayerSheetChoice("Return playback to this device") {
                    if (player === current && current.disconnectRenderer()) {
                        InAppPlaybackSession.vlcOutputRouteChanged(current)
                        health.reset(); updateControls()
                    }
                    else showSheet("Could not disconnect", "The current playback route could not be changed. Stop playback if the receiver is unavailable.",
                        listOf(PlayerSheetChoice("Stop playback") { InAppPlaybackSession.stop(); finish() }))
                },
                PlayerSheetChoice("Choose another display") { beginCastDiscovery(current) },
                PlayerSheetChoice("Close") {},
            ))
        } else beginCastDiscovery(current)
    }

    private fun beginCastDiscovery(current: LibVlcPlayer) {
        closeCastDiscovery()
        if (player !== current || stopped || InAppPlaybackSession.hasProtectedHeaders) return
        castOwner = current
        castScan = current.discoverRenderers({ snapshot ->
            if (castOwner === current && player === current && !stopped) renderCastPicker(current, snapshot)
        }, { message ->
            if (castOwner === current) {
                closeCastDiscovery()
                showSheet("Cast discovery unavailable", message, listOf(PlayerSheetChoice("Close") {}))
            }
        })
    }

    private fun renderCastPicker(current: LibVlcPlayer, snapshot: VlcRendererSnapshot) {
        val picker = castSheet
        if (picker != null && (picker !== activeDialog || !picker.isShowing)) return
        val refreshing = picker != null
        showSheet("Choose a Cast display", if (snapshot.searching)
            "Searching for video-capable Chromecast displays for up to 30 seconds. Use the same local network. This does not confirm receiver playback."
            else "Search finished. Choose a display or search again. Some networks block discovery.", buildList {
                snapshot.choices.forEach { receiver -> add(PlayerSheetChoice(receiver.name, focusKey = receiver.id) {
                    val allowed = player === current && !stopped && !InAppPlaybackSession.hasProtectedHeaders
                    val accepted = allowed && current.selectRenderer(receiver.id)
                    closeCastDiscovery()
                    if (accepted) {
                        InAppPlaybackSession.vlcOutputRouteChanged(current)
                        health.reset(); updateControls()
                        showSheet("Cast route selected", "VLC is sending output to ${receiver.name}. Confirm that the receiver is displaying the video. Audio, subtitles and format support depend on the receiver.",
                            listOf(PlayerSheetChoice("Return playback to this device") {
                                if (player === current) {
                                    if (current.disconnectRenderer()) InAppPlaybackSession.vlcOutputRouteChanged(current)
                                    health.reset(); updateControls()
                                }
                            }, PlayerSheetChoice("Close") {}))
                    } else showSheet("Display unavailable", "That display is no longer available or this source cannot be cast. Search again or continue on this device.",
                        listOf(PlayerSheetChoice("Search again") { beginCastDiscovery(current) }, PlayerSheetChoice("Close") {}))
                }) }
                if (snapshot.choices.isEmpty()) add(PlayerSheetChoice(if (snapshot.searching) "Searching…" else "No video displays found", selectable = false) {})
                if (!snapshot.searching) add(PlayerSheetChoice("Search again") { beginCastDiscovery(current) })
                add(PlayerSheetChoice("Cancel") { closeCastDiscovery() })
            }, continuing = refreshing) { dialog ->
            if (castSheet === dialog) closeCastDiscovery()
        }
        castSheet = activeDialog
    }

    private fun closeCastDiscovery() {
        castOwner = null
        castScan?.close(); castScan = null
        castSheet = null
    }

    private fun enterSystemPictureInPicture() {
        if (player == null) return
        if (!packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE)) {
            showSheet("Picture-in-picture unavailable", "This device does not advertise Android system picture-in-picture. Browse while playing keeps Cameo's in-app mini-player available.",
                listOf(PlayerSheetChoice("Browse while playing") { browseWhilePlaying() }))
            return
        }
        val size = player?.videoSize
        val ratio = if (size != null && size.height > 0 && size.width > 0)
            (size.width * size.pixelWidthHeightRatio / size.height).takeIf { it.isFinite() && it > 0 } ?: (16f / 9f) else 16f / 9f
        val bounds = Rect()
        view.getGlobalVisibleRect(bounds)
        val params = PictureInPictureParams.Builder().setAspectRatio(Rational((ratio.coerceIn(0.42f, 2.38f) * 1000).toInt(), 1000))
            .apply { if (!bounds.isEmpty) setSourceRectHint(bounds) }.build()
        activeDialog?.dismiss()
        val entered = runCatching { enterPictureInPictureMode(params) }.getOrDefault(false)
        if (!entered) showSheet("Picture-in-picture unavailable", "Android did not allow picture-in-picture. Check this app's picture-in-picture permission, or use Cameo's in-app mini-player.",
            listOf(PlayerSheetChoice("Browse while playing") { browseWhilePlaying() }))
    }

    override fun onPictureInPictureModeChanged(inPictureInPicture: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(inPictureInPicture, newConfig)
        activeDialog?.dismiss()
        if (inPictureInPicture) {
            captionReplay.cancel()
            frameRate.clear()
            sceneDialog?.dismiss()
            opening.hide()
            timeline.clearPreview()
            upNext.hide()
            controls.stop()
            view.hideController()
            view.useController = false
        } else {
            view.useController = true
            controls.start()
            controls.show()
        }
    }

    private fun maybeShowUpNext(current: Player) {
        if (upNextAuditHeld) return
        if (family.isChild(openingProfileId)) { upNext.hide(); return }
        val identity = InAppPlaybackSession.currentIdentity
        if (identity == null) { upNext.hide(); return }
        if (CameoPlaybackQueue.hasNext() || dismissedUpNext.containsKey(current) ||
            !CameoUpNext.eligible(identity, current.currentPosition, current.duration)) {
            upNext.hide()
            return
        }
        if (!current.isPlaying && !upNext.showing) return
        if (recommendationPlayer !== current) {
            upNext.hide()
            recommendationPlayer = current
            recommendation = null
            recommendationRequested = false
        }
        val queued = if (televisionTheme != null) CameoMovieNight(this).next() else null
        if (queued == null && !recommendationRequested) {
            recommendationRequested = true
            val recentIds = PlaybackStore(this, openingProfileId).recent().mapNotNull { it.identity?.imdbId }.toSet()
            recommendationWorker.execute {
                val next = runCatching {
                    val catalog = CatalogApi()
                    val details = catalog.details(MediaItemData(identity.imdbId, identity.type, identity.title))
                    val candidates = if (identity.type == "movie") catalog.popular("movie") else emptyList()
                    CameoUpNext.select(identity, details, candidates, recentIds)
                }.getOrNull()
                runOnUiThread {
                    if (!isFinishing && !isDestroyed && recommendationPlayer === current && player === current)
                        recommendation = next
                }
            }
        }
        val next = queued ?: recommendation ?: return
        if (activeDialog?.isShowing == true || sceneDialog?.isShowing == true) return
        upNext.show(next, onContinue = {
            if (player === current) {
                dismissedUpNext[current] = true
                openPlaybackSources(next)
            }
        }, onStop = {
            dismissedUpNext[current] = true
            InAppPlaybackSession.stop()
            finish()
        })
    }

    private fun anchorFor(control: View): Rect? {
        if (!control.isShown || control.width <= 0 || control.height <= 0) return null
        val location = IntArray(2)
        control.getLocationOnScreen(location)
        return Rect(location[0], location[1], location[0] + control.width, location[1] + control.height)
    }

    private fun dismissUpNext(current: Player?) {
        current?.let { dismissedUpNext[it] = true }
        val hadFocus = upNext.hasFocus
        upNext.hide()
        if (hadFocus) {
            controls.show()
            focusPrimary()
        }
    }

    /** [chooseSource] opens the source list itself, rather than starting the best version automatically. */
    private fun openPlaybackSources(identity: PlaybackIdentity, stopCurrent: Boolean = false, chooseSource: Boolean = false) {
        if (openingProfileId != CameoProfiles.activeId(this) || !family.permits(openingProfileId, identity)) {
            notifyPlayer("This title is unavailable for this viewing profile.")
            return
        }
        startActivity(Intent(this, MainActivity::class.java).putExtra("open_identity", identity.toJson().toString())
            .putExtra("choose_source", chooseSource).putExtra("from_player", true)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        if (stopCurrent) InAppPlaybackSession.stop()
        finish()
    }

    private fun publicPlaybackIdentity() = InAppPlaybackSession.currentIdentity?.takeIf {
        it.catalogNamespace.isBlank() && it.imdbId.matches(Regex("tt[0-9]{5,12}"))
    }

    private fun showPlayerInfo() {
        val current = player ?: return
        val identity = InAppPlaybackSession.currentIdentity
        val title = InAppPlaybackSession.title.ifBlank { "Now playing" }
        val context = if (identity?.type == "series") "Season " + identity.season + " · Episode " + identity.episode
            else if (identity?.type == "movie") "Movie" else "Video"
        val duration = current.duration.takeIf { it > 0 }?.let(::clock)
        val details = listOfNotNull(context, duration, InAppPlaybackSession.engine.label).joinToString(" · ")
        val choices = buildList {
            if (publicPlaybackIdentity()?.type == "series") add(PlayerSheetChoice("Episodes") { showPlayerEpisodes() })
            add(PlayerSheetChoice("Chapters") { showChapters() })
            add(PlayerSheetChoice("Playback details") { showPlaybackDetails() })
        }
        showSheet(title, details, choices)
        val publicIdentity = publicPlaybackIdentity() ?: return
        readPlayerCatalog(publicIdentity, current, "info", choices) { item ->
            val body = listOf(details, item.year, item.rating, item.description).filter(String::isNotBlank).joinToString("\n\n")
            showSheet(item.title.ifBlank { title }, body, choices, continuing = true)
        }
    }

    private fun showPlayerEpisodes() {
        val identity = publicPlaybackIdentity()?.takeIf { it.type == "series" } ?: return
        val current = player ?: return
        showSheet("Episodes", "Loading episodes…", emptyList())
        readPlayerCatalog(identity, current, "episodes", emptyList(), onError = {
            showSheet("Episodes", "Episodes could not be loaded. Try again when the catalog is reachable.",
                listOf(PlayerSheetChoice("Retry") { showPlayerEpisodes() }), continuing = true)
        }) { item ->
            val groups = item.episodes.filter { it.season >= 0 && it.episode > 0 }
                .distinctBy { it.season to it.episode }.groupBy { it.season }.toSortedMap()
            if (groups.isEmpty()) {
                showSheet("Episodes", "No episode entries are available for this title.", emptyList(), continuing = true)
                return@readPlayerCatalog
            }
            fun render(season: Int, refresh: Boolean = false) {
                val name = if (season == 0) "Specials" else "Season " + season
                val choices = buildList {
                    val seasons = groups.keys.toList()
                    if (seasons.size > 1) add(PlayerSheetChoice("Change season") {
                        showSheet("Seasons", item.title, seasons.map { number ->
                            PlayerSheetChoice(if (number == 0) "Specials" else "Season " + number, number == season) { render(number) }
                        })
                    })
                    for (episode in groups.getValue(season).sortedBy { it.episode }) {
                        val active = identity.season == season && identity.episode == episode.episode
                        val future = EpisodePresentation.future(episode.released)
                        val label = "E" + episode.episode + " · " + episode.title
                        val status = if (active) "Now playing" else if (future) "Upcoming" else null
                        add(PlayerSheetChoice(label, checked = active, selectable = !future,
                            presentation = PlayerSheetRowText(label, status = status), focusKey = season to episode.episode) {
                            if (!active && player === current)
                                openPlaybackSources(identity.copy(season = season, episode = episode.episode), stopCurrent = ownsSession())
                        })
                    }
                }
                showSheet("Episodes", item.title + " · " + name, choices, continuing = refresh)
            }
            render(identity.season.takeIf { groups.containsKey(it) } ?: groups.keys.first(), refresh = true)
        }
    }

    private var catalogPage = ""
    private var catalogRevision = 0

    private fun readPlayerCatalog(
        identity: PlaybackIdentity, expectedPlayer: Player, page: String, choices: List<PlayerSheetChoice>,
        onError: () -> Unit = {},
        onResult: (MediaItemData) -> Unit,
    ) {
        val dialog = activeDialog ?: return
        catalogPage = page
        val revision = ++catalogRevision
        recommendationWorker.execute {
            val item = runCatching { CatalogApi().details(MediaItemData(identity.imdbId, identity.type, identity.title)) }.getOrNull()
            runOnUiThread {
                if (catalogRevision == revision && catalogPage == page && !stopped && !isFinishing &&
                    player === expectedPlayer && activeDialog === dialog && dialog.isShowing && !dialog.blocksRefresh &&
                    activeOptionKeys == choices.map { it.focusKey }) {
                    if (item == null) onError() else onResult(item)
                }
            }
        }
    }

    private fun showSpeed() {
        val current = player ?: return
        if (!current.isCommandAvailable(Player.COMMAND_SET_SPEED_AND_PITCH)) {
            showSheet("Playback speed", "This playback route does not expose speed control.", listOf(PlayerSheetChoice("Close") {}))
            return
        }
        val popover = tvChrome != null && optionAnchor != null
        val speeds = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f)
        fun label(speed: Float): String {
            val plain = String.format(Locale.ROOT, "%.2f", speed).trimEnd('0').trimEnd('.')
            return when {
                !popover -> if (speed == 1f) "Normal · 1×" else "$plain×"
                '.' in plain -> plain + "x"
                else -> "$plain.0x"
            }
        }
        // The television menu lists the fastest speed first, matching its reference player.
        showSheet(if (popover) "Speed" else "Playback speed", if (popover) "" else "Choose how quickly this video plays.",
            (if (popover) speeds.reversed() else speeds).map { speed ->
                PlayerSheetChoice(label(speed), kotlin.math.abs(current.playbackParameters.speed - speed) < 0.01f) {
                    if (player === current) current.setPlaybackSpeed(speed)
                }
            }, anchor = optionAnchor.takeIf { popover }, popover = popover)
    }

    private fun showVolume() {
        val current = player ?: return
        showSheet("Playback volume", "Adjust this video's volume. Device volume buttons remain available.",
            (0..100 step 10).map { percent -> PlayerSheetChoice(if (percent == 0) "Mute" else "$percent%",
                kotlin.math.abs(current.volume * 100 - percent) < 0.5f) {
                if (player === current) current.volume = percent / 100f
            } })
    }

    private fun showSleepTimer() {
        val detail = if (PlaybackSleepTimer.isActive)
            "Playback will pause in approximately ${(PlaybackSleepTimer.remainingMillis + 59_999) / 60_000} minutes. The timer stays active while you browse."
        else "Pause playback automatically after a set time, including while browsing in the mini-player."
        showSheet("Sleep timer", detail, listOf(PlayerSheetChoice("Off", !PlaybackSleepTimer.isActive) { PlaybackSleepTimer.cancel() }) +
            PlaybackSleepTimer.minuteChoices.map { minutes -> PlayerSheetChoice("$minutes minutes") {
                PlaybackSleepTimer.setMinutes(minutes)
            } })
    }

    private fun showChapters() {
        val current = player
        val vlc = current as? LibVlcPlayer
        if (vlc == null) {
            showSheet("Chapters", "Embedded chapter markers are available with the VLC playback engine. Choose VLC in Settings before opening this video, or use the timeline here.",
                listOf(PlayerSheetChoice("Close") {}))
            return
        }
        val chapters = runCatching { vlc.chapters() }.getOrDefault(emptyList())
        if (chapters.isEmpty()) {
            showSheet("Chapters", "This file has no readable chapter markers yet. Use the timeline to seek, or try again after the video has loaded.",
                listOf(PlayerSheetChoice("Close") {}))
            return
        }
        showSheet("Chapters", "Jump to a chapter in this video.", chapters.map { chapter ->
            PlayerSheetChoice("${chapter.name} · ${clock(chapter.startMillis)}", chapter.selected) {
                if (player === current && !vlc.selectChapter(chapter.index))
                    notifyPlayer("That chapter is no longer available.")
            }
        })
    }

    private fun showSubtitleTiming() {
        val vlc = player as? LibVlcPlayer
        if (vlc == null) {
            showSheet("Subtitle timing", "Embedded subtitle timing adjustment is available with the VLC playback engine. Choose VLC in Settings before opening this video.",
                listOf(PlayerSheetChoice("Close") {}))
            return
        }
        fun change(action: () -> Boolean) {
            if (player !== vlc) return
            if (!action()) notifyPlayer("This subtitle track could not change its timing.")
            else runCatching { CaptionSessionStore(this, openingProfileId).updateOffset(InAppPlaybackSession.currentIdentity,
                InAppPlaybackSession.currentPlaybackKey, vlc.subtitleDelayMicros) }.onFailure {
                notifyPlayer("Timing changed for this video, but could not be saved for the next playback.", long = true)
            }
            showSubtitleTiming()
        }
        showSheet("Subtitle timing", "Current offset: ${String.format(Locale.ROOT, "%+.1f", vlc.subtitleDelayMicros / 1_000_000.0)} seconds.",
            listOf(
                PlayerSheetChoice("Earlier by 0.5 seconds") { change { vlc.adjustSubtitleDelay(-500_000L) } },
                PlayerSheetChoice("Later by 0.5 seconds") { change { vlc.adjustSubtitleDelay(500_000L) } },
                PlayerSheetChoice("Reset timing") { change(vlc::resetSubtitleDelay) },
            ))
    }

    private fun showCaptionAppearance(draft: CaptionAppearance = PlaybackPreferences(this).captionAppearance) {
        fun choose(title: String, values: List<Int>, labels: List<String>, selected: Int, update: (Int) -> CaptionAppearance) {
            showSheet(title, "Choose a caption default, then Apply from Subtitle appearance.", values.mapIndexed { index, value ->
                PlayerSheetChoice(labels[index], value == selected) { showCaptionAppearance(update(value)) }
            } + PlayerSheetChoice("Back to subtitle appearance") { showCaptionAppearance(draft) })
        }
        fun label(value: Int, values: List<Int>, labels: List<String>) = labels[values.indexOf(value).coerceAtLeast(0)]
        showSheet("Subtitle appearance", "Plain SRT/VTT defaults. Styled ASS captions may define their own appearance. Applying VLC defaults reloads this video at its current position and retains pause state.",
            listOf(
                // tvOS styles apply at once, so the video's own subtitles show the result.
                PlayerSheetChoice("Style · ${CaptionAppearance.styleName(draft)}") {
                    showSheet("Subtitle style", "The video reloads at this moment to show the style.", CaptionAppearance.STYLES.map { (name, style) ->
                        PlayerSheetChoice(name, CaptionAppearance.styleName(draft) == name) {
                            val chosen = style.copy(bottomMargin = draft.bottomMargin)
                            PlaybackPreferences(this).captionAppearance = chosen
                            applyCaptionAppearance()
                            (player as? LibVlcPlayer)?.reloadCaptionAppearance()
                            showCaptionAppearance(chosen)
                        }
                    } + PlayerSheetChoice("Back to subtitle appearance") { showCaptionAppearance(draft) })
                },
                PlayerSheetChoice("Size · ${label(draft.size, CaptionAppearance.SIZES, CaptionAppearance.SIZE_LABELS)}") {
                    choose("Caption size", CaptionAppearance.SIZES, CaptionAppearance.SIZE_LABELS, draft.size) { draft.copy(size = it) }
                },
                PlayerSheetChoice("Text color · ${label(draft.color, CaptionAppearance.COLORS, CaptionAppearance.COLOR_LABELS)}") {
                    choose("Caption text color", CaptionAppearance.COLORS, CaptionAppearance.COLOR_LABELS, draft.color) { draft.copy(color = it) }
                },
                PlayerSheetChoice("Background · ${label(draft.backgroundOpacity, CaptionAppearance.BACKGROUNDS, CaptionAppearance.BACKGROUND_LABELS)}") {
                    choose("Caption background", CaptionAppearance.BACKGROUNDS, CaptionAppearance.BACKGROUND_LABELS, draft.backgroundOpacity) { draft.copy(backgroundOpacity = it) }
                },
                PlayerSheetChoice("Bottom spacing · ${label(draft.bottomMargin, CaptionAppearance.MARGINS, CaptionAppearance.MARGIN_LABELS)}") {
                    choose("Caption bottom spacing", CaptionAppearance.MARGINS, CaptionAppearance.MARGIN_LABELS, draft.bottomMargin) { draft.copy(bottomMargin = it) }
                },
                PlayerSheetChoice("Apply caption appearance") {
                    PlaybackPreferences(this).captionAppearance = draft
                    applyCaptionAppearance()
                    (player as? LibVlcPlayer)?.reloadCaptionAppearance()
                },
            ))
    }

    private fun applyCaptionAppearance() {
        val appearance = PlaybackPreferences(this).captionAppearance
        view.subtitleView?.apply {
            setStyle(CaptionStyleCompat(0xFF000000.toInt() or appearance.color,
                appearance.backgroundOpacity shl 24, Color.TRANSPARENT, CaptionStyleCompat.EDGE_TYPE_OUTLINE, Color.BLACK, null))
        }
        controls.setCaptionMetrics(1f / appearance.size,
            when (appearance.bottomMargin) { 40 -> 0.14f; 100 -> 0.22f; else -> 0.08f })
    }

    private fun showPlaybackDetails() {
        val current = player ?: return
        val size = current.videoSize
        val rows = mutableListOf(
            PlayerSheetChoice("Engine: ${InAppPlaybackSession.engine.label}", selectable = false) {},
            PlayerSheetChoice("Picture: ${size.width} × ${size.height}", selectable = false) {},
            PlayerSheetChoice("Position: ${clock(current.currentPosition)} / ${clock(current.duration.coerceAtLeast(0))}", selectable = false) {},
            PlayerSheetChoice("Speed: ${current.playbackParameters.speed}×", selectable = false) {},
        )
        (current as? LibVlcPlayer)?.playbackDetails()?.let { details -> rows += listOf(
            PlayerSheetChoice("Decoded frames: ${details.decodedFrames}", selectable = false) {},
            PlayerSheetChoice("Displayed pictures: ${details.displayedFrames}", selectable = false) {},
            PlayerSheetChoice("Dropped pictures: ${details.droppedFrames}", selectable = false) {},
            PlayerSheetChoice("Input: ${details.inputKbitPerSecond} kbit/s", selectable = false) {},
        ) }
        (current as? ExoPlayer)?.videoDecoderCounters?.let { counters -> rows += listOf(
            PlayerSheetChoice("Rendered frames: ${counters.renderedOutputBufferCount}", selectable = false) {},
            PlayerSheetChoice("Dropped frames: ${counters.droppedBufferCount}", selectable = false) {},
        ) }
        rows += PlayerSheetChoice("Hardware decoding: automatic; not confirmed", selectable = false) {}
        showSheet("Playback details", "Current decoder readings. No source address or account information is shown.", rows)
    }

    private fun clock(milliseconds: Long): String {
        val seconds = milliseconds.coerceAtLeast(0) / 1000
        return if (seconds >= 3600) String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
        else String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
    }

    private fun chooseSubtitleFile() {
        activeDialog?.dismiss()
        // A TV has no Android document picker: Cameo's own picker reads its storage and USB drives.
        televisionTheme?.let { theme ->
            CameoTvFileBrowser(this, theme, CameoTvFileBrowser.Mode.FILE, "Subtitles",
                accepts = { it.extension.lowercase(Locale.ROOT) in setOf("srt", "vtt", "ass", "ssa", "sub", "txt") }) { chosen ->
                chosen.firstOrNull()?.let(::importSubtitleFile)
            }.show()
            return
        }
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                putExtra(Intent.EXTRA_TITLE, "Choose SRT, VTT, ASS, SSA, or text SUB subtitles")
            }, SUBTITLE_DOCUMENT)
        } catch (_: android.content.ActivityNotFoundException) {
            showSheet("No file picker available", "This device has no Android document provider. Install or enable a compatible file provider to choose subtitles from storage, USB, or a network provider.",
                listOf(PlayerSheetChoice("Close") {}))
        }
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != SUBTITLE_DOCUMENT || resultCode != RESULT_OK) return
        importSubtitleFile(data?.data ?: return)
    }

    private fun importSubtitleFile(uri: Uri) {
        val expected = player ?: return
        subtitleWorker.execute {
            val imported = runCatching { ExternalSubtitleFiles.import(this, uri) }
            runOnUiThread {
                if (!isFinishing && !isDestroyed && player === expected) {
                    imported.fold(onSuccess = {
                        if (it.requiresVlc && player !is LibVlcPlayer) showSheet("Use VLC for this subtitle format",
                            "Text SUB subtitles require VLC. Choose VLC in Settings before opening this video, or choose SRT, VTT, ASS, or SSA here.", listOf(PlayerSheetChoice("Choose another subtitle") { chooseSubtitleFile() }))
                        else attachSubtitle(it.uri, it.displayName, PlaybackPreferences(this, openingProfileId).subtitleLanguage, it.mimeType)
                    },
                        onFailure = { showSheet("Could not load subtitles", it.message ?: "The selected file could not be read.",
                            listOf(PlayerSheetChoice("Close") {})) })
                }
            }
        }
    }

    private fun searchSubtitles() {
        val identity = InAppPlaybackSession.subtitleIdentity
        if (identity == null) {
            showSheet("Identify this video first", "Online subtitle search needs a known movie or episode. Identify the video from your library, or load an SRT file directly.",
                listOf(PlayerSheetChoice("Load SRT file") { chooseSubtitleFile() }))
            return
        }
        val expected = player ?: return
        activeDialog?.dismiss()
        SubtitleSearchDialog.show(this, identity, PlaybackPreferences(this, openingProfileId).subtitleLanguage,
            televisionTheme?.cameoDesign ?: glassDesign) { subtitle ->
            if (!isFinishing && !isDestroyed && player === expected)
                attachSubtitle(subtitle.uri, subtitle.displayName, subtitle.language, subtitle.mimeType)
        }
    }

    private fun attachSubtitle(uri: Uri, displayName: String, language: String?, mimeType: String = "application/x-subrip") {
        captionReplay.cancel()
        if (InAppPlaybackSession.loadSubtitle(uri, displayName, language, mimeType)) {
            notifyPlayer("Subtitles loaded: $displayName")
            showTracks(C.TRACK_TYPE_TEXT)
        } else showSheet("Could not load subtitles", "The active engine could not attach this subtitle file. Try another SRT or source.",
            listOf(PlayerSheetChoice("Close") {}))
    }

    private fun showSheet(
        title: String,
        detail: String,
        choices: List<PlayerSheetChoice>,
        continuing: Boolean = false,
        anchor: Rect? = null,
        popover: Boolean = false,
        afterDismiss: ((Dialog) -> Unit)? = null,
    ) {
        if (isFinishing || isDestroyed || stopped || isInPictureInPictureMode) return
        // A television menu opened from its own button floats over the transport, which stays on screen.
        val floating = popover && tvChrome != null && anchor != null
        sceneDialog?.dismiss()
        val previous = activeDialog
        val existing = previous?.takeIf { it.isShowing }
        val refreshing = continuing && existing != null
        if (refreshing && existing.blocksRefresh) return
        val previousFocus = if (refreshing) existing.currentFocus?.tag as? String else null
        val previousIndex = previousFocus?.removePrefix("pov_sheet_choice_")?.toIntOrNull()
        val preferredKey = if (previousFocus == PlayerOptionSheet.DONE_TAG) PlayerOptionSheet.DoneKey
            else previousIndex?.let(activeOptionKeys::getOrNull)
        val scrollPosition = if (refreshing) existing.window?.decorView
            ?.findViewWithTag<android.widget.ScrollView>("pov_player_sheet_scroll")?.scrollY ?: 0 else 0

        // A new page replaces the current page inside the same modal window.
        // A live refresh keeps the current page's lifecycle and never reopens the dock.
        if (!refreshing && previous != null) activeOptionDismiss?.invoke(previous)
        activeOptionDismiss = afterDismiss
        activeTrackType = null
        activeTrackChoices = emptyList()
        activeTracksLoading = false
        timeline.clearPreview()
        upNext.hide()
        controls.setOptionSheetOpen(true, keepDock = floating)
        val dialog = existing ?: FullscreenPlayerOptionDialog(this)
        activeDialog = dialog
        activeOptionKeys = choices.map { it.focusKey }
        PlayerOptionSheet.presentFullscreen(dialog, title, detail, choices, accent, playbackDockDesign ?: CameoDesign.AFTER_HOURS,
            preferredKey = preferredKey, continuing = refreshing, scrollPosition = scrollPosition, anchor = anchor,
            compactTvPopover = floating)
        if (existing != null) return
        dialog.setOnDismissListener {
            if (activeDialog === dialog) {
                activeOptionDismiss?.invoke(dialog)
                activeOptionDismiss = null
                activeDialog = null
                activeOptionKeys = emptyList()
                activeTrackType = null
                activeTrackChoices = emptyList()
                activeTracksLoading = false
                val opener = optionOpenerId
                optionOpenerId = null
                optionAnchor = null
                controls.setOptionSheetOpen(false)
                if (!stopped && !isFinishing && !isDestroyed && !isInPictureInPictureMode) {
                    controls.show()
                    if (opener != null && (CameoDevice.isTelevision(this) || !view.isInTouchMode)) {
                        view.post {
                            if (activeDialog == null && !stopped && view.isControllerFullyVisible) {
                                val target = view.findViewById<View>(opener)
                                if (target?.isShown == true) target.requestFocus()
                                else tvChrome?.focusTransport()
                            }
                        }
                    }
                }
            }
        }
        dialog.show()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val keyCode = event.keyCode
        val television = televisionTheme != null
        val openPanel = playerPanel?.takeIf { it.showing }
        if (openPanel != null) {
            if (keyCode == KeyEvent.KEYCODE_BACK) {
                // Back first steps out inside the panel, then closes it and returns to its tab.
                if (event.action == KeyEvent.ACTION_UP && openPanel.back?.invoke() != true) closePanel(focusTab = true)
                return true
            }
            if (openPanel.hasFocus) {
                controls.show()
                if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN && event.action == KeyEvent.ACTION_DOWN) {
                    val focused = currentFocus
                    val below = focused?.let { android.view.FocusFinder.getInstance().findNextFocus(view.findViewById(R.id.pov_controller_root), it, View.FOCUS_DOWN) }
                    if (below == null || !generateSequence(below.parent as? View) { it.parent as? View }.any { it.tag == "cameo-tv:player-panel" }) {
                        view.findViewById<View>(openPanel.tab)?.requestFocus()
                        return true
                    }
                }
                return super.dispatchKeyEvent(event)
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP && event.action == KeyEvent.ACTION_DOWN && currentFocus?.id in panelTabs) {
                openPanel.firstFocusable()?.let { it.requestFocus(); return true }
            }
        }
        val chrome = tvChrome
        val dpad = when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER -> true
            else -> false
        }
        if (television && dpad) {
            if (upNext.hasFocus) {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    when (keyCode) {
                        KeyEvent.KEYCODE_DPAD_DOWN -> {
                            controls.show()
                            focusPrimary()
                        }
                        KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT ->
                            upNext.moveFocus(keyCode == KeyEvent.KEYCODE_DPAD_LEFT)
                        KeyEvent.KEYCODE_DPAD_CENTER -> currentFocus?.dispatchKeyEvent(event)
                    }
                } else if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER) {
                    currentFocus?.dispatchKeyEvent(event)
                }
                return true
            }
            if (handleTvRevealKey(event)) return true
        }
        if (event.action == KeyEvent.ACTION_UP && keyCode == phoneRevealKey) {
            phoneRevealKey = KeyEvent.KEYCODE_UNKNOWN
            return true
        }
        if (event.action == KeyEvent.ACTION_DOWN && (!television || keyCode != KeyEvent.KEYCODE_BACK)) {
            controls.userInteraction()
        }
        if (event.keyCode == KeyEvent.KEYCODE_MENU || event.keyCode == KeyEvent.KEYCODE_CAPTIONS) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                if (event.keyCode == KeyEvent.KEYCODE_CAPTIONS) {
                    if (chrome != null) controls.show()
                    optionOpenerId = R.id.pov_subtitles
                    optionAnchor = anchorFor(view.findViewById(R.id.pov_subtitles))
                    showTracks(C.TRACK_TYPE_TEXT)
                } else {
                    optionOpenerId = if (chrome != null) R.id.pov_player_options else R.id.pov_more
                    optionAnchor = null
                    showOptionsMenu()
                }
            }
            return true
        }
        if (chrome != null) {
            if (handleTvTransportKey(event, chrome)) return true
        } else if (event.action == KeyEvent.ACTION_DOWN && dpad) {
            if (!view.isControllerFullyVisible) {
                controls.show()
                view.findViewById<View>(androidx.media3.ui.R.id.exo_play_pause).requestFocus()
                phoneRevealKey = keyCode
                return true
            }
            val focused = currentFocus
            val progress = androidx.media3.ui.R.id.exo_progress
            if (event.keyCode == KeyEvent.KEYCODE_DPAD_UP && focused != null && focused.id in rowIds) {
                val target = if (focused.nextFocusUpId == progress) R.id.pov_player_info else focused.nextFocusUpId
                view.findViewById<View>(target).requestFocus()
                return true
            }
            if (event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN && focused?.id == progress) {
                view.findViewById<View>(R.id.pov_player_info).requestFocus()
                return true
            }
        }
        if (view.dispatchMediaKeyEvent(event)) {
            if (event.action == KeyEvent.ACTION_DOWN) controls.show()
            return true
        }
        val handled = super.dispatchKeyEvent(event)
        if (chrome != null && dpad && event.action == KeyEvent.ACTION_DOWN) chrome.remember(currentFocus)
        return handled
    }

    /**
     * The visible television transport. Select on the rail plays or pauses, left and right move the
     * playhead, up reaches the quick settings and down reaches the tabs.
     */
    private fun handleTvTransportKey(event: KeyEvent, chrome: CameoTvPlayerChrome): Boolean {
        if (!view.isControllerFullyVisible) return false
        val keyCode = event.keyCode
        val focused = currentFocus
        val down = event.action == KeyEvent.ACTION_DOWN
        if (!chrome.holdsTransport(focused)) {
            return down && keyCode == KeyEvent.KEYCODE_DPAD_UP && focused?.id in CameoTvPlayerChrome.quickIds && upNext.focus()
        }
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                // While the playhead is ahead of the picture, select belongs to the rail: it commits the seek.
                if (chrome.scrubbing) return false
                if (down && event.repeatCount == 0) {
                    Util.handlePlayPauseButtonAction(player)
                    controls.show()
                }
                return true
            }
            KeyEvent.KEYCODE_DPAD_UP -> {
                if (down && !upNext.focus()) chrome.focusQuick()
                return true
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (down) chrome.focusTabs()
                return true
            }
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (focused === chrome.bar && chrome.bar.isEnabled) {
                    // Holding the key covers more ground the longer it is held.
                    if (down) chrome.bar.setKeyTimeIncrement(when {
                        event.repeatCount > 40 -> 60_000L
                        event.repeatCount > 12 -> 30_000L
                        else -> 10_000L
                    })
                    return false
                }
                val current = player
                if (down && current != null) {
                    if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                        if (current.isCommandAvailable(Player.COMMAND_SEEK_BACK)) current.seekBack()
                    } else if (current.isCommandAvailable(Player.COMMAND_SEEK_FORWARD)) current.seekForward()
                }
                return true
            }
        }
        return false
    }

    private fun handleTvRevealKey(event: KeyEvent): Boolean {
        val keyCode = event.keyCode
        if (event.action == KeyEvent.ACTION_UP) return tvRevealKeys.remove(keyCode)
        if (event.action != KeyEvent.ACTION_DOWN) return false

        // Finish the hidden-controls gesture without moving focus or seeking again after the dock appears.
        if (event.repeatCount > 0) return keyCode in tvRevealKeys || !view.isControllerFullyVisible
        tvRevealKeys.remove(keyCode)
        if (view.isControllerFullyVisible) return false
        tvRevealKeys.add(keyCode)
        controls.show()
        focusPrimary()
        val current = player
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT ->
                if (current != null && current.isCommandAvailable(Player.COMMAND_SEEK_BACK)) current.seekBack()
            KeyEvent.KEYCODE_DPAD_RIGHT ->
                if (current != null && current.isCommandAvailable(Player.COMMAND_SEEK_FORWARD)) current.seekForward()
            KeyEvent.KEYCODE_DPAD_CENTER -> Util.handlePlayPauseButtonAction(current)
            KeyEvent.KEYCODE_DPAD_DOWN -> tvChrome?.focusTabs()
        }
        return true
    }

    private fun notifyPlayer(message: String, long: Boolean = false) {
        if (CameoDevice.isTelevision(this)) CameoTvNotices.show(this, message, long)
        else Toast.makeText(this, message, if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (upNext.hasFocus) {
            dismissUpNext(player)
            return
        }
        if (televisionTheme != null && controls.dismissFromRemote()) {
            timeline.clearPreview()
            return
        }
        browseWhilePlaying()
    }

    /**
     * Opens another title's page in Cameo (one of the films an actor is also in) while this video carries on in
     * the small player, the way Browse leaves the player.
     */
    private fun openTitleWhilePlaying(item: dev.pov.tv.data.MediaItemData) {
        if (isFinishing || leavingForBrowsing) return
        if (openingProfileId != CameoProfiles.activeId(this) ||
            !family.permits(openingProfileId, PlaybackIdentity(item.imdbId, item.type, item.title))) {
            notifyPlayer("This title is unavailable for this viewing profile.")
            return
        }
        leavingForBrowsing = true
        val request = Intent(this, MainActivity::class.java)
            .putExtra("open_title", org.json.JSONObject().put("imdbId", item.imdbId).put("type", item.type).put("title", item.title).toString())
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        InAppPlaybackSession.prepareVideoHandoff(view, toFullscreen = false, onCancelled = { leavingForBrowsing = false }) {
            if (!isDestroyed && !isFinishing) {
                startActivity(request)
                finish()
            }
        }
    }

    private fun browseWhilePlaying() {
        if (isFinishing || leavingForBrowsing) return
        leavingForBrowsing = true
        InAppPlaybackSession.prepareVideoHandoff(view, toFullscreen = false, onCancelled = { leavingForBrowsing = false }) {
            if (!isDestroyed && !isFinishing) finish()
        }
    }

    override fun onResume() {
        super.onResume()
        frameRateActive = !isInPictureInPictureMode
    }

    override fun onPause() {
        frameRateActive = false
        frameRate.clear()
        captionReplay.cancel()
        timeline.clearPreview()
        tvRevealKeys.clear()
        InAppPlaybackSession.cancelPreparingVideoHandoff(view)
        super.onPause()
    }

    @Suppress("DEPRECATION")
    override fun finish() {
        if (!isFinishing && player != null) {
            if (InAppPlaybackSession.error is VideoCompatibilityException) InAppPlaybackSession.stop()
            else InAppPlaybackSession.rememberPausedVideoForHandoff()
        }
        super.finish()
        activeDialog?.dismiss()
        // SurfaceView video and an Activity slide/scale animation do not compose smoothly on older TVs.
        overridePendingTransition(0, 0)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        captionReplay.cancel()
        if (player != null) InAppPlaybackSession.saveState(outState)
        outState.putString(CameoProfiles.PLAYBACK_EXTRA, openingProfileId)
        super.onSaveInstanceState(outState)
    }

    override fun onStop() {
        stopped = true
        if (CameoSpatial.active) CameoSpatial.playerOnScreen(false)
        sceneDialog?.dismiss()
        sceneDialog = null
        opening.stopWatching()
        closeCastDiscovery()
        healthHandler.removeCallbacks(healthCheck)
        health.reset()
        rememberSteadyDelivery()
        delivery.reset()
        controls.stop()
        val dialog = activeDialog
        activeDialog = null
        activeOptionDismiss = null
        activeOptionKeys = emptyList()
        activeTrackType = null
        activeTrackChoices = emptyList()
        activeTracksLoading = false
        optionOpenerId = null
        optionAnchor = null
        timeline.clearPreview()
        upNext.hide()
        dialog?.dismiss()
        InAppPlaybackSession.removeListener(sessionListener)
        InAppPlaybackSession.detachPlayerView(view)
        super.onStop()
    }

    override fun onDestroy() {
        closeCastDiscovery()
        subtitleWorker.shutdownNow()
        recommendationWorker.shutdownNow()
        healthHandler.removeCallbacks(healthCheck)
        controls.release()
        tvChrome?.release()
        insight?.release()
        frameRate.clear()
        captionReplay.cancel()
        opening.release()
        timeline.release()
        InAppPlaybackSession.removeListener(sessionListener)
        super.onDestroy()
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    companion object {
        private val dismissedUpNext = java.util.WeakHashMap<Player, Boolean>()
        private const val SUBTITLE_DOCUMENT = 910
        fun openCurrent(context: Context): Boolean {
            val profile = CameoProfiles.activeId(context)
            if (InAppPlaybackSession.profileId != profile ||
                !CameoKidsMode(context).permits(profile, InAppPlaybackSession.currentIdentity)) return false
            val intent = InAppPlaybackSession.currentIntent(context) ?: return false
            if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            @Suppress("DEPRECATION")
            if (context is Activity) context.overridePendingTransition(0, 0)
            return true
        }
    }
}


/** How far the video steps back while the credits roll beside Up Next. */
private const val CREDITS_SCALE = .46f
