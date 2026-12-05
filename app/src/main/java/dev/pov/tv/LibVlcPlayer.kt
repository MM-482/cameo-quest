package dev.pov.tv

import android.content.ContentResolver
import android.os.Looper
import android.os.Handler
import android.os.SystemClock
import android.view.Surface
import android.view.SurfaceView
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.TrackGroup
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

internal data class VlcTrack(val id: Int, val type: Int, val format: Format, val selected: Boolean)
internal enum class VlcEvent {
    OPENING, BUFFERING, READY, PAUSED, STOPPED, ENDED, ERROR, CHANGED,
    FIRST_FRAME, FOCUS_LOSS, OUTPUT_READY, OUTPUT_LOST,
}

internal class VlcDocumentOpenException(errorCode: Int) : PlaybackException(
    "Cameo couldn't open this file. Check that it is still available, or select it again in Library.",
    null,
    errorCode,
)

/** Small seam for testing control/state/surface handoffs without loading a native library. */
internal interface VlcPlaybackDriver {
    var listener: ((VlcEvent) -> Unit)?
    val position: Long
    val duration: Long
    val seekable: Boolean
    val buffering: Boolean
    val videoSize: VideoSize
    val renderedFrames: Long get() = 0L
    val actuallyPlaying: Boolean get() = false
    val surfacesAttached: Boolean get() = false
    val surfacesReady: Boolean
    val retainsVideoOutput: Boolean get() = false
    fun retainedVideoSurface(view: SurfaceView): Surface? = null
    val videoFrameRate: Float? get() = null
    val nativeVideoTrack: Int get() = -1
    /** The playing video's codec as VLC names it (for example "av01" or "hevc"), or null before it is known. */
    val nativeVideoCodec: String? get() = null
    val nativeVoutCount: Int get() = 0
    val rendererSupported: Boolean get() = false
    val remoteOutputName: String? get() = null
    fun discoverRenderers(update: (VlcRendererSnapshot) -> Unit, failure: (String) -> Unit): VlcRendererScan? = null
    fun selectRenderer(id: String): Boolean = false
    fun disconnectRenderer(): Boolean = false
    fun tracks(): List<VlcTrack>
    fun open(item: MediaItem, subtitleLanguage: String)
    fun play()
    fun pause()
    fun stop()
    fun seekTo(position: Long)
    fun setVolume(volume: Float) {}
    fun setPlaybackSpeed(speed: Float): Boolean = false
    fun setSoundOptions(options: CameoSoundOptions): Boolean = false
    val subtitleDelayMicros: Long get() = 0L
    fun setSubtitleDelayMicros(delay: Long): Boolean = false
    fun restoreSubtitleDelayMicros(delay: Long): Boolean = setSubtitleDelayMicros(delay)
    fun chapters(): List<PlaybackChapter> = emptyList()
    fun selectChapter(index: Int): Boolean = false
    fun playbackDetails(): NativePlaybackDetails? = null
    fun selectTrack(type: Int, id: Int): Boolean
    fun selectAutomatic(type: Int, language: String)
    fun attach(view: SurfaceView)
    fun detach()
    fun addSubtitle(uri: android.net.Uri): Boolean
    fun release()
}

/**
 * LibVLC behind the same Media3 Player contract used by POV's UI and MediaSession.
 * Decoding and rendering are VLC's; this adapter exposes only operations it implements.
 */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
