package dev.pov.tv

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import java.util.concurrent.atomic.AtomicReference

/**
 * Scrub pictures for a streamed video on television. One reader stays open on the stream while the viewer
 * scrubs, on its own low-priority thread, and only the newest requested time is decoded (each picture is the
 * nearest keyframe, which is what tvOS shows too). The platform reader decodes in software, so it never
 * takes the hardware decoder from the video that is playing. A slow stream turns previews off for that video
 * rather than letting them queue up; the reader closes after a quiet spell.
 */
internal class CameoRemotePreviewFrames(private val host: View) {
    private data class Request(val uri: Uri, val timeMs: Long, val width: Int, val receive: (Bitmap?) -> Unit)

    private val main = Handler(Looper.getMainLooper())
    private val pending = AtomicReference<Request?>(null)
    @Volatile private var openUri: Uri? = null
    @Volatile private var reader: MediaMetadataRetriever? = null
    @Volatile private var failedUri: Uri? = null
    @Volatile private var lastUse = 0L
    @Volatile private var running = false
    private val lock = Object()

    /** False once this stream proved too slow or unreadable for previews. */
    fun available(uri: Uri): Boolean = allowed && uri != failedUri

    fun request(uri: Uri, timeMs: Long, width: Int, receive: (Bitmap?) -> Unit) {
        if (!available(uri)) { receive(null); return }
        // A newer time replaces one still waiting; the replaced one is simply never drawn.
        pending.set(Request(uri, timeMs, width.coerceIn(64, MAX_WIDTH), receive))
        lastUse = SystemClock.elapsedRealtime()
        synchronized(lock) {
            if (running) { lock.notifyAll(); return }
            running = true
        }
        startWorker()
    }

    private fun startWorker() = Thread({ loop() }, "Cameo stream previews").apply {
        isDaemon = true
        priority = Thread.MIN_PRIORITY
    }.start()

    private fun loop() {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_LOWEST)
        try {
            while (true) {
                val next = pending.getAndSet(null)
                if (next == null) {
                    synchronized(lock) {
                        if (pending.get() == null) lock.wait(IDLE_CLOSE_MS)
                    }
                    if (pending.get() == null && SystemClock.elapsedRealtime() - lastUse >= IDLE_CLOSE_MS) break
                    continue
                }
                val frame = decode(next)
                main.post { if (host.isAttachedToWindow) next.receive(frame) else frame?.recycle() }
            }
        } catch (_: InterruptedException) {
        } finally {
            closeReader()
            // A request that arrived as this thread was leaving gets a fresh one.
            val restart = synchronized(lock) { running = pending.get() != null; running }
            if (restart) startWorker()
        }
    }

    private fun decode(request: Request): Bitmap? {
        if (!available(request.uri)) return null
        val opened = try {
            readerFor(request.uri)
        } catch (_: Exception) {
            failedUri = request.uri
            closeReader()
            null
        } ?: return null
        // Opening reads the file's index once; only the picture itself is held to the time limit.
        val started = SystemClock.elapsedRealtime()
        val frame = runCatching {
            val height = (request.width * 9 / 16).coerceAtLeast(1)
            val at = request.timeMs.coerceAtLeast(0L) * 1_000L
            if (android.os.Build.VERSION.SDK_INT >= 27) opened.getScaledFrameAtTime(at, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, request.width, height)
            // Android 8.0 has no scaled read: the full frame, made card-sized here.
            else opened.getFrameAtTime(at, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)?.let { full ->
                android.graphics.Bitmap.createScaledBitmap(full, request.width, height, true).also { if (it !== full) full.recycle() }
            }
        }.getOrNull()
        // A picture that takes this long would lag the remote; this stream keeps the time-only card.
        if (SystemClock.elapsedRealtime() - started > SLOW_MS) failedUri = request.uri
        return frame
    }

    private fun readerFor(uri: Uri): MediaMetadataRetriever {
        reader?.takeIf { openUri == uri }?.let { return it }
        closeReader()
        val created = MediaMetadataRetriever()
        try {
            created.setDataSource(uri.toString(), emptyMap())
            val width = created.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toLongOrNull() ?: 0L
            val height = created.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toLongOrNull() ?: 0L
            require(width > 0L && height > 0L && width * height <= MAX_INPUT_PIXELS) { "No usable video track" }
        } catch (error: Exception) {
            runCatching { created.release() }
            throw error
        }
        reader = created
        openUri = uri
        return created
    }

    private fun closeReader() {
        val open = reader
        reader = null
        openUri = null
        runCatching { open?.release() }
    }

    /** Drops any waiting request; the reader closes by itself once idle. */
    fun cancel() { pending.set(null) }

    companion object {
        /** The TV check turns stream previews off for a baseline pass over the same scrub steps. */
        @Volatile internal var allowed = true
        private const val MAX_WIDTH = 384
        /** Up to 4K: the reader decodes one keyframe at a time, in software. */
        private const val MAX_INPUT_PIXELS = 3840L * 2160L
        private const val SLOW_MS = 4_000L
        private const val IDLE_CLOSE_MS = 20_000L

        /** Plain web streams only: no headers to sign, no DRM, no casting. */
        fun allowsSource(uri: Uri?): Boolean = uri != null && uri.scheme in setOf("http", "https") && !uri.host.isNullOrBlank()
    }
}
