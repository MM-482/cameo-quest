package dev.pov.tv

import android.app.Activity
import android.app.Application
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import java.lang.ref.WeakReference

/** Prepares an optional one-shot launch cue. All calls are on the UI thread. */
internal class CameoStartupSound private constructor(
    activity: Activity,
    private val audio: AudioManager,
    private val observeRinger: Boolean,
    initialPlayer: MediaPlayer,
) {
    private val host = WeakReference(activity)
    private val decor = WeakReference(activity.window.decorView)
    private val application = activity.application
    private val handler = Handler(Looper.getMainLooper())
    private val releaseDeadline = Runnable(::close)
    private var player: MediaPlayer? = initialPlayer
    private var prepared = false
    private var requestedDeadline: Long? = null

    private val display = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) = Unit
        override fun onViewDetachedFromWindow(view: View) = close()
    }
    private val lifecycle = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
        override fun onActivityStarted(activity: Activity) = Unit
        override fun onActivityResumed(activity: Activity) = Unit
        override fun onActivityPaused(activity: Activity) { if (activity === host.get()) close() }
        override fun onActivityStopped(activity: Activity) { if (activity === host.get()) close() }
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
        override fun onActivityDestroyed(activity: Activity) { if (activity === host.get()) close() }
    }

    private fun load(): Boolean = runCatching {
        val active = requireNotNull(player)
        val resources = requireNotNull(host.get()).resources
        resources.openRawResourceFd(R.raw.cameo_launch).use { file ->
            requireNotNull(file)
            active.setDataSource(file.fileDescriptor, file.startOffset, file.length)
        }
        active.setAudioAttributes(AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build())
        active.setOnPreparedListener {
            prepared = true
            startPrepared()
        }
        active.setOnCompletionListener { close() }
        active.setOnErrorListener { _, _, _ -> close(); true }
        application.registerActivityLifecycleCallbacks(lifecycle)
        decor.get()?.addOnAttachStateChangeListener(display)
        active.prepareAsync()
        handler.postDelayed(releaseDeadline, 3_000L)
    }.isSuccess

    fun play() {
        if (player == null || requestedDeadline != null) return
        requestedDeadline = SystemClock.uptimeMillis() + START_GRACE_MS
        handler.removeCallbacks(releaseDeadline)
        if (prepared) startPrepared() else handler.postDelayed(releaseDeadline, START_GRACE_MS)
    }

    private fun startPrepared() {
        val active = player ?: return
        val deadline = requestedDeadline ?: return
        val activity = host.get()
        val view = decor.get()
        if (SystemClock.uptimeMillis() > deadline || activity == null || activity.isFinishing || activity.isDestroyed ||
            view == null || !view.isAttachedToWindow || view.windowVisibility != View.VISIBLE || !canPlay(audio, observeRinger)) {
            close()
            return
        }
        handler.removeCallbacks(releaseDeadline)
        runCatching {
            active.setVolume(.58f, .58f)
            // The cue uses the media channel without taking audio focus from another app.
            active.start()
            handler.postDelayed(releaseDeadline, 3_500L)
        }.onFailure { close() }
    }

    fun close() {
        val active = player ?: return
        player = null
        handler.removeCallbacks(releaseDeadline)
        decor.get()?.removeOnAttachStateChangeListener(display)
        application.unregisterActivityLifecycleCallbacks(lifecycle)
        runCatching { active.release() }
    }

    companion object {
        private const val START_GRACE_MS = 150L

        fun prepare(activity: Activity): CameoStartupSound? {
            val audio = activity.getSystemService(AudioManager::class.java) ?: return null
            val observeRinger = !CameoDevice.isTelevision(activity)
            if (!canPlay(audio, observeRinger)) return null
            val player = runCatching { MediaPlayer() }.getOrNull() ?: return null
            val sound = CameoStartupSound(activity, audio, observeRinger, player)
            return if (sound.load()) sound else { sound.close(); null }
        }

        private fun canPlay(audio: AudioManager, observeRinger: Boolean): Boolean = runCatching {
            audio.getStreamVolume(AudioManager.STREAM_MUSIC) > 0 &&
                !audio.isStreamMute(AudioManager.STREAM_MUSIC) && !audio.isMusicActive &&
                (!observeRinger || audio.ringerMode == AudioManager.RINGER_MODE_NORMAL)
        }.getOrDefault(false)
    }
}