internal class LibVlcPlayer(
    private val driver: VlcPlaybackDriver,
    private val subtitleLanguage: String,
) : SimpleBasePlayer(Looper.getMainLooper()) {
    private var item: MediaItem? = null
    private var requestedPlay = false
    private var prepared = false
    private var mediaOpened = false
    private var status = Player.STATE_IDLE
    private var failure: PlaybackException? = null
    private var parameters = TrackSelectionParameters.Builder().setPreferredTextLanguage(subtitleLanguage).build()
    private var pendingSeek: Long? = null
    private var output: Any? = null
    private var closed = false
    private var firstFrame = false
    private var normalVolume = 1f
    private var speed = PlaybackParameters.DEFAULT
    private var pendingSubtitleRestore: Long? = null
    private var outputReady = false
    private var localFrameBaseline = 0L
    private var renderedFrameAnnounced = false
    private var pauseInFlight = false
    private var playInFlight = false
    private var firstPlayIssued = false
    private var pauseAcknowledged = false
    private var resumeAfterPauseAck = false
    private var settlingSeek: Long? = null
    private var seekFrameBaseline = 0L
    private val handler = Handler(Looper.getMainLooper())
    private var handoffFrameBaseline: Long? = null
    private var handoffChecks = 0
    private val recoverHandoffPicture = object : Runnable {
        override fun run() {
            val baseline = handoffFrameBaseline ?: return
            val frames = driver.renderedFrames
            // The old output can still show a frame or two after the switch, so one stray picture is not proof.
            if (!canRecoverHandoff() || frames >= baseline + HANDOFF_PICTURES || frames in 1 until baseline) {
                handoffFrameBaseline = null
                return
            }
            // The re-enabled video track can take a moment to reappear; keep looking for a short while.
            if (!driver.surfacesReady || driver.nativeVideoTrack < 0 || driver.buffering) {
                if (++handoffChecks < HANDOFF_CHECKS) handler.postDelayed(this, HANDOFF_RECHECK_MS) else handoffFrameBaseline = null
                return
            }
            handoffFrameBaseline = null
            // AWindow detachment disables the video track, and the restarted decoder shows nothing until the
            // stream's next keyframe, which can be many seconds away. An accurate seek to the current time
            // makes VLC decode from the keyframe before it instead.
            val position = driver.position
            if (position in 1 until driver.duration) driver.seekTo(position)
        }
    }
    private val speedGuard = SpeedSubtitleGuard()
    /** The native subtitle track the guard switched off, restored when the speed returns to normal. */
    private var speedPausedText: Int? = null
    private var speedGuardChecking = false
    private var speedGuardOff = false
    private var speedNotice: Boolean? = null
    private val speedWatch = object : Runnable {
        override fun run() {
            if (closed || speed.speed <= 1f || speedGuardOff) { speedGuard.reset(); return }
            handler.postDelayed(this, SPEED_WATCH_MS)
            if (!prepared || failure != null || status != Player.STATE_READY || !requestedPlay || !driver.actuallyPlaying ||
                driver.buffering || handoffFrameBaseline != null || settlingSeek != null || pendingSeek != null ||
                remoteOutputName != null) {
                speedGuard.reset()
                return
            }
            val expected = (driver.videoFrameRate ?: 24f).coerceIn(10f, 120f) * speed.speed
            val starved = speedGuard.sample(SystemClock.elapsedRealtime(), driver.renderedFrames, expected)
            val paused = speedPausedText
            if (paused == null) {
                if (!starved) return
                val text = driver.tracks().firstOrNull { it.type == C.TRACK_TYPE_TEXT && it.selected } ?: return
                speedPausedText = text.id
                driver.selectTrack(C.TRACK_TYPE_TEXT, -1)
                speedGuard.reset()
                speedGuardChecking = true
                speedNotice = true
                invalidateState()
            } else if (speedGuardChecking && starved) {
                // Still starved without subtitles, so they were not the cause: bring them back and stop watching.
                restoreSpeedSubtitles(notify = false)
                speedGuardOff = true
            } else if (speedGuard.healthySamples >= 2) speedGuardChecking = false
        }
    }

    /** True once when the guard paused subtitles, false once when they came back; the full-screen player shows a notice. */
    internal fun takeSpeedSubtitleNotice(): Boolean? = speedNotice.also { speedNotice = null }
    internal val subtitlesPausedForSpeed: Boolean get() = speedPausedText != null

    private fun restoreSpeedSubtitles(notify: Boolean) {
        val id = speedPausedText ?: return
        speedPausedText = null
        speedGuardChecking = false
        driver.selectTrack(C.TRACK_TYPE_TEXT, id)
        if (notify) speedNotice = false
        invalidateState()
    }

    private fun clearSpeedGuard() {
        handler.removeCallbacks(speedWatch)
        speedGuard.reset()
        speedPausedText = null
        speedGuardChecking = false
        speedGuardOff = false
        speedNotice = null
    }

    private var readinessDeadline = 0L
    private val readinessCheck = object : Runnable {
        override fun run() {
            if (closed || !prepared || failure != null) return
            reconcileOutput()
            invalidateState()
            // Only poll initial output/resume acknowledgement, never issue repeated Play.
            // Later native events still reconcile if a slow source exceeds this polling window.
            if (!readyForUse() && SystemClock.elapsedRealtime() < readinessDeadline) handler.postDelayed(this, 50)
        }
    }
    internal val renderedOutputFrames: Long get() = driver.renderedFrames
    internal fun drawsOn(view: SurfaceView?): Boolean = !closed && view != null && output === view
    internal val nativeIsPlaying: Boolean get() = driver.actuallyPlaying
    internal val startupOutputReady: Boolean get() = outputReady
    internal val nativePausePending: Boolean get() = pauseInFlight
    internal val nativePlayPending: Boolean get() = playInFlight
    internal val startupSeekPending: Boolean get() = pendingSeek != null || settlingSeek != null
    internal val nativeSurfacesAttached: Boolean get() = driver.surfacesAttached
    internal val nativeSurfacesReady: Boolean get() = driver.surfacesReady
    internal val retainsVideoOutput: Boolean get() = driver.retainsVideoOutput
    internal fun retainedVideoSurface(view: SurfaceView): Surface? =
        if (!closed && output === view) driver.retainedVideoSurface(view) else null
    internal val videoFrameRate: Float? get() = if (closed) null else driver.videoFrameRate
    internal val nativeVideoTrack: Int get() = driver.nativeVideoTrack
    internal val videoCodec: String? get() = driver.nativeVideoCodec
    internal val nativeVoutCount: Int get() = driver.nativeVoutCount
    internal val rendererSupported: Boolean get() = !closed && driver.rendererSupported
    internal val remoteOutputName: String? get() = driver.remoteOutputName
    internal fun discoverRenderers(update: (VlcRendererSnapshot) -> Unit, failure: (String) -> Unit): VlcRendererScan? =
        if (closed) null else driver.discoverRenderers(update, failure)
    internal fun selectRenderer(id: String): Boolean {
        if (closed || !prepared || !driver.selectRenderer(id)) return false
        cancelHandoffRecovery()
        if (failure == null && status == Player.STATE_BUFFERING && !firstPlayIssued) requestNativePlay()
        // This acknowledges the route request, never proof of receiver pictures.
        reconcileOutput(); invalidateState()
        return true
    }
    internal fun disconnectRenderer(): Boolean {
        if (closed || !driver.disconnectRenderer()) return false
        localFrameBaseline = driver.renderedFrames
        outputReady = false; renderedFrameAnnounced = false
        reconcileOutput(); scheduleReadiness(); invalidateState()
        return true
    }

    init { driver.listener = ::onDriverEvent }

    override fun getState(): State {
        val commands = Player.Commands.Builder().addAll(
            Player.COMMAND_PLAY_PAUSE, Player.COMMAND_PREPARE, Player.COMMAND_STOP,
            Player.COMMAND_RELEASE, Player.COMMAND_SET_MEDIA_ITEM,
            Player.COMMAND_GET_CURRENT_MEDIA_ITEM, Player.COMMAND_GET_TIMELINE,
            Player.COMMAND_GET_METADATA, Player.COMMAND_GET_TRACKS,
            Player.COMMAND_GET_VOLUME, Player.COMMAND_SET_VOLUME,
            Player.COMMAND_SET_SPEED_AND_PITCH,
            Player.COMMAND_SET_TRACK_SELECTION_PARAMETERS, Player.COMMAND_SET_VIDEO_SURFACE,
        ).addIf(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM, driver.seekable)
            .addIf(Player.COMMAND_SEEK_TO_DEFAULT_POSITION, driver.seekable)
            .addIf(Player.COMMAND_SEEK_BACK, driver.seekable)
            .addIf(Player.COMMAND_SEEK_FORWARD, driver.seekable).build()
        val playlist = item?.let {
            listOf(MediaItemData.Builder("pov-vlc-item").setMediaItem(it)
                .setMediaMetadata(it.mediaMetadata).setTracks(media3Tracks())
                .setDurationUs(if (driver.duration > 0) driver.duration * 1000 else C.TIME_UNSET)
                .setIsSeekable(driver.seekable).build())
        } ?: emptyList()
        return State.Builder().setAvailableCommands(commands).setPlaylist(playlist)
            .setPlayWhenReady(requestedPlay, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setPlaybackState(if (item == null) Player.STATE_IDLE else status)
            .setPlayerError(failure).setIsLoading(status == Player.STATE_BUFFERING)
            .setSeekBackIncrementMs(10_000).setSeekForwardIncrementMs(10_000)
            .setTrackSelectionParameters(parameters).setVideoSize(driver.videoSize)
            .setVolume(normalVolume)
            .setPlaybackParameters(speed)
            .setNewlyRenderedFirstFrame(firstFrame.also { firstFrame = false })
            .setContentPositionMs(PositionSupplier { pendingSeek ?: settlingSeek ?: driver.position.coerceAtLeast(0) })
            .setContentBufferedPositionMs(PositionSupplier { driver.position.coerceAtLeast(0) })
            .build()
    }

    override fun handleSetMediaItems(items: List<MediaItem>, startIndex: Int, startPositionMs: Long): ListenableFuture<*> {
        require(items.size == 1) { "VLC playback supports one active video" }
        item = items.single(); failure = null; prepared = false; status = Player.STATE_IDLE
        pendingSubtitleRestore = null
        clearSpeedGuard()
        resetPreparation()
        // A fresh open already starts at zero. Seeking back to zero on the first Playing
        // callback needlessly resets an adaptive demux while its clock is initializing.
        pendingSeek = startPositionMs.takeIf { it > 0 }
        openMedia(items.single())
        return done()
    }

    private fun openMedia(media: MediaItem): Boolean {
        firstPlayIssued = false
        mediaOpened = try {
            driver.open(media, subtitleLanguage)
            true
        } catch (error: VlcDocumentOpenException) {
            requestedPlay = false
            prepared = false
            status = Player.STATE_IDLE
            failure = error
            false
        }
        return mediaOpened
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        requestedPlay = playWhenReady && failure == null
        if (prepared && failure == null) {
            if (playWhenReady && status == Player.STATE_ENDED) {
                resetPreparation()
                val media = item ?: return done()
                if (!openMedia(media)) return done()
                pendingSeek = null; status = Player.STATE_BUFFERING
                scheduleReadiness()
            }
            if (playWhenReady) {
                applyEffectiveVolume()
                if (pauseInFlight) {
                    // Acknowledge the queued Pause before fulfilling a newer explicit Play.
                    resumeAfterPauseAck = true
                } else {
                    requestNativePlay()
                    updateStatus()
                }
            } else {
                cancelHandoffRecovery()
                resumeAfterPauseAck = false
                applyEffectiveVolume()
                // Pausing before the first picture can freeze VLC's preparation pipeline.
                // Decode the first frame silently, then pause exactly once and await its ack.
                if (readyForUse()) requestNativePause()
                updateStatus()
            }
        }
        return done()
    }

    override fun handlePrepare(): ListenableFuture<*> {
        val current = item ?: return done()
        resetPreparation()
        if ((!mediaOpened || failure != null || status == Player.STATE_ENDED) && !openMedia(current)) return done()
        failure = null; prepared = true; status = Player.STATE_BUFFERING
        applyEffectiveVolume()
        requestNativePlay()
        scheduleReadiness()
        return done()
    }

    override fun handleSetVolume(volume: Float): ListenableFuture<*> {
        normalVolume = volume.coerceIn(0f, 1f)
        applyEffectiveVolume()
        return done()
    }

    override fun handleSetPlaybackParameters(playbackParameters: PlaybackParameters): ListenableFuture<*> {
        // These are the same bounded speed choices exposed by Cameo desktop. Native VLC
        // time-stretch keeps pitch; a separate pitch control is intentionally not advertised.
        val requested = playbackParameters.speed.coerceIn(0.5f, 2f)
        if (driver.setPlaybackSpeed(requested)) speed = PlaybackParameters(requested)
        handler.removeCallbacks(speedWatch)
        speedGuard.reset()
        speedGuardOff = false
        if (speed.speed <= 1f) restoreSpeedSubtitles(notify = true)
        else handler.postDelayed(speedWatch, SPEED_SETTLE_MS)
        return done()
    }

    internal val subtitleDelayMicros: Long get() = driver.subtitleDelayMicros
    internal fun adjustSubtitleDelay(deltaMicros: Long): Boolean {
        if (closed || item == null) return false
        return driver.setSubtitleDelayMicros((driver.subtitleDelayMicros + deltaMicros).coerceIn(-60_000_000L, 60_000_000L))
    }
    internal fun resetSubtitleDelay(): Boolean = !closed && item != null && driver.setSubtitleDelayMicros(0L)
    internal fun restoreSubtitleDelay(micros: Long): Boolean {
        if (closed || item == null || micros !in -60_000_000L..60_000_000L) return false
        pendingSubtitleRestore = micros
        applyRestoredSubtitleDelay()
        return true // Accepted for restoration; native input/track creation may still be in flight.
    }
    private fun applyRestoredSubtitleDelay() {
        pendingSubtitleRestore?.let { if (driver.restoreSubtitleDelayMicros(it)) pendingSubtitleRestore = null }
    }
    internal fun chapters(): List<PlaybackChapter> = if (closed) emptyList() else driver.chapters()
    internal fun selectChapter(index: Int): Boolean {
        if (closed || !driver.selectChapter(index)) return false
        cancelHandoffRecovery()
        return true
    }
    internal fun playbackDetails(): NativePlaybackDetails? = if (closed) null else driver.playbackDetails()

    /** Apply native caption defaults to the same video while retaining pause, position and tracks. */
    internal fun reloadCaptionAppearance(): Boolean = prepared && failure == null && reopenInput(retry = false)

    /** Enhance Dialogue and Reduce Loud Sounds take effect on the playing audio at once. */
    internal fun setSoundOptions(options: CameoSoundOptions): Boolean = driver.setSoundOptions(options)

    internal fun retryCurrentInput(): Boolean = reopenInput(retry = true)

    private fun reopenInput(retry: Boolean): Boolean {
        val media = item ?: return false
        if (closed) return false
        val position = driver.position.coerceAtLeast(0L)
        val selected = driver.tracks().filter { it.selected }.map { it.type to it.id }
        val delay = driver.subtitleDelayMicros
        resetPreparation()
        pendingSeek = position.takeIf { it > 0L }
        status = Player.STATE_BUFFERING
        if (!openMedia(media)) {
            invalidateState()
            return false
        }
        failure = null
        prepared = true
        if (retry) requestedPlay = true
        selected.forEach { (type, id) -> driver.selectTrack(type, id) }
        parameters.disabledTrackTypes.forEach { type ->
            if (type == C.TRACK_TYPE_AUDIO || type == C.TRACK_TYPE_TEXT) driver.selectTrack(type, -1)
        }
        driver.setPlaybackSpeed(speed.speed)
        restoreSubtitleDelay(delay)
        applyEffectiveVolume()
        requestNativePlay()
        scheduleReadiness()
        invalidateState()
        return true
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        cancelHandoffRecovery()
        val target = positionMs.coerceAtLeast(0).let { if (driver.duration > 0) it.coerceAtMost(driver.duration) else it }
        if (status == Player.STATE_ENDED) {
            resetPreparation()
            val media = item ?: return done()
            if (!openMedia(media)) return done()
            pendingSeek = target.takeIf { it > 0 }; prepared = true; status = Player.STATE_BUFFERING
            applyEffectiveVolume(); requestNativePlay(); scheduleReadiness()
            return done()
        }
        if (!prepared || !driver.seekable) pendingSeek = target else { pendingSeek = null; driver.seekTo(target) }
        return done()
    }

    override fun handleSetTrackSelectionParameters(value: TrackSelectionParameters): ListenableFuture<*> {
        // A subtitle choice made while the guard holds them off is the viewer's; leave it alone until the next speed change.
        if (speedPausedText != null) {
            speedPausedText = null
            speedGuardChecking = false
            speedGuardOff = true
        }
        // Reject stale groups rather than selecting an unrelated native track after a stream change.
        val current = media3Tracks()
        for (type in listOf(C.TRACK_TYPE_AUDIO, C.TRACK_TYPE_TEXT)) {
            if (type in value.disabledTrackTypes) {
                driver.selectTrack(type, -1)
            } else {
                val override = value.overrides.values.firstOrNull { it.type == type }
                if (override != null) {
                    val group = current.groups.firstOrNull { it.mediaTrackGroup == override.mediaTrackGroup }
                    val index = override.trackIndices.firstOrNull()
                    if (group != null && index != null && index in 0 until group.length) {
                        val id = group.getTrackFormat(index).id?.substringAfterLast(':')?.toIntOrNull()
                        if (id != null && !driver.selectTrack(type, id)) return done()
                    } else return done()
                } else driver.selectAutomatic(type, if (type == C.TRACK_TYPE_TEXT)
                    value.preferredTextLanguages.firstOrNull() ?: subtitleLanguage
                else value.preferredAudioLanguages.firstOrNull().orEmpty())
            }
        }
        parameters = value
        return done()
    }

    override fun handleSetVideoOutput(videoOutput: Any): ListenableFuture<*> {
        require(videoOutput is SurfaceView) { "POV VLC requires a SurfaceView video output" }
        if (output !== videoOutput) {
            cancelHandoffRecovery()
            val watchForPicture = canRecoverHandoff() && supportsHandoffSeek()
            if (!driver.retainsVideoOutput) driver.detach()
            output = videoOutput
            if (watchForPicture) handoffFrameBaseline = driver.renderedFrames
            driver.attach(videoOutput)
            if (driver.retainsVideoOutput) handoffFrameBaseline = null
        }
        return done()
    }

    override fun handleClearVideoOutput(videoOutput: Any?): ListenableFuture<*> {
        // PlayerView switches the new target before clearing the old target.
        if (videoOutput == null || output === videoOutput) {
            cancelHandoffRecovery()
            driver.detach()
            output = null
        }
        return done()
    }

    override fun handleStop(): ListenableFuture<*> {
        resetPreparation()
        clearSpeedGuard()
        firstPlayIssued = false
        pendingSubtitleRestore = null
        if (item?.localConfiguration?.uri?.scheme == ContentResolver.SCHEME_CONTENT) mediaOpened = false
        requestedPlay = false; prepared = false; status = Player.STATE_IDLE; driver.stop()
        return done()
    }

    override fun handleRelease(): ListenableFuture<*> {
        handler.removeCallbacks(readinessCheck)
        cancelHandoffRecovery()
        clearSpeedGuard()
        closed = true; driver.listener = null; driver.detach(); output = null; driver.release()
        return done()
    }

    fun addSubtitle(uri: android.net.Uri): Boolean {
        if (closed || item == null) return false
        val added = driver.addSubtitle(uri)
        if (added) {
            item = item?.buildUpon()?.setSubtitleConfigurations(listOf(MediaItem.SubtitleConfiguration.Builder(uri).build()))?.build()
            parameters = parameters.buildUpon().clearOverridesOfType(C.TRACK_TYPE_TEXT)
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false).build()
            invalidateState()
        }
        return added
    }

    private fun onDriverEvent(event: VlcEvent) {
        if (event == VlcEvent.OUTPUT_LOST) {
            if (!closed && failure == null && driver.remoteOutputName == null) {
                (output as? SurfaceView)?.let { InAppPlaybackSession.vlcLocalOutputLost(this, it) }
            }
            return
        }
        if (closed || !prepared) return
        // Native pause/track events can arrive after an error; they cannot revive a failed session.
        if (failure != null && event != VlcEvent.ERROR) return
        if (event == VlcEvent.READY || event == VlcEvent.CHANGED) applyRestoredSubtitleDelay()
        when (event) {
            VlcEvent.OPENING -> Unit
            VlcEvent.READY -> { playInFlight = false; pauseAcknowledged = false }
            VlcEvent.BUFFERING -> Unit
            VlcEvent.PAUSED -> {
                cancelHandoffRecovery()
                val expectedPause = pauseInFlight
                pauseInFlight = false
                playInFlight = false
                pauseAcknowledged = true
                val resume = resumeAfterPauseAck && requestedPlay
                resumeAfterPauseAck = false
                if (resume) {
                    applyEffectiveVolume()
                    requestNativePlay() // One deferred explicit Play, never an unsolicited retry loop.
                } else if (requestedPlay && !expectedPause) {
                    // Native/system pause without a pending app command is an actual pause.
                    requestedPlay = false
                }
                applyEffectiveVolume()
            }
            VlcEvent.ENDED -> { status = Player.STATE_ENDED; playInFlight = false; handler.removeCallbacks(readinessCheck) }
            VlcEvent.ERROR -> {
                requestedPlay = false; status = Player.STATE_IDLE
                playInFlight = false
                handler.removeCallbacks(readinessCheck)
                failure = PlaybackException("VLC could not play this video", null, PlaybackException.ERROR_CODE_UNSPECIFIED)
            }
            VlcEvent.FOCUS_LOSS -> {
                cancelHandoffRecovery()
                requestedPlay = false; resumeAfterPauseAck = false
                playInFlight = false
                // Audio focus must be honored even before initial video output exists.
                requestNativePause()
            }
            VlcEvent.FIRST_FRAME -> {
                // Once this decoder has produced output, a borrowed target's Vout/layout
                // notification must also release that PlayerView's shutter on a handoff.
                // Initial preparation still requires displayed-picture statistics below.
                if (readyForUse()) firstFrame = true
            }
            VlcEvent.OUTPUT_READY -> {
                if (status == Player.STATE_BUFFERING && !firstPlayIssued) requestNativePlay()
                if (handoffFrameBaseline != null) {
                    handler.removeCallbacks(recoverHandoffPicture)
                    // Count pictures from the moment the new surfaces exist; the old output is gone by now.
                    handoffFrameBaseline = driver.renderedFrames
                    handoffChecks = 0
                    handler.postDelayed(recoverHandoffPicture, HANDOFF_FIRST_CHECK_MS)
                }
            }
            VlcEvent.STOPPED, VlcEvent.CHANGED, VlcEvent.OUTPUT_LOST -> Unit
        }
        if (failure == null && status != Player.STATE_ENDED) reconcileOutput()
        invalidateState()
    }

    private fun resetPreparation() {
        handler.removeCallbacks(readinessCheck)
        cancelHandoffRecovery()
        outputReady = false; renderedFrameAnnounced = false
        localFrameBaseline = 0L
        pauseInFlight = false; playInFlight = false; pauseAcknowledged = false; resumeAfterPauseAck = false
        settlingSeek = null; firstFrame = false
    }

    private fun scheduleReadiness() {
        readinessDeadline = SystemClock.elapsedRealtime() + 15_000
        handler.removeCallbacks(readinessCheck)
        handler.postDelayed(readinessCheck, 50)
    }

    private fun readyForUse() = outputReady && pendingSeek == null && settlingSeek == null

    private fun cancelHandoffRecovery() {
        handler.removeCallbacks(recoverHandoffPicture)
        handoffFrameBaseline = null
    }

    private fun canRecoverHandoff() = !closed && prepared && failure == null && status != Player.STATE_ENDED &&
        requestedPlay && readyForUse() && driver.actuallyPlaying && driver.seekable && remoteOutputName == null

    private fun supportsHandoffSeek(): Boolean {
        val configuration = item?.localConfiguration ?: return false
        val uri = configuration.uri
        return when (uri.scheme?.lowercase()) {
            ContentResolver.SCHEME_CONTENT, ContentResolver.SCHEME_FILE -> true
            // Debrid and torrent links are single files, and TorBox's have no file extension at all.
            // Adaptive manifests are left to restart on their own segment boundaries.
            "http", "https" -> configuration.mimeType !in adaptiveMimeTypes &&
                uri.path?.substringAfterLast('/')?.substringAfterLast('.', "")?.lowercase() !in adaptiveExtensions
            else -> false
        }
    }

    private fun hasNewPicture(frames: Long, baseline: Long) =
        frames > baseline || frames in 1 until baseline

    private fun applyEffectiveVolume() {
        val preparingPaused = prepared && !requestedPlay && !readyForUse()
        driver.setVolume(if (preparingPaused) 0f else normalVolume)
    }

    private fun requestNativePause() {
        if (pauseInFlight || pauseAcknowledged || !driver.actuallyPlaying) return
        pauseInFlight = true
        driver.pause()
    }

    private fun requestNativePlay() {
        if (playInFlight || driver.actuallyPlaying) return
        // Start a fresh local input with both VLC surfaces bound. Later Play
        // requests must remain usable through a fullscreen/mini-player handoff.
        if (!firstPlayIssued && !driver.surfacesReady && remoteOutputName == null) return
        pauseAcknowledged = false
        if (!firstPlayIssued) localFrameBaseline = driver.renderedFrames
        firstPlayIssued = true
        playInFlight = true
        driver.play()
    }

    private fun reconcileOutput() {
        if (closed || !prepared || failure != null || !firstPlayIssued) return
        val frames = driver.renderedFrames
        val remote = remoteOutputName != null
        if (!outputReady && (if (remote) driver.actuallyPlaying else
            hasNewPicture(frames, localFrameBaseline))) outputReady = true
        val target = pendingSeek
        if (outputReady && target != null && driver.seekable && driver.actuallyPlaying) {
            pendingSeek = null; settlingSeek = target; seekFrameBaseline = frames
            driver.seekTo(target)
            updateStatus()
            return
        }
        settlingSeek?.let { seek ->
            val newPicture = remote || hasNewPicture(frames, seekFrameBaseline)
            if (newPicture && kotlin.math.abs(driver.position - seek) <= 1_000) settlingSeek = null
        }
        if (readyForUse()) {
            if (!renderedFrameAnnounced && !remote) { renderedFrameAnnounced = true; firstFrame = true }
            handler.removeCallbacks(readinessCheck)
            if (!requestedPlay) requestNativePause()
        }
        updateStatus()
    }

    private fun updateStatus() {
        if (failure != null || status == Player.STATE_ENDED || !prepared) return
        status = when {
            !readyForUse() || pauseInFlight -> Player.STATE_BUFFERING
            requestedPlay && (!driver.actuallyPlaying || driver.buffering) -> Player.STATE_BUFFERING
            else -> Player.STATE_READY // Late Buffering must not undo an acknowledged paused READY.
        }
    }

    private fun media3Tracks(): Tracks = Tracks(buildList {
        // PlayerView covers the video when a track change reports no selected video.
        // VLC owns video selection, so expose its active track even though the menus
        // only let the user select audio and subtitles.
        val videoId = driver.nativeVideoTrack
        if (videoId >= 0) {
            val id = "vlc:${C.TRACK_TYPE_VIDEO}:$videoId"
            val format = Format.Builder().setId(id).setSampleMimeType("video/x-vlc").build()
            add(Tracks.Group(TrackGroup(id, format), false, intArrayOf(C.FORMAT_HANDLED), booleanArrayOf(true)))
        }
        driver.tracks().forEach { track ->
            val id = "vlc:${track.type}:${track.id}"
            val format = track.format.buildUpon().setId(id).build()
            add(Tracks.Group(TrackGroup(id, format), false, intArrayOf(C.FORMAT_HANDLED), booleanArrayOf(track.selected)))
        }
    })

    private fun done(): ListenableFuture<*> = Futures.immediateVoidFuture()

    private companion object {
        val adaptiveExtensions = setOf("m3u8", "m3u", "mpd", "ism", "isml")
        val adaptiveMimeTypes = setOf(androidx.media3.common.MimeTypes.APPLICATION_M3U8,
            androidx.media3.common.MimeTypes.APPLICATION_MPD, androidx.media3.common.MimeTypes.APPLICATION_SS)
        const val HANDOFF_FIRST_CHECK_MS = 550L
        const val HANDOFF_RECHECK_MS = 150L
        const val HANDOFF_CHECKS = 10
        const val HANDOFF_PICTURES = 3
        const val SPEED_SETTLE_MS = 1_500L
        const val SPEED_WATCH_MS = 1_000L
    }
}
