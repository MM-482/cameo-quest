package dev.pov.tv

import android.content.BroadcastReceiver
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.res.AssetFileDescriptor
import android.graphics.PixelFormat
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Surface
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.VideoSize
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.interfaces.IMedia
import org.videolan.libvlc.interfaces.IVLCVout
import java.io.FileNotFoundException
import java.io.IOException
import java.util.Locale

/** Native ownership stays with the session, never with either borrowing Activity. */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
internal class NativeVlcDriver(
    context: Context,
    allowRetainedOutput: Boolean = true,
    private val preferredAudioLanguage: String? = null,
) : VlcPlaybackDriver {
    companion object {
        /** Passed as the subtitle language when the viewer turned subtitles off in Control Center. */
        const val NO_SUBTITLES = "none"
    }
    private val app = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    // Avoid native verbose logs containing signed playback URLs or provider credentials.
    // A strong device also reads further ahead (CameoDevicePower). Should VLC refuse that option, it starts with
    // the ones every device gets.
    private val library = runCatching { LibVLC(app, CameoDevicePower.vlcOptions(app)) }
        .getOrElse { LibVLC(app, ArrayList(CameoDevicePower.BASE_VLC)) }
    private val native = MediaPlayer(library)
    private var rendererName: String? = null
    private val rendererDiscovery = NativeVlcRendererDiscovery(app, library) { item, name ->
        if (closed || native.setRenderer(item) != 0) false else {
            rendererName = name
            if (retainedOutput != null) {
                val current = video
                retainedOutputPreview = false
                releaseRetainedOutput()
                detach()
                current?.let(::attach)
            }
            true
        }
    }
    private val audio = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var closed = false
    private var focusHeld = false
    private var video: SurfaceView? = null
    private var subtitleSurface: SurfaceView? = null
    private var retainedOutput: VlcRetainedOutput? = null
    private var retainedOutputPreview = allowRetainedOutput && Build.VERSION.SDK_INT >= 33 &&
        (app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0 &&
        app.getSharedPreferences("cameo_playback_debug", Context.MODE_PRIVATE).getBoolean("retain_vlc_output", false)
    private var localDocument: AssetFileDescriptor? = null
    private var size = VideoSize.UNKNOWN
    private var loading = false
    private var readyForTracks = false
    private var normalVolume = 100
    private var desiredSpeed = 1f
    private var desiredSubtitleDelayMicros = 0L
    private var pendingSubtitleDelay = false
    private var outputCallback: IVLCVout.Callback? = null
    private val outputBinding = VlcOutputBinding { if (!closed) native.setVideoTrackEnabled(true) }
    private var voutCount = 0
    private val desiredTracks = mutableMapOf<Int, Int>()
    private val defaultTracks = mutableMapOf<Int, Int>()
    override var listener: ((VlcEvent) -> Unit)? = null
    private val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
        .setOnAudioFocusChangeListener({ change ->
            if (!closed && (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)) {
                focusHeld = false; listener?.invoke(VlcEvent.FOCUS_LOSS)
            } else if (!closed && change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) native.setVolume(normalVolume / 4)
            else if (!closed && change == AudioManager.AUDIOFOCUS_GAIN) native.setVolume(normalVolume)
        }, handler).build()
    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (!closed && intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) listener?.invoke(VlcEvent.FOCUS_LOSS)
        }
    }
    private val layout = View.OnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
        if (!closed && video === view) {
            val retained = retainedOutput
            if (Build.VERSION.SDK_INT >= 33 && retained != null) retained.resize(view as SurfaceView)
            else native.vlcVout.setWindowSize(view.width.coerceAtLeast(1), view.height.coerceAtLeast(1))
        }
    }

    init {
        if (BuildConfig.DEBUG) Log.d("CameoVlcOutput", "previewEnabled=$retainedOutputPreview")
        val filter = IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
        if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(noisyReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else @Suppress("DEPRECATION") app.registerReceiver(noisyReceiver, filter)
        // The viewer's Enhance Dialogue / Reduce Loud Sounds choice carries into every video.
        CameoSoundOptions.read(app).takeIf { it.active }?.let(::setSoundOptions)
        native.setEventListener { event ->
            if (!closed) {
                val translated = when (event.type) {
                    MediaPlayer.Event.Opening -> { loading = true; VlcEvent.OPENING }
                    MediaPlayer.Event.Buffering -> { loading = event.buffering < 100f; VlcEvent.BUFFERING }
                    MediaPlayer.Event.Playing -> {
                        loading = false; readyForTracks = true
                        native.setRate(desiredSpeed)
                        native.audioTrack.takeIf { it >= 0 }?.let { defaultTracks.putIfAbsent(C.TRACK_TYPE_AUDIO, it) }
                        defaultTracks.putIfAbsent(C.TRACK_TYPE_TEXT, native.spuTrack)
                        applyDesiredTracks(); VlcEvent.READY
                    }
                    MediaPlayer.Event.Paused -> VlcEvent.PAUSED
                    MediaPlayer.Event.Stopped -> VlcEvent.STOPPED
                    MediaPlayer.Event.EndReached -> VlcEvent.ENDED
                    MediaPlayer.Event.EncounteredError -> VlcEvent.ERROR
                    MediaPlayer.Event.ESAdded -> { applyDesiredTracks(); VlcEvent.CHANGED }
                    MediaPlayer.Event.ESSelected -> { applyPendingSubtitleDelay(); VlcEvent.CHANGED }
                    MediaPlayer.Event.ESDeleted,
                    MediaPlayer.Event.LengthChanged, MediaPlayer.Event.SeekableChanged,
                    MediaPlayer.Event.TimeChanged -> VlcEvent.CHANGED
                    MediaPlayer.Event.Vout -> {
                        voutCount = event.voutCount
                        if (event.voutCount > 0) VlcEvent.FIRST_FRAME else VlcEvent.CHANGED
                    }
                    else -> null
                }
                translated?.let { listener?.invoke(it) }
            }
        }
    }

    override val position: Long get() = if (closed) 0 else native.time.coerceAtLeast(0)
    override val duration: Long get() = if (closed) 0 else native.length.coerceAtLeast(0)
    override val seekable: Boolean get() = !closed && native.isSeekable
    override val buffering: Boolean get() = loading
    override val videoSize: VideoSize get() = size
    override val actuallyPlaying: Boolean get() = !closed && native.isPlaying
    override val surfacesAttached: Boolean get() = !closed && native.vlcVout.areViewsAttached()
    override val surfacesReady: Boolean get() = outputBinding.surfacesReady
    override val retainsVideoOutput: Boolean get() = retainedOutput != null
    override fun retainedVideoSurface(view: SurfaceView): Surface? =
        if (Build.VERSION.SDK_INT >= 33 && video === view && !closed) retainedOutput?.surfaceFor(view) else null
    override val videoFrameRate: Float?
        get() = if (!readyForTracks || closed) null else native.currentVideoTrack?.let { format ->
            if (format.frameRateNum > 0 && format.frameRateDen > 0) format.frameRateNum.toFloat() / format.frameRateDen
            else null
        }
    override val nativeVideoTrack: Int get() = if (closed) -1 else native.videoTrack
    override val nativeVideoCodec: String? get() {
        if (closed || !readyForTracks) return null
        val media = native.media ?: return null
        return try {
            val selected = native.videoTrack
            (0 until media.trackCount).asSequence().mapNotNull { media.getTrack(it) }
                .filter { it.type == IMedia.Track.Type.Video }
                .firstOrNull { selected < 0 || it.id == selected }?.originalCodec?.trim()?.lowercase(Locale.ROOT)
        } catch (_: RuntimeException) { null } finally { media.release() }
    }
    override val nativeVoutCount: Int get() = voutCount
    override val rendererSupported: Boolean get() = !closed && rendererDiscovery.supported
    override val remoteOutputName: String? get() = rendererName
    override fun discoverRenderers(update: (VlcRendererSnapshot) -> Unit, failure: (String) -> Unit): VlcRendererScan? =
        if (closed) null else rendererDiscovery.discover(update, failure)
    override fun selectRenderer(id: String): Boolean = !closed && rendererDiscovery.select(id)
    override fun disconnectRenderer(): Boolean {
        if (closed || native.setRenderer(null) != 0) return false
        rendererName = null
        return true
    }
    override val renderedFrames: Long get() {
        if (closed) return 0
        val media = native.media ?: return 0
        return try { media.stats?.displayedPictures?.toLong() ?: 0 } finally { media.release() }
    }

    override fun open(item: MediaItem, subtitleLanguage: String) {
        native.stop(); readyForTracks = false; desiredTracks.clear(); defaultTracks.clear(); size = VideoSize.UNKNOWN
        releaseLocalDocument()
        desiredSubtitleDelayMicros = 0L
        pendingSubtitleDelay = false
        val configuration = requireNotNull(item.localConfiguration)
        if (configuration.drmConfiguration != null && retainedOutputPreview) {
            retainedOutputPreview = false
            val current = video
            releaseRetainedOutput()
            current?.let {
                detach()
                attach(it)
            }
        }
        val uri = configuration.uri
        val document = if (uri.scheme == ContentResolver.SCHEME_CONTENT) openLocalDocument(uri) else null
        try {
            val media = if (document == null) Media(library, uri) else createLocalMedia(document)
            try {
                media.setHWDecoderEnabled(true, false)
                PlaybackPreferences(app).captionAppearance.vlcOptions().forEach(media::addOption)
                preferredAudioLanguage?.let { media.addOption(":audio-language=${languageAlternatives(it)}") }
                if (subtitleLanguage == NO_SUBTITLES) {
                    // Control Center's Subtitles Off: no automatic track, and none from a file's default flag.
                    media.addOption(":sub-language=none")
                    desiredTracks[C.TRACK_TYPE_TEXT] = -1
                } else if (subtitleLanguage.isNotBlank()) media.addOption(":sub-language=${languageAlternatives(subtitleLanguage)}")
                configuration.subtitleConfigurations.forEach {
                    media.addSlave(IMedia.Slave(IMedia.Slave.Type.Subtitle, 4, it.uri.toString()))
                }
                native.media = media
                // VLC may open the file after Play, and can reopen it after a seek or route change.
                localDocument = document
            } finally {
                media.release()
            }
        } finally {
            if (document !== localDocument) closeLocalDocument(document)
        }
    }

    private fun openLocalDocument(uri: Uri): AssetFileDescriptor = try {
        app.contentResolver.openAssetFileDescriptor(uri, "r")
            ?: throw VlcDocumentOpenException(PlaybackException.ERROR_CODE_IO_UNSPECIFIED)
    } catch (_: FileNotFoundException) {
        throw VlcDocumentOpenException(PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND)
    } catch (_: SecurityException) {
        throw VlcDocumentOpenException(PlaybackException.ERROR_CODE_IO_NO_PERMISSION)
    }

    private fun createLocalMedia(document: AssetFileDescriptor): Media = try {
        Media(library, document)
    } catch (_: IllegalArgumentException) {
        throw VlcDocumentOpenException(PlaybackException.ERROR_CODE_IO_UNSPECIFIED)
    }

    private fun releaseLocalDocument() {
        val document = localDocument ?: return
        localDocument = null
        native.media = null
        closeLocalDocument(document)
    }

    private fun closeLocalDocument(document: AssetFileDescriptor?) {
        try {
            document?.close()
        } catch (_: IOException) {
            // A provider can already have closed its side of the descriptor.
        }
    }

    override fun play() {
        if (!focusHeld) focusHeld = audio.requestAudioFocus(focusRequest) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        if (focusHeld) native.play() else listener?.invoke(VlcEvent.FOCUS_LOSS)
    }
    override fun pause() { native.pause() }
    override fun stop() {
        native.stop()
        releaseLocalDocument()
        abandonFocus()
    }
    override fun seekTo(position: Long) { native.setTime(position.coerceAtLeast(0), false) }
    override fun setVolume(volume: Float) {
        normalVolume = (volume.coerceIn(0f, 1f) * 100).toInt()
        native.setVolume(normalVolume)
    }

    /** Enhance Dialogue and Reduce Loud Sounds: VLC's equalizer, which also reaches audio already playing. */
    override fun setSoundOptions(options: CameoSoundOptions): Boolean {
        if (closed) return false
        val curve = options.equalizer()
        return runCatching {
            if (curve == null) native.setEqualizer(null)
            else {
                val equalizer = MediaPlayer.Equalizer.create()
                equalizer.setPreAmp(curve.first)
                val bands = minOf(MediaPlayer.Equalizer.getBandCount(), curve.second.size)
                for (band in 0 until bands) equalizer.setAmp(band, curve.second[band])
                native.setEqualizer(equalizer)
            }
            true
        }.getOrDefault(false)
    }

    override fun setPlaybackSpeed(speed: Float): Boolean {
        if (closed || !speed.isFinite() || speed !in 0.5f..2f) return false
        desiredSpeed = speed
        if (readyForTracks) native.setRate(speed)
        return true
    }
    override val subtitleDelayMicros: Long get() = if (closed || !readyForTracks || pendingSubtitleDelay) desiredSubtitleDelayMicros else native.spuDelay
    override fun setSubtitleDelayMicros(delay: Long): Boolean {
        if (closed || delay !in -60_000_000L..60_000_000L) return false
        if (readyForTracks && !native.setSpuDelay(delay)) return false
        desiredSubtitleDelayMicros = delay
        pendingSubtitleDelay = !readyForTracks
        return true
    }
    override fun restoreSubtitleDelayMicros(delay: Long): Boolean {
        if (closed || delay !in -60_000_000L..60_000_000L) return false
        desiredSubtitleDelayMicros = delay
        pendingSubtitleDelay = true
        applyPendingSubtitleDelay()
        return true
    }
    private fun applyPendingSubtitleDelay() {
        if (!closed && readyForTracks && pendingSubtitleDelay && native.setSpuDelay(desiredSubtitleDelayMicros)) pendingSubtitleDelay = false
    }
    override fun chapters(): List<PlaybackChapter> {
        if (closed || !readyForTracks) return emptyList()
        return native.getChapters(-1)?.take(200)?.mapIndexed { index, chapter ->
            PlaybackChapter(index, chapter.name?.takeIf(String::isNotBlank)?.take(180) ?: "Chapter ${index + 1}",
                chapter.timeOffset.coerceAtLeast(0L), chapter.duration.coerceAtLeast(0L), native.chapter == index)
        } ?: emptyList()
    }
    override fun selectChapter(index: Int): Boolean {
        if (chapters().none { it.index == index }) return false
        native.chapter = index
        return true
    }
    override fun playbackDetails(): NativePlaybackDetails? {
        if (closed) return null
        val media = native.media ?: return null
        return try {
            media.stats?.let { stats -> NativePlaybackDetails(stats.decodedVideo.toLong(), stats.displayedPictures.toLong(),
                stats.lostPictures.toLong(), (stats.inputBitrate.coerceAtLeast(0f) * 8000).toLong(), stats.readBytes) }
        } finally { media.release() }
    }

    override fun tracks(): List<VlcTrack> {
        if (closed) return emptyList()
        val media = native.media
        val formats = mutableMapOf<Pair<Int, Int>, Format>()
        try {
            if (media != null) for (index in 0 until media.trackCount) {
                val track = media.getTrack(index) ?: continue
                val type = when (track.type) {
                    IMedia.Track.Type.Audio -> C.TRACK_TYPE_AUDIO
                    IMedia.Track.Type.Text -> C.TRACK_TYPE_TEXT
                    else -> continue
                }
                formats[type to track.id] = Format.Builder().setLanguage(track.language)
                    .setLabel(track.description).setCodecs(track.originalCodec)
                    .setSampleMimeType(mime(track.originalCodec, type))
                    .setChannelCount((track as? IMedia.AudioTrack)?.channels ?: Format.NO_VALUE)
                    .setAverageBitrate(track.bitrate.takeIf { it > 0 } ?: Format.NO_VALUE).build()
            }
        } finally { media?.release() }
        val result = mutableListOf<VlcTrack>()
        fun add(type: Int, descriptions: Array<MediaPlayer.TrackDescription>?, selected: Int) {
            descriptions?.filter { it.id >= 0 }?.forEach { track ->
                val format = VlcTrackFormats.named(formats[type to track.id], track.name, type)
                result += VlcTrack(track.id, type, format, track.id == selected)
            }
        }
        add(C.TRACK_TYPE_AUDIO, native.audioTracks, native.audioTrack)
        add(C.TRACK_TYPE_TEXT, native.spuTracks, native.spuTrack)
        return result
    }

    override fun selectTrack(type: Int, id: Int): Boolean {
        desiredTracks[type] = id
        if (!readyForTracks) return true
        return if (type == C.TRACK_TYPE_AUDIO) native.setAudioTrack(id) else native.setSpuTrack(id)
    }
    override fun selectAutomatic(type: Int, language: String) {
        desiredTracks.remove(type)
        if (!readyForTracks) return
        val choices = tracks().filter { it.type == type }
        val preferred = choices.firstOrNull { languageMatches(it.format.language, language) }
        val id = preferred?.id ?: defaultTracks[type] ?: choices.firstOrNull()?.id ?: -1
        if (type == C.TRACK_TYPE_AUDIO) native.setAudioTrack(id) else native.setSpuTrack(id)
    }

    private fun applyDesiredTracks() {
        if (!readyForTracks) return
        desiredTracks.forEach { (type, id) ->
            // ESAdded can precede the requested stream; leave it pending until it exists.
            if (id < 0 || tracks().any { it.id == id && it.type == type }) {
                if (type == C.TRACK_TYPE_AUDIO) native.setAudioTrack(id) else native.setSpuTrack(id)
            }
        }
        applyPendingSubtitleDelay()
        // Startup language selection belongs to the media's :sub-language option.
        // Do not restart an adaptive elementary stream on its first Playing/ESAdded
        // notification merely to reapply the same preference. Explicit menu Automatic
        // still calls selectAutomatic(), and pending manual/Off choices remain above.
    }

    override fun attach(view: SurfaceView) {
        if (video === view) return
        if (retainedOutput == null) detach()
        else video?.removeOnLayoutChangeListener(layout)
        video = view
        if (attachRetainedOutput(view)) return
        val parent = view.parent as? ViewGroup
        val subtitles = SurfaceView(view.context).apply {
            tag = "pov_vlc_subtitle_surface"; isFocusable = false
            setZOrderMediaOverlay(true); holder.setFormat(PixelFormat.TRANSLUCENT)
        }
        if (parent != null) {
            parent.addView(subtitles, parent.indexOfChild(view) + 1, FrameLayout.LayoutParams(-1, -1))
            subtitleSurface = subtitles
        }
        val vout = native.vlcVout
        val ready = outputBinding.begin()
        val callback = object : IVLCVout.Callback {
            override fun onSurfacesCreated(output: IVLCVout) {
                if (closed || video !== view || outputCallback !== this || output !== native.vlcVout) return
                ready.created()
                val currentBinding = this
                // attachViews can dispatch synchronously from a holder that
                // already exists. Start after that call has returned.
                handler.post {
                    if (!closed && outputCallback === currentBinding && outputBinding.surfacesReady) {
                        listener?.invoke(VlcEvent.OUTPUT_READY)
                    }
                }
            }
            override fun onSurfacesDestroyed(output: IVLCVout) {
                if (closed || video !== view || outputCallback !== this || output !== native.vlcVout) return
                ready.destroyed()
                val lostBinding = this
                // LibVLC may detach both outputs when only the subtitle holder was
                // destroyed. Its callback list is still being dispatched here.
                handler.post {
                    if (!closed && video === view && outputCallback === lostBinding && !output.areViewsAttached()) {
                        listener?.invoke(VlcEvent.OUTPUT_LOST)
                    }
                }
            }
        }
        outputCallback = callback
        vout.addCallback(callback)
        vout.setVideoView(view)
        subtitleSurface?.let(vout::setSubtitlesView)
        vout.setWindowSize(view.width.coerceAtLeast(1), view.height.coerceAtLeast(1))
        vout.attachViews { _, width, height, visibleWidth, visibleHeight, sarNum, sarDen ->
            if (!closed && video === view && width > 0 && height > 0) {
                size = VideoSize(visibleWidth.takeIf { it > 0 } ?: width,
                    visibleHeight.takeIf { it > 0 } ?: height, 0,
                    if (sarDen > 0) sarNum.toFloat() / sarDen else 1f)
                listener?.invoke(VlcEvent.FIRST_FRAME)
            }
        }
        view.addOnLayoutChangeListener(layout)
    }

    override fun detach() {
        video?.removeOnLayoutChangeListener(layout)
        if (Build.VERSION.SDK_INT >= 33 && retainedOutput != null) {
            retainedOutput?.hide()
            video = null
            return
        }
        outputBinding.clear()
        outputCallback?.let { if (!closed) native.vlcVout.removeCallback(it) }
        outputCallback = null
        if (!closed && native.vlcVout.areViewsAttached()) native.vlcVout.detachViews()
        // This can run from the video holder's surfaceDestroyed callback, while the parent is still
        // walking its children. The subtitle surface sits right after the video surface in that parent.
        subtitleSurface?.let(CameoViewRemoval::remove)
        subtitleSurface = null; video = null
    }

    private fun attachRetainedOutput(view: SurfaceView): Boolean {
        if (Build.VERSION.SDK_INT < 33 || !retainedOutputPreview) return false
        if (rendererName != null || !VlcRetainedOutput.canDisplayIn(view)) {
            Log.d("CameoVlcOutput", "retained layers unavailable for this window")
            releaseRetainedOutput()
            return false
        }
        val vout = native.vlcVout
        try {
            val output = retainedOutput ?: VlcRetainedOutput().also { retainedOutput = it }
            Log.d("CameoVlcOutput", "show width=${view.width} height=${view.height} nativeBound=${vout.areViewsAttached()} videoTrack=${native.videoTrack}")
            output.showOn(view) {
                if (!closed && video === view && renderedFrames > 0) listener?.invoke(VlcEvent.FIRST_FRAME)
            }
            if (!vout.areViewsAttached()) {
                val ready = outputBinding.begin()
                output.connect(vout) { _, width, height, visibleWidth, visibleHeight, sarNum, sarDen ->
                    if (!closed && retainedOutput === output && width > 0 && height > 0) {
                        size = VideoSize(visibleWidth.takeIf { it > 0 } ?: width,
                            visibleHeight.takeIf { it > 0 } ?: height, 0,
                            if (sarDen > 0) sarNum.toFloat() / sarDen else 1f)
                        listener?.invoke(VlcEvent.CHANGED)
                    }
                }
                ready.created()
            }
            view.addOnLayoutChangeListener(layout)
            handler.post {
                if (!closed && video === view && retainedOutput === output && outputBinding.surfacesReady) {
                    listener?.invoke(VlcEvent.OUTPUT_READY)
                }
            }
            return true
        } catch (error: RuntimeException) {
            val source = error.stackTrace.firstOrNull()
            Log.d("CameoVlcOutput", "fallback type=${error.javaClass.simpleName} site=${source?.className}.${source?.methodName}")
            retainedOutputPreview = false
            releaseRetainedOutput()
            return false
        }
    }

    private fun releaseRetainedOutput() {
        val output = retainedOutput ?: return
        retainedOutput = null
        outputBinding.clear()
        if (native.vlcVout.areViewsAttached()) native.vlcVout.detachViews()
        if (Build.VERSION.SDK_INT >= 33) output.release()
    }

    override fun addSubtitle(uri: Uri): Boolean {
        if (closed) return false
        return ExplicitSubtitleSelection.attach(C.TRACK_TYPE_TEXT, desiredTracks) {
            native.addSlave(IMedia.Slave.Type.Subtitle, uri, true)
        }
    }

    override fun release() {
        if (closed) return
        rendererDiscovery.close()
        if (rendererName != null) native.setRenderer(null)
        rendererName = null
        detach(); closed = true; listener = null
        native.setEventListener(null); native.stop()
        releaseRetainedOutput()
        releaseLocalDocument()
        native.release(); library.release()
        app.unregisterReceiver(noisyReceiver); abandonFocus()
    }


    private fun abandonFocus() { audio.abandonAudioFocusRequest(focusRequest); focusHeld = false }

    private fun languageMatches(raw: String?, preferred: String): Boolean {
        if (raw.isNullOrBlank() || preferred.isBlank()) return false
        return raw.lowercase(Locale.ROOT) in languageAlternatives(preferred).split(',')
    }
    private fun languageAlternatives(tag: String): String {
        val locale = Locale.forLanguageTag(tag)
        val iso3 = try { locale.isO3Language } catch (_: Exception) { "" }
        return listOf(locale.language, iso3).filter(String::isNotBlank).distinct().joinToString(",")
    }
    private fun mime(codec: String?, type: Int): String = when (codec?.lowercase(Locale.ROOT)?.trim()) {
        "mp4a", "aac" -> "audio/mp4a-latm"
        "ac-3", "a52" -> "audio/ac3"
        "eac3", "e-ac-3" -> "audio/eac3"
        "dts", "dtsc", "dts " -> "audio/vnd.dts"
        "flac" -> "audio/flac"
        "opus" -> "audio/opus"
        "vorb" -> "audio/vorbis"
        "subt", "srt" -> "application/x-subrip"
        "ssa", "ass", "ssa " -> "text/x-ssa"
        "wvtt" -> "text/vtt"
        else -> if (type == C.TRACK_TYPE_AUDIO) "audio/x-vlc-unknown" else "text/x-vlc-subtitle"
    }
}
