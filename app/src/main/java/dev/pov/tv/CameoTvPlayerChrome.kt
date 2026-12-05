package dev.pov.tv

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.media3.common.Player
import androidx.media3.ui.DefaultTimeBar
import androidx.media3.ui.PlayerView
import androidx.media3.ui.TimeBar
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Television playback chrome: the title over one full-width glass rail, round quick settings at its
 * trailing end and capsule tabs beneath. The remote rests on the rail, which is also play and pause.
 */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
internal class CameoTvPlayerChrome(private val playerView: PlayerView) : TimeBar.OnScrubListener {
    companion object {
        val PROGRESS = androidx.media3.ui.R.id.exo_progress
        val quickIds = listOf(R.id.cameo_player_replay, R.id.cameo_player_speed, R.id.pov_subtitles, R.id.pov_audio, R.id.pov_browse)
        val tabIds = listOf(R.id.pov_player_info, R.id.cameo_player_insight, R.id.pov_player_episodes, R.id.pov_player_chapters,
            R.id.pov_player_scenes, R.id.pov_player_options, R.id.pov_skip_chapter)

        /** Inter is the closest bundled face to the reference system type. */
        fun typeface(context: Context, requested: Int): Typeface {
            val weight = CameoTvTextStyle.weight(requested)
            return synchronized(faces) { faces.getOrPut(weight) {
                runCatching {
                    Typeface.Builder(context.assets, "fonts/Inter-Variable.ttf")
                        .setFontVariationSettings("'wght' $weight").setWeight(weight).build()
                }.getOrNull() ?: Typeface.create("sans-serif", if (weight >= 600) Typeface.BOLD else Typeface.NORMAL)
            } }
        }
        private val faces = HashMap<Int, Typeface>()

        fun contentInk(): ColorStateList = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_focused, android.R.attr.state_window_focused),
                intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
            intArrayOf(CameoTvLiquidGlass.LIT_INK, 0x80FFFFFF.toInt(), CameoTvLiquidGlass.INK),
        )

        fun clock(milliseconds: Long): String {
            val seconds = (milliseconds.coerceAtLeast(0L) + 500L) / 1000L
            return if (seconds >= 3600) String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
            else String.format(Locale.ROOT, "%02d:%02d", seconds / 60, seconds % 60)
        }
    }

    private val context = playerView.context
    private val density = context.resources.displayMetrics.density
    private val mode = CameoTvLiquidGlass.mode(context)
    private val motion get() = CameoTvGlassPreferences.motionEnabled(context)
    private val focusEasing = PathInterpolator(.2f, .9f, .25f, 1f)
    private val strip = playerView.findViewById<LinearLayout>(R.id.pov_bottom_scrim)
    val bar: DefaultTimeBar = playerView.findViewById(PROGRESS)
    private val title = playerView.findViewById<TextView>(R.id.pov_playback_title)
    private val detail = playerView.findViewById<TextView>(R.id.cameo_player_context)
    private val position = playerView.findViewById<TextView>(androidx.media3.ui.R.id.exo_position)
    private val remaining = playerView.findViewById<TextView>(R.id.cameo_player_remaining)
    private var timeShadow = 0
    private val times = playerView.findViewById<View>(R.id.cameo_player_tv_times)
    private val track = CameoTvScrubberTrack(density, mode)
    private val pauseGlyph = PauseGlyph(density)
    private var lastQuick = R.id.pov_subtitles
    private var lastTab = R.id.pov_player_info
    private var paused = false
    private var scrubPosition = 0L
    private var settledPosition = -1L
    private var settleUntil = 0L
    private var shownRemaining = ""
    private val endClock = android.text.format.DateFormat.getTimeFormat(context)

    /** True while the remote or a finger is moving the playhead ahead of the picture. */
    var scrubbing = false
        private set

    private val fitTrack = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
        track.setBounds(0, 0, bar.width, bar.height)
        placePosition()
    }
    private val positionWatcher = object : TextWatcher {
        override fun beforeTextChanged(text: CharSequence?, start: Int, count: Int, after: Int) = Unit
        override fun onTextChanged(text: CharSequence?, start: Int, before: Int, count: Int) = Unit
        override fun afterTextChanged(text: Editable?) = refresh()
    }

    init {
        strip.background = CameoTvPlayerShade(mode)
        val shadow = if (mode == CameoTvLiquidGlass.Mode.CONTRAST) 0xE6000000.toInt() else 0x8C000000.toInt()
        title.typeface = typeface(context, 700)
        title.letterSpacing = -.012f
        title.setShadowLayer(dp(7).toFloat(), 0f, dp(1).toFloat(), shadow)
        detail.typeface = typeface(context, 500)
        detail.setShadowLayer(dp(5).toFloat(), 0f, dp(1).toFloat(), shadow)
        // The kit's time labels: 23 point Bold on a 30 point line, white.
        val timeSize = 23f * context.resources.displayMetrics.widthPixels / 1920f
        for (time in listOf(position, remaining)) {
            time.typeface = typeface(context, 700)
            time.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, CameoTvTextStyle.size(timeSize))
            time.setShadowLayer(dp(4).toFloat(), 0f, dp(1).toFloat(), shadow)
        }
        timeShadow = shadow
        position.compoundDrawablePadding = dp(5)
        playerView.findViewById<View>(R.id.pov_buffering_status)?.let { status ->
            status.background = CameoTvLiquidGlass(density, mode, animated = false)
            status.setPaddingRelative(dp(11), 0, dp(13), 0)
        }
        for (id in quickIds) {
            val button = playerView.findViewById<ImageView>(id)
            // The kit's transport button: a light glyph alone, and under focus a white disc with a black glyph.
            button.background = kitPlate(oval = true)
            button.scaleType = ImageView.ScaleType.FIT_CENTER
            button.setPaddingRelative(dp(9), dp(9), dp(9), dp(9))
            button.imageTintList = kitInk()
            prepare(button, 1.14f)
        }
        for (id in tabIds) {
            val tab = playerView.findViewById<Button>(id)
            // The kit's player tab: a 29 point Bold label (#EBEBEB) with no plate at rest; under focus a light
            // plate with 12 point corners and black type, growing from 204 to 214 points.
            tab.background = kitPlate(oval = false)
            tab.backgroundTintList = null
            tab.typeface = typeface(context, 700)
            tab.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, CameoTvTextStyle.size(29f * context.resources.displayMetrics.widthPixels / 1920f))
            tab.isAllCaps = false
            tab.setTextColor(kitInk())
            tab.minWidth = 0
            tab.minimumWidth = 0
            tab.minHeight = 0
            tab.minimumHeight = 0
            tab.includeFontPadding = false
            tab.setSingleLine(true)
            tab.setPaddingRelative(dp(15), 0, dp(15), 0)
            prepare(tab, 214f / 204f)
        }
        bar.setKeyTimeIncrement(10_000L)
        bar.defaultFocusHighlightEnabled = false
        bar.isFocusableInTouchMode = true
        bar.overlay.add(track)
        bar.addOnLayoutChangeListener(fitTrack)
        bar.addListener(this)
        bar.setOnFocusChangeListener { _, focused -> track.setFocused(focused, motion) }
        position.addTextChangedListener(positionWatcher)
        linkFocus()
    }

    private fun kitInk() = android.content.res.ColorStateList(
        arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()), intArrayOf(CameoTvKit.INK, CameoTvKit.PLAYER_TEXT))

    private fun kitPlate(oval: Boolean) = android.graphics.drawable.StateListDrawable().apply {
        fun plate(color: Int) = android.graphics.drawable.GradientDrawable().apply {
            if (oval) shape = android.graphics.drawable.GradientDrawable.OVAL else cornerRadius = dp(6).toFloat()
            setColor(color)
        }
        addState(intArrayOf(android.R.attr.state_focused), plate(if (oval) 0xFFFFFFFF.toInt() else CameoTvKit.PLATE_PLAYER))
        if (!oval) addState(intArrayOf(android.R.attr.state_selected), plate(0x80828282.toInt()))
        addState(intArrayOf(), plate(0))
    }

    private fun prepare(control: View, lift: Float) {
        control.isFocusable = true
        control.isFocusableInTouchMode = true
        control.defaultFocusHighlightEnabled = false
        control.stateListAnimator = null
        control.foreground = null
        control.elevation = dp(7).toFloat()
        control.setOnFocusChangeListener { view, focused ->
            val scale = if (focused) lift else 1f
            view.animate().cancel()
            if (motion && view.isLaidOut) {
                view.animate().scaleX(scale).scaleY(scale).setDuration(if (focused) 210L else 170L)
                    .setInterpolator(focusEasing).start()
            } else {
                view.scaleX = scale
                view.scaleY = scale
            }
        }
    }

    /** The show or film in large type, with the episode or cast route as a quiet line above it. */
    fun setTitle(heading: String, context: String) {
        if (title.text.toString() != heading) title.text = heading
        if (detail.text.toString() != context) detail.text = context
        val visibility = if (context.isBlank()) View.GONE else View.VISIBLE
        if (detail.visibility != visibility) detail.visibility = visibility
    }

    /** Moves the rail and both clocks to the player, or to the remote while it is scrubbing. */
    fun refresh(player: Player? = playerView.player) {
        val duration = player?.duration?.takeIf { it > 0L } ?: 0L
        val live = player?.currentPosition?.coerceAtLeast(0L) ?: 0L
        val now = SystemClock.uptimeMillis()
        // A committed seek can take a moment to reach the decoder. Hold the playhead where the remote left it.
        if (settledPosition >= 0L && (now >= settleUntil || abs(live - settledPosition) < 1_500L)) settledPosition = -1L
        val at = when {
            scrubbing -> scrubPosition
            settledPosition >= 0L -> settledPosition
            else -> live
        }.let { if (duration > 0L) it.coerceIn(0L, duration) else it }
        track.fraction = if (duration > 0L) at.toFloat() / duration else 0f
        track.buffered = if (duration > 0L) (player?.bufferedPosition ?: 0L).toFloat() / duration else 0f
        val left = if (duration > 0L) "-" + clock(duration - at) else ""
        // As on tvOS: when the film or episode will finish, quietly ahead of the time left. Speed shortens it.
        val speed = player?.playbackParameters?.speed?.takeIf { it > 0f } ?: 1f
        val ends = if (duration > 0L && player?.isCurrentMediaItemLive != true)
            "Ends at " + endClock.format(java.util.Date(System.currentTimeMillis() + ((duration - at) / speed).toLong())) else ""
        val label = if (ends.isEmpty()) left else "$ends   $left"
        if (label != shownRemaining) {
            shownRemaining = label
            // "Ends at" is the kit's unfocused time label: the same type at half strength.
            remaining.text = if (ends.isEmpty()) left else android.text.SpannableString(label).apply {
                setSpan(android.text.style.ForegroundColorSpan(CameoTvKit.TEXT_SECONDARY), 0, ends.length, 0)
            }
        }
        // Until a stream can seek, the picture holds the remote. Hand it to the rail as soon as the rail can take it.
        if (bar.isEnabled && playerView.isFocused && playerView.isControllerFullyVisible) bar.requestFocus()
        val nowPaused = player != null && !player.playWhenReady &&
            player.playbackState != Player.STATE_IDLE && player.playbackState != Player.STATE_ENDED
        if (nowPaused != paused) {
            paused = nowPaused
            position.setCompoundDrawablesRelativeWithIntrinsicBounds(null, null, if (paused) pauseGlyph else null, null)
            position.contentDescription = if (paused) "Paused at ${position.text}" else null
        }
        placePosition()
    }

    private fun placePosition() {
        val row = times.width
        if (row <= 0) return
        val text = position.text
        val digits = position.paint.measureText(text, 0, text.length)
        val glyph = if (paused) pauseGlyph.intrinsicWidth + position.compoundDrawablePadding else 0
        val other = remaining.text.let { remaining.paint.measureText(it, 0, it.length) }
        val last = (row - other - dp(16) - digits - glyph).coerceAtLeast(0f)
        position.translationX = (track.headX() - digits / 2f - position.paddingLeft).coerceIn(0f, last)
    }

    /** Remote routes between the three rows. A row remembers the control the viewer used last. */
    fun linkFocus() {
        val quick = shown(quickIds)
        val tabs = shown(tabIds)
        quick.forEachIndexed { index, view ->
            view.nextFocusLeftId = quick[(index - 1).coerceAtLeast(0)].id
            view.nextFocusRightId = quick[(index + 1).coerceAtMost(quick.lastIndex)].id
            view.nextFocusUpId = view.id
            view.nextFocusDownId = PROGRESS
        }
        tabs.forEachIndexed { index, view ->
            view.nextFocusLeftId = tabs[(index - 1).coerceAtLeast(0)].id
            view.nextFocusRightId = tabs[(index + 1).coerceAtMost(tabs.lastIndex)].id
            view.nextFocusUpId = PROGRESS
            view.nextFocusDownId = view.id
        }
        bar.nextFocusUpId = (quick.firstOrNull { it.id == lastQuick } ?: quick.firstOrNull())?.id ?: PROGRESS
        bar.nextFocusDownId = (tabs.firstOrNull { it.id == lastTab } ?: tabs.firstOrNull())?.id ?: PROGRESS
        bar.nextFocusLeftId = PROGRESS
        bar.nextFocusRightId = PROGRESS
    }

    private fun shown(ids: List<Int>) = ids.map { playerView.findViewById<View>(it) }.filter { it.visibility == View.VISIBLE }

    /** The rail takes the remote. Before a stream can seek, the picture itself holds focus and still plays or pauses. */
    fun focusTransport(): Boolean {
        if (bar.requestFocus()) return true
        // The player view offers focus to its children first, which would land on a quick setting.
        val previous = playerView.descendantFocusability
        playerView.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        val taken = playerView.requestFocus()
        playerView.descendantFocusability = previous
        return taken
    }

    /** Records where the remote went within a row, so returning to that row lands on the same control. */
    fun remember(focused: View?) {
        val id = focused?.id ?: return
        if (id in quickIds) lastQuick = id
        else if (id in tabIds && id != R.id.pov_skip_chapter) lastTab = id
    }

    fun focusQuick(): Boolean {
        linkFocus()
        return playerView.findViewById<View>(bar.nextFocusUpId)?.takeIf { it !== bar }?.requestFocus() == true
    }

    fun focusTabs(): Boolean {
        linkFocus()
        return playerView.findViewById<View>(bar.nextFocusDownId)?.takeIf { it !== bar }?.requestFocus() == true
    }

    /** True when select should play or pause: the rail or the bare picture has the remote. */
    fun holdsTransport(focused: View?): Boolean = focused == null || focused === bar || focused === playerView

    /**
     * The kit's label while the viewer scrubs: the time on a white plate with 6 point corners (88 by 36 points
     * around the 68 by 30 point digits), black digits.
     */
    private fun showScrubPlate(show: Boolean) {
        if (show == (position.background != null)) return
        val unit = position.resources.displayMetrics.widthPixels / 1920f
        if (show) {
            position.background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0xFFFFFFFF.toInt()); cornerRadius = 6f * unit
            }
            position.setPadding((10f * unit).toInt(), (3f * unit).toInt(), (10f * unit).toInt(), (3f * unit).toInt())
            position.setTextColor(0xFF000000.toInt())
            position.setShadowLayer(0f, 0f, 0f, 0)
        } else {
            position.background = null
            position.setPadding(0, 0, 0, 0)
            position.setTextColor(0xFFFFFFFF.toInt())
            position.setShadowLayer(dp(4).toFloat(), 0f, dp(1).toFloat(), timeShadow)
        }
    }

    override fun onScrubStart(timeBar: TimeBar, position: Long) {
        scrubbing = true
        showScrubPlate(true)
        settledPosition = -1L
        scrubPosition = position
        refresh()
    }

    override fun onScrubMove(timeBar: TimeBar, position: Long) {
        scrubPosition = position
        refresh()
    }

    override fun onScrubStop(timeBar: TimeBar, position: Long, canceled: Boolean) {
        scrubbing = false
        showScrubPlate(false)
        if (!canceled) {
            settledPosition = position
            settleUntil = SystemClock.uptimeMillis() + 1_500L
        }
        refresh()
    }

    fun release() {
        bar.removeListener(this)
        bar.removeOnLayoutChangeListener(fitTrack)
        bar.overlay.remove(track)
        bar.onFocusChangeListener = null
        position.removeTextChangedListener(positionWatcher)
    }

    private fun dp(value: Int) = (value * density).roundToInt()

    /** A ringed pause mark beside the elapsed time, the only on-screen sign that playback is held. */
    private class PauseGlyph(density: Float) : Drawable() {
        private val size = (13f * density).roundToInt()
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = density * 1.2f
            color = 0xFFFFFFFF.toInt()
        }
        private val bars = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
        override fun getIntrinsicWidth() = size
        override fun getIntrinsicHeight() = size
        override fun draw(canvas: Canvas) {
            val centreX = bounds.exactCenterX()
            val centreY = bounds.exactCenterY()
            val radius = bounds.width() / 2f - ring.strokeWidth / 2f
            canvas.drawCircle(centreX, centreY, radius, ring)
            val half = radius * .42f
            val width = radius * .26f
            val gap = radius * .17f
            canvas.drawRoundRect(centreX - gap - width, centreY - half, centreX - gap, centreY + half, width / 3f, width / 3f, bars)
            canvas.drawRoundRect(centreX + gap, centreY - half, centreX + gap + width, centreY + half, width / 3f, width / 3f, bars)
        }
        override fun setAlpha(alpha: Int) { ring.alpha = alpha; bars.alpha = alpha }
        override fun setColorFilter(colorFilter: ColorFilter?) = Unit
        @Suppress("DEPRECATION") override fun getOpacity() = PixelFormat.TRANSLUCENT
    }
}
